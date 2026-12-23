import Foundation
#if canImport(Compression)
import Compression
#endif

/**
 Reads a zip file (PKWARE's APPNOTE): the central directory at its end, then each entry on demand,
 stored or deflated. Deflate is undone with Apple's Compression framework (COMPRESSION_ZLIB is raw
 DEFLATE, RFC 1951), so no package is added. The file is memory-mapped: it costs no memory until a
 part is read, and reads from several threads are safe.

 Nothing here trusts the file: every offset and length is checked against the file, an entry is
 read only up to the limit its caller gives (a "zip bomb" can't fill the phone's memory), an entry
 that inflates to more or less than it declared is refused, and encrypted entries are not read.
 */
final class ZipArchive {
    struct Entry {
        let name: String
        let method: UInt16
        let flags: UInt16
        let compressedSize: UInt64
        let size: UInt64
        let localOffset: UInt64
    }

    /// An entry as the central directory has it: its [name] in bytes, [made] by which system, [extra] with what else is known.
    struct Listed {
        let name: Data
        let made: UInt16, flags: UInt16, method: UInt16
        let time: UInt32, crc: UInt32
        let packed: UInt64, size: UInt64
        let attributes: UInt32
        let offset: UInt64
        let extra: Data
    }

    enum Failure: Error { case notZip, damaged, tooMany, part }

    /// More entries than this: not a document.
    static let maxEntries = 50_000

    private let lock = NSLock()
    private var data: Data?
    /// Entries by name, lowercased and without a leading "/" (OPC part names ignore case).
    private(set) var entries: [String: Entry] = [:]
    /// Names as stored, in the order of the central directory.
    private(set) var names: [String] = []

    init(url: URL) throws {
        var d = try Data(contentsOf: url, options: .alwaysMapped)
        if d.startIndex != 0 { d = Data(d) }
        try readDirectory(d)
        data = d
    }

    init(data d0: Data) throws {
        let d = d0.startIndex == 0 ? d0 : Data(d0)
        try readDirectory(d)
        data = d
    }

    /// Lets go of the file; later reads return nil.
    func close() {
        lock.lock()
        data = nil
        lock.unlock()
    }

    static func key(_ name: String) -> String {
        var n = Substring(name)
        while n.first == "/" { n = n.dropFirst() }
        return n.lowercased()
    }

    func entry(_ name: String) -> Entry? { entries[Self.key(name)] }

    /// An entry's bytes, or nil when it is missing, bigger than [limit], damaged or encrypted.
    func bytes(_ name: String, limit: Int) -> Data? {
        guard let e = entry(name) else { return nil }
        return read(e, limit: limit)
    }

    /// Up to [count] bytes from the start of an entry (for sniffing), or nil.
    func prefix(_ name: String, count: Int, limit: Int) -> Data? {
        guard let all = bytes(name, limit: limit) else { return nil }
        return all.prefix(count)
    }

    func read(_ e: Entry, limit: Int) -> Data? {
        lock.lock()
        let d = data
        lock.unlock()
        guard let d else { return nil }
        if e.flags & 1 != 0 { return nil }
        guard limit >= 0, e.size <= UInt64(limit), e.compressedSize <= UInt64(d.count), e.localOffset <= UInt64(d.count) else { return nil }
        let lo = Int(e.localOffset)
        guard Self.u32(d, lo) == 0x0403_4b50, let nameLen = Self.u16(d, lo + 26), let extraLen = Self.u16(d, lo + 28) else { return nil }
        let start = lo + 30 + Int(nameLen) + Int(extraLen)
        let csize = Int(e.compressedSize)
        let size = Int(e.size)
        guard start >= 0, start <= d.count, csize <= d.count - start else { return nil }
        switch e.method {
        case 0:
            guard csize == size else { return nil }
            return d.subdata(in: start..<(start + csize))
        case 8:
            return Self.inflate(d, from: start, count: csize, expected: size)
        default:
            return nil
        }
    }

    // MARK: - Central directory

    private func readDirectory(_ d: Data) throws {
        var list: [String: Entry] = [:]
        var order: [String] = []
        for e in try Self.listed(d, most: Self.maxEntries) {
            let name = String(decoding: e.name, as: UTF8.self)
            if name.hasSuffix("/") { continue }
            let key = Self.key(name)
            if list[key] == nil { order.append(name) }
            list[key] = Entry(name: name, method: e.method, flags: e.flags, compressedSize: e.packed, size: e.size, localOffset: e.offset)
        }
        entries = list
        names = order
    }

    /// Every line of the central directory, folders too, in its order. Nothing in it is checked against the file yet.
    /// (Zip/UnpackZip.swift reads on from here: what is locked, and files of any size.)
    static func listed(_ d: Data, most: Int) throws -> [Listed] {
        guard d.count >= 22 else { throw Failure.notZip }
        // The end record is in the last 64 KB + 22 bytes (its comment is at most 65535 bytes).
        let lowest = max(0, d.count - 65_557)
        var eocd = -1
        var i = d.count - 22
        while i >= lowest {
            if d[i] == 0x50, d[i + 1] == 0x4b, d[i + 2] == 0x05, d[i + 3] == 0x06 { eocd = i; break }
            i -= 1
        }
        guard eocd >= 0, let count16 = Self.u16(d, eocd + 10), let size32 = Self.u32(d, eocd + 12),
              let offset32 = Self.u32(d, eocd + 16) else { throw Failure.notZip }
        // The last piece of an archive in several files.
        if let disk = Self.u16(d, eocd + 4), disk != 0, disk != 0xFFFF { throw Failure.part }
        var count = UInt64(count16)
        var dirOffset = UInt64(offset32)
        var dirSize = UInt64(size32)
        if count16 == 0xFFFF || size32 == 0xFFFF_FFFF || offset32 == 0xFFFF_FFFF {
            // Zip64: a locator just before the end record points at the Zip64 end record.
            let loc = eocd - 20
            if loc >= 0, Self.u32(d, loc) == 0x0706_4b50, let at = Self.u64(d, loc + 8), at < UInt64(d.count) {
                let z = Int(at)
                guard Self.u32(d, z) == 0x0606_4b50, let n = Self.u64(d, z + 32), let s = Self.u64(d, z + 40),
                      let o = Self.u64(d, z + 48) else { throw Failure.damaged }
                count = n
                dirSize = s
                dirOffset = o
            }
        }
        guard count <= UInt64(most) else { throw Failure.tooMany }
        guard dirOffset <= UInt64(d.count), dirSize <= UInt64(d.count) else { throw Failure.damaged }
        var p = Int(dirOffset)
        var all: [Listed] = []
        for _ in 0..<Int(count) {
            guard Self.u32(d, p) == 0x0201_4b50,
                  let made = Self.u16(d, p + 4), let time = Self.u32(d, p + 12), let crc = Self.u32(d, p + 16),
                  let attributes = Self.u32(d, p + 38), let flags = Self.u16(d, p + 8), let method = Self.u16(d, p + 10),
                  let csize32 = Self.u32(d, p + 20), let size32e = Self.u32(d, p + 24),
                  let nameLen = Self.u16(d, p + 28), let extraLen = Self.u16(d, p + 30), let commentLen = Self.u16(d, p + 32),
                  let offset32e = Self.u32(d, p + 42) else { throw Failure.damaged }
            let nameStart = p + 46
            let extraStart = nameStart + Int(nameLen)
            let next = extraStart + Int(extraLen) + Int(commentLen)
            guard next <= d.count else { throw Failure.damaged }
            var csize = UInt64(csize32), size = UInt64(size32e), offset = UInt64(offset32e)
            // Zip64 sizes and offset, in the extra field, for the fields that read 0xFFFFFFFF.
            var x = extraStart
            while x + 4 <= extraStart + Int(extraLen) {
                guard let id = Self.u16(d, x), let len = Self.u16(d, x + 2) else { break }
                if id == 0x0001 {
                    var f = x + 4
                    if size32e == 0xFFFF_FFFF, let v = Self.u64(d, f) { size = v; f += 8 }
                    if csize32 == 0xFFFF_FFFF, let v = Self.u64(d, f) { csize = v; f += 8 }
                    if offset32e == 0xFFFF_FFFF, let v = Self.u64(d, f) { offset = v }
                }
                x += 4 + Int(len)
            }
            all.append(Listed(name: d.subdata(in: nameStart..<extraStart), made: made, flags: flags, method: method, time: time, crc: crc, packed: csize, size: size,
                              attributes: attributes, offset: offset, extra: d.subdata(in: extraStart..<(extraStart + Int(extraLen)))))
            p = next
        }
        return all
    }

    // MARK: - Little-endian fields, bounds-checked

    static func u16(_ d: Data, _ o: Int) -> UInt16? {
        guard o >= 0, o + 2 <= d.count else { return nil }
        return UInt16(d[o]) | UInt16(d[o + 1]) << 8
    }

    static func u32(_ d: Data, _ o: Int) -> UInt32? {
        guard o >= 0, o + 4 <= d.count else { return nil }
        return UInt32(d[o]) | UInt32(d[o + 1]) << 8 | UInt32(d[o + 2]) << 16 | UInt32(d[o + 3]) << 24
    }

    static func u64(_ d: Data, _ o: Int) -> UInt64? {
        guard let lo = u32(d, o), let hi = u32(d, o + 4) else { return nil }
        return UInt64(lo) | UInt64(hi) << 32
    }

    // MARK: - Inflate

    /// Raw DEFLATE at [start]..<[start]+[count] of [d], which must come to exactly [expected] bytes.
    static func inflate(_ d: Data, from start: Int, count: Int, expected: Int) -> Data? {
        if expected == 0 { return Data() }
        #if canImport(Compression)
        // One byte more than declared: an entry that fills it inflates to more than it said.
        let capacity = expected + 1
        var out = Data(count: capacity)
        let written = out.withUnsafeMutableBytes { (dst: UnsafeMutableRawBufferPointer) -> Int in
            d.withUnsafeBytes { (src: UnsafeRawBufferPointer) -> Int in
                guard let s = src.baseAddress, let o = dst.baseAddress else { return 0 }
                return compression_decode_buffer(o.assumingMemoryBound(to: UInt8.self), capacity,
                                                  s.advanced(by: start).assumingMemoryBound(to: UInt8.self), count,
                                                  nil, COMPRESSION_ZLIB)
            }
        }
        guard written == expected else { return nil }
        out.count = expected
        return out
        #else
        // Without Apple's Compression framework (the Linux test build): the test's own inflater.
        return ZipFallbackInflate.inflate(d.subdata(in: start..<(start + count)), expected: expected)
        #endif
    }
}
