import PDFKit
import UIKit
import Vision

extension Ocr {
    /**
     The lines in a picture, each cut where there is as much room as between columns. [languages] are
     what to look for, as Vision names them, the first before the others; empty: it finds that out.
     */
    static func pieces(in image: CGImage, languages: [String], priority: TaskPriority = .userInitiated) async throws -> [[OcrLine]] {
        let request = VNRecognizeTextRequest()
        request.recognitionLevel = .accurate
        request.usesLanguageCorrection = true
        request.automaticallyDetectsLanguage = languages.isEmpty
        if !languages.isEmpty { request.recognitionLanguages = languages }
        let work = Task.detached(priority: priority) {
            do { try VNImageRequestHandler(cgImage: image).perform([request]) } catch {
                try Task.checkCancellation()
                throw LibraryError("The text couldn't be read. Try again.")
            }
            let ratio = CGFloat(image.width) / CGFloat(max(1, image.height))
            var lines: [[OcrLine]] = []
            for seen in request.results ?? [] {
                guard let best = seen.topCandidates(1).first else { continue }
                func piece(_ text: String, _ b: CGRect) -> OcrLine { OcrLine(text: text, box: CGRect(x: b.minX, y: 1 - b.maxY, width: b.width, height: b.height), sure: best.confidence) }
                let words: [Substring] = best.string.split(whereSeparator: \.isWhitespace)
                var placed: [OcrLine] = []
                for word in words {
                    guard let found = try? best.boundingBox(for: word.startIndex..<word.endIndex) else { break }
                    placed.append(piece(String(word), found.boundingBox))
                }
                // Without a place for every word the line stays whole.
                let isPlaced = words.count > 1 && placed.count == words.count
                lines.append(isPlaced ? TextLayout.pieces(placed, ratio: ratio) : [piece(best.string, seen.boundingBox)])
            }
            return lines
        }
        return try await withTaskCancellationHandler { try await work.value } onCancel: {
            work.cancel()
            request.cancel()
        }
    }
}

extension TextLanguages {
    /// All that can be chosen on this iPhone.
    static let offered = TextLanguage.offered(phone: (try? VNRecognizeTextRequest().supportedRecognitionLanguages()) ?? [], ai: Claude.isAvailable)

    private static let key = "textLanguages"

    static var now: TextLanguages {
        get { TextLanguages(kept: UserDefaults.standard.string(forKey: key), offered: offered) }
        set { UserDefaults.standard.set(newValue.kept, forKey: key) }
    }
}

/**
 Reads the pages of one PDF, away from the main thread: what a page says itself, or what the iPhone's
 reader or Claude sees on it. The PDF is opened for this alone, as PDFKit works on one thing at a time.
 */
actor TextReader {
    private let doc: PDFDocument
    /// The same object by object; nil for a PDF that isn't as it should be.
    private let raw: PdfRaw?
    private let dicts: [[String: PdfObject]]

    /// The own text of pages where more may be seen (TextOwn).
    private var parts: [Int: TextPage] = [:]

    init(_ file: URL) throws {
        doc = try PdfFile.open(file)
        raw = try? PdfRaw(file)
        dicts = raw?.pages().map(\.dict) ?? []
    }

    var pages: Int { doc.pageCount }

    func picture(_ n: Int, edge: CGFloat) -> CGImage? { autoreleasepool { doc.page(at: n).flatMap { DocText.image(of: $0, edge: edge) } } }

    // MARK: - The page's own text

    /// What the PDF says on page [n] where `own` has nothing, because more may be seen there: better than nothing if that can't be read.
    func part(_ n: Int) -> TextPage? { parts[n] }

    /// What the PDF says on page [n]; nil if that is next to nothing, or may be only a part.
    func own(_ n: Int) -> TextPage? {
        guard let page = doc.page(at: n), let text = page.string, TextOwn.count(text) >= TextOwn.few else { return nil }
        let box = page.bounds(for: .cropBox), turn = page.rotation, size = turn % 180 == 0 ? box.size : CGSize(width: box.height, height: box.width)
        guard size.width > 0, size.height > 0 else { return nil }
        let ratio = size.width / size.height
        var lines: [[OcrLine]] = []
        for line in Self.words(text, on: page) ?? Self.lines(on: page) {
            let words: [OcrLine] = line.map { OcrLine(text: $0.text, box: TextBox($0.box, on: box, turn: turn).rect, sure: 1) }
            lines.append(TextLayout.pieces(words, ratio: ratio))
        }
        let unseen = raw.map { dicts.indices.contains(n) && TextUnseen.isUnseen(dicts[n], in: $0) } ?? false
        let out = TextLayout.page(lines, size: size, source: unseen ? .unseen : .seen)
        // A scan that was read before may say little, but that is all of it.
        if !unseen, !out.isEmpty, DocText.isPart(text, page) {
            parts[n] = out
            return nil
        }
        return out.isEmpty ? nil : out
    }

    private typealias Word = (text: String, box: CGRect)

    /// Every word with its place, line by line; nil if PDFKit doesn't find one of them again.
    private static func words(_ text: String, on page: PDFPage) -> [[Word]]? {
        /// The words from [at] on, if they are [word].
        func found(_ word: String, _ at: Int) -> (at: Int, box: CGRect)? {
            guard let part = page.selection(for: NSRange(location: at, length: word.utf16.count)), part.string?.trimmingCharacters(in: .whitespacesAndNewlines) == word else { return nil }
            let box = part.bounds(for: page)
            guard box.height > 0 else { return nil }
            // The dots of an Arabic letter can be signs of their own that take no room. For one of them the page's words aren't given up.
            return (at, box.width > 0 ? box : box.insetBy(dx: -0.1, dy: 0))
        }
        var out: [[Word]] = [], breaks = 0, counted = text.startIndex
        for line in text.split(whereSeparator: \.isNewline) {
            for sign in text[counted..<line.startIndex] where sign.isNewline { breaks += sign.utf16.count }
            counted = line.startIndex
            var words: [(text: String, at: Int?, box: CGRect)] = []
            let rtl = ConvertLayout.hasRtl(String(line))
            // Not by characters: a space and a mark that stands alone behind it are one of them.
            for part in line.unicodeScalars.split(whereSeparator: \.properties.isWhitespace) {
                let word = String(part), at = part.startIndex.utf16Offset(in: text)
                // Some versions of iOS don't count the line breaks.
                if let there = found(word, at) ?? found(word, at - breaks) { words.append((word, there.at, there.box)) } else if rtl, ConvertLayout.isMark(word) { words.append((word, nil, .null)) } else { return nil }
            }
            // Arabic draws lam and alef as one sign, and marks over their letters.
            if !words.isEmpty { out.append(rtl ? ConvertPdfWords.mended(words, page) : words.map { ($0.text, $0.box) }) }
        }
        return out
    }

    /// Whole lines with their places.
    private static func lines(on page: PDFPage) -> [[Word]] {
        (page.selection(for: page.bounds(for: .cropBox))?.selectionsByLine() ?? []).compactMap { line in
            guard let text = line.string?.trimmingCharacters(in: .whitespacesAndNewlines), !text.isEmpty, case let box = line.bounds(for: page), box.width > 0, box.height > 0 else { return nil }
            return [(text, box)]
        }
    }

    // MARK: - What is seen on it

    func read(_ n: Int, _ languages: TextLanguages, priority: TaskPriority = .userInitiated) async throws -> TextPage {
        if parts[n] == nil { _ = own(n) }
        let own = parts[n]
        do {
            guard let image = picture(n, edge: DocText.edge) else { throw LibraryError("This page can't be shown, so it can't be read.") }
            let seen = TextLayout.page(try await Ocr.pieces(in: image, languages: languages.phone(), priority: priority), size: CGSize(width: image.width, height: image.height), source: .phone)
            if let own, !TextOwn.says(TextOwn.count(seen.text), moreThan: TextOwn.count(own.text)) { return own }
            return seen
        } catch {
            guard let own, !(error is CancellationError) else { throw error }
            return own
        }
    }

    /// The page's picture goes to Anthropic: only after the user said so.
    func ask(_ n: Int, _ languages: TextLanguages) async throws -> TextPage {
        guard let image = picture(n, edge: 2576) else { throw LibraryError("This page can't be shown, so it can't be read.") }
        let folder = ToolFolder.new()
        defer { try? FileManager.default.removeItem(at: folder) }
        let sent = try AIPictures.of(image, in: folder)
        let answer = try await Claude.new.extract(TextAI.question(languages, width: sent.width, height: sent.height), files: [sent.attachment], form: TextAI.form)
        guard let page = TextAI.page(answer, width: sent.width, height: sent.height) else { throw Self.unclear }
        return page
    }

    /// The people and businesses named in [text], which goes to Anthropic.
    static func names(in text: String) async throws -> [TextDetail] {
        guard let names = TextAI.names(try await Claude.new.extract(TextAI.namesQuestion(text), form: TextAI.namesForm)) else { throw unclear }
        return names
    }

    private static let unclear = AIError(message: "The AI's answer couldn't be read. Try again.", thisOnly: true)
}

// MARK: - Typed letters in the place of handwriting

extension TextTyped {
    /// 300 dots an inch on A4.
    private static let edge: CGFloat = 3508

    /// Writes the pages of [file] to [out], those with handwriting as pictures with typed letters. [text] is what all of them say. Blocking.
    static func write(_ file: URL, _ text: [TextPage?], to out: URL, step: (_ done: Int, _ of: Int) -> Void) throws {
        let doc = try PdfFile.open(file), pdf = try PdfFile.raw(doc), hand = text.indices.filter { text[$0]?.handwritten == true }
        for (i, n) in hand.enumerated() {
            try Task.checkCancellation()
            step(i, hand.count)
            try autoreleasepool {
                guard let page = doc.page(at: n), let said = text[n], let image = DocText.image(of: page, edge: edge) ?? DocText.image(of: page, edge: edge / 2), let picture = try drawn(image, said, beside: out) else {
                    throw LibraryError("Page \(n + 1) can't be drawn. The text is still here.")
                }
                show(picture, on: n, in: pdf)
            }
        }
        var unseen: [Int: TextPage] = [:]
        for (n, page) in text.enumerated() {
            if let page, page.source != .seen || page.handwritten { unseen[n] = page }
        }
        try TextUnseen.write(unseen, in: pdf) { try Task.checkCancellation() }
        try PdfFile.write(pdf, to: out)
    }

    /// [image] with every handwritten line covered in the paper's colour, and written again.
    /// Many of these are too much for the memory: the picture stays a file, next to [out], which goes when it is of no more use.
    private static func drawn(_ image: CGImage, _ page: TextPage, beside out: URL) throws -> PdfPicture? {
        let (w, h) = (image.width, image.height), typed = TextTyped(page, width: w, height: h), all = CGRect(x: 0, y: 0, width: w, height: h)
        guard let space = CGColorSpace(name: CGColorSpace.sRGB),
              let c = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4, space: space, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue),
              let bytes = c.data?.assumingMemoryBound(to: UInt8.self) else { return nil }
        c.setFillColor(UIColor.white.cgColor)
        c.fill(all)
        c.draw(image, in: all)
        let row = c.bytesPerRow
        /// Its first row is the picture's upper one.
        func point(_ x: CGFloat, _ y: CGFloat) -> Colour {
            let i = min(h - 1, max(0, Int(y))) * row + min(w - 1, max(0, Int(x))) * 4
            return (bytes[i], bytes[i + 1], bytes[i + 2])
        }
        var papers: [Colour] = []
        for line in typed.lines {
            let r = line.cover
            var around: [Colour] = []
            for i in 0...40 {
                let part = CGFloat(i) / 40, x: CGFloat = r.minX + r.width * part, y: CGFloat = r.minY + r.height * part
                around += [point(x, r.minY), point(x, r.maxY), point(r.minX, y), point(r.maxX, y)]
            }
            papers.append(paper(around))
        }
        // UIKit writes from the top.
        c.translateBy(x: 0, y: CGFloat(h))
        c.scaleBy(x: 1, y: -1)
        UIGraphicsPushContext(c)
        defer { UIGraphicsPopContext() }
        for (line, paper) in zip(typed.lines, papers) {
            c.setFillColor(red: CGFloat(paper.red) / 255, green: CGFloat(paper.green) / 255, blue: CGFloat(paper.blue) / 255, alpha: 1)
            c.fill(line.cover)
        }
        for (line, paper) in zip(typed.lines, papers) {
            let ink = isDark(paper) ? UIColor.white : UIColor(white: 0.07, alpha: 1)
            for row in line.rows where !row.text.isEmpty {
                func written(_ size: Double) -> NSAttributedString { NSAttributedString(string: row.text, attributes: [.font: UIFont.systemFont(ofSize: size), .foregroundColor: ink]) }
                let wide: CGFloat = written(100).size().width / 100, text = written(typed.size(of: row, wide: wide)), size = text.size()
                let left: CGFloat = row.text.isRightToLeft ? row.place.maxX - size.width : row.place.minX
                text.draw(at: CGPoint(x: left, y: row.place.midY - size.height / 2))
            }
        }
        guard let made = c.makeImage(), let data = UIImage(cgImage: made).jpegData(compressionQuality: 0.9) else { return nil }
        let file = out.deletingLastPathComponent().appendingPathComponent("\(UUID().uuidString).jpg")
        defer { try? FileManager.default.removeItem(at: file) }
        try data.write(to: file)
        return PdfPicture(data: try Data(contentsOf: file, options: .alwaysMapped), isJpeg: true, width: w, height: h, parts: 3)
    }
}

// MARK: - What is open

/// The document that is open: always a PDF of PrintJet's own, whatever was chosen, without a password.
struct TextWork {
    var name: String
    /// Alone in its folder.
    var file: URL
    var pages: Int
    /// What it was made from.
    var files: [ToolFile]
    /// A password was typed for one of them: nothing of it is kept, and what is saved has none.
    var typed: Bool
    /// Whether the owner of each PDF allows changing it.
    var mayChange: Bool

    static let noPassword = "The new file has no password."

    /// The one file it was made from, if it was one.
    var from: ToolFile? { files.count == 1 ? files[0] : nil }

    /// Such as a photo, larger than its text needs it to be.
    private static let edge = 4000

    struct Locked: Error {
        var file: ToolFile
        var wrong: Bool
    }

    /// Makes one PDF of [files], in their order. Throws Locked, or a sentence for the user. Blocking.
    static func open(_ files: [ToolFile], name: String, passwords: [UUID: String] = [:]) throws -> TextWork {
        let folder = ToolFolder.new(), all = folder.appendingPathComponent("pages.pdf")
        var mayChange = true
        do {
            let parts = try files.enumerated().map { i, file in
                try Task.checkCancellation()
                let part = folder.appendingPathComponent("\(i).pdf")
                try autoreleasepool { if file.kind == .pdf { try pdf(file, passwords[file.id] ?? "", to: part, &mayChange) } else { try picture(file, to: part) } }
                return part
            }
            if parts.count == 1 {
                try FileManager.default.moveItem(at: parts[0], to: all)
            } else {
                try PdfFile.write(PdfBinder.join(parts.map { try PdfFile.raw(PdfFile.open($0)) }) { try Task.checkCancellation() }, to: all)
                parts.forEach { try? FileManager.default.removeItem(at: $0) }
            }
            return TextWork(name: name, file: all, pages: try PdfFile.open(all).pageCount, files: files, typed: !passwords.isEmpty, mayChange: mayChange)
        } catch {
            try? FileManager.default.removeItem(at: folder)
            throw error
        }
    }

    private static func pdf(_ file: ToolFile, _ password: String, to part: URL, _ mayChange: inout Bool) throws {
        let doc: PDFDocument
        do { doc = try PdfFile.open(file.url, password: password) } catch let needs as LockedPdf { throw Locked(file: file, wrong: needs.wrong) }
        guard doc.isEncrypted else { return try FileManager.default.copyItem(at: file.url, to: part) }
        if doc.permissionsStatus != .owner {
            guard doc.allowsCopying else { throw LibraryError("The owner of “\(file.name)” doesn't allow copying from it.") }
            if !(doc.allowsDocumentChanges && doc.allowsDocumentAssembly) { mayChange = false }
        }
        try PdfFile.write(PdfFile.unlocked(doc), to: part)
    }

    /// Its page has the picture's shape, with nothing white around it.
    private static func picture(_ file: ToolFile, to part: URL) throws {
        guard let image = ScanImaging.load(file.url, maxPixels: edge) else { throw LibraryError("“\(file.name)” can't be opened. It may be damaged, or not a picture.") }
        let photo = part.appendingPathExtension("jpg")
        try AIPictures.jpeg(image, width: image.width, height: image.height, quality: 0.9, to: photo)
        defer { try? FileManager.default.removeItem(at: photo) }
        try PdfFile.write(TextTyped.pdf(PdfPicture(data: Data(contentsOf: photo), isJpeg: true, width: image.width, height: image.height, parts: 3)), to: part)
    }

    func remove() { try? FileManager.default.removeItem(at: file.deletingLastPathComponent()) }
}
