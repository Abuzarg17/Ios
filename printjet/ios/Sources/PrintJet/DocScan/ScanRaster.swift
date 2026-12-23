import Foundation

/**
 A picture's pixels in memory of their own: one UInt32 each, 0xAARRGGBB, row after row. Core Graphics
 draws into it as 32 bits little endian with the unused byte first.

 Several threads may read it at once, and write to different rows of it.
 */
final class ScanRaster: @unchecked Sendable {
    let width: Int
    let height: Int
    let pixels: UnsafeMutablePointer<UInt32>

    var count: Int { width * height }

    init(width: Int, height: Int, filled: UInt32 = 0xFF00_0000) {
        self.width = max(1, width)
        self.height = max(1, height)
        pixels = .allocate(capacity: self.width * self.height)
        pixels.initialize(repeating: filled, count: self.width * self.height)
    }

    deinit { pixels.deallocate() }

    subscript(x: Int, y: Int) -> UInt32 {
        get { pixels[y * width + x] }
        set { pixels[y * width + x] = newValue }
    }

    static func rgb(_ r: Int, _ g: Int, _ b: Int) -> UInt32 { 0xFF00_0000 | UInt32(r) << 16 | UInt32(g) << 8 | UInt32(b) }

    static func luma(_ p: UInt32) -> Int { (299 * red(p) + 587 * green(p) + 114 * blue(p) + 500) / 1000 }

    static func red(_ p: UInt32) -> Int { Int(p >> 16 & 0xFF) }
    static func green(_ p: UInt32) -> Int { Int(p >> 8 & 0xFF) }
    static func blue(_ p: UInt32) -> Int { Int(p & 0xFF) }
    /// 0: red, 1: green, 2: blue.
    static func part(_ p: UInt32, _ c: Int) -> Int { Int(p >> UInt32(16 - 8 * c) & 0xFF) }

    /// The brightness from red, green and blue as plain numbers.
    static func luma(_ r: Float, _ g: Float, _ b: Float) -> Float { 0.299 * r + 0.587 * g + 0.114 * b }

    /// Calls [work] with the first and the end row of bands that together cover [height], on several threads; waits for all.
    static func inBands(_ height: Int, rows: Int = 48, _ work: @Sendable (_ top: Int, _ bottom: Int) -> Void) {
        DispatchQueue.concurrentPerform(iterations: (height + rows - 1) / rows) { work($0 * rows, min(height, ($0 + 1) * rows)) }
    }
}

/// A small copy of a picture, each pixel the mean of [cell] x [cell]: enough to judge light and colours.
struct ScanSmall: @unchecked Sendable {
    let width: Int
    let height: Int
    let pixels: [UInt32]
    let cell: Int

    private static let edge = 400

    init(_ p: ScanRaster) {
        let cell = max(1, (max(p.width, p.height) + Self.edge - 1) / Self.edge)
        let w = (p.width + cell - 1) / cell, h = (p.height + cell - 1) / cell
        let out = ScanRaster(width: w, height: h)
        DispatchQueue.concurrentPerform(iterations: h) { sy in
            let y = sy * cell, rows = min(cell, p.height - y)
            for sx in 0..<w {
                let x = sx * cell, columns = min(cell, p.width - x)
                var r = 0, g = 0, b = 0
                for dy in 0..<rows {
                    let row = p.pixels + (y + dy) * p.width + x
                    for dx in 0..<columns {
                        let c = row[dx]
                        r += ScanRaster.red(c)
                        g += ScanRaster.green(c)
                        b += ScanRaster.blue(c)
                    }
                }
                let n = rows * columns
                out[sx, sy] = ScanRaster.rgb(r / n, g / n, b / n)
            }
        }
        (width, height, self.cell) = (w, h, cell)
        pixels = Array(UnsafeBufferPointer(start: out.pixels, count: out.count))
    }

    /// The paper's own colour, r, g and b: what a tenth of the picture is brighter than.
    func paper() -> [Float] {
        (0..<3).map { c in
            var counts = [Int](repeating: 0, count: 256)
            for p in pixels { counts[ScanRaster.part(p, c)] += 1 }
            var left = pixels.count / 10, v = 255
            while v > 1, left >= counts[v] {
                left -= counts[v]
                v -= 1
            }
            return Float(v)
        }
    }

    /// Whether anything on the page has a colour of its own, whatever the light: a stamp or a picture, not a line in blue ink.
    var isColourful: Bool {
        let paper = paper()
        let coloured = pixels.reduce(0) { n, p in
            let r = min(1, Float(ScanRaster.red(p)) / paper[0]), g = min(1, Float(ScanRaster.green(p)) / paper[1]), b = min(1, Float(ScanRaster.blue(p)) / paper[2])
            return max(r, max(g, b)) - min(r, min(g, b)) > 0.22 ? n + 1 : n
        }
        return Float(coloured) > Float(pixels.count) * 0.015
    }
}

/**
 How bright, and in which colour, bare paper is at each place of a page: the brightest spot of small
 blocks; what is dark and narrower than [reach] blocks to each side (letters) is closed from around it,
 which leaves a shadow's soft edge where it is; then smoothed, and read back between the blocks. Things
 with a colour of their own are never taken for paper.
 */
struct ScanLight: @unchecked Sendable {
    private let gw: Int
    private let gh: Int
    private let step: Float
    private let grid: [[Float]]

    private static let reach = 3
    private static let picture = 4

    /// [without] marks pixels of the small copy that aren't paper (a finger): the light there is taken from around.
    init(_ small: ScanSmall, without: [Bool]? = nil) {
        let paper = small.paper()
        let block = max(2, min(small.width, small.height) / 90)
        let gw = (small.width + block - 1) / block, gh = (small.height + block - 1) / block
        var most = [Int](repeating: -1, count: gw * gh)
        var best = [UInt32](repeating: 0, count: gw * gh)
        func look(_ at: (Int) -> Bool) {
            for y in 0..<small.height {
                for x in 0..<small.width {
                    let i = y * small.width + x
                    guard at(i) else { continue }
                    let v = ScanRaster.luma(small.pixels[i]), to = y / block * gw + x / block
                    if v > most[to] { (most[to], best[to]) = (v, small.pixels[i]) }
                }
            }
        }
        look { without?[$0] != true && !Self.isColoured(small.pixels[$0], paper) }
        if most.allSatisfy({ $0 < 0 }) { look { _ in true } }

        // What lies around a block, itself included; at the edge the edge again.
        let around: [[Int]] = (0..<gw * gh).map { i in
            (-1...1).flatMap { dy in (-1...1).map { dx in min(max(i / gw + dy, 0), gh - 1) * gw + min(max(i % gw + dx, 0), gw - 1) } }
        }
        // A pale band inside a colour picture is no paper either.
        var bare = most.map { $0 < 0 }
        for _ in 0..<Self.picture { bare = around.map { $0.contains { bare[$0] } } }
        for _ in 0..<Self.picture { bare = around.map { $0.allSatisfy { bare[$0] } } }
        if bare.contains(false) { for i in bare.indices where bare[i] { most[i] = -1 } }
        // Blocks without any paper take what is next to them, from the outside in.
        while most.contains(where: { $0 < 0 }) {
            let before = most, colours = best
            for i in before.indices where before[i] < 0 {
                let known = around[i].filter { before[$0] >= 0 }
                guard !known.isEmpty else { continue }
                let sum = (0..<3).map { c in known.reduce(0) { $0 + ScanRaster.part(colours[$1], c) } / known.count }
                best[i] = ScanRaster.rgb(sum[0], sum[1], sum[2])
                most[i] = ScanRaster.luma(best[i])
            }
        }
        var order = Array(0..<gw * gh)
        func pick(_ better: (Int, Int) -> Bool) {
            let from = order
            order = from.indices.map { i in around[i].reduce(from[i]) { better(from[$1], $0) ? from[$1] : $0 } }
        }
        for _ in 0..<Self.reach { pick { most[$0] > most[$1] } }
        for _ in 0..<Self.reach { pick { most[$0] < most[$1] } }
        func smooth(_ from: [Float]) -> [Float] { around.map { $0.reduce(Float(0)) { $0 + from[$1] } / 9 } }
        grid = (0..<3).map { c in smooth(smooth(order.map { Float(ScanRaster.part(best[$0], c)) })) }
        (self.gw, self.gh, step) = (gw, gh, Float(block * small.cell))
    }

    /// The lightest and darkest part of the paper, without the outermost tenth of each.
    var range: (dark: Float, bright: Float) {
        let all = (0..<gw * gh).map { ScanRaster.luma(grid[0][$0], grid[1][$0], grid[2][$0]) }.sorted()
        return (all[all.count / 10], all[all.count * 9 / 10])
    }

    /// The light along one row of the full picture of [w] pixels: red, green and blue one after the other in [out], which holds 3 x [w].
    func row(_ y: Int, _ w: Int, into out: UnsafeMutablePointer<Float>) {
        let fy = min(max((Float(y) + 0.5) / step - 0.5, 0), Float(gh - 1))
        let y0 = Int(fy), y1 = min(y0 + 1, gh - 1), ty = fy - Float(y0)
        for c in 0..<3 {
            grid[c].withUnsafeBufferPointer { from in
                let to = out + c * w
                for x in 0..<w {
                    let fx = min(max((Float(x) + 0.5) / step - 0.5, 0), Float(gw - 1))
                    let x0 = Int(fx), x1 = min(x0 + 1, gw - 1), tx = fx - Float(x0)
                    let top = from[y0 * gw + x0] * (1 - tx) + from[y0 * gw + x1] * tx
                    let bottom = from[y1 * gw + x0] * (1 - tx) + from[y1 * gw + x1] * tx
                    to[x] = max(1, top * (1 - ty) + bottom * ty)
                }
            }
        }
    }

    /// Another colour than the paper's, whatever the light on it.
    private static func isColoured(_ p: UInt32, _ paper: [Float]) -> Bool {
        let r = Float(ScanRaster.red(p)) / paper[0], g = Float(ScanRaster.green(p)) / paper[1], b = Float(ScanRaster.blue(p)) / paper[2]
        let high = max(r, max(g, b))
        return high - min(r, min(g, b)) > 0.18 * high
    }
}
