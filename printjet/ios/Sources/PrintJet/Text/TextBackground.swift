import SwiftUI

/**
 Reads the documents of My files that have no text yet, on this iPhone, so that they can be found by
 what is in them. Page after page while PrintJet is open and does nothing else: iOS gives an app that
 isn't open no time of its own. Off until the user turns it on.
 */
@MainActor
enum TextBackground {
    nonisolated static let key = "textInBackground"
    private static let offered = "textInBackgroundOffered"

    static var isOn: Bool {
        get { UserDefaults.standard.bool(forKey: key) }
        set {
            UserDefaults.standard.set(newValue, forKey: key)
            if newValue { wake() } else { pause() }
        }
    }

    private static var task: Task<Void, Never>?
    /// What is read by hand meanwhile.
    private static var held = 0
    /// Couldn't be read: locked with a password, or damaged. Tried again when PrintJet starts anew, or the document changes.
    private static var failed: Set<String> = []

    /// PrintJet came to the front.
    static func wake() {
        guard isOn, task == nil || task?.isCancelled == true, !DemoMode.isOn else { return }
        let before = task
        task = Task(priority: .utility) {
            await before?.value
            while !Task.isCancelled {
                // Whoever opens PrintJet wants something from it first.
                try? await Task.sleep(for: .seconds(10))
                await readAll()
                // New documents may have come.
                try? await Task.sleep(for: .seconds(20))
            }
        }
    }

    /// PrintJet was left. The page at hand still gets done.
    static func pause() { task?.cancel() }

    static func hold(_ on: Bool) { held = max(0, held + (on ? 1 : -1)) }

    /// Asks once, after the first text was found.
    static func offer(_ ask: (TextQuestion) -> Void) {
        guard !isOn, !DemoMode.isOn, !UserDefaults.standard.bool(forKey: offered) else { return }
        UserDefaults.standard.set(true, forKey: offered)
        ask(TextQuestion(
            title: "Read new documents by themselves?",
            text: "While PrintJet is open, it can read the text of your documents on this iPhone, so that you find them by what is in them. You can change this in Settings.",
            yes: "Turn on", no: "Not now"
        ) { isOn = true })
    }

    /// Nothing else needs the iPhone: no reading by hand, no print screen, no low battery, and it isn't hot.
    private static var isIdle: Bool {
        held == 0 && AppState.shared.document == nil && !ProcessInfo.processInfo.isLowPowerModeEnabled && ProcessInfo.processInfo.thermalState.rawValue < ProcessInfo.ThermalState.serious.rawValue
    }

    private static func mark(_ doc: Doc) -> String { "\(doc.id) \(doc.changed.timeIntervalSince1970)" }

    /// The newest first; nothing that is private or in the bin.
    private static func readAll() async {
        let languages = TextLanguages.now, library = Library.shared, tree = library.tree
        // Only the AI could read these, and it isn't asked without the user.
        guard !languages.needsAI else { return }
        func waits(_ doc: Doc) -> Bool {
            guard !doc.isFolder, doc.kind == .pdf || doc.kind == .picture else { return false }
            return !tree.isPrivate(doc) && !tree.isBinned(doc) && !failed.contains(mark(doc))
        }
        let waiting: [Doc] = tree.docs.filter(waits).sorted { $0.changed > $1.changed }
        for doc in waiting {
            if Task.isCancelled { return }
            let side = library.store.side(of: doc)
            if (try? await aside { TextKept.known(in: side) != nil }) != false { continue }
            do { try await read(doc, languages) } catch is CancellationError { return } catch { failed.insert(mark(doc)) }
        }
    }

    private static func read(_ doc: Doc, _ languages: TextLanguages) async throws {
        let library = Library.shared, file = ToolFile(doc), side = library.store.side(of: doc)
        try await untilIdle()
        let work = try await aside { try TextWork.open([file], name: doc.name) }
        defer { work.remove() }
        let reader = try await aside { try TextReader(work.file) }
        var pages = try await aside { TextKept.layout(in: side) } ?? []
        if pages.count != work.pages { pages = Array(repeating: nil, count: work.pages) }
        for n in pages.indices where pages[n] == nil {
            try await untilIdle()
            let time = BackgroundTime("Reading text")
            defer { time.end() }
            if let own = await reader.own(n) { pages[n] = own } else {
                // Its page goes on to the end if PrintJet is left meanwhile.
                pages[n] = try await Task { try await reader.read(n, languages, priority: .utility) }.value
            }
            let now = pages, data = try await Task { try await aside { try TextKept.data(now) } }.value
            try library.store.beside(doc) { try TextKept.write(data, in: $0) }
        }
    }

    private static func untilIdle() async throws {
        try Task.checkCancellation()
        while !isIdle { try await Task.sleep(for: .seconds(5)) }
    }
}

/// In Settings: whether the text of scans is read by itself.
struct TextBackgroundSection: View {
    /// Get text can turn it on, too.
    @AppStorage(TextBackground.key) private var on = false

    var body: some View {
        Section {
            Toggle(isOn: Binding(get: { on }, set: { TextBackground.isOn = $0 })) { Label("Read text by itself", systemImage: "text.viewfinder") }
        } footer: {
            Text("While PrintJet is open, it reads the documents in My files, so that you find scans by their text. Nothing leaves the iPhone.")
        }
    }
}

/// Finds documents by the text that was read from them. It only looks; it never reads a document.
@MainActor
final class TextSearch: ObservableObject {
    /// The words around the first place, for each document that has one.
    @Published private(set) var found: [String: String] = [:]
    /// What the documents say, as long as somebody searches.
    private var texts: [String: [String]] = [:]

    func look(for words: String) async {
        guard !TextFound.searched(words).isEmpty else { return found = [:] }
        // Not for every letter that is typed.
        try? await Task.sleep(for: .milliseconds(200))
        guard !Task.isCancelled else { return }
        let library = Library.shared, texts = texts
        var docs: [(id: String, key: String, side: URL)] = []
        for doc in library.tree.open(nil) where (doc.kind == .pdf || doc.kind == .picture) && !library.tree.isPrivate(doc) {
            docs.append((doc.id, "\(doc.id) \(doc.changed)", library.store.side(of: doc)))
        }
        let new = try? await aside { [docs] () -> (texts: [String: [String]], found: [String: String]) in
            var all = texts, out: [String: String] = [:]
            for doc in docs {
                try Task.checkCancellation()
                let pages = all[doc.key] ?? (TextKept.layout(in: doc.side) ?? []).map { TextFound.searched($0?.text ?? "") }
                if !pages.isEmpty { all[doc.key] = pages }
                out[doc.id] = TextFound.excerpt(words, in: pages)
            }
            return (all, out)
        }
        guard let new, !Task.isCancelled else { return }
        (self.texts, found) = (new.texts, new.found)
    }
}
