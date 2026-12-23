import Foundation

/// A made-up photo and what is really in it.
struct MadePhoto {
    var name: String
    var picture: CountPixels
    var things: [CountMark]
}

/// A canvas of its own, as there is none on Linux: each pixel is asked four times whether it is inside.
struct Canvas {
    var p: CountPixels

    init(_ w: Int, _ h: Int, _ color: UInt32) {
        p = CountPixels(width: w, height: h, rgba: [])
        p.rgba = [UInt8](repeating: 255, count: w * h * 4)
        for i in 0..<w * h { (p.rgba[i * 4], p.rgba[i * 4 + 1], p.rgba[i * 4 + 2]) = (UInt8(color >> 16 & 255), UInt8(color >> 8 & 255), UInt8(color & 255)) }
    }

    mutating func fill(_ box: CGRect, _ color: UInt32, _ alpha: Double = 1, _ inside: (Double, Double) -> Bool = { _, _ in true }) {
        let x0 = max(0, Int(box.minX.rounded(.down))), x1 = min(p.width, Int(box.maxX.rounded(.up))), y0 = max(0, Int(box.minY.rounded(.down))), y1 = min(p.height, Int(box.maxY.rounded(.up)))
        guard x0 < x1, y0 < y1 else { return }
        let c = (Double(color >> 16 & 255), Double(color >> 8 & 255), Double(color & 255)), left = box.minX, right = box.maxX, top = box.minY, bottom = box.maxY, wide = p.width
        func quarter(_ a: Double, _ b: Double) -> Double { a >= left && a < right && b >= top && b < bottom && inside(a, b) ? 0.25 : 0 }
        p.rgba.withUnsafeMutableBufferPointer { rgba in
            for y in y0..<y1 { for x in x0..<x1 {
                let a = Double(x), b = Double(y), n = quarter(a + 0.25, b + 0.25) + quarter(a + 0.75, b + 0.25) + quarter(a + 0.25, b + 0.75) + quarter(a + 0.75, b + 0.75)
                if n == 0 { continue }
                let i = (y * wide + x) * 4, k = n * alpha
                rgba[i] = UInt8(min(255, max(0, Double(rgba[i]) * (1 - k) + c.0 * k)))
                rgba[i + 1] = UInt8(min(255, max(0, Double(rgba[i + 1]) * (1 - k) + c.1 * k)))
                rgba[i + 2] = UInt8(min(255, max(0, Double(rgba[i + 2]) * (1 - k) + c.2 * k)))
            } }
        }
    }

    static func around(_ x: Double, _ y: Double, _ r: Double) -> CGRect { CGRect(x: x - r, y: y - r, width: 2 * r, height: 2 * r) }

    mutating func circle(_ x: Double, _ y: Double, _ r: Double, _ color: UInt32, _ alpha: Double = 1, line: Double? = nil) {
        fill(Self.around(x, y, r + (line ?? 0)), color, alpha) { a, b in
            let d = hypot(a - x, b - y)
            return line.map { abs(d - r) <= $0 / 2 } ?? (d <= r)
        }
    }

    /// A bar [w] by [h] around x, y, turned; with round ends if [round].
    mutating func bar(_ x: Double, _ y: Double, _ w: Double, _ h: Double, _ degrees: Double, _ color: UInt32, _ alpha: Double = 1, round: Bool = false, half: Bool = false) {
        let c = cos(degrees * .pi / 180), s = sin(degrees * .pi / 180), r = hypot(w, h) / 2
        fill(Self.around(x, y, r), color, alpha) { a, b in
            let u = (a - x) * c + (b - y) * s, v = -(a - x) * s + (b - y) * c
            if half, u < 0 { return false }
            if round { return hypot(max(0, abs(u) - (w - h) / 2), v) <= h / 2 }
            return abs(u) <= w / 2 && abs(v) <= h / 2
        }
    }

    /// Uneven light over the picture, as from a lamp at the left; and the noise of a camera.
    mutating func light(_ random: inout Dice) {
        for y in 0..<p.height { for x in 0..<p.width {
            let k = 1 - 70.0 / 255 * Double(x) / Double(p.width), n = (random.part() - 0.5) * 14
            for c in 0..<3 {
                let i = (y * p.width + x) * 4 + c
                p.rgba[i] = UInt8(min(255, max(0, Double(p.rgba[i]) * k + n)))
            }
        } }
    }
}

extension CountMark {
    static func ring(_ x: Double, _ y: Double, _ r: Double) -> CountMark { CountMark(x: x, y: y, width: 2 * r, height: 2 * r) }
}

/// The same numbers each time.
struct Dice {
    var seed: UInt64
    mutating func next(_ n: Int) -> Int {
        seed = seed &* 6364136223846793005 &+ 1442695040888963407
        return Int(seed >> 33) % n
    }
    mutating func part() -> Double { Double(next(1 << 20)) / Double(1 << 20) }
}

/// The five photos of CountPhotos.kt, and some harder ones.
enum CountPhotos {
    /// 23 coins of three sizes on a wooden table.
    static func coins(_ seed: UInt64 = 3) -> MadePhoto {
        var d = Dice(seed: seed), c = Canvas(1600, 1200, 0x9B7653), things: [CountMark] = []
        for y in stride(from: 0.0, to: 1200, by: 34) { c.bar(800, y + 6, 1600, 5, 0.43, 0x8A6746) }
        while things.count < 23 {
            let r = [52.0, 62, 74][d.next(3)], x = 90 + d.part() * 1420, y = 90 + d.part() * 1020
            if things.contains(where: { hypot($0.x - x, $0.y - y) < $0.width / 2 + r + 6 }) { continue }
            c.circle(x + 7, y + 9, r, 0, 0.4)
            c.circle(x, y, r, [0xC9CDD2, 0xD4AF5A, 0xB87343][d.next(3)])
            c.circle(x, y, r - 7, 0, 0.25, line: 4)
            // In place of a number: bars that differ.
            for n in 0...d.next(3) { c.bar(x - 14 + Double(n) * 14, y, 8, r * 0.7, 0, 0, 0.5) }
            things.append(.ring(x, y, r))
        }
        c.light(&d)
        return MadePhoto(name: "coins", picture: c.p, things: things)
    }

    /// 68 pipes stacked in 8 rows, 9 and 8 in turn, seen from the end.
    static func pipes() -> MadePhoto {
        var d = Dice(seed: 4), c = Canvas(1600, 1400, 0x50565C), things: [CountMark] = []
        c.fill(CGRect(x: 0, y: 1290, width: 1600, height: 110), 0x8B8579)
        for row in 0..<8 { for i in 0..<(9 - row % 2) {
            let x = 160 + Double(i) * 160 + (row % 2 == 1 ? 80 : 0), y = 1210 - Double(row) * 80 * 1.74
            c.circle(x, y, 78, 0xB9C0C7)
            c.circle(x, y, 64, 0x23272B)
            c.fill(Canvas.around(x, y, 54), 0x596068) { a, b in abs(hypot(a - x, b - y) - 50) <= 4 && b > y + 10 }
            things.append(.ring(x, y, 78))
        } }
        c.light(&d)
        return MadePhoto(name: "pipes", picture: c.p, things: things)
    }

    /// 17 cartons in uneven stacks.
    static func boxes() -> MadePhoto {
        var d = Dice(seed: 5), c = Canvas(1600, 1200, 0xC9CCCB), things: [CountMark] = []
        c.fill(CGRect(x: 0, y: 1050, width: 1600, height: 150), 0x77797A)
        for (i, high) in [4, 2, 5, 3, 3].enumerated() { for n in 0..<high {
            let w = 230 - 14 * Double(i % 3), x = 90 + Double(i) * 290 + Double(n * 37 % 20), y = 1080 - Double(n + 1) * 190, side = CGRect(x: x, y: y, width: w, height: 186)
            c.fill(side, (i + n) % 2 == 0 ? 0xC69A66 : 0xB58850)
            c.fill(side, 0x7A5830) { a, b in min(a - side.minX, side.maxX - a, b - side.minY, side.maxY - b) < 3 }
            c.fill(CGRect(x: x, y: side.midY - 14, width: w, height: 28), 0xDCC9A0)
            c.fill(CGRect(x: x + 20, y: y + 16, width: 60, height: 34), 0xFFFFFF)
            things.append(CountMark(side))
        } }
        c.light(&d)
        return MadePhoto(name: "boxes", picture: c.p, things: things)
    }

    /// 154 pills: [tablets] and two-coloured capsules, turned every way.
    static func pills(_ seed: UInt64 = 8) -> (all: MadePhoto, tablets: [CountMark], capsules: [CountMark]) {
        var d = Dice(seed: seed), c = Canvas(2800, 2100, 0x31546B), tablets: [CountMark] = [], capsules: [CountMark] = []
        for row in 0..<11 { for i in 0..<14 {
            let x = 140 + Double(i) * 190 + d.part() * 50, y = 120 + Double(row) * 180 + d.part() * 50
            if d.next(5) < 3 {
                c.circle(x + 5, y + 7, 46, 0, 0.33)
                c.circle(x, y, 46, 0xF4F1EA)
                c.bar(x, y, 68, 5, 0, 0xC5C0B4)
                tablets.append(.ring(x, y, 46))
            } else {
                let turn = Double(d.next(180))
                c.bar(x, y, 124, 50, turn, 0xF2F2F2, round: true)
                c.bar(x, y, 124, 50, turn, 0xE06A3B, round: true, half: true)
                capsules.append(CountMark(x: x, y: y, width: 124, height: 50, turn: turn * .pi / 180))
            }
        } }
        c.light(&d)
        return (MadePhoto(name: "pills", picture: c.p, things: tablets + capsules), tablets, capsules)
    }

    /// 41 circles, red and blue, with squares between.
    static func circles() -> MadePhoto {
        var d = Dice(seed: 6), c = Canvas(1600, 1200, 0xFFFFFF), things: [CountMark] = []
        for n in 0..<48 {
            let x = 110 + Double(n % 8) * 195, y = 110 + Double(n / 8) * 195
            if n % 7 == 3 { c.fill(CGRect(x: x - 50, y: y - 50, width: 100, height: 100), 0xC62828); continue }
            c.circle(x, y, 60, n * 5 % 11 < 5 ? 0xC62828 : 0x1A46B8)
            things.append(.ring(x, y, 60))
        }
        c.light(&d)
        return MadePhoto(name: "circles", picture: c.p, things: things)
    }

    /// 24 rods side by side, lying level or turned by [degrees], 1200 by 40 or shorter.
    static func rods(_ degrees: Double, long: Double = 1200) -> MadePhoto {
        var d = Dice(seed: 9), c = Canvas(1600, 1600, 0x6B4F3A), things: [CountMark] = []
        let a = degrees * .pi / 180
        for i in 0..<24 {
            let off = (Double(i) - 11.5) * 52, slip = (d.part() - 0.5) * 60, x = 800 - off * sin(a) + slip * cos(a), y = 800 + off * cos(a) + slip * sin(a)
            c.bar(x, y, long, 40, degrees, 0xB7BDC4)
            c.bar(x, y, long, 10, degrees, 0xE4E8EC)
            things.append(CountMark(x: x, y: y, width: long, height: 40, turn: a))
        }
        c.light(&d)
        return MadePhoto(name: "rods \(Int(degrees))", picture: c.p, things: things)
    }

    /// The app's own sample photo (CountModel.demo): 23 coins in rows.
    static func sample() -> MadePhoto {
        var c = Canvas(1500, 1800, 0x6B4D38), things: [CountMark] = []
        for i in 0..<23 {
            let x = 210 + Double(i % 4) * 350 + Double(i * 37 % 60), y = 180 + Double(i / 4) * 285 + Double(i * 53 % 50), r = [92.0, 104, 116][i % 3]
            for (r, white) in [(r, 0.78), (r - 12, 0.62), (r - 18, 0.8)] {
                let v = UInt32(white * 255), g = UInt32(white * (i % 2 == 0 ? 1 : 0.86) * 255), b = UInt32(white * (i % 2 == 0 ? 1 : 0.55) * 255)
                c.circle(x, y, r, v << 16 | g << 8 | b)
            }
            things.append(.ring(x, y, r))
        }
        return MadePhoto(name: "sample", picture: c.p, things: things)
    }

    /// One coin on a table with a strong grain: nothing else is like it.
    static func alone(_ seed: UInt64 = 10) -> MadePhoto {
        var d = Dice(seed: seed), c = Canvas(1600, 1200, 0x9B7653)
        for _ in 0..<400 { c.bar(d.part() * 1600, d.part() * 1200, 60 + d.part() * 300, 3 + d.part() * 6, d.part() * 6, [0x8A6746, 0x7A5736, 0xAB8663][d.next(3)]) }
        c.circle(507, 409, 70, 0, 0.4)
        c.circle(500, 400, 70, 0xC9CDD2)
        c.circle(500, 400, 62, 0, 0.25, line: 4)
        c.light(&d)
        return MadePhoto(name: "alone", picture: c.p, things: [.ring(500, 400, 70)])
    }

    /// 37 screws thrown on a cloth, some lying across others.
    static func screws(_ seed: UInt64 = 12) -> MadePhoto {
        var d = Dice(seed: seed), c = Canvas(1600, 1200, 0x3C6E57), things: [CountMark] = []
        for n in 0..<37 {
            let x = 120 + Double(n % 8) * 190 + d.part() * 60, y = 110 + Double(n / 8) * 225 + d.part() * 70, turn = d.part() * 360, a = turn * .pi / 180
            c.bar(x + 5, y + 6, 130, 20, turn, 0, 0.35)
            c.bar(x, y, 130, 18, turn, 0xBFC4C9)
            for k in 0..<9 { c.bar(x + (Double(k) * 13 - 50) * cos(a), y + (Double(k) * 13 - 50) * sin(a), 4, 18, turn, 0x70767C) }
            c.circle(x - 62 * cos(a), y - 62 * sin(a), 22, 0xD5DADF)
            c.bar(x - 62 * cos(a), y - 62 * sin(a), 30, 5, turn + 40, 0x4A4F54)
            // From the head's edge to the tip.
            things.append(CountMark(x: x - 9.5 * cos(a), y: y - 9.5 * sin(a), width: 149, height: 44, turn: a))
        }
        c.light(&d)
        return MadePhoto(name: "screws", picture: c.p, things: things)
    }
}

extension CountPixels {
    /// Smaller by [k], each pixel the average of those it covers, as the iPhone does it.
    func shrunk(_ k: Double) -> CountPixels {
        if k >= 1 { return self }
        let w = max(1, Int((Double(width) * k).rounded())), h = max(1, Int((Double(height) * k).rounded()))
        var out = CountPixels(width: w, height: h, rgba: [UInt8](repeating: 255, count: w * h * 4))
        for y in 0..<h { for x in 0..<w {
            let x0 = x * width / w, x1 = max(x0 + 1, (x + 1) * width / w), y0 = y * height / h, y1 = max(y0 + 1, (y + 1) * height / h)
            var sum = [0, 0, 0]
            for b in y0..<y1 { for a in x0..<x1 { for c in 0..<3 { sum[c] += Int(rgba[(b * width + a) * 4 + c]) } } }
            for c in 0..<3 { out.rgba[(y * w + x) * 4 + c] = UInt8(sum[c] / ((x1 - x0) * (y1 - y0))) }
        } }
        return out
    }
}
