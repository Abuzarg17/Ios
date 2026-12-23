import Foundation

/// How a scanned page looks, in the order they are offered.
enum ScanFilter: String, CaseIterable, Identifiable, Codable {
    case original, blackWhite
    /// Decided for each page: a page with colours is `original`, any other `blackWhite`.
    case auto
    case clear, bright, greyscale, office

    var id: String { rawValue }

    var label: String {
        switch self {
        case .original: "Original"
        case .blackWhite: "B/W"
        case .auto: "Auto colour"
        case .clear: "Clear"
        case .bright: "Bright"
        case .greyscale: "Greyscale"
        case .office: "Office"
        }
    }
}

/// A filter and its strength. [texture] is the paper of `office`.
struct ScanLook: Hashable, Codable {
    var filter: ScanFilter
    var strength = Self.start
    var texture = 0

    /// Where every filter's slider starts.
    static let start = 50
    /// The picture as it is.
    static let plain = ScanLook(filter: .original, strength: 0)

    /// Leaves the picture as it is.
    var isPlain: Bool { filter == .original && strength <= 0 }
}

/**
 The filters of scanned pages, in plain pixel code, with the numbers of the Android app, so that a
 page looks the same on both. They work through the picture in bands of rows on all cores.

 Those that make paper white (B/W, greyscale, clear, office) first divide by the paper's own
 brightness at each place (`ScanLight`), so shadows and uneven light go while text stays dark compared
 with the paper next to it.
 */
enum ScanFilters {
    /// Paper of this brightness and more becomes pure white in `clear`; it starts at [nearly].
    private static let paperWhite: Float = 225
    private static let nearly: Float = 200
    private static let white: Float = 246
    private static let mostLight: Float = 4
    private static let mostGain: Float = 3.5
    private static let deblur: Float = 2.5

    /// [from] with the clean-up and the filter, as a new picture. `auto` decides by the picture itself.
    static func apply(_ from: ScanRaster, _ look: ScanLook, fixes: Set<ScanFix> = []) -> ScanRaster {
        let small = ScanSmall(from)
        let filter: ScanFilter = look.filter != .auto ? look.filter : small.isColourful ? .original : .blackWhite
        let patch = ScanPatch(small, fixes)
        let light = ScanLight(small, without: patch?.mask)
        let w = from.width, h = from.height
        let strength = min(max(look.strength, 0), 100)
        let t = Float(strength) / 100
        let sharpen = fixes.contains(.sharpen), evened = fixes.contains(.light)
        let amount = ([.blackWhite, .greyscale, .original].contains(filter) ? t : 0) + (sharpen ? deblur : 0)
        // The same in a small preview as in the full page: a wider brush on more pixels.
        let reach = amount == 0 ? 0 : min(max(Int((Float(max(w, h)) / (sharpen ? 425 : 1400)).rounded()), 1), 9)
        let curve = curve(filter, strength: strength)
        let colour = filter == .original ? 1 + 0.15 * t : 1
        let plain = filter == .original && strength <= 0
        let texture = filter == .office ? ScanTexture.of(look.texture) : nil
        let to = ScanRaster(width: w, height: h)

        ScanRaster.inBands(h) { top, bottom in
            let first = max(0, top - reach), rows = min(h, bottom + reach) - first
            var band = Array(UnsafeBufferPointer(start: from.pixels + first * w, count: rows * w))
            patch?.cover(&band, first: first, rows: rows, w: w)
            let sharper = reach > 0 ? sharpening(band, first: first, rows: rows, top: top, bottom: bottom, w: w, reach: reach, amount: amount, quiet: sharpen ? 3 : 1) : []
            var lit = [Float](repeating: 0, count: 3 * w), sheet = [Float](repeating: 1, count: w)
            for y in top..<bottom {
                lit.withUnsafeMutableBufferPointer { light.row(y, w, into: $0.baseAddress!) }
                texture?.row(y, w, h, into: &sheet)
                let out = to.pixels + y * w
                band.withUnsafeBufferPointer { band in
                    lit.withUnsafeBufferPointer { lit in
                        let src = (y - first) * w, dst = (y - top) * w
                        for x in 0..<w {
                            let p = band[src + x]
                            let more = sharper.isEmpty ? 0 : Int(sharper[dst + x])
                            var r = Float(ScanRaster.red(p) + more), g = Float(ScanRaster.green(p) + more), b = Float(ScanRaster.blue(p) + more)
                            let lr = lit[x], lg = lit[w + x], lb = lit[2 * w + x]
                            // How bright paper is here once the light is evened out, or as it is.
                            var paper = ScanRaster.luma(lr, lg, lb)
                            if evened {
                                r *= min(white / lr, mostLight)
                                g *= min(white / lg, mostLight)
                                b *= min(white / lb, mostLight)
                                paper = min(white, paper * mostLight)
                            }
                            switch filter {
                            case .blackWhite:
                                let v = curve[index(ScanRaster.luma(r, g, b) * 255 / paper)]
                                out[x] = ScanRaster.rgb(v, v, v)
                            case .greyscale:
                                let v = curve[index(ScanRaster.luma(r, g, b) * min(255 / paper, mostGain))]
                                out[x] = ScanRaster.rgb(v, v, v)
                            case .clear, .office:
                                let gain = min(255 / paper, mostGain)
                                r *= gain
                                g *= gain
                                b *= gain
                                // From a light grey on it is paper.
                                let bare = min(max((ScanRaster.luma(r, g, b) - nearly) / (paperWhite - nearly), 0), 1), on = sheet[x]
                                func one(_ c: Float) -> Int { Int(Float(curve[index(c + (255 - c) * bare)]) * on) }
                                out[x] = ScanRaster.rgb(one(r), one(g), one(b))
                            case .bright:
                                out[x] = ScanRaster.rgb(curve[index(r)], curve[index(g)], curve[index(b)])
                            case .original, .auto:
                                if plain {
                                    out[x] = ScanRaster.rgb(index(r), index(g), index(b))
                                } else {
                                    let grey = ScanRaster.luma(r, g, b)
                                    func one(_ c: Float) -> Int { curve[index(grey + (c - grey) * colour)] }
                                    out[x] = ScanRaster.rgb(one(r), one(g), one(b))
                                }
                            }
                        }
                    }
                }
            }
        }
        return to
    }

    /// What becomes of each brightness: 0...255 in, 0...255 out.
    static func curve(_ filter: ScanFilter, strength: Int) -> [Int] {
        let t = Float(strength) / 100
        return (0..<256).map { i in
            let v = Float(i) / 255
            let out: Float
            switch filter {
            // Higher: darker, more ink.
            case .blackWhite: out = (v - (0.7 + 0.1 * t)) / 0.15
            // Turned about a light grey, so that a faint pencil doesn't fade into the paper.
            case .greyscale: out = (v - 0.75) * (0.5 + 2.5 * t) + 0.75
            // 100: unchanged, 50: squared; from 10 down there is only black and white.
            case .clear, .office: out = pow(v, 100 / Float(max(strength, 10)))
            // From 20 on in steps, each as strong as the one before.
            case .bright: out = strength < 20 ? v : (0...min(4, strength / 20)).reduce(v) { c, _ in steep(c) }
            case .original, .auto:
                let high = max(0, t * 2 - 1)
                let c = v + 0.5 * t * (steep(v) - v)
                out = (c - 0.5) * (1 + 0.1 * high) + 0.5 + 0.15 * high
            }
            return Int((min(max(out, 0), 1) * 255).rounded())
        }
    }

    private static func steep(_ v: Float) -> Float { v * v * (3 - 2 * v) }

    @inline(__always)
    private static func index(_ v: Float) -> Int { v <= 0 ? 0 : v >= 255 ? 255 : Int(v + 0.5) }

    /// How much brighter or darker each pixel gets so that edges are crisper: its difference from the
    /// blurred picture. Differences up to [quiet] are the camera's noise and stay out.
    private static func sharpening(_ band: [UInt32], first: Int, rows: Int, top: Int, bottom: Int, w: Int, reach: Int, amount: Float, quiet: Int) -> [Int16] {
        let grey = band.map { Int32(ScanRaster.luma($0)) }
        // The weights of a soft round brush.
        let brush = (-reach...reach).map { Int32(max(1, (100 * exp(-2 * Float($0 * $0) / Float(reach * reach))).rounded())) }
        let whole = brush.reduce(0, +) * brush.reduce(0, +)
        var out = [Int16](repeating: 0, count: (bottom - top) * w)
        var column = [Int32](repeating: 0, count: w)
        grey.withUnsafeBufferPointer { grey in
            brush.withUnsafeBufferPointer { brush in
                for y in top..<bottom {
                    for x in 0..<w { column[x] = 0 }
                    for d in -reach...reach {
                        let row = min(max(y + d - first, 0), rows - 1) * w, k = brush[d + reach]
                        for x in 0..<w { column[x] &+= grey[row + x] &* k }
                    }
                    let here = (y - first) * w, to = (y - top) * w
                    for x in 0..<w {
                        var sum: Int32 = 0
                        if x >= reach && x < w - reach {
                            for d in -reach...reach { sum &+= column[x + d] &* brush[d + reach] }
                        } else {
                            for d in -reach...reach { sum &+= column[min(max(x + d, 0), w - 1)] &* brush[d + reach] }
                        }
                        let far = grey[here + x] - (sum + whole / 2) / whole
                        let clear = abs(far) <= Int32(quiet) ? 0 : far > 0 ? far - Int32(quiet) : far + Int32(quiet)
                        out[to + x] = Int16(Float(clear) * amount)
                    }
                }
            }
        }
        return out
    }
}

/// The paper of the `office` filter, as what is left of the light at each place; the same for a page of any size.
struct ScanTexture: Sendable {
    /// Stripes, grain, creases, or darker margins.
    static let count = 4

    private static let w = 500, h = 700
    private static let made = (0..<count).map { ScanTexture(at: draw($0)) }

    private let at: [Float]

    static func of(_ kind: Int) -> ScanTexture { made[((kind % count) + count) % count] }

    func row(_ y: Int, _ w: Int, _ h: Int, into out: inout [Float]) {
        let fy = (Float(y) + 0.5) / Float(h) * Float(Self.h - 1)
        let y0 = Int(fy), ty = fy - Float(y0)
        for x in 0..<w {
            let fx = (Float(x) + 0.5) / Float(w) * Float(Self.w - 1)
            let x0 = Int(fx), tx = fx - Float(x0), i = y0 * Self.w + x0
            out[x] = (at[i] * (1 - tx) + at[i + 1] * tx) * (1 - ty) + (at[i + Self.w] * (1 - tx) + at[i + Self.w + 1] * tx) * ty
        }
    }

    private static func draw(_ kind: Int) -> [Float] {
        var chance = ScanChance(seed: kind + 1)
        let grain = (0..<w * h).map { _ in chance.next() }
        // Folds of a sheet that was crumpled: each a line, lighter on one side of it than on the other.
        let folds = (0..<16).map { _ in (x: chance.next() * Float(w), y: chance.next() * Float(h), turn: chance.next() * Float.pi, long: 40 + chance.next() * 120) }
        return (0..<w * h).map { i in
            let x = i % w, y = i / w
            switch kind {
            case 0: return y % 14 < 7 ? 0.99 : 0.955
            case 1: return 0.93 + 0.07 * grain[i]
            case 2:
                var v = 0.97 + 0.01 * grain[i]
                for f in folds {
                    let dx = Float(x) - f.x, dy = Float(y) - f.y
                    guard abs(dx) < 140 + 40, abs(dy) < 140 + 40 else { continue }
                    let along = dx * cos(f.turn) + dy * sin(f.turn), off = dy * cos(f.turn) - dx * sin(f.turn)
                    if abs(along) < f.long, abs(off) < 14 { v += (off > 0 ? -0.06 : 0.03) * (1 - abs(off) / 14) * (1 - abs(along) / f.long) }
                }
                return min(max(v, 0.8), 1)
            default:
                return min(min(x, w - 1 - x), min(y, h - 1 - y)) < 30 ? 0.94 + 0.01 * grain[i] : 0.99
            }
        }
    }
}

/// Numbers from 0 to 1 that are the same each time and on both apps: the well-known generator that Java's Random also uses.
struct ScanChance {
    private var seed: UInt64

    init(seed: Int) { self.seed = (UInt64(bitPattern: Int64(seed)) ^ 0x5_DEEC_E66D) & 0xFFFF_FFFF_FFFF }

    mutating func next() -> Float {
        seed = (seed &* 0x5_DEEC_E66D &+ 0xB) & 0xFFFF_FFFF_FFFF
        return Float(seed >> 24) / Float(1 << 24)
    }
}
