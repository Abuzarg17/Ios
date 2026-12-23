import Foundation

// What Edit PDF writes into a PDF and takes out of it, read by PrintJet and, where they are installed, by
// pdftotext and pdftoppm, which know nothing of PrintJet.

/// Where the PDFs are kept to be looked at with other programs, if that was asked for.
let keep = CommandLine.arguments.firstIndex(of: "--keep").flatMap { CommandLine.arguments.dropFirst($0 + 1).first }.map { URL(fileURLWithPath: $0, isDirectory: true) }
let folder = FileManager.default.temporaryDirectory.appendingPathComponent("edit-checks-\(UUID().uuidString)", isDirectory: true)

func latin(_ s: String) -> Data { s.data(using: .isoLatin1)! }

/// A PDF of these objects, the first one its root, with the table that says where each begins.
func made(_ objects: [Data], trailer: String = "") -> PdfRaw {
    var out = latin("%PDF-1.4\n"), places: [Int] = []
    for (i, o) in objects.enumerated() {
        places.append(out.count)
        out.append(latin("\(i + 1) 0 obj\n") + o + latin("\nendobj\n"))
    }
    let table = out.count
    out.append(latin("xref\n0 \(objects.count + 1)\n0000000000 65535 f \n" + places.map { String(repeating: "0", count: 10 - String($0).count) + "\($0) 00000 n \n" }.joined()))
    out.append(latin("trailer\n<< /Size \(objects.count + 1) /Root 1 0 R \(trailer) >>\nstartxref\n\(table)\n%%EOF\n"))
    return try! PdfRaw(out)
}

func stream(_ dict: String, _ body: String) -> Data { latin("<< \(dict) /Length \(body.utf8.count) >>\nstream\n\(body)\nendstream") }

func say(_ text: String, _ x: Int, _ y: Int, _ size: Int = 14) -> String { "BT /F1 \(size) Tf \(x) \(y) Td (\(text)) Tj ET\n" }

let helvetica = latin("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>")

/// Written to a file and read again.
func written(_ pdf: PdfRaw, _ name: String) throws -> (file: URL, pdf: PdfRaw) {
    let file = (keep ?? folder).appendingPathComponent(name + ".pdf")
    try pdf.write(to: file)
    return (file, try PdfRaw(file))
}

/// Every byte of the file, and every stream in it unpacked, and every text in it in plain letters.
func everything(_ file: URL) throws -> String {
    var out = try Data(contentsOf: file)
    let pdf = try PdfRaw(file)
    func texts(_ o: PdfObject) {
        switch o {
        case .string: if let s = o.text { out.append(Data(s.utf8)) }
        case .array(let a): a.forEach(texts)
        case .dict(let d): d.values.forEach(texts)
        default: break
        }
    }
    for n in pdf.used() {
        out.append(10)
        texts(pdf[n].object)
        if let body = pdf.decoded(pdf[n]) { out.append(body) }
    }
    return String(data: out, encoding: .isoLatin1)!
}

/// What another program says about [file]; nil if it isn't installed.
func other(_ program: String, _ options: [String], _ file: URL, _ more: [String] = []) -> Data? {
    guard let path = ["/usr/bin", "/usr/local/bin", "/opt/homebrew/bin"].map({ "\($0)/\(program)" }).first(where: FileManager.default.isExecutableFile) else { return nil }
    let p = Process(), pipe = Pipe()
    p.executableURL = URL(fileURLWithPath: path)
    p.arguments = options + [file.path] + more
    p.standardOutput = pipe
    p.standardError = FileHandle.nullDevice
    guard (try? p.run()) != nil else { return nil }
    let out = pipe.fileHandleForReading.readDataToEndOfFile()
    p.waitUntilExit()
    same("\(program) reads \(file.lastPathComponent)", p.terminationStatus, 0)
    return out
}

func text(_ file: URL) -> [String]? {
    other("pdftotext", ["-layout"], file, ["-"]).map { String(decoding: $0, as: UTF8.self).split(whereSeparator: \.isNewline).map { $0.trimmingCharacters(in: .whitespaces.union(.controlCharacters)) }.filter { !$0.isEmpty } }
}

/// A page as pdftoppm draws it, one dot for each point.
struct Drawn {
    var width = 0, height = 0
    var dots: [UInt8] = []

    init?(_ file: URL, _ page: Int) {
        guard let d = other("pdftoppm", ["-r", "72", "-cropbox", "-f", "\(page + 1)", "-l", "\(page + 1)"], file), d.count > 20 else { return nil }
        // "P6", width, height, 255, then red, green and blue.
        let bytes = [UInt8](d)
        var at = 0, words: [String] = []
        while words.count < 4 {
            let end = bytes[at...].firstIndex { $0 == 10 || $0 == 32 }!
            words.append(String(decoding: bytes[at..<end], as: UTF8.self))
            at = end + 1
        }
        (width, height, dots) = (Int(words[1])!, Int(words[2])!, Array(bytes[at...]))
    }

    func dot(_ x: Int, _ y: Int) -> [UInt8] { Array(dots[((y * width + x) * 3)..<((y * width + x) * 3 + 3)]) }

    /// The box around the red dots: left, top, right, bottom.
    var red: [Int] {
        var b = [width, height, 0, 0]
        for y in 0..<height { for x in 0..<width where dot(x, y)[0] > 200 && dot(x, y)[1] < 90 && dot(x, y)[2] < 90 { b = [min(b[0], x), min(b[1], y), max(b[2], x + 1), max(b[3], y + 1)] } }
        return b
    }

    func dark(_ x: Range<Int>, _ y: Range<Int>) -> Int { y.reduce(0) { n, y in n + x.filter { dot($0, y)[1] < 100 }.count } }
}

func near(_ what: String, _ got: [Int], _ want: [Int], line: Int = #line) { check("\(what): got \(got), want \(want)", zip(got, want).allSatisfy { abs($0 - $1) <= 2 }, line: line) }

/// A drawing as Core Graphics makes them: a page as large as the one it is for, its left lower corner at 0.
func sheets(_ all: [(w: Int, h: Int, content: String)]) -> PdfRaw {
    let n = all.count
    return made([latin("<< /Type /Catalog /Pages 2 0 R >>"), latin("<< /Type /Pages /Count \(n) /Kids [\((0..<n).map { "\(4 + $0 * 2) 0 R" }.joined(separator: " "))] >>"), helvetica]
        + all.enumerated().flatMap { i, one in [latin("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 \(one.w) \(one.h)] /Contents \(5 + i * 2) 0 R /Resources << /Font << /F1 3 0 R >> >> >>"), stream("", one.content)] })
}

func pages() throws {
    for one in [folder, keep].compactMap({ $0 }) { try FileManager.default.createDirectory(at: one, withIntermediateDirectories: true) }
    defer { try? FileManager.default.removeItem(at: folder) }

    // Objects land where they were put, whatever way the page is stored.
    do {
        let turns = [0, 90, 180, 270]
        let from = made([latin("<< /Type /Catalog /Pages 2 0 R >>"), latin("<< /Type /Pages /Count 4 /Kids [3 0 R 4 0 R 5 0 R 6 0 R] /MediaBox [0 0 700 900] /CropBox [50 70 450 670] >>")]
            // Its own drawing leaves a changed state behind.
            + turns.map { latin("<< /Type /Page /Parent 2 0 R /Contents 7 0 R /Rotate \($0) >>") } + [stream("", "3 0 0 3 40 40 cm")])
        let out = try EditPdf(from)
        try out.draw(sheets(turns.map { turn in
            let (w, h) = turn % 180 == 0 ? (400, 600) : (600, 400)
            return (w, h, "1 0 0 rg 60 \(h - 170) 80 40 re f 0 g \(say("Page number \(turn)", 60, h - 300))")
        }), on: [0, 1, 2, 3])
        let (file, pdf) = try written(out.pdf, "placed")
        for (n, turn) in turns.enumerated() {
            let own = pdf.pages()[n].dict, place = pdf.place(own)
            same("the size of a page turned by \(turn) stays", place.shown, PdfSize(width: turn % 180 == 0 ? 400 : 600, height: turn % 180 == 0 ? 600 : 400))
            same("a drawing on it turns with it", pdf.content(own).map { String(decoding: $0, as: UTF8.self).contains(place.fromShown.words) }, true)
            if let drawn = Drawn(file, n) { near("where pdftoppm draws it on page \(n + 1)", drawn.red, [60, 130, 140, 170]) }
        }
        if let read = text(file) { same("text runs the right way", read, turns.map { "Page number \($0)" }) }
        near("there and back", { let p = PdfPlace(box: PdfBox(x0: 5, y0: 7, x1: 105, y1: 207), turn: 90), q = p.fromScreen.inverse(p.fromScreen(12, 34).x, p.fromScreen(12, 34).y); return CGPoint(x: q.x, y: q.y) }(), p(12, 34))
    }

    try hidden()
    try fields()
    try leftAlone()
    try leaks()
    commands()
    try content()
}

/// Two pages that both list all drawings, as some programs write it, and have them from their folder. What is secret is
/// on the first: in its text, in a drawing, a field, its bookmark, a link, a comment, what the file says of itself, a file in it.
func secret() -> PdfRaw {
    made([
        latin("<< /Type /Catalog /Pages 2 0 R /Outlines 14 0 R /AcroForm << /Fields [8 0 R 9 0 R 20 0 R] /DR << /Font << /Helv 5 0 R >> >> /XFA (SECRETXFA) /CO [8 0 R] >> /StructTreeRoot 17 0 R /MarkInfo << /Marked true >> /Metadata 18 0 R /Lang (en) /Names << /EmbeddedFiles << /Names [(a) << /Type /Filespec /F (a.txt) /EF << /F 19 0 R >> >>] >> >> >>"),
        latin("<< /Type /Pages /Count 2 /Kids [3 0 R 4 0 R] /MediaBox [0 0 400 500] /Resources << /Font << /F1 5 0 R >> /XObject << /X1 6 0 R /X2 7 0 R >> >> >>"),
        latin("<< /Type /Page /Parent 2 0 R /Contents 10 0 R /Annots [8 0 R 12 0 R 13 0 R 21 0 R 22 0 R 23 0 R] /StructParents 0 /Tabs /S /PieceInfo << /App << /Private (SECRETPIECE) >> >> /Metadata 18 0 R >>"),
        latin("<< /Type /Page /Parent 2 0 R /Contents 11 0 R /Annots [9 0 R 24 0 R] /StructParents 1 >>"),
        helvetica,
        stream("/Type /XObject /Subtype /Form /BBox [0 0 400 500] /Resources << /Font << /F1 5 0 R >> /XObject << /X3 25 0 R >> >>", say("SECRETFORM", 50, 300) + "/X3 Do"),
        stream("/Type /XObject /Subtype /Form /BBox [0 0 400 500]", say("In both", 50, 350)),
        latin("<< /Type /Annot /Subtype /Widget /FT /Tx /T (one) /V (SECRETFIELD) /DA (/Helv 12 Tf 0 g) /Rect [50 200 200 220] /AP << /N 16 0 R >> >>"),
        latin("<< /Type /Annot /Subtype /Widget /FT /Tx /T (two) /V (kept value) /DA (/Helv 12 Tf 0 g) /Rect [50 200 200 220] >>"),
        stream("", say("SECRETWORD here", 50, 400) + say("Public heading", 50, 460) + "/X1 Do /X2 Do"), stream("", say("Second page", 50, 400) + "/X2 Do"),
        latin("<< /Type /Annot /Subtype /Link /Rect [50 395 150 415] /A << /S /URI /URI (https://secret.example/SECRETLINK) >> >>"),
        latin("<< /Type /Annot /Subtype /Link /Rect [50 455 150 475] /A << /S /URI /URI (https://open.example/link) >> /Contents (SECRETTIP) >>"),
        latin("<< /Type /Outlines /First 15 0 R /Last 26 0 R /Count 2 >>"), latin("<< /Title (SECRETTITLE) /Parent 14 0 R /Next 26 0 R /Dest [3 0 R /Fit] >>"),
        stream("/Type /XObject /Subtype /Form /BBox [0 0 150 20] /Resources << /Font << /F1 5 0 R >> >>", say("SECRETFIELD", 2, 5, 12)),
        latin("<< /Type /StructTreeRoot /K << /S /P /ActualText (SECRETTREE) /Pg 3 0 R >> >>"), stream("/Type /Metadata /Subtype /XML", "<x>SECRETMETA</x>"), stream("/Type /EmbeddedFile", "SECRETFILE"),
        // A field with a box on either page: the second shows what is in it as well.
        latin("<< /FT /Tx /T (both) /V (in both) /DA (/Helv 12 Tf 0 g) /Kids [21 0 R 24 0 R] >>"), latin("<< /Type /Annot /Subtype /Widget /Parent 20 0 R /Rect [50 100 200 120] >>"),
        latin("<< /Type /Annot /Subtype /Text /Rect [300 300 320 320] /Contents (SECRETCOMMENT) /Popup 23 0 R >>"), latin("<< /Type /Annot /Subtype /Popup /Parent 22 0 R /Rect [320 300 400 400] >>"),
        latin("<< /Type /Annot /Subtype /Widget /Parent 20 0 R /Rect [50 100 200 120] >>"), stream("/Type /XObject /Subtype /Form /BBox [0 0 400 500]", say("SECRETINNER", 50, 280)),
        latin("<< /Title (Two) /Parent 14 0 R /Prev 15 0 R /Dest [4 0 R /Fit] >>"),
    ], trailer: "/Info << /Title (SECRETINFO) >>")
}

func hidden() throws {
    let before = try written(secret(), "secret")
    let all = try everything(before.file), names = ["WORD", "FORM", "FIELD", "TITLE", "LINK", "TREE", "META", "FILE", "XFA", "PIECE", "TIP", "COMMENT", "INNER", "INFO"].map { "SECRET" + $0 }
    for s in names { check("\(s) is there at first", all.contains(s)) }

    /// The first page as a picture: grey with a black bar, and nothing to read.
    var dots = Data(repeating: 220, count: 400 * 500)
    for y in 84..<108 { for x in 40..<200 { dots[y * 400 + x] = 0 } }
    let out = try EditPdf(before.pdf)
    try out.replace([EditCovered(page: 0, picture: PdfPicture(data: dots, isJpeg: false, width: 400, height: 500, parts: 1), covers: [CGRect(x: 40, y: 84, width: 160, height: 24), CGRect(x: 40, y: 275, width: 170, height: 30)])])
    // What stands above is text as on any page.
    try out.draw(sheets([(400, 500, "1 1 1 rg " + say("On top", 60, 400))]), on: [0])
    let (file, pdf) = try written(out.pdf, "hidden")
    let left = try everything(file)
    for s in names + ["SECRET", "Public heading"] { check("\(s) is nowhere in the file", !left.contains(s)) }
    for s in ["Second page", "kept value", "in both", "In both", "Two", "https://open.example/link", "Page 1", "On top"] { check("\(s) is still there", left.contains(s)) }
    same("as large as before", pdf.pages().map { pdf.place($0.dict).shown }, [PdfSize(width: 400, height: 500), PdfSize(width: 400, height: 500)])
    let form = pdf.root["AcroForm"].map { pdf[$0].dict } ?? [:]
    same("the fields of the other page stay", pdf.list(form["Fields"]).map { pdf[$0].dict["T"]?.text ?? "" }, ["two", "both"])
    same("one of two boxes", pdf.list(form["Fields"]).last.map { pdf.list(pdf[$0].dict["Kids"]).count }, 1)
    same("of the page's comments only a link is left", pdf.list(pdf.pages()[0].dict["Annots"]).map { pdf[$0].dict["Subtype"]?.name }, ["Link"])
    check("nothing leads to another page's drawings", !pdf.used().contains { pdf[$0].dict["StructParents"] != nil })
    if let read = text(file) {
        check("pdftotext finds nothing of it", !read.joined().contains("SECRET") && !read.joined().contains("Public"))
        same("but the rest", read.sorted(), ["In both", "On top", "Second page", "in both", "kept value"].sorted())
        check("and it did find it before", text(before.file)!.joined().contains("SECRETWORD"))
    }
    if let drawn = Drawn(file, 0) {
        same("the picture stands upright", drawn.dot(45, 90), [0, 0, 0])
        same("and is as large as the page", [drawn.dot(1, 1), drawn.dot(398, 498)], [[220, 220, 220], [220, 220, 220]])
    }

    // A page that is turned and cut.
    let turned = made([latin("<< /Type /Catalog /Pages 2 0 R >>"), latin("<< /Type /Pages /Count 1 /Kids [3 0 R] >>"), latin("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 700 900] /CropBox [50 70 450 670] /Rotate 90 /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>"), stream("", say("OUTSIDE", 60, 800)), helvetica])
    var wide = Data(repeating: 255, count: 600 * 400 * 3)
    for y in 130..<170 { for x in 60..<140 { for (i, c) in [UInt8(255), 0, 0].enumerated() { wide[(y * 600 + x) * 3 + i] = c } } }
    let flat = try EditPdf(turned)
    try flat.replace([EditCovered(page: 0, picture: PdfPicture(data: wide, isJpeg: false, width: 600, height: 400, parts: 3), covers: [])])
    let (sideways, _) = try written(flat.pdf, "hidden-turned")
    check("what was cut off a page is gone, too", try !everything(sideways).contains("OUTSIDE"))
    if let drawn = Drawn(sideways, 0) { near("its picture lies as it was seen", drawn.red, [60, 130, 140, 170]) }

    // An ID card with its number covered is still printed at its real size.
    let card = made([latin("<< /Type /Catalog /Pages 2 0 R /PrintJetRealSize true /PrintJetRealSizePages 1 /Metadata 4 0 R >>"), latin("<< /Type /Pages /Count 1 /Kids [3 0 R] /MediaBox [0 0 9 9] >>"), latin("<< /Type /Page /Parent 2 0 R >>"), stream("", "SECRET")])
    let covered = try EditPdf(card)
    try covered.replace([EditCovered(page: 0, picture: PdfPicture(data: Data([0]), isJpeg: false, width: 1, height: 1, parts: 1), covers: [])])
    same("a card's real size stays", [covered.pdf.root[RealSize.mark], covered.pdf.root[RealSize.pages], covered.pdf.root["Metadata"]], [.bool(true), .int(1), nil])

    // A page whose drawings can't be read: better no file than one with something in it.
    let odd = made([latin("<< /Type /Catalog /Pages 2 0 R >>"), latin("<< /Type /Pages /Count 2 /Kids [3 0 R 4 0 R] /MediaBox [0 0 9 9] /Resources << /XObject << /X1 5 0 R >> >> >>"), latin("<< /Type /Page /Parent 2 0 R >>"), latin("<< /Type /Page /Parent 2 0 R /Contents 6 0 R >>"), stream("/Subtype /Form /BBox [0 0 9 9]", "SECRET"), stream("/Filter /Unknown", "x")])
    var stopped = false
    do { try EditPdf(odd).replace([EditCovered(page: 0, picture: PdfPicture(data: Data([0]), isJpeg: false, width: 1, height: 1, parts: 1), covers: [])]) } catch { stopped = true }
    check("it says so and stops", stopped)
    check("files in a PDF are found", EditPdf.hasAttachments(secret()) && !EditPdf.hasAttachments(turned))
}

func fields() throws {
    let from = made([
        latin("<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [6 0 R 7 0 R 8 0 R 9 0 R 13 0 R] /DR << /Font << /Helv 5 0 R >> >> >> >>"), latin("<< /Type /Pages /Count 2 /Kids [3 0 R 4 0 R] /MediaBox [0 0 400 500] >>"),
        latin("<< /Type /Page /Parent 2 0 R /Annots [6 0 R 7 0 R 8 0 R 11 0 R 13 0 R] /Rotate 90 >>"), latin("<< /Type /Page /Parent 2 0 R /Annots [9 0 R] /Contents 12 0 R /Resources << /Font << /F1 5 0 R >> >> >>"), helvetica,
        latin("<< /Type /Annot /Subtype /Widget /FT /Tx /T (Name) /V (Robin Example) /Rect [100 100 120 250] /AP << /N 10 0 R >> >>"),
        latin("<< /Type /Annot /Subtype /Widget /FT /Tx /T (Town) /V (Newtown) /Rect [300 100 320 250] >>"),
        latin("<< /Type /Annot /Subtype /Widget /FT /Tx /T (Bare) /V (No looks) /DA (/Helv 9 Tf 1 0 0 rg) /Rect [150 100 170 250] >>"),
        latin("<< /Type /Annot /Subtype /Widget /FT /Tx /T (Next) /V (Other page) /Rect [100 100 250 120] >>"),
        // Twice as large as its place, and turned.
        stream("/Type /XObject /Subtype /Form /BBox [0 0 300 40] /Matrix [0 1 -1 0 0 0] /Resources << /Font << /F1 5 0 R >> >>", say("Filled Name", 4, 10, 24) + "1 0 0 rg 280 0 20 40 re f"),
        latin("<< /Type /Annot /Subtype /Link /Rect [100 100 120 250] /A << /S /URI /URI (https://example.org) >> >>"), stream("", say("Untouched", 50, 300)),
        latin("<< /Type /Annot /Subtype /Widget /FT /Tx /Ff 8192 /T (Password) /V (Not to be read) /Rect [150 260 170 300] >>"),
    ])
    let out = try EditPdf(from), untouched = out.pdf.content(out.pdf[out.pages[1]].dict)
    var asked: [[String]] = []
    // On the page as shown, 500 x 400: the first field lies at x 100 to 250, y 100 to 120, the third at y 150 to 170.
    try out.flatten(0, under: [CGRect(x: 120, y: 105, width: 200, height: 50)]) { typed, size, style in
        asked.append([typed, "\(Int(size.width)) x \(Int(size.height))", style])
        return sheets([(20, 150, "0 0 1 rg 0 0 20 150 re f")])
    }
    try out.draw(sheets([(500, 400, "0 g 120 250 30 45 re f")]), on: [0])
    let (file, pdf) = try written(out.pdf, "fields")
    let form = pdf.root["AcroForm"].map { pdf[$0].dict } ?? [:]
    same("fields that aren't touched can still be filled in", pdf.list(form["Fields"]).map { pdf[$0].dict["T"]?.text ?? "" }, ["Town", "Next"])
    same("a link stays, too", pdf.list(pdf.pages()[0].dict["Annots"]).map { pdf[$0].dict["Subtype"]?.name }, ["Widget", "Link"])
    same("a field without looks is drawn from what was typed", asked, [["No looks", "20 x 150", "/Helv 9 Tf 1 0 0 rg"]])
    let all = try everything(file)
    check("what they show stays on the page", all.contains("Filled Name") && !all.contains("Robin Example") && !all.contains("Not to be read"))
    check("a page without anything new isn't touched", pdf.content(pdf.pages()[1].dict) == untouched)
    if let read = text(file) { check("pdftotext reads it as text of the page", read.joined().contains("Filled Name")) }
    if let drawn = Drawn(file, 0) {
        near("the field's drawing lies in its place", drawn.red, [240, 100, 250, 120])
        same("the new object over it", drawn.dot(122, 108), [0, 0, 0])
        same("and the drafted one", drawn.dot(200, 160), [0, 0, 255])
    }
}

/// One page of 400 x 500 with these fields and comments, from number 6 on; [more] comes behind them.
func noted(_ notes: [String], root: String, _ more: [Data] = []) -> PdfRaw {
    made([latin("<< /Type /Catalog /Pages 2 0 R \(root) >>"), latin("<< /Type /Pages /Count 1 /Kids [3 0 R] /MediaBox [0 0 400 500] >>"),
        latin("<< /Type /Page /Parent 2 0 R /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> /Annots [\(notes.indices.map { "\(6 + $0) 0 R" }.joined(separator: " "))] >>"), stream("", say("Page", 50, 460)), helvetica] + notes.map(latin) + more)
}

/// An object over fields and comments takes only those along that become part of the page.
func leftAlone() throws {
    let whole = [CGRect(x: 0, y: 0, width: 400, height: 500)]
    func kinds(_ pdf: PdfRaw) -> [String] { pdf.list(pdf.pages()[0].dict["Annots"]).compactMap { $0.dict?["Subtype"]?.name } }
    do {
        let from = noted([
            "<< /Type /Annot /Subtype /Highlight /Rect [50 400 200 420] /QuadPoints [50 420 200 420 50 400 200 400] /C [1 1 0] >>",
            "<< /Type /Annot /Subtype /Square /Rect [60 300 160 360] /C [1 0 0] /BS << /W 4 >> >>",
            "<< /Type /Annot /Subtype /Text /Rect [100 250 120 270] /Contents (A remark) /AP << /N 15 0 R >> >>",
            "<< /Type /Annot /Subtype /FileAttachment /Rect [100 200 120 220] /AP << /N 15 0 R >> /FS << /Type /Filespec /F (a.txt) /EF << /F 14 0 R >> >> >>",
            "<< /Type /Annot /Subtype /Widget /FT /Btn /T (tick) /V /Yes /AS /Yes /Rect [100 150 120 170] /MK << /CA (4) >> >>",
            "<< /Type /Annot /Subtype /Widget /FT /Btn /T (off) /V /Off /AS /Off /Rect [100 120 120 140] >>",
            "<< /Type /Annot /Subtype /Highlight /Rect [50 60 200 80] /Contents (Another remark) /AP << /N 15 0 R >> >>",
            "<< /Type /Annot /Subtype /Stamp /Rect [250 60 300 80] /AP << /N 15 0 R >> >>",
        ], root: "/AcroForm << /Fields [10 0 R 11 0 R] >>", [stream("/Type /EmbeddedFile", "The attached file"), stream("/Subtype /Form /BBox [0 0 10 10]", "1 0 0 rg 0 0 10 10 re f")])
        check("a file that hangs on a page counts as attached", EditPdf.hasAttachments(from))
        let notes = EditPdf.notes(from), both = EditPdf.notes(secret())
        same("the page's fields and comments are known", [notes.fields, notes.comments, both.fields, both.comments], [[0], [0], [0, 1], [0]])
        let out = try EditPdf(from)
        try out.flatten(0, under: whole) { _, _, _ in nil }
        let (file, pdf) = try written(out.pdf, "left-alone")
        same("what isn't drawn, and what holds more than its drawing, stays", kinds(pdf), ["Highlight", "Square", "Text", "FileAttachment", "Widget", "Highlight"])
        same("the ticked box is still in the form", pdf.list(pdf.root["AcroForm"].flatMap { pdf[$0].dict["Fields"] }).map { $0.dict?["T"]?.text ?? "" }, ["tick"])
        let all = try everything(file)
        for s in ["A remark", "Another remark", "The attached file"] { check("“\(s)” is still there", all.contains(s)) }
        if let drawn = Drawn(file, 0) { same("a stamp is part of the page", drawn.dot(275, 430), [255, 0, 0]) }
    }
    // A form that leaves it to the program to show what is in its fields; the last has a look that says it.
    for leaves in [true, false] {
        let from = noted([
            "<< /Type /Annot /Subtype /Widget /FT /Tx /T (a) /V (Typed value) /DA (/F1 12 Tf 0 g) /Rect [50 400 200 420] /AP << /N 8 0 R >> >>",
            "<< /Type /Annot /Subtype /Widget /FT /Tx /T (b) /V (Shown value) /DA (/F1 12 Tf 0 g) /Rect [50 300 200 320] /AP << /N 9 0 R >> >>",
        ], root: "/AcroForm << /Fields [6 0 R 7 0 R] /NeedAppearances \(leaves) >>", [stream("/Subtype /Form /BBox [0 0 150 20]", "1 0 0 rg 0 0 150 20 re f /Tx BMC EMC"),
            stream("/Subtype /Form /BBox [0 0 150 20] /Resources << /XObject << /In 10 0 R >> >>", "/In Do"), stream("/Subtype /Form /BBox [0 0 150 20] /Resources << /Font << /F1 5 0 R >> >>", say("Shown value", 2, 5, 12))])
        let out = try EditPdf(from)
        var asked: [String] = []
        try out.flatten(0, under: whole) { typed, size, _ in
            asked.append(typed)
            return sheets([(Int(size.width), Int(size.height), "0 0 1 rg 0 0 20 20 re f")])
        }
        same("an empty look is drawn from what was typed, if the form says so (\(leaves))", asked, leaves ? ["Typed value"] : [])
        let (file, _) = try written(out.pdf, "leaves-\(leaves)")
        if let drawn = Drawn(file, 0) { same("over the field's own ground", [drawn.dot(55, 90), drawn.dot(190, 90)], [leaves ? [0, 0, 255] : [255, 0, 0], [255, 0, 0]]) }
    }
}

/// Places in which words that were covered or taken out could stay behind.
func leaks() throws {
    let grey = PdfPicture(data: Data(repeating: 200, count: 20), isJpeg: false, width: 4, height: 5, parts: 1), bar = [CGRect(x: 40, y: 84, width: 160, height: 24)]
    func two(_ root: String, _ more: [Data]) -> PdfRaw {
        made([latin("<< /Type /Catalog /Pages 2 0 R \(root) >>"), latin("<< /Type /Pages /Count 2 /Kids [3 0 R 4 0 R] /MediaBox [0 0 400 500] >>"),
            latin("<< /Type /Page /Parent 2 0 R /Contents 5 0 R /Resources << /Font << /F1 6 0 R >> >> >>"), latin("<< /Type /Page /Parent 2 0 R /Annots [8 0 R 9 0 R] >>"), stream("", say("SECRET", 50, 400)), helvetica] + more)
    }
    let field = latin("<< /Type /Annot /Subtype /Widget /FT /Tx /T (two) /V (kept) /Rect [50 200 200 220] >>")
    for form in ["<< /Fields [8 0 R] /XFA 7 0 R /CO [8 0 R] >>", "10 0 R"] {
        let from = two("/AcroForm \(form)", [stream("", "<xfa>SECRET</xfa>"), field, latin("<< /Type /Annot /Subtype /FileAttachment /Rect [100 100 120 120] /FS << /Type /Filespec /F (a.txt) /EF << /F 11 0 R >> >> >>"),
            latin("<< /Fields [8 0 R] /XFA [(form) 7 0 R] >>"), stream("/Type /EmbeddedFile", "SECRET")])
        let out = try EditPdf(from)
        try out.replace([EditCovered(page: 0, picture: grey, covers: bar)])
        let (file, pdf) = try written(out.pdf, "leak-form"), all = try everything(file)
        check("a page without fields leaves nothing in the form of another, nor in a file there", !all.contains("SECRET") && !all.contains("XFA"))
        same("and that field stays", pdf.list(pdf.root["AcroForm"].flatMap { pdf[$0].dict["Fields"] }).map { $0.dict?["T"]?.text ?? "" }, ["two"])
    }

    // What readers are told of a page's parts: only of the one that is taken out, and of what holds it, it goes.
    let from = made([latin("<< /Type /Catalog /Pages 2 0 R /StructTreeRoot 8 0 R /MarkInfo << /Marked true >> >>"), latin("<< /Type /Pages /Count 2 /Kids [3 0 R 4 0 R] /MediaBox [0 0 400 500] /Resources << /Font << /F1 7 0 R >> >> >>"),
        latin("<< /Type /Page /Parent 2 0 R /Contents 5 0 R /StructParents 0 >>"), latin("<< /Type /Page /Parent 2 0 R /Contents 6 0 R /StructParents 1 >>"),
        stream("", "/P << /MCID 0 >> BDC \(say("Old price", 50, 400)) EMC /P << /MCID 1 >> BDC \(say("Other line", 50, 300)) EMC"), stream("", "/P << /MCID 0 >> BDC \(say("Next page", 50, 400)) EMC"), helvetica,
        latin("<< /Type /StructTreeRoot /K 9 0 R >>"), latin("<< /S /Document /P 8 0 R /K [10 0 R 13 0 R] >>"),
        latin("<< /S /Sect /P 9 0 R /Pg 3 0 R /Alt (Old price above) /K [11 0 R 12 0 R << /S /Span /ActualText (Old price inside) /K << /Type /MCR /MCID 0 >> >>] >>"),
        latin("<< /S /P /P 10 0 R /K 0 /T (Old price) /ActualText (Old price told) >>"), latin("<< /S /P /P 10 0 R /K [1] /ActualText (Other line told) >>"), latin("<< /S /P /P 9 0 R /Pg 4 0 R /K 0 /ActualText (Next page told) >>")])
    let out = try EditPdf(from), pieces = try out.content(0, measure: measure).pieces
    guard let old = pieces.first(where: { $0.text == "Old price" }) else { return check("the page's text is found", false) }
    try out.takeOut(0, old.places, measure: measure)
    let (file, _) = try written(out.pdf, "leak-tree"), all = try everything(file)
    check("text that was taken out isn't read out any more", !all.contains("Old price"))
    for s in ["Other line told", "Next page told", "Other line", "Next page"] { check("“\(s)” is", all.contains(s)) }
}

func commands() {
    var found: [String] = []
    EditCommands(latin("q /Im1 Do ] (a \\) b) Tj ] BI /W 4 /H 1 /BPC 8 ID ]EI( EI Q [(x) -20 (y)] TJ")).each { command, operands in
        found.append("\(command)\(operands.count)")
        return true
    }
    same("the commands of a page", found, ["q0", "Do1", "Tj1", "BI0", "Q0", "TJ1"])
    var range = 0..<0
    let text = "1 0 0 rg  (Hello) Tj ET"
    EditCommands(latin(text)).eachWithPlace { command, _, at in
        if command == "Tj" { range = at }
        return command != "Tj"
    }
    same("and where one stands", String(text.dropFirst(range.lowerBound).prefix(range.count)), "(Hello) Tj")
}
