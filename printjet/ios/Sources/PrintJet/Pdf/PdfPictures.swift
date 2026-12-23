import Foundation

/// How small a PDF should get, and with it how much its pictures lose. The steps are those of PrintJet for Android.
enum CompressLevel: String, CaseIterable, Identifiable {
    case light, optimal, high

    var id: String { rawValue }

    var title: String {
        switch self {
        case .light: "Light"
        case .optimal: "Optimal"
        case .high: "High"
        }
    }

    /// Camera pages keep this part of their pixels each way, and are packed with this quality.
    var scale: Double { self == .light ? 0.8 : self == .optimal ? 0.6 : 0.4 }
    var scanQuality: Double { self == .light ? 0.9 : 0.85 }

    /// Pictures in other PDFs keep so many dots for each inch of paper, with this quality.
    var dpi: Double { self == .light ? 150 : self == .optimal ? 100 : 72 }
    var quality: Double { self == .light ? 0.8 : self == .optimal ? 0.6 : 0.4 }

    /// What part this normally saves of a PDF with hardly any pictures, and of one full of them.
    private var saves: (Double, Double) { self == .light ? (0.13, 0.38) : self == .optimal ? (0.14, 0.55) : (0.15, 0.68) }

    /// About how many bytes a PDF will have: a scan by the pixels it keeps, another one by how heavy its pages are.
    func estimate(_ size: Int, pages: Int, scan: Bool) -> Int {
        // 0.6: as Android's Compress counts them.
        if scan { return min(size, Int((Double(size) * scale * scale * scanQuality * 0.6).rounded())) }
        let heavy = min(1, max(0, (Double(size) / Double(max(1, pages)) - 40_000) / 460_000))
        return Int((Double(size) * (1 - saves.0 - (saves.1 - saves.0) * heavy)).rounded())
    }
}

/// A picture as it stands in a PDF, to be made smaller.
struct PdfPicture {
    /// A JPEG file, or [parts] numbers from 0 to 255 for each pixel, row after row.
    var data: Data
    var isJpeg: Bool
    var width: Int
    var height: Int
    /// 1 for grey, 3 for red, green and blue.
    var parts: Int
}

/**
 Makes the pictures of a PDF smaller, and leaves its text and lines as they are. What a picture's
 numbers mean is said beside it in the PDF, so they are taken and put back as they stand. Left
 alone are masks, black and white pictures of one bit a dot, inks for a press, fax and JPEG 2000.
 */
final class PdfShrinker {
    private struct Placed {
        var page: Int
        /// The largest it is drawn anywhere, in inches.
        var width = 0.0
        var height = 0.0
    }

    private let pdf: PdfRaw
    private var placed: [Int: Placed] = [:]
    private var steps = 0
    private(set) var pages = 0
    /// It is digitally signed, which can't hold for a smaller copy.
    let isSigned: Bool

    /// Gives a picture these pixels and packs it, or leaves it.
    typealias Pack = (_ picture: PdfPicture, _ width: Int, _ height: Int, _ quality: Double) -> PdfPicture?

    convenience init(_ file: URL) throws { try self.init(PdfRaw(file)) }

    init(_ pdf: PdfRaw) {
        self.pdf = pdf
        isSigned = pdf.isSigned
    }

    /// Writes the smaller PDF. [onPage]: how many pages are done; it may throw to stop.
    func shrink(to out: URL, level: CompressLevel, scan: Bool, pack: Pack, onPage: (Int, Int) throws -> Void) throws {
        let all = pdf.pages()
        pages = all.count
        for (i, page) in all.enumerated() { follow(page: i, page.dict) }
        for i in all.indices {
            for (number, place) in placed where place.page == i {
                try onPage(i, all.count)
                shrink(number, place, level, scan, pack)
            }
            try onPage(i + 1, all.count)
        }
        for n in pdf.used() {
            var entry = pdf[n]
            // What the program that made it left unpacked, such as the text of its pages. Nothing is lost by that.
            guard let body = entry.stream, (200...32_000_000).contains(body.count), entry.dict["Filter"] == nil, entry.dict["F"] == nil, entry.dict["Type"]?.name != "Metadata", let small = PdfPacking.pack(body) else { continue }
            entry.stream = small
            entry.dict["Filter"] = .name("FlateDecode")
            entry.dict["DecodeParms"] = nil
            pdf[n] = entry
        }
        pdf.dropSignatures()
        try pdf.write(to: out) { try onPage(all.count, all.count) }
    }

    // MARK: - Where the pictures are

    private func numbers(_ object: PdfObject?, _ count: Int) -> [Double]? {
        let list = pdf.list(object).compactMap(\.number)
        return list.count == count ? list : nil
    }

    private func matrix(_ object: PdfObject?) -> PdfMatrix { numbers(object, 6).map { PdfMatrix(a: $0[0], b: $0[1], c: $0[2], d: $0[3], x: $0[4], y: $0[5]) } ?? PdfMatrix() }

    /// Finds the pictures on a page. If it can't be followed to its end, those on it stay as they are: one could be larger there than was seen.
    private func follow(page: Int, _ dict: [String: PdfObject]) {
        let resources = dict["Resources"].map { pdf[$0].dict } ?? [:]
        let unit = (dict["UserUnit"].flatMap { pdf[$0].object.number } ?? 1) / 72
        let base = PdfMatrix(a: unit, d: unit)
        do {
            steps = 0
            var content = Data()
            let parts = dict["Contents"].map { c in pdf[c].object.array ?? [c] } ?? []
            for part in parts {
                let entry = pdf[part]
                guard entry.stream != nil else { continue }
                guard let text = pdf.decoded(entry) else { throw OddPdf() }
                content.append(text)
                content.append(10)
            }
            try follow(content, resources, base, page, 0)
            for note in dict["Annots"].flatMap({ pdf[$0].object.array }) ?? [] { try follow(note: pdf[note].dict, base, page) }
        } catch { for (_, picture) in objects(resources) { placed[picture] = nil } }
    }

    private func objects(_ resources: [String: PdfObject]) -> [String: Int] { (resources["XObject"].map { pdf[$0].dict } ?? [:]).compactMapValues(\.ref) }

    private func follow(note: [String: PdfObject], _ base: PdfMatrix, _ page: Int) throws {
        guard let looks = note["AP"].map({ pdf[$0].dict }), var look = looks["N"] else { return }
        // One for each state, such as ticked and not.
        if pdf[look].stream == nil {
            guard let state = note["AS"]?.name, let own = pdf[look].dict[state] else { return }
            look = own
        }
        guard let rect = numbers(note["Rect"], 4), let box = numbers(pdf[look].dict["BBox"], 4) else { return }
        let from = matrix(pdf[look].dict["Matrix"])(PdfBox(x0: box[0], y0: box[1], x1: box[2], y1: box[3]))
        guard from.width > 0, from.height > 0 else { return }
        try draw(look, PdfMatrix(a: abs(rect[2] - rect[0]) / from.width, d: abs(rect[3] - rect[1]) / from.height).then(base), [:], page, 0)
    }

    /// What is drawn by its name: a picture, or a drawing with pictures of its own.
    private func draw(_ ref: PdfObject, _ now: PdfMatrix, _ outer: [String: PdfObject], _ page: Int, _ depth: Int) throws {
        guard let n = ref.ref else { return }
        let entry = pdf[n], dict = entry.dict
        switch dict["Subtype"]?.name {
        case "Image":
            var place = placed[n] ?? Placed(page: page)
            place.width = max(place.width, (now.a * now.a + now.b * now.b).squareRoot())
            place.height = max(place.height, (now.c * now.c + now.d * now.d).squareRoot())
            placed[n] = place
        case "PS": break
        default:
            guard depth < 12, let content = pdf.decoded(entry) else { throw OddPdf() }
            try follow(content, dict["Resources"].map { pdf[$0].dict } ?? outer, matrix(dict["Matrix"]).then(now), page, depth + 1)
        }
    }

    private func follow(_ content: Data, _ resources: [String: PdfObject], _ start: PdfMatrix, _ page: Int, _ depth: Int) throws {
        let objects = objects(resources)
        var r = PdfReader(content), now = start
        var before: [PdfMatrix] = [], given: [PdfObject] = []
        while true {
            guard let item = r.next() else {
                guard r.at < r.end else { break }
                // A bracket that nothing opened.
                r.at += 1
                continue
            }
            guard case .word(let what) = item else {
                given.append(item)
                if given.count > 200 { given.removeFirst(100) }
                continue
            }
            steps += 1
            guard steps < 3_000_000 else { throw OddPdf() }
            switch what {
            case "q": before.append(now)
            case "Q": now = before.popLast() ?? now
            case "cm":
                let v = given.suffix(6).compactMap(\.number)
                if v.count == 6 { now = PdfMatrix(a: v[0], b: v[1], c: v[2], d: v[3], x: v[4], y: v[5]).then(now) }
            case "Do": if let name = given.last?.name, let n = objects[name] { try draw(.ref(n), now, resources, page, depth) }
            case "ID": try skipPicture(&r)
            default: break
            }
            given.removeAll(keepingCapacity: true)
        }
    }

    /// Past the bytes of a picture that stands in the content itself: up to "EI" between spaces.
    private func skipPicture(_ r: inout PdfReader) throws {
        var at = r.at + 1
        while at + 2 < r.end {
            if r.data[at] == 69, r.data[at + 1] == 73, PdfReader.isSpace(r.data[at - 1]), PdfReader.isSpace(r.data[at + 2]) {
                // Not by chance within the picture: what follows is text.
                let after = r.data[(at + 2)..<min(r.end, at + 12)]
                if after.allSatisfy({ PdfReader.isSpace($0) && $0 != 0 || (32...126).contains($0) }) {
                    r.at = at + 2
                    return
                }
            }
            at += 1
        }
        // It ends with the content.
        r.at = r.end
    }

    // MARK: - One picture

    private func shrink(_ n: Int, _ place: Placed, _ level: CompressLevel, _ scan: Bool, _ pack: Pack) {
        let entry = pdf[n], dict = entry.dict
        func value(_ key: String) -> PdfEntry? { dict[key].map { pdf[$0] } }
        guard let stream = entry.stream, let w = value("Width")?.object.int, let h = value("Height")?.object.int, (1..<1_000_000).contains(w), (1..<1_000_000).contains(h), w * h < 200_000_000,
              value("ImageMask")?.object != .bool(true), value("BitsPerComponent")?.object.int == 8 else { return }
        // One colour stands for "nothing here", or was already mixed with what is behind: numbers that mustn't change.
        if let mask = value("Mask"), mask.stream == nil, mask.object.array != nil { return }
        if value("SMask")?.dict["Matte"] != nil { return }
        guard let colours = colours(dict["ColorSpace"]) else { return }
        if dict["Decode"] != nil, colours.palette != nil { return }

        let part = scan ? level.scale : min(1, max(level.dpi * place.width / Double(w), level.dpi * place.height / Double(h)))
        let nw = min(w, max(1, Int(Double(w) * part))), nh = min(h, max(1, Int(Double(h) * part)))
        var picture: PdfPicture
        let filters = pdf.filters(entry)
        if filters.last == "DCTDecode" {
            guard colours.palette == nil, pdf.list(dict["DecodeParms"]).allSatisfy({ $0.dict?.isEmpty ?? true }), let jpeg = pdf.decoded(entry, until: "DCTDecode"),
                  let size = Self.jpegSize(jpeg), size == (w, h, colours.parts) else { return }
            picture = PdfPicture(data: jpeg, isJpeg: true, width: w, height: h, parts: colours.parts)
        } else {
            guard let samples = pdf.decoded(entry), samples.count >= w * h * (colours.palette == nil ? colours.parts : 1) else { return }
            picture = PdfPicture(data: colours.palette.map { Self.coloured(samples, w * h, $0, colours.parts) } ?? samples, isJpeg: false, width: w, height: h, parts: colours.parts)
        }
        guard let new = pack(picture, nw, nh, scan ? level.scanQuality : level.quality), new.parts == colours.parts else { return }
        let body = new.isJpeg ? new.data : PdfPacking.pack(new.data) ?? new.data
        // Packed again a picture always loses a little: not for next to nothing.
        guard Double(body.count) <= Double(stream.count) * 0.95 else { return }
        var out = entry
        out.stream = body
        out.dict["Filter"] = new.isJpeg ? .name("DCTDecode") : body.count == new.data.count ? nil : .name("FlateDecode")
        out.dict["DecodeParms"] = nil
        out.dict["Width"] = .int(new.width)
        out.dict["Height"] = .int(new.height)
        out.dict["ColorSpace"] = colours.space
        pdf[n] = out
    }

    /// What a picture's numbers are: grey or red-green-blue, or numbers into a [palette] of these. Nil for anything else.
    private func colours(_ space: PdfObject?) -> (parts: Int, space: PdfObject, palette: [UInt8]?)? {
        guard let space else { return nil }
        let there = pdf[space].object
        switch there.name ?? pdf.list(there).first?.name {
        case "DeviceGray", "CalGray", "G": return (1, space, nil)
        case "DeviceRGB", "CalRGB", "RGB": return (3, space, nil)
        case "ICCBased":
            guard let profile = there.array?.dropFirst().first, let n = pdf[profile].dict["N"]?.int, n == 1 || n == 3 else { return nil }
            return (n, space, nil)
        case "Indexed", "I":
            guard let list = there.array, list.count >= 4, let base = colours(list[1]), base.palette == nil else { return nil }
            let table = pdf[list[3]]
            guard let bytes = table.stream == nil ? Self.bytes(table.object) : pdf.decoded(table).map([UInt8].init) else { return nil }
            return (base.parts, base.space, bytes)
        default: return nil
        }
    }

    /// What a string of a PDF says, without its brackets.
    static func bytes(_ object: PdfObject) -> [UInt8]? {
        guard case .string(let s) = object, let first = s.first else { return nil }
        let inside = [UInt8](s.dropFirst().dropLast())
        var out: [UInt8] = []
        if first == 60 {
            var digits = inside.compactMap { Character(Unicode.Scalar($0)).hexDigitValue.map(UInt8.init) }
            if digits.count % 2 == 1 { digits.append(0) }
            return stride(from: 0, to: digits.count, by: 2).map { digits[$0] << 4 | digits[$0 + 1] }
        }
        var i = 0
        while i < inside.count {
            let c = inside[i]
            i += 1
            guard c == 92, i < inside.count else {
                // A line's end is one sign, however it is written.
                if c == 13 {
                    if i < inside.count, inside[i] == 10 { i += 1 }
                    out.append(10)
                } else { out.append(c) }
                continue
            }
            let e = inside[i]
            i += 1
            switch e {
            case 110: out.append(10)
            case 114: out.append(13)
            case 116: out.append(9)
            case 98: out.append(8)
            case 102: out.append(12)
            case 13: if i < inside.count, inside[i] == 10 { i += 1 }
            case 10: break
            case 48...55:
                var v = Int(e - 48)
                for _ in 0..<2 where i < inside.count && (48...55).contains(inside[i]) {
                    v = v * 8 + Int(inside[i] - 48)
                    i += 1
                }
                out.append(UInt8(v & 255))
            default: out.append(e)
            }
        }
        return out
    }

    private static func coloured(_ samples: Data, _ count: Int, _ palette: [UInt8], _ parts: Int) -> Data {
        var out = [UInt8](repeating: 0, count: count * parts)
        samples.withUnsafeBytes { (from: UnsafeRawBufferPointer) in
            for i in 0..<count {
                let at = Int(from[i]) * parts
                for c in 0..<parts where at + c < palette.count { out[i * parts + c] = palette[at + c] }
            }
        }
        return Data(out)
    }

    /// Width, height and colours, as the JPEG itself says it.
    static func jpegSize(_ jpeg: Data) -> (Int, Int, Int)? {
        let d = jpeg.startIndex
        guard jpeg.count > 4, jpeg[d] == 0xFF, jpeg[d + 1] == 0xD8 else { return nil }
        var i = 2
        while i + 9 < jpeg.count {
            guard jpeg[d + i] == 0xFF else { i += 1; continue }
            let mark = jpeg[d + i + 1]
            if mark == 0xFF { i += 1; continue }
            if mark == 0 || mark == 1 || (0xD0...0xD9).contains(mark) { i += 2; continue }
            if (0xC0...0xCF).contains(mark), mark != 0xC4, mark != 0xC8, mark != 0xCC {
                return (Int(jpeg[d + i + 7]) << 8 | Int(jpeg[d + i + 8]), Int(jpeg[d + i + 5]) << 8 | Int(jpeg[d + i + 6]), Int(jpeg[d + i + 9]))
            }
            i += 2 + (Int(jpeg[d + i + 2]) << 8 | Int(jpeg[d + i + 3]))
        }
        return nil
    }
}
