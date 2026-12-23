import SwiftUI

/// Printing documents that the print screen can't open by itself: several at once, office files, and PDFs with a password.
@MainActor
final class FilesPrinting: ObservableObject {
    static let shared = FilesPrinting()

    let job = ToolJob()
    let passwords = SharePasswords()
    private var docs: [Doc] = []

    /// The private documents that are being prepared.
    var shownOrigin: PrintOrigin? {
        let origin = Library.shared.origin(of: docs)
        return job.doing != nil && origin.isPrivate == true ? origin : nil
    }

    func print(_ docs: [Doc], state: AppState) {
        let library = Library.shared
        self.docs = docs
        job.run("Preparing the pages") { [self] in
            let files = docs.map { (url: library.file(of: $0), name: $0.name) }
            let file = try await SharePrint.file(files, passwords: passwords) { [job] in job.far($0) }
            try Task.checkCancellation()
            SharePrint.show(file, given: files.map(\.url), state: state)
        }
    }
}

extension View {
    /// Shows how far [FilesPrinting] is, and what it asks. Once, around the tabs.
    func filesPrinting() -> some View { modifier(FilesPrintingView()) }
}

private struct FilesPrintingView: ViewModifier {
    @ObservedObject private var job = FilesPrinting.shared.job

    func body(content: Content) -> some View {
        content
            .overlay {
                if let doing = job.doing {
                    ZStack {
                        Color.black.opacity(0.25).ignoresSafeArea()
                        VStack(spacing: 14) {
                            ProgressView().controlSize(.large)
                            Text("\(doing)…").font(.subheadline.weight(.semibold))
                            if let part = job.progress { ProgressView(value: part) }
                            Button("Stop") { job.stop() }.secondaryActionStyle()
                        }
                        .padding(24)
                        .frame(maxWidth: 280)
                        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
                    }
                }
            }
            .asks(FilesPrinting.shared.passwords.questions)
            // Of its own: two alerts on one view hide each other.
            .background {
                Color.clear.alert("That can't be printed", isPresented: Binding(get: { job.problem != nil }, set: { if !$0 { job.problem = nil } })) {
                    Button("OK", role: .cancel) {}
                } message: { Text(job.problem ?? "") }
            }
    }
}

/// Print, for the kinds PrintJet can put on paper: one document, or several as one job.
struct DocPrintButton: View {
    @EnvironmentObject private var state: AppState
    var docs: [Doc]
    var bar = false

    init(doc: Doc) { docs = [doc] }
    init(docs: [Doc], bar: Bool) {
        self.docs = docs
        self.bar = bar
    }

    private var can: Bool { !docs.isEmpty && docs.allSatisfy { !$0.isFolder && SharePrint.can($0.ext) } }

    /// By the same rules as WebText.handle, which opens it as it is.
    private func isDirect(_ doc: Doc) -> Bool {
        let file = Library.shared.file(of: doc)
        return switch doc.kind {
        case .pdf: doc.pages > 0
        case .picture: true
        case .word: WordImport.isWord(file)
        case .text: WebText.isPlainText(file)
        default: false
        }
    }

    var body: some View {
        if can || bar {
            Button {
                Locks.shared.ask(docs) {
                    docs.forEach { Library.shared.opened($0) }
                    if docs.count == 1, isDirect(docs[0]) { WebText.shared.handle(Library.shared.file(of: docs[0]), state: state) } else { FilesPrinting.shared.print(docs, state: state) }
                }
            } label: { if bar { BarLabel(title: "Print", symbol: "printer") } else { Label("Print", systemImage: "printer") } }
                .disabled(!can)
        }
    }
}

/// Share: PrintJet's screen for the format, the size and a password; the iPhone's share sheet follows it.
struct DocShareButton: View {
    @EnvironmentObject private var nav: Navigator
    var docs: [Doc]
    var bar = false

    var body: some View {
        if Tool.share.isHere { Button { nav.open(.share, docs.map { ToolFile($0) }) } label: { label }.disabled(isEmpty) } else {
            ShareLink(items: docs.filter { !$0.isFolder }.map { Library.shared.file(of: $0) }) { label }.disabled(docs.isEmpty || docs.contains(where: \.isFolder))
        }
    }

    private var isEmpty: Bool { docs.allSatisfy { $0.isFolder && Library.shared.tree.under($0.id).allSatisfy(\.isFolder) } }

    @ViewBuilder
    private var label: some View { if bar { BarLabel(title: "Share", symbol: "square.and.arrow.up") } else { Label("Share", systemImage: "square.and.arrow.up") } }
}

/// What can be done with several documents or a folder, as a menu within a menu.
struct DocsToolsMenu: View {
    @EnvironmentObject private var nav: Navigator
    var docs: [Doc]

    /// All documents, also those in the folders.
    private var files: [Doc] { docs.flatMap { $0.isFolder ? Library.shared.tree.under($0.id).filter { !$0.isFolder } : [$0] } }

    var body: some View {
        let files = files, given = files.map { ToolFile($0) }, archives = !docs.isEmpty && docs.allSatisfy { !$0.isFolder && $0.kind == .archive }
        if Tool.zip.isHere, !files.isEmpty {
            Button { nav.open(.zip, docs.map { ToolFile($0) }) } label: { Label(archives ? "Unpack" : "Make a ZIP", systemImage: "doc.zipper") }
        }
        if Tool.merge.isHere, files.count > 1, files.allSatisfy({ $0.kind == .pdf }) {
            Button { nav.open(.merge, given) } label: { Label(Tool.merge.title, systemImage: Tool.merge.symbol) }
        }
        if Tool.convert.isHere, files.count > 1, !ConvertFormat.all(from: files.map { (ext: $0.ext, scanned: $0.scanned) }).isEmpty {
            Button { nav.open(.convert, given) } label: { Label(Tool.convert.title, systemImage: Tool.convert.symbol) }
        }
    }
}
