import Foundation

/**
 Finds the edges of a sheet or a card in a photo without Vision, which doesn't work on every device: the
 strongest straight lines in the picture, then the four of them that hold an evenly brighter (or evenly
 darker) area with an edge along all its sides. The largest such area wins, so a table or a picture
 printed on the page doesn't.
 */
enum ScanPaperFinder {
    /// Long edge of the copy that is searched.
    private static let edge = 480.0
    /// How many lines of each direction are tried.
    private static let most = 12
    private static let turns = 180
    private static let cosines = (0..<turns).map { cos(Double($0) * .pi / Double(turns)) }
    private static let sines = (0..<turns).map { sin(Double($0) * .pi / Double(turns)) }
    /// The least change from one pixel to the next that counts as an edge, of 255.
    private static let least: Float = 2.5
    /// The least part of the picture a sheet takes.
    private static let smallest = 0.12
    /// The least part of a side, and of all sides together, that must lie on an edge.
    private static let side = 0.5, all = 0.72
    /// What a side at the picture's own edge counts.
    private static let border = 0.6

    /// The corners in the picture's pixels, or nil if it isn't sure. A picture of 1000 pixels is enough; off the main thread.
    /// [fits]: what is looked for has a known shape, as a card has: a larger outline of another shape doesn't hide it.
    static func find(_ picture: ScanRaster, where fits: ((Corners) -> Bool)? = nil) -> Corners? {
        let scale = Double(max(picture.width, picture.height)) / edge
        let w = Int((Double(picture.width) / scale).rounded()), h = Int((Double(picture.height) / scale).rounded())
        guard w >= 40, h >= 40 else { return nil }
        let half = picture.smaller(max(1, Int(scale)))
        let kx = Double(half.width) / Double(w), ky = Double(half.height) / Double(h)
        let small = half.drawn(w, h) { CGPoint(x: $0 * kx, y: $1 * ky) }
        return search(small, fits).map { c in
            Corners(c.all.map { CGPoint(x: min(max($0.x * scale, 0), CGFloat(picture.width)), y: min(max($0.y * scale, 0), CGFloat(picture.height))) })
        }
    }

    private static func search(_ p: ScanRaster, _ fits: ((Corners) -> Bool)?) -> Corners? {
        let w = p.width, h = p.height, edges = Edges(p), lines = edges.lines()
        // A sheet may run out of the picture on one side: there the picture's edge is its side.
        let flats = lines.filter(\.isFlat).prefix(most) + [Line(.pi / 2, 0), Line(.pi / 2, Double(h - 1))]
        let uprights = lines.filter { !$0.isFlat }.prefix(most) + [Line(0, 0), Line(0, Double(w - 1))]
        let apart = CGFloat(min(w, h)) * 0.15
        var best: [CGPoint]?, score = 0.0
        for a in flats.indices {
            for b in flats.indices where b > a {
                for c in uprights.indices {
                    for d in uprights.indices where d > c {
                        guard [flats[a], flats[b], uprights[c], uprights[d]].filter(\.isBorder).count <= 1 else { continue }
                        let (top, bottom) = flats[a].y(at: Double(w) / 2) < flats[b].y(at: Double(w) / 2) ? (flats[a], flats[b]) : (flats[b], flats[a])
                        let (left, right) = uprights[c].x(at: Double(h) / 2) < uprights[d].x(at: Double(h) / 2) ? (uprights[c], uprights[d]) : (uprights[d], uprights[c])
                        guard let q0 = top.cross(left), let q1 = top.cross(right), let q2 = bottom.cross(right), let q3 = bottom.cross(left) else { continue }
                        let quad = [q0, q1, q2, q3]
                        guard quad.allSatisfy({ $0.x >= -2 && $0.y >= -2 && $0.x <= CGFloat(w + 1) && $0.y <= CGFloat(h + 1) }) else { continue }
                        let points = quad.map { CGPoint(x: min(max($0.x, 0), CGFloat(w - 1)), y: min(max($0.y, 0), CGFloat(h - 1))) }
                        guard Corners(points).isSound(apart: apart), fits?(Corners(points)) ?? true else { continue }
                        let share = area(points) / Double(w * h)
                        guard share >= smallest, let around = edges.around(points, [top, right, bottom, left].map(\.isBorder)), around + share * 0.6 > score else { continue }
                        (best, score) = (points, around + share * 0.6)
                    }
                }
            }
        }
        return best.flatMap(edges.fitted).flatMap { $0.isSound(apart: apart) ? $0 : nil }
    }

    private static func area(_ p: [CGPoint]) -> Double { abs(p.indices.reduce(0.0) { $0 + Double(p[$1].x * p[($1 + 1) % 4].y - p[($1 + 1) % 4].x * p[$1].y) }) / 2 }

    /// The points with x cos + y sin = [far]; [turn] is the direction across the line.
    private struct Line {
        let turn: Double, far: Double, isBorder: Bool
        init(_ turn: Double, _ far: Double, isBorder: Bool = true) { (self.turn, self.far, self.isBorder) = (turn, far, isBorder) }
        var isFlat: Bool { abs(sin(turn)) > abs(cos(turn)) }
        func y(at x: Double) -> Double { (far - x * cos(turn)) / sin(turn) }
        func x(at y: Double) -> Double { (far - y * sin(turn)) / cos(turn) }
        func cross(_ o: Line) -> CGPoint? {
            let d = cos(turn) * sin(o.turn) - sin(turn) * cos(o.turn)
            return abs(d) < 0.3 ? nil : CGPoint(x: (far * sin(o.turn) - o.far * sin(turn)) / d, y: (o.far * cos(turn) - far * cos(o.turn)) / d)
        }
    }

    /// Where the picture changes, how much and in which direction (towards the brighter side), thinned to lines of one pixel.
    private struct Edges {
        let w: Int, h: Int
        private(set) var dx: [Float], dy: [Float], on: [Bool]

        init(_ p: ScanRaster) {
            let (w, h) = (p.width, p.height)
            var dx = [Float](repeating: 0, count: w * h), dy = dx, size = dx
            for c in 0..<3 {
                let v = Self.blurred((0..<w * h).map { Float(ScanRaster.part(p.pixels[$0], c)) }, w, h)
                for y in 1..<h - 1 {
                    for x in 1..<w - 1 {
                        let i = y * w + x
                        let gx = (v[i - w + 1] + 2 * v[i + 1] + v[i + w + 1] - v[i - w - 1] - 2 * v[i - 1] - v[i + w - 1]) / 8
                        let gy = (v[i + w - 1] + 2 * v[i + w] + v[i + w + 1] - v[i - w - 1] - 2 * v[i - w] - v[i - w + 1]) / 8
                        // The colour in which the edge is clearest: white paper on light wood shows in blue.
                        let s = (gx * gx + gy * gy).squareRoot()
                        if s > size[i] { (size[i], dx[i], dy[i]) = (s, gx, gy) }
                    }
                }
            }
            let limit = max(ScanPaperFinder.least, size.sorted()[Int(Float(size.count) * 0.8)])
            var on = [Bool](repeating: false, count: w * h)
            for y in 1..<h - 1 {
                for x in 1..<w - 1 {
                    let i = y * w + x
                    guard size[i] >= limit else { continue }
                    let step = Int((dy[i] / size[i]).rounded()) * w + Int((dx[i] / size[i]).rounded())
                    on[i] = size[i] >= size[i - step] && size[i] >= size[i + step]
                }
            }
            (self.w, self.h, self.dx, self.dy, self.on) = (w, h, dx, dy, on)
        }

        private static func blurred(_ v: [Float], _ w: Int, _ h: Int) -> [Float] {
            var across = v, out = v
            for y in 0..<h { for x in 0..<w {
                func of(_ d: Int) -> Float { v[y * w + min(max(x + d, 0), w - 1)] }
                across[y * w + x] = (of(-2) + 4 * of(-1) + 6 * of(0) + 4 * of(1) + of(2)) / 16
            } }
            for y in 0..<h { for x in 0..<w {
                func of(_ d: Int) -> Float { across[min(max(y + d, 0), h - 1) * w + x] }
                out[y * w + x] = (of(-2) + 4 * of(-1) + 6 * of(0) + 4 * of(1) + of(2)) / 16
            } }
            return out
        }

        /// The strongest lines, by voting: each edge pixel for the lines through it that run as it does.
        func lines() -> [Line] {
            let turns = ScanPaperFinder.turns, reach = Int(hypot(Double(w), Double(h))) + 2, long = reach * 2
            var votes = [Int32](repeating: 0, count: turns * long)
            for i in on.indices where on[i] {
                let own = atan2(Double(dy[i]), Double(dx[i])), at = Int(((own < 0 ? own + .pi : own) / .pi * Double(turns)).rounded())
                for k in at - 4...at + 4 {
                    let turn = (k + turns) % turns, far = Double(i % w) * ScanPaperFinder.cosines[turn] + Double(i / w) * ScanPaperFinder.sines[turn]
                    votes[turn * long + min(max(Int((far + Double(reach)).rounded()), 0), long - 1)] += 1
                }
            }
            var found: [Line] = []
            for _ in 0..<ScanPaperFinder.most * 4 {
                var best = 0
                votes.withUnsafeBufferPointer { v in for i in 0..<v.count where v[i] > v[best] { best = i } }
                guard votes[best] >= Int32(min(w, h) / 6), votes[best] > 0 else { break }
                let turn = best / long, far = best % long
                found.append(Line(Double(turn) * .pi / Double(turns), Double(far - reach), isBorder: false))
                // What is next to it is the same line again.
                for a in turn - 5...turn + 5 {
                    let row = (a + turns) % turns, centre = (0..<turns).contains(a) ? far : 2 * reach - far
                    for f in centre - 6...centre + 6 where f >= 0 && f < long { votes[row * long + f] = 0 }
                }
            }
            return found
        }

        /// How well the outline [points] follows edges, 0 to 1: on all sides, with the inside brighter
        /// all around or darker all around. Nil if one side has none.
        func around(_ points: [CGPoint], _ borders: [Bool]) -> Double? {
            var brighter = [Double](repeating: ScanPaperFinder.border, count: 4), darker = brighter
            for side in 0..<4 where !borders[side] {
                let a = points[side], b = points[(side + 1) % 4], long = Double(a.far(b))
                let ax = Double(b.x - a.x) / long, ay = Double(b.y - a.y) / long
                // To the inside: the points go round clockwise.
                let ix = -ay, iy = ax, steps = max(12, Int(long / 3))
                var plus = 0, minus = 0
                for s in 0..<steps {
                    let far = long * (Double(s) + 0.5) / Double(steps), px = Double(a.x) + ax * far, py = Double(a.y) + ay * far
                    for off in -2...2 {
                        let x = Int((px + ix * Double(off)).rounded()), y = Int((py + iy * Double(off)).rounded())
                        guard x >= 0, x < w, y >= 0, y < h, on[y * w + x] else { continue }
                        let gx = Double(dx[y * w + x]), gy = Double(dy[y * w + x]), across = (gx * ix + gy * iy) / hypot(gx, gy)
                        if abs(across) > 0.9 {
                            if across > 0 { plus += 1 } else { minus += 1 }
                            break
                        }
                    }
                }
                (brighter[side], darker[side]) = (Double(plus) / Double(steps), Double(minus) / Double(steps))
            }
            return [brighter, darker].filter { $0.min()! >= ScanPaperFinder.side }.map { $0.reduce(0, +) / 4 }.filter { $0 >= ScanPaperFinder.all }.max()
        }

        /// The same outline, each side laid through the edge pixels near it.
        func fitted(_ points: [CGPoint]) -> Corners? {
            let sides: [(at: CGPoint, x: Double, y: Double)] = (0..<4).map { side in
                let a = points[side], b = points[(side + 1) % 4], long = Double(a.far(b))
                let ax = Double(b.x - a.x) / long, ay = Double(b.y - a.y) / long
                var near: [(x: Double, y: Double)] = []
                for s in Int(long * 0.04)...max(Int(long * 0.04), Int(long * 0.96)) {
                    for off in -3...3 {
                        let x = Int((Double(a.x) + ax * Double(s) - ay * Double(off)).rounded()), y = Int((Double(a.y) + ay * Double(s) + ax * Double(off)).rounded())
                        guard x >= 0, x < w, y >= 0, y < h, on[y * w + x] else { continue }
                        let gx = Double(dx[y * w + x]), gy = Double(dy[y * w + x])
                        if abs(gx * -ay + gy * ax) > 0.9 * hypot(gx, gy) { near.append((Double(x), Double(y))) }
                    }
                }
                guard Double(near.count) >= long * 0.3 else { return (a, ax, ay) }
                // The direction in which the points spread most.
                let mx = near.reduce(0) { $0 + $1.x } / Double(near.count), my = near.reduce(0) { $0 + $1.y } / Double(near.count)
                var xx = 0.0, xy = 0.0, yy = 0.0
                for p in near {
                    xx += (p.x - mx) * (p.x - mx)
                    xy += (p.x - mx) * (p.y - my)
                    yy += (p.y - my) * (p.y - my)
                }
                let turn = 0.5 * atan2(2 * xy, xx - yy)
                return (CGPoint(x: mx, y: my), cos(turn), sin(turn))
            }
            var corners: [CGPoint] = []
            for i in 0..<4 {
                let p = sides[(i + 3) % 4], q = sides[i], cross = p.x * q.y - p.y * q.x
                guard abs(cross) >= 0.2 else { return nil }
                let t = (Double(q.at.x - p.at.x) * q.y - Double(q.at.y - p.at.y) * q.x) / cross
                // From the middle of a pixel to the picture's own measure.
                corners.append(CGPoint(x: min(max(Double(p.at.x) + p.x * t + 0.5, 0), Double(w)), y: min(max(Double(p.at.y) + p.y * t + 0.5, 0), Double(h))))
            }
            return Corners(corners)
        }
    }
}
