import SwiftUI

/// What My files asks before it changes something.
enum FileQuestion {
    case newFolder(in: String?)
    case rename(Doc)
    case move([Doc], copy: Bool)
    case delete([Doc])
    case remind(Doc)

    /// Whose PINs it needs; with [inside] also those of what is in them.
    @MainActor fileprivate var needs: (docs: [Doc], inside: Bool) {
        switch self {
        case .newFolder: ([], false)
        case .rename(let doc), .remind(let doc): ([doc], false)
        case .move(let docs, _): (docs, true)
        case .delete(let docs): (FilePrefs.bin ? docs : Library.shared.tree.whole(docs), true)
        }
    }
}

extension View {
    /// Asks [question] in an alert or a sheet, and does it; [onMoved] runs once documents were moved, copied or deleted.
    func fileQuestions(_ question: Binding<FileQuestion?>, onMoved: @escaping () -> Void = {}) -> some View { modifier(FileQuestions(asked: question, onMoved: onMoved)) }
}

private struct FileQuestions: ViewModifier {
    @Binding var asked: FileQuestion?
    /// The same, once the PINs it needs are entered.
    @State private var question: FileQuestion?
    var onMoved: () -> Void
    @ObservedObject private var library = Library.shared
    @State private var name = ""
    /// Why the last name wasn't taken; the alert comes again with it.
    @State private var wrong: String?
    /// The alert's texts stay while it goes away.
    @State private var last: FileQuestion?

    private var naming: Binding<Bool> {
        Binding(get: { if case .rename = question { true } else { false } }, set: { if !$0 { question = nil } })
    }

    private var moving: Binding<Bool> {
        Binding(get: { if case .move = question { true } else { false } }, set: { if !$0 { question = nil } })
    }

    private var adding: Binding<Bool> {
        Binding(get: { if case .newFolder = question { true } else { false } }, set: { if !$0 { question = nil } })
    }

    private var reminding: Binding<Bool> {
        Binding(get: { if case .remind = question { true } else { false } }, set: { if !$0 { question = nil } })
    }

    private var isDeleting: Bool { if case .delete = question { true } else { false } }

    /// Only what can't be undone, or has a consequence, is asked about.
    private var warning: String? { if case .delete(let docs) = question ?? last { DeletedFiles.shared.warning(docs) } else { nil } }

    private var deleting: Binding<Bool> { Binding(get: { isDeleting && warning != nil }, set: { if !$0 { question = nil } }) }

    private var deleteTitle: String {
        guard case .delete(let docs) = question ?? last else { return "Delete?" }
        return docs.count == 1 ? "Delete “\(docs[0].name)”?" : "Delete \(docs.count) items?"
    }

    private func delete() {
        guard case .delete(let docs) = question ?? last else { return }
        question = nil
        DeletedFiles.shared.delete(docs)
        onMoved()
    }

    func body(content: Content) -> some View {
        content
            .onChange(of: asked != nil) { _, now in
                guard now, let new = asked else { return }
                asked = nil
                Locks.shared.ask(new.needs.docs, inside: new.needs.inside) { question = new }
            }
            .onChange(of: naming.wrappedValue) { _, now in
                guard now, let question else { return }
                last = question
                wrong = nil
                if case .rename(let doc) = question { name = doc.name }
            }
            .alert("Rename", isPresented: naming) {
                TextField("Name", text: $name)
                Button("Cancel", role: .cancel) {}
                Button("Rename", action: use)
            } message: {
                if let wrong { Text(wrong) }
            }
            .sheet(isPresented: moving) {
                if case .move(let docs, let copy) = question ?? last {
                    MoveSheet(docs: docs, copy: copy, onMoved: onMoved) { question = nil }.themedPresentation()
                }
            }
            .onChange(of: moving.wrappedValue) { _, now in if now { last = question } }
            .sheet(isPresented: adding) { if case .newFolder(let folder) = question ?? last { NewFolderSheet(folder: folder) { question = nil }.themedPresentation() } }
            .onChange(of: adding.wrappedValue) { _, now in if now { last = question } }
            .modifier(ReminderSheet(shown: reminding, question: question ?? last) { question = nil })
            .onChange(of: reminding.wrappedValue) { _, now in if now { last = question } }
            .onChange(of: isDeleting) { _, now in
                guard now else { return }
                last = question
                if warning == nil { delete() }
            }
            .background {
                Color.clear.alert(deleteTitle, isPresented: deleting) {
                    Button("Delete", role: .destructive, action: delete)
                    Button("Cancel", role: .cancel) {}
                } message: { Text(warning ?? "") }
            }
    }

    private func use() {
        let asked = last
        let tree = library.tree
        let text = name.trimmingCharacters(in: .whitespacesAndNewlines)
        let problem: String? = switch asked {
        case .rename(let doc): LibraryStore.problem(text, ext: doc.ext, isFolder: doc.isFolder, folder: doc.folder, tree: tree, except: doc.id)
        default: nil
        }
        if let problem {
            // An alert closes with every button: it is shown again, with the reason and what was typed.
            Task { @MainActor in
                try? await Task.sleep(for: .milliseconds(350))
                question = asked
                try? await Task.sleep(for: .milliseconds(20))
                name = text
                wrong = problem
            }
            return
        }
        if case .rename(let doc) = asked { library.attempt { try $0.update(doc.id) { $0.name = text; $0.used = Date() } } }
    }
}

/// The screen for a document's reminder, over the list or the document.
private struct ReminderSheet: ViewModifier {
    @Binding var shown: Bool
    var question: FileQuestion?
    var onDone: () -> Void

    func body(content: Content) -> some View {
        content.sheet(isPresented: $shown) { if case .remind(let doc) = question { ReminderView(doc: doc, onDone: onDone).themedPresentation() } }
    }
}

/// A name for a new folder: the day's, one of those offered, or one's own.
struct NewFolderSheet: View {
    var folder: String?
    var onDone: () -> Void
    @ObservedObject private var library = Library.shared
    @State private var name = ""
    @State private var locks = false
    @FocusState private var typing: Bool

    private var text: String { name.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var problem: String? { LibraryStore.problem(text, ext: "", isFolder: true, folder: folder, tree: library.tree) }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    TextField("Name", text: $name).focused($typing).submitLabel(.done).onSubmit { if problem == nil { add() } }
                    Toggle("Lock with a PIN", isOn: $locks)
                } footer: { if !text.isEmpty, let problem { Text(problem) } }
                ForEach(FolderName.offered(library.tree, folder), id: \.group) { offer in
                    Section(offer.group) {
                        ForEach(offer.names) { one in
                            Button { name = one.title } label: {
                                HStack(spacing: 12) {
                                    Image(systemName: one.symbol).foregroundStyle(Color.brand).frame(width: 26)
                                    Text(one.title)
                                    Spacer(minLength: 0)
                                    if text == one.title { Image(systemName: "checkmark").foregroundStyle(Color.brand) }
                                }
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }
            }
            .navigationTitle("New folder")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel", action: onDone) }
                ToolbarItem(placement: .confirmationAction) { Button("Add", action: add).disabled(problem != nil) }
            }
        }
        .presentationDetents([.medium, .large])
        .libraryProblems()
        .onAppear { if name.isEmpty { name = DocNames.numbered("Folder") { library.tree.isTaken($0, ext: "", isFolder: true, folder: folder) } } }
    }

    private func add() {
        guard locks else { return make(nil) }
        Task { if let lock = await Locks.shared.newLock(for: text, isFolder: true) { make(lock) } }
    }

    private func make(_ lock: ItemLock?) {
        library.attempt { try $0.addFolder(text, to: folder, icon: FolderName.symbol(for: text), lock: lock) }
        if library.problem == nil { onDone() }
    }
}

/// Chooses the folder something goes into.
struct MoveSheet: View {
    var docs: [Doc]
    var copy: Bool
    /// Once they were moved or copied; [onDone] also when nothing was.
    var onMoved: () -> Void
    var onDone: () -> Void
    @ObservedObject private var library = Library.shared
    @ObservedObject private var locks = Locks.shared
    @State private var asking: FileQuestion?

    private struct Place: Identifiable {
        var doc: Doc
        var depth: Int
        var id: String { doc.id }
    }

    /// In the Safe: its own folders first.
    private var root: String? { docs.compactMap { library.tree.root(library[$0.id] ?? $0) }.first }

    /// All folders but those that move, and what is in them; nothing of what is in a locked one, unless that is open.
    private func places(in root: String?) -> [Place] {
        let tree = library.tree, open = Locks.shared.open.pins
        let gone = Set(copy ? [] : docs.map(\.id))
        func under(_ folder: String?, _ depth: Int) -> [Place] {
            tree.children(folder).filter { $0.isFolder && !gone.contains($0.id) }.flatMap { doc -> [Place] in
                [Place(doc: doc, depth: depth)] + (doc.lock.map { open.contains($0.pin) } ?? true ? under(doc.id, depth + 1) : [])
            }
        }
        return under(root, 1)
    }

    private var title: String {
        let what = docs.count == 1 ? "“\(docs[0].name)”" : "\(docs.count) items"
        return "\(copy ? "Copy" : "Move") \(what) to"
    }

    var body: some View {
        NavigationStack {
            List {
                if let root {
                    Section {
                        row("Safe", symbol: "lock.shield", depth: 0, id: root)
                        ForEach(places(in: root)) { place($0) }
                    } header: { Text(title).textCase(nil).lineLimit(2) }
                }
                Section {
                    row("My files", symbol: "folder.fill", depth: 0, id: nil)
                    ForEach(places(in: nil)) { place($0) }
                } header: { if root == nil { Text(title).textCase(nil).lineLimit(2) } }
                if root == nil, locks.state.safeVisible {
                    Section { Button { locks.openSafe { move(to: $0) } } label: { Label("Safe", systemImage: "lock.shield") } } footer: { Text("What is in the Safe isn't in the iPhone's backup.") }
                }
                Section { Button { asking = .newFolder(in: root) } label: { Label("New folder", systemImage: "folder.badge.plus") } }
            }
            .navigationTitle(copy ? "Copy" : "Move")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel", action: onDone) } }
            .fileQuestions($asking)
        }
        .presentationDetents([.medium, .large])
        .libraryProblems()
    }

    private func move(to id: String?) {
        library.attempt { store in
            if copy { try store.copy(docs.map(\.id), to: id) } else { try store.move(docs.map(\.id), to: id) }
        }
        guard library.problem == nil else { return }
        onMoved()
        onDone()
    }

    private func place(_ one: Place) -> some View {
        row(one.doc.name, symbol: one.doc.icon ?? "folder.fill", depth: one.depth, id: one.doc.id, isLocked: one.doc.lock != nil)
    }

    private func row(_ name: String, symbol: String, depth: Int, id: String?, isLocked: Bool = false) -> some View {
        // Where everything is already, there is nothing to move.
        let here = !copy && docs.allSatisfy { $0.folder == id }
        return Button {
            // Behind a PIN only for one who knows it: they couldn't get it out again.
            Locks.shared.ask([library[id]].compactMap { $0 }, inside: false) { move(to: id) }
        } label: {
            HStack(spacing: 12) {
                Image(systemName: symbol).foregroundStyle(here ? Color.secondary : Color.brand).frame(width: 24)
                Text(name).foregroundStyle(here ? .secondary : .primary)
                if isLocked { Image(systemName: "lock.fill").font(.footnote).foregroundStyle(.secondary).accessibilityLabel("Locked") }
                Spacer(minLength: 0)
                if here { Text("Is here").font(.footnote).foregroundStyle(.secondary) }
            }
            .padding(.leading, CGFloat(depth) * 18)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(here)
    }
}

/// The tools that can work on a document, as a menu within a menu.
struct DocToolsMenu: View {
    @EnvironmentObject private var nav: Navigator
    var doc: Doc

    var body: some View {
        let tools = Tool.on(doc)
        if !tools.isEmpty {
            Menu {
                ForEach(tools) { tool in Button { nav.open(tool, [ToolFile(doc)]) } label: { Label(tool.title, systemImage: tool.symbol) } }
            } label: { Label("Tools", systemImage: "square.grid.2x2") }
        }
    }
}
