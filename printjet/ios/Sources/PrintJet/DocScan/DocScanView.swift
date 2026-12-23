import SwiftUI
import UIKit
import UniformTypeIdentifiers

/**
 Scan document: the camera, then a review of the pages with Original / Greyscale / Black & white,
 rotate, reorder and delete, then Print, Save or Share as one PDF.

 Opened from Home ([Mode.print]: Print opens the usual print screen) and from the print screen's
 "+" menu ([Mode.append]: the pages are added to the open job).
 */
struct DocScanView: View {
    enum Mode { case print, append }

    var mode: Mode = .print
    /// The scan was saved in My files.
    var onKept: (Doc) -> Void
    @EnvironmentObject private var state: AppState
    @Environment(\.dismiss) private var dismiss
    @StateObject private var session: ScanSession
    @State private var current: DocScanPage.ID?
    @State private var showCamera = false
    @State private var cameraBlocked = false
    @State private var working = false
    @State private var exporting: ScanPDFFile?
    @State private var sharing: ScanSharedFile?
    @State private var saveError: String?
    @State private var started = false

    init(mode: Mode = .print, paper: Paper, onKept: @escaping (Doc) -> Void = { _ in }) {
        self.mode = mode
        self.onKept = onKept
        _session = StateObject(wrappedValue: ScanSession(paper: paper))
    }

    var body: some View {
        content
            .background(Color.page)
            .navigationTitle(session.pages.count > 1 ? "\(session.pages.count) pages" : "Scan document")
            .navigationBarTitleDisplayMode(.inline)
            // The pages and their tools need the room.
            .toolbar(.hidden, for: .tabBar)
            .toolbar {
                if mode == .append {
                    ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                }
                ToolbarItem(placement: .primaryAction) {
                    Button { openCamera() } label: { Label("Scan more pages", systemImage: "doc.viewfinder") }
                        .disabled(!ScanSession.cameraAvailable || working)
                }
            }
            .fullScreenCover(isPresented: $showCamera) {
                DocScanCamera(onScan: { scan in
                    showCamera = false
                    Task {
                        if let first = await session.add(scan) { current = first }
                    }
                }, onCancel: {
                    showCamera = false
                    // Nothing scanned: back to where Scan document was tapped, once the camera has gone.
                    if session.pages.isEmpty {
                        Task {
                            try? await Task.sleep(for: .milliseconds(450))
                            if session.pages.isEmpty && !session.importing { dismiss() }
                        }
                    }
                })
                .ignoresSafeArea()
            }
            .alert("Camera is off for PrintJet", isPresented: $cameraBlocked) {
                Button("Open Settings") {
                    if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("Turn on Camera for PrintJet in Settings to scan documents.")
            }
            .alert("Couldn't save the PDF", isPresented: Binding(get: { saveError != nil }, set: { if !$0 { saveError = nil } })) {
                Button("OK", role: .cancel) {}
            } message: {
                Text(saveError ?? "")
            }
            .fileExporter(isPresented: Binding(get: { exporting != nil }, set: { if !$0 { exporting = nil } }),
                          document: exporting, contentType: .pdf, defaultFilename: session.fileName) { result in
                if case .failure(let error) = result { saveError = error.localizedDescription }
            }
            .sheet(item: $sharing) { file in
                ScanShareSheet(items: [file.url]).ignoresSafeArea().presentationDetents([.medium, .large])
            }
            .task {
                guard !started else { return }
                started = true
                if let demo = DocScanDemo.filter {
                    session.filter = demo
                    current = DocScanDemo.load(into: session)
                } else if session.pages.isEmpty, ScanSession.cameraAvailable {
                    // After the push or sheet has settled: one presentation at a time.
                    try? await Task.sleep(for: .milliseconds(400))
                    openCamera()
                }
            }
            .onChange(of: session.pages) { _, pages in
                if current == nil || !pages.contains(where: { $0.id == current }) { current = pages.first?.id }
            }
    }

    @ViewBuilder
    private var content: some View {
        if session.pages.isEmpty {
            if session.importing {
                ProgressView("Saving pages").frame(maxWidth: .infinity, maxHeight: .infinity)
            } else if !ScanSession.cameraAvailable {
                EmptyStateView(symbol: "doc.viewfinder", title: "Scanning isn't available",
                               message: "This device has no camera that can scan documents.")
                    .frame(maxHeight: .infinity)
            } else {
                EmptyStateView(symbol: "doc.viewfinder", title: "No pages yet",
                               message: "Hold the iPhone over the page. PrintJet finds the edges and takes it.") {
                    Button("Scan") { openCamera() }.primaryActionStyle()
                }
                .frame(maxHeight: .infinity)
            }
        } else {
            review
        }
    }

    // MARK: - Review

    private var review: some View {
        VStack(spacing: 0) {
            TabView(selection: $current) {
                ForEach(session.pages) { page in
                    ScanPageImage(page: page, filter: session.filter, maxPixels: 1400, shadow: true)
                        .padding(.horizontal, 24)
                        .padding(.vertical, 12)
                        .tag(Optional(page.id))
                        .accessibilityLabel("Page \(index(of: page.id) + 1)")
                }
            }
            .tabViewStyle(.page(indexDisplayMode: .never))
            .overlay(alignment: .bottom) {
                if session.importing { ProgressView().padding(8).background(.regularMaterial, in: Capsule()) }
            }

            pageTools
            thumbnails
        }
        .bottomBar { footer }
    }

    private func index(of id: DocScanPage.ID?) -> Int {
        session.pages.firstIndex { $0.id == id } ?? 0
    }

    /// What can be done to the page on screen.
    private var pageTools: some View {
        let i = index(of: current)
        let count = session.pages.count
        return HStack(spacing: 4) {
            Text("Page \(i + 1) of \(count)")
                .font(.subheadline.weight(.semibold))
                .monospacedDigit()
                .foregroundStyle(.secondary)
            Spacer()
            tool("Move earlier", "arrow.left", disabled: i == 0) { if let current { withAnimation { session.move(current, by: -1) } } }
            tool("Move later", "arrow.right", disabled: i >= count - 1) { if let current { withAnimation { session.move(current, by: 1) } } }
            tool("Rotate", "rotate.right", disabled: false) { if let current { session.rotate(current) } }
            tool("Delete page", "trash", disabled: false, role: .destructive) {
                if let id = current { withAnimation { current = session.delete(id) } }
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 6)
        .disabled(working)
    }

    private func tool(_ title: String, _ symbol: String, disabled: Bool, role: ButtonRole? = nil, action: @escaping () -> Void) -> some View {
        Button(role: role, action: action) {
            Image(systemName: symbol)
                .font(.body.weight(.medium))
                .frame(width: 44, height: 44)
        }
        // A tint, not a foreground style, so a disabled arrow dims like any other button.
        .tint(role == .destructive ? Color.red : Color.brand)
        .disabled(disabled)
        .accessibilityLabel(title)
    }

    private var thumbnails: some View {
        ScrollViewReader { proxy in
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 10) {
                    ForEach(Array(session.pages.enumerated()), id: \.element.id) { i, page in
                        Button { withAnimation { current = page.id } } label: {
                            VStack(spacing: 4) {
                                // Rounded and outlined on the page itself, which is narrower than the box.
                                ScanPageImage(page: page, filter: session.filter, maxPixels: 240, shadow: false,
                                              outline: page.id == current ? (color: Color.brand, width: 2) : (color: Color(uiColor: .separator), width: 1))
                                    .frame(width: 52, height: 68)
                                Text("\(i + 1)").font(.caption2.weight(.semibold)).monospacedDigit()
                                    .foregroundStyle(page.id == current ? Color.brand : Color.secondary)
                            }
                        }
                        .buttonStyle(.plain)
                        .id(page.id)
                        .accessibilityLabel("Page \(i + 1)")
                        .accessibilityAddTraits(page.id == current ? .isSelected : [])
                    }
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 8)
            }
            .onChange(of: current) { _, id in
                withAnimation { proxy.scrollTo(id, anchor: .center) }
            }
        }
    }

    // MARK: - Footer

    private var footer: some View {
        VStack(spacing: 12) {
            Picker("Filter", selection: $session.filter) {
                ForEach(ScanFilter.allCases) { Text($0.label).tag($0) }
            }
            .pickerStyle(.segmented)
            .sensoryFeedback(.selection, trigger: session.filter)

            HStack(spacing: 12) {
                Menu {
                    Picker("Paper", selection: $session.paper) {
                        ForEach(Paper.allCases.filter { !$0.isPhoto }) { paper in
                            Text("\(paper.label)  \(paper.detail)").tag(paper)
                        }
                    }
                } label: {
                    Label(session.paper.label, systemImage: "doc")
                        .font(.subheadline.weight(.semibold))
                        .frame(minHeight: 36)
                }
                .accessibilityLabel("Paper size, \(session.paper.label)")

                Spacer(minLength: 0)

                if mode == .print {
                    Button { Task { await share() } } label: { Image(systemName: "square.and.arrow.up").frame(minHeight: 24) }
                        .secondaryActionStyle()
                        .accessibilityLabel("Share PDF")
                    Menu {
                        Button { Task { await keep() } } label: { Label("In My files", systemImage: "folder") }
                        Button { Task { await save() } } label: { Label("To the Files app", systemImage: "square.and.arrow.down") }
                    } label: {
                        Image(systemName: "folder").frame(minHeight: 24)
                    }
                    .secondaryActionStyle()
                    .accessibilityLabel("Save PDF")
                }
                Button { Task { await printScan() } } label: {
                    Group {
                        if working {
                            ProgressView()
                        } else {
                            Text(mode == .print ? "Print" : (session.pages.count == 1 ? "Add page" : "Add \(session.pages.count) pages"))
                        }
                    }
                    .font(.headline)
                    .frame(minWidth: 96, minHeight: 24)
                }
                .primaryActionStyle()
            }
            .controlSize(.large)
        }
        .disabled(working || session.importing)
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
    }

    // MARK: - Actions

    private func openCamera() {
        Task {
            if await DocScanCamera.requestAccess() { showCamera = true } else { cameraBlocked = true }
        }
    }

    private func printScan() async {
        working = true
        defer { working = false }
        let data = await session.makePDF()
        guard let doc = PrintDocument.pdf(data, title: "Scanned document") else {
            saveError = "The pages couldn't be made into a PDF."
            return
        }
        switch mode {
        case .append:
            state.append(doc)
            dismiss()
        case .print:
            // The scan's paper, and black ink only when the pages are grey.
            var options = state.newDocumentOptions
            options.paper = session.paper
            if session.filter != .original { options.color = .grayscale }
            state.open(doc, temporaryOptions: options)
        }
    }

    /// Into My files, where the other tools can work on it.
    private func keep() async {
        working = true
        defer { working = false }
        guard let url = await session.makePDFFile() else {
            saveError = "There's no room to make the PDF."
            return
        }
        do {
            let library = Library.shared
            let folder = try library.place(for: .scans)
            let made = try library.change { try $0.add([NewDoc(url, name: DocNames.next(in: $0.tree.docs), take: true)], to: folder) { $0.scanned = true } }
            if let doc = made.first { onKept(doc) }
        } catch {
            saveError = error.localizedDescription
        }
    }

    private func save() async {
        working = true
        defer { working = false }
        exporting = ScanPDFFile(data: await session.makePDF())
    }

    private func share() async {
        working = true
        defer { working = false }
        if let url = await session.makePDFFile() {
            sharing = ScanSharedFile(url: url)
        } else {
            saveError = "There's no room to make the PDF."
        }
    }
}

/// One page, filtered, drawn when ready.
struct ScanPageImage: View {
    var page: DocScanPage
    var filter: ScanFilter
    var maxPixels: Int
    var shadow: Bool
    /// A thumbnail's rounded corners and border, drawn on the page.
    var outline: (color: Color, width: CGFloat)? = nil
    @State private var image: UIImage?

    var body: some View {
        ZStack {
            if let image {
                let shape = RoundedRectangle(cornerRadius: outline == nil ? 0 : 4, style: .continuous)
                Image(uiImage: image)
                    .resizable()
                    .scaledToFit()
                    .clipShape(shape)
                    .overlay { if let outline { shape.strokeBorder(outline.color, lineWidth: outline.width) } }
                    .shadow(color: .black.opacity(shadow ? 0.18 : 0), radius: 8, y: 2)
            } else {
                ProgressView()
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .task(id: "\(page.id)-\(page.turns)-\(filter.rawValue)") {
            image = await ScanImaging.preview(page, filter: filter, maxPixels: maxPixels)
        }
    }
}

/// The PDF for Save to Files.
struct ScanPDFFile: FileDocument {
    static var readableContentTypes: [UTType] { [.pdf] }
    var data: Data

    init(data: Data) { self.data = data }

    init(configuration: ReadConfiguration) throws {
        data = configuration.file.regularFileContents ?? Data()
    }

    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: data)
    }
}

struct ScanSharedFile: Identifiable {
    let url: URL
    var id: URL { url }
}

/// The system share sheet.
struct ScanShareSheet: UIViewControllerRepresentable {
    var items: [Any]

    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: items, applicationActivities: nil)
    }

    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}
