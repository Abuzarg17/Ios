import Foundation

/// Photos of paper that never existed. There is no text drawing here, so the letters are strokes: bars,
/// stems and rings as tall and as far apart as print is.
enum MadeUp {
    static func rgb(_ r: Int, _ g: Int, _ b: Int) -> UInt32 { ScanRaster.rgb(r, g, b) }
    static let paper = rgb(250, 249, 246)
    static let ink = rgb(35, 35, 38)

    static func fill(_ p: ScanRaster, _ x: Double, _ y: Double, _ w: Double, _ h: Double, _ c: UInt32) { shape(p, x, y, x + w, y + h, c) { _, _ in 0 } }

    static func ring(_ p: ScanRaster, _ x: Double, _ y: Double, _ r: Double, _ thick: Double, _ c: UInt32) {
        shape(p, x - r, y - r, x + r, y + r, c) { abs(hypot($0 - x, $1 - y) - (r - thick / 2)) - thick / 2 }
    }

    static func disc(_ p: ScanRaster, _ x: Double, _ y: Double, _ r: Double, _ c: UInt32) { shape(p, x - r, y - r, x + r, y + r, c) { hypot($0 - x, $1 - y) - r } }

    /// Paints where [off] (how far outside a place is, in pixels) is below nought, with soft edges.
    static func shape(_ p: ScanRaster, _ x0: Double, _ y0: Double, _ x1: Double, _ y1: Double, _ c: UInt32, soft: Double = 1, _ off: (Double, Double) -> Double) {
        let margin = soft + 1
        for y in max(0, Int(y0 - margin))..<max(max(0, Int(y0 - margin)), min(p.height, Int(y1 + margin) + 1)) {
            for x in max(0, Int(x0 - margin))..<max(max(0, Int(x0 - margin)), min(p.width, Int(x1 + margin) + 1)) {
                let cx = Double(x) + 0.5, cy = Double(y) + 0.5
                let box = max(max(x0 - cx, cx - x1), max(y0 - cy, cy - y1))
                let on = min(max(0.5 - max(box, off(cx, cy)) / soft, 0), 1)
                guard on > 0 else { continue }
                let was = p[x, y]
                func mix(_ i: Int) -> Int { Int(Double(ScanRaster.part(was, i)) * (1 - on) + Double(ScanRaster.part(c, i)) * on + 0.5) }
                p[x, y] = rgb(mix(0), mix(1), mix(2))
            }
        }
    }

    /// A line of made-up writing [size] high from [x] to [end], standing on [y].
    static func line(_ p: ScanRaster, _ x: Double, _ y: Double, to end: Double, _ size: Double, _ c: UInt32, seed: Int = 1) {
        var chance = ScanChance(seed: seed), at = x, left = 3 + Int(chance.next() * 6)
        let small = size * 0.7, thick = max(1.6, size * 0.13)
        while at + small < end {
            if left == 0 {
                at += size * 0.45
                left = 2 + Int(chance.next() * 8)
                continue
            }
            left -= 1
            switch Int(chance.next() * 6) {
            case 0: ring(p, at + small / 2, y - small / 2, small / 2, thick, c); at += small
            case 1: fill(p, at, y - size, thick, size, c); at += thick
            case 2:
                fill(p, at, y - small, thick, small, c)
                fill(p, at, y - small, small * 0.8, thick, c)
                fill(p, at + small * 0.8 - thick, y - small, thick, small, c)
                at += small * 0.8
            case 3:
                fill(p, at, y - size, thick, size, c)
                ring(p, at + small / 2, y - small / 2, small / 2, thick, c)
                at += small
            case 4:
                fill(p, at + small * 0.3, y - size, thick, size, c)
                fill(p, at, y - small, small * 0.7, thick, c)
                at += small * 0.7
            default:
                fill(p, at, y - small, thick, small, c)
                fill(p, at, y - thick, small * 0.7, thick, c)
                fill(p, at, y - small, small * 0.7, thick, c)
                at += small * 0.7
            }
            at += size * 0.14
        }
    }

    /// 1200 x 1700: a heading, 14 lines, a line in blue ink, and what is asked for.
    static func page(colours: Bool = false, pencil: Bool = false) -> ScanRaster {
        let p = ScanRaster(width: 1200, height: 1700, filled: paper)
        line(p, 110, 190, to: 980, 46, ink, seed: 3)
        for i in 0..<14 { line(p, 110, Double(300 + i * 56), to: 950 + Double(i * 37 % 120), 24, ink, seed: 10 + i) }
        line(p, 640, 1180, to: 1090, 36, rgb(40, 60, 160), seed: 5)
        if pencil { line(p, 160, 1260, to: 600, 36, rgb(185, 184, 182), seed: 6) }
        if colours {
            for y in 1300..<1600 {
                let t = Double(y - 1300) / 300
                fill(p, 110, Double(y), 590, 1, rgb(Int(90 + 160 * t), Int(160 + 30 * t), Int(230 - 110 * t)))
            }
            shape(p, 110, 1500, 700, 1600, rgb(60, 130, 60)) { (hypot(($0 - 405) / 295, ($1 - 1600) / 100) - 1) * 100 }
            disc(p, 950, 1430, 110, rgb(200, 40, 50))
        }
        return p
    }

    static func copy(_ p: ScanRaster, _ each: (Int, Int, UInt32) -> UInt32 = { $2 }) -> ScanRaster {
        let out = ScanRaster(width: p.width, height: p.height)
        for y in 0..<p.height { for x in 0..<p.width { out[x, y] = each(x, y, p[x, y]) } }
        return out
    }

    /// The light of a real room: [warm] lamps, a [shadow] across the page, some camera noise.
    static func lit(_ p: ScanRaster, shadow: Bool = false, warm: Bool = false, noise: Double = 4) -> ScanRaster {
        var chance = ScanChance(seed: 7)
        return copy(p) { px, py, c in
            let x = Double(px) / Double(p.width), y = Double(py) / Double(p.height)
            var light = 0.9 - 0.12 * x
            // A phone and an arm between the lamp and the page: a soft edge from corner to corner.
            if shadow { light *= 1 - 0.5 * min(max((x + y - 0.85) / 0.18, 0), 1) }
            let n = Int((Double(chance.next()) + Double(chance.next()) - 1) * noise)
            func one(_ i: Int, _ tint: Double) -> Int { min(max(Int(Double(ScanRaster.part(c, i)) * light * tint) + n, 0), 255) }
            return rgb(one(0, 1), one(1, warm ? 0.88 : 1), one(2, warm ? 0.62 : 1))
        }
    }

    /// [page] lying on a table of [w] x [h] between [corners], with a shadow around it.
    static func onTable(_ page: ScanRaster, _ w: Int, _ h: Int, _ corners: Corners, table: UInt32 = rgb(70, 50, 38)) -> ScanRaster {
        let out = ScanRaster(width: w, height: h, filled: table)
        for i in 0..<7 {
            let y = Double(i * h / 7)
            shape(out, 0, y - 2, Double(w), y + Double(h) / 40 + 2, mixed(table, 0, 0.23)) { abs($1 - (y + $0 / Double(w) * Double(h) / 40)) - 1.5 }
        }
        // Halfplanes: how far a place is outside the sheet.
        func outside(_ x: Double, _ y: Double) -> Double {
            let c = corners.all
            return (0..<4).map { i in
                let a = c[i], b = c[(i + 1) % 4], long = a.far(b)
                return ((y - a.y) * -(b.x - a.x) + (x - a.x) * (b.y - a.y)) / long
            }.max()!
        }
        // From the picture back to the sheet: the sheet's corners seen from the rectangle.
        let sight = Back(corners)
        for y in 0..<h {
            for x in 0..<w {
                let cx = Double(x) + 0.5, cy = Double(y) + 0.5
                let dark = min(max(0.5 - outside(cx - 8, cy - 10) / 24, 0), 1) * 0.47
                if dark > 0 { out[x, y] = mixed(out[x, y], 0, dark) }
                let on = min(max(0.5 - outside(cx, cy), 0), 1)
                guard on > 0 else { continue }
                let q = sight.at(cx, cy)
                out[x, y] = mixed(out[x, y], page.between(Float(q.x * Double(page.width) - 0.5), Float(q.y * Double(page.height) - 0.5)), on)
            }
        }
        return out
    }

    static func mixed(_ a: UInt32, _ b: UInt32, _ on: Double) -> UInt32 {
        func one(_ i: Int) -> Int { Int(Double(ScanRaster.part(a, i)) * (1 - on) + Double(ScanRaster.part(b, i)) * on + 0.5) }
        return rgb(one(0), one(1), one(2))
    }

    /// Where a place in the picture is on the sheet (0...1), found step by step.
    private struct Back {
        let sight: ScanSight
        init(_ c: Corners) { sight = ScanSight(c) }
        func at(_ x: Double, _ y: Double) -> CGPoint {
            var u = 0.5, v = 0.5
            for _ in 0..<12 {
                let p = sight.at(u, v), a = sight.at(u + 1e-4, v), b = sight.at(u, v + 1e-4)
                let (ax, ay, bx, by) = ((a.x - p.x) / 1e-4, (a.y - p.y) / 1e-4, (b.x - p.x) / 1e-4, (b.y - p.y) / 1e-4)
                let den = ax * by - bx * ay, dx = x - p.x, dy = y - p.y
                let (su, sv) = ((dx * by - bx * dy) / den, (ax * dy - dx * ay) / den)
                u += su
                v += sv
                if abs(su) + abs(sv) < 1e-7 { break }
            }
            return CGPoint(x: u, y: v)
        }
    }

    /// A thumb from the left edge and a finger from below.
    static func withFingers(_ page: ScanRaster, _ skin: UInt32) -> ScanRaster {
        let p = copy(page)
        func capsule(_ x0: Double, _ y0: Double, _ x1: Double, _ y1: Double) {
            let r = min(x1 - x0, y1 - y0) / 2
            shape(p, x0, y0, x1, y1, skin, soft: 10) { x, y in hypot(x - min(max(x, x0 + r), x1 - r), y - min(max(y, y0 + r), y1 - r)) - r }
        }
        capsule(-120, 700, 95, 830)
        capsule(500, 1610, 610, 1850)
        return p
    }

    /// The top right corner is folded away and shows the table.
    static func foldedCorner() -> ScanRaster { copy(page()) { x, y, c in Double(y) < Double(x - 1040) * 190 / 160 ? rgb(60, 45, 35) : c } }

    /// Out of focus: every pixel the mean of those within [r], twice each way.
    static func blurred(_ p: ScanRaster, _ r: Int) -> ScanRaster {
        var now = p
        for (dx, dy) in [(1, 0), (0, 1), (1, 0), (0, 1)] {
            let from = now
            now = copy(from) { x, y, _ in
                var sum = [0, 0, 0]
                for d in -r...r {
                    let c = from[min(max(x + d * dx, 0), p.width - 1), min(max(y + d * dy, 0), p.height - 1)]
                    for k in 0..<3 { sum[k] += ScanRaster.part(c, k) }
                }
                return rgb(sum[0] / (2 * r + 1), sum[1] / (2 * r + 1), sum[2] / (2 * r + 1))
            }
        }
        return now
    }

    /// With DOCSCAN_SHOTS=<folder>: pictures side by side at half their size, to be looked at.
    static func show(_ name: String, _ pictures: ScanRaster...) { show(name, pictures) }

    static func show(_ name: String, _ pictures: [ScanRaster]) {
        guard let folder = ProcessInfo.processInfo.environment["DOCSCAN_SHOTS"] else { return }
        let small = pictures.map { $0.smaller(max(1, $0.height / 700)) }
        let w = small.reduce(0) { $0 + $1.width + 10 }, h = small.map(\.height).max()!
        var data = Data("P6\n\(w) \(h)\n255\n".utf8)
        for y in 0..<h {
            for p in small {
                for x in 0..<p.width { let c = y < p.height ? p[x, y] : 0xFFFF00FF; data.append(contentsOf: [UInt8(ScanRaster.red(c)), UInt8(ScanRaster.green(c)), UInt8(ScanRaster.blue(c))]) }
                data.append(contentsOf: [UInt8](repeating: 128, count: 30))
            }
        }
        try? FileManager.default.createDirectory(atPath: folder, withIntermediateDirectories: true)
        try? data.write(to: URL(fileURLWithPath: folder).appendingPathComponent(name + ".ppm"))
    }
}
