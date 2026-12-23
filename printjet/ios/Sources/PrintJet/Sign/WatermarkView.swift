import SwiftUI

/// Watermark: a text across the pages, how it looks, and which pages get it.
struct WatermarkView: View {
    /// A page as it is drawn.
    private struct Shown {
        var page: Int
        /// None if it can't be drawn.
        var picture: UIImage?
    }

    @StateObject private var files = PdfFiles(single: true)
    @StateObject private var job = ToolJob()
    @State private var start: ToolStart
    @State private var source: PickSource?
    @State private var look = WatermarkLook()
    @State private var tile: WatermarkTile?
    @State private var page = 0
    @State private var sizes: [CGSize] = []
    @State private var shown: Shown?
    /// Nil until it is known.
    @State private var traits: PdfTraits?
    /// How the last one looked that was made, as its note.
    @AppStorage("watermark look") private var last = ""

    init(start: ToolStart) {
        _start = State(initialValue: start)
        _page = State(initialValue: start.page)
    }

    var body: some View {
        Group {
            if let file = files.files.first { frame(file) } else {
                ToolStartView(tool: .watermark, title: "Watermark", message: "Put a text such as COPY across the pages of a PDF.") { files.add($0) }
            }
        }
        .opensPdfs(files)
        .picksFiles($source, kinds: Tool.watermark.takes) { files.add($0) }
        .task {
            files.add(start.files)
            start.files = []
            // Coming back from a page on top of this one must not undo what was set.
            guard look == WatermarkLook() else { return }
            if let before = WatermarkLook(note: last).flatMap({ WatermarkLook(note: $0.habit) }) {
                // An earlier version kept the text too.
                last = before.note
                look = before
            }
            if DemoMode.isOn { look.text = "COPY" }
        }
    }

    private func frame(_ file: OpenPdf) -> some View {
        let original = files.original, count = look.words.isEmpty ? 0 : look.pages?.count ?? file.pages
        return ToolFrame(
            job: job,
            keeping: Keeping(from: files.docs, replaces: original, version: files.version, lost: lost(original), samePages: true, anew: { [] }, set: { [signed = original?.signed == true] in $0.signed = signed }),
            ready: count > 0 && traits != nil, summary: count == 0 ? "No watermark yet" : count == 1 ? "On 1 page" : "On \(count) pages", detail: file.hadPassword ? "New file has no password" : nil,
            doing: "Adding the watermark", make: { try await make(file) }
        ) {
            ScrollView {
                VStack(spacing: 12) {
                    preview.frame(height: 320)
                    SignaturePages(page: page, count: file.pages) { page = $0 }
                    Card {
                        TextField("Watermark text, such as COPY", text: $look.text)
                            .submitLabel(.done)
                            .padding(16)
                            .onChange(of: look.text) { if look.text.count > WatermarkLook.longest { look.text = String(look.text.prefix(WatermarkLook.longest)) } }
                    }
                    if file.pages > 1 { pages(file) }
                    looks
                    Card { ChosenPdf(file: file) { source = .library } }
                    if traits?.isSigned == true { ToolHint("This PDF is digitally signed. That can't hold for a changed copy, so the copy has no digital signature.") }
                }
                .padding(16)
            }
            .scrollDismissesKeyboard(.interactively)
        }
        .navigationTitle("Watermark")
        .navigationBarTitleDisplayMode(.inline)
        .asksBeforeLeaving(!look.words.isEmpty && !job.saved)
        .onChange(of: look) { job.saved = false }
        .onChange(of: file.id) {
            (page, look.pages, shown, sizes, traits) = (0, nil, nil, [], nil)
            job.saved = false
        }
        .task(id: file.id) {
            sizes = await PageDrawing.shared.sizes(file.doc)
            if !sizes.isEmpty, !sizes.indices.contains(page) { page = 0 }
            traits = await PdfFile.traits(file.doc)
        }
        .task(id: "\(file.id) \(page)") {
            let picture = await PageDrawing.shared.picture(file.doc, page, edge: 1200)
            if !Task.isCancelled { shown = Shown(page: page, picture: picture) }
        }
        .task(id: look.letters) {
            let look = look
            let new = try? await aside { look.tile() }
            if !Task.isCancelled { tile = new }
        }
    }

    // MARK: - The page

    private var preview: some View {
        ZStack {
            if let shown, shown.page == page, sizes.indices.contains(page) {
                Image(uiImage: shown.picture ?? UIImage()).resizable().aspectRatio(sizes[page], contentMode: .fit)
                    .overlay { if let tile, look.isOn(page) { Canvas { c, area in draw(tile, sizes[page], in: c, area) } } }
                    .clipped()
                    .background(.white)
                    .shadow(color: .black.opacity(0.15), radius: 4, y: 1)
                if shown.picture == nil { PageNotShown() }
            } else { ProgressView() }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .accessibilityElement()
        .accessibilityLabel("Page \(page + 1), " + (look.isOn(page) ? "with the watermark" : "without a watermark"))
    }

    private func draw(_ tile: WatermarkTile, _ size: CGSize, in c: GraphicsContext, _ area: CGSize) {
        let k = area.width / size.width, text = c.resolve(Image(uiImage: tile.picture)), room = tile.picture.size
        for place in look.places(size.width, size.height, word: PdfSize(width: tile.size.width, height: tile.size.height)) {
            var c = c
            c.opacity = look.opacity
            c.translateBy(x: place.x * k, y: place.y * k)
            c.rotate(by: .degrees(WatermarkLook.angle))
            c.scaleBy(x: k, y: k)
            c.draw(text, in: CGRect(x: -room.width / 2, y: -room.height / 2, width: room.width, height: room.height))
        }
    }

    // MARK: - The settings

    private func pages(_ file: OpenPdf) -> some View {
        Card {
            Toggle("On page \(page + 1)", isOn: Binding { look.pages?.contains(page) != false } set: { _ in look.turn(page, of: file.pages) }).padding(16)
            Divider().padding(.leading, 16)
            HStack {
                Button("All pages") { look.pages = nil }.disabled(look.pages == nil)
                Spacer()
                Button("No pages") { look.pages = [] }.disabled(look.pages?.isEmpty == true)
            }
            .font(.subheadline.weight(.semibold))
            .frame(minHeight: 44)
            .padding(.horizontal, 16)
        }
    }

    private var looks: some View {
        Card {
            LabeledContent("Font") {
                Picker("Font", selection: $look.face) { ForEach(WatermarkLook.faces, id: \.self) { Text(PageFont(rawValue: $0)?.title ?? $0).tag($0) } }.labelsHidden().remadeForAccent()
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 8)
            Divider().padding(.leading, 16)
            VStack(alignment: .leading, spacing: 14) {
                ColourLine(label: "Colour", palette: .ink, colour: Binding { look.color } set: { if let new = $0 { look.color = new } }, key: "signature", solid: true)
                SignatureSlider(label: "Size", value: $look.size, range: WatermarkLook.sizes, shown: "\(Int(look.size.rounded())) pt")
                SignatureSlider(label: "Opacity", value: $look.opacity, range: WatermarkLook.opacities, shown: "\(Int((look.opacity * 100).rounded()))%")
                SignatureSlider(label: "Spacing", value: $look.spacing, range: WatermarkLook.spacings, shown: "\(Int(look.spacing.rounded())) pt")
            }
            .padding(16)
        }
    }

    private func lost(_ original: Doc?) -> String? {
        SignatureLoss.words(scanned: Library.shared.hasScan(original), signed: traits?.isSigned == true, limited: traits?.isLimited == true, attached: traits?.losesFiles == true, edited: Library.shared.isEdited(original), locked: files.files.first?.hadPassword)
    }

    private func make(_ file: OpenPdf) async throws -> [URL] {
        let look = look
        let made = try await PdfFile.drawnOn(file.doc, file.name, "(watermark)", job: job) { pdf, step in
            let word = try look.word()
            try pdf.mark(look, word: word.page, size: word.size, step: step)
        }
        last = look.habit
        return [made]
    }
}

private extension WatermarkLook {
    /// What its picture depends on.
    var letters: [String] { [words, face, "\(color.value)", "\(size)"] }
}
