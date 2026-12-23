import Foundation

/**
 Math's photo, frame and solution on disk until the tool is left: iOS may end PrintJet in the
 background, and a solution costs a minute. Every Math screen has a folder of its own. One without notes
 is deleted at the next start.
 */
struct MathsKept: Codable, Equatable {
    /// The frame, x and y of its four corners, in pixels of the photo as it shows.
    var frame: [Double] = []
    /// Quarter turns to the right.
    var turns = 0
    /// The id in My files of the document the photo is from.
    var from: String?
    /// What the solution is called as a document.
    var name = ""
    /// The AI's answer as it came, and the language it was asked in.
    var answer: String?
    var language = ""

    var solution: MathsSolution? {
        answer.flatMap { try? JSON(parsing: Data($0.utf8)) }.flatMap { MathsSolution($0, language: language) }
    }
}

struct MathsStore {
    var dir: URL
    var photo: URL { dir.appendingPathComponent("photo") }
    /// What was in the frame, as it is sent.
    var cut: URL { dir.appendingPathComponent("exercise.jpg") }
    private var notes: URL { dir.appendingPathComponent("maths.json") }

    static let home = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("Maths", isDirectory: true)

    /// A folder for a screen that opens; it is made when a photo comes.
    static func new(in home: URL = home) -> MathsStore { MathsStore(dir: home.appendingPathComponent(UUID().uuidString, isDirectory: true)) }

    /// What the last start left, the newest first. What is worth nothing any more goes, but not the folders that are [open].
    static func left(in home: URL = home, open: Set<URL> = []) -> [(store: MathsStore, kept: MathsKept)] {
        let names = (try? FileManager.default.contentsOfDirectory(atPath: home.path)) ?? []
        return names.compactMap { name -> (MathsStore, MathsKept, Date)? in
            let store = MathsStore(dir: home.appendingPathComponent(name, isDirectory: true))
            guard !open.contains(store.dir), let kept = store.read() else { return nil }
            return (store, kept, (try? FileManager.default.attributesOfItem(atPath: store.notes.path)[.modificationDate] as? Date) ?? .distantPast)
        }.sorted { $0.2 > $1.2 }.map { ($0.0, $0.1) }
    }

    /// What the last start left; nil, and nothing is left any more, unless all of it is there.
    func read() -> MathsKept? {
        if let data = try? Data(contentsOf: notes), let kept = try? JSONDecoder().decode(MathsKept.self, from: data), kept.frame.count == 8, kept.frame.allSatisfy(\.isFinite),
           (0..<4).contains(kept.turns), FileManager.default.fileExists(atPath: photo.path), kept.answer == nil || kept.solution != nil && FileManager.default.fileExists(atPath: cut.path) { return kept }
        clear()
        return nil
    }

    /// Nil takes the notes away: nothing of a private document shows here again.
    func write(_ kept: MathsKept?) {
        guard let kept else {
            try? FileManager.default.removeItem(at: notes)
            return
        }
        try? JSONEncoder().encode(kept).write(to: notes, options: .atomic)
    }

    /// The photo of [file] in place of the last one, without the notes about that.
    func take(_ file: URL) throws {
        clear()
        var dir = dir
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? dir.setResourceValues(values)
        try FileManager.default.copyItem(at: file, to: photo)
    }

    func clear() { try? FileManager.default.removeItem(at: dir) }
}
