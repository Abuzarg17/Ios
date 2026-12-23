import Foundation

/**
 Word's common fonts and the bundled fonts with the same character widths (Word/Resources, SIL Open
 Font License): PrintJet Office Sans for Calibri, PrintJet Office Serif for Cambria, PrintJet
 Classic Sans for Arial, PrintJet Classic Serif for Times New Roman and PrintJet Classic Mono for
 Courier New. They are subsets of Carlito, Caladea and Liberation 2.1.5, renamed as the licence
 asks of changed fonts (the licence files there say so). With equal widths a line ends at the same
 word as in Word, so pages break in the same places. Other fonts fall back to the iPhone's own
 sans-serif, serif or monospace, chosen from the name. The same files and table as Android's.
 */
enum WordFonts {

    private static let aliases: [String: String] = [
        "calibri": "PJOfficeSans", "calibri light": "PJOfficeSans", "carlito": "PJOfficeSans",
        "cambria": "PJOfficeSerif", "cambria math": "PJOfficeSerif", "caladea": "PJOfficeSerif",
        "arial": "PJClassicSans", "arial mt": "PJClassicSans", "helvetica": "PJClassicSans",
        "helvetica neue": "PJClassicSans", "arimo": "PJClassicSans", "liberation sans": "PJClassicSans",
        "times new roman": "PJClassicSerif", "times": "PJClassicSerif", "times new roman ps": "PJClassicSerif",
        "tinos": "PJClassicSerif", "liberation serif": "PJClassicSerif",
        "courier new": "PJClassicMono", "courier": "PJClassicMono", "cousine": "PJClassicMono",
        "liberation mono": "PJClassicMono",
    ]

    /// The family names inside the bundled files, for drawing headers and footers with them.
    static let familyNames: [String: String] = [
        "PJOfficeSans": "PrintJet Office Sans", "PJOfficeSerif": "PrintJet Office Serif",
        "PJClassicSans": "PrintJet Classic Sans", "PJClassicSerif": "PrintJet Classic Serif",
        "PJClassicMono": "PrintJet Classic Mono",
    ]

    /// Every bundled font file.
    static var allFiles: [String] {
        Set(aliases.values).sorted().flatMap { base in ["Regular", "Bold", "Italic", "BoldItalic"].map { "\(base)-\($0).ttf" } }
    }

    private static func trim(_ s: String) -> String { s.trimmingCharacters(in: .whitespacesAndNewlines) }

    /// The name to declare with @font-face when [name] has a bundled stand-in, else nil.
    static func alias(_ name: String) -> String? {
        let t = trim(name)
        return aliases[t.lowercased()] != nil ? t : nil
    }

    /// The bundled family drawing Word font [name] ("PrintJet Office Sans" for Calibri), or nil.
    static func bundledFamily(_ name: String) -> String? {
        aliases[trim(name).lowercased()].flatMap { familyNames[$0] }
    }

    /// The four files (regular, bold, italic, bold italic) standing in for [alias].
    static func files(_ alias: String) -> [String] {
        guard let base = aliases[alias.lowercased()] else { return [] }
        return ["Regular", "Bold", "Italic", "BoldItalic"].map { "\(base)-\($0).ttf" }
    }

    /// A CSS font-family list for Word font [name], safe inside a style="…" attribute.
    static func css(_ name: String) -> String {
        let bad: Set<Character> = ["\"", "'", ";", "\\", "<", ">", "&"]
        let n = String(trim(name).filter { c in !bad.contains(c) && !c.unicodeScalars.contains { $0.value < 0x20 } })
        return "'\(n)',\(generic(n))"
    }

    static func generic(_ name: String) -> String {
        let l = name.lowercased()
        if ["courier", "mono", "consolas", "console", "typewriter", "fixedsys"].contains(where: { l.contains($0) }) { return "monospace" }
        let serifs = ["times", "georgia", "garamond", "book", "serif", "cambria", "palatino", "century", "bodoni",
                      "baskerville", "minion", "constantia", "antiqua", "roman", "mincho", "ming", "song", "caslon"]
        if serifs.contains(where: { l.contains($0) }) && !l.contains("sans") { return "serif" }
        return "sans-serif"
    }

    /**
     Word's single line height as a multiple of the font size, from each font's metrics
     (ascent + descent + line gap). Line spacing "1.15" in Word is 1.15 times this.
     */
    static func lineFactor(_ name: String?) -> Double {
        guard let name else { return 1.17 }
        let l = trim(name.lowercased())
        switch aliases[l] {
        case "PJOfficeSans": return 1.2207
        case "PJOfficeSerif": return 1.1719
        case "PJClassicSans": return 1.1499
        case "PJClassicSerif": return 1.1499
        case "PJClassicMono": return 1.1328
        default:
            if l.hasPrefix("aptos") { return 1.2 }
            if l == "segoe ui" { return 1.33 }
            if l == "verdana" || l == "tahoma" { return 1.215 }
            if l == "georgia" { return 1.136 }
            return 1.17
        }
    }

    /// @font-face rules for the fonts [used], served by the page's own scheme ([origin]/f/…).
    static func faces(_ used: Set<String>, origin: String) -> String {
        var b = ""
        for name in used.sorted() {
            guard let base = aliases[name.lowercased()] else { continue }
            let family = name.replacingOccurrences(of: "\"", with: "")
            for (file, weight, style) in [("Regular", 400, "normal"), ("Bold", 700, "normal"), ("Italic", 400, "italic"), ("BoldItalic", 700, "italic")] {
                b += "@font-face{font-family:\"\(family)\";src:url(\(origin)/f/\(base)-\(file).ttf) format(\"truetype\");font-weight:\(weight);font-style:\(style);font-display:block}"
            }
        }
        return b
    }
}
