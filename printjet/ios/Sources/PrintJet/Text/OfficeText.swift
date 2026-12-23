import Foundation
#if canImport(FoundationXML)
import FoundationXML
#endif

/// The words of Word, PowerPoint and OpenDocument files, out of the XML in them. Foundation only.
enum OfficeText {
    /// More XML than this in one part isn't a document somebody wrote.
    private static let mostXML = 64 * 1024 * 1024

    static let extensions: Set<String> = ["docx", "docm", "dotx", "pptx", "odt", "odp"]

    /// A slide each, or all of a letter; nil if the file isn't what its name says.
    static func read(_ file: URL) -> [String]? {
        guard let zip = try? ZipArchive(url: file) else { return nil }
        defer { zip.close() }
        func words(_ name: String) -> String? { zip.bytes(name, limit: mostXML).map(plain) }
        if let letter = words("word/document.xml") {
            let notes = ["word/footnotes.xml", "word/endnotes.xml"].compactMap(words).filter { !$0.isEmpty }
            return [([letter] + notes).joined(separator: "\n\n")]
        }
        let slides = zip.names.compactMap { name -> (Int, String)? in
            guard name.hasPrefix("ppt/slides/slide"), name.hasSuffix(".xml"), let n = Int(name.dropFirst(16).dropLast(4)) else { return nil }
            return (n, name)
        }
        if !slides.isEmpty { return slides.sorted { $0.0 < $1.0 }.map { words($0.1) ?? "" } }
        return words("content.xml").map { [$0] }
    }

    static func plain(_ xml: Data) -> String {
        let reader = Reader()
        let parser = XMLParser(data: xml)
        parser.shouldResolveExternalEntities = false
        parser.delegate = reader
        _ = parser.parse()
        return reader.text
    }

    private final class Reader: NSObject, XMLParserDelegate {
        private var out = ""
        private var line = ""
        /// In a table: the cells of the row being read.
        private var cells: [String] = []
        private var rows = 0
        private var listening = 0
        /// Text that was deleted, or stands for something else.
        private var silent = 0
        /// OpenDocument has its text right in the paragraph.
        private var open = 0

        var text: String { out.replacingOccurrences(of: "\n{3,}", with: "\n\n", options: .regularExpression).trimmingCharacters(in: .whitespacesAndNewlines) }

        func parser(_ parser: XMLParser, didStartElement name: String, namespaceURI: String?, qualifiedName: String?, attributes: [String: String]) {
            switch name {
            case "w:t", "a:t": listening += 1
            case "w:del", "w:instrText", "mc:Fallback", "office:annotation": silent += 1
            case "w:tab", "text:tab": add("\t")
            case "w:br", "w:cr", "a:br", "text:line-break": add("\n")
            case "text:s": add(String(repeating: " ", count: min(Int(attributes["text:c"] ?? "") ?? 1, 100)))
            case "text:p", "text:h": open += 1
            case "w:tr", "a:tr", "table:table-row":
                rows += 1
                cells = []
            default: break
            }
        }

        func parser(_ parser: XMLParser, didEndElement name: String, namespaceURI: String?, qualifiedName: String?) {
            switch name {
            case "w:t", "a:t": listening -= 1
            case "w:del", "w:instrText", "mc:Fallback", "office:annotation": silent -= 1
            case "text:p", "text:h":
                open -= 1
                endParagraph()
            case "w:p", "a:p": endParagraph()
            case "w:tc", "a:tc", "table:table-cell":
                cells.append(line.trimmingCharacters(in: .whitespacesAndNewlines).replacingOccurrences(of: "\n", with: " "))
                line = ""
            case "w:tr", "a:tr", "table:table-row":
                rows -= 1
                out += cells.joined(separator: "\t").trimmingCharacters(in: .whitespaces) + "\n"
                cells = []
            default: break
            }
        }

        func parser(_ parser: XMLParser, foundCharacters string: String) {
            if listening > 0 || open > 0 { add(string) }
        }

        private func add(_ s: String) { if silent == 0 { line += s } }

        private func endParagraph() {
            guard silent == 0 else { return }
            // In a cell the paragraphs stay together.
            if rows > 0 { line += "\n" } else {
                out += line + "\n"
                line = ""
            }
        }
    }
}
