import Foundation

/**
 Writes a small zip with its entries stored (not compressed): enough to make Word files in code for
 the demo screens and the checks, so no sample document has to ship with the app.
 */
enum DocxWriter {

    static func zip(_ entries: [(String, Data)]) -> Data {
        var out = Data()
        var central = Data()
        for (name, body) in entries {
            let nameBytes = Data(name.utf8)
            let crc = crc32(body)
            let offset = UInt32(out.count)
            // Local file header.
            out.append(le32(0x0403_4b50))
            out.append(le16(20))
            out.append(le16(0x0800)) // names are UTF-8
            out.append(le16(0)) // stored
            out.append(le16(0))
            out.append(le16(0x21)) // 1980-01-01
            out.append(le32(crc))
            out.append(le32(UInt32(body.count)))
            out.append(le32(UInt32(body.count)))
            out.append(le16(UInt16(nameBytes.count)))
            out.append(le16(0))
            out.append(nameBytes)
            out.append(body)
            // Its central directory record.
            central.append(le32(0x0201_4b50))
            central.append(le16(20))
            central.append(le16(20))
            central.append(le16(0x0800))
            central.append(le16(0))
            central.append(le16(0))
            central.append(le16(0x21))
            central.append(le32(crc))
            central.append(le32(UInt32(body.count)))
            central.append(le32(UInt32(body.count)))
            central.append(le16(UInt16(nameBytes.count)))
            central.append(le16(0))
            central.append(le16(0))
            central.append(le16(0))
            central.append(le16(0))
            central.append(le32(0))
            central.append(le32(offset))
            central.append(nameBytes)
        }
        let centralOffset = UInt32(out.count)
        out.append(central)
        out.append(le32(0x0605_4b50))
        out.append(le16(0))
        out.append(le16(0))
        out.append(le16(UInt16(entries.count)))
        out.append(le16(UInt16(entries.count)))
        out.append(le32(UInt32(central.count)))
        out.append(le32(centralOffset))
        out.append(le16(0))
        return out
    }

    private static func le16(_ v: UInt16) -> Data { Data([UInt8(v & 0xFF), UInt8(v >> 8)]) }
    private static func le32(_ v: UInt32) -> Data { Data([UInt8(v & 0xFF), UInt8((v >> 8) & 0xFF), UInt8((v >> 16) & 0xFF), UInt8(v >> 24)]) }

    private static let table: [UInt32] = (0..<256).map { i -> UInt32 in
        var c = UInt32(i)
        for _ in 0..<8 { c = c & 1 != 0 ? 0xEDB8_8320 ^ (c >> 1) : c >> 1 }
        return c
    }

    static func crc32(_ d: Data) -> UInt32 {
        var c: UInt32 = 0xFFFF_FFFF
        for b in d { c = table[Int((c ^ UInt32(b)) & 0xFF)] ^ (c >> 8) }
        return c ^ 0xFFFF_FFFF
    }
}

/// Word files made in code: for the checks, and for the demo screens.
enum WordSamples {
    static let w = "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\" " +
        "xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\""
    static let wp = "xmlns:wp=\"http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing\""
    static let a = "xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\""
    static let pic = "xmlns:pic=\"http://schemas.openxmlformats.org/drawingml/2006/picture\""
    static let rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/"

    /// A .docx with [body] inside w:body, extra [parts] and document relationships [rels].
    static func docx(_ body: String, parts: [(String, Data)] = [], rels: String = "") -> Data {
        var entries: [(String, Data)] = [
            ("[Content_Types].xml", Data(("<?xml version=\"1.0\"?><Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
                "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
                "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
                "<Default Extension=\"png\" ContentType=\"image/png\"/>" +
                "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/></Types>").utf8)),
            ("_rels/.rels", Data(("<?xml version=\"1.0\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
                "<Relationship Id=\"rId1\" Type=\"\(rel)officeDocument\" Target=\"word/document.xml\"/></Relationships>").utf8)),
            ("word/_rels/document.xml.rels", Data(("<?xml version=\"1.0\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" + rels + "</Relationships>").utf8)),
            ("word/document.xml", Data(("<?xml version=\"1.0\"?><w:document \(w)><w:body>" + body + "</w:body></w:document>").utf8)),
        ]
        entries += parts
        return DocxWriter.zip(entries)
    }

    static func text(_ s: String) -> Data { Data(s.utf8) }

    static func p(_ text: String, ppr: String = "", rpr: String = "") -> String {
        "<w:p><w:pPr>\(ppr)</w:pPr><w:r><w:rPr>\(rpr)</w:rPr><w:t xml:space=\"preserve\">\(text)</w:t></w:r></w:p>"
    }

    static func relationship(_ id: String, _ type: String, _ target: String, external: Bool = false) -> String {
        "<Relationship Id=\"\(id)\" Type=\"\(rel)\(type)\" Target=\"\(target)\"\(external ? " TargetMode=\"External\"" : "")/>"
    }

    static func inlinePicture(_ relId: String, widthEmu: Int, heightEmu: Int) -> String {
        "<w:p><w:r><w:drawing><wp:inline \(wp)><wp:extent cx=\"\(widthEmu)\" cy=\"\(heightEmu)\"/>" +
            "<a:graphic \(a)><a:graphicData uri=\"http://schemas.openxmlformats.org/drawingml/2006/picture\">" +
            "<pic:pic \(pic)><pic:blipFill><a:blip r:embed=\"\(relId)\"/></pic:blipFill></pic:pic>" +
            "</a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>"
    }

    /// A 2 × 2 PNG (grey and white squares), made here so no picture ships with the app.
    static let png: Data = {
        // Raw scanlines: filter byte 0, then RGB pixels.
        let raw: [UInt8] = [0, 120, 120, 120, 255, 255, 255, 0, 255, 255, 255, 120, 120, 120]
        // A zlib stream of one stored block.
        var z: [UInt8] = [0x78, 0x01, 0x01, UInt8(raw.count & 0xFF), UInt8(raw.count >> 8), UInt8(~raw.count & 0xFF), UInt8((~raw.count >> 8) & 0xFF)]
        z += raw
        var a: UInt32 = 1, b: UInt32 = 0
        for x in raw {
            a = (a + UInt32(x)) % 65521
            b = (b + a) % 65521
        }
        let adler = (b << 16) | a
        z += [UInt8(adler >> 24), UInt8((adler >> 16) & 0xFF), UInt8((adler >> 8) & 0xFF), UInt8(adler & 0xFF)]
        func chunk(_ type: String, _ body: [UInt8]) -> [UInt8] {
            let t = Array(type.utf8)
            let crc = DocxWriter.crc32(Data(t + body))
            return be32(UInt32(body.count)) + t + body + be32(crc)
        }
        func be32(_ v: UInt32) -> [UInt8] { [UInt8(v >> 24), UInt8((v >> 16) & 0xFF), UInt8((v >> 8) & 0xFF), UInt8(v & 0xFF)] }
        var png: [UInt8] = [0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A]
        png += chunk("IHDR", be32(2) + be32(2) + [8, 2, 0, 0, 0])
        png += chunk("IDAT", z)
        png += chunk("IEND", [])
        return Data(png)
    }()

    /**
     The demo document: a two-page A4 letter with a header, a footer with "Page N of M", a
     numbered list, a right-aligned tab with a dot leader, a table with a merged cell, a picture
     and an equation. Its first line starts at the text column's left edge ("Class 7B") and ends
     at its right edge ("12 March", on a right tab stop), so the checks can find both in the PDF
     and measure where WebKit put them.
     */
    /// A one-page Letter-size letter with no header, footer or page numbers (the Page numbers switch).
    static func plainLetter() -> Data {
        var body = p("Riverside Tenants' Association", rpr: "<w:b/><w:sz w:val=\"28\"/>")
        body += p("Notice of the annual meeting")
        body += p("The annual meeting is on the first Saturday of next month at 10 in the morning, in the community hall. We will look at the accounts, choose the committee for the year and talk about the garden.")
        body += p("Please bring this letter with you. Tea and biscuits will be served after the meeting.")
        body += "<w:sectPr><w:pgSz w:w=\"12240\" w:h=\"15840\"/><w:pgMar w:top=\"1440\" w:right=\"1440\" w:bottom=\"1440\" w:left=\"1440\" w:header=\"720\" w:footer=\"720\" w:gutter=\"0\"/></w:sectPr>"
        return docx(body)
    }

    static func demo() -> Data {
        let numbering = "<?xml version=\"1.0\"?><w:numbering \(w)>" +
            "<w:abstractNum w:abstractNumId=\"0\"><w:lvl w:ilvl=\"0\"><w:start w:val=\"1\"/><w:numFmt w:val=\"decimal\"/><w:lvlText w:val=\"%1.\"/><w:pPr><w:ind w:left=\"720\" w:hanging=\"360\"/></w:pPr></w:lvl></w:abstractNum>" +
            "<w:num w:numId=\"1\"><w:abstractNumId w:val=\"0\"/></w:num></w:numbering>"
        let styles = "<?xml version=\"1.0\"?><w:styles \(w)><w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii=\"Calibri\" w:hAnsi=\"Calibri\"/><w:sz w:val=\"22\"/></w:rPr></w:rPrDefault>" +
            "<w:pPrDefault><w:pPr><w:spacing w:after=\"160\" w:line=\"259\" w:lineRule=\"auto\"/></w:pPr></w:pPrDefault></w:docDefaults>" +
            "<w:style w:type=\"paragraph\" w:default=\"1\" w:styleId=\"Normal\"><w:name w:val=\"Normal\"/></w:style>" +
            "<w:style w:type=\"paragraph\" w:styleId=\"Heading1\"><w:name w:val=\"heading 1\"/><w:basedOn w:val=\"Normal\"/><w:pPr><w:keepNext/><w:spacing w:before=\"240\" w:after=\"120\"/></w:pPr><w:rPr><w:b/><w:color w:val=\"1F3864\"/><w:sz w:val=\"32\"/></w:rPr></w:style>" +
            "<w:style w:type=\"table\" w:styleId=\"TableGrid\"><w:name w:val=\"Table Grid\"/><w:pPr><w:spacing w:after=\"0\" w:line=\"240\" w:lineRule=\"auto\"/></w:pPr><w:tblPr><w:tblBorders>" +
            "<w:top w:val=\"single\" w:sz=\"4\" w:color=\"000000\"/><w:left w:val=\"single\" w:sz=\"4\" w:color=\"000000\"/><w:bottom w:val=\"single\" w:sz=\"4\" w:color=\"000000\"/><w:right w:val=\"single\" w:sz=\"4\" w:color=\"000000\"/>" +
            "<w:insideH w:val=\"single\" w:sz=\"4\" w:color=\"000000\"/><w:insideV w:val=\"single\" w:sz=\"4\" w:color=\"000000\"/></w:tblBorders></w:tblPr></w:style></w:styles>"
        let settings = "<?xml version=\"1.0\"?><w:settings \(w)><w:defaultTabStop w:val=\"720\"/><w:compat><w:compatSetting w:name=\"compatibilityMode\" w:uri=\"http://schemas.microsoft.com/office/word\" w:val=\"15\"/></w:compat></w:settings>"
        let header = "<?xml version=\"1.0\"?><w:hdr \(w)><w:p><w:pPr><w:tabs><w:tab w:val=\"center\" w:pos=\"4513\"/><w:tab w:val=\"right\" w:pos=\"9026\"/></w:tabs></w:pPr>" +
            "<w:r><w:t>Greenfield School</w:t></w:r><w:r><w:tab/></w:r><w:r><w:tab/><w:t>Term 2 notice</w:t></w:r></w:p></w:hdr>"
        let footer = "<?xml version=\"1.0\"?><w:ftr \(w)><w:p><w:pPr><w:jc w:val=\"center\"/></w:pPr><w:r><w:rPr><w:sz w:val=\"18\"/></w:rPr><w:t xml:space=\"preserve\">Page </w:t></w:r>" +
            "<w:fldSimple w:instr=\" PAGE \"><w:r><w:t>1</w:t></w:r></w:fldSimple><w:r><w:rPr><w:sz w:val=\"18\"/></w:rPr><w:t xml:space=\"preserve\"> of </w:t></w:r>" +
            "<w:fldSimple w:instr=\" NUMPAGES \"><w:r><w:t>2</w:t></w:r></w:fldSimple></w:p></w:ftr>"
        let rels = relationship("rIdN", "numbering", "numbering.xml") + relationship("rIdS", "styles", "styles.xml") +
            relationship("rIdT", "settings", "settings.xml") + relationship("rIdH", "header", "header1.xml") +
            relationship("rIdF", "footer", "footer1.xml") + relationship("rIdP", "image", "media/image1.png")
        func item(_ text: String) -> String { p(text, ppr: "<w:numPr><w:ilvl w:val=\"0\"/><w:numId w:val=\"1\"/></w:numPr>") }
        func row(_ cells: [String], bold: Bool = false) -> String {
            "<w:tr>" + cells.map { "<w:tc>" + p($0, rpr: bold ? "<w:b/>" : "") + "</w:tc>" }.joined() + "</w:tr>"
        }
        let edges = "<w:p><w:pPr><w:tabs><w:tab w:val=\"right\" w:pos=\"9026\"/></w:tabs></w:pPr><w:r><w:t>Class 7B</w:t></w:r><w:r><w:tab/><w:t>12 March</w:t></w:r></w:p>"
        let leader = "<w:p><w:pPr><w:tabs><w:tab w:val=\"right\" w:leader=\"dot\" w:pos=\"9026\"/></w:tabs></w:pPr><w:r><w:t>Fees for the term</w:t></w:r><w:r><w:tab/><w:t>Rs 4,500.00</w:t></w:r></w:p>"
        let table = "<w:tbl><w:tblPr><w:tblStyle w:val=\"TableGrid\"/><w:tblW w:w=\"0\" w:type=\"auto\"/></w:tblPr><w:tblGrid><w:gridCol w:w=\"3000\"/><w:gridCol w:w=\"3013\"/><w:gridCol w:w=\"3013\"/></w:tblGrid>" +
            row(["Day", "Subject", "Time"], bold: true) +
            "<w:tr><w:tc><w:tcPr><w:vMerge w:val=\"restart\"/><w:vAlign w:val=\"center\"/></w:tcPr>" + p("Monday") + "</w:tc><w:tc>" + p("Mathematics") + "</w:tc><w:tc>" + p("9:00 to 11:00") + "</w:tc></w:tr>" +
            "<w:tr><w:tc><w:tcPr><w:vMerge/></w:tcPr>" + p("") + "</w:tc><w:tc>" + p("Science") + "</w:tc><w:tc>" + p("11:30 to 1:30") + "</w:tc></w:tr>" +
            row(["Tuesday", "English", "9:00 to 11:00"]) + "</w:tbl>"
        let m = "xmlns:m=\"http://schemas.openxmlformats.org/officeDocument/2006/math\""
        let equation = "<w:p><w:pPr><w:jc w:val=\"center\"/></w:pPr><m:oMath \(m)><m:r><m:t>x=</m:t></m:r><m:f><m:num><m:r><m:t>-b±</m:t></m:r><m:rad><m:radPr><m:degHide m:val=\"1\"/></m:radPr><m:deg/><m:e><m:sSup><m:e><m:r><m:t>b</m:t></m:r></m:e><m:sup><m:r><m:t>2</m:t></m:r></m:sup></m:sSup><m:r><m:t>-4ac</m:t></m:r></m:e></m:rad></m:num><m:den><m:r><m:t>2a</m:t></m:r></m:den></m:f></m:oMath></w:p>"
        var body = edges
        body += p("Term 2 examinations", ppr: "<w:pStyle w:val=\"Heading1\"/>")
        body += p("Dear parents, the examinations for this term start on Monday. Please read the points below with your child and keep this notice for the dates.")
        body += item("Pupils come to school by 8:45 in full uniform.")
        body += item("Bring two pencils, an eraser and a ruler.")
        body += item("Calculators are allowed only for the science paper.")
        body += leader
        body += table
        body += p("")
        body += inlinePicture("rIdP", widthEmu: 914_400, heightEmu: 914_400)
        body += equation
        body += "<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>"
        body += p("Second page", ppr: "<w:pStyle w:val=\"Heading1\"/>")
        body += p("This page shows the footer counting the pages: it should read Page 2 of 2.")
        body += "<w:sectPr><w:headerReference w:type=\"default\" r:id=\"rIdH\"/><w:footerReference w:type=\"default\" r:id=\"rIdF\"/>" +
            "<w:pgSz w:w=\"11906\" w:h=\"16838\"/><w:pgMar w:top=\"1440\" w:right=\"1440\" w:bottom=\"1440\" w:left=\"1440\" w:header=\"708\" w:footer=\"708\" w:gutter=\"0\"/></w:sectPr>"
        return docx(body, parts: [
            ("word/numbering.xml", text(numbering)), ("word/styles.xml", text(styles)), ("word/settings.xml", text(settings)),
            ("word/header1.xml", text(header)), ("word/footer1.xml", text(footer)), ("word/media/image1.png", png),
        ], rels: rels)
    }
}
