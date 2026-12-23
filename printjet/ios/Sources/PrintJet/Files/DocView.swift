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

    var body: some View {
        Group {
            if let doc = library[id], !library.tree.isBinned(doc) { content(doc) } else { EmptyStateView(symbol: "doc", title: "This document is gone", message: "It was deleted or moved to the bin.") }
        }
        .background(Color.page)
        .toolbar(.hidden, for: .tabBar)
        .fileQuestions($asking)
        .task { if let doc = library[id] { library.opened(doc) } }
    }

    private func content(_ doc: Doc) -> some View {
        // The bar has a place of its own: over a white page it can't be read when the iPhone is dark.
        VStack(spacing: 0) {
            reader(doc)
            if !Tool.on([doc.kind]).isEmpty {
                Divider()
                tools(doc)
            }
        }
        .navigationTitle(doc.name)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItemGroup(placement: .primaryAction) {
                DocPrintButton(doc: doc)
                ShareLink(item: library.file(of: doc)).labelStyle(.iconOnly)
                Menu {
                    Button { library.star(doc) } label: { Label(doc.starred ? "Unstar" : "Star", systemImage: doc.starred ? "star.slash" : "star") }
                    Button { asking = .rename(doc) } label: { Label("Rename", systemImage: "pencil") }
                    Button { asking = .move([doc], copy: false) } label: { Label("Move", systemImage: "folder") }
                    Button { asking = .move([doc], copy: true) } label: { Label("Copy", systemImage: "doc.on.doc") }
                    Divider()
                    Text(facts(doc))
                    Divider()
                    Button(role: .destructive) { library.delete([doc]); dismiss() } label: { Label("Delete", systemImage: "trash") }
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
        let version = "\(doc.fileName) \(doc.changed.timeIntervalSince1970)"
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
                ForEach(Tool.on([doc.kind])) { tool in
                    Button { nav.open(tool, [ToolFile(doc)]) } label: { BarLabel(title: tool.title, symbol: tool.symbol).frame(width: 76) }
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
