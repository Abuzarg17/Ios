import Foundation

/**
 A file to be kept in My files: under [name] (without extension), with a copy of the folder [side]
 beside it, in [folder] if not where the others go. [take]: it is needed nowhere else, so it is
 moved, which is quick and needs no room for a second one.
 */
struct NewDoc {
    var file: URL
    var name: String
    var side: URL?
    var folder: String?
    var take: Bool

    init(_ file: URL, name: String? = nil, side: URL? = nil, folder: String? = nil, take: Bool = false) {
        self.file = file
        self.name = name ?? file.deletingPathExtension().lastPathComponent
        self.side = side
        self.folder = folder
        self.take = take
    }
}

/// A folder at the top of My files that PrintJet makes by itself for new documents of one kind,
/// when they come from nowhere in My files. See LibraryStore.folderFor.
enum AutoFolder: String, CaseIterable {
    case scans, idCards, passports, receipts, maths, count, area, converted

    var title: String {
        switch self {
        case .scans: "Documents"
        case .idCards: "ID cards"
        case .passports: "Passports"
        case .receipts: "Receipts"
        case .maths: "Math"
        case .count: "Count"
        case .area: "Measurements"
        case .converted: "Converted files"
        }
    }
}

/// Why a change to My files didn't work, as a sentence for the user.
struct LibraryError: LocalizedError {
    var errorDescription: String?
    init(_ text: String) { errorDescription = text }
}

/**
 My files on disk: every document has a folder of its own with its file, under the document's own
 name, and a [side] folder; an index holds the rest. Foundation only, so the checks run without an
 iPhone (Tests/run-library-checks.sh). Not for several threads: Library.swift calls it from one.

 A change that fails, or whose list can't be written, takes back what it did to files.
 */
final class LibraryStore {
    let dir: URL
    private(set) var docs: [Doc] = []
    /// The ids of the folders made by [folderFor]; they stay known after the user deletes them.
    private var autos: [String: String] = [:]
    /// How many pages a PDF has; 0 for a file without pages, or locked with a password.
    private let pagesIn: (URL) -> Int
    private let fm = FileManager.default

    /// In a document's side folder: the pages of a scan.
    static let scan = "scan"
    private static let sideName = "side"

    /// The Safe is a folder without an entry of its own: its documents have this as their folder.
    /// The one that the false PIN opens is another.
    static let safe = "safe"
    static let decoy = "safe-2"

    static func isSafe(_ folder: String?) -> Bool { folder == safe || folder == decoy }

    private struct Index: Codable {
        var docs: [Doc]
        var autos: [String: String]?
    }

    init(dir: URL, pagesIn: @escaping (URL) -> Int = { _ in 0 }) {
        self.dir = dir
        self.pagesIn = pagesIn
        docs = load()
    }

    var tree: DocTree { DocTree(docs) }

    private func home(_ id: String) -> URL { dir.appendingPathComponent(id, isDirectory: true) }

    /// The file itself, under the document's own name: tools and other apps see that name.
    func file(of doc: Doc) -> URL { home(doc.id).appendingPathComponent(doc.fileName) }

    /**
     What PrintJet keeps beside a document's file: a scan's pages, the text read, a receipt's data.
     Copied with the document; it goes when something else replaces the file, as it wouldn't fit any
     more. It may not exist yet.
     */
    func side(of doc: Doc) -> URL { home(doc.id).appendingPathComponent(Self.sideName, isDirectory: true) }

    // MARK: - New documents

    /**
     Keeps copies of [files], all of them or none. A name that is taken gets a number.

     [from] are the documents and folders they were made from. They are as private as those: they
     get the first PIN among them, and leave neither the Safe nor a locked folder.
     */
    @discardableResult
    func add(_ files: [NewDoc], to folder: String? = nil, from: [Doc] = [], set: (inout Doc) -> Void = { _ in }) throws -> [Doc] {
        try change { all, undo in
            let tree = DocTree(all)
            let sources = from.map { tree[$0.id] ?? $0 }.flatMap { $0.isFolder ? [$0] + tree.under($0.id) : [$0] }
            let lock = sources.lazy.compactMap(\.lock).first
            var made: [Doc] = []
            for f in files {
                let at = tree.placeFor(sources, f.folder ?? folder)
                let ext = f.file.pathExtension.lowercased()
                var doc = Doc(name: Self.free(Self.clean(f.name), ext, false, at, all), ext: ext)
                doc.size = Self.size(f.file)
                doc.pages = pagesIn(f.file)
                doc.folder = at
                doc.place = Self.nextPlace(at, all)
                doc.scanned = Self.hasScan(f.side)
                doc.lock = lock
                set(&doc)
                let kept = file(of: doc), written = part(doc.id).appendingPathComponent(doc.fileName)
                var moved = false
                try keep(doc, &undo) { to in
                    if let side = f.side, fm.fileExists(atPath: side.path) {
                        try fm.copyItem(at: side, to: to.appendingPathComponent(Self.sideName, isDirectory: true))
                    }
                    moved = f.take && (try? fm.moveItem(at: f.file, to: written)) != nil
                    if !moved { try fm.copyItem(at: f.file, to: written) }
                }
                // Back where it was, should another of them fail.
                if moved { undo.append { [fm] in try? fm.moveItem(at: fm.fileExists(atPath: kept.path) ? kept : written, to: f.file) } }
                made.append(doc)
                all.append(doc)
            }
            for doc in made { try ready(doc) }
            return made
        }
    }

    @discardableResult
    func addFolder(_ name: String, to folder: String? = nil, icon: String? = nil, lock: ItemLock? = nil) throws -> Doc {
        try change { all, _ in
            var doc = Self.newFolder(name, folder, all)
            doc.icon = icon
            doc.lock = lock
            all.append(doc)
            return doc
        }
    }

    private static func newFolder(_ name: String, _ folder: String?, _ docs: [Doc]) -> Doc {
        var doc = Doc(name: free(clean(name), "", true, folder, docs))
        doc.isFolder = true
        doc.folder = folder
        doc.place = nextPlace(folder, docs)
        return doc
    }

    /// The folder for new documents of one kind, made when the first one comes; the user may rename
    /// or move it. Once they have deleted it, it isn't made again: nil, the top.
    func folderFor(_ kind: AutoFolder) throws -> String? {
        if let id = autos[kind.rawValue] {
            let tree = self.tree
            return tree[id].map { !tree.isBinned($0) } == true ? id : nil
        }
        return try change { all, undo in
            let folder = Self.newFolder(kind.title, nil, all)
            autos[kind.rawValue] = folder.id
            undo.append { self.autos[kind.rawValue] = nil }
            all.append(folder)
            return folder.id
        }
    }

    // MARK: - Changing

    /**
     Puts [file] in the place of a document's file; its name, folder and everything else stay, but
     for what [set] changes. [side] becomes its side folder; without it the old one goes. Nil if the
     document is gone.
     */
    @discardableResult
    func replace(_ id: String, with file: URL, side: URL? = nil, set: (inout Doc) -> Void = { _ in }) throws -> Doc? {
        // The file as it was, until the list is written too. A copy: the document always has its file, whenever PrintJet is closed.
        let before = dir.appendingPathComponent("\(id).before.part", isDirectory: true)
        try? fm.removeItem(at: before)
        defer { try? fm.removeItem(at: before) }
        return try change { all, undo in
            guard let i = all.firstIndex(where: { $0.id == id && !$0.isFolder }) else { return nil }
            let old = all[i]
            guard file.pathExtension.compare(old.ext, options: .caseInsensitive) == .orderedSame else { throw LibraryError("This is another type of file.") }
            let part = self.part(id)
            try? fm.removeItem(at: part)
            undo.append { [fm] in try? fm.removeItem(at: part) }
            try write(part) { to in
                try fm.copyItem(at: file, to: to.appendingPathComponent("file"))
                if let side, fm.fileExists(atPath: side.path) { try fm.copyItem(at: side, to: to.appendingPathComponent(Self.sideName, isDirectory: true)) }
            }
            var new = old
            new.size = Self.size(file)
            new.pages = pagesIn(file)
            new.changed = Date()
            new.scanned = Self.hasScan(side)
            set(&new)
            let oldFile = self.file(of: old), oldSide = self.side(of: old)
            let keptFile = before.appendingPathComponent("file"), keptSide = before.appendingPathComponent(Self.sideName, isDirectory: true)
            try write(before) { _ in
                try fm.copyItem(at: oldFile, to: keptFile)
                if fm.fileExists(atPath: oldSide.path) { try fm.copyItem(at: oldSide, to: keptSide) }
            }
            undo.append { [fm] in
                _ = try? fm.replaceItemAt(oldFile, withItemAt: keptFile)
                try? fm.removeItem(at: oldSide)
                try? fm.moveItem(at: keptSide, to: oldSide)
            }
            do { _ = try fm.replaceItemAt(self.file(of: old), withItemAt: part.appendingPathComponent("file")) } catch { throw LibraryError("The file couldn't be replaced.") }
            try? fm.removeItem(at: self.side(of: old))
            try? fm.moveItem(at: part.appendingPathComponent(Self.sideName, isDirectory: true), to: self.side(of: old))
            try? fm.removeItem(at: part)
            all[i] = new
            return new
        }
    }

    /// Changes one document's or folder's entry, its name and folder included; nil if it is gone.
    @discardableResult
    func update(_ id: String, by: (inout Doc) -> Void) throws -> Doc? {
        try change { all, undo in
            guard let i = all.firstIndex(where: { $0.id == id }) else { return nil }
            let old = all[i]
            var new = old
            by(&new)
            if new.name != old.name || new.folder != old.folder {
                new.name = Self.free(Self.clean(new.name), new.ext, new.isFolder, new.folder, all.filter { $0.id != id })
            }
            try rename(old, new, "The file couldn't be renamed.", &undo)
            all[i] = new
            return new
        }
    }

    /// Moves documents and folders to the end of [folder] (nil: the top). A folder can't go into itself.
    func move(_ ids: [String], to folder: String?) throws {
        try change { all, undo in
            for id in ids {
                let tree = DocTree(all)
                guard let i = all.firstIndex(where: { $0.id == id }) else { continue }
                let old = all[i]
                if old.folder == folder { continue }
                if old.isFolder, id == folder || tree[folder].map({ tree.around($0).contains { $0.id == id } }) == true { continue }
                var new = old
                new.folder = folder
                new.place = Self.nextPlace(folder, all)
                new.name = Self.free(old.name, old.ext, old.isFolder, folder, all.filter { $0.id != id })
                try rename(old, new, "The file couldn't be moved.", &undo)
                all[i] = new
            }
        }
    }

    /// Copies documents, and folders with all they hold, to the end of [folder]; returns the copies.
    /// PINs come along, reminders and stars don't.
    @discardableResult
    func copy(_ ids: [String], to folder: String?) throws -> [Doc] {
        try change { all, undo in
            let before = DocTree(all)
            var made: [Doc] = []
            func copy(_ old: Doc, _ to: String?) throws -> Doc {
                var new = old
                new.id = UUID().uuidString
                new.folder = to
                new.created = Date()
                new.changed = new.created
                new.place = Self.nextPlace(to, all)
                new.binned = nil
                new.reminder = nil
                new.starred = false
                new.used = nil
                new.name = Self.free(old.name, old.ext, old.isFolder, to, all)
                if !old.isFolder {
                    try keep(new, &undo) { target in
                        try fm.copyItem(at: file(of: old), to: target.appendingPathComponent(new.fileName))
                        if fm.fileExists(atPath: side(of: old).path) { try fm.copyItem(at: side(of: old), to: target.appendingPathComponent(Self.sideName, isDirectory: true)) }
                    }
                }
                all.append(new)
                made.append(new)
                // The children as they were: a folder copied into itself holds what it held before.
                if old.isFolder { for child in before.children(old.id) { _ = try copy(child, new.id) } }
                return new
            }
            let tops = try ids.compactMap { before[$0] }.map { try copy($0, folder) }
            for doc in made where !doc.isFolder { try ready(doc) }
            return tops
        }
    }

    /// The user's own order for what is in one folder.
    func arrange(_ ids: [String]) throws {
        try change { all, _ in
            let places = Dictionary(ids.enumerated().map { ($1, $0) }, uniquingKeysWith: { a, _ in a })
            for i in all.indices { if let place = places[all[i].id] { all[i].place = place } }
        }
    }

    /// Writes something into a document's [side] folder that was made from its file. Not if the file
    /// has changed since, or the document is gone: then it wouldn't fit any more.
    func beside(_ doc: Doc, write: (URL) throws -> Void) throws {
        guard docs.contains(where: { $0.id == doc.id && $0.changed == doc.changed }) else { return }
        try fm.createDirectory(at: side(of: doc), withIntermediateDirectories: true)
        try write(side(of: doc))
    }

    /// Into the bin: they can be brought back until they are deleted.
    func bin(_ ids: [String]) throws {
        let now = Date()
        try change { all, _ in for i in all.indices where ids.contains(all[i].id) { all[i].binned = now } }
    }

    /// Out of the bin, back to where they were; to the top if that folder is gone or in the bin
    /// itself, as it is for something out of a binned folder. What was in the Safe stays in it.
    func restore(_ ids: [String]) throws {
        try change { all, undo in
            for id in ids {
                let tree = DocTree(all)
                guard let i = all.firstIndex(where: { $0.id == id }), tree.isBinned(all[i]) else { continue }
                let old = all[i]
                let there = old.folder.map(tree.hasFolder) ?? true
                let folder = there ? old.folder : tree.root(old)
                var new = old
                new.binned = nil
                new.folder = folder
                new.place = Self.nextPlace(folder, all)
                new.name = Self.free(old.name, old.ext, old.isFolder, folder, all.filter { $0.id != id })
                try rename(old, new, "The file couldn't be restored.", &undo)
                all[i] = new
            }
        }
    }

    /// Deletes documents, and folders with all they hold, for good.
    func delete(_ ids: [String]) throws {
        var gone = Set(ids)
        while true {
            let within = docs.filter { $0.folder.map(gone.contains) == true && !gone.contains($0.id) }
            if within.isEmpty { break }
            gone.formUnion(within.map(\.id))
        }
        try change { all, _ in all.removeAll { gone.contains($0.id) } }
        for id in gone { try? fm.removeItem(at: home(id)) }
    }

    // MARK: - One change

    private typealias Undo = [() -> Void]

    private func change<T>(_ by: (inout [Doc], inout Undo) throws -> T) throws -> T {
        try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
        var all = docs, undo: Undo = []
        do {
            let result = try by(&all, &undo)
            if all != docs { try save(all) }
            docs = all
            return result
        } catch {
            for step in undo.reversed() { step() }
            throw error
        }
    }

    /// The file goes by the document's name.
    private func rename(_ old: Doc, _ new: Doc, _ problem: String, _ undo: inout Undo) throws {
        guard !old.isFolder, new.fileName != old.fileName else { return }
        do { try fm.moveItem(at: file(of: old), to: file(of: new)) } catch { throw LibraryError(problem) }
        undo.append { [fm] in try? fm.moveItem(at: self.file(of: new), to: self.file(of: old)) }
    }

    /// Writes the folder of a new document. It isn't one before it is [ready]: PrintJet may be closed halfway.
    private func keep(_ doc: Doc, _ undo: inout Undo, _ write: (URL) throws -> Void) throws {
        let part = part(doc.id), home = home(doc.id)
        undo.append { [fm] in
            try? fm.removeItem(at: part)
            try? fm.removeItem(at: home)
        }
        try self.write(part, write)
    }

    private func ready(_ doc: Doc) throws {
        do { try fm.moveItem(at: part(doc.id), to: home(doc.id)) } catch { throw LibraryError("The file couldn't be kept.") }
    }

    /// A document's folder while it is written.
    private func part(_ id: String) -> URL { dir.appendingPathComponent("\(id).part", isDirectory: true) }

    /// Writes files into [folder]; if that fails, nothing of them stays.
    private func write(_ folder: URL, _ by: (URL) throws -> Void) throws {
        do {
            try fm.createDirectory(at: folder, withIntermediateDirectories: true)
            try by(folder)
        } catch {
            try? fm.removeItem(at: folder)
            throw LibraryError("The file couldn't be kept. The iPhone may be full.")
        }
    }

    // MARK: - The index

    private var index: URL { dir.appendingPathComponent("index.json") }

    /// The index, without files that are gone, and with files that it doesn't know (it was damaged,
    /// or never written).
    private func load() -> [Doc] {
        let folders = (try? fm.contentsOfDirectory(at: dir, includingPropertiesForKeys: [.isDirectoryKey])) ?? []
        // PrintJet was closed while these were written.
        for f in folders where f.pathExtension == "part" { try? fm.removeItem(at: f) }
        let saved = (try? Data(contentsOf: index)).flatMap { try? JSONDecoder().decode(Index.self, from: $0) }
        autos = saved?.autos ?? [:]
        let known = (saved?.docs ?? []).filter { $0.isFolder || fm.fileExists(atPath: file(of: $0).path) }
        let ids = Set(known.map(\.id))
        let found: [Doc] = folders.filter { $0.pathExtension.isEmpty && !ids.contains($0.lastPathComponent) }.compactMap { folder in
            let files = ((try? fm.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)) ?? []).filter { $0.lastPathComponent != Self.sideName }
            guard files.count == 1, let f = files.first else { return nil }
            var doc = Doc(name: f.deletingPathExtension().lastPathComponent, ext: f.pathExtension)
            doc.id = folder.lastPathComponent
            doc.size = Self.size(f)
            doc.pages = pagesIn(f)
            doc.created = (try? fm.attributesOfItem(atPath: f.path)[.modificationDate] as? Date) ?? Date()
            doc.changed = doc.created
            doc.scanned = Self.hasScan(folder.appendingPathComponent(Self.sideName))
            return doc
        }.sorted { $0.created < $1.created }
        return (known + found).map { d in
            guard let f = d.folder, !Self.isSafe(f), !ids.contains(f) else { return d }
            var top = d
            top.folder = nil
            return top
        }
    }

    private func save(_ docs: [Doc]) throws {
        do { try JSONEncoder().encode(Index(docs: docs, autos: autos)).write(to: index, options: .atomic) } catch {
            throw LibraryError("The list of files couldn't be saved. The iPhone may be full.")
        }
    }

    // MARK: - Names

    private static func free(_ name: String, _ ext: String, _ isFolder: Bool, _ folder: String?, _ docs: [Doc]) -> String {
        let tree = DocTree(docs)
        guard tree.isTaken(name, ext: ext, isFolder: isFolder, folder: folder) else { return name }
        var n = 1
        while tree.isTaken("\(name) (\(n))", ext: ext, isFolder: isFolder, folder: folder) { n += 1 }
        return "\(name) (\(n))"
    }

    private static func nextPlace(_ folder: String?, _ docs: [Doc]) -> Int {
        (docs.filter { $0.folder == folder }.map(\.place).max() ?? -1) + 1
    }

    /// Bytes of a name; a number in brackets, the extension and ".part" come after it.
    private static let longest = 200

    /// [name] without what a file's name can't have, and not longer than iOS allows (255 bytes with
    /// the rest). [ending] says what a new file is, such as " page 3": it stays when a long name is cut.
    static func clean(_ name: String, ending: String = "") -> String {
        func plain(_ text: String) -> String {
            String(String.UnicodeScalarView(text.unicodeScalars.map { $0.value < 32 || "/\\:*?\"<>|".unicodeScalars.contains($0) ? " " : $0 }))
        }
        var n = plain(name)
        while let first = n.first, first == " " || first == "." { n.removeFirst() }
        let end = plain(ending)
        while !n.isEmpty, (n + end).utf8.count > longest { n.removeLast() }
        func trimmed(_ s: String) -> String {
            var t = s
            while t.last?.isWhitespace == true { t.removeLast() }
            return t
        }
        n = trimmed(n)
        return trimmed((n.isEmpty ? "Document" : n) + end)
    }

    /// Why [name] can't be the name of this document or folder, as a sentence; nil if it can.
    /// [except]: the one being renamed.
    static func problem(_ name: String, ext: String, isFolder: Bool, folder: String?, tree: DocTree, except: String? = nil) -> String? {
        let forbidden = "\\/?%*|\"<>:"
        let n = name.trimmingCharacters(in: .whitespacesAndNewlines)
        if n.isEmpty { return "Enter a name." }
        if name.unicodeScalars.contains(where: { $0.value < 32 || forbidden.unicodeScalars.contains($0) }) {
            return "A name can't have any of these: " + forbidden.map(String.init).joined(separator: " ")
        }
        if n.hasPrefix(".") { return "A name can't start with a dot." }
        if clean(n) != n { return "This name is too long." }
        if tree.isTaken(n, ext: ext, isFolder: isFolder, folder: folder, except: except) {
            return isFolder ? "There is already a folder with this name." : "There is already a file with this name."
        }
        return nil
    }

    private static func size(_ file: URL) -> Int64 {
        ((try? FileManager.default.attributesOfItem(atPath: file.path))?[.size] as? NSNumber)?.int64Value ?? 0
    }

    private static func hasScan(_ side: URL?) -> Bool {
        side.map { FileManager.default.fileExists(atPath: $0.appendingPathComponent(scan).path) } ?? false
    }
}
