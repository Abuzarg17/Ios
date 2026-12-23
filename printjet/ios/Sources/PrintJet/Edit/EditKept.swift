import Foundation

/**
 The objects of a document in My files, kept beside it with the PDF without them, so that they can be
 changed again. What Hide or Blur covered is in neither.
 */
struct EditKept {
    var base: URL
    var items: [EditItem]

    /// In the document's side folder.
    static let folder = "markup"
    private static let list = "markup.json", pdf = "base.pdf"

    func write(to folder: URL) throws {
        let files = FileManager.default
        try? files.removeItem(at: folder)
        do {
            try files.createDirectory(at: folder, withIntermediateDirectories: true)
            try files.copyItem(at: base, to: folder.appendingPathComponent(Self.pdf))
            var names: [URL: String] = [:], items = items
            for i in items.indices {
                guard let file = items[i].look.file else { continue }
                if names[file] == nil {
                    let name = "\(names.count).\(file.pathExtension)"
                    try files.copyItem(at: file, to: folder.appendingPathComponent(name))
                    names[file] = name
                }
                items[i].look.file = URL(string: names[file]!)
            }
            try JSONEncoder().encode(items).write(to: folder.appendingPathComponent(Self.list), options: .atomic)
        } catch {
            // Half of it is worse than nothing.
            try? files.removeItem(at: folder)
            throw error
        }
    }

    /// Copies all of it into [own], a folder that doesn't exist yet: the document can be replaced while it is worked on. Nil if nothing is kept there.
    static func read(_ folder: URL, into own: URL) throws -> EditKept? {
        guard FileManager.default.fileExists(atPath: folder.appendingPathComponent(list).path) else { return nil }
        try FileManager.default.copyItem(at: folder, to: own)
        var items = try JSONDecoder().decode([EditItem].self, from: Data(contentsOf: own.appendingPathComponent(list)))
        for i in items.indices { if let file = items[i].look.file { items[i].look.file = own.appendingPathComponent(file.lastPathComponent) } }
        return EditKept(base: own.appendingPathComponent(pdf), items: items)
    }
}
