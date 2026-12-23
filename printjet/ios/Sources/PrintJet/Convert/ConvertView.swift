import SwiftUI

/// Converting files: choose a file, tap what it should become; the rest happens by itself.
struct ConvertView: View {
    @StateObject private var model: ConvertModel
    @ObservedObject private var conversions = Conversions.shared
    @State private var start: ToolStart
    @State private var password = ""

    init(start: ToolStart) {
        _start = State(initialValue: start)
        _model = StateObject(wrappedValue: ConvertModel(start.part))
    }

    private var title: String { model.target.map { "Convert to \($0.label)" } ?? "Convert" }

    var body: some View {
        VStack(spacing: 0) {
            if model.sources.isEmpty {
                ToolStartView(tool: .convert, title: title, message: message, many: true, kinds: model.target?.sources) { model.load($0) }
                    // Only files that can become it, by their ending.
                    .environment(\.pickableEndings, ConvertFormat.endings(model.target))
            } else {
                chosen.toolbar(.hidden, for: .tabBar)
            }
            // Beside them, not around them: they stay as they are when it comes and goes.
            if let now = conversions.now, now.progress != nil { ConvertProgress(now: now) }
        }
        .animation(.default, value: conversions.isRunning)
        .animation(.default, value: model.result)
        .overlay {
            if model.opening { ProgressView().controlSize(.large).padding(24).background(.regularMaterial, in: RoundedRectangle(cornerRadius: 16, style: .continuous)) }
        }
        .background(Color.page)
        .navigationTitle(title)
        .navigationBarTitleDisplayMode(.inline)
        .alert("Enter password", isPresented: Binding(get: { model.locked != nil }, set: { _ in }), presenting: model.locked) { _ in
            SecureField("Password", text: $password)
            Button("Open") {
                let typed = password
                password = ""
                // After the alert has gone: a wrong password shows it again.
                Task { model.unlock(typed) }
            }
            Button("Cancel", role: .cancel) {
                password = ""
                model.forget()
            }
        } message: { file in
            Text(model.wrong ? "That password doesn't open “\(file.name)”. Try again." : "“\(file.name)” is locked.")
        }
        .alert("Can't convert this", isPresented: Binding(get: { model.problem != nil }, set: { if !$0 { model.problem = nil } })) {
            Button("OK", role: .cancel) {}
        } message: { Text(model.problem ?? "") }
        // If the running one ends meanwhile, its outcome is shown first.
        .alert("Still converting", isPresented: Binding(get: { model.question != nil && conversions.isRunning }, set: { if !$0 { model.question = nil } }), presenting: model.question) { to in
            Button("Stop it, convert new", role: .destructive) { model.start(to) }
            Button("Continue current", role: .cancel) {}
        } message: { _ in
            Text("“\(conversions.now?.name ?? "")” isn't finished yet. Only one file is converted at a time.")
        }
        .onAppear { model.watch(true) }
        .onDisappear { model.watch(false) }
        .onChange(of: model.sources.isEmpty) { model.watch(true) }
        .onChange(of: conversions.now?.result) { _, new in if let new, conversions.watchers.contains(ObjectIdentifier(model)) { model.show(new) } }
        .task {
            model.load(start.files)
            start.files = []
            await ConvertDemo.show()
        }
    }

    private var message: String {
        guard let to = model.target else { return "PDF, pictures, Word, Excel, PowerPoint and text into another type. Your file stays as it is." }
        return "It becomes \(to.article). Your file stays as it is."
    }

    // MARK: - With a file

    private var chosen: some View {
        ScrollView {
            VStack(spacing: 12) {
                if let made = model.result {
                    ResultCard(docs: [made.doc], title: made.folder.map { "File converted, in “\($0)”" } ?? "File converted")
                    if !made.notes.isEmpty { ToolHint(made.notes.joined(separator: " ")) }
                }
                Card {
                    HStack(spacing: 14) {
                        IconBadge(symbol: DocKind.of(model.sources[0].ext).symbol)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(model.sources.count == 1 ? model.sources[0].name : "\(model.sources[0].name) and \(model.sources.count - 1) more").lineLimit(3)
                            Text(detail).font(.footnote).foregroundStyle(.secondary)
                        }
                        Spacer(minLength: 0)
                        Button("Change") { model.forget() }.font(.subheadline.weight(.semibold))
                    }
                    .padding(16)
                }
                if model.sources.contains(where: \.hadPassword) { ToolHint("The new file has no password.") }
                SectionTitle(text: "Convert to")
                Card {
                    ForEach(Array(model.formats.enumerated()), id: \.element) { i, to in
                        if i > 0 { Divider().padding(.leading, 70) }
                        Button { model.choose(to) } label: {
                            HStack(spacing: 14) {
                                IconBadge(symbol: DocKind.of(to.ext).symbol)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(to.label)
                                    Text(hint(to)).font(.footnote).foregroundStyle(.secondary)
                                }
                                .multilineTextAlignment(.leading)
                                Spacer(minLength: 0)
                                Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
                            }
                            .padding(.horizontal, 16)
                            .padding(.vertical, 12)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                    }
                }
                if model.canUseAI {
                    Card {
                        Toggle(isOn: $model.ai) {
                            VStack(alignment: .leading, spacing: 2) {
                                Text("Better layout with AI")
                                Text("For Word and Excel. The pages are sent to Anthropic, on the internet." + (model.sources.contains { $0.kept != nil } ? " What you corrected in Get text isn't used." : "")).font(.footnote).foregroundStyle(.secondary)
                            }
                        }
                        .padding(16)
                    }
                }
            }
            .padding(16)
        }
    }

    private var detail: String {
        if model.sources.count > 1 { return "\(model.sources.count) files, together one new file" }
        let file = model.sources[0]
        return file.ext.uppercased() + (file.pages > 0 ? " · \(file.pages == 1 ? "1 page" : "\(file.pages) pages")" : "")
    }

    /// What comes out, where it isn't clear from the name.
    private func hint(_ to: ConvertFormat) -> String {
        switch to {
        case .pdf: model.sources.count > 1 ? "One PDF with all pages" : "Looks the same everywhere"
        case .jpg:
            switch model.sources[0].pages {
            case 0: "A picture of each page; several come in a ZIP"
            case 1: "A picture of the page"
            default: "A picture of each page, together in a ZIP"
            }
        case .word: "The text, to edit (DOCX)"
        case .excel: "Tables, a sheet for each page (XLSX)"
        case .text: "Only the words (TXT)"
        case .slides: "A slide for each page (PPTX)"
        }
    }
}

/// The conversion at work, with Stop.
private struct ConvertProgress: View {
    var now: Conversion

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 1) {
                    Text("Converting “\(now.name)”").font(.subheadline.weight(.semibold)).lineLimit(2)
                    Text("\(now.change). It goes on while PrintJet is open.").font(.footnote).foregroundStyle(.secondary)
                }
                .accessibilityElement(children: .combine)
                Spacer(minLength: 0)
                Button("Stop") { Conversions.shared.stop() }.font(.subheadline.weight(.semibold)).frame(minWidth: 44, minHeight: 44)
            }
            // Until the first page is done nobody knows how long it takes.
            if let part = now.progress, part > 0 { ProgressView(value: part) } else { ProgressView().progressViewStyle(.linear) }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .background(.bar)
        .overlay(alignment: .top) { Divider() }
    }
}

/// How a conversion ended, over whatever is on the screen, unless Convert itself shows it.
private struct ConvertNotice: ViewModifier {
    @ObservedObject private var conversions = Conversions.shared
    /// Nothing covers the screen that an alert couldn't come through.
    var isFree: Bool
    var onOpen: (Doc) -> Void

    private var done: ConvertResult? { isFree && conversions.watchers.isEmpty ? conversions.now?.result : nil }
    /// The name isn't told over other screens if the document is private, as in the notification.
    private var isPrivate: Bool {
        let tree = Library.shared.tree, docs = (conversions.now?.docs ?? []) + [done?.doc].compactMap { $0 }
        return docs.contains { tree.isPrivate(tree[$0.id] ?? $0) }
    }
    private var failed: String? { if isFree, case .failed(let why)? = conversions.now?.stage { why } else { nil } }

    /// Seen once its alert is closed.
    private func shows(_ what: Bool) -> Binding<Bool> { Binding(get: { what }, set: { if !$0 { conversions.seen() } }) }

    func body(content: Content) -> some View {
        let now = conversions.now
        content
            .alert("File converted", isPresented: shows(done != nil), presenting: done) { made in
                Button("Open file") { onOpen(made.doc) }
                Button("Skip", role: .cancel) {}
            } message: { made in
                Text((["\(now?.change ?? ""). \(isPrivate ? "The new file" : "“\(made.doc.fileName)”") is in My files" + (isPrivate ? "." : made.folder.map { ", in “\($0)”." } ?? ".")] + made.notes).joined(separator: " "))
            }
            .alert("Not converted", isPresented: shows(failed != nil), presenting: failed) { _ in
                Button("OK", role: .cancel) {}
            } message: { why in
                Text("\(isPrivate ? "The document" : "“\(now?.name ?? "")”") couldn't become \(now?.to.label ?? ""). \(why)")
            }
    }
}

extension View {
    /// Tells how a conversion ended. Once, on the app's root.
    func convertNotice(isFree: Bool, onOpen: @escaping (Doc) -> Void) -> some View { modifier(ConvertNotice(isFree: isFree, onOpen: onOpen)) }
}

private struct PickableEndings: EnvironmentKey {
    static let defaultValue: Set<String>? = nil
}

extension EnvironmentValues {
    /// If set, only files with these endings can be chosen (Tools/PickFiles.swift).
    var pickableEndings: Set<String>? {
        get { self[PickableEndings.self] }
        set { self[PickableEndings.self] = newValue }
    }
}

extension Tool {
    /// The tools that can work on [doc]: some files of a kind can't be converted, such as CSV and web pages.
    static func on(_ doc: Doc) -> [Tool] { on([doc.kind]).filter { $0 != .convert || !ConvertFormat.all(from: doc.ext).isEmpty } }
}

/// `-PJScreen tool-convert-running` and the like: Convert at work, and how it ended.
@MainActor
private enum ConvertDemo {
    static func show() async {
        let made = Library.shared.tree.docs.first { $0.ext == "docx" }
        let sample: Conversion? = switch DemoMode.screen {
        case "tool-convert-running": Conversion(name: "Price list", from: "pdf", to: .excel, stage: .running(0.4))
        case "tool-convert-done": made.map { Conversion(name: $0.name, from: "pdf", to: .word, stage: .done(ConvertResult(doc: $0))) }
        case "tool-convert-failed": Conversion(name: "Garden plan", from: "pdf", to: .text, stage: .failed("No text was found in this file. PDF, JPG and PowerPoint keep its pages as pictures."))
        default: nil
        }
        guard let sample else { return }
        try? await Task.sleep(for: .seconds(1))
        Conversions.shared.show(sample)
    }
}
