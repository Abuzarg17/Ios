import Foundation

/**
 The text of a document while it is corrected: as it was read, as it stands now, what of it is saved,
 and the steps to take back or to make again.
 */
struct TextEdits {
    /// As it stands on the screen; nil for a page that isn't read.
    private(set) var pages: [TextPage?]
    /// The same without corrections: this is what is kept with the document until they are saved.
    private(set) var read: [TextPage?]
    /// There are corrections that weren't saved.
    private(set) var changed = false
    /// What was last saved outside of here.
    private var safe: [TextPage?] = []
    /// Pages whose text the AI read and that is kept nowhere: reading them again costs the user something.
    private(set) var loose: Set<Int> = []

    private struct Step {
        var before: [TextPage?]
        /// The page and the thing on it that was changed; nil for what is always taken back alone.
        var what: String?
        var at: Date
    }

    private var undone: [[TextPage?]] = []
    private var steps: [Step] = []

    /// Changes of the same thing within this time are taken back together, so that typing doesn't go back letter by letter.
    private static let typing: TimeInterval = 2
    private static let most = 200

    init(_ pages: [TextPage?] = []) { (self.pages, read) = (pages, pages) }

    /// As it was when PrintJet was closed; the steps are gone.
    init(_ pages: [TextPage?], read: [TextPage?], loose: Set<Int>) {
        (self.pages, self.loose) = (pages, loose.filter(pages.indices.contains))
        self.read = read.count == pages.count ? read : pages
        mark()
    }

    var canUndo: Bool { !steps.isEmpty }
    var canRedo: Bool { !undone.isEmpty }

    /// The pages that are still to be read.
    var missing: [Int] { read.indices.filter { read[$0] == nil } }
    /// The pages that are pictures of text. The others bring their text with them: nothing reads it better.
    var pictures: [Int] { read.indices.filter { read[$0]?.source != .seen } }
    var handwritten: Bool { pages.contains { $0?.handwritten == true } }

    /// Whether one of these pages was corrected since it was read: reading it again loses that.
    func isCorrected(_ which: [Int]) -> Bool { which.contains { pages.indices.contains($0) && pages[$0] != read[$0] } }

    /// Pages whose text can be seen, and that were corrected or have handwriting: the page itself keeps saying what it said.
    var fixed: [Int] { pages.indices.filter { i in pages[i]?.source == .seen && (pages[i]?.handwritten == true || pages[i] != read[i]) } }

    /// The text that the pages themselves hold once they are saved with it.
    var onPages: [TextPage?] { pages.indices.map { pages[$0]?.source == .seen ? read[$0] : pages[$0] } }

    /// The pages whose unseen text has to be written: they have none, or another one now.
    var unwritten: [Int: TextPage] {
        Dictionary(uniqueKeysWithValues: pages.indices.compactMap { i in
            guard let page = pages[i], page.source != .seen, page.source != .unseen || page != read[i] else { return nil }
            return (i, page)
        })
    }

    /// Changes page [n]; [what] is the thing on it that is changed, such as one field.
    mutating func edit(_ n: Int, _ what: String? = nil, at now: Date = Date(), by: (TextPage) -> TextPage) {
        guard pages.indices.contains(n), let old = pages[n], case let new = by(old), new != old else { return }
        let what = what.map { "\(n) \($0)" }
        if what != nil, let last = steps.last, last.what == what, now.timeIntervalSince(last.at) < Self.typing { steps[steps.count - 1].at = now } else { steps.append(Step(before: pages, what: what, at: now)) }
        if steps.count > Self.most { steps.removeFirst() }
        undone = []
        pages[n] = new
        mark()
    }

    /// Takes the last change back. Returns the page it was on: another one may be on the screen.
    mutating func undo() -> Int? {
        guard let step = steps.popLast() else { return nil }
        undone.append(pages)
        return go(to: step.before)
    }

    /// Makes the change again that was taken back last. Returns its page.
    mutating func redo() -> Int? {
        guard let next = undone.popLast() else { return nil }
        steps.append(Step(before: pages, at: .distantPast))
        return go(to: next)
    }

    private mutating func go(to other: [TextPage?]) -> Int? {
        let page = pages.indices.first { pages[$0] != other[$0] }
        pages = other
        mark()
        return page
    }

    /// Page [n] was read: it takes the place of what was there. Its corrections go; those of other pages can still be taken back.
    /// [loose]: it is kept nowhere yet, and only the AI could read it again.
    mutating func arrived(_ n: Int, _ page: TextPage, loose isLoose: Bool = false) {
        guard read.indices.contains(n) else { return }
        if isLoose { loose.insert(n) } else { loose.remove(n) }
        // The AI looked at a page of a PDF: its own text is still what can be seen there.
        var new = page
        if read[n]?.source == .seen { new.source = .seen }
        read[n] = new
        pages[n] = new
        for i in steps.indices { steps[i].before[n] = new }
        // Steps that only changed this page do nothing any more.
        steps = steps.indices.filter { steps[$0].before != ($0 + 1 < steps.count ? steps[$0 + 1].before : pages) }.map { steps[$0] }
        undone = []
        mark()
    }

    /// These pages were read in the wrong language: that is of no use.
    mutating func forget(_ which: [Int]) {
        for n in which where read.indices.contains(n) { (read[n], pages[n]) = (nil, nil) }
        loose.subtract(which)
        (steps, undone) = ([], [])
        mark()
    }

    /// What was read is kept with the document.
    mutating func kept() { loose = [] }

    /// This text is safe outside of here: leaving doesn't lose it any more. [without]: pages of which the file doesn't hold it after all.
    mutating func saved(_ text: [TextPage?], without: Set<Int> = []) {
        safe = text
        loose = loose.filter { without.contains($0) || !text.indices.contains($0) || text[$0] == nil }
        mark()
    }

    /// The file with this text took the document's place: its pages hold it unseen from now on, as if it had been read there.
    mutating func tookPlace(_ text: [TextPage?]) {
        for i in pages.indices where text.indices.contains(i) {
            guard let old = text[i], old.source != .seen else { continue }
            var new = old
            new.source = .unseen
            read[i] = new
            if pages[i] == old { pages[i] = new }
            if safe.indices.contains(i), safe[i] == old { safe[i] = new }
            // Otherwise a step on another page would bring the old one back.
            for s in steps.indices where steps[s].before[i] == old { steps[s].before[i] = new }
            for s in undone.indices where undone[s][i] == old { undone[s][i] = new }
        }
        mark()
    }

    private mutating func mark() { changed = pages.indices.contains { pages[$0] != read[$0] && !(safe.indices.contains($0) && pages[$0] == safe[$0]) } }
}
