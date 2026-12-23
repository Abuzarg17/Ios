import SwiftUI
import UIKit

/**
 Scan document: the camera or photos, then the pages with their colours, crop, clean-up, size and order,
 then Print, Share or Save as one PDF. A scan from My files opens here again with its pages.

 Opened from Home and Files, and from the print screen's "+" menu ([Mode.append]: the pages are added
 to the open job, and are kept nowhere).
 */
struct DocScanView: View {
    enum Mode { case print, append }

    var mode: Mode = .print
    var start = ToolStart(tool: .docScan)
    /// In the print screen's sheet there is no tab around it.
    @StateObject private var own = Navigator()

    var body: some View {
        if mode == .append { DocScanDesk(mode: mode, start: start).environmentObject(own) } else { DocScanDesk(mode: mode, start: start) }
    }
}

private struct DocScanDesk: View {
    enum Sheet: Identifiable {
        case size, order, password
        var id: Self { self }
    }

    enum Question { case leave, leaveCrop, all, revert, delete, clear }

    var mode: DocScanView.Mode
    var start: ToolStart
    @EnvironmentObject private var state: AppState
    @EnvironmentObject private var nav: Navigator
    @Environment(\.dismiss) private var dismiss
    @StateObject private var model: DocScanModel
    @StateObject private var job = ToolJob()
    @State private var source: PickSource?
    @State private var showCamera = false
    @State private var cameraBlocked = false
    @State private var sheet: Sheet?
    @State private var question: Question?
    @State private var comparing = false
    /// The slider's value while a finger is on it.
    @State private var strength: Int?
    /// The offer that shows: a moment after the change, not under the finger.
    @State private var offered = false
    @State private var started = false
    @State private var depth = 0

    init(mode: DocScanView.Mode, start: ToolStart) {
        self.mode = mode
        self.start = start
        _model = StateObject(wrappedValue: DocScanModel(forJob: mode == .append))
    }

    var body: some View {
        Group {
            if model.crop != nil {
                ScanCropView(model: model) { if model.crop?.isChanged == true { question = .leaveCrop } else { model.dropCrop() } }
            } else if model.pages.isEmpty { empty } else { review }
        }
        .background(Color.page)
        .navigationTitle(title)
        .navigationBarTitleDisplayMode(.inline)
        // The pages and their tools need the room.
        .toolbar(.hidden, for: .tabBar)
        .navigationBarBackButtonHidden(asksToLeave || model.crop != nil)
        .toolbar { if model.crop == nil { bar } }
        .interactiveDismissDisabled(!model.pages.isEmpty || model.isAdding)
        .fullScreenCover(isPresented: $showCamera) { camera }
        .picksFiles($source, kinds: [.picture], many: true) { model.add($0) }
        .sheet(item: $sheet) { which in
            NavigationStack {
                switch which {
                case .size: ScanSizeSheet(model: model)
                case .order: ScanOrderSheet(model: model)
                case .password: ScanPasswordSheet(model: model)
                }
            }
            .presentationDetents(which == .size ? [.medium, .large] : [.large])
        }
        .modifier(DocScanQuestions(model: model, question: $question, cameraBlocked: $cameraBlocked, waits: job.isBusy || sheet != nil || source != nil || showCamera, leave: leave, deletePage: deletePage))
        .task { await begin() }
        .onAppear { depth = nav.path.count }
        // Left with Back; a screen on top of this one leaves it as it is.
        .onDisappear { if nav.path.count < depth { model.close() } }
        .onChange(of: model.pages) { job.saved = false }
        .onChange(of: model.message) { _, text in if let text { AccessibilityNotification.Announcement(text).post() } }
        .task(id: model.offer) {
            offered = false
            guard model.offer != nil, (try? await Task.sleep(for: .milliseconds(400))) != nil else { return }
            withAnimation { offered = true }
        }
    }

    private var title: String {
        if model.crop != nil { return "Crop" }
        if let doc = model.editing { return doc.name }
        return model.pages.count > 1 ? "\(model.pages.count) pages" : "Scan document"
    }

    // MARK: - Coming and going

    private func begin() async {
        guard !started else { return }
        started = true
        if CameraDemo.isOn { return showCamera = true }
        if DocScanDemo.part != nil { return await demo() }
        if !start.files.isEmpty { return model.open(start.files, at: start.page) }
        guard model.pages.isEmpty, !model.isAdding, ScanSession.cameraAvailable else { return }
        // After the push or sheet has settled: one presentation at a time.
        try? await Task.sleep(for: .milliseconds(400))
        openCamera()
    }

    private var asksToLeave: Bool { model.losesWork && !job.saved }

    private func leave() {
        // A print job or My files doesn't get it afterwards.
        job.stop()
        if model.editing != nil { model.discard() } else if mode == .append { model.close() }
        dismiss()
    }

    private func openCamera(instead page: DocScanPage? = nil) {
        guard model.readyForCamera(instead: page) else { return }
        Task { if await DocScanCamera.requestAccess() { showCamera = true } else { (cameraBlocked, _) = (true, model.cameraClosed()) } }
    }

    @ViewBuilder
    private var camera: some View {
        if CameraDemo.isOn || CameraChoice.chosen() == .own {
            // Another tool can take over only while there is nothing to lose here.
            CameraScreen(mode: CameraDemo.mode ?? .documents, limit: model.isRetaking ? 1 : CameraShot.most, strip: CameraDemo.isOn || mode == .print && model.pages.isEmpty && model.editing == nil ? CameraMode.here : []) { used, shots in
                let files = CameraShot.files(shots)
                if used != .documents, used == .qr || !files.isEmpty {
                    showCamera = false
                    model.cameraClosed()
                    afterCamera { nav.camera(used, files) }
                } else if files.isEmpty { cancelled() } else {
                    showCamera = false
                    model.add(files, camera: true)
                }
            }
        } else {
            DocScanCamera(onScan: { scan in
                showCamera = false
                model.add(scan)
            }, onCancel: cancelled)
            .ignoresSafeArea()
        }
    }

    /// Nothing scanned: back to where Scan document was tapped.
    private func cancelled() {
        showCamera = false
        model.cameraClosed()
        guard model.pages.isEmpty, model.editing == nil else { return }
        afterCamera { if model.pages.isEmpty, !model.isBusy { dismiss() } }
    }

    /// Once the camera has gone from the screen.
    private func afterCamera(_ then: @escaping () -> Void) {
        Task {
            try? await Task.sleep(for: .milliseconds(450))
            then()
        }
    }

    private func deletePage() {
        guard let page = model.page else { return }
        if model.editing != nil, model.pages.count == 1 {
            model.deleteDocument()
            // The document's own screen would only say that it is gone.
            if nav.path.count >= 2, case .doc = nav.path[nav.path.count - 2] { nav.path.removeLast(2) } else { dismiss() }
        } else { withAnimation { model.remove(page) } }
    }

    // MARK: - No pages

    @ViewBuilder
    private var empty: some View {
        if let busy = model.busy {
            ProgressView(busy).frame(maxWidth: .infinity, maxHeight: .infinity)
        } else {
            ScrollView {
                EmptyStateView(symbol: "doc.viewfinder", title: "No pages yet", message: "Scan paper with the camera. The edges are found and each page is straightened.") {
                    if ScanSession.cameraAvailable { Button("Scan") { openCamera() }.primaryActionStyle() }
                    Button("From photos") { source = .photos }.secondaryActionStyle()
                    Button("From My files") { source = .library }.secondaryActionStyle()
                }
                if let message = model.message { ToolHint(message).padding(16) }
            }
            .defaultScrollAnchor(.center)
        }
    }

    // MARK: - The bar at the top

    @ToolbarContentBuilder
    private var bar: some ToolbarContent {
        if mode == .append {
            ToolbarItem(placement: .cancellationAction) { Button("Cancel") { if model.pages.isEmpty, !model.isAdding { leave() } else { question = .leave } } }
        } else if asksToLeave {
            ToolbarItem(placement: .cancellationAction) { Button { question = .leave } label: { Image(systemName: "chevron.backward") }.tint(.primary).accessibilityLabel("Back") }
        }
        if !model.pages.isEmpty {
            ToolbarItem(placement: .primaryAction) {
                Menu {
                    if mode == .print {
                        // They get a copy, which wouldn't be as private as these pages.
                        if !model.isPrivate {
                            Section {
                                ForEach([Tool.text, .sign, .watermark, .ask].filter(\.isHere)) { tool in Button { hand(to: tool) } label: { Label(tool.title, systemImage: tool.symbol) } }
                            }
                        }
                        if model.editing == nil {
                            Button { sheet = .password } label: { Label(model.password == nil ? "Set password" : "Change password", systemImage: "lock") }
                            if model.password != nil { Button { model.password = nil } label: { Label("Remove password", systemImage: "lock.open") } }
                        }
                    }
                    if model.pages.contains(where: { !$0.fixes.isEmpty || $0.unrolled != nil }) { Button { question = .revert } label: { Label("Revert the clean-up", systemImage: "arrow.uturn.backward") } }
                    if model.editing == nil { Button(role: .destructive) { question = .clear } label: { Label("Remove all pages", systemImage: "trash") } }
                } label: { Label("More", systemImage: "ellipsis.circle") }
                    .disabled(model.isBusy || job.isBusy)
            }
        }
    }

    /// The pages as a PDF in another tool; they stay here.
    private func hand(to tool: Tool) {
        job.run("Making the PDF") {
            let lock = model.password
            model.password = nil
            defer { model.password = lock }
            let made = try await model.makePDF(full: true, job)
            nav.open(tool, made.map { ToolFile(url: $0) })
        }
    }

    // MARK: - The pages

    private var review: some View {
        ToolFrame(job: job, keeping: keeping, ready: !model.isBusy, summary: summary, detail: model.password == nil ? nil : "With a password",
                  first: mode == .append ? ToolStep(title: model.pages.count == 1 ? "Add page" : "Add \(model.pages.count) pages") { job.run("Making the PDF", printPages) } : nil,
                  prints: printPages, doing: "Making the PDF", make: { try await model.makePDF(full: true, job) },
                  onKept: { _ in
                      model.isKept()
                      model.close()
                  }) {
            VStack(spacing: 0) {
                if let message = model.message { ScanNote(message) { model.message = nil }.padding([.horizontal, .top], 8) }
                pager
                place
                Divider()
                switch model.panel {
                case .colour: ScanColourPanel(model: model, strength: $strength, comparing: $comparing).disabled(model.isBusy)
                case .cleanUp: ScanCleanUpPanel(model: model, comparing: $comparing).disabled(model.isBusy)
                default: tools.disabled(model.isBusy)
                }
            }
            .animation(.default, value: model.panel)
            .onChange(of: model.panel) { (comparing, strength) = (false, nil) }
        }
    }

    private var summary: String { "\(model.pages.count) \(model.pages.count == 1 ? "page" : "pages")" }

    private var keeping: Keeping {
        let model = model
        return Keeping(from: model.sources, kind: .scans, replaces: Library.shared[model.editing?.id], version: model.editing?.changed, side: { model.side }, pages: { model.order }, set: { doc in
            // Its pages can be edited again only if they lie beside it.
            doc.scanned = MainActor.assumeIsolated { model.side != nil }
        })
    }

    private func printPages() async throws {
        let files = try await model.makePDF(full: false, job)
        guard let file = files.first, let data = try? Data(contentsOf: file, options: .alwaysMapped), let doc = PrintDocument.pdf(data, title: model.editing?.name ?? "Scanned document") else { throw LibraryError("The pages couldn't be made into a PDF.") }
        try Task.checkCancellation()
        doc.origin = PrintOrigin(docs: Library.shared.origin(of: model.sources).docs, isPrivate: model.isPrivate)
        guard mode == .print else {
            state.append(doc)
            return leave()
        }
        // The scan's paper, and black ink only when all pages are grey.
        var options = state.newDocumentOptions
        let sizes = Set(model.pages.map(\.size))
        if sizes.count == 1, let paper = sizes.first??.paper { options.paper = paper }
        if model.pages.allSatisfy({ [.blackWhite, .greyscale].contains($0.look.filter) }) { options.color = .grayscale }
        state.open(doc, temporaryOptions: options)
    }

    private var pager: some View {
        TabView(selection: $model.current) {
            ForEach(Array(model.pages.enumerated()), id: \.element.id) { i, page in
                ScanPageView(page: seen(page), edge: 1800, label: "Page \(i + 1) of \(model.pages.count)")
                    .padding(.horizontal, 16)
                    .padding(.vertical, 12)
                    .tag(Optional(page.id))
            }
        }
        .tabViewStyle(.page(indexDisplayMode: .never))
        .overlay(alignment: .top) { if let busy = model.busy { ScanBusy(busy, stop: model.canStop ? { model.stop() } : nil).padding(8) } }
    }

    /// The page as it is to show now.
    private func seen(_ page: DocScanPage) -> DocScanPage {
        guard page.id == model.current else { return page }
        if comparing { return model.panel == .cleanUp ? page.flattened(nil).with { $0.fixes = [] } : page.with { $0.look = .plain } }
        return strength.map { s in page.with { $0.look.strength = s } } ?? page
    }

    /// Below the pages: on them it would cover what stands at the top.
    private var place: some View {
        let i = model.pages.firstIndex { $0.id == model.current } ?? 0
        let page = Text("Page \(i + 1) of \(model.pages.count)").font(.subheadline.weight(.semibold)).monospacedDigit().foregroundStyle(.secondary).lineLimit(1)
        return ViewThatFits(in: .horizontal) {
            HStack(spacing: 8) {
                page
                Spacer(minLength: 0)
                applyToAll
                order
            }
            VStack(spacing: 0) {
                HStack(spacing: 8) {
                    page
                    Spacer(minLength: 0)
                    order
                }
                applyToAll
            }
        }
        .padding(.horizontal, 16)
        .frame(minHeight: 44)
    }

    @ViewBuilder
    private var applyToAll: some View {
        if offered, model.offer != nil, !model.isBusy {
            Button { question = .all } label: { Label("Apply to all", systemImage: "square.on.square").font(.subheadline.weight(.semibold)).lineLimit(1) }
                .buttonStyle(.borderedProminent)
                .buttonBorderShape(.capsule)
                .controlSize(.small)
                // As high as a finger needs it.
                .frame(minHeight: 44)
                .contentShape(Rectangle())
                .transition(.opacity)
        }
    }

    @ViewBuilder
    private var order: some View {
        if model.pages.count > 1 {
            Button { sheet = .order } label: { Label("Order", systemImage: "arrow.up.arrow.down").font(.subheadline.weight(.semibold)).lineLimit(1).frame(minHeight: 44) }
                .disabled(model.isBusy)
        }
    }

    private var tools: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 4) {
                Menu {
                    if ScanSession.cameraAvailable { Button { openCamera() } label: { Label("Scan more", systemImage: "doc.viewfinder") } }
                    Button { source = .photos } label: { Label("From photos", systemImage: "photo") }
                    Button { source = .library } label: { Label("From My files", systemImage: "folder") }
                } label: { BarLabel(title: "Add", symbol: "plus").frame(width: 76) }
                tool("Colour", "circle.lefthalf.filled") { _ in model.panel = .colour }
                tool("Crop", "crop") { page in Task { await model.openCrop(page.id) } }
                tool("Turn", "rotate.right") { model.turn($0) }
                tool("Clean up", "wand.and.stars") { _ in model.panel = .cleanUp }
                tool("Size", "doc") { _ in sheet = .size }
                if ScanSession.cameraAvailable { tool("Retake", "arrow.triangle.2.circlepath.camera") { openCamera(instead: $0) } }
                tool("Delete", "trash") { _ in question = .delete }
            }
            .padding(.horizontal, 12)
        }
        .scrollBounceBehavior(.basedOnSize, axes: .horizontal)
        .padding(.vertical, 4)
    }

    private func tool(_ title: String, _ symbol: String, _ run: @escaping (DocScanPage) -> Void) -> some View {
        Button { if let page = model.page { run(page) } } label: { BarLabel(title: title, symbol: symbol).frame(width: 76) }
    }

    // MARK: - Screenshots

    private func demo() async {
        model.add(await DocScanDemo.files())
        while model.isBusy || model.pages.isEmpty { try? await Task.sleep(for: .milliseconds(100)) }
        model.crop = nil
        model.message = nil
        guard let page = model.page else { return }
        switch DocScanDemo.part {
        case "original": break
        case "crop", "preview":
            await model.openCrop(page.id)
            if DocScanDemo.part == "preview", let now = model.crop?.current { model.previewCrop(now, true) }
        case "order": sheet = .order
        case "size": sheet = .size
        case "cleanup":
            model.cleanUp(page, .light)
            model.panel = .cleanUp
        case "colour":
            model.setFilter(page, .clear)
            model.panel = .colour
        default: model.setFilter(page, .blackWhite)
        }
    }
}

/// What is asked before something is lost, and what stops the work.
private struct DocScanQuestions: ViewModifier {
    @ObservedObject var model: DocScanModel
    @Binding var question: DocScanDesk.Question?
    @Binding var cameraBlocked: Bool
    /// Something else shows, or the pages are being made into a PDF: the finger is asked about afterwards.
    var waits: Bool
    var leave: () -> Void
    var deletePage: () -> Void

    private var title: String {
        switch question {
        case .leave: "Leave without saving?"
        case .leaveCrop: "Discard changes?"
        case .all: "Apply to all pages?"
        case .revert: "Revert the clean-up?"
        case .delete: "Delete page?"
        case .clear: "Remove all pages?"
        case nil: ""
        }
    }

    private var message: String {
        switch question {
        case .leave: model.editing != nil ? "The changes to these pages will be lost." : model.isForJob ? "These pages weren't added to the print job." : "These pages are private, so they aren't kept here."
        case .leaveCrop: "The new crop isn't saved."
        case .all: "Every page of this scan gets this change."
        case .revert: "It is taken back on all pages of this scan. Filters, crops, turns and sizes stay."
        case .delete: model.editing != nil && model.pages.count == 1 ? FilePrefs.bin ? "This is its only page. The document goes to the bin." : "This is its only page. The document is deleted for good." : "This page and its picture are removed from the scan."
        case .clear: "The pages and their pictures are removed from this scan. Documents in My files stay."
        case nil: ""
        }
    }

    private var finger: Binding<Bool> { Binding(get: { model.finger != nil && model.crop == nil && !model.isBusy && !waits && question == nil }, set: { _ in }) }

    func body(content: Content) -> some View {
        content
            .alert(title, isPresented: Binding(get: { question != nil }, set: { if !$0 { question = nil } }), presenting: question) { asked in
                switch asked {
                case .leave: Button("Leave", role: .destructive, action: leave)
                case .leaveCrop: Button("Discard", role: .destructive) { model.dropCrop() }
                case .all: Button("Apply") { model.applyToAll() }
                case .revert: Button("Revert") { model.revertCleanUp() }
                case .delete: Button("Delete", role: .destructive, action: deletePage)
                case .clear: Button("Remove", role: .destructive) { model.clear() }
                }
                Button("Cancel", role: .cancel) {}
            } message: { _ in Text(message) }
            .alert("There seems to be a finger at the edge of page \((model.pages.firstIndex { $0.id == model.finger } ?? 0) + 1).", isPresented: finger) {
                Button("Remove") { model.removeFinger() }
                Button("Leave it", role: .cancel) { model.finger = nil }
            }
            .alert("The iPhone is full", isPresented: $model.noRoom) {
                Button("OK", role: .cancel) {}
            } message: { Text("There is no room for more pages. Delete something you no longer need, then scan again.") }
            .alert("Camera is off for PrintJet", isPresented: $cameraBlocked) {
                Button("Open Settings") { if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) } }
                Button("Cancel", role: .cancel) {}
            } message: { Text("Turn on Camera for PrintJet in Settings to scan documents.") }
    }
}

extension ScanPaperSize {
    /// The paper to print on; nil where printers have none of this size.
    var paper: Paper? {
        switch self {
        case .a4: .a4
        case .a5: .a5
        case .letter: .letter
        case .legal: .legal
        case .original, .card: nil
        }
    }
}

/// The system share sheet.
struct ScanShareSheet: UIViewControllerRepresentable {
    var items: [Any]
    /// Counts as pages that needed no paper (Eco/); not a certificate or a signature.
    var paper = true

    func makeUIViewController(context: Context) -> UIActivityViewController {
        let sheet = UIActivityViewController(activityItems: items, applicationActivities: nil)
        sheet.completionWithItemsHandler = { [items, paper] activity, done, _, _ in if paper { Eco.shared.shared(activity, done, items) } }
        context.coordinator.began(items.compactMap { $0 as? URL })
        return sheet
    }

    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
    func makeCoordinator() -> GivenAway { GivenAway() }
    static func dismantleUIViewController(_ controller: UIActivityViewController, coordinator: GivenAway) { coordinator.ended() }
}
