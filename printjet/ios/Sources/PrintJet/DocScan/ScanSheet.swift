import Foundation

/**
 A sheet that is curved along x only, and how the camera sees it. The sheet's own space has x along the
 lines of text, y down the page and z away from the camera; [height] is its z along x. The camera sees
 the direction (x, y, 1) at x and y plus [shift]; the sheet passes through [centre].
 */
struct ScanSheet {
    fileprivate let turn: [Double]
    fileprivate let height: ScanCurve
    fileprivate let centre: ScanSpot
    fileprivate let shift: ScanSpot

    private static let mostSteep = 2.2

    /// The place on the sheet that is seen at [p]; nil if the ray misses it.
    private func on(_ p: ScanSpot) -> ScanSpot? { Self.meet(turn, height, centre - shift, p - shift) }

    /// Where the camera sees the place [x], [y] of the sheet.
    private func seen(_ x: Double, _ y: Double) -> ScanSpot? {
        let z = height.at(x)
        let cx = turn[0] * x + turn[3] * y + turn[6] * z + centre.x - shift.x
        let cy = turn[1] * x + turn[4] * y + turn[7] * z + centre.y - shift.y
        let cz = turn[2] * x + turn[5] * y + turn[8] * z + 1
        return cz < 0.05 ? nil : ScanSpot(cx / cz, cy / cz) + shift
    }

    // MARK: - Unrolling

    /// The sheet unrolled: what lies between the corners [frame], and all of the [ink] in it. Nil if it
    /// makes no sense: folded over itself, much smaller than the frame, or largely outside the picture.
    func unrolled(_ frame: [ScanSpot], _ ink: [ScanSpot], _ photoWidth: Double, _ photoHeight: Double, _ turned: Bool, _ toPhoto: (ScanSpot) -> ScanSpot) -> ScanFlat? {
        // A corner of a whole picture may be beside the sheet, where nothing is known of it: then a little less than all of it.
        let middle = frame.reduce(ScanSpot.zero, +) / 4
        var corners: [ScanSpot] = []
        for part in [1, 0.95, 0.9, 0.85, 0.8] {
            corners = frame.compactMap { on(middle + ($0 - middle) * part) }
            if corners.count == 4 { break }
        }
        guard corners.count == 4 else { return nil }
        let x0 = (corners[0].x + corners[3].x) / 2, x1 = (corners[1].x + corners[2].x) / 2
        let y0 = (corners[0].y + corners[1].y) / 2, y1 = (corners[2].y + corners[3].y) / 2
        guard x1 > x0, y1 > y0 else { return nil }
        let wide = (x1 - x0) * 0.1, high = (y1 - y0) * 0.1
        func isInFrame(_ p: ScanSpot) -> Bool {
            frame.indices.allSatisfy { i in
                let a = frame[i], b = frame[(i + 1) % 4]
                return (b.x - a.x) * (p.y - a.y) >= (b.y - a.y) * (p.x - a.x)
            }
        }
        // What was cropped away stays away. (A bent page's edge runs in and out of the crop: what lies
        // between the corners on the sheet belongs to the page, too.)
        let writing = ink.compactMap { p -> ScanSpot? in
            guard let q = on(p) else { return nil }
            let inside = q.x >= x0 && q.x <= x1 && q.y >= y0 && q.y <= y1
            let near = q.x >= x0 - wide && q.x <= x1 + wide && q.y >= y0 - high && q.y <= y1 + high
            return inside || near && isInFrame(p) ? q : nil
        }
        guard !writing.isEmpty else { return nil }
        // Nothing that stands on the page may be lost at a slanting edge.
        let rim = (y1 - y0) * 0.008
        let least = [writing.map(\.x).min()! - rim, writing.map(\.x).max()! + rim, writing.map(\.y).min()! - rim, writing.map(\.y).max()! + rim]
        let most = [min(x0, least[0]), max(x1, least[1]), min(y0, least[2]), max(y1, least[3])]
        // Far from any writing the shape is a guess: where that leads out of the picture, less of the page's edge is kept.
        for part in [1, 0.8, 0.6, 0.4, 0.2] {
            let box = (0..<4).map { least[$0] + (most[$0] - least[$0]) * part }
            if let flat = unrolled(box, frame.map(toPhoto), photoWidth, photoHeight, turned, toPhoto) { return flat }
        }
        return nil
    }

    private func unrolled(_ box: [Double], _ frame: [ScanSpot], _ photoWidth: Double, _ photoHeight: Double, _ turned: Bool, _ toPhoto: (ScanSpot) -> ScanSpot) -> ScanFlat? {
        let (x0, x1, y0, y1) = (box[0], box[1], box[2], box[3])
        // How far along the paper each x is.
        let n = 400
        var along = [0.0]
        for i in 1...n {
            let a = x0 + (x1 - x0) * Double(i - 1) / Double(n), b = x0 + (x1 - x0) * Double(i) / Double(n)
            along.append(along[i - 1] + hypot(b - a, height.at(b) - height.at(a)))
        }
        let length = along[n]
        let across = turned ? ScanFlat.down : ScanFlat.across, down = turned ? ScanFlat.across : ScanFlat.down
        var grid = [ScanSpot](repeating: .zero, count: (across + 1) * (down + 1)), k = 0
        for i in 0...across {
            let want = length * Double(i) / Double(across)
            while k < n - 1, along[k + 1] < want { k += 1 }
            let x = x0 + (x1 - x0) * (Double(k) + (want - along[k]) / (along[k + 1] - along[k])) / Double(n)
            for j in 0...down {
                guard let p = seen(x, y0 + (y1 - y0) * Double(j) / Double(down)) else { return nil }
                grid[j * (across + 1) + i] = toPhoto(p)
            }
        }
        guard Self.isSound(grid, across, down, photoWidth, photoHeight, frame) else { return nil }

        // As many pixels as the picture has where it has the most, but for a few places.
        var scales: [Double] = []
        for j in 0...down { for i in 0..<across { scales.append((grid[j * (across + 1) + i] - grid[j * (across + 1) + i + 1]).long / (length / Double(across))) } }
        for j in 0..<down { for i in 0...across { scales.append((grid[j * (across + 1) + i] - grid[(j + 1) * (across + 1) + i]).long / ((y1 - y0) / Double(down))) } }
        scales.sort()
        let s = scales[scales.count * 3 / 4]
        var points: [Int] = []
        for j in 0...ScanFlat.down {
            for i in 0...ScanFlat.across {
                // Text from top to bottom: back to how it lies in the picture.
                let p = turned ? grid[(down - i) * (across + 1) + j] : grid[j * (across + 1) + i]
                points.append(Int((p.x / photoWidth * ScanFlat.unit).rounded()))
                points.append(Int((p.y / photoHeight * ScanFlat.unit).rounded()))
            }
        }
        let w = Int((length * s).rounded()), h = Int(((y1 - y0) * s).rounded())
        return turned ? ScanFlat(width: h, height: w, points: points) : ScanFlat(width: w, height: h, points: points)
    }

    /// How far the rows of the grid are from straight in the picture, as a part of the page's height there.
    private static func bend(_ grid: [ScanSpot], _ across: Int, _ down: Int) -> Double {
        let high = (grid[across / 2] - grid[down * (across + 1) + across / 2]).long
        return [down / 6, down / 2, down * 5 / 6].map { j in
            let a = grid[j * (across + 1)], b = grid[j * (across + 1) + across], long = (b - a).long
            let off = (0...across).map { i -> Double in
                let p = grid[j * (across + 1) + i]
                return ((b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x)) / long
            }
            return (off.max()! - off.min()!) / 2 / high
        }.max()!
    }

    private static func isSound(_ grid: [ScanSpot], _ across: Int, _ down: Int, _ w: Double, _ h: Double, _ frame: [ScanSpot]) -> Bool {
        func area(_ p: [ScanSpot]) -> Double { p.indices.reduce(0.0) { $0 + p[$1].x * p[($1 + 1) % p.count].y - p[($1 + 1) % p.count].x * p[$1].y } / 2 }
        var cells: [Double] = []
        for j in 0..<down {
            for i in 0..<across {
                let a = j * (across + 1) + i
                cells.append(area([grid[a], grid[a + 1], grid[a + across + 2], grid[a + across + 1]]))
            }
        }
        let whole = area(frame), sum = cells.reduce(0, +), mean = sum / Double(cells.count)
        let beside = grid.filter { $0.x < -w * 0.01 || $0.y < -h * 0.01 || $0.x > w * 1.01 || $0.y > h * 1.01 }.count
        return cells.allSatisfy { $0 > mean * 0.12 && $0 < mean * 5 } && sum >= whole * 0.3 && sum <= whole * 1.5
            && Double(beside) < Double(grid.count) * 0.05 && bend(grid, across, down) > ScanFlatten.straight
    }

    // MARK: - Fitting

    /**
     Fits a sheet to the [lines]; nil if none explains them. [frame]: the corners of the crop, or of the
     whole picture if [cut], where none was set.

     A page that was cut out before, by a scanner app (Apple's scanner does so, too), isn't seen as a camera
     sees it any more: its table is straight from above, only what stands out from it leans to one side.
     That is as if the lens were shifted instead of the camera turned. The lines alone often allow both;
     then a whole picture whose own edges would be the sheet's is taken for such a page.
     */
    static func fit(_ lines: ScanLines, _ seen: (ScanSpot) -> ScanSpot, _ frame: [ScanSpot], cut: Bool, _ w: Double, _ h: Double, _ check: () throws -> Void) rethrows -> ScanSheet? {
        guard cut else {
            return try (fit(lines, seen, frame, w, h, check, shifted: false, whole: false) ?? fit(lines, seen, frame, w, h, check, shifted: true, whole: false))?.sheet
        }
        let camera = try fit(lines, seen, nil, w, h, check, shifted: false, whole: true), page = try fit(lines, seen, frame, w, h, check, shifted: true, whole: true)
        if let page, camera.map({ page.cost < $0.cost * 0.6 }) ?? true { return page.sheet }
        return camera?.sheet
    }

    private static func fit(_ lines: ScanLines, _ seen: (ScanSpot) -> ScanSpot, _ frame: [ScanSpot]?, _ w: Double, _ h: Double, _ check: () throws -> Void, shifted: Bool, whole: Bool) rethrows -> (cost: Double, sheet: ScanSheet)? {
        let points = lines.all.map { $0.at.map(seen) }
        let pixel = (seen(ScanSpot(w / 2, h / 2 + 50)) - seen(ScanSpot(w / 2, h / 2 - 50))).long / 100
        let every = points.flatMap { $0 }, centre = every.reduce(ScanSpot.zero, +) / Double(every.count)
        guard let first = lines.all.map(\.left).min(by: { $0.x < $1.x }), let last = lines.all.map(\.right).max(by: { $0.x < $1.x }), last.x - first.x >= w * 0.35 else { return nil }
        let x0 = seen(first).x - centre.x, x1 = seen(last).x - centre.x
        let margins = [margin(lines.all.map(\.left), lines.letter), margin(lines.all.map(\.right), lines.letter)].compactMap { $0?.map(seen) }

        func best(_ points: [[ScanSpot]]) throws -> ScanFit {
            var best: ScanFit?
            // How far the writing reaches on the sheet, once it is known how the sheet lies.
            var ends = (x0, x1)
            for k in [2, 4, 7, 11] {
                try check()
                // From above, and leaning to one side and the other: the camera's place isn't known.
                let starts = best.map { [$0.refined(k)] } ?? [-0.25, 0, 0.25].map { lean in
                    var p = [Double](repeating: 0, count: ScanFit.camera + k)
                    p[shifted ? 4 : 0] = lean
                    return p
                }
                let now = starts.map { start in
                    let fit = ScanFit(points, margins, frame, centre, ends.0, ends.1, pixel, k, shifted)
                    fit.solve(start)
                    return fit
                }.min { $0.cost < $1.cost }!
                if best.map({ now.off < $0.off * 0.93 }) ?? true { best = now }
                if k == 2 { ends = now.ends ?? ends }
            }
            return best!
        }
        var fit = try { try best(points) }()
        // What isn't a line of text after all (pieces of a picture) has no part in it. But it must be little.
        let offs = fit.offs, usual = offs.sorted()[offs.count / 2]
        let good = points.indices.filter { offs[$0] < max(usual * 4, pixel) }.map { points[$0] }
        guard good.count >= ScanFlatten.few, Double(good.reduce(0) { $0 + $1.count }) >= Double(every.count) * 0.8 else { return nil }
        if good.count < points.count { fit = try best(good) }
        // The sheet's edges go on where no text stands. They count if they agree with it, as a table's edge wouldn't.
        let edges = lines.edges.map { $0.at.map(seen) }.filter { fit.middle($0) < pixel * 3 }
        if !edges.isEmpty {
            let more = try best(good + edges)
            if more.off < max(fit.off * 2, pixel) { fit = more }
        }
        // What a flat sheet leaves unexplained is what is curved, and most of that has to be explained now.
        let plane = [false, true].map { shifted -> Double in
            let flat = ScanFit(good, [], nil, centre, x0, x1, pixel, 0, shifted)
            flat.solve([Double](repeating: 0, count: ScanFit.camera))
            return flat.off
        }.min()!
        guard fit.off <= max(h * 0.001, lines.letter * 0.12) * pixel, fit.off <= plane * 0.4, fit.steepest <= mostSteep else { return nil }
        let cost = fit.cost / Double(fit.lines.reduce(0) { $0 + $1.count })
        // A whole picture that isn't a cut-out one explains itself much worse as such.
        if shifted, whole, cost > max(1, pow(lines.letter * 0.035, 2)) { return nil }
        return (cost, fit.sheet)
    }

    /// The ends of lines that stand under each other: a page's rulings are straight even where it is bent.
    private static func margin(_ ends: [ScanSpot], _ letter: Double) -> [ScanSpot]? {
        var most: [ScanSpot] = []
        for a in ends {
            for b in ends where b.y - a.y >= letter * 10 {
                let on = ends.filter { abs(a.x + (b.x - a.x) * ($0.y - a.y) / (b.y - a.y) - $0.x) < letter * 0.5 }
                if on.count > most.count { most = on }
            }
        }
        return most.count >= 5 && Double(most.count) > Double(ends.count) * 0.3 ? most : nil
    }

    /// Where the ray through [p] meets the sheet that passes through [c].
    fileprivate static func meet(_ r: [Double], _ z: ScanCurve, _ c: ScanSpot, _ p: ScanSpot) -> ScanSpot? {
        let dx = r[0] * p.x + r[1] * p.y + r[2], dy = r[3] * p.x + r[4] * p.y + r[5], dz = r[6] * p.x + r[7] * p.y + r[8]
        let ox = r[0] * c.x + r[1] * c.y + r[2], oy = r[3] * c.x + r[4] * c.y + r[5], oz = r[6] * c.x + r[7] * c.y + r[8]
        guard dz >= 0.05 else { return nil }
        var t = oz / dz
        for _ in 0..<12 {
            let x = t * dx - ox, (at, bent) = z.both(x), slope = dz - bent * dx
            guard slope >= 0.02 else { return nil }
            let step = (t * dz - oz - at) / slope
            t -= min(max(step, -0.3), 0.3)
            if abs(step) < 1e-7 { break }
        }
        return t > 0.05 ? ScanSpot(t * dx - ox, t * dy - oy) : nil
    }

    fileprivate static func rotation(_ pitch: Double, _ yaw: Double, _ roll: Double) -> [Double] {
        let (cp, sp, cy, sy, cr, sr) = (cos(pitch), sin(pitch), cos(yaw), sin(yaw), cos(roll), sin(roll))
        return [
            cr * cy, cr * sy * sp - sr * cp, cr * sy * cp + sr * sp,
            sr * cy, sr * sy * sp + cr * cp, sr * sy * cp - cr * sp,
            -sy, cy * sp, cy * cp,
        ]
    }
}

/// One search for the best sheet: first the camera's three turns and the lens's shift to the side and down,
/// then the sheet's height at places along it.
private final class ScanFit: @unchecked Sendable {
    static let camera = 5

    let lines: [[ScanSpot]]
    private(set) var cost = Double.greatestFiniteMagnitude
    private let margins: [[ScanSpot]]
    private let frame: [ScanSpot]?
    private let centre: ScanSpot
    private let x0: Double, x1: Double, pixel: Double
    private let knots: Int, shifted: Bool
    private let count: Int
    private var p: [Double]
    private var weights: [Double]

    init(_ lines: [[ScanSpot]], _ margins: [[ScanSpot]], _ frame: [ScanSpot]?, _ centre: ScanSpot, _ x0: Double, _ x1: Double, _ pixel: Double, _ knots: Int, _ shifted: Bool) {
        (self.lines, self.margins, self.frame, self.centre) = (lines, margins, frame, centre)
        (self.x0, self.x1, self.pixel, self.knots, self.shifted) = (x0, x1, pixel, knots, shifted)
        count = (lines + margins).reduce(0) { $0 + $1.count } + (frame == nil ? 0 : 8) + Self.camera + 2 * knots
        p = [Double](repeating: 0, count: Self.camera + knots)
        weights = [Double](repeating: 1, count: count)
    }

    private func curve(_ p: [Double]) -> ScanCurve { ScanCurve(x0, x1, [0] + p[Self.camera...] + [0]) }

    var sheet: ScanSheet { ScanSheet(turn: ScanSheet.rotation(p[0], p[1], p[2]), height: curve(p), centre: centre, shift: ScanSpot(p[3], p[4])) }

    /// Finds places on the sheet that [p] describes.
    private func finder(_ p: [Double]) -> (ScanSpot) -> ScanSpot? {
        let r = ScanSheet.rotation(p[0], p[1], p[2]), z = curve(p), shift = ScanSpot(p[3], p[4]), c = centre - shift
        return { ScanSheet.meet(r, z, c, $0 - shift) }
    }

    /// Where to begin with more [knots]: the same sheet.
    func refined(_ knots: Int) -> [Double] {
        let z = curve(p)
        return p[..<Self.camera] + (0..<knots).map { z.at(x0 + (x1 - x0) * Double($0 + 1) / Double(knots + 1)) }
    }

    var steepest: Double {
        let z = curve(p)
        return (0...50).map { abs(z.both(x0 + (x1 - x0) * Double($0) / 50).slope) }.max()!
    }

    /// How far the points are from where they should be, in pixels of the copy; nil where a ray misses the sheet.
    private func misses(_ p: [Double]) -> [Double]? {
        let on = finder(p), below = ScanSpot(0, pixel * 4)
        var out: [Double] = []
        out.reserveCapacity(count)
        for l in lines {
            let first = out.count
            var sum = 0.0, total = 0.0
            for q in l {
                guard let at = on(q) else { return nil }
                let weight = weights[out.count]
                sum += at.y * weight
                total += weight
                out.append(at.y)
            }
            let middle = sum / total
            for (i, q) in l.enumerated() {
                guard let under = on(q + below) else { return nil }
                // As pixels in the picture, or a sheet seen from the side would be the best.
                let y = out[first + i]
                out[first + i] = (y - middle) / max(0.1, (under.y - y) / (pixel * 4)) / pixel
            }
        }
        for m in margins {
            var x: [Double] = []
            for q in m {
                guard let at = on(q) else { return nil }
                x.append(at.x)
            }
            let middle = x.reduce(0, +) / Double(x.count)
            for v in x { out.append((v - middle) / pixel) }
        }
        if let frame {
            let c = frame.compactMap(on)
            guard c.count == 4 else { return nil }
            for (a, b) in [(c[0].x, c[3].x), (c[1].x, c[2].x), (c[0].y, c[1].y), (c[3].y, c[2].y)] {
                out.append((a - b) / 2 / pixel)
                out.append((b - a) / 2 / pixel)
            }
        }
        // Without a reason the camera is above the page, and the page flat.
        for i in p.indices {
            let fixed = i == 0 && shifted || (3...4).contains(i) && !shifted
            out.append(p[i] * (fixed ? 1e5 : i == 3 ? 1e3 : 10))
        }
        // Nor bent more sharply than the lines say, most of all where there are none.
        let stiff = 100 * pow(Double(knots + 1) / 12, 1.5)
        for i in 0..<knots {
            let before = i == 0 ? 0 : p[Self.camera + i - 1], after = i == knots - 1 ? 0 : p[Self.camera + i + 1]
            out.append((before - 2 * p[Self.camera + i] + after) * stiff)
        }
        return out
    }

    /// Levenberg and Marquardt's way to the least squares, with less weight for points that are far off.
    func solve(_ start: [Double]) {
        p = start
        let n = p.count
        guard var now = misses(p) else { return }
        var damp = 1e-3
        for _ in 0..<40 {
            for i in 0..<count { weights[i] = 1 / max(1, abs(now[i]) / 2.5) }
            now = misses(p) ?? now
            cost = sum(now)
            var slopes = [[Double]?](repeating: nil, count: n)
            let here = now, at = p
            slopes.withUnsafeMutableBufferPointer { slopes in
                nonisolated(unsafe) let out = slopes.baseAddress!
                DispatchQueue.concurrentPerform(iterations: n) { j in
                    var q = at
                    q[j] += 1e-5
                    let s = self.misses(q).map { moved in moved.indices.map { (moved[$0] - here[$0]) / 1e-5 } }
                    // Each its own place.
                    out[j] = s
                }
            }
            let s = slopes.compactMap { $0 }
            guard s.count == n else { return }
            func product(_ a: [Double], _ b: [Double]) -> Double {
                var sum = 0.0
                for k in 0..<count { sum += weights[k] * a[k] * b[k] }
                return sum
            }
            let a = (0..<n).map { i in (0..<n).map { product(s[i], s[$0]) } + [-product(s[i], now)] }
            var better = false
            for _ in 0..<8 {
                var damped = a
                for i in 0..<n { damped[i][i] *= 1 + damp }
                guard let step = Self.solved(damped) else { return }
                let q = (0..<n).map { p[$0] + min(max(step[$0], -0.3), 0.3) }
                if let moved = misses(q), sum(moved) < cost {
                    let gain = cost - sum(moved)
                    (p, now) = (q, moved)
                    damp = max(1e-9, damp / 5)
                    better = gain > cost * 1e-5
                    cost -= gain
                    break
                }
                damp *= 6
            }
            if !better { return }
        }
    }

    private func sum(_ m: [Double]) -> Double {
        var s = 0.0
        for i in m.indices { s += weights[i] * m[i] * m[i] }
        return s
    }

    /// From where to where the lines reach on the sheet.
    var ends: (Double, Double)? {
        let on = finder(p)
        var low = Double.infinity, high = -Double.infinity
        for l in lines {
            for q in l {
                guard let x = on(q)?.x else { return nil }
                (low, high) = (min(low, x), max(high, x))
            }
        }
        return high - low > (x1 - x0) / 2 ? (low, high) : nil
    }

    /// How far each line still is from straight, in the camera's units: means of a few points next to each other, so that one tall letter doesn't count as a bend.
    var offs: [Double] {
        guard let now = misses(p) else { return lines.map { _ in .greatestFiniteMagnitude } }
        var k = 0
        return lines.map { l in
            let off = now[k..<k + l.count], some = max(3, l.count / 6)
            k += l.count
            let means = (0...l.count - some).map { i in off[(off.startIndex + i)..<(off.startIndex + i + some)].reduce(0, +) / Double(some) }
            return (means.max()! - means.min()!) / 2 * pixel
        }
    }

    /// How far the points of another line are from straight on this sheet, for the middle one of them.
    func middle(_ line: [ScanSpot]) -> Double {
        let y = line.compactMap(finder(p)).map(\.y)
        guard y.count == line.count, !y.isEmpty else { return .greatestFiniteMagnitude }
        let middle = y.sorted()[y.count / 2]
        return y.map { abs($0 - middle) }.sorted()[y.count / 2]
    }

    var off: Double {
        let o = offs
        return (o.indices.reduce(0.0) { $0 + o[$1] * o[$1] * Double(lines[$1].count) } / Double(lines.reduce(0) { $0 + $1.count })).squareRoot()
    }

    /// The equations in the rows of [a], the last column on the other side, solved; nil if they allow more than one answer.
    private static func solved(_ a: [[Double]]) -> [Double]? {
        var a = a
        let n = a.count
        for c in 0..<n {
            let top = (c..<n).max { abs(a[$0][c]) < abs(a[$1][c]) }!
            guard abs(a[top][c]) >= 1e-12 else { return nil }
            a.swapAt(c, top)
            for r in 0..<n where r != c {
                let f = a[r][c] / a[c][c]
                for k in c...n { a[r][k] -= f * a[c][k] }
            }
        }
        return (0..<n).map { a[$0][n] / a[$0][$0] }
    }
}

/// A smooth curve through [v] at places evenly spread from [from] to [to]; straight on beyond its ends.
struct ScanCurve: Sendable {
    private let from: Double, to: Double, step: Double
    private let v: [Double]
    /// The curve's bend at each place: a natural cubic spline.
    private let bend: [Double]

    init(_ from: Double, _ to: Double, _ v: [Double]) {
        let n = v.count - 1, step = (to - from) / Double(n)
        var c = [Double](repeating: 0, count: n + 1), m = c
        for i in stride(from: 1, to: n, by: 1) {
            let d = 4 - c[i - 1]
            c[i] = 1 / d
            m[i] = (6 * (v[i - 1] - 2 * v[i] + v[i + 1]) / (step * step) - m[i - 1]) / d
        }
        for i in stride(from: n - 1, to: 0, by: -1) { m[i] -= c[i] * m[i + 1] }
        (self.from, self.to, self.step, self.v, bend) = (from, to, step, v, m)
    }

    func at(_ x: Double) -> Double { both(x).at }

    /// The height and the slope there.
    func both(_ x: Double) -> (at: Double, slope: Double) {
        let inside = min(max(x, from), to), n = v.count - 1
        let i = max(0, min(Int((inside - from) / step), n - 1)), b = (inside - from) / step - Double(i), a = 1 - b
        let slope = (v[i + 1] - v[i]) / step + ((1 - 3 * a * a) * bend[i] + (3 * b * b - 1) * bend[i + 1]) * step / 6
        let at = a * v[i] + b * v[i + 1] + ((a * a * a - a) * bend[i] + (b * b * b - b) * bend[i + 1]) * step * step / 6
        return (at + slope * (x - inside), slope)
    }
}
