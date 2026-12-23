import SwiftUI

/// Receipts: the shop, the items and the amounts of receipts, read by the AI and kept with their document.
struct ReceiptView: View {
    var start: ToolStart

    init(start: ToolStart) { self.start = start }

    var body: some View {
        let files = ReceiptDemo.files ?? start.files
        if files.isEmpty { ReceiptStart() } else { ReceiptOpen(files: files) }
    }
}

/// How to get a receipt, and those that are there already.
private struct ReceiptStart: View {
    @EnvironmentObject private var nav: Navigator
    @ObservedObject private var library = Library.shared
    @StateObject private var list = ReceiptList()
    @State private var source: PickSource?

    var body: some View {
        ReceiptStartBody(list: list, job: list.job, source: $source)
            .background(Color.page)
            .navigationTitle("Receipts")
            .navigationBarTitleDisplayMode(.inline)
            // On a screen of its own, so that Back comes here again.
            .picksFiles($source, kinds: Tool.receipt.takes, many: true, mode: .receipt) { nav.open(.receipt, $0) }
            .task(id: library.tree.docs) { await list.look() }
    }
}

private struct ReceiptStartBody: View {
    @ObservedObject var list: ReceiptList
    @ObservedObject var job: ToolJob
    @Binding var source: PickSource?
    @EnvironmentObject private var nav: Navigator
    @State private var sharing: MadeFiles?

    var body: some View {
        ScrollView {
            VStack(spacing: 12) {
                EmptyStateView(symbol: Tool.receipt.symbol, title: "Read a receipt", message: "Get the shop, the items and the amounts from the picture of a receipt.") {
                    VStack(spacing: 12) {
                        Button { source = .camera } label: { Text("Scan a receipt").frame(maxWidth: 280, minHeight: 24) }.primaryActionStyle()
                        Button { source = .photos } label: { Text("Choose photos").frame(maxWidth: 280, minHeight: 24) }.secondaryActionStyle()
                        Menu {
                            Button { source = .library } label: { Label("From My files", systemImage: "folder") }
                            Button { source = .files } label: { Label("From the Files app", systemImage: "doc") }
                        } label: { Text("Choose a file").frame(minHeight: 44) }
                    }
                    .controlSize(.large)
                }
                ToolHint("Lay each receipt flat and scan it on a page of its own. New receipts are kept in My files, in the folder “\(AutoFolder.receipts.title)”.")
                if !list.rows.isEmpty { saved }
            }
            .padding(16)
            .frame(maxWidth: 640)
            .frame(maxWidth: .infinity)
        }
        .alert("That didn't work", isPresented: Binding(get: { job.problem != nil }, set: { if !$0 { job.problem = nil } })) {
            Button("OK", role: .cancel) {}
        } message: { Text(job.problem ?? "") }
        .sheet(item: $sharing) { ScanShareSheet(items: $0.urls).ignoresSafeArea().presentationDetents([.medium, .large]) }
    }

    @ViewBuilder
    private var saved: some View {
        HStack(alignment: .firstTextBaseline) {
            SectionTitle(text: "Your receipts")
            if list.rows.contains(where: { !$0.receipts.isEmpty }) {
                Button("Excel table") { list.table { sharing = MadeFiles(urls: $0) } }
                    .font(.subheadline.weight(.semibold))
                    .disabled(job.isBusy)
                    .accessibilityHint("Shares all receipts as one table")
            }
        }
        Card {
            ForEach(Array(list.rows.enumerated()), id: \.element.id) { i, row in
                if i > 0 { Divider().padding(.leading, 68) }
                Button { nav.open(.receipt, [ToolFile(row.doc)]) } label: {
                    HStack(spacing: 14) {
                        DocThumbnail(doc: row.doc, width: 38)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(row.title).lineLimit(2)
                            Text(row.detail).font(.footnote).foregroundStyle(.secondary)
                        }
                        Spacer(minLength: 0)
                    }
                    .padding(.horizontal, 16)
                    .padding(.vertical, 10)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
            }
        }
    }
}

/// A document with receipts: its pages before they are read, then their data.
private struct ReceiptOpen: View {
    var files: [ToolFile]
    @StateObject private var model = ReceiptModel()
    @EnvironmentObject private var nav: Navigator
    /// How many screens were open with this one on top.
    @State private var depth = 0

    var body: some View {
        ReceiptOpenBody(model: model, job: model.job)
            .navigationBarTitleDisplayMode(.inline)
            .task {
                model.open(files)
                await ReceiptDemo.play(model)
            }
            .onAppear { depth = nav.path.count }
            // Left with Back; a screen on top of this one, or another tab, leaves it at work.
            .onDisappear { if nav.path.count < depth { model.job.stop() } }
    }
}

private struct ReceiptOpenBody: View {
    @ObservedObject var model: ReceiptModel
    @ObservedObject var job: ToolJob
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject private var nav: Navigator
    @ObservedObject private var library = Library.shared
    @State private var typed = ""
    @State private var large: ReceiptLarge?
    @State private var sharing: MadeFiles?
    @State private var saving: MadeFiles?
    @State private var again = false
    @State private var discarding = false

    var body: some View {
        Group {
            if model.pages == 0 { waiting } else if let page = model.shown, let receipt = model.draft ?? page.receipt { data(page.page, receipt) } else { unread }
        }
        .alert("Enter password", isPresented: Binding(get: { model.locked != nil }, set: { _ in }), presenting: model.locked) { _ in
            SecureField("Password", text: $typed)
            Button("Open") {
                let password = typed
                typed = ""
                // After the alert has gone: a wrong password shows it again.
                Task { model.unlock(password) }
            }
            Button("Cancel", role: .cancel) {
                typed = ""
                model.skipLocked()
                dismiss()
            }
        } message: { file in
            Text(model.wrong ? "That password doesn't open “\(file.name)”. Try again." : "“\(file.name)” is locked.")
        }
        // Its data may have been changed on another screen meanwhile.
        .onAppear { model.look() }
        .sheet(item: $large) { ReceiptPageSheet(model: model, page: $0.page) }
        .sheet(item: $sharing) { ScanShareSheet(items: $0.urls).ignoresSafeArea().presentationDetents([.medium, .large]) }
        .sheet(item: $saving) { FileSaver(files: $0.urls).ignoresSafeArea() }
        .asksBeforeLeaving(model.isUnsaved && model.pages > 0 && model.draft == nil, hides: model.draft != nil, title: "Leave without these pages?", message: "They aren't in My files yet and would be lost.")
    }

    private var waiting: some View {
        ZStack {
            Color.page.ignoresSafeArea()
            if !model.isEmpty { ProgressView().controlSize(.large).accessibilityLabel("Opening") }
        }
        .navigationTitle("Receipts")
        .alert("That didn't work", isPresented: Binding(get: { job.problem != nil }, set: { if !$0 { job.problem = nil } })) {
            Button("OK", role: .cancel) { dismiss() }
        } message: { Text(job.problem ?? "") }
    }

    // MARK: - Before they are read

    private var unread: some View {
        ToolFrame(
            job: job, keeping: Keeping(), ready: true, summary: model.pages == 1 ? "1 page" : "\(model.pages) pages", detail: model.title,
            first: ToolStep(title: !model.read.isEmpty ? "Try again" : model.pages == 1 ? "Read receipt" : "Read receipts") { model.ask() },
            doing: "", make: { [] }
        ) {
            ScrollView {
                VStack(spacing: 12) {
                    if model.isUnsaved { ReceiptNote(text: "Not in My files yet", action: "Save") { model.keepNow() } }
                    ToolHint((model.pages == 1 ? "To be read, the picture is sent" : "To be read, the pictures of all \(model.pages) pages are sent") + " to Anthropic, the company behind the AI."
                        + (model.doc == nil ? " The receipt is then kept in My files, in the folder “\(AutoFolder.receipts.title)”." : ""))
                    LazyVGrid(columns: model.pages == 1 ? [GridItem(.flexible())] : [GridItem(.adaptive(minimum: 150), spacing: 12)], spacing: 12) {
                        ForEach(0..<model.pages, id: \.self) { page in
                            Button { large = ReceiptLarge(page: page) } label: {
                                ReceiptPicture(model: model, page: page, edge: model.pages == 1 ? 1600 : 700)
                                    .padding(8)
                                    .frame(maxWidth: .infinity)
                                    .aspectRatio(0.75, contentMode: .fit)
                                    .background(Color.card, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel("Page \(page + 1)")
                            .accessibilityHint("Enlarges it")
                        }
                    }
                    .frame(maxWidth: model.pages == 1 ? 420 : .infinity)
                }
                .padding(16)
            }
        }
        .navigationTitle("Receipts")
    }

    // MARK: - What was read

    private func data(_ page: Int, _ receipt: Receipt) -> some View {
        let editing = model.draft != nil
        return ToolFrame(
            job: job, keeping: Keeping(from: model.sources, kind: .receipts), ready: !editing || model.canSave,
            summary: editing ? "Your changes" : model.receipts.count == 1 ? "Data as a PDF" : "Data of \(model.receipts.count) receipts as a PDF", detail: editing ? nil : model.title,
            first: editing ? ToolStep(title: "Save") { model.save() } : nil, doing: "Making the PDF", make: model.makePdf
        ) {
            ScrollViewReader { scroll in
                ScrollView {
                    VStack(spacing: 12) {
                        if !editing { notes }
                        ReceiptPager(model: model, page: page, editing: editing) { large = ReceiptLarge(page: page) }.id("top")
                        ForEach(ReceiptSection.allCases) { section in
                            if let title = section.title { SectionTitle(text: title).accessibilityAddTraits(.isHeader) }
                            if editing { ReceiptFields(section: section, receipt: Binding(get: { model.draft ?? receipt }, set: { if model.draft != nil { model.draft = $0 } })) } else { ReceiptValues(section: section, receipt: receipt) }
                        }
                    }
                    .padding(16)
                    .frame(maxWidth: 640)
                    .frame(maxWidth: .infinity)
                }
                .scrollDismissesKeyboard(.interactively)
                .onChange(of: page) { scroll.scrollTo("top", anchor: .top) }
            }
        }
        .navigationTitle(editing ? "Edit receipt data" : "Receipt data")
        .toolbar {
            if editing {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { if model.isChanged { discarding = true } else { model.draft = nil } }.disabled(job.isBusy) }
            } else {
                ToolbarItemGroup(placement: .topBarTrailing) {
                    Group {
                        Button("Edit") { model.edit() }
                        menu
                    }
                    .disabled(job.isBusy)
                }
            }
        }
        .alert("Discard changes?", isPresented: $discarding) {
            Button("Discard", role: .destructive) { model.draft = nil }
            Button("Keep editing", role: .cancel) {}
        } message: { Text("The values go back to what they were.") }
        .alert("Read this receipt again?", isPresented: $again) {
            Button("Read again") { model.ask([page]) }
            Button("Cancel", role: .cancel) {}
        } message: { Text("Its picture is sent to the AI once more. The new values replace the ones here, also those you changed.") }
    }

    private var menu: some View {
        Menu {
            Button { table { sharing = $0 } } label: { Label("Share as Excel table", systemImage: "tablecells") }
            Button { table { saving = $0 } } label: { Label("Save Excel table to the Files app", systemImage: "square.and.arrow.down") }
            Divider()
            Button { again = true } label: { Label("Read this receipt again", systemImage: "arrow.clockwise") }
            if let doc = library[model.doc?.id] {
                Button { if !nav.back(to: .doc(doc.id)) { nav.open(.doc(doc.id)) } } label: { Label("Show in My files", systemImage: "folder") }
            }
        } label: { Image(systemName: "ellipsis.circle") }
            .accessibilityLabel("More")
    }

    private func table(_ then: @escaping @MainActor (MadeFiles) -> Void) {
        job.run("Making the table") {
            let files = try await model.makeTable()
            try Task.checkCancellation()
            then(MadeFiles(urls: files))
        }
    }

    @ViewBuilder
    private var notes: some View {
        let unread = model.unread.count, without = model.without
        if unread > 0 { ReceiptNote(text: unread == 1 ? "1 page isn't read yet" : "\(unread) pages aren't read yet", action: "Read") { model.ask() } }
        if !without.isEmpty {
            ReceiptNote(text: without.count == 1 ? "No receipt found on page \(without[0] + 1)" : "No receipt found on \(without.count) pages", action: "Try again") { model.ask(without) }
        }
    }
}
