import Foundation

/// One notification about a document, as iOS shows it.
struct ReminderNote: Hashable {
    var doc: String
    var at: Date
    var title: String
    var text: String

    /// One for each document and time: the same reminder planned again takes its own place.
    var id: String { "\(Self.mark)\(doc)/\(Int(at.timeIntervalSince1970))" }

    static let mark = "reminder/"
}

/**
 Which notifications should be waiting, by what is in My files. Reminders.swift compares that with what
 iOS has, whenever something changes: nobody has to tell it that a document was renamed, binned or locked.
 */
enum ReminderPlan {
    /// iOS keeps 64 for an app and drops the rest without a word. The others are planned once these have come and PrintJet was opened.
    static let most = 60

    static func of(_ tree: DocTree, now: Date = Date()) -> [ReminderNote] {
        let all = tree.docs.flatMap { doc -> [ReminderNote] in
            guard let left = doc.reminder?.left(now), !doc.isFolder, !tree.isBinned(doc) else { return [] }
            return [left.at, left.again].compactMap { $0 }.map { note(doc, $0, left.text, tree) }
        }
        return Array(all.sorted { ($0.at, $0.doc) < ($1.at, $1.doc) }.prefix(most))
    }

    /// Everybody who looks at the iPhone can read it: of a private document it says neither the name nor the words.
    private static func note(_ doc: Doc, _ at: Date, _ text: String, _ tree: DocTree) -> ReminderNote {
        if tree.isPrivate(doc) { return ReminderNote(doc: doc.id, at: at, title: "PrintJet", text: "It's time for a document.") }
        let words = text.trimmingCharacters(in: .whitespacesAndNewlines)
        return ReminderNote(doc: doc.id, at: at, title: doc.name, text: words.isEmpty ? "It's time to look at this document." : words)
    }

    /// What to take back, and what to plan, so that [wanted] is what waits. One with other words takes the place of the old one.
    static func changes(waiting: [ReminderNote], wanted: [ReminderNote]) -> (remove: [String], add: [ReminderNote]) {
        let ids = Set(wanted.map(\.id)), there = Set(waiting)
        return (waiting.map(\.id).filter { !ids.contains($0) }, wanted.filter { !there.contains($0) })
    }

    /// The same for those on the Lock Screen that have come already: they go with their reminder, and
    /// lose the name and the words once the document is private.
    static func seen(_ shown: [ReminderNote], in tree: DocTree) -> (remove: [String], change: [ReminderNote]) {
        var remove: [String] = [], change: [ReminderNote] = []
        for one in shown {
            guard let doc = tree[one.doc], let reminder = doc.reminder, !tree.isBinned(doc), [reminder.at, reminder.again].compactMap({ $0.map { Int($0.timeIntervalSince1970) } }).contains(Int(one.at.timeIntervalSince1970)) else {
                remove.append(one.id)
                continue
            }
            let now = note(doc, one.at, reminder.text, tree)
            if now != one { change.append(now) }
        }
        return (remove, change)
    }
}

/// What a notification says when long work has ended while PrintJet wasn't in front.
enum FinishedWords {
    /// Steps on the way, such as a page that opens: nobody waits for these elsewhere.
    static func matters(_ job: String) -> Bool { !["Opening", "Looking", "Turning", "Cropping", "Adding the photo"].contains { job.hasPrefix($0) } }

    /// [name] is nil for something private.
    static func converted(_ name: String?, _ change: String) -> (title: String, text: String) { ("File converted", name.map { "“\($0)”, \(change), is in My files." } ?? "The new file is in My files.") }
    static func notConverted(_ name: String?) -> (title: String, text: String) { ("Not converted", (name.map { "“\($0)”" } ?? "A file") + " couldn't be converted. Open PrintJet to see why.") }
    /// [what]: "Merging files", as the tools say it.
    static func job(_ what: String, failed: Bool) -> (title: String, text: String) { (what, failed ? "That didn't work. Open PrintJet to see why." : "Done. Open PrintJet to go on.") }
}
