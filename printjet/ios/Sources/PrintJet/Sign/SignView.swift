import SwiftUI

/// Sign: a tap on the page places the chosen signature; the fingers move, resize and turn it.
struct SignView: View {
    private enum Sheet: Identifiable {
        case list, maker
        var id: Self { self }
    }

    /// A page as it is drawn.
    private struct Shown {
        var page: Int
        /// None if it can't be drawn.
        var picture: UIImage?
    }

    @Environment(\.dynamicTypeSize) private var typeSize
    @StateObject private var files = PdfFiles(single: true)
    @StateObject private var job = ToolJob()
    @State private var start: ToolStart
    @State private var stamps = SignatureStamps()
    /// Those in the file that was made last.
    @State private var made: [SignatureStamp] = []
    @State private var selected: Int?
    /// The one that a tap places.
    @State private var signature: Signature?
    /// Where one was asked for before there was any.
    @State private var asked: CGPoint?
    @State private var page = 0
    @State private var sizes: [CGSize] = []
    @State private var shown: Shown?
    /// Nil until it is known.
    @State private var traits: PdfTraits?
    @State private var sheet: Sheet?
    @State private var sharing: MadeFiles?

    init(start: ToolStart) {
        _start = State(initialValue: start)
        _page = State(initialValue: start.page)
    }

    var body: some View {
        Group {
            if let file = files.files.first { frame(file) } else {
                ToolStartView(tool: .sign, title: "Sign PDF", message: "Put your signature on a PDF, as often as you need it.") { files.add($0) }
            }
        }
        .opensPdfs(files)
        .task {
            files.add(start.files)
            start.files = []
            await look()
        }
    }

    private func frame(_ file: OpenPdf) -> some View {
        let original = files.original, count = stamps.all.count
        return ToolFrame(
            job: job,
            keeping: Keeping(from: files.docs, replaces: original, version: files.version, lost: lost(original), samePages: true, anew: { [] }, set: { $0.signed = true }),
            ready: count > 0 && traits != nil, summary: count == 0 ? "Not signed yet" : count == 1 ? "1 signature" : "\(count) signatures", detail: file.hadPassword ? "New file has no password" : nil,
            doing: "Signing", make: { try await make(file) }
        ) {
            VStack(spacing: 8) {
                ZStack {
                    if let shown, shown.page == page, sizes.indices.contains(page) {
                        SignatureStage(picture: shown.picture ?? UIImage(), page: page, size: sizes[page], stamps: $stamps, selected: $selected, onPlace: place)
                        if shown.picture == nil { PageNotShown().allowsHitTesting(false) }
                    } else { ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity) }
                }
                if traits?.isSigned == true { ToolHint("This PDF is digitally signed. That can't hold for a changed copy, so the copy has no digital signature.") }
                SignaturePages(page: page, count: file.pages, onPage: open)
                // As high for both, so that the page doesn't move when a signature is selected.
                Group { if let stamp = selected.flatMap({ stamps[$0] }) { controls(stamp) } else { next } }.frame(minHeight: 76).dynamicTypeSize(...DynamicTypeSize.accessibility2)
            }
            .padding(.horizontal, 16)
        }
        .navigationTitle("Sign PDF")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar { ToolbarItem(placement: .primaryAction) { Button(action: undo) { Image(systemName: "arrow.uturn.backward") }.accessibilityLabel("Undo").disabled(!stamps.canUndo || job.isBusy) } }
        .asksBeforeLeaving(stamps.isUnsaved, title: "Leave without saving?", message: "The document stays as it was, without the signatures you placed.")
        .task(id: file.id) {
            sizes = await PageDrawing.shared.sizes(file.doc)
            if !sizes.isEmpty, !sizes.indices.contains(page) { page = 0 }
            demo()
            traits = await PdfFile.traits(file.doc)
        }
        .task(id: page) {
            let picture = await PageDrawing.shared.picture(file.doc, page, edge: 2400)
            if !Task.isCancelled { shown = Shown(page: page, picture: picture) }
        }
        .onChange(of: job.saved) {
            guard job.saved else { return }
            stamps.keep(made)
            // Ready to tell of the next time.
            job.saved = false
        }
        .sheet(item: $sheet, onDismiss: {
            asked = nil
            Task { await look() }
        }) { which in
            Group {
                switch which {
                case .maker: SignatureMaker(onMade: use)
                case .list:
                    NavigationStack {
                        SignatureList(onUse: use).navigationTitle("Signatures").navigationBarTitleDisplayMode(.inline)
                            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { sheet = nil } } }
                    }
                    .presentationDetents([.medium, .large])
                }
            }
            .themedPresentation()
        }
        .sheet(item: $sharing, onDismiss: { SignatureStore.dropShared() }) { ScanShareSheet(items: $0.urls).ignoresSafeArea().presentationDetents([.medium, .large]) }
    }

    // MARK: - Below the page

    private var next: some View {
        HStack(spacing: 12) {
            if let signature, !typeSize.isAccessibilitySize { SignaturePicture(signature: signature).padding(6).frame(width: 96, height: 48).onSignaturePaper(8).accessibilityHidden(true) }
            Text(signature == nil ? "Make your signature first. It is kept for the next time." : "Tap the page where the signature goes.").font(.subheadline).foregroundStyle(.secondary)
            Spacer(minLength: 0)
            Button(signature == nil ? "New" : "Change") { sheet = signature == nil ? .maker : .list }.secondaryActionStyle()
        }
    }

    private func controls(_ stamp: SignatureStamp) -> some View {
        HStack(spacing: 4) {
            ColourLine(label: "Colour", palette: .ink, colour: Binding { stamp.color } set: { if let new = $0 { stamps.colour(stamp.id, new) } }, key: "signature", solid: true)
            if stamps.copies(stamp) > 1 {
                Menu {
                    Button("Remove from this page", role: .destructive) { stamps.delete(stamp, everywhere: false) }
                    Button("Remove from all pages", role: .destructive) { stamps.delete(stamp, everywhere: true) }
                } label: { bin }
                    .accessibilityLabel("Remove signature")
            } else {
                Button { stamps.delete(stamp, everywhere: false) } label: { bin }.accessibilityLabel("Remove signature")
            }
            Menu { more(stamp) } label: { Image(systemName: "ellipsis.circle").font(.title3).frame(width: 44, height: 44) }.accessibilityLabel("More for this signature")
        }
    }

    private var bin: some View { Image(systemName: "trash").font(.title3).frame(width: 44, height: 44) }

    @ViewBuilder
    private func more(_ stamp: SignatureStamp) -> some View {
        if sizes.indices.contains(stamp.page) {
            let size = sizes[stamp.page]
            Button { selected = stamps.duplicate(stamp, on: size) } label: { Label("Duplicate", systemImage: "plus.square.on.square") }
            if sizes.count > 1 { Button { stamps.spread(stamp, sizes) } label: { Label("All pages", systemImage: "doc.on.doc") } }
            if let over = stamps.neighbour(stamp, up: true, on: size) { Button { stamps.swap(stamp, over) } label: { Label("Move forward", systemImage: "square.2.layers.3d.top.filled") } }
            if let under = stamps.neighbour(stamp, up: false, on: size) { Button { stamps.swap(stamp, under) } label: { Label("Send back", systemImage: "square.2.layers.3d.bottom.filled") } }
        }
        Button { export(stamp) } label: { Label("Save as a PNG picture", systemImage: "square.and.arrow.up") }
    }

    // MARK: - What it does

    private func open(_ to: Int) { (page, selected) = (to, nil) }

    private func place(_ at: CGPoint) {
        guard let signature else {
            (asked, sheet) = (at, .maker)
            return
        }
        selected = stamps.place(signature, page: page, at: at, on: sizes[page])
    }

    private func use(_ new: Signature) {
        signature = new
        if let asked { place(asked) }
        sheet = nil
    }

    /// The newest one is ready, unless another was chosen that is still there.
    private func look() async {
        let saved = (try? await aside { SignatureStore.list() }) ?? []
        if signature.map({ !saved.contains($0) }) != false { signature = saved.first }
    }

    /// Shows what was undone, if it isn't on this page.
    private func undo() {
        let was = Set(stamps.all)
        stamps.undo()
        let pages = was.symmetricDifference(stamps.all).map(\.page)
        if !pages.contains(page), let other = pages.min() { open(other) }
        if let id = selected, stamps[id] == nil { selected = nil }
    }

    private func export(_ stamp: SignatureStamp) {
        var signature = stamp.signature
        signature.color = stamp.color
        Task { do { sharing = try await signature.exported() } catch { job.problem = ToolJob.sentence(error) } }
    }

    private func lost(_ original: Doc?) -> String? {
        SignatureLoss.words(scanned: Library.shared.hasScan(original), signed: traits?.isSigned == true, limited: traits?.isLimited == true, attached: traits?.losesFiles == true, edited: Library.shared.isEdited(original), locked: files.files.first?.hadPassword)
    }

    private func make(_ file: OpenPdf) async throws -> [URL] {
        let all = stamps.all
        made = all
        return [try await PdfFile.drawnOn(file.doc, file.name, "(signed)", job: job) { pdf, step in try pdf.sign(all, step: step) { try $0.page() } }]
    }

    /// For the sample screens.
    private func demo() {
        guard let part = SignatureDemo.part, !sizes.isEmpty, let own = SignatureDemo.signature() else { return }
        signature = own
        if part.isEmpty { place(CGPoint(x: sizes[0].width * 0.62, y: sizes[0].height * 0.72)) } else { sheet = part == "list" ? .list : .maker }
    }
}
