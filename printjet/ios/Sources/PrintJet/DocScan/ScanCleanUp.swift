import Foundation

/// What can be put right on a page, besides its filter. Kept as settings of the page, so each can be taken back.
enum ScanFix: String, CaseIterable, Identifiable, Codable {
    /// Unlike the others it needs more than the page as it is: `DocScanPage.flat`, see `ScanFlatten`.
    case curves
    case light, sharpen, fingers, edges

    var id: String { rawValue }

    var label: String {
        switch self {
        case .curves: "Curves"
        case .light: "Shadows"
        case .sharpen: "Blur"
        case .fingers: "Fingers"
        case .edges: "Edges"
        }
    }

    /// When there is nothing for it to do.
    var none: String {
        switch self {
        case .curves: "No curved lines of text were found on this page."
        case .light: "The light on this page is even already."
        case .sharpen: "This page is as sharp as it can get."
        case .fingers: "No fingers were found at the edges of this page."
        case .edges: "Nothing but paper was found at the edges of this page."
        }
    }
}

enum ScanCleanUp {
    /// Below, letters are crisp; above, there is too little left to work with.
    private static let soft: ClosedRange<Float> = 1.6...8

    /// Which of the fixes would do something for the picture (all but `curves`).
    static func needed(_ page: ScanRaster) -> Set<ScanFix> {
        let small = ScanSmall(page), paper = small.paper()
        let (dark, bright) = ScanLight(small).range
        var fixes: Set<ScanFix> = []
        if dark < bright * 0.9 || paper.min()! < paper.max()! * 0.9 { fixes.insert(.light) }
        if soft.contains(softness(page)) { fixes.insert(.sharpen) }
        if ScanPatch.fingers(small) != nil { fixes.insert(.fingers) }
        if ScanPatch.table(small) != nil { fixes.insert(.edges) }
        return fixes
    }

    /// Whether something that looks like a finger comes in from the edge.
    static func hasFingers(_ page: ScanRaster) -> Bool { ScanPatch.fingers(ScanSmall(page)) != nil }

    /// How soft the edges of letters are: over how many thousandths of the page the brightness goes
    /// from ink to paper, for the clearest tenth of the places with writing. 0 without any.
    static func softness(_ page: ScanRaster) -> Float {
        let w = page.width, h = page.height, reach = max(4, max(w, h) / 200)
        var found: [Float] = []
        for y in stride(from: 0, to: h, by: max(1, h / 300)) {
            let row = page.pixels + y * w
            for x in stride(from: reach, to: w - reach, by: reach) {
                var low = 255, high = 0, steep = 0, last = -1
                for i in x - reach...x + reach {
                    let v = ScanRaster.luma(row[i])
                    low = min(low, v)
                    high = max(high, v)
                    if last >= 0 { steep = max(steep, abs(v - last)) }
                    last = v
                }
                if high - low > 70, steep > 0 { found.append(Float(high - low) / Float(steep)) }
            }
        }
        guard found.count >= 40 else { return 0 }
        found.sort()
        return found[found.count / 10] * 1000 / Float(max(w, h))
    }
}

/// Places at the edge of a page that aren't paper (a finger that held it, the table where a corner is
/// folded or torn), to be covered with the paper's colour from around them.
struct ScanPatch: @unchecked Sendable {
    let mask: [Bool]
    private let small: ScanSmall
    private let light: ScanLight

    /// Nil if the [fixes] have nothing to cover.
    init?(_ small: ScanSmall, _ fixes: Set<ScanFix>) {
        let fingers = fixes.contains(.fingers) ? Self.fingers(small) : nil, table = fixes.contains(.edges) ? Self.table(small) : nil
        guard let one = fingers ?? table else { return nil }
        mask = fingers != nil && table != nil ? zip(fingers!, table!).map { $0 || $1 } : one
        self.small = small
        light = ScanLight(small, without: mask)
    }

    /// Paints over the masked places in [band], rows [first]... of a picture [w] wide.
    func cover(_ band: inout [UInt32], first: Int, rows: Int, w: Int) {
        let sw = small.width
        var lit = [Float](repeating: 0, count: 3 * w)
        for row in 0..<rows {
            let y = first + row
            let fy = min(max((Float(y) + 0.5) / Float(small.cell) - 0.5, 0), Float(small.height - 1))
            let y0 = Int(fy), y1 = min(y0 + 1, small.height - 1), ty = fy - Float(y0)
            guard mask[y0 * sw..<(y0 + 1) * sw].contains(true) || mask[y1 * sw..<(y1 + 1) * sw].contains(true) else { continue }
            lit.withUnsafeMutableBufferPointer { light.row(y, w, into: $0.baseAddress!) }
            for x in 0..<w {
                let fx = min(max((Float(x) + 0.5) / Float(small.cell) - 0.5, 0), Float(sw - 1))
                let x0 = Int(fx), x1 = min(x0 + 1, sw - 1), tx = fx - Float(x0)
                func at(_ y: Int, _ x: Int) -> Float { mask[y * sw + x] ? 1 : 0 }
                let on = (at(y0, x0) * (1 - tx) + at(y0, x1) * tx) * (1 - ty) + (at(y1, x0) * (1 - tx) + at(y1, x1) * tx) * ty
                guard on > 0 else { continue }
                let p = band[row * w + x]
                func mix(_ c: Int, _ paper: Float) -> Int { Int(Float(c) + (paper - Float(c)) * on) }
                band[row * w + x] = ScanRaster.rgb(mix(ScanRaster.red(p), lit[x]), mix(ScanRaster.green(p), lit[w + x]), mix(ScanRaster.blue(p), lit[2 * w + x]))
            }
        }
    }

    /// Skin, seen by its colour compared with the paper's, that comes in from the edge.
    static func fingers(_ small: ScanSmall) -> [Bool]? {
        let paper = small.paper()
        return fromTheEdge(small) { p in
            let r = Float(ScanRaster.red(p)) / paper[0], g = Float(ScanRaster.green(p)) / paper[1], b = Float(ScanRaster.blue(p)) / paper[2]
            // Skin of any shade: more red than green, more green than blue, neither pale nor glaring.
            let strong = (r - b) / max(r, 0.01)
            return r >= 0.18 && r <= 1.05 && r > g * 1.08 && g > b * 0.98 && strong >= 0.2 && strong <= 0.72 && r - g < (r - b) * 0.9
        }
    }

    /// Much darker than paper, right from the edge.
    static func table(_ small: ScanSmall) -> [Bool]? {
        let paper = small.paper()
        let limit = ScanRaster.luma(paper[0], paper[1], paper[2]) * 0.55
        return fromTheEdge(small) { Float(ScanRaster.luma($0)) < limit }
    }

    /// The spots of [isIt] that touch the edge, are neither tiny nor a large part of the page, a little widened; nil if there are none.
    private static func fromTheEdge(_ small: ScanSmall, _ isIt: (UInt32) -> Bool) -> [Bool]? {
        let w = small.width, h = small.height
        var seen = [Bool](repeating: false, count: w * h), found = seen
        var any = false
        for start in 0..<w * h {
            let edge = start % w == 0 || start % w == w - 1 || start < w || start >= w * (h - 1)
            guard edge, !seen[start], isIt(small.pixels[start]) else { continue }
            var spot = [start], next = 0, deep = 0
            seen[start] = true
            while next < spot.count {
                let i = spot[next], x = i % w, y = i / w
                next += 1
                deep = max(deep, min(min(x, w - 1 - x), min(y, h - 1 - y)))
                func reach(_ n: Int) {
                    guard !seen[n], isIt(small.pixels[n]) else { return }
                    seen[n] = true
                    spot.append(n)
                }
                if x > 0 { reach(i - 1) }
                if x < w - 1 { reach(i + 1) }
                if y > 0 { reach(i - w) }
                if y < h - 1 { reach(i + w) }
            }
            let share = Float(spot.count) / Float(w * h)
            guard share >= 0.001, share <= 0.12, deep >= min(w, h) / 60 else { continue }
            any = true
            for i in spot { found[i] = true }
        }
        guard any else { return nil }
        // Its blurred rim, and the shadow right next to it.
        let wide = max(2, max(w, h) / 80)
        var out = found
        for i in found.indices where found[i] {
            let x = i % w, y = i / w
            for dy in -wide...wide {
                for dx in -wide...wide where dx * dx + dy * dy <= wide * wide && x + dx >= 0 && x + dx < w && y + dy >= 0 && y + dy < h {
                    out[(y + dy) * w + x + dx] = true
                }
            }
        }
        return out
    }
}
