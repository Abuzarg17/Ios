import Foundation

/**
 A part of a document as it goes to the AI, at most a few thousand characters of one [page]. The
 texts and how they were cut stay together, so an edited part is translated anew by itself.
 */
struct TranslatePiece: Codable, Hashable {
    /// From 0, in the document.
    var page: Int
    /// The original, as read or as the user corrected it.
    var text: String
    /// What stood between this piece and the next one of the page: a blank line, a space…
    var glue = ""
    /// Nil until it is translated.
    var translation: String?
    /// The [text] that [translation] belongs to.
    var of: String?
    /// The AI still has to read this page itself, from its picture.
    var picture = false
    /// The user changed the translation, or the original.
    var edited = false
    var typed = false
    /// The user wrote the [translation] where there was none: without it the piece is open again.
    var byHand = false

    /// Whether there is something left to translate.
    var isOpen: Bool { picture || of != text }

    /// As it was before it was translated.
    var again: TranslatePiece { TranslatePiece(page: page, text: text, glue: glue, picture: picture, typed: typed) }
}

/// A document's text and its translation, as it is kept beside the saved file (LibraryStore.side).
struct TranslatedText: Codable, Hashable {
    /// The document's name; nil for photos just taken.
    var name: String?
    var language: TranslateLanguage?
    var pieces: [TranslatePiece] = []

    /// In the side folder of a saved translation.
    static let file = "translation.json"
    /// Stands in the files for a part that isn't translated yet.
    static let untranslated = "[Not translated yet]"
    /// How long a piece may be.
    static let most = 3000

    /// The picture of a page that the AI hasn't read yet, beside the saved file.
    static func picture(_ page: Int) -> String { "page-\(page).jpg" }

    /// What was kept in [side]; nil if that isn't a translation.
    static func kept(in side: URL) -> TranslatedText? {
        guard let data = try? Data(contentsOf: side.appendingPathComponent(file)), let t = try? JSONDecoder().decode(TranslatedText.self, from: data), t.language != nil else { return nil }
        return t
    }

    /// "<document> <language>", or the first words when there is no document.
    var title: String {
        let words = name ?? pieces.prefix(3).map(\.text).joined(separator: " ").split(whereSeparator: \.isWhitespace).prefix(15).joined(separator: " ")
        let from = (name == nil ? String(words.prefix(15)) : words).trimmingCharacters(in: .whitespaces)
        guard let language else { return LibraryStore.clean(from) }
        return from.isEmpty ? LibraryStore.clean(language.name) : LibraryStore.clean(from, ending: " \(language.name)")
    }

    /// One whole side as plain text.
    func text(original: Bool) -> String { pages(original: original).joined(separator: "\n\n").trimmingCharacters(in: .newlines) }

    /// One side, page by page.
    func pages(original: Bool) -> [String] {
        var out: [String] = []
        for (i, p) in pieces.enumerated() {
            if i == 0 || pieces[i - 1].page != p.page { out.append("") } else { out[out.count - 1] += pieces[i - 1].glue }
            out[out.count - 1] += original ? p.text : p.translation ?? Self.untranslated
        }
        return out
    }

    /// More than one page: the parts say on which one they stand.
    var isPaged: Bool { pieces.first?.page != pieces.last?.page }

    // MARK: - Cutting

    /// The pages of a document as pieces; an empty page stays as an empty piece, already done.
    static func pieces(_ pages: [String]) -> [TranslatePiece] {
        pages.enumerated().flatMap { n, page in
            cut(page).map { TranslatePiece(page: n, text: $0.text, glue: $0.glue, translation: $0.text.isEmpty ? "" : nil, of: $0.text.isEmpty ? "" : nil) }
        }
    }

    /**
     Cuts [page] into texts of at most [most] characters, each with what stood behind it: at a blank
     line, else at the end of a line, of a sentence, of a word; else anywhere.
     */
    static func cut(_ page: String, most: Int = most) -> [(text: String, glue: String)] {
        let lines = page.replacingOccurrences(of: "\r\n", with: "\n").split(separator: "\n", omittingEmptySubsequences: false).map { line in
            line.last?.isWhitespace == true ? String(line.reversed().drop(while: \.isWhitespace).reversed()) : String(line)
        }
        let all = Array(lines.joined(separator: "\n").trimmingCharacters(in: CharacterSet(charactersIn: "\n")))
        var out: [(text: String, glue: String)] = [], from = 0
        while all.count - from > most {
            let to = from + most
            /// The last place to cut at, of those that [fit].
            func last(_ fit: (Int) -> Bool) -> Int? {
                // Not too early either: a heading alone would leave the rest as long as before.
                (from + most / 4 + 1...to).last(where: fit)
            }
            let at = last { all[$0] == "\n" && $0 + 1 < all.count && all[$0 + 1] == "\n" } ?? last { all[$0] == "\n" }
                ?? last { "。！？".contains(all[$0 - 1]) || ".!?…।؟۔".contains(all[$0 - 1]) && all[$0].isWhitespace } ?? last { all[$0] == " " } ?? to
            var end = at, next = at
            while end > from, all[end - 1].isWhitespace { end -= 1 }
            while next < all.count, all[next] == "\n" || all[next] == " " { next += 1 }
            out.append((String(all[from..<end]), String(all[end..<next])))
            from = next
        }
        return out + [(String(all[from...]), "")]
    }
}
