import Foundation

/// What lengths and areas are given in.
enum MeasureUnit: String, CaseIterable {
    case mm, cm, m, ft, yd

    var title: String {
        switch self {
        case .mm: "Millimetres"
        case .cm: "Centimetres"
        case .m: "Metres"
        case .ft: "Feet"
        case .yd: "Yards"
        }
    }

    /// So many of them make a metre, and a square metre.
    private var perMetre: (Double, Double) {
        switch self {
        case .mm: (1000, 1_000_000)
        case .cm: (100, 10_000)
        case .m: (1, 1)
        case .ft: (3.2808, 10.764)
        case .yd: (1.0936133, 1.196)
        }
    }

    /// "1.23 m": what follows the last decimal is cut off, not rounded.
    func length(_ metres: Double, decimals: Int = 2, locale: Locale = .current) -> String { "\(Self.cut(metres * perMetre.0, decimals, locale)) \(rawValue)" }

    func area(_ squareMetres: Double, locale: Locale = .current) -> String { "\(Self.cut(squareMetres * perMetre.1, 2, locale)) \(rawValue)²" }

    /// "0.4 cm", for how far off a length may be: one digit that counts, rounded up, as more would say too much.
    func doubt(_ metres: Double, locale: Locale = .current) -> String {
        let value = max(metres * perMetre.0, 0.01), step = pow(10, floor(log10(value)))
        let up = (value / step - 1e-9).rounded(.up) * step
        return "\(Self.plain(up, up >= 1 ? 0 : up >= 0.0999 ? 1 : 2, locale)) \(rawValue)"
    }

    /// For someone who hasn't chosen yet.
    static func first(_ locale: Locale = .current) -> MeasureUnit {
        locale.language.languageCode?.identifier == "en" && ["US", "GB"].contains(locale.region?.identifier) ? .ft : .cm
    }

    /// A computer's 28.999999999999996 is 29.
    private static func cut(_ value: Double, _ decimals: Int, _ locale: Locale) -> String {
        let ten = pow(10, Double(decimals))
        return plain(((value + 1e-7) * ten).rounded(.down) / ten, decimals, locale)
    }

    /// With the language's decimal sign, but nothing between the thousands, which would stand there like another one.
    private static func plain(_ value: Double, _ decimals: Int, _ locale: Locale) -> String {
        String(format: "%.\(decimals)f", value).replacingOccurrences(of: ".", with: locale.decimalSeparator ?? ".")
    }

    /// What was typed as a side, with a comma or a point, in the digits of any language.
    static func number(_ typed: String) -> Double? {
        let plain = typed.trimmingCharacters(in: .whitespaces).map { c -> String in
            if let digit = c.wholeNumberValue, c.isNumber, (0...9).contains(digit) { return String(digit) }
            return c == "," || c == "٫" ? "." : String(c)
        }.joined()
        guard plain.range(of: "\\A([0-9]+\\.?[0-9]*|\\.[0-9]+)\\z", options: .regularExpression) != nil else { return nil }
        return Double(plain)
    }
}
