import SwiftUI

/// Translate: a document, a language, then the translation and the original to read, correct and keep.
struct TranslateView: View {
    @State private var start: ToolStart
    @ObservedObject private var model = TranslateModel.shared
    @EnvironmentObject private var nav: Navigator
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    @State private var begun = false
    /// It was opened with a document: without a text in it, Back goes there.
    @State private var hadFiles = false
    @State private var password = ""
    @State private var showSaved = false
    @State private var saved: [Doc] = []
    /// The screens that were open with this one on top.
    @State private var path: [Route] = []

    init(start: ToolStart) { _start = State(initialValue: start) }

    var body: some View {
        Group {
            if let work = model.work { TranslateProgress(work: work) { model.cancel() } } else if let desk = model.desk {
                switch desk.step {
                case .languages: TranslateLanguageList(model: model, desk: desk)
                case .part: TranslateParts(model: model, desk: desk)
                case .result: TranslateResult(model: model, desk: desk, onSaved: show)
                }
            } else if model.busy || model.locked != nil {
                ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity).navigationTitle("Translate")
            } else {
                ToolStartView(tool: .translate, title: "Translate", message: "The AI translates a PDF, a Word, PowerPoint or text file, or photos of paper.", many: true) { model.open($0) }
                    .toolbar {
                        if !saved.isEmpty { ToolbarItem(placement: .primaryAction) { Button { showSaved = true } label: { Label("Saved translations", systemImage: "clock.arrow.circlepath") } } }
                    }
            }
        }
        .background(Color.page)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.hidden, for: .tabBar)
        .navigationBarBackButtonHidden(model.holdsBack)
        .toolbar {
            if model.holdsBack { ToolbarItem(placement: .cancellationAction) { Button { model.back() } label: { Image(systemName: "chevron.backward") }.tint(.primary).accessibilityLabel("Back") } }
        }
        .modifier(TranslateQuestions(model: model) { leave() })
        .alert("That didn't work", isPresented: Binding(get: { model.message != nil && model.work == nil }, set: { if !$0 { model.message = nil } })) {
            Button("OK", role: .cancel) {}
        } message: { Text(model.message ?? "") }
        .alert("Nothing to translate", isPresented: $model.noText) {
            if canRead { Button("Let the AI read it") { model.readWithAI() } }
            Button("Close", role: .cancel) { if model.desk?.language == nil, model.desk?.hasPhotos != true { leave(orStart: !hadFiles) } }
        } message: {
            Text(canRead ? "The iPhone found no text here. The AI can also read handwriting and other scripts, from pictures of the pages." : "There are no words in this document.")
        }
        .alert(model.wrongPassword ? "Wrong password" : "Enter password", isPresented: Binding(get: { model.locked != nil && !model.busy }, set: { _ in }), presenting: model.locked) { _ in
            SecureField("Password", text: $password)
            Button("Open") {
                let typed = password
                password = ""
                // After the alert has gone: a wrong password shows it again.
                Task { model.unlock(typed) }
            }
            Button("Cancel", role: .cancel) {
                password = ""
                model.skipLocked()
            }
        } message: { Text("“\($0.name)” is locked.") }
        .sheet(isPresented: $showSaved) {
            TranslateSaved(docs: saved) { doc in
                showSaved = false
                model.open([ToolFile(doc)])
            }
            .themedPresentation()
        }
        .task(id: model.desk == nil) { saved = model.savedOnes() }
        .task {
            guard !begun else { return }
            begun = true
            hadFiles = !start.files.isEmpty
            model.enter(start.files)
            start.files = []
        }
        .onAppear { path = nav.path }
        // Left with Back, or by something that opened other screens; not when one lies on top.
        .onDisappear { if !nav.path.starts(with: path) { model.close() } }
        .onChange(of: phase) { _, now in if now != .active { model.keepDraft(now: true) } }
    }

    /// The AI could still read what the iPhone found no text in.
    private var canRead: Bool { model.desk.map { $0.aiCanRead && !$0.aiReads } == true }

    private func leave(orStart: Bool = false) {
        model.forget()
        if !orStart { dismiss() }
    }

    /// The saved translation takes the place of the tool.
    private func show(_ doc: Doc) {
        model.forget()
        if !nav.back(to: .doc(doc.id), depth: path.count) { nav.replace(with: .doc(doc.id), depth: path.count) }
    }
}

/// What to do with work that isn't saved: before the tool is left, and before another document is opened.
private struct TranslateQuestions: ViewModifier {
    @ObservedObject var model: TranslateModel
    var onLeave: () -> Void

    private var isNext: Bool { model.next != nil }
    private var loss: TranslateLoss? { (model.leaving || isNext) && !model.busy ? model.desk?.loss : nil }

    private func asks(_ what: TranslateLoss) -> Binding<Bool> {
        Binding(get: { loss == what }, set: { if !$0 { model.leaving = false } })
    }

    func body(content: Content) -> some View {
        content
            .alert(isNext ? "Save the last translation?" : "Save changes?", isPresented: asks(.translation)) {
                if model.replaceable != nil { Button("Replace the saved one") { model.save(replacing: true) { _ in onLeave() } } }
                Button(model.desk?.reopened == true ? "Save as another file" : "Save in My files") { model.save { _ in onLeave() } }
                Button(isNext ? "Open without saving" : "Leave without saving", role: .destructive, action: drop)
                Button("Cancel", role: .cancel, action: stay)
            } message: { Text(unsaved) }
            .alert("Keep the photos?", isPresented: asks(.photos)) {
                Button("Keep in My files") { model.keepPhotos(then: onLeave) }
                Button("Don't keep them", role: .destructive, action: drop)
                Button("Cancel", role: .cancel, action: stay)
            } message: { Text("Photos you have taken here are nowhere else. They are gone when \(isNext ? "the other document opens" : "you leave").") }
            .alert("Finish the translation into \(model.desk?.attempt?.to.name ?? "")?", isPresented: asks(.attempt)) {
                Button("Finish it") { model.finishAttempt() }
                Button("Drop it", role: .destructive, action: drop)
                Button("Cancel", role: .cancel, action: stay)
            } message: { Text("Part of it is done. That part is gone when \(isNext ? "the other document opens" : "you leave").") }
    }

    private var unsaved: String {
        guard let desk = model.desk else { return "" }
        let photos = desk.hasPhotos ? " Photos you have taken here are gone too." : ""
        if desk.reopened { return "“\(model.replaceable?.name ?? desk.shown.title)” has changes that aren't saved." }
        return "“\(desk.shown.title)” isn't saved yet.\(isNext ? " Without saving, it is gone when the other document opens." : "")\(photos)"
    }

    private func drop() { if isNext { model.openNext() } else { onLeave() } }

    private func stay() {
        model.leaving = false
        model.dropNext()
    }
}

/// The translations in My files.
private struct TranslateSaved: View {
    var docs: [Doc]
    var onOpen: (Doc) -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List(docs) { doc in
                Button { onOpen(doc) } label: {
                    HStack(spacing: 12) {
                        DocThumbnail(doc: doc, width: 36)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(doc.name).foregroundStyle(Color.primary)
                            Text(doc.changed.formatted(date: .abbreviated, time: .omitted)).font(.footnote).foregroundStyle(Color.secondary)
                        }
                    }
                }
            }
            .navigationTitle("Saved translations")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
        }
        .presentationDetents([.medium, .large])
    }
}

private struct TranslateProgress: View {
    var work: TranslateWork
    var onCancel: () -> Void

    var body: some View {
        VStack(spacing: 16) {
            Text("\(work.title)…").font(.headline).multilineTextAlignment(.center)
            ProgressView(value: work.done).accessibilityLabel(work.title)
            Text("\(Int(work.done * 100)) %\(work.detail.isEmpty ? "" : " · \(work.detail)")").font(.subheadline).monospacedDigit().foregroundStyle(.secondary)
            Button("Cancel", action: onCancel).secondaryActionStyle().controlSize(.large)
        }
        .padding(32)
        .frame(maxWidth: 480)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .navigationTitle("Translate")
    }
}

// MARK: - The language

private struct TranslateLanguageList: View {
    @ObservedObject var model: TranslateModel
    var desk: TranslateDesk
    @State private var search = ""
    @State private var sure = false

    var body: some View {
        List {
            if search.trimmingCharacters(in: .whitespaces).isEmpty {
                Section {
                    if desk.aiCanRead {
                        Toggle(isOn: Binding(get: { desk.aiReads }, set: { model.desk?.aiReads = $0 })) {
                            VStack(alignment: .leading, spacing: 2) {
                                Text("Handwriting or another script")
                                Text("The AI reads the pages itself. Pictures of them are sent to it.").font(.footnote).foregroundStyle(.secondary)
                            }
                        }
                    }
                } footer: { Text("The text is sent to Anthropic, the company behind the AI, which may keep it for 30 days. The AI can make mistakes.") }
                // Each language stands in one place only.
                if !model.recent.isEmpty { Section("Used last") { rows(model.recent) } }
                Section("Popular") { rows(TranslateLanguages.popular.filter { !model.recent.contains($0) }) }
                Section("Other languages") { rows(TranslateLanguages.others.filter { !model.recent.contains($0) }) }
            } else {
                rows(TranslateLanguages.find(search))
            }
        }
        .overlay { if !search.isEmpty, TranslateLanguages.find(search).isEmpty { EmptyStateView(symbol: "magnifyingglass", title: "Nothing found", message: "No language with this name.") } }
        .searchable(text: $search, placement: .navigationBarDrawer(displayMode: .always), prompt: "Search languages")
        .navigationTitle("Translate into")
        .bottomBar {
            TranslateBar(title: desk.chosen?.name ?? "Choose a language", detail: desk.shown.name) {
                Button("Translate") { if desk.replacesEdits { sure = true } else { go() } }
                    .primaryActionStyle()
                    .disabled(!desk.canTranslate || model.busy)
            }
        }
        .replacesEdits($sure, go)
    }

    private func go() { if let to = desk.chosen { model.translate(to) } }

    private func rows(_ languages: [TranslateLanguage]) -> some View {
        ForEach(languages) { language in
            Button { model.desk?.chosen = language } label: {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(language.own).foregroundStyle(Color.primary)
                        if language.own != language.name { Text(language.name).font(.footnote).foregroundStyle(Color.secondary) }
                    }
                    Spacer(minLength: 0)
                    if language == desk.chosen { Image(systemName: "checkmark").foregroundStyle(Color.brand) }
                }
                .contentShape(Rectangle())
            }
            .accessibilityAddTraits(language == desk.chosen ? .isSelected : [])
        }
    }
}

private extension View {
    func replacesEdits(_ asks: Binding<Bool>, _ go: @escaping () -> Void) -> some View {
        alert("Replace your changes?", isPresented: asks) {
            Button("Translate", action: go)
            Button("Cancel", role: .cancel) {}
        } message: { Text("What you changed by hand is replaced by the new translation.") }
    }
}

/// The line at the bottom: what it is about, and what can be done.
private struct TranslateBar<Actions: View>: View {
    var title: String
    var detail: String?
    @ViewBuilder var actions: Actions

    var body: some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 1) {
                Text(title).font(.subheadline.weight(.semibold)).lineLimit(2)
                if let detail { Text(detail).font(.footnote).foregroundStyle(.secondary).lineLimit(1).truncationMode(.middle) }
            }
            Spacer(minLength: 0)
            actions
        }
        .controlSize(.large)
        // Larger would leave no room for the words beside the buttons.
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
    }
}

// MARK: - Too long for once

private struct TranslateParts: View {
    @ObservedObject var model: TranslateModel
    var desk: TranslateDesk
    @State private var asksSource = false
    @State private var source: PickSource?

    private func unit(_ n: Int) -> String { "\(n.formatted()) \(desk.aiReads ? "page" : "character")\(n == 1 ? "" : "s")" }

    var body: some View {
        let parts = desk.parts, paged = parts.first?.page != parts.last?.page
        List {
            Section {
                Text("This document is too long to translate at once. Choose up to \(unit(desk.most)), or another file.")
                Button("Choose another file") { asksSource = true }
            }
            Section {
                ForEach(parts.indices, id: \.self) { i in
                    Button { model.desk?.choosePart(i) } label: {
                        HStack(spacing: 12) {
                            VStack(alignment: .leading, spacing: 2) {
                                if paged { Text("Page \(parts[i].page + 1)").font(.footnote).foregroundStyle(Color.secondary) }
                                if !parts[i].picture { Text(words(parts[i])).foregroundStyle(Color.primary).lineLimit(2) }
                            }
                            Spacer(minLength: 0)
                            Image(systemName: desk.part.contains(i) ? "checkmark.circle.fill" : "circle").foregroundStyle(desk.part.contains(i) ? Color.brand : Color.secondary)
                        }
                        .frame(minHeight: 32)
                        .contentShape(Rectangle())
                    }
                    .accessibilityAddTraits(desk.part.contains(i) ? .isSelected : [])
                }
            }
        }
        .navigationTitle("Choose a part")
        .toolbar { ToolbarItem(placement: .primaryAction) { Button("Clear") { model.desk?.clearPart() }.disabled(desk.part.isEmpty) } }
        .bottomBar {
            TranslateBar(title: unit(desk.partSize), detail: desk.partSize > desk.most ? "Too much: choose less" : "Of up to \(desk.most.formatted())") {
                Button("Translate") { model.translatePart() }.primaryActionStyle().disabled(!desk.partFits)
            }
        }
        .confirmationDialog("Choose another file", isPresented: $asksSource) {
            Button("My files") { source = .library }
            Button("Files app") { source = .files }
            Button("Photos") { source = .photos }
            if ScanSession.cameraAvailable { Button("Camera") { source = .camera } }
        }
        .picksFiles($source, kinds: Tool.translate.takes, many: true) { model.openInstead($0) }
    }

    private func words(_ p: TranslatePiece) -> String {
        let words = p.text.prefix(160).split(whereSeparator: \.isWhitespace).joined(separator: " ")
        return words.isEmpty ? "No text" : words
    }
}

// MARK: - The two texts

private struct TranslateResult: View {
    @ObservedObject var model: TranslateModel
    var desk: TranslateDesk
    /// It is in My files.
    var onSaved: (Doc) -> Void
    @EnvironmentObject private var nav: Navigator
    @EnvironmentObject private var state: AppState
    @State private var original = DemoMode.screen == "tool-translate-original"
    /// The part at the top: both sides stay at the same place.
    @State private var place: Int?
    @State private var editing: Int?
    @State private var sure = false
    @State private var copied = false
    @State private var sharing: MadeFiles?
    @State private var saving: MadeFiles?
    /// Called when that is done.
    @State private var savedElsewhere: () -> Void = {}

    var body: some View {
        let pieces = desk.shown.pieces, paged = desk.shown.isPaged
        VStack(spacing: 0) {
            Picker("Text", selection: $original) {
                Text("Translation").tag(false)
                Text("Original").tag(true)
            }
            .pickerStyle(.segmented)
            .padding(.horizontal, 16)
            .padding(.vertical, 8)
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    options
                    unfinished
                    LazyVStack(alignment: .leading, spacing: 8) {
                        ForEach(pieces.indices, id: \.self) { i in
                            VStack(alignment: .leading, spacing: 4) {
                                if paged, i == 0 || pieces[i - 1].page != pieces[i].page {
                                    Text("Page \(pieces[i].page + 1)").font(.footnote.weight(.semibold)).foregroundStyle(.secondary).padding(.top, i == 0 ? 0 : 12).accessibilityAddTraits(.isHeader)
                                }
                                piece(i)
                            }
                        }
                    }
                    .scrollTargetLayout()
                }
                .padding(16)
                .frame(maxWidth: 712)
                .frame(maxWidth: .infinity)
            }
            .scrollPosition(id: $place, anchor: .top)
        }
        .navigationTitle(desk.shown.name ?? "Translate")
        .toolbar {
            ToolbarItemGroup(placement: .primaryAction) {
                Button {
                    UIPasteboard.general.string = desk.shown.text(original: original)
                    copied = true
                } label: { Label(copied ? "Copied" : "Copy", systemImage: copied ? "checkmark" : "doc.on.doc") }
                Button { model.listen(original: original) { nav.open(.listen, [$0]) } } label: { Label("Read aloud", systemImage: Tool.listen.symbol) }.disabled(model.busy)
            }
        }
        .bottomBar { bar }
        .task(id: copied) {
            guard copied else { return }
            try? await Task.sleep(for: .seconds(2))
            copied = false
        }
        .task {
            guard DemoMode.screen == "tool-translate-edit", (try? await Task.sleep(for: .seconds(1))) != nil else { return }
            editing = 0
        }
        .replacesEdits($sure) { again() }
        .sheet(item: Binding(get: { editing.map(TranslateEditing.init) }, set: { editing = $0?.id })) { TranslateEditor(model: model, i: $0.id, original: original).themedPresentation() }
        .sheet(item: $sharing) { ScanShareSheet(items: $0.urls).ignoresSafeArea().presentationDetents([.medium, .large]) }
        .sheet(item: $saving) { FileSaver(files: $0.urls, onSaved: savedElsewhere).ignoresSafeArea() }
    }

    private func piece(_ i: Int) -> some View {
        let p = desk.shown.pieces[i]
        let text = original ? p.text : p.translation ?? "", waits = original ? p.picture : p.translation == nil
        let rtl = text.isEmpty ? false : original ? text.isRightToLeft : desk.language?.isRightToLeft == true
        return Button { editing = i } label: {
            Text(text.isEmpty ? waits ? "Not \(original ? "read" : "translated") yet" : "No text" : text)
                .foregroundStyle(text.isEmpty ? Color.secondary : Color.primary)
                .multilineTextAlignment(.leading)
                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                .contentShape(Rectangle())
                .environment(\.layoutDirection, rtl ? .rightToLeft : .leftToRight)
        }
        .buttonStyle(.plain)
        // A page that the AI has still to read has no text to correct.
        .disabled(p.picture || model.busy)
        .accessibilityHint("Opens it to correct it.")
    }

    private var options: some View {
        Flow(spacing: 8) {
            Button { model.desk?.chooseLanguage() } label: { Label(desk.language?.name ?? "", systemImage: "character.bubble") }.accessibilityHint("Changes the language.")
            Menu {
                Picker("File type", selection: Binding(get: { desk.format }, set: { model.desk?.format = $0 })) { ForEach(TranslateFormat.allCases) { Text($0.label).tag($0) } }
            } label: { Label("As \(desk.format == .text ? "text" : desk.format.label)", systemImage: "doc") }
                .accessibilityHint("Changes the type of the file that is saved, shared or printed.")
        }
        .secondaryActionStyle()
        .disabled(model.busy)
    }

    /// Says when the translation doesn't fit the original, or not all of it, with a way to mend that.
    @ViewBuilder
    private var unfinished: some View {
        if desk.missing + desk.outdated > 0 {
            Card {
                VStack(alignment: .leading, spacing: 10) {
                    Text(desk.missing > 0 ? "Not all of it is translated yet." : "The original was changed.").font(.subheadline)
                    Button(desk.missing > 0 ? "Translate the rest" : "Translate again") { if replaces { sure = true } else { again() } }.secondaryActionStyle().disabled(model.busy)
                }
                .padding(14)
            }
        }
    }

    /// Whether [again] would take away something the user wrote.
    private var replaces: Bool { desk.shown.pieces.contains { $0.edited && $0.isOpen } }

    private func again() {
        guard let to = desk.language else { return }
        model.desk?.asBefore()
        model.translate(to)
    }

    private var bar: some View {
        TranslateBar(title: desk.shown.title, detail: desk.isUnsaved ? "Not saved" : "Saved") {
            if model.busy {
                ProgressView()
                Button("Cancel") { model.cancel() }.secondaryActionStyle()
            } else {
                Button { model.make { file, _ in sharing = MadeFiles(urls: [file]) } } label: { Image(systemName: "square.and.arrow.up").frame(minHeight: 24) }
                    .secondaryActionStyle()
                    .accessibilityLabel("Share")
                Button { model.make { file, _ in WebText.shared.handle(file, state: state, secret: model.isSecret || Locks.shared.showsPrivate ? true : nil, made: true) } } label: { Image(systemName: "printer").frame(minHeight: 24) }
                    .secondaryActionStyle()
                    .accessibilityLabel("Print")
                Menu {
                    if let doc = model.replaceable { Button { model.save(replacing: true, then: onSaved) } label: { Label("Replace “\(doc.name)”", systemImage: "arrow.triangle.2.circlepath") } }
                    Button { model.save(then: onSaved) } label: { Label(model.replaceable == nil ? "In My files" : "In My files, as a new file", systemImage: "folder") }
                    Button {
                        model.make { file, saved in
                            savedElsewhere = saved
                            saving = MadeFiles(urls: [file])
                        }
                    } label: { Label("To the Files app", systemImage: "square.and.arrow.down") }
                } label: { Text("Save").font(.headline).frame(minWidth: 56, minHeight: 24) }
                    .primaryActionStyle()
            }
        }
    }
}

private struct TranslateEditing: Identifiable { var id: Int }

/// One part, to be corrected. What is typed counts at once.
private struct TranslateEditor: View {
    @ObservedObject var model: TranslateModel
    var i: Int
    var original: Bool
    @Environment(\.dismiss) private var dismiss
    @FocusState private var typing: Bool

    private var piece: TranslatePiece? { model.desk.flatMap { $0.shown.pieces.indices.contains(i) ? $0.shown.pieces[i] : nil } }

    var body: some View {
        let rtl = original ? piece?.text.isRightToLeft == true : model.desk?.language?.isRightToLeft == true
        NavigationStack {
            TextEditor(text: Binding(get: { (original ? piece?.text : piece?.translation) ?? "" }, set: {
                if original { model.desk?.editText(i, $0) } else { model.desk?.editTranslation(i, $0) }
                model.keepDraft()
            }))
            .focused($typing)
            .padding(.horizontal, 12)
            .environment(\.layoutDirection, rtl ? .rightToLeft : .leftToRight)
            .accessibilityLabel(original ? "Original" : "Translation")
            .navigationTitle(original ? "Original" : "Translation")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }
        .onAppear { typing = true }
    }
}
