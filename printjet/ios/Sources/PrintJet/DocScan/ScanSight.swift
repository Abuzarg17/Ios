import Foundation

/// Places on a flat rectangle (0...1) as they are in a picture where it is seen at an angle, between four corners.
struct ScanSight: Sendable {
    private let a, b, d, e, g, h: Double
    private let from: CGPoint

    init(_ c: Corners) {
        let p = c.all
        let s = (x: Double(p[0].x - p[1].x + p[2].x - p[3].x), y: Double(p[0].y - p[1].y + p[2].y - p[3].y))
        let u = p[1].from(p[2]), v = p[3].from(p[2])
        let den = u.x * v.y - v.x * u.y
        g = (s.x * v.y - v.x * s.y) / den
        h = (u.x * s.y - s.x * u.y) / den
        a = p[1].x - p[0].x + g * p[1].x
        b = p[3].x - p[0].x + h * p[3].x
        d = p[1].y - p[0].y + g * p[1].y
        e = p[3].y - p[0].y + h * p[3].y
        from = p[0]
    }

    func at(_ x: Double, _ y: Double) -> CGPoint {
        let n = g * x + h * y + 1
        return CGPoint(x: (a * x + b * y + from.x) / n, y: (d * x + e * y + from.y) / n)
    }
}

extension ScanRaster {
    /// The colour between the pixels at [x], [y] (0 is the middle of the first one); the edge goes on outside.
    func between(_ x: Float, _ y: Float) -> UInt32 {
        let fx = min(max(x, 0), Float(width - 1)), fy = min(max(y, 0), Float(height - 1))
        let ix = Int(fx), iy = Int(fy)
        let tx = Int((fx - Float(ix)) * 256), ty = Int((fy - Float(iy)) * 256)
        let at = pixels + iy * width + ix, right = ix + 1 < width ? 1 : 0, below = iy + 1 < height ? width : 0
        let (p, q, r, s) = (at[0], at[right], at[below], at[below + right])
        func one(_ shift: UInt32) -> UInt32 {
            let over = Int(p >> shift & 0xFF) * (256 - tx) + Int(q >> shift & 0xFF) * tx
            let under = Int(r >> shift & 0xFF) * (256 - tx) + Int(s >> shift & 0xFF) * tx
            return UInt32((over * (256 - ty) + under * ty + 0x8000) >> 16) << shift
        }
        return 0xFF00_0000 | one(16) | one(8) | one(0)
    }

    /// A new picture whose pixels come from the places that [place] names; the middle of a pixel is at .5, here and there.
    /// What is beside this picture becomes [outside], or goes on as the edge is.
    func drawn(_ w: Int, _ h: Int, outside: UInt32? = nil, _ place: @Sendable (_ x: Double, _ y: Double) -> CGPoint) -> ScanRaster {
        let out = ScanRaster(width: w, height: h)
        Self.inBands(h) { top, bottom in
            for y in top..<bottom {
                for x in 0..<w {
                    let p = place(Double(x) + 0.5, Double(y) + 0.5)
                    if let outside, p.x < 0 || p.y < 0 || p.x > CGFloat(width) || p.y > CGFloat(height) {
                        out.pixels[y * w + x] = outside
                    } else {
                        out.pixels[y * w + x] = between(Float(p.x - 0.5), Float(p.y - 0.5))
                    }
                }
            }
        }
        return out
    }

    /// What lies between [corners], seen straight from above, in [w] x [h] pixels.
    func straightened(_ corners: Corners, _ w: Int, _ h: Int) -> ScanRaster {
        let sight = ScanSight(corners)
        return drawn(w, h) { sight.at($0 / Double(w), $1 / Double(h)) }
    }

    /// Smaller by a whole number, each pixel the mean of those it stands for.
    func smaller(_ by: Int) -> ScanRaster {
        guard by > 1 else { return self }
        let w = max(1, width / by), h = max(1, height / by), out = ScanRaster(width: w, height: h)
        Self.inBands(h) { top, bottom in
            for y in top..<bottom {
                for x in 0..<w {
                    var r = 0, g = 0, b = 0
                    for dy in 0..<min(by, height) {
                        let row = pixels + (y * by + dy) * width + x * by
                        for dx in 0..<min(by, width) {
                            r += Self.red(row[dx])
                            g += Self.green(row[dx])
                            b += Self.blue(row[dx])
                        }
                    }
                    let n = min(by, height) * min(by, width)
                    out.pixels[y * w + x] = Self.rgb(r / n, g / n, b / n)
                }
            }
        }
        return out
    }
}
