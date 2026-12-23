import Foundation

/*
 Ink and toner supplies the way a person reads them, from the printer's marker-names,
 marker-levels and marker-colors (RFC 3805, PWG 5100.13). Shared by the printer details screen,
 the Home Screen widget (Widgets/PrinterProbe.swift) and the "Check my printer" card, so they all
 name and draw inks alike. Foundation only: Tests/InkChecks runs it with plain swiftc.
 */
enum InkSupply {

    // MARK: - Names

    /// "cyan ink" -> "Cyan", "Black Cartridge" -> "Black", "Tri-color ink" -> "Tri-colour",
    /// "PGBK" -> "Pigment black". Anything else keeps its words, with a capital first letter.
    static func friendlyName(_ raw: String) -> String {
        var trimmed = raw.trimmingCharacters(in: .whitespaces)
        // Brother's "Black(BK)" and "Cyan Toner (C)": the code in brackets repeats the name.
        if let code = trimmed.range(of: #"\s*\([A-Za-z]{1,5}\)$"#, options: .regularExpression), code.lowerBound > trimmed.startIndex {
            trimmed.removeSubrange(code)
        }
        var words = trimmed.split(whereSeparator: { $0.isWhitespace || $0 == "_" }).map(String.init)
        guard !words.isEmpty else { return "Ink" }
        if let known = abbreviations[words.joined(separator: " ").lowercased()] { return known }
        // "waste ink" is a box, not an ink: keep all its words.
        if words.contains(where: { $0.lowercased().hasPrefix("waste") }) {
            let name = words.joined(separator: " ")
            return name.prefix(1).uppercased() + name.dropFirst()
        }
        // Words that only say what kind of supply it is: "black ink cartridge" is "Black".
        while words.count > 1, let last = words.last, supplyWords.contains(last.lowercased()) {
            words.removeLast()
        }
        if let known = abbreviations[words.joined(separator: " ").lowercased()] { return known }
        let name = words.map { word -> String in
            var w = word
            // "BLACK" and "TRI-COLOR" read as words; short ones (HP, CMY) stay as they are.
            if w.count > 3, w.contains(where: \.isLetter), w.allSatisfy({ $0.isLetter ? $0.isUppercase : $0 == "-" }) {
                w = w.lowercased()
            }
            // The app spells it colour.
            let lower = w.lowercased()
            if lower == "tricolor" || lower == "tricolour" { return "Tri-colour" }
            if lower.contains("color") {
                w = w.replacingOccurrences(of: "color", with: "colour")
                    .replacingOccurrences(of: "Color", with: "Colour")
                    .replacingOccurrences(of: "COLOR", with: "COLOUR")
            }
            return w
        }.joined(separator: " ")
        return name.prefix(1).uppercased() + name.dropFirst()
    }

    private static let supplyWords: Set<String> = [
        "ink", "inks", "cartridge", "cartridges", "toner", "tank", "tanks", "bottle", "bottles", "supply",
    ]

    /// Short names some Canon and Epson printers send instead of words.
    private static let abbreviations: [String: String] = [
        "k": "Black", "bk": "Black", "blk": "Black", "c": "Cyan", "m": "Magenta", "y": "Yellow",
        "pgbk": "Pigment black", "pbk": "Photo black", "pk": "Photo black", "mbk": "Matte black", "mk": "Matte black",
        "lc": "Light cyan", "lm": "Light magenta", "gy": "Grey", "cmy": "Tri-colour", "cl": "Colour",
    ]

    /// marker-colors for a supply that gave none, from its name: black ink is drawn black, in
    /// the languages printers name their inks in too ("Schwarz", "Noir", "黒").
    static func fallbackColor(name: String) -> String? {
        let n = friendlyName(name).lowercased()
        let words = n.split(whereSeparator: { !$0.isLetter }).map(String.init)
        // Latin-script words are matched at the start of a word ("noir" in "noire", not in
        // "anoir"); other scripts anywhere in the name.
        func says(_ stems: [String]) -> Bool {
            stems.contains { stem in
                stem.unicodeScalars.allSatisfy(\.isASCII) ? words.contains { $0.hasPrefix(stem) } : n.contains(stem)
            }
        }
        if n.contains("black") || says(otherBlack) { return "#000000" }
        if n.hasPrefix("light cyan") { return "#7FFFFF" }
        if n.hasPrefix("light magenta") { return "#FF7FFF" }
        if n.contains("cyan") || says(otherCyan) { return "#00FFFF" }
        if n.contains("magenta") || says(otherMagenta) { return "#FF00FF" }
        if n.contains("yellow") || says(otherYellow) { return "#FFFF00" }
        return nil
    }

    // German, French, Spanish, Italian, Portuguese, Dutch, Nordic, Polish, Russian, Japanese, Chinese.
    private static let otherBlack = ["schwarz", "noir", "negro", "negra", "nero", "nera", "preto", "preta", "zwart",
                                     "svart", "czarn", "черн", "чёрн", "黒", "黑", "ブラック"]
    private static let otherCyan = ["cian", "ciano", "циан", "シアン", "青"]
    private static let otherMagenta = ["пурпур", "マゼンタ", "品红", "洋红"]
    private static let otherYellow = ["gelb", "jaune", "amarill", "giall", "amarel", "geel", "gul", "żółt", "желт",
                                      "жёлт", "イエロー", "黄"]

    // MARK: - Levels

    /// A marker-levels value. Negative values aren't levels (RFC 3805 prtMarkerSuppliesLevel):
    /// -1 "other", -2 "unknown", -3 "some remaining".
    enum Level: Hashable {
        case percent(Int)
        /// -3: the printer knows some is left, but not how much.
        case someLeft
        /// -1, -2 or nothing sent.
        case unknown

        init(raw: Int?) {
            guard let raw else { self = .unknown; return }
            if raw >= 0 {
                self = .percent(min(raw, 100))
            } else {
                self = raw == -3 ? .someLeft : .unknown
            }
        }

        /// From PrinterMarker's level (nil for any negative value) and someLeft (-3).
        init(percent: Int?, someLeft: Bool) {
            if let percent {
                self = .percent(min(max(percent, 0), 100))
            } else {
                self = someLeft ? .someLeft : .unknown
            }
        }

        var percent: Int? {
            if case let .percent(p) = self { return p }
            return nil
        }

        /// "72%", "Some ink left", "Unknown": shown where a known level gets its bar.
        var text: String { text(.ink) }

        /// "Some toner left" for toner, "Some left" for a waste box or other part.
        func text(_ kind: Kind) -> String {
            switch self {
            case let .percent(p): return "\(p)%"
            case .someLeft: return "Some \(kind.word.map { $0 + " " } ?? "")left"
            case .unknown: return "Unknown"
            }
        }

        /// For VoiceOver: "72 percent".
        var spoken: String { spoken(.ink) }

        func spoken(_ kind: Kind) -> String {
            switch self {
            case let .percent(p): return "\(p) percent"
            case .someLeft: return "some \(kind.word.map { $0 + " " } ?? "")left"
            case .unknown: return "level unknown"
            }
        }
    }

    /// What a supply is, for the words said about it: toner isn't ink.
    enum Kind: Hashable {
        case ink, toner, other

        /// From marker-types ("ink-cartridge", "toner-cartridge", "waste-ink" …); no type is ink.
        init(type: String?) {
            guard let t = type?.lowercased(), !t.isEmpty else { self = .ink; return }
            if t.hasPrefix("waste") {
                self = .other
            } else if t.contains("toner") {
                self = .toner
            } else {
                self = t.contains("ink") ? .ink : .other
            }
        }

        /// "ink", "toner", or nothing for a waste box or other part.
        var word: String? {
            switch self {
            case .ink: return "ink"
            case .toner: return "toner"
            case .other: return nil
            }
        }
    }

    /// The supply as VoiceOver names it: "Black ink", "Black toner", "Waste ink box", and "Ink"
    /// for a supply only called ink (not "Ink ink").
    static func spokenName(_ raw: String, kind: Kind) -> String {
        let name = friendlyName(raw)
        guard let word = kind.word else { return name }
        let words = name.lowercased().split(whereSeparator: { !$0.isLetter })
        return words.contains { $0 == word || $0 == word + "s" } ? name : "\(name) \(word)"
    }

    /// Ink and toner, not waste boxes or other parts. A supply with no type counts as ink.
    static func isInk(type: String?) -> Bool {
        guard let t = type?.lowercased(), !t.isEmpty else { return true }
        return (t.contains("ink") || t.contains("toner")) && !t.hasPrefix("waste")
    }

    /**
     The widget's inks, from the marker-* values as the printer sent them (each list may be
     shorter than marker-names): ink and toner only, friendly names, the level capped at 100 and
     -2 (unknown) when missing, negative levels kept, "low" by marker-low-levels or 10%, and
     whether it is ink or toner. [printer]: its names, so an ink-tank printer's "all full" is
     unknown (isFalseFull).
     */
    static func widgetSupplies(printer: [String?], names: [String], levels: [Int], colors: [String], types: [String],
                               lows: [Int]) -> [(name: String, level: Int, color: String?, isLow: Bool, kind: Kind)] {
        let falseFull = isFalseFull(printer: printer, supplies: names.indices.map { i in
            (Level(raw: i < levels.count ? levels[i] : nil), i < types.count ? types[i] : nil)
        })
        return names.indices.compactMap { i in
            let type = i < types.count ? types[i] : nil
            guard isInk(type: type) else { return nil }
            var level = i < levels.count ? min(levels[i], 100) : -2
            if falseFull, level >= 0 { level = -2 }
            let lowMark = i < lows.count && lows[i] >= 0 ? lows[i] : 10
            return (friendlyName(names[i]), level, i < colors.count ? colors[i] : nil, level >= 0 && level <= lowMark,
                    Kind(type: type))
        }
    }

    // MARK: - Ink-tank printers

    /*
     Refillable ink-tank printers mostly can't measure their ink: they report every tank full (or
     no level at all) until someone resets it, so their levels say nothing. Only the well-known
     families, by the names they give over Bonjour (ty) and IPP (printer-make-and-model):
     */
    private static let inkTankPatterns = [
        // HP Smart Tank, HP Ink Tank, HP DeskJet GT.
        #"\bsmart ?tank\b"#, #"\bhp ink ?tank\b"#, #"\bdeskjet gt\b"#,
        // Epson EcoTank: the name, or ET-2850, ET-M1170, ST-C2100, L3250, M2140.
        #"\beco ?tank\b"#, #"\bepson\b.*\b(et|st)-[cm]?\d{3,5}\b"#, #"\bepson [lm]\d{3,5}\b"#,
        // Canon MegaTank: the name, or G3010, PIXMA G3270, GM2050, MAXIFY GX6050.
        #"\bmega ?tank\b"#, #"\bcanon (pixma |maxify )?g[mx]?\d{3,4}\b"#,
        // Brother InkBenefit Tank: the name, or DCP-T720DW, MFC-T930DW, HL-T4000DW.
        #"\bink ?benefit\b"#, #"\b(dcp|mfc|hl)-t\d{3,4}"#,
    ]

    /// True when any of [names] (the printer's name and model, as Bonjour and IPP give them)
    /// is a known ink-tank family.
    static func isInkTankPrinter(_ names: [String?]) -> Bool {
        // CUPS-style queue names write spaces as underscores: "HP_Smart_Tank_580".
        names.compactMap { $0?.lowercased().replacingOccurrences(of: "_", with: " ") }.contains { name in
            inkTankPatterns.contains { name.range(of: $0, options: .regularExpression) != nil }
        }
    }

    /// True for an ink-tank printer that reports every ink full: it says so whatever is in the
    /// tanks, so that 100% is not a level. Levels that differ from full mean it does measure or
    /// estimate its ink. Toner never counts.
    static func isFalseFull(printer names: [String?], supplies: [(level: Level, type: String?)]) -> Bool {
        if supplies.contains(where: { $0.type?.lowercased().contains("toner") == true }) { return false }
        let inks = supplies.filter { isInk(type: $0.type) }.map(\.level)
        return inks.contains(.percent(100)) && inks.allSatisfy { $0.percent == nil || $0.percent == 100 } && isInkTankPrinter(names)
    }

    /**
     The note shown under an ink-tank printer's inks when none has a level to show. Nil for other
     printers, toner, and levels that actually change (some ink tanks estimate from what was printed).
     */
    static func inkTankNote(printer names: [String?], supplies: [(level: Level, type: String?)]) -> String? {
        if supplies.contains(where: { $0.type?.lowercased().contains("toner") == true }) { return nil }
        let inks = supplies.filter { isInk(type: $0.type) }.map(\.level)
        guard !inks.isEmpty, inks.allSatisfy({ $0.percent == nil }), isInkTankPrinter(names) else { return nil }
        return "Ink-tank printers like this one usually can't measure their ink, so no percentage is shown. Check the ink windows on the printer."
    }

    // MARK: - Colours

    /**
     One supply's marker-colors value as separate colours: "#00FFFF#FF00FF#FFFF00" (a three-colour
     cartridge) is three. A value with no colour in it ("none", nothing sent) gives the colour of
     the name instead (fallbackColor), or none. The widget keeps the value as the printer sent it.
     */
    static func colors(_ markerColor: String?, name: String) -> [String] {
        let split: [String] = (markerColor ?? "").split(separator: "#").map { "#" + String($0) }.filter { rgb($0) != nil }
        if !split.isEmpty { return split }
        return fallbackColor(name: name).map { [$0] } ?? []
    }

    /// "#RRGGBB" as 0...1 components; nil for "none" or anything else.
    static func rgb(_ hex: String?) -> (r: Double, g: Double, b: Double)? {
        guard let hex = hex?.trimmingCharacters(in: .whitespaces), hex.hasPrefix("#") else { return nil }
        let digits = hex.dropFirst()
        guard digits.count == 6, digits.allSatisfy(\.isHexDigit), let v = UInt32(digits, radix: 16) else { return nil }
        return (Double(v >> 16 & 0xFF) / 255, Double(v >> 8 & 0xFF) / 255, Double(v & 0xFF) / 255)
    }

    /// WCAG relative luminance, 0 (black) to 1 (white).
    static func luminance(_ hex: String?) -> Double? {
        guard let c = rgb(hex) else { return nil }
        func linear(_ v: Double) -> Double { v <= 0.03928 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4) }
        return 0.2126 * linear(c.r) + 0.7152 * linear(c.g) + 0.0722 * linear(c.b)
    }

    /// WCAG contrast ratio between two luminances, 1 to 21.
    static func contrast(_ a: Double, _ b: Double) -> Double {
        (max(a, b) + 0.05) / (min(a, b) + 0.05)
    }

    /// The cards ink is drawn on: white in light mode, iOS's dark grouped cell (#1C1C1E) in dark.
    static let lightCard = 1.0
    static let darkCard = luminance("#1C1C1E") ?? 0.0117

    /**
     An ink that stands out from the light or the dark card by less than 3:1 (WCAG's minimum for
     graphics) gets a hairline round its dot and bar: black and dark blue on dark, white, yellow,
     cyan, light magenta, orange and light grey on white. Magenta, red and mid grey stand out on
     both and keep their plain colour.
     */
    static func needsOutline(_ hex: String?) -> Bool {
        guard let l = luminance(hex) else { return false }
        return contrast(l, lightCard) < 3 || contrast(l, darkCard) < 3
    }
}
