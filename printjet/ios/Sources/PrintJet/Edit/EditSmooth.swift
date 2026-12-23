import Foundation

/// What is done with the dots of a picture: red, green, blue and opacity for each, these multiplied by it.
enum EditSmooth {
    /// Averages every dot with those up to [rx] and [ry] away, three times, which is almost a Gaussian. Inside the picture only.
    static func smooth(_ px: inout [UInt8], _ w: Int, _ h: Int, _ rx: Int, _ ry: Int) {
        var line = [UInt8](repeating: 0, count: max(w, h) * 4)
        px.withUnsafeMutableBufferPointer { px in
            line.withUnsafeMutableBufferPointer { line in
                func pass(_ start: Int, _ step: Int, _ n: Int, _ r: Int) {
                    var sums = (0, 0, 0), count = 0
                    func take(_ i: Int, _ sign: Int) {
                        guard i >= 0, i < n else { return }
                        let at = (start + i * step) * 4
                        sums = (sums.0 + sign * Int(px[at]), sums.1 + sign * Int(px[at + 1]), sums.2 + sign * Int(px[at + 2]))
                        count += sign
                    }
                    for i in 0..<r { take(i, 1) }
                    for i in 0..<n {
                        take(i + r, 1)
                        (line[i * 4], line[i * 4 + 1], line[i * 4 + 2]) = (UInt8(sums.0 / count), UInt8(sums.1 / count), UInt8(sums.2 / count))
                        take(i - r, -1)
                    }
                    for i in 0..<n { for c in 0..<3 { px[(start + i * step) * 4 + c] = line[i * 4 + c] } }
                }
                for _ in 0..<3 {
                    for y in 0..<h { pass(y * w, 1, w, rx) }
                    for x in 0..<w { pass(x, w, h, ry) }
                }
            }
        }
    }

    /// As bright as this it begins to be see-through, and from this on it is.
    private static let solid = 215, clear = 245

    /// Colours are kept: only where red, green and blue are all high it is white.
    static func clearWhite(_ px: inout [UInt8]) {
        px.withUnsafeMutableBufferPointer { px in
            for i in stride(from: 0, to: px.count - 3, by: 4) where px[i + 3] > 0 {
                let least = Int(min(px[i], px[i + 1], px[i + 2])) * 255 / Int(px[i + 3])
                guard least > solid else { continue }
                let left = max(0, clear - least)
                for c in 0..<4 { px[i + c] = UInt8(Int(px[i + c]) * left / (clear - solid)) }
            }
        }
    }

    static func mostCommon(_ px: [UInt8]) -> Argb? {
        var groups: [UInt32: (n: Int, r: Int, g: Int, b: Int)] = [:]
        for i in stride(from: 0, to: px.count - 3, by: 4) {
            let key = UInt32(px[i] & 0xF0) << 16 | UInt32(px[i + 1] & 0xF0) << 8 | UInt32(px[i + 2] & 0xF0)
            let old = groups[key] ?? (0, 0, 0, 0)
            groups[key] = (old.n + 1, old.r + Int(px[i]), old.g + Int(px[i + 1]), old.b + Int(px[i + 2]))
        }
        return groups.values.max { ($0.n, $0.r) < ($1.n, $1.r) }.map { Argb(0xFF00_0000 | UInt32($0.r / $0.n) << 16 | UInt32($0.g / $0.n) << 8 | UInt32($0.b / $0.n)) }
    }

    /// The colour of the writing on [paper]: that of the dots which differ most from it.
    static func ink(_ px: [UInt8], _ paper: Argb) -> Argb {
        let p = [16, 8, 0].map { Int(paper.value >> $0 & 255) }
        func far(_ i: Int) -> Int { (0..<3).reduce(0) { $0 + abs(Int(px[i + $1]) - p[$1]) } }
        let all = stride(from: 0, to: px.count - 3, by: 4), most = all.map(far).max() ?? 0
        // Nothing but paper, as far as can be told.
        guard most >= 60 else { return .black }
        var sum = [0, 0, 0], n = 0
        for i in all where far(i) * 5 >= most * 4 {
            for c in 0..<3 { sum[c] += Int(px[i + c]) }
            n += 1
        }
        return Argb(0xFF00_0000 | UInt32(sum[0] / n) << 16 | UInt32(sum[1] / n) << 8 | UInt32(sum[2] / n))
    }
}
