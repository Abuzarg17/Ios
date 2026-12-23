import PDFKit
import SwiftUI

/// A PDF a tool works on, open; it needs no password any more.
struct OpenPdf: Identifiable {
    let id = UUID()
    var name: String
    var doc: PDFDocument
    var from: Doc?
    /// What was typed to open it; empty if it needs none.
    var password = ""

    var hadPassword: Bool { !password.isEmpty }
    var pages: Int { doc.pageCount }
}

/// The PDFs of a tool, in their order: opens them, and asks for passwords.
@MainActor
final class PdfFiles: ObservableObject {
    @Published private(set) var files: [OpenPdf] = []
    /// The one that waits for its password, and whether the last one typed was wrong.
    @Published private(set) var locked: ToolFile?
    @Published private(set) var wrong = false
    @Published var problem: String?
    /// One of them is being opened.
    @Published private(set) var isOpening = false
    private var waiting: [ToolFile] = []
    /// What went wrong with which file, told once all have had their turn.
    private var failed: [String] = []
    /// One file at a time: another takes its place.
    let single: Bool

    init(single: Bool) { self.single = single }

    var docs: [Doc] { files.compactMap { Library.shared[$0.from?.id] } }
    /// The document of My files whose place the result can take.
    var original: Doc? { files.count == 1 ? docs.first : nil }
    /// Which version of that document is open.
    var version: Date? { files.first?.from?.changed }
    /// One of them is signed, as it was opened: another tool may have signed the document since, but not these pages.
    var isSigned: Bool { files.contains { $0.from?.signed == true } }
    var hadPassword: Bool { files.contains(where: \.hadPassword) }

    func add(_ new: [ToolFile]) {
        waiting += single ? Array(new.prefix(1)) : new
        if locked == nil { next() }
    }

    /// Opens what waits, one after the other, until one needs a password. A large PDF takes a while, so it isn't done here on the main thread.
    private func next(password: String = "") {
        guard !isOpening else { return }
        guard let file = waiting.first else {
            if !failed.isEmpty { problem = failed.joined(separator: "\n") }
            failed = []
            return
        }
        isOpening = true
        Task {
            do {
                let doc = try await aside { try Self.open(file, password) }, open = OpenPdf(name: file.name, doc: doc, from: file.doc, password: password)
                if single { files = [open] } else { files.append(open) }
            } catch let needs as LockedPdf {
                wrong = needs.wrong
                locked = file
            } catch { failed.append("“\(file.name)”: \(ToolJob.sentence(error))") }
            isOpening = false
            if locked != nil { return }
            waiting.removeFirst()
            next()
        }
    }

    nonisolated private static func open(_ file: ToolFile, _ password: String) throws -> PDFDocument {
        let doc = try PdfFile.open(file.url, password: password)
        if doc.isEncrypted, doc.permissionsStatus != .owner, !(doc.allowsDocumentChanges && doc.allowsDocumentAssembly) { throw LibraryError("Its owner doesn't allow changing it.") }
        return doc
    }

    func unlock(_ password: String) {
        locked = nil
        next(password: password)
    }

    func skipLocked() {
        locked = nil
        if !waiting.isEmpty { waiting.removeFirst() }
        next()
    }

    func remove(_ id: UUID) { files.removeAll { $0.id == id } }
    func move(from: IndexSet, to: Int) { files.move(fromOffsets: from, toOffset: to) }
}

extension View {
    /// The questions of [files]: a password, and what couldn't be opened.
    func opensPdfs(_ files: PdfFiles) -> some View { modifier(PdfQuestions(files: files)) }
}

private struct PdfQuestions: ViewModifier {
    @ObservedObject var files: PdfFiles
    @State private var typed = ""

    func body(content: Content) -> some View {
        content
            .overlay { if files.isOpening { ProgressView().controlSize(.large).accessibilityLabel("Opening the PDF") } }
            .alert("Enter password", isPresented: Binding(get: { files.locked != nil }, set: { _ in }), presenting: files.locked) { _ in
                SecureField("Password", text: $typed)
                Button("Open") {
                    let password = typed
                    typed = ""
                    // After the alert has gone: a wrong password shows it again.
                    Task { files.unlock(password) }
                }
                Button("Leave out", role: .cancel) {
                    typed = ""
                    files.skipLocked()
                }
            } message: { file in
                Text(files.wrong ? "That password doesn't open “\(file.name)”. Try again." : "“\(file.name)” is locked.")
            }
            .alert("That didn't work", isPresented: Binding(get: { files.problem != nil }, set: { if !$0 { files.problem = nil } })) {
                Button("OK", role: .cancel) {}
            } message: { Text(files.problem ?? "") }
    }
}

/// Page [index] of [doc] as a small picture, drawn when it shows.
struct PdfThumb: View {
    var doc: PDFDocument
    var index: Int
    var edge: CGFloat = 300
    /// Changes when the page was changed.
    var version = 0
    @State private var picture: UIImage?

    var body: some View {
        ZStack {
            if let picture {
                Image(uiImage: picture).resizable().scaledToFit()
                    .overlay(Rectangle().strokeBorder(Color(uiColor: .separator), lineWidth: 0.5))
            } else { Color(uiColor: .secondarySystemFill) }
        }
        .task(id: "\(index) \(version)") { picture = await PageDrawing.shared.picture(doc, index, edge: edge) }
    }
}

/// Draws pages one after the other, away from the main thread: PDFKit draws a document for one at a time only.
actor PageDrawing {
    static let shared = PageDrawing()

    func picture(_ doc: PDFDocument, _ index: Int, edge: CGFloat) -> UIImage? {
        if Task.isCancelled { return nil }
        guard let page = doc.page(at: index) else { return nil }
        return DocText.image(of: page, edge: edge).map { UIImage(cgImage: $0) }
    }
}

/// The file a tool works on, with a way to choose another.
struct ChosenPdf: View {
    var file: OpenPdf
    /// Instead of the number of pages.
    var detail: String?
    var onChange: () -> Void

    var body: some View {
        HStack(spacing: 14) {
            PdfThumb(doc: file.doc, index: 0, edge: 160).frame(width: 40, height: 50)
            VStack(alignment: .leading, spacing: 2) {
                Text(file.name).lineLimit(2)
                Text(detail ?? (file.pages == 1 ? "1 page" : "\(file.pages) pages")).font(.footnote).foregroundStyle(.secondary)
            }
            Spacer(minLength: 0)
            Button("Change", action: onChange).font(.subheadline.weight(.semibold))
        }
        .padding(16)
    }
}
