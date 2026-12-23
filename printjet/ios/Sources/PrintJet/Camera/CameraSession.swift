import AVFoundation
import AVKit
import SwiftUI

/// The back camera for photos of paper. It is set up, started and stopped on [queue], as startRunning
/// blocks; pictures are looked at on [sight], one at a time, and what doesn't fit in between is left out.
final class CameraSession: NSObject, CameraLens, @unchecked Sendable {
    /// What this camera can do. Zooms are as they are told to the user: 1 is the ordinary lens.
    struct Can: Equatable {
        var light = false
        var least: CGFloat = 1
        var most: CGFloat = 1
    }

    let session = AVCaptureSession()
    /// All are called on the main thread. The paper, from 0 to 1 of the upright picture, or nil.
    var onSeen: ((Corners?) -> Void)?
    var onReady: ((Can) -> Void)?
    var onBroken: (() -> Void)?
    /// It rests without being asked to; true: something else on this iPhone is the reason, and not that PrintJet went to the background.
    var onRest: ((Bool) -> Void)?
    /// Where the picture shows; used on the main thread.
    weak var layer: AVCaptureVideoPreviewLayer?

    private let queue = DispatchQueue(label: "app.printjet.camera")
    private let sight = DispatchQueue(label: "app.printjet.camera.sight", qos: .userInitiated)
    private let photos = AVCapturePhotoOutput()
    private let pictures = AVCaptureVideoDataOutput()
    /// Used on [queue] alone, as the next ones.
    private var device: AVCaptureDevice?
    private var wanted = false
    private var flash = CameraFlash.off
    private var shot: CameraTaking?
    /// The camera's own number for what is called 1x: 2 where there is an ultra-wide lens too.
    private var one: CGFloat = 1
    /// The zoom that is wanted, and how often a place was tapped.
    private var zoomed: CGFloat = 1
    private var taps = 0
    /// Used on [sight] alone.
    private var last = 0.0
    private let lock = NSLock()
    private var _looks = false

    private struct Failure: Error {}
    /// At most ten a second.
    private static let gap = 0.1

    override init() {
        super.init()
        NotificationCenter.default.addObserver(self, selector: #selector(failed), name: .AVCaptureSessionRuntimeError, object: session)
        NotificationCenter.default.addObserver(self, selector: #selector(rests), name: .AVCaptureSessionWasInterrupted, object: session)
        NotificationCenter.default.addObserver(self, selector: #selector(goesOn), name: .AVCaptureSessionInterruptionEnded, object: session)
    }

    func start() {
        queue.async { [self] in
            wanted = true
            if device == nil, !setUp() { return tellBroken() }
            if !session.isRunning { session.startRunning() }
            // goesOn comes back here.
            if session.isInterrupted { return }
            guard session.isRunning, let device else { return tellBroken() }
            // iOS puts the light out when the camera rests.
            shine()
            magnify()
            let can = Can(light: device.hasTorch || device.hasFlash, least: device.minAvailableVideoZoomFactor / one, most: device.maxAvailableVideoZoomFactor / one)
            DispatchQueue.main.async { self.onReady?(can) }
        }
    }

    func stop() {
        queue.async { [self] in
            wanted = false
            if session.isRunning { session.stopRunning() }
        }
    }

    /// Whether the paper is looked for.
    func look(_ on: Bool) { lock.withLock { _looks = on } }

    /// [on] is a steady light; the automatic flash goes off with the photo.
    func shine(_ new: CameraFlash) {
        queue.async { [self] in
            flash = new
            shine()
        }
    }

    func zoom(_ to: CGFloat) {
        queue.async { [self] in
            zoomed = to
            magnify()
        }
    }

    private func magnify() {
        guard let device, (try? device.lockForConfiguration()) != nil else { return }
        device.videoZoomFactor = min(max(zoomed * one, device.minAvailableVideoZoomFactor), device.maxAvailableVideoZoomFactor)
        device.unlockForConfiguration()
    }

    /// Sharpness and light are measured at this place of the picture, a point on the screen; after five seconds in its middle again.
    @MainActor
    func focus(_ point: CGPoint) {
        guard let place = layer?.captureDevicePointConverted(fromLayerPoint: point) else { return }
        measure(at: place)
        queue.async { [self] in
            taps += 1
            let tap = taps
            queue.asyncAfter(deadline: .now() + 5) { [weak self] in if self?.taps == tap { self?.unfocus() } }
        }
    }

    func unfocus() { measure(at: CGPoint(x: 0.5, y: 0.5)) }

    private func measure(at place: CGPoint) {
        change { d in
            if d.isFocusPointOfInterestSupported, d.isFocusModeSupported(.continuousAutoFocus) {
                d.focusPointOfInterest = place
                d.focusMode = .continuousAutoFocus
            }
            if d.isExposurePointOfInterestSupported, d.isExposureModeSupported(.continuousAutoExposure) {
                d.exposurePointOfInterest = place
                d.exposureMode = .continuousAutoExposure
            }
        }
    }

    func take(to file: URL, began: @escaping @MainActor () -> Void) async throws {
        try await withCheckedThrowingContinuation { (done: CheckedContinuation<Void, any Error>) in
            queue.async { [self] in
                guard session.isRunning, shot == nil, photos.connection(with: .video)?.isActive == true else { return done.resume(throwing: Failure()) }
                let settings = AVCapturePhotoSettings(format: [AVVideoCodecKey: AVVideoCodecType.jpeg])
                settings.photoQualityPrioritization = .balanced
                if flash == .auto, photos.supportedFlashModes.contains(.auto) { settings.flashMode = .auto }
                let taking = CameraTaking(file, began: began) { [weak self] error in
                    self?.queue.async { self?.shot = nil }
                    if let error { done.resume(throwing: error) } else { done.resume() }
                }
                shot = taking
                photos.capturePhoto(with: settings, delegate: taking)
            }
        }
    }

    private func change(_ by: @escaping (AVCaptureDevice) -> Void) {
        queue.async { [self] in
            guard let device, (try? device.lockForConfiguration()) != nil else { return }
            by(device)
            device.unlockForConfiguration()
        }
    }

    private func shine() {
        guard let device, device.hasTorch, session.isRunning, (try? device.lockForConfiguration()) != nil else { return }
        let mode: AVCaptureDevice.TorchMode = flash == .on && device.isTorchAvailable ? .on : .off
        if device.isTorchModeSupported(mode) { device.torchMode = mode }
        device.unlockForConfiguration()
    }

    private func setUp() -> Bool {
        // Those with an ultra-wide lens change to it by themselves for something close: a card isn't sharp otherwise on newer iPhones.
        let found = [AVCaptureDevice.DeviceType.builtInTripleCamera, .builtInDualWideCamera, .builtInWideAngleCamera].lazy.compactMap { AVCaptureDevice.default($0, for: .video, position: .back) }.first
        guard let camera = found, let input = try? AVCaptureDeviceInput(device: camera) else { return false }
        guard session.canAddInput(input), session.canAddOutput(photos), session.canAddOutput(pictures) else { return false }
        session.beginConfiguration()
        // All of the sensor, 3 to 4: the live picture shows just what the photo will hold.
        if session.canSetSessionPreset(.photo) { session.sessionPreset = .photo }
        session.addInput(input)
        session.addOutput(photos)
        pictures.videoSettings = [kCVPixelBufferPixelFormatTypeKey as String: Int(kCVPixelFormatType_32BGRA)]
        pictures.alwaysDiscardsLateVideoFrames = true
        pictures.setSampleBufferDelegate(self, queue: sight)
        session.addOutput(pictures)
        // PrintJet is upright only. The pictures to look at stay lying, as the sensor gives them, and are turned while they are made small.
        if let link = photos.connection(with: .video), link.isVideoRotationAngleSupported(90) { link.videoRotationAngle = 90 }
        if let link = pictures.connection(with: .video), link.isVideoRotationAngleSupported(0) { link.videoRotationAngle = 0 }
        session.commitConfiguration()
        device = camera
        if camera.constituentDevices.contains(where: { $0.deviceType == .builtInUltraWideCamera }), let first = camera.virtualDeviceSwitchOverVideoZoomFactors.first { one = CGFloat(first.doubleValue) }
        // After the commit, which chooses the camera's format and with it could undo this.
        magnify()
        return true
    }

    private func tellBroken() { DispatchQueue.main.async { self.onBroken?() } }

    @objc private func failed(_ note: Notification) {
        let wasReset = (note.userInfo?[AVCaptureSessionErrorKey] as? AVError)?.code == .mediaServicesWereReset
        queue.async { [self] in
            // Its last word may never come now.
            shot?.fail()
            guard wanted else { return }
            if wasReset { start() } else { tellBroken() }
        }
    }

    @objc private func rests(_ note: Notification) {
        let reason = (note.userInfo?[AVCaptureSessionInterruptionReasonKey] as? NSNumber).flatMap { AVCaptureSession.InterruptionReason(rawValue: $0.intValue) }
        let other = reason != .videoDeviceNotAvailableInBackground
        DispatchQueue.main.async { self.onRest?(other) }
    }

    @objc private func goesOn(_ note: Notification) {
        queue.async { [self] in if wanted { start() } }
    }
}

extension CameraSession: AVCaptureVideoDataOutputSampleBufferDelegate {
    func captureOutput(_ output: AVCaptureOutput, didOutput sampleBuffer: CMSampleBuffer, from connection: AVCaptureConnection) {
        let now = CACurrentMediaTime()
        guard lock.withLock({ _looks }), now - last >= Self.gap, let picture = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }
        last = now
        let seen = autoreleasepool { Self.paper(in: picture) }
        DispatchQueue.main.async { self.onSeen?(seen) }
    }

    private static func paper(in picture: CVPixelBuffer) -> Corners? {
        CVPixelBufferLockBaseAddress(picture, .readOnly)
        defer { CVPixelBufferUnlockBaseAddress(picture, .readOnly) }
        guard let bytes = CVPixelBufferGetBaseAddress(picture) else { return nil }
        let width = CVPixelBufferGetWidth(picture), height = CVPixelBufferGetHeight(picture)
        return CameraPhotos.find(CameraFrame.raster(bytes, stride: CVPixelBufferGetBytesPerRow(picture), width: width, height: height, turn: width > height ? 90 : 0))
    }
}

/// One photo on its way to its file.
private final class CameraTaking: NSObject, AVCapturePhotoCaptureDelegate, @unchecked Sendable {
    private let file: URL
    private let began: @MainActor () -> Void
    private var done: (((any Error)?) -> Void)?
    private var problem: (any Error)?
    private let lock = NSLock()

    private struct Nothing: Error {}

    init(_ file: URL, began: @escaping @MainActor () -> Void, done: @escaping ((any Error)?) -> Void) {
        (self.file, self.began, self.done) = (file, began, done)
        problem = Nothing()
    }

    func photoOutput(_ output: AVCapturePhotoOutput, willCapturePhotoFor resolvedSettings: AVCaptureResolvedPhotoSettings) {
        let began = began
        Task { @MainActor in began() }
    }

    func photoOutput(_ output: AVCapturePhotoOutput, didFinishProcessingPhoto photo: AVCapturePhoto, error: (any Error)?) {
        if let error { return problem = error }
        do {
            guard let data = photo.fileDataRepresentation() else { throw Nothing() }
            try data.write(to: file)
            problem = nil
        } catch { problem = error }
    }

    /// Always the last that comes.
    func photoOutput(_ output: AVCapturePhotoOutput, didFinishCaptureFor resolvedSettings: AVCaptureResolvedPhotoSettings, error: (any Error)?) {
        end(problem ?? error)
    }

    /// The camera broke down in the middle of it.
    func fail() { end(Nothing()) }

    /// Once: whoever waits is told by the first that calls.
    private func end(_ error: (any Error)?) {
        let last = lock.withLock {
            defer { done = nil }
            return done
        }
        last?(error)
    }
}

/// The photos themselves: where the paper is, and the paper alone.
struct CameraPhotos: CameraWork {
    /// From 0 to 1 of the picture.
    static func find(_ r: ScanRaster) -> Corners? {
        (ScanImaging.picture(r).flatMap(PaperFinder.find) ?? ScanPaperFinder.find(r))?.parts(of: CGSize(width: r.width, height: r.height))
    }

    func paper(in file: URL, looks: Bool) async throws -> Corners? {
        try await aside {
            guard let small = ScanImaging.load(file, maxPixels: looks ? 1000 : 64) else { throw LibraryError("This picture can't be read.") }
            return looks ? ScanImaging.raster(small, small.width, small.height).flatMap(Self.find) : nil
        }
    }

    func straighten(_ file: URL, _ paper: Corners, to out: URL) async throws {
        try await aside {
            try autoreleasepool {
                let folder = ToolFolder.new()
                defer { try? FileManager.default.removeItem(at: folder) }
                var page = try ScanImaging.bring(file, take: false, into: folder)
                guard let size = ScanImaging.size(page.url) else { throw LibraryError("This picture can't be read.") }
                let shown = page.turn % 180 == 0 ? size : CGSize(width: size.height, height: size.width)
                page.corners = paper.on(shown).stored(page.turn, in: shown)
                guard let cut = ScanImaging.draw(ScanImaging.bare(page), edge: 4000), let data = UIImage(cgImage: cut).jpegData(compressionQuality: 0.95) else { throw LibraryError("This picture can't be read.") }
                try data.write(to: out, options: .atomic)
            }
        }
    }

    static func room() -> Int64? {
        (try? URL.temporaryDirectory.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]))?.volumeAvailableCapacityForImportantUsage
    }
}

/// The camera's live picture. The volume keys and the Camera Control take the photo.
struct CameraPicture: UIViewRepresentable {
    var camera: CameraSession
    var onKey: () -> Void

    func makeCoordinator() -> Keys { Keys() }

    func makeUIView(context: Context) -> Shown {
        let view = Shown()
        view.backgroundColor = .black
        view.preview.session = camera.session
        view.preview.videoGravity = .resizeAspectFill
        camera.layer = view.preview
        let keys = context.coordinator
        keys.press = onKey
        if #available(iOS 17.2, *) {
            view.addInteraction(AVCaptureEventInteraction { event in if event.phase == .ended { keys.press?() } })
        }
        return view
    }

    func updateUIView(_ view: Shown, context: Context) { context.coordinator.press = onKey }

    final class Keys { var press: (() -> Void)? }

    final class Shown: UIView {
        override class var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self }
        var preview: AVCaptureVideoPreviewLayer { layer as! AVCaptureVideoPreviewLayer }

        override func layoutSubviews() {
            super.layoutSubviews()
            if let link = preview.connection, link.isVideoRotationAngleSupported(90) { link.videoRotationAngle = 90 }
        }
    }
}
