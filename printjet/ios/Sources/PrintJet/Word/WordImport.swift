import SwiftUI
import UniformTypeIdentifiers

/**
 Word to PDF in the app: a Word file opened in PrintJet ("Open in" or "Copy to PrintJet" from
 WhatsApp, Files and Mail, or the document picker) is copied, converted on the phone (WordToPdf)
 and opened on the print screen, where the "Converted from Word" card saves or shares the PDF.

 Each conversion works in a folder of its own under tmp/PrintJetWord (the Word file's copy and the
 PDF). The folder goes when its document closes or another replaces it, when the conversion is
 cancelled or fails, and at the next launch for anything left behind.
 */
@MainActor
final class WordImport: ObservableObject {
    static let shared = WordImport()

    /// A conversion under way.
    struct Converting: Equatable {
        let title: String
        /// Converting the open document again (page numbers on or off): the print screen stays.
        let again: Bool
    }

    /// The open document, when it was made from a Word file.
    struct Converted {
        let document: ObjectIdentifier
        /// The document's PrintDocument.version when it opened; pages added later end the card.
        let version: Int
        let folder: URL
        let source: URL
        let kind: WordFile.Kind
        let pdf: URL
        let title: String
        let page: PageSetup
        let notes: [String]
        let hasPageNumbers: Bool
        let pageNumbers: Bool
        let pages: Int
        let diagnostics: String
    }

    @Published private(set) var converting: Converting?
    @Published private(set) var converted: Converted?
    /// Why converting again didn't work, shown on the card.
    @Published private(set) var problem: String?

    private var work: Task<Void, Never>?
    private var engine: WordToPdf?
    private var workFolder: URL?
    /// Where the file is from, where My files know.
    private var origin: PrintOrigin?

    /// The private file that is being converted.
    var shownOrigin: PrintOrigin? { converting != nil && origin?.isPrivate == true ? origin : nil }

    static let pageNumbersKey = "wordPageNumbers"

    /// The document types the pickers offer for Word.
    static var types: [UTType] { WordFile.typeIdentifiers.compactMap { UTType($0) } }

    static let folder: URL = {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("PrintJetWord", isDirectory: true)
        try? FileManager.default.removeItem(at: dir)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }()

    /// Whether [url] says it is a Word file (its name or type); its contents are checked later.
    static func isWord(_ url: URL) -> Bool {
        if WordFile.claims(mime: nil, name: url.lastPathComponent) { return true }
        guard let type = UTType(filenameExtension: url.pathExtension) else { return false }
        return types.contains { type.conforms(to: $0) }
    }

    /// Whether the file's contents are a Word file (for files whose name doesn't say so).
    nonisolated static func looksLikeWord(_ url: URL) -> Bool {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        switch WordFile.sniff(url) {
        case .docx, .doc: return true
        // A locked Office file may as well be Excel's; the others aren't Word's.
        case .encrypted, .rtf, .html, .odt, .other: return false
        }
    }

    /// The card for [doc], if it was made from a Word file and still has only those pages.
    func card(for doc: PrintDocument) -> Converted? {
        guard let c = converted, c.document == ObjectIdentifier(doc), c.version == doc.version else { return nil }
        return c
    }

    // MARK: - Opening

    /// Converts the Word file at [url] and opens the PDF on the print screen.
    func open(_ url: URL, state: AppState, from origin: PrintOrigin? = nil) {
        if state.document != nil {
            // The print screen is up: it closes first (unless a job is being sent).
            state.closeDocument()
            guard state.document == nil else {
                state.openError = "PrintJet is sending a job. Open the Word file again when it has gone."
                return
            }
        }
        self.origin = origin
        let title = Self.title(url)
        let pageNumbers = UserDefaults.standard.bool(forKey: Self.pageNumbersKey)
        let fallback: PageSetup = state.options.paper == .letter ? .letter : .a4
        start(Converting(title: title, again: false), state: state) { folder in
            let source = try await Self.copy(url, into: folder)
            return (source, WordOptions(fallbackPage: fallback, pageNumbers: pageNumbers))
        }
    }

    /// Converts the open document again with page numbers added or taken off, and remembers the
    /// choice once that worked.
    func setPageNumbers(_ on: Bool, state: AppState) {
        guard let c = converted, c.pageNumbers != on, converting == nil else { return }
        let fallback = c.page
        start(Converting(title: c.title, again: true), state: state) { folder in
            let source = folder.appendingPathComponent(c.source.lastPathComponent)
            try FileManager.default.copyItem(at: c.source, to: source)
            return (source, WordOptions(fallbackPage: fallback, pageNumbers: on))
        }
    }

    /// Stops a conversion: the web view goes, the Word file is closed and the copies are deleted.
    func cancel() {
        work?.cancel()
        work = nil
        engine?.cancel()
        engine = nil
        if let folder = workFolder { Self.remove(folder) }
        workFolder = nil
        converting = nil
    }

    /// The print screen's document changed: a Word document's folder goes when it is no longer open.
    func documentChanged(_ doc: PrintDocument?) {
        // Another file opened while a Word file was converting: that one wins.
        if doc != nil, converting?.again == false { cancel() }
        if let c = converted, doc.map(ObjectIdentifier.init) != c.document {
            converted = nil
            problem = nil
            Self.remove(c.folder)
            // Converting it again is pointless now.
            if converting?.again == true { cancel() }
        }
    }

    private func start(_ what: Converting, state: AppState, source: @escaping (URL) async throws -> (URL, WordOptions)) {
        cancel()
        problem = nil
        let folder = Self.folder.appendingPathComponent(UUID().uuidString, isDirectory: true)
        workFolder = folder
        converting = what
        let engine = WordToPdf()
        self.engine = engine
        work = Task { [weak self] in
            do {
                try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
                let (file, options) = try await source(folder)
                try Task.checkCancellation()
                let kind = await Task.detached(priority: .userInitiated) { WordFile.sniff(file) }.value
                let pdf = folder.appendingPathComponent(Self.fileName(what.title))
                let result = try await engine.convert(file, kind: kind, options: options, to: pdf)
                try Task.checkCancellation()
                let data = try Data(contentsOf: pdf, options: .mappedIfSafe)
                guard let doc = PrintDocument.pdf(data, title: what.title) else { throw WordError("The PDF came out empty.") }
                guard let self, self.workFolder == folder else { throw CancellationError() }
                // Page numbers on or off is remembered only once converting again worked.
                if what.again { UserDefaults.standard.set(options.pageNumbers, forKey: Self.pageNumbersKey) }
                self.finished(doc, Converted(document: ObjectIdentifier(doc), version: doc.version, folder: folder, source: file,
                                             kind: kind, pdf: pdf, title: what.title, page: result.page, notes: result.notes,
                                             hasPageNumbers: result.hasPageNumbers, pageNumbers: options.pageNumbers && !result.hasPageNumbers,
                                             pages: result.pages, diagnostics: result.diagnostics), again: what.again, state: state)
            } catch {
                guard let self, self.workFolder == folder else {
                    Self.remove(folder)
                    return
                }
                self.failed(error, again: what.again, state: state)
            }
        }
    }

    private func finished(_ doc: PrintDocument, _ info: Converted, again: Bool, state: AppState) {
        let previous = converted
        work = nil
        engine = nil
        workFolder = nil
        converted = info
        converting = nil
        // Converted again (page numbers): the same document, so its settings stay. A new Word
        // file starts like any new document.
        if again, state.document != nil { state.reopen(doc) } else {
            doc.origin = origin ?? PrintOrigin()
            state.open(doc)
        }
        // The document this one replaced (converting again) has gone with it.
        if let previous, previous.folder != info.folder { Self.remove(previous.folder) }
        if demoAddsNumbers {
            demoAddsNumbers = false
            Task {
                try? await Task.sleep(for: .seconds(1))
                self.setPageNumbers(true, state: state)
            }
        }
    }

    private func failed(_ error: Error, again: Bool, state: AppState) {
        if let folder = workFolder { Self.remove(folder) }
        work = nil
        engine = nil
        workFolder = nil
        converting = nil
        if error is CancellationError { return }
        let message = (error as? WordError)?.message ?? "PrintJet couldn't convert that Word file."
        if again { problem = message } else { state.openError = message }
    }

    // MARK: - Files

    /// Copies the file PrintJet was given (it may lose access to it); "Open in" copies in Inbox go.
    private nonisolated static func copy(_ url: URL, into folder: URL) async throws -> URL {
        try await Task.detached(priority: .userInitiated) {
            let scoped = url.startAccessingSecurityScopedResource()
            defer { if scoped { url.stopAccessingSecurityScopedResource() } }
            let ext = url.pathExtension.isEmpty ? "docx" : url.pathExtension.lowercased()
            let dest = folder.appendingPathComponent("source").appendingPathExtension(ext)
            do {
                try FileManager.default.copyItem(at: url, to: dest)
            } catch {
                throw WordError("PrintJet couldn't read that Word file.")
            }
            if Self.isInbox(url) { try? FileManager.default.removeItem(at: url) }
            return dest
        }.value
    }

    /// Files other apps hand PrintJet with "Open in" or "Copy to" land in Documents/Inbox.
    private nonisolated static func isInbox(_ url: URL) -> Bool {
        guard let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first else { return false }
        let inbox = docs.appendingPathComponent("Inbox", isDirectory: true).resolvingSymlinksInPath().path
        return url.resolvingSymlinksInPath().path.hasPrefix(inbox + "/")
    }

    nonisolated static func remove(_ folder: URL) {
        DispatchQueue.global(qos: .utility).async { try? FileManager.default.removeItem(at: folder) }
    }

    nonisolated static func title(_ url: URL) -> String {
        let name = url.deletingPathExtension().lastPathComponent.removingPercentEncoding ?? url.deletingPathExtension().lastPathComponent
        let t = name.trimmingCharacters(in: .whitespacesAndNewlines)
        return t.isEmpty ? "Document" : t
    }

    /// "Report.pdf", without characters file systems refuse (as Android names it).
    nonisolated static func fileName(_ title: String) -> String {
        let bad = Set("\\/:*?\"<>|")
        let cleaned = String(title.map { c in bad.contains(c) || c.unicodeScalars.contains { $0.value < 0x20 } ? "_" : c })
            .trimmingCharacters(in: .whitespacesAndNewlines)
        let name = String(cleaned.prefix(120))
        return (name.isEmpty || name.hasPrefix(".") ? "Document" : name) + ".pdf"
    }

    /// "A4", "Letter" or "210 × 297 mm" for a page of [w] × [h] points (as Android names it).
    nonisolated static func paperName(_ w: Double, _ h: Double) -> String {
        let (s, l) = w <= h ? (w, h) : (h, w)
        func near(_ a: Double, _ b: Double) -> Bool { abs(a - b) < 3 }
        let name: String
        if near(s, 595.3) && near(l, 841.9) { name = "A4" }
        else if near(s, 612) && near(l, 792) { name = "Letter" }
        else if near(s, 612) && near(l, 1008) { name = "Legal" }
        else if near(s, 419.5) && near(l, 595.3) { name = "A5" }
        else if near(s, 841.9) && near(l, 1190.6) { name = "A3" }
        else { name = "\(Int((w / 72 * 25.4).rounded())) × \(Int((h / 72 * 25.4).rounded())) mm" }
        return w > h && !name.hasSuffix("mm") ? name + " landscape" : name
    }

    // MARK: - Screenshots (DemoMode)

    /// The converting screen, with nothing being converted.
    func installDemoConverting(title: String) {
        converting = Converting(title: title, again: false)
    }

    /**
     Converts a sample made in code as if it came from WhatsApp: the notice (WordSamples.demo) or,
     [plain], a letter without page numbers; [addNumbers] then turns Page numbers on.
     */
    func openDemo(state: AppState, plain: Bool = false, addNumbers: Bool = false) {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("PrintJetWordDemo", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let url = dir.appendingPathComponent(plain ? "Annual meeting.docx" : "Term 2 notice.docx")
        do {
            try (plain ? WordSamples.plainLetter() : WordSamples.demo()).write(to: url)
        } catch {
            state.openError = "The sample Word file couldn't be written."
            return
        }
        UserDefaults.standard.set(false, forKey: Self.pageNumbersKey)
        demoAddsNumbers = addNumbers
        open(url, state: state)
    }

    private var demoAddsNumbers = false
}
