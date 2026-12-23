import Foundation

/**
 Finds signatures in a photo or a picture of a page, on the iPhone. No learned model: it looks for ink
 that is much taller than the print around it, thin for its size, open, without the straight stems of
 printed letters, and not a line, a frame, a stamp or a picture. It suggests; the user decides. What it
 can't tell apart is a signature no taller than the print, and one that looks like print.
 */
enum SignatureFinder {
    static let most = 8

    /// Long edge of the picture to look at: print of 8 points on A4 is then about 7 pixels high.
    static let edge = 1400

    /**
     Boxes around what looks like signatures, with a little space, in reading order; at most [most].
     [paper]: the corners of what may be a sheet in the picture, clockwise. Not on the main thread.
     */
    static func find(_ picture: SignatureGrey, paper: [CGPoint]? = nil) throws -> [CGRect] {
        guard picture.width > 0, picture.height > 0 else { return [] }
        let page = try Page(picture)
        // The paper's own edge is dark; what is found has to be inside it.
        let inside = paper.flatMap { page.isPaper($0) ? Box(around: $0) : nil }
        return try page.signatures(inside).map { b in
            let space = 3 + Float(max(b.width, b.height)) * 0.03
            let left = max(0, Int(Float(b.left) - space)), top = max(0, Int(Float(b.top) - space))
            let right = min(picture.width, Int((Float(b.right) + space).rounded())), bottom = min(picture.height, Int((Float(b.bottom) + space).rounded()))
            return CGRect(x: left, y: top, width: right - left, height: bottom - top)
        }
    }

    /// Whether the paper in [picture] ends at these corners: a table printed on it doesn't.
    static func isPaper(_ picture: SignatureGrey, _ corners: [CGPoint]) throws -> Bool { try Page(picture).isPaper(corners) }

    /**
     The AI's boxes (left, top, right, bottom), given on a picture as large as [sent], on one as large as
     [on], with space around, as they may be a little off; what can't be one is left out.
     */
    static func boxes(_ answer: [[Int]], sent: CGSize, on: CGSize) -> [CGRect] {
        let whole = CGRect(origin: .zero, size: on), x = on.width / sent.width, y = on.height / sent.height
        return Array(answer.compactMap { side -> CGRect? in
            guard side.count == 4 else { return nil }
            let left = min(max(0, CGFloat(side[0])), sent.width), top = min(max(0, CGFloat(side[1])), sent.height)
            let width = min(max(0, CGFloat(side[2])), sent.width) - left, height = min(max(0, CGFloat(side[3])), sent.height) - top
            guard width >= 8, height >= 8 else { return nil }
            let space = max(8, width * 0.06, height * 0.15)
            let from = CGPoint(x: ((left - space) * x).rounded(), y: ((top - space) * y).rounded()), to = CGPoint(x: ((left + width + space) * x).rounded(), y: ((top + height + space) * y).rounded())
            return CGRect(x: from.x, y: from.y, width: to.x - from.x, height: to.y - from.y).intersection(whole)
        }.prefix(most))
    }
}

/// In whole pixels; [right] and [bottom] are just outside.
private struct Box {
    var left: Int, top: Int, right: Int, bottom: Int

    var width: Int { right - left }
    var height: Int { bottom - top }

    init(_ p: Part) { (left, top, right, bottom) = (p.left, p.top, p.right, p.bottom) }

    init(around points: [CGPoint]) {
        let x = points.map(\.x), y = points.map(\.y)
        (left, top, right, bottom) = (Int(x.min() ?? 0), Int(y.min() ?? 0), Int(x.max() ?? 0), Int(y.max() ?? 0))
    }

    mutating func add(_ p: Part) { (left, top, right, bottom) = (min(left, p.left), min(top, p.top), max(right, p.right), max(bottom, p.bottom)) }

    func contains(_ x: Int, _ y: Int) -> Bool { x >= left && x < right && y >= top && y < bottom }
}

/// A piece of connected ink. [edge] is the length of its outline; [stems] how much of that is straight up or across.
private final class Part {
    let label: Int32
    var left = Int.max, top = Int.max, right = 0, bottom = 0
    var area = 0, edge = 0, stems = 0
    var isPrint = false
    /// It belongs to a signature already.
    var isTaken = false

    init(_ label: Int32) { self.label = label }

    var width: Int { right - left }
    var height: Int { bottom - top }
    var filled: Float { Float(area) / Float(width * height) }
    /// The outline has two sides; slanted lines have a longer one than they look.
    var stroke: Float { 1.7 * Float(area) / Float(edge) }
    var straight: Float { Float(stems) / Float(edge) }
    /// What is left of a line where something crosses it.
    var isRest: Bool { straight > 0.5 && (max(width, height) > 14 || min(width, height) <= 2) }

    /// In one line with it: more than this [share] of the lower one is at the other's height.
    func isBeside(_ other: Part, _ share: Float) -> Bool { Float(min(bottom, other.bottom) - max(top, other.top)) > Float(min(height, other.height)) * share }
}

private final class Page {
    private let w: Int, h: Int, long: Int
    private let grey: [UInt8]
    private var ink: [Bool]
    /// Which piece of ink each pixel belongs to, counted from 1.
    private var labels: [Int32] = []
    /// The brightest of every square of 1/40 of the picture: paper, whatever is written on it.
    private let square: Int, tiles: Int, light: [Int], paperLight: Int

    init(_ picture: SignatureGrey) throws {
        (w, h, long, grey) = (picture.width, picture.height, max(picture.width, picture.height), picture.light)

        // Darker than the paper around it, by a share of its brightness: shadows don't count.
        var ink = [Bool](repeating: false, count: grey.count)
        try picture.eachWithAround(long / 28 + 2) { i, around in ink[i] = around - Float(picture.light[i]) > max(14, around * 0.14) }
        self.ink = ink

        let w = w, h = h, square = long / 40 + 1, tiles = (w + square - 1) / square
        light = (0..<(tiles * ((h + square - 1) / square))).map { i in
            var seen = [Int](repeating: 0, count: 256), n = 0
            for y in (i / tiles * square)..<min(h, (i / tiles + 1) * square) {
                for x in (i % tiles * square)..<min(w, (i % tiles + 1) * square) {
                    seen[Int(picture.light[y * w + x])] += 1
                    n += 1
                }
            }
            var most = n / 10, v = 255
            while v > 0, most >= seen[v] {
                most -= seen[v]
                v -= 1
            }
            return v
        }
        (self.square, self.tiles) = (square, tiles)
        paperLight = light.sorted()[light.count * 7 / 10]
    }

    func signatures(_ inside: Box?) throws -> [Box] {
        // Seals first: taking out lines would break their rings. What stands in one belongs to it.
        let seals = parts().filter { Float($0.height) > Float(long) * 0.05 && $0.stroke < Float($0.height) * 0.06 && isRing($0) }
        let rings = Set(seals.map(\.label))
        if !rings.isEmpty { for i in ink.indices where labels[i] != 0 && rings.contains(labels[i]) { ink[i] = false } }
        try Task.checkCancellation()
        removeLines(across: true)
        try Task.checkCancellation()
        removeLines(across: false)
        try Task.checkCancellation()
        let parts = parts().filter { p in
            p.area >= 6 && max(p.width, p.height) >= 4 && !seals.contains { p.left >= $0.left && p.right <= $0.right && p.top >= $0.top && p.bottom <= $0.bottom } && !touchesDark(p) &&
                inside?.contains((p.left + p.right) / 2, (p.top + p.bottom) / 2) != false
        }
        try Task.checkCancellation()
        let letters = parts.filter { $0.height >= 5 && $0.height <= long / 20 && $0.width < $0.height * 3 && $0.filled > 0.15 }.map(\.height).sorted()
        // The height of small letters on this page; none on a photo of only a signature.
        let print = letters.count >= 25 ? Float(letters[letters.count / 2]) : nil
        let least = max(Float(long) * 0.018, (print ?? 0) * 2.3)
        markPrint(parts, least)
        markHeadings(parts, least)

        func isSeed(_ p: Part) -> Bool { !p.isPrint && Float(p.height) >= least && Float(p.width) >= least * 0.4 && mayBeInk(p, alone: print == nil) }
        let seeds = parts.filter(isSeed)
        let rest = parts.filter { !$0.isPrint && !isSeed($0) && !$0.isRest && Float($0.height) < Float(long) * 0.3 && Float($0.width) < Float(long) * 0.5 }
        var groups: [Box] = []
        for seed in seeds.sorted(by: { $0.width * $0.height > $1.width * $1.height }) where !seed.isTaken {
            seed.isTaken = true
            var box = Box(seed)
            // Letters of the same signature that don't touch, dots and the like.
            let reach = Int(min(max(Float(seed.height) * 0.45, least * 0.6), least * 3))
            var hasGrown = true
            while hasGrown {
                hasGrown = false
                for p in seeds + rest where !p.isTaken && p.left < box.right + reach && p.right > box.left - reach && p.top < box.bottom + reach / 3 && p.bottom > box.top - reach / 3 {
                    box.add(p)
                    p.isTaken = true
                    hasGrown = true
                }
            }
            groups.append(box)
        }
        func place(_ b: Box) -> (Int, Int) { ((b.top + b.bottom) / 2 / Int(least * 3), b.left) }
        return groups.filter { Float($0.width) >= least * 1.5 }.sorted { $0.width * $0.height > $1.width * $1.height }.prefix(SignatureFinder.most).sorted { place($0) < place($1) }
    }

    /**
     Whether the paper ends at this outline. Without the paper's edge in the picture, the largest frame
     in it is a table on the page: there the paper goes on, equally bright, on the other side.
     */
    func isPaper(_ corners: [CGPoint]) -> Bool {
        let far = CGFloat(long) * 0.012
        let ends = corners.indices.compactMap { i -> Bool? in
            let a = corners[i], b = corners[(i + 1) % corners.count], length = hypot(b.x - a.x, b.y - a.y)
            guard length > 0 else { return nil }
            let along = CGPoint(x: (b.x - a.x) / length, y: (b.y - a.y) / length)
            func middle(_ off: CGFloat) -> Int? {
                let seen = (1...40).compactMap { n -> Int? in
                    let way = length * CGFloat(n) / 41, x = a.x + along.x * way - along.y * off, y = a.y + along.y * way + along.x * off
                    return x < 0 || y < 0 || x >= CGFloat(w) || y >= CGFloat(h) ? nil : Int(grey[Int(y) * w + Int(x)])
                }.sorted()
                return seen.isEmpty ? nil : seen[seen.count / 2]
            }
            // A side at the picture's own edge has no other side.
            guard let beyond = middle(-far), let within = middle(far) else { return nil }
            return abs(beyond - within) > 12
        }
        return ends.isEmpty || ends.filter { $0 }.count * 2 > ends.count
    }

    // MARK: - Lines

    /**
     Takes ruled lines and frames out of the ink, so that what stands on them comes free: long thin runs of
     pixels, linked where they step up or down by one, that lie on a straight line.
     */
    private func removeLines(across: Bool) {
        let w = w, h = h, n = across ? w : h, m = across ? h : w, ink = ink
        func at(_ a: Int, _ b: Int) -> Int { across ? b * w + a : a * w + b }
        var on = [Bool](repeating: false, count: w * h)
        for b in 0..<m {
            var from = -1
            for a in 0...n {
                if a < n, ink[at(a, b)] {
                    if from < 0 { from = a }
                } else if from >= 0 {
                    if a - from >= 12 { for i in from..<a { on[at(i, b)] = true } }
                    from = -1
                }
            }
        }
        var stack: [Int] = [], found: [Int] = []
        for start in on.indices where on[start] {
            // What has been seen is taken off.
            on[start] = false
            stack.append(start)
            found.removeAll(keepingCapacity: true)
            while let i = stack.popLast() {
                found.append(i)
                let x = i % w, y = i / w
                for ny in max(0, y - 1)...min(h - 1, y + 1) {
                    for nx in max(0, x - 1)...min(w - 1, x + 1) where on[ny * w + nx] {
                        on[ny * w + nx] = false
                        stack.append(ny * w + nx)
                    }
                }
            }
            if Float(found.count) >= Float(long) * 0.07 { straightLine(found, across) }
        }
    }

    /// Takes these pixels out of the ink if most of them lie on one straight line; what crosses it there may stay.
    private func straightLine(_ run: [Int], _ across: Bool) {
        let w = w
        var slope = 0.0, base = 0.0, reach = Double.greatestFiniteMagnitude
        func place(_ i: Int) -> (a: Double, b: Double) { across ? (Double(i % w), Double(i / w)) : (Double(i / w), Double(i % w)) }
        func away(_ i: Int) -> Double {
            let p = place(i)
            return abs(p.b - (base + slope * p.a))
        }
        // Fitted several times, each time without what is far from the line before.
        for _ in 0..<6 {
            var n = 0.0, sa = 0.0, sb = 0.0, saa = 0.0, sab = 0.0, off = 0.0
            for i in run where away(i) <= reach {
                let p = place(i)
                n += 1
                sa += p.a
                sb += p.b
                saa += p.a * p.a
                sab += p.a * p.b
            }
            if n == 0 { return }
            slope = (n * sab - sa * sb) / max(1, n * saa - sa * sa)
            base = (sb - slope * sa) / n
            for i in run {
                let far = away(i)
                if far <= reach { off += far * far }
            }
            reach = max(1.5, 1.6 * (off / n).squareRoot())
        }
        let on = run.filter { away($0) <= reach }, places = on.map { across ? $0 % w : $0 / w }
        guard let first = places.min(), let last = places.max() else { return }
        let length = Double(last - first + 1), size = Double(on.count)
        if length >= Double(long) * 0.07, size >= Double(run.count) * 0.35, size <= length * 9, size >= length * 0.8, reach <= 1.5 + size / length * 0.6 { for i in on { ink[i] = false } }
    }

    // MARK: - Pieces of ink

    private func parts() -> [Part] {
        let w = w, h = h, ink = ink
        var labels = [Int32](repeating: 0, count: w * h), parts: [Part] = [], stack: [Int] = []
        for start in ink.indices where ink[start] && labels[start] == 0 {
            let label = Int32(parts.count + 1), p = Part(label)
            parts.append(p)
            var area = 0, edge = 0, left = w, top = h, right = 0, bottom = 0
            stack.append(start)
            labels[start] = label
            while let i = stack.popLast() {
                let x = i % w, y = i / w
                area += 1
                (left, right, top, bottom) = (min(left, x), max(right, x + 1), min(top, y), max(bottom, y + 1))
                if x == 0 || !ink[i - 1] { edge += 1 }
                if x == w - 1 || !ink[i + 1] { edge += 1 }
                if y == 0 || !ink[i - w] { edge += 1 }
                if y == h - 1 || !ink[i + w] { edge += 1 }
                for ny in max(0, y - 1)...min(h - 1, y + 1) {
                    for nx in max(0, x - 1)...min(w - 1, x + 1) {
                        let j = ny * w + nx
                        if ink[j], labels[j] == 0 {
                            labels[j] = label
                            stack.append(j)
                        }
                    }
                }
            }
            (p.area, p.edge, p.left, p.top, p.right, p.bottom) = (area, edge, left, top, right, bottom)
        }
        self.labels = labels
        countStems(parts, upright: true)
        countStems(parts, upright: false)
        return parts
    }

    /// The straight pieces of each outline: at least a third as long as the letter is high.
    private func countStems(_ parts: [Part], upright: Bool) {
        let w = w, n = upright ? h : w, m = upright ? w : h, labels = labels
        func label(_ a: Int, _ b: Int) -> Int32 { b < 0 || b >= m ? 0 : labels[upright ? a * w + b : b * w + a] }
        for side in [-1, 1] {
            for b in 0..<m {
                var owner: Int32 = 0, length = 0
                for a in 0...n {
                    let there = a < n ? label(a, b) : 0, here = there != 0 && label(a, b + side) == 0 ? there : 0
                    if here != owner {
                        if owner != 0 {
                            let p = parts[Int(owner) - 1]
                            if Float(length) >= max(5, Float(p.height) * 0.3) { p.stems += length }
                        }
                        (owner, length) = (here, 0)
                    }
                    length += 1
                }
            }
        }
    }

    private func isDark(_ x: Int, _ y: Int) -> Bool { Float(light[min(max(y, 0), h - 1) / square * tiles + min(max(x, 0), w - 1) / square]) < Float(paperLight) * 0.5 }

    /// Its box reaches into what isn't paper: a table edge, a finger, the background.
    private func touchesDark(_ p: Part) -> Bool {
        let isAtEdge = p.left <= 1 || p.top <= 1 || p.right >= w - 1 || p.bottom >= h - 1
        if isAtEdge, Float(p.width) > Float(w) * 0.4 || Float(p.height) > Float(h) * 0.4 || p.filled > 0.5 { return true }
        return [p.left - 4, (p.left + p.right) / 2, p.right + 4].contains { isDark($0, p.top - 4) || isDark($0, p.bottom + 4) }
    }

    /// Letters that stand in a row with others like them are print, or writing in a line of text.
    private func markPrint(_ parts: [Part], _ least: Float) {
        let row = parts.filter { Float($0.height) < least && Float($0.width) < least * 6 }.sorted { $0.left < $1.left }
        func bucket(_ p: Part) -> Int { (p.top + p.bottom) / 2 / 8 }
        let buckets = Dictionary(grouping: row, by: bucket)
        var next: [Int32: Part] = [:], follows: Set<Int32> = []
        for p in row {
            let gap = max(least * 0.7, Float(p.height)), b = bucket(p)
            let near = ((b - 2)...(b + 2)).flatMap { buckets[$0] ?? [] }.filter { q in q.left > p.left && Float(q.left - p.right) < gap && q.isBeside(p, 0.4) }
            guard let q = near.min(by: { $0.left < $1.left }) else { continue }
            next[p.label] = q
            follows.insert(q.label)
        }
        for first in row where !follows.contains(first.label) {
            let chain = Array(sequence(first: first) { next[$0.label] })
            if chain.count >= 4 { chain.forEach { $0.isPrint = true } }
        }
    }

    /// Large print: letters next to each other that have, together, many straight stems.
    private func markHeadings(_ parts: [Part], _ least: Float) {
        var big = parts.filter { !$0.isPrint && Float($0.height) >= least && $0.width < $0.height * 6 }
        while !big.isEmpty {
            var row = [big.removeFirst()], at = 0
            while at < row.count {
                let p = row[at]
                at += 1
                func isNear(_ q: Part) -> Bool {
                    q.left - p.right < p.height && p.left - q.right < p.height && q.isBeside(p, 0.6) && q.height < p.height * 2 && p.height < q.height * 2
                }
                row += big.filter(isNear)
                big.removeAll(where: isNear)
            }
            // A signature is seldom so many separate letters: then fewer stems are enough.
            if Float(row.reduce(0) { $0 + $1.stems }) > Float(row.reduce(0) { $0 + $1.edge }) * (row.count >= 5 ? 0.12 : 0.2) { row.forEach { $0.isPrint = true } }
        }
    }

    /// Open and thin, as a pen writes: no picture, no blot, no frame. A photo of the signature [alone] may be full of it.
    private func mayBeInk(_ p: Part, alone: Bool) -> Bool {
        p.filled < 0.55 && p.stroke < Float(p.height) * 0.28 && p.straight < 0.2 && (alone || Float(p.width) < Float(w) * 0.7 && Float(p.height) < Float(long) * 0.35)
    }

    /// The outermost ink lies on a circle or an ellipse all around: a seal.
    private func isRing(_ p: Part) -> Bool {
        if Float(p.width) > Float(p.height) * 2.2 || Float(p.height) > Float(p.width) * 2.2 { return false }
        let cx = Float(p.left + p.right) / 2, cy = Float(p.top + p.bottom) / 2
        var far = [Float](repeating: 0, count: 36)
        for y in p.top..<p.bottom {
            for x in p.left..<p.right where labels[y * w + x] == p.label {
                let dx = (Float(x) + 0.5 - cx) / (Float(p.width) / 2), dy = (Float(y) + 0.5 - cy) / (Float(p.height) / 2)
                let turn = Int((atan2(dy, dx) * 180 / .pi + 360) / 10) % 36
                far[turn] = max(far[turn], hypot(dx, dy))
            }
        }
        return far.filter { $0 >= 0.9 && $0 <= 1.1 }.count >= 32
    }
}
