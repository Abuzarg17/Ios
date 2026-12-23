import Foundation

/**
 A line's letters from left to right as they are seen. Programs that read PDFs expect Arabic and Hebrew
 like that and turn it round: in the order of reading it would come out backwards.

 These are the rules of Unicode (UAX #9) for one line without signs that steer the direction.
 */
enum TextBidi {
    private enum Kind { case left, right, arabic, number, arabicNumber, sign, unit, comma, mark, neutral }

    static func seen(_ line: String) -> String {
        let letters = Array(line.unicodeScalars)
        let was = letters.map(kind)
        guard was.contains(where: { $0 == .right || $0 == .arabic || $0 == .arabicNumber }) else { return line }
        // The first letter with a direction decides for the line.
        let base = was.first { [.left, .right, .arabic].contains($0) }.map { $0 == .left ? 0 : 1 } ?? 0
        let outer: Kind = base == 0 ? .left : .right
        var kinds = was
        let all = kinds.indices

        // Marks go with their letter; a number after Arabic letters is an Arabic one (W1 to W3).
        for i in all where kinds[i] == .mark { kinds[i] = i == 0 ? outer : kinds[i - 1] }
        var strong = outer
        for i in all {
            switch kinds[i] {
            case .left, .right, .arabic: strong = kinds[i]
            case .number where strong == .arabic: kinds[i] = .arabicNumber
            default: break
            }
        }
        for i in all where kinds[i] == .arabic { kinds[i] = .right }
        // One sign between two numbers, and units beside one, belong to them (W4 to W6).
        for i in all.dropFirst().dropLast() where kinds[i - 1] == kinds[i + 1] {
            if kinds[i - 1] == .number, kinds[i] == .sign || kinds[i] == .comma { kinds[i] = .number }
            if kinds[i - 1] == .arabicNumber, kinds[i] == .comma { kinds[i] = .arabicNumber }
        }
        for run in runs(kinds) where kinds[run.lowerBound] == .unit {
            let beside = run.lowerBound > 0 && kinds[run.lowerBound - 1] == .number || run.upperBound < kinds.count && kinds[run.upperBound] == .number
            if beside { for i in run { kinds[i] = .number } }
        }
        for i in all where [.sign, .unit, .comma].contains(kinds[i]) { kinds[i] = .neutral }
        // Latin digits after Latin letters go with them (W7).
        strong = outer
        for i in all {
            if kinds[i] == .left || kinds[i] == .right { strong = kinds[i] }
            if kinds[i] == .number, strong == .left { kinds[i] = .left }
        }
        // Between two of one direction, spaces and signs have it too; else that of the line (N1, N2).
        func way(_ k: Kind) -> Kind { k == .left ? .left : .right }
        for run in runs(kinds) where kinds[run.lowerBound] == .neutral {
            let before = run.lowerBound == 0 ? outer : way(kinds[run.lowerBound - 1]), after = run.upperBound == kinds.count ? outer : way(kinds[run.upperBound])
            for i in run { kinds[i] = before == after ? before : outer }
        }
        // How deep each letter lies: odd runs from right to left (I1, I2).
        let deep = kinds.map { k in
            switch k {
            case .right: 1
            case .left: base == 0 ? 0 : 2
            default: 2
            }
        }
        // From the deepest on, every run is turned round; what is seen from the other side is mirrored (L2 to L4).
        var order = Array(all)
        for level in stride(from: deep.max() ?? 0, through: 1, by: -1) {
            var i = 0
            while i < order.count {
                guard deep[order[i]] >= level else { i += 1; continue }
                var end = i
                while end < order.count, deep[order[end]] >= level { end += 1 }
                order[i..<end].reverse()
                i = end
            }
        }
        return String(String.UnicodeScalarView(order.map { deep[$0] % 2 == 1 ? mirrors[letters[$0]] ?? letters[$0] : letters[$0] }))
    }

    /// Neighbours of one kind.
    private static func runs(_ kinds: [Kind]) -> [Range<Int>] {
        var out: [Range<Int>] = [], from = 0
        for i in kinds.indices.dropFirst() where kinds[i] != kinds[from] {
            out.append(from..<i)
            from = i
        }
        return kinds.isEmpty ? [] : out + [from..<kinds.count]
    }

    private static let mirrors: [Unicode.Scalar: Unicode.Scalar] = {
        let pairs: [Unicode.Scalar] = Array("()[]{}<>«»‹›≤≥⟨⟩⟪⟫⁅⁆⦅⦆【】「」『』〈〉《》〔〕（）［］｛｝".unicodeScalars)
        var other: [Unicode.Scalar: Unicode.Scalar] = [:]
        for i in stride(from: 0, to: pairs.count, by: 2) { (other[pairs[i]], other[pairs[i + 1]]) = (pairs[i + 1], pairs[i]) }
        return other
    }()

    private static func kind(_ u: Unicode.Scalar) -> Kind {
        let category = u.properties.generalCategory
        if category == .nonspacingMark || category == .enclosingMark { return .mark }
        switch u.value {
        case 0x30...0x39, 0x06F0...0x06F9, 0xB2, 0xB3, 0xB9, 0x2070...0x2079, 0x2080...0x2089: return .number
        case 0x0660...0x0669, 0x066B, 0x066C, 0x0600...0x0605: return .arabicNumber
        case 0x2B, 0x2D, 0x2212: return .sign
        case 0x23...0x25, 0xA2...0xA5, 0xB0, 0xB1, 0x066A, 0x2030...0x2034, 0x20A0...0x20CF: return .unit
        case 0x2C, 0x2E, 0x2F, 0x3A, 0xA0, 0x060C, 0x202F, 0x2044: return .comma
        case 0x0590...0x05FF, 0x07C0...0x085F, 0xFB1D...0xFB4F, 0x200F: return .right
        case 0x0606...0x060F: return .neutral
        case 0x0610...0x07BF, 0x0860...0x08FF, 0xFB50...0xFDFF, 0xFE70...0xFEFF: return .arabic
        default: break
        }
        switch category {
        case .uppercaseLetter, .lowercaseLetter, .titlecaseLetter, .modifierLetter, .otherLetter, .spacingMark, .letterNumber, .decimalNumber: return .left
        default: return .neutral
        }
    }
}
