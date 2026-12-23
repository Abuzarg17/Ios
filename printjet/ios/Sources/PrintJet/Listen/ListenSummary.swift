import Foundation

/// The AI's summary as it is shown and read aloud. It is asked for plain sentences; should it write Markdown nevertheless, no voice says "bar" or "asterisk".
enum ListenSummary {
    /// Every line and every row of a table becomes a paragraph; of the signs before a list only its numbers stay.
    static func words(_ markdown: String) -> String {
        Markdown.parse(markdown).flatMap { block -> [String] in
            switch block {
            case .line(let line): [(line.bullet.map { $0.first?.isNumber == true ? "\($0) " : "" } ?? "") + line.runs.words]
            case .table(let rows, _): rows.map { $0.map { spoken($0.words) }.filter { !$0.isEmpty }.joined(separator: ", ") }
            }
        }
        // A line under a heading or between two parts has nothing to say.
        .map(spoken).filter { $0.contains { $0.isLetter || $0.isNumber } }.joined(separator: "\n\n")
    }

    private static func spoken(_ text: String) -> String { text.split(whereSeparator: \.isWhitespace).joined(separator: " ") }
}
