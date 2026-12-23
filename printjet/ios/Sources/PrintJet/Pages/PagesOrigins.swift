import Foundation

/**
 The documents of My files that some pages come from, each with which of its pages they are (nil: none
 of them). What was read from receipts belongs to a page, with what the user corrected in it, and goes
 where its page goes.
 */
struct PagesOrigins {
    private var all: [(doc: Doc, pages: [Int?])] = []

    mutating func add(_ doc: Doc, _ pages: [Int?]) {
        // Its own pages were added to it once more.
        if let i = all.firstIndex(where: { $0.doc.id == doc.id }) { all[i].pages = zip(all[i].pages, pages).map { $0 ?? $1 } } else { all.append((doc, pages)) }
    }

    /// Which pages of this document they are, for LibraryStore.replace; nil if none is from there.
    subscript(id: String?) -> [Int?]? { all.first { $0.doc.id == id }?.pages }

    /// Takes the data along to [doc], where these pages begin at page [at]. A document that got a new
    /// file has its own from LibraryStore.replace.
    func follow(to doc: Doc, at: Int = 0, in store: LibraryStore) throws {
        for from in all where at > 0 || from.doc.id != doc.id { try store.follow(from.doc, to: doc, pages: Array(repeating: nil, count: at) + from.pages) }
    }
}
