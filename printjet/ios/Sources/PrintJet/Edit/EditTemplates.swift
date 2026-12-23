import Foundation

/// A text to put in with one tap. [general] ones are always there: only their value can be changed.
struct EditTemplate: Codable, Hashable {
    var name: String
    var value = ""
    var general = false
}

/// The saved texts: name, address and so on, in a file on this iPhone only.
struct EditTemplates: Equatable {
    private(set) var all: [EditTemplate]

    private static let names = ["Name", "Address", "Institution", "Position", "Email"]

    init(_ saved: [EditTemplate] = []) {
        all = Self.names.map { name in saved.first { $0.general && $0.name == name } ?? EditTemplate(name: name, general: true) } + saved.filter { !$0.general }
    }

    init(_ file: URL) { self.init((try? Data(contentsOf: file)).flatMap { try? JSONDecoder().decode([EditTemplate].self, from: $0) } ?? []) }

    /// Not in the iPhone's backup, which could leave it for iCloud, and only readable while the iPhone is unlocked.
    func write(to file: URL) throws {
        try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        #if canImport(UIKit)
        try JSONEncoder().encode(all).write(to: file, options: [.atomic, .completeFileProtection])
        var file = file, values = URLResourceValues()
        values.isExcludedFromBackup = true
        try file.setResourceValues(values)
        #else
        try JSONEncoder().encode(all).write(to: file, options: .atomic)
        #endif
    }

    /// Puts a text in the place of [old], or adds it. Its name must not be empty; that of a general one stays.
    mutating func save(_ old: EditTemplate?, name: String, value: String) {
        let name = old?.general == true ? old!.name : name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty else { return }
        let new = EditTemplate(name: name, value: value, general: old?.general == true)
        if let old, let at = all.firstIndex(of: old) { all[at] = new } else { all.append(new) }
    }

    mutating func delete(_ one: EditTemplate) { if !one.general { all.removeAll { $0 == one } } }
}
