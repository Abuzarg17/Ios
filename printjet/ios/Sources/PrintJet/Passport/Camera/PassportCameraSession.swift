import AVFoundation
import ImageIO
import UIKit
import Vision

/**
 The passport camera's capture pipeline: one AVCaptureSession with the front or back camera,
 a video output that Vision reads about 8 times a second, and a photo output.

 Everything here runs off the main thread: the session is set up, started and stopped on
 [queue] (startRunning blocks), frames are analysed on [videoQueue], and photos are shrunk on
 AVFoundation's callback queue. Results reach the main thread through the callbacks.
 */
final class PassportCameraSession: NSObject, @unchecked Sendable {
    let session = AVCaptureSession()

    /// A reading from the face analysis. Called on the main thread.
    var onReading: ((CameraReading) -> Void)?
    /// The photo, upright and at most [photoMaxPixels] on the long side; nil if it failed.
    /// Called on the main thread.
    var onPhoto: ((UIImage?) -> Void)?
    /// The session is set up (true) or no camera could be opened (false). Called on the main thread.
    var onConfigured: ((Bool) -> Void)?

    /// The editor works on 1600 px (Passport.maxSource); a little more leaves room to zoom.
    static let photoMaxPixels = 2400
    /// Seconds between two face analyses.
    static let analysisInterval: CFTimeInterval = 0.12

    private let queue = DispatchQueue(label: "app.printjet.passport-camera.session")
    private let videoQueue = DispatchQueue(label: "app.printjet.passport-camera.video", qos: .userInitiated)
    private let videoOutput = AVCaptureVideoDataOutput()
    private let photoOutput = AVCapturePhotoOutput()
    private var input: AVCaptureDeviceInput?
    private var outputsAdded = false

    /// Read on [videoQueue], written from [queue] and the main thread.
    private let lock = NSLock()
    private var _device: AVCaptureDevice?
    private var _front = true
    private var _frameAspect: CGFloat = 35.0 / 45.0
    private var lastAnalysis: CFTimeInterval = 0

    /// The passport frame's width / height, which the preview shows.
    var frameAspect: CGFloat {
        get { lock.withLock { _frameAspect } }
        set { lock.withLock { _frameAspect = newValue } }
    }

    // MARK: - Session

    /// Opens the front or back camera, replacing the one in use.
    func configure(front: Bool) {
        queue.async { [self] in
            let ok = setUp(front: front)
            DispatchQueue.main.async { self.onConfigured?(ok) }
        }
    }

    func start() {
        queue.async { [self] in
            guard input != nil, !session.isRunning else { return }
            session.startRunning()
        }
    }

    func stop() {
        queue.async { [self] in
            if session.isRunning { session.stopRunning() }
        }
    }

    /// The camera screen has closed: stop, and let go of the outputs' delegate (this object).
    func shutdown() {
        queue.async { [self] in
            if session.isRunning { session.stopRunning() }
            videoOutput.setSampleBufferDelegate(nil, queue: nil)
        }
    }

    private func setUp(front: Bool) -> Bool {
        guard let device = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: front ? .front : .back)
                ?? AVCaptureDevice.default(for: .video),
              let newInput = try? AVCaptureDeviceInput(device: device) else { return false }

        session.beginConfiguration()
        defer { session.commitConfiguration() }
        // Photo framing (4:3), so the preview shows what the photo will hold.
        if session.canSetSessionPreset(.photo) { session.sessionPreset = .photo }
        if let input { session.removeInput(input) }
        guard session.canAddInput(newInput) else {
            if let input, session.canAddInput(input) { session.addInput(input) }
            return false
        }
        session.addInput(newInput)
        input = newInput

        if !outputsAdded {
            videoOutput.alwaysDiscardsLateVideoFrames = true
            videoOutput.setSampleBufferDelegate(self, queue: videoQueue)
            if session.canAddOutput(videoOutput) { session.addOutput(videoOutput) }
            if session.canAddOutput(photoOutput) { session.addOutput(photoOutput) }
            outputsAdded = true
        }
        // The video frames stay as the sensor gives them (landscape, not mirrored); Vision is told
        // their orientation instead. Photos come out upright and not mirrored: what a passport
        // office sees.
        if let connection = videoOutput.connection(with: .video) {
            if connection.isVideoRotationAngleSupported(0) { connection.videoRotationAngle = 0 }
            if connection.isVideoMirroringSupported {
                connection.automaticallyAdjustsVideoMirroring = false
                connection.isVideoMirrored = false
            }
        }
        if let connection = photoOutput.connection(with: .video) {
            if connection.isVideoRotationAngleSupported(90) { connection.videoRotationAngle = 90 }
            if connection.isVideoMirroringSupported {
                connection.automaticallyAdjustsVideoMirroring = false
                connection.isVideoMirrored = false
            }
        }
        addCameraControls(device: device)

        lock.withLock {
            _device = device
            _front = device.position == .front
        }
        return true
    }

    // MARK: - Camera Control (iPhone 16 and later)

    /// Zoom and exposure on the Camera Control. Its press takes the photo through
    /// AVCaptureEventInteraction, like the volume buttons (PassportCameraView).
    private func addCameraControls(device: AVCaptureDevice) {
        #if compiler(>=6.0)
        if #available(iOS 18.0, *) {
            guard session.supportsControls else { return }
            if session.controlsDelegate == nil { session.setControlsDelegate(self, queue: queue) }
            for control in session.controls { session.removeControl(control) }
            let controls: [AVCaptureControl] = [AVCaptureSystemZoomSlider(device: device),
                                                AVCaptureSystemExposureBiasSlider(device: device)]
            for control in controls where session.canAddControl(control) { session.addControl(control) }
        }
        #endif
    }

    // MARK: - Photo

    func capture() {
        queue.async { [self] in
            guard session.isRunning else {
                DispatchQueue.main.async { self.onPhoto?(nil) }
                return
            }
            let settings = AVCapturePhotoSettings()
            settings.photoQualityPrioritization = .balanced
            photoOutput.capturePhoto(with: settings, delegate: self)
        }
    }

    /// The photo file shrunk while decoding, so a 48 MP photo never sits in memory at full size.
    static func downsampled(_ data: Data, maxPixels: Int) -> UIImage? {
        let options = [kCGImageSourceShouldCache: false] as CFDictionary
        guard let source = CGImageSourceCreateWithData(data as CFData, options) else { return nil }
        let thumb: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceShouldCacheImmediately: true,
            kCGImageSourceThumbnailMaxPixelSize: maxPixels,
        ]
        guard let cg = CGImageSourceCreateThumbnailAtIndex(source, 0, thumb as CFDictionary) else { return nil }
        return UIImage(cgImage: cg)
    }

    // MARK: - Face analysis

    private func analyse(_ pixels: CVPixelBuffer) {
        let (device, front, aspect) = lock.withLock { (_device, _front, _frameAspect) }
        // The sensor is landscape; in portrait the image is turned right (and mirrored for the
        // front camera, to match its preview).
        let orientation: CGImagePropertyOrientation = front ? .leftMirrored : .right
        let request = VNDetectFaceLandmarksRequest()
        do {
            try VNImageRequestHandler(cvPixelBuffer: pixels, orientation: orientation, options: [:]).perform([request])
        } catch {
            return
        }
        let upright = CGSize(width: CVPixelBufferGetHeight(pixels), height: CVPixelBufferGetWidth(pixels))
        let found = request.results ?? []
        // Faces at least a tenth of the picture high count as people in the photo.
        let people = found.filter { $0.boundingBox.height > 0.1 }
        let biggest = found.max { $0.boundingBox.width * $0.boundingBox.height < $1.boundingBox.width * $1.boundingBox.height }
        let face = biggest.flatMap { Self.cameraFace($0, image: upright, frameAspect: aspect) }
        let reading = CameraReading(face: face, faces: max(people.count, face == nil ? 0 : 1), dark: Self.isDark(device))
        DispatchQueue.main.async { self.onReading?(reading) }
    }

    /// The eyes and chin of [observation] in frame fractions (as PassportEngine.findFace finds them).
    private static func cameraFace(_ observation: VNFaceObservation, image: CGSize, frameAspect: CGFloat) -> CameraFace? {
        guard let marks = observation.landmarks else { return nil }
        // Normalised image coordinates, flipped to a top-left origin.
        func points(_ region: VNFaceLandmarkRegion2D?) -> [CGPoint] {
            (region?.pointsInImage(imageSize: CGSize(width: 1, height: 1)) ?? []).map { CGPoint(x: $0.x, y: 1 - $0.y) }
        }
        func centre(_ pts: [CGPoint]) -> CGPoint? {
            guard !pts.isEmpty else { return nil }
            return CGPoint(x: pts.map(\.x).reduce(0, +) / CGFloat(pts.count), y: pts.map(\.y).reduce(0, +) / CGFloat(pts.count))
        }
        guard let left = centre(points(marks.leftPupil)) ?? centre(points(marks.leftEye)),
              let right = centre(points(marks.rightPupil)) ?? centre(points(marks.rightEye)) else { return nil }
        let chin = points(marks.faceContour).max { $0.y < $1.y } ?? CGPoint(x: 0, y: 1 - observation.boundingBox.minY)
        func f(_ p: CGPoint) -> CGPoint { CameraAlignment.inFrame(p, image: image, frameAspect: frameAspect) }
        let l = f(left), r = f(right), c = f(chin)
        func degrees(_ n: NSNumber?) -> Double? { n.map { $0.doubleValue * 180 / .pi } }
        return CameraFace(eyeX: (l.x + r.x) / 2, eyeY: (l.y + r.y) / 2, leftEyeY: l.y, rightEyeY: r.y, chinY: c.y,
                          yaw: degrees(observation.yaw), pitch: degrees(observation.pitch))
    }

    /// The camera has turned its ISO up near the top of its range: too dark for a clean photo.
    private static func isDark(_ device: AVCaptureDevice?) -> Bool {
        guard let device else { return false }
        let maxISO = device.activeFormat.maxISO
        guard maxISO > 0 else { return false }
        return device.iso >= maxISO * 0.6 || device.exposureDuration.seconds >= 1.0 / 16
    }
}

extension PassportCameraSession: AVCaptureVideoDataOutputSampleBufferDelegate {
    func captureOutput(_ output: AVCaptureOutput, didOutput sampleBuffer: CMSampleBuffer, from connection: AVCaptureConnection) {
        let now = CACurrentMediaTime()
        guard now - lastAnalysis >= Self.analysisInterval, let pixels = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }
        lastAnalysis = now
        analyse(pixels)
    }
}

extension PassportCameraSession: AVCapturePhotoCaptureDelegate {
    func photoOutput(_ output: AVCapturePhotoOutput, didFinishProcessingPhoto photo: AVCapturePhoto, error: Error?) {
        var image: UIImage?
        if let error {
            NSLog("PrintJet: passport photo failed: %@", "\(error)")
        } else if let data = photo.fileDataRepresentation() {
            image = Self.downsampled(data, maxPixels: Self.photoMaxPixels)
        }
        DispatchQueue.main.async { self.onPhoto?(image) }
    }
}

#if compiler(>=6.0)
@available(iOS 18.0, *)
extension PassportCameraSession: AVCaptureSessionControlsDelegate {
    func sessionControlsDidBecomeActive(_ session: AVCaptureSession) {}
    func sessionControlsWillEnterFullscreenAppearance(_ session: AVCaptureSession) {}
    func sessionControlsWillExitFullscreenAppearance(_ session: AVCaptureSession) {}
    func sessionControlsDidBecomeInactive(_ session: AVCaptureSession) {}
}
#endif
