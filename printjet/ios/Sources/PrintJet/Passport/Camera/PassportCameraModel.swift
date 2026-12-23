import AVFoundation
import SwiftUI
import UIKit

/// The guided passport camera's state: permission, the live hint, the steady countdown and the
/// capture.
@MainActor
final class PassportCameraModel: ObservableObject {
    enum Status: Equatable { case starting, running, denied, unavailable, demo }

    @Published private(set) var status: Status = .starting
    @Published private(set) var hint: CameraHint = .noFace
    @Published private(set) var aligned = false
    /// 3, 2, 1 before the automatic photo; nil when not counting.
    @Published private(set) var countdown: Int?
    @Published private(set) var front = true
    @Published private(set) var capturing = false
    /// Counts photos taken, for the shutter haptic and flash.
    @Published private(set) var shots = 0
    /// Counts finished camera set-ups (start, switch), so the preview can re-orient.
    @Published private(set) var configurations = 0
    @Published var message: String?
    /// Take the photo by itself after a short countdown once everything lines up.
    @Published var autoCapture: Bool {
        didSet {
            UserDefaults.standard.set(autoCapture, forKey: Self.autoKey)
            if !autoCapture { cancelCountdown() }
        }
    }

    let preset: PassportPreset
    let camera = PassportCameraSession()
    var onPhoto: ((UIImage) -> Void)?

    private static let autoKey = "passportCameraAuto"
    private var last: CameraFace?
    private var countdownTask: Task<Void, Never>?
    /// Readings in a row that weren't ready while lined up. One stray frame is forgiven, so the
    /// guides and the haptic don't flicker with Vision's jitter.
    private var misses = 0
    private var started = false
    private var asking = false

    /// Screenshot mode: the sample portrait, fitted as the camera would see it.
    let demo: (image: UIImage, fit: PhotoFit)?

    init(preset: PassportPreset) {
        self.preset = preset
        autoCapture = UserDefaults.standard.object(forKey: Self.autoKey) as? Bool ?? true
        if DemoMode.isOn {
            let image = DemoMode.portrait()
            let fit = PhotoFit.autoFit(face: DemoMode.portraitFace, preset: preset,
                                       image: CGSize(width: image.size.width * image.scale, height: image.size.height * image.scale),
                                       frame: preset.frame)
            demo = (image, fit)
            status = .demo
            // The live check, run on the sample face where the fit puts it in the frame.
            let f = DemoMode.portraitFace, size = preset.frame
            func x(_ v: CGFloat) -> CGFloat { (v * fit.scale + fit.offX) / size.width }
            func y(_ v: CGFloat) -> CGFloat { (v * fit.scale + fit.offY) / size.height }
            let face = CameraFace(eyeX: x(f.eyeX), eyeY: y(f.eyeY), leftEyeY: y(f.lY), rightEyeY: y(f.rY), chinY: y(f.chinY), yaw: 0, pitch: 0)
            hint = CameraAlignment.hint(CameraReading(face: face, faces: 1, dark: false), preset: preset, steady: true)
            aligned = hint == .ready
            countdown = aligned ? 2 : nil
        } else {
            demo = nil
        }
        camera.frameAspect = preset.frame.width / preset.frame.height
        camera.onReading = { [weak self] in self?.handle($0) }
        camera.onPhoto = { [weak self] in self?.handlePhoto($0) }
        camera.onConfigured = { [weak self] ok in
            guard let self else { return }
            if ok {
                self.configurations += 1
                self.status = .running
                self.camera.start()
            } else {
                self.status = .unavailable
            }
        }
    }

    /// The shutter and switch buttons work (they look it in screenshot mode too).
    var canShoot: Bool { (status == .running || status == .demo) && !capturing }

    /// Whether this device has a camera at all.
    static var hasCamera: Bool { AVCaptureDevice.default(for: .video) != nil }

    // MARK: - Lifecycle

    func start() {
        guard status != .demo else { return }
        if started {
            camera.start()
            return
        }
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized:
            begin()
        case .notDetermined:
            // The permission alert makes the app inactive and active again, which calls start().
            guard !asking else { return }
            asking = true
            Task {
                let granted = await AVCaptureDevice.requestAccess(for: .video)
                asking = false
                if granted { begin() } else { status = .denied }
            }
        default:
            status = .denied
        }
    }

    private func begin() {
        started = true
        camera.configure(front: front)
    }

    func stop() {
        cancelCountdown()
        guard status != .demo else { return }
        camera.stop()
    }

    /// The camera screen has closed.
    func close() {
        cancelCountdown()
        camera.onReading = nil
        camera.onPhoto = nil
        camera.onConfigured = nil
        camera.shutdown()
    }

    func switchCamera() {
        guard status == .running, !capturing else { return }
        front.toggle()
        reset()
        camera.configure(front: front)
    }

    // MARK: - Hints

    private func handle(_ reading: CameraReading) {
        guard status == .running, !capturing else { return }
        let steady = CameraAlignment.isSteady(last, reading.face)
        last = reading.face
        let next = CameraAlignment.hint(reading, preset: preset, steady: steady)
        if next == .ready {
            misses = 0
            hint = .ready
            aligned = true
            if autoCapture, countdownTask == nil { startCountdown() }
        } else if aligned, misses < 1 {
            misses += 1
        } else {
            hint = next
            aligned = false
            cancelCountdown()
        }
    }

    private func reset() {
        last = nil
        hint = .noFace
        aligned = false
        cancelCountdown()
    }

    private func startCountdown() {
        countdownTask = Task { [weak self] in
            for n in [3, 2, 1] {
                self?.countdown = n
                try? await Task.sleep(for: .milliseconds(700))
                if Task.isCancelled { return }
            }
            guard let self else { return }
            self.countdown = nil
            self.countdownTask = nil
            if self.aligned { self.capture() }
        }
    }

    private func cancelCountdown() {
        countdownTask?.cancel()
        countdownTask = nil
        countdown = nil
        misses = 0
    }

    // MARK: - Capture

    /// The shutter button, the volume buttons, the Camera Control or the countdown.
    func capture() {
        guard status == .running, !capturing else { return }
        cancelCountdown()
        capturing = true
        shots += 1
        camera.capture()
    }

    private func handlePhoto(_ image: UIImage?) {
        capturing = false
        guard let image else {
            message = "Couldn’t take the photo. Try again."
            return
        }
        onPhoto?(image)
    }
}
