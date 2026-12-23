import Foundation

/// The data of receipts as an A4 PDF: a new page for each, in the order of the screen, without what is missing.
enum ReceiptPdf {
    static let paper = CGSize(width: 595.28, height: 841.89)

    static let style = "table{width:100%;table-layout:fixed}td,th{box-sizing:border-box;padding:3pt 0;text-align:start;font-weight:normal}"
        + "body{font-family:sans-serif,Geeza Pro}h2{font-size:13pt;margin:14pt 0 4pt;padding-top:10pt;border-top:.5pt solid #999;break-after:avoid}"
        + ".receipt+.receipt{break-before:page;page-break-before:always}.receipt>:first-child{border-top:0;padding-top:0;margin-top:0}"
        // Of 174 parts of the width: 80 for the name of a value and 8 between; 24, 8 between and 54 for an item's quantity and price.
        + ".f th{width:50.6%;padding-inline-end:4.6%;color:#444}.u th{color:#444}.u .n{width:18.4%;padding-inline-end:4.6%}.u .p{width:31%}.u td,.u th{padding-inline-end:6pt}"
        + "tr{break-inside:avoid}.total th,.total td{font-weight:bold;color:#000}"

    static func html(_ receipts: [Receipt]) -> String {
        receipts.map { r in
            "<div class=\"receipt\">" + ReceiptSection.allCases.map { s in
                let rows = s == .units ? units(r) : values(r, s.fields)
                return rows.isEmpty ? "" : (s.title.map { "<h2>\($0)</h2>" } ?? "") + "<table class=\"\(s == .units ? "u" : "f")\">\(rows)</table>"
            }.joined() + "</div>"
        }.joined()
    }

    private static func values(_ r: Receipt, _ fields: [ReceiptField]) -> String {
        fields.filter { !r[$0].isEmpty }.map { "<tr\($0 == .total ? " class=\"total\"" : "")><th>\($0.title)</th>\(cell(r[$0]))</tr>" }.joined()
    }

    /// The items, with the subtotal below their prices.
    private static func units(_ r: Receipt) -> String {
        let items = r.items.map { "<tr>\(cell($0.name))\(cell($0.quantity))\(cell($0.price))</tr>" }.joined(), subtotal = r[.subtotal]
        return (items.isEmpty ? "" : "<tr><th>Unit name</th><th class=\"n\">N°</th><th class=\"p\">Unit price</th></tr>\(items)")
            + (subtotal.isEmpty ? "" : "<tr><th>\(ReceiptField.subtotal.title)</th><td class=\"n\"></td><td class=\"p\">\(written(subtotal))</td></tr>")
    }

    private static func cell(_ text: String) -> String { "<td>\(written(text))</td>" }

    /// Hebrew and Arabic are written from the right, whatever the names of the values are in.
    private static func written(_ text: String) -> String { "<bdi>\(Markdown.xml(text))</bdi>" }
}

/**
 Receipts as an Excel file, for somebody's books: a line for each item, with the receipt's date and
 shop on every one. What counts once for a receipt (discount, tax, tip, total) stands on its first
 line only, so the columns can be added up.

 What is printed on a receipt is only ever text here: a shop called "=1+1" is no formula, as it
 would be in a CSV file.
 */
enum ReceiptTable {
    enum Cell: Equatable {
        case text(String)
        case number(Decimal)
        /// Days since the end of 1899, as Excel counts them.
        case day(Int)
    }

    private static let columns: [(name: String, width: Int)] = [
        ("Date", 12), ("Shop", 28), ("Item", 36), ("Quantity", 10), ("Unit price", 12), ("Amount", 12), ("Discount", 12), ("Tax", 12), ("Tip", 12), ("Total", 12), ("Currency", 10), ("Category", 16), ("Payment method", 16),
    ]

    static func lines(_ receipts: [Receipt]) -> [[Cell?]] {
        receipts.flatMap { r -> [[Cell?]] in
            func text(_ s: String?) -> Cell? { s.flatMap { $0.isEmpty ? nil : .text($0) } }
            func amount(_ f: ReceiptField) -> Cell? { r.numbers[f].map { .number($0) } ?? text(r[f]) }
            let mark = r.mark, date = day(r[.date]).map { Cell.day($0) } ?? text(r[.date])
            return (r.items.isEmpty ? [ReceiptItem()] : r.items).enumerated().map { i, item in
                func once(_ f: ReceiptField) -> Cell? { i == 0 ? amount(f) : nil }
                let price: Cell? = item.price.isEmpty ? nil : (item.each ?? ReceiptAmounts.parse(item.price, mark: mark)).map { .number($0) } ?? .text(item.price)
                return [
                    date, text(r[.merchant]), text(item.name), plain(item.quantity).map { .number($0) } ?? text(item.quantity), price, item.sum.map { .number($0) },
                    once(.discount), once(.tax), once(.tip), once(.total), text(r.currency), text(r[.category]), text(r[.method]),
                ]
            }
        }
    }

    /// A quantity with a unit stays text: "0,5 kg" isn't half of something.
    private static func plain(_ quantity: String) -> Decimal? { quantity.contains(where: \.isLetter) ? nil : ReceiptAmounts.parse(quantity, quantity: true) }

    /// Nil for anything but a day of the calendar written as 2026-03-14.
    static func day(_ text: String) -> Int? {
        guard text.range(of: "^[0-9]{4}-[0-9]{2}-[0-9]{2}$", options: .regularExpression) != nil else { return nil }
        let n = text.split(separator: "-").compactMap { Int($0) }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        guard n.count == 3, let date = calendar.date(from: DateComponents(year: n[0], month: n[1], day: n[2])), let start = calendar.date(from: DateComponents(year: 1899, month: 12, day: 30)) else { return nil }
        // 30 February would become a day of March. Before March 1900 Excel counts wrongly.
        let back = calendar.dateComponents([.year, .month, .day], from: date), days = calendar.dateComponents([.day], from: start, to: date).day ?? 0
        return back.year == n[0] && back.month == n[1] && back.day == n[2] && days > 60 ? days : nil
    }

    static func write(_ receipts: [Receipt], to file: URL) throws {
        let zip = try ZipWriter(file)
        do {
            for (name, xml) in parts(receipts) { try zip.add(name, Data("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n\(xml)".utf8)) }
            try zip.close()
        } catch {
            zip.abandon()
            throw error
        }
    }

    static func parts(_ receipts: [Receipt]) -> [(String, String)] {
        let main = "http://schemas.openxmlformats.org/spreadsheetml/2006/main", office = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        let packed = "http://schemas.openxmlformats.org/package/2006", type = "application/vnd.openxmlformats-officedocument.spreadsheetml"
        var sheet = "<worksheet xmlns=\"\(main)\"><sheetViews><sheetView workbookViewId=\"0\"><pane ySplit=\"1\" topLeftCell=\"A2\" activePane=\"bottomLeft\" state=\"frozen\"/></sheetView></sheetViews><cols>"
        for (i, c) in columns.enumerated() { sheet += "<col min=\"\(i + 1)\" max=\"\(i + 1)\" width=\"\(c.width)\" customWidth=\"1\"/>" }
        sheet += "</cols><sheetData>"
        let rows: [[Cell?]] = [columns.map { .text($0.name) }] + lines(receipts)
        for (y, row) in rows.enumerated() {
            sheet += "<row r=\"\(y + 1)\">"
            for (x, value) in row.enumerated() { if let value { sheet += cell("\(Unicode.Scalar(UInt8(65 + x)))\(y + 1)", value, head: y == 0, quantity: columns[x].name == "Quantity") } }
            sheet += "</row>"
        }
        return [
            ("[Content_Types].xml", "<Types xmlns=\"\(packed)/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>"
                + "<Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/xl/workbook.xml\" ContentType=\"\(type).sheet.main+xml\"/>"
                + "<Override PartName=\"/xl/worksheets/sheet1.xml\" ContentType=\"\(type).worksheet+xml\"/><Override PartName=\"/xl/styles.xml\" ContentType=\"\(type).styles+xml\"/></Types>"),
            ("_rels/.rels", "<Relationships xmlns=\"\(packed)/relationships\"><Relationship Id=\"rId1\" Type=\"\(office)/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>"),
            ("xl/workbook.xml", "<workbook xmlns=\"\(main)\" xmlns:r=\"\(office)\"><sheets><sheet name=\"Receipts\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>"),
            ("xl/_rels/workbook.xml.rels", "<Relationships xmlns=\"\(packed)/relationships\"><Relationship Id=\"rId1\" Type=\"\(office)/worksheet\" Target=\"worksheets/sheet1.xml\"/>"
                + "<Relationship Id=\"rId2\" Type=\"\(office)/styles\" Target=\"styles.xml\"/></Relationships>"),
            // Styles: 0 plain, 1 bold (the first line), 2 a date as the reader's country writes it, 3 an amount: a litre of fuel has three decimals.
            ("xl/styles.xml", "<styleSheet xmlns=\"\(main)\"><numFmts count=\"1\"><numFmt numFmtId=\"164\" formatCode=\"#,##0.00##\"/></numFmts><fonts count=\"2\"><font><sz val=\"11\"/><name val=\"Calibri\"/></font><font><b/><sz val=\"11\"/><name val=\"Calibri\"/></font></fonts>"
                + "<fills count=\"2\"><fill><patternFill patternType=\"none\"/></fill><fill><patternFill patternType=\"gray125\"/></fill></fills>"
                + "<borders count=\"1\"><border><left/><right/><top/><bottom/><diagonal/></border></borders><cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs>"
                + "<cellXfs count=\"4\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\"/><xf numFmtId=\"0\" fontId=\"1\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyFont=\"1\"/>"
                + "<xf numFmtId=\"14\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyNumberFormat=\"1\"/><xf numFmtId=\"164\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyNumberFormat=\"1\"/></cellXfs></styleSheet>"),
            ("xl/worksheets/sheet1.xml", sheet + "</sheetData></worksheet>"),
        ]
    }

    private static func cell(_ at: String, _ value: Cell, head: Bool, quantity: Bool) -> String {
        switch value {
        case .number(let n): "<c r=\"\(at)\" s=\"\(quantity ? 0 : 3)\"><v>\(ReceiptAmounts.written(n))</v></c>"
        case .day(let n): "<c r=\"\(at)\" s=\"2\"><v>\(n)</v></c>"
        case .text(let s): "<c r=\"\(at)\" s=\"\(head ? 1 : 0)\" t=\"inlineStr\"><is><t xml:space=\"preserve\">\(s.split(separator: "\n", omittingEmptySubsequences: false).map { Markdown.xml(String($0)) }.joined(separator: "\n"))</t></is></c>"
        }
    }
}
