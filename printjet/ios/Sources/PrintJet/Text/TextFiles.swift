import Foundation

/// The text of pages as a document of its own.
enum TextFiles {
    /// Plain text, with an empty line between pages.
    static func plain(_ pages: [TextPage?]) -> Data { Data((pages.joined + "\n").utf8) }

    // MARK: - Word

    /// A paragraph for each line, tables as tables, and a page break between pages.
    static func word(_ pages: [TextPage?]) -> Data {
        var all: [String] = []
        for page in withText(pages) {
            var out = ""
            for part in page.parts {
                switch part {
                case .piece(let p): for line in p.text.textLines { out += paragraph(line) }
                case .table(let t): out += table(t)
                }
            }
            all.append(out)
        }
        return Markdown.wordFile(all.joined(separator: "<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>"))
    }

    private static func paragraph(_ text: String, after: Int = 60) -> String {
        let rtl = text.isRightToLeft, way = rtl ? "<w:bidi/>" : "", letters = rtl ? "<w:rPr><w:rtl/></w:rPr>" : ""
        return "<w:p><w:pPr>\(way)<w:spacing w:after=\"\(after)\"/></w:pPr><w:r>\(letters)<w:t xml:space=\"preserve\">\(Markdown.xml(text))</w:t></w:r></w:p>"
    }

    private static func table(_ t: TextTable) -> String {
        let whole = 9600.0
        func wide(_ c: Int, _ across: Int = 1) -> Int {
            let part: Double = (t.columns[c + across] - t.columns[c]) / max(t.box.width, 0.001)
            return max(1, Int(part * whole))
        }
        var edges = "", grid = "", rows = ""
        for edge in ["top", "left", "bottom", "right", "insideH", "insideV"] { edges += "<w:\(edge) w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"999999\"/>" }
        for c in 0..<t.columnCount { grid += "<w:gridCol w:w=\"\(wide(c))\"/>" }
        for r in 0..<t.rowCount {
            // A cell that reaches over several rows stands in each of them.
            let here: [TextCell] = t.cells.filter { $0.row <= r && r < $0.row + $0.down }.sorted { $0.column < $1.column }
            rows += "<w:tr>"
            for c in here {
                rows += "<w:tc><w:tcPr><w:tcW w:w=\"\(wide(c.column, c.across))\" w:type=\"dxa\"/>"
                if c.across > 1 { rows += "<w:gridSpan w:val=\"\(c.across)\"/>" }
                if c.down > 1 { rows += c.row == r ? "<w:vMerge w:val=\"restart\"/>" : "<w:vMerge/>" }
                rows += "</w:tcPr>"
                if c.row == r { for line in c.text.textLines { rows += paragraph(line, after: 0) } } else { rows += "<w:p/>" }
                rows += "</w:tc>"
            }
            rows += "</w:tr>"
        }
        return "<w:tbl><w:tblPr><w:tblW w:w=\"\(Int(whole))\" w:type=\"dxa\"/><w:tblBorders>\(edges)</w:tblBorders></w:tblPr><w:tblGrid>\(grid)</w:tblGrid>\(rows)</w:tbl><w:p/>"
    }

    // MARK: - A PDF of the text alone

    /// For HtmlPdf, with [style]; every page begins on a new sheet.
    static func html(_ pages: [TextPage?]) -> String {
        var out = ""
        for page in withText(pages) {
            out += "<div class=\"page\">"
            for part in page.parts {
                switch part {
                case .piece(let p): out += "<p dir=\"auto\">\(lines(p.text))</p>"
                case .table(let t):
                    out += "<table>"
                    for r in 0..<t.rowCount {
                        out += "<tr>"
                        for c in t.cells where c.row == r { out += "<td dir=\"auto\" rowspan=\"\(c.down)\" colspan=\"\(c.across)\">\(lines(c.text))</td>" }
                        out += "</tr>"
                    }
                    out += "</table>"
                }
            }
            out += "</div>"
        }
        return out
    }

    static let style = "body{font-family:sans-serif,Geeza Pro;font-size:11pt}p{margin:0 0 3pt}.page+.page{break-before:page;page-break-before:always}"
        + "table{width:100%;margin:6pt 0;border-collapse:collapse}td{border:1px solid #999;padding:3pt 5pt}"

    private static func lines(_ s: String) -> String { s.textLines.map(Markdown.xml).joined(separator: "<br>") }

    private static func withText(_ pages: [TextPage?]) -> [TextPage] { pages.compactMap { $0 }.filter { !$0.isEmpty } }
}
