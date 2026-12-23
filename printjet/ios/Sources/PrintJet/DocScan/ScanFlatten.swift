import Foundation

/**
 Where a curved page lies in its picture: a grid of `across` x `down` cells that are all the same size
 on the flat page. [points] has x and y of each corner, row by row, in `unit`ths of the picture's width
 and height. [width] and [height] are the flat page's size in the picture's pixels.
 */
struct ScanFlat: Hashable, Codable, Sendable {
    static let across = 40, down = 20
    static let unit = 100_000.0

    var width: Int
    var height: Int
    var points: [Int]

    var isSound: Bool { width > 0 && height > 0 && points.count == (Self.across + 1) * (Self.down + 1) * 2 }

    /// The place in the picture (0...1 of its width and height) of a place on the flat page (0...1 as well).
    func at(_ x: Double, _ y: Double) -> CGPoint {
        let gx = min(max(x, 0), 1) * Double(Self.across), gy = min(max(y, 0), 1) * Double(Self.down)
        let i = min(Int(gx), Self.across - 1), j = min(Int(gy), Self.down - 1), tx = gx - Double(i), ty = gy - Double(j)
        let p = (j * (Self.across + 1) + i) * 2, q = p + (Self.across + 1) * 2
        return points.withUnsafeBufferPointer { v in
            func one(_ c: Int) -> Double {
                ((Double(v[p + c]) * (1 - tx) + Double(v[p + c + 2]) * tx) * (1 - ty) + (Double(v[q + c]) * (1 - tx) + Double(v[q + c + 2]) * tx) * ty) / Self.unit
            }
            return CGPoint(x: one(0), y: one(1))
        }
    }
}

extension ScanRaster {
    /// The page in this picture made flat, as a new one of [w] x [h] pixels.
    func flattened(_ flat: ScanFlat, _ w: Int, _ h: Int) -> ScanRaster {
        drawn(w, h) { x, y in
            let p = flat.at(x / Double(w), y / Double(h))
            return CGPoint(x: p.x * Double(self.width), y: p.y * Double(self.height))
        }
    }
}

/// A place or a way, to calculate with.
typealias ScanSpot = SIMD2<Double>

extension SIMD2<Double> {
    var long: Double { (x * x + y * y).squareRoot() }
}

/**
 Finds how a page is bent, by its lines of text: they are straight on paper, so what is curved about them
 in the picture is the paper. A sheet that is curved in one direction (as a book's page or a rolled or
 folded sheet is) and a camera above it are fitted to the lines, and the sheet is then unrolled. No
 trained model.

 It says nothing (nil) rather than something uncertain: when the lines are straight, too few, or don't
 agree on one shape.
 */
enum ScanFlatten {
    /// Pixels along the copy that is looked at.
    static let edge = 1600.0
    /// Bent by less than this part of the page's height, the page counts as flat.
    static let straight = 0.004
    /// A phone's main camera: 26 mm on film.
    static let lens = 0.75
    static let few = 5
    /// More than the crop: a bent page's edge runs in and out of it.
    private static let beyond = 0.06

    static func find(_ photo: ScanRaster, corners: Corners? = nil, scale: Double = 1, lens: Double = lens) -> ScanFlat? { find(photo, corners: corners, scale: scale, lens: lens) {} }

    /**
     The shape of the page between [corners] (nil: the whole picture) in [photo], which is a copy of a
     picture [scale] times as large; nil if it is flat, or if there is too little to go by. [lens]: the
     camera's focal length as a part of the picture's longer edge. [check] is called between the steps
     and may throw to end it.
     */
    static func find(_ photo: ScanRaster, corners: Corners? = nil, scale: Double = 1, lens: Double = lens, check: () throws -> Void) rethrows -> ScanFlat? {
        let area = corners ?? Corners(whole: CGSize(width: photo.width, height: photo.height))
        let size = area.size, sight = ScanSight(area), beyond = corners == nil ? 0 : beyond
        let s = min(1, edge / Double(max(size.width, size.height)))
        let w = Int((Double(size.width) * s * (1 + 2 * beyond)).rounded()), h = Int((Double(size.height) * s * (1 + 2 * beyond)).rounded())
        guard w >= 200, h >= 200 else { return nil }
        func place(_ x: Double, _ y: Double) -> ScanSpot {
            let p = sight.at(x / Double(w) * (1 + 2 * beyond) - beyond, y / Double(h) * (1 + 2 * beyond) - beyond)
            return ScanSpot(Double(p.x), Double(p.y))
        }
        // Beside the picture there is nothing: the copy is empty there. Halved first, or thin letters would be skipped.
        let by = max(1, Int(1 / s)), small = photo.smaller(by)
        let copy = small.drawn(w, h, outside: 0) { x, y in
            let p = sight.at(x / Double(w) * (1 + 2 * beyond) - beyond, y / Double(h) * (1 + 2 * beyond) - beyond)
            return CGPoint(x: p.x / CGFloat(by), y: p.y / CGFloat(by))
        }
        try check()
        // How much of the copy is beside the crop, at each side.
        let beside = beyond / (1 + 2 * beyond)
        let upright = ScanLines(copy, beside: beside)
        try check()
        // A page lying on its side has its lines from top to bottom.
        let side = ScanRaster(width: h, height: w)
        for y in 0..<w { for x in 0..<h { side[x, y] = copy[w - 1 - y, x] } }
        let lying = ScanLines(side, beside: beside)
        try check()
        let turned = lying.score > upright.score, lines = turned ? lying : upright
        let lw = turned ? h : w, lh = turned ? w : h
        guard lines.all.count >= few, ScanLines.length(lines.all) > Double(lw) * 1.5 else { return nil }

        // From here on x runs along the lines of text, for the camera too.
        let mx = Double(photo.width) / 2, my = Double(photo.height) / 2, far = lens * Double(max(photo.width, photo.height))
        func toCamera(_ p: ScanSpot) -> ScanSpot { turned ? ScanSpot((p.y - my) / far, (mx - p.x) / far) : ScanSpot((p.x - mx) / far, (p.y - my) / far) }
        func toPhoto(_ p: ScanSpot) -> ScanSpot { turned ? ScanSpot(mx - p.y * far, p.x * far + my) : ScanSpot(p.x * far + mx, p.y * far + my) }
        func seen(_ p: ScanSpot) -> ScanSpot { toCamera(turned ? place(Double(w) - p.y, p.x) : place(p.x, p.y)) }

        let c = area.all.map { toCamera(ScanSpot(Double($0.x), Double($0.y))) }
        let frame = turned ? [c[1], c[2], c[3], c[0]] : c
        guard let sheet = try ScanSheet.fit(lines.enough, seen, frame, cut: corners == nil, Double(lw), Double(lh), check) else { return nil }
        try check()
        func unrolled(_ ink: [ScanSpot]) -> ScanFlat? { sheet.unrolled(frame, ink.map(seen), Double(photo.width), Double(photo.height), turned, toPhoto) }
        // A page number in the corner belongs on the flat page, too. But in a crop there may be specks of the
        // table: if they lead nowhere, the lines alone say how far the page goes.
        guard var flat = unrolled(lines.ink) ?? (corners == nil ? nil : unrolled(lines.around)) else { return nil }
        flat.width = Int((Double(flat.width) * scale).rounded())
        flat.height = Int((Double(flat.height) * scale).rounded())
        return flat
    }
}

/// A line of text as points along it, from left to right, in the copy's pixels.
struct ScanTextRow {
    var at: [ScanSpot]
    /// Where its first and last letter end.
    var left: ScanSpot
    var right: ScanSpot
}

/// The lines of text in a picture, and where else there is something on the page.
struct ScanLines {
    var all: [ScanTextRow] = []
    /// What may be the sheet's upper and lower edge.
    var edges: [ScanTextRow] = []
    /// The usual height of a small letter.
    var letter = 0.0
    /// How much it looks like text in this direction.
    var score = 0.0
    var ink: [ScanSpot] = []

    /// Points on lines that are enough to go by.
    private static let enough = 3000

    static func length(_ rows: [ScanTextRow]) -> Double { rows.reduce(0) { $0 + $1.right.x - $1.left.x } }

    /// As many of the lines as are enough, from all over the page: with all those of a newspaper's page the search takes almost twice as long.
    var enough: ScanLines {
        let each = (all.reduce(0) { $0 + $1.at.count } + Self.enough - 1) / Self.enough
        guard each > 1 else { return self }
        var some = self
        some.all = all.sorted { $0.at[$0.at.count / 2].y < $1.at[$1.at.count / 2].y }.enumerated().filter { $0.offset % each == 0 }.map(\.element)
        return some
    }

    /// Where the lines themselves are: above and below each of their points.
    var around: [ScanSpot] { all.flatMap { $0.at.flatMap { [ScanSpot($0.x, $0.y - letter), ScanSpot($0.x, $0.y + letter)] } } }

    private struct Spot {
        var left: Int, top: Int, right: Int, bottom: Int, size: Int
        var w: Int { right - left + 1 }
        var h: Int { bottom - top + 1 }
        var x: Double { Double(left + right) / 2 }
        var y: Double { Double(top + bottom) / 2 }
    }

    /// [beside]: how much of the width and height is beside the crop, at each side. What is mostly there is a table or was cropped away, and says nothing about the page.
    init(_ p: ScanRaster, beside: Double) {
        let w = p.width, h = p.height
        func isCropped(_ x: Double, _ y: Double) -> Bool { x >= Double(w) * beside && x <= Double(w) * (1 - beside) && y >= Double(h) * beside && y <= Double(h) * (1 - beside) }
        let dark = Self.ink(p), spots = Self.spots(dark, w, h).filter { $0.size >= 6 }, tallest = max(w, h) / 14
        func isInside(_ s: Spot) -> Bool { s.left > 1 && s.right < w - 2 && s.top > 1 && s.bottom < h - 2 }
        let letters = spots.filter { $0.h >= 4 && $0.h <= tallest && $0.w < w / 3 && isInside($0) }
        let rules = Self.trace(w, jump: 1, least: Double(w) * 0.3) { x in Self.runs(dark, w, h, x, max(3, h / 300)) }
            .filter { r in r.at.filter { isCropped($0.x, $0.y) }.count * 2 >= r.at.count }
        guard letters.count >= 30 || rules.count >= ScanFlatten.few else { return }
        let letter = letters.isEmpty ? Double(h) / 100 : Double(letters.map(\.h).sorted()[letters.count / 2])
        self.letter = letter
        let marks = spots.filter { isInside($0) && Double($0.h) > letter * 0.6 }
        var chains = Self.chains(letters.filter { Double($0.h) > letter * 0.55 && $0.w < $0.h * 25 }, letter)
            .filter { c in c.filter { isCropped($0.x, $0.y) }.count * 2 >= c.count }
        let close = chains.reduce(0) { n, c in n + zip(c, c.dropFirst()).filter { Double($1.left - $0.right) < letter * 0.7 }.count }
        chains = Self.join(chains, letter, letter * 5)
        func found() -> [ScanTextRow] { chains.compactMap { Self.row($0, dark, w, h) }.filter { $0.right.x - $0.left.x > max(letter * 5, Double(w) * 0.05) } }
        var rows = found()
        // The cells of a table are short, but those beside each other make a line.
        if rows.count < ScanFlatten.few || Self.length(rows) < Double(w * 3) || rows.map(\.right.x).max()! - rows.map(\.left.x).min()! < Double(w) * 0.5 {
            chains = Self.join(chains.filter { $0.count > 2 }, letter, letter * 24)
            rows = found()
        }
        ink = marks.flatMap { m in
            let (l, t, r, b) = (Double(m.left), Double(m.top), Double(m.right), Double(m.bottom))
            return [ScanSpot(l, t), ScanSpot(r, t), ScanSpot(r, b), ScanSpot(l, b)]
        }
        let zone = h * 3 / 20
        edges = [0, h - zone].compactMap { top in
            Self.trace(w, jump: 2, least: Double(w) * 0.5) { x in Self.steps(p, max(8, top), min(h - 8, top + zone), x) }.max { $0.right.x - $0.left.x < $1.right.x - $1.left.x }
        }
        all = rows + rules
        score = Double(close) + Double(rules.count) * 20
    }

    /**
     Thin lines that run across the picture: [at] gives the heights at which there may be one in column
     x, and those of neighbouring columns belong together if they are at most [jump] apart.
     */
    private static func trace(_ w: Int, jump: Double, least: Double, _ at: (Int) -> [Double]) -> [ScanTextRow] {
        struct Track { var x: [Int], y: [Double] }
        var open: [Track] = [], done: [Track] = []
        func isLong(_ t: Track) -> Bool { Double(t.x.last! - t.x.first!) > least }
        for x in 2..<w - 2 {
            var free = at(x), going: [Track] = []
            for var t in open {
                if let i = free.indices.min(by: { abs(free[$0] - t.y.last!) < abs(free[$1] - t.y.last!) }), abs(free[i] - t.y.last!) <= jump + Double(x - t.x.last!) * 0.4 {
                    t.x.append(x)
                    t.y.append(free.remove(at: i))
                }
                if x - t.x.last! > 8 { if isLong(t) { done.append(t) } } else { going.append(t) }
            }
            open = going + free.map { Track(x: [x], y: [$0]) }
        }
        done += open.filter(isLong)
        return done.filter { Double($0.x.count) > Double($0.x.last! - $0.x.first!) * 0.8 }.map { t in
            let n = max(6, (t.x.last! - t.x.first!) / 25), size = t.x.count
            let at = (0..<n).map { k -> ScanSpot in
                let piece = (k * size + n - 1) / n..<((k + 1) * size + n - 1) / n
                return ScanSpot(Double(t.x[piece].reduce(0, +)), t.y[piece].reduce(0, +)) / Double(piece.count)
            }
            return ScanTextRow(at: at, left: ScanSpot(Double(t.x.first!), t.y.first!), right: ScanSpot(Double(t.x.last!), t.y.last!))
        }
    }

    /// The middles of the dark runs of at most [thin] pixels in a column.
    private static func runs(_ dark: [Bool], _ w: Int, _ h: Int, _ x: Int, _ thin: Int) -> [Double] {
        var found: [Double] = [], from = -1
        for y in 0...h {
            let on = y < h && dark[y * w + x]
            if on, from < 0 { from = y }
            if !on, from >= 0 {
                if y - from <= thin { found.append(Double(from + y - 1) / 2) }
                from = -1
            }
        }
        return found
    }

    /// Where a column gets much brighter or darker at once.
    private static func steps(_ p: ScanRaster, _ top: Int, _ bottom: Int, _ x: Int) -> [Double] {
        guard bottom > top else { return [] }
        // Plain loops: the Mac's compiler gives up on the short form.
        var grey: [Int] = [], step: [Int] = []
        for y in (top - 4)..<(bottom + 4) { grey.append(ScanRaster.luma(p[x - 1, y]) + ScanRaster.luma(p[x, y]) + ScanRaster.luma(p[x + 1, y])) }
        for y in 0..<(bottom - top) {
            var apart = 0
            for i in 0..<4 { apart += grey[y + i] - grey[y + 4 + i] }
            step.append(abs(apart) / 12)
        }
        return step.indices.filter { y in
            step[y] > 24 && (max(0, y - 3)...min(step.count - 1, y + 3)).allSatisfy { step[$0] < step[y] || step[$0] == step[y] && $0 >= y }
        }.map { Double(top + $0) - 0.5 }
    }

    /// What is clearly darker than the paper around it.
    private static func ink(_ p: ScanRaster) -> [Bool] {
        let w = p.width, h = p.height
        // Beside the picture there is nothing: as white as can be.
        let grey = (0..<w * h).map { i in Int32(p.pixels[i] >> 24 < 128 ? 255 : ScanRaster.luma(p.pixels[i])) }
        var sums = [Int32](repeating: 0, count: (w + 1) * (h + 1))
        for y in 0..<h {
            var row: Int32 = 0
            for x in 0..<w {
                row += grey[y * w + x]
                sums[(y + 1) * (w + 1) + x + 1] = sums[y * (w + 1) + x + 1] + row
            }
        }
        let r = max(w, h) / 64
        return [Bool](unsafeUninitializedCapacity: w * h) { out, count in
            for y in 0..<h {
                let y0 = max(0, y - r) * (w + 1), y1 = min(h, y + r + 1) * (w + 1), rows = min(h, y + r + 1) - max(0, y - r)
                for x in 0..<w {
                    let x0 = max(0, x - r), x1 = min(w, x + r + 1)
                    let mean = (sums[y1 + x1] - sums[y0 + x1] - sums[y1 + x0] + sums[y0 + x0]) / Int32(rows * (x1 - x0))
                    (out.baseAddress! + y * w + x).initialize(to: Float(grey[y * w + x]) < Float(mean) * 0.86 - 4)
                }
            }
            count = w * h
        }
    }

    /// Dark pixels that hang together.
    private static func spots(_ dark: [Bool], _ w: Int, _ h: Int) -> [Spot] {
        var name = [Int32](repeating: 0, count: w * h), parent: [Int32] = [0]
        func root(_ i: Int32) -> Int32 {
            var r = i
            while parent[Int(r)] != r {
                parent[Int(r)] = parent[Int(parent[Int(r)])]
                r = parent[Int(r)]
            }
            return r
        }
        for y in 0..<h {
            for x in 0..<w where dark[y * w + x] {
                let i = y * w + x
                var mine: Int32 = 0
                func meet(_ n: Int32) {
                    guard n != 0 else { return }
                    let a = root(n)
                    if mine == 0 { mine = a } else if a != mine {
                        parent[Int(max(a, mine))] = min(a, mine)
                        mine = min(a, mine)
                    }
                }
                if x > 0 { meet(name[i - 1]) }
                if y > 0 {
                    if x > 0 { meet(name[i - w - 1]) }
                    meet(name[i - w])
                    if x < w - 1 { meet(name[i - w + 1]) }
                }
                if mine == 0 {
                    mine = Int32(parent.count)
                    parent.append(mine)
                }
                name[i] = mine
            }
        }
        var at = [Int](repeating: -1, count: parent.count), found: [Spot] = []
        for i in name.indices where name[i] != 0 {
            let x = i % w, y = i / w, r = Int(root(name[i]))
            if at[r] < 0 {
                at[r] = found.count
                found.append(Spot(left: x, top: y, right: x, bottom: y, size: 1))
            } else {
                found[at[r]].left = min(found[at[r]].left, x)
                found[at[r]].right = max(found[at[r]].right, x)
                found[at[r]].bottom = y
                found[at[r]].size += 1
            }
        }
        return found
    }

    /// Rows of letters: each goes on with the nearest to its right that has it as the nearest to its left.
    private static func chains(_ letters: [Spot], _ letter: Double) -> [[Spot]] {
        let all = letters.sorted { $0.left < $1.left }, cell = max(8, Int(letter * 4))
        var shelves: [Int: [Int]] = [:]
        for (i, s) in all.enumerated() { for k in s.top / cell...s.bottom / cell { shelves[k, default: []].append(i) } }
        var after = [(to: Int, cost: Double)](repeating: (-1, .infinity), count: all.count), ahead = after
        for (i, s) in all.enumerated() {
            let size = max(letter, min(Double(s.h), letter * 4)), reach = size * 2.6
            var seen: Set<Int> = []
            for k in Int((Double(s.top - Int(reach)) / Double(cell)).rounded(.down))...(s.bottom + Int(reach)) / cell {
                guard let shelf = shelves[k] else { continue }
                var low = 0, high = shelf.count
                while low < high {
                    let middle = (low + high) / 2
                    if all[shelf[middle]].left <= s.left { low = middle + 1 } else { high = middle }
                }
                for j in shelf[low...] {
                    let o = all[j], gap = Double(o.left - s.right)
                    if gap > reach { break }
                    guard j != i, seen.insert(j).inserted, gap >= -Double(min(s.w, o.w)) * 0.5, o.x > s.x, Double(max(o.h, s.h)) <= 3.2 * Double(min(o.h, s.h)) else { continue }
                    // How far its body is above or below this one's, beyond what tall letters explain.
                    let off = min(abs(o.y - s.y), Double(min(abs(o.bottom - s.bottom), abs(o.top - s.top))) * 1.3)
                    guard off <= size * 0.45 + 0.5 * max(0, gap), Double(min(o.bottom, s.bottom) - max(o.top, s.top)) >= -size * 0.3 else { continue }
                    let cost = max(0, gap) + 1.5 * off
                    if cost < after[i].cost { after[i] = (j, cost) }
                    if cost < ahead[j].cost { ahead[j] = (i, cost) }
                }
            }
        }
        func next(_ i: Int) -> Int? { after[i].to >= 0 && ahead[after[i].to].to == i ? after[i].to : nil }
        func isFirst(_ i: Int) -> Bool { ahead[i].to < 0 || after[ahead[i].to].to != i }
        return all.indices.filter { isFirst($0) && next($0) != nil }.map { first in sequence(first: first, next: next).map { all[$0] } }
    }

    /// Puts pieces of the same line together: one that begins where another one, going on as it does, would get to, no more than [widest] away.
    private static func join(_ chains: [[Spot]], _ letter: Double, _ widest: Double) -> [[Spot]] {
        func line(_ part: ArraySlice<Spot>) -> (slope: Double, base: Double) {
            let mx = part.reduce(0) { $0 + $1.x } / Double(part.count), my = part.reduce(0) { $0 + $1.y } / Double(part.count)
            var a = 0.0, b = letter * letter * 4
            for s in part {
                a += (s.x - mx) * (s.y - my)
                b += (s.x - mx) * (s.x - mx)
            }
            return (a / b, my - a / b * mx)
        }
        var open = chains.sorted { $0[0].left < $1[0].left }, begins = open.map { line($0.prefix(12)) }
        var i = 0
        while i < open.count {
            let (slope, base) = line(open[i].suffix(12)), end = open[i].last!.right
            var best: (at: Int, cost: Double)?
            for j in open.indices where j != i {
                let gap = open[j][0].left - end
                guard gap >= Int(-letter), gap <= Int(widest) else { continue }
                let x = Double(end + open[j][0].left) / 2, off = abs(slope * x + base - begins[j].slope * x - begins[j].base)
                let cost = off + Double(gap) * 0.2
                if off < letter * 0.6, abs(slope - begins[j].slope) < 0.35, cost < best?.cost ?? .infinity { best = (j, cost) }
            }
            guard let next = best?.at else {
                i += 1
                continue
            }
            open[i] += open[next]
            open.remove(at: next)
            begins.remove(at: next)
            if next < i { i -= 1 }
        }
        return open
    }

    /**
     Points along a line of text. How high the line is at each place is found by laying a short piece of
     it over the whole line's own average, row by row: that works for every script, and a tall or a
     hanging letter doesn't move it.
     */
    private static func row(_ chain: [Spot], _ dark: [Bool], _ w: Int, _ h: Int) -> ScanTextRow? {
        let size = Double(chain.map(\.h).sorted()[chain.count / 2]), from = Double(chain[0].left), to = Double(chain.map(\.right).max()!)
        let n = min(max(Int((to - from) / max(3, size * 1.5)), 6), 36)
        guard (to - from) / Double(n) >= 2 else { return nil }
        let xs = (0..<n).map { from + (Double($0) + 0.5) * (to - from) / Double(n) }
        // First the letters' middles, the mean of those around.
        var ys = xs.map { x -> Double in
            var reach = size * 3, near: [Double] = []
            while near.isEmpty {
                near = chain.filter { abs($0.x - x) < reach + Double($0.w / 2) }.map(\.y).sorted()
                reach *= 1.5
            }
            return near[near.count / 2] * 0.5 + near.reduce(0, +) / Double(near.count) * 0.5
        }
        let up = max(5, Int(size * 1.4)), most = max(3, Int(size * 0.8)), high = 2 * (up + most) + 1
        var weight = [Int](repeating: 0, count: n)
        // Between the cells of a table there is nothing to go by but its rules, and they aren't this line.
        var isBare = [Bool](repeating: false, count: n)
        for _ in 0..<3 {
            let was = ys
            for i in 1..<n - 1 { ys[i] = (was[i - 1] + 2 * was[i] + was[i + 1]) / 4 }
            var profiles = [Double](repeating: 0, count: n * high)
            for i in 0..<n {
                weight[i] = 0
                let x0 = max(0, Int(xs[i] - size * 2.3)), x1 = min(w - 1, Int(xs[i] + size * 2.3))
                guard x0 <= x1 else { continue }
                for x in x0...x1 {
                    // Along the line as it is known so far.
                    let at = min(max((Double(x) - xs[0]) / (xs[1] - xs[0]), 0), Double(n) - 1.001), k = Int(at)
                    let middle = Int((ys[k] + (ys[k + 1] - ys[k]) * (at - Double(k))).rounded())
                    for d in -up - most...up + most where middle + d >= 0 && middle + d < h && dark[(middle + d) * w + x] {
                        profiles[i * high + d + up + most] += 1
                        if abs(d) <= up { weight[i] += 1 }
                    }
                }
            }
            let least = weight.sorted()[n / 2] / 4
            for i in 0..<n where weight[i] <= least { isBare[i] = true }
            let mean = (0..<high).map { d in (0..<n).reduce(0) { $0 + profiles[$1 * high + d] } / Double(n) }
            for i in 0..<n where !isBare[i] {
                let fits = (0...2 * most).map { s -> Double in
                    var a = 0.0, b = 0.001
                    for d in -up...up {
                        let p = profiles[i * high + d + s + up]
                        a += p * mean[d + up + most]
                        b += p * p
                    }
                    return a / b.squareRoot()
                }
                func worth(_ s: Int) -> Double { fits[s] - Double(abs(s - most)) * 0.002 * fits[most] }
                var best = 0
                for s in fits.indices where worth(s) > worth(best) { best = s }
                // Between two pixels: the top of the curve through three of them.
                var more = 0.0
                if best > 0, best < fits.count - 1 {
                    let bend = 2 * (fits[best - 1] - 2 * fits[best] + fits[best + 1])
                    more = (fits[best - 1] - fits[best + 1]) / (abs(bend) < 1e-6 ? 1 : bend)
                }
                ys[i] += Double(best - most) + min(max(more, -0.5), 0.5)
            }
        }
        let good = (0..<n).filter { !isBare[$0] }
        guard good.count >= 6 else { return nil }
        return ScanTextRow(at: good.map { ScanSpot(xs[$0], ys[$0]) }, left: ScanSpot(from, ys[0]), right: ScanSpot(to, ys[n - 1]))
    }
}
