import PDFKit
import UIKit

/// What only an iPhone can run of Convert, tried on made-up documents (Tools/ToolChecks.swift).
@MainActor
enum ConvertTrials {
    private static func need(_ right: Bool, _ otherwise: @autoclosure () -> String) throws { if !right { throw LibraryError(otherwise()) } }

    /// A heading, a paragraph and a table, with their places in points.
    nonisolated private static let written: [(text: String, x: CGFloat, y: CGFloat, size: CGFloat, bold: Bool)] = [
        ("Winter prices", 60, 60, 24, true),
        ("The shop is open from Monday to Friday, and on Saturday until noon. Orders can be", 60, 120, 11, false),
        ("left at the door.", 60, 134, 11, false),
        ("Item", 60, 200, 11, true), ("Number", 240, 200, 11, true), ("Price", 400, 200, 11, true),
        ("Firewood", 60, 220, 11, false), ("12", 240, 220, 11, false), ("49.50", 400, 220, 11, false),
        ("Candles", 60, 240, 11, false), ("3", 240, 240, 11, false), ("8.25", 400, 240, 11, false),
        ("Lamp oil", 60, 260, 11, false), ("1", 240, 260, 11, false), ("1,250.00", 400, 260, 11, false),
    ]

    private static func pdf(_ lines: [(text: String, x: CGFloat, y: CGFloat, size: CGFloat, bold: Bool)] = written, in dir: URL) throws -> URL {
        let file = dir.appendingPathComponent("made-\(UUID().uuidString).pdf")
        try UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: 595, height: 842)).writePDF(to: file) { page in
            page.beginPage()
            for l in lines { (l.text as NSString).draw(at: CGPoint(x: l.x, y: l.y), withAttributes: [.font: l.bold ? UIFont.boldSystemFont(ofSize: l.size) : .systemFont(ofSize: l.size)]) }
        }
        return file
    }

    private static func words(_ page: PDFPage) throws -> ConvertWords {
        guard let words = ConvertPdfWords.of(page) else { throw LibraryError("no words, but “\((page.string ?? "").prefix(60))”") }
        return words
    }

    private static func placed(_ page: ConvertWords, dx: Double = 0, dy: Double = 0) throws {
        for (text, x, y, size, bold) in [("Winter", 60.0, 60.0, 24.0, true), ("prices", 0, 60, 24, true), ("Number", 240, 200, 11, true), ("49.50", 400, 220, 11, false)] {
            guard let w = page.words.first(where: { $0.text == text }) else { throw LibraryError("“\(text)” isn't among \(page.words.prefix(30).map(\.text))") }
            let about = "“\(text)” from \(Int(w.left)) to \(Int(w.right)), middle \(Int(w.middle)), size \(w.size), bold \(w.bold)"
            try need((x == 0 || abs(w.left - x - dx) < 4) && w.right > w.left, about)
            try need(abs(w.middle - (y + dy + size * 0.6)) < size * 0.35 && abs(w.size - size) < size * 0.15 && w.bold == bold, about)
        }
    }

    static func places() throws {
        let dir = ToolFolder.new(), doc = try PdfFile.open(pdf(in: dir))
        guard let page = doc.page(at: 0) else { throw LibraryError("no page") }
        try placed(words(page))
        // Cropped, its words stand nearer to the corner, and what is cut off is gone.
        page.setBounds(CGRect(x: 40, y: 0, width: 555, height: 812), for: .cropBox)
        try placed(words(page), dx: -40, dy: -30)
        page.setBounds(CGRect(x: 0, y: 0, width: 595, height: 700), for: .cropBox)
        try need(try !words(page).words.contains { $0.text == "Winter" }, "what is cropped away is still there")
    }

    /// Lying on its side, the page reads as before, and so does one that stands on its head.
    static func turned() throws {
        let dir = ToolFolder.new(), doc = try PdfFile.open(pdf(in: dir))
        guard let page = doc.page(at: 0) else { throw LibraryError("no page") }
        for turns in [90, 180, 270] {
            page.rotation = turns
            do { try placed(words(page)) } catch { throw LibraryError("turned by \(turns): \(error.localizedDescription)") }
        }
    }

    static func hebrew() throws {
        let doc = try PdfFile.open(pdf([("שלום לכל הילדים בגן", 200, 100, 14, false)], in: ToolFolder.new()))
        guard let page = doc.page(at: 0) else { throw LibraryError("no page") }
        let text = ConvertLayout.plain(try words(page))
        try need(text.trimmingCharacters(in: .whitespacesAndNewlines) == "שלום לכל הילדים בגן", "“\(text)”")
    }

    /// A page of each kind into all that it can become.
    static func pages() async throws {
        let dir = ToolFolder.new(), out = ToolFolder.new(), from = try pdf(in: dir)
        func made(_ to: ConvertFormat, _ file: URL = from) async throws -> URL {
            let new = try await Converter.convert([file], to: to, named: "Prices", in: out).files
            guard new.count == 1, new[0].lastPathComponent == "Prices.\(to.ext)" else { throw LibraryError("\(to.label): \(new.map(\.lastPathComponent))") }
            return new[0]
        }
        let text = try String(contentsOf: await made(.text), encoding: .utf8)
        try need(text.contains("Orders can be") && text.contains("Firewood\t12\t49.50"), "text: “\(text)”")
        let word = try OfficeText.read(await made(.word))?.joined(separator: "\n") ?? ""
        try need(word.contains("Orders can be left at the door.") && word.contains("Firewood"), "Word: “\(word)”")
        guard let picture = ScanImaging.load(try await made(.jpg), maxPixels: 5000), abs(picture.height - 2339) < 5 else { throw LibraryError("the JPG has the wrong size") }
        let photo = dir.appendingPathComponent("photo.jpg")
        try ConvertReader.write(picture, to: photo)
        let read = try String(contentsOf: await made(.text, photo), encoding: .utf8)
        try need(read.contains("Winter prices") && read.contains("Firewood"), "read in the picture: “\(read)”")
        try need(Library.pages(in: try await made(.pdf, photo)) == 1, "a picture as a PDF")
        for file in [try await made(.excel), try await made(.slides)] {
            let pages = out.appendingPathComponent("back-\(file.pathExtension).pdf")
            _ = try await ConvertOffice.pdf(file, to: pages, in: dir)
            try need(Library.pages(in: pages) == 1, "\(file.pathExtension) as a PDF has \(Library.pages(in: pages)) pages")
            if file.pathExtension == "xlsx" { try need(PDFDocument(url: pages)?.string?.contains("Firewood") == true, "the sheet reads “\((PDFDocument(url: pages)?.string ?? "").prefix(80))”") }
        }
    }

    /// All sheets of a workbook become pages, and an RTF file does.
    static func office() async throws {
        let dir = ToolFolder.new(), book = dir.appendingPathComponent("book.xlsx"), out = dir.appendingPathComponent("out.pdf")
        try await ConvertXlsx.write(ConvertSheets.of(texts: [[["Alpha", "1"]], [["Bravo", "2"]]]), to: book)
        _ = try await ConvertOffice.pdf(book, to: out, in: dir)
        let text = PDFDocument(url: out)?.string ?? ""
        try need(text.contains("Alpha") && text.contains("Bravo") && Library.pages(in: out) == 2, "\(Library.pages(in: out)) pages: “\(text.prefix(80))”")
        let rtf = dir.appendingPathComponent("letter.rtf")
        try Data("{\\rtf1\\ansi\\deff0{\\fonttbl{\\f0 Helvetica;}}\\f0\\fs24 Some charlie words\\par}".utf8).write(to: rtf)
        _ = try await ConvertOffice.pdf(rtf, to: out, in: dir)
        try need(PDFDocument(url: out)?.string?.contains("Some charlie words") == true, "RTF: “\(PDFDocument(url: out)?.string ?? "")”")
    }

    /// What shows through in a picture is white, and its packed copies can be unpacked.
    static func pictures() throws {
        let dir = ToolFolder.new(), png = dir.appendingPathComponent("clear.png"), jpg = dir.appendingPathComponent("clear.jpg"), zip = dir.appendingPathComponent("all.zip")
        let look = UIGraphicsImageRendererFormat()
        look.scale = 1
        try UIGraphicsImageRenderer(size: CGSize(width: 60, height: 40), format: look).pngData { _ in }.write(to: png)
        try ConvertReader.write(try ConvertReader.picture(png, edge: 60), to: jpg)
        guard let image = ScanImaging.load(jpg, maxPixels: 60), let data = image.dataProvider?.data as Data? else { throw LibraryError("no JPEG") }
        try need(data.prefix(3).allSatisfy { $0 > 250 }, "its first dot is \(Array(data.prefix(3)))")
        let long = Data(String(repeating: "Packed on the iPhone. ", count: 5000).utf8), out = try ZipWriter(zip)
        try out.add("long.txt", long)
        try out.close()
        let size = (try FileManager.default.attributesOfItem(atPath: zip.path)[.size] as? Int) ?? 0
        try need(try ZipArchive(url: zip).bytes("long.txt", limit: 1 << 20) == long && size < 5000, "\(size) bytes")
    }
}
