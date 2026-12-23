import Foundation
#if canImport(Compression)
import Compression
#endif

/**
 Writes a ZIP file (PKWARE's APPNOTE), one entry after the other, straight to the disk: of a file
 only a piece at a time is in memory. Deflate comes from Apple's Compression framework, whose
 COMPRESSION_ZLIB is raw DEFLATE. More than 65,535 entries and files over 4 GB are written the
 Zip64 way. With a [password] every file is locked with AES-256 as WinZip does it (Zip/ZipLock.swift);
 the names stay readable. (Word/ZipArchive.swift reads ZIPs, Zip/Unpacker.swift unpacks them.)

 Without [close] the file isn't a ZIP yet; [abandon] deletes it.
 */
final class ZipWriter {
    /// How a file is packed. What is packed already, such as a JPEG, only costs time to pack again.
    enum Way { case deflated, stored }

    struct Failure: LocalizedError {
        var errorDescription: String? { "The ZIP file couldn't be written." }
    }

    private struct Entry {
        var name: Data
        var method: UInt16
        var time: UInt32
        var crc: UInt32 = 0
        var packed: UInt64 = 0
        var size: UInt64 = 0
        var at: UInt64
        var isFolder = false
        var isLocked = false
    }

    private let url: URL
    private let out: FileHandle
    private var at: UInt64 = 0
    private var entries: [Entry] = []
    private let password: String?

    /// A file that is there already is written over.
    init(_ url: URL, password: String? = nil) throws {
        self.url = url
        self.password = password
        try Data().write(to: url)
        out = try FileHandle(forWritingTo: url)
    }

    // MARK: - Entries

    /// [name] is the path in the ZIP, with "/" between folders. Without a [date] the entry has the earliest a ZIP can hold.
    func add(_ name: String, _ data: Data, _ way: Way = .deflated, date: Date? = nil) throws {
        var rest = data[...]
        try add(name, way, date, UInt64(data.count)) {
            let part = rest.prefix(Self.piece)
            rest = rest.dropFirst(part.count)
            return part
        }
    }

    /// The contents of a file. [step] is asked between its pieces: throwing there stops it.
    func add(_ name: String, file: URL, _ way: Way = .deflated, date: Date? = nil, step: () throws -> Void = {}) throws {
        let from = try FileHandle(forReadingFrom: file)
        defer { try? from.close() }
        let size = try from.seekToEnd()
        try from.seek(toOffset: 0)
        try add(name, way, date, size) {
            try step()
            return try Self.pooled { try from.read(upToCount: Self.piece) } ?? Data()
        }
    }

    /// An empty folder. Those with files in them needn't be named.
    func addFolder(_ name: String, date: Date? = nil) throws {
        var e = Entry(name: Self.path(name.hasSuffix("/") ? name : name + "/"), method: 0, time: Self.dos(date), at: at)
        e.isFolder = true
        try write(Self.head(e, wide: false))
        entries.append(e)
    }

    /// [next] gives one piece after the other, and nothing at the end. [size] is about how much there will be.
    private func add(_ name: String, _ way: Way, _ date: Date?, _ size: UInt64, _ next: () throws -> Data) throws {
        var e = Entry(name: Self.path(name), method: way == .deflated ? 8 : 0, time: Self.dos(date), at: at)
        // Whether there is room for long sizes has to be known before they are.
        let wide = size > 0xF000_0000
        e.isLocked = password != nil
        try write(Self.head(e, wide: wide))
        let start = at
        let packer = way == .deflated ? try Packer() : nil
        let lock = try password.map { try ZipLock($0) }
        if let lock { try write(lock.start) }
        func put(_ data: Data) throws { try write(lock?.lock(data) ?? data) }
        while true {
            let part = try next()
            e.crc = Self.crc32(part, e.crc)
            e.size += UInt64(part.count)
            if let packer { try put(try packer.pack(part, last: part.isEmpty)) } else { try put(part) }
            if part.isEmpty { break }
        }
        if let lock { try write(lock.end) }
        e.packed = at - start
        guard wide || max(e.size, e.packed) < 0xFFFF_FFFF else { throw Failure() }
        // The sizes and the checksum are known only now: they go into the head that is written already.
        try out.seek(toOffset: e.at)
        try out.write(contentsOf: Self.head(e, wide: wide))
        try out.seek(toOffset: at)
        entries.append(e)
    }

    /// Writes the list of entries: only now it is a ZIP.
    func close() throws {
        let start = at
        for e in entries { try write(Self.listed(e)) }
        let size = at - start, count = UInt64(entries.count)
        if count >= 0xFFFF || size >= 0xFFFF_FFFF || start >= 0xFFFF_FFFF {
            let end = at
            var d = Data()
            d.put(0x0606_4B50 as UInt32); d.put(44 as UInt64); d.put(Self.unix | 45); d.put(45 as UInt16)
            d.put(0 as UInt32); d.put(0 as UInt32); d.put(count); d.put(count); d.put(size); d.put(start)
            d.put(0x0706_4B50 as UInt32); d.put(0 as UInt32); d.put(end); d.put(1 as UInt32)
            try write(d)
        }
        var d = Data()
        d.put(0x0605_4B50 as UInt32); d.put(0 as UInt16); d.put(0 as UInt16)
        d.put(UInt16(min(count, 0xFFFF))); d.put(UInt16(min(count, 0xFFFF)))
        d.put(UInt32(min(size, 0xFFFF_FFFF))); d.put(UInt32(min(start, 0xFFFF_FFFF))); d.put(0 as UInt16)
        try write(d)
        try out.close()
    }

    /// Something went wrong or was stopped: no half of a ZIP is left behind.
    func abandon() {
        try? out.close()
        try? FileManager.default.removeItem(at: url)
    }

    private func write(_ data: Data) throws {
        guard !data.isEmpty else { return }
        try out.write(contentsOf: data)
        at += UInt64(data.count)
    }

    // MARK: - As the format wants it

    /// How much is read and packed at a time.
    static let piece = 1 << 18

    /// Made on a Unix, so that programs there keep the rights below.
    private static let unix: UInt16 = 3 << 8

    /// Names are UTF-8, letters with their accents in one, as other systems write them.
    private static func path(_ name: String) -> Data {
        Data(String(name.drop { $0 == "/" }).precomposedStringWithCanonicalMapping.utf8.prefix(0xFFFF))
    }

    /// The day in the upper half, the time in the lower; nothing before 1980, seconds in twos.
    private static func dos(_ date: Date?) -> UInt32 {
        let first: UInt32 = 1 << 21 | 1 << 16
        guard let date else { return first }
        let c = Calendar(identifier: .gregorian).dateComponents([.year, .month, .day, .hour, .minute, .second], from: date)
        guard let year = c.year, (1980...2107).contains(year) else { return first }
        func part(_ n: Int?, _ by: UInt32) -> UInt32 { UInt32(n ?? 0) << by }
        return part(year - 1980, 25) | part(c.month, 21) | part(c.day, 16) | part(c.hour, 11) | part(c.minute, 5) | UInt32(c.second ?? 0) / 2
    }

    /// What a program has to know to read an entry: folders and Deflate, files over 4 GB, or AES.
    private static func version(_ e: Entry, _ wide: Bool) -> UInt16 { e.isLocked ? 51 : wide ? 45 : 20 }

    /// Its name is in UTF-8, and whether it is locked.
    private static func marks(_ e: Entry) -> UInt16 { e.isLocked ? 0x0801 : 0x0800 }

    /**
     How a locked entry is packed really: "AE-2", which leaves out the checksum, as that would tell
     something about the contents; what is in them proves itself with the code at its end.
     */
    private static func locked(_ e: Entry) -> Data {
        guard e.isLocked else { return Data() }
        var d = Data()
        d.put(0x9901 as UInt16); d.put(7 as UInt16); d.put(2 as UInt16); d.append(contentsOf: Array("AE".utf8)); d.append(3); d.put(e.method)
        return d
    }

    /// What stands before an entry's contents.
    private static func head(_ e: Entry, wide: Bool) -> Data {
        var d = Data()
        let lock = locked(e)
        d.put(0x0403_4B50 as UInt32); d.put(version(e, wide)); d.put(marks(e)); d.put(e.isLocked ? 99 : e.method); d.put(e.time); d.put(e.isLocked ? 0 : e.crc)
        d.put(wide ? 0xFFFF_FFFF : UInt32(e.packed)); d.put(wide ? 0xFFFF_FFFF : UInt32(e.size))
        d.put(UInt16(e.name.count)); d.put(UInt16((wide ? 20 : 0) + lock.count))
        d.append(e.name)
        d.append(lock)
        if wide { d.put(1 as UInt16); d.put(16 as UInt16); d.put(e.size); d.put(e.packed) }
        return d
    }

    /// Its line in the list at the end.
    private static func listed(_ e: Entry) -> Data {
        var long = Data()
        for n in [e.size, e.packed, e.at] where n >= 0xFFFF_FFFF { long.put(n) }
        func short(_ n: UInt64) -> UInt32 { UInt32(min(n, 0xFFFF_FFFF)) }
        let version = Self.version(e, !long.isEmpty), lock = locked(e)
        var d = Data()
        d.put(0x0201_4B50 as UInt32); d.put(unix | version); d.put(version); d.put(marks(e)); d.put(e.isLocked ? 99 : e.method); d.put(e.time); d.put(e.isLocked ? 0 : e.crc)
        d.put(short(e.packed)); d.put(short(e.size)); d.put(UInt16(e.name.count)); d.put(UInt16((long.isEmpty ? 0 : long.count + 4) + lock.count))
        d.put(0 as UInt16); d.put(0 as UInt16); d.put(0 as UInt16)
        // A file everybody may read, or a folder.
        d.put(e.isFolder ? 0o040755 << 16 | 0x10 : 0o100644 << 16 as UInt32); d.put(short(e.at))
        d.append(e.name)
        d.append(lock)
        if !long.isEmpty { d.put(1 as UInt16); d.put(UInt16(long.count)); d.append(long) }
        return d
    }

    // MARK: - Checksum

    private static let table: [UInt32] = (0..<256).map { n in (0..<8).reduce(UInt32(n)) { c, _ in c & 1 == 1 ? 0xEDB8_8320 ^ c >> 1 : c >> 1 } }

    /// CRC-32 of [data], or of it after what [before] is the checksum of.
    static func crc32(_ data: Data, _ before: UInt32 = 0) -> UInt32 {
        table.withUnsafeBufferPointer { t in
            data.withUnsafeBytes { bytes in ~bytes.reduce(~before) { c, b in t[Int(UInt8(truncatingIfNeeded: c) ^ b)] ^ c >> 8 } }
        }
    }

    private static func pooled<T>(_ work: () throws -> T) rethrows -> T {
        #if canImport(ObjectiveC)
        try autoreleasepool(invoking: work)
        #else
        try work()
        #endif
    }

    // MARK: - Deflate

    #if canImport(Compression)
    private final class Packer {
        private let stream = UnsafeMutablePointer<compression_stream>.allocate(capacity: 1)
        private let room = UnsafeMutablePointer<UInt8>.allocate(capacity: ZipWriter.piece)
        private var isOpen = false

        init() throws {
            // What was reserved is given back below, in either case.
            guard compression_stream_init(stream, COMPRESSION_STREAM_ENCODE, COMPRESSION_ZLIB) == COMPRESSION_STATUS_OK else { throw Failure() }
            isOpen = true
        }

        deinit {
            if isOpen { compression_stream_destroy(stream) }
            stream.deallocate()
            room.deallocate()
        }

        func pack(_ data: Data, last: Bool) throws -> Data {
            var out = Data()
            // An empty Data may have no address at all.
            let bytes = data.isEmpty ? Data([0]) : data
            try bytes.withUnsafeBytes { (from: UnsafeRawBufferPointer) in
                guard let start = from.bindMemory(to: UInt8.self).baseAddress else { throw Failure() }
                stream.pointee.src_ptr = start
                stream.pointee.src_size = data.count
                while true {
                    stream.pointee.dst_ptr = room
                    stream.pointee.dst_size = ZipWriter.piece
                    let status = compression_stream_process(stream, last ? Int32(COMPRESSION_STREAM_FINALIZE.rawValue) : 0)
                    out.append(room, count: ZipWriter.piece - stream.pointee.dst_size)
                    if status == COMPRESSION_STATUS_END { return }
                    guard status == COMPRESSION_STATUS_OK else { throw Failure() }
                    // It has taken everything, and had room left for what came of it.
                    if !last, stream.pointee.src_size == 0, stream.pointee.dst_size > 0 { return }
                }
            }
            return out
        }
    }
    #else
    /// For the checks on machines without Apple's Compression framework.
    private final class Packer {
        private var all = Data()

        init() throws {}

        func pack(_ data: Data, last: Bool) throws -> Data {
            all.append(data)
            guard last else { return Data() }
            guard let packed = ZipFallbackInflate.deflate(all) else { throw Failure() }
            return packed
        }
    }
    #endif
}

private extension Data {
    /// The lowest byte first, as everything in a ZIP.
    mutating func put<T: FixedWidthInteger>(_ n: T) { Swift.withUnsafeBytes(of: n.littleEndian) { append(contentsOf: $0) } }
}
