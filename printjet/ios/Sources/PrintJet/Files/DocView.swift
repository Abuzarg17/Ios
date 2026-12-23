import PDFKit
import QuickLook
import SwiftUI

/// One document of My files, to read, with everything that can be done with it.
struct DocView: View {
    var id: String
    @EnvironmentObject private var nav: Navigator
    @ObservedObject private var library = Library.shared
    @Environment(\.dismiss) private var dismiss
    @State private var asking: FileQuestion?
    @State private var page = 0
    @ObservedObject private var insights = ScanInsights.shared

    var body: some View {
        Group {
            if let doc = library[id], !library.tree.isBinned(doc) { content(doc) } else { EmptyStateView(symbol: "doc", title: "This document is gone", message: "It was deleted or moved to the bin.") }
        }
        .background(Color.page)
        .toolbar(.hidden, for: .tabBar)
        .fileQuestions($asking) { if library[id].map(library.tree.isBinned) != false { dismiss() } }
        .docOpened(id)
    }

    private func content(_ doc: Doc) -> some View {
        // The bar has a place of its own: over a white page it can't be read when the iPhone is dark.
        VStack(spacing: 0) {
            reader(doc)
            if !Tool.on(doc).isEmpty {
                Divider()
                tools(doc)
            }
        }
        .navigationTitle(insights.title(doc))
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItemGroup(placement: .primaryAction) {
                DocPrintButton(doc: doc)
                DocShareButton(docs: [doc]).labelStyle(.iconOnly)
                Menu {
                    Button { library.star(doc) } label: { Label(doc.starred ? "Unstar" : "Star", systemImage: doc.starred ? "star.slash" : "star") }
                    Button { asking = .rename(doc) } label: { Label("Rename", systemImage: "pencil") }
                    Button { asking = .move([doc], copy: false) } label: { Label("Move", systemImage: "folder") }
                    Button { asking = .move([doc], copy: true) } label: { Label("Copy", systemImage: "doc.on.doc") }
                    LockButton(doc: doc)
                    ReminderButton(doc: doc, asking: $asking)
                    if Tool.receipt.isHere, ReceiptPages.has(library.store.side(of: doc)) { Button { nav.open(.receipt, [ToolFile(doc)]) } label: { Label("Receipt data", systemImage: Tool.receipt.symbol) } }
                    DocsToolsMenu(docs: [doc])
                    Divider()
                    Text(facts(doc))
                    Divider()
                    Button(role: .destructive) { asking = .delete([doc]) } label: { Label("Delete", systemImage: "trash") }
                } label: {
                    Image(systemName: "ellipsis")
                }
                .accessibilityLabel("More")
            }
        }
    }

    /// "PDF · 3 pages, 1.2 MB, 22 Dec 2026".
    private func facts(_ doc: Doc) -> String {
        [doc.detail, ByteCountFormatStyle(style: .file).format(doc.size), doc.created.formatted(date: .abbreviated, time: .omitted)].joined(separator: ", ")
    }

    @ViewBuilder
    private func reader(_ doc: Doc) -> some View {
        let file = library.file(of: doc)
        // A changed file is another one to the reader, although its name stays.
        // A new name doesn't make it one: an open PDF stays where the reader is.
        let version = "\(doc.kind == .pdf ? doc.id : doc.fileName) \(doc.changed.timeIntervalSince1970)"
        switch doc.kind {
        case .pdf:
            PDFReader(file: file, page: $page).id(version).ignoresSafeArea(edges: .bottom)
                // The new file is shown from its first page.
                .onChange(of: version) { page = 0 }
                .overlay(alignment: .top) {
                    if doc.pages > 1 {
                        Text("\(page + 1) of \(doc.pages)").font(.footnote.weight(.semibold)).monospacedDigit()
                            .padding(.horizontal, 12).padding(.vertical, 6).background(.regularMaterial, in: Capsule()).padding(.top, 8)
                    }
                }
        case .archive where Tool.zip.isHere:
            EmptyStateView(symbol: doc.kind.symbol, title: doc.fileName, message: "Take the files out to see them.") {
                Button("Unpack") { nav.open(.zip, [ToolFile(doc)]) }.primaryActionStyle()
            }
            .frame(maxHeight: .infinity)
        case .archive, .other:
            EmptyStateView(symbol: doc.kind.symbol, title: doc.fileName, message: "PrintJet can't show this kind of file. Share it to open it in another app.")
                .frame(maxHeight: .infinity)
        default:
            QuickLookReader(file: file).id(version).ignoresSafeArea(edges: .bottom)
        }
    }

    private func tools(_ doc: Doc) -> some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 4) {
                // An ID card counts as scanned too, but has no pages beside it.
                if doc.scanned, doc.kind == .pdf, LibraryStore.hasScan(Library.shared.store.side(of: doc)) {
                    Button { nav.open(.tool(ToolStart(tool: .docScan, files: [ToolFile(doc)], page: page))) } label: { BarLabel(title: "Edit scan", symbol: "doc.viewfinder").frame(width: 76) }
                }
                ForEach(Tool.on(doc)) { tool in
                    Button { nav.open(.tool(ToolStart(tool: tool, files: [ToolFile(doc)], page: page))) } label: { BarLabel(title: tool.title, symbol: tool.symbol).frame(width: 76) }
                }
            }
            .padding(.horizontal, 12)
        }
        .scrollBounceBehavior(.basedOnSize, axes: .horizontal)
        .padding(.vertical, 4)
    }
}

/// A PDF to scroll and zoom. One with a password asks for it itself.
struct PDFReader: UIViewRepresentable {
    var file: URL
    @Binding var page: Int

    func makeUIView(context: Context) -> PDFView {
        let view = TopPDFView()
        view.displayMode = .singlePageContinuous
        view.autoScales = true
        view.backgroundColor = .clear
        view.pageShadowsEnabled = true
        view.document = PDFDocument(url: file)
        context.coordinator.watch(view)
        return view
    }

    func updateUIView(_ view: PDFView, context: Context) { context.coordinator.parent = self }

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    @MainActor
    final class Coordinator: NSObject {
        var parent: PDFReader
        init(_ parent: PDFReader) { self.parent = parent }

        func watch(_ view: PDFView) {
            NotificationCenter.default.addObserver(self, selector: #selector(moved), name: .PDFViewPageChanged, object: view)
        }

        @objc private func moved(_ note: Notification) {
            guard let view = note.object as? PDFView, let now = view.currentPage, let i = view.document?.index(for: now) else { return }
            // Not while the view is being laid out.
            Task { @MainActor in if self.parent.page != i { self.parent.page = i } }
        }
    }
}

/// PDFKit chooses the place to show before it knows how large the view is: the first page then begins
/// somewhere in its middle. As long as it is the first page that shows, a new size begins at its top.
private final class TopPDFView: PDFView {
    private var size = CGSize.zero

    override func layoutSubviews() {
        super.layoutSubviews()
        guard bounds.size != size, bounds.width > 0, let document, document.pageCount > 0 else { return }
        size = bounds.size
        guard currentPage == nil || currentPage == document.page(at: 0) else { return }
        // After PDFKit has laid out its pages.
        Task { @MainActor [weak self] in
            guard let self, let scroll = self.subviews.lazy.compactMap({ $0 as? UIScrollView }).first else { return }
            scroll.setContentOffset(CGPoint(x: scroll.contentOffset.x, y: -scroll.adjustedContentInset.top), animated: false)
        }
    }
}

/// Every other kind of file, as the iPhone itself shows it: pictures, Word, Excel, PowerPoint, text, sound, video.
struct QuickLookReader: UIViewControllerRepresentable {
    var file: URL

    func makeUIViewController(context: Context) -> QLPreviewController {
        let controller = QLPreviewController()
        controller.dataSource = context.coordinator
        controller.view.backgroundColor = .clear
        return controller
    }

    func updateUIViewController(_ controller: QLPreviewController, context: Context) {}

    func makeCoordinator() -> Coordinator { Coordinator(file) }

    final class Coordinator: NSObject, QLPreviewControllerDataSource {
        let file: URL
        init(_ file: URL) { self.file = file }
        func numberOfPreviewItems(in controller: QLPreviewController) -> Int { 1 }
        func previewController(_ controller: QLPreviewController, previewItemAt index: Int) -> any QLPreviewItem { file as NSURL }
    }
}
