import Foundation

/// Room on the iPhone, looked at before and while large files are written: 50 MiB always stay free.
enum ZipRoom {
    static let spare: Int64 = 50 << 20
    static let message = "The iPhone is too full for this. Make some room first."

    /// Replaced in the checks.
    static var free: (URL) -> Int64 = { url in
        ((try? FileManager.default.attributesOfFileSystem(forPath: url.path))?[.systemFreeSize] as? NSNumber)?.int64Value ?? .max
    }

    static func isShort(_ folder: URL, _ needed: Int64 = 0) -> Bool { free(folder) - spare <= needed }

    static func check(_ folder: URL, _ needed: Int64 = 0) throws {
        if isShort(folder, needed) { throw LibraryError(message) }
    }
}

/**
 Something that was in an archive: its [name] without the [ending], the names of the [folders]
 around it, and the [file]; nil for a folder. The names are safe to use.
 */
struct Unpacked {
    var folders: [String]
    var name: String
    var ending = ""
    var file: URL?
}

/// The archive needs a password, or the one given is wrong.
struct UnpackLocked: Error, Equatable { var wrong: Bool }

/**
 Unpacks ZIP archives (also with a password), TAR and GZ. What an archive is, its first bytes say.

 An archive can come from anybody. So every file gets a folder of its own, with a name made here:
 nothing an archive calls its files leads elsewhere. Links are left out, and there are limits for
 how many files and how much may come out of it.
 */
enum Unpacker {
    /// Archives with more files than this are refused. (Changed in the checks.)
    static var mostFiles = 10_000

    /// A small archive that turns into very much is made to fill phones: past [bombFrom] bytes, no more than this many times its size.
    private static let bombRatio: Int64 = 200
    static var bombFrom: Int64 = 500_000_000

    static let refusal = "ZIP, TAR and GZ archives can be unpacked here, but not 7z and RAR."
    private static let foreign = "This archive is packed in a way that isn't supported."
    private static let part = "This is one part of an archive in several files. It can't be unpacked here."
    private static let damaged = "This archive couldn't be unpacked. It may be damaged."

    /**
     Unpacks [archive], which the user knows as [name], into the folder [into], which the caller clears if this fails.
     [step] hears how far it is, 0 to 1, again and again: throwing there stops it.
     Throws [UnpackLocked], or a sentence for the user.
     */
    static func unpack(_ archive: URL, name: String, into: URL, password: String? = nil, step: @escaping (Double) throws -> Void = { _ in }) throws -> [Unpacked] {
        try FileManager.default.createDirectory(at: into, withIntermediateDirectories: true)
        let size = Int64((try? FileManager.default.attributesOfItem(atPath: archive.path)[.size] as? NSNumber)??.int64Value ?? 0)
        try ZipRoom.check(into, size)
        let made = Made(into, most: max(bombFrom, size > .max / bombRatio ? .max : size * bombRatio), step: step)
        do {
            let from = try FileHandle(forReadingFrom: archive)
            defer { try? from.close() }
            var at: Int64 = 0, isZip = false
            // Of a TAR it isn't known how much there will be, but how much of it was read. A ZIP says it itself.
            let file = UnpackStream {
                let d = try pooled { try from.read(upToCount: UnpackStream.piece) } ?? Data()
                at += Int64(d.count)
                if at == Int64(d.count) { isZip = d.starts(with: Array("PK".utf8)) }
                if !isZip { try step(min(1, Double(at) / Double(max(1, size)))) }
                return d
            }
            let start = try file.peek(6)
            if isZip {
                try zip(archive, password, made)
            } else if start.starts(with: [0x1F, 0x8B]) {
                let inside = UnpackStream(UnpackGzip(file).next)
                if try isTar(inside) {
                    try tar(inside, made)
                } else {
                    try made.add([name.lowercased().hasSuffix(".gz") ? String(name.dropLast(3)) : name], { try inside.some(UnpackStream.piece) })
                }
            } else if start.starts(with: Array("Rar!".utf8)) || start.starts(with: [0x37, 0x7A, 0xBC, 0xAF]) {
                throw LibraryError(refusal)
            } else if try isTar(file) {
                try tar(file, made)
            } else {
                throw LibraryError("This isn't an archive that can be unpacked here. " + refusal)
            }
        } catch let e where e is UnpackLocked || e is LibraryError || e is CancellationError {
            throw e
        } catch UnpackFault.foreign {
            throw LibraryError(foreign)
        } catch UnpackFault.part, ZipArchive.Failure.part {
            throw LibraryError(part)
        } catch ZipArchive.Failure.tooMany {
            throw LibraryError(tooMany)
        } catch {
            throw LibraryError(ZipRoom.isShort(into) ? ZipRoom.message : damaged)
        }
        guard !made.list.isEmpty else { throw LibraryError("This archive is empty.") }
        return made.list
    }

    private static var tooMany: String { "This archive has more than \(mostFiles) files. That is too many to unpack here." }

    // MARK: - What comes out

    /// The files as they come out, each in its own folder under a harmless name.
    private final class Made {
        private(set) var list: [Unpacked] = []
        /// How much will come out, if the archive says so.
        var total: Int64?
        private let into: URL, most: Int64, step: (Double) throws -> Void
        private var written: Int64 = 0

        init(_ into: URL, most: Int64, step: @escaping (Double) throws -> Void) {
            self.into = into
            self.most = most
            self.step = step
        }

        /// What a Mac puts beside the files.
        static func isExtra(_ path: [String]) -> Bool { path.contains { $0 == "__MACOSX" || $0 == ".DS_Store" } }

        /// [path] as the archive has it; its last part is a folder if there is no [from]. False if it isn't wanted: then nothing was read.
        @discardableResult
        func add(_ path: [String], _ from: UnpackPull?, size: Int64 = 0) throws -> Bool {
            // Up and down the folders isn't for archives to say.
            let parts = path.filter { !$0.allSatisfy(\.isWhitespace) && $0 != "." && $0 != ".." }
            guard let last = parts.last, !Self.isExtra(path) else { return false }
            guard list.count < Unpacker.mostFiles else { throw LibraryError(Unpacker.tooMany) }
            let folders = parts.dropLast().map { LibraryStore.clean($0) }
            guard let from else {
                list.append(Unpacked(folders: folders, name: LibraryStore.clean(last)))
                return true
            }
            try ZipRoom.check(into, size)
            var name = String(last.drop { $0 == "." || $0 == " " })
            // Something short and plain after a dot is an ending; "Letter to Mr. Smith" has none.
            var ending = ""
            if let dot = name.lastIndex(of: "."), dot > name.startIndex {
                let after = name[name.index(after: dot)...]
                if (1...10).contains(after.count), after.unicodeScalars.allSatisfy({ CharacterSet.alphanumerics.contains($0) }) {
                    ending = String(after)
                    name = String(name[..<dot])
                }
            }
            let place = into.appendingPathComponent(String(list.count), isDirectory: true)
            try FileManager.default.createDirectory(at: place, withIntermediateDirectories: true)
            let file = place.appendingPathComponent(ending.isEmpty ? "file" : "file." + ending)
            try Data().write(to: file)
            let out = try FileHandle(forWritingTo: file)
            defer { try? out.close() }
            var since = 0
            while true {
                let d = try pooled(from)
                if d.isEmpty { break }
                written += Int64(d.count)
                guard written <= most else { throw LibraryError("This archive would fill the iPhone: it holds far more than its size. It wasn't unpacked.") }
                try out.write(contentsOf: d)
                if let total { try step(min(1, Double(written) / Double(total))) }
                since += d.count
                if since > 8_000_000 {
                    try ZipRoom.check(into)
                    since = 0
                }
            }
            list.append(Unpacked(folders: folders, name: LibraryStore.clean(name), ending: ending, file: file))
            return true
        }
    }

    private static func pooled<T>(_ work: () throws -> T) rethrows -> T {
        #if canImport(ObjectiveC)
        try autoreleasepool(invoking: work)
        #else
        try work()
        #endif
    }

    // MARK: - ZIP

    private static func zip(_ archive: URL, _ password: String?, _ made: Made) throws {
        let d = try Data(contentsOf: archive, options: .alwaysMapped)
        let all = try ZipArchive.listed(d, most: 1_000_000)
        // Known before anything comes out.
        guard all.count <= mostFiles || all.lazy.filter({ !Made.isExtra(name($0)) }).prefix(mostFiles + 1).count <= mostFiles else { throw LibraryError(tooMany) }
        if password == nil, all.contains(where: { $0.flags & 1 != 0 }) { throw UnpackLocked(wrong: false) }
        made.total = max(1, all.reduce(0) { sum, e in sum.addingReportingOverflow(Int64(clamping: e.size)).overflow ? .max : sum + Int64(clamping: e.size) })
        var opened = false
        for e in all where !isLink(e) {
            let path = name(e), isLocked = e.flags & 1 != 0
            if path.last?.isEmpty != false {
                try made.add(path, nil)
                continue
            }
            do {
                let contents = try Contents(e, of: d, password: password)
                if try made.add(path, contents.next, size: Int64(clamping: e.size)), isLocked, e.size > 0 { opened = true }
            } catch let fault as UnpackFault {
                // The old way of locking notices most wrong passwords only by what comes out.
                if isLocked, !opened, case .damaged = fault, !Contents.isSure(e) { throw UnpackLocked(wrong: true) }
                throw fault
            }
        }
    }

    private static func name(_ e: ZipArchive.Listed) -> [String] {
        name(of: e.name).split(omittingEmptySubsequences: false) { $0 == "/" || $0 == "\\" }.map(String.init)
    }

    /// A link of a Unix system: it only points to another file.
    private static func isLink(_ e: ZipArchive.Listed) -> Bool { e.made >> 8 == 3 && e.attributes >> 28 == 0xA }

    /// An entry's contents, opened and unpacked piece by piece, and checked at the end.
    private final class Contents {
        private let e: ZipArchive.Listed
        private let unpacked: UnpackPull
        private let atEnd: () throws -> Void
        private let checksum: UInt32?
        private var crc: UInt32 = 0
        private var size: UInt64 = 0

        /// Its way of locking tells a wrong password from damage at once.
        static func isSure(_ e: ZipArchive.Listed) -> Bool { e.method == 99 }

        /// What WinZip's AES says of it: its kind, the strength, and how the contents are packed.
        private static func aes(_ e: ZipArchive.Listed) -> (kind: UInt16, salt: Int, method: UInt16)? {
            var at = 0
            while let id = ZipArchive.u16(e.extra, at), let count = ZipArchive.u16(e.extra, at + 2) {
                if id == 0x9901, count >= 7, let kind = ZipArchive.u16(e.extra, at + 4), let method = ZipArchive.u16(e.extra, at + 9), (1...3).contains(e.extra[at + 8]) {
                    return (kind, 4 + 4 * Int(e.extra[at + 8]), method)
                }
                at += 4 + Int(count)
            }
            return nil
        }

        init(_ e: ZipArchive.Listed, of d: Data, password: String?) throws {
            self.e = e
            guard e.offset < UInt64(d.count), e.packed <= UInt64(d.count) else { throw UnpackFault.damaged }
            let head = Int(e.offset)
            guard ZipArchive.u32(d, head) == 0x0403_4B50, let name = ZipArchive.u16(d, head + 26), let extra = ZipArchive.u16(d, head + 28) else { throw UnpackFault.damaged }
            var at = head + 30 + Int(name) + Int(extra), end = at + Int(e.packed)
            guard end <= d.count else { throw UnpackFault.damaged }

            func take(_ count: Int) throws -> Data {
                guard end - at >= count else { throw UnpackFault.damaged }
                at += count
                return d.subdata(in: (at - count)..<at)
            }
            var method = e.method, open: (Data) throws -> Data = { $0 }, prove: () throws -> Void = {}, checksum: UInt32? = e.crc
            if e.flags & 1 != 0 {
                // Bit 6 is PKWARE's own strong way of locking.
                guard let password, e.flags & 0x40 == 0 else { throw UnpackFault.foreign }
                if method == 99 {
                    guard let aes = Self.aes(e) else { throw UnpackFault.foreign }
                    guard let lock = try ZipLock.opening(password, start: try take(aes.salt + 2)) else { throw UnpackLocked(wrong: true) }
                    guard end - at >= 10 else { throw UnpackFault.damaged }
                    end -= 10
                    let code = d.subdata(in: end..<(end + 10))
                    method = aes.method
                    open = lock.open
                    prove = { if lock.end != code { throw UnpackFault.damaged } }
                    if aes.kind == 2 { checksum = nil }
                } else {
                    var lock = ZipOldLock(password)
                    let start = lock.open(try take(ZipOldLock.start))
                    // If the checksum wasn't known yet when it was written, the time stands in for it.
                    guard start.last == UInt8(truncatingIfNeeded: e.flags & 8 != 0 ? e.time >> 8 : e.crc >> 24) else { throw UnpackLocked(wrong: true) }
                    open = { lock.open($0) }
                }
            }
            let stream = UnpackStream {
                let part = d.subdata(in: at..<min(end, at + UnpackStream.piece))
                at += part.count
                return part.isEmpty ? part : try open(part)
            }
            switch method {
            case 0: unpacked = { try stream.some(UnpackStream.piece) }
            case 8: unpacked = try UnpackInflate(stream).next
            default: throw UnpackFault.foreign
            }
            atEnd = {
                // The code is over everything, also over what a packer has put behind the end.
                while try !stream.some(UnpackStream.piece).isEmpty {}
                try prove()
            }
            self.checksum = checksum
        }

        func next() throws -> Data {
            let d = try unpacked()
            guard d.isEmpty else {
                size += UInt64(d.count)
                guard size <= e.size else { throw UnpackFault.damaged }
                if checksum != nil { crc = ZipWriter.crc32(d, crc) }
                return d
            }
            try atEnd()
            guard size == e.size, checksum == nil || checksum == crc else { throw UnpackFault.damaged }
            return d
        }
    }

    // MARK: - TAR

    private static let block = 512

    /// The files of a TAR: blocks of 512 bytes, one with the name and size before each file. Long names come before it as files of their own.
    private static func tar(_ from: UnpackStream, _ made: Made) throws {
        var longName: String?, longSize: Int64?
        while true {
            let head = try from.full(block)
            guard head.count == block, head.contains(where: { $0 != 0 }) else { return }
            guard isTarHead(head) else { throw UnpackFault.damaged }
            let type = head[156], isAbout = "xgLK".utf8.contains(type)
            let size = try !isAbout && longSize != nil ? longSize! : number(head, 124, 12)
            let rest = from.part(size)
            func small() throws -> Data {
                guard size <= 1_000_000 else { throw UnpackFault.damaged }
                var all = Data()
                while case let d = try rest(), !d.isEmpty { all += d }
                return all
            }
            switch type {
            case UInt8(ascii: "L"): longName = name(of: try small().prefix { $0 != 0 })
            case UInt8(ascii: "x"):
                let more = records(try small())
                if let path = more["path"] { longName = path }
                if let size = more["size"].flatMap({ Int64($0) }), size >= 0 { longSize = size }
            case UInt8(ascii: "g"), UInt8(ascii: "K"): break
            default:
                let isUstar = head[257..<262].elementsEqual("ustar".utf8) && head[262] == 0
                let before = isUstar ? text(head, 345, 155) : ""
                let name = longName ?? (before.isEmpty ? "" : before + "/") + text(head, 0, 100)
                (longName, longSize) = (nil, nil)
                let path = name.split(separator: "/", omittingEmptySubsequences: false).map(String.init)
                if type == UInt8(ascii: "5") || name.hasSuffix("/") {
                    try made.add(path, nil)
                } else if type == UInt8(ascii: "0") || type == UInt8(ascii: "7") || type == 0 {
                    // Links and devices are left out.
                    try made.add(path, rest, size: size)
                }
            }
            // Past what wasn't read, and to the end of its last block.
            while try !rest().isEmpty {}
            _ = try from.exactly(Int((Int64(block) - size % Int64(block)) % Int64(block)))
        }
    }

    private static func isTar(_ s: UnpackStream) throws -> Bool {
        let d = try s.peek(block)
        return d.count == block && isTarHead(d)
    }

    /// Its bytes add up to the number it carries.
    private static func isTarHead(_ d: Data) -> Bool {
        guard d[0] != 0, let said = try? number(d, 148, 8) else { return false }
        return said == d.enumerated().reduce(0) { $0 + Int64((148..<156).contains($1.offset) ? 32 : $1.element) }
    }

    /// In octal digits, or for large ones in plain bytes after a mark.
    private static func number(_ d: Data, _ at: Int, _ count: Int) throws -> Int64 {
        if d[at] & 0x80 != 0 {
            let n = d[(at + count - 8)..<(at + count)].reduce(UInt64(0)) { $0 << 8 | UInt64($1) }
            // In a field of 8 bytes the mark is one of them.
            guard let size = Int64(exactly: count == 8 ? n & (1 << 63 - 1) : n) else { throw UnpackFault.damaged }
            return size
        }
        let digits = d[at..<(at + count)].filter { $0 != 32 && $0 != 0 }
        guard !digits.isEmpty else { return 0 }
        guard digits.allSatisfy({ (48...55).contains($0) }), let n = Int64(String(decoding: digits, as: UTF8.self), radix: 8) else { throw UnpackFault.damaged }
        return n
    }

    private static func text(_ d: Data, _ at: Int, _ count: Int) -> String { name(of: d[at..<(at + count)].prefix { $0 != 0 }) }

    /// Lines such as "30 path=Bills/March.pdf", each starting with its own length.
    private static func records(_ d: Data) -> [String: String] {
        var all: [String: String] = [:], at = 0
        while at < d.count, let space = d[at...].firstIndex(of: 32), let count = Int(String(decoding: d[at..<space], as: UTF8.self)),
              count > space - at + 1, count <= d.count - at {
            let line = d[(space + 1)..<(at + count - 1)]
            if let sign = line.firstIndex(of: UInt8(ascii: "=")) {
                all[String(decoding: line[..<sign], as: UTF8.self)] = String(decoding: line[line.index(after: sign)...], as: UTF8.self)
            }
            at += count
        }
        return all
    }

    // MARK: - Names

    /// A name in UTF-8, as nearly all are today, or else in the letters of the first PCs, as ZIP once had it.
    static func name(of d: Data) -> String {
        if let s = String(data: d, encoding: .utf8) { return s.precomposedStringWithCanonicalMapping }
        return String(d.map { $0 < 128 ? Character(UnicodeScalar($0)) : pcLetters[Int($0) - 128] })
    }

    /// Code page 437 from 128 on.
    private static let pcLetters = Array("ÇüéâäàåçêëèïîìÄÅÉæÆôöòûùÿÖÜ¢£¥₧ƒáíóúñÑªº¿⌐¬½¼¡«»░▒▓│┤╡╢╖╕╣║╗╝╜╛┐└┴┬├─┼╞╟╚╔╩╦╠═╬╧╨╤╥╙╘╒╓╫╪┘┌█▄▌▐▀αßΓπΣσµτΦΘΩδ∞φε∩≡±≥≤⌠⌡÷≈°∙·√ⁿ²■\u{00A0}")
}
