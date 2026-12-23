import PDFKit
import SwiftUI

/// Packing files and folders into a ZIP, and unpacking archives, each into a new folder beside it.
@MainActor
final class ZipModel: ObservableObject {
    enum Work { case pack, unpack }

    /// Nil until something is chosen.
    @Published private(set) var task: Work?
    /// What is left to do. Folders are only from My files.
    @Published private(set) var items: [ToolFile] = []
    /// What the PDFs go into the ZIP as.
    @Published var format = ConvertFormat.pdf
    @Published var locks = false {
        didSet { if !locks { (password, again) = ("", "") } }
    }
    @Published var password = ""
    @Published var again = ""
    /// The new folders.
    @Published private(set) var made: [Doc] = []

    let job = ToolJob()
    let questions = ToolQuestions()
    /// The ZIP's name, once one was made of these files.
    private var name: String?

    // MARK: - What there is

    var docs: [Doc] { items.compactMap(\.current) }

    private func inside(_ item: ToolFile) -> [Doc]? {
        guard let doc = item.current, doc.isFolder else { return nil }
        return Library.shared.tree.under(doc.id).filter { !$0.isFolder }
    }

    func count(_ item: ToolFile) -> Int { inside(item)?.count ?? 1 }

    func size(_ item: ToolFile) -> Int64 {
        if let docs = inside(item) { return docs.reduce(0) { $0 + $1.size } }
        if let doc = item.current { return doc.size }
        let facts = try? FileManager.default.attributesOfItem(atPath: item.url.path)
        return (facts?[.size] as? NSNumber)?.int64Value ?? 0
    }

    var files: Int { items.reduce(0) { $0 + count($1) } }
    var size: Int64 { items.reduce(0) { $0 + size($1) } }

    /// There is a PDF among them, so that a format can be chosen.
    var hasPdf: Bool { items.contains { item in inside(item)?.contains { $0.kind == .pdf } ?? (item.kind == .pdf) } }

    /// There is something to pack, and the password, if there shall be one, is typed twice.
    var ready: Bool { files > 0 && (!locks || PdfPassword.problem(password, again) == nil) }

    /// Archives only are unpacked, anything else is packed, unless the user has said what to do.
    func add(_ new: [ToolFile], _ wanted: Work? = nil) {
        guard !new.isEmpty else { return }
        items += new.filter { file in file.doc == nil || !items.contains { $0.doc?.id == file.doc?.id } }
        task = task ?? wanted ?? (new.allSatisfy { $0.kind == .archive && $0.doc?.isFolder != true } ? .unpack : .pack)
        name = nil
        job.saved = false
    }

    func remove(_ item: ToolFile) {
        items.removeAll { $0.id == item.id }
        name = nil
        job.saved = false
        if items.isEmpty, made.isEmpty { task = nil }
    }

    // MARK: - Packing

    /// The ZIP, for Share and Save.
    func pack() async throws -> [URL] {
        let time = BackgroundTime("ZIP")
        defer { time.end() }
        let work = ToolFolder.new(), password = locks ? password : nil
        defer { Task.detached { try? FileManager.default.removeItem(at: work) } }
        var kept: [String] = [], out: [ZipPacked] = []
        for (path, file) in try listed() {
            guard let file, format != .pdf, file.pathExtension.lowercased() == "pdf" else {
                out.append(ZipPacked(path: path, file: file))
                continue
            }
            let short = (path as NSString).lastPathComponent, name = (short as NSString).deletingPathExtension, around = (path as NSString).deletingLastPathComponent
            let dir = work.appendingPathComponent("\(out.count)", isDirectory: true)
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            do {
                let new = try await Converter.convert([file], to: format, named: name, in: dir) { [job] in job.far($0) }
                out += new.files.map { ZipPacked(path: around.isEmpty ? $0.lastPathComponent : around + "/" + $0.lastPathComponent, file: $0) }
            } catch {
                try Task.checkCancellation()
                if error is CancellationError || Library.isFull(error) { throw error }
                // It goes in as it is, rather than that there is no ZIP.
                kept.append(name)
                out.append(ZipPacked(path: path, file: file))
            }
        }
        if !kept.isEmpty {
            let go = await questions.tell("Not all as \(format.label)", "\(Self.named(kept)) couldn't be turned into \(format.label), as \(kept.count == 1 ? "it has a password or no text" : "they have a password or no text"). \(kept.count == 1 ? "It goes" : "They go") into the ZIP as PDF.", stop: "Stop")
            try Task.checkCancellation()
            if !go { throw CancellationError() }
        }
        let library = Library.shared, folder = docs.first?.folder
        let called = name ?? DocNames.archive { library.tree.isTaken($0, ext: "zip", isFolder: false, folder: folder) }
        name = called
        let zip = ToolFolder.new().appendingPathComponent(called + ".zip"), step = ZipSteps(job)
        try await aside { try Zipper.pack(out, to: zip, password: password, step: step.far) }
        return [zip]
    }

    /// Every file with its place in the ZIP; folders keep what is in them.
    private func listed() throws -> [(String, URL?)] {
        let library = Library.shared, tree = library.tree
        var out: [(String, URL?)] = []
        func add(_ doc: Doc, _ around: String) {
            guard doc.isFolder else { return out.append((around + doc.fileName, library.file(of: doc))) }
            let inside = tree.children(doc.id)
            if inside.isEmpty { out.append((around + doc.name, nil)) }
            for child in inside { add(child, around + doc.name + "/") }
        }
        for item in items {
            if let doc = item.current { add(doc, "") } else if item.doc == nil {
                out.append((item.url.pathExtension.isEmpty ? item.name : item.name + "." + item.url.pathExtension, item.url))
            } else { throw LibraryError("“\(item.name)” is gone.") }
        }
        return out
    }

    // MARK: - Unpacking

    /// One archive after the other. Those that were unpacked stay so when it is stopped, or when another one fails.
    func unpack(_ then: @escaping @MainActor (Doc) -> Void) {
        job.run("Unpacking files") { [self] in
            let time = BackgroundTime("Unpacking")
            defer { time.end() }
            let all = items, before = made.count
            var problems: [String] = [], still: [String] = []
            for item in all {
                do {
                    guard let folder = try await unpack(item, &still) else { continue }
                    made.append(folder)
                    items.removeAll { $0.id == item.id }
                } catch {
                    try Task.checkCancellation()
                    if error is CancellationError { throw error }
                    problems.append(all.count == 1 ? ToolJob.sentence(error) : "“\(item.name)”: \(ToolJob.sentence(error))")
                }
            }
            if !still.isEmpty { problems.append("\(Self.named(still)) \(still.count == 1 ? "is still locked: its owner doesn't" : "are still locked: their owners don't") allow changing \(still.count == 1 ? "it" : "them").") }
            if items.isEmpty, before == 0, made.count == 1 {
                if !still.isEmpty { await questions.tell("Not all is open", problems[0], go: "Show files") }
                return then(made[0])
            }
            if !problems.isEmpty { throw LibraryError(problems.joined(separator: "\n")) }
        }
    }

    /// The new folder with everything in it; nil if the password wasn't given.
    private func unpack(_ item: ToolFile, _ still: inout [String]) async throws -> Doc? {
        let library = Library.shared, work = ToolFolder.new(), step = ZipSteps(job)
        defer { Task.detached { try? FileManager.default.removeItem(at: work) } }
        let ending = item.url.pathExtension, full = ending.isEmpty ? item.name : item.name + "." + ending
        var password: String?, files: [Unpacked] = [], round = 0
        while files.isEmpty {
            round += 1
            // It can get another name while its password is asked for.
            let url = item.current.map(library.file(of:)) ?? item.url, into = work.appendingPathComponent("\(round)", isDirectory: true), word = password
            do { files = try await aside { try Unpacker.unpack(url, name: full, into: into, password: word, step: step.far) } } catch let needs as UnpackLocked {
                try? FileManager.default.removeItem(at: into)
                password = await questions.password(of: full, wrong: needs.wrong)
                try Task.checkCancellation()
                if password == nil { return nil }
            }
        }
        var known = [password].compactMap { $0 }
        for i in files.indices {
            guard let file = files[i].file, files[i].ending.lowercased() == "pdf" else { continue }
            files[i].file = try await unlocked(file, files[i].name, &known, &still)
        }
        try Task.checkCancellation()
        // Each PDF is opened for this: not while the screen waits.
        let new = try await aside { [files] in
            try files.compactMap { f -> LibraryStore.Within? in
                try Task.checkCancellation()
                guard let file = f.file else { return nil }
                var doc = NewDoc(file, name: f.name, take: true)
                doc.pages = Library.pages(in: file)
                return LibraryStore.Within(around: Self.short(f.folders), file: doc)
            }
        }
        // Moved, not copied: from here on it is quick, and nothing stops it halfway.
        let doc = item.current
        return try library.change {
            try $0.addTree(Self.folderName(full), to: doc?.folder, lock: doc?.lock,
                           folders: files.filter { $0.file == nil }.map { Self.short($0.folders + [$0.name]) },
                           files: new)
        }
    }

    /**
     A PDF from an archive without its password, if one that opened something before does it, or one
     that the user types. If they don't know it, the file stays locked, but it isn't lost.
     */
    private func unlocked(_ pdf: URL, _ name: String, _ known: inout [String], _ still: inout [String]) async throws -> URL {
        /// Without its password; nil if the password is wrong, or [pdf] itself if there is nothing to do.
        func opened(_ password: String) async throws -> URL? {
            try await aside {
                do {
                    let doc = try PdfFile.open(pdf, password: password)
                    if password.isEmpty { return pdf }
                    if doc.permissionsStatus != .owner, !(doc.allowsDocumentChanges && doc.allowsDocumentAssembly) { throw UnpackLocked(wrong: false) }
                    let open = pdf.deletingLastPathComponent().appendingPathComponent("open.pdf")
                    try PdfFile.write(PdfFile.unlocked(doc), to: open)
                    return open
                } catch is LockedPdf { return nil }
            }
        }
        do {
            for word in [""] + known { if let open = try await opened(word) { return open } }
            var wrong = false
            while let typed = await questions.password(of: name + ".pdf", wrong: wrong, leave: "Keep locked") {
                if let open = try await opened(typed) {
                    known.append(typed)
                    return open
                }
                wrong = true
            }
        } catch {
            try Task.checkCancellation()
            // Its owner forbids it, or it is damaged: no reason to lose the other files.
            if error is UnpackLocked { still.append(name) }
        }
        return pdf
    }

    /// Folders within folders; anything deeper goes into the last one.
    nonisolated private static func short(_ path: [String]) -> [String] { Array(path.prefix(30)) }

    private static func folderName(_ archive: String) -> String {
        for ending in [".tar.gz", ".tgz", ".zip", ".tar", ".gz"] where archive.lowercased().hasSuffix(ending) { return String(archive.dropLast(ending.count)) }
        return archive
    }

    private static func named(_ names: [String]) -> String { names.prefix(5).map { "“\($0)”" }.joined(separator: ", ") + (names.count > 5 ? " and \(names.count - 5) more" : "") }
}

/// How far the work beside the main thread is, told when it shows, and whether it was stopped.
private final class ZipSteps {
    private let job: ToolJob
    private var last = -1.0

    init(_ job: ToolJob) { self.job = job }

    func far(_ part: Double) throws {
        try Task.checkCancellation()
        guard abs(part - last) >= 0.01 || part == 1 && last != 1 else { return }
        last = part
        job.far(part)
    }
}
