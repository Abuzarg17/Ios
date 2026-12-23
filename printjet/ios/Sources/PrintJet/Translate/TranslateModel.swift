import Network
import PDFKit
import UIKit

/// What is going on, with how much of it is done, 0 to 1.
struct TranslateWork: Equatable {
    var title: String
    var detail = ""
    var done = 0.0
}

/**
 Translate: a document's text in another language, both to be read and corrected. The work so far is
 kept in a folder of its own until the tool is left, should iOS close PrintJet; not for private
 documents and those opened with a password.

 There is one for the whole app: a translation goes on even if another screen lies on top.
 */
@MainActor
final class TranslateModel: ObservableObject {
    static let shared = TranslateModel()

    /// The open document; nil while the start screen shows.
    @Published var desk: TranslateDesk?
    @Published private(set) var work: TranslateWork?
    /// Something short is going on, such as writing a file.
    @Published private(set) var busy = false
    @Published var message: String?
    /// A PDF that waits for its password, and whether the last one typed was wrong.
    @Published private(set) var locked: ToolFile?
    @Published private(set) var wrongPassword = false
    @Published var noText = false
    /// The user is asked what to do with unsaved work before the tool is left.
    @Published var leaving = false
    /// Opens another document; it waits until the user has said what becomes of the unsaved work.
    @Published private(set) var next: (() -> Void)?
    /// The languages used last, the newest first.
    @Published private(set) var recent = (UserDefaults.standard.stringArray(forKey: recentKey) ?? []).compactMap(TranslateLanguages.of)

    private struct Source {
        var url: URL
        /// Only here: nothing of such a document goes to the disk.
        var password = ""
        var kind: DocKind { .of(url.pathExtension) }
    }

    private var sources: [Source] = []
    /// The copies of the document's files and the draft; a new one for each document.
    private var dir: URL?
    /// It was private, or had a password, when it was opened, or has become private while it shows (hide).
    private var isLocked = false
    /// It can have got a PIN since.
    var isSecret: Bool { isLocked || !origin.filter(library.tree.isPrivate).isEmpty }
    /// For a print of it, if it is private.
    var printOrigin: PrintOrigin? { isSecret ? PrintOrigin(docs: origin.filter(library.tree.isPrivate).map(\.id), isPrivate: true) : nil }
    private var job: Task<Void, Never>?
    /// Counts what [job] does: only the newest may change what shows.
    private var run = 0
    private var saving: Task<Void, Never>?
    private var library: Library { .shared }

    /// Drafts are written and thrown away one after the other: none comes back that was thrown away.
    private let disk = DispatchQueue(label: "app.printjet.translate", qos: .utility)
    private nonisolated static let drafts = (DemoMode.isOn ? FileManager.default.temporaryDirectory : URL.applicationSupportDirectory).appending(path: "Translate", directoryHint: .isDirectory)
    private nonisolated static let draft = "draft.json"
    private static let recentKey = "translateRecent"
    private static let mostRecent = 4
    private static let reading = "Reading the text"

    private init() { restore() }

    // MARK: - Opening

    /// Runs [then], after a question if that would take away work that isn't saved.
    private func ask(_ then: @escaping () -> Void) {
        if work != nil { cancel() }
        if desk?.loss == nil { then() } else { next = then }
    }

    func open(_ files: [ToolFile]) {
        if !files.isEmpty { ask { [self] in begin(files) } }
    }

    /// Another one for a document that is too long: it goes into the same language at once.
    func openInstead(_ files: [ToolFile]) {
        let to = desk?.chosen, ai = desk?.aiReads == true
        if !files.isEmpty { ask { [self] in begin(files, to: to, ai: ai) } }
    }

    /// The one that waits, without the unsaved work.
    func openNext() {
        let then = next
        next = nil
        then?()
    }

    func dropNext() { next = nil }

    private func begin(_ files: [ToolFile], to: TranslateLanguage? = nil, ai: Bool = false) {
        forget()
        guard files.allSatisfy({ Tool.translate.takes.contains($0.kind) }) else { return message = "Only PDFs, pictures, Word, PowerPoint and text files can be translated." }
        if files.count == 1, let doc = files[0].current, let format = TranslateFormat.of(doc.ext), let kept = TranslatedText.kept(in: library.store.side(of: doc)) {
            desk = .again(kept, from: doc.id, version: doc.changed, as: format)
            isLocked = library.tree.isPrivate(doc)
            if !isSecret { dir = Self.newFolder() }
            return
        }
        take(files, to: to, ai: ai, passwords: [:])
    }

    /// What waits for a password.
    private var waiting: (files: [ToolFile], to: TranslateLanguage?, ai: Bool, passwords: [UUID: String])?

    private func take(_ files: [ToolFile], to: TranslateLanguage?, ai: Bool, passwords: [UUID: String]) {
        waiting = nil
        locked = nil
        start { [self] in
            for file in files where file.kind == .pdf {
                do { _ = try await aside { try PdfFile.open(file.url, password: passwords[file.id] ?? "") } } catch let needs as LockedPdf {
                    try Task.checkCancellation()
                    waiting = (files, to, ai, passwords)
                    wrongPassword = needs.wrong
                    locked = file
                    return
                }
            }
            // The tool was left meanwhile, or another document was opened: nothing of this one may show there.
            try Task.checkCancellation()
            let docs = files.compactMap(\.current)
            let secret = !passwords.isEmpty || docs.contains(where: library.tree.isPrivate)
            var new = TranslateDesk()
            // Photos from the camera or the photo library have no name worth showing, and maybe nothing else has them.
            new.taken = files.allSatisfy { $0.kind == .picture && $0.doc == nil && $0.name.range(of: #"^Photo( \d+)?$"#, options: .regularExpression) != nil }
            new.shown.name = new.taken ? nil : files[0].name
            new.from = docs.map(\.id)
            new.aiCanRead = files.contains { $0.kind == .pdf || $0.kind == .picture }
            new.aiReads = ai && new.aiCanRead
            new.chosen = to
            if secret {
                sources = files.map { Source(url: $0.url, password: passwords[$0.id] ?? "") }
            } else {
                // Copies: the document may change or go meanwhile, and they are there for the next time.
                let folder = Self.newFolder()
                do {
                    let copies = try await aside {
                        try files.enumerated().map { i, file in
                            // What a photo's name says isn't always known here; what is in it is.
                            let ext = DocKind.of(file.url.pathExtension) == file.kind ? file.url.pathExtension : file.kind.extensions[0]
                            let to = folder.appendingPathComponent("\(i + 1).\(ext)")
                            try FileManager.default.copyItem(at: file.url, to: to)
                            return Source(url: to)
                        }
                    }
                    try Task.checkCancellation()
                    sources = copies
                } catch {
                    try? FileManager.default.removeItem(at: folder)
                    throw error is CancellationError ? error : LibraryError(Library.isFull(error) ? "The iPhone is full. Make some room, then try again." : "This document can't be opened.")
                }
                dir = folder
            }
            new.sources = sources.map(\.url.lastPathComponent)
            isLocked = secret
            desk = new
            keepDraft()
        } then: { [self] in
            if let to, desk != nil { translate(to) } else if DemoMode.screen?.hasPrefix("tool-translate-") == true, let german = TranslateLanguages.of("de") {
                if DemoMode.screen == "tool-translate-part" { desk?.didRead(TranslateDemo.book) }
                translate(german)
            }
        }
    }

    func unlock(_ password: String) {
        guard let w = waiting, let file = locked else { return }
        var passwords = w.passwords
        passwords[file.id] = password
        take(w.files, to: w.to, ai: w.ai, passwords: passwords)
    }

    /// Without its password there is nothing to translate.
    func skipLocked() {
        waiting = nil
        locked = nil
    }

    private static func newFolder() -> URL {
        var folder = drafts.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? folder.setResourceValues(values)
        return folder
    }

    // MARK: - Translating

    func translate(_ to: TranslateLanguage) {
        guard work == nil, !busy, desk != nil else { return }
        recent = Array(([to] + recent.filter { $0 != to }).prefix(Self.mostRecent))
        UserDefaults.standard.set(recent.map(\.code), forKey: Self.recentKey)
        desk?.chosen = to
        start(TranslateWork(title: desk?.needsReading(for: to) == true ? Self.reading : "Translating into \(to.name)")) { [self] in
            // Before a long scan is read for nothing.
            try await Self.checkConnection()
            if let d = desk, d.needsReading(for: to) {
                let pieces = try await read(d.aiReads)
                try Task.checkCancellation()
                desk?.didRead(pieces)
                keepDraft()
            }
            switch desk?.start(to) {
            case .ready: try await goOn()
            case .nothing: noText = true
            case .tooLong, nil: break
            }
        }
    }

    /// The chosen part of a document that is too long.
    func translatePart() {
        guard work == nil, !busy, let d = desk, let to = d.chosen, d.partFits else { return }
        start(TranslateWork(title: "Translating into \(to.name)")) { [self] in
            try await Self.checkConnection()
            desk?.startPart(to)
            try await goOn()
        }
    }

    /// Goes on with the translation into another language that broke off.
    func finishAttempt() {
        guard let a = desk?.attempt else { return }
        next = nil
        leaving = false
        desk?.aiReads = a.ai
        translate(a.to)
    }

    /// The text found by the iPhone wasn't enough: the AI reads the pages itself.
    func readWithAI() {
        noText = false
        desk?.aiReads = true
        if let to = desk?.chosen { translate(to) }
    }

    private func goOn() async throws {
        guard let a = desk?.now else { return }
        let whole: (size: Int, parts: Int) = desk?.toDo ?? (size: 0, parts: 0)
        func show() {
            let left: (size: Int, parts: Int) = desk?.toDo ?? (size: 0, parts: 0)
            work = TranslateWork(title: "Translating into \(a.to.name)", detail: whole.parts > 1 ? "\(whole.parts - left.parts) of \(whole.parts) parts done" : "", done: whole.size > 0 ? min(1, max(0, 1 - Double(left.size) / Double(whole.size))) : 0)
        }
        show()
        let left = try await Translator(to: a.to, ai: DemoMode.isOn ? TranslateDemo() : Claude.new).run(a.pieces, picture: picture) { i, piece in
            desk?.did(i, piece)
            show()
            keepDraft()
        }
        if left > 0 { throw AIError(message: left == 1 ? "The AI gave no usable translation of one part. Try it again." : "The AI gave no usable translation of \(left) parts. Try them again.") }
    }

    /// Ends the work; what is done stays.
    func cancel() {
        stop()
        settle()
    }

    private func settle() {
        if desk?.settle() == false { noText = true }
        keepDraft()
    }

    private static func checkConnection() async throws {
        if DemoMode.isOn { return }
        for await path in NWPathMonitor() {
            if path.status == .unsatisfied { throw AIError(message: "No connection to the AI. Check the internet and try again.") }
            break
        }
        try Task.checkCancellation()
    }

    /// All pages: as text, or as pictures that the AI has still to read.
    private func read(_ ai: Bool) async throws -> [TranslatePiece] {
        var pages: [String] = [], out: [TranslatePiece] = []
        for (i, source) in sources.enumerated() {
            if ai, source.kind == .pdf || source.kind == .picture {
                let count = source.kind == .pdf ? try await aside { try PdfFile.open(source.url, password: source.password).pageCount } : 1
                let first = (out.last?.page ?? -1) + 1
                out += (0..<count).map { TranslatePiece(page: first + $0, text: "", picture: true) }
                continue
            }
            let texts = try await text(source, i)
            if ai {
                // All of a Word or text file counts as one page among the pictures.
                let page = (out.last?.page ?? -1) + 1
                out += TranslatedText.pieces([texts.joined(separator: "\n\n")]).map { var p = $0; p.page = page; return p }
            } else { pages += texts }
        }
        let all = pages
        return ai ? out : try await aside { TranslatedText.pieces(all) }
    }

    /// The text of one of the files, with the progress over all of them.
    private func text(_ source: Source, _ i: Int) async throws -> [String] {
        let mine = run, files = sources.count
        func far(_ done: Int, _ of: Int) {
            guard mine == run, work != nil else { return }
            work = TranslateWork(title: Self.reading, detail: files > 1 ? "File \(i + 1) of \(files)" : of > 1 ? "Page \(min(done + 1, of)) of \(of)" : "", done: (Double(i) + Double(done) / Double(max(1, of))) / Double(files))
        }
        far(0, 1)
        guard source.kind == .pdf else { return try await DocText.read(source.url) }
        let doc = try await aside { try PdfFile.open(source.url, password: source.password) }
        return try await ListenPages.read(doc, recognising: far) { _, _ in }
    }

    /// The picture of a page of all the files, for the AI.
    private func picture(_ page: Int) async throws -> Attachment {
        let folder = ToolFolder.new()
        // Kept with a translation that was saved before it was finished.
        if let doc = library[desk?.from.first], desk?.reopened == true {
            let kept = library.store.side(of: doc).appendingPathComponent(TranslatedText.picture(page)), to = folder.appendingPathComponent("page.jpg")
            if (try? FileManager.default.copyItem(at: kept, to: to)) != nil { return Attachment(file: to, mime: Attachment.jpeg) }
        }
        let sources = sources
        return try await aside {
            var n = page
            for source in sources {
                if source.kind != .pdf {
                    if n == 0 { return try AIPictures.of(source.url, in: folder).attachment }
                    n -= 1
                    continue
                }
                let doc = try PdfFile.open(source.url, password: source.password)
                if n < doc.pageCount {
                    return try autoreleasepool {
                        guard let page = doc.page(at: n), let image = DocText.image(of: page) else { throw LibraryError("A page can't be read.") }
                        return try AIPictures.of(image, in: folder).attachment
                    }
                }
                n -= doc.pageCount
            }
            throw LibraryError("This page is gone. Translate the original document again.")
        }
    }

    // MARK: - Files

    /// The document it was made from that is still there; a private one first: what is made is kept as that one is.
    private var origin: [Doc] {
        let docs = (desk?.from ?? []).compactMap { library[$0] }
        return docs.filter(library.tree.isPrivate) + docs.filter { !library.tree.isPrivate($0) }
    }

    /// The saved translation that the changed one can take the place of.
    var replaceable: Doc? { desk?.reopened == true ? origin.first.flatMap { library.tree.isBinned($0) || $0.changed != desk?.version ? nil : $0 } : nil }

    /// Writes the translation in a folder of its own under its name.
    private func write(_ format: TranslateFormat) async throws -> URL {
        guard let t = desk?.shown else { throw CancellationError() }
        let file = ToolFolder.new().appendingPathComponent("\(t.title).\(format.ext)")
        if format == .pdf {
            let html = try await aside { TranslateFiles.html(t) }
            try await HtmlPdf.write(html, to: file, style: TranslateFiles.style)
        } else {
            try await aside {
                do { try (format == .word ? TranslateFiles.word(t) : Data(TranslateFiles.plain(t).utf8)).write(to: file) } catch { throw LibraryError("The file couldn't be written. The iPhone may be full.") }
            }
        }
        return file
    }

    /// The translation as a file for [then]: to share, print or save elsewhere. [then] also gets what to call once it is saved.
    func make(_ then: @escaping (URL, @escaping () -> Void) -> Void) {
        guard let d = desk else { return }
        start { [self] in
            let content = d.content, file = try await write(d.format)
            try Task.checkCancellation()
            then(file) { [weak self] in
                self?.desk?.saved(content)
                self?.keepDraft()
            }
        }
    }

    /// Puts the translation into My files, or in the place of the saved one; photos taken for it too.
    /// Then the document that waits is opened, or [then] gets the new one; if something else would be lost now, that is asked first.
    func save(replacing: Bool = false, then: @escaping (Doc) -> Void) {
        guard let d = desk, work == nil, !busy else { return }
        let go = next
        next = nil
        leaving = false
        start { [self] in
            let content = d.content, side = ToolFolder.new(), old = replacing ? replaceable : nil
            defer { try? FileManager.default.removeItem(at: side) }
            if replacing, old == nil { throw LibraryError("This document was changed or is gone. Save it as a new one.") }
            // The saved file keeps its type, whatever a new one would be.
            let file = try await write(old.flatMap { TranslateFormat.of($0.ext) } ?? d.format)
            try JSONEncoder().encode(d.shown).write(to: side.appendingPathComponent(TranslatedText.file))
            // Pages that the AI hasn't read yet go with it, to finish it later.
            for p in d.shown.pieces where p.picture {
                if let made = try? await picture(p.page) { try FileManager.default.moveItem(at: made.file, to: side.appendingPathComponent(TranslatedText.picture(p.page))) }
            }
            try Task.checkCancellation()
            let sources = origin
            let doc: Doc
            if let old {
                guard let new = try library.change({ try $0.replace(old.id, with: file, side: side) }) else { throw LibraryError("This document is gone. Save it as a new one.") }
                doc = new
                desk?.version = new.changed
            } else {
                let folder = try library.place(for: .converted, from: sources)
                guard let new = try library.change({ try $0.add([NewDoc(file, side: side, take: true)], to: folder, from: sources) }).first else { return }
                doc = new
            }
            desk?.saved(content)
            if d.hasPhotos { try await savePhotos(to: doc.folder) }
            keepDraft()
            if let go { ask(go) } else if desk?.loss == nil { then(doc) } else { leaving = true }
        }
    }

    /// Only the photos; then the document that waits is opened, or [then] leaves the tool.
    func keepPhotos(then: @escaping () -> Void) {
        let go = next
        next = nil
        leaving = false
        start { [self] in
            try await savePhotos(to: try library.place(for: .scans))
            keepDraft()
            if let go { ask(go) } else if desk?.loss == nil { then() } else { leaving = true }
        }
    }

    /// The photos as one PDF in [folder].
    private func savePhotos(to folder: String?) async throws {
        let photos = sources.map(\.url), file = ToolFolder.new().appendingPathComponent("Photos.pdf")
        try await aside { try PdfFile.write(pictures: photos, to: file) }
        try Task.checkCancellation()
        let words = TranslatedText(pieces: desk?.shown.pieces ?? []).title
        let name = desk?.shown.pieces.contains { !$0.text.allSatisfy(\.isWhitespace) } == true ? words : DocNames.next(in: library.tree.docs)
        try library.change { try $0.add([NewDoc(file, name: name, take: true)], to: folder) }
        desk?.taken = false
    }

    /// One side as a text file, for Read aloud.
    func listen(original: Bool, then: @escaping (ToolFile) -> Void) {
        guard let t = desk?.shown else { return }
        start { [self] in
            // The Lock Screen shows the name.
            let name = isSecret ? "Translation" : original ? t.name ?? "Original" : t.title
            let to = ToolFolder.new().appendingPathComponent("Text.txt")
            try await aside {
                do { try Data(t.text(original: original).utf8).write(to: to) } catch { throw LibraryError("The text can't be read aloud now. The iPhone may be full.") }
            }
            try Task.checkCancellation()
            var file = ToolFile(url: to, name: name)
            if isSecret { file.doc = origin.first(where: library.tree.isPrivate) }
            // It goes when the reader is left.
            ToolCopies.chosen([file])
            then(file)
        }
    }

    /// The translations saved in My files, the newest first; not those behind a PIN.
    func savedOnes() -> [Doc] {
        let tree = library.tree
        return tree.docs.filter {
            !$0.isFolder && $0.lock == nil && TranslateFormat.of($0.ext) != nil && !tree.isHidden($0)
                && FileManager.default.fileExists(atPath: library.store.side(of: $0).appendingPathComponent(TranslatedText.file).path)
        }.sorted { $0.changed > $1.changed }
    }

    // MARK: - Leaving

    /// The tool was opened, by a tile or with documents. What wasn't saved the last time shows again.
    func enter(_ files: [ToolFile]) {
        // What has got a PIN since it was left doesn't show to whoever opens the tool.
        if isSecret, !isLocked { forget() }
        if !files.isEmpty { open(files) } else if work == nil, desk?.loss == nil { forget() }
    }

    /// Whether Back does something else than leaving the tool.
    var holdsBack: Bool { work != nil || desk.map { $0.hasBefore || $0.loss != nil } == true }

    /// What Back does then.
    func back() {
        if work != nil { return cancel() }
        // A file that is still being written: what becomes of the work is asked now, not once that is done.
        if busy { stop() }
        if desk?.hasBefore == true { desk?.back() } else if desk?.loss != nil { leaving = true }
    }

    /// The tool was left. Back has asked about unsaved work before; who hasn't been asked, as when a
    /// widget opened something else, finds it here the next time, unless it is of a private document.
    func close() {
        if work != nil { cancel() } else if busy { stop() }
        leaving = false
        next = nil
        if desk?.loss == nil || isSecret { forget() }
    }

    /// The documents [ids] have become private: nothing of them stays for later, or shows without their PIN.
    func hide(_ ids: Set<String>) {
        guard let desk, !isLocked, !ids.isDisjoint(with: desk.from) else { return }
        guard Locks.shared.shows(.translate) else { return forget() }
        // It is still being worked on: it goes when the tool is left (close).
        isLocked = true
        saving?.cancel()
        if let dir { disk.async { try? FileManager.default.removeItem(at: dir.appendingPathComponent(Self.draft)) } }
    }

    /// Back to the start: the copies and the draft go.
    func forget() {
        stop()
        saving?.cancel()
        if let dir { disk.async { try? FileManager.default.removeItem(at: dir) } }
        dir = nil
        sources = []
        desk = nil
        isLocked = false
        waiting = nil
        locked = nil
        message = nil
        noText = false
        leaving = false
        next = nil
    }

    // MARK: - The draft

    /// Writes the draft a moment after the last change, or at once if iOS may close PrintJet now.
    func keepDraft(now: Bool = false) {
        saving?.cancel()
        if now { return writeDraft() }
        saving = Task {
            try? await Task.sleep(for: .milliseconds(800))
            if !Task.isCancelled { writeDraft() }
        }
    }

    private func writeDraft() {
        guard let desk, let dir, !isSecret else { return }
        let time = BackgroundTime("Translate"), file = dir.appendingPathComponent(Self.draft)
        disk.async {
            // Without it only the next start would miss something.
            try? JSONEncoder().encode(desk).write(to: file, options: .atomic)
            DispatchQueue.main.async { MainActor.assumeIsolated { time.end() } }
        }
    }

    /// What wasn't saved when iOS closed PrintJet; other leftovers go.
    private func restore() {
        let left = (try? FileManager.default.contentsOfDirectory(at: Self.drafts, includingPropertiesForKeys: nil)) ?? []
        for folder in left {
            if desk == nil, !DemoMode.isOn, let data = try? Data(contentsOf: folder.appendingPathComponent(Self.draft)), var old = try? JSONDecoder().decode(TranslateDesk.self, from: data) {
                old.resume()
                let tree = library.tree
                if old.loss != nil, !old.from.contains(where: { tree[$0].map(tree.isPrivate) == true }) {
                    desk = old
                    dir = folder
                    sources = old.sources.map { Source(url: folder.appendingPathComponent($0)) }
                    continue
                }
            }
            disk.async { try? FileManager.default.removeItem(at: folder) }
        }
    }

    // MARK: - One thing at a time

    /// Runs [block] as the work of this tool, or as something short. What it had done by the time it fails stays.
    private func start(_ what: TranslateWork? = nil, _ block: @escaping @MainActor () async throws -> Void, then: @escaping @MainActor () -> Void = {}) {
        stop()
        work = what
        busy = what == nil
        message = nil
        // It can take minutes, and a sleeping iPhone soon loses its connection.
        UIApplication.shared.isIdleTimerDisabled = what != nil
        let mine = run, time = BackgroundTime("Translate")
        job = Task {
            var problem: String?
            do { try await block() } catch is CancellationError {} catch { problem = ToolJob.sentence(error) }
            time.end()
            guard mine == run else { return }
            stop()
            if what != nil { settle() }
            if let problem { message = problem }
            if problem == nil { then() }
        }
    }

    private func stop() {
        job?.cancel()
        job = nil
        run += 1
        work = nil
        busy = false
        UIApplication.shared.isIdleTimerDisabled = false
    }
}

/// Translates the sample document on the sample screens: no question leaves the simulator.
private final class TranslateDemo: Claude {
    /// Too long to translate at once.
    static let book = (1...90).map { TranslatePiece(page: $0 - 1, text: "Chapter \($0)\n" + String(repeating: "The garden lies behind the house, and in the morning it is still wet. ", count: 40)) }

    private static let page = """
    Mietvertrag

    Seite 1 von 3

    1. Die Wohnung wird nur zum Wohnen vermietet. Sie hat zwei Zimmer, eine Küche und ein Bad.
    2. Die Miete beträgt 740 im Monat und ist am dritten Werktag fällig.
    3. Die Kaution beträgt zwei Monatsmieten und wird innerhalb von sechs Monaten zurückgezahlt.
    4. Schäden meldet der Mieter dem Vermieter sofort.
    5. Beide Seiten können den Vertrag mit einer Frist von drei Monaten kündigen.
    """

    override func extract(_ prompt: String, files: [Attachment], form: JSON) async throws -> JSON {
        let list = prompt.range(of: "The texts, as a JSON list:\n").flatMap { try? JSON(parsing: Data(prompt[$0.upperBound...].utf8)) }
        return ["translations": .array((list?.items ?? []).indices.map { .string(Self.page.replacingOccurrences(of: "Seite 1", with: "Seite \($0 + 1)")) })]
    }
}
