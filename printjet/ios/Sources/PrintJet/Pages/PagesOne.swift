import SwiftUI

/// One page at a time, large: swipe to the next, and below what can be done with this one.
struct PagesOne: View {
    @ObservedObject var model: PagesModel
    /// The page that shows.
    @Binding var id: Int
    @Environment(\.dismiss) private var dismiss
    @State private var panel: Panel?
    @State private var isCropping = false
    @State private var question: PagesQuestion?
    @State private var isGoing = false
    @State private var typed = ""
    /// After Go to page: the page left, and the one gone to.
    @State private var gone: (from: Int, to: Int)?

    private enum Panel { case size, back }

    var body: some View {
        NavigationStack {
            if let edit = model.edit {
                let at = edit.at(id) ?? 0
                VStack(spacing: 0) {
                    pager(edit).overlay(alignment: .bottom) { PagesNoticeBar(model: model) }
                    PagesSteps(index: at, count: edit.pages.count, onNumber: { isGoing = true }) { id = edit.pages[$0].id }
                    if let gone, gone.to == id, let from = edit.at(gone.from) {
                        Button("Back to page \(from + 1)") { id = gone.from }.font(.subheadline.weight(.semibold)).frame(minHeight: 44)
                    }
                    Divider()
                    tools(edit.pages[at], edit)
                }
                .background(Color.page)
                .navigationTitle("Page \(at + 1)")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItemGroup(placement: .topBarLeading) { PagesUndo(model: model) }
                    ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
                }
            }
        }
        .onAppear { if DemoMode.screen == "tool-pages-crop" { isCropping = true } }
        // Undo took away the page that showed, such as a new one.
        .onChange(of: model.pages.map(\.id)) { old, new in
            guard !new.contains(id) else { return }
            let at = old.firstIndex(of: id) ?? 0
            if let next = new.indices.contains(at) ? new[at] : new.last { id = next } else { dismiss() }
        }
        // The way back goes once another page is turned to, or after a while.
        .onChange(of: id) { if gone?.to != id { gone = nil } }
        .task(id: gone?.to) {
            guard gone != nil, (try? await Task.sleep(for: .seconds(UIAccessibility.isVoiceOverRunning ? 30 : 10))) != nil else { return }
            gone = nil
        }
        .fullScreenCover(isPresented: $isCropping) { PagesCropper(model: model, id: $id).themedPresentation() }
        .asks($question)
        .alert("Go to page", isPresented: $isGoing) {
            TextField("1 to \(model.pages.count)", text: $typed).keyboardType(.numberPad)
            Button("Go") { go() }
            Button("Cancel", role: .cancel) { typed = "" }
        }
    }

    private func go() {
        // In whatever digits the keyboard has.
        let n = Int(typed.compactMap(\.wholeNumberValue).map(String.init).joined()) ?? 0, pages = model.pages
        typed = ""
        guard pages.indices.contains(n - 1) else { return model.say("There are pages 1 to \(pages.count).") }
        let to = pages[n - 1].id
        guard to != id else { return }
        gone = (id, to)
        id = to
    }

    private func pager(_ edit: PagesEdit) -> some View {
        let at = edit.at(id) ?? 0
        return TabView(selection: $id) {
            ForEach(Array(edit.pages.enumerated()), id: \.element.id) { i, page in
                PagesLeaf(page: page, index: i, edit: edit, pictures: model.pictures, isShown: page.id == id, isNear: abs(i - at) <= 1).tag(page.id)
            }
        }
        .tabViewStyle(.page(indexDisplayMode: .never))
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    // MARK: - What can be done with the page

    @ViewBuilder
    private func tools(_ page: PagesPage, _ edit: PagesEdit) -> some View {
        switch panel {
        case nil:
            PagesRow {
                PagesButton("Crop", "crop") { isCropping = true }
                PagesButton("Turn", "rotate.right") { model.turnOne(page.id) }
                PagesButton("Background", "doc.richtext") { panel = .back }
                PagesButton("Page size", "arrow.up.left.and.arrow.down.right") { panel = .size }
                PagesButton("Duplicate", "plus.square.on.square") { model.duplicate([page.id]) }
                PagesButton("Delete", "trash", role: .destructive) { delete(page.id) }
            }
        case .size: titled("Page size") { size(page, edit.pages.count) }
        case .back: titled("Background") { back(page) }
        }
    }

    private func delete(_ id: Int) {
        guard model.pages.count > 1, let at = model.edit?.at(id) else { return question = model.delete([id]) }
        question = PagesQuestion(title: "Delete page \(at + 1)?", message: "Until you save, Undo brings it back.", action: "Delete", isRed: true) {
            let next = model.edit?.next(to: id, without: [id])
            _ = model.delete([id])
            if let next { self.id = next }
        }
    }

    private func titled<Settings: View>(_ title: String, @ViewBuilder _ settings: () -> Settings) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text(title).font(.headline).accessibilityAddTraits(.isHeader)
                Spacer()
                Button("Close", systemImage: "xmark.circle.fill") { panel = nil }.labelStyle(.iconOnly).font(.title3).foregroundStyle(.secondary).frame(width: 44, height: 44)
            }
            settings()
        }
        .padding(.horizontal, 16)
        .padding(.bottom, 12)
    }

    @ViewBuilder
    private func size(_ page: PagesPage, _ count: Int) -> some View {
        let one: Set<Int> = [page.id]
        HStack {
            Text("Paper")
            Spacer()
            Picker("Paper", selection: Binding { page.size } set: { new in model.change { $0.change(one) { $0.size = new } } }) {
                Text("Original size").tag(PagesSize?.none)
                ForEach(PagesSize.allCases) { Text($0.title).tag(Optional($0)) }
            }
            .labelsHidden().remadeForAccent()
        }
        if page.size != nil {
            Toggle(isOn: Binding { page.fit } set: { new in model.change { $0.change(one) { $0.fit = new } } }) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Keep its shape")
                    Text(page.fit ? "White beside the page where the paper has another shape." : "The page is stretched to fill the paper.").font(.footnote).foregroundStyle(.secondary)
                }
            }
        }
        if count > 1 {
            Button("Use for all pages") {
                let text = "All pages: \(page.size?.title ?? "original size")"
                if model.change(nil, { e in e.change(e.ids) { ($0.size, $0.fit) = (page.size, page.fit) } }) { model.say(text, "Undo") { model.undo() } } else { model.say(text) }
            }
            .font(.subheadline.weight(.semibold)).frame(minHeight: 44)
        }
    }

    /// Paper or a colour behind what is on this page.
    @ViewBuilder
    private func back(_ page: PagesPage) -> some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 4) {
                swatch(nil, page)
                ForEach(PagesSheet.allCases) { swatch($0, page) }
            }
        }
        ColourLine(label: "Colour", palette: .form, colour: Binding { if case .plain(let c) = page.back { c } else { nil } } set: { new in
            // A colour being mixed is one step.
            if let new { model.change("back \(page.id)") { $0.change([page.id]) { $0.back = .plain(new) } } }
        }, key: "pagesBack", solid: true)
    }

    private func swatch(_ sheet: PagesSheet?, _ page: PagesPage) -> some View {
        let back = sheet.map(PagesBack.sheet), isOn = page.back == back, shape = RoundedRectangle(cornerRadius: 6, style: .continuous)
        return Button { model.change { $0.change([page.id]) { $0.back = back } } } label: {
            VStack(spacing: 4) {
                PagesSwatch(sheet: sheet).frame(width: 46, height: 62).clipShape(shape)
                    .overlay(shape.strokeBorder(isOn ? Color.brand : Color(uiColor: .separator), lineWidth: isOn ? 3 : 1))
                Text(sheet?.title ?? "Original").font(.caption2.weight(.medium)).lineLimit(1).foregroundStyle(isOn ? Color.brand : .primary)
            }
            .frame(minWidth: 72).padding(.vertical, 4).contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(sheet?.title ?? "Original").accessibilityAddTraits(isOn ? .isSelected : [])
    }
}

/// A piece of a paper, to choose it.
private struct PagesSwatch: View {
    var sheet: PagesSheet?
    @State private var picture: UIImage?

    var body: some View {
        ZStack {
            Color.white
            if let picture { Image(uiImage: picture).resizable() }
        }
        .task {
            guard let sheet else { return }
            picture = try? await aside { UIImage(data: try PagesPress.phone.sheet(sheet).data) }
        }
    }
}

/// A page in the pager, to be enlarged.
private struct PagesLeaf: View {
    var page: PagesPage
    var index: Int
    var edit: PagesEdit
    var pictures: PagesPictures
    var isShown: Bool
    var isNear: Bool
    @StateObject private var zoom = Zoom()

    var body: some View {
        PagesDrawn(page: page, pictures: pictures, edge: 1600, isNear: isNear) { seen, picture in
            let size = seen.shown
            if let picture {
                // At rest the swipes are the pager's.
                ZoomPicture(picture: picture, label: "Page \(index + 1)", zoom: zoom, size: CGSize(width: size.width, height: size.height), canMove: zoom.level > 1, margin: 12) {
                    Canvas { canvas, _ in
                        let from = zoom.toScreen(.zero), k = zoom.scale
                        canvas.clip(to: Path(CGRect(x: from.x, y: from.y, width: size.width * k, height: size.height * k)))
                        canvas.withCGContext { cg in
                            cg.translateBy(x: from.x, y: from.y)
                            PagesLine.draw(PagesSetter.phone.on(index, of: edit.pages.count, size, edit.numbers, edit.footer).lines, in: cg, scale: k)
                        }
                    }
                    .accessibilityHidden(true)
                }
            } else { ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity) }
        }
        .onChange(of: isShown) { zoom.reset() }
    }
}
