import SwiftUI
import UIKit

/// A window over PrintJet's own, with everything that is open there: sheets, alerts and the keyboard.
@MainActor
final class LockWindow {
    private var window: UIWindow?
    private weak var before: UIWindow?
    private let level: UIWindow.Level

    init(over other: UIWindow.Level, by more: CGFloat) { level = UIWindow.Level(rawValue: other.rawValue + more) }

    var isShowing: Bool { window != nil }

    static var scene: UIWindowScene? {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        return scenes.first { $0.activationState == .foregroundActive } ?? scenes.first
    }

    /// [takesKeys]: the keyboard goes, and what is typed comes here.
    func show(_ view: some View, takesKeys: Bool = true, in scene: UIWindowScene? = nil) {
        guard window == nil, let scene = scene ?? Self.scene else { return }
        let new = UIWindow(windowScene: scene), controller = UIHostingController(rootView: view.appTheme())
        controller.view.backgroundColor = .clear
        new.windowLevel = level
        new.rootViewController = controller
        // VoiceOver reads nothing of what is behind it.
        new.accessibilityViewIsModal = true
        window = new
        if takesKeys {
            before = scene.keyWindow
            for one in scene.windows { one.endEditing(true) }
            new.makeKeyAndVisible()
        } else { new.isHidden = false }
        UIAccessibility.post(notification: .screenChanged, argument: nil)
    }

    func hide() {
        guard let window else { return }
        let hadKeys = window.isKeyWindow
        window.isHidden = true
        window.rootViewController = nil
        self.window = nil
        if hadKeys { before?.makeKey() }
        UIAccessibility.post(notification: .screenChanged, argument: nil)
    }
}
