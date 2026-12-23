import Foundation

/// What was begun in a chat and isn't sent yet: the text in the field, a document, and the task that text is for.
struct ChatDraft: Hashable {
    var typed = ""
    var attached: Attached?
    var task: AskRequest?

    private var isBlank: Bool { typed.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
    var isEmpty: Bool { isBlank && attached == nil && task == nil }

    /// Whether something would be lost without it: a text, or pictures that are nowhere else.
    var isWork: Bool { !isBlank || attached?.own == true }
}

/// A chat in the history.
struct SavedChat: Identifiable, Hashable {
    var dir: URL
    var title: String
    var time: Date
    /// The first question, or the name of the task it began with; empty if nothing was asked yet.
    var question = ""
    /// The names of its documents, and their ids in My files where they came from there.
    var documents: [String] = []
    var from: [String] = []
    /// For those from elsewhere, what tells them again.
    var marks: [String] = []

    var id: String { dir.lastPathComponent }
}

/**
 The chats, each in a folder of [root] with its documents and a chat.json; a draft.json holds what
 isn't sent yet. Not for several threads: AskModel calls it from one.
 */
struct ChatStore {
    let root: URL
    private var fm: FileManager { .default }

    private static let chat = "chat.json"
    private static let draft = "draft.json"

    init(root: URL) { self.root = root }

    func newChat() -> URL {
        let dir = root.appendingPathComponent("\(Int(Date().timeIntervalSince1970 * 1000))-\(UUID().uuidString.prefix(8))", isDirectory: true)
        try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    private var folders: [URL] {
        ((try? fm.contentsOfDirectory(at: root, includingPropertiesForKeys: nil)) ?? [])
            .map { root.appendingPathComponent($0.lastPathComponent, isDirectory: true) }
    }

    /// The chats, newest first.
    func list() -> [SavedChat] { folders.compactMap(saved).sorted { $0.time > $1.time } }

    /// What an earlier run, before [startedAt], left behind goes: files that nothing shows, and chats
    /// without an answer or work of the user's.
    func clearUp(startedAt: Date) {
        let now = startedAt.timeIntervalSince1970 * 1000
        for dir in folders where (Double(dir.lastPathComponent.prefix { $0 != "-" }) ?? 0) < now {
            if !has(dir, Self.chat), draft(of: dir)?.isWork != true { try? fm.removeItem(at: dir) } else { tidy(dir) }
        }
    }

    private func has(_ dir: URL, _ name: String) -> Bool { fm.fileExists(atPath: dir.appendingPathComponent(name).path) }

    // MARK: - What is written

    /// Files by their names: the app's folder has another path after an update.
    private struct SavedDocument: Codable {
        struct File: Codable { var file: String; var mime: String }
        var name: String
        var files: [File]
        var pages: Int
        var part: String?
        var from: [String]
        var whole: Bool
        var own: Bool
        var first: Int
        var mark: String?

        init(_ a: Attached) {
            name = a.name
            files = a.files.map { File(file: $0.file.lastPathComponent, mime: $0.mime) }
            pages = a.pages
            part = a.part
            from = a.from
            whole = a.whole
            own = a.own
            first = a.first
            mark = a.mark
        }

        func attached(in dir: URL) -> Attached {
            Attached(name: name, files: files.map { Attachment(file: dir.appendingPathComponent($0.file), mime: $0.mime) }, pages: pages, part: part, from: from, whole: whole, own: own, first: first, mark: mark)
        }
    }

    private struct SavedTurn: Codable {
        var user: Bool
        var text: String
        var document: SavedDocument?
        var label: String?
        var cutOff: Bool?
        var word: String?
    }

    private struct SavedTurns: Codable {
        var title: String
        var time: Date
        var turns: [SavedTurn]
    }

    private struct SavedDraft: Codable {
        var typed: String
        var document: SavedDocument?
        var task: AskRequest?
    }

    private func load<T: Decodable>(_ dir: URL, _ name: String) -> T? {
        (try? Data(contentsOf: dir.appendingPathComponent(name))).flatMap { try? JSONDecoder().decode(T.self, from: $0) }
    }

    private func saved(_ dir: URL) -> SavedChat? {
        let chat: SavedTurns? = load(dir, Self.chat)
        let draft = draft(of: dir)
        if chat == nil && draft == nil { return nil }
        let turns = turns(chat, in: dir)
        let documents = turns.compactMap(\.attached) + [draft?.attached].compactMap { $0 }
        func distinct(_ all: [String]) -> [String] {
            var seen = Set<String>()
            return all.filter { seen.insert($0).inserted }
        }
        let unsent = draft.map { d in d.attached?.name ?? String(d.typed.trimmingCharacters(in: .whitespacesAndNewlines).prefix(60)) }
        let title = chat?.title ?? unsent.flatMap { $0.isEmpty ? nil : $0 } ?? draft?.task?.title ?? "New chat"
        let changed = (try? fm.attributesOfItem(atPath: dir.appendingPathComponent(Self.draft).path))?[.modificationDate] as? Date
        return SavedChat(dir: dir, title: title, time: chat?.time ?? changed ?? Date(), question: turns.first { $0.fromUser }?.shown ?? "",
                         documents: distinct(documents.map(\.name)), from: distinct(documents.flatMap(\.from)), marks: distinct(documents.compactMap(\.mark)))
    }

    private func turns(_ chat: SavedTurns?, in dir: URL) -> [Turn] {
        (chat?.turns ?? []).map { Turn(fromUser: $0.user, text: $0.text, attached: $0.document?.attached(in: dir), label: $0.label, cutOff: $0.cutOff == true, word: $0.word) }
    }

    func turns(of dir: URL) -> [Turn] { turns(load(dir, Self.chat), in: dir) }

    /// Nil if there is none, or it can't be read.
    func draft(of dir: URL) -> ChatDraft? {
        let d: SavedDraft? = load(dir, Self.draft)
        return d.map { ChatDraft(typed: $0.typed, attached: $0.document?.attached(in: dir), task: $0.task) }
    }

    /// [asked]: a question was; otherwise the chat keeps its place in the history.
    func write(_ dir: URL, title: String, turns: [Turn], asked: Bool = true) throws {
        let before: SavedTurns? = asked ? nil : load(dir, Self.chat)
        let list = turns.map { SavedTurn(user: $0.fromUser, text: $0.text, document: $0.attached.map(SavedDocument.init), label: $0.label, cutOff: $0.cutOff ? true : nil, word: $0.word) }
        try JSONEncoder().encode(SavedTurns(title: title, time: before?.time ?? Date(), turns: list)).write(to: dir.appendingPathComponent(Self.chat), options: .atomic)
    }

    /// Nil or an empty one takes the old one away.
    func write(_ dir: URL, draft: ChatDraft?) throws {
        let to = dir.appendingPathComponent(Self.draft)
        guard let draft, !draft.isEmpty else {
            try? fm.removeItem(at: to)
            return
        }
        try JSONEncoder().encode(SavedDraft(typed: draft.typed, document: draft.attached.map(SavedDocument.init), task: draft.task)).write(to: to, options: .atomic)
    }

    func delete(_ dir: URL) { try? fm.removeItem(at: dir) }

    /// What isn't part of a chat's questions or its draft goes, and all of it if there are neither.
    func tidy(_ dir: URL) {
        guard has(dir, Self.chat) || has(dir, Self.draft) else { return delete(dir) }
        let chat: SavedTurns? = load(dir, Self.chat)
        // A chat that can't be read keeps everything.
        if chat == nil && has(dir, Self.chat) { return }
        let used = turns(chat, in: dir).compactMap(\.attached) + [draft(of: dir)?.attached].compactMap { $0 }
        let names = Set(used.flatMap(\.files).map { $0.file.lastPathComponent } + [Self.chat, Self.draft])
        for f in (try? fm.contentsOfDirectory(at: dir, includingPropertiesForKeys: nil)) ?? [] where !names.contains(f.lastPathComponent) { try? fm.removeItem(at: f) }
    }
}
