import UIKit

/// Turns files into other types, all on the iPhone. The one place for it, for every tool that needs it.
enum Converter {
    /**
     Turns [files] into [to]: one file named [name] in [dir], or one for each page (JPG: "name_1.jpg",
     "name_2.jpg" and so on). Several scans or pictures become one document. [ai]: Claude finds out the
     layout, for Word and Excel, and the pages are sent. [kept]: what Get text knows of each file's pages.
     [progress] hears 0 to 1. The notes say, in sentences, what the new files lack. Throws what [reason]
     makes a sentence of.
     */
    static func convert(_ files: [URL], to: ConvertFormat, named name: String, in dir: URL, ai: Bool = false, kept: [[TextPage?]?] = [], progress: @escaping (Double) -> Void = { _ in }) async throws -> (files: [URL], notes: [String]) {
        guard !files.isEmpty, files.allSatisfy({ to.canCome(from: $0.pathExtension) || files.count > 1 && to == .pdf && $0.pathExtension.lowercased() == "pdf" }) else { throw LibraryError("This kind of file can't become \(to.label).") }
        let work = ToolFolder.new()
        defer { try? FileManager.default.removeItem(at: work) }
        let one = ConvertWork(files: files, name: name, out: dir, work: work, kept: kept, progress: progress)
        let made: (files: [URL], notes: [String]) = switch to {
        case .pdf: try await one.pdf()
        case .jpg: try await one.jpg()
        case .word: try await one.word(ai)
        case .excel: try await one.excel(ai)
        case .text: try await one.text()
        case .slides: (files: [try await one.slides()], notes: [])
        }
        try Task.checkCancellation()
        progress(1)
        return made
    }

    /// Why it failed, as a sentence for the user: our own reasons are such already, those of the system aren't.
    static func reason(_ error: any Error, otherwise: String = "This file can't be converted. It may be damaged.") -> String {
        switch error {
        case let known as LibraryError: known.errorDescription ?? otherwise
        case let known as AIError: known.message
        case let known as WordError: known.message
        case is LockedPdf: "This PDF has a password."
        default: Library.isFull(error) ? "There isn't enough room on this iPhone. Make some, then try again." : otherwise
        }
    }
}

/// One conversion: [work] is for what it needs on the way, [out] for what it makes.
private struct ConvertWork {
    var files: [URL]
    var name: String
    var out: URL
    var work: URL
    var kept: [[TextPage?]?]
    var progress: (Double) -> Void

    /// Word, Excel and text are made of words, and there are none in the file.
    private static let wordless = LibraryError("No text was found in this file. PDF, JPG and PowerPoint keep its pages as pictures.")

    private func file(_ to: ConvertFormat, _ ending: String = "") -> URL { out.appendingPathComponent("\(LibraryStore.clean(name, ending: ending)).\(to.ext)") }

    func pdf() async throws -> (files: [URL], notes: [String]) {
        let to = file(.pdf)
        var parts: [URL] = [], notes: [String] = []
        for (i, from) in files.enumerated() {
            try Task.checkCancellation()
            progress(Double(i) / Double(files.count))
            let part = files.count == 1 ? to : work.appendingPathComponent("\(i).pdf")
            if from.pathExtension.lowercased() == "pdf" { parts.append(from) } else {
                if ConvertReader.isPicture(from) { try await aside { try picture(from, to: part) } } else { notes += try await ConvertOffice.pdf(from, to: part, in: work, progress: progress) }
                parts.append(part)
            }
        }
        if parts.count > 1 { try await aside { [parts] in try PdfFile.write(PdfBinder.join(try parts.map { try PdfFile.raw(PdfFile.open($0)) }) { try Task.checkCancellation() }, to: to) } }
        return ([to], notes)
    }

    /// On paper of the usual size. What shows through in the picture is white there.
    private func picture(_ from: URL, to: URL) throws {
        var pages: [URL] = []
        defer { for page in pages { try? FileManager.default.removeItem(at: page) } }
        for i in ConvertReader.pictures(from) {
            try Task.checkCancellation()
            let page = work.appendingPathComponent("picture-\(UUID().uuidString).jpg")
            pages.append(page)
            try autoreleasepool { try ConvertReader.write(try ConvertReader.picture(from, edge: Double(ScanImaging.storedPixels), page: i), to: page, quality: 0.95) }
        }
        try PdfFile.write(pictures: pages, to: to)
    }

    func jpg() async throws -> (files: [URL], notes: [String]) {
        guard files[0].pathExtension.lowercased() != "pdf" else { return (try await pictures(files[0], from: 0), []) }
        // An Office file goes by way of a PDF.
        let pages = work.appendingPathComponent("pages.pdf")
        let notes = try await ConvertOffice.pdf(files[0], to: pages, in: work) { progress($0 / 2) }
        return (try await pictures(pages, from: 0.5), notes)
    }

    /// A picture of each page of [pdf]; [from]: how much of the work was done before.
    private func pictures(_ pdf: URL, from: Double) async throws -> [URL] {
        try await aside {
            var made: [URL] = []
            try ConvertReader.pages([pdf]) { page, i, of in
                progress(from + (1 - from) * Double(i) / Double(of))
                let to = file(.jpg, of == 1 ? "" : "_\(i + 1)")
                try ConvertReader.write(try page.draw(ConvertScale.jpg(page.width, page.height)), to: to)
                made.append(to)
            }
            return made
        }
    }

    func slides() async throws -> URL {
        // PowerPoint's writer asks for the pages, the reader gives them: the pictures wait on disk in between.
        func waiting(_ i: Int) -> URL { work.appendingPathComponent("\(i).jpg") }
        let pages = try await aside {
            var pages: [ConvertPage] = []
            try ConvertReader.pages(files) { page, i, of in
                progress(Double(i) / Double(of))
                let whole = ConvertScale.slide / max(page.width, page.height, 1)
                try ConvertReader.write(try page.draw(page.isPicture ? min(whole, ConvertScale.slideDots / 72) : whole), to: waiting(i))
                pages.append(page)
            }
            return pages
        }
        let to = file(.slides)
        try await ConvertPptx.write(to: to, slides: pages.count) { i in
            defer { try? FileManager.default.removeItem(at: waiting(i)) }
            // A page of a PDF can be as large as the slide; a picture has only its pixels.
            return ConvertSlide(jpeg: try Data(contentsOf: waiting(i)), width: pages[i].width, height: pages[i].height, fills: !pages[i].isPicture)
        }
        return to
    }

    func word(_ ai: Bool) async throws -> (files: [URL], notes: [String]) {
        var pages: [[MarkBlock]], missing: [Int] = []
        if ai { pages = try await ConvertAI.word(files, in: work, progress: progress) } else {
            let read = try await ConvertReader.words(files, kept: kept, progress: progress), sizes = ConvertLayout.sizes(read.pages)
            missing = read.missing
            pages = try read.pages.map {
                try Task.checkCancellation()
                return ConvertLayout.blocks($0, sizes)
            }
        }
        if pages.allSatisfy(\.isEmpty) { throw Self.wordless }
        let to = file(.word)
        try await ConvertDocx.write(pages, to: to, paper: ConvertReader.paper(files[0]))
        return ([to], ConvertPages.missing(missing))
    }

    func excel(_ ai: Bool) async throws -> (files: [URL], notes: [String]) {
        var sheets: [[[ConvertCell]]], missing: [Int] = []
        if ai { sheets = ConvertSheets.of(texts: try await ConvertAI.sheets(files, in: work, progress: progress)) } else {
            let read = try await ConvertReader.words(files, kept: kept, progress: progress)
            missing = read.missing
            sheets = ConvertSheets.of(read.pages)
        }
        if sheets.allSatisfy({ $0.allSatisfy { $0.allSatisfy(\.text.isEmpty) } }) { throw Self.wordless }
        let to = file(.excel)
        try await ConvertXlsx.write(sheets, to: to)
        return ([to], ConvertPages.missing(missing))
    }

    /// The pages parted by an empty line.
    func text() async throws -> (files: [URL], notes: [String]) {
        let read = try await ConvertReader.words(files, kept: kept, progress: progress)
        let pages = try read.pages.map {
            try Task.checkCancellation()
            return ConvertLayout.plain($0).trimmingCharacters(in: .whitespacesAndNewlines)
        }.filter { !$0.isEmpty }
        if pages.isEmpty { throw Self.wordless }
        let to = file(.text)
        try Data((pages.joined(separator: "\n\n") + "\n").utf8).write(to: to)
        return ([to], ConvertPages.missing(read.missing))
    }
}
