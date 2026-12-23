import SwiftUI

/// The Files tab: My files at its root, folders and documents on top.
struct FilesTab: View {
    @ObservedObject var nav: Navigator

    var body: some View { ToolStack(nav: nav) { FilesView(folder: nil) } }
}

/**
 My files, or one folder of it: sorted and filtered as last chosen, as a list or a grid; several
 things can be chosen at once. A tap opens, the ⋯ of a row holds the rest.
 */
struct FilesView: View {
    var folder: String?
    @EnvironmentObject private var nav: Navigator
    @EnvironmentObject private var state: AppState
    @ObservedObject private var library = Library.shared
    @AppStorage("filesSort") private var sort = DocSort.recent
    @AppStorage("filesGrid") private var grid = false
    @State private var filters: [DocFilter] = []
    @State private var choosing = false
    @State private var chosen: Set<String> = []
    @State private var asking: FileQuestion?
    @State private var source: PickSource?
    @State private var words = ""
    @State private var helping = false
    @ScaledMetric(relativeTo: .subheadline) private var tile: CGFloat = 104

    /// "Recent" lists the documents of all folders, which only makes sense at the top.
    private var order: DocSort { folder != nil && sort == .recent ? .custom : sort }

    private var rows: [Doc] {
        let tree = library.tree
        if !words.isEmpty { return DocSort.recent.of(tree.open(folder).filter { $0.name.localizedCaseInsensitiveContains(words) }) }
        if !filters.isEmpty { return order.of(tree.open(folder).filter(filters.fit)) }
        let here = tree.children(folder)
        if order == .recent { return here.filter(\.isFolder) + DocSort.recent.of(tree.open(nil).filter { !$0.isFolder }) }
        return order.of(here, items: tree.items)
    }

    var body: some View {
        let rows = rows
        // What the search or a filter hides isn't acted on, so it doesn't count.
        let count = rows.filter { chosen.contains($0.id) }.count
        Group {
            if rows.isEmpty && filters.isEmpty && words.isEmpty { empty } else { content(rows) }
        }
        .background(Color.page)
        .searchable(text: $words, prompt: folder == nil ? "Search your documents" : "Search this folder")
        .navigationTitle(choosing ? (count == 0 ? "Select" : "\(count) selected") : folder == nil ? "My files" : LibraryStore.isSafe(folder) ? "Safe" : library[folder]?.name ?? "Folder")
        .navigationBarTitleDisplayMode(folder == nil ? .large : .inline)
        .toolbar { bar(rows) }
        .bottomBarIf(choosing) { choiceBar }
        .toolbar(choosing ? .hidden : .automatic, for: .tabBar)
        .fileQuestions($asking) { endChoosing() }
        .picksFiles($source, kinds: Set(DocKind.allCases), many: true) { add($0) }
        .sheet(isPresented: $helping) { FilesFromAppsHelp().themedPresentation() }
        // A folder that was deleted elsewhere closes.
        .onChange(of: folder != nil && !LibraryStore.isSafe(folder) && library[folder] == nil) { _, gone in if gone { nav.path.removeAll { $0 == .folder(folder ?? "") } } }
    }

    // MARK: - The list

    @ViewBuilder
    private func content(_ rows: [Doc]) -> some View {
        if grid {
            ScrollView {
                VStack(spacing: 12) {
                    chips
                    if rows.contains(where: { $0.reminder?.left() != nil }) { RefusedReminders().padding(.horizontal, 4) }
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: tile), spacing: 16, alignment: .top)], spacing: 20) {
                        ForEach(rows) { doc in
                            Button { tap(doc) } label: { gridTile(doc) }.buttonStyle(.plain).contextMenu { menu(doc) }
                                .draggable(doc.id)
                                .dropDestination(for: String.self) { ids, _ in drop(ids, on: doc) }
                        }
                    }
                    nothing(rows)
                    if words.isEmpty && filters.isEmpty { safeRow; binRow } else { lockedNote }
                }
                .padding(16)
            }
        } else {
            List {
                chips.listRowInsets(EdgeInsets()).listRowBackground(Color.clear).listRowSeparator(.hidden)
                if rows.contains(where: { $0.reminder?.left() != nil }) { RefusedReminders() }
                Section {
                    ForEach(rows) { row($0) }.onMove(perform: order == .custom && filters.isEmpty && words.isEmpty && !choosing ? { move(rows, $0, $1) } : nil)
                    nothing(rows)
                }
                if words.isEmpty && filters.isEmpty { Section { safeRow; binRow } } else { lockedNote.listRowBackground(Color.clear).listRowSeparator(.hidden) }
            }
            .listStyle(.insetGrouped)
            .listSectionSpacing(12)
            .scrollContentBackground(.hidden)
        }
    }

    private func row(_ doc: Doc) -> some View {
        HStack(spacing: 14) {
            if choosing { PickMark(number: nil).overlay { if chosen.contains(doc.id) { Image(systemName: "checkmark.circle.fill").font(.title2).foregroundStyle(.white, Color.brand) } } }
            Button { tap(doc) } label: {
                HStack(spacing: 14) {
                    DocThumbnail(doc: doc)
                    DocNameAndDetail(doc: doc)
                    Spacer(minLength: 0)
                    marks(doc)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityAddTraits(chosen.contains(doc.id) ? .isSelected : [])
            if !choosing {
                Menu { menu(doc) } label: { Image(systemName: "ellipsis").frame(width: 36, height: 44).contentShape(Rectangle()) }
                    .foregroundStyle(.secondary)
                    .accessibilityLabel("Menu of \(doc.name)")
            }
        }
        .swipeActions(edge: .trailing) {
            if !choosing { Button(role: .destructive) { asking = .delete([doc]) } label: { Label("Delete", systemImage: "trash") } }
        }
        .swipeActions(edge: .leading) {
            if !choosing && !doc.isFolder { Button { library.star(doc) } label: { Label(doc.starred ? "Unstar" : "Star", systemImage: doc.starred ? "star.slash" : "star") }.tint(.orange) }
        }
        .contextMenu { if !choosing { menu(doc) } }
    }

    private func gridTile(_ doc: Doc) -> some View {
        VStack(spacing: 8) {
            DocThumbnail(doc: doc, width: tile * 0.86)
                .overlay(alignment: .topTrailing) {
                    if choosing { PickMark(number: nil).background(.background, in: Circle()).overlay { if chosen.contains(doc.id) { Image(systemName: "checkmark.circle.fill").font(.title2).foregroundStyle(.white, Color.brand) } }.padding(6) }
                }
            VStack(spacing: 1) {
                DocTitle(doc: doc).font(.subheadline.weight(.medium)).lineLimit(2).multilineTextAlignment(.center)
                HStack(spacing: 4) {
                    marks(doc)
                    Text(doc.isFolder ? DocNameAndDetail.count(library.tree.items(doc)) : doc.detail).font(.caption).foregroundStyle(.secondary)
                }
            }
        }
        .frame(maxWidth: .infinity)
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(chosen.contains(doc.id) ? .isSelected : [])
    }

    @ViewBuilder
    private func marks(_ doc: Doc) -> some View {
        if let reminder = doc.reminder { ReminderBell(reminder: reminder) }
        if doc.lock != nil { Image(systemName: "lock.fill").font(.footnote).foregroundStyle(.secondary).accessibilityLabel("Locked") }
        if doc.starred { Image(systemName: "star.fill").font(.footnote).foregroundStyle(.orange).accessibilityLabel("Starred") }
    }

    private var chips: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                Chip(title: "All", on: filters.isEmpty) { withAnimation { filters = [] } }
                ForEach(filters.chips) { f in
                    Chip(title: f.title, on: filters.contains(f)) { withAnimation { filters = filters.toggled(f) } }
                }
            }
            .padding(.vertical, 4)
        }
    }

    @ViewBuilder
    private func nothing(_ rows: [Doc]) -> some View {
        if rows.isEmpty {
            Text(words.isEmpty ? "No document fits." : "No document has this name.").font(.subheadline).foregroundStyle(.secondary)
                .frame(maxWidth: .infinity).padding(.vertical, 24)
        }
    }

    @ViewBuilder
    private var safeRow: some View { if folder == nil, !choosing { SafeRow() } }

    /// Under what was found or filtered: what may be missing there.
    @ViewBuilder
    private var lockedNote: some View {
        if library.tree.open(folder).contains(where: { $0.isFolder && $0.lock != nil }) {
            Text("What is in locked folders isn't shown here.").font(.footnote).foregroundStyle(.secondary).frame(maxWidth: .infinity)
        }
    }

    @ViewBuilder
    private var binRow: some View {
        // The Safe has a bin of its own.
        let safe = folder.flatMap { LibraryStore.isSafe($0) ? $0 : nil }, binned = library.tree.bin(of: safe).count
        if folder == nil || safe != nil, binned > 0, !choosing {
            Button { nav.open(safe.map { .safeBin($0) } ?? .bin) } label: {
                HStack(spacing: 14) {
                    IconBadge(symbol: "trash", size: 36, tint: .secondary)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Bin")
                        Text(DocNameAndDetail.count(binned)).font(.footnote).foregroundStyle(.secondary)
                    }
                    Spacer(minLength: 0)
                    Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
        }
    }

    private var empty: some View {
        ScrollView {
            EmptyStateView(symbol: "folder", title: folder == nil ? "No documents yet" : "This folder is empty",
                           message: "Scan something, or add files from this iPhone. What PrintJet makes is kept here too.") {
                HStack(spacing: 12) {
                    Button("Add a file") { source = .files }.secondaryActionStyle()
                    if ScanSession.cameraAvailable { Button("Scan") { nav.open(.docScan) }.primaryActionStyle() }
                }
            }
            .padding(.top, 60)
            VStack(spacing: 16) { safeRow; binRow }.padding(16)
        }
        .frame(maxWidth: .infinity)
    }

    // MARK: - The bars

    @ToolbarContentBuilder
    private func bar(_ rows: [Doc]) -> some ToolbarContent {
        if choosing {
            ToolbarItem(placement: .cancellationAction) {
                let all = !rows.isEmpty && rows.allSatisfy { chosen.contains($0.id) }
                Button(all ? "None" : "All") { chosen = all ? [] : Set(rows.map(\.id)) }
            }
            ToolbarItem(placement: .confirmationAction) { Button("Done") { endChoosing() } }
        } else {
            ToolbarItem(placement: .primaryAction) {
                Menu {
                    if ScanSession.cameraAvailable { Button { nav.open(.docScan) } label: { Label("Scan document", systemImage: "doc.viewfinder") } }
                    Button { source = .files } label: { Label("Files", systemImage: "doc") }
                    Button { source = .photos } label: { Label("Photos", systemImage: "photo.on.rectangle") }
                    Button { helping = true } label: { Label("From other apps", systemImage: "square.and.arrow.down.on.square") }
                    Divider()
                    Button { asking = .newFolder(in: folder) } label: { Label("New folder", systemImage: "folder.badge.plus") }
                } label: {
                    Image(systemName: "plus")
                }
                .accessibilityLabel("Add to My files")
            }
            ToolbarItem(placement: .primaryAction) {
                Menu {
                    Button { withAnimation { choosing = true } } label: { Label("Select", systemImage: "checkmark.circle") }.disabled(rows.isEmpty)
                    Picker("View", selection: $grid) {
                        Label("List", systemImage: "list.bullet").tag(false)
                        Label("Grid", systemImage: "square.grid.2x2").tag(true)
                    }
                    Picker("Sort by", selection: Binding(get: { order }, set: { sort = $0 })) {
                        ForEach(DocSort.allCases.filter { folder == nil || $0 != .recent }) { Text($0.title).tag($0) }
                    }
                } label: {
                    Image(systemName: "ellipsis")
                }
                .accessibilityLabel("View and order")
            }
        }
    }

    /// A document in a chosen folder goes along with it, and isn't meant by itself.
    private var chosenDocs: [Doc] { library.tree.outermost(rows.filter { chosen.contains($0.id) }) }

    private var choiceBar: some View {
        let docs = chosenDocs
        return HStack(spacing: 0) {
            DocShareButton(docs: docs, bar: true)
            DocPrintButton(docs: docs, bar: true)
            Button { asking = .move(docs, copy: false) } label: { BarLabel(title: "Move", symbol: "folder") }.disabled(docs.isEmpty)
            Button(role: .destructive) { asking = .delete(docs) } label: { BarLabel(title: "Delete", symbol: "trash") }
                .tint(.red)
                .disabled(docs.isEmpty)
            Menu {
                Button { asking = .move(docs, copy: true) } label: { Label("Copy", systemImage: "doc.on.doc") }
                DocsToolsMenu(docs: docs)
                if docs.count == 1, !docs[0].isFolder { DocToolsMenu(doc: docs[0]) }
                let files = rows.filter { chosen.contains($0.id) && !$0.isFolder }
                if !files.isEmpty {
                    let on = files.contains { !$0.starred }
                    Button { library.attempt { store in for doc in files { try store.update(doc.id) { $0.starred = on } } } } label: { Label(on ? "Star" : "Unstar", systemImage: on ? "star" : "star.slash") }
                }
            } label: { BarLabel(title: "More", symbol: "ellipsis.circle") }
                .disabled(docs.isEmpty)
        }
        .padding(.vertical, 6)
    }

    private func menu(_ doc: Doc) -> some View { DocMenu(doc: doc, asking: $asking) }

    // MARK: - What happens

    private func tap(_ doc: Doc) {
        if choosing {
            if chosen.remove(doc.id) == nil { chosen.insert(doc.id) }
        } else {
            nav.open(doc.isFolder ? .folder(doc.id) : .doc(doc.id))
        }
    }

    private func endChoosing() {
        withAnimation { choosing = false }
        chosen = []
    }

    private func move(_ rows: [Doc], _ from: IndexSet, _ to: Int) {
        var ids = rows.map(\.id)
        ids.move(fromOffsets: from, toOffset: to)
        library.attempt { try $0.arrange(ids) }
    }

    /// Dropped on a folder it goes in there; a document on a document makes a folder of both. All that is chosen goes along.
    private func drop(_ ids: [String], on target: Doc) -> Bool {
        let tree = library.tree
        guard let first = ids.first, let doc = tree[first], doc.id != target.id, target.lock == nil, !tree.isBinned(doc) else { return false }
        let docs = (choosing && chosen.contains(first) ? chosenDocs : [doc]).filter { $0.id != target.id }
        // Not into itself.
        if target.isFolder, tree.around(target).contains(where: { around in docs.contains { $0.id == around.id } }) { return false }
        if !target.isFolder, docs.contains(where: \.isFolder) { return false }
        Locks.shared.ask(docs) { put(docs, on: target) }
        endChoosing()
        return true
    }

    private func put(_ docs: [Doc], on target: Doc) {
        let tree = library.tree
        library.attempt { store in
            let to = try target.isFolder ? target.id : store.addFolder(DocNames.numbered("Folder") { tree.isTaken($0, ext: "", isFolder: true, folder: target.folder) }, to: target.folder).id
            try store.move((target.isFolder ? [] : [target.id]) + docs.map(\.id), to: to)
        }
    }

    private func add(_ files: [ToolFile]) { FileImports.shared.start(files, to: folder) }
}

/// A chip of a row to filter or choose by.
struct Chip: View {
    var title: String
    var on: Bool
    var action: () -> Void

    var body: some View {
        Button(action: action) {
            Text(title).font(.subheadline.weight(.medium))
                .foregroundStyle(on ? Color.white : Color.primary)
                .padding(.horizontal, 14).padding(.vertical, 8)
                .background(on ? Color.brand : Color.card, in: Capsule())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(on ? .isSelected : [])
    }
}

/// A symbol over a word, for bars with several actions.
struct BarLabel: View {
    var title: String
    var symbol: String

    var body: some View {
        VStack(spacing: 4) {
            Image(systemName: symbol).font(.system(size: 20)).frame(height: 24)
            Text(title).font(.caption2.weight(.medium)).lineLimit(1).minimumScaleFactor(0.8)
        }
        .frame(maxWidth: .infinity, minHeight: 48)
        .contentShape(Rectangle())
    }
}

extension View {
    /// The bottom bar only while [shown].
    @ViewBuilder
    func bottomBarIf<Bar: View>(_ shown: Bool, @ViewBuilder _ bar: () -> Bar) -> some View {
        if shown { bottomBar(bar) } else { self }
    }
}

/// What was deleted, until the bin is emptied.
struct BinView: View {
    /// The Safe whose bin it is; nil for that of My files.
    var root: String?
    @ObservedObject private var library = Library.shared
    @Environment(\.dismiss) private var dismiss
    @State private var emptying = false
    @State private var deleting: Doc?

    /// Whose PIN was entered here to see their names, until PrintJet is left.
    @State private var named: Set<String> = []

    /// It was in a locked folder: its name shows after the PIN of that.
    private func isHidden(_ doc: Doc) -> Bool { !named.contains(doc.id) && library.tree.around(doc).contains { $0.lock != nil } }

    var body: some View {
        let docs = library.tree.bin(of: root)
        List {
            Section {
                ForEach(docs) { doc in
                    HStack(spacing: 14) {
                        DocThumbnail(doc: doc)
                        if isHidden(doc) {
                            Button(PublicName.locked) { Locks.shared.ask([doc], inside: false) { named.insert(doc.id) } }.buttonStyle(.borderless).accessibilityHint("Shows its name after the PIN.")
                        } else { DocNameAndDetail(doc: doc) }
                        Spacer(minLength: 0)
                        Button("Restore") { Locks.shared.ask([doc], inside: false) { library.attempt { try $0.restore([doc.id]) } } }.font(.subheadline.weight(.semibold)).buttonStyle(.borderless)
                    }
                    .swipeActions { Button(role: .destructive) { deleting = doc } label: { Label("Delete", systemImage: "trash") } }
                }
            } footer: {
                if !docs.isEmpty { Text("What you delete stays here until you empty the bin.") }
            }
        }
        .overlay { if docs.isEmpty { EmptyStateView(symbol: "trash", title: "The bin is empty", message: "What you delete stays here until you empty the bin.") } }
        .onReceive(Locks.shared.$returns) { _ in named = [] }
        .navigationTitle("Bin")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar { ToolbarItem(placement: .primaryAction) { Button("Empty") { emptying = true }.disabled(docs.isEmpty) } }
        .alert("Empty the bin?", isPresented: $emptying) {
            Button("Empty", role: .destructive) { library.delete(docs, forGood: true); dismiss() }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("This can't be undone.")
        }
        .alert("Delete “\(deleting.map { isHidden($0) ? PublicName.locked : $0.name } ?? "")” for good?", isPresented: Binding(get: { deleting != nil }, set: { if !$0 { deleting = nil } }), presenting: deleting) { doc in
            Button("Delete", role: .destructive) { library.delete([doc], forGood: true) }
            Button("Cancel", role: .cancel) {}
        } message: { _ in
            Text("This can't be undone.")
        }
    }
}

/// Search over all of My files, with the keyboard up at once: Home's search field opens it.
struct FilesSearchView: View {
    @EnvironmentObject private var nav: Navigator
    @ObservedObject private var library = Library.shared
    @State private var words = ""
    @State private var typing = true
    private enum Part { case all, name, text }
    @State private var part = Part.all
    @StateObject private var texts = TextSearch()

    var body: some View {
        let text = words.trimmingCharacters(in: .whitespaces)
        let all: [Doc] = DocSort.recent.of(library.tree.open(nil).filter { !text.isEmpty || !$0.isFolder })
        let named: [Doc] = text.isEmpty ? all : all.filter { $0.name.localizedCaseInsensitiveContains(text) }
        let said: [Doc] = text.isEmpty ? [] : all.filter { texts.found[$0.id] != nil }
        let found: [Doc] = shown(all, named: named, said: said, text)
        List(found) { doc in
            Button { nav.open(doc.isFolder ? .folder(doc.id) : .doc(doc.id)) } label: {
                HStack(spacing: 14) {
                    DocThumbnail(doc: doc)
                    VStack(alignment: .leading, spacing: 2) {
                        DocNameAndDetail(doc: doc)
                        if let said = texts.found[doc.id] { Text(said).font(.footnote).lineLimit(3) }
                    }
                    Spacer(minLength: 0)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
        }
        .safeAreaInset(edge: .top) {
            if !text.isEmpty { parts(named.count, said.count) } else if !found.isEmpty {
                HintLine("hintSearch", "Type a word. It is looked for in the names and in the text of your documents, as far as that was read.").padding(.horizontal, 16).padding(.vertical, 8)
            }
        }
        .task(id: text) { await texts.look(for: text) }
        .overlay {
            if found.isEmpty { EmptyStateView(symbol: "magnifyingglass", title: text.isEmpty ? "No documents yet" : "Nothing found", message: text.isEmpty ? "What you scan or add to My files can be found here." : "No document has “\(text)” in its name or in the text that was read from it.") }
        }
        .searchable(text: $words, isPresented: $typing, placement: .navigationBarDrawer(displayMode: .always), prompt: "Search your documents")
        .navigationTitle("Search")
        .navigationBarTitleDisplayMode(.inline)
    }

    private func shown(_ all: [Doc], named: [Doc], said: [Doc], _ text: String) -> [Doc] {
        if text.isEmpty || part == .name { return named }
        if part == .text { return said }
        let ids = Set(named.map(\.id)).union(said.map(\.id))
        return all.filter { ids.contains($0.id) }
    }

    private func parts(_ named: Int, _ said: Int) -> some View {
        Picker("Search in", selection: $part) {
            Text("All").tag(Part.all)
            Text("Names (\(named))").tag(Part.name)
            Text("Text (\(said))").tag(Part.text)
        }
        .pickerStyle(.segmented)
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
        .background(.bar)
    }
}
