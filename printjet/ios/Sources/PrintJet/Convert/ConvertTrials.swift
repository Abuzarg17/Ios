import ImageIO
import PDFKit
import UIKit
import UniformTypeIdentifiers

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

    private static func pdf(_ lines: [(text: String, x: CGFloat, y: CGFloat, size: CGFloat, bold: Bool)] = written, in dir: URL, _ font: String? = nil) throws -> URL {
        let file = dir.appendingPathComponent("made-\(UUID().uuidString).pdf")
        try UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: 595, height: 842)).writePDF(to: file) { page in
            page.beginPage()
            for l in lines { (l.text as NSString).draw(at: CGPoint(x: l.x, y: l.y), withAttributes: [.font: font.flatMap { UIFont(name: $0, size: l.size) } ?? (l.bold ? .boldSystemFont(ofSize: l.size) : .systemFont(ofSize: l.size))]) }
        }
        return file
    }

    /// The first page of a PDF, with the fonts that the PDF itself says it is written in.
    private struct Opened {
        let doc: PDFDocument
        let page: PDFPage
        let fonts: ConvertFonts.Page?

        init(_ file: URL) throws {
            doc = try PdfFile.open(file)
            guard let page = doc.page(at: 0) else { throw LibraryError("no page") }
            self.page = page
            fonts = try ConvertFonts(PdfRaw(file), pages: doc.pageCount, measure: EditLettering.wide)?.page(0)
        }

        func words() throws -> ConvertWords {
            guard let words = ConvertPdfWords.of(page, fonts) else { throw LibraryError("no words, but “\((page.string ?? "").prefix(60))”") }
            return words
        }

        /// The font of [text] by PDFKit, and by the page itself.
        func font(_ text: String) -> String {
            let at = ((page.string ?? "") as NSString).range(of: text)
            if at.location == NSNotFound { return "not in PDFKit's text" }
            let kit = page.attributedString?.attribute(.font, at: at.location, effectiveRange: nil) as? UIFont
            let run = page.selection(for: at).flatMap { fonts?.run(at: $0.bounds(for: page)) }
            return "font by PDFKit \(kit?.fontName ?? "none"), by the page \(run.map { "\($0.name) \($0.size)\($0.bold ? " bold" : "")" } ?? (fonts == nil ? "unknown: it can't be read" : "none there"))"
        }
    }

    private static func placed(_ from: Opened, dx: Double = 0, dy: Double = 0) throws {
        let page = try from.words()
        for (text, x, y, size, bold) in [("Winter", 60.0, 60.0, 24.0, true), ("prices", 0, 60, 24, true), ("Number", 240, 200, 11, true), ("49.50", 400, 220, 11, false)] {
            guard let w = page.words.first(where: { $0.text == text }) else { throw LibraryError("“\(text)” isn't among \(page.words.prefix(30).map(\.text))") }
            let about = "“\(text)” from \(Int(w.left)) to \(Int(w.right)), middle \(Int(w.middle)), size \(w.size), bold \(w.bold), \(from.font(text))"
            try need((x == 0 || abs(w.left - x - dx) < 4) && w.right > w.left, about)
            try need(abs(w.middle - (y + dy + size * 0.6)) < size * 0.35 && abs(w.size - size) < size * 0.15 && w.bold == bold, about)
        }
    }

    static func places() throws {
        let made = try Opened(pdf(in: ToolFolder.new())), page = made.page
        try placed(made)
        // Cropped, its words stand nearer to the corner, and what is cut off is gone.
        page.setBounds(CGRect(x: 40, y: 0, width: 555, height: 812), for: .cropBox)
        try placed(made, dx: -40, dy: -30)
        page.setBounds(CGRect(x: 0, y: 0, width: 595, height: 700), for: .cropBox)
        try need(try !made.words().words.contains { $0.text == "Winter" }, "what is cropped away is still there")
    }

    /// Lying on its side, the page reads as before, and so does one that stands on its head.
    static func turned() throws {
        let made = try Opened(pdf(in: ToolFolder.new()))
        for turns in [90, 180, 270] {
            made.page.rotation = turns
            do { try placed(made) } catch { throw LibraryError("turned by \(turns): \(error.localizedDescription)") }
        }
    }

    /// Hebrew, and Arabic with letters drawn as one and a telephone number, shown by Unicode's rules or as people read it.
    static func hebrew() async throws {
        /// By Convert, by Get text, and by PDFKit itself, all with the same hyphens and without the sign that nobody sees.
        func read(_ line: String, _ font: String?) async throws -> (convert: String, text: String, kit: String) {
            /// PDFKit's words, each with where it has them: spaces that nobody sees are found by that.
            func places(_ page: PDFPage) -> String {
                let all = (page.string ?? "") as NSString
                return all.components(separatedBy: .whitespacesAndNewlines).reduce(into: (at: 0, out: "")) { done, word in
                    let long = (word as NSString).length, box = page.selection(for: NSRange(location: done.at, length: long))?.bounds(for: page) ?? .null
                    if long > 0 { done.out += (done.at > 0 ? " " : "") + word + (box.isNull ? " (nowhere)" : String(format: " (%.1f to %.1f)", box.minX, box.maxX)) }
                    done.at += long + 1
                }.out
            }
            func even(_ s: String) -> String { s.trimmingCharacters(in: .whitespacesAndNewlines).replacingOccurrences(of: ConvertLayout.leftMark, with: "").replacingOccurrences(of: "\u{2010}", with: "-") }
            let file = try pdf([(line, 200, 100, 14, false)], in: ToolFolder.new(), font), made = try Opened(file)
            return (even(ConvertLayout.plain(try made.words())), even(try await TextReader(file).own(0)?.text ?? ""), places(made.page))
        }
        let marks = "سَلامٌ على الأولاد في البيت", call = "سلام رقم الهاتف 03-1234567 في البيت", shown = "سلام رقم الهاتف \(ConvertLayout.leftMark)03-1234567 في البيت"
        for (line, font) in [("שלום לכל הילדים בגן", nil), (marks, whole), (call, whole), (shown, whole)] {
            let wanted = line.replacingOccurrences(of: ConvertLayout.leftMark, with: ""), read = try await read(line, font)
            try need(read.convert == wanted, "“\(read.convert)” for “\(line)”; PDFKit says “\(read.kit)”")
            // Get text takes the order of the words from PDFKit; here it is about their letters.
            func words(_ s: String) -> [String] { s.split(separator: " ").map(String.init).filter(ConvertLayout.hasRtl).sorted() }
            try need(words(read.text) == words(line), "Get text says “\(read.text)” for “\(line)”; PDFKit says “\(read.kit)”")
        }
        // The system's font draws the dots of most letters as signs of their own, which nobody can read: only the order counts.
        let own = try await read(call, nil)
        for (who, text) in [("Convert", own.convert), ("Get text", own.text)] {
            try need(["سلام", "03-1234567"].allSatisfy(text.split(separator: " ").map(String.init).contains), "\(who), in the system's font: “\(text)”; PDFKit says “\(own.kit)”")
        }
    }

    /// A font for Arabic with whole letters.
    private static let whole = "GeezaPro"

    /// Arabic that PrintJet writes itself can be found and copied, in headings, too. Not asked for: words with letters drawn as one, for which iOS writes wrong signs into the PDF ("سلام" as "س0م", "في" as "يف").
    static func arabic() async throws {
        let dir = ToolFolder.new(), paper = CGSize(width: 595, height: 842), line = "سلام رقم الهاتف في البيت", words = ["رقم", "الهاتف", "البيت"]
        var files: [(name: String, file: URL)] = []
        func new(_ name: String) -> URL {
            files.append((name, dir.appendingPathComponent("\(files.count).pdf")))
            return files[files.count - 1].file
        }
        for (name, style) in [("a page", ""), ("Get text", TextFiles.style), ("Translate", TranslateFiles.style), ("Receipts", ReceiptPdf.style)] {
            try await HtmlPdf.write("<div\(name == "Translate" ? " lang=\"ar\"" : "")><h1 dir=\"auto\">\(line)</h1><p dir=\"auto\">\(line)</p></div>", to: new(name), paper: paper, style: style)
        }
        try TextPages.pdf(line + "\n" + line, fontSize: 12, margins: 56, paper: paper).write(to: new("Text"))
        for face in [PageFont.sans, .serif, .caveat] {
            try UIGraphicsPDFRenderer(bounds: CGRect(origin: .zero, size: paper)).writePDF(to: new("Edit, \(face.title)")) { page in
                page.beginPage()
                for bold in [false, true] {
                    page.cgContext.translateBy(x: 0, y: 100)
                    EditLettering.draw(EditWords(text: line, letters: EditLetters(font: face, bold: bold, italic: false, size: 14, colour: .black)), CGSize(width: 400, height: 60))
                }
            }
        }
        var lost: [String] = []
        for (name, file) in files {
            let made = try Opened(file), text = ConvertLayout.plain(try made.words()), found = text.split(whereSeparator: \.isWhitespace).map(String.init)
            if !words.allSatisfy({ word in found.filter { $0 == word }.count == 2 }) { lost.append("\(name): “\(text)”, in \(TextDrawn(made.page)?.fonts.sorted().joined(separator: ", ") ?? "no font")") }
        }
        try need(lost.isEmpty, lost.joined(separator: "; "))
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
        let docx = try await made(.word), word = OfficeText.read(docx)?.joined(separator: "\n") ?? ""
        try need(word.contains("Orders can be left at the door.") && word.contains("Firewood"), "Word: “\(word)”")
        let inside = String(decoding: try ZipArchive(url: docx).bytes("word/document.xml", limit: 1 << 20) ?? Data(), as: UTF8.self)
        let item = try Opened(from).font("Item")
        try need(inside.contains("<w:b/>"), "nothing is bold in Word: \(item)")
        guard let picture = ScanImaging.load(try await made(.jpg), maxPixels: 5000), abs(picture.height - 2339) < 5 else { throw LibraryError("the JPG has the wrong size") }
        let photo = dir.appendingPathComponent("photo.jpg")
        try ConvertReader.write(picture, to: photo)
        let read = try String(contentsOf: await made(.text, photo), encoding: .utf8)
        try need(read.contains("Winter prices") && read.contains("Firewood"), "read in the picture: “\(read)”")
        // A scan with a line of text on it isn't only that line.
        let scan = dir.appendingPathComponent("scan.pdf"), all = CGRect(x: 0, y: 0, width: 595, height: 842)
        try UIGraphicsPDFRenderer(bounds: all).writePDF(to: scan) { page in
            page.beginPage()
            UIImage(cgImage: picture).draw(in: all)
            ("Scanned with a made-up app" as NSString).draw(at: CGPoint(x: 60, y: 800), withAttributes: [.font: UIFont.systemFont(ofSize: 11)])
        }
        let seen = try String(contentsOf: await made(.text, scan), encoding: .utf8)
        try need(seen.contains("Firewood"), "read in the scan: “\(seen)”")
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

    /// What shows through in a picture is white, a TIFF can have several pages, and packed copies can be unpacked.
    static func pictures() throws {
        let dir = ToolFolder.new(), png = dir.appendingPathComponent("clear.png"), jpg = dir.appendingPathComponent("clear.jpg"), zip = dir.appendingPathComponent("all.zip")
        let look = UIGraphicsImageRendererFormat()
        look.scale = 1
        try UIGraphicsImageRenderer(size: CGSize(width: 60, height: 40), format: look).pngData { _ in }.write(to: png)
        try ConvertReader.write(try ConvertReader.picture(png, edge: 60), to: jpg)
        guard let image = ScanImaging.load(jpg, maxPixels: 60), let data = image.dataProvider?.data as Data? else { throw LibraryError("no JPEG") }
        try need(data.prefix(3).allSatisfy { $0 > 250 }, "its first dot is \(Array(data.prefix(3)))")
        let tiff = dir.appendingPathComponent("fax.tiff")
        guard let pages = CGImageDestinationCreateWithURL(tiff as CFURL, UTType.tiff.identifier as CFString, 2, nil) else { throw LibraryError("no TIFF") }
        for _ in 0..<2 { CGImageDestinationAddImage(pages, image, nil) }
        try need(CGImageDestinationFinalize(pages) && ConvertReader.pictures(tiff) == [0, 1], "pages of a TIFF: \(ConvertReader.pictures(tiff))")
        let second = try ConvertReader.picture(tiff, edge: 60, page: 1)
        try need(second.width == 60, "its second page is \(second.width) wide")
        let long = Data(String(repeating: "Packed on the iPhone. ", count: 5000).utf8), out = try ZipWriter(zip)
        try out.add("long.txt", long)
        try out.close()
        let size = (try FileManager.default.attributesOfItem(atPath: zip.path)[.size] as? Int) ?? 0
        try need(try ZipArchive(url: zip).bytes("long.txt", limit: 1 << 20) == long && size < 5000, "\(size) bytes")
    }
}
