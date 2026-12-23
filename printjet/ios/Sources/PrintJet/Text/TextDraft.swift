import Foundation

/**
 What wasn't saved in Get text, as it is written to find it again should iOS close PrintJet. The pages
 themselves lie beside it. Nothing of a private document, or of one with a password, is ever written.
 */
struct TextDraft: Codable, Equatable {
    var name: String
    /// The file with the pages, by its name in the draft's folder.
    var file: String
    var pages: [TextPage?]
    var read: [TextPage?]
    var loose: Set<Int>
    /// Photos that may be nowhere else.
    var photos: Int
    var mayChange: Bool
    /// What it was made from: the ids of those in My files, nil for others.
    var from: [String?]
    /// Which version of the one document it was.
    var version: Date?

    static let list = "draft.json"

    static func at(_ folder: URL) -> TextDraft? {
        guard let data = try? Data(contentsOf: folder.appendingPathComponent(list)), let draft = try? JSONDecoder().decode(TextDraft.self, from: data) else { return nil }
        // Its name is only a name, whatever stands there.
        guard !draft.pages.isEmpty, draft.pages.count == draft.read.count, !draft.file.contains("/"),
              FileManager.default.fileExists(atPath: folder.appendingPathComponent(draft.file).path) else { return nil }
        return draft
    }

    /// Writes it into [folder], with the pages in [pdf], if they aren't there yet. The list comes last: without its pages it is of no use.
    func write(to folder: URL, pages pdf: URL) throws {
        let fm = FileManager.default, there = folder.appendingPathComponent(file)
        try fm.createDirectory(at: folder, withIntermediateDirectories: true)
        if !fm.fileExists(atPath: there.path) {
            let part = folder.appendingPathComponent("\(UUID().uuidString).part")
            defer { try? fm.removeItem(at: part) }
            try fm.copyItem(at: pdf, to: part)
            try fm.moveItem(at: part, to: there)
        }
        try JSONEncoder().encode(self).write(to: folder.appendingPathComponent(Self.list), options: .atomic)
    }

    /// Whether it belongs to this version of a document.
    func isOf(_ id: String, _ version: Date) -> Bool { from == [id] && self.version == version }
}
