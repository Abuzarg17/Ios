import AVFoundation
import AVKit
import SwiftUI
import UIKit

/**
 The guided camera for passport photos: the live picture in the preset's frame with the editor's
 guides, one hint at a time from Vision, and green guides once the face lines up. The photo is
 taken by the shutter, the volume buttons, the Camera Control, or by itself after a short
 countdown while everything stays lined up. It then goes to the editor.
 */
struct PassportCameraView: View {
    var preset: PassportPreset
    var onPhoto: (UIImage) -> Void

    @StateObject private var model: PassportCameraModel
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @State private var flash = false

    private static let green = Color(red: 58 / 255, green: 214 / 255, blue: 160 / 255)

    init(preset: PassportPreset, onPhoto: @escaping (UIImage) -> Void) {
        self.preset = preset
        self.onPhoto = onPhoto
        _model = StateObject(wrappedValue: PassportCameraModel(preset: preset))
    }

    var body: some View {
        VStack(spacing: 0) {
            topBar
            Spacer(minLength: 12)
            viewfinder
                .padding(.horizontal, 16)
            hintPill
                .padding(.top, 16)
            Spacer(minLength: 12)
            bottomBar
        }
        .background(Color.black.ignoresSafeArea())
        .environment(\.colorScheme, .dark)
        .statusBarHidden()
        .onAppear {
            model.onPhoto = { image in
                onPhoto(image)
                dismiss()
            }
            model.start()
            // Don't let the screen dim while the face is being lined up.
            UIApplication.shared.isIdleTimerDisabled = true
        }
        .onDisappear {
            model.close()
            UIApplication.shared.isIdleTimerDisabled = false
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active { model.start() } else if phase == .background { model.stop() }
        }
        .onChange(of: model.shots) { _, _ in
            flash = true
            withAnimation(.easeOut(duration: 0.35)) { flash = false }
        }
        // Lined up; each second of the countdown; the shutter.
        .sensoryFeedback(.success, trigger: model.aligned) { _, aligned in aligned }
        .sensoryFeedback(.selection, trigger: model.countdown) { _, n in n != nil }
        .sensoryFeedback(.impact(weight: .medium), trigger: model.shots)
        .alert("Camera", isPresented: Binding(get: { model.message != nil }, set: { if !$0 { model.message = nil } })) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(model.message ?? "")
        }
    }

    // MARK: - Bars

    private var topBar: some View {
        HStack(spacing: 12) {
            Button { dismiss() } label: {
                Image(systemName: "xmark").font(.body.weight(.semibold)).frame(width: 30, height: 30)
            }
            .secondaryActionStyle()
            .buttonBorderShape(.circle)
            .tint(.white)
            .accessibilityLabel("Close camera")

            // "India — 35 × 45 mm": the size, without the form's pixel note that didn't fit.
            Text(preset.label.components(separatedBy: " (").first ?? preset.label)
                .font(.footnote)
                .foregroundStyle(.white.opacity(0.8))
                .lineLimit(1)
                .minimumScaleFactor(0.8)
                .frame(maxWidth: .infinity)

            Button { model.autoCapture.toggle() } label: {
                Label("Auto", systemImage: model.autoCapture ? "timer" : "timer.slash")
                    .font(.footnote.weight(.semibold))
            }
            .secondaryActionStyle()
            .tint(model.autoCapture ? Self.green : .white)
            .accessibilityLabel("Take the photo automatically")
            .accessibilityValue(model.autoCapture ? "On" : "Off")
        }
        .padding(.horizontal, 16)
        .padding(.top, 8)
    }

    private var bottomBar: some View {
        HStack {
            Button { model.switchCamera() } label: {
                Image(systemName: "arrow.triangle.2.circlepath.camera").font(.title3).frame(width: 44, height: 44)
            }
            .secondaryActionStyle()
            .buttonBorderShape(.circle)
            .tint(.white)
            .disabled(!model.canShoot)
            .accessibilityLabel(model.front ? "Use the back camera" : "Use the front camera")
            .frame(maxWidth: .infinity)

            Button { model.capture() } label: {
                ZStack {
                    Circle().stroke(.white, lineWidth: 4).frame(width: 76, height: 76)
                    Circle().fill(model.aligned ? Self.green : .white).frame(width: 62, height: 62)
                    if model.capturing { ProgressView().tint(.black) }
                }
            }
            .buttonStyle(.plain)
            .disabled(!model.canShoot)
            .accessibilityLabel("Take photo")
            .frame(maxWidth: .infinity)

            // Balances the switch button so the shutter sits in the middle.
            Color.clear.frame(width: 44, height: 44).frame(maxWidth: .infinity)
        }
        .padding(.top, 8)
        .padding(.bottom, 16)
    }

    // MARK: - Viewfinder

    private var viewfinder: some View {
        let frame = preset.frame
        return GeometryReader { geo in
            ZStack {
                switch model.status {
                case .demo:
                    if let demo = model.demo {
                        let k = geo.size.width / frame.width
                        Color(red: 0.86, green: 0.9, blue: 0.96)
                        Image(uiImage: demo.image)
                            .resizable()
                            .frame(width: demo.image.size.width * demo.fit.scale * k, height: demo.image.size.height * demo.fit.scale * k)
                            .position(x: (demo.fit.offX + demo.image.size.width * demo.fit.scale / 2) * k,
                                      y: (demo.fit.offY + demo.image.size.height * demo.fit.scale / 2) * k)
                    }
                case .denied:
                    blocked(symbol: "camera.fill", title: "Camera access is off",
                            text: "Allow PrintJet to use the camera in Settings to take passport photos.") {
                        Button("Open Settings") {
                            if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                        }
                        .secondaryActionStyle()
                    }
                case .unavailable:
                    blocked(symbol: "camera.fill", title: "No camera", text: "This device has no camera PrintJet can use.") { EmptyView() }
                case .starting, .running:
                    CameraPreview(session: model.camera.session, version: model.configurations) { model.capture() }
                }
                if model.status == .running || model.status == .demo {
                    PassportGuides(preset: preset, highlight: model.aligned ? Self.green : nil)
                        .allowsHitTesting(false)
                }
                if let n = model.countdown {
                    Text("\(n)")
                        .font(.system(size: 88, weight: .semibold, design: .rounded).monospacedDigit())
                        .foregroundStyle(.white)
                        .shadow(color: .black.opacity(0.4), radius: 8)
                        .contentTransition(.numericText(countsDown: true))
                        .animation(.snappy, value: n)
                        .accessibilityLabel("Taking the photo in \(n)")
                }
                Color.white.opacity(flash ? 0.85 : 0).allowsHitTesting(false)
            }
            .frame(width: geo.size.width, height: geo.size.height)
            .clipped()
        }
        .aspectRatio(frame.width / frame.height, contentMode: .fit)
        .clipShape(RoundedRectangle(cornerRadius: 12))
        .overlay(RoundedRectangle(cornerRadius: 12).strokeBorder(model.aligned ? Self.green : Color.white.opacity(0.15), lineWidth: model.aligned ? 3 : 1))
        .animation(.easeOut(duration: 0.2), value: model.aligned)
    }

    @ViewBuilder
    private var hintPill: some View {
        if model.status == .running || model.status == .demo {
            Label(model.hint.text, systemImage: model.hint.symbol)
                .font(.headline)
                .foregroundStyle(model.aligned ? Self.green : .white)
                .padding(.horizontal, 18).padding(.vertical, 10)
                .background(.white.opacity(0.12), in: Capsule())
                .contentTransition(.opacity)
                .animation(.easeOut(duration: 0.15), value: model.hint)
                .accessibilityAddTraits(.updatesFrequently)
        } else {
            Text(" ").font(.headline).padding(.vertical, 10)
        }
    }

    private func blocked<Actions: View>(symbol: String, title: String, text: String, @ViewBuilder actions: () -> Actions) -> some View {
        VStack(spacing: 12) {
            Image(systemName: symbol).font(.largeTitle).foregroundStyle(.white.opacity(0.6))
            Text(title).font(.headline).foregroundStyle(.white)
            Text(text).font(.subheadline).foregroundStyle(.white.opacity(0.7)).multilineTextAlignment(.center)
            actions()
        }
        .padding(24)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Color.white.opacity(0.06))
    }
}

/// The live camera picture, filling the passport frame like the photo will. The volume buttons
/// and the Camera Control take the photo while it is on screen (iOS 17.2 and later).
private struct CameraPreview: UIViewRepresentable {
    let session: AVCaptureSession
    /// Changes when the camera is switched, to set the new connection's rotation.
    var version: Int
    var onShutter: () -> Void

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIView(context: Context) -> PreviewView {
        let view = PreviewView()
        view.previewLayer.session = session
        view.previewLayer.videoGravity = .resizeAspectFill
        view.backgroundColor = .black
        context.coordinator.onShutter = onShutter
        if #available(iOS 17.2, *) {
            let coordinator = context.coordinator
            let interaction = AVCaptureEventInteraction { event in
                if event.phase == .ended { coordinator.onShutter?() }
            }
            view.addInteraction(interaction)
        }
        return view
    }

    func updateUIView(_ view: PreviewView, context: Context) {
        context.coordinator.onShutter = onShutter
        if view.version != version {
            view.version = version
            view.setNeedsLayout()
        }
    }

    final class Coordinator {
        var onShutter: (() -> Void)?
    }

    final class PreviewView: UIView {
        override class var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self }
        var previewLayer: AVCaptureVideoPreviewLayer { layer as! AVCaptureVideoPreviewLayer }
        var version = 0

        override func layoutSubviews() {
            super.layoutSubviews()
            // Upright in the portrait-only app, whichever camera feeds it.
            if let connection = previewLayer.connection, connection.isVideoRotationAngleSupported(90) {
                connection.videoRotationAngle = 90
            }
        }
    }
}
