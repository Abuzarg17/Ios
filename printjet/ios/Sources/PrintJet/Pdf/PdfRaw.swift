import Foundation
#if canImport(Compression)
import Compression
#endif

/// One object of a PDF. Strings are kept as they are written, with their brackets.
enum PdfObject: Equatable {
    case null
    case bool(Bool)
    case int(Int)
    /// As it is written.
    case real(String)
    case string(Data)
    case name(String)
    case array([PdfObject])
    case dict([String: PdfObject])
    case ref(Int)
    /// Anything else between spaces: "obj", "stream", what a page's content does.
    case word(String)

    var int: Int? { if case .int(let n) = self { n } else { number.map(Int.init) } }
    var number: Double? {
        switch self {
        case .int(let n): Double(n)
        case .real(let s): Double(s)
        default: nil
        }
    }
    var name: String? { if case .name(let n) = self { n } else { nil } }
    var array: [PdfObject]? { if case .array(let a) = self { a } else { nil } }
    var dict: [String: PdfObject]? { if case .dict(let d) = self { d } else { nil } }
}

/// An object under its own number; [stream] is what follows it, as it stands in the file.
struct PdfEntry {
    var object: PdfObject
    var stream: Data?

    var dict: [String: PdfObject] {
        get { object.dict ?? [:] }
        set { object = .dict(newValue) }
    }
}

/// This PDF isn't written the way PrintJet can read it by itself. PDFKit may still be able to.
struct OddPdf: Error {}

/// Reads PDF objects one after the other, from a file or from what a page draws.
struct PdfReader {
    let data: Data
    var at: Int
    let end: Int

    init(_ data: Data, at: Int = 0) {
        // Counted from 0, whatever part of a bigger one it is.
        self.data = data.startIndex == 0 ? data : Data(data)
        self.at = at
        end = data.count
    }

    static func isSpace(_ c: UInt8) -> Bool { c == 32 || c == 10 || c == 13 || c == 9 || c == 12 || c == 0 }
    static func isMark(_ c: UInt8) -> Bool { [40, 41, 60, 62, 91, 93, 123, 125, 47, 37].contains(c) }

    mutating func space() {
        while at < end {
            let c = data[at]
            if c == 37 { while at < end, data[at] != 10, data[at] != 13 { at += 1 } } else if Self.isSpace(c) { at += 1 } else { return }
        }
    }

    /// The next object; nil at the end, and at a closing bracket, which stays for whoever opened it.
    mutating func next(_ depth: Int = 0) -> PdfObject? {
        space()
        guard at < end, depth < 100 else { return nil }
        switch data[at] {
        case 47: return .name(name())
        case 40: return .string(text())
        case 91:
            at += 1
            let list = items(depth + 1)
            if at < end, data[at] == 93 { at += 1 }
            return .array(list)
        case 60:
            if at + 1 < end, data[at + 1] == 60 {
                at += 2
                let list = items(depth + 1)
                if at + 1 < end, data[at] == 62, data[at + 1] == 62 { at += 2 }
                var dict: [String: PdfObject] = [:]
                var i = 0
                while i + 1 < list.count {
                    // A key without a value: go on with the next one.
                    guard case .name(let key) = list[i] else { i += 1; continue }
                    if list[i + 1] != .null { dict[key] = list[i + 1] }
                    i += 2
                }
                return .dict(dict)
            }
            let start = at
            while at < end, data[at] != 62 { at += 1 }
            at = min(at + 1, end)
            return .string(data[start..<at])
        case 41, 62, 93, 123, 125: return nil
        default: return word()
        }
    }

    /// Everything up to the closing bracket. "7 0 R" is one thing: the object with the number 7.
    private mutating func items(_ depth: Int) -> [PdfObject] {
        var list: [PdfObject] = []
        while let item = next(depth) {
            if item == .word("R"), list.count >= 2, case .int = list[list.count - 1], case .int(let n) = list[list.count - 2] {
                list.removeLast(2)
                list.append(.ref(n))
            } else { list.append(item) }
        }
        return list
    }

    private mutating func name() -> String {
        at += 1
        var out = String.UnicodeScalarView()
        while at < end, !Self.isSpace(data[at]), !Self.isMark(data[at]) {
            if data[at] == 35, at + 2 < end, let code = UInt8(String(decoding: data[at + 1...at + 2], as: UTF8.self), radix: 16) {
                out.append(Unicode.Scalar(code))
                at += 3
            } else {
                out.append(Unicode.Scalar(data[at]))
                at += 1
            }
        }
        return String(out)
    }

    private mutating func text() -> Data {
        let start = at
        var open = 0
        repeat {
            switch data[at] {
            case 92: at += 1
            case 40: open += 1
            case 41: open -= 1
            default: break
            }
            at += 1
        } while at < end && open > 0
        at = min(at, end)
        return data[start..<at]
    }

    private mutating func word() -> PdfObject {
        let start = at
        while at < end, !Self.isSpace(data[at]), !Self.isMark(data[at]) { at += 1 }
        let s = String(decoding: data[start..<at], as: UTF8.self)
        if let first = s.utf8.first, first == 43 || first == 45 || first == 46 || (48...57).contains(first) {
            if let n = Int(s) { return .int(n) }
            if s.utf8.allSatisfy({ $0 == 43 || $0 == 45 || $0 == 46 || (48...57).contains($0) }) { return .real(s) }
        }
        switch s {
        case "null": return .null
        case "true": return .bool(true)
        case "false": return .bool(false)
        default: return .word(s)
        }
    }
}

/**
 A PDF object by object, for what PDFKit has no way to do, such as packing its pictures anew. It
 reads what is in the file's own table of objects, and writes all that is still used. A PDF with a
 password, or a damaged one, throws OddPdf: PDFKit writes such a file anew first (PdfFile.write).
 */
final class PdfRaw {
    private enum Place { case at(Int), inside(Int, Int) }

    private let data: Data
    private var places: [Int: Place] = [:]
    private var bundles: [Int: [PdfObject]] = [:]
    private var changed: [Int: PdfEntry] = [:] { didSet { tree = nil } }
    /// The pages, and what holds them together, as long as nothing changes.
    private var tree: (pages: [(number: Int, dict: [String: PdfObject])], parts: Set<Int>)?
    private var last = 0
    var trailer: [String: PdfObject] = [:]
    /// Such as "%PDF-1.7", as the file begins.
    var version: String

    /// A new one, still without anything in it.
    init() {
        data = Data()
        version = "%PDF-1.5"
    }

    convenience init(_ file: URL) throws { try self.init(Data(contentsOf: file, options: .mappedIfSafe)) }

    init(_ all: Data) throws {
        // A part of other data counts its bytes from where it was; here they count from 0.
        data = all.startIndex == 0 ? all : Data(all)
        let first = String(decoding: data.prefix(8), as: UTF8.self)
        version = first.hasPrefix("%PDF-") ? first : "%PDF-1.5"
        guard data.count > 100, let mark = data.range(of: Data("startxref".utf8), options: .backwards, in: max(0, data.count - 2048)..<data.count) else { throw OddPdf() }
        var r = PdfReader(data, at: mark.upperBound)
        guard var at = r.next()?.int else { throw OddPdf() }
        var seen: Set<Int> = []
        while seen.insert(at).inserted {
            let more = try table(at)
            if trailer.isEmpty { trailer = more }
            // A table for older readers, and a second one with the rest.
            if let hidden = more["XRefStm"]?.int { _ = try table(hidden) }
            guard let older = more["Prev"]?.int else { break }
            at = older
        }
        guard trailer["Encrypt"] == nil, root["Pages"] != nil else { throw OddPdf() }
        last = places.keys.max() ?? 0
    }

    var root: [String: PdfObject] { trailer["Root"].map { self[$0].dict } ?? [:] }

    // MARK: - The table of objects

    private func table(_ at: Int) throws -> [String: PdfObject] {
        guard (0..<data.count).contains(at) else { throw OddPdf() }
        var r = PdfReader(data, at: at)
        guard let first = r.next() else { throw OddPdf() }
        if first == .word("xref") {
            while let start = r.next() {
                if start == .word("trailer") {
                    guard let dict = r.next()?.dict else { throw OddPdf() }
                    return dict
                }
                guard case .int(let from) = start, case .int(let count) = r.next(), count >= 0 else { throw OddPdf() }
                for n in from..<(from + count) {
                    guard case .int(let place) = r.next(), r.next() != nil, case .word(let kind) = r.next() else { throw OddPdf() }
                    // The newest table comes first: what it says counts.
                    if kind == "n", places[n] == nil { places[n] = .at(place) } else if places[n] == nil { places[n] = .inside(-1, 0) }
                }
            }
            throw OddPdf()
        }
        guard case .int = first else { throw OddPdf() }
        let entry = try read(at)
        guard let rows = decoded(entry), let widths = entry.dict["W"]?.array?.compactMap(\.int), widths.count >= 3, widths.allSatisfy({ (0...8).contains($0) }) else { throw OddPdf() }
        let index = entry.dict["Index"]?.array?.compactMap(\.int) ?? [0, entry.dict["Size"]?.int ?? 0]
        var i = 0
        func field(_ width: Int) -> Int {
            var v = 0
            for _ in 0..<width {
                v = v << 8 | Int(rows[i])
                i += 1
            }
            return v
        }
        let bytes = widths.reduce(0, +)
        for part in stride(from: 0, to: index.count - 1, by: 2) {
            for n in index[part]..<(index[part] + max(0, index[part + 1])) {
                guard i + bytes <= rows.count else { break }
                let next = i + bytes
                let kind = widths[0] == 0 ? 1 : field(widths[0]), a = field(widths[1]), b = field(widths[2])
                i = next
                if places[n] == nil { places[n] = kind == 1 ? .at(a) : kind == 2 ? .inside(a, b) : .inside(-1, 0) }
            }
        }
        return entry.dict
    }

    /// The object that begins at this place, with its stream.
    private func read(_ at: Int, _ number: Int? = nil) throws -> PdfEntry {
        guard (0..<data.count).contains(at) else { throw OddPdf() }
        var r = PdfReader(data, at: at)
        guard case .int(let n) = r.next(), number == nil || n == number, case .int = r.next(), r.next() == .word("obj"), let object = r.next() else { throw OddPdf() }
        guard case .dict(let dict) = object else { return PdfEntry(object: object) }
        r.space()
        guard r.next() == .word("stream") else { return PdfEntry(object: object) }
        if r.at < r.end, data[r.at] == 13 { r.at += 1 }
        if r.at < r.end, data[r.at] == 10 { r.at += 1 }
        let start = r.at
        // Some programs count wrongly: what is right is where it says that the stream ends.
        if let length = dict["Length"].flatMap({ self[$0].object.int }), length >= 0, start + length <= data.count {
            var after = PdfReader(data, at: start + length)
            if after.next() == .word("endstream") { return PdfEntry(object: object, stream: data[start..<(start + length)]) }
        }
        guard let mark = data.range(of: Data("endstream".utf8), in: start..<data.count) else { throw OddPdf() }
        var stop = mark.lowerBound
        if stop > start, data[stop - 1] == 10 { stop -= 1 }
        if stop > start, data[stop - 1] == 13 { stop -= 1 }
        return PdfEntry(object: object, stream: data[start..<stop])
    }

    // MARK: - Objects

    /// What stands there, or what it stands for; null if there is nothing.
    subscript(_ object: PdfObject) -> PdfEntry {
        guard case .ref(let n) = object else { return PdfEntry(object: object) }
        return self[n]
    }

    subscript(_ number: Int) -> PdfEntry {
        get {
            if let new = changed[number] { return new }
            switch places[number] {
            case .at(let at): return (try? read(at, number)) ?? PdfEntry(object: .null)
            case .inside(let bundle, let i):
                guard bundle >= 0 else { break }
                let list = bundles[bundle] ?? unpacked(bundle)
                bundles[bundle] = list
                if list.indices.contains(i) { return PdfEntry(object: list[i]) }
            case nil: break
            }
            return PdfEntry(object: .null)
        }
        set { changed[number] = newValue }
    }

    /// Another object, and the number it gets.
    func add(_ entry: PdfEntry) -> Int {
        last += 1
        changed[last] = entry
        return last
    }

    /// The objects in a stream full of them.
    private func unpacked(_ bundle: Int) -> [PdfObject] {
        guard case .at(let at) = places[bundle], let entry = try? read(at, bundle), let text = decoded(entry), let count = entry.dict["N"]?.int, let first = entry.dict["First"]?.int else { return [] }
        var head = PdfReader(text)
        var list: [PdfObject] = []
        for _ in 0..<count {
            guard head.next() != nil, let at = head.next()?.int, first + at <= text.count else { break }
            var body = PdfReader(text, at: first + at)
            list.append(body.next() ?? .null)
        }
        return list
    }

    /// Without what it is packed in; [until]: but not the packing of this name, such as a JPEG's.
    /// Nil if it is packed in another way than these. Counted from 0, although a stream is a part of the file.
    func decoded(_ entry: PdfEntry, until: String? = nil) -> Data? {
        guard var data = entry.stream else { return nil }
        let filters = list(entry.dict["Filter"] ?? entry.dict["F"]), settings = list(entry.dict["DecodeParms"] ?? entry.dict["DP"])
        for (i, filter) in filters.enumerated() {
            guard let name = filter.name else { return nil }
            if name == until { break }
            let how = settings.indices.contains(i) ? self[settings[i]].dict : [:]
            guard how["Name"] == nil, let plain = PdfPacking.unpack(data, name, how) else { return nil }
            data = plain
        }
        return data.startIndex == 0 ? data : Data(data)
    }

    func filters(_ entry: PdfEntry) -> [String] { list(entry.dict["Filter"]).compactMap(\.name) }

    /// An array's things, or the one thing that stands there instead of an array.
    func list(_ object: PdfObject?) -> [PdfObject] {
        guard let object else { return [] }
        let there = object.ref == nil ? object : self[object].object
        return there == .null ? [] : (there.array ?? [there]).map { $0.ref == nil ? $0 : self[$0].object }
    }

    /// The numbers of the pages, in their order, with what each has from those above it.
    func pages() -> [(number: Int, dict: [String: PdfObject])] { pageTree().pages }

    /// The pages, and the numbers of these and of what holds them together.
    func pageTree() -> (pages: [(number: Int, dict: [String: PdfObject])], parts: Set<Int>) {
        if let tree { return tree }
        var out: [(Int, [String: PdfObject])] = [], seen: Set<Int> = []
        func add(_ ref: PdfObject, _ above: [String: PdfObject]) {
            guard let n = ref.ref, seen.insert(n).inserted else { return }
            let dict = self[n].dict
            var own = above
            for key in ["Resources", "MediaBox", "CropBox", "Rotate"] { if let v = dict[key] { own[key] = v } }
            if let kids = dict["Kids"].flatMap({ self[$0].object.array }) { kids.forEach { add($0, own) } } else { out.append((n, dict.merging(own) { a, _ in a })) }
        }
        root["Pages"].map { add($0, [:]) }
        tree = (out, seen)
        return (out, seen)
    }

    /// The numbers of all objects that something still leads to.
    func used() -> [Int] {
        var seen: Set<Int> = []
        var todo: [PdfObject] = [trailer["Root"], trailer["Info"]].compactMap { $0 }
        while let object = todo.popLast() {
            switch object {
            case .ref(let n):
                if seen.insert(n).inserted { todo.append(self[n].object) }
            case .array(let a): todo += a
            case .dict(let d): todo += d.values
            default: break
            }
        }
        return seen.sorted()
    }

    // MARK: - Signatures

    /// The fields for digital signatures, with one in them or not.
    func signatures() -> [Int] {
        var out: [Int] = [], seen: Set<Int> = []
        func add(_ field: PdfObject, _ kind: String?) {
            guard let n = field.ref, seen.insert(n).inserted else { return }
            let dict = self[n].dict
            let kind = dict["FT"]?.name ?? kind
            if kind == "Sig" { out.append(n) }
            dict["Kids"].flatMap { self[$0].object.array }?.forEach { add($0, kind) }
        }
        if let form = root["AcroForm"], let fields = self[form].dict["Fields"] { self[fields].object.array?.forEach { add($0, nil) } }
        return out
    }

    /// It is digitally signed, which can't hold for a changed copy.
    var isSigned: Bool { signatures().contains { self[$0].dict["V"] != nil } }

    /// What a signature looks like stays on the page; that it is one goes, or readers would warn that the file was tampered with.
    func dropSignatures() {
        guard isSigned, let root = trailer["Root"]?.ref else { return }
        for n in signatures() { self[n].dict["V"] = nil }
        self[root].dict["Perms"] = nil
        guard let form = self[root].dict["AcroForm"] else { return }
        if let n = form.ref { self[n].dict["SigFlags"] = nil } else {
            var dict = form.dict ?? [:]
            dict["SigFlags"] = nil
            self[root].dict["AcroForm"] = .dict(dict)
        }
    }

    // MARK: - Writing

    /// Writes all that is used, small objects packed together, as Word and LaTeX do it (PDF 1.5).
    func write(to file: URL, step: () throws -> Void = {}) throws {
        try Data().write(to: file)
        let out = try FileHandle(forWritingTo: file)
        defer { try? out.close() }
        var at = 0
        func write(_ d: Data) throws {
            try out.write(contentsOf: d)
            at += d.count
        }
        let used = used()
        // Kind and place of each object, for the table at the end.
        var rows: [Int: (kind: UInt8, a: Int, b: Int)] = [:]
        var next = (used.last ?? 0) + 1
        var bundle: [(number: Int, body: Data)] = []

        func stream(_ n: Int, _ dict: [String: PdfObject], _ body: Data) throws {
            rows[n] = (1, at, 0)
            var dict = dict
            dict["Length"] = .int(body.count)
            var head = Data("\(n) 0 obj\n".utf8)
            Self.append(.dict(dict), to: &head)
            head.append(Data("\nstream\n".utf8))
            try write(head)
            try write(body)
            try write(Data("\nendstream\nendobj\n".utf8))
        }
        func packed(_ dict: [String: PdfObject], _ body: Data) throws {
            var dict = dict
            let small = PdfPacking.pack(body)
            if small != nil { dict["Filter"] = .name("FlateDecode") }
            next += 1
            try stream(next - 1, dict, small ?? body)
        }
        func together() throws {
            guard !bundle.isEmpty else { return }
            var head = "", body = Data()
            for (i, one) in bundle.enumerated() {
                rows[one.number] = (2, next, i)
                head += "\(one.number) \(body.count) "
                body.append(one.body)
                body.append(10)
            }
            let first = Data(head.utf8)
            try packed(["Type": .name("ObjStm"), "N": .int(bundle.count), "First": .int(first.count)], first + body)
            bundle = []
        }

        // At least 1.5, for the packed objects; the second line says that there is more than text in it.
        try write(Data(max(version, "%PDF-1.5").utf8) + Data([10, 37, 226, 227, 207, 211, 10]))
        for n in used {
            try step()
            let entry = self[n]
            if let body = entry.stream { try stream(n, entry.dict, body) } else {
                var text = Data()
                Self.append(entry.object, to: &text)
                bundle.append((n, text))
                if bundle.count == 100 { try together() }
            }
        }
        try together()

        let start = at
        rows[next] = (1, at, 0)
        var table = Data()
        for n in 0...next {
            let row = rows[n] ?? (0, 0, n == 0 ? 65535 : 0)
            table.append(row.kind)
            for shift in [24, 16, 8, 0] { table.append(UInt8(row.a >> shift & 255)) }
            for shift in [8, 0] { table.append(UInt8(row.b >> shift & 255)) }
        }
        var dict: [String: PdfObject] = ["Type": .name("XRef"), "Size": .int(next + 1), "W": .array([.int(1), .int(4), .int(2)])]
        for key in ["Root", "Info", "ID"] { dict[key] = trailer[key] }
        try packed(dict, table)
        try write(Data("startxref\n\(start)\n%%EOF\n".utf8))
    }

    private static func append(_ object: PdfObject, to out: inout Data) {
        switch object {
        case .null: out.append(Data("null".utf8))
        case .bool(let b): out.append(Data((b ? "true" : "false").utf8))
        case .int(let n): out.append(Data(String(n).utf8))
        case .real(let s), .word(let s): out.append(Data(s.utf8))
        case .string(let d): out.append(d)
        case .ref(let n): out.append(Data("\(n) 0 R".utf8))
        case .name(let s):
            out.append(47)
            for c in s.unicodeScalars {
                let b = UInt8(truncatingIfNeeded: c.value)
                if b > 32, b < 127, b != 35, !PdfReader.isMark(b) { out.append(b) } else { out.append(Data(("#" + (b < 16 ? "0" : "") + String(b, radix: 16)).utf8)) }
            }
        case .array(let a):
            out.append(91)
            for (i, item) in a.enumerated() {
                if i > 0 { out.append(32) }
                append(item, to: &out)
            }
            out.append(93)
        case .dict(let d):
            out.append(Data("<<".utf8))
            for key in d.keys.sorted() {
                append(.name(key), to: &out)
                out.append(32)
                append(d[key]!, to: &out)
            }
            out.append(Data(">>".utf8))
        }
    }
}

extension PdfObject {
    var ref: Int? { if case .ref(let n) = self { n } else { nil } }

    static func number(_ n: Double) -> PdfObject { n == n.rounded() && abs(n) < 1e9 ? .int(Int(n)) : .real(digits(n)) }

    static func digits(_ n: Double) -> String {
        guard n.isFinite else { return "0" }
        let whole = Int((n * 100_000).rounded()), rest = String(abs(whole) % 100_000)
        return whole % 100_000 == 0 ? "\(whole / 100_000)" : (whole < 0 ? "-" : "") + "\(abs(whole) / 100_000)." + String(repeating: "0", count: 5 - rest.count) + rest
    }

    /// A text to be read by people.
    static func text(_ s: String) -> PdfObject {
        if s.utf8.allSatisfy({ (32...126).contains($0) }) {
            return .string(Data(("(" + s.replacingOccurrences(of: "\\", with: "\\\\").replacingOccurrences(of: "(", with: "\\(").replacingOccurrences(of: ")", with: "\\)") + ")").utf8))
        }
        return .string(Data(("<FEFF" + s.utf16.map { String(format: "%04X", $0) }.joined() + ">").utf8))
    }

    /// A string's bytes, without its brackets and signs.
    var bytes: Data? {
        guard case .string(let raw) = self, raw.count >= 2 else { return nil }
        let d = Data(raw)
        if d[0] == 60 { return PdfPacking.hex(d.dropFirst()) }
        var out = Data(), i = 1
        while i < d.count - 1 {
            var c = d[i]
            i += 1
            guard c == 92, i < d.count - 1 else { out.append(c); continue }
            c = d[i]
            i += 1
            switch c {
            case 110: out.append(10)
            case 114: out.append(13)
            case 116: out.append(9)
            case 98: out.append(8)
            case 102: out.append(12)
            // A line that goes on in the next.
            case 10: break
            case 13: if i < d.count - 1, d[i] == 10 { i += 1 }
            case 48...55:
                var v = Int(c - 48), n = 1
                while n < 3, i < d.count - 1, (48...55).contains(d[i]) {
                    v = v * 8 + Int(d[i] - 48)
                    i += 1
                    n += 1
                }
                out.append(UInt8(v & 255))
            default: out.append(c)
            }
        }
        return out
    }

    var text: String? {
        guard let bytes else { return nil }
        if bytes.starts(with: [0xFE, 0xFF]) { return String(data: bytes.dropFirst(2), encoding: .utf16BigEndian) }
        if bytes.starts(with: [0xEF, 0xBB, 0xBF]) { return String(data: bytes.dropFirst(3), encoding: .utf8) }
        return String(data: bytes, encoding: .windowsCP1252) ?? String(data: bytes, encoding: .isoLatin1)
    }
}

/// The ways in which streams are packed.
enum PdfPacking {
    static func unpack(_ data: Data, _ name: String, _ how: [String: PdfObject]) -> Data? {
        switch name {
        case "FlateDecode", "Fl": return inflate(data).flatMap { predicted($0, how) }
        case "ASCII85Decode", "A85": return ascii85(data)
        case "ASCIIHexDecode", "AHx": return hex(data)
        default: return nil
        }
    }

    /// Nil if it gets no smaller.
    static func pack(_ data: Data) -> Data? {
        guard data.count > 60, let small = deflate(data), small.count + 6 < data.count else { return nil }
        var a: UInt32 = 1, b: UInt32 = 0
        for (i, byte) in data.enumerated() {
            a += UInt32(byte)
            b += a
            // Not more often than the numbers need it.
            if i % 3800 == 3799 {
                a %= 65521
                b %= 65521
            }
        }
        let sum = (b % 65521) << 16 | (a % 65521)
        return Data([0x78, 0x9C]) + small + Data([24, 16, 8, 0].map { UInt8(sum >> UInt32($0) & 255) })
    }

    /// Undoes what makes rows of numbers easier to pack: each row says how it was done.
    private static func predicted(_ data: Data, _ how: [String: PdfObject]) -> Data? {
        let kind = how["Predictor"]?.int ?? 1
        if kind == 1 { return data }
        let colours = how["Colors"]?.int ?? 1, bits = how["BitsPerComponent"]?.int ?? 8, columns = how["Columns"]?.int ?? 1
        guard kind >= 10, (1...32).contains(colours), (1...16).contains(bits), (1...1_000_000).contains(columns) else { return nil }
        let row = (colours * bits * columns + 7) / 8, left = max(1, colours * bits / 8), rows = data.count / (row + 1)
        var out = [UInt8](repeating: 0, count: rows * row)
        data.withUnsafeBytes { (from: UnsafeRawBufferPointer) in
            for y in 0..<rows {
                let how = from[y * (row + 1)], start = y * row
                for x in 0..<row {
                    let raw = from[y * (row + 1) + 1 + x]
                    let a = x >= left ? out[start + x - left] : 0, b = y > 0 ? out[start - row + x] : 0
                    switch how {
                    case 1: out[start + x] = raw &+ a
                    case 2: out[start + x] = raw &+ b
                    case 3: out[start + x] = raw &+ UInt8((Int(a) + Int(b)) / 2)
                    case 4:
                        let c = x >= left && y > 0 ? out[start - row + x - left] : 0
                        let p = Int(a) + Int(b) - Int(c), pa = abs(p - Int(a)), pb = abs(p - Int(b)), pc = abs(p - Int(c))
                        out[start + x] = raw &+ (pa <= pb && pa <= pc ? a : pb <= pc ? b : c)
                    default: out[start + x] = raw
                    }
                }
            }
        }
        return Data(out)
    }

    private static func ascii85(_ data: Data) -> Data? {
        var out = Data(), group: [UInt32] = []
        for c in data {
            if c == 126 { break }
            if PdfReader.isSpace(c) { continue }
            if c == 122, group.isEmpty { out.append(contentsOf: [0, 0, 0, 0]); continue }
            guard (33...117).contains(c) else { return nil }
            group.append(UInt32(c - 33))
            if group.count == 5 {
                let v = group.reduce(0) { $0 &* 85 &+ $1 }
                out.append(contentsOf: [24, 16, 8, 0].map { UInt8(v >> UInt32($0) & 255) })
                group = []
            }
        }
        if group.count > 1 {
            let n = group.count - 1
            let v = (group + [UInt32](repeating: 84, count: 5 - group.count)).reduce(0) { $0 &* 85 &+ $1 }
            out.append(contentsOf: [24, 16, 8, 0].prefix(n).map { UInt8(v >> UInt32($0) & 255) })
        }
        return out
    }

    static func hex(_ data: Data) -> Data? {
        var out = Data(), half: UInt8?
        for c in data {
            if c == 62 { break }
            if PdfReader.isSpace(c) { continue }
            guard let v = Character(Unicode.Scalar(c)).hexDigitValue.map(UInt8.init) else { return nil }
            if let h = half { out.append(h << 4 | v); half = nil } else { half = v }
        }
        if let half { out.append(half << 4) }
        return out
    }

    /// The most that a stream may come to: more is a trap, or too much for a phone.
    static let most = 400_000_000

    private static func inflate(_ data: Data) -> Data? {
        // A header of two bytes, then the packed bytes, then a sum that isn't looked at.
        guard data.count > 2, data[data.startIndex] & 15 == 8 else { return nil }
        #if canImport(Compression)
        return run(data.dropFirst(2), COMPRESSION_STREAM_DECODE)
        #else
        return ZipFallbackInflate.inflate(Data(data.dropFirst(2)))
        #endif
    }

    private static func deflate(_ data: Data) -> Data? {
        #if canImport(Compression)
        return run(data, COMPRESSION_STREAM_ENCODE)
        #else
        return ZipFallbackInflate.deflate(data)
        #endif
    }

    #if canImport(Compression)
    private static func run(_ data: Data, _ way: compression_stream_operation) -> Data? {
        let stream = UnsafeMutablePointer<compression_stream>.allocate(capacity: 1)
        defer { stream.deallocate() }
        guard compression_stream_init(stream, way, COMPRESSION_ZLIB) == COMPRESSION_STATUS_OK else { return nil }
        defer { compression_stream_destroy(stream) }
        let size = 1 << 18
        let part = UnsafeMutablePointer<UInt8>.allocate(capacity: size)
        defer { part.deallocate() }
        var out = Data()
        return data.withUnsafeBytes { (from: UnsafeRawBufferPointer) -> Data? in
            guard let start = from.bindMemory(to: UInt8.self).baseAddress else { return nil }
            stream.pointee.src_ptr = start
            stream.pointee.src_size = from.count
            while true {
                stream.pointee.dst_ptr = part
                stream.pointee.dst_size = size
                let status = compression_stream_process(stream, Int32(COMPRESSION_STREAM_FINALIZE.rawValue))
                let made = size - stream.pointee.dst_size
                out.append(part, count: made)
                if status == COMPRESSION_STATUS_END { return out }
                // It wants more than there is: the stream is cut off.
                guard status == COMPRESSION_STATUS_OK, made > 0, out.count <= most else { return nil }
            }
        }
    }
    #endif
}
