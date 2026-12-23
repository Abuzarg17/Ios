import SwiftUI
import UIKit

/*
 PrintJet's appearance: light, dark or whatever the iPhone is set to, and an accent colour that
 replaces PrintJet blue. Settings → Appearance chooses them (AppearanceSettings.swift); the app's
 root applies them (ThemeRoot.swift).

 This file is compiled into the app and into both extensions (xcodegen.yml), so it uses nothing
 an extension can't: no UIApplication.shared, nothing from the app's other files.

 How the accent reaches every screen: Color.brand is Color.accentColor (Components.swift), which
 SwiftUI resolves from the environment wherever it is drawn. The root sets the environment's
 accent, so changing it repaints every screen at once, without a restart and without views
 having to watch the setting themselves.
 */

/// Light, Dark, or the iPhone's own setting.
enum ThemeMode: String, CaseIterable, Identifiable {
    case system, light, dark

    var id: Self { self }

    var name: String {
        switch self {
        case .system: "System"
        case .light: "Light"
        case .dark: "Dark"
        }
    }

    /// For preferredColorScheme. System is nil, so iOS decides again; never the scheme iOS
    /// happened to have when it was chosen.
    var colorScheme: ColorScheme? {
        switch self {
        case .system: nil
        case .light: .light
        case .dark: .dark
        }
    }

    /// The same for UIKit windows: unspecified follows iOS.
    var interfaceStyle: UIUserInterfaceStyle {
        switch self {
        case .system: .unspecified
        case .light: .light
        case .dark: .dark
        }
    }
}

/// The accent colour: buttons, icons, checkmarks, links and the Print button.
enum AccentChoice: String, CaseIterable, Identifiable {
    case blue, indigo, teal, green, orange, pink, graphite

    var id: Self { self }

    var name: String {
        switch self {
        case .blue: "Blue"
        case .indigo: "Indigo"
        case .teal: "Teal"
        case .green: "Green"
        case .orange: "Orange"
        case .pink: "Pink"
        case .graphite: "Graphite"
        }
    }

    /// sRGB for light and for dark appearance. Light shades carry white text at 5:1 or more
    /// and read as text on the grouped background at 4.5:1 or more. Dark shades read as text
    /// on black and on dark cards at 4.5:1 or more and still carry a white bold label at about
    /// 3.6:1, like the system blue does. Blue's light shade is PrintJet blue (#1F5EDC), the
    /// Android app's.
    private var shades: (light: UInt32, dark: UInt32) {
        switch self {
        case .blue: (0x1F5EDC, 0x4881F5)
        case .indigo: (0x4F46E5, 0x7C75F6)
        case .teal: (0x0F766E, 0x1C958C)
        case .green: (0x157A3A, 0x2B994C)
        case .orange: (0xC2410C, 0xD46709)
        case .pink: (0xBE185D, 0xEA458D)
        case .graphite: (0x4B5563, 0x85858B)
        }
    }

    /// Light or dark shade, whichever the view is drawn in. Each choice has one such colour for
    /// the whole run: a new one on every update would look like a new tint to SwiftUI, and every
    /// screen would redraw whenever the app's root does.
    var uiColor: UIColor { Self.dynamicColors[self] ?? UIColor(themeRGB: shades.light) }

    var color: Color { Self.colors[self] ?? Color(uiColor: uiColor) }

    private static let dynamicColors: [AccentChoice: UIColor] = Dictionary(
        uniqueKeysWithValues: allCases.map { choice -> (AccentChoice, UIColor) in
            let light = UIColor(themeRGB: choice.shades.light), dark = UIColor(themeRGB: choice.shades.dark)
            return (choice, UIColor { $0.userInterfaceStyle == .dark ? dark : light })
        })

    private static let colors: [AccentChoice: Color] = dynamicColors.mapValues { Color(uiColor: $0) }

    /// The dark shade, for places that are always black, like the Dynamic Island.
    var onBlack: Color { Color(uiColor: UIColor(themeRGB: shades.dark)) }

    /// The stored choice, Blue if there is none.
    static var current: AccentChoice {
        ThemeStore.defaults.string(forKey: ThemeStore.accentKey).flatMap(AccentChoice.init(rawValue:)) ?? .blue
    }
}

/// Where the choices are kept.
enum ThemeStore {
    static let themeKey = "appearance.theme"
    static let accentKey = "appearance.accent"

    /// An App Group would let the share sheet and the Home Screen widget read the app's choice.
    /// PrintJet has none (a free Apple ID can't count on one), so today every target keeps its
    /// own defaults and the extensions use Blue. If the app and extensions ever get this group,
    /// all of them read and write it with no other change. The Live Activity doesn't need it:
    /// the app hands it the colour in its attributes (PrintActivity.swift).
    static let appGroup = "group.app.printjet.ios"

    static let defaults: UserDefaults = {
        if FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: appGroup) != nil,
           let shared = UserDefaults(suiteName: appGroup) {
            return shared
        }
        return .standard
    }()
}

extension View {
    /// [accent] for this view and everything in it: the tint of its controls, and Color.brand.
    func themeAccent(_ accent: AccentChoice) -> some View {
        tint(accent.color).accentColor(accent.color)
    }
}

private extension UIColor {
    convenience init(themeRGB rgb: UInt32) {
        self.init(red: CGFloat((rgb >> 16) & 0xFF) / 255, green: CGFloat((rgb >> 8) & 0xFF) / 255,
                  blue: CGFloat(rgb & 0xFF) / 255, alpha: 1)
    }
}
