import SwiftUI
import UIKit

/// A window over PrintJet's own, with everything that is open there: sheets, alerts and the keyboard.
@MainActor
final class LockWindow {
    private var window: UIWindow?
    private weak var before: UIWindow?
    /// Still to be seen, but what is behind it has the keyboard and the taps again.
    private var isResting = false
    private let level: UIWindow.Level

    init(over other: UIWindow.Level, by more: CGFloat) { level = UIWindow.Level(rawValue: other.rawValue + more) }

    var isShowing: Bool { window != nil }

    static var scene: UIWindowScene? {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        return scenes.first { $0.activationState == .foregroundActive } ?? scenes.first
    }

    /// [takesKeys]: the keyboard goes, and what is typed comes here.
    func show(_ view: some View, takesKeys: Bool = true, in scene: UIWindowScene? = nil) {
        guard let scene = scene ?? Self.scene else { return }
        if let window, window.windowScene === scene {
            guard isResting else { return }
            isResting = false
            window.isUserInteractionEnabled = true
            if takesKeys { takeKeys(window, in: scene) }
            return
        }
        // iOS dropped the scene that the old one was in.
        hide()
        let new = UIWindow(windowScene: scene), controller = UIHostingController(rootView: view.appTheme())
        controller.view.backgroundColor = .clear
        new.windowLevel = level
        new.rootViewController = controller
        // VoiceOver reads nothing of what is behind it.
        new.accessibilityViewIsModal = true
        window = new
        new.isHidden = false
        if takesKeys { takeKeys(new, in: scene) }
        UIAccessibility.post(notification: .screenChanged, argument: nil)
    }

    private func takeKeys(_ window: UIWindow, in scene: UIWindowScene) {
        if scene.keyWindow !== window { before = scene.keyWindow }
        for one in scene.windows { one.endEditing(true) }
        window.makeKey()
    }

    /// Until it is hidden, or shows something again.
    func rest() {
        guard let window, !isResting else { return }
        isResting = true
        window.isUserInteractionEnabled = false
        if window.isKeyWindow { before?.makeKey() }
    }

    /// iOS dropped [scene]. True if this window was in it.
    func drop(_ scene: UIWindowScene?) -> Bool {
        guard let window, window.windowScene == nil || window.windowScene === scene else { return false }
        hide()
        return true
    }

    func hide() {
        guard let window else { return }
        let hadKeys = window.isKeyWindow
        window.isHidden = true
        window.rootViewController = nil
        self.window = nil
        isResting = false
        if hadKeys { before?.makeKey() }
        UIAccessibility.post(notification: .screenChanged, argument: nil)
    }
}
