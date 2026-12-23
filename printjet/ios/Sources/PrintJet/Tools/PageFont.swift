import CoreText
import UIKit

/**
 The fonts for text on pages: footers, watermarks, signatures and what is written on a page. All are in the
 app, under the SIL Open Font License. The raw names stand in the notes of PrintJet's PDFs, on Android too.
 */
enum PageFont: String, CaseIterable, Identifiable, Codable {
    case sans = "SANS", serif = "SERIF", mono = "MONO"
    case officeSans = "OFFICE_SANS", officeSerif = "OFFICE_SERIF"
    case greatVibes = "GREAT_VIBES", dancing = "DANCING", sacramento = "SACRAMENTO", caveat = "CAVEAT"

    var id: String { rawValue }

    var title: String {
        switch self {
        case .sans: "Sans"
        case .serif: "Serif"
        case .mono: "Typewriter"
        case .officeSans: "Office Sans"
        case .officeSerif: "Office Serif"
        case .greatVibes: "Great Vibes"
        case .dancing: "Dancing Script"
        case .sacramento: "Sacramento"
        case .caveat: "Caveat"
        }
    }

    /// Looks written by hand; these have no bold and no italic.
    var isHandwriting: Bool {
        switch self {
        case .greatVibes, .dancing, .sacramento, .caveat: true
        default: false
        }
    }

    private func file(_ bold: Bool, _ italic: Bool) -> String {
        let base = switch self {
        case .sans: "PJClassicSans"
        case .serif: "PJClassicSerif"
        case .mono: "PJClassicMono"
        case .officeSans: "PJOfficeSans"
        case .officeSerif: "PJOfficeSerif"
        case .greatVibes: "GreatVibes"
        case .dancing: "DancingScript"
        case .sacramento: "Sacramento"
        case .caveat: "Caveat"
        }
        if isHandwriting { return base + ".ttf" }
        return base + (bold && italic ? "-BoldItalic" : bold ? "-Bold" : italic ? "-Italic" : "-Regular") + ".ttf"
    }

    /// What the font lacks, iOS takes from its own fonts. From any thread.
    func font(_ size: CGFloat, bold: Bool = false, italic: Bool = false) -> UIFont {
        // A CTFont is a UIFont by another name.
        let font = Self.look(file(bold, italic)).map { CTFontCreateWithFontDescriptor($0, size, nil) as AnyObject } as? UIFont
        return font ?? .systemFont(ofSize: size, weight: bold ? .bold : .regular)
    }

    private static let lock = NSLock()
    nonisolated(unsafe) private static var loaded: [String: CTFontDescriptor] = [:]

    private static func look(_ file: String) -> CTFontDescriptor? {
        lock.lock()
        defer { lock.unlock() }
        if let known = loaded[file] { return known }
        guard let url = WordBundle.url(file), let first = (CTFontManagerCreateFontDescriptorsFromURL(url as CFURL) as? [CTFontDescriptor])?.first else { return nil }
        loaded[file] = first
        return first
    }
}
