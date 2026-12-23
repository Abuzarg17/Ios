import Foundation

/// What goes from one tool to the next with a document, beside its file: the text that was read, the dates found in it.
extension LibraryStore {
    /**
     The side folder for a file made from [doc], of what lies beside that and still fits; made in [folder].
     [pages]: which of the old pages each new one is, nil for one from elsewhere or one with something covered;
     left out, they are the same. [anew]: new pages that say something else now, or stand another way.
     [replacing]: the file takes the document's place. Nil if there is nothing; the document is whole
     without it, and is read once more then.
     */
    func handOver(_ doc: Doc, pages: [Int?]? = nil, anew: Set<Int> = [], replacing: Bool, in folder: URL) -> URL? {
        let old = side(of: doc), new = folder.appendingPathComponent("side", isDirectory: true)
        try? TextKept.follow(old, to: new, pages: pages, anew: anew)
        // A copy has no reminders, and isn't asked about any. A page that went may be the one with the date.
        if replacing, pages.map({ Set($0.compactMap { $0 }).count >= doc.pages }) ?? true { try? ScanDates.follow(old, to: new) }
        return FileManager.default.fileExists(atPath: new.path) ? new : nil
    }

    /**
     Puts a tool's [file] in the document's place, also if another tool has changed that since it was opened as version
     [opened]: which was asked then. Nothing that lies beside the newer version fits this file, so none of it stays.
     [asked]: the version there was as the user said so; if there is a newer one by now, nobody was asked about that.
     [keepsBeside], [side], [pages] and [set]: see Keeping. Nil if the document is gone.
     */
    func takePlace(of id: String, with file: URL, opened: Date?, asked: Date?, keepsBeside: Bool = false, side: URL? = nil, pages: [Int?]? = nil, set: (inout Doc) -> Void = { _ in }) throws -> Doc? {
        guard let now = docs.first(where: { $0.id == id }) else { return nil }
        guard asked == nil || asked == now.changed else { throw LibraryError("“\(now.name)” was just changed by another tool, so it stays as it is. Try again, or save this as a new file.") }
        let isStale = opened != nil && opened != now.changed
        return try replace(id, with: file, side: keepsBeside && !isStale ? self.side(of: now) : side, pages: isStale ? [nil] : pages, set: set)
    }
}
