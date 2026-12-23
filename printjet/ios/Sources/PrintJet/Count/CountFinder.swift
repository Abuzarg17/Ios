import Foundation

/// A small colour picture as numbers: four bytes a pixel, red first.
struct CountPixels {
    var width: Int
    var height: Int
    var rgba: [UInt8]
}

/**
 Finds things in a photo that look like an example, on the phone. It compares where edges run, not
 colours: the same thing in another colour or light counts, turned and a little larger or smaller too;
 one of another shape doesn't. What it can't do is know what a thing is: marks are there to be corrected.
 */
enum CountFinder {
    /// How large the example is made to compare it, in pixels: enough for its shape, and quick.
    private static let goal = 16.0
    /// A place counts from this likeness on; 1 is the example itself. Things of another shape can come near it: see [clear].
    private static let least: Float = 0.55
    private static let sizes = [1.0, 0.86, 1.16, 0.74, 1.35]
    /// So much of a thing may lie under others that are clearer.
    private static let hidden = 0.5
    /// The least likeness of a single side.
    private static let oneSide: Float = 0.3
    static let most = 2000

    /// How much smaller than the photo, whose long edge is [long], the picture for [like] should be.
    static func shrink(_ example: CountMark, long: Double) -> Double {
        let area = max(1, example.width * example.height), short = max(1, min(example.width, example.height))
        // Long, thin things need a few pixels across, too.
        return min(1, max(goal / area.squareRoot(), min(7 / short, 40 / area.squareRoot())), 1600 / long)
    }

    /// Where edges run: twice their direction, so that light on dark and dark on light are the same, as long as they are clear.
    private struct Edges {
        var width: Int, height: Int
        var x: [Float], y: [Float]

        init(_ p: CountPixels) {
            (width, height) = (p.width, p.height)
            let count = width * height
            var gx = [Float](repeating: 0, count: count), gy = gx, strong = gx
            for v in 1..<max(2, height - 1) where v + 1 < height {
                for u in 1..<max(2, width - 1) where u + 1 < width {
                    let i = v * width + u
                    var best: Float = -1
                    // The colour in which the edge is clearest.
                    for c in 0..<3 {
                        func at(_ j: Int) -> Float { Float(p.rgba[j * 4 + c]) }
                        let a = at(i - width - 1), b = at(i - width + 1), d = at(i + width - 1), e = at(i + width + 1)
                        let x = b + 2 * at(i + 1) + e - a - 2 * at(i - 1) - d, y = d + 2 * at(i + width) + e - a - 2 * at(i - width) - b
                        let s = x * x + y * y
                        if s > best { (best, gx[i], gy[i]) = (s, x, y) }
                    }
                    strong[i] = best.squareRoot()
                }
            }
            // Faint edges count little, and very strong ones no more than strong ones.
            let half = max(40, strong.reduce(0, +) / Float(max(1, count)))
            x = [Float](repeating: 0, count: count)
            y = x
            for i in 0..<count where strong[i] > 0 {
                let weight = strong[i] / (strong[i] + half), k = weight / (strong[i] * strong[i])
                x[i] = (gx[i] * gx[i] - gy[i] * gy[i]) * k
                y[i] = 2 * gx[i] * gy[i] * k
            }
        }

        func sample(_ u: Double, _ v: Double) -> (Float, Float) {
            let a = Int(u.rounded(.down)), b = Int(v.rounded(.down))
            guard a >= 0, b >= 0, a + 1 < width, b + 1 < height else { return (0, 0) }
            let s = Float(u - Double(a)), t = Float(v - Double(b)), i = b * width + a
            func mix(_ m: [Float]) -> Float { (m[i] * (1 - s) + m[i + 1] * s) * (1 - t) + (m[i + width] * (1 - s) + m[i + width + 1] * s) * t }
            return (mix(x), mix(y))
        }
    }

    /// The example, turned and in one size: what its edges are at each place around its middle.
    private struct Pattern {
        var turn: Double, size: Double
        var dx: [Int] = [], dy: [Int] = [], x: [Float] = [], y: [Float] = []
        var length: Float = 0
        /// Whether a place is in the frame, not on the narrow edge around it.
        var own: [Bool] = []
        /// The same, half a pixel more: what it takes from others.
        var near: [Bool] = []
        /// Which side of the thing a place is nearest to: 0 to 3.
        var side: [Int] = []

        init(_ edges: Edges, _ box: CountMark, turn: Double, size: Double) {
            (self.turn, self.size) = (turn, size)
            let w = box.width / 2 * size + 1.5, h = box.height / 2 * size + 1.5, reach = Int(hypot(w, h).rounded(.up))
            // From the example's own slant to the slant looked for.
            let c = cos(box.turn + turn), s = sin(box.turn + turn), c0 = cos(box.turn), s0 = sin(box.turn), c2 = Float(cos(2 * turn)), s2 = Float(sin(2 * turn))
            for v in -reach...reach {
                for u in -reach...reach {
                    // The place in the example that comes here.
                    let a = Double(u) * c + Double(v) * s, b = -Double(u) * s + Double(v) * c
                    guard pow(abs(a / w), 4) + pow(abs(b / h), 4) <= 1 else { continue }
                    let (ex, ey) = edges.sample(box.x + (a * c0 - b * s0) / size, box.y + (a * s0 + b * c0) / size)
                    dx.append(u)
                    dy.append(v)
                    near.append(abs(a) <= box.width / 2 * size + 0.5 && abs(b) <= box.height / 2 * size + 0.5)
                    side.append(abs(a / w) > abs(b / h) ? (a > 0 ? 0 : 1) : b > 0 ? 2 : 3)
                    own.append(abs(a) <= box.width / 2 * size && abs(b) <= box.height / 2 * size)
                    x.append(ex * c2 - ey * s2)
                    y.append(ex * s2 + ey * c2)
                }
            }
            length = zip(x, y).reduce(0) { $0 + $1.0 * $1.0 + $1.1 * $1.1 }.squareRoot()
        }

        func likeness(_ other: Pattern) -> Float {
            guard length > 0, other.length > 0, dx.count > 0 else { return 0 }
            var places: [Int: Int] = [:]
            for i in dx.indices { places[dy[i] * 4096 + dx[i]] = i }
            var sum: Float = 0
            for i in other.dx.indices { if let j = places[other.dy[i] * 4096 + other.dx[i]] { sum += x[j] * other.x[i] + y[j] * other.y[i] } }
            return sum / (length * other.length)
        }
    }

    /// Whether each side of the thing is there: beside the last of a row, or between two, only one or none is.
    private static func whole(_ p: Pattern, _ e: Edges, _ u: Int, _ v: Int) -> Bool {
        var sum = [Float](repeating: 0, count: 4), own = sum, there = sum
        for i in p.dx.indices {
            let a = u + p.dx[i], b = v + p.dy[i]
            guard a >= 0, b >= 0, a < e.width, b < e.height else { continue }
            let j = b * e.width + a, n = p.side[i]
            sum[n] += e.x[j] * p.x[i] + e.y[j] * p.y[i]
            own[n] += e.x[j] * e.x[j] + e.y[j] * e.y[j]
            there[n] += p.x[i] * p.x[i] + p.y[i] * p.y[i]
        }
        return (0..<4).allSatisfy { there[$0] < 0.12 * p.length * p.length || own[$0] > 0.04 * there[$0] && sum[$0] > oneSide * (own[$0] * there[$0]).squareRoot() }
    }

    private struct Hit {
        var x: Int, y: Int, score: Float, turn: Int, size: Double
        /// Of two that are as likely, the one of the example's own size: long things look alike in every size.
        var rank: Float { score - 0.35 * Float(abs(log(size))) }
    }

    /// Marks around everything in [photo] that looks like what is in [example], the example's own first. [step] throws to stop it.
    static func like(_ example: CountMark, in photo: CountPixels, step: () throws -> Void = {}) throws -> [CountMark] {
        let edges = Edges(photo), width = photo.width, height = photo.height
        // The ends of long things go far with each turn.
        let turns = min(48, max(24, Int(max(example.width, example.height) / 2 * .pi / 1.3)))
        // A turn that makes no difference isn't tried again: a coin has one, a card two.
        var plain: [Pattern] = []
        for n in 0..<turns {
            let p = Pattern(edges, example, turn: Double(n) * 2 * .pi / Double(turns), size: 1)
            if p.length > 0, plain.allSatisfy({ $0.likeness(p) < 0.85 }) { plain.append(p) }
        }
        var hits: [Hit] = [], patterns: [Int: Pattern] = [:]
        for (z, size) in sizes.enumerated() {
            for (n, one) in plain.enumerated() {
                try step()
                let p = Pattern(edges, example, turn: one.turn, size: size)
                guard p.length > 0 else { continue }
                patterns[z * turns + n] = p
                let score = scores(p, edges)
                for v in 0..<height {
                    for u in 0..<width {
                        let s = score[v * width + u]
                        guard s >= least else { continue }
                        var top = true
                        for b in max(0, v - 1)...min(height - 1, v + 1) { for a in max(0, u - 1)...min(width - 1, u + 1) where score[b * width + a] > s { top = false } }
                        if top, whole(p, edges, u, v) { hits.append(Hit(x: u, y: v, score: s, turn: z * turns + n, size: size)) }
                    }
                }
            }
        }
        // The best first; what lies on places that are taken is a part of those, or the gap between them.
        var taken = [Bool](repeating: false, count: width * height), out: [(mark: CountMark, score: Float)] = []
        for v in 0..<height { for u in 0..<width where example.contains(CGPoint(x: Double(u), y: Double(v)), beyond: 0.5) { taken[v * width + u] = true } }
        for h in hits.sorted(by: { ($0.rank, $1.y, $1.x) > ($1.rank, $0.y, $0.x) }) where out.count < most - 1 {
            guard let p = patterns[h.turn] else { continue }
            var all = 0, old = 0, places: [Int] = []
            for i in p.dx.indices where p.near[i] {
                let a = h.x + p.dx[i], b = h.y + p.dy[i]
                guard a >= 0, b >= 0, a < width, b < height else { continue }
                places.append(b * width + a)
                guard p.own[i] else { continue }
                all += 1
                if taken[b * width + a] { old += 1 }
            }
            guard all > 0, Double(old) <= hidden * Double(all) else { continue }
            places.forEach { taken[$0] = true }
            out.append((CountMark(x: Double(h.x), y: Double(h.y), width: example.width * h.size, height: example.height * h.size, turn: slant(example.turn + p.turn)), h.score))
        }
        let least = clear(out.map(\.score)), like = out.filter { $0.score >= least }.map(\.mark)
        // The rest would be left out without a word.
        guard like.count < most - 1 else { throw CountSearch.tooMany }
        return [example] + like
    }

    /// If some are much more alike than all others, only those are the same kind of thing: circles among squares.
    private static func clear(_ scores: [Float]) -> Float {
        let s = scores.sorted(by: >)
        guard s.count > 3 else { return least }
        var widest: Float = 0, above = least
        for i in 2..<(s.count - 1) {
            let gap: Float = s[i] - s[i + 1]
            if gap > widest { (widest, above) = (gap, s[i]) }
        }
        return widest > 0.12 ? above : least
    }

    /// The same box with its upper side up again, as far as that goes: turned by no more than a half.
    private static func slant(_ a: Double) -> Double {
        let b = atan2(sin(a), cos(a))
        return abs(b) < 1e-9 ? 0 : b
    }

    // MARK: - The thing that was tapped

    /**
     A frame around the thing at [at], as far as its colour tells it from what is around: from the finger on,
     what looks alike is gathered, more and more loosely, and the shape that stays the same for longest and
     has the clearest edge is taken. If there is none, a frame of a usual size, for the user to fit.
     */
    static func around(_ at: CGPoint, in photo: CountPixels) -> CountMark {
        let w = photo.width, h = photo.height, long = Double(max(w, h))
        let x = min(w - 1, max(0, Int(at.x))), y = min(h - 1, max(0, Int(at.y))), all = w * h
        var usual = CountMark(x: Double(x) + 0.5, y: Double(y) + 0.5, width: long / 8, height: long / 8)
        guard w > 8, h > 8 else { return usual }
        var mine = [0, 0, 0], n = 0
        for b in max(0, y - 1)...min(h - 1, y + 1) { for a in max(0, x - 1)...min(w - 1, x + 1) {
            for c in 0..<3 { mine[c] += Int(photo.rgba[(b * w + a) * 4 + c]) }
            n += 1
        } }
        // How unlike the place under the finger each pixel is, and at which looseness it is reached: the least that a way to it needs.
        func unlike(_ i: Int) -> Int { (0..<3).map { abs(Int(photo.rgba[i * 4 + $0]) - mine[$0] / n) }.max() ?? 0 }
        var reached = [Int](repeating: 256, count: all), queues = [[Int]](repeating: [], count: 256)
        let start = y * w + x
        reached[start] = 0
        queues[0].append(start)
        var order: [Int] = [], areas = [Int](repeating: 0, count: 256), edges = [Int](repeating: 0, count: 256)
        for level in 0..<256 {
            var next = 0
            while next < queues[level].count {
                let i = queues[level][next]
                next += 1
                guard reached[i] == level else { continue }
                reached[i] = -level - 1
                order.append(i)
                let a = i % w, b = i / w
                if a == 0 || b == 0 || a == w - 1 || b == h - 1 { edges[level] += 1 }
                for (j, ok) in [(i - 1, a > 0), (i + 1, a < w - 1), (i - w, b > 0), (i + w, b < h - 1)] where ok && reached[j] >= 0 {
                    let need = max(level, unlike(j))
                    if need < reached[j] {
                        reached[j] = need
                        queues[need].append(j)
                    }
                }
            }
            areas[level] = order.count
            edges[level] += level > 0 ? edges[level - 1] : 0
            if order.count > all * 2 / 5 { for l in level..<256 { areas[l] = order.count }; break }
        }
        // For how much looser it stays nearly the same.
        var best = 0.0, chosen: Int?
        for level in 4..<200 where areas[level] >= max(30, all / 6000) && areas[level] <= all * 3 / 10 && edges[level] * 4 < Int(Double(areas[level]).squareRoot()) + 4 {
            var last = level
            while last + 1 < 256, Double(areas[last + 1]) <= Double(areas[level]) * 1.12 { last += 1 }
            // Of a ring in a ring the larger is more likely meant.
            let worth = Double(last - level) * pow(Double(areas[level]), 0.25)
            if worth > best { (best, chosen) = (worth, level) }
        }
        guard let chosen else { return usual }
        // Its outline, and the smallest box around that, at whatever slant.
        let inside = order.prefix(areas[chosen]).map { (Double($0 % w) + 0.5, Double($0 / w) + 0.5) }
        func box(_ turn: Double) -> CountMark {
            let c = cos(turn), s = sin(turn)
            var l = Double.infinity, r = -l, t = l, b = -l
            for (px, py) in inside {
                let u = px * c + py * s, v = -px * s + py * c
                (l, r, t, b) = (min(l, u), max(r, u), min(t, v), max(b, v))
            }
            let u = (l + r) / 2, v = (t + b) / 2
            return CountMark(x: u * c - v * s, y: u * s + v * c, width: r - l + 1, height: b - t + 1, turn: turn)
        }
        let level = box(0), slants = (1..<30).map { box(Double($0) * .pi / 60) }
        guard let small = slants.min(by: { $0.width * $0.height < $1.width * $1.height }) else { return level }
        // Only if that is clearly smaller: a coin has no slant.
        usual = small.width * small.height < level.width * level.height * 0.86 ? small : level
        // By no more than an eighth of a turn: its upper side stays its upper side.
        if usual.turn > .pi / 4 { usual = CountMark(x: usual.x, y: usual.y, width: usual.height, height: usual.width, turn: usual.turn - .pi / 2) }
        return usual
    }

    /// The likeness at each place, from -1 to 1; 0 where a quick look saw that it can't be [least].
    private static func scores(_ p: Pattern, _ e: Edges) -> [Float] {
        let w = e.width, h = e.height, few = max(1, p.dx.count / 150)
        // Inside the photo nothing of the pattern can be beyond its border: that is quicker to add up.
        let reach = max(p.dx.map(abs).max() ?? 0, p.dy.map(abs).max() ?? 0), steps = p.dx.indices.map { p.dy[$0] * w + p.dx[$0] }
        let power = stride(from: 0, to: p.dx.count, by: few).reduce(Float(0)) { $0 + p.x[$1] * p.x[$1] + p.y[$1] * p.y[$1] }
        var out = [Float](repeating: 0, count: w * h)
        out.withUnsafeMutableBufferPointer { out in
            let to = CountRows(out.baseAddress!)
            e.x.withUnsafeBufferPointer { ex in e.y.withUnsafeBufferPointer { ey in p.x.withUnsafeBufferPointer { px in p.y.withUnsafeBufferPointer { py in p.dx.withUnsafeBufferPointer { dx in p.dy.withUnsafeBufferPointer { dy in
                /// With every [few]th place only it is quicker, and less exact.
                func likeness(_ u: Int, _ v: Int, _ few: Int) -> Float {
                    var sum: Float = 0, own: Float = 0, there: Float = 0, all: Float = 0, i = 0
                    if u >= reach, v >= reach, u + reach < w, v + reach < h {
                        let here = v &* w &+ u, count = dx.count
                        steps.withUnsafeBufferPointer { steps in
                            while i < count {
                                let j = here &+ steps[i], x = ex[j], y = ey[j]
                                sum += x * px[i] + y * py[i]
                                own += x * x + y * y
                                i &+= few
                            }
                        }
                        let all = few == 1 ? p.length * p.length : power
                        return own > 0.04 * all ? sum / (own * all).squareRoot() : 0
                    }
                    while i < dx.count {
                        let a = u + dx[i], b = v + dy[i], power = px[i] * px[i] + py[i] * py[i]
                        all += power
                        if a >= 0, b >= 0, a < w, b < h {
                            let j = b * w + a, x = ex[j], y = ey[j]
                            sum += x * px[i] + y * py[i]
                            own += x * x + y * y
                            there += power
                        }
                        i += few
                    }
                    // Hardly any edges here, not even a faint copy; or too much of it is beyond the photo's border.
                    guard own > 0.04 * all, there > 0.6 * all else { return 0 }
                    return sum / (own * all).squareRoot()
                }
                // Every other place first; around the promising ones all, with everything.
                DispatchQueue.concurrentPerform(iterations: (h + 1) / 2) { half in
                    let v = half * 2
                    for u in stride(from: 0, to: w, by: 2) { to.start[v * w + u] = likeness(u, v, few) }
                }
                let rough = Array(UnsafeBufferPointer(start: to.start, count: w * h))
                DispatchQueue.concurrentPerform(iterations: h) { v in
                    for u in 0..<w {
                        var best: Float = 0
                        for b in stride(from: v & ~1, through: min(h - 1, v + (v & 1)), by: 2) { for a in stride(from: u & ~1, through: min(w - 1, u + (u & 1)), by: 2) { best = max(best, rough[b * w + a]) } }
                        to.start[v * w + u] = best > least * 0.75 ? likeness(u, v, 1) : 0
                    }
                }
            } } } } } }
        }
        return out
    }
}

/// Each row is written by one thread only.
private struct CountRows: @unchecked Sendable {
    let start: UnsafeMutablePointer<Float>
    init(_ start: UnsafeMutablePointer<Float>) { self.start = start }
}
