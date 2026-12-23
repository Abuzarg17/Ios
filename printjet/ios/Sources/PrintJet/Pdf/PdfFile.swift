import CryptoKit
import PDFKit
import UIKit

/// A PDF that opens only with a password; [wrong]: the one that was tried isn't it.
struct LockedPdf: Error {
    var wrong = false
}

/// Whole PDFs, for all tools: opening, taking pages out, writing.
enum PdfFile {
    /// Throws LockedPdf if it needs a password, or another one.
    static func open(_ file: URL, password: String = "") throws -> PDFDocument {
        guard let doc = PDFDocument(url: file) else { throw LibraryError("This PDF can't be opened. It may be damaged.") }
        if doc.isLocked, !doc.unlock(withPassword: password) { throw LockedPdf(wrong: !password.isEmpty) }
        guard doc.pageCount > 0 else { throw LibraryError("This PDF has no pages.") }
        return doc
    }

    /// [doc] object by object, for the tools that change pages. A PDF with a password, or a damaged one, is written anew for that.
    static func raw(_ doc: PDFDocument) throws -> PdfRaw {
        if let pdf = try asItIs(doc) { return pdf }
        let folder = ToolFolder.new()
        // It is read as it is needed, which goes on after the file has gone from its folder.
        defer { try? FileManager.default.removeItem(at: folder) }
        let plain = folder.appendingPathComponent("plain.pdf")
        try write(unlocked(doc), to: plain)
        guard let pdf = try raw(plain, pages: doc.pageCount) else { throw LibraryError("This PDF can't be changed. It may be damaged.") }
        return pdf
    }

    /// The same for a PDF that needn't be written anew; nil if it has to be, which leaves out what `unlocked` says.
    static func asItIs(_ doc: PDFDocument) throws -> PdfRaw? {
        guard let file = doc.documentURL, !doc.isEncrypted else { return nil }
        return try raw(file, pages: doc.pageCount)
    }

    /// Whether all pages of [doc] have to be printed at their real size, like ID cards; no longer if pages have come or gone.
    static func isRealSize(_ doc: PDFDocument) -> Bool {
        if let doc = doc as? Unlocked { return doc.isRealSize }
        return doc.documentRef.map { $0.numberOfPages == doc.pageCount && PrintDocument.isRealSize($0) } ?? false
    }

    /// Remembers what a new document can't be asked.
    private final class Unlocked: PDFDocument {
        var isRealSize = false
    }

    /// Nil if it can't be read like this, has gone from its place, or has other pages than those the user sees.
    private static func raw(_ file: URL, pages: Int) throws -> PdfRaw? {
        do {
            let pdf = try PdfRaw(file)
            return pdf.pages().count == pages ? pdf : nil
        } catch { return nil }
    }

    /// Writes what a tool made, and opens it once more. If that fails, or is stopped, there is no file.
    static func write(_ pdf: PdfRaw, to file: URL) throws {
        try whole(file) {
            do { try pdf.write(to: file) { try Task.checkCancellation() } } catch let stop as CancellationError { throw stop } catch is OddPdf {
                throw LibraryError("One of the pages is packed in a way that PrintJet can't read, so its paper can't be changed. Your file is as it was.")
            } catch { throw LibraryError("The PDF couldn't be written. The iPhone may be full.") }
            try check(file, pages: pdf.pages().count)
        }
    }

    /// Opens a new PDF once more: what can't be read shall not take the place of anything.
    @discardableResult
    static func check(_ file: URL, pages: Int, password: String? = nil) throws -> PDFDocument {
        guard let new = PDFDocument(url: file), new.isLocked == (password != nil), password.map({ new.unlock(withPassword: $0) }) ?? true, new.pageCount == pages else {
            throw LibraryError("The new PDF can't be read, so it wasn't kept. Your file is as it was.")
        }
        return new
    }

    /// [work] writes [file], all of it or nothing.
    private static func whole(_ file: URL, _ work: () throws -> Void) throws {
        do { try work() } catch {
            try? FileManager.default.removeItem(at: file)
            throw error
        }
    }

    /// All of [doc] as a document without a password, with its chapters and links. PDFKit has no way to take along what belongs to no page, such as attached files.
    static func unlocked(_ doc: PDFDocument) throws -> PDFDocument {
        let out = Unlocked()
        out.isRealSize = isRealSize(doc)
        for i in 0..<doc.pageCount {
            guard let page = doc.page(at: i)?.copy() as? PDFPage else { throw LibraryError("Page \(i + 1) of this PDF can't be read. The file may be damaged.") }
            out.insert(page, at: i)
        }
        func there(_ to: PDFDestination?) -> PDFDestination? {
            guard let to, let page = to.page, case let i = doc.index(for: page), i < out.pageCount, let new = out.page(at: i) else { return nil }
            return PDFDestination(page: new, at: to.point)
        }
        // A copied link still leads into the old document, where only the old link is sure to know its page.
        for i in 0..<doc.pageCount {
            for (old, new) in zip(doc.page(at: i)?.annotations ?? [], out.page(at: i)?.annotations ?? []) where old.type == "Link" {
                guard let to = there((old.action as? PDFActionGoTo)?.destination ?? old.destination) else { continue }
                new.destination = to
                new.action = PDFActionGoTo(destination: to)
            }
        }
        func copy(_ from: PDFOutline, to: PDFOutline, _ depth: Int) {
            for old in (0..<from.numberOfChildren).compactMap(from.child) {
                let new = PDFOutline()
                new.label = old.label
                new.isOpen = old.isOpen
                if let to = there(old.destination ?? (old.action as? PDFActionGoTo)?.destination) { new.destination = to } else if let action = old.action, !(action is PDFActionGoTo) { new.action = action }
                to.insertChild(new, at: to.numberOfChildren)
                if depth < 12 { copy(old, to: new, depth + 1) }
            }
        }
        if let root = doc.outlineRoot, root.numberOfChildren > 0 {
            let chapters = PDFOutline()
            copy(root, to: chapters, 0)
            out.outlineRoot = chapters
        }
        out.documentAttributes = doc.documentAttributes
        return out
    }

    /// With a [password] the file opens only with it, which is tried. If writing fails, there is no file.
    static func write(_ doc: PDFDocument, to file: URL, password: String? = nil) throws {
        let options: [PDFDocumentWriteOption: Any] = password.map { [.userPasswordOption: $0, .ownerPasswordOption: $0] } ?? [:]
        try whole(file) {
            guard doc.write(to: file, withOptions: options) else { throw LibraryError("The PDF couldn't be written. The iPhone may be full.") }
            let new = try check(file, pages: doc.pageCount, password: password)
            guard isRealSize(doc), !isRealSize(new) else { return }
            // PDFKit doesn't take it along. The PDF is whole without it too, so one that can't be marked is kept.
            do {
                try PdfRaw.mark(file, [RealSize.mark: .bool(true), RealSize.pages: .int(doc.pageCount), "ViewerPreferences": .dict(["PrintScaling": .name("None")])])
            } catch is OddPdf { return }
            try check(file, pages: doc.pageCount, password: password)
        }
    }

    /// Pictures as a PDF, each on a page of the paper that is usual here, turned if the picture lies. One that can't be read is named: it mustn't be missing without a word.
    static func write(pictures: [URL], to file: URL) throws {
        let paper = Paper.localDefault.size
        try whole(file) {
            var problem: (any Error)?
            do {
                try UIGraphicsPDFRenderer(bounds: CGRect(origin: .zero, size: paper)).writePDF(to: file) { ctx in
                    for (i, picture) in pictures.enumerated() where problem == nil {
                        if Task.isCancelled { problem = CancellationError() } else if !ScanImaging.draw(DocScanPage(url: picture), filter: .original, paper: paper, in: ctx) {
                            problem = LibraryError("\(pictures.count == 1 ? "The picture" : "Picture \(i + 1)") can't be read. It may be damaged.")
                        }
                    }
                }
            } catch { throw LibraryError("The PDF couldn't be written. The iPhone may be full.") }
            if let problem { throw problem }
            try check(file, pages: pictures.count)
        }
    }

    /// Tells a file again, whatever its name.
    static func mark(_ files: [URL]) -> String? {
        var sum = SHA256()
        for file in files {
            guard let handle = try? FileHandle(forReadingFrom: file) else { return nil }
            defer { try? handle.close() }
            while let part = try? handle.read(upToCount: 1 << 20), !part.isEmpty { sum.update(data: part) }
        }
        return sum.finalize().map { String(format: "%02x", $0) }.joined()
    }
}
