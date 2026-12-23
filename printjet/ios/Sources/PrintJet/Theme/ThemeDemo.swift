import Foundation

/**
 Screenshot mode for the appearance settings (DemoMode.swift, ios-screens.yml).

 Every screenshot starts from the default look, System and Blue, whatever an earlier one stored.
 These ones then change it while the screen is up, the way Settings does, so the picture also
 shows that everything on screen (and a sheet or cover already open) follows at once:
 - `settings-appearance`: the Settings tab, from Dark and Blue to System and Teal. Shot in light
   mode, it must come out light: System hands light and dark back to iOS.
 - `<screen>-accent`: that screen (`home-accent` is Home), from Blue to Green.
 - `<screen>-accent-dark`: that screen (`document-accent-dark` is the print screen), from System
   and Blue to Dark and Orange.
 */
enum ThemeDemo {
    /// The screen DemoMode opens for [name].
    static func baseScreen(_ name: String) -> String {
        if name == "settings-appearance" { return "settings" }
        for suffix in ["-accent-dark", "-accent"] where name.hasSuffix(suffix) {
            return String(name.dropLast(suffix.count))
        }
        return name
    }

    typealias Look = (theme: ThemeMode, accent: AccentChoice)

    /// When the look changes: after the screen and any sheet or cover on it are up (the print
    /// screen's cover and the web sheet take about 2 s, Passport scrolls to its controls at about
    /// 3 s), so the picture shows them following a change, not drawn after it. Still well before
    /// the workflow's screenshot (6 s or more after launch).
    static let changeDelay: TimeInterval = 4

    /// Stores the screenshot's starting look before anything is drawn, and changes it once the
    /// screen is up. Nothing outside screenshot mode.
    static func prepare() {
        let args = ProcessInfo.processInfo.arguments
        guard let i = args.firstIndex(of: "-PJScreen"), i + 1 < args.count else { return }
        let name = args[i + 1]
        let start: Look = name == "settings-appearance" ? (.dark, .blue) : (.system, .blue)
        let end: Look?
        if name == "settings-appearance" {
            end = (.system, .teal)
        } else if name.hasSuffix("-accent-dark") {
            end = (.dark, .orange)
        } else if name.hasSuffix("-accent") {
            end = (.system, .green)
        } else {
            end = nil
        }
        store(start)
        if let end {
            DispatchQueue.main.asyncAfter(deadline: .now() + changeDelay) { store(end) }
        }
    }

    private static func store(_ look: Look) {
        ThemeStore.defaults.set(look.theme.rawValue, forKey: ThemeStore.themeKey)
        ThemeStore.defaults.set(look.accent.rawValue, forKey: ThemeStore.accentKey)
    }
}
