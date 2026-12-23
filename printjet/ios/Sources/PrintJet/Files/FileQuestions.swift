import SwiftUI

/// What My files asks before it changes something.
enum FileQuestion {
    case newFolder(in: String?)
    case rename(Doc)
    case move([Doc], copy: Bool)
}

extension View {
    /// Asks [question] in an alert or a sheet, and does it; [onMoved] runs once documents were moved or copied.
    func fileQuestions(_ question: Binding<FileQuestion?>, onMoved: @escaping () -> Void = {}) -> some View { modifier(FileQuestions(question: question, onMoved: onMoved)) }
}

private struct FileQuestions: ViewModifier {
    @Binding var question: FileQuestion?
    var onMoved: () -> Void
    @ObservedObject private var library = Library.shared
    @State private var name = ""
    /// Why the last name wasn't taken; the alert comes again with it.
    @State private var wrong: String?
    /// The alert's texts stay while it goes away.
    @State private var last: FileQuestion?

    private var naming: Binding<Bool> {
        Binding(get: { switch question { case .newFolder, .rename: true; default: false } }, set: { if !$0 { question = nil } })
    }

    private var moving: Binding<Bool> {
        Binding(get: { if case .move = question { true } else { false } }, set: { if !$0 { question = nil } })
    }

    private var title: String { if case .rename = question ?? last { "Rename" } else { "New folder" } }

    func body(content: Content) -> some View {
        content
            .onChange(of: naming.wrappedValue) { _, now in
                guard now, let question else { return }
                last = question
                wrong = nil
                if case .rename(let doc) = question { name = doc.name } else { name = "" }
            }
            .alert(title, isPresented: naming) {
                TextField("Name", text: $name)
                Button("Cancel", role: .cancel) {}
                Button(title == "Rename" ? "Rename" : "Add", action: use)
            } message: {
                if let wrong { Text(wrong) }
            }
            .sheet(isPresented: moving) {
                if case .move(let docs, let copy) = question ?? last {
                    MoveSheet(docs: docs, copy: copy, onMoved: onMoved) { question = nil }.themedPresentation()
                }
            }
            .onChange(of: moving.wrappedValue) { _, now in if now { last = question } }
    }

    private func use() {
        let asked = last
        let tree = library.tree
        let text = name.trimmingCharacters(in: .whitespacesAndNewlines)
        let problem: String? = switch asked {
        case .rename(let doc): LibraryStore.problem(text, ext: doc.ext, isFolder: doc.isFolder, folder: doc.folder, tree: tree, except: doc.id)
        case .newFolder(let folder): LibraryStore.problem(text, ext: "", isFolder: true, folder: folder, tree: tree)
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
        switch asked {
        case .rename(let doc): library.attempt { try $0.update(doc.id) { $0.name = text; $0.used = Date() } }
        case .newFolder(let folder): library.attempt { try $0.addFolder(text, to: folder) }
        default: break
        }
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
    @State private var asking: FileQuestion?

    private struct Place: Identifiable {
        var doc: Doc
        var depth: Int
        var id: String { doc.id }
    }

    /// All folders but those that move, and what is in them.
    private var places: [Place] {
        let tree = library.tree
        let gone = Set(copy ? [] : docs.map(\.id))
        func under(_ folder: String?, _ depth: Int) -> [Place] {
            tree.children(folder).filter { $0.isFolder && $0.lock == nil && !gone.contains($0.id) }.flatMap { [Place(doc: $0, depth: depth)] + under($0.id, depth + 1) }
        }
        return under(nil, 1)
    }

    private var title: String {
        let what = docs.count == 1 ? "“\(docs[0].name)”" : "\(docs.count) items"
        return "\(copy ? "Copy" : "Move") \(what) to"
    }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    row("My files", symbol: "folder.fill", depth: 0, id: nil)
                    ForEach(places) { row($0.doc.name, symbol: $0.doc.icon ?? "folder.fill", depth: $0.depth, id: $0.doc.id) }
                } header: {
                    Text(title).textCase(nil).lineLimit(2)
                }
                Section { Button { asking = .newFolder(in: nil) } label: { Label("New folder", systemImage: "folder.badge.plus") } }
            }
            .navigationTitle(copy ? "Copy" : "Move")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel", action: onDone) } }
            .fileQuestions($asking)
        }
        .presentationDetents([.medium, .large])
        .libraryProblems()
    }

    private func row(_ name: String, symbol: String, depth: Int, id: String?) -> some View {
        // Where everything is already, there is nothing to move.
        let here = !copy && docs.allSatisfy { $0.folder == id }
        return Button {
            library.attempt { store in
                if copy { try store.copy(docs.map(\.id), to: id) } else { try store.move(docs.map(\.id), to: id) }
            }
            guard library.problem == nil else { return }
            onMoved()
            onDone()
        } label: {
            HStack(spacing: 12) {
                Image(systemName: symbol).foregroundStyle(here ? Color.secondary : Color.brand).frame(width: 24)
                Text(name).foregroundStyle(here ? .secondary : .primary)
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

/// Print, for the kinds PrintJet can put on paper.
struct DocPrintButton: View {
    @EnvironmentObject private var state: AppState
    var doc: Doc

    /// By the same rules as WebText.handle, which opens it: a web page or an RTF is a text too, but can't be printed yet.
    private var canPrint: Bool {
        let file = Library.shared.file(of: doc)
        return switch doc.kind {
        case .pdf, .picture: true
        case .word: doc.ext.lowercased() != "doc" && WordImport.isWord(file)
        case .text: WebText.isPlainText(file)
        default: false
        }
    }

    var body: some View {
        if canPrint {
            Button {
                Library.shared.opened(doc)
                WebText.shared.handle(Library.shared.file(of: doc), state: state)
            } label: { Label("Print", systemImage: "printer") }
        }
    }
}

/// The tools that can work on a document, as a menu within a menu.
struct DocToolsMenu: View {
    @EnvironmentObject private var nav: Navigator
    var doc: Doc

    var body: some View {
        let tools = Tool.on([doc.kind])
        if !tools.isEmpty {
            Menu {
                ForEach(tools) { tool in Button { nav.open(tool, [ToolFile(doc)]) } label: { Label(tool.title, systemImage: tool.symbol) } }
            } label: { Label("Tools", systemImage: "square.grid.2x2") }
        }
    }
}
