import Foundation

/// A colour as the notes in PrintJet's PDFs keep it, on Android and on the iPhone: opacity, red, green and blue, 8 bits each.
struct Argb: Hashable, Codable {
    var value: UInt32

    init(_ value: UInt32) { self.value = value }

    /// Each from 0 to 1.
    init(red: Double, green: Double, blue: Double, alpha: Double = 1) {
        value = [alpha, red, green, blue].reduce(0) { $0 << 8 | UInt32((min(1, max(0, $1)) * 255).rounded()) }
    }

    /// As a whole number with a sign, which is how Android writes it.
    init(stored: Int) { value = UInt32(truncatingIfNeeded: stored) }
    var stored: Int { Int(Int32(bitPattern: value)) }

    var alpha: Double { part(24) }
    var red: Double { part(16) }
    var green: Double { part(8) }
    var blue: Double { part(0) }
    private func part(_ shift: UInt32) -> Double { Double(value >> shift & 255) / 255 }

    func opacity(_ alpha: Double) -> Argb { Argb(red: red, green: green, blue: blue, alpha: alpha) }

    /// Dark letters can be read on it; what is under a colour that is mostly see-through counts as white.
    var isLight: Bool {
        func linear(_ v: Double) -> Double { v <= 0.04045 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4) }
        return alpha < 0.5 || 0.2126 * linear(red) + 0.7152 * linear(green) + 0.0722 * linear(blue) > 0.35
    }

    static let black = Argb(0xFF00_0000), white = Argb(0xFFFF_FFFF)
}
