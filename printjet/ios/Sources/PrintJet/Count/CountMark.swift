import Foundation

/// The order in which things are numbered.
enum CountOrder {
    /**
     Row by row from the top, and in a row from left to right, as one reads. Two things are in one row if
     their middles are at most half the height of the smaller one apart: of the same size, they are beside
     each other for half their height or more.
     */
    static func inOrder<T>(_ all: [T], box: (T) -> CGRect) -> [T] {
        var left = all.map { (thing: $0, box: box($0)) }.sorted { ($0.box.midY, $0.box.minX) < ($1.box.midY, $1.box.minX) }, out: [T] = []
        while let first = left.first?.box {
            func isBeside(_ b: CGRect) -> Bool { b.midY - first.midY <= min(b.height, first.height) / 2 }
            out += left.filter { isBeside($0.box) }.sorted { ($0.box.minX, $0.box.midY) < ($1.box.minX, $1.box.midY) }.map(\.thing)
            left.removeAll { isBeside($0.box) }
        }
        return out
    }
}

/// A mark around one thing, or the frame around the example: a box that may lie at a slant. In the photo's pixels.
struct CountMark: Codable, Equatable {
    var x: Double
    var y: Double
    var width: Double
    var height: Double
    /// Clockwise as seen, in radians.
    var turn = 0.0

    init(x: Double, y: Double, width: Double, height: Double, turn: Double = 0) { (self.x, self.y, self.width, self.height, self.turn) = (x, y, width, height, turn) }

    init(_ box: CGRect) { self.init(x: box.midX, y: box.midY, width: box.width, height: box.height) }

    var center: CGPoint { CGPoint(x: x, y: y) }

    /// From its left upper corner on, clockwise, before it is turned.
    var corners: [CGPoint] { [(-1.0, -1.0), (1, -1), (1, 1), (-1, 1)].map { out(width / 2 * $0.0, height / 2 * $0.1) } }

    /// The upright box around it.
    var box: CGRect {
        let c = abs(cos(turn)), s = abs(sin(turn)), w = width * c + height * s, h = width * s + height * c
        return CGRect(x: x - w / 2, y: y - h / 2, width: w, height: h)
    }

    /// Where [p] is as seen from its middle, along its own sides.
    func inside(_ p: CGPoint) -> CGPoint {
        let a = p.x - x, b = p.y - y, c = cos(turn), s = sin(turn)
        return CGPoint(x: a * c + b * s, y: -a * s + b * c)
    }

    private func out(_ u: Double, _ v: Double) -> CGPoint {
        let c = cos(turn), s = sin(turn)
        return CGPoint(x: x + u * c - v * s, y: y + u * s + v * c)
    }

    func contains(_ p: CGPoint, beyond: Double = 0) -> Bool {
        let i = inside(p)
        return abs(i.x) <= width / 2 + beyond && abs(i.y) <= height / 2 + beyond
    }

    func scaled(_ k: Double) -> CountMark { CountMark(x: x * k, y: y * k, width: width * k, height: height * k, turn: turn) }

    /// Moved so far that its middle stays on a photo of [size].
    func moved(_ way: CGSize, in size: CGSize) -> CountMark {
        var m = self
        m.x = min(max(0, x + way.width), size.width)
        m.y = min(max(0, y + way.height), size.height)
        return m
    }

    /// Its [corner] pulled by [way]: the one across stays where it is. No side gets shorter than [least], unless it was.
    func pulled(_ corner: Int, by way: CGSize, least: Double, in size: CGSize) -> CountMark {
        let c = cos(turn), s = sin(turn), sx = corner == 1 || corner == 2 ? 1.0 : -1.0, sy = corner >= 2 ? 1.0 : -1.0
        // Only the middle has to be on the photo, so a corner can be beside it already: it may stay there, but goes no further out.
        let from = corners[corner]
        let dx = min(max(min(0, from.x), from.x + way.width), max(size.width, from.x)) - from.x
        let dy = min(max(min(0, from.y), from.y + way.height), max(size.height, from.y)) - from.y
        let w = max(min(least, width), width + sx * (dx * c + dy * s)), h = max(min(least, height), height + sy * (-dx * s + dy * c))
        let middle = out(sx * (w - width) / 2, sy * (h - height) / 2)
        return CountMark(x: middle.x, y: middle.y, width: w, height: h, turn: turn)
    }

    /// Where it is held to be turned: over the middle of its upper side, [stem] off.
    func handle(_ stem: Double) -> CGPoint { out(0, -height / 2 - stem) }

    /// How much a photo that is fitted at [scale] is enlarged to hold its corners: its short side gets [short] points, if all of it and its handle still show in [frame].
    func closeUp(in frame: CGSize, scale: Double, short: Double = 110, stem: Double) -> Double {
        let least = max(1, min(width, height) * scale), most = max(1, max(width, height) * scale), room = min(frame.width, frame.height) * 0.9 - 2 * stem
        return max(1, min(short / least, room / most))
    }

    /// Turned so that its upper side looks to [p]. Near level and upright it snaps there.
    func turned(to p: CGPoint) -> CountMark {
        var m = self, a = atan2(p.y - y, p.x - x) + .pi / 2
        let quarter = (a / (.pi / 2)).rounded() * .pi / 2
        if abs(a - quarter) < 0.05 { a = quarter }
        m.turn = atan2(sin(a), cos(a))
        return m
    }
}
