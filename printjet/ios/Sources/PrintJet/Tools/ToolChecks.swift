import CoreImage
import PDFKit
import SwiftUI

/**
 `-PJScreen tool-checks`: what only an iPhone can run of the tools, tried on made-up documents. The
 rest is checked by Tests/run-*.sh. What failed stands first. `tool-checks-rest` goes on where that was
 closed: on a slow computer the picture is taken before the last ones are done.
 */
struct ToolChecksScreen: View {
    private let goesOn: Bool
    @State private var lines: [ToolChecks.Line] = []
    @State private var done = false

    init(goesOn: Bool = false) { self.goesOn = goesOn }

    var body: some View {
        let failed = lines.filter { $0.problem != nil }
        ScrollView {
            VStack(alignment: .leading, spacing: 10) {
                Text(done ? "\(lines.count - failed.count) passed, \(failed.count) failed" : "Running, \(lines.count) so far…").font(.headline)
                ForEach(failed) { line in
                    (Text(line.name + "  ").font(.caption.weight(.semibold)).foregroundStyle(.red) + Text(line.problem ?? "").font(.caption2.monospaced()))
                }
                ForEach(lines.filter { $0.problem == nil && $0.note != nil }) { line in Text("\(line.name): \(line.note ?? "")").font(.caption2) }
                Text(lines.filter { $0.problem == nil }.map(\.name).joined(separator: " · ")).font(.caption2).foregroundStyle(.secondary)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(16)
        }
        .task {
            await ToolChecks.run(goesOn) { lines.append($0) }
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
        /// Something to know of a check that passed, such as which way led there.
        var note: String?
    }

    /// What the check that runs now has to tell.
    private static var note: String?

    /// What a check found wrong.
    private struct Wrong: Error { var what: String }

    private static func need(_ right: Bool, _ otherwise: @autoclosure () -> String) throws { if !right { throw Wrong(what: otherwise()) } }

    /// The names of those that have passed, for the next start.
    private static let passed = "toolChecksPassed"

    static func run(_ goesOn: Bool, _ tell: (Line) -> Void) async {
        let known = UserDefaults.standard
        if !goesOn { known.removeObject(forKey: passed) }
        for (name, check) in checks + SignatureChecks.all + SpeakTrials.all + RemindTrials.all {
            let before = known.stringArray(forKey: passed) ?? []
            if before.contains(name) {
                tell(Line(name: name))
                continue
            }
            var problem: String?
            note = nil
            do { try await check() } catch let wrong as Wrong { problem = wrong.what } catch { problem = "\(error)" }
            if problem == nil { known.set(before + [name], forKey: passed) }
            tell(Line(name: name, problem: problem, note: note))
            await Task.yield()
        }
    }

    private static let checks: [(String, @MainActor () async throws -> Void)] = [
        ("a password locks, opens and comes off", password),
        ("chapters and links stay without the password", chapters),
        ("ID cards keep their real size with a password and without", realSize),
        ("pages taken out and joined", pages),
        ("a damaged PDF keeps what it shows", damaged),
        ("what can't be finished leaves no file", unfinished),
        ("PDFs are opened one after the other", opening),
        ("a page twice, turned, cropped and on other paper", arranged),
        ("a drawing lands right on turned pages", drawings),
        ("coloured paper behind a page", paper),
        ("Pages shows a page as its PDF has it", shownAsWritten),
        ("numbers and footer are known again after a password", numbered),
        ("what follows a PIN closes when PrintJet is left", leaving),
        ("deleting for good, side 2 and the print screen ask for the PIN", again),
        ("what a copy of a PDF can't keep is known", traits),
        ("signatures and comments are printed", printing),
        ("filled-in fields are printed", fields),
        ("only what a page shows is printed", cropped),
        ("pictures are packed again", pictures),
        ("a PDF gets smaller", smaller),
        ("text in a picture is read", seen),
        ("a scan with a footer is read", footer),
        ("Word, RTF and web files are read", office),
        ("My files keeps, replaces and bins", library),
        ("the fonts for pages are in the app", fonts),
        ("writing on a page stays text", writing),
        ("PrintJet's own pages are laid out", laidOut),
        ("a photographed sheet becomes straight", straight),
        ("a sheet is found in a photo", found),
        ("signatures are kept and deleted", signatures),
        ("an ID card is cut out and printed at its real size", idCard),
        ("codes in pictures are read", codes),
        ("a measurement is drawn, and its PDF can be searched", measurement),
        ("coins are counted, and the page says how many", counting),
        ("a number has a dark edge without thorns", numbers),
        ("a scan's small pictures are there first", previews),
        ("the words of a PDF have their places", ConvertTrials.places),
        ("also on turned pages", ConvertTrials.turned),
        ("Hebrew is read from the right", ConvertTrials.hebrew),
        ("Arabic in PrintJet's own PDFs can be found", ConvertTrials.arabic),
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
        let plain = fresh()
        try PdfFile.write(doc, to: plain)
        try PdfFile.write(PdfFile.open(plain), to: file, password: "abc")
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

    /// Two pages of cards: locked, locked anew, and open again; and one of the pages alone, which the mark isn't for.
    private static func realSize() throws {
        let picture = UIGraphicsImageRenderer(size: CGSize(width: 86, height: 54)).jpegData(withCompressionQuality: 0.8) { $0.fill(CGRect(x: 0, y: 0, width: 86, height: 54)) }
        let made = fresh(), locked = fresh(), anew = fresh(), free = fresh(), one = fresh(), layout = IdLayout(.card, .a4, wide: [true])
        try PdfFile.write(IdPdf.make([layout, layout]) { _, _ in IdPdf.Placed(jpeg: picture) }, to: made)
        let doc = try PdfFile.open(made)
        try PdfFile.write(doc, to: locked, password: "abc")
        let first = try PdfFile.open(locked, password: "abc")
        try PdfFile.write(first, to: anew, password: "another")
        let second = try PdfFile.open(anew, password: "another")
        try PdfFile.write(PdfFile.unlocked(second), to: free)
        try PdfFile.write(PdfBinder.take([0], from: PdfFile.raw(second)), to: one)
        let all = try [doc, first, second, PdfFile.open(free), PdfFile.open(one)].map(PdfFile.isRealSize)
        try need(all == [true, true, true, true, false], "as made, locked, locked anew, open again, one page: \(all)")
        let seen = try Look(image(second)).apart(Look(image(doc)))
        try need(seen < 0.5, "looks different: \(seen)")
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
        try write(["<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Count 3 /Kids [4 0 R 6 0 R 8 0 R] /MediaBox [0 0 300 300] /Resources << /Font << /F 3 0 R >> >> >>", "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>"] + pages, to: file, wrong: 7)
        do {
            _ = try PdfRaw(file)
            throw Wrong(what: "nothing noticed")
        } catch is OddPdf {}
        let doc = try PdfFile.open(file)
        try PdfFile.write(PdfBinder.join([PdfFile.raw(doc)]), to: new)
        let kept = try PdfFile.open(new), shown = (0..<doc.pageCount).map { words(doc, $0) }, now = (0..<kept.pageCount).map { words(kept, $0) }
        try need(now == shown && now.first == "alpha" && now.last == "charlie", "shown: \(shown), kept: \(now)")
    }

    /// A PDF of these objects, the first one its root. [wrong]: one whose place its table has wrong.
    private static func write(_ objects: [String], to file: URL, wrong: Int? = nil) throws {
        var out = "%PDF-1.4\n", rows = ""
        for (i, object) in objects.enumerated() {
            rows += String(format: "%010d 00000 n \n", out.count + (i + 1 == wrong ? 3 : 0))
            out += "\(i + 1) 0 obj\n\(object)\nendobj\n"
        }
        let size = objects.count + 1
        try Data("\(out)xref\n0 \(size)\n0000000000 65535 f \n\(rows)trailer\n<< /Size \(size) /Root 1 0 R >>\nstartxref\n\(out.count)\n%%EOF\n".utf8).write(to: file)
    }

    /// Signed, and with a file attached. A copy keeps that file, unless PDFKit has to write a damaged PDF anew.
    private static func traits() async throws {
        let objects = [
            "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [4 0 R] /SigFlags 3 >> /Names << /EmbeddedFiles << /Names [(a.txt) 6 0 R] >> >> >>",
            "<< /Type /Pages /Count 1 /Kids [3 0 R] /MediaBox [0 0 300 300] >>", "<< /Type /Page /Parent 2 0 R /Annots [4 0 R] >>",
            "<< /Type /Annot /Subtype /Widget /FT /Sig /T (Name) /Rect [0 0 9 9] /P 3 0 R /V 5 0 R >>", "<< /Type /Sig /Filter /Adobe.PPKLite /SubFilter /adbe.pkcs7.detached /Contents <00> /ByteRange [0 1 2 3] >>",
            "<< /Type /Filespec /F (a.txt) /EF << /F 7 0 R >> >>", "<< /Type /EmbeddedFile /Length 5 >>\nstream\nhello\nendstream",
        ]
        let whole = fresh(), broken = fresh()
        try write(objects, to: whole)
        try write(objects, to: broken, wrong: 7)
        let plain = try await PdfFile.traits(PdfFile.open(sample())), first = try await PdfFile.traits(PdfFile.open(whole)), second = try await PdfFile.traits(PdfFile.open(broken))
        try need(plain == PdfTraits() && first == PdfTraits(isSigned: true) && second == PdfTraits(isSigned: true, losesFiles: true), "ordinary: \(plain), signed: \(first), damaged: \(second)")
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

    /// The document as Pages has it once it is open.
    private static func edit(_ from: PDFDocument, in folder: URL) throws -> PagesEdit {
        let (base, found) = try PagesSources.open(from, unmark: false, in: folder)
        return PagesEdit(base: base, pages: found.pages.enumerated().map { i, size in PagesPage(id: i, part: PagesPart(file: base, index: i, width: size.width, height: size.height), back: found.backs[i]) }, numbers: found.numbers, footer: found.footer)
    }

    /// A page cut, turned, on its own and on other paper, with a footer: the picture in the grid beside the finished PDF.
    private static func shownAsWritten() async throws {
        var edit = try Self.edit(PdfFile.open(sample(1)), in: ToolFolder.new()), footer = PagesFooter(), wrong: [String] = []
        (footer.text, footer.colour) = ("A footer", Argb(0xFFE00000))
        edit.footer = footer
        // Its text begins near the left upper corner, so that a page turned or cut wrongly shows.
        edit.pages[0].crop = PagesCrop(corners: Corners(CGRect(x: 40, y: 30, width: 400, height: 250)))
        for (turn, size) in [(0, nil), (90, nil), (180, nil), (270, nil), (90, PagesSize.a5)] as [(Int, PagesSize?)] {
            (edit.pages[0].turn, edit.pages[0].size, edit.pages[0].fit) = (turn, size, true)
            let page = edit.pages[0], file = fresh()
            try PdfFile.write(PagesFile.make(edit, .phone), to: file)
            guard let picture = await PagesPictures().of(page, 600), let written = try image(PdfFile.open(file)) else { throw Wrong(what: "turned \(turn): no picture") }
            let seen = UIGraphicsImageRenderer(size: picture.size).image { out in
                picture.draw(at: .zero)
                PagesLine.draw(PagesSetter.phone.on(0, of: 1, page.shown, nil, footer).lines, in: out.cgContext, scale: picture.size.width / page.shown.width)
            }
            let ours = try Look(seen, 400, 400), theirs = try Look(written, 400, 400)
            for (what, colour) in [("text", { max($0, $1, $2) < 130 }), ("footer", red)] as [(String, (Int, Int, Int) -> Bool)] {
                let a = ours.edges(colour), b = theirs.edges(colour)
                let same = a.flatMap { a in b.map { b in [a.minX - b.minX, a.maxX - b.maxX, a.minY - b.minY, a.maxY - b.maxY].allSatisfy { abs($0) < 0.015 } } } ?? false
                if !same { wrong.append("turned \(turn), \(size?.title ?? "own size"), \(what): shown at \(a.map { "\($0)" } ?? "nowhere"), in the PDF at \(b.map { "\($0)" } ?? "nowhere")") }
            }
            if abs(picture.size.width / picture.size.height - written.size.width / written.size.height) > 0.01 { wrong.append("turned \(turn): \(picture.size) and \(written.size)") }
        }
        try need(wrong.isEmpty, wrong.joined(separator: "; "))
    }

    /// PrintJet is left between the PIN and what follows it.
    private static func leaving() async throws {
        let desk = PinDesk.shared
        func soon() async { try? await Task.sleep(for: .milliseconds(800)) }
        let new = Task { await desk.ask(PinScreen(title: "A new PIN", ends: true) { _ in nil }) }
        await soon()
        try need(desk.screen != nil, "the first question doesn't show")
        desk.left()
        let first = await new.value
        try need(first == nil && desk.screen == nil, "a new PIN can still be made")
        let kept = Task { await desk.say("The false PIN is on", "", go: "Keep it", stop: "Turn off", whenLeft: true) }
        await soon()
        desk.left()
        let isKept = await kept.value
        try need(isKept && desk.note == nil, "leaving turns the false PIN off")
        let old = Task { await desk.ask(PinScreen(title: "The old PIN") { _ in nil }) }
        await soon()
        desk.left()
        try need(desk.screen != nil, "the question for a PIN has gone, too")
        if let scene = LockWindow.scene { desk.drop(scene) }
        let nobody = await old.value
        try need(nobody == nil, "it was answered")
    }

    /// A document of the Safe, for one who doesn't know the PIN, and for one who does.
    private static func again() async throws {
        let library = Library.shared, locks = Locks.shared, state = AppState.shared, desk = PinDesk.shared
        func soon() async { try? await Task.sleep(for: .milliseconds(1200)) }
        func cancel(_ what: String) async throws {
            for _ in 0..<30 where desk.screen == nil { try? await Task.sleep(for: .milliseconds(100)) }
            try need(desk.screen != nil, "\(what): no PIN is asked for")
            if let scene = LockWindow.scene { desk.drop(scene) }
            await soon()
        }
        let safe = locks.state.safe, options = state.options
        try locks.change { $0.safe = Pins.keep("2468") }
        let doc = try library.change { try $0.add([NewDoc(sample(), name: "From the Safe")], to: LibraryStore.safe)[0] }
        defer {
            (state.job, state.options) = (nil, options)
            state.closeDocument()
            library.delete([doc], forGood: true)
            locks.entered(OpenPins())
            try? locks.change { $0.safe = safe }
        }

        DeletedFiles.deleteForGood([doc])
        try await cancel("deleting for good")
        try need(library[doc.id] != nil, "it is deleted without the PIN")

        // Its file is missing: with the PIN, PrintJet says that side 2 was lost, and no printer is asked.
        state.installDemoBacks(title: PublicName.locked, sheets: 1, docs: [doc.id], printer: DemoMode.printers[0])
        let side = Task { await state.printBacks() }
        try await cancel("side 2")
        await side.value
        try need(state.pendingBacks != nil && state.job == nil, "side 2 goes out without the PIN")

        guard let print = PrintDocument.file(at: library.file(of: doc)) else { throw Wrong(what: "it can't be printed") }
        print.origin = library.origin(of: [doc])
        state.open(print)
        locks.closePrint(nil)
        try await cancel("the print screen")
        try need(state.document == nil && state.pendingBacks != nil, "the document still shows, or its side 2 is gone")

        state.open(print)
        state.options.copies = 3
        locks.entered(OpenPins(safe: LibraryStore.safe))
        locks.closePrint(nil)
        await soon()
        try need(state.document === print && state.options.copies == 3 && desk.screen == nil, "with the PIN, the print screen isn't as it was")
        await state.printBacks()
        try need(state.pendingBacks == nil, "side 2 asks once more")
    }

    /// If the note on them were lost with the password, new numbers would lie over the old ones.
    private static func numbered() throws {
        let folder = ToolFolder.new(), plain = fresh(), locked = fresh()
        var edit = try Self.edit(PdfFile.open(sample(2)), in: folder), footer = PagesFooter()
        footer.text = "Größe 漢字"
        (edit.numbers, edit.footer, edit.pages[1].back) = (PagesNumbers(), footer, .plain(Argb(0xFFFFEECC)))
        try PdfFile.write(PagesFile.make(edit, .phone), to: plain)
        try PdfFile.write(PdfFile.open(plain), to: locked, password: "abc")
        let written = try PdfFile.raw(PdfFile.open(locked, password: "abc")), first = written.pages()[0].dict
        let again = try Self.edit(PdfFile.open(locked, password: "abc"), in: folder)
        try need(again.numbers?.note == edit.numbers?.note && again.footer?.note == edit.footer?.note && again.pages.map(\.back) == edit.pages.map(\.back),
                 "numbers \(again.numbers != nil), footer \(again.footer?.text ?? "none"), paper \(again.pages.map { $0.back != nil }); a page has \(first.keys.sorted()) and draws “\(String(decoding: (written.content(first) ?? Data()).prefix(120), as: UTF8.self))”")
        let left = try PdfFile.open(again.base).page(at: 0)?.string ?? ""
        try need(!left.contains("Größe"), "the old footer stays: \(left)")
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

    /// Its footer is all that the PDF itself says; a page with a heading and a picture without words keeps its own.
    private static func footer() async throws {
        func file(_ own: String, _ words: [String]) throws -> URL {
            let format = UIGraphicsImageRendererFormat()
            format.scale = 1
            let scan = UIGraphicsImageRenderer(size: CGSize(width: 1190, height: 1600), format: format).image { ctx in
                UIColor.white.setFill()
                ctx.fill(CGRect(x: 0, y: 0, width: 1190, height: 1600))
                for (i, line) in words.enumerated() { (line as NSString).draw(at: CGPoint(x: 100, y: 150 + i * 150), withAttributes: [.font: UIFont.systemFont(ofSize: 50)]) }
            }
            let to = fresh("pdf")
            try UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: 595, height: 842)).writePDF(to: to) { ctx in
                ctx.beginPage()
                scan.draw(in: CGRect(x: 0, y: 0, width: 595, height: 800))
                (own as NSString).draw(at: CGPoint(x: 60, y: 810), withAttributes: [.font: UIFont.systemFont(ofSize: 12)])
            }
            return to
        }
        let scan = try file("Scanned with an app", ["Invoice 4711 for the garden", "Three chairs and a table", "To be paid by the end of March"])
        let read = try await DocText.read(scan).joined()
        try need(read.contains("4711") && read.contains("chairs"), "the scan says “\(read)”")
        let reader = try TextReader(scan), own = await reader.own(0), page = try await reader.read(0, TextLanguages())
        try need(own == nil && page.text.contains("4711"), "Get text says “\(page.text)”")
        let title = try await DocText.read(try file("The garden in spring 2027", [])).joined()
        try need(title == "The garden in spring 2027", "the title page says “\(title)”")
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

    /// A red card with a green end, askew on a blue table, onto A4 and onto the printer's sheet with its margins.
    private static func idCard() async throws {
        let size = CGSize(width: 1600, height: 1200), format = UIGraphicsImageRendererFormat()
        let corners = Corners([CGPoint(x: 260, y: 240), CGPoint(x: 1340, y: 300), CGPoint(x: 1300, y: 960), CGPoint(x: 220, y: 900)])
        format.scale = 1
        let photo = fresh("jpg"), work = ToolFolder.new()
        try UIGraphicsImageRenderer(size: size, format: format).jpegData(withCompressionQuality: 0.95) { ctx in
            UIColor(red: 0.1, green: 0.2, blue: 0.7, alpha: 1).setFill()
            ctx.fill(CGRect(origin: .zero, size: size))
            func fill(_ colour: UIColor, _ points: [CGPoint]) {
                let path = UIBezierPath()
                path.move(to: points[0])
                points.dropFirst().forEach(path.addLine)
                path.close()
                colour.setFill()
                path.fill()
            }
            fill(.red, corners.all)
            fill(.green, [corners.topLeft, CGPoint(x: 476, y: 252), CGPoint(x: 436, y: 912), corners.bottomLeft])
        }.write(to: photo)
        var side = try IdPictures.take(photo, into: work, .card, chosen: false)
        try need(side.size == size, "kept at \(side.size)")
        let found = ScanImaging.load(side.file, maxPixels: 1000).flatMap { PaperFinder.find($0) { IdSide.fits($0, .card) } }
        note = "found \(found?.way.rawValue ?? "nowhere")"
        try need(zip(side.corners.all, corners.all).allSatisfy { $0.far($1) < 40 }, "\(note ?? "") at \(side.corners.all)")
        side.corners = corners
        var state = IdState()
        state.rounded = false
        state.pages = [[side]]
        let layout = IdLayout(.card, .a4, wide: [side.isWide]), to = fresh(), shown = state
        try PdfFile.write(IdPdf.make([layout]) { _, i in
            guard let jpeg = try UIImage(cgImage: IdPictures.onPage(side, layout.places[i], shown)).jpegData(compressionQuality: 0.9) else { throw Wrong(what: "no picture of the card") }
            return IdPdf.Placed(jpeg: jpeg)
        }, to: to)
        guard let doc = PrintDocument.file(at: to) else { throw Wrong(what: "can't be printed") }
        var options = PrintOptions()
        options.paper = .a4
        guard let face = doc.previewFaces(options: options, selected: []).first else { throw Wrong(what: "no sheet") }
        // Four dots for a millimetre.
        let sheet = try Look(doc.renderer.sheet(face: face, options: options, longSide: 2376), 840, 1188)
        guard let card = sheet.edges({ r, g, b in r + g > 200 && b < 90 }), let end = sheet.edges({ r, g, b in g > 170 && r < 90 && b < 90 }) else { throw Wrong(what: "no card on the sheet") }
        let wide = card.width * 210, high = card.height * 297, green = end.width * 210
        try need(abs(wide - 84.84) < 0.8 && abs(high - 52.83) < 0.8, String(format: "%.1f by %.1f mm on paper", wide, high))
        try need(abs(green - 84.84 / 5) < 1.5 && abs(end.minX - card.minX) < 0.01, String(format: "its end is %.1f mm wide", green))
        try? FileManager.default.removeItem(at: work)
    }

    /// A QR code and a bar code, with an edge and cut out closely, dark on light and light on dark; and a page of text has none.
    private static func codes() async throws {
        func code(_ kind: String, _ text: String, edge: CGFloat, dark: Bool) throws -> URL {
            guard let filter = CIFilter(name: kind) else { throw Wrong(what: "no \(kind)") }
            filter.setValue(Data(text.utf8), forKey: "inputMessage")
            guard let small = filter.outputImage, let cg = CIContext().createCGImage(small, from: small.extent) else { throw Wrong(what: "\(kind) draws nothing") }
            let format = UIGraphicsImageRendererFormat(), size = CGSize(width: small.extent.width * 6, height: small.extent.height * 6), to = fresh("png")
            format.scale = 1
            try UIGraphicsImageRenderer(size: CGSize(width: size.width + 2 * edge, height: size.height + 2 * edge), format: format).pngData { ctx in
                UIColor.white.setFill()
                ctx.fill(CGRect(x: 0, y: 0, width: size.width + 2 * edge, height: size.height + 2 * edge))
                ctx.cgContext.interpolationQuality = .none
                UIImage(cgImage: cg).draw(in: CGRect(x: edge, y: edge, width: size.width, height: size.height))
                if dark { ctx.fill(CGRect(x: 0, y: 0, width: size.width + 2 * edge, height: size.height + 2 * edge), blendMode: .difference) }
            }.write(to: to)
            return to
        }
        var wrong: [String] = []
        for (kind, text) in [("CIQRCodeGenerator", "https://example.com/menu?table=12"), ("CICode128BarcodeGenerator", "PJ-20261223")] {
            for (edge, dark) in [(CGFloat(120), false), (0, false), (120, true)] {
                let file = try code(kind, text, edge: edge, dark: dark), read = try await aside { try CodesReader.read(file) }
                if edge > 0, !dark { note = (note.map { $0 + "; " } ?? "") + "\(kind): " + CodesReader.report(file) }
                if read != text { wrong.append("\(kind), edge \(Int(edge)), \(dark ? "light on dark" : "dark on light"): \(read ?? "nothing")") }
            }
        }
        let page = fresh("jpg")
        guard let text = try image(PdfFile.open(sample()))?.jpegData(compressionQuality: 0.9) else { throw Wrong(what: "no page") }
        try text.write(to: page)
        if let read = try await aside({ try CodesReader.read(page) }) { wrong.append("a page of text says \(read)") }
        try need(wrong.isEmpty, (wrong + [note ?? ""]).joined(separator: "; "))
    }

    /// The dark edge of a number stays as near to its digits as it is wide: no thorns at the corners of a 1 or a 2.
    private static func numbers() throws {
        let format = UIGraphicsImageRendererFormat(), size = CGSize(width: 400, height: 200), font = UIFont.systemFont(ofSize: 100, weight: .bold)
        format.scale = 1
        for words in ["1", "2", "7", "12", "20"] {
            let look = try Look(UIGraphicsImageRenderer(size: size, format: format).image { ctx in
                UIColor(red: 0, green: 0.8, blue: 0, alpha: 1).setFill()
                ctx.fill(CGRect(origin: .zero, size: size))
                CountInk.number(words, font, CGPoint(x: 200, y: 100), ctx.cgContext)
            })
            guard let white = look.edges({ r, g, b in r > 200 && b > 200 }), let dark = look.edges({ r, g, b in g < 150 && r < 100 }) else { throw Wrong(what: "\(words) isn't drawn") }
            let far = [(white.minX - dark.minX) * 400, (dark.maxX - white.maxX) * 400, (white.minY - dark.minY) * 200, (dark.maxY - white.maxY) * 200]
            try need(far.allSatisfy { $0 > 6 && $0 < 13 }, "\(words): the edge is \(far.map { Int($0.rounded()) }) wide")
            try need(abs(white.midX - 0.5) < 0.03 && abs(white.midY - 0.5) < 0.05, "\(words) stands at \(white)")
        }
    }

    /// A page of a scan and its filters: the small pictures don't wait for the large one.
    private static func previews() async throws {
        guard let file = await DocScanDemo.files().first else { throw Wrong(what: "no page") }
        let page = DocScanPage(url: file.url), start = ContinuousClock.now
        let large = Task { await ScanImaging.preview(page, edge: 1800) }
        for filter in ScanFilter.allCases { try need(await ScanImaging.preview(page.with { $0.look = ScanLook(filter: filter) }, edge: 240) != nil, "no picture for \(filter.label)") }
        let small = ContinuousClock.now - start
        try need(await large.value != nil, "no large picture")
        note = "\(ScanFilter.allCases.count) small ones after \(small.formatted(.units(allowed: [.milliseconds])))"
    }

    /// A closed shape on every sheet, as a PDF and as a picture with 300 dots an inch.
    private static func counting() async throws {
        let model = CountModel()
        await model.demo(.page)
        try need(model.desk.total == 23, "\(model.desk.total) of 23 coins")
        try need(model.job.problem == nil, model.job.problem ?? "")
        for paper in CountPage.Paper.allCases {
            model.desk.page.paper = paper
            model.desk.page.lying = paper == .letter
            guard let file = try await model.make().first, let page = PDFDocument(url: file)?.page(at: 0) else { throw Wrong(what: "\(paper.title) can't be opened") }
            let text = page.string ?? "", box = page.bounds(for: .mediaBox).size
            try need(text.contains("Objects:") && text.contains("23"), "\(paper.title): the PDF says “\(text)”")
            try need((box.width > box.height) == (paper == .letter), "\(paper.title): the page is \(box)")
        }
    }

    private static func measurement() async throws {
        let shape = Measured(places: [(0, 0), (4, 1), (3.4, 3.4), (1.6, 3.8)].map { MeasurePlace(x: $0.0, y: $0.1) }, closed: true)
        for sheet in MeasureSheet.allCases {
            let drawing = MeasureDrawing(shape, .m, sheet, lying: sheet == .legal), pdf = fresh("pdf"), jpg = fresh("jpg")
            try await aside {
                try MeasureInk.write(drawing, to: pdf)
                try MeasureInk.write(drawing, to: jpg)
            }
            guard let page = PDFDocument(url: pdf)?.page(at: 0), let picture = UIImage(contentsOfFile: jpg.path) else { throw Wrong(what: "\(sheet.title) can't be opened") }
            let box = page.bounds(for: .mediaBox).size, text = page.string ?? ""
            try need(abs(box.width - drawing.size.width) < 1 && abs(box.height - drawing.size.height) < 1, "\(sheet.title): the page is \(box), not \(drawing.size)")
            try need(text.contains("Total length") && text.contains("Area"), "\(sheet.title): the PDF says “\(text)”")
            try need(abs(picture.size.width * picture.scale - drawing.size.width * 300 / 72) < 1, "\(sheet.title): the picture is \(picture.size)")
        }
    }
}
