import Foundation

/// Kotlin's own Random, so that the pages are the same as in the checks of PrintJet for Android.
struct KotlinRandom {
    private var x: Int32, y: Int32, z: Int32 = 0, w: Int32 = 0, v: Int32, addend: Int32

    init(_ seed: Int32) {
        (x, y, v) = (seed, seed >> 31, ~seed)
        addend = (seed << 10) ^ Int32(bitPattern: UInt32(bitPattern: seed >> 31) >> 4)
        for _ in 0..<64 { _ = next() }
    }

    /// As Java counts it.
    init(of name: String) { self.init(name.unicodeScalars.reduce(Int32(0)) { $0 &* 31 &+ Int32($1.value) }) }

    mutating func next() -> Int32 {
        var t = x ^ Int32(bitPattern: UInt32(bitPattern: x) >> 2)
        (x, y, z) = (y, z, w)
        let last = v
        w = last
        t = t ^ (t << 1) ^ last ^ (last << 4)
        v = t
        addend = addend &+ 362437
        return t &+ addend
    }

    private mutating func bits(_ n: Int) -> Int { Int(UInt32(bitPattern: next()) >> UInt32(32 - n)) }

    mutating func float() -> Double { Double(bits(24)) / Double(1 << 24) }

    mutating func bool() -> Bool { bits(1) != 0 }

    mutating func int(_ until: Int) -> Int {
        if until & (until - 1) == 0 { return until == 1 ? { _ = next(); return 0 }() : bits(until.trailingZeroBitCount) }
        while true {
            let some = Int(UInt32(bitPattern: next()) >> 1), value = some % until
            if some - value + (until - 1) <= Int(Int32.max) { return value }
        }
    }
}

typealias Outline = [[CGPoint]]

extension [[CGPoint]] {
    var box: CGRect {
        let x = joined().map(\.x), y = joined().map(\.y)
        return CGRect(x: x.min()!, y: y.min()!, width: x.max()! - x.min()!, height: y.max()! - y.min()!)
    }

    func moved(_ by: (CGPoint) -> CGPoint) -> Outline { map { $0.map(by) } }
}

/// The outlines of a TrueType font's letters.
final class Letters {
    private let data: [UInt8]
    private var tables: [String: Int] = [:]
    private static var known: [String: Letters] = [:]

    static func of(_ name: String) -> Letters {
        if let font = known[name] { return font }
        let font = Letters(try! Data(contentsOf: URL(fileURLWithPath: "Sources/PrintJet/Word/Resources/\(name).ttf")))
        known[name] = font
        return font
    }

    private init(_ file: Data) {
        data = [UInt8](file)
        for i in 0..<u16(4) { tables[String(decoding: data[(12 + 16 * i)..<(16 + 16 * i)], as: UTF8.self)] = u32(20 + 16 * i) }
    }

    private func u16(_ at: Int) -> Int { Int(data[at]) << 8 | Int(data[at + 1]) }
    private func s16(_ at: Int) -> Int { Int(Int16(truncatingIfNeeded: u16(at))) }
    private func u32(_ at: Int) -> Int { u16(at) << 16 | u16(at + 2) }

    private lazy var em = Double(u16(tables["head"]! + 18))
    private lazy var map: Int = {
        let all = tables["cmap"]!
        return (0..<u16(all + 2)).map { all + u32(all + 8 + 8 * $0) }.first { u16($0) == 4 }!
    }()

    private func glyph(_ letter: Unicode.Scalar) -> Int {
        let c = Int(letter.value), twice = u16(map + 6), ends = map + 14, starts = ends + twice + 2
        for i in stride(from: 0, to: twice, by: 2) where c <= u16(ends + i) {
            let from = u16(starts + i), delta = u16(starts + twice + i), at = starts + 2 * twice + i, off = u16(at)
            if c < from { return 0 }
            if off == 0 { return (c + delta) & 0xFFFF }
            let found = u16(at + off + 2 * (c - from))
            return found == 0 ? 0 : (found + delta) & 0xFFFF
        }
        return 0
    }

    private func advance(_ glyph: Int) -> Double { Double(u16(tables["hmtx"]! + 4 * min(glyph, u16(tables["hhea"]! + 34) - 1))) }

    private func outline(_ glyph: Int) -> Outline {
        let loca = tables["loca"]!, isLong = u16(tables["head"]! + 50) == 1
        func place(_ i: Int) -> Int { isLong ? u32(loca + 4 * i) : 2 * u16(loca + 2 * i) }
        guard place(glyph + 1) > place(glyph) else { return [] }
        var at = tables["glyf"]! + place(glyph)
        let count = s16(at)
        at += 10
        if count < 0 {
            var out: Outline = [], more = true
            while more {
                let flags = u16(at), part = u16(at + 2)
                at += 4
                let x = flags & 1 != 0 ? s16(at) : Int(Int8(bitPattern: data[at])), y = flags & 1 != 0 ? s16(at + 2) : Int(Int8(bitPattern: data[at + 1]))
                at += flags & 1 != 0 ? 4 : 2
                // Parts made larger or smaller aren't in the letters used here.
                at += flags & 8 != 0 ? 2 : flags & 0x40 != 0 ? 4 : flags & 0x80 != 0 ? 8 : 0
                out += outline(part).moved { CGPoint(x: $0.x + CGFloat(x), y: $0.y + CGFloat(y)) }
                more = flags & 0x20 != 0
            }
            return out
        }
        let ends = (0..<count).map { u16(at + 2 * $0) }, total = (ends.last ?? -1) + 1
        at += 2 * count
        at += 2 + u16(at)
        var flags: [UInt8] = []
        while flags.count < total {
            let f = data[at]
            at += 1
            flags.append(f)
            if f & 8 != 0 {
                flags += [UInt8](repeating: f, count: Int(data[at]))
                at += 1
            }
        }
        func numbers(_ short: UInt8, _ same: UInt8) -> [Int] {
            var now = 0
            return flags.map { f in
                if f & short != 0 {
                    now += f & same != 0 ? Int(data[at]) : -Int(data[at])
                    at += 1
                } else if f & same == 0 {
                    now += s16(at)
                    at += 2
                }
                return now
            }
        }
        let xs = numbers(2, 16), ys = numbers(4, 32)
        var from = 0
        return ends.compactMap { end in
            defer { from = end + 1 }
            guard end - from >= 2 else { return nil }
            // Between two points beside the curve there is one on it that isn't written.
            var points: [(p: CGPoint, on: Bool)] = []
            for i in from...end {
                let now = (p: CGPoint(x: xs[i], y: ys[i]), on: flags[i] & 1 != 0), j = i == from ? end : i - 1
                if !now.on, flags[j] & 1 == 0 { points.append((CGPoint(x: Double(xs[i] + xs[j]) / 2, y: Double(ys[i] + ys[j]) / 2), true)) }
                points.append(now)
            }
            let first = points.firstIndex { $0.on }!
            points = Array(points[first...] + points[..<first])
            points.append(points[0])
            var out = [points[0].p], i = 1
            while i < points.count {
                if points[i].on { out.append(points[i].p) } else {
                    let a = out[out.count - 1], b = points[i].p, c = points[i + 1].p
                    for s in 1...6 {
                        let t = CGFloat(s) / 6
                        out.append(CGPoint(x: (1 - t) * (1 - t) * a.x + 2 * t * (1 - t) * b.x + t * t * c.x, y: (1 - t) * (1 - t) * a.y + 2 * t * (1 - t) * b.y + t * t * c.y))
                    }
                    i += 1
                }
                i += 1
            }
            return out
        }
    }

    /// The text in letters of [size] pixels, beginning at 0 on its baseline, y downwards.
    func outline(_ text: String, _ size: Double) -> Outline {
        var out: Outline = [], x = 0.0
        for letter in text.unicodeScalars {
            let g = glyph(letter)
            out += outline(g).moved { CGPoint(x: (x + $0.x) * size / em, y: -$0.y * size / em) }
            x += advance(g)
        }
        return out
    }
}

/// Made-up pages of paper for the checks of finding signatures: print, lines, stamps and signatures, and photos of them. In greys.
final class Paper {
    let width: Int, height: Int
    private(set) var light: [Double]
    /// Where the signatures were put.
    private(set) var signed: [CGRect] = []

    init(_ width: Int = 1240, _ height: Int = 1754) {
        (self.width, self.height) = (width, height)
        light = [Double](repeating: 255, count: width * height)
    }

    var picture: SignatureGrey { SignatureGrey(light: light.map { UInt8($0) }, width: width, height: height) }

    static func grey(_ colour: Int) -> Double {
        let red = Double(colour >> 16 & 255), green = Double(colour >> 8 & 255), blue = Double(colour & 255)
        return (red * 77 + green * 150 + blue * 29) / 256
    }

    private func lay(_ x: Int, _ y: Int, _ grey: Double, _ cover: Double) {
        let i = y * width + x
        light[i] += (grey - light[i]) * min(1, cover)
    }

    /// Fills outlines, those running the other way being holes in them.
    @discardableResult
    func fill(_ outline: Outline, _ grey: Double, _ opacity: Double = 1) -> Paper {
        guard outline.contains(where: { !$0.isEmpty }) else { return self }
        let box = outline.box, rows = 4
        var edges = [[(a: CGPoint, b: CGPoint, way: Int)]](repeating: [], count: height)
        for line in outline {
            for (a, b) in zip(line, line.dropFirst() + line.prefix(1)) where a.y != b.y {
                let edge = a.y < b.y ? (a, b, 1) : (b, a, -1)
                let from = max(0, Int(edge.0.y.rounded(.down))), to = min(height - 1, Int(edge.1.y.rounded(.down)))
                if from <= to { for y in from...to { edges[y].append(edge) } }
            }
        }
        let left = max(0, Int(box.minX) - 1), right = min(width - 1, Int(box.maxX) + 1)
        guard left <= right, box.minY < CGFloat(height), box.maxY >= 0 else { return self }
        for y in max(0, Int(box.minY))...max(0, min(height - 1, Int(box.maxY))) where !edges[y].isEmpty {
            var cover = [Double](repeating: 0, count: right - left + 1)
            for part in 0..<rows {
                let at = Double(y) + (Double(part) + 0.5) / Double(rows)
                let cuts = edges[y].compactMap { e -> (Double, Int)? in at >= e.a.y && at < e.b.y ? (e.a.x + (e.b.x - e.a.x) * (at - e.a.y) / (e.b.y - e.a.y), e.way) : nil }.sorted { $0.0 < $1.0 }
                var turns = 0
                for (i, cut) in cuts.enumerated() {
                    turns += cut.1
                    guard turns != 0, i + 1 < cuts.count else { continue }
                    let a = max(Double(left), cut.0), b = min(Double(right + 1), cuts[i + 1].0)
                    if a < b { for x in Int(a)...min(right, Int(b)) { cover[x - left] += max(0, min(b, Double(x + 1)) - max(a, Double(x))) / Double(rows) } }
                }
            }
            for (i, c) in cover.enumerated() where c > 0 { lay(left + i, y, grey, c * opacity) }
        }
        return self
    }

    func print(_ text: String, _ x: Double, _ y: Double, _ size: Double, _ font: String = "ClassicSans-Regular", _ colour: Int = 0x1A1A1A) -> Paper {
        fill(Letters.of("PJ" + font).outline(text, size).moved { CGPoint(x: $0.x + x, y: $0.y + y) }, Self.grey(colour))
    }

    /// Lines of made-up words from [from] to [to].
    func body(_ from: Double, _ to: Double, _ size: Double = 26, _ font: String = "ClassicSerif-Regular", seed: Int32 = 1) -> Paper {
        var r = KotlinRandom(seed), y = from
        while y < to {
            let count = 11 + r.int(3), words = (0..<count).map { _ in Self.words[r.int(Self.words.count)] }
            _ = print(String(words.joined(separator: " ").prefix(Int(1000 / (size * 0.48)))), 120, y, size, font)
            y += size * 1.45
        }
        return self
    }

    func line(_ x0: Double, _ y0: Double, _ x1: Double, _ y1: Double, _ thick: Double = 2) -> Paper {
        let far = hypot(x1 - x0, y1 - y0), x = -(y1 - y0) / far * thick / 2, y = (x1 - x0) / far * thick / 2
        return fill([[CGPoint(x: x0 + x, y: y0 + y), CGPoint(x: x1 + x, y: y1 + y), CGPoint(x: x1 - x, y: y1 - y), CGPoint(x: x0 - x, y: y0 - y)]], 0)
    }

    func table(_ x: Double, _ y: Double, _ rows: Int, _ columns: Int) -> Paper {
        let cw = 220.0, ch = 52.0
        for r in 0...rows { _ = line(x, y + Double(r) * ch, x + Double(columns) * cw, y + Double(r) * ch) }
        for c in 0...columns { _ = line(x + Double(c) * cw, y, x + Double(c) * cw, y + Double(rows) * ch) }
        for r in 0..<rows { for c in 0..<columns { _ = print(Self.words[(r * 7 + c * 3) % Self.words.count] + " \(r * 13 + c)", x + Double(c) * cw + 10, y + Double(r) * ch + 36, 24) } }
        return self
    }

    func stamp(_ x: Double, _ y: Double, _ r: Double) -> Paper {
        for far in [r, r * 0.72] {
            func ring(_ far: Double) -> [CGPoint] { (0..<180).map { CGPoint(x: x + far * cos(Double($0) * .pi / 90), y: y + far * sin(Double($0) * .pi / 90)) } }
            fill([ring(far + 3), ring(far - 3).reversed()], Self.grey(0x2040A0))
        }
        return print("PAID", x - r * 0.5, y + r * 0.15, r * 0.45, "ClassicSans-Bold", 0x2040A0)
    }

    /// A dark picture, as a photo or a filled logo.
    func picture(_ x: Double, _ y: Double, _ w: Double, _ h: Double) -> Paper {
        var r = KotlinRandom(5)
        for _ in 0..<400 {
            let x0 = x + r.float() * w * 0.9, y0 = y + r.float() * h * 0.9, x1 = x + r.float() * w * 0.9 + w * 0.1, y1 = y + r.float() * h * 0.9 + h * 0.1
            let red = r.int(170), green = r.int(170), blue = r.int(170)
            fill([[CGPoint(x: x0, y: y0), CGPoint(x: x1, y: y0), CGPoint(x: x1, y: y1), CGPoint(x: x0, y: y1)]], Self.grey(red << 16 | green << 8 | blue))
        }
        return self
    }

    /// A name in one of the handwriting fonts, a little askew.
    func sign(_ name: String, _ x: Double, _ y: Double, _ w: Double, _ font: String = "GreatVibes", _ colour: Int = 0x1C2F80) -> Paper {
        let ink = Letters.of(font).outline(name, 200), box = ink.box.insetBy(dx: -4, dy: -4), k = w / box.width, turn = -4 * Double.pi / 180
        func place(_ p: CGPoint) -> CGPoint {
            let px = (p.x - box.minX) * k - w / 2, py = (p.y - box.minY) * k
            return CGPoint(x: x + w / 2 + px * cos(turn) - py * sin(turn), y: y + px * sin(turn) + py * cos(turn))
        }
        signed.append([Corners(box).all].moved(place).box)
        return fill(ink.moved(place), Self.grey(colour))
    }

    /// A scrawl of loops and strokes, another for each [seed].
    func scrawl(_ seed: Int32, _ x: Double, _ y: Double, _ w: Double, _ colour: Int = 0x151515, pen: Double = 7) -> Paper {
        var r = KotlinRandom(seed), lines: [SignatureLine] = [], px = 40.0
        for _ in 0..<(1 + r.int(3)) {
            let wide = 200 + r.float() * 350, tall = 60 + r.float() * 90, turns = Double(3 + r.int(6)), slant = 0.2 + r.float() * 0.5, a = r.float() * 6
            lines.append(SignatureLine(dots: (0...120).map { i in
                let t = Double(i) / 120
                let up = sin(t * turns * 2 * .pi + a) * tall * (1 - t * 0.6) + sin(t * turns * 3.3 * .pi) * tall * 0.3
                return SignatureDot(x: px + t * wide - up * slant + sin(t * turns * 2 * .pi + a + 1.4) * 26, y: 240 - up, width: pen * (0.7 + 0.5 * r.float()))
            }))
            px += wide * 0.7
        }
        if r.bool() { lines.append(SignatureLine(dots: (0...20).map { SignatureDot(x: 30 + Double($0) * px / 20, y: 330 + 40 * sin(Double($0) / 6) - Double($0 * 3), width: pen) })) }
        let room = SignatureLine.room(lines, CGSize(width: 1600, height: 520), weight: 1), pad = Paper(Int(room.width), Int(room.height))
        pad.draw(lines) { SignatureDot(x: $0.x - room.minX, y: $0.y - room.minY, width: $0.width) }
        let box = pad.ink!, k = w / box.width
        draw(lines, Self.grey(colour)) { SignatureDot(x: ($0.x - room.minX - box.minX) * k + x, y: ($0.y - room.minY - box.minY) * k + y, width: $0.width * k) }
        signed.append(CGRect(x: x, y: y, width: w, height: box.height * k))
        return self
    }

    /// Where the ink is on white paper.
    var ink: CGRect? { SignatureGrey.inked(light.map { UInt8(255 - $0) }, width: width, least: 1) }

    /// Strokes as the app draws them: straight pieces with round ends, as thick as the mean of both ends.
    func draw(_ lines: [SignatureLine], _ grey: Double = 0, _ place: (SignatureDot) -> SignatureDot = { $0 }) {
        for line in lines {
            var cover: [Int: Double] = [:]
            let dots = line.smooth.map(place)
            for (a, b) in dots.count == 1 ? [(dots[0], dots[0])] : Array(zip(dots, dots.dropFirst())) {
                let r = (a.width + b.width) / 4, dx = b.x - a.x, dy = b.y - a.y, long = dx * dx + dy * dy
                for py in max(0, Int(min(a.y, b.y) - r - 1))...max(0, min(height - 1, Int(max(a.y, b.y) + r + 1))) {
                    for px in max(0, Int(min(a.x, b.x) - r - 1))...max(0, min(width - 1, Int(max(a.x, b.x) + r + 1))) {
                        let x = Double(px) + 0.5 - a.x, y = Double(py) + 0.5 - a.y, t = long > 0 ? min(1, max(0, (x * dx + y * dy) / long)) : 0
                        let c = r + 0.5 - hypot(x - t * dx, y - t * dy)
                        if c > 0 { cover[py * width + px] = max(cover[py * width + px] ?? 0, min(1, c)) }
                    }
                }
            }
            for (i, c) in cover { lay(i % width, i / width, line.erase ? 255 : grey, c) }
        }
    }

    /// A photo of the page on a dark table: a little askew, lit from one side, noisy. With where the signatures and the paper's corners are in it.
    func photo(_ name: String, _ w: Int = 1800, _ h: Int = 2400) -> (picture: SignatureGrey, signed: [CGRect], paper: [CGPoint]) {
        var r = KotlinRandom(of: name)
        func j() -> Double { r.float() * 70 }
        let ww = Double(w), hh = Double(h)
        let to = [CGPoint(x: 110 + j(), y: 90 + j()), CGPoint(x: ww - 110 - j(), y: 90 + j()), CGPoint(x: ww - 90 - j(), y: hh - 90 - j()), CGPoint(x: 90 + j(), y: hh - 90 - j())]

        // From the page, both sides counted from 0 to 1, to the four corners.
        let sx = to[0].x - to[1].x + to[2].x - to[3].x, sy = to[0].y - to[1].y + to[2].y - to[3].y
        let ax = to[1].x - to[2].x, bx = to[3].x - to[2].x, ay = to[1].y - to[2].y, by = to[3].y - to[2].y, d = ax * by - bx * ay
        let g = (sx * by - bx * sy) / d, k = (ax * sy - sx * ay) / d
        let m = [to[1].x - to[0].x + g * to[1].x, to[3].x - to[0].x + k * to[3].x, to[0].x, to[1].y - to[0].y + g * to[1].y, to[3].y - to[0].y + k * to[3].y, to[0].y, g, k, 1]
        func through(_ m: [CGFloat], _ x: CGFloat, _ y: CGFloat) -> CGPoint {
            let z = m[6] * x + m[7] * y + m[8]
            return CGPoint(x: (m[0] * x + m[1] * y + m[2]) / z, y: (m[3] * x + m[4] * y + m[5]) / z)
        }
        let back = [m[4] * m[8] - m[5] * m[7], m[2] * m[7] - m[1] * m[8], m[1] * m[5] - m[2] * m[4], m[5] * m[6] - m[3] * m[8], m[0] * m[8] - m[2] * m[6], m[2] * m[3] - m[0] * m[5], m[3] * m[7] - m[4] * m[6], m[1] * m[6] - m[0] * m[7], m[0] * m[4] - m[1] * m[3]]

        let table = Paper(w, h)
        table.light = [Double](repeating: Self.grey(0x4A3A2C), count: w * h)
        for i in 0..<60 {
            let y = Double(i * h) / 60, from = y + j(), end = y + j(), thick = 2 + j() / 12
            table.fill([[CGPoint(x: 0, y: from), CGPoint(x: ww, y: end), CGPoint(x: ww, y: end + thick), CGPoint(x: 0, y: from + thick)]], 0, 48.0 / 255)
        }
        var out = [UInt8](repeating: 0, count: w * h)
        for y in 0..<h {
            for x in 0..<w {
                let at = through(back, Double(x) + 0.5, Double(y) + 0.5), px = at.x * Double(width) - 0.5, py = at.y * Double(height) - 0.5
                var v = table.light[y * w + x]
                if at.x >= 0, at.y >= 0, at.x < 1, at.y < 1 {
                    let x0 = max(0, Int(px)), y0 = max(0, Int(py)), x1 = min(width - 1, x0 + 1), y1 = min(height - 1, y0 + 1), fx = max(0, px - Double(x0)), fy = max(0, py - Double(y0))
                    v = (light[y0 * width + x0] * (1 - fx) + light[y0 * width + x1] * fx) * (1 - fy) + (light[y1 * width + x0] * (1 - fx) + light[y1 * width + x1] * fx) * fy
                }
                let lamp = 0.95 - 0.38 * Double(x) / ww + 0.05 * Double(y) / hh, noise = Double(r.int(15) - 7)
                // The photo's blue is a little weaker.
                out[y * w + x] = UInt8(min(255, max(0, ((v * 0.88 + 14) * lamp + noise) * (1 - 0.07 * 29 / 256))))
            }
        }
        let there = signed.map { [Corners($0).all].moved { through(m, $0.x / Double(width), $0.y / Double(height)) }.box }
        return (SignatureGrey(light: out, width: w, height: h), there, to)
    }

    private static let words = "the Tenant agrees to pay monthly rent before fifth day of each month and keep rooms clean Landlord gives notice in writing if any part must be repaired; both parties sign two copies, one for each. Payment by bank transfer 2026 (see page 4) is final".components(separatedBy: " ")
}

extension SignatureGrey {
    /// Smaller by whole pixels' shares, as the app does it before looking.
    func shrunk(to edge: Int) -> (picture: SignatureGrey, k: Double) {
        let k = Double(edge) / Double(max(width, height))
        if k >= 1 { return (self, 1) }
        let w = max(1, Int((Double(width) * k).rounded())), h = max(1, Int((Double(height) * k).rounded()))
        func shares(_ i: Int, _ n: Int, _ old: Int) -> [(Int, Double)] {
            let a = Double(i) * Double(old) / Double(n), b = Double(i + 1) * Double(old) / Double(n)
            return (Int(a)...min(old - 1, Int(b))).map { ($0, max(0, min(b, Double($0 + 1)) - max(a, Double($0))) / (b - a)) }
        }
        let columns = (0..<w).map { shares($0, w, width) }
        var out: [UInt8] = []
        out.reserveCapacity(w * h)
        for y in 0..<h {
            let rows = shares(y, h, height)
            for x in 0..<w { out.append(UInt8(min(255, rows.reduce(0) { sum, row in sum + row.1 * columns[x].reduce(0) { $0 + $1.1 * Double(light[row.0 * width + $1.0]) } }))) }
        }
        return (SignatureGrey(light: out, width: w, height: h), k)
    }
}
