import Foundation

/**
 Raw DEFLATE (RFC 1951) for the checks on machines without Apple's Compression framework. The
 app itself never uses this: on iPhone, ZipArchive inflates with Compression.
 */
enum ZipFallbackInflate {
    private struct Huffman {
        var counts = [Int](repeating: 0, count: 16)
        var symbols: [Int] = []

        init?(_ lengths: [Int]) {
            for l in lengths { counts[l] += 1 }
            counts[0] = 0
            var left = 1
            for len in 1..<16 {
                left <<= 1
                left -= counts[len]
                if left < 0 { return nil }
            }
            var offs = [Int](repeating: 0, count: 16)
            for len in 1..<15 { offs[len + 1] = offs[len] + counts[len] }
            symbols = [Int](repeating: 0, count: lengths.count)
            for (sym, l) in lengths.enumerated() where l != 0 {
                symbols[offs[l]] = sym
                offs[l] += 1
            }
        }
    }

    private struct Reader {
        let b: [UInt8]
        var pos = 0
        var bit = 0
        var bitCount = 0

        mutating func bits(_ need: Int) -> Int? {
            var val = bit
            while bitCount < need {
                guard pos < b.count else { return nil }
                val |= Int(b[pos]) << bitCount
                pos += 1
                bitCount += 8
            }
            bit = val >> need
            bitCount -= need
            return val & ((1 << need) - 1)
        }

        mutating func decode(_ h: Huffman) -> Int? {
            var code = 0, first = 0, index = 0
            for len in 1..<16 {
                guard let x = bits(1) else { return nil }
                code |= x
                let count = h.counts[len]
                if code - count < first { return h.symbols[index + (code - first)] }
                index += count
                first += count
                first <<= 1
                code <<= 1
            }
            return nil
        }
    }

    private static let lenBase = [3, 4, 5, 6, 7, 8, 9, 10, 11, 13, 15, 17, 19, 23, 27, 31, 35, 43, 51, 59, 67, 83, 99, 115, 131, 163, 195, 227, 258]
    private static let lenExtra = [0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4, 5, 5, 5, 5, 0]
    private static let distBase = [1, 2, 3, 4, 5, 7, 9, 13, 17, 25, 33, 49, 65, 97, 129, 193, 257, 385, 513, 769, 1025, 1537, 2049, 3073, 4097, 6145, 8193, 12289, 16385, 24577]
    private static let distExtra = [0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 6, 7, 7, 8, 8, 9, 9, 10, 10, 11, 11, 12, 12, 13, 13]

    /// [expected]: how many bytes it must come to, if that is known.
    static func inflate(_ data: Data, expected: Int? = nil) -> Data? {
        var r = Reader(b: [UInt8](data))
        var out: [UInt8] = []
        out.reserveCapacity(expected ?? data.count * 3)
        var last = 0
        repeat {
            guard let fin = r.bits(1), let type = r.bits(2) else { return nil }
            last = fin
            switch type {
            case 0:
                r.bit = 0
                r.bitCount = 0
                guard r.pos + 4 <= r.b.count else { return nil }
                let len = Int(r.b[r.pos]) | Int(r.b[r.pos + 1]) << 8
                r.pos += 4
                guard r.pos + len <= r.b.count else { return nil }
                out += r.b[r.pos..<(r.pos + len)]
                r.pos += len
            case 1, 2:
                var lit: Huffman
                var dist: Huffman
                if type == 1 {
                    var l = [Int](repeating: 8, count: 288)
                    for i in 144..<256 { l[i] = 9 }
                    for i in 256..<280 { l[i] = 7 }
                    lit = Huffman(l)!
                    dist = Huffman([Int](repeating: 5, count: 30))!
                } else {
                    guard let hlit = r.bits(5), let hdist = r.bits(5), let hclen = r.bits(4) else { return nil }
                    let order = [16, 17, 18, 0, 8, 7, 9, 6, 10, 5, 11, 4, 12, 3, 13, 2, 14, 1, 15]
                    var cl = [Int](repeating: 0, count: 19)
                    for i in 0..<(hclen + 4) { guard let v = r.bits(3) else { return nil }; cl[order[i]] = v }
                    guard let clh = Huffman(cl) else { return nil }
                    var lengths: [Int] = []
                    while lengths.count < hlit + 257 + hdist + 1 {
                        guard let sym = r.decode(clh) else { return nil }
                        if sym < 16 { lengths.append(sym); continue }
                        var rep = 0, val = 0
                        if sym == 16 {
                            guard let prev = lengths.last, let x = r.bits(2) else { return nil }
                            val = prev
                            rep = 3 + x
                        } else if sym == 17 {
                            guard let x = r.bits(3) else { return nil }
                            rep = 3 + x
                        } else {
                            guard let x = r.bits(7) else { return nil }
                            rep = 11 + x
                        }
                        lengths += [Int](repeating: val, count: rep)
                    }
                    guard lengths.count == hlit + 257 + hdist + 1,
                          let l = Huffman(Array(lengths[0..<(hlit + 257)])),
                          let d = Huffman(Array(lengths[(hlit + 257)...])) else { return nil }
                    lit = l
                    dist = d
                }
                while true {
                    guard let sym = r.decode(lit) else { return nil }
                    if sym < 256 {
                        out.append(UInt8(sym))
                    } else if sym == 256 {
                        break
                    } else {
                        let i = sym - 257
                        guard i < 29, let e = r.bits(lenExtra[i]), let ds = r.decode(dist), ds < 30, let de = r.bits(distExtra[ds]) else { return nil }
                        let len = lenBase[i] + e
                        let d = distBase[ds] + de
                        guard d <= out.count else { return nil }
                        for _ in 0..<len { out.append(out[out.count - d]) }
                    }
                    if let expected, out.count > expected { return nil }
                }
            default:
                return nil
            }
            if let expected, out.count > expected { return nil }
        } while last == 0
        return expected == nil || out.count == expected ? Data(out) : nil
    }
}
