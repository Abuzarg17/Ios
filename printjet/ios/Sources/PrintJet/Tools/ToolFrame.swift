import SwiftUI

/// What a tool is doing, and what went wrong with it.
@MainActor
final class ToolJob: ObservableObject {
    /// Such as "Merging files"; nil when idle.
    @Published private(set) var doing: String?
    /// 0 to 1, for work that can tell how far it is.
    @Published var progress: Double?
    @Published var problem: String?
    /// What was made is kept, in My files or elsewhere: nothing is lost by leaving.
    @Published var saved = false
    private var task: Task<Void, Never>?
    /// How many of all tools are at work.
    private(set) static var running = 0

    var isBusy: Bool { doing != nil }

    /// One thing at a time. What [work] throws is told to the user, but for a stop.
    func run(_ what: String, _ work: @escaping @MainActor () async throws -> Void) {
        guard doing == nil else { return }
        doing = what
        progress = nil
        problem = nil
        let began = Date()
        Self.running += 1
        task = Task {
            defer { Self.running -= 1 }
            var stopped = false
            do { try await work() } catch is CancellationError { stopped = true } catch { problem = Self.sentence(error) }
            // Said by a notification if the user went elsewhere meanwhile.
            if !stopped, FinishedWords.matters(what), Date().timeIntervalSince(began) > 3 { Reminders.shared.ended(FinishedWords.job(what, failed: problem != nil)) }
            doing = nil
            progress = nil
        }
    }

    func stop() { task?.cancel() }

    /// How far it is, from 0 to 1; from wherever the work is done.
    /// The main queue keeps their order, whatever each was told from; tasks needn't.
    nonisolated func far(_ part: Double) { DispatchQueue.main.async { MainActor.assumeIsolated { if self.isBusy { self.progress = part } } } }

    static func sentence(_ error: any Error) -> String {
        if let known = error as? LibraryError { return known.errorDescription ?? "" }
        if let known = error as? AIError { return known.message }
        return Library.isFull(error) ? "The iPhone is full. Make some room, then try again." : "That didn't work. Try again."
    }
}

/// Work away from the main thread. It is stopped when the one who waits for it is stopped.
func aside<T>(_ work: @escaping () throws -> T) async throws -> T {
    let task = Task.detached(priority: .userInitiated) { try work() }
    return try await withTaskCancellationHandler { try await task.value } onCancel: { task.cancel() }
}

/// How the files a tool makes are kept.
struct Keeping {
    /// The documents of My files they are made from: they go beside the first, and are as private as these.
    var from: [Doc] = []
    /// Where they go if they come from nowhere in My files.
    var kind: AutoFolder?
    /// The document whose place the new file can take.
    var replaces: Doc?
    /// Which version of it is open (Doc.changed), if that is known: another tool may change it meanwhile.
    var version: Date?
    /// What is asked before that, if something goes with it.
    var lost: String?
    /// What My files keeps beside that document still fits the new file, as its pages look the same: it stays.
    var keepsBeside = false
    /// What goes beside the one new document in My files; asked once it is made.
    var side: @MainActor () -> URL? = { nil }
    /// Which page of the document it replaces each new page is (LibraryStore.replace); asked once it is made.
    var pages: @MainActor () -> [Int?]? = { nil }
    /// The new file has the pages of the one document it is made from ([pages] says which): what was read from its receipts goes along to a new document, too.
    var samePages = false
    /// Those of the new pages that say something else now, or stand another way; asked once it is made. The text already read of the others goes along. Nil: of none.
    var anew: (@MainActor () -> Set<Int>)?
    /// Notes something about the new documents, such as that they are signed.
    var set: (inout Doc) -> Void = { _ in }

    /// The one document it is made from, as long as it is still the version that is open.
    @MainActor
    var source: Doc? {
        guard let id = replaces?.id ?? (from.count == 1 ? from[0].id : nil), let doc = Library.shared[id] else { return nil }
        return isStale(doc) ? nil : doc
    }

    /// What lies beside the one new document: what the tool gives, or what still fits of what lay beside the old one.
    @MainActor
    func beside(replacing: Bool) -> URL? {
        if let own = side() { return own }
        guard let anew, let doc = source else { return nil }
        return Library.shared.store.handOver(doc, pages: pages(), anew: anew(), replacing: replacing, in: ToolFolder.new())
    }

    /// My files has its own copy of [beside]; a tool sees to its own.
    @MainActor
    func drop(_ beside: URL?) { if anew != nil, let beside { try? FileManager.default.removeItem(at: beside.deletingLastPathComponent()) } }

    static let stale = "This document was changed after you opened it here, and that change is lost."

    /// Whether the document has another file now ([now]) than the one that is open.
    func isStale(_ now: Doc?) -> Bool { version.flatMap { version in now.map { $0.changed != version } } == true }
}

/// What a tool does before there is anything to save, in place of the buttons that save it.
struct ToolStep {
    var title: String
    var run: @MainActor () -> Void
}

/**
 The screen around every tool once it has its document: the settings, and at the bottom what comes
 of them, with Share, Print and Save. The files are made when one of these is tapped.
 */
struct ToolFrame<Content: View>: View {
    @ObservedObject var job: ToolJob
    var keeping: Keeping
    /// What is set up can be made.
    var ready: Bool
    /// What will be made: "3 files".
    var summary: String
    var detail: String?
    var canPrint = true
    var first: ToolStep?
    /// Prints in a way of its own, in place of what `make` makes.
    var prints: (@MainActor () async throws -> Void)?
    /// "Merging files", while it is made.
    var doing: String
    /// Writes the new files into a folder of their own, under the names they shall have.
    var make: @MainActor () async throws -> [URL]
    /// The new documents are in My files.
    var onKept: @MainActor ([Doc]) -> Void = { _ in }
    @ViewBuilder var content: Content

    @EnvironmentObject private var nav: Navigator
    @EnvironmentObject private var state: AppState
    @State private var sharing: MadeFiles?
    @State private var saving: MadeFiles?
    @State private var made: [Doc] = []
    @State private var asking = false
    /// How many screens were open with this one on top.
    @State private var depth = 0

    var body: some View {
        Group {
            if made.isEmpty { content.disabled(job.isBusy).bottomBar { bar } } else { results }
        }
        .background(Color.page)
        .toolbar(.hidden, for: .tabBar)
        .alert("That didn't work", isPresented: Binding(get: { job.problem != nil }, set: { if !$0 { job.problem = nil } })) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(job.problem ?? "")
        }
        .alert("Replace the document?", isPresented: $asking) {
            Button("Replace") { replace() }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text(lost ?? "")
        }
        .sheet(item: $sharing) { ScanShareSheet(items: $0.urls).ignoresSafeArea().presentationDetents([.medium, .large]) }
        .sheet(item: $saving) { FileSaver(files: $0.urls) { job.saved = true }.ignoresSafeArea() }
        .onAppear { depth = nav.path.count }
        // Left with Back; a screen on top of this one leaves it at work.
        .onDisappear { if nav.path.count < depth { job.stop() } }
    }

    // MARK: - The bar

    private var bar: some View {
        VStack(alignment: .leading, spacing: 10) {
            if let what = job.doing {
                HStack(spacing: 12) {
                    ProgressView()
                    Text("\(what)…").font(.subheadline.weight(.semibold))
                    Spacer(minLength: 0)
                    Button("Stop") { job.stop() }.font(.subheadline.weight(.semibold))
                }
                .frame(minHeight: 44)
                if let part = job.progress { ProgressView(value: part) }
            } else {
                HStack(spacing: 12) {
                    VStack(alignment: .leading, spacing: 1) {
                        Text(summary).font(.subheadline.weight(.semibold)).lineLimit(2)
                        if let detail { Text(detail).font(.footnote).foregroundStyle(.secondary).lineLimit(1).truncationMode(.middle) }
                    }
                    Spacer(minLength: 0)
                    if let first { Button { first.run() } label: { Text(first.title).font(.headline).frame(minWidth: 56, minHeight: 24) }.primaryActionStyle() } else { buttons }
                }
                .controlSize(.large)
                .disabled(!ready)
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .animation(.default, value: job.doing)
    }

    /// What goes when the new file takes the document's place.
    private var lost: String? { keeping.isStale(Library.shared[keeping.replaces?.id]) ? [Keeping.stale, keeping.lost].compactMap { $0 }.joined(separator: " ") : keeping.lost }

    @ViewBuilder
    private var buttons: some View {
        Button { start { sharing = MadeFiles(urls: $0) } } label: { Image(systemName: "square.and.arrow.up").frame(minHeight: 24) }
            .secondaryActionStyle()
            .accessibilityLabel("Share")
        if canPrint {
            Button { if let prints { job.run(doing, prints) } else { start { if let file = $0.first { WebText.shared.handle(file, state: state, secret: isSecret, made: true) } } } } label: { Image(systemName: "printer").frame(minHeight: 24) }
                .secondaryActionStyle()
                .accessibilityLabel("Print")
        }
        Menu {
            if let doc = keeping.replaces {
                Button { if lost == nil { replace() } else { asking = true } } label: { Label("Replace “\(doc.name)”", systemImage: "arrow.triangle.2.circlepath") }
            }
            Button { start(keep) } label: { Label(keeping.replaces == nil ? "In My files" : "In My files, as a new file", systemImage: "folder") }
            Button { start { saving = MadeFiles(urls: $0) } } label: { Label("To the Files app", systemImage: "square.and.arrow.down") }
        } label: {
            Text("Save").font(.headline).frame(minWidth: 56, minHeight: 24)
        }
        .primaryActionStyle()
    }

    // MARK: - What becomes of the new files

    /// Made from a private document: its name isn't told to the printer. Nil: the name decides.
    private var isSecret: Bool? {
        let library = Library.shared
        return keeping.from.contains { library.tree.isPrivate(library[$0.id] ?? $0) } ? true : nil
    }

    private func start(_ then: @escaping @MainActor ([URL]) throws -> Void) {
        job.run(doing) {
            let files = try await make()
            try Task.checkCancellation()
            try then(files)
        }
    }

    private func keep(_ files: [URL]) throws {
        let library = Library.shared
        let near = keeping.from.contains { library[$0.id].map { !library.tree.isBinned($0) } == true }
        let folder = near ? try library.place(for: .converted, from: keeping.from) : try keeping.kind.flatMap { try library.place(for: $0) }
        let source = keeping.samePages && files.count == 1 ? keeping.source : nil, side = files.count == 1 ? keeping.beside(replacing: false) : nil
        defer { keeping.drop(side) }
        let docs = try library.change { try $0.add(files.map { NewDoc($0, side: side, take: true) }, to: folder, from: keeping.from, set: keeping.set) }
        if let source { library.attempt { try $0.follow(source, to: docs[0], pages: keeping.pages()) } }
        job.saved = true
        // Something new, not made from a document that is there already.
        if !near, keeping.kind == .scans { for doc in docs { ScanInsights.shared.start(doc) } }
        onKept(docs)
        if docs.count == 1 { nav.replace(with: .doc(docs[0].id), depth: depth) } else { withAnimation { made = docs } }
    }

    private func replace() {
        guard let doc = keeping.replaces else { return }
        // The version the user was asked about: another may come while the file is made.
        let asked = Library.shared[doc.id]?.changed
        start { files in
            guard let file = files.first else { return }
            let side = keeping.keepsBeside ? nil : keeping.beside(replacing: true)
            defer { keeping.drop(side) }
            let new = try Library.shared.change { try $0.takePlace(of: doc.id, with: file, opened: keeping.version, asked: asked, keepsBeside: keeping.keepsBeside, side: side, pages: keeping.pages(), set: keeping.set) }
            guard let new else { throw LibraryError("This document is gone. Save it as a new one.") }
            // My files has its own copy.
            try? FileManager.default.removeItem(at: file)
            job.saved = true
            onKept([new])
            if !nav.back(to: .doc(new.id), depth: depth) { nav.replace(with: .doc(new.id), depth: depth) }
        }
    }

    private var results: some View {
        ScrollView { ResultCard(docs: made, title: "\(made.count) files saved in My files").padding(16) }
    }
}

/// Files that are ready to be shared or saved elsewhere.
struct MadeFiles: Identifiable {
    var urls: [URL]
    var id: [URL] { urls }
}

/// The iPhone's own screen for saving files somewhere in the Files app.
struct FileSaver: UIViewControllerRepresentable {
    var files: [URL]
    /// Of the documents they were made from, if that is known, for the pages saved.
    var pages = 0
    var onSaved: () -> Void = {}

    func makeUIViewController(context: Context) -> UIDocumentPickerViewController {
        let picker = UIDocumentPickerViewController(forExporting: files, asCopy: true)
        picker.delegate = context.coordinator
        context.coordinator.given.began(files)
        return picker
    }

    func updateUIViewController(_ controller: UIDocumentPickerViewController, context: Context) {}
    static func dismantleUIViewController(_ controller: UIDocumentPickerViewController, coordinator: Coordinator) { coordinator.given.ended() }

    func makeCoordinator() -> Coordinator { Coordinator {
            Eco.shared.left(files, pages: pages)
            onSaved()
        }
    }

    final class Coordinator: NSObject, UIDocumentPickerDelegate {
        let onSaved: () -> Void
        let given = GivenAway()
        init(_ onSaved: @escaping () -> Void) { self.onSaved = onSaved }
        func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) { onSaved() }
    }
}

/// Whether the documents a tool worked on go once the new file is in My files. [all]: the new files hold every page of them.
struct OriginalsToggle: View {
    var docs: [Doc]
    @Binding var isOn: Bool
    var all = true

    var body: some View {
        Toggle(isOn: all ? $isOn : .constant(false)) {
            VStack(alignment: .leading, spacing: 2) {
                Text("Move \(docs.count == 1 ? "the original" : "the \(docs.count) originals") to the bin")
                Text(all ? "Once the result is kept in My files." : "It stays: not every page is in a new file.").font(.footnote).foregroundStyle(.secondary)
            }
        }
        .disabled(!all)
        .padding(16)
    }
}

/// A quiet line under the settings of a tool.
struct ToolHint: View {
    var text: String
    init(_ text: String) { self.text = text }

    var body: some View {
        Text(text).font(.footnote).foregroundStyle(.secondary).frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal, 4)
    }
}

extension View {
    /// Asks before what was set up here is lost by going back; [when] there is something to lose. [hides]: no way back at all for now.
    func asksBeforeLeaving(_ when: Bool, hides: Bool = false, title: String = "Nothing saved yet", message: String = "If you leave now, you have to set this up again. Your own files stay as they are.") -> some View {
        modifier(AskBeforeLeaving(on: when, hides: hides, title: title, message: message))
    }

    /// What [job] saved isn't what [made] would give now, once that has changed: leaving asks again.
    func unsaves(_ job: ToolJob, _ made: some Equatable) -> some View { onChange(of: made) { job.saved = false } }
}

private struct AskBeforeLeaving: ViewModifier {
    var on: Bool
    var hides: Bool
    var title: String
    var message: String
    @Environment(\.dismiss) private var dismiss
    @State private var asking = false

    func body(content: Content) -> some View {
        content
            .navigationBarBackButtonHidden(on || hides)
            .toolbar {
                if on { ToolbarItem(placement: .cancellationAction) { Button { asking = true } label: { Image(systemName: "chevron.backward") }.tint(.primary).accessibilityLabel("Back") } }
            }
            .alert(title, isPresented: $asking) {
                Button("Leave", role: .destructive) { dismiss() }
                Button("Stay", role: .cancel) {}
            } message: { Text(message) }
    }
}
