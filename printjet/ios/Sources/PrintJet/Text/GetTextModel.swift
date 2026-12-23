import SwiftUI

/// What can be saved: the pages themselves with the text in them, or the text as a document of its own.
enum TextFormat: String, CaseIterable, Identifiable {
    case pages, pdf, word, text

    var id: String { rawValue }

    var label: String {
        switch self {
        case .pages: "Pages"
        case .pdf: "Text as PDF"
        case .word: "Word"
        case .text: "Text file"
        }
    }

    var hint: String {
        switch self {
        case .pages: "As they are, with text you can search."
        case .pdf: "Only the text, on new pages."
        case .word: "Only the text, to go on writing."
        case .text: "Only the letters."
        }
    }

    var ending: String {
        switch self {
        case .pages, .pdf: "pdf"
        case .word: "docx"
        case .text: "txt"
        }
    }
}

/// Something to decide before the work goes on.
struct TextQuestion: Identifiable {
    let id = UUID()
    var title: String
    var text: String
    var yes: String
    var no = "Cancel"
    /// Something is lost by it.
    var loses = false
    var act: @MainActor () -> Void
    /// What the other answer does.
    var otherwise: (@MainActor () -> Void)?
}

/// Get text: opens documents, has them read, keeps what is corrected, and makes files of it.
@MainActor
final class GetTextModel: ObservableObject {
    /// Where the reading stands: [page], from 0, is being read; [done] of [of] are finished.
    struct Reading: Equatable {
        var page: Int
        var done = 0
        var of: Int
        var ai: Bool
    }

    /// The pages with their handwriting typed, and what they say.
    struct Converted {
        var file: URL
        var pages: [TextPage?]
        var reader: TextReader
        /// Its files are safe outside of here.
        var saved = false
    }

    /// A file to save, and what is kept beside it in My files.
    struct Made {
        var file: URL
        var side: URL?
    }

    /// Opening, typing, looking for names, making files.
    let job = ToolJob()
    @Published private(set) var work: TextWork?
    @Published private(set) var edits = TextEdits() {
        didSet {
            lookForDetails(oldValue.pages)
            keepDraft()
        }
    }
    @Published private(set) var reading: Reading? {
        didSet {
            guard (reading == nil) != (oldValue == nil) else { return }
            TextBackground.hold(reading != nil)
            // A locked iPhone stops PrintJet, and the reading with it.
            UIApplication.shared.isIdleTimerDisabled = reading != nil
        }
    }
    /// Something to know that isn't a problem.
    @Published var note: String?
    @Published var question: TextQuestion? { didSet { if question == nil { closed = .now } } }
    /// When the last question was answered.
    private var closed = ContinuousClock.now - .seconds(1)
    let passwordAsker = ToolQuestions()
    @Published private(set) var languages = TextLanguages.now
    @Published private(set) var details: [TextDetail] = []
    /// Names and businesses, once the AI was asked for them.
    @Published private(set) var names: [TextDetail]?
    @Published private(set) var converted: Converted?
    /// Whether the page stands beside its text; remembered with a document of My files.
    @Published private(set) var showsPage = true

    /// Draws the pages, and reads them.
    private(set) var reader: TextReader?
    /// Which version of the document of My files is open (Doc.changed): another tool may change it meanwhile.
    private var version: Date?
    /// What the document's own file has that a new one can't have.
    private var traits = PdfTraits()
    /// How many photos were just taken for this, and are saved nowhere else.
    private var photos = 0
    /// What the last file made holds of the text.
    private var written: [TextPage?] = []
    /// The pages whose text isn't in that file itself, only beside it in My files.
    private var onlyBeside: Set<Int> = []
    /// That file has the pages as they were.
    private var holdsPages = false
    /// The document that is marked as open here.
    private var held: String?
    private var isClosed = false
    /// The folder of the draft, once there is one.
    private var draft: URL?
    private var drafting: Task<Void, Never>?
    private var task: Task<Void, Never>?
    private var finding: Task<Void, Never>?
    /// Counts the readings: one that was stopped may still be at its page as the next begins.
    private var readings = 0

    var isFree: Bool { !job.isBusy && reading == nil }

    /// One alert at a time: the next one comes when the last has gone from the screen.
    func ask(_ new: TextQuestion) {
        Task {
            let gone = closed + .milliseconds(400)
            if gone > .now { try? await Task.sleep(until: gone, clock: .continuous) }
            question = new
        }
    }

    // MARK: - Opening

    func open(_ files: [ToolFile]) {
        guard !files.isEmpty else { return }
        job.run("Opening") { [self] in
            let library = Library.shared, doc = files.count == 1 ? library[files[0].doc?.id] : nil
            let name = files[0].isPhoto ? DocNames.next(in: library.tree.docs) : LibraryStore.clean(files[0].name)
            // Before what is kept beside it is looked at: nobody else writes there from now on.
            hold(doc?.id)
            let made: TextWork
            do { made = try await opened(files, name) } catch {
                hold(nil)
                throw error
            }
            do {
                let reader = try await aside { try TextReader(made.file) }, side = made.typed ? nil : doc.map(library.store.side)
                var pages: [TextPage?] = Array(repeating: nil, count: made.pages), hides = false
                if let side {
                    let kept = try await aside { TextKept.layout(in: side) }
                    if let kept, kept.count == made.pages { pages = kept }
                    hides = FileManager.default.fileExists(atPath: side.appendingPathComponent(Self.textOnly).path)
                }
                for n in pages.indices where pages[n] == nil {
                    try Task.checkCancellation()
                    if made.pages > 1 { job.progress = Double(n) / Double(made.pages) }
                    pages[n] = await reader.own(n)
                    // Only the AI could see more, and it is asked by hand.
                    if pages[n] == nil, languages.needsAI { pages[n] = await reader.part(n) }
                }
                try Task.checkCancellation()
                // One with a password can't be asked without it; that it goes is said anyway.
                traits = made.typed ? PdfTraits() : await Self.traits(of: doc)
                (self.reader, work, version, edits, showsPage) = (reader, made, doc?.changed, TextEdits(pages), !hides)
            } catch {
                made.remove()
                hold(nil)
                throw error
            }
            photos = files.filter(\.isTaken).count
            keepDraft()
            await keep()
            try Task.checkCancellation()
            if let doc, let old = await Self.leftover(of: doc) { return askToGoOn(old) { [self] in readRest() } }
            readRest()
        }
    }

    private static func traits(of doc: Doc?) async -> PdfTraits {
        guard let doc, doc.kind == .pdf, let pdf = try? PdfFile.open(Library.shared.file(of: doc)) else { return PdfTraits() }
        return await PdfFile.traits(pdf)
    }

    /// Marks the document as open here; nil: none is.
    private func hold(_ id: String?) {
        if let held { TextBackground.has(held, open: false) }
        held = isClosed ? nil : id
        if let held { TextBackground.has(held, open: true) }
    }

    /// Asks for the password of each file that needs one, until all are open.
    private func opened(_ files: [ToolFile], _ name: String) async throws -> TextWork {
        var passwords: [UUID: String] = [:]
        while true {
            do { return try await aside { [passwords] in try TextWork.open(files, name: name, passwords: passwords) } } catch let needs as TextWork.Locked {
                guard let typed = await passwordAsker.password(of: needs.file.name, wrong: needs.wrong) else { throw CancellationError() }
                passwords[needs.file.id] = typed
            }
        }
    }

    /// The document of My files that is open, as long as it is still the same.
    var doc: Doc? { Library.shared[work?.from?.doc?.id].flatMap { $0.changed == version ? $0 : nil } }

    /// The document whose place the new pages can take: they are a PDF, so a photo keeps its own.
    var replaces: Doc? { doc.flatMap { $0.ext.lowercased() == "pdf" ? $0 : nil } }

    /// What goes with the pages of [replaces]; nil if nothing does.
    var lostByReplacing: String? {
        var out: [String] = []
        if work?.typed == true { out.append("\(TextWork.noPassword) Anyone who gets the file can open it.") }
        if converted != nil { out.append("The handwriting is gone then.") }
        // Unless the file stays as it is.
        if converted != nil || !edits.unwritten.isEmpty || traits.isLimited {
            let library = Library.shared, written = converted != nil || !edits.unwritten.isEmpty
            if let more = SignatureLoss.words(
                scanned: converted != nil && library.hasScan(doc), signed: traits.isSigned, limited: traits.isLimited, attached: traits.losesFiles,
                edited: written && library.isEdited(doc), locked: false
            ) { return (out + [more]).joined(separator: " ") }
        }
        if converted != nil { out.append("Save the pages as a new file to keep both.") }
        return out.isEmpty ? nil : out.joined(separator: " ")
    }

    /// Beside a document that needs its password or a PIN, its text would lie open.
    private var keepsBeside: Doc? { work?.typed == false ? doc.flatMap { Library.shared.tree.isPrivate($0) ? nil : $0 } : nil }

    /// What was read stays with the document. If that fails, such as on a full iPhone, what the AI read counts as not saved; the rest is only read again.
    private func keep() async {
        guard keepsBeside != nil else { return }
        let read = edits.read
        guard let data = try? await aside({ try TextKept.data(read) }), let doc = keepsBeside else { return }
        do { try Library.shared.store.beside(doc) { try TextKept.write(data, in: $0) } } catch { return }
        if !edits.loose.isEmpty, edits.read == read { edits.kept() }
    }

    // MARK: - Reading

    /// Reads the pages that have no text yet.
    func readRest() { read(edits.missing) }

    /// The pages that are pictures of text, as if they were new; what is there stays until its page is done.
    func readAgain() {
        // The AI asks a question of its own.
        again(edits.pictures, "Read again?", always: !languages.needsAI) { [self] in read(edits.pictures) }
    }

    func readWithAI(_ which: [Int]) { again(which, "Read with AI?") { [self] in askToSend(which) } }

    private func read(_ which: [Int]) { if languages.needsAI { askToSend(which) } else { start(which) } }

    /// Asks before pages are read again, if that loses corrections or takes long.
    private func again(_ which: [Int], _ title: String, always: Bool = false, _ act: @escaping @MainActor () -> Void) {
        let lost = edits.isCorrected(which)
        guard !which.isEmpty, always || lost else { return act() }
        let what: String
        if which.count > 1 { what = "\(which.count) pages are read again." } else { what = edits.pages.count > 1 ? "Page \(which[0] + 1) is read again." : "The page is read again." }
        ask(TextQuestion(title: title, text: what + (lost ? " Your corrections there are lost." : ""), yes: "Read again", loses: lost, act: act))
    }

    func choose(_ new: TextLanguages) {
        guard new != languages else { return }
        let which = edits.pictures
        let take: @MainActor () -> Void = { [self] in
            (languages, TextLanguages.now) = (new, new)
            guard !which.isEmpty else { return }
            // Read in the wrong language, the text is of no use. If the AI is to read, that is only sure once the user agrees.
            if !new.needsAI { edits.forget(which) }
            read(which)
        }
        guard edits.isCorrected(which) else { return take() }
        ask(TextQuestion(title: "Read again?", text: "The text is read in the new language. Your corrections are lost.", yes: "Read again", loses: true, act: take))
    }

    private func askToSend(_ which: [Int]) {
        guard !which.isEmpty else { return }
        ask(TextQuestion(
            title: which.count == 1 ? "Send this page to Anthropic?" : "Send \(which.count) pages to Anthropic?",
            text: "The AI also reads handwriting and languages that the iPhone can’t. Pictures of the pages go to Anthropic over the internet and are read there.",
            yes: "Send"
        ) { [self] in start(which, ai: true) })
    }

    private func start(_ which: [Int], ai: Bool = false) {
        guard let reader, !which.isEmpty, reading == nil, !isClosed else { return }
        note = nil
        readings += 1
        reading = Reading(page: which[0], of: which.count, ai: ai)
        let before = task, languages = languages, number = readings, time = BackgroundTime("Reading text")
        task = Task {
            // One that was stopped ends first.
            await before?.value
            var failed: [Int] = []
            do {
                for (i, n) in which.enumerated() {
                    try Task.checkCancellation()
                    reading = Reading(page: n, done: i, of: which.count, ai: ai)
                    do {
                        let page = try await ai ? reader.ask(n, languages) : reader.read(n, languages)
                        try Task.checkCancellation()
                        arrived(n, page, ai: ai)
                        await keep()
                    } catch {
                        try Task.checkCancellation()
                        // The connection or the account: the next page would meet the same problem.
                        if let known = error as? AIError, !known.thisOnly { throw known }
                        failed.append(n)
                    }
                }
                finished(which, failed, ai: ai)
            } catch is CancellationError {} catch { job.problem = ToolJob.sentence(error) }
            if number == readings { reading = nil }
            time.end()
        }
    }

    private func arrived(_ n: Int, _ page: TextPage, ai: Bool) {
        edits.arrived(n, page, loose: ai)
        names = nil
    }

    private func finished(_ which: [Int], _ failed: [Int], ai: Bool) {
        let found = which.contains { edits.read[$0]?.isEmpty == false }
        if failed.count == which.count {
            guard ai else { return job.problem = "The text couldn’t be read. Try again." }
            return job.problem = failed.count == 1 ? "The AI couldn’t read page \(failed[0] + 1). Try again." : "The AI couldn’t read these pages. Try again."
        }
        if !failed.isEmpty { return job.problem = "\(Self.named(failed)) couldn’t be read. The others are here." }
        if !found, edits.read.allSatisfy({ $0?.isEmpty != false }) {
            note = "No text was found. If there is some, choose its language."
        }
        guard found else { return }
        if ai, canType, which.contains(where: { edits.read[$0]?.handwritten == true }) { askToType() } else { TextBackground.offer { ask($0) } }
    }

    /// "Page 3" or "Pages 3, 5".
    static func named(_ pages: [Int]) -> String {
        let numbers: [String] = pages.map { String($0 + 1) }
        return (pages.count == 1 ? "Page " : "Pages ") + numbers.joined(separator: ", ")
    }

    /// Stops the reading, the typing or the making of a file; what is done stays, and the other pages count as not read.
    func stop() {
        task?.cancel()
        job.stop()
        // Nobody has to wait for the end of its page.
        reading = nil
    }

    // MARK: - Correcting

    /// Changes page [n]; [what] is the thing on it that is changed, such as one field.
    func edit(_ n: Int, _ what: String? = nil, _ by: (TextPage) -> TextPage) { if reading == nil { edits.edit(n, what, by: by) } }

    /// Both return the page that changed: another one may be on the screen.
    func undo() -> Int? { edits.undo() }
    func redo() -> Int? { edits.redo() }

    /// What is lost by leaving now, as a sentence; nil if nothing is.
    var loses: String? {
        if edits.changed { return "Your corrections are lost." }
        if photos > 0 { return photos == 1 ? "The photo is saved nowhere else." : "The photos are saved nowhere else." }
        return edits.loose.isEmpty ? nil : "The text that the AI read is saved nowhere else."
    }

    private static nonisolated let textOnly = "text-only"

    func togglePage() {
        showsPage.toggle()
        guard let doc else { return }
        try? Library.shared.store.beside(doc) { side in
            let mark = side.appendingPathComponent(Self.textOnly)
            if showsPage { try FileManager.default.removeItem(at: mark) } else { try Data().write(to: mark) }
        }
    }

    // MARK: - Details

    private func lookForDetails(_ before: [TextPage?]) {
        guard edits.pages != before else { return }
        finding?.cancel()
        let pages = edits.pages
        finding = Task {
            // Not for every letter that is typed.
            try? await Task.sleep(for: .milliseconds(300))
            guard !Task.isCancelled, let found = try? await aside({ TextDetails.find(pages.joined) }), !Task.isCancelled else { return }
            details = found
        }
    }

    /// Has the AI look for names and businesses: the text is sent, which the button says.
    func findNames() {
        let text = edits.pages.joined
        guard !text.isBlank else { return }
        job.run("Looking for names") { [self] in names = try await TextReader.names(in: text) }
    }

    // MARK: - Handwriting

    /// Whether there is handwriting that can be typed on its page.
    var canType: Bool { work?.mayChange == true && edits.handwritten }

    func askToType() {
        ask(TextQuestion(
            title: "Type the handwriting?",
            text: "PrintJet can replace the handwriting on the pages with typed letters. Tables stay as they are. You see the result before anything is saved.",
            yes: "Convert", no: "Keep as it is"
        ) { [self] in type() })
    }

    private func type() {
        guard let work else { return }
        let pages = edits.pages, out = work.file.deletingLastPathComponent().appendingPathComponent("typed.pdf")
        job.run("Converting") { [self] in
            let reader = try await aside { [job] in
                try TextTyped.write(work.file, pages, to: out) { job.far(Double($0) / Double($1)) }
                return try TextReader(out)
            }
            converted = Converted(file: out, pages: pages, reader: reader)
        }
    }

    /// Leaves the converted pages; the text stays.
    func dropConverted() {
        guard let file = converted?.file else { return }
        converted = nil
        try? FileManager.default.removeItem(at: file)
    }

    // MARK: - Saving

    /// What can be made of the open document.
    var formats: [TextFormat] { TextFormat.allCases.filter { $0 != .pages || work?.mayChange == true } }

    /// Writes what is to be saved, shared or printed.
    func make(_ format: TextFormat) async throws -> Made {
        let folder = ToolFolder.new()
        do { return try await make(format, in: folder) } catch {
            try? FileManager.default.removeItem(at: folder)
            throw error
        }
    }

    private func make(_ format: TextFormat, in folder: URL) async throws -> Made {
        guard let work else { throw CancellationError() }
        let pages = edits.pages, out = folder.appendingPathComponent("\(work.name).\(format.ending)")
        (written, onlyBeside, holdsPages) = (pages, [], format == .pages)
        switch format {
        case .pages:
            let text = edits.unwritten, says = edits.onPages, old = doc.map(Library.shared.store.side)
            (written, onlyBeside) = (says, Set(says.indices.filter { says[$0]?.source == .seen }))
            return try await aside {
                if text.isEmpty { try FileManager.default.copyItem(at: work.file, to: out) } else {
                    let pdf = try PdfFile.raw(PdfFile.open(work.file))
                    try TextUnseen.write(text, in: pdf) { try Task.checkCancellation() }
                    try PdfFile.write(pdf, to: out)
                }
                let side = try Self.side(says, from: old, in: folder)
                // Edit PDF would begin with the pages as they were before this text was on them.
                if !text.isEmpty { try? FileManager.default.removeItem(at: side.appendingPathComponent(EditKept.folder, isDirectory: true)) }
                return Made(file: out, side: side)
            }
        case .pdf: try await HtmlPdf.write(TextFiles.html(pages), to: out, style: TextFiles.style)
        case .word: try await aside { try TextFiles.word(pages).write(to: out) }
        case .text: try await aside { try TextFiles.plain(pages).write(to: out) }
        }
        return Made(file: out)
    }

    /// The document with the handwriting typed. Its pages look different now, so what was kept for the old ones doesn't go with it.
    func makeConverted() async throws -> Made {
        guard let work, let converted else { throw CancellationError() }
        // What isn't on the pages can still get lost: corrections of printed words.
        written = edits.onPages
        for n in written.indices where converted.pages[n]?.handwritten == true { written[n] = converted.pages[n] }
        // The writing itself is gone in it.
        holdsPages = false
        onlyBeside = Set(written.indices.filter { written[$0]?.source == .seen && converted.pages[$0]?.handwritten != true })
        let folder = ToolFolder.new(), out = folder.appendingPathComponent("\(work.name).pdf")
        do {
            return try await aside {
                try FileManager.default.copyItem(at: converted.file, to: out)
                return Made(file: out, side: try Self.side(converted.pages, typed: true, from: nil, in: folder))
            }
        } catch {
            try? FileManager.default.removeItem(at: folder)
            throw error
        }
    }

    /// What goes beside a new document: all that lay beside [old], and what its pages say, which is unseen on them now.
    private static nonisolated func side(_ pages: [TextPage?], typed: Bool = false, from old: URL?, in folder: URL) throws -> URL {
        let to = folder.appendingPathComponent("side", isDirectory: true)
        if let old, FileManager.default.fileExists(atPath: old.path) { try FileManager.default.copyItem(at: old, to: to) } else { try FileManager.default.createDirectory(at: to, withIntermediateDirectories: true) }
        try TextKept.keep(pages.map { page -> TextPage? in
            guard var page, page.source != .seen || typed && page.handwritten else { return page }
            page.source = .unseen
            return page
        }, in: to)
        return to
    }

    /// The last file made is safe outside of here: leaving doesn't lose what is in it any more. [as]: it took the open document's place. [beside]: what goes beside it was kept, too.
    func saved(as new: Doc? = nil, beside: Bool = true) {
        edits.saved(written, without: beside ? [] : onlyBeside)
        if holdsPages { photos = 0 }
        // The converted pages aren't the open ones: these can't take that place any more.
        if converted != nil { converted?.saved = true } else if let new { tookPlace(new) }
        keepDraft()
    }

    /// The document has the text on its pages now, and the next file is made of these. If they can't be had, this isn't that document any more.
    private func tookPlace(_ new: Doc) {
        guard let old = work?.file else { return }
        // A new name: the reader still has the old one open.
        let file = old.deletingLastPathComponent().appendingPathComponent("\(UUID().uuidString).pdf")
        do { try FileManager.default.copyItem(at: Library.shared.file(of: new), to: file) } catch { return }
        work?.file = file
        version = new.changed
        edits.tookPlace(written)
    }

    // MARK: - The draft

    /// Beside the documents, not among the temporary files: those go when PrintJet starts.
    private nonisolated static let drafts = URL.applicationSupportDirectory.appending(path: "GetText", directoryHint: .isDirectory)
    /// Writes and removes drafts one after the other: none comes back that was removed.
    private static let disk = DispatchQueue(label: "GetTextModel.drafts", qos: .utility)
    /// The drafts of the tools that are open, by the names of their folders.
    private static var live: Set<String> = []

    /// Nothing of what is private, or needed a password, goes into a draft.
    private var mayDraft: Bool {
        guard let work, !work.typed, !DemoMode.isOn else { return false }
        return !work.files.contains { $0.doc != nil && $0.current.map(Library.shared.tree.isPrivate) != false }
    }

    /// Writes down what isn't saved a moment after the last change, or at once if iOS may close PrintJet; removes it when nothing would be lost.
    func keepDraft(now: Bool = false) {
        drafting?.cancel()
        guard draft != nil || loses != nil else { return }
        if now { return writeDraft() }
        drafting = Task {
            try? await Task.sleep(for: .milliseconds(800))
            if !Task.isCancelled { writeDraft() }
        }
    }

    private func writeDraft() {
        guard let work, loses != nil, mayDraft else { return forgetDraft() }
        let folder = draft ?? Self.drafts.appendingPathComponent(UUID().uuidString, isDirectory: true)
        draft = folder
        Self.live.insert(folder.lastPathComponent)
        let new = TextDraft(name: work.name, file: work.file.lastPathComponent, pages: edits.pages, read: edits.read, loose: edits.loose, photos: photos, mayChange: work.mayChange, from: work.files.map(\.doc?.id), version: version)
        let time = BackgroundTime("Get text"), pdf = work.file, copies = ToolCopies.hold([work.file])
        Self.disk.async {
            // Without it only the next start would miss something.
            try? new.write(to: folder, pages: pdf)
            var all = Self.drafts, values = URLResourceValues()
            values.isExcludedFromBackup = true
            try? all.setResourceValues(values)
            DispatchQueue.main.async {
                MainActor.assumeIsolated { time.end() }
                withExtendedLifetime(copies) {}
            }
        }
    }

    /// Nothing of it is needed any more.
    func forgetDraft() {
        drafting?.cancel()
        guard let folder = draft else { return }
        draft = nil
        Self.remove(folder)
    }

    private static func remove(_ folder: URL) {
        disk.async { try? FileManager.default.removeItem(at: folder) }
        live.remove(folder.lastPathComponent)
    }

    /// The documents [ids] have become private: no draft of them stays. A tool that is still open has its own copy of the pages.
    static func hide(_ ids: Set<String>) {
        disk.async {
            for folder in (try? FileManager.default.contentsOfDirectory(at: drafts, includingPropertiesForKeys: nil)) ?? [] {
                if let draft = TextDraft.at(folder), draft.from.contains(where: { $0.map(ids.contains) == true }) { try? FileManager.default.removeItem(at: folder) }
            }
        }
    }

    /// Drafts that no open tool has, the newest first; what can't be read, or has become private since, goes.
    private static func left() async -> [(folder: URL, draft: TextDraft)] {
        let live = live, drafts = drafts
        let all = try? await aside { () -> [(folder: URL, draft: TextDraft?, at: Date)] in
            var out: [(folder: URL, draft: TextDraft?, at: Date)] = []
            for folder in (try? FileManager.default.contentsOfDirectory(at: drafts, includingPropertiesForKeys: nil)) ?? [] where !live.contains(folder.lastPathComponent) {
                let about = try? folder.appendingPathComponent(TextDraft.list).resourceValues(forKeys: [.contentModificationDateKey])
                out.append((folder, TextDraft.at(folder), about?.contentModificationDate ?? .distantPast))
            }
            return out.sorted { $0.at > $1.at }
        }
        let tree = Library.shared.tree
        var out: [(folder: URL, draft: TextDraft)] = []
        for one in all ?? [] where !Self.live.contains(one.folder.lastPathComponent) {
            if let draft = one.draft, !draft.from.contains(where: { $0.flatMap { tree[$0] }.map(tree.isPrivate) == true }) { out.append((one.folder, draft)) } else { remove(one.folder) }
        }
        return out
    }

    private static func leftover(of doc: Doc) async -> (folder: URL, draft: TextDraft)? { await left().first { $0.draft.isOf(doc.id, doc.changed) } }

    /// The tool was opened without a document: PrintJet may have been closed with something unsaved.
    func offerDraft() {
        guard !DemoMode.isOn else { return }
        Task {
            guard let old = await Self.left().first, work == nil, isFree, !isClosed else { return }
            askToGoOn(old) {}
        }
    }

    private func askToGoOn(_ old: (folder: URL, draft: TextDraft), otherwise: @escaping @MainActor () -> Void) {
        askToGoOn(name: old.draft.name, go: { [self] in resume(old) }) {
            Self.remove(old.folder)
            otherwise()
        }
    }

    private func askToGoOn(name: String, go: @escaping @MainActor () -> Void, otherwise: @escaping @MainActor () -> Void) {
        ask(TextQuestion(title: "Go on where you stopped?", text: "PrintJet was closed before you saved the text of “\(name)”.", yes: "Go on", no: "Discard it", act: go, otherwise: otherwise))
    }

    private func resume(_ old: (folder: URL, draft: TextDraft)) {
        let (folder, draft) = old, before = work
        job.run("Opening") { [self] in
            let to = ToolFolder.new(), file = to.appendingPathComponent(draft.file)
            do {
                let reader = try await aside {
                    try FileManager.default.copyItem(at: folder.appendingPathComponent(draft.file), to: file)
                    return try TextReader(file)
                }
                guard await reader.pages == draft.pages.count else { throw LibraryError("This text can’t be opened any more.") }
                try Task.checkCancellation()
                let files = draft.from.map { id in Library.shared[id].map { ToolFile($0) } ?? ToolFile(url: file, name: draft.name) }
                traits = await Self.traits(of: files.count == 1 ? files[0].doc : nil)
                try Task.checkCancellation()
                hold(files.count == 1 ? files[0].doc?.id : nil)
                self.draft = folder
                Self.live.insert(folder.lastPathComponent)
                (self.reader, version, photos) = (reader, draft.version, draft.photos)
                work = TextWork(name: draft.name, file: file, pages: draft.pages.count, files: files, typed: false, mayChange: draft.mayChange)
                edits = TextEdits(draft.pages, read: draft.read, loose: draft.loose)
                before?.remove()
                readRest()
            } catch {
                try? FileManager.default.removeItem(at: to)
                throw error
            }
        }
    }

    // MARK: - Sample screens

    /// `-PJScreen tool-text-table` and the like, made of the sample document that is open. True for its details.
    func demo(_ screen: String) -> Bool {
        guard var page = edits.pages.first ?? nil else { return false }
        switch screen {
        case "tool-text-details": return true
        case "tool-text-draft": askToGoOn(name: work?.name ?? "", go: {}) {}
        case "tool-text-table":
            let place = TextBox(0.12, 0.3, 0.88, 0.62), rows = [["What", "When", "Sum"], ["Rent", "3rd working day", "740"], ["Heating", "with the rent", "85"], ["Deposit", "1 March 2027", "1,480"]]
            guard let table = TextTable.of(100, place, rows) else { return false }
            page.parts = page.parts.filter { $0.box.bottom < place.top } + [.table(table.merged(2...2, 1...2))]
            edits.arrived(0, page)
        case "tool-text-typed":
            for i in page.parts.indices where (2...5).contains(i) {
                guard case .piece(var p) = page.parts[i] else { continue }
                p.hand = true
                page.parts[i] = .piece(p)
            }
            edits.arrived(0, page)
            type()
        default: break
        }
        return false
    }

    // MARK: - Leaving

    /// The screen was left for good.
    func close() {
        guard !isClosed else { return }
        isClosed = true
        stop()
        finding?.cancel()
        // Whoever left on purpose was asked, and the draft is gone. Otherwise something else was opened in this place: it is offered the next time.
        keepDraft(now: true)
        if let draft { Self.live.remove(draft.lastPathComponent) }
        hold(nil)
        let reading = task, work = work
        // The reader may still be at its page, and the draft may still take the pages from there.
        Task {
            await reading?.value
            Self.disk.async { work?.remove() }
        }
    }
}

extension ToolFile {
    /// A picture without a name of its own, from the camera or from Photos.
    var isPhoto: Bool { doc == nil && kind == .picture && name != url.deletingPathExtension().lastPathComponent }
    /// It was just taken with PrintJet's camera: there is no other copy of it.
    var isTaken: Bool { isPhoto && url.deletingLastPathComponent().standardizedFileURL != PhotoFiles.folder.standardizedFileURL }
}
