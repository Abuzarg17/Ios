import Foundation

// Checks for the PDF tools on the iPhone; run by Tests/run-pdf-checks.sh.

var passed = 0, failed = 0

func check(_ what: String, _ ok: Bool, line: Int = #line) {
    if ok { passed += 1 } else { failed += 1; print("FAILED line \(line): \(what)") }
}

func same<T: Equatable>(_ what: String, _ got: T, _ want: T, line: Int = #line) {
    check("\(what): got \(got), want \(want)", got == want, line: line)
}

// "try <file>": all that the tools do with a PDF, with no more room for calls within calls than iOS gives. See `survives`.
if CommandLine.arguments.count == 3, CommandLine.arguments[1] == "try" {
    let file = URL(fileURLWithPath: CommandLine.arguments[2]), out = file.appendingPathExtension("out")
    let work = Thread {
        for one: () throws -> Void in [
            { for word in ["s3cret !", ""] { do { _ = try PdfRaw(file, password: word).pages() } catch is OddPdf {} } },
            { try PdfShrinker(file).shrink(to: out, level: .high, scan: false, pack: { _, _, _, _ in nil }) { _, _ in } },
            { try PdfBinder.join([PdfRaw(file), PdfRaw(file)]).write(to: out) },
            { try PdfBinder.bind([PdfRaw(file)], [PagePlan(page: 0, turn: 90, paper: PdfSize(width: 100, height: 100), fit: true)], .first).write(to: out) },
        ] { do { try one() } catch {} }
        exit(0)
    }
    work.stackSize = 512 << 10
    work.start()
    while true { sleep(1) }
}

/// Whether the tools come through this file: some are built, or damaged, so that a program ends or never stops. It has a process of its own.
func survives(_ file: URL) throws -> String {
    let process = Process()
    process.executableURL = URL(fileURLWithPath: CommandLine.arguments[0])
    process.arguments = ["try", file.path]
    process.standardOutput = FileHandle.nullDevice
    process.standardError = FileHandle.nullDevice
    try process.run()
    let late = Date() + 20
    while process.isRunning, Date() < late { usleep(20_000) }
    if process.isRunning {
        process.terminate()
        return "hangs"
    }
    return process.terminationStatus == 0 && process.terminationReason == .exit ? "yes" : "crashes"
}

let root = FileManager.default.temporaryDirectory.appendingPathComponent("pdf-checks-\(UUID().uuidString)", isDirectory: true)
try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
defer { try? FileManager.default.removeItem(at: root) }

func latin(_ s: String) -> Data { s.data(using: .isoLatin1)! }

/// A PDF of these objects, the first one its root, with the table that says where each begins. [wrong]: one
/// whose place it has wrong. [start]: where the table is said to be. [last]: the number of the last object.
func made(_ objects: [Data], trailer: String = "", wrong: Int? = nil, start: String? = nil, last: Int? = nil) -> URL {
    var out = latin("%PDF-1.4\n"), rows: [String] = []
    for (i, o) in objects.enumerated() {
        let place = "\(out.count + (wrong == i + 1 ? 3 : 0))"
        rows.append(String(repeating: "0", count: 10 - place.count) + "\(place) 00000 n \n")
        out.append(latin("\(i + 1 == objects.count ? last ?? i + 1 : i + 1) 0 obj\n") + o + latin("\nendobj\n"))
    }
    let table = out.count, end = last ?? objects.count
    if last != nil { rows.insert("\(end) 1\n", at: objects.count - 1) }
    out.append(latin("xref\n0 \(last == nil ? objects.count + 1 : objects.count)\n0000000000 65535 f \n" + rows.joined()))
    out.append(latin("trailer\n<< /Size \(end + 1) /Root 1 0 R \(trailer) >>\nstartxref\n\(start ?? "\(table)")\n%%EOF\n"))
    let url = root.appendingPathComponent(UUID().uuidString + ".pdf")
    try! out.write(to: url)
    return url
}

func stream(_ dict: String, _ body: Data, length: Int? = nil) -> Data { latin("<< \(dict) /Length \(length ?? body.count) >>\nstream\n") + body + latin("\nendstream") }

// Splitting.
do {
    same("cuts at 2 and 5 of 7", SplitChoice.ranges(7, [2, 5]), [[0, 1], [2, 3, 4], [5, 6]])
    same("a cut outside doesn't count", SplitChoice.ranges(3, [0, 3, 9]), [[0, 1, 2]])
    var c = SplitChoice()
    same("nothing picked, nothing made", c.groups(4), [])
    check("but every page can be a file", c.isEveryPage(4))
    check("not of one page", !c.isEveryPage(1))
    c.tap(2)
    c.tap(0)
    same("the picked ones in one file, in their order", c.groups(4), [[0, 2]])
    c.separate = true
    same("or each in its own", c.groups(4), [[0], [2]])
    check("not all pages", !c.holdsAll(4))
    c.tap(2)
    same("a second tap takes it back", c.groups(4), [[0]])
    c.by = .ranges
    same("one range is nothing to split", c.groups(4), [])
    c.tap(0)
    c.tap(3)
    same("a cut", c.groups(4), [[0, 1, 2], [3]])
    check("all pages are in the new files", c.holdsAll(4))
    same("names", PdfNames.split("Trip", [[0], [1, 2, 3], [0, 2]]), ["Trip page 1", "Trip pages 2-4", "Trip 2 pages"])
    let long = PdfNames.of(String(repeating: "a", count: 300), "(merged)")
    check("the ending stays whole", long.hasSuffix(" (merged)") && long.utf8.count <= 200)
}

// Passwords.
do {
    same("empty", PdfPassword.problem("", ""), "Enter a password.")
    same("letters other apps can't type", PdfPassword.problem("pässword", "pässword"), "Use English letters, numbers and signs.")
    same("not twice the same", PdfPassword.problem("one", "two"), "The passwords don't match.")
    same("good", PdfPassword.problem("a B-3!", "a B-3!"), nil)
}

// Reading objects.
do {
    var r = PdfReader(latin("<< /A#42c 12 /B -.5 /C [1 0 R (a\\)b(c)) <48 69> /D true null] /E << /F 3 0 R >> >> % rest\n q 1 0 0 1 5 6 cm /Im Do ] Q"))
    let d = r.next()?.dict ?? [:]
    same("a name with a code in it", d["ABc"], .int(12))
    same("a number", d["B"]?.number, -0.5)
    same("references, strings, words", d["C"], .array([.ref(1), .string(latin("(a\\)b(c))")), .string(latin("<48 69>")), .name("D"), .bool(true), .null]))
    same("a dictionary within", d["E"]?.dict?["F"], .ref(3))
    same("after a remark", r.next(), .word("q"))
    for _ in 0..<6 { _ = r.next() }
    same("what a page does", r.next(), .word("cm"))
    same("strings", PdfShrinker.bytes(.string(latin("(a\\(\\101\\n\\\\\r\nb\\\nc)"))), [97, 40, 65, 10, 92, 10, 98, 99])
    same("strings in digits", PdfShrinker.bytes(.string(latin("<48 6>"))), [0x48, 0x60])
}

/// A page with a grey picture of 40 x 20 dots, drawn 72 x 36 points large: one inch by half an inch.
func picturePage(_ entries: String = "/ColorSpace /DeviceGray /BitsPerComponent 8", content: String = "q 72 0 0 36 100 100 cm /Im Do Q", body: Data = Data((0..<800).map { UInt8($0 % 40 * 6) }), more: [Data] = [], page: String = "", catalog: String = "", trailer: String = "") -> URL {
    made([
        latin("<< /Type /Catalog /Pages 2 0 R \(catalog) >>"), latin("<< /Type /Pages /Kids [3 0 R] /Count 1 /Resources << /XObject << /Im 5 0 R /Fm 6 0 R >> >> /MediaBox [0 0 300 300] >>"),
        latin("<< /Type /Page /Parent 2 0 R /Contents 4 0 R \(page) >>"), stream("", latin(content)), stream("/Type /XObject /Subtype /Image /Width 40 /Height 20 \(entries)", body),
    ] + more, trailer: trailer)
}

/// Takes every so many-th dot, and packs nothing.
func thin(_ p: PdfPicture, _ w: Int, _ h: Int, _ q: Double) -> PdfPicture? {
    var out = Data()
    for y in 0..<h { for x in 0..<w { for c in 0..<p.parts { out.append(p.data[(y * p.height / h * p.width + x * p.width / w) * p.parts + c]) } } }
    return PdfPicture(data: out, isJpeg: false, width: w, height: h, parts: p.parts)
}

func shrunk(_ file: URL, _ level: CompressLevel = .high, scan: Bool = false) throws -> PdfRaw {
    let out = root.appendingPathComponent(UUID().uuidString + ".pdf")
    try PdfShrinker(file).shrink(to: out, level: level, scan: scan, pack: thin) { _, _ in }
    return try PdfRaw(out)
}

func size(_ p: PdfRaw, _ n: Int = 5) -> [Int?] { [p[n].dict["Width"]?.int, p[n].dict["Height"]?.int] }

// Making pictures smaller: as many dots as the paper needs.
do {
    // The numbers of a level are for an inch of paper; the picture has 40 on it, so nothing is gained.
    same("few dots stay", size(try shrunk(picturePage())), [40, 20])
    same("half an inch wide", size(try shrunk(picturePage(content: "q 18 0 0 9 0 0 cm /Im Do Q"))), [18, 9])
    same("turned", size(try shrunk(picturePage(content: "q 0 18 -9 0 50 50 cm /Im Do Q"))), [18, 9])
    same("the largest place counts", size(try shrunk(picturePage(content: "q 18 0 0 9 0 0 cm /Im Do Q q 2 0 0 2 0 0 cm 14 0 0 7 0 0 cm /Im Do Q"))), [28, 14])
    same("the page has a unit of its own", size(try shrunk(picturePage(content: "18 0 0 9 0 0 cm /Im Do", page: "/UserUnit 2"))), [36, 18])
    same("a scan keeps a part of its dots", size(try shrunk(picturePage(), scan: true)), [16, 8])
    let form = stream("/Type /XObject /Subtype /Form /BBox [0 0 40 20] /Matrix [.5 0 0 .5 0 0]", latin("36 0 0 18 0 0 cm /Im Do"))
    same("in a drawing within the page", size(try shrunk(picturePage(content: "/Fm Do", more: [form]))), [18, 9])
    let looks = stream("/Type /XObject /Subtype /Form /BBox [0 0 1 1] /Resources << /XObject << /P 5 0 R >> >>", latin("/P Do"))
    same("in a note", size(try shrunk(picturePage(content: "", more: [looks], page: "/Annots [<< /Type /Annot /Subtype /Stamp /Rect [10 10 28 19] /AP << /N 6 0 R >> >>]"))), [18, 9])
    let small = "q 18 0 0 9 0 0 cm /Im Do Q"
    same("not a page that can't be followed", size(try shrunk(picturePage(content: small + " /Fm Do", more: [stream("/Type /XObject /Subtype /Form /BBox [0 0 1 1] /Filter /Unheard", latin("x"))]))), [40, 20])
    same("a picture in the page's own text doesn't end it", size(try shrunk(picturePage(content: "BI /W 4 /H 1 /CS /G /BPC 8 ID ]EI( EI Q " + small))), [18, 9])
    same("not a mask", size(try shrunk(picturePage("/ColorSpace /DeviceGray /BitsPerComponent 8 /ImageMask true", content: small))), [40, 20])
    same("not where one colour means nothing", size(try shrunk(picturePage("/ColorSpace /DeviceGray /BitsPerComponent 8 /Mask [0 0]", content: small))), [40, 20])
    same("not the inks of a press", size(try shrunk(picturePage("/ColorSpace /DeviceCMYK /BitsPerComponent 8", content: small, body: Data(count: 3200)))), [40, 20])
}

// Colours stay what they are.
do {
    let small = "q 18 0 0 9 0 0 cm /Im Do Q"
    let p = try shrunk(picturePage("/ColorSpace [/Indexed /DeviceRGB 1 <FF0000 00FF00>] /BitsPerComponent 8", content: small, body: Data((0..<800).map { $0 % 40 < 20 ? 0 : 1 })))
    same("a palette becomes its colours", p[5].dict["ColorSpace"], .name("DeviceRGB"))
    let dots = p.decoded(p[5]).map([UInt8].init) ?? []
    same("three numbers for each dot", dots.count, 18 * 9 * 3)
    same("red on the left, green on the right", [Array(dots.prefix(3)), Array(dots.suffix(3))], [[255, 0, 0], [0, 255, 0]])
}

// What is written.
do {
    let file = picturePage(content: "q 72 0 0 36 100 100 cm /Im Do Q % " + String(repeating: "a", count: 400), more: [latin("(no drawing)"), latin("(nobody needs this)"), latin("<< /Title (Trip \\(1\\)) /Odd#20Name 1.50 >>")], trailer: "/Info 8 0 R /ID [<01> <02>]")
    let p = try shrunk(file)
    same("what is used stays", p.used(), [1, 2, 3, 4, 5, 6, 8])
    same("strings and names as they were", p[8].dict, ["Title": .string(latin("(Trip \\(1\\))")), "Odd Name": .real("1.50")])
    same("the file's mark", p.trailer["ID"], .array([.string(latin("<01>")), .string(latin("<02>"))]))
    check("the page's text", p.decoded(p[4]).map { String(decoding: $0, as: UTF8.self).hasPrefix("q 72 0 0 36 100 100 cm /Im Do Q % aaaa") } == true)
    same("pages", p.pages().map(\.number), [3])
    let again = root.appendingPathComponent("again.pdf")
    try p.write(to: again)
    same("read and written again it is the same", try Data(contentsOf: again).count, try { let o = root.appendingPathComponent("third.pdf"); try PdfRaw(again).write(to: o); return try Data(contentsOf: o).count }())
}

// Digital signatures can't hold; what they look like stays.
do {
    let look = latin("<< /Type /Annot /Subtype /Widget /FT /Sig /T (Name) /Rect [0 0 9 9] /V 7 0 R >>")
    let file = picturePage(more: [look, latin("<< /Type /Sig /ByteRange [0 1 2 3] >>")], page: "/Annots [6 0 R]", catalog: "/AcroForm << /Fields [6 0 R] /SigFlags 3 >> /Perms << /DocMDP 7 0 R >>")
    check("it is signed", try PdfShrinker(file).isSigned)
    check("another isn't", try !PdfShrinker(picturePage()).isSigned)
    let p = try shrunk(file)
    check("no signature any more", p[6].dict["V"] == nil && p.root["Perms"] == nil && p.root["AcroForm"]?.dict?["SigFlags"] == nil)
    same("but its place", p[6].dict["T"], .string(latin("(Name)")))
    for rest in [PdfBinder.Rest.first, .nothing] {
        let new = try bound(PdfBinder.bind([PdfRaw(file)], [PagePlan(page: 0)], rest)), form = new.root["AcroForm"].map { new[$0].dict }
        check("nor in pages put together anew", !new.isSigned && new.root["Perms"] == nil && form != nil && form?["SigFlags"] == nil && !all(new).contains("ByteRange"))
    }
}

// As many "q" as "Q", or what is drawn over a page lands anywhere.
do {
    func even(_ s: String) -> String? { PdfReader.even(latin(s)).map { String(decoding: $0, as: UTF8.self) } }
    same("even as it is", even("q 1 0 0 1 5 5 cm q Q Q"), nil)
    same("one is missing", even("q q 1 0 0 1 5 5 cm Q"), "q q 1 0 0 1 5 5 cm Q\nQ")
    same("one too many does nothing", even("Q 2 0 0 2 0 0 cm q Q Q (a) Tj"), "  2 0 0 2 0 0 cm q Q   (a) Tj")
    same("both", even("Q q"), "  q\nQ")
    for other in ["(q \\( q) Tj", "<71 20 q> Tj", "% q q", "/q gs", "/Span <</ActualText (> q ) /q 1>> BDC", "[(q) 1 (Q)] TJ", "qq QQ", "/a#20q gs", "BI /W 1 /H 1 ID q q Q\u{1} q EI Tj"] { same("no q: \(other)", even(other + "\n"), nil) }
    same("after a picture in the content", even("BI /W 1 ID \u{80} q EIx q\nEI q"), "BI /W 1 ID \u{80} q EIx q\nEI q\nQ".data(using: .isoLatin1).map { String(decoding: $0, as: UTF8.self) })
    same("nothing at all", even(""), nil)
}

// Pages put together anew. Three pages: "one" with links to both others, an address and a field that is also on "three"; chapters; a layer.
func threePages(_ word: String = "") -> URL {
    let text = ["one", "two", "three"].map { stream("", latin("BT /F 20 Tf 30 150 Td (\(word)\($0)) Tj ET /OC /L BDC EMC")) }
    let link = { (what: String) in latin("<< /Type /Annot /Subtype /Link /Rect [0 0 50 20] \(what) >>") }
    let box = { (page: Int) in latin("<< /Type /Annot /Subtype /Widget /Rect [20 20 80 40] /P \(page) 0 R /Parent 15 0 R /F 4 >>") }
    return made([
        latin("<< /Type /Catalog /Pages 2 0 R /Dests << /there [5 0 R /Fit] >> /AcroForm << /Fields [15 0 R 18 0 R] /DA (/F 0 Tf) >> /Outlines 19 0 R /PageLabels << /Nums [0 << /S /r >>] >> /OCProperties << /OCGs [22 0 R] /D << /OFF [22 0 R] >> >> >>"),
        latin("<< /Type /Pages /Kids [3 0 R 4 0 R 5 0 R] /Count 3 /MediaBox [0 0 200 300] /Resources << /Font << /F << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >> /Properties << /L 22 0 R >> >> >>"),
        latin("<< /Type /Page /Parent 2 0 R /Contents 6 0 R /Annots [9 0 R 10 0 R 11 0 R 12 0 R 16 0 R] >>"),
        latin("<< /Type /Page /Parent 2 0 R /Contents 7 0 R /Rotate 90 /CropBox [10 20 210 280] /Annots [13 0 R 18 0 R] >>"),
        latin("<< /Type /Page /Parent 2 0 R /Contents 8 0 R /B [2 0 R] /Annots [17 0 R 23 0 R] >>"),
        text[0], text[1], text[2],
        link("/Dest /there"), link("/Dest [4 0 R /XYZ 0 100 0]"), link("/A << /S /GoTo /D [5 0 R /Fit] >>"), link("/A << /S /URI /URI (https://example.com) >>"),
        latin("<< /Type /Annot /Subtype /Text /Rect [0 0 9 9] /Contents (note) /Popup 14 0 R >>"), latin("<< /Type /Annot /Subtype /Popup /Rect [0 0 9 9] /Parent 13 0 R >>"),
        latin("<< /T (name) /FT /Tx /V (Mira) /Kids [16 0 R 17 0 R] >>"), box(3), box(5), latin("<< /Type /Annot /Subtype /Widget /FT /Tx /T (sum) /V (secret) /Rect [20 20 80 40] /F 4 >>"),
        latin("<< /Type /Outlines /First 20 0 R /Last 20 0 R /Count 1 >>"), latin("<< /Title (Second) /Parent 19 0 R /Dest [4 0 R /Fit] /First 21 0 R /Last 21 0 R /Count -1 >>"), latin("<< /Title (Third) /Parent 20 0 R /Dest /there >>"),
        latin("<< /Type /OCG /Name (Plan) >>"), latin("<< /Type /Annot /Subtype /Text /Rect [0 0 9 9] /Contents (reply) /IRT 13 0 R >>"),
    ])
}

/// What was written, read again.
func bound(_ new: PdfRaw) throws -> PdfRaw {
    let to = root.appendingPathComponent("bound-\(UUID().uuidString).pdf")
    try new.write(to: to)
    return try PdfRaw(to)
}

/// The words on each page.
func words(_ p: PdfRaw) -> [String] {
    p.pages().map { page in
        let text = p.content(page.dict).map { String(decoding: $0, as: UTF8.self) } ?? ""
        return text.components(separatedBy: "(").dropFirst().first?.components(separatedBy: ")").first ?? "-"
    }
}

/// Where the links of a page lead: a page's place, or an address.
func links(_ p: PdfRaw, _ page: Int) -> [String] {
    let all = p.pages()
    return p.list(all[page].dict["Annots"]).compactMap(\.dict).filter { $0["Subtype"]?.name == "Link" }.map { note in
        let action = note["A"].map { p[$0].dict } ?? [:]
        if let to = (note["Dest"] ?? action["D"]).map({ p[$0].object })?.array?.first?.ref { return all.firstIndex { $0.number == to }.map { "\($0)" } ?? "gone" }
        return action["URI"]?.bytes.map { String(decoding: $0, as: UTF8.self) } ?? "nothing"
    }
}

/// Every word of a file, unpacked.
func all(_ p: PdfRaw) -> String {
    p.used().map { n in "\(p[n].object) " + (p.decoded(p[n]).map { String(decoding: $0, as: UTF8.self) } ?? "") }.joined()
}

func fields(_ p: PdfRaw) -> [String] {
    let on = p.pages().map { Set(($0.dict["Annots"].flatMap { p[$0].object.array } ?? []).compactMap(\.ref)) }
    return (p.root["AcroForm"].map { p[$0].dict["Fields"] } ?? nil).flatMap { p[$0].object.array }?.compactMap(\.ref).map { n in
        let kids = p[n].dict["Kids"].flatMap { p[$0].object.array }?.compactMap(\.ref) ?? [n]
        return "\(p[n].dict["T"]?.text ?? "?")@" + kids.map { k in on.firstIndex { $0.contains(k) }.map { "\($0)" } ?? "gone" }.joined(separator: "+")
    } ?? []
}

func titles(_ p: PdfRaw) -> [String] {
    let all = p.pages()
    func below(_ n: PdfObject?, _ depth: String) -> [String] {
        guard let n else { return [] }
        let d = p[n].dict, to = d["Dest"].map { p[$0].object }?.array?.first?.ref
        return ["\(depth)\(d["Title"]?.text ?? "?") \(to.flatMap { t in all.firstIndex { $0.number == t } }.map { "\($0)" } ?? "-")"] + below(d["First"], depth + ">") + below(d["Next"], depth)
    }
    return p.root["Outlines"].map { below(p[$0].dict["First"], "") } ?? []
}

do {
    let from = try PdfRaw(threePages())
    let p = try bound(PdfBinder.take([2, 0], from: from))
    same("pages in the order asked for", words(p), ["three", "one"])
    same("links that lead somewhere", links(p, 1), ["0", "0", "https://example.com"])
    same("a field with boxes on both", fields(p), ["name@1+0"])
    same("no chapters in a part", titles(p), [])
    check("an answer to a comment that is left out stands alone", p.list(p.pages()[0].dict["Annots"]).contains { $0.dict?["Contents"] != nil && $0.dict?["IRT"] == nil })
    check("nothing of the page left out", !["two", "secret", "sum", "note", "Second"].contains { all(p).contains($0) || all(p).contains("\(Array(latin($0)))") })
    same("what it had from above", p.box(p.pages()[0].dict["MediaBox"]), PdfBox(x0: 0, y0: 0, x1: 200, y1: 300))
    same("a layer that didn't show still doesn't", (p.root["OCProperties"]?.dict?["D"]?.dict?["OFF"]?.array ?? []).count, 1)
    check("no labels of the pages", p.root["PageLabels"] == nil)

    let one = try bound(PdfBinder.take([1], from: from))
    check("a comment keeps its window", one.list(one.pages()[0].dict["Annots"]).contains { $0.dict?["Popup"] != nil })
    same("the crop box ends where the paper does", one.box(one.pages()[0].dict["CropBox"]), PdfBox(x0: 10, y0: 20, x1: 200, y1: 280))

    let whole = try bound(PdfBinder.bind([from], (0..<3).map { PagePlan(page: $0) }, .first))
    check("the same pages keep their labels", whole.root["PageLabels"] != nil)
    same("and their chapters", titles(whole), ["Second 1", ">Third 2"])
    let less = try bound(PdfBinder.bind([from], [PagePlan(page: 2), PagePlan(page: 0)], .first))
    same("a chapter whose page is gone heads what is below it", titles(less), ["Second -", ">Third 0"])
    let none = try bound(PdfBinder.bind([from], [PagePlan(page: 0)], .first))
    same("no chapter leads anywhere", titles(none), [])

    let twice = try bound(PdfBinder.bind([from], [PagePlan(page: 0), PagePlan(page: 0), PagePlan(page: 1)], .first))
    same("a page twice", words(twice), ["one", "one", "two"])
    same("its field has a name of its own", fields(twice), ["name@0", "sum@2", "name 2@1"])
    same("its links lead there, too", links(twice, 1), ["2", "https://example.com"])

    let both = try bound(PdfBinder.join([from, PdfRaw(threePages("2"))]))
    same("one after the other", words(both), ["one", "two", "three", "2one", "2two", "2three"])
    same("each links into itself", links(both, 3), ["5", "4", "5", "https://example.com"])
    same("fields under names of their own", fields(both), ["name@0+2", "sum@1", "name 2@3+5", "sum 2@4"])
    same("the chapters of both", titles(both), ["Second 1", ">Third 2", "Second 4", ">Third 5"])
    same("the same file twice", words(try bound(PdfBinder.join([from, from]))), words(from) + words(from))
    do {
        _ = try PdfBinder.take([7], from: from)
        check("no such page", false)
    } catch { check("no such page", error is OddPdf) }
}

// Pages with one list of what they draw with: a page taken out has only what is on it, however that is drawn.
do {
    let form = "/Type /XObject /Subtype /Form /BBox [0 0 9 9]"
    func shared(_ filter: String = "") throws -> PdfRaw {
        try PdfRaw(made([
            latin("<< /Type /Catalog /Pages 2 0 R >>"), latin("<< /Type /Pages /Kids [4 0 R 5 0 R 6 0 R] /Count 3 /MediaBox [0 0 200 300] /Resources 3 0 R >>"),
            latin("<< /ProcSet [/PDF] /ColorSpace 23 0 R /Font << /T 17 0 R >> /ExtGState << /G << /SMask << /S /Alpha /G 16 0 R >> >> >> /XObject << \((1...5).map { "/P#3\($0) \($0 + 17) 0 R" }.joined(separator: " ")) /A 14 0 R /B 15 0 R >> >>"),
            latin("<< /Type /Page /Parent 2 0 R /Contents [7 0 R 8 0 R] >>"), latin("<< /Type /Page /Parent 2 0 R /Contents 9 0 R >>"), latin("<< /Type /Page /Parent 2 0 R /Contents 10 0 R /Annots [11 0 R] >>"),
            stream(filter, latin("/A")), stream("", latin("Do")), stream("", latin("BT /T 9 Tf (x) Tj ET")), stream("", latin("BI /W 1 ID (( EI /B Do")),
            latin("<< /Type /Annot /Subtype /Stamp /Rect [0 0 9 9] /AP << /N << /On 12 0 R /Off 13 0 R >> >> >>"), stream(form, latin("/P5 Do")), stream(form, latin("")),
            stream(form, latin("/P1 Do /G gs")), stream(form + " /Resources 3 0 R", latin("/P4 Do")), stream(form, latin("/P2 Do")),
            latin("<< /Type /Font /Subtype /Type3 /CharProcs << /x 24 0 R >> >>"),
        ] + (1...5).map { stream("/Type /XObject /Subtype /Image", latin("dots\($0)")) } + [latin("<< /DefaultRGB [/CalRGB << /Gamma [1 1 1] >>] /Mine [/CalRGB << /Gamma [2 2 2] >>] >>"), stream("", latin("/P3 Do"))]))
    }
    func dots(_ p: PdfRaw) -> [Int] { let text = all(p); return (1...5).filter { text.contains("dots\($0)") } }
    let from = try shared()
    same("a drawing without a list of its own, and a mask", dots(try bound(PdfBinder.take([0], from: from))), [1, 2])
    same("the letters of a font", dots(try bound(PdfBinder.take([1], from: from))), [3])
    same("a drawing with the same list, and a stamp", dots(try bound(PdfBinder.take([2], from: from))), [4, 5])
    same("two of three pages", dots(try bound(PdfBinder.bind([from], [PagePlan(page: 1), PagePlan(page: 0)], .first))), [1, 2, 3])
    let one = try bound(PdfBinder.take([0], from: from)), list = one[one.pages()[0].dict["Resources"] ?? .null].dict
    same("colours that count without being named", list["ColorSpace"]?.dict.map { Array($0.keys) }, ["DefaultRGB"])
    same("and what isn't a list of names", list["ProcSet"], .array([.name("PDF")]))
    same("everything, if a part can't be read", dots(try bound(PdfBinder.take([0], from: shared("/Filter /Unheard")))), [1, 2, 3, 4, 5])
    // iPhones look for what a drawing's own list lacks in that of whoever uses it. Two drawings use each other, which is wrong but mustn't matter.
    let lacking = try PdfRaw(made([
        latin("<< /Type /Catalog /Pages 2 0 R >>"), latin("<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 /MediaBox [0 0 200 300] /Resources << /XObject << /C 6 0 R /E 8 0 R /P1 9 0 R /P2 10 0 R /P3 11 0 R /P4 12 0 R /P5 13 0 R >> >> >>"),
        latin("<< /Type /Page /Parent 2 0 R /Contents 5 0 R >>"), latin("<< /Type /Page /Parent 2 0 R >>"), stream("", latin("/C Do /E Do")),
        stream(form + " /Resources << /XObject << /D 7 0 R /P4 11 0 R >> >>", latin("/D Do /P1 Do /P4 Do")), stream(form, latin("/P2 Do /C Do")), stream(form + " /Resources << /XObject << /C 6 0 R /E 8 0 R >> >>", latin("/C Do /E Do")),
    ] + (1...5).map { stream("/Type /XObject /Subtype /Image", latin("dots\($0)")) }))
    let page = try bound(PdfBinder.take([0], from: lacking)), kept = page[page[page.pages()[0].dict["Resources"] ?? .null].dict["XObject"] ?? .null].dict
    same("what a drawing's own list lacks", kept.keys.sorted(), ["C", "E", "P1", "P2"])
    same("and what it has, under the same name", dots(page), [1, 2, 3])
    same("all pages keep the list as it is", try bound(PdfBinder.join([from])).pages().map { $0.dict["Resources"]?.ref != nil }, [true, true, true])
}

// Changed pages: page two is turned by 90 and shows 190 by 260 points from 10, 20.
do {
    let from = try PdfRaw(threePages())
    func plan(_ p: PagePlan) throws -> (PdfRaw, PdfPlace) {
        let new = try bound(PdfBinder.bind([from], [p], .first))
        return (new, new.place(new.pages()[0].dict))
    }
    same("as shown", from.place(from.pages()[1].dict).shown, PdfSize(width: 260, height: 190))
    same("cut from the left upper corner as shown", try plan(PagePlan(page: 1, crop: PdfBox(x0: 0, y0: 0, x1: 100, y1: 50))).1, PdfPlace(box: PdfBox(x0: 10, y0: 20, x1: 60, y1: 120), turn: 90))
    same("cut and turned back", try plan(PagePlan(page: 1, crop: PdfBox(x0: 0, y0: 0, x1: 100, y1: 50), turn: -90)).1.shown, PdfSize(width: 50, height: 100))
    let (wide, place) = try plan(PagePlan(page: 1, paper: PdfSize(width: 520, height: 380)))
    same("on paper twice as large", place.shown, PdfSize(width: 520, height: 380))
    same("its comment moved along", wide.box(wide.list(wide.pages()[0].dict["Annots"])[0].dict?["Rect"]), PdfBox(x0: -20, y0: -40, x1: -2, y1: -22))
    // Three pages of 200 by 300 points, of which the first has all kinds of links.
    let kinds = ["/XYZ 50 250 null", "/XYZ null 100 2", "/Fit", "/FitH 250", "/FitBH null", "/FitV 50", "/FitBV 50", "/FitR 20 40 60 80"]
    let notes = kinds.map { latin("<< /Type /Annot /Subtype /Link /Rect [0 0 9 9] /Dest [4 0 R \($0)] >>") } + [latin("<< /Type /Annot /Subtype /Link /Rect [0 0 9 9] /A << /S /GoTo /D [5 0 R /XYZ 50 250 0] >> >>")]
    let refs = notes.indices.map { "\($0 + 9) 0 R" }.joined(separator: " ")
    let leads = made([
        latin("<< /Type /Catalog /Pages 2 0 R /Outlines 6 0 R /OpenAction [4 0 R /XYZ 50 250 null] >>"), latin("<< /Type /Pages /Count 3 /Kids [3 0 R 4 0 R 5 0 R] /MediaBox [0 0 200 300] >>"),
        latin("<< /Type /Page /Parent 2 0 R /Annots [\(refs)] >>"), latin("<< /Type /Page /Parent 2 0 R /UserUnit 2 >>"), latin("<< /Type /Page /Parent 2 0 R >>"),
        latin("<< /First 7 0 R /Last 7 0 R /Count 1 >>"), latin("<< /Title (Part) /Parent 6 0 R /First 8 0 R /Last 8 0 R /Count 1 /Dest [5 0 R /FitH 250] >>"), latin("<< /Title (Chapter) /Parent 7 0 R /A << /S /GoTo /D [4 0 R /XYZ 0 300 null] >> >>"),
    ] + notes)
    func places(_ paper: PdfSize, fit: Bool) throws -> [String] {
        let p = try bound(PdfBinder.bind([PdfRaw(leads)], [PagePlan(page: 0), PagePlan(page: 1, paper: paper, fit: fit), PagePlan(page: 2)], .first)), pages = p.pages()
        func said(_ place: PdfObject?) -> String {
            let a = place.flatMap { p[$0].object.array } ?? [], page = pages.firstIndex { $0.number == a.first?.ref }.map { "\($0 + 1)" } ?? "?"
            return ([page] + a.dropFirst().map { $0.name ?? $0.number.map(PdfObject.digits) ?? "-" }).joined(separator: " ")
        }
        let part = p[p[p.root["Outlines"] ?? .null].dict["First"] ?? .null].dict, chapter = p[part["First"] ?? .null].dict
        check("its points are usual ones", pages[1].dict["UserUnit"] == nil)
        same("on the paper", p.place(pages[1].dict).shown, paper)
        return (pages[0].dict["Annots"].flatMap { p[$0].object.array } ?? []).map { note in said(p[note].dict["Dest"] ?? p[note].dict["A"]?.dict?["D"]) } + [part, chapter].map { said($0["Dest"]) } + [said(p.root["OpenAction"])]
    }
    same("links lead to where they led, on paper twice as large", try places(PdfSize(width: 400, height: 600), fit: false), ["2 XYZ 100 500 -", "2 XYZ - 200 2", "2 Fit", "2 FitH 500", "2 FitBH -", "2 FitV 100", "2 FitBV 100", "2 FitR 40 80 120 160", "3 XYZ 50 250 0", "3 FitH 250", "2 XYZ 0 600 -", "2 XYZ 100 500 -"])
    same("and with white beside the page", try places(PdfSize(width: 400, height: 300), fit: true).prefix(8).joined(separator: ", "), "2 XYZ 150 250 -, 2 XYZ - 100 2, 2 Fit, 2 FitH 250, 2 FitBH -, 2 FitV 150, 2 FitBV 150, 2 FitR 120 40 160 80")
    let cut = try bound(PdfBinder.bind([PdfRaw(leads)], [PagePlan(page: 1, crop: PdfBox(x0: 0, y0: 0, x1: 50, y1: 50))], .first))
    same("a page on its own paper keeps its points", cut.pages()[0].dict["UserUnit"], .int(2))

    for turn in [0, 90, 180, 270] {
        let p = PdfPlace(box: PdfBox(x0: 10, y0: 20, x1: 110, y1: 220), turn: turn), upper = p.fromScreen(0, 0), lower = p.fromShown(0, 0)
        let corners = [0: (10, 220, 10, 20), 90: (10, 20, 110, 20), 180: (110, 20, 110, 220), 270: (110, 220, 10, 220)][turn]!
        same("the corners of a page turned by \(turn)", [upper.x, upper.y, lower.x, lower.y], [corners.0, corners.1, corners.2, corners.3].map(Double.init))
    }
}

// What PrintJet puts on pages, and takes off again.
do {
    let mark = try PdfRaw(made([latin("<< /Type /Catalog /Pages 2 0 R >>"), latin("<< /Type /Pages /Kids [3 0 R] /Count 1 >>"), latin("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 50 50] /Contents 4 0 R >>"), stream("", latin("0 0 10 10 re f % mark"))]))
    let from = try PdfRaw(threePages()), new = try PdfBinder.bind([from], (0..<3).map { PagePlan(page: $0) }, .first), pages = new.pages().map(\.number)
    let said = "{\"text\":\"Für Mira – №1\"}", drawing = try new.drawing(of: mark, watermark: said)
    new.draw(drawing, over: pages[0])
    new.dress(pages[1], note: said, paper: .plain(1, 0.5, 0), words: try new.drawing(of: mark))
    let p = try bound(new), n = p.pages().map(\.number)
    same("a watermark is found again", n.map(p.watermarks), [[said], [], []])
    same("so are numbers", n.map(p.isAsDressed), [false, true, false])
    check("the third page has nothing of it", p.content(p[n[2]].dict) == from.content(from.pages()[2].dict))
    // PDFKit, which writes PDFs with a password, leaves out what it doesn't know of a page, and may make one drawing of all.
    for before in ["", "q\n"] {
        let other = try bound(new), page = other.pages()[1].number
        other[page].dict["PrintJetPages"] = nil
        other[page].dict["Contents"] = .ref(other.add(PdfEntry(object: .dict([:]), stream: Data(before.utf8) + (other.content(other[page].dict) ?? Data()) + Data((before.isEmpty ? "" : "\nQ").utf8))))
        let again = try bound(other), number = again.pages()[1].number, known = again.isAsDressed(number), note = again.undress(number)
        same("the note is found among the drawings, too \(before.count)", note, said)
        let left = try bound(again)
        check("and taken off", known && !all(left).contains("%PrintJet") && !all(left).contains("PrintJetPages") && words(left) == ["one", "two", "three"])
    }
    same("their note", p.undress(n[1]), said)
    p.removeWatermarks(on: n[0])
    let bare = try bound(p)
    // Pages of one size share their watermark: it comes off where it is asked for.
    do {
        let new = try PdfBinder.bind([from], (0..<3).map { PagePlan(page: $0) }, .first), pages = new.pages().map(\.number), drawing = try new.drawing(of: mark, watermark: said)
        for n in pages { new.draw(drawing, over: n) }
        new.dress(pages[1], note: said, paper: .plain(1, 0.5, 0), words: nil)
        let p = try bound(PdfBinder.bind([bound(new)], [PagePlan(page: 0), PagePlan(page: 1), PagePlan(page: 2, paper: PdfSize(width: 100, height: 100))], .first)), n = p.pages().map(\.number)
        p.removeWatermarks(on: n[1])
        same("a watermark taken off one page only", n.map { p.watermarks(on: $0).count }, [1, 0, 1])
        let paper = try bound(PdfBinder.bind([bound(p)], [PagePlan(page: 1)], .nothing))
        check("nor is it left in the paper behind the page", !all(paper).contains("% mark") && paper.isDressed(paper.pages()[0].number))
        p.removeWatermarks(on: n[2])
        same("one within a page on another paper", n.map { p.watermarks(on: $0).count }, [1, 0, 0])
        same("the pages stay", words(try bound(p)).prefix(2), ["one", "two"])
    }
    check("both have gone", !all(bare).contains("% mark") && !all(bare).contains("PrintJet") && words(bare) == ["one", "two", "three"])
    same("a sheet that was put on another paper keeps its watermark", { () -> [String] in
        let small = try! PdfBinder.bind([bound(new)], [PagePlan(page: 0, paper: PdfSize(width: 100, height: 100), fit: true)], .first)
        return small.watermarks(on: small.pages()[0].number)
    }(), [said])
}

// With a password: nothing else in the PDF changes, and it is locked as a whole.
do {
    struct One: Equatable { var object: PdfObject, stream: Data? }
    /// All that is in it, by its numbers, whatever way its texts are written.
    func whole(_ p: PdfRaw) -> [Int: One] {
        Dictionary(uniqueKeysWithValues: p.used().map { n in
            var e = p[n]
            if e.stream != nil { e.dict["Length"] = nil }
            return (n, One(object: e.object.texts { $0 }, stream: e.stream.map { Data($0) }))
        })
    }
    func isOdd(_ file: URL, _ word: String) -> Bool { do { _ = try PdfRaw(file, password: word); return false } catch { return error is OddPdf } }
    func sealed(_ p: PdfRaw, _ word: String) throws -> URL {
        let to = root.appendingPathComponent("sealed-\(UUID().uuidString).pdf")
        try p.write(to: to, seal: PdfSeal(word))
        return to
    }
    let from = try PdfRaw(threePages()), first = from.pages()[0].number
    from[first].dict["PrintJetPages"] = .text("Gr\u{F6}\u{DF}e \u{6F22}\u{5B57}")
    from[from[first].dict["Contents"]!.ref!].stream = Data("%PrintJet begin\nBT /F 20 Tf (one) Tj ET\n%PrintJet end\n".utf8)
    let names = from.add(PdfEntry(object: .dict(["Type": .name("EmbeddedFile")]), stream: Data("an attached file".utf8)))
    let catalog = from.trailer["Root"]!.ref!
    from[catalog].dict.merge(["Names": .dict(["EmbeddedFiles": .dict(["Names": .array([.text("a (1).txt"), .dict(["EF": .dict(["F": .ref(names)])])])])]), "PrintJetRealSize": .bool(true), "Lang": .string(latin("()"))]) { $1 }
    from[catalog].dict["Metadata"] = .ref(from.add(PdfEntry(object: .dict(["Type": .name("Metadata"), "Subtype": .name("XML")]), stream: Data("<x>about it</x>".utf8))))
    let was = whole(from), locked = try sealed(from, "s3cret !"), read = try PdfRaw(locked, password: "s3cret !")
    check("all is there, and the same", try whole(read) == was)
    let text = String(data: try Data(contentsOf: locked), encoding: .isoLatin1)!
    for word in ["one", "https", "Mira", "about it", "attached", "%PrintJet", "PrintJetPages"] { check("can't be read in the file: \(word)", !text.contains(word)) }
    check("a wrong password", ["", "s3cret", "S3cret !", "s3cret ! "].allSatisfy { isOdd(locked, $0) })
    check("without saying one", (try? PdfRaw(locked)) == nil)
    let other = try sealed(read, "another"), free = root.appendingPathComponent("free.pdf")
    check("another password", try whole(try PdfRaw(other, password: "another")) == was)
    check("the old one is out", isOdd(other, "s3cret !"))
    try PdfRaw(other, password: "another").write(to: free)
    check("and off again", try whole(try PdfRaw(free)) == was)
    check("the table says nothing of a lock then", try PdfRaw(free).trailer["Encrypt"] == nil)
    same("it has got a mark of its own", read.trailer["ID"]?.array?.count, 2)
    check("which stays", try PdfRaw(free).trailer["ID"] == read.trailer["ID"])
    let long = String(repeating: "x", count: 127), cut = try sealed(from, long + "tail")
    check("127 bytes count", !isOdd(cut, long) && !isOdd(cut, long + "other") && isOdd(cut, String(long.dropLast())))
    let looks = try sealed(from, "\u{FB01}n\u{AD} e\u{301}\u{A0}\u{2168}")
    check("letters that look the same", !isOdd(looks, "fin \u{E9} IX"))

    // A signature itself is never locked, what is said about it is.
    let seal = try PdfSeal("x"), mark = PdfObject.hex(Data([1, 2, 3])), reason = PdfObject.hex(Data("agreed".utf8))
    let signed = PdfEntry(object: .dict(["ByteRange": .array([.int(0)]), "Contents": mark, "Reason": reason])), closed = try signed.object.texts(seal.close)
    check("a signature stays as it is", closed.dict?["Contents"] == mark && closed.dict?["Reason"] != reason)
    check("and is read like that", try PdfUnlock(seal.dict, id: Data(), "x").open(PdfEntry(object: closed), 1, 0).object == signed.object)

    let cut16 = try seal.close(Data(count: 16)).dropLast(16)
    check("one that was cut off isn't taken for whole", (try? PdfUnlock(seal.dict, id: Data(), "x").open(PdfEntry(object: .dict([:]), stream: Data(cut16)), 1, 0)) == nil)

    // Taken from what was locked, for the tools that change pages.
    same("pages taken out of it", words(try bound(PdfBinder.take([2, 0], from: read))).count, 2)

    // Damaged in many places, or cut off: it is read or not, but nothing stops or hangs.
    let bytes = try Data(contentsOf: locked), start = text.range(of: "/CF")!.lowerBound.utf16Offset(in: text)
    var bad: [String] = []
    for i in 0..<40 {
        var d = bytes
        // Half of them where it says how it is locked.
        let at = i % 2 == 0 ? start + i * 23 : (i * 7919) % d.count
        for j in 0..<3 where at + j < d.count { d[at + j] = UInt8((i * 31 + j * 7) & 255) }
        if i % 10 == 9 { d = Data(d.prefix(d.count * i / 45)) + d.suffix(60) }
        let file = root.appendingPathComponent("bad-\(i).pdf")
        try d.write(to: file)
        let end = try survives(file)
        if end != "yes" { bad.append("\(i) \(end)") }
    }
    check("damaged ones: \(bad)", bad.isEmpty)

    // What other programs locked (locks.py), and one of ours for them.
    if CommandLine.arguments.count == 2 {
        let dir = URL(fileURLWithPath: CommandLine.arguments[1], isDirectory: true)
        let theirs = try FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: nil).filter { $0.lastPathComponent.hasPrefix("their-") }.sorted { $0.path < $1.path }
        for file in theirs {
            let name = file.lastPathComponent, accents = name.contains("accents")
            for word in accents ? ["\u{FC}ser", "\u{F6}wner"] : ["user", "owner"] {
                do {
                    let p = try PdfRaw(file, password: word)
                    same("\(name), \(word): its pages", words(p), ["first", "second"])
                    same("\(name), \(word): its title", p.trailer["Info"].flatMap { p[$0].dict["Title"]?.text }, "\u{DC}ber (alles) \u{6F22}\u{5B57}")
                    check("\(name), \(word): its attached file and what is said about it", all(p).contains("made-up contents") && all(p).contains("xmpmeta"))
                    let again = try PdfRaw(sealed(p, "anew"), password: "anew")
                    check("\(name), \(word): locked anew", try whole(again) == whole(p))
                } catch { check("\(name), \(word): \(error)", false) }
            }
            check("\(name), a wrong password", isOdd(file, "usher") && isOdd(file, ""))
        }
        check("other programs' files: \(theirs.count)", theirs.count > 8)
        same("one that anyone may open, but not change", words(try PdfRaw(dir.appendingPathComponent("rights.pdf"), password: "")), ["first", "second"])
        let plain = try PdfRaw(dir.appendingPathComponent("plain.pdf"))
        for (name, word) in [("abc", "s3cret !"), ("accents", "\u{FC}\u{6F22}\u{5B57}"), ("long", long + "tail")] { try plain.write(to: dir.appendingPathComponent("our-\(name).pdf"), seal: PdfSeal(word)) }
    }
}

/// Packed as in older PDFs: [early] is 1 if codes grow a bit sooner than they must.
func lzw(_ data: Data, early: Int) -> Data {
    var out = Data(), held = 0, bits = 0, known: [Int: Int] = [:], last: Int?
    func put(_ code: Int) {
        let next = 257 + known.count + early
        let width = next >= 2048 ? 12 : next >= 1024 ? 11 : next >= 512 ? 10 : 9
        held = held << width | code
        bits += width
        while bits >= 8 {
            bits -= 8
            out.append(UInt8(held >> bits & 255))
        }
        held &= 1 << bits - 1
    }
    put(256)
    for byte in data.map(Int.init) {
        guard let before = last else { last = byte; continue }
        if let there = known[before << 8 | byte] { last = there; continue }
        put(before)
        known[before << 8 | byte] = 258 + known.count
        if known.count == 3837 {
            put(256)
            known = [:]
        }
        last = byte
    }
    if let last { put(last); known[-1] = 0 }
    put(257)
    out.append(UInt8(held << (8 - bits) & 255))
    return out
}

// The older ways to pack what a page draws.
do {
    same("the example in the PDF's own description", PdfPacking.unpack(Data([0x80, 0x0B, 0x60, 0x50, 0x22, 0x0C, 0x0C, 0x85, 0x01]), "LZWDecode", [:]).map([UInt8].init), [45, 45, 45, 45, 45, 65, 45, 45, 45, 66])
    var seed = 7
    // Enough of it that the codes grow to 12 bits, and begin anew.
    let long = Data((0..<60_000).map { i -> UInt8 in
        seed = (seed * 1103 + 12345) % 65536
        return UInt8(i % 3 == 0 ? 65 : 97 + seed / 64 % 20)
    })
    for early in [0, 1] { check("long, early \(early)", PdfPacking.unpack(lzw(long, early: early), "LZWDecode", early == 1 ? [:] : ["EarlyChange": .int(0)]) == long) }
    check("a code that nothing stands for", PdfPacking.unpack(Data([0x80, 0x7F, 0xFF]), "LZWDecode", [:]) == nil)
    same("runs", PdfPacking.unpack(Data([2, 97, 98, 99, 254, 120, 128, 7]), "RunLengthDecode", [:]).map { String(decoding: $0, as: UTF8.self) }, "abcxxx")
    check("runs that break off", PdfPacking.unpack(Data([9, 97]), "RunLengthDecode", [:]) == nil)

    // A page that is packed like this can go on another paper, and get one.
    func page(_ filter: String, _ body: Data) -> URL { made([latin("<< /Type /Catalog /Pages 2 0 R >>"), latin("<< /Type /Pages /Kids [3 0 R] /Count 1 >>"), latin("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 50 50] /Contents 4 0 R >>"), stream("/Filter /\(filter)", body)]) }
    let plan = PagePlan(page: 0, paper: PdfSize(width: 100, height: 100), fit: true), text = latin("(old) Tj")
    let old = try PdfRaw(page("LZWDecode", lzw(text, early: 1)))
    let put = try bound(PdfBinder.bind([old], [plan], .first))
    same("on another paper", put.place(put.pages()[0].dict).shown, PdfSize(width: 100, height: 100))
    let new = try PdfBinder.bind([old], [PagePlan(page: 0)], .first)
    new.dress(new.pages()[0].number, note: "{}", paper: .plain(1, 0.5, 0), words: nil)
    check("with a colour behind it", try all(bound(new)).contains("1 0.50000 0 rg"))
    // One that can't be read mustn't stay as it is without a word.
    let unheard = try PdfRaw(page("Unheard", text)), to = root.appendingPathComponent("unheard.pdf")
    func odd(_ work: () throws -> Void) -> Bool { do { try work(); return false } catch { return error is OddPdf } }
    check("no other paper for a page that can't be read", odd { try PdfBinder.bind([unheard], [plan], .first).write(to: to) })
    check("no colour either", odd {
        let new = try PdfBinder.bind([unheard], [PagePlan(page: 0)], .first)
        new.dress(new.pages()[0].number, note: "{}", paper: .plain(1, 0.5, 0), words: nil)
        try new.write(to: to)
    })
    check("but it can be moved", !odd { try PdfBinder.bind([unheard], [PagePlan(page: 0, turn: 90)], .first).write(to: to) })
}

// Files that aren't as they should be.
do {
    let wrong = root.appendingPathComponent("wrong.pdf")
    var text = try Data(contentsOf: picturePage())
    text.replaceSubrange(text.range(of: latin("/Length 800"))!, with: latin("/Length 795"))
    try text.write(to: wrong)
    same("a stream's length counted wrongly", try PdfRaw(wrong)[5].stream?.count, 800)
    func odd(_ file: URL) -> Bool { do { _ = try PdfRaw(file); return false } catch { return error is OddPdf } }
    check("a password", odd(picturePage(trailer: "/Encrypt 6 0 R")))
    try Data("no PDF at all, only text that is long enough to be looked at, and that says startxref 5, and then more".utf8).write(to: wrong)
    check("no PDF", odd(wrong))
    // PdfFile.raw has PDFKit write such a file anew; as it is, a page would be empty, or missing.
    check("a page's text isn't where the table says", odd(textPages(wrong: 5)))
    check("a page isn't", odd(textPages(wrong: 6)))
    check("what nothing leads to doesn't matter", !odd(textPages(more: [latin("(nobody)")], wrong: 10)))
}

/// Three pages, "page 1" to "page 3", as the objects 4, 6 and 8, each followed by its text.
func textPages(kids: String = "4 0 R 6 0 R 8 0 R", count: Int = 3, catalog: String = "", page: String = "", length: String? = nil, more: [Data] = [], wrong: Int? = nil, start: String? = nil) -> URL {
    let pages = (0..<3).flatMap { i -> [Data] in
        let text = latin("BT /F 20 Tf 40 200 Td (page \(i + 1)) Tj ET")
        return [latin("<< /Type /Page /Parent 2 0 R /Contents \(5 + 2 * i) 0 R \(page) >>"), latin("<< /Length \(i == 0 ? length ?? "\(text.count)" : "\(text.count)") >>\nstream\n") + text + latin("\nendstream")]
    }
    return made([
        latin("<< /Type /Catalog /Pages 2 0 R \(catalog) >>"), latin("<< /Type /Pages /Count \(count) /Kids [\(kids)] /MediaBox [0 0 300 300] /Resources << /Font << /F 3 0 R >> >> >>"),
        latin("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>"),
    ] + pages + more, wrong: wrong, start: start)
}

/// One page whose object is packed into object 5, with a table that is packed, too. [table]: what stands for the rows.
func bundledPage(_ bundle: String = "/N 1 /First 4", number: Int = 3, at: Int = 0, widths: String = "[1 4 2]", index: String = "[0 7]") -> URL {
    var out = latin("%PDF-1.5\n"), places: [Int: Int] = [:]
    func add(_ n: Int, _ body: Data) {
        places[n] = out.count
        out.append(latin("\(n) 0 obj\n") + body + latin("\nendobj\n"))
    }
    add(1, latin("<< /Type /Catalog /Pages 2 0 R >>"))
    add(2, latin("<< /Type /Pages /Count 1 /Kids [3 0 R] /MediaBox [0 0 300 300] /Resources << >> >>"))
    add(4, stream("", latin("(bundled) Tj")))
    add(5, stream("/Type /ObjStm \(bundle)", latin("\(number) 0 << /Type /Page /Parent 2 0 R /Contents 4 0 R >>")))
    let start = out.count
    func row(_ kind: UInt8, _ a: Int, _ b: Int) -> Data { Data([kind] + [24, 16, 8, 0].map { UInt8(a >> $0 & 255) } + [UInt8(b >> 8), UInt8(b & 255)]) }
    let rows = row(0, 0, 65535) + row(1, places[1]!, 0) + row(1, places[2]!, 0) + row(2, 5, at) + row(1, places[4]!, 0) + row(1, places[5]!, 0) + row(1, start, 0)
    add(6, stream("/Type /XRef /Size 7 /W \(widths) /Index \(index) /Root 1 0 R", rows))
    out.append(latin("startxref\n\(start)\n%%EOF\n"))
    let url = root.appendingPathComponent(UUID().uuidString + ".pdf")
    try! out.write(to: url)
    return url
}

do {
    same("a page in a bundle", words(try PdfRaw(bundledPage())), ["bundled"])
    same("the table counts wrongly in the bundle", words(try PdfRaw(bundledPage(at: 9))), ["bundled"])
    check("it isn't in the bundle", { do { _ = try PdfRaw(bundledPage(number: 9)); return false } catch { return error is OddPdf } }())
    same("a page that stands there twice is two pages", words(try bound(PdfBinder.join([PdfRaw(textPages(kids: "4 0 R 4 0 R 6 0 R 8 0 R", count: 4))]))), ["page 1", "page 1", "page 2", "page 3"])
    same("and the third is the second", words(try bound(PdfBinder.take([2], from: PdfRaw(textPages(kids: "4 0 R 4 0 R 6 0 R 8 0 R", count: 4))))), ["page 2"])
    same("a list of pages that leads back to itself", try PdfRaw(textPages(kids: "4 0 R 2 0 R 6 0 R")).pages().map(\.number), [4, 6])

    // A table for older readers, which calls object 6 free, and the rest of it in object 8: there it is.
    do {
        let url = made([
            latin("<< /Type /Catalog /Pages 2 0 R >>"), latin("<< /Type /Pages /Count 1 /Kids [3 0 R] /MediaBox [0 0 300 300] >>"), latin("<< /Type /Page /Parent 2 0 R /Contents 4 0 R /Annots [6 0 R] >>"),
            stream("", latin("(hybrid) Tj")), stream("/Type /ObjStm /N 1 /First 4", latin("6 0 << /Type /Annot /Subtype /Link /Rect [0 0 9 9] /A << /S /URI /URI (https://example.com) >> >>")),
        ])
        var out = latin(String(decoding: try Data(contentsOf: url), as: UTF8.self).components(separatedBy: "xref\n0 6")[0])
        let table = String(decoding: try Data(contentsOf: url), as: UTF8.self).components(separatedBy: "xref\n0 6\n")[1].components(separatedBy: "trailer")[0], hidden = out.count
        out.append(latin("8 0 obj\n") + stream("/Type /XRef /Size 9 /W [1 1 1] /Index [6 1] /Root 1 0 R", Data([2, 5, 0])) + latin("\nendobj\n"))
        let start = out.count
        out.append(latin("xref\n0 7\n\(table)0000000000 00000 f \ntrailer\n<< /Size 9 /Root 1 0 R /XRefStm \(hidden) >>\nstartxref\n\(start)\n%%EOF\n"))
        try out.write(to: url)
        same("what a table for older readers leaves out", links(try PdfRaw(url), 0), ["https://example.com"])
    }

    // Built or damaged so that a careless program ends, or never does.
    let digits = String(repeating: "9", count: 25), deep = (0..<3000).map { latin("<< /Type /Pages /Count 1 /Kids [\($0 + 11) 0 R] >>") }
    for (what, file) in [
        ("a place with 25 digits", textPages(start: digits)), ("a turn with 25 digits", textPages(page: "/Rotate \(digits)")), ("a box with 25 digits", textPages(page: "/MediaBox [0 0 \(digits) \(digits)] /CropBox [0 0 \(digits) \(digits)]")),
        ("a stream longer than anything", textPages(length: "\(Int.max)")), ("a stream that has its own length", textPages(length: "5 0 R")),
        ("a bundle of less than nothing", bundledPage("/N -1 /First 4")), ("a bundle that begins before it begins", bundledPage("/N 1 /First -9")),
        ("numbers up to the last there is", bundledPage(index: "[\(Int.max) 7]")), ("rows without width", bundledPage(widths: "[0 0 0]", index: "[0 2000000000]")),
        ("pages 3000 deep", textPages(kids: "10 0 R", count: 1, more: deep + [latin("<< /Type /Page /Parent 2 0 R >>")])),
        ("fields 3000 deep", textPages(catalog: "/AcroForm << /Fields [10 0 R] >>", more: deep + [latin("<< /FT /Tx >>")])),
        ("a picture larger than any", picturePage(content: "/Fm Do", more: [stream("/Type /XObject /Subtype /Image /Width \(Int.max) /Height 2 /BitsPerComponent 8 /ColorSpace /DeviceGray", latin("xx"))])),
        ("an object with a number no PDF can have", made([latin("<< /Type /Catalog /Pages 2 0 R >>"), latin("<< /Type /Pages /Count 1 /Kids [3 0 R] >>"), latin("<< /Type /Page /Parent 2 0 R /Contents 900000005 0 R >>"), stream("", latin("(far) Tj"))], last: 900_000_005)),
    ] { same(what, try survives(file), "yes") }
}

// What it will come to, as on Android.
do {
    same("a scan", CompressLevel.optimal.estimate(1_000_000, pages: 3, scan: true), 183_600)
    same("light pages", CompressLevel.optimal.estimate(40_000, pages: 1, scan: false), 34_400)
    same("heavy pages", CompressLevel.high.estimate(5_000_000, pages: 2, scan: false), 1_600_000)
}

print("\(passed) passed, \(failed) failed")
exit(failed == 0 ? 0 : 1)
