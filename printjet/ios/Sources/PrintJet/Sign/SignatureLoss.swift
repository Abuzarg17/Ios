import Foundation

/// What is asked before a changed copy takes the place of its document in My files.
enum SignatureLoss {
    /// Nil if nothing goes with it but the page as it was. [attached]: files that a copy without a password can't take along.
    /// [edited]: Edit PDF put things on it that can still be changed there. [locked]: whether it opens only with a password, if that is known.
    static func words(scanned: Bool, signed: Bool, limited: Bool, attached: Bool, edited: Bool = false, locked: Bool? = nil) -> String? {
        var said: [String] = []
        if signed { said.append("Its digital signature is lost.") }
        switch locked {
        case true?: said.append("The new file opens without a password.")
        case false? where limited: said.append("What its owner has forbidden is allowed in the new file.")
        case nil where limited: said.append("The new file opens without a password, and without what its owner has forbidden.")
        default: break
        }
        if attached { said.append("The files attached to it are left out.") }
        if scanned { said.append("Its pages can't be edited as a scan any more.") }
        if edited { said.append("What was added with Edit PDF can't be changed any more.") }
        return said.isEmpty ? nil : said.joined(separator: " ") + " Save it as a new file to keep both."
    }
}
