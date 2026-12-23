import ImageIO
import PDFKit
import SwiftUI

/// The Share screen: which files, in what form, and making them.
@MainActor
final class ShareModel: ObservableObject {
    /// One file, and what the rules know about it.
    private struct Part {
        var file: ToolFile
        var item: ShareItem
    }

    @Published private(set) var rules = ShareRules(items: [])
    @Published private(set) var options = ShareOptions()
    @Published var again = ""
    @Published private(set) var loading = false

    let job = ToolJob()
    let passwords = SharePasswords()
    private var parts: [Part] = []

    var docs: [Doc] { parts.compactMap(\.file.current) }
    /// The files that were chosen, not made here.
    var given: [URL] { parts.compactMap { try? url($0) } }
    var isEmpty: Bool { parts.isEmpty }

    /// The PDFs and pictures the switches are for, and with a password that password.
    var ready: Bool { !parts.isEmpty && (!options.locks || PdfPassword.problem(options.password, again) == nil) }

    func set(_ change: (inout ShareOptions) -> Void) {
        var new = options
        change(&new)
        options = rules.settle(new)
        if !options.locks { again = "" }
    }

    /// Of folders of My files, everything in them.
    func add(_ files: [ToolFile]) async {
        guard !files.isEmpty else { return }
        loading = true
        let library = Library.shared
        let all = files.flatMap { file -> [ToolFile] in
            guard let doc = file.current, doc.isFolder else { return [file] }
            return library.tree.under(doc.id).filter { !$0.isFolder }.map { ToolFile($0) }
        }
        let folders = files.compactMap(\.current).filter(\.isFolder)
        let asked = all.map { ($0, scanned: $0.current?.scanned == true) }
        let new = (try? await aside { asked.map { Part(file: $0.0, item: Self.look($0.0, scanned: $0.scanned)) } }) ?? []
        parts = new
        rules = ShareRules(items: new.map(\.item), folder: files.count == 1 ? folders.first?.name : nil)
        options = rules.settle(rules.first)
        again = ""
        loading = false
    }

    nonisolated private static func look(_ file: ToolFile, scanned: Bool) -> ShareItem {
        let size = (try? FileManager.default.attributesOfItem(atPath: file.url.path)[.size] as? NSNumber)?.int64Value ?? 0
        var item = ShareItem(name: file.name, ext: file.url.pathExtension.lowercased(), size: size, scanned: scanned)
        if item.kind == .pdf, let pdf = CGPDFDocument(file.url as CFURL) {
            item.locked = !pdf.isUnlocked
            item.pages = pdf.isUnlocked ? pdf.numberOfPages : 0
        }
        return item
    }

    /// Where the file is now: a document can get another name while it is shared.
    private func url(_ part: Part) throws -> URL {
        if let doc = part.file.current { return Library.shared.file(of: doc) }
        if part.file.doc != nil { throw LibraryError("“\(part.item.name)” is gone.") }
        return part.file.url
    }

    // MARK: - Making the files

    /// The files as the options say: each under its document's name, or all in one ZIP.
    func make() async throws -> [URL] {
        let o = options, rules = rules, out = ToolFolder.new(), work = ToolFolder.new(), time = BackgroundTime("Share")
        // Copies of locked PDFs without their password lie there: they don't stay longer than they are needed.
        defer {
            time.end()
            try? FileManager.default.removeItem(at: work)
        }
        do {
            var taken: Set<String> = [], made: [(name: String, file: URL)] = [], kept: [String] = []
            let share = (o.zip ? 0.9 : 1) / Double(max(1, parts.count))
            for (i, part) in parts.enumerated() {
                try Task.checkCancellation()
                let dir = work.appendingPathComponent("\(i)", isDirectory: true)
                try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
                let one = try await one(part, o, dir) { [job] in job.far((Double(i) + $0) * share) }
                made += one.files.map { (ShareRules.free($0.name, &taken), $0.file) }
                if one.kept { kept.append(part.item.name) }
            }
            if !kept.isEmpty {
                let same = rules.items.count == 1 ? "This file" : ShareRules.few(kept)
                guard await passwords.questions.tell("No smaller", "\(same) can't get smaller with this level, so \(kept.count == 1 ? "it goes" : "they go") with the size \(kept.count == 1 ? "it has" : "they have").", stop: "Cancel") else { throw CancellationError() }
            }
            let files = made, password = o.locks ? o.password : nil, job = job
            return try await aside {
                guard o.zip else {
                    return try files.map { name, file in
                        try Task.checkCancellation()
                        let to = out.appendingPathComponent(name)
                        try FileManager.default.copyItem(at: file, to: to)
                        return to
                    }
                }
                let zip = out.appendingPathComponent(LibraryStore.clean(rules.zipName) + ".zip")
                var last = 0.0
                try Zipper.pack(files.map { ZipPacked(path: $0.name, file: $0.file) }, to: zip, password: password) { part in
                    try Task.checkCancellation()
                    guard part - last >= 0.01 else { return }
                    last = part
                    job.far(0.9 + part * 0.1)
                }
                return [zip]
            }
        } catch {
            try? FileManager.default.removeItem(at: out)
            throw error
        }
    }

    /// What comes of one file, with the names it should have. [kept]: it should have got smaller, and didn't.
    private func one(_ part: Part, _ o: ShareOptions, _ work: URL, _ far: @escaping (Double) -> Void) async throws -> (files: [(name: String, file: URL)], kept: Bool) {
        let item = part.item, source = try url(part), plain = part.file.current?.name ?? item.name
        guard !rules.untouched(item, o), let to = o.format else { return ([(item.ext.isEmpty ? plain : "\(plain).\(source.pathExtension)", source)], false) }
        let from = try await passwords.open(source, plain, for: to == .pdf ? .change : .read, in: work)
        // Making it smaller, if wanted, is the second half of the work.
        let half = o.compress ? 0.5 : 1, same = to == item.format, picture = item.kind == .picture
        var files: [URL]
        if same || to == .jpg && picture { files = [from] } else {
            do { files = try await Converter.convert([from], to: to, named: plain, in: work) { far($0 * half) }.files } catch {
                try Task.checkCancellation()
                // Among several the user has to know which one it is.
                throw LibraryError((parts.count == 1 ? "" : "“\(plain)”: ") + Converter.reason(error))
            }
        }
        var out: [(name: String, file: URL)] = [], smaller = false
        for (i, file) in files.enumerated() {
            try Task.checkCancellation()
            let name = file == from ? "\(plain).\(to.ext)" : file.lastPathComponent
            var now = file
            if to == .jpg, picture, !same {
                now = work.appendingPathComponent("whole-\(i).jpg")
                try await Self.jpeg(file, to: now, scale: 1, quality: 0.92)
            }
            if o.compress {
                let small = work.appendingPathComponent("small-\(i).\(to.ext)")
                if to == .pdf {
                    let pdf = now, scan = item.scanned || picture, level = o.level
                    try await aside {
                        do {
                            let doc = try PdfFile.open(pdf)
                            var last = -1
                            try PdfShrinker(PdfFile.raw(doc)).shrink(to: small, level: level, scan: scan, pack: PictureShrinker.pack) { page, all in
                                try Task.checkCancellation()
                                guard page != last else { return }
                                last = page
                                far(half + half * Double(page) / Double(max(1, all)))
                            }
                            try PdfFile.check(small, pages: doc.pageCount)
                        } catch let stop as CancellationError { throw stop } catch {
                            if Library.isFull(error) { throw error }
                            // One that can't be made smaller goes as it is.
                            try? FileManager.default.removeItem(at: small)
                        }
                    }
                } else {
                    try await Self.jpeg(file, to: small, scale: o.level.scale, quality: o.level.scanQuality)
                    far(half + half * Double(i + 1) / Double(files.count))
                }
                if let less = Self.size(small), let whole = Self.size(now), less < whole {
                    now = small
                    smaller = true
                }
            }
            if to == .pdf, o.locks, !o.zip {
                let pdf = now, password = o.password
                now = work.appendingPathComponent("locked-\(i).pdf")
                try await aside { [now] in try PdfFile.write(PdfFile.open(pdf), to: now, password: password) }
            }
            out.append((name, now))
        }
        return (out, o.compress && !smaller)
    }

    nonisolated private static func size(_ file: URL) -> Int64? { (try? FileManager.default.attributesOfItem(atPath: file.path)[.size] as? NSNumber)?.int64Value }

    /// Upright, on white, with [scale] of each side; never more pixels than an iPhone holds in its memory twice.
    nonisolated private static func jpeg(_ file: URL, to: URL, scale: Double, quality: Double) async throws {
        try await aside {
            guard let source = CGImageSourceCreateWithURL(file as CFURL, nil), let facts = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
                  let wide = facts[kCGImagePropertyPixelWidth] as? Double, let high = facts[kCGImagePropertyPixelHeight] as? Double, wide * high > 0 else { throw LibraryError("This picture can't be read. It may be damaged.") }
            let edge = max(wide, high) * min(scale, (24_000_000 / (wide * high)).squareRoot())
            try autoreleasepool { try ConvertReader.write(ConvertReader.picture(file, edge: max(1, edge)), to: to, quality: quality) }
        }
    }

    // MARK: - Other ways out

    /// One file for the print screen: the documents, or the text taken out of them if a text format is chosen. Paper has no ZIP and no password.
    func printable() async throws -> URL {
        let o = options, work = ToolFolder.new()
        defer { try? FileManager.default.removeItem(at: work) }
        var files: [(url: URL, name: String)] = []
        for (i, part) in parts.enumerated() {
            let from = try url(part), name = part.item.name
            guard rules.converts(part.item), let to = o.format, [.word, .excel, .text].contains(to), to != part.item.format else {
                files.append((from, name))
                continue
            }
            let dir = work.appendingPathComponent("\(i)", isDirectory: true)
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            let open = try await passwords.open(from, name, for: .read, in: dir)
            do { files += try await Converter.convert([open], to: to, named: name, in: dir).files.map { ($0, name) } } catch {
                try Task.checkCancellation()
                throw LibraryError((parts.count == 1 ? "" : "“\(name)”: ") + Converter.reason(error))
            }
        }
        let one = try await SharePrint.file(files, passwords: passwords) { [job] in job.far($0) }
        // The print screen may read it later than the folder here is there.
        guard one.path.hasPrefix(work.path) else { return one }
        let to = ToolFolder.new().appendingPathComponent(one.lastPathComponent)
        try FileManager.default.copyItem(at: one, to: to)
        return to
    }

    var canPrint: Bool { !parts.isEmpty && rules.items.allSatisfy { SharePrint.can($0.ext) } }

    /// The words of the text files, with an empty line between them.
    func text() async throws -> String {
        let files = try await make()
        return try await aside {
            defer { files.forEach { try? FileManager.default.removeItem(at: $0) } }
            return try files.map { file in
                guard let text = WebText.readText(file) else { throw LibraryError("“\(file.lastPathComponent)” can't be read.") }
                return text
            }.joined(separator: "\n\n")
        }
    }

    /// The documents were shared from here: My files can be filtered by that.
    func shared() {
        job.saved = true
        let ids = docs.map(\.id)
        guard !ids.isEmpty else { return }
        _ = try? Library.shared.change { store in
            for id in ids {
                try store.update(id) {
                    $0.shared = true
                    $0.used = Date()
                }
            }
        }
    }
}
