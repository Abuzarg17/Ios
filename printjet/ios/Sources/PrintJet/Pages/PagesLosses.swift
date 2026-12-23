import Foundation

/// What a document of My files loses when Pages writes it anew. The user is told before.
struct PagesLosses: Equatable {
    var isScan = false
    /// It has things on it from Edit PDF, which can still be changed there.
    var isEdited = false
    var isSigned = false
    /// Files are attached to it that can't be taken along.
    var hasFiles = false
    /// It opens only with a password.
    var hadPassword = false
    /// It opens without one, but its owner has forbidden some things.
    var isLimited = false

    /// For the document that is open, before the new file takes its place; nil if it loses nothing.
    var asked: String? { SignatureLoss.words(scanned: isScan, signed: isSigned, limited: isLimited, attached: hasFiles, edited: isEdited, locked: hadPassword) }

    /// The same for a document called [name], before pages are moved out of it or into it.
    func said(of name: String) -> [String] {
        [
            isSigned ? "“\(name)” loses its digital signature." : nil,
            hadPassword ? "“\(name)” loses its password: its new file opens without one." : nil,
            isLimited ? "What the owner of “\(name)” has forbidden is allowed in its new file." : nil,
            hasFiles ? "The files attached to “\(name)” are left out." : nil,
            isScan ? "The pages of “\(name)” can't be edited as a scan any more." : nil,
            isEdited ? "What was added to “\(name)” with Edit PDF can't be changed any more." : nil,
        ].compactMap { $0 }
    }
}

/// The second half of a move or a split. The first one is done by then and stays: the pages are in their new place.
enum PagesHalf {
    /// If [work] fails, [so] tells what is where now, so that nobody does it all once more and has the pages twice.
    static func finish(_ so: String, _ work: () throws -> Void) throws {
        do { try work() } catch { throw LibraryError("\((error as? LibraryError)?.errorDescription ?? "The iPhone may be full.") \(so)") }
    }

    static func moved(to name: String, from own: String?) -> String {
        own.map { "The pages are in “\(name)” now, but still in “\($0)”, too. To finish, delete them here and save." } ?? copied(to: name)
    }

    static func copied(to name: String) -> String { "The pages are in “\(name)” now, but without what was read from their receipts." }

    static func split(_ names: [String], from own: String?) -> String {
        let there = names.count == 1 ? "“\(names[0])” is in My files now" : "The \(names.count) new documents are in My files now"
        return there + (own.map { ", but “\($0)” is still there, too." } ?? ", but without what was read from receipts.")
    }
}
