import SwiftUI

/// Where the cursor is on a page: in a line, or in a cell of a table.
enum TextFocus: Hashable {
    case line(Int)
    case cell(table: Int, row: Int, column: Int)

    /// The part of the page.
    var part: Int {
        switch self {
        case .line(let id): id
        case .cell(let table, _, _): table
        }
    }
}

/// The part of the page to scroll to; [turn] tells one tap from the next on the same part.
private struct TextGoing: Equatable {
    var part: Int?
    var turn = 0
}

/// The pages of the open document with their text beside them, to correct, copy and save.
struct TextCorrecting: View {
    @ObservedObject var model: GetTextModel
    @ObservedObject var job: ToolJob
    @Binding var page: Int
    @Binding var looking: Bool
    var onLanguages: () -> Void

    /// The part that the cursor is in, or that was tapped on the page.
    @State private var chosen: Int?
    @State private var going = TextGoing()
    @State private var format = TextFormat.pages
    @State private var saving = false
    /// What was chosen in the sheet, and then what is done.
    @State private var picked: TextWay?
    @State private var way: TextWay?
    @State private var copied = false
    @FocusState private var focus: TextFocus?
    @Environment(\.horizontalSizeClass) private var width
    @Environment(\.verticalSizeClass) private var height

    /// Below this the iPhone's reader mostly guessed, as with handwriting.
    private static let hard = 0.6

    private var pages: [TextPage?] { model.edits.pages }
    private var n: Int { min(page, pages.count - 1) }
    private var now: TextPage? { pages[n] }
    private var hasText: Bool { pages.contains { $0?.isEmpty == false } }
    private var kind: TextFormat { model.formats.contains(format) ? format : .pdf }

    var body: some View {
        VStack(spacing: 0) {
            controls
            if let note = model.note { TextNote(text: note) { model.note = nil } }
            Divider()
            // Side by side where the screen is wide or low; the keyboard changes neither, so the cursor stays in its field.
            let layout = width == .regular || height == .compact ? AnyLayout(HStackLayout(spacing: 0)) : AnyLayout(VStackLayout(spacing: 0))
            layout {
                if model.showsPage, let reader = model.reader {
                    TextPagePicture(reader: reader, number: n, page: now, chosen: chosen) { go(to: $0) }
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                    Divider()
                }
                TextFields(page: now, number: n, chosen: $chosen, going: going, focus: $focus, onEdit: { model.edit(n, $0, $1) }, onDone: { focus = nil }) { hint }
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .disabled(job.isBusy)
        // The keyboard needs the room. Empty, not left out: without a bar this would be another view, and the cursor gone.
        .bottomBar { if focus == nil { footer } }
        .toolbar { actions }
        .onChange(of: focus) { _, now in if let now { chosen = now.part } }
        // After the sheet has gone: what follows shows screens of its own.
        .sheet(isPresented: $saving, onDismiss: { (way, picked) = (picked, nil) }) {
            TextSaveView(format: $format, formats: model.formats, notes: notes, replaces: kind == .pages ? model.replaces : nil) { picked = $0 }.themedPresentation()
        }
        .sheet(isPresented: $looking) { TextDetailsView(model: model, job: job).themedPresentation() }
        .savesText($way, model) { try await model.make(kind) }
        .onAppear { if DemoMode.screen == "tool-text-save" { saving = true } }
    }

    // MARK: - Around the page

    private var controls: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 8) {
                language
                tools
                Spacer(minLength: 0)
                turning
            }
            HStack(spacing: 8) {
                language.labelStyle(.iconOnly)
                tools
                Spacer(minLength: 0)
                turning
            }
            Flow(spacing: 8) {
                language
                tools
                turning
            }
        }
        .secondaryActionStyle()
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
    }

    private var language: some View { TextLanguageButton(languages: model.languages, onTap: onLanguages) }

    @ViewBuilder
    private var tools: some View {
        Button { model.togglePage() } label: { Image(systemName: model.showsPage ? "photo.fill" : "photo").frame(minWidth: 22, minHeight: 30) }
            .accessibilityLabel("Show the page")
            .accessibilityAddTraits(model.showsPage ? .isSelected : [])
        // Names can only be looked for in there, so with the AI it opens for any text.
        Button { looking = true } label: { Image(systemName: "text.magnifyingglass").frame(minWidth: 22, minHeight: 30) }
            .accessibilityLabel("Details in the text")
            .disabled(model.details.isEmpty && !(Claude.isAvailable && hasText))
    }

    @ViewBuilder
    private var turning: some View {
        if pages.count > 1 { TextPageSwitch(page: Binding(get: { n }, set: { show($0) }), pages: pages.count) }
    }

    @ViewBuilder
    private var hint: some View {
        if now == nil {
            TextHint(text: "This page isn’t read yet.", action: "Read the rest") { model.readRest() }
        } else if now?.isEmpty == true {
            TextHint(text: "There is no text on this page.")
        } else if Claude.isAvailable, now?.source == .phone, now?.sure ?? 1 < Self.hard {
            TextHint(text: "This page was hard to read. The AI may read it better, also handwriting.", action: "Read with AI") { model.readWithAI([n]) }
        }
    }

    @ToolbarContentBuilder
    private var actions: some ToolbarContent {
        ToolbarItemGroup(placement: .topBarTrailing) {
            // To the page that changes: on another one, nobody would see what happened.
            Button { model.undo().map(show) } label: { Image(systemName: "arrow.uturn.backward") }.accessibilityLabel("Undo").disabled(!model.edits.canUndo || job.isBusy)
            Button { model.redo().map(show) } label: { Image(systemName: "arrow.uturn.forward") }.accessibilityLabel("Redo").disabled(!model.edits.canRedo || job.isBusy)
            Menu {
                if pages.count > 1 {
                    Button { copy(now?.text ?? "") } label: { Label("Copy this page", systemImage: "doc.on.doc") }.disabled(now?.isEmpty != false)
                }
                Button { model.readAgain() } label: { Label("Read again", systemImage: "arrow.clockwise") }.disabled(model.edits.pictures.isEmpty)
                if Claude.isAvailable {
                    if pages.count > 1 { Button { model.readWithAI([n]) } label: { Label("Read this page with AI", systemImage: "sparkles") } }
                    Button { model.readWithAI(Array(pages.indices)) } label: { Label(pages.count > 1 ? "Read all pages with AI" : "Read with AI", systemImage: "sparkles") }
                }
                if model.canType { Button { model.askToType() } label: { Label("Type the handwriting", systemImage: "character.cursor.ibeam") } }
            } label: { Image(systemName: "ellipsis.circle") }
                .accessibilityLabel("More")
                .disabled(job.isBusy)
        }
    }

    private var footer: some View {
        VStack(alignment: .leading, spacing: 10) {
            if let what = job.doing {
                HStack(spacing: 12) {
                    ProgressView()
                    Text("\(what)…").font(.subheadline.weight(.semibold))
                    Spacer(minLength: 0)
                    Button("Stop") { model.stop() }.font(.subheadline.weight(.semibold))
                }
                .frame(minHeight: 44)
                if let part = job.progress { ProgressView(value: part) }
            } else {
                HStack(spacing: 12) {
                    VStack(alignment: .leading, spacing: 1) {
                        Text(model.work?.name ?? "").font(.subheadline.weight(.semibold)).lineLimit(2)
                        if model.edits.changed { Text("Corrected, not saved").font(.footnote).foregroundStyle(.secondary) }
                    }
                    Spacer(minLength: 0)
                    Button { copy(pages.joined) } label: { Text(copied ? "Copied" : "Copy").frame(minHeight: 24) }.secondaryActionStyle()
                    Button { saving = true } label: { Text("Save").font(.headline).frame(minWidth: 56, minHeight: 24) }.primaryActionStyle()
                }
                .controlSize(.large)
                .disabled(!hasText)
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .task(id: copied) {
            try? await Task.sleep(for: .seconds(2))
            if !Task.isCancelled { copied = false }
        }
    }

    // MARK: - What is done

    private func show(_ other: Int) {
        guard other != n else { return }
        (page, chosen, focus) = (other, nil, nil)
    }

    /// A line was tapped on the page.
    private func go(to part: Int) {
        (chosen, going) = (part, TextGoing(part: part, turn: going.turn + 1))
        guard case .piece? = now?.parts.first(where: { $0.id == part }) else { return focus = nil }
        // It may still have to be scrolled to: a field that isn't there can't have the cursor.
        Task {
            try? await Task.sleep(for: .milliseconds(80))
            if chosen == part { focus = .line(part) }
        }
    }

    private func copy(_ text: String) {
        UIPasteboard.general.string = text
        copied = true
    }

    private var notes: [String] {
        let fixed = model.edits.fixed
        var out: [String] = []
        if model.work?.mayChange == false { out.append("The owner of this PDF doesn’t allow changing its pages.") }
        if kind == .pages, !fixed.isEmpty {
            out.append("\(GetTextModel.named(fixed)) \(fixed.count == 1 ? "keeps" : "keep") the words that are printed there. Corrections and handwriting go into the other formats.")
        }
        if model.work?.typed == true { out.append(TextWork.noPassword) }
        return out
    }
}

/// Something to know, above the text; it goes when it is closed.
private struct TextNote: View {
    var text: String
    var onClose: () -> Void

    var body: some View {
        HStack(spacing: 8) {
            Image(systemName: "info.circle").foregroundStyle(Color.brand)
            Text(text).font(.subheadline).frame(maxWidth: .infinity, alignment: .leading)
            Button(action: onClose) { Image(systemName: "xmark").font(.footnote.weight(.semibold)).frame(width: 44, height: 44) }.accessibilityLabel("Close")
        }
        .padding(.leading, 16)
        .padding(.trailing, 4)
        .background(Color.brand.opacity(0.1))
    }
}

private struct TextHint: View {
    var text: String
    var action: String?
    var onTap: () -> Void = {}

    var body: some View {
        Card {
            VStack(alignment: .leading, spacing: 10) {
                Text(text).font(.subheadline)
                if let action { Button(action, action: onTap).secondaryActionStyle() }
            }
            .padding(16)
        }
        .padding(16)
    }
}

/// "2 of 5" between two arrows.
struct TextPageSwitch: View {
    @Binding var page: Int
    var pages: Int

    var body: some View {
        HStack(spacing: 8) {
            Button { page -= 1 } label: { Image(systemName: "chevron.left").frame(minWidth: 20, minHeight: 30) }.accessibilityLabel("Page before").disabled(page == 0)
            Text("\(page + 1) of \(pages)").font(.subheadline).monospacedDigit().accessibilityLabel("Page \(page + 1) of \(pages)")
            Button { page += 1 } label: { Image(systemName: "chevron.right").frame(minWidth: 20, minHeight: 30) }.accessibilityLabel("Next page").disabled(page >= pages - 1)
        }
    }
}

// MARK: - The page

/// The page with a frame around each line of its text; the chosen one comes near.
private struct TextPagePicture: View {
    var reader: TextReader
    var number: Int
    var page: TextPage?
    var chosen: Int?
    var onChoose: (Int) -> Void
    @StateObject private var zoom = Zoom(most: 6)
    /// Nil in it: the page can't be drawn.
    @State private var drawn: (number: Int, picture: UIImage?)?

    var body: some View {
        GeometryReader { frame in
            ZStack {
                Color(uiColor: .secondarySystemBackground)
                if let drawn, drawn.number == number {
                    if let picture = drawn.picture {
                        ZoomPicture(picture: picture, label: "Page \(number + 1). Tap a line to correct it.", zoom: zoom, margin: 8, onTap: { tap($0, picture.size) }) { frames(picture.size) }
                            .onChange(of: chosen, initial: true) { near(picture.size, frame.size) }
                            .onChange(of: frame.size) { near(picture.size, frame.size) }
                    } else { Text("This page can’t be shown.").font(.subheadline).foregroundStyle(.secondary) }
                } else { ProgressView() }
            }
        }
        .task(id: number) {
            let new = await reader.picture(number, edge: 1800).map { UIImage(cgImage: $0) }
            if !Task.isCancelled { drawn = (number, new) }
        }
    }

    private func frames(_ size: CGSize) -> some View {
        Canvas { c, _ in
            for part in page?.parts ?? [] {
                let place = part.box.on(size), from = zoom.toScreen(place.origin), to = zoom.toScreen(CGPoint(x: place.maxX, y: place.maxY))
                let path = Path(CGRect(x: from.x, y: from.y, width: to.x - from.x, height: to.y - from.y)), on = part.id == chosen
                if on { c.fill(path, with: .color(.brand.opacity(0.18))) }
                c.stroke(path, with: .color(.brand.opacity(on ? 1 : 0.4)), lineWidth: on ? 2 : 1)
            }
        }
        .accessibilityHidden(true)
    }

    /// A finger is wider than a line of small print, so a little beside it counts, too.
    private func tap(_ p: CGPoint, _ size: CGSize) {
        var nearest: (id: Int, far: CGFloat)?
        for part in page?.parts ?? [] {
            let box = part.box.on(size), x: CGFloat = max(box.minX - p.x, p.x - box.maxX, 0), y: CGFloat = max(box.minY - p.y, p.y - box.maxY, 0)
            let far: CGFloat = (x * x + y * y).squareRoot() * zoom.scale
            if far < nearest?.far ?? 16 { nearest = (part.id, far) }
        }
        if let nearest { onChoose(nearest.id) }
    }

    /// In the next moment: the picture takes its new frame first.
    private func near(_ size: CGSize, _ frame: CGSize) {
        let box = page?.parts.first { $0.id == chosen }?.box
        Task { if let box { zoom.show(box, on: size, in: frame) } else { zoom.reset() } }
    }
}

private extension TextBox {
    /// On a picture of [size].
    func on(_ size: CGSize) -> CGRect {
        let wide = Double(size.width), high = Double(size.height)
        return CGRect(x: left * wide, y: top * high, width: width * wide, height: height * high)
    }
}

private extension Zoom {
    /// Brings a place on the picture into the middle, as large as fits, but not larger than is pleasant to read.
    func show(_ box: TextBox, on size: CGSize, in frame: CGSize) {
        reset()
        let place = box.on(size), wide: CGFloat = place.width * scale, high: CGFloat = place.height * scale
        guard wide > 0, high > 0, frame.width > 0 else { return }
        let at = toScreen(CGPoint(x: place.midX, y: place.midY)), fits: CGFloat = min(frame.width * 0.94 / wide, frame.height * 0.4 / high)
        by(max(1, fits), around: at, pan: CGPoint(x: frame.width / 2 - at.x, y: frame.height / 2 - at.y))
    }
}

// MARK: - Its text

/// The lines and tables of a page, one below the other, to write in; [hint] stands above them.
private struct TextFields<Hint: View>: View {
    var page: TextPage?
    var number: Int
    @Binding var chosen: Int?
    var going: TextGoing
    var focus: FocusState<TextFocus?>.Binding
    var onEdit: (String?, (TextPage) -> TextPage) -> Void
    var onDone: () -> Void
    @ViewBuilder var hint: Hint

    var body: some View {
        GeometryReader { frame in
            ScrollViewReader { scroll in
                ScrollView {
                    LazyVStack(spacing: 0) {
                        hint
                        ForEach(page?.parts ?? []) { part in
                            switch part {
                            case .piece(let p): line(p)
                            case .table(let t):
                                TextTableEditor(table: t, width: frame.size.width - 24, focus: focus, onMark: { chosen = t.id }) { new, what in
                                    onEdit(what) { page in new.map { page.with(.table($0)) } ?? page.without(t.id) }
                                }
                                .padding(12)
                            }
                        }
                    }
                    .padding(.bottom, 16)
                }
                .scrollDismissesKeyboard(.interactively)
                // Not animated: the cursor comes next, and it needs the field to be there.
                .onChange(of: going) { _, now in if let part = now.part { scroll.scrollTo(part, anchor: .center) } }
            }
        }
        // Another page begins at its top.
        .id(number)
        .background(Color.card)
        .toolbar {
            ToolbarItemGroup(placement: .keyboard) {
                Spacer()
                Button("Done", action: onDone)
            }
        }
    }

    private func line(_ p: TextPiece) -> some View {
        VStack(spacing: 0) {
            TextField("Empty line", text: Binding(get: { p.text }, set: { text in
                onEdit("line \(p.id)") { page in
                    var new = p
                    new.text = text
                    return page.with(.piece(new))
                }
            }), axis: .vertical)
                .focused(focus, equals: .line(p.id))
                .autocorrectionDisabled()
                .textInputAutocapitalization(.never)
                .padding(.horizontal, 16)
                .padding(.vertical, 10)
                .frame(minHeight: 44)
                .background(chosen == p.id ? Color.brand.opacity(0.14) : .clear)
            Divider().padding(.leading, 16)
        }
    }
}
