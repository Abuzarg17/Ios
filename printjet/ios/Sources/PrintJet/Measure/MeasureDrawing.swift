import Foundation

/// The sheet the drawing is made on. [original] is cut to the drawing.
enum MeasureSheet: String, CaseIterable {
    case original, a4, letter, legal

    var title: String {
        switch self {
        case .original: "Original"
        case .a4: "A4"
        case .letter: "Letter"
        case .legal: "Legal"
        }
    }

    /// Upright, in points.
    var paper: CGSize? {
        switch self {
        case .original: nil
        case .a4: CGSize(width: 595, height: 842)
        case .letter: CGSize(width: 612, height: 792)
        case .legal: CGSize(width: 612, height: 1008)
        }
    }
}

/**
 A measurement as a clean drawing on white paper: where its lines, each with its length, and the total
 length and area below them stand, in points from the sheet's left upper corner. MeasureInk draws it.

 The first line runs along or across the sheet, whichever fits larger, and otherwise as near as
 possible to how it lay in the photo.
 */
struct MeasureDrawing: Equatable {
    /// A length beside the middle of its line, turned with it by [angle] degrees and never upside down.
    struct Label: Equatable {
        var words: String
        var at: CGPoint
        var angle: Double
        /// It stands above the line, else below it.
        var above: Bool
        /// How long the line is: a short one gets smaller words.
        var room: Double
    }

    let size: CGSize
    /// The sizes are for a phone's screen, 360 wide; the sheet is wider by this.
    let k: Double
    let points: [CGPoint]
    let closed: Bool
    let labels: [Label]
    let total: String
    let area: String?

    /// Around everything; between the drawing and the totals; for a line of the totals; between a line and its length.
    private static let edge = 20.0, gap = 24.0, line = 20.0
    static let beside = 6.0, letters = 14.0
    private static let tiny = 1e-6

    init(_ measured: Measured, _ unit: MeasureUnit, _ sheet: MeasureSheet, lying: Bool, locale: Locale = .current) {
        let paper = sheet.paper ?? CGSize(width: 595, height: 842), w = lying ? paper.height : paper.width, h = lying ? paper.width : paper.height
        let k = min(w, h) / 360, edge = Self.edge * k
        total = "Total length = \(unit.length(measured.total, locale: locale))"
        area = measured.area.map { "Area = \(unit.area($0, locale: locale))" }
        let below = Self.gap * k + (area == nil ? 1 : 2) * Self.line * k
        // Room for the drawing: 6 % free on each side, and at least enough for the lengths beside the lines.
        func free(_ side: Double) -> Double { max(side * 0.06, (Self.beside + Self.letters) * k) }
        let across = w - 2 * edge
        // Cut to the drawing, an upright sheet isn't wider than high, a lying one not higher than wide.
        let down = (sheet.paper != nil ? h : lying ? w : 2 * w) - 2 * edge - below
        let room = CGSize(width: across - 2 * free(across), height: down - 2 * free(down))

        let best = Self.turned(measured, room), x = best.map(\.x), y = best.map(\.y)
        let left = x.min() ?? 0, top = y.min() ?? 0, wide = (x.max() ?? 0) - left, high = (y.max() ?? 0) - top
        let scale = min(room.width / max(wide, Self.tiny), room.height / max(high, Self.tiny))
        var height = h
        if sheet.paper == nil {
            let needed = (high * scale + 2 * free(down) + 2 * edge + below).rounded()
            height = min(lying ? w : 2 * w, max(lying ? (w / 2).rounded() : w, needed))
        }
        let middle = edge + (height - 2 * edge - below) / 2
        let points = best.map { CGPoint(x: w / 2 + ($0.x - left - wide / 2) * scale, y: middle + ($0.y - top - high / 2) * scale) }

        // The lengths stand outside the shape: on the left of each line when it runs clockwise.
        let turn = points.indices.reduce(0.0) { sum, i in
            let a = points[i], b = points[(i + 1) % points.count]
            return sum + a.x * b.y - b.x * a.y
        }
        labels = measured.lines.enumerated().map { i, line in
            let a = points[i], b = points[(i + 1) % points.count], angle = atan2(b.y - a.y, b.x - a.x) * 180 / .pi
            // Turned round, what was on the line's left is on its right.
            let over = angle > 90.5 || angle < -89.5
            return Label(words: unit.length(line.0.to(line.1), locale: locale), at: CGPoint(x: (a.x + b.x) / 2, y: (a.y + b.y) / 2),
                         angle: over ? angle - (angle > 0 ? 180 : -180) : angle, above: (turn >= 0) != over, room: a.far(b))
        }
        (size, self.k, self.points, closed) = (CGSize(width: w, height: height), k, points, measured.lines.count == points.count && points.count > 2)
    }

    /// Where the totals begin; each has [line] of the height.
    var totalsTop: Double { size.height - (Self.edge + (area == nil ? 1 : 2) * Self.line) * k }
    var totalsLine: Double { Self.line * k }

    /// The two ends of every line.
    var lines: [(CGPoint, CGPoint)] {
        let all = points + (closed ? points.prefix(1) : [])
        return Array(zip(all, all.dropFirst()))
    }

    /// For VoiceOver.
    var description: String { ["Drawing", total, area].compactMap { $0 }.joined(separator: ". ") }

    /// The places turned so that the first line is parallel to a side of the room it is for.
    private static func turned(_ measured: Measured, _ room: CGSize) -> [CGPoint] {
        guard let (a, b) = measured.lines.first else { return measured.places.map { CGPoint(x: $0.x, y: $0.y) } }
        let first = atan2(b.y - a.y, b.x - a.x)
        let ways = (0..<4).map { quarter -> (scale: Double, angle: Double, points: [CGPoint]) in
            let turn = Double(quarter) * .pi / 2 - first, angle = atan2(sin(turn), cos(turn))
            let points = measured.places.map { CGPoint(x: $0.x * cos(angle) - $0.y * sin(angle), y: $0.x * sin(angle) + $0.y * cos(angle)) }
            let x = points.map(\.x), y = points.map(\.y)
            return (min(room.width / max(x.max()! - x.min()!, tiny), room.height / max(y.max()! - y.min()!, tiny)), abs(angle), points)
        }
        let largest = ways.map(\.scale).max()!
        return ways.filter { $0.scale > largest * 0.99 }.min { $0.angle < $1.angle }!.points
    }
}
