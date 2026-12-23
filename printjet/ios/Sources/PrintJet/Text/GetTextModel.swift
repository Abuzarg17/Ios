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
    @Published private(set) var edits = TextEdits() { didSet { lookForDetails(oldValue.pages) } }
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
    /// What else than corrections is saved nowhere: a sentence for the user.
    private var onlyHere: String?
    /// What the last file made holds of the text.
    private var written: [TextPage?] = []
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
            let made = try await opened(files, name)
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
                }
                try Task.checkCancellation()
                (self.reader, work, version, edits, showsPage) = (reader, made, doc?.changed, TextEdits(pages), !hides)
            } catch {
                made.remove()
                throw error
            }
            if files.contains(where: \.isTaken) { onlyHere = files.count == 1 ? "The photo is saved nowhere else." : "The photos are saved nowhere else." }
            await keep()
            readRest()
        }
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
        if converted != nil { out.append("The handwriting is gone then. Save the pages as a new file to keep both.") }
        return out.isEmpty ? nil : out.joined(separator: " ")
    }

    /// Beside a document that needs its password or a PIN, its text would lie open.
    private var keepsBeside: Doc? { work?.typed == false ? doc.flatMap { Library.shared.tree.isPrivate($0) ? nil : $0 } : nil }

    /// What was read stays with the document.
    private func keep() async {
        guard keepsBeside != nil else { return }
        let read = edits.read
        guard let data = try? await aside({ try TextKept.data(read) }), let doc = keepsBeside else { return }
        // The document is still what it was; if this fails, it is only read again.
        try? Library.shared.store.beside(doc) { try TextKept.write(data, in: $0) }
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
        guard let reader, !which.isEmpty, reading == nil else { return }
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
        edits.arrived(n, page)
        names = nil
        if ai, onlyHere == nil, keepsBeside == nil { onlyHere = "The text that the AI read is saved nowhere else." }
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
    var loses: String? { edits.changed ? "Your corrections are lost." : onlyHere }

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
        guard let work else { throw CancellationError() }
        let pages = edits.pages, folder = ToolFolder.new(), out = folder.appendingPathComponent("\(work.name).\(format.ending)")
        written = pages
        switch format {
        case .pages:
            let text = edits.unwritten, says = edits.onPages, old = doc.map(Library.shared.store.side)
            written = says
            return try await aside {
                if text.isEmpty { try FileManager.default.copyItem(at: work.file, to: out) } else {
                    let pdf = try PdfFile.raw(PdfFile.open(work.file))
                    try TextUnseen.write(text, in: pdf) { try Task.checkCancellation() }
                    try PdfFile.write(pdf, to: out)
                }
                return Made(file: out, side: try Self.side(says, from: old, in: folder))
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
        let folder = ToolFolder.new(), out = folder.appendingPathComponent("\(work.name).pdf")
        return try await aside {
            try FileManager.default.copyItem(at: converted.file, to: out)
            return Made(file: out, side: try Self.side(converted.pages, typed: true, from: nil, in: folder))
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

    /// The last file made is safe outside of here: leaving doesn't lose what is in it any more. [as]: it took the open document's place.
    func saved(as new: Doc? = nil) {
        // The converted pages aren't the open ones: these can't take that place any more.
        if converted != nil { converted?.saved = true } else if let new { version = new.changed }
        edits.saved(written)
        onlyHere = nil
    }

    // MARK: - Sample screens

    /// `-PJScreen tool-text-table` and the like, made of the sample document that is open. True for its details.
    func demo(_ screen: String) -> Bool {
        guard var page = edits.pages.first ?? nil else { return false }
        switch screen {
        case "tool-text-details": return true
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
        stop()
        finding?.cancel()
        let reading = task, work = work
        // The reader may still be at its page.
        Task {
            await reading?.value
            work?.remove()
        }
    }
}

extension ToolFile {
    /// A picture without a name of its own, from the camera or from Photos.
    var isPhoto: Bool { doc == nil && kind == .picture && name != url.deletingPathExtension().lastPathComponent }
    /// It was just taken with PrintJet's camera: there is no other copy of it.
    var isTaken: Bool { isPhoto && url.deletingLastPathComponent().standardizedFileURL != PhotoFiles.folder.standardizedFileURL }
}
