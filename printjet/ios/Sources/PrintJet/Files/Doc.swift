import Foundation

/// What a file is, by its extension.
enum DocKind: String, CaseIterable, Codable {
    case pdf, picture, word, excel, slides, text, archive, media, other

    var label: String {
        switch self {
        case .pdf: "PDF"
        case .picture: "Picture"
        case .word: "Word"
        case .excel: "Excel"
        case .slides: "PowerPoint"
        case .text: "Text"
        case .archive: "Archive"
        case .media: "Sound or video"
        case .other: "File"
        }
    }

    var extensions: [String] {
        switch self {
        case .pdf: ["pdf"]
        case .picture: ["jpg", "jpeg", "png", "webp", "heic", "heif", "gif", "bmp", "tif", "tiff"]
        case .word: ["docx", "doc", "docm", "dotx", "rtf", "odt"]
        case .excel: ["xlsx", "xls", "csv", "ods"]
        case .slides: ["pptx", "ppt", "pps", "pot", "odp"]
        case .text: ["txt", "md", "log", "html", "htm", "xml"]
        case .archive: ["zip", "rar", "7z", "tar", "gz", "tgz"]
        case .media: ["mp3", "m4a", "aac", "wav", "caf", "mp4", "mov", "m4v"]
        case .other: []
        }
    }

    /// SF Symbol for a file that has no preview.
    var symbol: String {
        switch self {
        case .pdf: "doc.richtext"
        case .picture: "photo"
        case .word: "doc.text"
        case .excel: "tablecells"
        case .slides: "play.rectangle"
        case .text: "text.alignleft"
        case .archive: "doc.zipper"
        case .media: "waveform"
        case .other: "doc"
        }
    }

    static func of(_ ext: String) -> DocKind {
        let e = ext.lowercased()
        return allCases.first { $0.extensions.contains(e) } ?? .other
    }
}

/// The PIN of one document or folder: [pin] is what Lock/Pins.swift keeps of it, never the PIN itself.
struct ItemLock: Codable, Hashable {
    var pin: String
    var face: Bool
}

/// A reminder on a document: when, the words to show, and at most one second time.
struct DocReminder: Codable, Hashable {
    var at: Date
    var text = ""
    var again: Date?
}

/// A document or a folder in My files; [name] is without the extension, and safe as a file's name.
struct Doc: Codable, Identifiable, Hashable {
    var id = UUID().uuidString
    var name: String
    /// Empty for a folder.
    var ext = ""
    var size: Int64 = 0
    /// 0 if it has none, or it isn't known.
    var pages = 0
    var created = Date()
    /// When its content last changed.
    var changed = Date()
    /// The id of the folder it is in; nil at the top.
    var folder: String?
    var isFolder = false
    /// A folder's picture, by the name the folder dialog gave it.
    var icon: String?
    /// Its place in the user's own order.
    var place = 0
    var starred = false
    /// It carries a signature, or was shared from here: My files can be filtered by these.
    var signed = false
    var shared = false
    /// Made by scanning.
    var scanned = false
    /// When it was put in the bin. What is in a binned folder has no time of its own.
    var binned: Date?
    var lock: ItemLock?
    var reminder: DocReminder?
    /// When it was last opened, renamed, locked or shared.
    var used: Date?

    var kind: DocKind { .of(ext) }
    var fileName: String { ext.isEmpty ? name : "\(name).\(ext)" }

    /// "3 pages", "PNG", "PDF · 2 pages": what a list says under the name.
    var detail: String {
        let count = pages == 1 ? "1 page" : "\(pages) pages"
        if scanned && pages > 0 { return count }
        return pages > 0 ? "\(ext.uppercased()) · \(count)" : ext.isEmpty ? DocKind.other.label : ext.uppercased()
    }
}

extension Doc {
    private enum CodingKeys: String, CodingKey {
        case id, name, ext, size, pages, created, changed, folder, isFolder, icon, place, starred, signed, shared, scanned, binned, lock, reminder, used
    }

    /// What an older version of PrintJet didn't write gets its usual value.
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        name = try c.decode(String.self, forKey: .name)
        ext = try c.decodeIfPresent(String.self, forKey: .ext) ?? ""
        size = try c.decodeIfPresent(Int64.self, forKey: .size) ?? 0
        pages = try c.decodeIfPresent(Int.self, forKey: .pages) ?? 0
        created = try c.decodeIfPresent(Date.self, forKey: .created) ?? Date()
        changed = try c.decodeIfPresent(Date.self, forKey: .changed) ?? created
        folder = try c.decodeIfPresent(String.self, forKey: .folder)
        isFolder = try c.decodeIfPresent(Bool.self, forKey: .isFolder) ?? false
        icon = try c.decodeIfPresent(String.self, forKey: .icon)
        place = try c.decodeIfPresent(Int.self, forKey: .place) ?? 0
        starred = try c.decodeIfPresent(Bool.self, forKey: .starred) ?? false
        signed = try c.decodeIfPresent(Bool.self, forKey: .signed) ?? false
        shared = try c.decodeIfPresent(Bool.self, forKey: .shared) ?? false
        scanned = try c.decodeIfPresent(Bool.self, forKey: .scanned) ?? false
        binned = try c.decodeIfPresent(Date.self, forKey: .binned)
        lock = try c.decodeIfPresent(ItemLock.self, forKey: .lock)
        reminder = try c.decodeIfPresent(DocReminder.self, forKey: .reminder)
        used = try c.decodeIfPresent(Date.self, forKey: .used)
    }
}

/// My files as a tree, for the questions the screens ask about it.
struct DocTree {
    let docs: [Doc]
    private let byId: [String: Doc]
    private let inside: [String?: [Doc]]

    /// Folders in folders; only a damaged index could go deeper, in a circle.
    private static let maxDepth = 100

    init(_ docs: [Doc]) {
        self.docs = docs
        byId = Dictionary(docs.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        inside = Dictionary(grouping: docs, by: { $0.folder })
    }

    subscript(id: String?) -> Doc? { id.flatMap { byId[$0] } }

    /// What is in a folder (nil: at the top) and not in the bin, in the user's own order.
    func children(_ folder: String?) -> [Doc] {
        (inside[folder] ?? []).filter { $0.binned == nil }.sorted { $0.place < $1.place }
    }

    /// What is in a folder, also what was put in the bin from there, in no order.
    func all(in folder: String?) -> [Doc] { inside[folder] ?? [] }

    /// Everything in a folder, also in the folders within it, without what was binned from there.
    func under(_ folder: String?) -> [Doc] {
        children(folder).flatMap { $0.isFolder ? [$0] + under($0.id) : [$0] }
    }

    /// [docs] with everything that goes when they are deleted for good: what was binned out of a folder earlier is still in it.
    func whole(_ docs: [Doc]) -> [Doc] {
        var seen: Set<String> = [], out: [Doc] = [], next = docs
        while !next.isEmpty {
            next = next.filter { seen.insert($0.id).inserted }
            out += next
            next = next.flatMap { $0.isFolder ? all(in: $0.id) : [] }
        }
        return out
    }

    /// [docs] without those that lie in another one of them: with its folder, a document is there already.
    func outermost(_ docs: [Doc]) -> [Doc] {
        let folders = Set(docs.filter(\.isFolder).map(\.id))
        return folders.isEmpty ? docs : docs.filter { doc in !around(doc).contains { folders.contains($0.id) } }
    }

    /// What a list of everything from [folder] on shows (filters, search, recent documents): also what
    /// is in the folders within it, but nothing out of a locked one. The locked one itself is there.
    func open(_ folder: String?) -> [Doc] {
        children(folder).flatMap { $0.isFolder && $0.lock == nil ? [$0] + open($0.id) : [$0] }
    }

    /// How many things a folder holds.
    func items(_ folder: Doc) -> Int { children(folder.id).count }

    /// The documents of all folders that aren't locked, the last used first.
    func recent() -> [Doc] { DocSort.recent.of(open(nil).filter { !$0.isFolder }) }

    /// The folders around [doc], the outermost first.
    func around(_ doc: Doc) -> [Doc] {
        var out: [Doc] = [], next = self[doc.folder]
        while let f = next, out.count < Self.maxDepth {
            out.insert(f, at: 0)
            next = self[f.folder]
        }
        return out
    }

    /// Where [doc] is, whatever folders are around it: nil for My files, or one of the Safes.
    func root(_ doc: Doc) -> String? {
        let top = (around(doc).first ?? doc).folder
        return LibraryStore.isSafe(top) ? top : nil
    }

    /// What was put in the bin from My files (nil), or from the Safe: that stays behind the PIN of
    /// the Safe. The last binned first.
    func bin(of root: String?) -> [Doc] {
        docs.filter { $0.binned != nil && self.root($0) == root }.sorted { $0.binned! > $1.binned! }
    }

    /// In the bin, itself or with a folder around it.
    func isBinned(_ doc: Doc) -> Bool { doc.binned != nil || around(doc).contains { $0.binned != nil } }

    /// Whether something can go into this folder: one of the Safes, or one that is there and not in the bin.
    func hasFolder(_ id: String) -> Bool { LibraryStore.isSafe(id) || self[id].map { !isBinned($0) } == true }

    /// In the Safe, or in one that a false PIN opens.
    func isInSafe(_ doc: Doc) -> Bool { LibraryStore.isSafe(doc.folder) || around(doc).contains { LibraryStore.isSafe($0.folder) } }

    /// Has a PIN, stands in a folder that has one, or in the Safe.
    func isPrivate(_ doc: Doc) -> Bool { doc.lock != nil || isInSafe(doc) || around(doc).contains { $0.lock != nil } }

    /// Whether what goes into this folder is private there: the Safe, or a folder that has a PIN or stands in one.
    func isShut(_ folder: String?) -> Bool { LibraryStore.isSafe(folder) || self[folder].map(isPrivate) == true }

    /// The folder for a document made from [from]: [folder], or that of the first of them that is
    /// behind a folder's PIN or in the Safe, if [folder] isn't. What was private stays so.
    func placeFor(_ from: [Doc], _ folder: String?) -> String? {
        if isShut(folder) { return folder }
        return from.first { isInSafe($0) || around($0).contains { $0.lock != nil } }.map(\.folder) ?? folder
    }

    /// Not to be shown in lists of everything (recent documents, search, filters): in the bin, in
    /// the Safe or in a locked folder.
    func isHidden(_ doc: Doc) -> Bool { isBinned(doc) || isInSafe(doc) || around(doc).contains { $0.lock != nil } }

    /// Whether another document or folder there already has this name.
    func isTaken(_ name: String, ext: String, isFolder: Bool, folder: String?, except: String? = nil) -> Bool {
        (inside[folder] ?? []).contains {
            $0.binned == nil && $0.id != except && $0.isFolder == isFolder
                && $0.name.compare(name, options: .caseInsensitive) == .orderedSame
                && $0.ext.compare(ext, options: .caseInsensitive) == .orderedSame
        }
    }
}

/// The order of a list of My files, as the sort menu offers them. One choice counts for every folder.
enum DocSort: String, CaseIterable, Identifiable {
    /// Only at the top: the documents of all folders, the last used first. To open one is to use it.
    case recent
    case nameUp, nameDown, createdNew, createdOld, sizeLarge, sizeSmall, custom

    var id: String { rawValue }

    var title: String {
        switch self {
        case .recent: "Recent"
        case .nameUp: "Name, A to Z"
        case .nameDown: "Name, Z to A"
        case .createdNew: "Created, newest first"
        case .createdOld: "Created, oldest first"
        case .sizeLarge: "Size, largest first"
        case .sizeSmall: "Size, smallest first"
        case .custom: "Custom"
        }
    }

    /// [items] says how many things a folder holds, which is its size here.
    func of(_ docs: [Doc], items: (Doc) -> Int = { _ in 0 }) -> [Doc] {
        switch self {
        case .recent: docs.stably { max($0.changed, $0.used ?? .distantPast) > max($1.changed, $1.used ?? .distantPast) }
        case .nameUp: Self.byName(docs)
        case .nameDown: Self.byName(docs).reversed()
        case .createdNew: docs.stably { $0.created > $1.created }
        case .createdOld: docs.stably { $0.created < $1.created }
        case .sizeLarge: Self.bySize(docs, items, largest: true)
        case .sizeSmall: Self.bySize(docs, items, largest: false)
        case .custom: docs.stably { $0.place < $1.place }
        }
    }

    /// By the rules of the phone's language: "Übersicht" stands at U, "a" beside "A", "Page 10" after "Page 9".
    private static func byName(_ docs: [Doc]) -> [Doc] {
        docs.stably { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
    }

    /// The files, and after them the folders; what is as large as another goes by name.
    private static func bySize(_ docs: [Doc], _ items: (Doc) -> Int, largest: Bool) -> [Doc] {
        let sizes = Dictionary(docs.map { ($0.id, $0.isFolder ? Int64(items($0)) : $0.size) }, uniquingKeysWith: { a, _ in a })
        return byName(docs).stably { a, b in
            if a.isFolder != b.isFolder { return !a.isFolder }
            let x = sizes[a.id] ?? 0, y = sizes[b.id] ?? 0
            return largest ? x > y : x < y
        }
    }
}

extension Array {
    /// Sorted so that what is equal keeps its order.
    func stably(by areInOrder: (Element, Element) -> Bool) -> [Element] {
        enumerated().sorted { a, b in
            if areInOrder(a.element, b.element) { return true }
            if areInOrder(b.element, a.element) { return false }
            return a.offset < b.offset
        }.map(\.element)
    }
}

/// The filter chips of My files, in their order; "All" is none of them.
enum DocFilter: String, CaseIterable, Identifiable {
    case starred, signed, shared, large, other, pdf, doc, xls, ppt, txt

    var id: String { rawValue }

    /// From how many pages on a scan is large.
    private static let largePages = 20
    private static let word: Set<String> = ["doc", "docx"]
    private static let excel: Set<String> = ["xls", "xlsx", "csv"]
    private static let slides: Set<String> = ["ppt", "pptx", "pps", "pot"]
    private static let plain: Set<String> = ["txt"]

    var title: String {
        switch self {
        case .starred: "Starred"
        case .signed: "Signed"
        case .shared: "Shared"
        case .large: "Large"
        case .other: "Other formats"
        case .pdf: "PDF"
        case .doc: "DOC"
        case .xls: "XLS"
        case .ppt: "PPT"
        case .txt: "TXT"
        }
    }

    func fits(_ d: Doc) -> Bool {
        guard !d.isFolder else { return false }
        return switch self {
        case .starred: d.starred
        case .signed: d.signed
        case .shared: d.shared
        case .large: d.scanned && d.pages >= Self.largePages
        case .other: !d.scanned && d.ext != "pdf" && ![Self.word, Self.excel, Self.slides, Self.plain].contains { $0.contains(d.ext) }
        case .pdf: d.ext == "pdf" && !d.scanned
        case .doc: Self.word.contains(d.ext)
        case .xls: Self.excel.contains(d.ext)
        case .ppt: Self.slides.contains(d.ext)
        case .txt: Self.plain.contains(d.ext)
        }
    }
}

extension Array where Element == DocFilter {
    /// A document is listed if it fits any of the chosen filters.
    func fit(_ doc: Doc) -> Bool { !doc.isFolder && (isEmpty || contains { $0.fits(doc) }) }

    /// After a tap on a chip: chosen or not any more, in the order they were chosen. None left is "All".
    func toggled(_ filter: DocFilter) -> [DocFilter] { contains(filter) ? self.filter { $0 != filter } : self + [filter] }

    /// The chips as they stand after "All": the chosen ones first.
    var chips: [DocFilter] { self + DocFilter.allCases.filter { !contains($0) } }
}
