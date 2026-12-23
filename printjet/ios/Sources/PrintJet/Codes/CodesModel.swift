import AVFoundation
import SwiftUI

/// QR codes and bar codes, read with the camera or from a picture. Nothing of them is kept.
@MainActor
final class CodesModel: ObservableObject {
    /// What the code says that was read last, until [again]. While there is one, no other is read.
    @Published private(set) var code: String?
    /// Counts the codes, for the haptic.
    @Published private(set) var hits = 0
    @Published private(set) var light = false
    /// The camera has a light.
    @Published private(set) var hasLight = false
    @Published private(set) var problem = CodesCamera.Problem.none
    @Published private(set) var allowed: Bool?
    @Published var note: String?

    let camera = CodesCamera()
    let job = ToolJob()
    /// Where codes count, on the screen.
    var frame = CGRect.zero
    private var watch = CodeWatch()
    /// The tool is in front, and the camera looks.
    private var looking = false
    private var left = false

    init() {
        camera.onSeen = { [weak self] seen in MainActor.assumeIsolated { self?.saw(seen) } }
        camera.onProblem = { [weak self] problem in MainActor.assumeIsolated { self?.problem = problem } }
        camera.onLight = { [weak self] has in MainActor.assumeIsolated { self?.hasLight = has } }
    }

    // MARK: - The camera

    /// Asks once; an answer given in Settings meanwhile counts too.
    func ask() async {
        guard CodesCamera.isThere else { return problem = .noCamera }
        let now = AVCaptureDevice.authorizationStatus(for: .video)
        if now == .notDetermined { allowed = await AVCaptureDevice.requestAccess(for: .video) } else { allowed = now == .authorized }
    }

    /// Whether the camera looks: only while the tool is in front, with nothing over it.
    func look(_ on: Bool) {
        let on = on && !left && allowed == true
        guard on != looking else { return }
        looking = on
        watch.forget()
        if on { camera.start() } else {
            shine(false)
            camera.stop()
        }
    }

    func tryAgain() {
        problem = .none
        camera.start()
    }

    func shine(_ on: Bool) {
        light = on
        camera.shine(on)
    }

    private func saw(_ seen: [(CodeSeen, CGRect)]) {
        // What the camera sent before it was off is thrown away.
        guard looking, !left, code == nil, !job.isBusy, let first = seen.first(where: { CodeFrame.holds(frame, $0.1) })?.0 else { return }
        if let text = watch.sees(first.text, sure: first.sure) { show(text) }
    }

    func show(_ text: String) {
        note = nil
        code = text
        hits += 1
    }

    /// Puts the code away; the camera reads again.
    func again() {
        code = nil
        watch.forget()
    }

    // MARK: - Pictures

    /// Reads the first code in these pictures.
    func open(_ files: [ToolFile]) {
        guard !files.isEmpty, !job.isBusy else { return }
        again()
        note = nil
        job.run("Reading the picture") { [weak self] in
            // Copies made for this tool go; documents of My files stay.
            defer { for file in files where file.doc == nil { try? FileManager.default.removeItem(at: file.url) } }
            var unread = 0
            for file in files {
                do {
                    if let text = try await aside({ try CodesReader.read(file.url) }) {
                        guard let self, !left else { return }
                        return show(text)
                    }
                } catch is CancellationError { throw CancellationError() } catch { unread += 1 }
            }
            self?.note = unread == files.count ? (unread == 1 ? "This picture can't be read." : "These pictures can't be read.")
                : files.count == 1 ? "No code was found in this picture. Try a sharper one, or crop it to the code." : "No code was found in these pictures."
        }
    }

    /// The tool is closed: nothing counts any more.
    func leave() {
        look(false)
        left = true
        job.stop()
        again()
    }

    deinit { camera.stop() }
}
