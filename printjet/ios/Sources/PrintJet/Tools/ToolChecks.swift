import PDFKit
import SwiftUI

/**
 `-PJScreen tool-checks`: what only an iPhone can run of the tools, tried on made-up documents. The
 rest is checked by Tests/run-*.sh. What failed stands first.
 */
struct ToolChecksScreen: View {
    @State private var lines: [ToolChecks.Line] = []
    @State private var done = false

    var body: some View {
        let failed = lines.filter { $0.problem != nil }
        ScrollView {
            VStack(alignment: .leading, spacing: 10) {
                Text(done ? "\(lines.count - failed.count) passed, \(failed.count) failed" : "Running, \(lines.count) so far…").font(.headline)
                ForEach(failed) { line in
                    (Text(line.name + "  ").font(.caption.weight(.semibold)).foregroundStyle(.red) + Text(line.problem ?? "").font(.caption2.monospaced()))
                }
                Text(lines.filter { $0.problem == nil }.map(\.name).joined(separator: " · ")).font(.caption2).foregroundStyle(.secondary)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(16)
        }
        .task {
            await ToolChecks.run { lines.append($0) }
            done = true
        }
    }
}

@MainActor
enum ToolChecks {
    struct Line: Identifiable {
        let id = UUID()
        var name: String
        var problem: String?
    }

    /// What a check found wrong.
    private struct Wrong: Error { var what: String }

    private static func need(_ right: Bool, _ otherwise: @autoclosure () -> String) throws { if !right { throw Wrong(what: otherwise()) } }

    static func run(_ tell: (Line) -> Void) async {
        for (name, check) in checks + SignatureChecks.all {
            var problem: String?
            do { try await check() } catch let wrong as Wrong { problem = wrong.what } catch { problem = "\(error)" }
            tell(Line(name: name, problem: problem))
            await Task.yield()
        }
    }

    private static let checks: [(String, @MainActor () async throws -> Void)] = [
        ("a password locks, opens and comes off", password),
        ("chapters and links stay without the password", chapters),
        ("pages taken out and joined", pages),
        ("a damaged PDF keeps what it shows", damaged),
        ("what can't be finished leaves no file", unfinished),
        ("PDFs are opened one after the other", opening),
        ("a page twice, turned, cropped and on other paper", arranged),
        ("a drawing lands right on turned pages", drawings),
        ("coloured paper behind a page", paper),
        ("signatures and comments are printed", printing),
        ("filled-in fields are printed", fields),
        ("only what a page shows is printed", cropped),
        ("pictures are packed again", pictures),
        ("a PDF gets smaller", smaller),
        ("text in a picture is read", seen),
        ("Word, RTF and web files are read", office),
        ("My files keeps, replaces and bins", library),
        ("the fonts for pages are in the app", fonts),
        ("writing on a page stays text", writing),
        ("PrintJet's own pages are laid out", laidOut),
        ("a photographed sheet becomes straight", straight),
        ("a sheet is found in a photo", found),
        ("signatures are kept and deleted", signatures),
        ("the words of a PDF have their places", ConvertTrials.places),
        ("also on turned pages", ConvertTrials.turned),
        ("Hebrew is read from the right", ConvertTrials.hebrew),
        ("a page becomes every other format", ConvertTrials.pages),
        ("sheets and RTF become a PDF", ConvertTrials.office),
        ("clear pictures are white, a ZIP unpacks", ConvertTrials.pictures),
    ]

    // MARK: - Made-up things

    private static let dir = ToolFolder.new()
    private static var made = 0

    private static func fresh(_ ending: String = "pdf") -> URL {
        made += 1
        return dir.appendingPathComponent("\(made).\(ending)")
    }

    private static let words = ["alpha", "bravo", "charlie", "delta"]

    private static func sample(_ count: Int = 4) throws -> URL {
        let file = fresh()
        try DemoFiles.page(words.prefix(count).map { ("Page \($0)", ["Some \($0) words to read."]) }).write(to: file)
        return file
    }

    /// A page with nothing but a mark at its left upper corner, 40 by 20, for a page of this size as it is shown.
    private static func corner(_ size: PdfSize) throws -> PdfRaw {
        let file = fresh(), box = CGRect(x: 0, y: 0, width: size.width, height: size.height)
        try UIGraphicsPDFRenderer(bounds: box).writePDF(to: file) { ctx in
            ctx.beginPage()
            UIColor(red: 0, green: 0.6, blue: 0, alpha: 1).setFill()
            ctx.cgContext.fill(CGRect(x: 10, y: 10, width: 40, height: 20))
        }
        return try PdfRaw(file)
    }

    private static func words(_ doc: PDFDocument, _ page: Int) -> String {
        let text = doc.page(at: page)?.string ?? ""
        return words.first { text.contains($0) } ?? "“\(text.prefix(20))”"
    }

    private static func image(_ doc: PDFDocument, _ page: Int = 0) -> UIImage? { doc.page(at: page).flatMap { DocText.image(of: $0, edge: 600) }.map { UIImage(cgImage: $0) } }

    /// A picture as numbers, red, green and blue, [w] by [h].
    private struct Look {
        var w: Int, h: Int
        var all: [UInt8]

        init(_ image: UIImage?, _ w: Int = 200, _ h: Int = 200) throws {
            guard let from = image?.cgImage else { throw Wrong(what: "no picture") }
            var all = [UInt8](repeating: 0, count: w * h * 4)
            all.withUnsafeMutableBytes { p in
                guard let c = CGContext(data: p.baseAddress, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4, space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue) else { return }
                let box = CGRect(x: 0, y: 0, width: w, height: h)
                c.setFillColor(red: 1, green: 1, blue: 1, alpha: 1)
                c.fill(box)
                c.interpolationQuality = .high
                c.draw(from, in: box)
            }
            (self.w, self.h, self.all) = (w, h, all)
        }

        func at(_ x: Double, _ y: Double) -> [Int] {
            let i = (min(h - 1, Int(y * Double(h))) * w + min(w - 1, Int(x * Double(w)))) * 4
            return (0..<3).map { Int(all[i + $0]) }
        }

        /// How far apart two are, on average, 0 to 255.
        func apart(_ o: Look) -> Double { zip(all, o.all).reduce(0.0) { $0 + abs(Double($1.0) - Double($1.1)) } / Double(max(1, all.count)) }

        /// The box around all of this colour, 0 to 1 from the left and the top.
        func edges(_ like: (Int, Int, Int) -> Bool) -> CGRect? {
            var box = CGRect.null
            for i in 0..<(w * h) where like(Int(all[i * 4]), Int(all[i * 4 + 1]), Int(all[i * 4 + 2])) { box = box.union(CGRect(x: i % w, y: i / w, width: 1, height: 1)) }
            return box.isNull ? nil : CGRect(x: box.minX / Double(w), y: box.minY / Double(h), width: box.width / Double(w), height: box.height / Double(h))
        }

        /// Where most of this colour is, 0 to 1 from the left and the top.
        func middle(_ like: (Int, Int, Int) -> Bool) -> String {
            var n = 0, x = 0, y = 0
            for i in 0..<(w * h) where like(Int(all[i * 4]), Int(all[i * 4 + 1]), Int(all[i * 4 + 2])) {
                n += 1
                x += i % w
                y += i / w
            }
            return n < w * h / 2000 ? "nowhere" : String(format: "%.2f %.2f, %d", Double(x) / Double(n * w), Double(y) / Double(n * h), n * 1000 / (w * h))
        }
    }

    private static func near(_ a: [Int], _ b: [Int], _ most: Int = 40) -> Bool { zip(a, b).allSatisfy { abs($0 - $1) <= most } }

    // MARK: - PDFs

    private static func password() throws {
        let doc = try PdfFile.open(sample()), locked = fresh(), free = fresh()
        try PdfFile.write(doc, to: locked, password: "s3cret !")
        do {
            _ = try PdfFile.open(locked)
            throw Wrong(what: "opens without a password")
        } catch let e as LockedPdf { try need(!e.wrong, "says that none was wrong") }
        do {
            _ = try PdfFile.open(locked, password: "other")
            throw Wrong(what: "opens with a wrong password")
        } catch let e as LockedPdf { try need(e.wrong, "doesn't say that it was wrong") }
        let open = try PdfFile.open(locked, password: "s3cret !")
        try need(open.isEncrypted && open.permissionsStatus == .owner, "encrypted \(open.isEncrypted), \(open.permissionsStatus.rawValue)")
        try PdfFile.write(PdfFile.unlocked(open), to: free)
        let new = try PdfFile.open(free)
        try need(!new.isEncrypted && new.pageCount == 4 && words(new, 1) == "bravo", "\(new.isEncrypted) \(new.pageCount) \(words(new, 1))")
        let raw = try PdfFile.raw(open)
        try need(raw.pages().count == 4, "raw: \(raw.pages().count) pages")
    }

    private static func chapters() throws {
        let doc = try PdfFile.open(sample()), file = fresh(), free = fresh()
        let root = PDFOutline(), first = PDFOutline(), below = PDFOutline()
        first.label = "Third"
        first.destination = doc.page(at: 2).map { PDFDestination(page: $0, at: CGPoint(x: 0, y: 700)) }
        below.label = "Fourth"
        below.destination = doc.page(at: 3).map { PDFDestination(page: $0, at: CGPoint(x: 0, y: 700)) }
        first.insertChild(below, at: 0)
        root.insertChild(first, at: 0)
        doc.outlineRoot = root
        let link = PDFAnnotation(bounds: CGRect(x: 60, y: 60, width: 100, height: 20), forType: .link, withProperties: nil)
        if let to = doc.page(at: 1) { link.action = PDFActionGoTo(destination: PDFDestination(page: to, at: CGPoint(x: 0, y: 500))) }
        doc.page(at: 0)?.addAnnotation(link)
        try PdfFile.write(doc, to: file, password: "abc")
        func tell(_ d: PDFDocument) -> String {
            func page(_ to: PDFDestination?) -> String { to?.page.map { "\(d.index(for: $0))" } ?? "-" }
            let one = d.outlineRoot?.child(at: 0), link = d.page(at: 0)?.annotations.first { $0.type == "Link" }
            return "\(one?.label ?? "none") \(page(one?.destination)) \(one?.child(at: 0)?.label ?? "none") \(page(one?.child(at: 0)?.destination)) link \(page((link?.action as? PDFActionGoTo)?.destination ?? link?.destination))"
        }
        let locked = try PdfFile.open(file, password: "abc")
        let before = tell(locked)
        try PdfFile.write(PdfFile.unlocked(locked), to: free)
        let whole = try tell(PdfFile.open(free))
        try need(before == "Third 2 Fourth 3 link 1" && whole == before, "locked: \(before); free: \(whole)")
        try need(tell(locked) == before, "the locked PDF has changed: \(tell(locked))")
        let less = fresh()
        try PdfFile.write(PdfBinder.bind([PdfRaw(free)], [PagePlan(page: 3), PagePlan(page: 0), PagePlan(page: 1)], .first), to: less)
        let part = try tell(PdfFile.open(less))
        try need(part.hasPrefix("Third - Fourth 0"), "fewer pages: \(part)")
    }

    private static func pages() throws {
        let from = try PdfRaw(sample()), some = fresh(), all = fresh()
        try PdfFile.write(PdfBinder.take([2, 0], from: from), to: some)
        let doc = try PdfFile.open(some)
        try need(doc.pageCount == 2 && words(doc, 0) == "charlie" && words(doc, 1) == "alpha", "\(doc.pageCount) \(words(doc, 0)) \(words(doc, 1))")
        try PdfFile.write(PdfBinder.join([PdfRaw(some), from]), to: all)
        let joined = try PdfFile.open(all), order = (0..<joined.pageCount).map { words(joined, $0) }
        try need(order == ["charlie", "alpha"] + words, order.joined(separator: " "))
        let apart = try Look(image(joined, 3)).apart(Look(image(PdfFile.open(sample()), 1)))
        try need(apart < 0.5, "looks different: \(apart)")
    }

    /// Its table has the place of page two's text wrong. Whatever PDFKit makes of that and shows, the tools have to keep.
    private static func damaged() throws {
        let file = fresh(), new = fresh()
        let pages = words.prefix(3).enumerated().flatMap { i, word -> [String] in
            let text = "BT /F 20 Tf 40 200 Td (Some \(word) words) Tj ET"
            return ["<< /Type /Page /Parent 2 0 R /Contents \(5 + 2 * i) 0 R >>", "<< /Length \(text.count) >>\nstream\n\(text)\nendstream"]
        }
        var out = "%PDF-1.4\n", rows = ""
        for (i, object) in (["<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Count 3 /Kids [4 0 R 6 0 R 8 0 R] /MediaBox [0 0 300 300] /Resources << /Font << /F 3 0 R >> >> >>", "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>"] + pages).enumerated() {
            rows += String(format: "%010d 00000 n \n", out.count + (i == 6 ? 3 : 0))
            out += "\(i + 1) 0 obj\n\(object)\nendobj\n"
        }
        try Data("\(out)xref\n0 10\n0000000000 65535 f \n\(rows)trailer\n<< /Size 10 /Root 1 0 R >>\nstartxref\n\(out.count)\n%%EOF\n".utf8).write(to: file)
        do {
            _ = try PdfRaw(file)
            throw Wrong(what: "nothing noticed")
        } catch is OddPdf {}
        let doc = try PdfFile.open(file)
        try PdfFile.write(PdfBinder.join([PdfFile.raw(doc)]), to: new)
        let kept = try PdfFile.open(new), shown = (0..<doc.pageCount).map { words(doc, $0) }, now = (0..<kept.pageCount).map { words(kept, $0) }
        try need(now == shown && now.first == "alpha" && now.last == "charlie", "shown: \(shown), kept: \(now)")
    }

    private static func unfinished() async throws {
        let good = fresh("jpg"), bad = fresh("jpg"), file = fresh(), there = { FileManager.default.fileExists(atPath: file.path) }
        let picture = UIGraphicsImageRenderer(size: CGSize(width: 90, height: 60)).jpegData(withCompressionQuality: 0.8) { $0.fill(CGRect(x: 10, y: 10, width: 20, height: 20)) }
        try picture.write(to: good)
        try Data("no picture".utf8).write(to: bad)
        do {
            try PdfFile.write(pictures: [good, bad, good], to: file)
            throw Wrong(what: "a picture that can't be read is missing without a word")
        } catch let e as LibraryError { try need(e.errorDescription?.hasPrefix("Picture 2 ") == true && !there(), "\(e.errorDescription ?? "-"), a file stays: \(there())") }
        try PdfFile.write(pictures: [good, good], to: file)
        try need(PdfFile.open(file).pageCount == 2, "two pictures aren't two pages")
        try FileManager.default.removeItem(at: file)
        let from = try PdfRaw(sample()), writing = Task { try PdfFile.write(PdfBinder.join([from]), to: file) }
        writing.cancel()
        do {
            try await writing.value
            throw Wrong(what: "it isn't stopped")
        } catch is CancellationError { try need(!there(), "stopped, a part of the file stays") }
    }

    private static func opening() async throws {
        let files = PdfFiles(single: false), locked = fresh(), broken = fresh()
        try PdfFile.write(PdfFile.open(sample(2)), to: locked, password: "abc")
        try Data("no PDF".utf8).write(to: broken)
        func settled() async throws {
            for _ in 0..<200 where files.isOpening { try await Task.sleep(for: .milliseconds(50)) }
            try need(!files.isOpening, "still opening")
        }
        try files.add([sample(1), broken, locked, sample(3)].map { ToolFile(url: $0) })
        try await settled()
        try need(files.files.map(\.pages) == [1] && files.locked?.url == locked && !files.wrong && files.problem == nil, "before the password: \(files.files.map(\.pages)), \(files.problem ?? "no problem")")
        files.unlock("other")
        try await settled()
        try need(files.locked?.url == locked && files.wrong, "a wrong password isn't told")
        files.unlock("abc")
        try await settled()
        let name = broken.deletingPathExtension().lastPathComponent
        try need(files.files.map(\.pages) == [1, 2, 3] && files.locked == nil && files.problem?.contains("“\(name)") == true, "after it: \(files.files.map(\.pages)), \(files.problem ?? "no problem")")
    }

    private static func arranged() throws {
        let to = fresh(), from = try PdfRaw(sample())
        let a4 = PdfSize(width: 595, height: 842), plan = [PagePlan(page: 1), PagePlan(page: 1, turn: 90), PagePlan(page: 0, crop: PdfBox(x0: 40, y0: 40, x1: 340, y1: 200)), PagePlan(page: 2, paper: PdfSize(width: 400, height: 400), fit: true)]
        try PdfFile.write(PdfBinder.bind([from], plan, .first), to: to)
        let doc = try PdfFile.open(to)
        let sizes = (0..<doc.pageCount).map { i -> String in doc.page(at: i).map { "\(Int($0.bounds(for: .cropBox).width))x\(Int($0.bounds(for: .cropBox).height))/\($0.rotation)" } ?? "-" }
        try need(sizes == ["\(Int(a4.width))x\(Int(a4.height))/0", "595x842/90", "300x160/0", "400x400/0"], sizes.joined(separator: " "))
        try need((0..<4).map { words(doc, $0) } == ["bravo", "bravo", "alpha", "charlie"], (0..<4).map { words(doc, $0) }.joined(separator: " "))
    }

    private static let green = { (r: Int, g: Int, b: Int) in g > r + 60 && g > b + 60 }

    private static func drawings() throws {
        for turn in [0, 90, 180, 270] {
            let new = try PdfBinder.bind([PdfRaw(sample())], [PagePlan(page: 0, crop: PdfBox(x0: 20, y0: 30, x1: 420, y1: 530), turn: turn)], .first), n = new.pages()[0].number
            try new.draw(new.drawing(of: corner(new.place(new[n].dict).shown)), over: n)
            let file = fresh()
            try PdfFile.write(new, to: file)
            let shown = new.place(new[n].dict).shown, look = try Look(image(PdfFile.open(file)))
            let at = look.at(30 / shown.width, 20 / shown.height), other = look.at(1 - 30 / shown.width, 1 - 20 / shown.height)
            try need(near(at, [0, 153, 0], 60) && near(other, [255, 255, 255]), "turned \(turn): \(at), opposite \(other); it is at \(look.middle(green))")
        }
    }

    private static func paper() throws {
        let new = try PdfBinder.bind([PdfRaw(sample())], [PagePlan(page: 0, turn: 90)], .first), n = new.pages()[0].number, file = fresh(), bare = fresh()
        let shown = new.place(new[n].dict).shown
        try new.dress(n, note: "{\"back\":\"x\"}", paper: .plain(1, 0.85, 0.6), words: new.drawing(of: corner(shown)))
        try PdfFile.write(new, to: file)
        let look = try Look(image(PdfFile.open(file))), at = look.at(0.5, 0.5), mark = look.at(30 / shown.width, 20 / shown.height)
        try need(near(at, [255, 217, 153]) && near(mark, [0, 153, 0], 60), "paper \(at), mark \(mark)")
        try need(look.middle { r, g, b in r + g + b < 250 } != "nowhere", "the text has gone")
        let again = try PdfRaw(file), page = again.pages()[0].number
        try need(again.undress(page) == "{\"back\":\"x\"}", "isn't found again")
        try PdfFile.write(again, to: bare)
        let white = try Look(image(PdfFile.open(bare))).at(0.5, 0.5)
        try need(near(white, [255, 255, 255]), "stays \(white)")
    }

    // MARK: - Printing

    private static let red = { (r: Int, g: Int, b: Int) in r > g + 80 && r > b + 80 }

    /// The page as it is printed, beside the page as PDFKit shows it.
    private static func printed(_ file: URL, _ what: String, _ colour: (Int, Int, Int) -> Bool) throws {
        guard let doc = PrintDocument.file(at: file) else { throw Wrong(what: "can't be printed") }
        let ours = try Look(doc.renderer.thumbnail(0, height: 300)), theirs = try Look(image(PdfFile.open(file)))
        let a = ours.middle(colour), b = theirs.middle(colour)
        func numbers(_ s: String) -> [Double] { s.replacingOccurrences(of: ",", with: "").split(separator: " ").compactMap { Double($0) } }
        let (x, y) = (numbers(a), numbers(b))
        let same = x.count == 3 && y.count == 3 && abs(x[0] - y[0]) < 0.03 && abs(x[1] - y[1]) < 0.03 && abs(x[2] - y[2]) < max(6, y[2] * 0.3)
        try need(same, "\(what): on paper at \(a), on the screen at \(b); apart \(Int(ours.apart(theirs)))")
    }

    private static func printing() throws {
        var wrong: [String] = []
        for (turn, x, y) in [(0, 0.0, 0.0), (0, 40.0, 60.0), (90, 0, 0), (180, 40, 60), (270, 40, 60)] {
            for kind in [PDFAnnotationSubtype.square, .ink, .freeText] {
                let doc = try PdfFile.open(sample()), file = fresh()
                guard let page = doc.page(at: 0) else { throw Wrong(what: "no page") }
                if x > 0 { page.setBounds(CGRect(x: x, y: y, width: 500, height: 700), for: .mediaBox) }
                page.rotation = turn
                let box = CGRect(x: 120, y: 420, width: 160, height: 60), mark = PDFAnnotation(bounds: box, forType: kind, withProperties: nil)
                mark.color = .red
                mark.shouldPrint = true
                switch kind {
                case .square: mark.interiorColor = .red
                case .ink:
                    let line = UIBezierPath()
                    line.move(to: CGPoint(x: 10, y: 10))
                    line.addLine(to: CGPoint(x: 150, y: 50))
                    line.lineWidth = 12
                    let border = PDFBorder()
                    border.lineWidth = 12
                    mark.border = border
                    mark.add(line)
                default:
                    mark.color = .clear
                    mark.contents = "Signed"
                    mark.font = .boldSystemFont(ofSize: 30)
                    mark.fontColor = .red
                }
                page.addAnnotation(mark)
                try PdfFile.write(doc, to: file)
                do { try printed(file, "\(kind.rawValue), turned \(turn), from \(Int(x))", red) } catch let e as Wrong { wrong.append(e.what) }
            }
        }
        // All of them: which ones go wrong tells why.
        try need(wrong.isEmpty, wrong.joined(separator: "; "))
    }

    private static func fields() throws {
        let doc = try PdfFile.open(sample()), file = fresh()
        let field = PDFAnnotation(bounds: CGRect(x: 100, y: 300, width: 300, height: 60), forType: .widget, withProperties: nil)
        field.widgetFieldType = .text
        field.fieldName = "town"
        field.font = .boldSystemFont(ofSize: 40)
        field.fontColor = .red
        field.widgetStringValue = "Rivertown"
        field.shouldPrint = true
        doc.page(at: 0)?.addAnnotation(field)
        try PdfFile.write(doc, to: file)
        try printed(file, "field", red)
    }

    private static func cropped() throws {
        let to = fresh()
        try PdfFile.write(PdfBinder.bind([PdfRaw(sample())], [PagePlan(page: 0, crop: PdfBox(x0: 40, y0: 40, x1: 340, y1: 200))], .first), to: to)
        guard let doc = PrintDocument.file(at: to) else { throw Wrong(what: "can't be printed") }
        try need(doc.size(0) == CGSize(width: 300, height: 160), "\(doc.size(0))")
        let apart = try Look(doc.renderer.thumbnail(0, height: 320)).apart(Look(image(PdfFile.open(to))))
        try need(apart < 4, "looks different: \(apart)")
    }

    // MARK: - Pictures and text

    private static func pictures() throws {
        let w = 600, h = 400
        func samples(_ parts: Int) -> Data {
            var d = Data(count: w * h * parts)
            for y in 0..<h { for x in 0..<w { for p in 0..<parts { d[(y * w + x) * parts + p] = UInt8((x * (p + 1) / 3 + y / 2) % 256) } } }
            return d
        }
        for parts in [1, 3] {
            let plain = PdfPicture(data: samples(parts), isJpeg: false, width: w, height: h, parts: parts)
            guard let small = PictureShrinker.pack(plain, 300, 200, 0.7) else { throw Wrong(what: "\(parts) parts: not packed") }
            try need(small.width == 300 && small.height == 200 && small.parts == parts, "\(parts) parts: \(small.width)x\(small.height) of \(small.parts)")
            // Pixels that aren't a JPEG are packed when they are written, as here.
            let written = small.isJpeg ? small.data.count : PdfPacking.pack(small.data)?.count ?? small.data.count
            try need(written < plain.data.count / 4, "\(parts) parts: \(written) bytes, JPEG \(small.isJpeg)")
            guard small.isJpeg, let again = PictureShrinker.pack(small, 150, 100, 0.7) else { continue }
            try need(again.width == 150 && again.parts == parts, "\(parts) parts, again: \(again.width) of \(again.parts)")
        }
    }

    private static func smaller() throws {
        let file = fresh(), to = fresh(), box = CGRect(x: 0, y: 0, width: 595, height: 842)
        let photo = DemoMode.photo(.hills), format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let large = UIGraphicsImageRenderer(size: CGSize(width: 2700, height: 3600), format: format).image { _ in photo.draw(in: CGRect(x: 0, y: 0, width: 2700, height: 3600)) }
        try UIGraphicsPDFRenderer(bounds: box).writePDF(to: file) { ctx in
            ctx.beginPage()
            large.draw(in: CGRect(x: 60, y: 60, width: 475, height: 633))
            ("Some alpha words" as NSString).draw(at: CGPoint(x: 60, y: 740), withAttributes: [.font: UIFont.systemFont(ofSize: 20)])
        }
        try PdfShrinker(file).shrink(to: to, level: .optimal, scan: false, pack: PictureShrinker.pack) { _, _ in }
        func size(_ url: URL) -> Int { (try? url.resourceValues(forKeys: [.fileSizeKey]))?.fileSize ?? 0 }
        let doc = try PdfFile.open(to), apart = try Look(image(doc)).apart(Look(image(PdfFile.open(file))))
        try need(size(to) < size(file) / 2 && size(to) > 1000, "\(size(file)) → \(size(to)) bytes")
        try need(apart < 5 && words(doc, 0) == "alpha", "apart \(apart), text \(words(doc, 0))")
    }

    private static func seen() async throws {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let image = UIGraphicsImageRenderer(size: CGSize(width: 1200, height: 600), format: format).image { ctx in
            UIColor.white.setFill()
            ctx.fill(CGRect(x: 0, y: 0, width: 1200, height: 600))
            for (i, line) in ["Invoice 4711 for the garden", "Three chairs and a table"].enumerated() { (line as NSString).draw(at: CGPoint(x: 60, y: 80 + i * 200), withAttributes: [.font: UIFont.systemFont(ofSize: 60)]) }
        }
        let text = try await DocText.inPicture(image.cgImage)
        try need(text.contains("4711") && text.contains("chairs"), "“\(text)”")
    }

    private static func office() async throws {
        let word = fresh("docx"), rtf = fresh("rtf"), web = fresh("html")
        try Markdown.docx("# Heading\n\nSome **alpha** words").write(to: word)
        try Data("{\\rtf1\\ansi\\deff0{\\fonttbl{\\f0 Helvetica;}}\\f0\\fs24 Some bravo words\\par}".utf8).write(to: rtf)
        try Data("<html><head><title>x</title></head><body><p>Some charlie words</p></body></html>".utf8).write(to: web)
        for (file, word) in [(word, "alpha"), (rtf, "bravo"), (web, "charlie")] {
            let text = try await DocText.read(file).joined(separator: "|")
            try need(text.contains("Some \(word) words"), "\(file.pathExtension): “\(text.prefix(80))”")
        }
    }

    private static func library() throws {
        let folder = dir.appendingPathComponent("library", isDirectory: true), store = LibraryStore(dir: folder, pagesIn: Library.pages)
        let doc = try store.add([NewDoc(sample(), name: "Contract")])[0]
        try need(doc.pages == 4 && FileManager.default.fileExists(atPath: store.file(of: doc).path), "kept with \(doc.pages) pages")
        guard let new = try store.replace(doc.id, with: sample(2)) else { throw Wrong(what: "can't be replaced") }
        try need(new.pages == 2 && new.name == "Contract", "replaced: \(new.pages) pages, “\(new.name)”")
        let again = LibraryStore(dir: folder, pagesIn: Library.pages)
        try need(again.tree.docs.count == 1 && again.tree.docs[0].pages == 2, "read again: \(again.tree.docs.count)")
    }

    // MARK: - What the tools share

    private static func fonts() throws {
        for face in PageFont.allCases {
            for (bold, italic) in [(false, false), (true, false), (false, true), (true, true)] {
                let font = face.font(20, bold: bold, italic: italic), signs = Set(font.fontDescriptor.symbolicTraits.contains(.traitBold) ? ["bold"] : []).union(font.fontDescriptor.symbolicTraits.contains(.traitItalic) ? ["italic"] : [])
                try need(!font.fontName.hasPrefix(".") && !font.fontName.contains("SFUI") && font.pointSize == 20, "\(face.title): \(font.fontName), \(font.pointSize)")
                if !face.isHandwriting { try need(signs == Set((bold ? ["bold"] : []) + (italic ? ["italic"] : [])), "\(font.fontName): \(signs.joined(separator: " ")), wanted bold \(bold), italic \(italic)") }
            }
        }
    }

    private static func writing() throws {
        for turn in [0, 90] {
            let new = try PdfBinder.bind([PdfRaw(sample())], [PagePlan(page: 0, turn: turn)], .first), n = new.pages()[0].number, file = fresh(), shown = new.place(new[n].dict).shown
            for (i, face) in PageFont.allCases.enumerated() {
                let page = try PdfCanvas.page(shown) { _ in
                    NSAttributedString(string: "Łódź zulu\(i)", attributes: [.font: face.font(18), .foregroundColor: UIColor.red]).draw(at: CGPoint(x: 40, y: 300 + i * 25))
                }
                try new.draw(new.drawing(of: page), over: n)
            }
            try PdfFile.write(new, to: file)
            let doc = try PdfFile.open(file), text = doc.page(at: 0)?.string ?? ""
            let missing = PageFont.allCases.indices.filter { !text.contains("zulu\($0)") }.map { PageFont.allCases[$0].title }
            try need(missing.isEmpty && text.contains("Łódź") && text.contains("alpha"), "turned \(turn), not as text: \(missing.joined(separator: ", ")); “\(text.suffix(60))”")
            // By their edges: the thin fonts count too little for the middle.
            let top = 300 / shown.height, bottom = (300 + 25 * Double(PageFont.allCases.count)) / shown.height
            guard let at = try Look(image(doc)).edges(red) else { throw Wrong(what: "turned \(turn), nowhere") }
            try need(abs(at.minX - 40 / shown.width) < 0.02 && at.maxX < 0.3 && at.minY > top - 0.01 && at.minY < top + 0.04 && at.maxY > bottom - 0.06 && at.maxY < bottom + 0.03,
                     "turned \(turn), at \(at), wanted from \(top) to \(bottom)")
        }
    }

    private static func laidOut() async throws {
        let file = fresh(), paper = CGSize(width: 595, height: 842)
        let rows = (1...80).map { "<tr><td>Row \($0)</td><td>\($0 * 3)</td></tr>" }.joined()
        let body = "<div style=\"background:#00a000;height:3cm\"></div><p>Some alpha words</p><table>\(rows)</table><h1 style=\"break-before:page\">Some bravo words</h1><p dir=\"rtl\">یہ اردو ہے</p><script>document.body.innerHTML = 'charlie'</script>"
        try await HtmlPdf.write(body, to: file, paper: paper)
        let doc = try PdfFile.open(file), last = doc.pageCount - 1
        try need((3...5).contains(doc.pageCount) && words(doc, 0) == "alpha" && words(doc, last) == "bravo", "\(doc.pageCount) pages, \(words(doc, 0)), \(words(doc, last))")
        let size = doc.page(at: 0)?.bounds(for: .mediaBox).size ?? .zero, all = (0..<last).compactMap { doc.page(at: $0)?.string }.joined()
        try need(abs(size.width - 595) < 1 && abs(size.height - 842) < 1, "paper \(size)")
        let lost = (1...80).filter { !all.contains("Row \($0)") }
        try need(lost.isEmpty, "rows lost: \(lost)")
        // 2 cm of white around it, and the colour behind the words is printed.
        let look = try Look(image(doc)), edge = look.at(0.04, 0.1), inside = look.at(0.5, 0.1)
        try need(near(edge, [255, 255, 255]) && near(inside, [0, 160, 0], 50), "edge \(edge), inside \(inside)")
    }

    /// A table, 1200 by 900, with a sheet on it that lies askew; its corners are red, green, blue and black.
    private static func photo(_ corners: Corners) throws -> CGImage {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let image = UIGraphicsImageRenderer(size: CGSize(width: 1200, height: 900), format: format).image { page in
            UIColor(red: 0.3, green: 0.2, blue: 0.15, alpha: 1).setFill()
            page.fill(CGRect(x: 0, y: 0, width: 1200, height: 900))
            let sheet = UIBezierPath()
            for (i, p) in corners.all.enumerated() { if i == 0 { sheet.move(to: p) } else { sheet.addLine(to: p) } }
            sheet.close()
            UIColor.white.setFill()
            sheet.fill()
            let middle = CGPoint(x: corners.all.map(\.x).reduce(0, +) / 4, y: corners.all.map(\.y).reduce(0, +) / 4)
            for (p, colour) in zip(corners.all, [UIColor.red, .green, .blue, .black]) {
                colour.setFill()
                UIBezierPath(ovalIn: CGRect(x: p.x + (middle.x - p.x) * 0.2 - 25, y: p.y + (middle.y - p.y) * 0.2 - 25, width: 50, height: 50)).fill()
            }
        }
        guard let photo = image.cgImage else { throw Wrong(what: "no photo") }
        return photo
    }

    private static let askew = Corners([CGPoint(x: 320, y: 110), CGPoint(x: 850, y: 160), CGPoint(x: 930, y: 800), CGPoint(x: 250, y: 760)])

    private static func straight() throws {
        for size in [nil, CGSize(width: 300, height: 400)] {
            guard let flat = try photo(askew).straightened(askew, size: size) else { throw Wrong(what: "no picture") }
            let wanted = size ?? askew.size
            try need(abs(CGFloat(flat.width) - wanted.width) <= 1 && abs(CGFloat(flat.height) - wanted.height) <= 1, "\(flat.width)x\(flat.height), wanted \(wanted)")
            let look = try Look(UIImage(cgImage: flat))
            // Where the marks are, seen straight from above, was worked out by hand.
            let at = [(0.108, 0.123), (0.886, 0.126), (0.906, 0.919), (0.088, 0.922)].map { look.at($0, $1) }, middle = look.at(0.5, 0.5), edge = look.at(0.01, 0.5)
            let right = zip(at, [[255, 0, 0], [0, 255, 0], [0, 0, 255], [0, 0, 0]]).allSatisfy { near($0, $1, 60) }
            try need(right && near(middle, [255, 255, 255]) && near(edge, [255, 255, 255]), "marks \(at), middle \(middle), edge \(edge)")
        }
    }

    private static func found() throws {
        guard let seen = try PaperFinder.find(photo(askew)) else { throw Wrong(what: "nothing found") }
        let far = zip(seen.all, askew.all).map { Int($0.far($1)) }
        try need(far.allSatisfy { $0 < 30 }, "\(far) pixels away")
    }

    private static func signatures() throws {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let ink = UIGraphicsImageRenderer(size: CGSize(width: 300, height: 100), format: format).image { page in
            UIColor.black.setFill()
            page.fill(CGRect(x: 100, y: 40, width: 100, height: 20))
        }
        guard let image = ink.cgImage else { throw Wrong(what: "no ink") }
        let before = SignatureStore.list(), new = try SignatureStore.save(image, Argb(0xFF0000FF))
        try need(SignatureStore.list() == [new] + before, "not first on the list")
        let look = try Look(new.picture()), at = look.at(0.5, 0.5), beside = look.at(0.1, 0.5)
        try need(near(at, [0, 0, 255]) && near(beside, [255, 255, 255]) && new.width == 300, "ink \(at), beside \(beside)")
        try SignatureStore.delete(new)
        try need(SignatureStore.list() == before, "still on the list")
        SignatureStore.back(new)
        try need(SignatureStore.list() == [new] + before, "doesn't come back")
        try SignatureStore.delete(new)
        SignatureStore.cleanUp()
        try need(SignatureStore.list() == before && !FileManager.default.fileExists(atPath: new.file.path(percentEncoded: false)), "stays")
    }
}
