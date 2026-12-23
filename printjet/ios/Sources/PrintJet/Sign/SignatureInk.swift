import Foundation

/// A point of a drawn line and how thick the line is there, in the units of what it is drawn on.
struct SignatureDot: Hashable {
    var x: CGFloat
    var y: CGFloat
    var width: CGFloat
}

/// One movement of the finger; [erase] rubs out what is below it.
struct SignatureLine: Hashable {
    var dots: [SignatureDot]
    var erase = false

    /// How thick the pen is at [speed], in points a millisecond: a fast stroke is thin, as with a real pen. The change from [before] is gradual.
    static func width(speed: CGFloat, before: CGFloat?) -> CGFloat {
        let now = 5 - 3.5 * min(1, max(0, speed / 2.5))
        return before.map { $0 + (now - $0) * 0.3 } ?? now
    }

    /**
     The width of the pen that touches up a photographed signature, in points, for [thickness] 0 to 100:
     at the start, 20, about as thick as a ballpoint's line looks there. The eraser is three times as wide.
     */
    static func touch(_ thickness: CGFloat, erase: Bool) -> CGFloat { (1 + min(100, max(0, thickness)) * 0.15) * (erase ? 3 : 1) }

    /// The line as short straight pieces from dot to dot, on curves through the middles between its points: so it has no corners.
    var smooth: [SignatureDot] {
        guard dots.count > 1 else { return dots }
        func middle(_ a: SignatureDot, _ b: SignatureDot) -> SignatureDot { SignatureDot(x: (a.x + b.x) / 2, y: (a.y + b.y) / 2, width: (a.width + b.width) / 2) }
        var out = [dots[0], middle(dots[0], dots[1])]
        for i in 1..<(dots.count - 1) {
            let from = out[out.count - 1], by = dots[i], end = middle(by, dots[i + 1])
            let steps = min(40, max(1, Int((hypot(end.x - from.x, end.y - from.y) / 3).rounded(.up))))
            for s in 1...steps {
                let t = CGFloat(s) / CGFloat(steps), a = (1 - t) * (1 - t), b = 2 * t * (1 - t), c = t * t
                out.append(SignatureDot(x: a * from.x + b * by.x + c * end.x, y: a * from.y + b * by.y + c * end.y, width: a * from.width + b * by.width + c * end.width))
            }
        }
        return out + [dots[dots.count - 1]]
    }

    /// What a drawing of [size] takes up: all of it, and what the pen drew beside it. The pen's lines are [weight] times as thick.
    static func room(_ lines: [SignatureLine], _ size: CGSize, weight: CGFloat) -> CGRect {
        lines.filter { !$0.erase }.flatMap(\.dots).reduce(CGRect(origin: .zero, size: size)) { room, dot in
            let far = dot.width * weight
            return room.union(CGRect(x: dot.x - far, y: dot.y - far, width: far * 2, height: far * 2))
        }.integral
    }
}

/**
 What is drawn on a pad, in the coordinates of its [size]: that of the picture it is drawn on. Without
 one it is the pad's own when the first line is drawn, so that turning the iPhone afterwards only shows
 the drawing larger or smaller.
 */
struct SignaturePad {
    private(set) var size: CGSize
    private let isFree: Bool
    private(set) var lines: [SignatureLine] = []
    /// The lines as they were, for Undo, and as they were before that, for Redo.
    private var before: [[SignatureLine]] = []
    private var after: [[SignatureLine]] = []

    init(over picture: CGSize? = nil) { (size, isFree) = (picture ?? .zero, picture == nil) }

    var canUndo: Bool { !before.isEmpty }
    var canRedo: Bool { !after.isEmpty }
    var hasInk: Bool { lines.contains { !$0.erase } }

    mutating func fit(_ to: CGSize) { if isFree, !canUndo, !canRedo { size = to } }

    mutating func add(_ line: SignatureLine) { change(lines + [line]) }

    /// Undo brings back what was there.
    mutating func clear() { if !lines.isEmpty { change([]) } }

    private mutating func change(_ to: [SignatureLine]) {
        before.append(lines)
        (lines, after) = (to, [])
    }

    mutating func undo() {
        guard let last = before.popLast() else { return }
        after.append(lines)
        lines = last
    }

    mutating func redo() {
        guard let next = after.popLast() else { return }
        before.append(lines)
        lines = next
    }
}

/// A picture as nothing but its brightness: 0 is black, 255 white, row after row.
struct SignatureGrey {
    var light: [UInt8]
    var width: Int
    var height: Int

    /// Goes through all pixels, each with how bright the square around it is that reaches [far] pixels.
    func eachWithAround(_ far: Int, _ work: (_ at: Int, _ around: Float) -> Void) throws {
        let w = width, row = w + 1
        var sum = [Int](repeating: 0, count: row * (height + 1))
        for y in 0..<height {
            var line = 0
            for x in 0..<w {
                line += Int(light[y * w + x])
                sum[(y + 1) * row + x + 1] = sum[y * row + x + 1] + line
            }
        }
        for y in 0..<height {
            if y % 64 == 0 { try Task.checkCancellation() }
            let above = max(0, y - far) * row, below = min(height, y + far + 1) * row, rows = (below - above) / row
            for x in 0..<w {
                let left = max(0, x - far), right = min(w, x + far + 1)
                work(y * w + x, Float(sum[below + right] - sum[above + right] - sum[below + left] + sum[above + left]) / Float((right - left) * rows))
            }
        }
    }

    /**
     The ink in a photo of a signature on paper, as opacity from 0 to 255: what is darker than the paper
     around it, so shadows don't count. [strength], 0 to 1, takes in fainter ink.
     */
    func ink(_ strength: Double) throws -> [UInt8] {
        let least = 70 - 55 * Float(min(1, max(0, strength)))
        var out = [UInt8](repeating: 0, count: light.count)
        try eachWithAround(max(width, height) / 12 + 1) { i, around in out[i] = UInt8(min(1, max(0, (around - Float(light[i]) - least) / 25)) * 255) }
        return out
    }

    /**
     The part of a picture with ink in it, with a little space: from the first to the last row and column
     with at least [least] inked pixels. Nil when there is none. [ink] is the opacity of each pixel.
     */
    static func inked(_ ink: [UInt8], width: Int, least: Int) -> CGRect? {
        let height = ink.count / max(1, width)
        var rows = [Int](repeating: 0, count: height), columns = [Int](repeating: 0, count: width)
        for y in 0..<height {
            for x in 0..<width where ink[y * width + x] > 60 {
                rows[y] += 1
                columns[x] += 1
            }
        }
        guard let top = rows.firstIndex(where: { $0 >= least }), let left = columns.firstIndex(where: { $0 >= least }),
              let bottom = rows.lastIndex(where: { $0 >= least }), let right = columns.lastIndex(where: { $0 >= least }), right - left >= 4 || bottom - top >= 4 else { return nil }
        let space = 4
        return CGRect(x: left - space, y: top - space, width: right - left + 1 + 2 * space, height: bottom - top + 1 + 2 * space).intersection(CGRect(x: 0, y: 0, width: width, height: height))
    }
}
