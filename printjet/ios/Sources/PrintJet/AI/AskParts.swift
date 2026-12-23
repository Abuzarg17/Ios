import SwiftUI

/// The chats that were kept: all, or those about the open document.
struct AskHistory: View {
    @ObservedObject var model: AskModel
    @Environment(\.dismiss) private var dismiss
    @State private var onlyThis = false
    @State private var deletingAll = false
    @State private var deleting: SavedChat?
    /// A chat to open, once the user has agreed to leave the one that is open.
    @State private var opening: SavedChat?

    private func open(_ chat: SavedChat) {
        dismiss()
        model.openSaved(chat)
    }

    var body: some View {
        let about = model.aboutThis
        let chats = onlyThis ? about : model.history
        // The open one stays.
        let old = chats.filter { $0.dir != model.chat }
        NavigationStack {
            List {
                if !about.isEmpty && about.count < model.history.count {
                    Picker("Chats", selection: $onlyThis) {
                        Text("All chats").tag(false)
                        Text("This document").tag(true)
                    }
                    .pickerStyle(.segmented)
                    .listRowBackground(Color.clear)
                    .listRowInsets(EdgeInsets())
                }
                ForEach(chats) { chat in
                    Button {
                        if chat.dir != model.chat && model.whyStay != nil { opening = chat } else { open(chat) }
                    } label: {
                        VStack(alignment: .leading, spacing: 3) {
                            HStack {
                                Text(chat.title).font(.body.weight(.medium)).lineLimit(1)
                                Spacer(minLength: 8)
                                if chat.dir == model.chat { Text("Open").font(.footnote).foregroundStyle(Color.brand) }
                            }
                            if !chat.question.isEmpty { Text(chat.question).font(.subheadline).foregroundStyle(.secondary).lineLimit(2) }
                            Text(chat.time.formatted(.relative(presentation: .named))).font(.footnote).foregroundStyle(.secondary)
                        }
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .swipeActions { if chat.dir != model.chat { Button { deleting = chat } label: { Label("Delete", systemImage: "trash") }.tint(.red) } }
                }
            }
            .overlay { if chats.isEmpty { EmptyStateView(symbol: "bubble.left.and.bubble.right", title: "No chats yet", message: "A chat is kept here once it has an answer.") } }
            .navigationTitle("Your chats")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Delete all", role: .destructive) { deletingAll = true }.disabled(old.isEmpty) }
                ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
            }
            .alert("Delete \(old.count == 1 ? "this chat" : "these \(old.count) chats")?", isPresented: $deletingAll) {
                Button("Delete", role: .destructive) { model.delete(old) }
                Button("Cancel", role: .cancel) {}
            } message: { Text(Self.gone) }
            .alert("Delete “\(deleting?.title ?? "")”?", isPresented: Binding(get: { deleting != nil }, set: { if !$0 { deleting = nil } }), presenting: deleting) { chat in
                Button("Delete", role: .destructive) { model.delete([chat]) }
                Button("Cancel", role: .cancel) {}
            } message: { _ in Text(Self.gone) }
            .alert("Leave the open chat?", isPresented: Binding(get: { opening != nil }, set: { if !$0 { opening = nil } }), presenting: opening) { chat in
                Button("Leave", role: .destructive) { open(chat) }
                Button("Stay", role: .cancel) {}
            } message: { _ in Text(model.whyStay ?? "") }
        }
    }

    private static let gone = "The chat's copies of your documents go too. Your own files stay. This can't be undone."
}

/// The language to translate into: one to type, or a tap on one of the usual.
struct AskLanguage: View {
    var onPick: (AskRequest) -> Void
    @State private var language = AskTask.phoneLanguage

    private static let usual = ["English", "Hindi", "Urdu", "Arabic", "Kannada", "Spanish", "French", "German", "Russian", "Chinese"]

    private func pick(_ language: String) {
        let name = language.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty else { return }
        var request = AskTask.translate.request(language: name)
        request.title += " into \(name)"
        onPick(request)
    }

    var body: some View {
        List {
            Section {
                HStack(spacing: 12) {
                    TextField("Language", text: $language).submitLabel(.go).onSubmit { pick(language) }
                    Button("Translate") { pick(language) }.font(.body.weight(.semibold)).buttonStyle(.borderless).disabled(language.isBlank)
                }
            }
            Section { ForEach(Self.usual, id: \.self) { name in Button(name) { pick(name) }.foregroundStyle(.primary) } }
        }
        .navigationTitle("Translate into")
        .navigationBarTitleDisplayMode(.inline)
    }
}

/// The document of a chat, to look at: its pages, or its text.
struct AttachedView: View {
    var doc: Attached
    @ObservedObject var model: AskModel
    @Environment(\.dismiss) private var dismiss
    @State private var page = 0

    var body: some View {
        NavigationStack {
            Group {
                if doc.isPdf {
                    PDFReader(file: doc.files[0].file, page: $page).ignoresSafeArea(edges: .bottom)
                } else if doc.isPictures {
                    TabView {
                        ForEach(doc.files, id: \.file) { a in QuickLookReader(file: a.file) }
                    }
                    .tabViewStyle(.page(indexDisplayMode: doc.files.count > 1 ? .always : .never))
                } else if let known = model.inLibrary(doc), doc.part == nil {
                    QuickLookReader(file: Library.shared.file(of: known)).ignoresSafeArea(edges: .bottom)
                } else {
                    ScrollView { Text((try? String(contentsOf: doc.files[0].file, encoding: .utf8)) ?? "").textSelection(.enabled).frame(maxWidth: .infinity, alignment: .leading).padding(16) }
                }
            }
            .navigationTitle(doc.title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }
    }
}

/// Chooses a part of a document that is too long for the AI: some pages, or a piece of its text.
struct AskPart: View {
    @ObservedObject var model: AskModel
    @State private var byText = false
    @State private var from = 1
    @State private var to = 1
    @State private var words = ""

    private var doc: Attached? { model.cutting?.doc }

    var body: some View {
        NavigationStack {
            Form {
                if let doc {
                    let last = doc.first + max(doc.pages, 1) - 1
                    if doc.pages > 1 {
                        Picker("Part", selection: $byText) {
                            Text("Pages").tag(false)
                            Text("Text").tag(true)
                        }
                        .pickerStyle(.segmented)
                        .listRowBackground(Color.clear)
                        .listRowInsets(EdgeInsets())
                    }
                    if doc.pages > 1 && !byText {
                        Section {
                            Picker("From page", selection: $from) { ForEach(doc.first...last, id: \.self) { Text("\($0)").tag($0) } }
                            Picker("To page", selection: $to) { ForEach(from...max(from, last), id: \.self) { Text("\($0)").tag($0) } }
                        } footer: {
                            Text(model.cutting?.reason ?? "")
                        }
                    } else if let problem = model.text.problem {
                        Text(problem)
                    } else if model.text.text == nil {
                        HStack(spacing: 10) {
                            ProgressView()
                            Text(model.text.of > 1 ? "Reading page \(min(model.text.done + 1, model.text.of)) of \(model.text.of)" : "Reading the text").foregroundStyle(.secondary)
                        }
                    } else {
                        Section {
                            TextEditor(text: $words).frame(minHeight: 280)
                        } header: {
                            Text("Take out what the AI doesn't need").textCase(nil)
                        } footer: {
                            Text("\(words.count.formatted()) characters. The AI reads up to \(Claude.maxText.formatted()).")
                        }
                    }
                    if let message = model.message { Text(message).foregroundStyle(.red) }
                }
            }
            .navigationTitle("Choose a part")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { model.leaveTooBig() } }
                ToolbarItem(placement: .confirmationAction) {
                    if model.opening { ProgressView() } else {
                        Button("Use") { if textual { model.useText(words.trimmingCharacters(in: .whitespacesAndNewlines)) } else { model.usePages(from, max(from, to)) } }
                            .disabled(textual && words.isBlank)
                    }
                }
            }
            .onAppear {
                guard let doc else { return }
                from = doc.first
                // As much as the AI takes, if it said how much that is.
                let share = model.cutting?.share ?? min(1, Double(Claude.maxPages) / Double(max(doc.pages, 1)))
                to = doc.first + max(1, min(doc.pages, Int(Double(doc.pages) * share))) - 1
                if doc.pages <= 1 { model.readText(doc) }
            }
            .onChange(of: byText) { _, now in if now, model.text == ReadText(), let doc { model.readText(doc) } }
            .onChange(of: model.text.text) { _, text in words = text ?? "" }
            .onChange(of: from) { _, now in if to < now { to = now } }
        }
        .interactiveDismissDisabled(model.opening)
    }

    /// Whether the text is what is chosen from.
    private var textual: Bool { byText || (doc?.pages ?? 0) <= 1 }
}
