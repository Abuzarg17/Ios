import PDFKit
import SwiftUI

/// Edit PDF: writing, drawing and covering up on the pages of a PDF.
struct EditView: View {
    @StateObject private var files = PdfFiles(single: true)
    @StateObject private var model = EditModel()
    @State private var start: ToolStart

    init(start: ToolStart) { _start = State(initialValue: start) }

    var body: some View {
        Group {
            if let file = files.files.first {
                EditScreen(model: model, job: model.job, file: file, original: files.original, version: files.version, wasSigned: files.isSigned)
                    .task(id: file.id) {
                        do { try await model.open(file, files.docs, tool: start.part?.editTool) } catch is CancellationError {} catch {
                            files.remove(file.id)
                            files.problem = ToolJob.sentence(error)
                        }
                    }
            } else {
                ToolStartView(tool: .edit, title: start.title, message: "Write, draw or put pictures on the pages, fill in a form, or cover up what others shouldn't read.") { files.add($0) }
            }
        }
        .opensPdfs(files)
        .task {
            files.add(start.files)
            start.files = []
        }
        .onDisappear { model.desk.prefs.save() }
    }
}

extension Shortcut {
    /// What Edit PDF begins with when this tile was tapped.
    fileprivate var editTool: EditTool? {
        switch self {
        case .addText: .text
        case .addImage: .image
        case .markUp: .markUp
        case .hide: .hide
        case .blur: .blur
        case .shapes: .shapes
        case .forms: .forms
        default: nil
        }
    }
}

/// The page with what belongs to the tool in use below it.
private struct EditScreen: View {
    @ObservedObject var model: EditModel
    @ObservedObject var job: ToolJob
    var file: OpenPdf
    var original: Doc?
    /// Which version of that is open.
    var version: Date?
    var wasSigned: Bool
    /// Where a picture comes from, and whether it takes the place of the chosen one.
    @State private var source: PickSource?
    @State private var replaces = false
    @State private var asksForPicture = false
    @State private var crops = false
    /// Nil until it is known.
    @State private var traits: PdfTraits?
    /// The pen's slider is held.
    @State private var dot = false

    private var desk: EditDesk { model.desk }

    var body: some View {
        ToolFrame(
            job: job, keeping: keeping, ready: model.isOpen && traits != nil, summary: using?.title ?? file.name, detail: using == nil && file.doc.isEncrypted ? "New file has no password" : nil,
            first: using.map { now in ToolStep(title: now.cancels ? "Cancel" : "Done") { if desk.panel == nil { model.desk.stop() } else { model.desk.finish() } } },
            doing: "Saving", make: model.make, onKept: model.wasKept
        ) {
            GeometryReader { space in
                VStack(spacing: 0) {
                    if model.isOpen { page } else { ProgressView("Opening the PDF").frame(maxWidth: .infinity, maxHeight: .infinity) }
                    if model.isOpen { tools(most: space.size.height * 0.45) }
                }
            }
        }
        .task(id: file.id) {
            guard traits == nil else { return }
            traits = await PdfFile.traits(file.doc)
            if traits?.isSigned == true { model.said = "This PDF is digitally signed. A changed copy has no digital signature." }
        }
        .navigationTitle("Edit PDF")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItemGroup(placement: .topBarTrailing) {
                Button { model.desk.undo() } label: { Image(systemName: "arrow.uturn.backward") }.disabled(!desk.canUndo || job.isBusy).accessibilityLabel("Undo")
                Button { model.desk.redo() } label: { Image(systemName: "arrow.uturn.forward") }.disabled(!desk.canRedo || job.isBusy).accessibilityLabel("Redo")
            }
        }
        .asksBeforeLeaving(desk.unsaved, title: "Leave without saving?", message: "Your changes to this document will be lost.")
        .onChange(of: job.saved) { if $1 { model.wasSaved() } }
        .picksFiles($source, kinds: [.picture]) { if let picture = $0.first { model.picture(picture.url, replace: replaces) } }
        .confirmationDialog(replaces ? "Replace the picture" : "Add a picture", isPresented: asks, titleVisibility: .visible) {
            Button("Photos") { source = .photos }
            Button("Camera") { source = .photo }
            Button("My files") { source = .library }
            Button("Files app") { source = .files }
        }
        .sheet(isPresented: chooses(.shapes)) { EditShapeSheet { model.desk.place(.shape(desk.prefs.shape($0)), with: .shapes) } }
        .sheet(isPresented: chooses(.forms)) { EditFormSheet(model: model) }
        .sheet(item: $model.sharing) { ScanShareSheet(items: $0.urls).ignoresSafeArea().presentationDetents([.medium, .large]) }
        .fullScreenCover(isPresented: $crops) { if let photo = desk.one?.look.photo { EditCrop(photo: photo) { model.desk.crop($0) }.themedPresentation() } }
    }

    private var keeping: Keeping {
        // What another tool signed is still signed.
        let signed = model.isSigned || wasSigned
        return Keeping(
            from: original.map { [$0] } ?? [], replaces: original,
            version: version, lost: lost, pages: { model.pagesLeft }, samePages: true, anew: { model.anew },
            set: { $0.signed = signed }
        )
    }

    /// What goes with the document when the new file takes its place.
    private var lost: String? {
        let attached = traits?.losesFiles == true || model.hasAttachments && !desk.marks.covered.isEmpty
        return SignatureLoss.words(scanned: Library.shared.hasScan(original), signed: traits?.isSigned == true, limited: traits?.isLimited == true, attached: attached)
    }

    /// A tool was tapped that first asks what to put on the page.
    private func chooses(_ tool: EditTool) -> Binding<Bool> {
        Binding { desk.tool == tool && desk.placing == nil && !job.isBusy } set: { if !$0, desk.tool == tool, desk.placing == nil { model.desk.stop() } }
    }

    /// For the tool Image, and to replace a picture.
    private var asks: Binding<Bool> {
        let new = chooses(.image)
        return Binding { asksForPicture || new.wrappedValue } set: {
            if !$0 {
                asksForPicture = false
                new.wrappedValue = false
            }
        }
    }

    // MARK: - The page

    @ViewBuilder
    private var page: some View {
        let count = desk.sizes.count
        EditPage(model: model, zoom: model.zoom, dot: dot)
            .overlay(alignment: .top) { EditSaid(text: $model.said) }
        if let note { Text(note).font(.footnote).foregroundStyle(.secondary).multilineTextAlignment(.center).padding(.horizontal, 16).padding(.vertical, 6).fixedSize(horizontal: false, vertical: true) }
        // The keyboard leaves little room.
        if count > 1, desk.panel != .type {
            HStack(spacing: 8) {
                Button { model.desk.turn(to: desk.page - 1) } label: { Image(systemName: "chevron.backward").frame(width: 44, height: 44) }.disabled(desk.page == 0).accessibilityLabel("Previous page")
                Text("Page \(desk.page + 1) of \(count)").font(.subheadline.weight(.semibold)).monospacedDigit()
                Button { model.desk.turn(to: desk.page + 1) } label: { Image(systemName: "chevron.forward").frame(width: 44, height: 44) }.disabled(desk.page == count - 1).accessibilityLabel("Next page")
            }
        }
    }

    /// What to do next, and what saving does to this page.
    private var note: String? {
        var hint: String?
        if let sketch = desk.sketch {
            hint = !desk.prefs.drawn ? "Draw with one finger. Two fingers move and enlarge the page." : sketch.target != nil ? "Rub out parts of the drawing." : nil
        } else if let placing = desk.placing {
            hint = placing.mark != nil ? "Tap every place that needs one." : "Tap the page where it should go."
        } else if desk.tool == .pageText {
            hint = model.pieces.map { $0.isEmpty ? "No text or pictures were found on this page." : "Tap a text or a picture of the page to change it." } ?? "Looking for text and pictures…"
        } else if desk.tool == .blur { hint = "Drag over the part to blur." } else if desk.tool == .select {
            hint = !desk.framing ? "Drag a frame around the objects." : desk.part == nil ? "Drag over the part of the page you want." : nil
        }
        let covers = desk.marks.covered.contains(desk.page) || desk.tool == .blur || desk.sketch?.covers == true
        let gone = "What you cover is removed for good. This page is saved as a picture, without text to search or copy."
            + (model.notes.fields.contains(desk.page) ? " Its form can't be filled in any more." : "") + (model.notes.comments.contains(desk.page) ? " Its comments go." : "")
            + (model.hasAttachments ? " Files attached to this PDF are left out, too." : "")
        let all = [hint, covers && desk.panel != .type ? gone : nil].compactMap { $0 }
        return all.isEmpty ? nil : all.joined(separator: "\n")
    }

    // MARK: - The tools

    /// What is in use, and whether ending it only puts it away.
    private var using: (title: String, cancels: Bool)? {
        if desk.sketch != nil { return (desk.tool?.title ?? "Erase", false) }
        if desk.panel != nil, let item = desk.alike.first {
            let one = desk.alike.count == 1
            return (item.look.words.map { $0.day == nil ? "Text" : "Date" } ?? (one ? item.spoken : item.look.shape != nil ? "Shapes" : item.spoken), false)
        }
        return desk.tool.map { ($0.title, desk.placing?.mark == nil && $0 != .pageText) }
    }

    private func tools(most: CGFloat) -> some View {
        VStack(spacing: 0) {
            Divider()
            if desk.sketch != nil { EditSketchPanel(model: model, most: most) { dot = $0 } } else if desk.panel == .type, let item = desk.one { EditTypePanel(model: model, item: item).id(item.id) } else if desk.panel != nil {
                EditOptionsPanel(model: model, most: most, onReplace: { ask(replace: true) }, onCrop: { crops = true })
            } else if let piece = model.piece { EditPieceStrip(model: model, piece: piece) } else if desk.tool == .select { EditSelectPanel(model: model) } else if desk.tool != nil { EmptyView() } else if !desk.selected.isEmpty { EditObjectStrip(model: model) } else {
                EditStrip { ForEach(EditTool.allCases, id: \.self) { tool in EditButton(title: tool.title, symbol: tool.symbol) { use(tool) } } }
            }
        }
        .background(Color.card)
    }

    private func use(_ tool: EditTool) {
        replaces = false
        model.desk.choose(tool)
    }

    private func ask(replace: Bool) {
        replaces = replace
        asksForPicture = true
    }
}

/// Something told in passing, over the page.
private struct EditSaid: View {
    @Binding var text: String?

    var body: some View {
        ZStack {
            if let text {
                Text(text).font(.subheadline.weight(.semibold)).multilineTextAlignment(.center)
                    .padding(.horizontal, 16).padding(.vertical, 10)
                    .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                    .padding(12)
                    .onTapGesture { self.text = nil }
                    .transition(.opacity)
            }
        }
        .animation(.default, value: text)
        .task(id: text) {
            guard let text else { return }
            AccessibilityNotification.Announcement(text).post()
            try? await Task.sleep(for: .seconds(4))
            if !Task.isCancelled { self.text = nil }
        }
    }
}
