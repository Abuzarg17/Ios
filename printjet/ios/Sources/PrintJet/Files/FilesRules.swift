import Foundation

/// What the user chose about My files as a whole.
enum FilePrefs {
    private static let key = "filesBin"

    /// Deleted documents go into the bin first.
    static var bin: Bool {
        get { UserDefaults.standard.object(forKey: key) as? Bool ?? true }
        set { UserDefaults.standard.set(newValue, forKey: key) }
    }
}

/// The bin never empties itself. PrintJet asks about it when something has been in it for 30 days, then every 90 days, three times at most.
enum BinReminder {
    private static let count = "binAsked", last = "binAskedAt", most = 3, day = 86400.0

    static func isDue(_ bin: [Doc], now: Date = Date(), in saved: UserDefaults = .standard) -> Bool {
        guard let oldest = bin.compactMap(\.binned).min(), now.timeIntervalSince(oldest) >= 30 * day else { return false }
        let asked = saved.integer(forKey: count)
        return asked < most && (asked == 0 || now.timeIntervalSince1970 - saved.double(forKey: last) >= 90 * day)
    }

    static func asked(now: Date = Date(), in saved: UserDefaults = .standard) {
        saved.set(saved.integer(forKey: count) + 1, forKey: count)
        saved.set(now.timeIntervalSince1970, forKey: last)
    }
}

/// Names that are offered for a new folder, each with a picture of its own.
enum FolderName: String, CaseIterable, Identifiable {
    case contracts, invoices, receipts, taxes, projects, cheques, health, home, documents, assignments, presentations, materials, timetables

    var id: String { rawValue }
    var title: String { rawValue.prefix(1).uppercased() + rawValue.dropFirst() }

    /// What such a folder has as its Doc.icon.
    var symbol: String {
        switch self {
        case .contracts: "signature"
        case .invoices: "doc.text"
        case .receipts: "list.bullet.rectangle"
        case .taxes: "percent"
        case .projects: "hammer"
        case .cheques: "banknote"
        case .health: "cross.case"
        case .home: "house"
        case .documents: "doc"
        case .assignments: "pencil"
        case .presentations: "chart.bar"
        case .materials: "books.vertical"
        case .timetables: "calendar"
        }
    }

    /// The picture for a folder called [name], if it is one of these.
    static func symbol(for name: String) -> String? { allCases.first { $0.title.compare(name, options: .caseInsensitive) == .orderedSame }?.symbol }

    /// The names under their headings, without those that a folder in [folder] already has.
    static func offered(_ tree: DocTree, _ folder: String?) -> [(group: String, names: [FolderName])] {
        [("Work", [.contracts, .invoices, .receipts, .taxes, .projects]), ("Personal", [.cheques, .health, .home, .contracts, .documents]), ("Education", [.assignments, .presentations, .materials, .timetables])]
            .map { (group: $0.0, names: $0.1.filter { !tree.isTaken($0.title, ext: "", isFolder: true, folder: folder) }) }
            .filter { !$0.names.isEmpty }
    }
}

/// What the screen for the format of names does with its parts.
enum NameBuilder {
    /// A date or time format was tapped: the same one again takes it away, another takes its place. At most one of each.
    static func tap(_ parts: [NamePart], _ kind: NamePart.Kind, _ pattern: String) -> [NamePart] {
        var out = parts
        guard let at = parts.firstIndex(where: { $0.kind == kind }) else {
            if parts.count < DocNames.mostParts { out.append(NamePart(kind: kind, value: pattern)) }
            return out
        }
        if parts[at].value == pattern { out.remove(at: at) } else { out[at].value = pattern }
        return out
    }

    /// What can't be in a file's name isn't taken, nor what goes beyond the 20 letters.
    static func typed(_ new: String) -> String {
        String(new.filter { c in !"/\\:*?\"<>|%".contains(c) && c.unicodeScalars.allSatisfy { $0.value >= 32 } }.prefix(DocNames.mostText))
    }
}

/// Why a file that comes in can't be opened.
enum FileFlaw: Equatable {
    case empty, damaged

    var text: String { self == .empty ? "is empty" : "can't be read; it may be damaged" }

    /// "“a.pdf” can't be read; it may be damaged."
    static func sentence(_ all: [(name: String, flaw: FileFlaw)]) -> String {
        let shown = all.prefix(5).map { "“\($0.name)” \($0.flaw.text)." }
        return shown.joined(separator: "\n") + (all.count > 5 ? "\n\(all.count - 5) more can't be opened either." : "")
    }

    /// The ending a file should have by what it begins with, if its name has none that says it.
    static func ending(_ head: Data) -> String? {
        let b = [UInt8](head.prefix(12))
        func starts(_ s: [UInt8], at: Int = 0) -> Bool { b.count >= at + s.count && Array(b[at..<(at + s.count)]) == s }
        if starts([0x25, 0x50, 0x44, 0x46]) { return "pdf" }
        if starts([0xFF, 0xD8, 0xFF]) { return "jpg" }
        if starts([0x89, 0x50, 0x4E, 0x47]) { return "png" }
        if starts(Array("ftypheic".utf8), at: 4) || starts(Array("ftypheix".utf8), at: 4) || starts(Array("ftypmif1".utf8), at: 4) { return "heic" }
        return nil
    }
}
