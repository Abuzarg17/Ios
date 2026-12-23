import Combine
import Network
import SwiftUI

/**
 After a scan was kept: a name for it, and the dates in it, by AI, as far as they are switched on. Both
 are off at first, as text is sent without a tap each time. The text is read on this iPhone; at most
 its first 1,000 letters are sent. When the connection breaks it is tried again; anything else ends it
 without a word, and the document stays as it is.
 */
@MainActor
final class ScanInsights: ObservableObject {
    static let shared = ScanInsights()

    nonisolated static let namesKey = "scanNamesByAI", datesKey = "scanDatesByAI"
    private static let waitingKey = "scansForAI"

    static var names: Bool { Claude.isAvailable && UserDefaults.standard.bool(forKey: namesKey) }
    static var dates: Bool { Claude.isAvailable && UserDefaults.standard.bool(forKey: datesKey) }

    /// The documents that get a name just now, by id, with the names they still have.
    @Published private(set) var naming: [String: String] = [:]
    /// Those looked at for the first time; one that waits for a connection isn't among them.
    private var looking: Set<String> = []
    private var waiting = UserDefaults.standard.data(forKey: waitingKey).flatMap { try? JSONDecoder().decode(ScanWaiting.self, from: $0) } ?? ScanWaiting() {
        didSet { UserDefaults.standard.set(try? JSONEncoder().encode(waiting), forKey: Self.waitingKey) }
    }
    private var next: [String: Date] = [:]
    private var task: Task<Void, Never>?
    /// Stops the question on its way if its answer isn't wanted any more.
    private var checkQuestion: (() -> Void)?

    /// A new scan or receipt was kept as [doc].
    func start(_ doc: Doc) {
        guard Self.names || Self.dates, doc.kind == .pdf || doc.kind == .picture, !DemoMode.isOn else { return }
        waiting.add(doc.id, name: doc.name)
        next[doc.id] = nil
        looking.insert(doc.id)
        if Self.names { naming[doc.id] = doc.name }
        run()
    }

    /// PrintJet came to the front: what waits for a connection is tried at once.
    func wake() {
        guard !DemoMode.isOn, !waiting.all.isEmpty else { return }
        next = [:]
        run()
    }

    /// These have become private: their names aren't kept here, and nothing of them is sent.
    func hide(_ ids: Set<String>) {
        guard waiting.all.contains(where: { ids.contains($0.doc) }) else { return }
        for id in ids {
            waiting.done(id)
            naming[id] = nil
            looking.remove(id)
        }
        checkQuestion?()
    }

    /// A switch was changed.
    func switched() {
        checkQuestion?()
        if !Self.names { naming = [:] }
        if !Self.names, !Self.dates {
            task?.cancel()
            waiting = ScanWaiting()
            looking = []
        }
    }

    /// Waits until nothing is looked for in this document any more.
    func ended(_ id: String) async {
        while looking.contains(id), !Task.isCancelled { try? await Task.sleep(for: .milliseconds(300)) }
    }

    /// Its name as it is shown.
    func title(_ doc: Doc) -> String { naming[doc.id] == doc.name ? "Applying name…" : doc.name }

    // MARK: - One after the other

    private func run() {
        guard task == nil || task?.isCancelled == true else { return }
        let before = task
        task = Task {
            await before?.value
            while !Task.isCancelled, !waiting.all.isEmpty {
                let now = Date()
                if let one = waiting.all.first(where: { (next[$0.doc] ?? now) <= now }) { await look(one) } else { try? await Task.sleep(for: .seconds(1)) }
            }
            if !Task.isCancelled { task = nil }
        }
    }

    /// The document, if it may be sent now. Asked before each question: a PIN or the bin may have come meanwhile.
    private func doc(_ one: ScanWaiting.One) -> Doc? {
        let tree = Library.shared.tree
        return tree[one.doc].flatMap { tree.isPrivate($0) || tree.isBinned($0) ? nil : $0 }
    }

    /// To be named, unless the user has done it, or an earlier try.
    private func toName(_ one: ScanWaiting.One) -> Doc? { doc(one).flatMap { Self.names && $0.name == one.name ? $0 : nil } }
    private func toDate(_ one: ScanWaiting.One) -> Doc? { doc(one).flatMap { Self.dates && !ScanDates.isDone(Library.shared.store.side(of: $0)) ? $0 : nil } }

    private func look(_ one: ScanWaiting.One) async {
        let time = BackgroundTime("Name of a scan")
        defer {
            time.end()
            // Another one may have come under the same id meanwhile, or this one was stopped and begins again.
            if !Task.isCancelled {
                naming[one.doc] = nil
                looking.remove(one.doc)
            }
        }
        do {
            guard let first = toName(one) ?? toDate(one) else { return waiting.done(one.doc) }
            // Without a connection it waits, and that is no try.
            if await Self.isOffline() { return next[one.doc] = Date().addingTimeInterval(60) }
            let library = Library.shared, read = try await Self.beginning(ToolFile(first), beside: library.store.side(of: first))
            // All of the pages that were read is looked at, not only what would be sent.
            let text = ScanBeginning.of([read])
            guard !ScanBeginning.isIdentity(read), ScanBeginning.maySend(text) else { return waiting.done(one.doc) }
            if toName(one) != nil {
                let name = ScanNames.read(try await ask(ScanBeginning.question(ScanNames.prompt, text), ScanNames.form) { [self] in toName(one) != nil })
                // Theirs wins if the user renamed it meanwhile.
                if let name, let doc = toName(one) { try library.change { try $0.update(doc.id) { $0.name = name } } }
                naming[one.doc] = nil
            }
            if toDate(one) != nil {
                let dates = ScanDates.read(try await ask(ScanBeginning.question(ScanDates.prompt, text), ScanDates.form) { [self] in toDate(one) != nil })
                if let doc = toDate(one) {
                    // Another file took its place meanwhile, such as the signed one: that is looked at in its turn.
                    guard doc.changed == first.changed else { return }
                    try library.store.beside(doc) { try ScanDates.keep(dates, in: $0) }
                }
            }
            waiting.done(one.doc)
        } catch is CancellationError {} catch {
            guard !Task.isCancelled else { return }
            if (error as? AIError)?.retry == true, await Self.isOffline() { return next[one.doc] = Date().addingTimeInterval(60) }
            // The iPhone's reader may refuse to work once PrintJet was left.
            let left = !(error is AIError) && UIApplication.shared.applicationState == .background
            guard left || (error as? AIError)?.retry == true, waiting.failed(one.doc) else { return waiting.done(one.doc) }
            next[one.doc] = Date().addingTimeInterval(ScanWaiting.pause(waiting.all.first { $0.doc == one.doc }?.tries ?? 1))
        }
    }

    /// Asks the AI, which tries up to three times by itself. A PIN, the bin or a switch ends that at once ([wanted]).
    private func ask(_ question: String, _ form: JSON, wanted: @escaping @MainActor () -> Bool) async throws -> JSON {
        let asking = Task { try await Claude.new.extract(question, form: form) }
        let check = { @MainActor in if !wanted() { asking.cancel() } }
        checkQuestion = { check() }
        // The tree is told of just before it changes.
        let watch = Library.shared.$tree.sink { _ in Task { @MainActor in check() } }
        defer {
            watch.cancel()
            checkQuestion = nil
        }
        return try await withTaskCancellationHandler { try await asking.value } onCancel: { asking.cancel() }
    }

    private static func isOffline() async -> Bool {
        for await path in NWPathMonitor() { return path.status == .unsatisfied }
        return false
    }

    // MARK: - Its text

    private static let mostPages = 20

    /// The first pages, whole, as many as it takes for [most] letters; those that were read already aren't read again.
    static func beginning(_ file: ToolFile, beside side: URL, most: Int = ScanBeginning.most) async throws -> String {
        if let known = try await aside({ TextKept.known(in: side) }) { return first(known, most) }
        let languages = TextLanguages.now
        let work = try await aside { try TextWork.open([file], name: file.name) }
        defer { work.remove() }
        let reader = try await aside { try TextReader(work.file) }
        let kept = try await aside { TextKept.layout(in: side) } ?? []
        var texts: [String] = []
        for n in 0..<min(work.pages, mostPages) {
            try Task.checkCancellation()
            var page = kept.count == work.pages ? kept[n] : nil
            if page == nil { page = await reader.own(n) }
            // Only the AI could read some languages: that would send the whole page.
            if page == nil, !languages.needsAI { page = try await reader.read(n, languages, priority: .utility) }
            if page == nil { page = await reader.part(n) }
            texts.append(page?.text ?? "")
            if ScanBeginning.of(texts, most: most).count >= most { break }
        }
        return first(texts, most)
    }

    private static func first(_ pages: [String], _ most: Int) -> String { ScanBeginning.whole(pages, for: most) }
}

/// A document's name, or that it is about to get one.
struct DocTitle: View {
    var doc: Doc
    @ObservedObject private var insights = ScanInsights.shared

    var body: some View { Text(insights.title(doc)) }
}

/// The switch for names by AI, where the format of names is chosen.
struct ScanNamesSwitch: View {
    @AppStorage(ScanInsights.namesKey) private var on = false

    var body: some View {
        if Claude.isAvailable {
            Section {
                Toggle("Name new scans by AI", isOn: $on).onChange(of: on) { ScanInsights.shared.switched() }
            } footer: {
                Text("Names each new scan after what it says. The first 1,000 letters of its text are sent to Anthropic each time, without asking. Everything else gets a name in the format below.")
            }
        }
    }
}

/// In Settings: whether dates in new scans are looked for.
struct ScanDatesSection: View {
    @AppStorage(ScanInsights.datesKey) private var on = false

    var body: some View {
        if Claude.isAvailable {
            Section {
                Toggle(isOn: $on) { Label("Date reminders by AI", systemImage: "calendar.badge.clock") }.onChange(of: on) { ScanInsights.shared.switched() }.id("settings-dates")
            } footer: {
                Text("The AI looks for due dates in new scans, and PrintJet offers a reminder. The first 1,000 letters of each are sent to Anthropic, without asking.")
            }
        }
    }
}
