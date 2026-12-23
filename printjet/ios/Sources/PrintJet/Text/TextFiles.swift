import Foundation

/// The text of pages as a document of its own.
enum TextFiles {
    /// Plain text, with an empty line between pages.
    static func plain(_ pages: [TextPage?]) -> Data { Data((pages.joined + "\n").utf8) }

    // MARK: - Word

    /// A paragraph for each line, tables as tables, and a page break between pages.
    static func word(_ pages: [TextPage?]) -> Data {
        Markdown.wordFile(withText(pages).map { page in
            page.parts.map { part in
                switch part {
                case .piece(let p): p.text.textLines.map { paragraph($0) }.joined()
                case .table(let t): table(t)
                }
            }.joined()
        }.joined(separator: "<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>"))
    }

    private static func paragraph(_ text: String, after: Int = 60) -> String {
        let rtl = text.isRightToLeft
        return "<w:p><w:pPr>\(rtl ? "<w:bidi/>" : "")<w:spacing w:after=\"\(after)\"/></w:pPr><w:r>\(rtl ? "<w:rPr><w:rtl/></w:rPr>" : "")<w:t xml:space=\"preserve\">\(Markdown.xml(text))</w:t></w:r></w:p>"
    }

    private static func table(_ t: TextTable) -> String {
        let whole = 9600.0
        func wide(_ c: Int, _ across: Int = 1) -> Int { max(1, Int((t.columns[c + across] - t.columns[c]) / max(t.box.width, 0.001) * whole)) }
        let edges = ["top", "left", "bottom", "right", "insideH", "insideV"].map { "<w:\($0) w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"999999\"/>" }.joined()
        let rows = (0..<t.rowCount).map { r in
            "<w:tr>" + t.cells.filter { (0..<$0.down).contains(r - $0.row) }.sorted { $0.column < $1.column }.map { c in
                let span = c.across > 1 ? "<w:gridSpan w:val=\"\(c.across)\"/>" : "", down = c.down > 1 ? "<w:vMerge\(c.row == r ? " w:val=\"restart\"" : "")/>" : ""
                return "<w:tc><w:tcPr><w:tcW w:w=\"\(wide(c.column, c.across))\" w:type=\"dxa\"/>\(span)\(down)</w:tcPr>"
                    + (c.row == r ? c.text.textLines.map { paragraph($0, after: 0) }.joined() : "<w:p/>") + "</w:tc>"
            }.joined() + "</w:tr>"
        }.joined()
        let grid = (0..<t.columnCount).map { "<w:gridCol w:w=\"\(wide($0))\"/>" }.joined()
        return "<w:tbl><w:tblPr><w:tblW w:w=\"\(Int(whole))\" w:type=\"dxa\"/><w:tblBorders>\(edges)</w:tblBorders></w:tblPr><w:tblGrid>\(grid)</w:tblGrid>\(rows)</w:tbl><w:p/>"
    }

    // MARK: - A PDF of the text alone

    /// For HtmlPdf, with [style]; every page begins on a new sheet.
    static func html(_ pages: [TextPage?]) -> String {
        withText(pages).map { page in
            "<div class=\"page\">" + page.parts.map { part in
                switch part {
                case .piece(let p): "<p dir=\"auto\">\(lines(p.text))</p>"
                case .table(let t):
                    "<table>" + (0..<t.rowCount).map { r in
                        "<tr>" + t.cells.filter { $0.row == r }.map { "<td dir=\"auto\" rowspan=\"\($0.down)\" colspan=\"\($0.across)\">\(lines($0.text))</td>" }.joined() + "</tr>"
                    }.joined() + "</table>"
                }
            }.joined() + "</div>"
        }.joined()
    }

    static let style = "body{font-family:sans-serif;font-size:11pt}p{margin:0 0 3pt}.page+.page{break-before:page;page-break-before:always}"
        + "table{width:100%;margin:6pt 0;border-collapse:collapse}td{border:1px solid #999;padding:3pt 5pt}"

    private static func lines(_ s: String) -> String { s.textLines.map(Markdown.xml).joined(separator: "<br>") }

    private static func withText(_ pages: [TextPage?]) -> [TextPage] { pages.compactMap { $0 }.filter { !$0.isEmpty } }
}
