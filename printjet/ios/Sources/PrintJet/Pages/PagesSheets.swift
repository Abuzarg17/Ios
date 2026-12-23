import SwiftUI

// What the Pages tool asks before pages are added, split off, or sent to another document.

/// Where new pages come from; they go to the end.
struct PagesAdd: View {
    var onSource: (PickSource) -> Void
    var onBlank: (PagesSize) -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                Section {
                    way("Scan paper", "With the camera", "camera", .camera)
                    way("Photos", "Each picture becomes a page", "photo.on.rectangle", .photos)
                    way("A PDF from My files", "All of its pages", "folder", .library)
                    way("A PDF from the Files app", "All of its pages", "doc", .files)
                    NavigationLink { PagesBlank(onAdd: onBlank) } label: { label("Blank page", "White, in a size you choose", "doc.badge.plus") }
                } footer: { Text("New pages go to the end of the document.") }
            }
            .navigationTitle("Add pages")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
        }
        .presentationDetents([.medium, .large])
    }

    private func way(_ title: String, _ detail: String, _ symbol: String, _ source: PickSource) -> some View {
        Button { onSource(source) } label: { label(title, detail, symbol).contentShape(Rectangle()) }.buttonStyle(.plain)
    }

    private func label(_ title: String, _ detail: String, _ symbol: String) -> some View {
        HStack(spacing: 14) {
            IconBadge(symbol: symbol, size: 36)
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                Text(detail).font(.footnote).foregroundStyle(.secondary)
            }
            Spacer(minLength: 0)
        }
        .accessibilityElement(children: .combine)
    }
}

private struct PagesBlank: View {
    var onAdd: (PagesSize) -> Void
    @State private var size = PagesSize.a4

    var body: some View {
        List {
            Section {
                // The sizes beside the largest one: a business card is small.
                Rectangle().fill(.white).overlay(Rectangle().strokeBorder(Color(uiColor: .separator)))
                    .frame(width: size.upright.width * 0.13, height: size.upright.height * 0.13)
                    .frame(maxWidth: .infinity).frame(height: PagesSize.legal.upright.height * 0.13)
                    .animation(.default, value: size)
                    .accessibilityHidden(true)
            }
            .listRowBackground(Color.clear)
            Section {
                Picker("Size", selection: $size) { ForEach(PagesSize.allCases) { Text($0.title).tag($0) } }.pickerStyle(.inline).labelsHidden()
            }
        }
        .navigationTitle("Blank page")
        .navigationBarTitleDisplayMode(.inline)
        .bottomBar {
            Button { onAdd(size) } label: { Text("Add page").font(.headline).frame(maxWidth: .infinity, minHeight: 24) }
                .primaryActionStyle().controlSize(.large).padding(.horizontal, 16).padding(.vertical, 12)
        }
    }
}

/// Chooses where pages go: to the end of a PDF in My files, or into a new one in a folder, which can be made here. What is locked isn't offered.
struct PagesTargets: View {
    var count: Int
    var move: Bool
    /// The document they are in now.
    var own: Doc?
    var onChoose: (PagesTarget) -> Void
    @ObservedObject private var library = Library.shared
    @Environment(\.dismiss) private var dismiss
    @State private var folder: String?
    @State private var words = ""
    @State private var asking: FileQuestion?

    var body: some View {
        let tree = library.tree, here = folder.flatMap { library[$0] }, rows = rows
        NavigationStack {
            List {
                if words.isEmpty {
                    Section {
                        if let here { Button { folder = here.folder } label: { Label("Back from “\(here.name)”", systemImage: "chevron.backward") } }
                        Button { onChoose(.folder(here?.id)) } label: { Label("New document in \(here.map { "“\($0.name)”" } ?? "My files")", systemImage: "doc.badge.plus") }
                        Button { asking = .newFolder(in: here?.id) } label: { Label("New folder", systemImage: "folder.badge.plus") }
                    }
                }
                Section {
                    ForEach(rows) { doc in
                        let isOwn = doc.id == own?.id
                        Button { if doc.isFolder { (folder, words) = (doc.id, "") } else { onChoose(.document(doc)) } } label: {
                            HStack(spacing: 12) {
                                DocThumbnail(doc: doc, width: 36)
                                VStack(alignment: .leading, spacing: 2) {
                                    DocNameAndDetail(doc: doc)
                                    if isOwn { Text(move ? "These pages are in it already" : "This document").font(.footnote).foregroundStyle(.secondary) }
                                    // Where it was found.
                                    if !words.isEmpty { Text((["My files"] + tree.around(doc).map(\.name)).joined(separator: " / ")).font(.footnote).foregroundStyle(.secondary) }
                                }
                                Spacer(minLength: 0)
                                if doc.isFolder { Image(systemName: "chevron.forward").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary) }
                            }
                            .contentShape(Rectangle())
                            .accessibilityElement(children: .combine)
                        }
                        .buttonStyle(.plain)
                        .disabled(isOwn && move)
                    }
                    if rows.isEmpty { Text(words.isEmpty ? "No PDF here yet." : "No PDF or folder with this name.").foregroundStyle(.secondary) }
                } header: { Text("At the end of").textCase(nil) }
            }
            .searchable(text: $words, placement: .navigationBarDrawer(displayMode: .always), prompt: "Search My files")
            .navigationTitle("\(move ? "Move" : "Copy") \(PagesModel.count(count)) to")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
            .fileQuestions($asking)
        }
        .libraryProblems()
    }

    /// The folders and PDFs here, or with these words those everywhere.
    private var rows: [Doc] {
        let tree = library.tree, fits = { (doc: Doc) in doc.lock == nil && (doc.isFolder || doc.kind == .pdf) }
        let all = words.isEmpty ? tree.children(folder).filter(fits) : tree.docs.filter { fits($0) && !tree.isHidden($0) && $0.name.localizedCaseInsensitiveContains(words) }
        return all.filter(\.isFolder) + DocSort.recent.of(all.filter { !$0.isFolder })
    }
}

/// The chosen pages, or all if none is, become documents of their own.
struct PagesSplit: View {
    var chosen: Int
    var count: Int
    /// The document is one of My files, so it can go.
    var canRemove: Bool
    var onSplit: (_ each: Bool, _ remove: Bool) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var each = false
    @State private var remove = false

    var body: some View {
        let all = chosen == 0 || chosen == count
        NavigationStack {
            Form {
                Section {
                    Text(all ? "Each of the \(count) pages becomes a document of its own in My files." : chosen == 1 ? "The page goes into a new document in My files. This document stays as it is." : "The pages go into My files. This document stays as it is.")
                }
                if !all && chosen > 1 {
                    Picker("New documents", selection: $each) {
                        Text("One document").tag(false)
                        Text("A document for each page").tag(true)
                    }
                    .pickerStyle(.inline).labelsHidden()
                }
                if all && canRemove { Toggle("Move this document to the bin", isOn: $remove) }
            }
            .navigationTitle(all ? "Split into \(count) documents" : "Split off \(PagesModel.count(chosen))")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button("Split") { onSplit(all || each, all && remove) } }
            }
        }
        .presentationDetents([.medium, .large])
    }
}
