import Foundation

/**
 A font as a PDF describes it: how far each letter moves on, and which letter it is. Whatever isn't
 certain is nil, so that text is changed only where PrintJet knows exactly what it does.
 */
final class EditPdfFont {
    struct Letter {
        /// How far it moves on, in parts of the font's size.
        var wide: Double
        var text: String?
        /// A space of one byte, which the space between words is added to.
        var isSpace: Bool
    }

    let font: PageFont
    let bold: Bool
    let italic: Bool
    /// As the PDF calls it, "TimesNewRomanPS-BoldMT".
    let name: String
    /// How thick its upright strokes are, in thousandths of its size; 0 if the PDF doesn't say.
    let stem: Double
    /// Whether the PDF says how heavy it is, if only by a real name: "LiberationSans" isn't bold, "F1" could be.
    let isTold: Bool

    private let pdf: PdfRaw
    private var known: [Int: String] = [:]
    /// Nil if the widths aren't known.
    private var wide: ((Int, String?) -> Double?)?
    /// How a string is cut into codes; nil: one byte each.
    private var codes: EditCodes?

    /// [measure]: how wide a text is in one of our own fonts, in parts of its size. Theirs are as wide as those that a PDF may name without describing them.
    init(_ dict: [String: PdfObject], _ pdf: PdfRaw, measure: @escaping (String, PageFont, _ bold: Bool, _ italic: Bool) -> Double) {
        self.pdf = pdf
        func value(_ d: [String: PdfObject], _ key: String) -> PdfObject? { d[key].map { pdf[$0].object } }
        let isWide = dict["Subtype"]?.name == "Type0", own = isWide ? pdf.list(dict["DescendantFonts"]).first?.dict ?? [:] : dict
        let about = value(own, "FontDescriptor")?.dict ?? [:], flags = value(about, "Flags")?.int ?? 0
        let full = value(dict, "BaseFont")?.name ?? "", plus = full.firstIndex(of: "+"), name = plus.map { String(full[full.index(after: $0)...]) } ?? full, low = name.lowercased()
        let font = Self.like(low, serif: flags & 2 != 0)
        let weight = value(about, "FontWeight")?.number, bold = Self.isBold(name) || Self.isBold(value(about, "FontName")?.name ?? "") || flags & 1 << 18 != 0 || (weight ?? 0) >= Double(Self.heavy.lowerBound)
        let italic = ["italic", "oblique"].contains { low.contains($0) } || flags & 64 != 0
        (self.font, self.bold, self.italic, self.name) = (font, bold, italic, name)
        stem = value(about, "StemV")?.number ?? 0
        isTold = weight != nil || bold || italic || low.replacingOccurrences(of: "font", with: "").filter(\.isLetter).count > 3

        func number(_ d: [String: PdfObject], _ key: String) -> Double? { value(d, key)?.number }
        if isWide {
            let encoding = dict["Encoding"].map { pdf[$0] }
            // Upright writing, and orders of letters that a PDF only names.
            guard let encoding, encoding.object.name == "Identity-H" || encoding.stream != nil, value(encoding.dict, "WMode")?.int ?? 0 == 0 else { return }
            guard let codes = encoding.stream == nil ? EditCodes.identity : pdf.decoded(encoding).flatMap(EditCodes.init) else { return }
            self.codes = codes
            let usual = number(own, "DW") ?? 1000, all = pdf.list(own["W"])
            var widths: [Int: Double] = [:], ranges: [(ClosedRange<Int>, Double)] = [], i = 0
            // "first [w w w]" or "first last w".
            while i + 1 < all.count, let first = all[i].int {
                if let some = all[i + 1].array {
                    for (k, w) in some.enumerated() { widths[first + k] = pdf[w].object.number }
                    i += 2
                } else {
                    guard i + 2 < all.count, let last = all[i + 1].int, last >= first, let w = all[i + 2].number else { break }
                    ranges.append((first...last, w))
                    i += 3
                }
            }
            wide = { code, _ in
                guard let id = codes.id(code) else { return nil }
                return (widths[id] ?? ranges.first { $0.0.contains(id) }?.1 ?? usual) / 1000
            }
        } else {
            names(value(dict, "Encoding"), symbols: flags & 4 != 0 && about["FontFile"] ?? about["FontFile2"] ?? about["FontFile3"] != nil)
            let widths = pdf.list(dict["Widths"]).map(\.number), first = value(dict, "FirstChar")?.int ?? 0
            // A drawn font has a measure of its own.
            let unit = dict["Subtype"]?.name == "Type3" ? pdf.list(dict["FontMatrix"]).first?.number ?? 0.001 : 0.001
            let missing = number(about, "MissingWidth") ?? 0
            if !widths.isEmpty {
                wide = { code, _ in (widths.indices.contains(code - first) ? widths[code - first] ?? missing : missing) * unit }
            } else if Self.isStandard(low) { wide = { _, text in text.map { measure($0, font, bold, italic) } } }
        }
        if let map = dict["ToUnicode"].map({ pdf[$0] }), map.stream != nil, let text = pdf.decoded(map) { read(text) }
        // Letters without a meaning.
        known = known.filter { !$1.isEmpty && !$1.unicodeScalars.contains { $0.value == 0 || $0.value == 0xFFFD || $0.properties.generalCategory == .privateUse } }
    }

    /// The letters of a string; nil if it can't be said how far one of them moves on.
    func letters(_ string: Data) -> [Letter]? {
        guard let wide else { return nil }
        var out: [Letter] = []
        guard let codes else {
            for byte in string {
                let text = known[Int(byte)]
                guard let w = wide(Int(byte), text) else { return nil }
                out.append(Letter(wide: w, text: text, isSpace: byte == 32))
            }
            return out
        }
        guard let all = codes.cut(string) else { return nil }
        for (code, long) in all {
            guard let w = wide(code, nil) else { return nil }
            out.append(Letter(wide: w, text: known[code], isSpace: long == 1 && code == 32))
        }
        return out
    }

    // MARK: - Which letters they are

    /// What the font's own order of letters is, unless what it says itself is better.
    private func names(_ encoding: PdfObject?, symbols: Bool) {
        let dict = encoding?.dict ?? [:], base = encoding?.name ?? dict["BaseEncoding"].flatMap { pdf[$0].object.name }
        let set: String.Encoding? = switch base {
        case "WinAnsiEncoding": .windowsCP1252
        case "MacRomanEncoding": .macOSRoman
        default: nil
        }
        // Without a base, a font of signs has an order that only its own file knows.
        if set != nil || !symbols {
            for code in 32...255 where code != 127 {
                if let set { known[code] = String(data: Data([UInt8(code)]), encoding: set) } else if code < 127 { known[code] = code == 39 ? "’" : code == 96 ? "‘" : String(UnicodeScalar(UInt8(code))) }
            }
            if set == .windowsCP1252 { known[160] = " " }
        }
        var at = 0
        for one in pdf.list(dict["Differences"]) {
            if let n = one.int { at = n } else if let name = one.name {
                known[at] = Self.letter(name)
                at += 1
            }
        }
    }

    /// The table from codes to letters that a PDF can bring for a font.
    private func read(_ map: Data) {
        func code(_ o: PdfObject) -> Int? { o.bytes.flatMap { $0.count <= 4 ? $0.reduce(0) { $0 << 8 | Int($1) } : nil } }
        func text(_ o: PdfObject) -> [UInt16]? { o.bytes.map { d in d.count == 1 ? [UInt16(d[d.startIndex])] : stride(from: 0, to: d.count - 1, by: 2).map { UInt16(d[d.startIndex + $0]) << 8 | UInt16(d[d.startIndex + $0 + 1]) } } }
        EditCommands(map).each { command, all in
            if command == "endbfchar" {
                for i in stride(from: 0, to: all.count - 1, by: 2) { if let c = code(all[i]), let t = text(all[i + 1]) { known[c] = String(decoding: t, as: UTF16.self) } }
            } else if command == "endbfrange" {
                for i in stride(from: 0, to: all.count - 2, by: 3) {
                    guard let from = code(all[i]), let to = code(all[i + 1]), to >= from, to - from <= 0xFFFF else { continue }
                    if let list = all[i + 2].array { for (k, one) in list.prefix(to - from + 1).enumerated() { known[from + k] = text(one).map { String(decoding: $0, as: UTF16.self) } } } else if let first = text(all[i + 2]), let last = first.last {
                        for k in 0...(to - from) where Int(last) + k <= 0xFFFF { known[from + k] = String(decoding: first.dropLast() + [last + UInt16(k)], as: UTF16.self) }
                    }
                }
            }
            return true
        }
    }

    /// "eacute", "uni00E9", "f_i", "one.alt".
    static func letter(_ name: String) -> String? {
        let name = name.split(separator: ".", maxSplits: 1, omittingEmptySubsequences: false).first.map(String.init) ?? name
        if name.contains("_") {
            let parts = name.split(separator: "_").map { letter(String($0)) }
            return parts.contains(nil) ? nil : parts.compactMap { $0 }.joined()
        }
        if let one = signs[name] { return one }
        if name.count == 1, name.first!.isASCII { return name }
        func hex(_ s: Substring) -> String? { UInt32(s, radix: 16).flatMap(UnicodeScalar.init).map { String($0) } }
        if name.hasPrefix("uni"), name.count == 7, let one = hex(name.dropFirst(3)) { return one }
        if name.hasPrefix("u"), (5...7).contains(name.count), let one = hex(name.dropFirst()) { return one }
        for (accent, mark) in accents where name.hasSuffix(accent) {
            let base = String(name.dropLast(accent.count))
            if base.count == 1 || base == "dotlessi" { return ((base == "dotlessi" ? "i" : base) + mark).precomposedStringWithCanonicalMapping }
        }
        return nil
    }

    private static let accents = ["grave": "\u{300}", "acute": "\u{301}", "circumflex": "\u{302}", "tilde": "\u{303}", "macron": "\u{304}", "breve": "\u{306}", "dotaccent": "\u{307}", "dieresis": "\u{308}", "ring": "\u{30A}", "hungarumlaut": "\u{30B}", "caron": "\u{30C}", "commaaccent": "\u{327}", "cedilla": "\u{327}", "ogonek": "\u{328}"]

    private static let signs: [String: String] = {
        let ascii = "space exclam quotedbl numbersign dollar percent ampersand quotesingle parenleft parenright asterisk plus comma hyphen period slash zero one two three four five six seven eight nine colon semicolon less equal greater question at"
        let latin = "nbspace exclamdown cent sterling currency yen brokenbar section dieresis copyright ordfeminine guillemotleft logicalnot sfthyphen registered macron degree plusminus twosuperior threesuperior acute mu paragraph periodcentered cedilla onesuperior ordmasculine guillemotright onequarter onehalf threequarters questiondown"
        var all: [String: String] = [:]
        for (first, names) in [(32, ascii), (160, latin)] { for (i, name) in names.split(separator: " ").enumerated() { all[String(name)] = String(UnicodeScalar(UInt8(first + i))) } }
        (all["nbspace"], all["sfthyphen"]) = (" ", "-")
        let more = "bracketleft [ backslash \\ bracketright ] asciicircum ^ underscore _ grave ` braceleft { bar | braceright } asciitilde ~ quoteright ’ quoteleft ‘ quotedblleft “ quotedblright ” quotedblbase „ quotesinglbase ‚ guilsinglleft ‹ guilsinglright › endash – emdash — bullet • ellipsis … dagger † daggerdbl ‡ perthousand ‰ fraction ⁄ minus − multiply × divide ÷ Euro € trademark ™ florin ƒ fi fi fl fl ff ff ffi ffi ffl ffl germandbls ß ae æ AE Æ oe œ OE Œ oslash ø Oslash Ø lslash ł Lslash Ł dotlessi ı eth ð Eth Ð thorn þ Thorn Þ dcroat đ Dcroat Đ infinity ∞ notequal ≠ lessequal ≤ greaterequal ≥ approxequal ≈ partialdiff ∂ summation ∑ product ∏ pi π integral ∫ Omega Ω Delta ∆ radical √ lozenge ◊ arrowright → arrowleft ←".split(separator: " ")
        for i in stride(from: 0, to: more.count, by: 2) { all[String(more[i])] = String(more[i + 1]) }
        return all
    }()

    // MARK: - Which font it is

    /// By its name: "Arial-BoldMT", "Lato-Heavy", "NimbusRomNo9L-Medi", "CMBX12". Fonts of any weight have theirs as a number, "SFUI-Regular_wght2BC0000" or "Inter_700wght".
    static func isBold(_ name: String) -> Bool {
        let low = name.lowercased()
        if ["bold", "black", "heavy"].contains(where: low.contains) { return true }
        // Not "DemiLight", nor "Academic" and "Akademie".
        if name.range(of: "(Demi|(?<![A-Z])DEMI|(?<![A-Za-z])demi)(?![ _-]?[Ll](ight|IGHT))", options: .regularExpression) != nil { return true }
        // Such as "-Bd", "-BdCnIt" and "-HvObl"; TeX has names of its own.
        if low.range(of: "[-_ ](sm|x|ex|ult)?(bd|blk|hv|medi)(cn|cd|ex|it|ita|ital|o|ob|obl|ou|mt|ps)*([^a-z]|$)|(^|\\+)(cm|sf|ec|la|t5)(ss)?bx", options: .regularExpression) != nil { return true }
        guard let at = low.range(of: "wght") else { return false }
        let after = low[at.upperBound...].prefix(while: \.isHexDigit), before = low[..<at.lowerBound].reversed().prefix(while: \.isNumber)
        // Apple writes it as a number of 65,536 parts, in hexadecimal digits.
        let weight = after.count > 4 ? (Int(after, radix: 16) ?? 0) >> 16 : Int(after) ?? Int(String(before.reversed())) ?? 0
        return heavy.contains(weight)
    }

    /// Weights that are bold: iOS draws its own bold text with 590.
    private static let heavy = 580...1000

    /// The font of ours that looks most like one of this name. "Roman" and "Book" only mean the normal weight in many families without serifs.
    static func like(_ name: String, serif: Bool) -> PageFont {
        func any(_ parts: String...) -> Bool { parts.contains { name.contains($0) } }
        if any("courier", "mono", "consol", "typewriter", "cmtt") { return .mono }
        if any("calibri", "carlito", "lato") { return .officeSans }
        if any("cambria", "caladea") { return .officeSerif }
        if any("sans", "helvetica", "arial", "frutiger", "univers", "avenir", "gotham", "gothic", "futura", "cmss", "verdana", "roboto", "grotesk") { return .sans }
        if any("times", "serif", "georgia", "garamond", "newroman", "palatino", "bookman", "bookantiqua", "minion", "nimbusrom", "cmr", "cmb", "cmti", "cmsl", "sfrm", "century", "tinos") { return .serif }
        return serif ? .serif : .sans
    }

    /// Fonts every program has: PDFs may leave out how wide their letters are.
    private static func isStandard(_ name: String) -> Bool {
        let family = name.prefix { $0 != "-" && $0 != "," }
        return ["helvetica", "times", "courier", "arial", "arialmt", "timesnewroman", "timesnewromanps", "timesnewromanpsmt", "couriernew", "couriernewps", "couriernewpsmt"].contains(String(family))
    }
}

/// How strings are cut into codes, and which number each has in its font.
struct EditCodes {
    private var spaces: [(long: Int, from: Int, to: Int)] = []
    private var ids: [(codes: ClosedRange<Int>, first: Int)] = []
    private var isIdentity = false

    static let identity: EditCodes = {
        var codes = EditCodes()
        (codes.spaces, codes.isIdentity) = ([(2, 0, 0xFFFF)], true)
        return codes
    }()

    private init() {}

    /// Nil if it is written in a way that isn't understood here.
    init?(_ map: Data) {
        func code(_ o: PdfObject) -> (Int, Int)? { o.bytes.flatMap { (1...4).contains($0.count) ? ($0.count, $0.reduce(0) { $0 << 8 | Int($1) }) : nil } }
        var spaces = spaces, ids = ids, odd = false
        EditCommands(map).each { command, all in
            switch command {
            case "endcodespacerange": for i in stride(from: 0, to: all.count - 1, by: 2) { if let from = code(all[i]), let to = code(all[i + 1]), from.0 == to.0 { spaces.append((from.0, from.1, to.1)) } else { odd = true } }
            case "endcidrange": for i in stride(from: 0, to: all.count - 2, by: 3) { if let from = code(all[i])?.1, let to = code(all[i + 1])?.1, to >= from, let id = all[i + 2].int { ids.append((from...to, id)) } else { odd = true } }
            case "endcidchar": for i in stride(from: 0, to: all.count - 1, by: 2) { if let c = code(all[i])?.1, let id = all[i + 1].int { ids.append((c...c, id)) } else { odd = true } }
            // It goes on in another one.
            case "usecmap": odd = true
            default: break
            }
            return !odd
        }
        guard !odd, !spaces.isEmpty else { return nil }
        (self.spaces, self.ids) = (spaces, ids)
    }

    func id(_ code: Int) -> Int? { isIdentity ? code : ids.last { $0.codes.contains(code) }.map { $0.first + code - $0.codes.lowerBound } ?? 0 }

    /// Each code with how many bytes it has.
    func cut(_ string: Data) -> [(code: Int, long: Int)]? {
        let bytes = Array(string)
        var out: [(Int, Int)] = [], at = 0
        while at < bytes.count {
            var code = 0, found = 0
            for long in 1...4 where at + long <= bytes.count {
                code = code << 8 | Int(bytes[at + long - 1])
                // Each of its bytes must be within the space.
                if spaces.contains(where: { s in s.long == long && (0..<long).allSatisfy { let k = $0 * 8; return (s.from >> k & 255...max(s.from >> k & 255, s.to >> k & 255)).contains(code >> k & 255) } }) { found = long; break }
            }
            guard found > 0 else { return nil }
            out.append((code, found))
            at += found
        }
        return out
    }
}
