import Foundation

/// The files a translation can be saved as.
enum TranslateFormat: String, Codable, CaseIterable, Identifiable {
    case pdf, word, text

    var id: Self { self }
    var ext: String { switch self { case .pdf: "pdf"; case .word: "docx"; case .text: "txt" } }
    var label: String { switch self { case .pdf: "PDF"; case .word: "Word"; case .text: "Text" } }

    static func of(_ ext: String) -> TranslateFormat? { allCases.first { $0.ext == ext.lowercased() } }
}

/// What stands in them: the translation first, the original after it.
enum TranslateFiles {
    private static let translation = "Translation"
    private static let original = "Original"

    /// Urdu is written in a slanted hand that needs higher lines.
    static let style = "h1{font:bold 16pt/1.3 sans-serif,Geeza Pro;margin:0 0 10pt}p{margin:0;min-height:1.3em;white-space:pre-wrap;tab-size:4}.new{break-before:page}"
        + ":lang(ur){font-family:serif,Noto Nastaliq Urdu;line-height:2.2}"

    private struct Line {
        var text: String
        var rtl: Bool
    }

    /// Both sides, page by page and line by line.
    private static func sides(_ t: TranslatedText) -> [(heading: String, pages: [[Line]])] {
        [false, true].map { side in
            (side ? original : translation, t.pages(original: side).map { page in
                page.trimmingCharacters(in: .newlines).components(separatedBy: "\n").map { line in
                    // Nobody told us the language of the original: then its first letter says it.
                    Line(text: line, rtl: side || line == TranslatedText.untranslated ? line.isRightToLeft : t.language?.isRightToLeft == true)
                }
            })
        }
    }

    static func plain(_ t: TranslatedText) -> String { "\(translation)\n\n\(t.text(original: false))\n\n\n\(original)\n\n\(t.text(original: true))\n" }

    /// The inside of an HTML page (HtmlPdf).
    static func html(_ t: TranslatedText) -> String {
        sides(t).enumerated().map { s, side in
            let lang = s == 0 ? t.language.map { " lang=\"\($0.code)\"" } ?? "" : ""
            return (s > 0 ? "<h1 class=\"new\">" : "<h1>") + side.heading + "</h1>" + side.pages.enumerated().map { n, lines in
                (n > 0 ? "<div class=\"new\"\(lang)>" : "<div\(lang)>") + lines.map { "<p dir=\"\($0.rtl ? "rtl" : "ltr")\">\(Markdown.xml($0.text))</p>" }.joined() + "</div>"
            }.joined()
        }.joined()
    }

    static func word(_ t: TranslatedText) -> Data {
        Markdown.wordFile(sides(t).enumerated().map { s, side in
            let lang = s == 0 ? t.language.map { "<w:lang w:val=\"\($0.code)\" w:eastAsia=\"\($0.code)\" w:bidi=\"\($0.code)\"/>" } ?? "" : ""
            let heading = "<w:p><w:pPr>\(s > 0 ? "<w:pageBreakBefore/>" : "")<w:spacing w:after=\"160\"/></w:pPr><w:r><w:rPr><w:b/><w:sz w:val=\"32\"/></w:rPr><w:t>\(side.heading)</w:t></w:r></w:p>"
            return heading + side.pages.enumerated().map { n, lines in
                lines.enumerated().map { i, line in
                    let look = "<w:rPr><w:sz w:val=\"22\"/><w:szCs w:val=\"22\"/>\(line.rtl ? "<w:rtl/>" : "")\(lang)</w:rPr>"
                    let cells = line.text.components(separatedBy: "\t").enumerated().map { c, cell in "<w:r>\(look)\(c > 0 ? "<w:tab/>" : "")<w:t xml:space=\"preserve\">\(Markdown.xml(cell))</w:t></w:r>" }.joined()
                    return "<w:p><w:pPr>\(n > 0 && i == 0 ? "<w:pageBreakBefore/>" : "")\(line.rtl ? "<w:bidi/>" : "")<w:spacing w:after=\"0\"/></w:pPr>\(cells)</w:p>"
                }.joined()
            }.joined()
        }.joined())
    }
}
