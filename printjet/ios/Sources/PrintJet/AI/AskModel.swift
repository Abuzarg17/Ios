import PDFKit
import SwiftUI

/// What the button on a message about a problem does.
enum AskFix { case retry, otherDocument, newChat }

/// Something doesn't fit into what the AI reads at once; [reason] is for the user.
struct TooBig {
    enum Place {
        /// The document alone, in a chat without an answer.
        case first
        /// A document added to a chat that goes on.
        case added
        /// The chat has become too long.
        case chat
    }

    var reason: String
    /// What a part can be taken from.
    var doc: Attached
    var place: Place
    /// Whether the document fits into a chat of its own.
    var fitsAlone = false
    /// How much of the document the AI itself takes, if it refused it.
    var share: Double?
}

/// The text of a document as it is read, page by page.
struct ReadText: Equatable {
    var done = 0
    var of = 0
    var text: String?
    var problem: String?
}

/**
 Ask AI: chats with or without documents. A chat is kept on the iPhone, with copies of its documents,
 once it has an answer; the user deletes it from the history. What was typed or photographed and not
 sent is kept with it as a draft. Chats about private documents, or some opened with a password,
 aren't kept.

 There is one for the whole app: an answer is written to its end even if the screen was left.
 */
@MainActor
final class AskModel: ObservableObject {
    static let shared = AskModel()

    private let store: ChatStore
    private var library: Library { .shared }

    /// The folder of the open chat; nil while the start screen shows.
    @Published private(set) var chat: URL?
    @Published private(set) var title: String?
    @Published private(set) var turns: [Turn] = []
    /// The document that goes with the next question.
    @Published private(set) var attached: Attached?
    /// A PDF that waits for its password.
    @Published private(set) var locked: ToolFile? { didSet { lockedCopy = locked.map { .hold([$0.url]) } } }
    /// It still waits when the screen was left.
    private var lockedCopy: ToolCopies?
    @Published private(set) var wrongPassword = false
    /// False while a private document, or one opened with a password, is in the chat: it goes when the chat is left.
    @Published private(set) var kept = true
    /// The answer being written; "" while the AI is still reading. Nil when idle.
    @Published private(set) var writing: String?
    @Published private(set) var opening = false
    @Published private(set) var message: String?
    @Published private(set) var fix: AskFix?
    @Published private(set) var history: [SavedChat] = []
    /// A task chosen before there was a document: it runs as soon as there is one.
    @Published private(set) var waiting: AskRequest?
    /// The user is being asked where the document comes from.
    @Published var choosing = false
    /// A task without a document: its question stands in the chat, and what is typed next answers it.
    @Published private(set) var asking: AskRequest?
    @Published private(set) var tooBig: TooBig?
    /// A document that would take the place of the one that waits for a question.
    @Published private(set) var replacing: Attached?
    /// The document a part is being chosen from.
    @Published private(set) var cutting: TooBig?
    @Published private(set) var suggestions: [String] = []
    /// Suggestions for a new document were asked for and are on their way.
    @Published private(set) var suggesting = false
    @Published private(set) var text = ReadText()
    /// The question being typed.
    @Published var input = ""

    private var job: Task<Void, Never>?
    /// Counts what [job] does: only the newest may change what shows.
    private var run = 0
    private var suggestJob: Task<Void, Never>?
    private var textJob: Task<Void, Never>?
    /// The question that is being answered, or the last one that got no answer.
    private var sent: Sent?
    private var failed: Sent?

    /// The API takes no larger pictures than 2000 once a chat has more than 20.
    nonisolated private static let edge = 1990
    static let goOnLabel = "Go on"

    init(root: URL? = nil) {
        var folder = root ?? (DemoMode.isOn ? FileManager.default.temporaryDirectory.appending(path: "Demo chats") : URL.applicationSupportDirectory.appending(path: "Ask"))
        store = ChatStore(root: folder)
        // The copies of documents in the chats stay on this iPhone, and out of its backups.
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? folder.setResourceValues(values)
        store.clearUp(startedAt: Date())
        history = listed
    }

    func say(_ text: String?, _ fix: AskFix? = nil) {
        message = text
        self.fix = fix
    }

    /// The button of the message.
    func useFix() {
        let fix = fix
        say(nil)
        switch fix {
        // What was typed is back in the field, and may have been changed there.
        case .retry: if let f = failed { if !f.typed.isEmpty && !input.isBlank { send() } else { submit(f) } }
        case .newChat:
            let typed = input
            leave(keepDraft: false)
            begin()
            input = typed
        case .otherDocument: choosing = true
        case nil: break
        }
    }

    // MARK: - Beginning

    /// From a tile, another tool or a document: [start] runs its task as soon as there is a document.
    func open(_ start: ToolStart) {
        let task = AskTask(start.part)?.request()
        if start.files.isEmpty && task == nil { return }
        closeChat()
        if start.files.isEmpty {
            if let task { self.start(task) }
        } else {
            waiting = task
            attach(start.files)
        }
    }

    func chooseDocument() {
        waiting = nil
        choosing = true
    }

    /// Runs a task on the chat; one without anything to work on asks for a document first.
    func start(_ task: AskRequest) {
        if writing != nil || opening { return }
        if attached != nil || !turns.isEmpty { ask(task.text, label: task.title) } else {
            asking = nil
            waiting = task
            choosing = true
        }
    }

    /// An idea needs no document: it asks what it has to know, or begins.
    func start(_ idea: AskIdea) {
        guard chat == nil else { return }
        begin()
        let request = idea.request()
        if idea.question == nil { ask(request.text, label: request.title) } else { asking = request }
    }

    /// The choice of a document is over without one.
    func endChoosing() {
        choosing = false
        waiting = nil
    }

    /// The task that asks for its document right now gets a text instead; one from earlier is forgotten.
    func startWithoutDocument() {
        begin()
        asking = choosing ? waiting : nil
        choosing = false
        waiting = nil
    }

    @discardableResult
    private func begin() -> URL {
        if let chat { return chat }
        let new = store.newChat()
        chat = new
        return new
    }

    // MARK: - The history

    func openSaved(_ saved: SavedChat) {
        if saved.dir == chat { return }
        closeChat()
        let turns = store.turns(of: saved.dir), draft = store.draft(of: saved.dir)
        guard !turns.isEmpty || draft != nil else { return say("This chat can't be opened.") }
        chat = saved.dir
        title = turns.isEmpty ? nil : saved.title
        self.turns = turns
        attached = draft?.attached
        asking = draft?.task
        input = draft?.typed ?? ""
        weigh()
    }

    /// Deletes [chats], but for the one that is open.
    func delete(_ chats: [SavedChat]) {
        chats.filter { $0.dir != chat }.forEach { store.delete($0.dir) }
        history = listed
    }

    /// Other documents are private now. Those in [gone] were deleted for good: the chats about them have
    /// a copy, and go too.
    func changed(gone: Set<String>) {
        if gone.isEmpty { history = listed } else { delete(store.list().filter { $0.from.contains(where: gone.contains) }) }
    }

    /// The chats about the same document as the open one.
    var aboutThis: [SavedChat] {
        let ids = Set(documents.flatMap(\.from)), marks = Set(documents.compactMap(\.mark))
        return history.filter { $0.from.contains(where: ids.contains) || $0.marks.contains(where: marks.contains) }
    }

    /// Without the chats about a document that is private by now. They are kept, and shown again once it isn't.
    private var listed: [SavedChat] {
        let tree = library.tree
        return store.list().filter { chat in !chat.from.contains { tree[$0].map(tree.isPrivate) == true } }
    }

    // MARK: - What isn't sent yet

    /// All documents of the open chat.
    private var documents: [Attached] { turns.compactMap(\.attached) + [attached].compactMap { $0 } }

    /// Works out whether the chat may be kept, from what is in it now.
    private func weigh() {
        let tree = library.tree
        kept = !documents.contains { d in d.secret || d.from.contains { tree[$0].map(tree.isPrivate) == true } }
    }

    /// What would be lost if the chat were left now; a question without its answer counts too.
    private var unsent: ChatDraft {
        guard let s = sent, writing != nil else { return ChatDraft(typed: input, attached: attached, task: asking) }
        return ChatDraft(typed: Self.both(s.typed, input), attached: turns.last?.attached, task: s.task)
    }

    private static func both(_ first: String, _ then: String) -> String { [first, then].filter { !$0.isBlank }.joined(separator: "\n") }

    /// Whether something goes for good when the chat is left: the user is asked first.
    var loses: Bool { !kept && (hasAnswer || writing != nil || unsent.isWork) }

    var hasAnswer: Bool { turns.contains { !$0.fromUser } }

    /// Why the user is asked before this chat makes room for another; nil if nothing is lost.
    var whyStay: String? {
        if loses { return Self.notKept }
        return writing == nil ? nil : "The AI is still writing an answer. It stops if you leave this chat."
    }

    static let notKept = "This chat isn't kept, as its document is private: its answers go, and what isn't sent yet. Copy or save what you need first."

    /// iOS may close PrintJet from here on: what isn't sent yet stays.
    func keepDraft() {
        guard let chat, FileManager.default.fileExists(atPath: chat.path) else { return }
        try? store.write(chat, draft: kept ? unsent : nil)
    }

    // MARK: - Documents

    /// Adds a document, or one or more pictures as the pages of one, to the next question.
    func attach(_ files: [ToolFile]) {
        choosing = false
        guard !files.isEmpty else { return }
        read(files)
    }

    func unlock(_ password: String) {
        guard let file = locked else { return }
        read([file], password: password)
    }

    /// Goes on when the screen is left.
    private func read(_ files: [ToolFile], password: String = "") {
        let copies = ToolCopies.hold(files.map(\.url))
        load { dir in
            defer { withExtendedLifetime(copies) {} }
            return try await Self.read(files, in: dir, password: password)
        }
    }

    func skipLocked() {
        locked = nil
        waiting = nil
        if nothingYet { closeChat() }
    }

    private var nothingYet: Bool { turns.isEmpty && attached == nil && asking == nil && input.isBlank }

    func removeAttached() {
        stopSuggesting()
        if let attached { Self.drop(attached) }
        attached = nil
        weigh()
        keepDraft()
    }

    nonisolated private static func drop(_ doc: Attached) { doc.files.forEach { try? FileManager.default.removeItem(at: $0.file) } }

    private func load(_ read: @escaping (URL) async throws -> Attached) {
        if opening || writing != nil { return }
        let dir = begin()
        opening = true
        failed = nil
        say(nil)
        run += 1
        let mine = run
        job = Task {
            var problem: String?
            do {
                var doc = try await read(dir)
                guard mine == run else { return Self.drop(doc) }
                doc = known(doc)
                locked = nil
                wrongPassword = false
                let before = turns.compactMap(\.attached)
                if let reason = Self.problem(of: doc, beside: before) {
                    tooBig = TooBig(reason: reason, doc: doc, place: turns.isEmpty ? .first : .added, fitsAlone: Self.problem(of: doc, beside: []) == nil)
                } else {
                    try add(doc, before)
                }
            } catch let needs as NeedsPassword {
                guard mine == run else { return }
                locked = needs.file
                wrongPassword = needs.wrong
            } catch {
                guard mine == run else { return }
                problem = (error as? LibraryError)?.errorDescription ?? (Library.isFull(error) ? "The iPhone is full. Make some room, then try again." : "This file can't be read. It may be damaged.")
            }
            opening = false
            if let problem {
                locked = nil
                let task = waiting
                // Nothing to talk about yet: back to the start screen, which shows the reason.
                if nothingYet { closeChat() }
                waiting = task
                say(problem, .otherDocument)
            } else if locked == nil && tooBig == nil && replacing == nil { goAhead() }
        }
    }

    /// With where it came from: the documents of My files, or a checksum of what isn't from there.
    private func known(_ doc: Attached) -> Attached {
        var doc = doc
        doc.secret = doc.secret || doc.from.contains { library[$0].map(library.tree.isPrivate) == true }
        return doc
    }

    /// Puts [doc] beside the next question. Pictures join those that wait there already; anything
    /// else would take their place, which the user is asked about.
    private func add(_ doc: Attached, _ before: [Attached]) throws {
        guard let old = attached else {
            attached = doc
            stopSuggesting()
            weigh()
            return keepDraft()
        }
        guard old.isPictures && doc.isPictures && old.part == nil else {
            replacing = doc
            return
        }
        var all = old
        all.name = old.own && doc.own ? "Photos" : old.name
        all.files += doc.files
        all.pages += doc.pages
        all.from += doc.from.filter { !old.from.contains($0) }
        all.whole = false
        all.own = old.own || doc.own
        all.secret = old.secret || doc.secret
        all.mark = nil
        if let reason = Self.problem(of: all, beside: before) {
            Self.drop(doc)
            throw LibraryError(reason)
        }
        stopSuggesting()
        attached = all
        weigh()
        keepDraft()
    }

    /// A document is there: what waited for it runs.
    private func goAhead() {
        guard let task = waiting ?? asking else { return }
        waiting = nil
        asking = nil
        ask(task.text, label: task.title)
    }

    /// Whether [replacing] takes the place of the document that waits for a question.
    func replace(_ yes: Bool) {
        guard let doc = replacing else { return }
        replacing = nil
        guard yes else {
            Self.drop(doc)
            waiting = nil
            return
        }
        removeAttached()
        attached = doc
        weigh()
        keepDraft()
        goAhead()
    }

    private struct NeedsPassword: Error {
        var file: ToolFile
        var wrong: Bool
    }

    nonisolated private static func read(_ files: [ToolFile], in dir: URL, password: String) async throws -> Attached {
        let from = files.compactMap { $0.doc?.id }
        func done(_ doc: Attached) -> Attached {
            var doc = doc
            doc.from = from
            doc.whole = files.count == 1 && from.count == 1
            doc.mark = from.isEmpty ? PdfFile.mark(files.map(\.url)) : nil
            return doc
        }
        func new(_ ext: String) -> URL { dir.appendingPathComponent("\(UUID().uuidString.prefix(12)).\(ext)") }

        if files.allSatisfy({ $0.kind == .picture }) {
            return done(try await Task.detached(priority: .userInitiated) {
                var made: [Attachment] = []
                do {
                    for file in files {
                        try Task.checkCancellation()
                        try autoreleasepool {
                            guard let image = ScanImaging.load(file.url, maxPixels: edge) else { throw LibraryError("A picture can't be read.") }
                            let to = new("jpg")
                            made.append(Attachment(file: to, mime: Attachment.jpeg))
                            try AIPictures.jpeg(image, width: image.width, height: image.height, quality: 0.88, to: to)
                        }
                    }
                } catch {
                    made.forEach { try? FileManager.default.removeItem(at: $0.file) }
                    throw error
                }
                return Attached(name: files.count == 1 ? files[0].name : from.isEmpty ? "Photos" : files[0].name, files: made, pages: made.count, own: from.isEmpty)
            }.value)
        }
        guard files.count == 1 else { throw LibraryError("Choose one document, or pictures only.") }
        let file = files[0]
        switch file.kind {
        case .pdf:
            return done(try await Task.detached(priority: .userInitiated) {
                let doc: PDFDocument
                do { doc = try PdfFile.open(file.url, password: password) } catch let locked as LockedPdf { throw NeedsPassword(file: file, wrong: locked.wrong) }
                let to = new("pdf")
                // The AI can't open what is encrypted, even where no password is asked for.
                if doc.isEncrypted { try PdfFile.write(PdfFile.unlocked(doc), to: to) } else { try FileManager.default.copyItem(at: file.url, to: to) }
                return Attached(name: file.name, files: [Attachment(file: to, mime: Attachment.pdf)], pages: doc.pageCount, secret: !password.isEmpty)
            }.value)
        case .word, .slides, .text:
            let text = try await DocText.read(file.url).filter { !$0.isBlank }.joined(separator: "\n\n").trimmingCharacters(in: .whitespacesAndNewlines)
            if text.isEmpty { throw LibraryError("There is no text in this document.") }
            return done(try write(text, name: file.name, to: new("txt")))
        default: throw LibraryError("The AI can't read this kind of file. Make a PDF of it first.")
        }
    }

    nonisolated private static func write(_ text: String, name: String, to: URL) throws -> Attached {
        try Data(text.utf8).write(to: to)
        return Attached(name: name, files: [Attachment(file: to, mime: Attachment.text)], pages: 0)
    }

    nonisolated private static func bytes(_ file: URL) -> Int { (try? FileManager.default.attributesOfItem(atPath: file.path))?[.size] as? Int ?? 0 }

    /// Why [doc] doesn't fit beside [before], or nil. The API's limits are for a whole chat, as each question sends all of it.
    nonisolated static func problem(of doc: Attached, beside before: [Attached]) -> String? {
        let all = before + [doc], files = all.flatMap(\.files)
        let which = before.isEmpty ? "This document is" : "The documents of this chat are together"
        if all.filter(\.isPdf).reduce(0, { $0 + $1.pages }) > Claude.maxPages { return "\(which) too long for the AI, which reads up to \(Claude.maxPages) pages." }
        if files.filter({ $0.mime == Attachment.jpeg }).count > Claude.maxPictures { return "The AI reads up to \(Claude.maxPictures) pictures in a chat." }
        let letters = files.filter { $0.mime == Attachment.text }.reduce(0) { $0 + ((try? String(contentsOf: $1.file, encoding: .utf8))?.count ?? 0) }
        if letters > Claude.maxText { return "\(which) too long for the AI." }
        if files.reduce(0, { $0 + bytes($1.file) }) > Claude.maxBytes { return "\(which) too big for the AI, which takes up to \(Claude.maxBytes / 1_048_576) MB." }
        return nil
    }

    // MARK: - A document or a chat that is too big

    /// Cancel, or [another] document instead.
    func leaveTooBig(another: Bool = false) {
        guard let t = tooBig ?? cutting else { return }
        let task = waiting ?? failed.flatMap { $0.typed.isEmpty ? AskRequest(title: $0.label ?? "", text: $0.question) : nil }
        // The part may be on its way already.
        if cutting != nil && opening {
            run += 1
            job?.cancel()
            opening = false
        }
        tooBig = nil
        cutting = nil
        stopReading()
        // In a chat that became too long the document is part of the chat.
        if t.place != .chat && t.doc != attached { Self.drop(t.doc) }
        if another { removeAttached() }
        waiting = nil
        if nothingYet { closeChat() }
        if another {
            waiting = task
            choosing = true
        }
    }

    func choosePart() {
        cutting = tooBig
        tooBig = nil
        say(nil)
    }

    /// Pages [from] to [to], as they are numbered in the whole document.
    func usePages(_ from: Int, _ to: Int) {
        guard let doc = cutting?.doc else { return }
        inNewChat(partOnly: true) { dir in
            var out = doc
            if doc.isPdf {
                let file = dir.appendingPathComponent("part-\(from)-\(to).pdf")
                try PdfFile.write(PdfBinder.take(Array(from - doc.first...to - doc.first), from: PdfFile.raw(PdfFile.open(doc.files[0].file))), to: file)
                out.files = [Attachment(file: file, mime: Attachment.pdf)]
            } else {
                out.files = try doc.files[(from - doc.first)...(to - doc.first)].map { try Self.copy($0, to: dir) }
            }
            out.pages = to - from + 1
            out.part = from == to ? "page \(from)" : "pages \(from) to \(to)"
            out.first = from
            return out
        }
    }

    func useText(_ text: String) {
        guard let doc = cutting?.doc else { return }
        inNewChat(partOnly: true) { dir in
            var out = doc
            out.files = try Self.write(text, name: doc.name, to: dir.appendingPathComponent("part.txt")).files
            out.pages = 0
            out.part = "part of the text"
            return out
        }
    }

    /// The whole document in a chat of its own.
    func startNewChat() {
        guard let t = tooBig else { return }
        if t.place == .chat && !t.fitsAlone { return choosePart() }
        inNewChat(partOnly: false) { dir in
            var out = t.doc
            out.files = try out.files.map { try Self.copy($0, to: dir) }
            return out
        }
    }

    nonisolated private static func copy(_ a: Attachment, to dir: URL) throws -> Attachment {
        let to = dir.appendingPathComponent(a.file.lastPathComponent)
        try FileManager.default.copyItem(at: a.file, to: to)
        return Attachment(file: to, mime: a.mime)
    }

    /// Leaves this chat for a new one with the document from [make]; the task or question that was
    /// waiting goes along. A part of a document that was added to this chat stays here if it fits.
    private func inNewChat(partOnly: Bool, make: @escaping @Sendable (URL) throws -> Attached) {
        guard !opening, let from = cutting ?? tooBig else { return }
        let before = turns.compactMap(\.attached)
        opening = true
        say(nil)
        run += 1
        let mine = run
        job = Task {
            let dir = store.newChat()
            var problem: String?
            do {
                let doc = try await Task.detached(priority: .userInitiated) { try make(dir) }.value
                guard mine == run else { return store.delete(dir) }
                if partOnly, from.place == .added, let here = chat, Self.problem(of: doc, beside: before) == nil {
                    var moved = doc
                    moved.files = try doc.files.map { try Self.copy($0, to: here) }
                    store.delete(dir)
                    cutting = nil
                    Self.drop(from.doc)
                    try add(moved, before)
                    opening = false
                    if replacing == nil { goAhead() }
                    return
                }
                problem = Self.problem(of: doc, beside: [])
                if problem == nil {
                    let task = failed ?? (waiting ?? asking).map { Sent(question: $0.text, label: $0.title) }
                    let typed = input
                    leave(keepDraft: false)
                    chat = dir
                    attached = doc
                    weigh()
                    // The next question may be there already; the one that goes along leaves the field.
                    input = typed
                    if let task { submit(task) } else { keepDraft() }
                    return
                }
            } catch {
                problem = (error as? LibraryError)?.errorDescription ?? "This part couldn't be made. The iPhone may be full."
            }
            store.delete(dir)
            guard mine == run else { return }
            opening = false
            say(partOnly ? problem?.replacingOccurrences(of: "This document is", with: "This part is still") : problem)
        }
    }

    /// Reads the text of [doc] on the iPhone, to choose a part of it or to look at it.
    func readText(_ doc: Attached) {
        stopReading()
        textJob = Task {
            do {
                var pages: [String] = []
                for (i, a) in doc.files.enumerated() {
                    // One that was stopped must not write over what the next one shows.
                    try Task.checkCancellation()
                    if doc.isPictures { text = ReadText(done: i, of: doc.files.count) }
                    pages += try await DocText.read(a.file) { done, of in if doc.isPdf, !Task.isCancelled { self.text = ReadText(done: done, of: of) } }
                }
                if Task.isCancelled { return }
                let all = pages.filter { !$0.isBlank }.joined(separator: "\n\n")
                text = all.isEmpty ? ReadText(problem: "No text was found in this document.") : ReadText(text: all)
            } catch {
                if !Task.isCancelled { text = ReadText(problem: (error as? LibraryError)?.errorDescription ?? "The text of this document can't be read.") }
            }
        }
    }

    func stopReading() {
        textJob?.cancel()
        textJob = nil
        text = ReadText()
    }

    // MARK: - Questions and answers

    /// [question] is what the AI gets; the chat shows [label] for it. [typed] is the user's own part of it, and [task] what that was for.
    private struct Sent {
        var question: String
        var label: String?
        var typed = ""
        var task: AskRequest?
    }

    /// Sends what was typed: a question, or the answer to what a task has to know.
    func send() {
        let typed = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let task = asking else { return ask(typed) }
        if !typed.isEmpty { submit(Sent(question: task.with(typed), label: "\(task.title): \(typed)", typed: typed, task: task)) }
    }

    /// Sends [question], shown as [label] if there is one, with the added document.
    func ask(_ question: String, label: String? = nil) {
        let q = question.trimmingCharacters(in: .whitespacesAndNewlines)
        submit(Sent(question: q, label: label, typed: label == nil ? q : ""))
    }

    /// On a problem everything goes back to where it was: the text into its field, the task and the document beside it.
    private func submit(_ s: Sent) {
        guard let dir = chat, !s.question.isEmpty, writing == nil, !opening else { return }
        stopSuggesting()
        let before = turns, doc = attached
        let now = before + [Turn(fromUser: true, text: s.question, attached: doc, label: s.label)]
        let title = now.lazy.compactMap { $0.attached?.name }.first ?? self.title ?? String(now[0].shown.prefix(60))
        sent = s
        failed = nil
        asking = nil
        turns = now
        attached = nil
        writing = ""
        weigh()
        say(nil)
        if input.trimmingCharacters(in: .whitespacesAndNewlines) == s.typed { input = "" }
        keepDraft()
        run += 1
        let mine = run
        let time = BackgroundTime("Answer")
        job = Task {
            defer { time.end() }
            var problem: String?, tooBig = false, share: Double?, full = false, broke: String?
            do {
                let answer: Claude.Answer
                do { answer = try await Claude.new.ask(now) { text in self.write(text, mine) } } catch let error as AIError where error.retry {
                    // The connection broke off: what is there stays, and "Go on" gets the rest.
                    guard mine == run, let part = writing, !part.isBlank else { throw error }
                    answer = Claude.Answer(text: part, cutOff: true)
                    broke = error.message
                }
                guard mine == run else { return }
                if !answer.text.isBlank {
                    turns.append(Turn(fromUser: false, text: answer.text, cutOff: answer.cutOff))
                    sent = nil
                    self.title = title
                    // The answer is there, whatever becomes of its copy.
                    full = !keep(dir, title)
                } else if answer.cutOff {
                    tooBig = true
                    problem = "This leaves the AI no room for an answer."
                } else { problem = "" }
            } catch let error as AIError {
                problem = error.message
                tooBig = error.tooBig
                share = error.share
            } catch { problem = "Something went wrong. Try again." }
            guard mine == run else { return }
            writing = nil
            guard let problem else {
                keepDraft()
                if full { say("This chat couldn't be kept in the history. The iPhone may be full.") } else if let broke { say(broke) }
                if !Task.isCancelled && broke == nil { suggestNext() }
                return
            }
            turns.removeLast()
            if attached == nil { attached = doc }
            if asking == nil { asking = s.task }
            input = Self.both(s.typed, input)
            failed = s
            weigh()
            keepDraft()
            if tooBig, let part = doc ?? before.last(where: { $0.attached != nil })?.attached {
                let alone = !before.isEmpty && Self.problem(of: part, beside: []) == nil
                self.tooBig = TooBig(reason: problem, doc: part, place: before.isEmpty ? .first : .chat, fitsAlone: alone, share: share ?? 0.5)
            } else if tooBig && before.isEmpty { say("This text is too long for the AI. Shorten it, then send it again.") }
            else if tooBig { say("This chat has become too long for the AI.", .newChat) }
            else if !problem.isEmpty { say(problem, .retry) }
        }
    }

    private func write(_ text: String, _ mine: Int) { if mine == run, writing != nil { writing = text } }

    /// A cut-off answer goes on in a new one.
    func goOn() { ask("Go on exactly where your last answer stopped. Repeat nothing, and say nothing about it.", label: Self.goOnLabel) }

    /// Writes the open chat into the history, as it is now; false if that failed.
    private func keep(_ dir: URL, _ title: String, asked: Bool = true) -> Bool {
        guard kept else { return true }
        do { try store.write(dir, title: title, turns: turns, asked: asked) } catch { return false }
        history = listed
        return true
    }

    /// Stops the answer; what was written stays.
    func stop() { if writing != nil { job?.cancel() } }

    // MARK: - Suggestions

    /// The last question in the user's own words.
    private var typed: String? { turns.last { $0.fromUser && $0.label == nil }?.text }
    private var done: [String] { turns.filter(\.fromUser).map(\.shown) }

    /// After an answer; the answer doesn't wait for them.
    private func suggestNext() {
        guard let question = turns.last(where: \.fromUser)?.shown, let answer = turns.last?.text else { return }
        suggest(AskSuggestions.afterAnswer, [], AskSuggestions.promptAfterAnswer(question: question, answer: answer, done: Array(done.dropLast()), typed: typed))
    }

    /// What could be asked about the added document; it is sent for that.
    func suggestForDocument() {
        guard let doc = attached, writing == nil, !opening, !suggesting else { return }
        say(nil)
        suggesting = true
        suggest(AskSuggestions.forDocument, doc.files, AskSuggestions.promptForDocument(done: done, typed: typed)) {
            self.suggesting = false
            if self.suggestions.isEmpty { self.say("There are no suggestions now. Type a question of your own.") }
        }
    }

    private func suggest(_ count: Int, _ files: [Attachment], _ prompt: String, end: @escaping () -> Void = {}) {
        suggestJob = Task {
            let reply = try? await Claude.new.extract(prompt, files: files, form: AskSuggestions.form)
            if Task.isCancelled { return }
            suggestions = AskSuggestions.usable(reply, count: count, done: done)
            end()
        }
    }

    private func stopSuggesting() {
        suggestJob?.cancel()
        suggestJob = nil
        suggestions = []
        suggesting = false
    }

    // MARK: - Leaving

    /// Back to the start screen. An answer being written stops; what isn't sent yet stays as a draft, if it is worth that.
    func closeChat() { leave(keepDraft: true) }

    private func leave(keepDraft: Bool) {
        stopSuggesting()
        stopReading()
        waiting = nil
        choosing = false
        let dir = chat
        let draft = keepDraft && kept && unsent.isWork ? unsent : nil
        failed = nil
        say(nil)
        guard let dir else { return }
        run += 1
        job?.cancel()
        writing = nil
        sent = nil
        chat = nil
        title = nil
        turns = []
        attached = nil
        locked = nil
        opening = false
        asking = nil
        tooBig = nil
        cutting = nil
        replacing = nil
        kept = true
        input = ""
        try? store.write(dir, draft: draft)
        store.tidy(dir)
        history = listed
    }

    // MARK: - What to do with an answer or the document afterwards

    /// The document of the chat that was added last.
    var document: Attached? { attached ?? turns.last { $0.attached != nil }?.attached }

    /// It as it is in My files, if it is one whole document from there.
    func inLibrary(_ doc: Attached) -> Doc? {
        guard doc.whole, doc.from.count == 1, let known = library[doc.from[0]], !library.tree.isBinned(known) else { return nil }
        return known
    }

    /// Which of the tools offered after the first answer can work on [doc].
    func tools(_ doc: Attached) -> [Tool] {
        // Only the document itself takes its PIN along: a copy of some private pages would be saved in the open.
        let isPrivate = !doc.from.isEmpty && (doc.secret || doc.from.contains { library[$0].map(library.tree.isPrivate) == true })
        return [Tool.sign, .edit, .text, .convert].filter { tool in tool.isHere && (!doc.isText && !isPrivate || inLibrary(doc).map { tool.takes.contains($0.kind) } == true) }
    }

    /// The document for [tool]: the one in My files, so that it can be replaced there, or a copy under its own name.
    func file(_ doc: Attached, for tool: Tool) -> ToolFile? {
        if let known = inLibrary(doc), tool.takes.contains(known.kind) { return ToolFile(known) }
        do {
            let to = ToolFolder.new().appendingPathComponent("\(LibraryStore.clean(doc.name)).pdf")
            if doc.isPdf { try FileManager.default.copyItem(at: doc.files[0].file, to: to) } else { try PdfFile.write(pictures: doc.files.map(\.file), to: to) }
            return ToolFile(url: to)
        } catch {
            say("The document couldn't be opened there. The iPhone may be full.")
            return nil
        }
    }

    /// Answer [i] with those before it that it goes on from, which were cut off: the turn of the first, and all their text.
    private func inFull(_ i: Int) -> (first: Int, text: String) {
        var first = i
        while first >= 2, turns[first - 1].label == Self.goOnLabel { first -= 2 }
        let parts = stride(from: first, through: i, by: 2).map { turns[$0].text }
        return (first, parts.dropFirst().reduce(parts[0]) { a, b in
            // The AI is told to go on in the middle of a line, but it leaves out the space.
            let gap = a.last?.isWhitespace == true || b.first?.isWhitespace == true ? "" : b.range(of: "^([#|*-]|\\d+\\.)", options: .regularExpression) != nil ? "\n" : " "
            return a + gap + b
        })
    }

    /// Whether answer [i] is worth a Word file: a longer one, or a translation. One that goes on below is kept from there.
    func suitsWord(_ i: Int) -> Bool {
        guard turns.indices.contains(i), !turns[i].fromUser, !(i + 2 < turns.count && turns[i + 1].label == Self.goOnLabel) else { return false }
        let (first, text) = inFull(i)
        return text.count >= 250 || text.split(separator: "\n", omittingEmptySubsequences: false).count > 5 || first > 0 && turns[first - 1].label?.hasPrefix(AskTask.translate.title) == true
    }

    /// Keeps answer [i] as a Word file in My files, beside the document or with the converted files.
    func saveWord(_ i: Int) {
        guard turns.indices.contains(i), let dir = chat else { return }
        let answer = inFull(i).text
        // Of all that was asked about: the answer can hold something of each.
        let sources = turns.prefix(i).reversed().compactMap(\.attached).flatMap(\.from).compactMap { library[$0] }
        do {
            let line = Markdown.plain(answer).split(separator: "\n").lazy.map { $0.trimmingCharacters(in: CharacterSet(charactersIn: " •☐☑\t")) }.first { !$0.isEmpty } ?? ""
            let file = ToolFolder.new().appendingPathComponent("answer.docx")
            try Markdown.docx(answer).write(to: file)
            let folder = try library.place(for: .converted, from: sources)
            let made = try library.change { try $0.add([NewDoc(file, name: LibraryStore.clean(String(line.prefix(15))), take: true)], to: folder, from: sources) }
            turns[i].word = made.first?.id
            // While a new answer is being written, that one saves the chat.
            if writing == nil, let title { _ = keep(dir, title, asked: false) }
        } catch { say("The Word file couldn't be saved. The iPhone may be full.") }
    }
}

extension String {
    var isBlank: Bool { allSatisfy(\.isWhitespace) }
}
