import PDFKit
import SwiftUI

/// What was just done, with a way back or a way to do more of it. It goes by itself, unless it [stays] until something else is done.
struct PagesNotice: Identifiable {
    let id = UUID()
    var text: String
    var action: String?
    var stays = false
    var run: @MainActor () -> Void = {}
}

/// Asked before something is lost for good.
struct PagesQuestion: Identifiable {
    let id = UUID()
    var title: String
    var message: String
    var action: String
    var isRed = false
    var run: @MainActor () -> Void
}

/// Where chosen pages go: to the end of a document of My files, or into a new one in a folder; nil is the top.
enum PagesTarget {
    case document(Doc)
    case folder(String?)
}

/**
 Pages: their order, new ones, cropping, numbers, footer and backgrounds. Everything is a change of
 the edit, so that each step can be undone; files are only written when the document is saved, or
 when pages go to another one.
 */
@MainActor
final class PagesModel: ObservableObject {
    /// The document, and other PDFs whose pages were added.
    let files = PdfFiles(single: false)
    let job = ToolJob()
    let pictures = PagesPictures()

    @Published private var history: PagesHistory?
    /// The document as its file has it.
    @Published private var saved: PagesEdit?
    @Published private(set) var ticked: Set<Int> = []
    @Published var notice: PagesNotice?
    @Published var question: PagesQuestion?
    /// A page to scroll to, just added.
    @Published var look: Int?
    /// Pictures on their way into the document. What the camera took may exist nowhere else, so leaving asks.
    @Published private(set) var isComing = false
    /// The document is in the bin, or all its pages went elsewhere: there is nothing more to do here.
    @Published private(set) var isGone = false
    @Published private(set) var hintSeen = UserDefaults.standard.bool(forKey: "pagesHint")

    /// The tool was closed: what still waits for its turn isn't begun any more.
    var isLeft = false
    private let folder = ToolFolder.new()
    private var taken: Set<UUID> = []
    /// The PDFs whose pages are here, the document itself first: the copies they are read from, and what they are in My files.
    private var opened: [(base: URL, from: Doc?)] = []
    /// What the document loses when its file is written anew.
    @Published private(set) var losses = PagesLosses()
    /// Where the pages of the file made last come from.
    private var made = PagesOrigins()
    /// Those of its pages that stand another way than in the document they are from.
    private(set) var anew: Set<Int> = []
    /// Which version of the document is open here (Doc.changed): another tool may change it meanwhile.
    private(set) var version: Date?
    private var lastId = 0
    /// The page turned last, how far, and what was said about it.
    private var turned: (page: Int, by: Int, notice: UUID)?

    deinit { try? FileManager.default.removeItem(at: folder) }

    var edit: PagesEdit? { history?.now }
    var pages: [PagesPage] { history?.now.pages ?? [] }
    var canUndo: Bool { history?.canUndo == true }
    var canRedo: Bool { history?.canRedo == true }
    var isChanged: Bool { history != nil && history?.now != saved || isComing }
    var name: String { files.files.first?.name ?? "Document" }

    /// The document in My files that is open here, if it is one.
    var own: Doc? { files.files.first.flatMap { Library.shared[$0.from?.id] }.flatMap { Library.shared.tree.isBinned($0) ? nil : $0 } }
    /// All documents that pages come from; what is made of them is as private as the most private one.
    var sources: [Doc] { files.docs }

    // MARK: - Opening

    /// PDFs were opened: the first is the document, and the pages of others are added to it.
    func take() {
        let new = files.files.filter { !taken.contains($0.id) }
        guard !new.isEmpty else { return }
        taken.formUnion(new.map(\.id))
        next(history == nil ? "Opening the PDF" : "Adding pages") { [self] in
            var added: [PagesPage] = []
            for file in new {
                // They get the document's watermark when it is written; until then they show none.
                let unmark = history.map { !$0.now.mixed } ?? false, folder = folder
                do {
                    let (base, found) = try await aside { try PagesSources.open(file.doc, unmark: unmark, in: folder) }
                    opened.append((base, file.from))
                    let pages = found.pages.enumerated().map { i, size in PagesPage(id: nextId(), part: PagesPart(file: base, index: i, width: size.width, height: size.height), back: found.backs[i]) }
                    if history == nil {
                        version = file.from?.changed
                        losses = await loses(file.from, file.doc, hadPassword: file.hadPassword)
                        let edit = PagesEdit(base: base, pages: pages, numbers: found.numbers, footer: found.footer, mark: found.mark, mixed: found.isMixed)
                        (history, saved) = (PagesHistory(edit), edit)
                    } else { added += pages }
                } catch {
                    files.remove(file.id)
                    if !(error is CancellationError) { files.problem = ToolJob.sentence(error) }
                }
            }
            add(added)
        }
    }

    /// After what is still being done, such as adding pictures while a password was typed.
    private func next(_ what: String, _ work: @escaping @MainActor () async throws -> Void) {
        Task {
            while job.isBusy { try? await Task.sleep(for: .milliseconds(100)) }
            if !isLeft { job.run(what, work) }
        }
    }

    private func nextId() -> Int {
        lastId += 1
        return lastId
    }

    // MARK: - Steps

    /// A step that can be undone; steps with the same [mark] that follow each other are one. False if there is nothing to change.
    @discardableResult
    func change(_ mark: String? = nil, _ by: (inout PagesEdit) -> Void) -> Bool {
        guard history?.change(mark, by) == true else { return false }
        changed()
        return true
    }

    func undo() {
        history?.undo()
        changed()
    }

    func redo() {
        history?.redo()
        changed()
    }

    /// Another screen: what follows is a step of its own.
    func pause() { history?.pause() }

    private func changed() {
        notice = nil
        job.saved = false
        ticked.formIntersection(history?.now.ids ?? [])
    }

    func say(_ text: String, _ action: String? = nil, stays: Bool = false, _ run: @escaping @MainActor () -> Void = {}) {
        let new = PagesNotice(text: text, action: action, stays: stays, run: run)
        notice = new
        UIAccessibility.post(notification: .announcement, argument: text)
        guard !stays else { return }
        Task { [weak self] in
            // VoiceOver has to read it first, and find the button.
            try? await Task.sleep(for: .seconds(UIAccessibility.isVoiceOverRunning ? 20 : 6))
            if self?.notice?.id == new.id { self?.notice = nil }
        }
    }

    func gotHint() {
        hintSeen = true
        UserDefaults.standard.set(true, forKey: "pagesHint")
    }

    static func count(_ n: Int) -> String { n == 1 ? "1 page" : "\(n) pages" }

    // MARK: - Choosing

    func tap(_ id: Int) { ticked.formSymmetricDifference([id]) }

    func tickAll(_ all: Bool) { ticked = all ? edit?.ids ?? [] : [] }

    /**
     A finger drags this page. If others are ticked it joins them, and they all go along: back come the
     pages it holds. None if these are all there are: they have nowhere to go.
     */
    func hold(_ id: Int) -> Set<Int> {
        let held = ticked.union([id])
        if held.count == pages.count { return [] }
        if !ticked.isEmpty { ticked = held }
        return held
    }

    // MARK: - Pages

    /// Not while a file is made: the change wouldn't be in it. The buttons are off then, but VoiceOver's actions aren't.
    func move(_ ids: Set<Int>, to: Int) { if !job.isBusy { change { $0.move(ids, to: to) } } }

    /// Taps on Turn for one page in a row, for "Turn all pages": the others get the same angle on top of their own.
    func turnOne(_ id: Int) {
        let by = (turned.flatMap { $0.page == id && $0.notice == notice?.id ? $0.by : nil } ?? 0) + 90
        change { $0.turn([id]) }
        let others = Set(pages.map(\.id)).subtracting([id])
        guard !others.isEmpty else { return }
        say("Page turned", "Turn all pages", stays: true) { [weak self] in self?.change { $0.turn(others, by) } }
        turned = notice.map { (page: id, by: by, notice: $0.id) }
    }

    func turn(_ ids: Set<Int>) { change { $0.turn(ids) } }

    /// Removes pages, with a way back. All of them are the document itself: back comes what is asked before it goes.
    func delete(_ ids: Set<Int>) -> PagesQuestion? {
        guard ids.isSuperset(of: pages.map(\.id)) else {
            if change(nil, { $0 = $0.without(ids) }) { say("\(Self.count(ids.count)) deleted", "Undo") { [weak self] in self?.undo() } }
            return nil
        }
        guard let own else {
            say("One page has to stay.")
            return nil
        }
        return PagesQuestion(title: "Delete “\(own.name)”?", message: "These are all of its pages. The document goes to the bin.", action: "Delete", isRed: true) { [weak self] in
            guard let self else { return }
            do { try bin(own); isGone = true } catch { say(ToolJob.sentence(error)) }
        }
    }

    /// Each page once more, right after itself.
    func duplicate(_ ids: Set<Int>) {
        change { e in e.pages = e.pages.flatMap { ids.contains($0.id) ? [$0, $0.again(nextId())] : [$0] } }
        say("\(Self.count(ids.count)) duplicated", "Undo") { [weak self] in self?.undo() }
    }

    /// At the end.
    private func add(_ new: [PagesPage]) {
        guard !new.isEmpty else { return }
        change { $0.pages += new }
        look = new[0].id
        say("\(Self.count(new.count)) added at the end", "Undo") { [weak self] in self?.undo() }
    }

    func addBlank(_ size: PagesSize) {
        next("Adding a page") { [self] in
            let folder = folder
            add([PagesPage(id: nextId(), part: try await aside { try PagesSources.blank(size, in: folder) })])
        }
    }

    /**
     Cuts pages to frames, which are in points of the page as its file has it. One that takes in the
     whole page undoes an earlier cut. For a tilted one the page becomes a picture.
     */
    func crop(_ frames: [Int: Corners], _ job: ToolJob, _ then: @escaping @MainActor () -> Void) {
        let pages = pages.filter { frames[$0.id] != nil }, folder = folder
        job.run("Cropping") { [self] in
            let cuts = try await aside {
                var cuts: [Int: PagesCrop] = [:]
                for (i, page) in pages.enumerated() {
                    try Task.checkCancellation()
                    job.far(Double(i) / Double(pages.count))
                    guard let c = frames[page.id] else { continue }
                    if !PagesCrop.isStraight(c) {
                        cuts[page.id] = PagesCrop(corners: c, flat: try autoreleasepool { try PagesSources.straightened(page.part, c, in: folder) })
                    } else if !PagesCrop.isWhole(c, of: page.part) { cuts[page.id] = PagesCrop(corners: Corners(c.box)) }
                }
                return cuts
            }
            try Task.checkCancellation()
            change { $0.change(Set(frames.keys)) { $0.crop = cuts[$0.id] } }
            then()
        }
    }

    /// PDFs, whose pages are added, and pictures, each a page.
    func add(_ new: [ToolFile]) {
        let pictures = new.filter { $0.kind == .picture }.map(\.url)
        files.add(new.filter { $0.kind == .pdf })
        guard !pictures.isEmpty else { return }
        isComing = true
        next("Adding pages") { [self] in
            defer { isComing = false }
            let folder = folder, job = job
            let parts = try await aside {
                try pictures.enumerated().compactMap { i, file in
                    try Task.checkCancellation()
                    job.far(Double(i) / Double(pictures.count))
                    return try autoreleasepool { try PagesSources.picture(file, in: folder) }
                }
            }
            add(parts.map { PagesPage(id: nextId(), part: $0) })
            let not = pictures.count - parts.count
            if not > 0 { throw LibraryError(pictures.count == 1 ? "This picture can't be read." : "\(not) of \(pictures.count) pictures can't be read.") }
        }
    }

    // MARK: - Numbers and footer

    /// All pages get numbers at once, as the last time, and then the settings show.
    func startNumbers() {
        pause()
        guard edit?.numbers == nil else { return }
        var numbers = PagesNumbers(note: Self.remembered("pagesNumbers"))
        numbers.first = true
        change("numbers") { $0.numbers = numbers }
    }

    func number(_ by: (inout PagesNumbers) -> Void) {
        change("numbers") { e in if var n = e.numbers { by(&n); e.numbers = n } }
        if let now = edit?.numbers { Self.remember("pagesNumbers", now.note) }
    }

    /// Taking them off is a step of its own, so that Undo brings back what was there just before.
    func removeNumbers() { change { $0.numbers = nil } }

    /// The document's footer, or an empty one that looks like the last.
    var footer: PagesFooter {
        if let there = edit?.footer { return there }
        var new = PagesFooter(note: Self.remembered("pagesFooter"))
        (new.text, new.first) = ("", true)
        return new
    }

    /// Takes [new] as the footer; one without text is none. Back comes what became of it: its frame grows with its text.
    func foot(_ new: PagesFooter, was old: PagesFooter) -> PagesFooter {
        var new = new
        new.text = String(new.text.prefix(PagesFooter.longest))
        // As high as the narrowest page needs it; it can be pulled lower again.
        if new.text != old.text, let page = pages.map(\.shown).min(by: { $0.width / $0.height < $1.width / $1.height }) { new.lines = max(new.lines, PagesSetter.phone.lines(new, on: page)) }
        change("footer") { $0.footer = new.isEmpty ? nil : new }
        var look = new
        look.text = ""
        Self.remember("pagesFooter", look.note)
        return new
    }

    func removeFooter() { change { $0.footer = nil } }

    private static func remembered(_ key: String) -> JSON? { UserDefaults.standard.data(forKey: key).flatMap { try? JSON(parsing: $0) } }
    private static func remember(_ key: String, _ note: JSON) { UserDefaults.standard.set(note.data, forKey: key) }

    // MARK: - Files

    /// Writes [edit]; [isPart]: as a document of its own that tells nothing about the other pages.
    private func write(_ edit: PagesEdit, isPart: Bool = false, to file: URL) async throws {
        try await aside { try PdfFile.write(PagesFile.make(edit, isPart: isPart, .phone) { try Task.checkCancellation() }, to: file) }
    }

    /// The document as it is now.
    func make() async throws -> [URL] {
        guard let edit else { throw LibraryError("Choose a PDF first.") }
        let to = ToolFolder.new().appendingPathComponent(PdfNames.of(name, "(pages)") + ".pdf")
        try await write(edit, to: to)
        (made, anew) = (origins(of: edit), edit.changed)
        return [to]
    }

    /// Which of the document's pages those of the file made last are.
    var order: [Int?]? { made[own?.id] }

    /// What was read from receipts goes along with the pages of the file made last.
    func isKept(_ docs: [Doc]) {
        guard let doc = docs.first else { return }
        Library.shared.attempt { try made.follow(to: doc, in: $0) }
    }

    private func origins(of edit: PagesEdit) -> PagesOrigins {
        var out = PagesOrigins()
        for (i, file) in opened.enumerated() {
            guard let doc = Library.shared[file.from?.id] else { continue }
            // One that got a new file since it was opened may have its pages elsewhere now.
            guard doc.changed == (i == 0 ? version : file.from?.changed) else { continue }
            out.add(doc, i == 0 ? edit.order(in: saved ?? edit) : edit.places(in: file.base))
        }
        return out
    }

    /// A PDF for each of these groups of pages, under the name it shall have. The document is read once for all.
    private func parts(_ groups: [Set<Int>]) async throws -> [URL] {
        guard let edit else { return [] }
        let dir = ToolFolder.new(), job = job, whole = groups.count == 1 && groups[0].isSuperset(of: edit.ids)
        // Two names can be the same: "page 1" of a document that is called like another one's page.
        let out = groups.enumerated().map { i, g in dir.appendingPathComponent("\(i)", isDirectory: true).appendingPathComponent(edit.name(for: g, of: name) + ".pdf") }
        try await aside {
            let sources = PagesFile.Sources()
            for (i, group) in groups.enumerated() {
                try Task.checkCancellation()
                job.far(Double(i) / Double(groups.count))
                try FileManager.default.createDirectory(at: out[i].deletingLastPathComponent(), withIntermediateDirectories: true)
                try autoreleasepool { try PdfFile.write(PagesFile.make(edit.only(group), isPart: !whole, from: sources, .phone) { try Task.checkCancellation() }, to: out[i]) }
            }
        }
        return out
    }

    /// Some pages as a PDF, to be shared.
    func share(_ ids: Set<Int>, _ then: @escaping @MainActor ([URL]) -> Void) {
        job.run("Making the PDF") { [self] in
            let files = try await parts([ids])
            try Task.checkCancellation()
            then(files)
        }
    }

    /// New documents beside this one, a group of pages each. With [remove] the document itself goes once they are there.
    func split(_ groups: [Set<Int>], remove: Bool) {
        next("Splitting the document") { [self] in
            guard let edit else { return }
            let own = own, from = sources
            if remove { try isNow(own) }
            let made = try await parts(groups)
            try Task.checkCancellation()
            let library = Library.shared, folder = from.isEmpty ? nil : try library.place(for: .converted, from: from)
            // All of them or none.
            let docs = try library.change { try $0.add(made.map { NewDoc($0, take: true) }, to: folder, from: from) }
            ticked = []
            let gone = remove ? own : nil
            try PagesHalf.finish(PagesHalf.split(docs.map(\.name), from: gone?.name)) {
                try library.change { for (doc, group) in zip(docs, groups) { try origins(of: edit.only(group)).follow(to: doc, in: $0) } }
                if let gone { try bin(gone) }
            }
            if gone != nil { isGone = true } else { say(docs.count == 1 ? "“\(docs[0].name)” is in My files" : "\(docs.count) new documents are in My files") }
        }
    }

    /// Not if another tool has changed the document since it was opened here: that would be lost without a word.
    private func isNow(_ own: Doc?) throws { if let own { try isNow(own, version) } }

    private func isNow(_ doc: Doc, _ version: Date?) throws {
        guard let now = Library.shared[doc.id] else { throw LibraryError("“\(doc.name)” is gone.") }
        guard now.changed == version else { throw LibraryError("“\(doc.name)” was changed after you opened it here. Open it again first.") }
    }

    private func bin(_ doc: Doc) throws { try Library.shared.change { try $0.bin([doc.id]) } }

    // MARK: - Moving and copying to other documents

    /**
     Copies or moves pages. They get the numbers, footer and watermark of the document they come to.
     Moving is finished at once: a document of My files that they leave is written without them, but
     for other changes that aren't saved yet; without pages it goes into the bin.
     */
    func send(_ ids: Set<Int>, to target: PagesTarget, move: Bool, sure: Bool = false) {
        next(move ? "Moving pages" : "Copying pages") { [self] in
            guard let edit else { return }
            let own = own
            if case .document(let doc) = target, doc.id == own?.id {
                if move { throw LibraryError("These pages are in “\(doc.name)” already.") }
                add(edit.only(ids).pages.map { $0.again(nextId()) })
                ticked = []
                return
            }
            // Only what the file has: other changes wait until they are saved.
            let rest = own == nil || !move ? nil : saved?.without(ids), rewrites = rest != nil && rest != saved && rest?.pages.isEmpty == false
            if move { try isNow(own) }
            var there: PDFDocument?, target = target
            if case .document(let doc) = target {
                // As it is now, not as it was in the list.
                let now = Library.shared[doc.id] ?? doc
                target = .document(now)
                there = try open(now)
            }
            if !sure {
                var said: [String] = []
                if case .document(let doc) = target, let there { said += await loses(doc, there).said(of: doc.name) }
                if rewrites, let own {
                    var gone = losses
                    if password != nil { gone.hadPassword = false }
                    said += gone.said(of: own.name)
                }
                if !said.isEmpty {
                    question = PagesQuestion(title: move ? "Move the pages?" : "Copy the pages?", message: said.joined(separator: " "), action: move ? "Move" : "Copy") { [weak self] in self?.send(ids, to: target, move: move, sure: true) }
                    return
                }
            }
            // Both files are written before either document changes.
            let sent = edit.only(ids), arrives = try await written(sent, for: target, there), stays: URL?
            if rewrites, let rest { stays = try await written(rest) } else { stays = nil }
            try Task.checkCancellation()
            var now = edit.without(ids)
            if case .document(let doc) = target { try isNow(doc, doc.changed) }
            if move { try isNow(own) }
            let origins = origins(of: sent), leaves = stays != nil || rest?.pages.isEmpty == true && now.pages.isEmpty
            let (name, docs, after) = try put(arrives, into: target, after: there?.pageCount ?? 0)
            ticked = []
            try PagesHalf.finish(PagesHalf.moved(to: name, from: leaves ? own?.name : nil)) {
                try Library.shared.change { store in for doc in docs { try origins.follow(to: doc, at: after, in: store) } }
                guard leaves, let own, let rest else { return }
                if let stays { try replace(own, with: stays, pages: rest.order(in: saved ?? rest), anew: rest.changed) } else { try bin(own) }
            }
            guard move else { return say("\(Self.count(ids.count)) copied to “\(name)”") }
            // Until it is saved, a document keeps its pages if only new ones are left; so does a file from elsewhere. That is a change like others.
            if let rest, !rest.pages.isEmpty { saved = rest }
            if stays != nil { losses = PagesLosses(hadPassword: password != nil) }
            if now.pages.isEmpty, let rest { now = rest }
            if now.pages.isEmpty {
                isGone = true
                return
            }
            change { $0 = now }
            say("\(Self.count(ids.count)) moved to “\(name)”")
        }
    }

    /// What a document loses when it is written anew; [pdf] is its file, open.
    private func loses(_ doc: Doc?, _ pdf: PDFDocument, hadPassword: Bool = false) async -> PagesLosses {
        let traits = await PdfFile.traits(pdf)
        var out = PagesLosses(isSigned: traits.isSigned, hasFiles: traits.losesFiles, hadPassword: hadPassword, isLimited: traits.isLimited && !hadPassword)
        guard let doc else { return out }
        out.isScan = Library.shared.hasScan(doc)
        out.isEdited = Library.shared.isEdited(doc)
        return out
    }

    /// The document's password, which its new file gets again after a move; nil if it has none, or one that PrintJet can't set.
    private var password: String? { files.files.first.map(\.password).flatMap { PdfPassword.problem($0, $0) == nil ? $0 : nil } }

    private func open(_ doc: Doc) throws -> PDFDocument {
        do {
            let there = try PdfFile.open(Library.shared.file(of: doc))
            if there.isEncrypted, !(there.allowsDocumentChanges && there.allowsDocumentAssembly) { throw LibraryError("The owner of “\(doc.name)” doesn't allow changing it.") }
            return there
        } catch is LockedPdf { throw LibraryError("“\(doc.name)” has a password. Pages can't be added to it.") }
    }

    /// The new file of the target: its own pages and then those [sent], or only these for a new document.
    private func written(_ sent: PagesEdit, for target: PagesTarget, _ there: PDFDocument?) async throws -> [URL] {
        guard let there else { return try await parts([sent.ids]) }
        let folder = folder, out = folder.appendingPathComponent(UUID().uuidString + ".pdf")
        let (base, found) = try await aside { try PagesSources.open(there, unmark: false, in: folder) }
        var all = PagesEdit(base: base, pages: [], numbers: found.numbers, footer: found.footer, mark: found.mark, mixed: found.isMixed)
        all.pages = found.pages.enumerated().map { i, size in PagesPage(id: -1 - i, part: PagesPart(file: base, index: i, width: size.width, height: size.height), back: found.backs[i]) } + sent.pages
        try await write(all, to: out)
        return [out]
    }

    /// The document's own new file, with the password it had.
    private func written(_ rest: PagesEdit) async throws -> URL {
        let plain = folder.appendingPathComponent(UUID().uuidString + ".pdf"), locked = folder.appendingPathComponent(UUID().uuidString + ".pdf")
        try await write(rest, to: plain)
        guard let password else { return plain }
        try await aside { try PdfFile.write(PdfFile.open(plain), to: locked, password: password) }
        return locked
    }

    /// [after]: how many pages the target has already. Back come the name of where the pages are now, the documents they are in, and at which page there.
    private func put(_ new: [URL], into target: PagesTarget, after: Int) throws -> (String, [Doc], Int) {
        let library = Library.shared
        switch target {
        case .folder(let id):
            // What was private goes where it stays so.
            let docs = try library.change { try $0.add(new.map { NewDoc($0, take: true) }, to: id, from: sources) }
            return (library[docs.first?.folder]?.name ?? "My files", docs, 0)
        case .document(let doc): return (doc.name, [try replace(doc, with: new[0], pages: Array(0..<after))], after)
        }
    }

    /// [pages]: which of its pages the new ones are.
    @discardableResult
    private func replace(_ doc: Doc, with file: URL, pages: [Int?], anew: Set<Int> = []) throws -> Doc {
        // Pages that came to its end are from elsewhere.
        let folder = ToolFolder.new(), all = pages + Array(repeating: nil, count: max(0, Library.pages(in: file) - pages.count))
        defer { try? FileManager.default.removeItem(at: folder) }
        guard let new = try Library.shared.change({ try $0.replace(doc.id, with: file, side: $0.handOver(doc, pages: all, anew: anew, replacing: true, in: folder), pages: pages) }) else { throw LibraryError("“\(doc.name)” is gone.") }
        if new.id == own?.id { version = new.changed }
        return new
    }
}
