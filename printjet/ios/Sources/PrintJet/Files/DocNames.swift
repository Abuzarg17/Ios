import Foundation

/// One part of the names of new documents; [value] is a pattern for a date or time, and the words
/// themselves for text.
struct NamePart: Codable, Hashable {
    enum Kind: String, Codable { case date, time, text }

    var kind: Kind
    var value: String

    /// Stands for the number of the document today: "Doc 1".
    static let numbered = "Doc N"

    var isNumbered: Bool { kind == .text && value.trimmingCharacters(in: .whitespaces) == Self.numbered }

    func written(_ now: Date, number: Int, locale: Locale = .current) -> String {
        if kind == .text { return isNumbered ? "Doc \(number)" : value.trimmingCharacters(in: .whitespaces) }
        let f = DateFormatter()
        f.locale = locale
        f.dateFormat = value
        return f.string(from: now)
    }
}

/// Names for new documents, in the format chosen in Settings, and for folders and archives.
enum DocNames {
    static let mostParts = 3
    static let mostText = 20

    static let dates = ["MMM dd", "dd MMMM yyyy", "dd-MM", "MM-dd", "dd-MM-yy", "MM-dd-yy", "yy-MM-dd"]
    /// With a dot: a colon can't be in a file's name.
    static let times = ["hh.mm", "H.mm"]

    static let usual = [NamePart(kind: .date, value: dates[0]), NamePart(kind: .text, value: NamePart.numbered)]

    private static let key = "nameFormat"

    /// The parts of a new name, in their order. Parts without words are left out; without any part
    /// it is the usual format again.
    static var format: [NamePart] {
        get {
            let saved = UserDefaults.standard.data(forKey: key).flatMap { try? JSONDecoder().decode([NamePart].self, from: $0) } ?? []
            return saved.isEmpty ? usual : saved
        }
        set {
            let parts = newValue.filter { !$0.value.trimmingCharacters(in: .whitespaces).isEmpty }
            UserDefaults.standard.set(try? JSONEncoder().encode(parts), forKey: key)
        }
    }

    /// The name for a document made now, without its extension.
    static func next(in docs: [Doc], now: Date = Date()) -> String {
        name(format, now, number: number(docs, format, now: now))
    }

    /// The number of the document made now: how many scans and PDFs came today, and one more. A
    /// name that a document of today has isn't used again.
    static func number(_ docs: [Doc], _ parts: [NamePart], now: Date = Date()) -> Int {
        let today = docs.filter { !$0.isFolder && Calendar.current.isDate($0.created, inSameDayAs: now) && $0.created <= now }
        var n = today.filter { $0.kind == .pdf || $0.kind == .picture }.count + 1
        guard parts.contains(where: \.isNumbered) else { return n }
        let taken = Set(today.map(\.name))
        while taken.contains(name(parts, now, number: n)) { n += 1 }
        return n
    }

    static func name(_ parts: [NamePart], _ now: Date, number: Int, locale: Locale = .current) -> String {
        // "Dec 22, Doc 1" reads better than with a dash.
        let comma = parts.count > 1 && parts[0].kind == .date && parts[1].isNumbered && !parts.contains { $0.kind == .time }
        var all = ""
        for (i, part) in parts.enumerated() {
            all += (i == 0 ? "" : i == 1 && comma ? ", " : " - ") + part.written(now, number: number, locale: locale)
        }
        return LibraryStore.clean(all.prefix(1).uppercased() + all.dropFirst())
    }

    /// "Dec 22, Folder 1": the first number that is free.
    static func numbered(_ label: String, now: Date = Date(), taken: (String) -> Bool) -> String {
        let f = DateFormatter()
        f.dateFormat = "MMM d"
        let day = f.string(from: now)
        var n = 1
        while taken("\(day), \(label) \(n)") { n += 1 }
        return "\(day), \(label) \(n)"
    }

    /// "Dec 22, Archive 3" for the third archive made that day, also if the others are gone by now.
    static func archive(now: Date = Date(), in saved: UserDefaults = .standard, taken: (String) -> Bool) -> String {
        let day = Calendar.current.dateComponents([.year, .month, .day], from: now), today = "\(day.year ?? 0)-\(day.month ?? 0)-\(day.day ?? 0)"
        let made = saved.string(forKey: "archiveDay") == today ? saved.integer(forKey: "archivesMade") : 0
        var n = 0
        let name = numbered("Archive", now: now) { name in
            n += 1
            return n <= made || taken(name)
        }
        saved.set(today, forKey: "archiveDay")
        saved.set(max(n, made), forKey: "archivesMade")
        return name
    }
}
