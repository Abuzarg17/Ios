import Foundation

/// Words that are looked for in what documents say.
enum TextFound {
    /// As it is searched for: a line break counts as a space.
    static func searched(_ text: String) -> String { text.split(whereSeparator: \.isWhitespace).joined(separator: " ") }

    /// The words around the first place where [words] stand on one of the [pages], whatever their capitals and accents; nil if there is none.
    static func excerpt(_ words: String, in pages: [String]) -> String? {
        let words = searched(words)
        guard !words.isEmpty else { return nil }
        for page in pages {
            guard let at = page.range(of: words, options: [.caseInsensitive, .diacriticInsensitive]) else { continue }
            // Whole words before and after it.
            var from = page.index(at.lowerBound, offsetBy: -before, limitedBy: page.startIndex) ?? page.startIndex
            if from > page.startIndex, page[page.index(before: from)] != " " { from = page[from..<at.lowerBound].firstIndex(of: " ").map(page.index(after:)) ?? at.lowerBound }
            var to = page.index(at.upperBound, offsetBy: after, limitedBy: page.endIndex) ?? page.endIndex
            if to < page.endIndex, page[to] != " " { to = page[at.upperBound..<to].lastIndex(of: " ") ?? to }
            let before = from > page.startIndex ? "…" : "", after = to < page.endIndex ? "…" : ""
            return "\(before)\(page[from..<to])\(after)"
        }
        return nil
    }

    private static let before = 30, after = 90
}
