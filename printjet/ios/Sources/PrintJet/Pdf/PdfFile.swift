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
        if let file = doc.documentURL, !doc.isEncrypted { do { return try PdfRaw(file) } catch is OddPdf {} }
        let folder = ToolFolder.new()
        // It is read as it is needed, which goes on after the file has gone from its folder.
        defer { try? FileManager.default.removeItem(at: folder) }
        let plain = folder.appendingPathComponent("plain.pdf")
        try write(unlocked(doc), to: plain)
        do { return try PdfRaw(plain) } catch is OddPdf { throw LibraryError("This PDF can't be changed. It may be damaged.") }
    }

    /// Writes what a tool made, and opens it once more: what can't be read shall not take the place of anything.
    static func write(_ pdf: PdfRaw, to file: URL) throws {
        do { try pdf.write(to: file) { try Task.checkCancellation() } } catch let stop as CancellationError { throw stop } catch { throw LibraryError("The PDF couldn't be written. The iPhone may be full.") }
        guard let new = PDFDocument(url: file), new.pageCount == pdf.pages().count else {
            try? FileManager.default.removeItem(at: file)
            throw LibraryError("The new PDF can't be read, so it wasn't kept. Your file is as it was.")
        }
    }

    /// All of [doc] as a document without a password, with its chapters and links.
    static func unlocked(_ doc: PDFDocument) -> PDFDocument {
        let out = PDFDocument()
        for i in 0..<doc.pageCount { if let page = doc.page(at: i)?.copy() as? PDFPage { out.insert(page, at: out.pageCount) } }
        func there(_ to: PDFDestination?) -> PDFDestination? {
            guard let to, let page = to.page, page.document === doc, let new = out.page(at: doc.index(for: page)) else { return nil }
            return PDFDestination(page: new, at: to.point)
        }
        for i in 0..<out.pageCount {
            for link in out.page(at: i)?.annotations ?? [] where link.type == "Link" {
                if let to = there((link.action as? PDFActionGoTo)?.destination ?? link.destination) { link.action = PDFActionGoTo(destination: to) }
            }
        }
        func copy(_ from: PDFOutline, to: PDFOutline, _ depth: Int) {
            for old in (0..<from.numberOfChildren).compactMap(from.child) {
                let new = PDFOutline()
                new.label = old.label
                new.isOpen = old.isOpen
                if let to = there(old.destination ?? (old.action as? PDFActionGoTo)?.destination) { new.destination = to }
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

    /// With a [password] the file opens only with it.
    static func write(_ doc: PDFDocument, to file: URL, password: String? = nil) throws {
        let options: [PDFDocumentWriteOption: Any] = password.map { [.userPasswordOption: $0, .ownerPasswordOption: $0] } ?? [:]
        guard doc.write(to: file, withOptions: options) else { throw LibraryError("The PDF couldn't be written. The iPhone may be full.") }
    }

    /// Pictures as a PDF, each on a page of the paper that is usual here, turned if the picture lies.
    static func write(pictures: [URL], to file: URL) throws {
        let pages = pictures.map { DocScanPage(url: $0) }
        do { try ScanImaging.pdf(pages, filter: .original, paper: Paper.localDefault.size).write(to: file) } catch { throw LibraryError("The PDF couldn't be written. The iPhone may be full.") }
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
