import PDFKit
import SwiftUI

/**
 Amounts and items of the receipts in one document, one receipt on each page. The AI reads them, page
 by page, when that is asked for; what it finds is kept with the document in My files and can be
 edited there.
 */
@MainActor
final class ReceiptModel: ObservableObject {
    @Published private(set) var name = ""
    @Published private(set) var pages = 0
    /// The document in My files; nil for a file from elsewhere until it is read, which keeps it there.
    @Published private(set) var doc: Doc?
    /// What was read, in page order.
    @Published private(set) var read: [ReceiptPage] = []
    /// Which of the read receipts shows.
    @Published private(set) var at = 0
    /// The shown receipt while it is edited.
    @Published var draft: Receipt?
    /// The PDF that waits for its password, and whether the last one typed was wrong.
    @Published private(set) var locked: ToolFile?
    @Published private(set) var wrong = false
    /// Nothing could be opened: there is nothing to see here.
    @Published private(set) var isEmpty = false
    /// New pictures, which are nowhere else and aren't in My files yet: leaving loses them.
    @Published private(set) var isUnsaved = false

    let job = ToolJob()
    private var pdf: PDFDocument?
    /// The PDF as it came, for My files.
    private var file: URL?
    /// Our copies of the pictures, in page order.
    private var pictures: [URL] = []
    /// The documents of My files these pages come from.
    private var from: [Doc] = []

    /// The most the AI looks at.
    private nonisolated static let edge = 2576
    private static let notKept = LibraryError("The pages couldn't be put into My files. The iPhone may be full.")

    // MARK: - What there is

    var receipts: [ReceiptPage] { read.filter { $0.receipt != nil } }
    var unread: [Int] { (0..<pages).filter { page in !read.contains { $0.page == page } } }
    /// Pages on which the AI saw no receipt. It can be wrong, so they can be read once more.
    var without: [Int] { read.filter { $0.receipt == nil }.map(\.page) }
    var shown: ReceiptPage? { receipts.indices.contains(at) ? receipts[at] : nil }
    /// The document's name now: it may have got another one.
    var title: String { Library.shared[doc?.id]?.name ?? name }
    /// The documents that what is made here goes beside.
    var sources: [Doc] { [doc].compactMap { $0 } + from }

    // MARK: - Opening

    /// One PDF, or pictures as the pages of one document. New ones are kept in My files at once.
    func open(_ files: [ToolFile]) {
        guard pages == 0, locked == nil, !isEmpty, !job.isBusy, let first = files.first else { return }
        if files.contains(where: { $0.kind == .pdf }) {
            guard files.count == 1 else { return fail(LibraryError("Choose one PDF, or pictures only.")) }
            return openPdf(first)
        }
        let new = files.allSatisfy { $0.doc == nil }
        job.run(new ? "Saving" : "Opening") { [self] in
            let time = BackgroundTime("Receipts")
            defer { time.end() }
            let urls = files.map(\.url)
            // Also when the screen is left meanwhile: new photos are nowhere else.
            let (copies, bad) = try await Task.detached(priority: .userInitiated) { try Self.copies(urls) }.value
            guard !copies.isEmpty else {
                isEmpty = true
                throw LibraryError(bad == 1 ? "This picture can't be read." : "These pictures can't be read.")
            }
            pictures = copies
            from = files.compactMap(\.current)
            name = new ? DocNames.next(in: Library.shared.tree.docs) : first.name
            if new {
                isUnsaved = true
                do { try await keep() } catch {
                    pages = copies.count
                    throw Self.notKept
                }
            } else if files.count == 1, let own = first.current { known(own) }
            pages = copies.count
            if bad > 0 { throw LibraryError(bad == 1 ? "1 picture can't be read and was left out." : "\(bad) pictures can't be read and were left out.") }
        }
    }

    private nonisolated static func copies(_ urls: [URL]) throws -> ([URL], Int) {
        let dir = ToolFolder.new()
        var out: [URL] = []
        for (i, url) in urls.enumerated() {
            let to = dir.appendingPathComponent("\(i + 1).\(url.pathExtension)")
            try FileManager.default.copyItem(at: url, to: to)
            // As large as it is kept: a damaged one may still give a small picture, and would hold up all others then.
            if autoreleasepool(invoking: { ScanImaging.load(to, maxPixels: ScanImaging.storedPixels) != nil }) { out.append(to) }
        }
        return (out, urls.count - out.count)
    }

    private func openPdf(_ file: ToolFile, password: String = "") {
        job.run("Opening") { [self] in
            do {
                let pdf = try await aside { try PdfFile.open(file.url, password: password) }
                self.pdf = pdf
                self.file = file.url
                name = file.name
                if let own = file.current { known(own) }
                read.removeAll { $0.page >= pdf.pageCount }
                pages = pdf.pageCount
            } catch let needs as LockedPdf {
                wrong = needs.wrong
                locked = file
            } catch {
                isEmpty = true
                throw error
            }
        }
    }

    func unlock(_ password: String) {
        guard let file = locked else { return }
        locked = nil
        openPdf(file, password: password)
    }

    func skipLocked() {
        locked = nil
        isEmpty = true
    }

    private func fail(_ error: LibraryError) {
        isEmpty = true
        job.problem = error.errorDescription
    }

    private func known(_ own: Doc) {
        doc = own
        read = ReceiptPages.known(Library.shared.store.side(of: own))
    }

    // MARK: - Keeping

    /// Tries once more to put new pages into My files.
    func keepNow() { job.run("Saving") { [self] in do { try await keep() } catch { throw Self.notKept } } }

    /// Puts what came from elsewhere into My files: pictures as a PDF, a PDF as it is. Once it has
    /// begun it isn't stopped, and it is known here at the end: nothing is kept twice.
    private func keep() async throws {
        guard doc == nil else { return }
        let pictures = pictures, given = file
        let (made, side) = try await Task.detached(priority: .userInitiated) {
            let dir = ToolFolder.new(), side = dir.appendingPathComponent("side", isDirectory: true), pdf = dir.appendingPathComponent("receipt.pdf")
            try ReceiptPages.begin(side)
            if let given { try FileManager.default.copyItem(at: given, to: pdf) } else { try PdfFile.write(pictures: pictures, to: pdf) }
            return (pdf, side)
        }.value
        let folder = try Library.shared.place(for: .receipts)
        doc = try Library.shared.change { try $0.add([NewDoc(made, name: name, side: side, take: true)], to: folder, from: from) }.first
        // A file from elsewhere has its name already, and pages of My files are no new scan.
        if let doc, given == nil, from.isEmpty { ScanInsights.shared.start(doc) }
        isUnsaved = false
        try? FileManager.default.removeItem(at: made.deletingLastPathComponent())
    }

    /// Other pages may stand in the document by now, or it may be gone: then nothing is sent and nothing kept.
    private func same() throws {
        guard let doc, Library.shared[doc.id]?.changed != doc.changed else { return }
        throw LibraryError("This document was changed or deleted meanwhile. Open it again.")
    }

    /// Keeps [page] with the document, and gives all its pages as they are now: others may have been read or edited on another screen.
    private func keep(_ page: ReceiptPage) throws -> [ReceiptPage] {
        func with(_ all: [ReceiptPage]) -> [ReceiptPage] { (all.filter { $0.page != page.page } + [page]).sorted { $0.page < $1.page } }
        guard let doc else { return with(read) }
        try same()
        var now = with(read)
        try Library.shared.change { try $0.beside(doc) {
            now = with(ReceiptPages.known($0))
            try ReceiptPages.keep(now, $0)
        } }
        return now
    }

    /// The screen shows again: with what is kept by now.
    func look() {
        guard draft == nil, !job.isBusy, pages > 0, let doc, (try? same()) != nil else { return }
        let now = ReceiptPages.known(Library.shared.store.side(of: doc)).filter { $0.page < pages }
        // Pages without a receipt aren't written down in a document that isn't known as one with receipts.
        if now != read, !now.isEmpty { update(now) }
    }

    // MARK: - Reading

    /**
     Has the AI read [which] pages, if nothing else is said those that weren't read yet, or when there
     are none, those without a receipt. One after the other, each kept as soon as it is there.
     */
    func ask(_ which: [Int]? = nil) {
        guard draft == nil, pages > 0 else { return }
        let which = which ?? (unread.isEmpty ? without : unread)
        guard !which.isEmpty else { return }
        job.run(which.count == 1 ? "Reading the receipt" : "Reading \(which.count) pages") { [self] in
            let time = BackgroundTime("Reading receipts")
            defer { time.end() }
            try await keep()
            try same()
            try Task.checkCancellation()
            var none: [Int] = [], problem: AIError?, last: String?
            for (i, page) in which.enumerated() {
                if which.count > 1 { job.progress = Double(i) / Double(which.count) }
                let found: Receipt?
                do { found = try await one(page) } catch let e as AIError {
                    try Task.checkCancellation()
                    if problem.map(\.thisOnly) ?? true { problem = e }
                    if e.thisOnly { continue }
                    // Twice, with no page read in between: no connection, or no credit left.
                    if e.message == last { break }
                    last = e.message
                    continue
                }
                try Task.checkCancellation()
                last = nil
                if found == nil { none.append(page) }
                // Read again, but nothing found: what was there is better.
                if found == nil, receipts.contains(where: { $0.page == page }) { continue }
                update(try keep(ReceiptPage(page: page, receipt: found)))
            }
            // Beside receipts that were found, the screen says by itself where there are none.
            let untold = receipts.isEmpty ? none : none.filter { !without.contains($0) }
            var said: [String] = []
            if let problem {
                if pages > 1, !read.isEmpty, read.count < pages { said.append("Pages read: \(read.count) of \(pages).") }
                said.append(problem.message)
            }
            if !untold.isEmpty {
                said.append(pages == 1 ? "The AI found no receipt in this picture." : untold.count == 1 ? "The AI found no receipt on page \(untold[0] + 1)."
                    : "The AI found no receipt on pages \(untold.sorted().map { "\($0 + 1)" }.joined(separator: ", ")).")
            }
            if !said.isEmpty { throw LibraryError(said.joined(separator: " ")) }
        }
    }

    private func one(_ page: Int) async throws -> Receipt? {
        guard let image = await image(page, Self.edge) else { throw AIError(message: "Page \(page + 1) can't be read.", thisOnly: true) }
        let dir = ToolFolder.new()
        defer { try? FileManager.default.removeItem(at: dir) }
        let picture = try await aside { try AIPictures.of(image, in: dir) }
        // Stopped meanwhile, nothing is sent.
        try Task.checkCancellation()
        return ReceiptReader.receipt(try await Claude.new.extract(ReceiptReader.prompt, files: [picture.attachment], form: ReceiptReader.form))
    }

    /// The pages as they are read now, without losing the receipt that shows: one before it may have come.
    private func update(_ now: [ReceiptPage]) {
        let page = shown?.page
        read = now
        at = page.flatMap { page in receipts.firstIndex { $0.page == page } } ?? 0
    }

    /// A page's picture with a long edge of [edge]; nil if it can't be drawn.
    func image(_ page: Int, _ edge: Int) async -> CGImage? {
        if let pdf { return await PageDrawing.shared.picture(pdf, page, edge: CGFloat(edge))?.cgImage }
        guard pictures.indices.contains(page) else { return nil }
        let file = pictures[page]
        return (try? await aside { ScanImaging.load(file, maxPixels: edge) }) ?? nil
    }

    // MARK: - Showing and editing

    func turn(_ by: Int) { if draft == nil { at = min(max(0, at + by), max(0, receipts.count - 1)) } }

    func edit() {
        guard !job.isBusy, var receipt = shown?.receipt else { return }
        if receipt.items.isEmpty { receipt.items = [ReceiptItem()] }
        draft = receipt
    }

    /// The edited receipt differs from the kept one.
    var isChanged: Bool {
        guard let draft, let before = shown?.receipt else { return false }
        return !draft.edited(before).hasText(of: before)
    }

    /// Not when everything was emptied.
    var canSave: Bool { isChanged && draft?.isFilled == true }

    /// Keeps the shown receipt as it was edited; the other pages stay as they are.
    func save() {
        guard canSave, let draft, let page = shown, let before = page.receipt else { return }
        job.run("Saving") { [self] in
            update(try keep(ReceiptPage(page: page.page, receipt: draft.edited(before))))
            self.draft = nil
        }
    }

    // MARK: - Files

    private func new(_ ending: String) -> URL { ToolFolder.new().appendingPathComponent(LibraryStore.clean(title, ending: " data") + ending) }

    /// The data of all read receipts of the document as a PDF.
    func makePdf() async throws -> [URL] {
        let file = new(".pdf")
        try await HtmlPdf.write(ReceiptPdf.html(receipts.compactMap(\.receipt)), to: file, paper: ReceiptPdf.paper, style: ReceiptPdf.style)
        return [file]
    }

    /// The same as an Excel file.
    func makeTable() async throws -> [URL] {
        let file = new(".xlsx"), receipts = receipts.compactMap(\.receipt)
        try await aside { try ReceiptTable.write(receipts, to: file) }
        return [file]
    }
}

/// The documents with receipts in My files, for the tool's start screen.
@MainActor
final class ReceiptList: ObservableObject {
    /// [receipts] are those that were read, none if none was yet; [isRead]: every page was looked at.
    struct Row: Identifiable {
        var doc: Doc
        var receipts: [Receipt]
        var isRead: Bool
        var id: String { doc.id }

        var title: String { receipts.first.map { $0[.merchant] }.flatMap { $0.isEmpty ? nil : $0 } ?? doc.name }

        var detail: String {
            guard let first = receipts.first else { return isRead ? "No receipt found" : "Not read yet" }
            return [first[.date], first[.total], receipts.count == 1 ? "" : "\(receipts.count - 1) more"].filter { !$0.isEmpty }.joined(separator: " · ")
        }
    }

    /// The newest document first.
    @Published private(set) var rows: [Row] = []
    let job = ToolJob()

    /// Looks for them, as My files are now. What asks for a PIN or a password isn't among them: a PDF with a password has no pages for us.
    func look() async {
        let library = Library.shared, tree = library.tree
        let open = tree.docs.filter { !$0.isFolder && !tree.isPrivate($0) && !tree.isBinned($0) && !($0.kind == .pdf && $0.pages == 0) }
            .sorted { $0.created > $1.created }.map { ($0, library.store.side(of: $0)) }
        let found = try? await aside {
            open.compactMap { doc, side -> Row? in
                guard ReceiptPages.has(side) else { return nil }
                let read = ReceiptPages.known(side)
                return Row(doc: doc, receipts: read.compactMap(\.receipt), isRead: read.count >= max(1, doc.pages))
            }
        }
        if let found, !Task.isCancelled { rows = found }
    }

    /// All receipts in one table, the oldest first, for [then].
    func table(_ then: @escaping @MainActor ([URL]) -> Void) {
        let receipts = rows.reversed().flatMap(\.receipts)
        job.run("Making the table") {
            let f = DateFormatter()
            f.locale = Locale(identifier: "en_US_POSIX")
            f.dateFormat = "yyyy-MM-dd"
            let file = ToolFolder.new().appendingPathComponent("Receipts \(f.string(from: Date())).xlsx")
            try await aside { try ReceiptTable.write(receipts, to: file) }
            try Task.checkCancellation()
            then([file])
        }
    }
}
