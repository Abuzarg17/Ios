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

    /// How the numbers among [texts] are written; where they don't tell, as in this country. What is surest
    /// decides alone: twelve section numbers such as "1.1" mustn't make 1.25 of one "1.250 €".
    static func of<S: Sequence>(_ texts: S, locale: Locale = .current) -> ConvertNumbers where S.Element == String {
        // For the comma as the decimal sign, against it below nought: sure, likely, and what may be a date or a section.
        var votes = [0, 0, 0]
        for t in texts {
            guard let m = groups(shape, t.trimmingCharacters(in: .whitespacesAndNewlines)), case let digits = m[5],
                  // Whole dates, versions and the like have such signs, too, and tell nothing about numbers.
                  groups(withPoint, digits) != nil || groups(withComma, digits) != nil else { continue }
            let all = Array(digits), money = !m[3].isEmpty || !m[6].isEmpty, c = all.lastIndex(of: ",") ?? -1, p = all.lastIndex(of: ".") ?? -1, last = max(c, p)
            if last < 0 { continue }
            let decimals = c > p ? 1 : -1
            if c >= 0, p >= 0 { votes[0] += decimals }
            // One that comes twice parts thousands.
            else if all.filter({ $0 == all[last] }).count > 1 { votes[0] -= decimals }
            // No thousands begin with a nought, and one sign with other than three digits after it can't part them.
            else if last == 1 && all[0] == "0" || all.count - last - 1 != 3 { votes[!money && groups(inDate, digits) != nil ? 2 : 0] += decimals }
            // "1.250 €": hardly any money has three decimals.
            else if money { votes[1] -= decimals }
        }
        return ConvertNumbers(comma: votes.first { $0 != 0 }.map { $0 > 0 } ?? (locale.decimalSeparator == ","))
    }

    private static let space = #"[ \u00A0\u202F]"#
    private static let money = "[€$£¥₹₺₽]"
    private static let parting = #"'’ \u00A0\u202F"#

    private static func rule(_ pattern: String) -> NSRegularExpression { try! NSRegularExpression(pattern: #"\A(?:"# + pattern + #")\z"#) }

    private static let shape = rule(#"(\()?([-−–]?)"# + "\(space)?(\(money)?)\(space)?" + #"([-−]?)([0-9][0-9.,"# + parting + "]*?)\(space)?(%|\(money)|)" + #"(\))?"#)
    private static let withPoint = rule("([0-9]{1,3}(?:[,\(parting)][0-9]{2,3})*[,\(parting)][0-9]{3}|[0-9]+)" + #"(?:\.([0-9]{1,10}))?"#)
    private static let withComma = rule("([0-9]{1,3}(?:[.\(parting)][0-9]{3})+|[0-9]+)(?:,([0-9]{1,10}))?")

    /// "12.05" and "1.1": a price and a length, or a day of May and a section.
    private static let inDate = rule(#"(?:0?[1-9]|[12][0-9]|3[01])\.(?:0[1-9]|1[0-2]|[0-9])"#)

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
