import Foundation

/**
 Writes Word files (.docx) of whole pages: Word's own heading styles, lists, tables, a page break
 between pages, and writing from right to left. (Those in AI/Markdown.swift and Word/DocxWriter.swift
 are for one text without pages.)
 */
enum ConvertDocx {
    /// A sheet of paper, in points.
    struct Paper: Equatable {
        var width: Double
        var height: Double
        var margin = 72.0

        static let a4 = Paper(width: 595.3, height: 841.9)
        static let letter = Paper(width: 612, height: 792)
    }

    private static let names = "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\""

    /// Twips: 20 to a point.
    private static func twips(_ points: Double) -> Int { Int((points * 20).rounded()) }

    static func write(_ pages: [[MarkBlock]], to url: URL, paper: Paper) async throws {
        try await ConvertPackage.write(url) { file in
            let type = "application/vnd.openxmlformats-officedocument.wordprocessingml"
            try file.contents([("word/document.xml", "\(type).document.main+xml"), ("word/styles.xml", "\(type).styles+xml")], document: "word/document.xml")
            try file.links("word/_rels/document.xml.rels", [("styles", "styles.xml")])
            try file.part("word/styles.xml", styles())
            let width = twips(paper.width - 2 * paper.margin), edge = twips(paper.margin)
            var body = ""
            for (n, blocks) in pages.enumerated() {
                try Task.checkCancellation()
                if blocks.isEmpty { body += n > 0 ? newPage : "<w:p/>" }
                for (i, b) in blocks.enumerated() {
                    // The break belongs to the next page's first paragraph: a paragraph of its own could end up alone on a page.
                    let first = n > 0 && i == 0
                    switch b {
                    case .line(let l): body += paragraph(l, first)
                    case .table(let rows, _): body += (first ? newPage : "") + table(rows, width)
                    }
                }
            }
            try file.part("word/document.xml", "<w:document \(names)><w:body>\(body)<w:sectPr><w:pgSz w:w=\"\(twips(paper.width))\" w:h=\"\(twips(paper.height))\"\(paper.width > paper.height ? " w:orient=\"landscape\"" : "")/>"
                + "<w:pgMar w:top=\"\(edge)\" w:right=\"\(edge)\" w:bottom=\"\(edge)\" w:left=\"\(edge)\" w:header=\"709\" w:footer=\"709\" w:gutter=\"0\"/></w:sectPr></w:body></w:document>")
        }
    }

    private static let newPage = "<w:p><w:pPr><w:pageBreakBefore/><w:spacing w:after=\"0\"/></w:pPr></w:p>"

    private static func styles() -> String {
        func heading(_ level: Int, _ size: Int) -> String {
            "<w:style w:type=\"paragraph\" w:styleId=\"Heading\(level)\"><w:name w:val=\"heading \(level)\"/><w:basedOn w:val=\"Normal\"/><w:next w:val=\"Normal\"/><w:qFormat/>"
                + "<w:pPr><w:keepNext/><w:spacing w:before=\"240\" w:after=\"80\"/><w:outlineLvl w:val=\"\(level - 1)\"/></w:pPr><w:rPr><w:b/><w:bCs/><w:sz w:val=\"\(size)\"/><w:szCs w:val=\"\(size)\"/></w:rPr></w:style>"
        }
        return "<w:styles \(names)><w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii=\"Calibri\" w:hAnsi=\"Calibri\" w:cs=\"Arial\"/><w:sz w:val=\"22\"/><w:szCs w:val=\"22\"/></w:rPr></w:rPrDefault>"
            + "<w:pPrDefault><w:pPr><w:spacing w:after=\"120\"/></w:pPr></w:pPrDefault></w:docDefaults>"
            + "<w:style w:type=\"paragraph\" w:default=\"1\" w:styleId=\"Normal\"><w:name w:val=\"Normal\"/><w:qFormat/></w:style>"
            + heading(1, 34) + heading(2, 28) + heading(3, 24) + "</w:styles>"
    }

    private static func paragraph(_ l: MarkLine, _ first: Bool) -> String {
        let rtl = ConvertLayout.isRtl(l.runs.words), left = 360 * l.indent + (l.bullet != nil ? 360 : 0)
        // The order of these is fixed by the format.
        var set = l.level > 0 ? "<w:pStyle w:val=\"Heading\(min(l.level, 3))\"/>" : ""
        if first { set += "<w:pageBreakBefore/>" }
        if rtl { set += "<w:bidi/>" }
        if l.bullet != nil { set += "<w:spacing w:after=\"40\"/>" }
        if left > 0 { set += "<w:ind w:left=\"\(left)\"\(l.bullet != nil ? " w:hanging=\"360\"" : "")/>" }
        let bullet = l.bullet.map { run(MarkRun(text: $0 + "\t"), rtl) } ?? ""
        return "<w:p><w:pPr>\(set)</w:pPr>\(bullet)\(l.runs.map { run($0, rtl) }.joined())</w:p>"
    }

    private static func table(_ rows: [[[MarkRun]]], _ width: Int) -> String {
        let columns = max(rows.map(\.count).max() ?? 1, 1)
        // As wide as what is in them asks for, within reason.
        let wants = (0..<columns).map { c in min(max(rows.map { r in c < r.count ? r[c].words.count : 0 }.max() ?? 0, 4), 40) }
        let widths = wants.map { width * $0 / wants.reduce(0, +) }
        let edges = ["top", "left", "bottom", "right", "insideH", "insideV"].map { "<w:\($0) w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"999999\"/>" }.joined()
        let rtl = ConvertLayout.isRtlTable(rows.map { $0.map(\.words) })
        let body = rows.map { r in
            "<w:tr>" + (0..<columns).map { c in
                let cell = c < r.count ? r[c] : [], right = ConvertLayout.isRtl(cell.words)
                return "<w:tc><w:tcPr><w:tcW w:w=\"\(widths[c])\" w:type=\"dxa\"/></w:tcPr><w:p><w:pPr>\(right ? "<w:bidi/>" : "")<w:spacing w:before=\"20\" w:after=\"20\"/></w:pPr>"
                    + cell.map { run($0, right) }.joined() + "</w:p></w:tc>"
            }.joined() + "</w:tr>"
        }.joined()
        return "<w:tbl><w:tblPr>\(rtl ? "<w:bidiVisual/>" : "")<w:tblW w:w=\"\(width)\" w:type=\"dxa\"/><w:tblBorders>\(edges)</w:tblBorders><w:tblLayout w:type=\"fixed\"/></w:tblPr>"
            + "<w:tblGrid>\(widths.map { "<w:gridCol w:w=\"\($0)\"/>" }.joined())</w:tblGrid>\(body)</w:tbl><w:p><w:pPr><w:spacing w:after=\"60\"/></w:pPr></w:p>"
    }

    private static func run(_ r: MarkRun, _ rtl: Bool) -> String {
        let set = (r.bold ? "<w:b/><w:bCs/>" : "") + (r.italic ? "<w:i/><w:iCs/>" : "") + (rtl ? "<w:rtl/>" : "")
        let text = ConvertPackage.esc(r.text).components(separatedBy: "\t").map { part in
            part.components(separatedBy: "\n").map { $0.isEmpty ? "" : "<w:t xml:space=\"preserve\">\($0)</w:t>" }.joined(separator: "<w:br/>")
        }.joined(separator: "<w:tab/>")
        return "<w:r>\(set.isEmpty ? "" : "<w:rPr>\(set)</w:rPr>")\(text)</w:r>"
    }
}
