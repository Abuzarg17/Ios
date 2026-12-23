import Foundation

/**
 What the iPhone's own reader can't do, by Claude: handwriting, languages it doesn't know, tables,
 and the names in a text. Here is what is asked, and how an answer is read; TextReader sends it.
 */
enum TextAI {
    /// For a picture of a page with so many pixels.
    static func question(_ languages: TextLanguages, width: Int, height: Int) -> String {
        let known = languages.ordered(first: nil).filter { $0 != .detect }.map(\.inEnglish).joined(separator: ", ")
        return "Copy out all text on this page, printed and handwritten, line by line in reading order." + (known.isEmpty ? "" : " It is probably in: \(known).")
            + " Keep the wording, spelling and language as they are. A line is one part with \"text\"; a table is one part with \"rows\", each row with all its cells, empty ones as \"\"."
            + " Say for each part whether it is handwritten. Give its place on the picture in pixels; the picture is \(width) wide and \(height) high."
    }

    static let form: JSON = .form(["parts": .list(of: .form([
        "text": .maybeText, "rows": ["type": ["array", "null"], "items": .list(of: .aText)], "handwritten": .aFlag,
        "left": .aWholeNumber, "top": .aWholeNumber, "right": .aWholeNumber, "bottom": .aWholeNumber,
    ]))])

    /// Nil if the answer isn't the form.
    static func page(_ answer: JSON, width: Int, height: Int) -> TextPage? {
        guard case .array(let all)? = answer["parts"], width > 0, height > 0 else { return nil }
        var parts: [TextPart] = []
        for p in all {
            func edge(_ key: String, _ of: Int) -> Double { min(1, max(0, (p[key]?.number ?? 0) / Double(of))) }
            let x = [edge("left", width), edge("right", width)].sorted(), y = [edge("top", height), edge("bottom", height)].sorted()
            // Never without a size: it has to be found with a finger. Nor beyond the page.
            let left = min(x[0], 0.99), top = min(y[0], 0.995), box = TextBox(left, top, max(x[1], left + 0.01), max(y[1], top + 0.005))
            let rows = (p["rows"]?.items ?? []).map { $0.items.map { $0.text ?? "" } }.filter { !$0.isEmpty }
            if let table = TextTable.of(parts.count, box, rows) {
                parts.append(.table(table))
            } else if let text = p["text"]?.text?.trimmingCharacters(in: .whitespacesAndNewlines), !text.isEmpty {
                parts.append(.piece(TextPiece(id: parts.count, box: box, text: text, hand: p["handwritten"]?.flag ?? false)))
            }
        }
        return TextPage(parts: parts, source: .ai)
    }

    /// More than this isn't sent.
    private static let most = 200_000

    static func namesQuestion(_ text: String) -> String {
        "List the people and the businesses or organisations named in this text, each once, as they are written there.\n\n<text>\n\(text.prefix(most))\n</text>"
    }

    static let namesForm: JSON = .form(["people": .list(of: .aText), "businesses": .list(of: .aText)])

    /// The people and businesses named. Nil if the answer isn't the form.
    static func names(_ answer: JSON) -> [TextDetail]? {
        guard case .array(let people)? = answer["people"], case .array(let businesses)? = answer["businesses"] else { return nil }
        func all(_ list: [JSON], _ kind: TextDetailKind) -> [TextDetail] {
            var known = Set<String>()
            return list.compactMap { $0.text?.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty && known.insert($0).inserted }.map { TextDetail(kind: kind, value: $0) }
        }
        return all(people, .name) + all(businesses, .business)
    }
}
