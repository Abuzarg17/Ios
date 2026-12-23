import Foundation

/**
 The names people give their printers ("Home", "Office"), kept in the app's own defaults.

 A name belongs to one physical printer. Neither its model nor its IP address can tell two apart
 (home and office networks often hand out the same addresses), so it goes by the printer's own
 UUID, then by its Bonjour service name. A printer added by IP has only its address.
 */
enum PrinterNames {
    static let key = "printerNames"
    static let maxLength = 40

    static func load(_ defaults: UserDefaults = .standard) -> [String: String] {
        defaults.dictionary(forKey: key) as? [String: String] ?? [:]
    }

    static func save(_ names: [String: String], _ defaults: UserDefaults = .standard) {
        defaults.set(names, forKey: key)
    }

    /// The best id first. Without a UUID, Printer.id: the Bonjour name or "manual:<address>".
    static func ids(_ p: Printer) -> [String] {
        [p.uuid.map { "uuid:" + $0 }, "id:" + p.id].compactMap { $0 }
    }

    static func name(of p: Printer, in names: [String: String]) -> String? {
        ids(p).lazy.compactMap { names[$0] }.first
    }

    /// [names] with [p] called [name]; a blank one, or the printer's own, goes back to that.
    static func setting(_ name: String, for p: Printer, in names: [String: String]) -> [String: String] {
        var out = names
        ids(p).forEach { out[$0] = nil }
        let clean = clean(name)
        if !clean.isEmpty, clean != p.name { out[ids(p)[0]] = clean }
        return out
    }

    static func clean(_ name: String) -> String {
        let words = name.split(whereSeparator: \.isWhitespace).joined(separator: " ")
        return String(words.prefix(maxLength)).trimmingCharacters(in: .whitespaces)
    }

    static func apply(_ names: [String: String], to printers: [Printer]) -> [Printer] {
        printers.map { p in
            var p = p
            p.nickname = name(of: p, in: names)
            return p
        }
    }
}
