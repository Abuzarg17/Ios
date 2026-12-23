import Foundation

/**
 The layout of pages as Claude sees it: for tables without clear columns, handwriting and bad scans.
 The pages are sent, so only when the user has chosen it.
 */
enum ConvertAI {
    /// Pages in one question: the answer has a limit, and a page can be full of text.
    private static let atOnce = 8
    private static let most = 100
    /// How much of the work it is to get the pages ready.
    private static let ready = 0.2

    static func word(_ files: [URL], in dir: URL, progress: @escaping (Double) -> Void) async throws -> [[MarkBlock]] {
        try await ask(files, dir, progress, JSON.aText, """
            Write out the text of every page, complete and in reading order, for a Word file. Give one entry for each page. Use only these Markdown shapes: # to ### for headings, \
            **bold**, lists, and | tables | with a line of dashes under the head. Join the lines of a paragraph into one line. Leave out pictures. Don't shorten, correct or translate anything.
            """) { Markdown.parse($0.text ?? "", quotes: false) }
    }

    static func sheets(_ files: [URL], in dir: URL, progress: @escaping (Double) -> Void) async throws -> [[[String]]] {
        try await ask(files, dir, progress, JSON.list(of: JSON.list(of: JSON.aText)), """
            Put what stands on every page into rows of cells, for an Excel sheet. Give one entry for each page. Tables: a row for each row, a cell for each column, an empty text for an empty cell, \
            so that everything of one column stands under each other. Other text: a row with one cell for each line. Copy numbers exactly as they are written, with their signs. Don't add up, shorten or correct anything.
            """) { $0.items.map { row in row.items.map { $0.text ?? "" } } }
    }

    private static func ask<T>(_ files: [URL], _ dir: URL, _ progress: @escaping (Double) -> Void, _ page: JSON, _ prompt: String, _ read: (JSON) -> T) async throws -> [T] {
        // All of them before the first is asked: what can't be sent shows before anything is.
        let questions = try await aside { try ConvertQuestions(dir) { progress($0 * ready) }.of(files) }
        var out: [T] = []
        for (i, question) in questions.enumerated() {
            try Task.checkCancellation()
            progress(ready + (1 - ready) * Double(i) / Double(questions.count))
            let count = question.pages
            let answer = try await Claude.new.extract("\(prompt) There \(count == 1 ? "is 1 page" : "are \(count) pages").", files: question.files, form: JSON.form(["pages": JSON.list(of: page)]))
            for sent in question.files { try? FileManager.default.removeItem(at: sent.file) }
            let pages = answer["pages"]?.items ?? []
            // A page left out would be lost without anybody noticing.
            guard pages.count == count else { throw AIError(message: "The AI left out a page. Try again, or convert without it.") }
            out += pages.map(read)
        }
        return out
    }

    /// Puts the pages of files into questions, no more than fit in one.
    private final class ConvertQuestions {
        typealias Question = (files: [Attachment], pages: Int)

        private let dir: URL
        private let progress: (Double) -> Void
        private var made: [Question] = []
        /// Pictures that go together, and their bytes.
        private var open: [Attachment] = []
        private var bytes = 0
        private var done = 0
        private var all = 0

        init(_ dir: URL, _ progress: @escaping (Double) -> Void) {
            self.dir = dir
            self.progress = progress
        }

        func of(_ files: [URL]) throws -> [Question] {
            let docs = try files.map { try ConvertReader.isPicture($0) ? nil : PdfFile.open($0) }, pictures = zip(files, docs).map { $1 == nil ? ConvertReader.pictures($0) : [] }
            all = zip(docs, pictures).reduce(0) { $0 + ($1.0?.pageCount ?? $1.1.count) }
            guard all <= most else { throw LibraryError("The AI takes up to \(most) pages at once. Split the file first, or convert without it.") }
            for (f, file) in files.enumerated() {
                try Task.checkCancellation()
                for i in pictures[f] { try add(try AIPictures.of(try ConvertReader.picture(file, edge: 2576, page: i), in: dir).attachment) }
                guard let doc = docs[f] else { continue }
                // One that can't be taken apart goes as pictures.
                let raw = try? PdfFile.raw(doc)
                for from in stride(from: 0, to: doc.pageCount, by: atOnce) { try add(from..<min(from + atOnce, doc.pageCount), of: raw, file) }
            }
            close()
            return made
        }

        private func close() {
            if !open.isEmpty { made.append((open, open.count)) }
            open = []
            bytes = 0
        }

        private func add(_ picture: Attachment) throws {
            let size = try size(picture.file)
            if open.count == atOnce || bytes + size > Claude.maxBytes { close() }
            open.append(picture)
            bytes += size
            count(1)
        }

        /// As a PDF; in halves if that is too big.
        private func add(_ pages: Range<Int>, of raw: PdfRaw?, _ file: URL) throws {
            try Task.checkCancellation()
            let part = dir.appendingPathComponent("pages-\(UUID().uuidString).pdf")
            if let raw {
                do { try PdfFile.write(PdfBinder.take(Array(pages), from: raw) { try Task.checkCancellation() }, to: part) } catch let stop as CancellationError { throw stop } catch {}
            }
            if let size = try? size(part), size <= Claude.maxBytes {
                close()
                made.append(([Attachment(file: part, mime: Attachment.pdf)], pages.count))
                return count(pages.count)
            }
            try? FileManager.default.removeItem(at: part)
            if raw != nil, pages.count > 1 {
                let half = (pages.lowerBound + pages.upperBound) / 2
                try add(pages.lowerBound..<half, of: raw, file)
                return try add(half..<pages.upperBound, of: raw, file)
            }
            try ConvertReader.pages([file], only: pages) { page, _, _ in try add(try AIPictures.of(try page.draw(2576 / max(page.width, page.height, 1)), in: dir).attachment) }
        }

        private func size(_ file: URL) throws -> Int { try file.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0 }

        private func count(_ pages: Int) {
            done += pages
            progress(Double(done) / Double(all))
        }
    }
}
