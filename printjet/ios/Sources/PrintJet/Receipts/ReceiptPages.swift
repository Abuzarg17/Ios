import Foundation

/// A page (from 0) that was read: its data, or nil if there is no receipt on it.
struct ReceiptPage: Equatable {
    var page: Int
    var receipt: Receipt?
}

/**
 The data of the receipts in a document of My files, kept in its side folder. It belongs to the
 pages: it is copied with the document, stays when that gets a new file, and goes along when pages
 go elsewhere (LibraryStore.follow).
 */
enum ReceiptPages {
    private static func file(_ side: URL) -> URL { side.appendingPathComponent(LibraryStore.receipts) }

    /// Whether this is a document with receipts: the Receipts tool made it, read or not, or found one in it.
    static func has(_ side: URL) -> Bool { FileManager.default.fileExists(atPath: file(side).path) }

    /// What was read before, in page order; empty if nothing was.
    static func known(_ side: URL) -> [ReceiptPage] {
        guard let data = try? Data(contentsOf: file(side)), let all = try? JSON(parsing: data) else { return [] }
        return (all["pages"]?.items ?? []).compactMap { p in
            guard let n = p["page"]?.number, n >= 0, n < 1e6 else { return nil }
            return ReceiptPage(page: Int(n), receipt: p["receipt"].flatMap(Receipt.init))
        }.sorted { $0.page < $1.page }
    }

    /// Marks a document that is about to be made as one with receipts, none of them read yet.
    static func begin(_ side: URL) throws {
        try FileManager.default.createDirectory(at: side, withIntermediateDirectories: true)
        try write([], side)
    }

    /// Keeps [pages] in a folder that is there, unless no receipt was found and it isn't known as one with receipts.
    static func keep(_ pages: [ReceiptPage], _ side: URL) throws { if has(side) || pages.contains(where: { $0.receipt != nil }) { try write(pages, side) } }

    private static func write(_ pages: [ReceiptPage], _ side: URL) throws {
        let all: JSON = ["pages": .array(pages.map { ["page": .number(Double($0.page)), "receipt": $0.receipt?.json ?? .null] })]
        // What was there stays until the new one is whole.
        do { try all.data.write(to: file(side), options: .atomic) } catch { throw LibraryError("The data couldn't be kept. The iPhone may be full.") }
    }
}
