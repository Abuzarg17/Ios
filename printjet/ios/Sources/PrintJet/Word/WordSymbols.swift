import Foundation

/**
 Symbol-font characters to Unicode. Word stores w:sym and Symbol/Wingdings text as the font's own
 codes (often in the private-use range U+F0xx); the iPhone has neither font, so they are printed as
 the Unicode characters they show.
 */
enum WordSymbols {

    /// Adobe Symbol encoding, 0x20-0xFE.
    private static let symbol: [UInt32: Character] = {
        var m: [UInt32: Character] = [:]
        let greekUpper = Array("ΑΒΧΔΕΦΓΗΙϑΚΛΜΝΟΠΘΡΣΤΥςΩΞΨΖ") // A..Z positions 0x41..0x5A
        for (i, c) in greekUpper.enumerated() { m[0x41 + UInt32(i)] = c }
        let greekLower = Array("αβχδεφγηιϕκλμνοπθρστυϖωξψζ") // a..z positions 0x61..0x7A
        for (i, c) in greekLower.enumerated() { m[0x61 + UInt32(i)] = c }
        let misc: [UInt32: Character] = [
            0x20: " ", 0x21: "!", 0x22: "∀", 0x23: "#", 0x24: "∃", 0x25: "%", 0x26: "&", 0x27: "∋",
            0x28: "(", 0x29: ")", 0x2A: "∗", 0x2B: "+", 0x2C: ",", 0x2D: "−", 0x2E: ".", 0x2F: "/",
            0x3A: ":", 0x3B: ";", 0x3C: "<", 0x3D: "=", 0x3E: ">", 0x3F: "?", 0x40: "≅",
            0x5B: "[", 0x5C: "∴", 0x5D: "]", 0x5E: "⊥", 0x5F: "_", 0x60: "‾",
            0x7B: "{", 0x7C: "|", 0x7D: "}", 0x7E: "∼",
            0xA0: "€", 0xA1: "ϒ", 0xA2: "′", 0xA3: "≤", 0xA4: "⁄", 0xA5: "∞", 0xA6: "ƒ", 0xA7: "♣",
            0xA8: "♦", 0xA9: "♥", 0xAA: "♠", 0xAB: "↔", 0xAC: "←", 0xAD: "↑", 0xAE: "→", 0xAF: "↓",
            0xB0: "°", 0xB1: "±", 0xB2: "″", 0xB3: "≥", 0xB4: "×", 0xB5: "∝", 0xB6: "∂", 0xB7: "•",
            0xB8: "÷", 0xB9: "≠", 0xBA: "≡", 0xBB: "≈", 0xBC: "…", 0xBD: "⏐", 0xBE: "⎯", 0xBF: "↵",
            0xC0: "ℵ", 0xC1: "ℑ", 0xC2: "ℜ", 0xC3: "℘", 0xC4: "⊗", 0xC5: "⊕", 0xC6: "∅", 0xC7: "∩",
            0xC8: "∪", 0xC9: "⊃", 0xCA: "⊇", 0xCB: "⊄", 0xCC: "⊂", 0xCD: "⊆", 0xCE: "∈", 0xCF: "∉",
            0xD0: "∠", 0xD1: "∇", 0xD2: "®", 0xD3: "©", 0xD4: "™", 0xD5: "∏", 0xD6: "√", 0xD7: "⋅",
            0xD8: "¬", 0xD9: "∧", 0xDA: "∨", 0xDB: "⇔", 0xDC: "⇐", 0xDD: "⇑", 0xDE: "⇒", 0xDF: "⇓",
            0xE0: "◊", 0xE1: "〈", 0xE2: "®", 0xE3: "©", 0xE4: "™", 0xE5: "∑", 0xE6: "⎛", 0xE7: "⎜",
            0xE8: "⎝", 0xE9: "⎡", 0xEA: "⎢", 0xEB: "⎣", 0xEC: "⎧", 0xED: "⎨", 0xEE: "⎩", 0xEF: "⎪",
            0xF1: "〉", 0xF2: "∫", 0xF3: "⌠", 0xF4: "⎮", 0xF5: "⌡", 0xF6: "⎞", 0xF7: "⎟", 0xF8: "⎠",
            0xF9: "⎤", 0xFA: "⎥", 0xFB: "⎦", 0xFC: "⎫", 0xFD: "⎬", 0xFE: "⎭",
        ]
        m.merge(misc) { _, new in new }
        for d in UInt32(0x30)...0x39 { m[d] = Character(Unicode.Scalar(d)!) }
        return m
    }()

    /// The Wingdings characters Word's bullets, check boxes and arrows use.
    private static let wingdings: [UInt32: Character] = [
        0x21: "✏", 0x22: "✂", 0x23: "✁", 0x28: "☎", 0x2A: "✉", 0x36: "⌛", 0x37: "⌨",
        0x3E: "✇", 0x3F: "✍", 0x41: "✌", 0x45: "☜", 0x46: "☞",
        0x47: "☝", 0x48: "☟", 0x4A: "☺", 0x4C: "☹", 0x4E: "☠", 0x4F: "⚐",
        0x51: "✈", 0x52: "☼", 0x54: "❄", 0x56: "✞", 0x58: "✠", 0x59: "✡", 0x5A: "☪",
        0x5B: "☯", 0x5E: "♈", 0x6C: "●", 0x6D: "❍", 0x6E: "■", 0x6F: "□", 0x70: "◻",
        0x71: "❑", 0x72: "❒", 0x73: "⬧", 0x74: "⧫", 0x75: "◆", 0x76: "❖", 0x77: "⬥",
        0x78: "⌧", 0x79: "⍓", 0x7A: "⌘", 0x7B: "❀", 0x7C: "✿", 0x7D: "❝", 0x7E: "❞",
        0x9E: "·", 0x9F: "•", 0xA0: "▪", 0xA1: "○", 0xA2: "⭕", 0xA4: "◉", 0xA5: "◎",
        0xA7: "▪", 0xA8: "◻", 0xAA: "✦", 0xAB: "★", 0xAC: "✶", 0xAD: "✴", 0xAE: "✹",
        0xB1: "⌖", 0xD5: "⌫", 0xD6: "⌦", 0xD8: "➢", 0xDF: "←", 0xE0: "→", 0xE1: "↑",
        0xE2: "↓", 0xE8: "➔", 0xEF: "⇦", 0xF0: "⇨", 0xF1: "⇧", 0xF2: "⇩", 0xFB: "✗",
        0xFC: "✓", 0xFD: "☒", 0xFE: "☑",
    ]

    private static func lower(_ font: String?) -> String? {
        font?.lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// Characters in [text] shown in symbol font [font], as Unicode; other fonts unchanged.
    static func map(_ font: String?, _ text: String) -> String {
        guard let f = lower(font) else { return text }
        let table: [UInt32: Character]
        if f == "symbol" { table = symbol } else if f.hasPrefix("wingdings") { table = wingdings } else { return text }
        var out = ""
        for u in text.unicodeScalars {
            let code = (0xF020...0xF0FF).contains(u.value) ? u.value - 0xF000 : u.value
            if let c = table[code] {
                out.append(c)
            } else if (0xF000...0xF0FF).contains(u.value) {
                out.append("•")
            } else {
                out.unicodeScalars.append(u)
            }
        }
        return out
    }

    /// Whether text in [font] needs [map] (a symbol font).
    static func isSymbolFont(_ font: String?) -> Bool {
        guard let f = lower(font) else { return false }
        return f == "symbol" || f.hasPrefix("wingdings") || f == "webdings"
    }

    /// A bullet character from a list level, readable whatever the font.
    static func bullet(_ font: String?, _ text: String) -> String {
        if isSymbolFont(font) { return map(font, text) }
        // Private-use characters without a symbol font name: Word's usual bullet.
        var out = ""
        for u in text.unicodeScalars {
            if (0xE000...0xF8FF).contains(u.value) { out.append("•") } else { out.unicodeScalars.append(u) }
        }
        return out
    }

    /// The character for a code Word stores as a number (w:sym's hex, SYMBOL fields), or nil.
    static func character(_ code: Int) -> String? {
        guard code >= 0, code <= 0xFFFF, let u = Unicode.Scalar(UInt32(code)) else { return nil }
        return String(Character(u))
    }
}
