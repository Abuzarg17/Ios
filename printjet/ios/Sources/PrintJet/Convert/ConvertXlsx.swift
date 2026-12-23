import Foundation

/// Writes Excel files (.xlsx): "Sheet 1", "Sheet 2"…, numbers as numbers, everything else as text.
enum ConvertXlsx {
    private static let names = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"

    /// Excel's own limit for the text of a cell, counted as it counts: in UTF-16.
    private static let mostLetters = 32_767

    private struct Look: Hashable {
        var format: String?
        var bold = false
    }

    static func write(_ sheets: [[[ConvertCell]]], to url: URL) async throws {
        try await ConvertPackage.write(url) { file in
            let type = "application/vnd.openxmlformats-officedocument.spreadsheetml", all = 1...max(sheets.count, 1)
            try file.contents([("xl/workbook.xml", "\(type).sheet.main+xml"), ("xl/styles.xml", "\(type).styles+xml"), ("xl/sharedStrings.xml", "\(type).sharedStrings+xml")]
                + all.map { ("xl/worksheets/sheet\($0).xml", "\(type).worksheet+xml") }, document: "xl/workbook.xml")
            try file.part("xl/workbook.xml", "<workbook xmlns=\"\(names)\" xmlns:r=\"\(ConvertPackage.office)/relationships\"><bookViews><workbookView/></bookViews><sheets>"
                + all.map { "<sheet name=\"Sheet \($0)\" sheetId=\"\($0)\" r:id=\"rId\($0)\"/>" }.joined() + "</sheets></workbook>")
            try file.links("xl/_rels/workbook.xml.rels", all.map { ("worksheet", "worksheets/sheet\($0).xml") } + [("styles", "styles.xml"), ("sharedStrings", "sharedStrings.xml")])

            var looks = [Look()], lookAt = [Look(): 0]
            var texts: [String] = [], textAt: [String: Int] = [:], used = 0
            for n in all {
                try Task.checkCancellation()
                let rows = n <= sheets.count ? sheets[n - 1] : [], split = rows.filter { $0.count > 1 }
                var xml = "<worksheet xmlns=\"\(names)\">"
                // Tables are in reading order; in Arabic or Hebrew the first column stands at the right.
                if ConvertLayout.isRtlTable((split.isEmpty ? rows : split).map { $0.map(\.text) }) { xml += "<sheetViews><sheetView rightToLeft=\"1\" workbookViewId=\"0\"/></sheetViews>" }
                // As wide as the cells; a line across the page may run on over empty cells.
                if let columns = split.map(\.count).max() {
                    xml += "<cols>" + (0..<columns).map { c in
                        "<col min=\"\(c + 1)\" max=\"\(c + 1)\" width=\"\(min(max((split.map { c < $0.count ? $0[c].text.count : 0 }.max() ?? 0) + 3, 9), 60))\" customWidth=\"1\"/>"
                    }.joined() + "</cols>"
                }
                xml += "<sheetData>"
                for (r, cells) in rows.enumerated() {
                    xml += "<row r=\"\(r + 1)\">"
                    for (c, cell) in cells.enumerated() where !cell.text.isEmpty {
                        let look = Look(format: cell.format, bold: cell.bold)
                        let style = lookAt[look] ?? looks.count
                        if style == looks.count {
                            looks.append(look)
                            lookAt[look] = style
                        }
                        let at = "r=\"\(column(c))\(r + 1)\"" + (style > 0 ? " s=\"\(style)\"" : "")
                        if let number = cell.number {
                            xml += "<c \(at)><v>\(number)</v></c>"
                        } else {
                            let text = cut(cell.text), place = textAt[text] ?? texts.count
                            if place == texts.count {
                                texts.append(text)
                                textAt[text] = place
                            }
                            used += 1
                            xml += "<c \(at) t=\"s\"><v>\(place)</v></c>"
                        }
                    }
                    xml += "</row>"
                }
                try file.part("xl/worksheets/sheet\(n).xml", xml + "</sheetData></worksheet>")
            }
            try file.part("xl/styles.xml", styles(looks))
            try file.part("xl/sharedStrings.xml", "<sst xmlns=\"\(names)\" count=\"\(used)\" uniqueCount=\"\(texts.count)\">"
                + texts.map { "<si><t xml:space=\"preserve\">\(ConvertPackage.esc($0))</t></si>" }.joined() + "</sst>")
        }
    }

    private static func cut(_ text: String) -> String {
        if text.utf16.count <= mostLetters { return text }
        var out = "", count = 0
        for c in text {
            count += c.utf16.count
            if count > mostLetters { break }
            out.append(c)
        }
        return out
    }

    /// 0: A, 25: Z, 26: AA.
    static func column(_ index: Int) -> String {
        let last = String(UnicodeScalar(UInt8(65 + index % 26)))
        return index < 26 ? last : column(index / 26 - 1) + last
    }

    private static func styles(_ looks: [Look]) -> String {
        // Numbers below 164 are Excel's own.
        var formats: [(String, Int)] = [], at: [String: Int] = [:]
        for f in looks.compactMap(\.format) where at[f] == nil {
            at[f] = 164 + formats.count
            formats.append((f, 164 + formats.count))
        }
        return "<styleSheet xmlns=\"\(names)\">"
            + (formats.isEmpty ? "" : "<numFmts count=\"\(formats.count)\">" + formats.map { "<numFmt numFmtId=\"\($0.1)\" formatCode=\"\(ConvertPackage.esc($0.0))\"/>" }.joined() + "</numFmts>")
            + "<fonts count=\"2\"><font><sz val=\"11\"/><name val=\"Calibri\"/><family val=\"2\"/></font><font><b/><sz val=\"11\"/><name val=\"Calibri\"/><family val=\"2\"/></font></fonts>"
            + "<fills count=\"2\"><fill><patternFill patternType=\"none\"/></fill><fill><patternFill patternType=\"gray125\"/></fill></fills>"
            + "<borders count=\"1\"><border><left/><right/><top/><bottom/><diagonal/></border></borders><cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs>"
            + "<cellXfs count=\"\(looks.count)\">" + looks.map { l in
                "<xf numFmtId=\"\(l.format.flatMap { at[$0] } ?? 0)\" fontId=\"\(l.bold ? 1 : 0)\" fillId=\"0\" borderId=\"0\" xfId=\"0\"\(l.format != nil ? " applyNumberFormat=\"1\"" : "")\(l.bold ? " applyFont=\"1\"" : "")/>"
            }.joined() + "</cellXfs><cellStyles count=\"1\"><cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/></cellStyles></styleSheet>"
    }
}
