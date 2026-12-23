import Foundation

/// "Packs" without making anything smaller, for the checks on machines without Apple's Compression framework.
extension ZipFallbackInflate {
    static func deflate(_ data: Data) -> Data? {
        var out = Data(), at = data.startIndex
        repeat {
            let n = min(65535, data.endIndex - at), last = at + n == data.endIndex
            out.append(contentsOf: [last ? 1 : 0, UInt8(n & 255), UInt8(n >> 8), UInt8(~n & 255), UInt8(~n >> 8 & 255)])
            out.append(data[at..<(at + n)])
            at += n
        } while at < data.endIndex
        return out
    }
}
