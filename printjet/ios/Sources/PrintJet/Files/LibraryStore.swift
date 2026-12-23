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
    /// If they were counted already.
    var pages: Int?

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
    /// Also there: what was read from its receipts (ReceiptPages.swift).
    static let receipts = "receipt.json"
    private static let sideName = "side"

    /// The Safe is a folder without an entry of its own: its documents have this as their folder.
    /// The one that the false PIN opens is another.
    static let safe = "safe"
    static let decoy = "safe-2"
    /// And the one of a false PIN that was made with the false PIN.
    static let decoyOfDecoy = "safe-3"

    static func isSafe(_ folder: String?) -> Bool { folder == safe || folder == decoy || folder == decoyOfDecoy }

    private struct Index: Codable {
        var docs: [Doc]
        var autos: [String: String]?
    }

    /// How a document's folder is kept out of the iPhone's backup while it is in the Safe (Files/Library.swift).
    struct Shelter {
        var set: (_ folder: URL, _ on: Bool) throws -> Void = { _, _ in }
        var isSet: (_ folder: URL) -> Bool = { _ in false }
    }

    private let shelter: Shelter

    /// The list is there but can't be read, as before the iPhone is unlocked for the first time: nothing
    /// may be changed then, or the list would be lost. See `reopen`.
    private(set) var isClosed = false

    init(dir: URL, shelter: Shelter = Shelter(), pagesIn: @escaping (URL) -> Int = { _ in 0 }) {
        self.dir = dir
        self.shelter = shelter
        self.pagesIn = pagesIn
        docs = load()
    }

    /// Tries again to read a list that couldn't be read.
    func reopen() { if isClosed { docs = load() } }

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
            var names = Names(all)
            return try add(files, folder, from, &all, &names, &undo, set)
        }
    }

    /// A file of a tree, in the folders [around] it, the outermost first.
    struct Within {
        var around: [String]
        var file: NewDoc
    }

    /**
     Keeps a whole folder at once, all of it or nothing: a new one called [name], with the folders [folders],
     each given by the names from the outermost on, and [files] in them. [lock]: the PIN of what it came from.
     */
    @discardableResult
    func addTree(_ name: String, to folder: String? = nil, lock: ItemLock? = nil, folders: [[String]] = [], files: [Within]) throws -> Doc {
        try change { all, undo in
            var names = Names(all), ids: [[String]: String] = [:]
            func make(_ name: String, _ folder: String?) -> Doc {
                var doc = Doc(name: names.free(Self.clean(name), "", true, folder))
                doc.isFolder = true
                doc.folder = folder
                doc.place = names.nextPlace(folder)
                return doc
            }
            var root = make(name, folder)
            root.lock = lock
            all.append(root)
            ids[[]] = root.id
            func id(_ path: [String]) -> String {
                if let known = ids[path] { return known }
                let new = make(path[path.count - 1], id(Array(path.dropLast())))
                all.append(new)
                ids[path] = new.id
                return new.id
            }
            for path in folders { _ = id(path) }
            _ = try add(files.map { f in
                var new = f.file
                new.folder = id(f.around)
                return new
            }, root.id, [], &all, &names, &undo) { _ in }
            return root
        }
    }

    private func add(_ files: [NewDoc], _ folder: String?, _ from: [Doc], _ all: inout [Doc], _ names: inout Names, _ undo: inout Undo, _ set: (inout Doc) -> Void) throws -> [Doc] {
        let tree = DocTree(all)
        let sources = from.map { tree[$0.id] ?? $0 }.flatMap { $0.isFolder ? [$0] + tree.under($0.id) : [$0] }
        let lock = sources.lazy.compactMap(\.lock).first
        var made: [Doc] = []
        for f in files {
            let at = tree.placeFor(sources, f.folder ?? folder)
            let ext = f.file.pathExtension.lowercased()
            var doc = Doc(name: names.free(Self.clean(f.name), ext, false, at), ext: ext)
            doc.size = Self.size(f.file)
            doc.pages = f.pages ?? pagesIn(f.file)
            doc.folder = at
            doc.place = names.nextPlace(at)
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
        try list(all, &undo)
        for doc in made { try ready(doc) }
        return made
    }

    /// Before new files are [ready]: should iOS end PrintJet then, each has its folder and its PIN, and `load` does the rest.
    /// A file that no list knows would turn up in the open.
    private func list(_ all: [Doc], _ undo: inout Undo) throws {
        let before = docs
        undo.insert({ try? self.save(before) }, at: 0)
        try save(all)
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

    /// What PrintJet keeps in this folder by itself, if it does.
    func autoOf(_ id: String) -> AutoFolder? { autos.first { $0.value == id }.flatMap { AutoFolder(rawValue: $0.key) } }

    // MARK: - Changing

    /**
     Puts [file] in the place of a document's file; its name, folder and everything else stay, but
     for what [set] changes. [side] becomes its side folder; without it the old one goes. Nil if the
     document is gone.

     [pages] says for each page of [file] which of the old ones it is, nil for one from elsewhere: what
     was read from receipts goes with them. Left out, they are the same ones, as long as there are as many.
     */
    @discardableResult
    func replace(_ id: String, with file: URL, side: URL? = nil, pages: [Int?]? = nil, set: (inout Doc) -> Void = { _ in }) throws -> Doc? {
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
            let count = pagesIn(file)
            try write(part) { to in
                try fm.copyItem(at: file, to: to.appendingPathComponent("file"))
                let new = to.appendingPathComponent(Self.sideName, isDirectory: true)
                if let side, fm.fileExists(atPath: side.path) { try fm.copyItem(at: side, to: new) }
                if pages != nil || Self.isSame(old.pages, count) { try Self.follow(self.side(of: old), to: new, pages) }
            }
            var new = old
            new.size = Self.size(file)
            new.pages = count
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
            // The new file isn't kept out of the backup by itself.
            if DocTree(all).isInSafe(old) { try? shelter.set(home(id), true) }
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
            let first = DocTree(all)
            for id in first.outermost(ids.compactMap { first[$0] }).map(\.id) {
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
            let tops = try before.outermost(ids.compactMap { before[$0] }).map { try copy($0, folder) }
            try list(all, &undo)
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

    // MARK: - What was read from receipts

    /// Takes what was read from the receipts of [from] along to a document made from it: [pages] as for
    /// `replace`. Left out, nothing goes along if there are more or fewer pages.
    func follow(_ from: Doc, to: Doc, pages: [Int?]? = nil) throws {
        guard fm.fileExists(atPath: side(of: from).appendingPathComponent(Self.receipts).path), pages != nil || Self.isSame(from.pages, to.pages) else { return }
        try beside(to) { try Self.follow(side(of: from), to: $0, pages) }
    }

    /// Whether a file with [new] pages has those of one with [old], if nobody says anything else. 0: a password hides how many there are.
    private static func isSame(_ old: Int, _ new: Int) -> Bool { old == new || old == 0 || new == 0 }

    /// From one side folder to another. What is there already stays. A document that no receipt goes
    /// along to doesn't become one with receipts by this.
    private static func follow(_ from: URL, to: URL, _ pages: [Int?]?) throws {
        typealias Page = [String: Any]
        func read(_ side: URL) -> [Page]? {
            guard let data = try? Data(contentsOf: side.appendingPathComponent(receipts)) else { return nil }
            return ((try? JSONSerialization.jsonObject(with: data)) as? [String: Any])?["pages"] as? [Page] ?? []
        }
        func number(_ p: Page) -> Int { p["page"] as? Int ?? -1 }
        guard let old = read(from) else { return }
        let own = read(to)
        var all = own ?? []
        if let pages {
            let found = old.filter { $0["receipt"] is Page }.map(number)
            // None at all: it is from the Receipts tool, so any page may be one that isn't read yet.
            if own == nil, !pages.contains(where: { $0.map { found.isEmpty || found.contains($0) } == true }) { return }
            for (i, was) in pages.enumerated() where !all.contains(where: { number($0) == i }) {
                guard let was, var page = old.first(where: { number($0) == was }) else { continue }
                page["page"] = i
                all.append(page)
            }
            all.sort { number($0) < number($1) }
        } else if own == nil { all = old } else { return }
        try FileManager.default.createDirectory(at: to, withIntermediateDirectories: true)
        try JSONSerialization.data(withJSONObject: ["pages": all]).write(to: to.appendingPathComponent(receipts), options: .atomic)
    }

    /// Into the bin: they can be brought back until they are deleted.
    func bin(_ ids: [String]) throws {
        let now = Date()
        try change { all, _ in for i in all.indices where ids.contains(all[i].id) { all[i].binned = now } }
    }

    /// Out of the bin, back to where they were; to the top if that folder is gone or in the bin
    /// itself, as it is for something out of a binned folder. What was in the Safe stays in it, and
    /// what was in a locked folder gets the PIN of that folder if it can't go back there.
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
                if !there, new.lock == nil { new.lock = tree.around(old).last { $0.lock != nil }?.lock }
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
        reopen()
        if isClosed { throw LibraryError("My files can't be read just now. Unlock the iPhone, then open PrintJet again.") }
        try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
        var all = docs, undo: Undo = []
        do {
            let result = try by(&all, &undo)
            let before = Self.inSafe(docs), after = Self.inSafe(all)
            for id in after.subtracting(before) where fm.fileExists(atPath: home(id).path) {
                undo.append { try? self.shelter.set(self.home(id), false) }
                do { try shelter.set(home(id), true) } catch { throw LibraryError("That couldn't be put into the Safe.") }
            }
            if all != docs {
                let old = docs
                // Once all else is as it was.
                undo.insert({ try? self.save(old) }, at: 0)
                try save(all)
            }
            docs = all
            // Should PrintJet be closed before this, the next start does it (load).
            for id in before.subtracting(after) where fm.fileExists(atPath: home(id).path) { try? shelter.set(home(id), false) }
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
    /// What is in the Safe has a list of its own: the names there are private too, and the backup gets neither.
    private var safeIndex: URL { dir.appendingPathComponent("safe.json") }
    /// What the two lists hold now.
    private var written: (open: [Doc], safe: [Doc], autos: [String: String])?

    /// The documents in one of the Safes, also those in folders there and in its bin.
    private static func inSafe(_ docs: [Doc]) -> Set<String> {
        guard docs.contains(where: { isSafe($0.folder) }) else { return [] }
        let tree = DocTree(docs)
        return Set(docs.filter { !$0.isFolder && tree.isInSafe($0) }.map(\.id))
    }

    /// The lists that are as PrintJet wrote them.
    private var good: Set<URL> = []

    /// A list as it was before the last change: for one that is damaged. PINs and folders are only there.
    private func previous(_ list: URL) -> URL { list.deletingPathExtension().appendingPathExtension("previous.json") }

    /// Nil if there is none. One that is damaged is kept beside, and the one before it counts. Throws if it can't be read now.
    private func read(_ list: URL) throws -> Index? {
        if fm.fileExists(atPath: list.path) {
            let data = try Data(contentsOf: list)
            if let known = try? JSONDecoder().decode(Index.self, from: data) {
                good.insert(list)
                return known
            }
            let aside = list.appendingPathExtension("damaged")
            try? fm.removeItem(at: aside)
            try? fm.copyItem(at: list, to: aside)
            try? shelter.set(aside, true)
        }
        return (try? Data(contentsOf: previous(list))).flatMap { try? JSONDecoder().decode(Index.self, from: $0) }
    }

    /// The one file in a document's folder; nil if there is none, or more.
    private func only(_ folder: URL) -> URL? {
        let files = ((try? fm.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)) ?? []).filter { $0.lastPathComponent != Self.sideName }
        return files.count == 1 ? files[0] : nil
    }

    /// The lists, without files that are gone, and with files that they don't know (a list was damaged,
    /// or never written). After a restore from a backup, the files of the Safe and its list are missing.
    private func load() -> [Doc] {
        let saved: Index?, inside: Index?
        do { (saved, inside) = (try read(index), try read(safeIndex)) } catch {
            isClosed = true
            return []
        }
        isClosed = false
        // PrintJet was closed while these were written; one that is in a list was complete.
        let listed = Set(((saved?.docs ?? []) + (inside?.docs ?? [])).map(\.id))
        for f in (try? fm.contentsOfDirectory(at: dir, includingPropertiesForKeys: nil)) ?? [] where f.pathExtension == "part" {
            let id = f.deletingPathExtension().lastPathComponent
            if listed.contains(id), !fm.fileExists(atPath: home(id).path), (try? fm.moveItem(at: f, to: home(id))) != nil { continue }
            try? fm.removeItem(at: f)
        }
        let folders = (try? fm.contentsOfDirectory(at: dir, includingPropertiesForKeys: [.isDirectoryKey])) ?? []
        autos = saved?.autos ?? [:]
        // In both lists, if PrintJet was closed between writing the two: then it is in the Safe.
        let hidden = inside?.docs ?? [], twice = Set(hidden.map(\.id))
        let all = (saved?.docs ?? []).filter { !twice.contains($0.id) } + hidden
        let known: [Doc] = all.compactMap { doc in
            if doc.isFolder || fm.fileExists(atPath: file(of: doc).path) { return doc }
            // Closed after the file got another name, but before the list did: it keeps its PIN and its folder.
            guard let f = only(home(doc.id)) else { return nil }
            var new = doc
            (new.name, new.ext) = (f.deletingPathExtension().lastPathComponent, f.pathExtension)
            return new
        }
        let ids = Set(known.map(\.id))
        let found: [Doc] = folders.filter { $0.pathExtension.isEmpty && !ids.contains($0.lastPathComponent) }.compactMap { folder in
            guard let f = only(folder) else { return nil }
            var doc = Doc(name: f.deletingPathExtension().lastPathComponent, ext: f.pathExtension)
            doc.id = folder.lastPathComponent
            doc.size = Self.size(f)
            doc.pages = pagesIn(f)
            doc.created = (try? fm.attributesOfItem(atPath: f.path)[.modificationDate] as? Date) ?? Date()
            doc.changed = doc.created
            doc.scanned = Self.hasScan(folder.appendingPathComponent(Self.sideName))
            // It was in the Safe: it doesn't turn up in the open.
            if shelter.isSet(folder) { doc.folder = Self.safe }
            return doc
        }.sorted { $0.created < $1.created }
        let docs = (known + found).map { d in
            guard let f = d.folder, !Self.isSafe(f), !ids.contains(f) else { return d }
            var top = d
            // Its folder is gone. What was in the Safe stays there.
            top.folder = twice.contains(d.id) ? Self.safe : nil
            return top
        }
        // What the backup may have, as PrintJet may have been closed before it was said.
        let safe = Self.inSafe(docs)
        for d in docs where !d.isFolder && shelter.isSet(home(d.id)) != safe.contains(d.id) { try? shelter.set(home(d.id), safe.contains(d.id)) }
        return docs
    }

    /**
     Two lists can't be written at the same moment. What moves from one to the other is written where it
     goes first: closed in between, PrintJet finds it in both, never in none.
     */
    private func save(_ docs: [Doc]) throws {
        let hasSafe = docs.contains { Self.isSafe($0.folder) }, tree = DocTree(docs)
        let safe = hasSafe ? docs.filter(tree.isInSafe) : [], open = hasSafe ? docs.filter { !tree.isInSafe($0) } : docs
        func writeOpen() throws {
            if let written, written.open == open, written.autos == autos { return }
            try write(Index(docs: open, autos: autos), to: index)
        }
        func writeSafe() throws {
            // An older PrintJet had them in the one list: then there is no other yet.
            if let written { if written.safe == safe { return } } else if safe.isEmpty, !fm.fileExists(atPath: safeIndex.path) { return }
            if safe.isEmpty { for list in [previous(safeIndex), safeIndex] { try? fm.removeItem(at: list) } }
            if safe.isEmpty, !fm.fileExists(atPath: safeIndex.path) { return }
            try write(Index(docs: safe), to: safeIndex)
            // It is another file each time it is written.
            try? shelter.set(safeIndex, true)
        }
        let leaves = (written?.safe ?? self.docs.filter(self.tree.isInSafe)).contains { old in open.contains { $0.id == old.id } }
        // Written in part, neither is known.
        defer { if written?.open != open || written?.safe != safe { written = nil } }
        if leaves { try writeOpen(); try writeSafe() } else { try writeSafe(); try writeOpen() }
        written = (open, safe, autos)
    }

    private func write(_ list: Index, to file: URL) throws {
        if good.contains(file), let now = try? Data(contentsOf: file), (try? now.write(to: previous(file), options: .atomic)) != nil {
            // Neither goes into the backup: what is in the Safe now may still be in the other.
            try? shelter.set(previous(file), true)
        }
        do { try JSONEncoder().encode(list).write(to: file, options: .atomic); good.insert(file) } catch {
            throw LibraryError("The list of files couldn't be saved. The iPhone may be full.")
        }
    }

    // MARK: - PINs

    /**
     Takes PINs away without taking a document along: what is in the Safes [roots] moves to an ordinary
     folder each, in the bin what was in the bin there; with [locks], every document and folder loses its own.
     All of it, or nothing. Called before the PINs themselves go, so that nothing is ever behind a PIN that is gone.
     */
    func openUp(_ roots: [String], locks: Bool) throws {
        try change { all, undo in
            for root in roots {
                let inside = DocTree(all).all(in: root).sorted { $0.place < $1.place }
                guard !inside.isEmpty else { continue }
                var to: String?
                if inside.contains(where: { $0.binned == nil }) {
                    let folder = Self.newFolder("Safe", nil, all)
                    all.append(folder)
                    to = folder.id
                }
                try Self.take(inside, to, &all) { try self.rename($0, $1, "The Safe couldn't be opened.", &undo) }
            }
            if locks { for i in all.indices { all[i].lock = nil } }
        }
    }

    /// The Safe has no PIN any more, as after PrintJet was signed by somebody else, and nor has any
    /// other: what only a false PIN could open is in the one Safe then.
    func joinSafes() throws {
        try change { all, undo in
            let inside = DocTree(all).docs.filter { Self.isSafe($0.folder) && $0.folder != Self.safe }
            try Self.take(inside, Self.safe, &all) { try self.rename($0, $1, "The Safe couldn't be opened.", &undo) }
        }
    }

    private static func take(_ docs: [Doc], _ folder: String?, _ all: inout [Doc], _ rename: (Doc, Doc) throws -> Void) throws {
        for old in docs {
            guard let i = all.firstIndex(where: { $0.id == old.id }) else { continue }
            var new = old
            new.folder = folder
            new.place = nextPlace(folder, all)
            new.name = free(old.name, old.ext, old.isFolder, folder, all.filter { $0.id != old.id })
            try rename(old, new)
            all[i] = new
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

    /// The names and places that are taken, looked up once in each folder: an archive may bring thousands of files.
    private struct Names {
        private let tree: DocTree
        private var taken: [String?: Set<String>] = [:]
        private var places: [String?: Int] = [:]
        /// The last number a name got.
        private var numbers: [String: Int] = [:]

        init(_ docs: [Doc]) { tree = DocTree(docs) }

        private func key(_ name: String, _ ext: String, _ isFolder: Bool) -> String {
            "\(isFolder ? "/" : "")\(name)/\(ext)".folding(options: .caseInsensitive, locale: nil)
        }

        /// [name], or with a number if it is taken there; then it is taken.
        mutating func free(_ name: String, _ ext: String, _ isFolder: Bool, _ folder: String?) -> String {
            var there = taken.removeValue(forKey: folder) ?? Set(tree.all(in: folder).filter { $0.binned == nil }.map { key($0.name, $0.ext, $0.isFolder) })
            defer { taken[folder] = there }
            if there.insert(key(name, ext, isFolder)).inserted { return name }
            let what = "\(folder ?? "")/\(key(name, ext, isFolder))"
            var n = numbers[what] ?? 0
            while true {
                n += 1
                let next = "\(name) (\(n))"
                guard there.insert(key(next, ext, isFolder)).inserted else { continue }
                numbers[what] = n
                return next
            }
        }

        mutating func nextPlace(_ folder: String?) -> Int {
            let next = (places[folder] ?? tree.all(in: folder).map(\.place).max() ?? -1) + 1
            places[folder] = next
            return next
        }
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

    static func hasScan(_ side: URL?) -> Bool {
        side.map { FileManager.default.fileExists(atPath: $0.appendingPathComponent(scan).path) } ?? false
    }
}
