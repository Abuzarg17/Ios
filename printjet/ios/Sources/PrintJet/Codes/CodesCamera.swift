import AVFoundation
import SwiftUI

/// A code that was read. [sure]: its kind corrects errors, so that one look can be trusted.
struct CodeSeen {
    var text: String
    var sure: Bool
}

/// The back camera, looking for codes. The session is set up, started and stopped on [queue], as
/// startRunning blocks; what is seen comes back on the main thread.
final class CodesCamera: NSObject, AVCaptureMetadataOutputObjectsDelegate, @unchecked Sendable {
    enum Problem { case none, noCamera, broken }

    let session = AVCaptureSession()
    /// Codes in one picture of the camera, with their places on the screen. On the main thread, as the others.
    var onSeen: (([(CodeSeen, CGRect)]) -> Void)?
    var onProblem: ((Problem) -> Void)?
    /// Whether there is a light to put on.
    var onLight: ((Bool) -> Void)?
    /// Where the picture shows; set and read on the main thread.
    weak var layer: AVCaptureVideoPreviewLayer?

    private let queue = DispatchQueue(label: "app.printjet.codes-camera")
    private let output = AVCaptureMetadataOutput()
    /// Used on [queue] alone, as the next two.
    private var device: AVCaptureDevice?
    private var wanted = false
    private var light = false

    static var isThere: Bool { AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .back) != nil }

    private static let square: Set<AVMetadataObject.ObjectType> = [.qr, .microQR, .dataMatrix, .aztec, .pdf417, .microPDF417]
    private static let bars: Set<AVMetadataObject.ObjectType> = [.ean8, .ean13, .upce, .code39, .code39Mod43, .code93, .code128, .codabar, .itf14, .interleaved2of5, .gs1DataBar, .gs1DataBarExpanded, .gs1DataBarLimited]

    override init() {
        super.init()
        NotificationCenter.default.addObserver(self, selector: #selector(failed), name: .AVCaptureSessionRuntimeError, object: session)
    }

    func start() {
        queue.async { [self] in
            wanted = true
            if device == nil, !setUp() { return tell(Self.isThere ? .broken : .noCamera) }
            if !session.isRunning { session.startRunning() }
            tell(session.isRunning ? .none : .broken)
            shine()
        }
    }

    func stop() {
        queue.async { [self] in
            wanted = false
            if session.isRunning { session.stopRunning() }
        }
    }

    /// The light goes out whenever the camera stops, and comes back with it.
    func shine(_ on: Bool) {
        queue.async { [self] in
            light = on
            shine()
        }
    }

    /// Looks at this place of the picture, a point on the screen: sharpness and light are measured there.
    @MainActor
    func focus(_ point: CGPoint) {
        guard let place = layer?.captureDevicePointConverted(fromLayerPoint: point) else { return }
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

    private func change(_ by: @escaping (AVCaptureDevice) -> Void) {
        queue.async { [self] in
            guard let device, (try? device.lockForConfiguration()) != nil else { return }
            by(device)
            device.unlockForConfiguration()
        }
    }

    private func shine() {
        guard let device, device.hasTorch, session.isRunning, (try? device.lockForConfiguration()) != nil else { return }
        let mode: AVCaptureDevice.TorchMode = light && device.isTorchAvailable ? .on : .off
        if device.isTorchModeSupported(mode) { device.torchMode = mode }
        device.unlockForConfiguration()
    }

    private func setUp() -> Bool {
        guard let camera = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .back), let input = try? AVCaptureDeviceInput(device: camera) else { return false }
        guard session.canAddInput(input), session.canAddOutput(output) else { return false }
        session.beginConfiguration()
        if session.canSetSessionPreset(.high) { session.sessionPreset = .high }
        session.addInput(input)
        session.addOutput(output)
        output.setMetadataObjectsDelegate(self, queue: .main)
        // Only once it belongs to the session does it know which it can.
        output.metadataObjectTypes = output.availableMetadataObjectTypes.filter { Self.square.contains($0) || Self.bars.contains($0) }
        session.commitConfiguration()
        device = camera
        // After the commit, which chooses the camera's format and with it could undo this. The large cameras of newer iPhones aren't sharp close up: enlarged, a small code can stay further away.
        if camera.minimumFocusDistance >= 120, (try? camera.lockForConfiguration()) != nil {
            camera.videoZoomFactor = min(2, camera.maxAvailableVideoZoomFactor)
            camera.unlockForConfiguration()
        }
        let has = camera.hasTorch
        DispatchQueue.main.async { self.onLight?(has) }
        return true
    }

    private func tell(_ problem: Problem) { DispatchQueue.main.async { self.onProblem?(problem) } }

    @objc private func failed(_ note: Notification) {
        queue.async { [self] in if wanted { tell(.broken) } }
    }

    func metadataOutput(_ output: AVCaptureMetadataOutput, didOutput objects: [AVMetadataObject], from connection: AVCaptureConnection) {
        let seen = objects.compactMap { object -> (CodeSeen, CGRect)? in
            guard let code = object as? AVMetadataMachineReadableCodeObject, let text = code.stringValue, let place = layer?.transformedMetadataObject(for: object)?.bounds else { return nil }
            return (CodeSeen(text: object.type == .ean13 ? CodesReader.upc(text) : text, sure: Self.square.contains(object.type)), place)
        }
        if !seen.isEmpty { onSeen?(seen) }
    }
}

/// The camera's live picture, filling its place.
struct CodesPreview: UIViewRepresentable {
    var camera: CodesCamera

    func makeUIView(context: Context) -> Shown {
        let view = Shown()
        view.backgroundColor = .black
        view.preview.session = camera.session
        view.preview.videoGravity = .resizeAspectFill
        camera.layer = view.preview
        return view
    }

    func updateUIView(_ view: Shown, context: Context) {}

    final class Shown: UIView {
        override class var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self }
        var preview: AVCaptureVideoPreviewLayer { layer as! AVCaptureVideoPreviewLayer }

        override func layoutSubviews() {
            super.layoutSubviews()
            // PrintJet is upright only.
            if let connection = preview.connection, connection.isVideoRotationAngleSupported(90) { connection.videoRotationAngle = 90 }
        }
    }
}
