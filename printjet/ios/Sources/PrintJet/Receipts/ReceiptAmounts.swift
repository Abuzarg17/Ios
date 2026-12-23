import Foundation

/// Numbers as they stand on receipts. Money is a Decimal, never a Double: 0.1 + 0.2 has to be 0.3.
enum ReceiptAmounts {
    /// One number: groups set apart by spaces or apostrophes, or digits with points and commas; ".59" too, but not the point of "Rs.120".
    private static let number = try! NSRegularExpression(pattern: "(?<![\\p{L}\\d])[.,]\\d+(?![.,]?\\d)|\\d{1,3}(?:[ \u{A0}\u{202F}'’]\\d{3})+(?!\\d)(?:[.,]\\d+)?|\\d+(?:[.,]\\d+)*")

    /**
     The number in [text], whatever is written around it: "1.234,56 €", "$1,234.56", "2,00-",
     "(2.00)". Nil if there is none, or more than one ("2 x 1.50"), or a percentage. One point or
     comma before exactly three digits sets thousands apart, but not in a [quantity] ("1,250 kg"),
     nor if it is the [mark] that the receipt puts before its decimals (`markOf`).
     */
    static func parse(_ text: String, quantity: Bool = false, mark: Character? = nil) -> Decimal? {
        var plain = String.UnicodeScalarView()
        for c in text.unicodeScalars {
            if c.properties.generalCategory == .decimalNumber, let n = c.properties.numericValue { plain.append(contentsOf: String(Int(n)).unicodeScalars) } else {
                plain.append(c == "٫" ? "." : c == "٬" ? "'" : c)
            }
        }
        if plain.contains("%") || plain.contains("٪") { return nil }
        let line = String(plain) as NSString
        let found = number.matches(in: line as String, range: NSRange(location: 0, length: line.length))
        guard found.count == 1 else { return nil }
        let value = line.substring(with: found[0].range), n = Array(value.filter { digits.contains($0) || $0 == "." || $0 == "," })
        let marks = n.filter { !digits.contains($0) }, last = n.lastIndex { !digits.contains($0) }
        let decimal: Bool
        if let last {
            if Set(marks).count > 1 { decimal = true } else if marks.count > 1 { decimal = false } else if value.contains(where: { !digits.contains($0) && $0 != "." && $0 != "," }) { decimal = true } else {
                decimal = quantity || marks[0] == mark || n.count - last - 1 != 3 || last > 3 || last == 0 || n[0] == "0"
            }
        } else { decimal = false }
        let written = decimal ? "0" + String(n[..<last!].filter(digits.contains)) + "." + String(n[(last! + 1)...]) : String(n.filter(digits.contains))
        // More digits than a Decimal holds are no amount.
        guard written.count <= 30, let amount = exact(written) else { return nil }
        let before = line.substring(to: found[0].range.location), after = line.substring(from: found[0].range.location + found[0].range.length)
        let minus = before.contains { $0 == "-" || $0 == "−" } || after.hasPrefix("-") || after.hasPrefix("−") || before.contains("(") && after.contains(")")
        return minus ? -amount : amount
    }

    private static let digits = Set<Character>("0123456789")

    /// A number as programs write it, whatever the iPhone's own decimal mark is.
    static func exact(_ s: String) -> Decimal? { Decimal(string: s, locale: Locale(identifier: "en_US_POSIX")).flatMap { $0.isNaN ? nil : $0 } }

    /// Without groups or an exponent: "1234.5".
    static func written(_ n: Decimal) -> String {
        var n = n
        return NSDecimalString(&n, Locale(identifier: "en_US_POSIX"))
    }

    /// With at least [decimals] of them: "7.50".
    static func written(_ n: Decimal, decimals: Int) -> String {
        let s = written(n), own = s.split(separator: ".").dropFirst().first?.count ?? 0
        return own >= decimals ? s : s + (own == 0 && decimals > 0 ? "." : "") + String(repeating: "0", count: decimals - own)
    }

    /// Halves go away from zero, also below it.
    static func rounded(_ n: Decimal, _ decimals: Int) -> Decimal {
        var from = n.magnitude, to = Decimal()
        NSDecimalRound(&to, &from, decimals, .plain)
        return n < 0 ? -to : to
    }

    /// Money with three decimals, such as "3.500 KWD".
    static func decimals(_ currency: String) -> Int { ["BHD", "IQD", "JOD", "KWD", "LYD", "OMR", "TND"].contains(currency.uppercased()) ? 3 : 2 }

    /// What stands before the decimals in these amounts, a point or a comma; nil if none has any, or they differ.
    static func markOf(_ amounts: [String], _ currency: String) -> Character? {
        let end = "[.,]\\d{\(decimals(currency))}(?![\\d.,])"
        let all = Set(amounts.compactMap { a in a.range(of: end, options: .regularExpression).map { a[$0.lowerBound] } })
        return all.count == 1 ? all.first : nil
    }

    /// [text] with its currency behind it, unless it already says one: "12,50" becomes "12,50 EUR".
    static func withCurrency(_ text: String, _ currency: String) -> String {
        let says = text.unicodeScalars.contains { $0.properties.isAlphabetic || $0.properties.generalCategory == .currencySymbol }
        return says || text.allSatisfy(\.isWhitespace) || currency.allSatisfy(\.isWhitespace) ? text : "\(text) \(currency)"
    }
}
