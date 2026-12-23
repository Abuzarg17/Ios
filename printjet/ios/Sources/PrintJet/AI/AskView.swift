import SwiftUI

/// Ask AI: what it can do, or the open chat.
struct AskView: View {
    var start: ToolStart
    @ObservedObject private var model = AskModel.shared
    @EnvironmentObject private var nav: Navigator
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    @State private var begun = false
    @State private var source: PickSource?
    @State private var showHistory = false
    @State private var showTasks = false
    @State private var showDocument: Attached?
    @State private var password = ""
    /// What the user wants to do instead of this chat, once they have agreed to leave it.
    @State private var leaving: (() -> Void)?
    @State private var translating = false

    private func leave(_ then: @escaping () -> Void) { if model.whyStay == nil { then() } else { leaving = then } }

    private func begin(_ task: AskTask) { if task == .translate { translating = true } else { model.start(task.request()) } }

    var body: some View {
        Group {
            if model.chat == nil { AskStart(model: model, showTasks: $showTasks, onTask: begin) } else { AskChat(model: model, showTasks: $showTasks, onTask: begin, onShow: { showDocument = $0 }) }
        }
        .background(Color.page)
        .navigationTitle(model.chat == nil ? "Ask AI" : model.title ?? model.attached?.name ?? "New chat")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.hidden, for: .tabBar)
        .toolbar {
            ToolbarItemGroup(placement: .primaryAction) {
                Button { showHistory = true } label: { Label("Your chats", systemImage: "clock.arrow.circlepath") }.disabled(model.history.isEmpty)
                if model.chat != nil { Button { leave { model.closeChat() } } label: { Label("New chat", systemImage: "square.and.pencil") } }
            }
        }
        .task {
            guard !begun else { return }
            begun = true
            if start.files.isEmpty && start.part == nil { return }
            leave { model.open(start) }
        }
        .onChange(of: phase) { _, now in if now != .active { model.keepDraft() } }
        .onDisappear {
            // What isn't kept goes with the screen, but not when a tool opens on top of it.
            if !model.kept && !nav.path.contains(.tool(start)) { model.closeChat() } else { model.keepDraft() }
        }
        .asksBeforeLeaving(model.loses, title: "Leave this chat?", message: AskModel.notKept)
        .modifier(AskQuestions(model: model, source: $source, password: $password))
        .picksFiles($source, kinds: Tool.ask.takes, many: true) { model.attach($0) }
        .alert("Leave this chat?", isPresented: Binding(get: { leaving != nil }, set: { if !$0 { leaving = nil } }), presenting: leaving) { then in
            Button("Leave", role: .destructive) { then() }
            Button("Stay", role: .cancel) {}
        } message: { _ in Text(model.whyStay ?? "") }
        .sheet(isPresented: $showHistory) { AskHistory(model: model).themedPresentation() }
        .sheet(isPresented: $showTasks) {
            AskTaskList { request in
                showTasks = false
                model.start(request)
            }
            .themedPresentation()
        }
        .sheet(isPresented: $translating) {
            NavigationStack {
                AskLanguage { request in
                    translating = false
                    model.start(request)
                }
                .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { translating = false } } }
            }
            .presentationDetents([.medium, .large])
            .themedPresentation()
        }
        .sheet(item: $showDocument) { AttachedView(doc: $0, model: model).themedPresentation() }
        .sheet(isPresented: Binding(get: { model.cutting != nil }, set: { if !$0 && model.cutting != nil { model.leaveTooBig() } })) {
            AskPart(model: model).themedPresentation()
        }
    }
}

extension Attached: Identifiable {
    var id: String { files.first?.file.path ?? name }
}

/// The questions the chat asks before it goes on: where a document comes from, what to do with one
/// that is too big, whether one takes another's place, and a PDF's password.
private struct AskQuestions: ViewModifier {
    @ObservedObject var model: AskModel
    @Binding var source: PickSource?
    @Binding var password: String

    func body(content: Content) -> some View {
        content
            .confirmationDialog(model.waiting.map { "\($0.title): what?" } ?? "Add a document", isPresented: $model.choosing, titleVisibility: .visible) {
                Button("My files") { source = .library }
                Button("Files app") { source = .files }
                Button("Photos") { source = .photos }
                if ScanSession.cameraAvailable { Button("Camera") { source = .camera } }
                Button("Without a document") { model.startWithoutDocument() }
                Button("Cancel", role: .cancel) { model.endChoosing() }
            }
            .alert("Too much at once", isPresented: Binding(get: { model.tooBig != nil }, set: { _ in }), presenting: model.tooBig) { big in
                Button("Choose a part") { model.choosePart() }
                if big.place != .first && big.fitsAlone { Button("New chat with this document") { model.startNewChat() } }
                // A chat that has become too long takes no other one either.
                if big.place != .chat { Button("Another document") { model.leaveTooBig(another: true) } }
                Button("Cancel", role: .cancel) { model.leaveTooBig() }
            } message: { Text($0.reason + (!model.kept && model.hasAnswer ? " This chat isn't kept: with a new one its answers are gone." : "")) }
            .alert("Take this document instead?", isPresented: Binding(get: { model.replacing != nil }, set: { _ in }), presenting: model.replacing) { _ in
                Button("Replace") { model.replace(true) }
                Button("Cancel", role: .cancel) { model.replace(false) }
            } message: { Text("“\($0.name)” takes the place of “\(model.attached?.name ?? "")”.") }
            .alert("“\(model.locked?.name ?? "")” has a password", isPresented: Binding(get: { model.locked != nil && !model.opening }, set: { _ in }), presenting: model.locked) { _ in
                SecureField("Password", text: $password)
                Button("Open") {
                    let typed = password
                    password = ""
                    model.unlock(typed)
                }
                Button("Cancel", role: .cancel) {
                    password = ""
                    model.skipLocked()
                }
            } message: { _ in Text(model.wrongPassword ? "That password is wrong. Try again." : "Type it to use the PDF here. This chat isn't kept.") }
    }
}

// MARK: - The start screen

private struct AskStart: View {
    @ObservedObject var model: AskModel
    @Binding var showTasks: Bool
    var onTask: (AskTask) -> Void

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                AskMessage(model: model)
                Card {
                    VStack(alignment: .leading, spacing: 14) {
                        HStack(spacing: 14) {
                            IconBadge(symbol: "sparkles", size: 44)
                            VStack(alignment: .leading, spacing: 3) {
                                Text("Ask about a document").font(.headline)
                                Text("Add it, then ask anything about it. Or choose below what should be done.").font(.subheadline).foregroundStyle(.secondary)
                            }
                        }
                        Button { model.chooseDocument() } label: { Label("Add a document", systemImage: "plus").font(.headline).frame(maxWidth: .infinity) }.primaryActionStyle()
                        Button { model.startWithoutDocument() } label: { Text("Continue without a document").frame(maxWidth: .infinity) }.secondaryActionStyle()
                    }
                    .controlSize(.large)
                    .padding(16)
                }
                SectionTitle(text: "With a document")
                Flow(spacing: 8) {
                    ForEach(AskTask.allCases.prefix(AskTask.first)) { task in Chip(title: task.title, on: false) { onTask(task) } }
                    Chip(title: "More", on: false) { showTasks = true }
                }
                SectionTitle(text: "Ideas")
                Flow(spacing: 8) { ForEach(AskIdea.allCases) { idea in Chip(title: idea.title, on: false) { model.start(idea) } } }
                AskNote().padding(.top, 8)
            }
            .padding(16)
        }
        .overlay { if model.opening { ProgressView().controlSize(.large) } }
    }
}

struct AskNote: View {
    var body: some View {
        Text("Your questions and documents are sent to Anthropic, the company behind the AI, which may keep them for 30 days. Don't use it for papers you wouldn't send to someone else. The AI can make mistakes.")
            .font(.footnote).foregroundStyle(.secondary)
    }
}

/// A problem, with what can be done about it.
private struct AskMessage: View {
    @ObservedObject var model: AskModel

    var body: some View {
        if let message = model.message {
            Card {
                HStack(alignment: .top, spacing: 12) {
                    Image(systemName: "exclamationmark.circle.fill").foregroundStyle(.red)
                    VStack(alignment: .leading, spacing: 10) {
                        Text(message).font(.subheadline)
                        HStack(spacing: 20) {
                            if let fix = model.fix {
                                Button(fix == .retry ? "Try again" : fix == .newChat ? "New chat" : "Another document") { model.useFix() }
                            }
                            Button("Close") { model.say(nil) }.foregroundStyle(.secondary)
                        }
                        .font(.subheadline.weight(.semibold))
                    }
                    Spacer(minLength: 0)
                }
                .padding(14)
            }
        }
    }
}

/// All ready-made tasks.
private struct AskTaskList: View {
    var onStart: (AskRequest) -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List(AskTask.allCases) { task in
                if task == .translate { NavigationLink(task.title) { AskLanguage(onPick: onStart) } } else { Button(task.title) { onStart(task.request()) }.foregroundStyle(.primary) }
            }
                .navigationTitle("What should the AI do?")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
        }
        .presentationDetents([.medium, .large])
    }
}

// MARK: - The chat

private struct AskChat: View {
    @ObservedObject var model: AskModel
    @Binding var showTasks: Bool
    var onTask: (AskTask) -> Void
    var onShow: (Attached) -> Void
    @FocusState private var typing: Bool

    private static let end = "end"

    var body: some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 16) {
                    if !model.kept {
                        Label("This chat isn't kept, as its document is private.", systemImage: "lock").font(.footnote).foregroundStyle(.secondary)
                    }
                    // Most chats begin at a document, without the start screen and its note.
                    if model.turns.isEmpty { AskNote() }
                    if model.turns.isEmpty && model.asking == nil && model.attached == nil && !model.opening {
                        Text("What would you like to know?").font(.title3.weight(.semibold)).padding(.top, 24)
                    }
                    ForEach(Array(model.turns.enumerated()), id: \.offset) { i, turn in
                        if turn.fromUser { AskQuestion(turn: turn, onShow: onShow) } else { AskAnswer(model: model, index: i, turn: turn) }
                    }
                    if let asking = model.asking {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(asking.title).font(.subheadline.weight(.semibold)).foregroundStyle(.secondary)
                            Text(asking.question)
                        }
                    }
                    if let writing = model.writing {
                        if writing.isEmpty {
                            HStack(spacing: 10) { ProgressView(); Text("Reading…").foregroundStyle(.secondary) }
                        } else { MarkdownText(text: writing) }
                    }
                    if model.opening { HStack(spacing: 10) { ProgressView(); Text("Opening the document…").foregroundStyle(.secondary) } }
                    AskMessage(model: model)
                    if !model.suggestions.isEmpty && model.writing == nil {
                        VStack(alignment: .leading, spacing: 8) {
                            Text(model.attached == nil ? "Follow-up questions" : "You could ask").font(.subheadline.weight(.semibold)).foregroundStyle(.secondary)
                            Flow(spacing: 8) { ForEach(model.suggestions, id: \.self) { s in Chip(title: s, on: false) { model.ask(s) } } }
                        }
                    }
                    Color.clear.frame(height: 1).id(Self.end)
                }
                .padding(16)
            }
            .scrollDismissesKeyboard(.interactively)
            .defaultScrollAnchor(model.turns.isEmpty ? .top : .bottom)
            .onChange(of: model.turns.count) { _, _ in withAnimation { proxy.scrollTo(Self.end, anchor: .bottom) } }
            .onChange(of: model.suggestions) { _, _ in withAnimation { proxy.scrollTo(Self.end, anchor: .bottom) } }
        }
        .bottomBar { composer }
        .onChange(of: model.asking) { _, now in if now != nil { typing = true } }
    }

    private var composer: some View {
        VStack(alignment: .leading, spacing: 10) {
            if let doc = model.attached { attachedCard(doc) }
            // What can be done with the document or the chat, one tap away.
            if model.writing == nil && model.asking == nil && (model.attached != nil || !model.turns.isEmpty) {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        if model.attached != nil && model.suggestions.isEmpty {
                            Chip(title: model.suggesting ? "Looking…" : "Suggestions", on: false) { model.suggestForDocument() }.disabled(model.suggesting)
                        }
                        ForEach(AskTask.allCases.prefix(AskTask.first)) { task in Chip(title: task.title, on: false) { onTask(task) } }
                        Chip(title: "More", on: false) { showTasks = true }
                    }
                }
                .scrollClipDisabled()
            }
            HStack(alignment: .bottom, spacing: 10) {
                Button { model.chooseDocument() } label: { Image(systemName: "plus").font(.title3.weight(.medium)).frame(width: 40, height: 40) }
                    // While a task waits for its answer, a document would send it without one.
                    .disabled(model.writing != nil || model.opening || model.asking != nil)
                    .accessibilityLabel("Add a document")
                TextField(model.asking == nil ? "Ask a question" : "Type your answer", text: $model.input, axis: .vertical)
                    .lineLimit(1...6)
                    .focused($typing)
                    .padding(.horizontal, 14).padding(.vertical, 9)
                    .background(Color(uiColor: .secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 20, style: .continuous))
                    .overlay(RoundedRectangle(cornerRadius: 20, style: .continuous).strokeBorder(Color(uiColor: .separator), lineWidth: 0.5))
                if model.writing != nil {
                    Button { model.stop() } label: { Image(systemName: "stop.circle.fill").font(.system(size: 34)) }.accessibilityLabel("Stop")
                } else {
                    Button { typing = false; model.send() } label: { Image(systemName: "arrow.up.circle.fill").font(.system(size: 34)) }
                        .disabled(model.input.isBlank || model.opening)
                        .accessibilityLabel("Send")
                }
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
    }

    private func attachedCard(_ doc: Attached) -> some View {
        HStack(spacing: 12) {
            Button { onShow(doc) } label: {
                HStack(spacing: 12) {
                    IconBadge(symbol: doc.isPictures ? "photo" : doc.isPdf ? "doc.richtext" : "doc.text", size: 34)
                    Text(doc.title).font(.subheadline.weight(.medium)).lineLimit(1).truncationMode(.middle)
                    Spacer(minLength: 0)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityHint("Shows it")
            Button { model.removeAttached() } label: { Image(systemName: "xmark.circle.fill").font(.title3).foregroundStyle(.secondary) }
                .buttonStyle(.plain)
                .accessibilityLabel("Remove the document")
        }
        .padding(10)
        .background(Color.card, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
    }
}

/// What the user asked, on the right.
private struct AskQuestion: View {
    var turn: Turn
    var onShow: (Attached) -> Void

    var body: some View {
        VStack(alignment: .trailing, spacing: 6) {
            if let doc = turn.attached {
                Button { onShow(doc) } label: {
                    Label(doc.title, systemImage: doc.isPictures ? "photo" : "doc").font(.footnote.weight(.medium)).lineLimit(1).truncationMode(.middle)
                        .padding(.horizontal, 12).padding(.vertical, 8).background(Color.card, in: Capsule())
                }
                .buttonStyle(.plain)
            }
            Text(turn.shown).textSelection(.enabled)
                .padding(.horizontal, 14).padding(.vertical, 10)
                .background(Color.brand.opacity(0.14), in: RoundedRectangle(cornerRadius: 18, style: .continuous))
        }
        .frame(maxWidth: .infinity, alignment: .trailing)
        .padding(.leading, 40)
    }
}

/// An answer and what can be done with it.
private struct AskAnswer: View {
    @ObservedObject var model: AskModel
    @EnvironmentObject private var nav: Navigator
    var index: Int
    var turn: Turn
    @State private var copied = false

    private var isLast: Bool { index == model.turns.count - 1 && model.writing == nil }
    private var isFirst: Bool { model.turns.firstIndex { !$0.fromUser } == index }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            MarkdownText(text: turn.text)
            if turn.cutOff && isLast { Button("Go on") { model.goOn() }.secondaryActionStyle() }
            HStack(spacing: 18) {
                Button {
                    UIPasteboard.general.string = Markdown.plain(turn.text)
                    copied = true
                } label: { Label(copied ? "Copied" : "Copy", systemImage: copied ? "checkmark" : "doc.on.doc") }
                ShareLink(item: Markdown.plain(turn.text)) { Label("Share", systemImage: "square.and.arrow.up") }
                if let id = turn.word, let word = Library.shared[id], !Library.shared.tree.isBinned(word) {
                    Button { nav.open(.doc(id)) } label: { Label("Open Word file", systemImage: "doc.text") }
                } else if model.suitsWord(index) {
                    Button { model.saveWord(index) } label: { Label("Save as Word", systemImage: "doc.badge.plus") }
                }
            }
            .font(.footnote.weight(.semibold))
            .buttonStyle(.borderless)
            if isFirst, let doc = model.document {
                let tools = model.tools(doc)
                if !tools.isEmpty {
                    Flow(spacing: 8) { ForEach(tools) { tool in Chip(title: tool.title, on: false) { if let file = model.file(doc, for: tool) { nav.open(tool, [file]) } } } }
                }
            }
        }
        .task(id: copied) {
            guard copied else { return }
            try? await Task.sleep(for: .seconds(2))
            copied = false
        }
    }
}

// MARK: - Text and layout

/// An answer of the AI: headings, lists, bold words, code and tables.
struct MarkdownText: View {
    var text: String

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            ForEach(Array(Markdown.parse(text).enumerated()), id: \.offset) { _, block in
                switch block {
                case .line(let line): row(line)
                case .table(let rows, let head): table(rows, head)
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .textSelection(.enabled)
    }

    @ViewBuilder
    private func row(_ line: MarkLine) -> some View {
        let words = Self.styled(line.runs)
        let font: Font = line.level == 1 ? .title3.weight(.bold) : line.level == 2 ? .headline : line.level > 2 ? .subheadline.weight(.bold) : .body
        HStack(alignment: .firstTextBaseline, spacing: 8) {
            if let bullet = line.bullet { Text(bullet).font(font).foregroundStyle(.secondary) }
            Text(words).font(font)
        }
        .padding(.leading, CGFloat(line.indent) * 18)
        .padding(.top, line.level > 0 ? 6 : 0)
        // Leading is the right edge where the writing begins there.
        .frame(maxWidth: .infinity, alignment: .leading)
        .environment(\.layoutDirection, line.runs.words.isRightToLeft ? .rightToLeft : .leftToRight)
    }

    private func table(_ rows: [[[MarkRun]]], _ head: Bool) -> some View {
        ScrollView(.horizontal, showsIndicators: false) {
            Grid(alignment: .topLeading, horizontalSpacing: 14, verticalSpacing: 0) {
                ForEach(Array(rows.enumerated()), id: \.offset) { r, row in
                    GridRow {
                        ForEach(Array(row.enumerated()), id: \.offset) { _, cell in
                            Text(Self.styled(cell)).font(.subheadline.weight(head && r == 0 ? .semibold : .regular)).frame(maxWidth: 220, alignment: .leading).padding(.vertical, 7)
                        }
                    }
                    if r < rows.count - 1 { Divider() }
                }
            }
            .padding(.horizontal, 12)
            .background(Color.card, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        }
    }

    private static let links = try? NSDataDetector(types: NSTextCheckingResult.CheckingType.link.rawValue)

    /// A web address in it opens with a tap.
    static func styled(_ runs: [MarkRun]) -> AttributedString {
        var text = runs.reduce(into: AttributedString()) { all, run in
            var part = AttributedString(run.text)
            var how: InlinePresentationIntent = []
            if run.bold { how.insert(.stronglyEmphasized) }
            if run.italic { how.insert(.emphasized) }
            if run.code { how.insert(.code) }
            if !how.isEmpty { part.inlinePresentationIntent = how }
            all += part
        }
        let words = runs.map(\.text).joined()
        if words.contains("http") || words.contains("www."), let links {
            for found in links.matches(in: words, range: NSRange(words.startIndex..., in: words)) {
                if let url = found.url, ["http", "https"].contains(url.scheme?.lowercased()), let place = Range(found.range, in: text) { text[place].link = url }
            }
        }
        return text
    }
}

/// Views one after the other, going on in the next line where one is full.
struct Flow: SwiftUI.Layout {
    var spacing: CGFloat = 8

    private func places(_ width: CGFloat, _ views: Subviews) -> (spots: [CGPoint], size: CGSize) {
        var spots: [CGPoint] = [], x: CGFloat = 0, y: CGFloat = 0, high: CGFloat = 0, wide: CGFloat = 0
        for view in views {
            let size = view.sizeThatFits(ProposedViewSize(width: width, height: nil))
            if x > 0 && x + size.width > width {
                x = 0
                y += high + spacing
                high = 0
            }
            spots.append(CGPoint(x: x, y: y))
            x += size.width + spacing
            high = max(high, size.height)
            wide = max(wide, x - spacing)
        }
        return (spots, CGSize(width: wide, height: y + high))
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize { places(proposal.width ?? .infinity, subviews).size }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        for (view, spot) in zip(subviews, places(bounds.width, subviews).spots) {
            view.place(at: CGPoint(x: bounds.minX + spot.x, y: bounds.minY + spot.y), proposal: ProposedViewSize(width: bounds.width, height: nil))
        }
    }
}
