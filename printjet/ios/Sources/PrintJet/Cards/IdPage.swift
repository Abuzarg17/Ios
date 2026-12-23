import Foundation

/// What is scanned, with its real size in inches as it lies there: a card on its long side, a passport open and upright.
enum IdType: String, CaseIterable, Identifiable {
    case card, passport

    var id: String { rawValue }
    var label: String { self == .card ? "ID card" : "Passport" }
    var width: Double { self == .card ? 3.34 : 4.9 }
    var height: Double { self == .card ? 2.08 : 6.9 }
    /// Of its rounded corners.
    var radius: Double { self == .card ? 0.09 : 0.079 }
    /// Its long edge for its short one.
    var shape: Double { max(width, height) / min(width, height) }
}

/// The page it goes on, in inches; [original] is the card itself, without a white page around it.
enum IdPaper: String, CaseIterable, Identifiable {
    case original, a4, letter, legal

    var id: String { rawValue }
    var label: String {
        switch self {
        case .original: "Original"
        case .a4: "A4"
        case .letter: "Letter"
        case .legal: "Legal"
        }
    }

    fileprivate var size: (width: Double, height: Double) {
        switch self {
        case .original: (0, 0)
        case .a4: (8.27, 11.69)
        case .letter: (8.5, 11)
        case .legal: (8.5, 14.02)
        }
    }
}

/// A page and where each side of the card is on it, in inches from the left upper corner.
struct IdLayout: Equatable {
    var width: Double
    var height: Double
    var places: [CGRect]

    /// The dots for each inch of what is put on a page.
    static let dpi = 300.0
    /// Between two sides, as a part of the page's height.
    private static let gap = 0.08

    init(width: Double, height: Double, places: [CGRect]) { (self.width, self.height, self.places) = (width, height, places) }

    /**
     Where the sides go: at real size, or smaller if they wouldn't fit, never larger. One is in the
     middle of the page; of two, the first is above the middle and the second below it. [wide] tells for
     each side whether its photo is wider than high: it lies on the page as it was photographed.

     [IdPaper.original] is the cut-out picture itself, as long as the card: its other edge follows from
     the picture's [shape], width for height, so that nothing is stretched. Without one it is the card's.
     */
    init(_ type: IdType, _ paper: IdPaper, wide: [Bool], shape: Double? = nil) {
        let long = max(type.width, type.height), short = min(type.width, type.height)
        func size(_ wide: Bool) -> (w: Double, h: Double) { wide ? (long, short) : (short, long) }
        if paper == .original {
            let (w, h) = shape.map { $0 > 1 ? (long, long / $0) : (long * $0, long) } ?? size(wide.first ?? true)
            self.init(width: w, height: h, places: [CGRect(x: 0, y: 0, width: w, height: h)])
            return
        }
        let page = paper.size, gap = wide.count > 1 ? page.height * Self.gap : 0
        let room = (page.height - gap) / Double(max(1, wide.count))
        self.init(width: page.width, height: page.height, places: wide.enumerated().map { i, side in
            let (w, h) = size(side), scale = min(1, page.width / w, room / h)
            let top = wide.count == 1 ? (page.height - h * scale) / 2 : i == 0 ? (page.height - gap) / 2 - h * scale : (page.height + gap) / 2
            return CGRect(x: (page.width - w * scale) / 2, y: top, width: w * scale, height: h * scale)
        })
    }
}

/**
 Tells an identity card or a passport from other paper, by the lines for machines at its foot
 (ICAO 9303), or a card by its shape and how little is written on it.
 */
enum IdPapers {
    /// The first and the second line of a passport, and of a card with three short lines or two long ones.
    private static let passport = "P[A-Z<][A-Z<]{3}[A-Z<]+<<.*", passport2 = "[A-Z0-9<]{9}[0-9O][A-Z<]{3}[0-9O]{7}[MFX<][0-9O]{7}.*"
    private static let card = "[ACI][A-Z0-9<][A-Z<]{3}[A-Z0-9<]*<[A-Z0-9<]*", card2 = "[0-9O]{7}[MFX<][0-9O]{7}[A-Z<]{3}.*"

    /// Width for height: a card (ISO 7810), and an open passport lying.
    private static let cardShape = 1.586, passportShape = 1.408
    /// What a scan of a card may be off by if only its shape speaks for it (Legal paper is 3.8 % off), and with its lines.
    private static let off = 0.035, offWithLines = 0.1, offPassport = 0.15
    /// How much of the width the lines for machines fill: on the copy of a card in a letter it is less.
    private static let fills = 0.7

    /// What a cut-out page of [size] with these lines is, all of it; nil if it is something else, or it isn't clear.
    static func type(of lines: [OcrLine], size: CGSize) -> IdType? {
        let ratio = max(size.width, size.height) / max(1, min(size.width, size.height))
        switch type(in: lines.filter { $0.box.width >= fills }) {
        // Upright only: a passport's page with the photo alone lies on its side, and isn't as large as two.
        case .passport: return size.height > size.width && isNear(ratio, passportShape, offPassport) ? .passport : nil
        case .card where isNear(ratio, cardShape, offWithLines): return .card
        default: return isNear(ratio, cardShape, off) && (2...20).contains(lines.filter { !$0.text.allSatisfy(\.isWhitespace) }.count) ? .card : nil
        }
    }

    /// What is to be seen in a picture that may show more than the card, by its lines for machines alone.
    static func type(in lines: [OcrLine]) -> IdType? {
        let lines = lines.map { String($0.text.uppercased().replacingOccurrences(of: "«", with: "<<").filter { !$0.isWhitespace }) }
        func fits(_ line: String, _ pattern: String) -> Bool { line.range(of: "^(?:\(pattern))$", options: .regularExpression) != nil }
        if lines.contains(where: { $0.count >= 30 && fits($0, passport) || $0.count >= 40 && fits($0, passport2) }) { return .passport }
        return lines.contains { (26...38).contains($0.count) && (fits($0, card) || fits($0, card2)) } ? .card : nil
    }

    static func isNear(_ ratio: Double, _ wanted: Double, _ off: Double) -> Bool { (wanted / (1 + off)...wanted * (1 + off)).contains(ratio) }
}
