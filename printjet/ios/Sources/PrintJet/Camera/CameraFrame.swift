import Foundation

/// A picture of the running camera, small and upright, to look for the paper in it.
enum CameraFrame {
    /// Long enough to find paper, short enough to look often.
    static let edge = 480

    /**
     From the bytes of a camera picture (blue, green, red, one unused; rows [stride] bytes apart) of
     [width] by [height], turned clockwise by [turn] degrees. Each point is the average of a square.
     */
    static func raster(_ bytes: UnsafeRawPointer, stride: Int, width: Int, height: Int, turn: Int, edge: Int = edge) -> ScanRaster {
        let step = max(1, (max(width, height) + edge - 1) / edge), w = width / step, h = height / step, all = step * step
        let out = ScanRaster(width: turn % 180 == 0 ? w : h, height: turn % 180 == 0 ? h : w), across = out.width
        var sums = [Int](repeating: 0, count: w * 3)
        for y in 0..<h {
            for i in sums.indices { sums[i] = 0 }
            for line in 0..<step {
                var p = (bytes + (y * step + line) * stride).assumingMemoryBound(to: UInt8.self)
                for x in 0..<w {
                    for _ in 0..<step {
                        sums[x * 3] += Int(p[0])
                        sums[x * 3 + 1] += Int(p[1])
                        sums[x * 3 + 2] += Int(p[2])
                        p += 4
                    }
                }
            }
            for x in 0..<w {
                let at: Int
                switch turn {
                case 90: at = x * across + (h - 1 - y)
                case 180: at = (h - 1 - y) * across + (w - 1 - x)
                case 270: at = (w - 1 - x) * across + y
                default: at = y * across + x
                }
                let red = UInt32(sums[x * 3 + 2] / all), green = UInt32(sums[x * 3 + 1] / all), blue = UInt32(sums[x * 3] / all)
                out.pixels[at] = 0xFF00_0000 | red << 16 | green << 8 | blue
            }
        }
        return out
    }
}
