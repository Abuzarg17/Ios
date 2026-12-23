import PDFKit
import SwiftUI

/// A chosen file: PrintJet's own copy, without its password.
struct ConvertSource {
    var name: String
    var ext: String
    var file: URL
    /// 0 if it isn't known.
    var pages = 0
    var doc: Doc?
    var hadPassword = false
    /// What Get text has read of its pages, and what was corrected there.
    var kept: [TextPage?]?
}

/// What is chosen to be converted. The work itself is done in [Conversions].
@MainActor
final class ConvertModel: ObservableObject {
    /// The chosen file, or the scans and pictures that become one document together.
    @Published private(set) var sources: [ConvertSource] = []
    @Published private(set) var opening = false
    @Published var problem: String?
    /// The one that waits for its password, and whether the last one typed was wrong.
    @Published private(set) var locked: ToolFile?
    @Published private(set) var wrong = false
    /// The format asked for before the file, from a "To Word" tile: it starts as soon as there is a file.
    @Published private(set) var target: ConvertFormat?
    /// Another one still runs: the user decides which goes on.
    @Published var question: ConvertFormat?
    /// What was made of the last one while its screen was open.
    @Published private(set) var result: ConvertResult?
    /// Let Claude find out the layout: chosen anew for each file, as its pages are sent.
    @Published var ai = false

    /// Holds the copies.
    private var folder: URL?
    private var loading: Task<Void, Never>?

    init(_ part: Shortcut?) { target = part.flatMap(Self.format) }

    deinit {
        loading?.cancel()
        if let folder { Task { @MainActor in Conversions.shared.release(folder) } }
    }

    private static func format(_ part: Shortcut) -> ConvertFormat? {
        switch part {
        case .toText: .text
        case .toExcel: .excel
        case .toWord: .word
        case .toPdf: .pdf
        case .toSlides: .slides
        case .toJpg: .jpg
        default: nil
        }
    }

    var formats: [ConvertFormat] { ConvertFormat.all(from: sources.map { ($0.ext, $0.doc?.scanned == true) }) }
    var canUseAI: Bool { Claude.isAvailable && formats.contains(.word) }

    /// Makes copies of the chosen files. Several have to fit together.
    func load(_ files: [ToolFile], password: String = "") {
        guard !files.isEmpty else { return }
        forget()
        let dir = ToolFolder.new()
        folder = dir
        opening = true
        // Not held by it: once the tool is left, it ends, and nothing starts any more.
        loading = Task { [weak self] in
            var found: [ConvertSource] = [], name = ""
            do {
                for (i, file) in files.enumerated() {
                    let (full, ext) = Self.name(file)
                    name = full
                    let side = file.doc.map(Library.shared.store.side)
                    found.append(try await aside {
                        var new = try Self.copy(file, full, ext, password, to: dir.appendingPathComponent("\(i)", isDirectory: true))
                        new.kept = side.flatMap(TextKept.layout)
                        return new
                    })
                }
                // Nobody waits for them any more: what the screen shows now belongs to other files.
                guard !Task.isCancelled, let self else { return }
                self.use(found)
            } catch let needs as LockedPdf {
                guard !Task.isCancelled, let self else { return }
                if files.count == 1 { (self.wrong, self.locked) = (needs.wrong, files[0]) } else { self.problem = "“\(name)” has a password. Convert it by itself." }
            } catch {
                guard !Task.isCancelled, let self else { return }
                self.problem = error is LibraryError || Library.isFull(error) ? Converter.reason(error) : "“\(name)” can't be read. It may be damaged."
            }
            self?.opening = false
        }
    }

    /// The password typed for [locked].
    func unlock(_ password: String) { if let locked { load([locked], password: password) } }

    /// Another file is wanted.
    func forget() {
        loading?.cancel()
        opening = false
        sources = []
        locked = nil
        question = nil
        result = nil
        ai = false
        if let folder { Conversions.shared.release(folder) }
        folder = nil
    }

    private static func name(_ file: ToolFile) -> (name: String, ext: String) {
        if let doc = file.doc { return (doc.name, doc.ext) }
        if file.kind == .other { return ConvertNames.split(file.url.lastPathComponent) }
        // A camera's own format from Photos: the iPhone opens it like any picture.
        let ext = file.url.pathExtension.lowercased()
        return (file.name, file.kind == .picture && DocKind.of(ext) != .picture ? "jpg" : ext)
    }

    nonisolated private static func copy(_ file: ToolFile, _ name: String, _ ext: String, _ password: String, to dir: URL) throws -> ConvertSource {
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let to = dir.appendingPathComponent(ext.isEmpty ? "file" : "file.\(ext)")
        var new = ConvertSource(name: name, ext: ext, file: to, doc: file.doc, hadPassword: !password.isEmpty)
        try Task.checkCancellation()
        guard ext == "pdf" else {
            try FileManager.default.copyItem(at: file.url, to: to)
            return new
        }
        let pdf = try PdfFile.open(file.url, password: password)
        if pdf.isEncrypted, pdf.permissionsStatus != .owner, !pdf.allowsCopying { throw LibraryError("The owner of “\(name)” doesn't allow copying from it.") }
        if pdf.isEncrypted { try PdfFile.write(PdfFile.unlocked(pdf), to: to) } else { try FileManager.default.copyItem(at: file.url, to: to) }
        new.pages = pdf.pageCount
        return new
    }

    private func use(_ found: [ConvertSource]) {
        sources = found
        let to = target, can = formats, name = found[0].name
        target = nil
        if can.isEmpty {
            problem = found.count > 1 ? "Only scans and pictures can be converted together. Choose one file at a time." : found[0].ext.isEmpty ? "PrintJet can't convert this kind of file." : "\(found[0].ext.uppercased()) files can't be converted."
            target = to
            sources = []
        } else if let to {
            if can.contains(to) { choose(to) } else { problem = "“\(name)” can't become \(to.label). Choose another format." }
        }
    }

    /// Whether this screen is in front with a file on it: then it shows how a conversion ended, and nothing else has to.
    func watch(_ inFront: Bool) { Conversions.shared.watch(self, inFront && !sources.isEmpty) }

    func show(_ new: ConvertResult) {
        result = new
        Conversions.shared.seen()
    }

    /// Converting into [to] is wanted.
    func choose(_ to: ConvertFormat) { if Conversions.shared.isRunning { question = to } else { start(to) } }

    /// One that still runs is stopped.
    func start(_ to: ConvertFormat) {
        question = nil
        result = nil
        guard let first = sources.first, let folder else { return }
        var from: [Doc] = []
        for doc in sources.compactMap(\.doc) where !from.contains(where: { $0.id == doc.id }) { from.append(doc) }
        Conversions.shared.start(ConvertOrder(name: first.name, ext: first.ext, files: sources.map(\.file), folder: folder, to: to, ai: ai && canUseAI && (to == .word || to == .excel), kept: sources.map(\.kept), from: from))
    }
}
