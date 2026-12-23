import SwiftUI

/// Where a file that was made goes.
enum TextWay { case replace, library, files, share, print }

/// What to save, and where to. [notes]: what the user should know about it; [replaces]: the document whose place it can take.
struct TextSaveView: View {
    @Binding var format: TextFormat
    var formats: [TextFormat]
    var notes: [String]
    var replaces: Doc?
    var onChoose: (TextWay) -> Void
    @Environment(\.dismiss) private var dismiss

    private var now: TextFormat { formats.contains(format) ? format : .pdf }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    ForEach(formats) { f in
                        Button { format = f } label: {
                            HStack(spacing: 12) {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(f.label).foregroundStyle(Color.primary)
                                    Text(f.hint).font(.footnote).foregroundStyle(.secondary)
                                }
                                Spacer(minLength: 0)
                                if f == now { Image(systemName: "checkmark").fontWeight(.semibold).foregroundStyle(Color.brand) }
                            }
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityAddTraits(f == now ? .isSelected : [])
                    }
                } footer: {
                    if !notes.isEmpty { Text(notes.joined(separator: "\n")) }
                }
                Section {
                    if let replaces { way("Replace “\(replaces.name)”", "arrow.triangle.2.circlepath", .replace) }
                    way(replaces == nil ? "Save in My files" : "Save in My files as a new file", "folder", .library)
                    way("Save to the Files app", "square.and.arrow.down", .files)
                    way("Share", "square.and.arrow.up", .share)
                    if now.ending == "pdf" { way("Print", "printer", .print) }
                }
            }
            .navigationTitle("Save or share")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
        }
        .presentationDetents([.medium, .large])
    }

    private func way(_ title: String, _ symbol: String, _ way: TextWay) -> some View {
        Button {
            onChoose(way)
            dismiss()
        } label: { Label(title, systemImage: symbol).frame(minHeight: 28) }
    }
}

extension View {
    /// Makes the file and takes it where [way] says, as soon as that is set.
    func savesText(_ way: Binding<TextWay?>, _ model: GetTextModel, make: @escaping @MainActor () async throws -> GetTextModel.Made) -> some View { modifier(TextSaving(way: way, model: model, make: make)) }
}

private struct TextSaving: ViewModifier {
    @Binding var way: TextWay?
    var model: GetTextModel
    var make: @MainActor () async throws -> GetTextModel.Made
    @EnvironmentObject private var nav: Navigator
    @EnvironmentObject private var state: AppState
    @State private var sharing: MadeFiles?
    @State private var saving: MadeFiles?
    /// How many screens were open with this one on top.
    @State private var depth = 0
    /// The folder of what the open sheet shares or saves: it may be a copy without a password.
    @State private var made: URL?

    func body(content: Content) -> some View {
        content
            .onAppear { depth = nav.path.count }
            .sheet(item: $sharing, onDismiss: drop) { ScanShareSheet(items: $0.urls).ignoresSafeArea().presentationDetents([.medium, .large]) }
            .sheet(item: $saving, onDismiss: drop) { FileSaver(files: $0.urls) { model.saved(beside: false) }.ignoresSafeArea() }
            .onChange(of: way) { _, chosen in
                guard let chosen else { return }
                way = nil
                guard chosen == .replace, let lost = model.lostByReplacing else { return start(chosen) }
                model.ask(TextQuestion(title: "Replace the document?", text: lost, yes: "Replace", loses: true) { start(chosen) })
            }
    }

    private func start(_ way: TextWay) {
        model.job.run("Making the file") {
            let made = try await make(), folder = made.file.deletingLastPathComponent()
            var stays = false
            // Nothing of it is left behind, but for what a sheet or the printing still needs.
            defer { if !stays { try? FileManager.default.removeItem(at: folder) } }
            try Task.checkCancellation()
            switch way {
            case .replace: try replace(made)
            case .library: try keep(made)
            case .files: (saving, self.made, stays) = (MadeFiles(urls: [made.file]), folder, true)
            case .share: (sharing, self.made, stays) = (MadeFiles(urls: [made.file]), folder, true)
            case .print:
                stays = true
                WebText.shared.handle(made.file, state: state, secret: Locks.shared.showsPrivate ? true : nil, made: true)
            }
        }
    }

    /// The sheet has gone.
    private func drop() {
        if let made { try? FileManager.default.removeItem(at: made) }
        made = nil
    }

    private func keep(_ made: GetTextModel.Made) throws {
        // A new document has no reminders, and isn't asked about any.
        if let side = made.side { ScanDates.forget(in: side) }
        let library = Library.shared, from = (model.work?.files ?? []).compactMap(\.current), folder = try library.place(for: .converted, from: from)
        // Only the pages themselves show a signature, and typed letters aren't one.
        let signed = made.side != nil && model.converted == nil && model.work?.files.contains { $0.doc?.signed == true } == true
        let new = try library.change { try $0.add([NewDoc(made.file, side: made.side, take: true)], to: folder, from: from) { $0.signed = signed } }
        guard let doc = new.first else { return }
        // What was read from receipts belongs to the pages, however they look now.
        if made.side != nil, let old = model.doc { library.attempt { try $0.follow(old, to: doc) } }
        model.saved(beside: made.side != nil)
        show(doc)
    }

    private func replace(_ made: GetTextModel.Made) throws {
        // Another tool may have changed it meanwhile: then its place isn't this text's any more.
        guard let doc = model.replaces, let new = try Library.shared.change({ try $0.replace(doc.id, with: made.file, side: made.side) }) else {
            throw LibraryError("This document has changed or is gone. Save the text as a new file.")
        }
        model.saved(as: new)
        show(new)
    }

    /// In the place of this screen, unless something here isn't saved yet: then Back returns to it.
    private func show(_ doc: Doc) {
        guard model.loses == nil else { return nav.open(.doc(doc.id)) }
        if !nav.back(to: .doc(doc.id), depth: depth) {
            nav.replace(with: .doc(doc.id), depth: depth)
            model.close()
        }
    }
}

/// The pages with their handwriting typed: look at them, then save or share them, or go back to the text.
struct TextConvertedView: View {
    @ObservedObject var model: GetTextModel
    @ObservedObject var job: ToolJob
    var converted: GetTextModel.Converted
    @State private var page = 0
    @State private var way: TextWay?
    @StateObject private var zoom = Zoom()
    /// Nil in it: the page can't be drawn.
    @State private var drawn: (number: Int, picture: UIImage?)?

    var body: some View {
        ZStack {
            Color(uiColor: .secondarySystemBackground)
            if let drawn, drawn.number == page {
                if let picture = drawn.picture { ZoomPicture(picture: picture, label: "Page \(page + 1)", zoom: zoom, margin: 16) } else { Text("This page can’t be shown.").font(.subheadline).foregroundStyle(.secondary) }
            } else { ProgressView() }
        }
        .task(id: page) {
            let new = await converted.reader.picture(page, edge: 1800).map { UIImage(cgImage: $0) }
            guard !Task.isCancelled else { return }
            zoom.reset()
            drawn = (page, new)
        }
        .bottomBar { bar }
        .savesText($way, model) { try await model.makeConverted() }
    }

    private var bar: some View {
        VStack(spacing: 10) {
            if converted.pages.count > 1 { TextPageSwitch(page: $page, pages: converted.pages.count).secondaryActionStyle() }
            HStack(spacing: 12) {
                if let what = job.doing {
                    ProgressView()
                    Text("\(what)…").font(.subheadline.weight(.semibold))
                    Spacer(minLength: 0)
                    Button("Stop") { job.stop() }.font(.subheadline.weight(.semibold)).frame(minHeight: 44)
                } else {
                    VStack(alignment: .leading, spacing: 1) {
                        Text("Handwriting converted").font(.subheadline.weight(.semibold))
                        Text(converted.saved ? "Saved" : model.work?.typed == true ? TextWork.noPassword : "Not saved yet").font(.footnote).foregroundStyle(.secondary)
                    }
                    Spacer(minLength: 0)
                    Menu {
                        if let doc = model.replaces { Button { way = .replace } label: { Label("Replace “\(doc.name)”", systemImage: "arrow.triangle.2.circlepath") } }
                        Button { way = .library } label: { Label(model.replaces == nil ? "In My files" : "In My files, as a new file", systemImage: "folder") }
                        Button { way = .files } label: { Label("To the Files app", systemImage: "square.and.arrow.down") }
                        Button { way = .share } label: { Label("Share", systemImage: "square.and.arrow.up") }
                        Button { way = .print } label: { Label("Print", systemImage: "printer") }
                    } label: { Text("Save").font(.headline).frame(minWidth: 56, minHeight: 24) }
                        .primaryActionStyle()
                        .controlSize(.large)
                }
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
    }
}
