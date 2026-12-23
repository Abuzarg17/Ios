import PDFKit
import SwiftUI

/// What a PDF is opened for: its owner can forbid each on its own.
enum ShareNeed { case change, read, print }

/// PDFs with a password, opened for sharing and printing; each password is asked for once.
@MainActor
final class SharePasswords {
    let questions = ToolQuestions()
    private var known: [String] = []

    /// [file] to work on: itself, or a copy in [work] that needs no password. Throws CancellationError if it isn't given.
    func open(_ file: URL, _ name: String, for need: ShareNeed, in work: URL) async throws -> URL {
        guard file.pathExtension.lowercased() == "pdf" else { return file }
        for word in [""] + known { if let open = try await Self.opened(file, name, word, need, work) { return open } }
        var wrong = false
        while let typed = await questions.password(of: name, wrong: wrong) {
            if let open = try await Self.opened(file, name, typed, need, work) {
                known.append(typed)
                return open
            }
            wrong = true
        }
        throw CancellationError()
    }

    /// Nil if the password is wrong.
    nonisolated private static func opened(_ file: URL, _ name: String, _ password: String, _ need: ShareNeed, _ work: URL) async throws -> URL? {
        try await aside {
            do {
                let doc = try PdfFile.open(file, password: password)
                guard doc.isEncrypted else { return file }
                let may = switch need {
                case .change: doc.allowsDocumentChanges && doc.allowsDocumentAssembly
                case .read: doc.allowsCopying
                case .print: doc.allowsPrinting
                }
                guard may || doc.permissionsStatus == .owner else {
                    throw LibraryError("The owner of “\(name)” doesn't allow \(need == .change ? "changing it" : need == .read ? "copying from it" : "printing it").")
                }
                let open = work.appendingPathComponent("open-\(UUID().uuidString).pdf")
                try PdfFile.write(PdfFile.unlocked(doc), to: open)
                return open
            } catch is LockedPdf { return nil }
        }
    }
}

/// Several documents on paper, one after the other: as one PDF for the print screen.
@MainActor
enum SharePrint {
    nonisolated static func can(_ ext: String) -> Bool { [.pdf, .picture].contains(DocKind.of(ext)) || ConvertFormat.pdf.canCome(from: ext.lowercased()) }

    /// Opens [file], which was made for printing, on the print screen. That has its own copy of a PDF: a private one doesn't lie around, unless it is one of [given].
    static func show(_ file: URL, given: [URL], state: AppState) {
        let secrets = given.map { Library.shared.secrecy(of: $0) }
        WebText.shared.handle(file, state: state, secret: secrets.contains(true) ? true : secrets.contains(nil) ? nil : false)
        if !given.contains(file), ToolFolder.holds(file), file.pathExtension.lowercased() == "pdf" { try? FileManager.default.removeItem(at: file) }
    }

    /// One PDF, in a folder of its own, that the print screen opens; or the only file, if that screen opens it as it is.
    static func file(_ files: [(url: URL, name: String)], passwords: SharePasswords, far: @escaping (Double) -> Void) async throws -> URL {
        let out = ToolFolder.new(), work = ToolFolder.new()
        defer { Task.detached { try? FileManager.default.removeItem(at: work) } }
        var parts: [URL] = []
        for (i, file) in files.enumerated() {
            try Task.checkCancellation()
            let from = try await passwords.open(file.url, file.name, for: .print, in: work), kind = DocKind.of(from.pathExtension)
            if files.count == 1, kind == .picture || kind == .pdf && from == file.url || kind == .word && WordImport.isWord(from) { return from }
            if kind == .pdf { parts.append(from) } else {
                let dir = work.appendingPathComponent("\(i)", isDirectory: true)
                try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
                do { parts += try await Converter.convert([from], to: .pdf, named: "page", in: dir) { far((Double(i) + $0) / Double(files.count)) }.files } catch {
                    try Task.checkCancellation()
                    throw LibraryError((files.count == 1 ? "" : "“\(file.name)”: ") + Converter.reason(error, otherwise: "This file can't be printed. It may be damaged."))
                }
            }
            far(Double(i + 1) / Double(files.count))
        }
        let to = out.appendingPathComponent(LibraryStore.clean(files.count == 1 ? files[0].name : "\(files.count) documents") + ".pdf")
        try await aside { [parts] in
            if parts.count == 1 { try FileManager.default.copyItem(at: parts[0], to: to) } else {
                try PdfFile.write(PdfBinder.join(try parts.map { try PdfFile.raw(PdfFile.open($0)) }) { try Task.checkCancellation() }, to: to)
            }
        }
        return to
    }
}

/// The iPhone's share sheet for finished files. [onDone]: they went somewhere.
struct ShareOut: UIViewControllerRepresentable {
    var files: [URL]
    /// For an e-mail.
    var subject: String
    /// Of the documents that are shared, for the pages saved.
    var pages = 0
    var onDone: () -> Void

    func makeUIViewController(context: Context) -> UIActivityViewController {
        let sheet = UIActivityViewController(activityItems: files.map { ShareOutItem($0, subject) }, applicationActivities: nil)
        // "Save Image" ends an app that hasn't said in its Info.plist why it wants to.
        if Bundle.main.object(forInfoDictionaryKey: "NSPhotoLibraryAddUsageDescription") == nil { sheet.excludedActivityTypes = [.saveToCameraRoll] }
        sheet.completionWithItemsHandler = { [files, pages, onDone] activity, done, _, _ in
            Eco.shared.shared(activity, done, files, pages: pages)
            if done { onDone() }
        }
        context.coordinator.began(files)
        return sheet
    }

    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
    func makeCoordinator() -> GivenAway { GivenAway() }
    static func dismantleUIViewController(_ controller: UIActivityViewController, coordinator: GivenAway) { coordinator.ended() }
}

private final class ShareOutItem: NSObject, UIActivityItemSource {
    private let file: URL
    private let subject: String

    init(_ file: URL, _ subject: String) {
        self.file = file
        self.subject = subject
    }

    func activityViewControllerPlaceholderItem(_ controller: UIActivityViewController) -> Any { file }
    func activityViewController(_ controller: UIActivityViewController, itemForActivityType type: UIActivity.ActivityType?) -> Any? { file }
    func activityViewController(_ controller: UIActivityViewController, subjectForActivityType type: UIActivity.ActivityType?) -> String { subject }
}
