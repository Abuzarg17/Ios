import Foundation

/// A cell of a sheet: text, or a [number] with the [format] it is shown in, so that it looks as it did.
struct ConvertCell: Equatable {
    var text: String
    var bold = false
    var number: Double?
    var format: String?
}

/**
 Tells numbers from text. "1.234" is one thousand in one country and little more than one in another:
 [comma] says what this document does.
 */
struct ConvertNumbers {
    /// Whether a comma parts the whole from its fraction.
    let comma: Bool

    func cell(_ text: String, bold: Bool = false) -> ConvertCell {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        let none = ConvertCell(text: t, bold: bold)
        // Its groups: bracket, minus, currency, minus again, digits, per cent or currency, bracket.
        guard let m = Self.groups(Self.shape, t), let parts = Self.groups(comma ? Self.withComma : Self.withPoint, m[5]) else { return none }
        let before = m[3], after = m[6]
        if m[1].isEmpty != m[7].isEmpty || !before.isEmpty && !after.isEmpty { return none }
        let money = !before.isEmpty ? before : after == "%" ? "" : after
        let whole = parts[1], fraction = parts[2]
        let plain = whole.filter { $0.isASCII && $0.isNumber }
        let grouped = plain.count != whole.count
        // 007 and 0123 are names, and long rows of digits are phone or account numbers.
        if plain.count > 1 && plain.first == "0" || !grouped && fraction.isEmpty && plain.count > 9 || plain.count > 15 { return none }
        // "12 345" could be a phone number.
        if fraction.isEmpty, money.isEmpty, whole.contains(where: \.isWhitespace) { return none }
        let percent = after == "%", bracket = !m[1].isEmpty
        guard var value = Double("\(plain).\(fraction.isEmpty ? "0" : fraction)") else { return none }
        if percent { value /= 100 }
        if bracket || !m[2].isEmpty || !m[4].isEmpty { value = -value }
        let number = (grouped ? "#,##0" : "0") + (fraction.isEmpty ? "" : "." + String(repeating: "0", count: fraction.count))
        let shown = if percent { t.contains(where: \.isWhitespace) ? number + "\\ %" : number + "%" }
            else if !before.isEmpty { "\"\(money)\"\(number)" }
            else if !money.isEmpty { "\(number)\\ \"\(money)\"" }
            else { number }
        return ConvertCell(text: t, bold: bold, number: value, format: bracket ? "\(shown);(\(shown))" : shown)
    }

    /// How the numbers among [texts] are written; where they don't tell, as in this country.
    static func of<S: Sequence>(_ texts: S, locale: Locale = .current) -> ConvertNumbers where S.Element == String {
        var comma = 0
        for t in texts {
            guard let digits = groups(shape, t.trimmingCharacters(in: .whitespacesAndNewlines))?[5] else { continue }
            let all = Array(digits)
            let c = all.lastIndex(of: ","), p = all.lastIndex(of: ".")
            if let c, let p { comma += c > p ? 1 : -1 }
            // One sign with other than three digits after it can't part thousands.
            else if let c, all.count - c - 1 != 3 { comma += 1 } else if let p, all.count - p - 1 != 3 { comma -= 1 }
        }
        return ConvertNumbers(comma: comma == 0 ? locale.decimalSeparator == "," : comma > 0)
    }

    private static let space = #"[ \u00A0\u202F]"#
    private static let money = "[€$£¥₹₺₽]"
    private static let parting = #"'’ \u00A0\u202F"#

    private static func rule(_ pattern: String) -> NSRegularExpression { try! NSRegularExpression(pattern: #"\A(?:"# + pattern + #")\z"#) }

    private static let shape = rule(#"(\()?([-−–]?)"# + "\(space)?(\(money)?)\(space)?" + #"([-−]?)([0-9][0-9.,"# + parting + "]*?)\(space)?(%|\(money)|)" + #"(\))?"#)
    private static let withPoint = rule("([0-9]{1,3}(?:[,\(parting)][0-9]{2,3})*[,\(parting)][0-9]{3}|[0-9]+)" + #"(?:\.([0-9]{1,10}))?"#)
    private static let withComma = rule("([0-9]{1,3}(?:[.\(parting)][0-9]{3})+|[0-9]+)(?:,([0-9]{1,10}))?")

    /// The groups of a match with the whole of [s]; what isn't in it is "".
    private static func groups(_ rule: NSRegularExpression, _ s: String) -> [String]? {
        // No number is longer, and most texts end here.
        guard s.utf16.count < 60 else { return nil }
        let all = s as NSString
        return rule.firstMatch(in: s, range: NSRange(location: 0, length: all.length)).map { m in
            (0..<m.numberOfRanges).map { m.range(at: $0).location == NSNotFound ? "" : all.substring(with: m.range(at: $0)) }
        }
    }
}

/// What goes into the sheet of a page: tables as cells, every other line as a row of its own in column A.
enum ConvertSheets {
    static func of(_ pages: [ConvertWords], locale: Locale = .current) -> [[[ConvertCell]]] {
        let parts = pages.map(ConvertLayout.parts)
        let numbers = ConvertNumbers.of(parts.joined().flatMap { p -> [String] in
            guard case .table(let rows) = p else { return [] }
            return rows.flatMap { $0.map(text) }
        }, locale: locale)
        return parts.map { page in
            page.flatMap { p -> [[ConvertCell]] in
                switch p {
                case .lines(let rows): rows.map { r in [ConvertCell(text: r.pieces.map(\.text).joined(separator: "  "), bold: r.pieces.allSatisfy { $0.words.allSatisfy(\.bold) })] }
                case .table(let rows): rows.map { r in r.map { c in numbers.cell(text(c), bold: !c.isEmpty && c.allSatisfy(\.bold)) } }
                }
            }
        }
    }

    /// The same for sheets the AI read: every cell as it is written.
    static func of(texts pages: [[[String]]], locale: Locale = .current) -> [[[ConvertCell]]] {
        let numbers = ConvertNumbers.of(pages.joined().filter { $0.count > 1 }.joined(), locale: locale)
        return pages.map { rows in rows.map { r in r.map { r.count > 1 ? numbers.cell($0) : ConvertCell(text: $0) } } }
    }

    private static func text(_ words: [ConvertWord]) -> String { words.map(\.text).joined(separator: " ") }
}
