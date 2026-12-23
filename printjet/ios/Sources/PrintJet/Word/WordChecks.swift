import Foundation

/**
 Checks of the Word converter, on files made in code. Tests/run-word-checks.sh runs them with
 plain swiftc (no iPhone needed); the demo screen "word-checks" runs them inside the app too.
 Most are ports of the Android app's DocxHtmlTest and WordFileTest; the rest guard the fixes
 the iPhone port makes (escaped tab stops, repeated sanitizing, damaged pictures, size limits).
 */
enum WordChecks {
    struct Result {
        let name: String
        let passed: Bool
        let detail: String
    }

    static func run() -> [Result] {
        var out: [Result] = []
        func check(_ name: String, _ body: () throws -> String?) {
            do {
                if let problem = try body() {
                    out.append(Result(name: name, passed: false, detail: problem))
                } else {
                    out.append(Result(name: name, passed: true, detail: ""))
                }
            } catch {
                out.append(Result(name: name, passed: false, detail: "threw: \(error)"))
            }
        }
        func convert(_ data: Data, _ options: WordOptions = WordOptions()) throws -> WordHtml {
            let pkg = try DocxPackage(data: data)
            defer { pkg.close() }
            return try DocxHtml(pkg, options: options).convert()
        }
        func near(_ a: Double, _ b: Double) -> Bool { abs(a - b) < 0.01 }
        func missing(_ html: String, _ parts: String...) -> String? {
            for p in parts where !html.contains(p) { return "missing \(p)" }
            return nil
        }
        let p = WordSamples.p
        let docx = WordSamples.docx
        let w = WordSamples.w

        check("page size and margins come from the file") {
            let sect = "<w:sectPr><w:pgSz w:w=\"12240\" w:h=\"15840\"/><w:pgMar w:top=\"720\" w:right=\"1080\" w:bottom=\"720\" w:left=\"1080\" w:header=\"360\" w:footer=\"360\"/></w:sectPr>"
            let o = try convert(docx(p("Hello", "", "") + sect, [], ""))
            guard near(o.page.widthPt, 612), near(o.page.heightPt, 792), near(o.page.left, 54), near(o.page.top, 36) else { return "page \(o.page)" }
            // The page is laid out as wide as WebKit prints it: 612 - 2 × (54 - 36).
            return missing(o.html, "width:576pt", ".pj{padding:0 36pt 0 36pt", "Hello")
        }
        check("landscape swaps the sides") {
            let sect = "<w:sectPr><w:pgSz w:w=\"16838\" w:h=\"11906\" w:orient=\"landscape\"/><w:pgMar w:top=\"1440\" w:right=\"1440\" w:bottom=\"1440\" w:left=\"1440\"/></w:sectPr>"
            let o = try convert(docx(p("Wide", "", "") + sect, [], ""))
            return o.page.widthPt > o.page.heightPt ? nil : "not landscape"
        }
        check("a file without page setup uses the fallback paper") {
            var opt = WordOptions()
            opt.fallbackPage = .letter
            let o = try convert(docx(p("No section", "", ""), [], ""), opt)
            return near(o.page.widthPt, 612) ? nil : "width \(o.page.widthPt)"
        }
        check("text is escaped and scripts never reach the page") {
            let o = try convert(docx(p("&lt;script&gt;alert(1)&lt;/script&gt; &amp; more", "", ""), [], ""))
            if o.html.contains("<script") { return "script tag in the page" }
            return missing(o.html, "&lt;script&gt;", "default-src 'none'", "img-src printjet-doc: data:")
        }
        check("bold, italic, underline and colour") {
            let o = try convert(docx(p("Styled", "", "<w:b/><w:i/><w:u w:val=\"single\"/><w:color w:val=\"FF0000\"/><w:sz w:val=\"28\"/>"), [], ""))
            return missing(o.html, "font-weight:bold", "font-style:italic", "underline", "#ff0000", "font-size:14pt")
        }
        check("Calibri is drawn with its stand-in") {
            let o = try convert(docx(p("Body", "", "<w:rFonts w:ascii=\"Calibri\" w:hAnsi=\"Calibri\"/>"), [], ""))
            if !o.fonts.contains("PJOfficeSans-Regular.ttf") { return "font file not listed" }
            return missing(o.html, "@font-face{font-family:\"Calibri\"", "font-family:'Calibri',sans-serif",
                           "url(printjet-doc://doc/f/PJOfficeSans-Regular.ttf)")
        }
        check("tab stops are handed to the layout pass") {
            let ppr = "<w:tabs><w:tab w:val=\"right\" w:leader=\"dot\" w:pos=\"9000\"/></w:tabs>"
            let body = "<w:p><w:pPr>\(ppr)</w:pPr><w:r><w:t>Name</w:t></w:r><w:r><w:tab/><w:t>12</w:t></w:r></w:p>"
            let o = try convert(docx(body, [], ""))
            return missing(o.html, "data-tabs=\"450,right,dot\"", "<span class=\"t\"></span>")
        }
        check("tab stop values can't break out of their attribute") {
            let ppr = "<w:tabs><w:tab w:val=\"right&quot; onmouseover=&quot;x\" w:leader=\"dot&quot;&gt;&lt;b\" w:pos=\"9000\"/></w:tabs>"
            let body = "<w:p><w:pPr>\(ppr)</w:pPr><w:r><w:t>Name</w:t></w:r><w:r><w:tab/><w:t>12</w:t></w:r></w:p>"
            let o = try convert(docx(body, [], ""))
            if o.html.contains("onmouseover=") || o.html.contains("\"><b") { return "attribute broken out" }
            return missing(o.html, "data-tabs=\"450,rightonmouseoverx,dotb\"")
        }
        check("absurd shading percentages can't crash the converter") {
            // pct4000000000000000000 used to overflow Int when blended and stop the app.
            for (val, want) in [("pct4000000000000000000", "#ffffff"), ("pct-5", "#ffffff"),
                                ("pct2147483647", "#ff0000"), ("pct50", "#ff7f7f")] {
                let shd = "<w:shd w:val=\"\(val)\" w:color=\"FF0000\" w:fill=\"FFFFFF\"/>"
                let html = try convert(docx(p("Shaded", shd, shd), [], "")).html
                if !html.contains(want) { return "\(val): no \(want)" }
            }
            return nil
        }
        check("a page break splits the paragraph") {
            let body = "<w:p><w:r><w:t>One</w:t></w:r><w:r><w:br w:type=\"page\"/></w:r><w:r><w:t>Two</w:t></w:r></w:p>"
            let html = try convert(docx(body, [], "")).html
            guard let one = html.range(of: "One"), let two = html.range(of: "Two"), one.lowerBound < two.lowerBound else { return "order" }
            return missing(html, "break-before:page")
        }
        check("trailing blank paragraphs and breaks are dropped") {
            let body = p("Content", "", "") + p("", "", "") + p("", "", "") + "<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>" + p("", "", "")
            if try convert(docx(body, [], "")).html.contains("break-before:page") { return "tidy kept the break" }
            var raw = WordOptions()
            raw.tidy = false
            return try convert(docx(body, [], ""), raw).html.contains("break-before:page") ? nil : "untidy lost the break"
        }
        check("numbered lists count like Word") {
            let numbering = "<?xml version=\"1.0\"?><w:numbering \(w)>" +
                "<w:abstractNum w:abstractNumId=\"0\"><w:lvl w:ilvl=\"0\"><w:start w:val=\"1\"/><w:numFmt w:val=\"decimal\"/><w:lvlText w:val=\"%1.\"/><w:pPr><w:ind w:left=\"720\" w:hanging=\"360\"/></w:pPr></w:lvl>" +
                "<w:lvl w:ilvl=\"1\"><w:start w:val=\"1\"/><w:numFmt w:val=\"lowerLetter\"/><w:lvlText w:val=\"(%2)\"/></w:lvl></w:abstractNum>" +
                "<w:num w:numId=\"1\"><w:abstractNumId w:val=\"0\"/></w:num></w:numbering>"
            let rels = WordSamples.relationship("rIdN", "numbering", "numbering.xml")
            func item(_ t: String, _ lvl: Int) -> String { p(t, "<w:numPr><w:ilvl w:val=\"\(lvl)\"/><w:numId w:val=\"1\"/></w:numPr>", "") }
            let body = item("First", 0) + item("Sub one", 1) + item("Sub two", 1) + item("Second", 0) + item("Sub again", 1)
            let html = try convert(docx(body, [("word/numbering.xml", WordSamples.text(numbering))], rels)).html
            if let m = missing(html, ">1.</span>", ">(a)</span>", ">(b)</span>", ">2.</span>", "data-hang=\"36\"") { return m }
            let count = html.components(separatedBy: ">(a)</span>").count - 1
            return count == 2 ? nil : "(a) \(count) times"
        }
        check("tables keep their grid and merged cells") {
            let tbl = "<w:tbl><w:tblPr><w:tblW w:w=\"0\" w:type=\"auto\"/><w:tblBorders><w:top w:val=\"single\" w:sz=\"4\" w:color=\"000000\"/></w:tblBorders></w:tblPr>" +
                "<w:tblGrid><w:gridCol w:w=\"2000\"/><w:gridCol w:w=\"3000\"/></w:tblGrid>" +
                "<w:tr><w:tc><w:tcPr><w:gridSpan w:val=\"2\"/></w:tcPr>\(p("Merged", "", ""))</w:tc></w:tr>" +
                "<w:tr><w:tc><w:tcPr><w:vMerge w:val=\"restart\"/></w:tcPr>\(p("Down", "", ""))</w:tc><w:tc>\(p("A", "", ""))</w:tc></w:tr>" +
                "<w:tr><w:tc><w:tcPr><w:vMerge/></w:tcPr>\(p("", "", ""))</w:tc><w:tc>\(p("B", "", ""))</w:tc></w:tr></w:tbl>"
            let html = try convert(docx(tbl + p("", "", ""), [], "")).html
            return missing(html, "colspan=\"2\"", "rowspan=\"2\"", "<col style=\"width:100pt\">")
        }
        check("tables wider than the page are shrunk") {
            let cols = String(repeating: "<w:gridCol w:w=\"1600\"/>", count: 12)
            let cells = String(repeating: "<w:tc>\(p("Cell", "", ""))</w:tc>", count: 12)
            let tbl = "<w:tbl><w:tblPr><w:tblW w:w=\"19200\" w:type=\"dxa\"/></w:tblPr><w:tblGrid>\(cols)</w:tblGrid><w:tr>\(cells)</w:tr></w:tbl>"
            if let m = missing(try convert(docx(tbl + p("", "", ""), [], "")).html, "class=\"fit\" data-z=\"") { return m }
            var raw = WordOptions()
            raw.tidy = false
            return try convert(docx(tbl + p("", "", ""), [], ""), raw).html.contains("class=\"fit\"") ? "untidy shrank" : nil
        }
        check("a long table's plain label row repeats on every page") {
            func row(_ v: [String]) -> String { "<w:tr>" + v.map { "<w:tc>\(p($0, "", ""))</w:tc>" }.joined() + "</w:tr>" }
            let rows = row(["No.", "Name", "Amount"]) + (1...12).map { row(["\($0)", "Customer \($0)", "\($0).00"]) }.joined()
            let tbl = "<w:tbl><w:tblGrid><w:gridCol w:w=\"1000\"/><w:gridCol w:w=\"3000\"/><w:gridCol w:w=\"2000\"/></w:tblGrid>\(rows)</w:tbl>"
            let html = try convert(docx(tbl + p("", "", ""), [], "")).html
            guard let head = html.range(of: "<thead>"), let amount = html.range(of: "Amount"), let end = html.range(of: "</thead>"),
                  head.lowerBound < amount.lowerBound, amount.lowerBound < end.lowerBound else { return "no heading row" }
            let figures = row(["1", "2", "3"]) + (1...12).map { row(["\($0)", "x", "y"]) }.joined()
            return try convert(docx("<w:tbl>\(figures)</w:tbl>" + p("", "", ""), [], "")).html.contains("<thead>") ? "figures row repeated" : nil
        }
        check("older files hang tables out by the cell margin") {
            let tbl = "<w:tbl><w:tblGrid><w:gridCol w:w=\"2000\"/></w:tblGrid><w:tr><w:tc>\(p("A", "", ""))</w:tc></w:tr></w:tbl>"
            if !(try convert(docx(tbl + p("", "", ""), [], "")).html.contains("margin-left:-5.4pt")) { return "no shift" }
            let settings = "<?xml version=\"1.0\"?><w:settings \(w)><w:compat><w:compatSetting w:name=\"compatibilityMode\" w:uri=\"http://schemas.microsoft.com/office/word\" w:val=\"15\"/></w:compat></w:settings>"
            let rels = WordSamples.relationship("rIdS", "settings", "settings.xml")
            return try convert(docx(tbl + p("", "", ""), [("word/settings.xml", WordSamples.text(settings))], rels)).html.contains("margin-left:-5.4pt") ? "shifted in Word 2013 mode" : nil
        }
        check("header and footer become page furniture with page numbers") {
            let footer = "<?xml version=\"1.0\"?><w:ftr \(w)><w:p><w:pPr><w:jc w:val=\"center\"/></w:pPr><w:r><w:t xml:space=\"preserve\">Page </w:t></w:r>" +
                "<w:fldSimple w:instr=\" PAGE \"><w:r><w:t>1</w:t></w:r></w:fldSimple><w:r><w:t xml:space=\"preserve\"> of </w:t></w:r>" +
                "<w:fldSimple w:instr=\" NUMPAGES \"><w:r><w:t>1</w:t></w:r></w:fldSimple></w:p></w:ftr>"
            let rels = WordSamples.relationship("rIdF", "footer", "footer1.xml")
            let sect = "<w:sectPr><w:footerReference w:type=\"default\" r:id=\"rIdF\"/><w:pgSz w:w=\"11906\" w:h=\"16838\"/><w:pgMar w:top=\"1440\" w:right=\"1440\" w:bottom=\"1440\" w:left=\"1440\" w:footer=\"708\"/></w:sectPr>"
            let o = try convert(docx(p("Body", "", "") + sect, [("word/footer1.xml", WordSamples.text(footer))], rels))
            guard o.hasPageNumbers else { return "page numbers not seen" }
            guard let slot = o.furniture.footer["center"] else { return "no centre footer" }
            let text = slot.text(page: 3, pages: 7)
            return text == "Page 3 of 7" ? nil : "footer reads \(text)"
        }
        check("page numbers are added only when asked") {
            let plain = try convert(docx(p("Body", "", ""), [], ""))
            if !plain.furniture.isEmpty { return "furniture without asking" }
            var opt = WordOptions()
            opt.pageNumbers = true
            let numbered = try convert(docx(p("Body", "", ""), [], ""), opt)
            let text = numbered.furniture.footer["center"]?.text(page: 1, pages: 2)
            return text == "Page 1 of 2" ? nil : "footer reads \(text ?? "nothing")"
        }
        check("the demo's header splits at its tab stops") {
            let o = try convert(WordSamples.demo())
            let left = o.furniture.header["left"]?.text(page: 1, pages: 1)
            let right = o.furniture.header["right"]?.text(page: 1, pages: 1)
            guard left == "Greenfield School", right == "Term 2 notice" else { return "header \(left ?? "-") | \(right ?? "-")" }
            return o.furniture.footer["center"]?.text(page: 2, pages: 2) == "Page 2 of 2" ? nil : "footer"
        }
        check("hyperlinks keep only safe schemes") {
            let rels = WordSamples.relationship("rIdL", "hyperlink", "https://example.com/", external: true) +
                WordSamples.relationship("rIdJ", "hyperlink", "javascript:alert(1)", external: true)
            let body = "<w:p><w:hyperlink r:id=\"rIdL\"><w:r><w:t>Site</w:t></w:r></w:hyperlink><w:hyperlink r:id=\"rIdJ\"><w:r><w:t>Bad</w:t></w:r></w:hyperlink></w:p>"
            let html = try convert(docx(body, [], rels)).html
            if html.contains("javascript:") { return "javascript link kept" }
            return missing(html, "href=\"https://example.com/\"", "Bad")
        }
        check("right-to-left paragraphs") {
            missing(try convert(docx(p("سلام", "<w:bidi/>", "<w:rtl/>"), [], "")).html, "direction:rtl")
        }
        check("equations become MathML") {
            let m = "xmlns:m=\"http://schemas.openxmlformats.org/officeDocument/2006/math\""
            let body = "<w:p><m:oMath \(m)><m:f><m:num><m:r><m:t>a</m:t></m:r></m:num><m:den><m:r><m:t>2</m:t></m:r></m:den></m:f>" +
                "<m:sSup><m:e><m:r><m:t>x</m:t></m:r></m:e><m:sup><m:r><m:t>2</m:t></m:r></m:sup></m:sSup></m:oMath></w:p>"
            return missing(try convert(docx(body, [], "")).html, "<math><mrow><mfrac><mrow><mi>a</mi></mrow><mrow><mn>2</mn></mrow></mfrac>", "<msup>")
        }
        check("a picture is served from the package") {
            let rels = WordSamples.relationship("rIdP", "image", "media/image1.png")
            let body = WordSamples.inlinePicture("rIdP", widthEmu: 9_144_000, heightEmu: 4_572_000)
            let data = docx(body, [("word/media/image1.png", WordSamples.png)], rels)
            let pkg = try DocxPackage(data: data)
            defer { pkg.close() }
            let o = try DocxHtml(pkg, options: WordOptions()).convert()
            guard o.media.count == 1, let path = o.media.keys.first, o.media[path] == "word/media/image1.png" else { return "media \(o.media)" }
            if let m = missing(o.html, "src=\"printjet-doc://doc\(path)\"", "width:451.3pt") { return m }
            let r = WordServe.resource(for: URL(string: "printjet-doc://doc" + path), html: Data(), doc: o, pkg: pkg, font: { _ in nil })
            return r?.mime == "image/png" && r?.data == WordSamples.png ? nil : "not served"
        }
        check("a damaged picture is a 404, not a crash") {
            let rels = WordSamples.relationship("rIdP", "image", "media/image1.png")
            let body = WordSamples.inlinePicture("rIdP", widthEmu: 914_400, heightEmu: 914_400)
            // Marked as deflated, but the bytes are a PNG: inflating it fails.
            let data = patchMethod(docx(body, [("word/media/image1.png", WordSamples.png)], rels), entry: "word/media/image1.png", method: 8)
            let pkg = try DocxPackage(data: data)
            defer { pkg.close() }
            let o = try DocxHtml(pkg, options: WordOptions()).convert()
            guard let path = o.media.keys.first else { return "picture not listed" }
            let r = WordServe.resource(for: URL(string: "printjet-doc://doc" + path), html: Data(), doc: o, pkg: pkg, font: { _ in nil })
            return r == nil ? nil : "served damaged bytes"
        }
        check("an entry claiming to be huge is never inflated") {
            let data = patchSize(docx(p("Body", "", ""), [("word/media/big.png", WordSamples.png)], ""), entry: "word/media/big.png", size: 200 << 20)
            let pkg = try DocxPackage(data: data)
            defer { pkg.close() }
            return pkg.bytes("word/media/big.png") == nil ? nil : "read past the limit"
        }
        check("only the page's own files are served") {
            let o = try convert(docx(p("Body", "", "<w:rFonts w:ascii=\"Arial\" w:hAnsi=\"Arial\"/>"), [], ""))
            let html = Data(o.html.utf8)
            func serve(_ s: String) -> WordServe.Resource? {
                WordServe.resource(for: URL(string: s), html: html, doc: o, pkg: nil, font: { Data($0.utf8) })
            }
            if serve("printjet-doc://doc/doc.html")?.mime != "text/html" { return "page not served" }
            if serve("printjet-doc://doc/f/PJClassicSans-Regular.ttf") == nil { return "font not served" }
            if serve("printjet-doc://doc/f/PJOfficeSerif-Regular.ttf") != nil { return "unused font served" }
            if serve("printjet-doc://doc/f/../../etc/passwd") != nil { return "path escaped" }
            if serve("https://example.com/doc.html") != nil || serve("printjet-doc://other/doc.html") != nil { return "other origin served" }
            return serve("printjet-doc://doc/m/1.png") == nil ? nil : "unknown picture served"
        }
        check("not a zip is a clear error") {
            do {
                _ = try DocxPackage(data: Data("not a zip".utf8))
                return "opened"
            } catch {
                return nil
            }
        }
        check("a document with a DTD is refused") {
            let data = DocxWriter.zip([
                ("_rels/.rels", WordSamples.text("<?xml version=\"1.0\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"\(WordSamples.rel)officeDocument\" Target=\"word/document.xml\"/></Relationships>")),
                ("word/document.xml", WordSamples.text("<?xml version=\"1.0\"?><!DOCTYPE d [<!ENTITY a \"aaaaaaaaaa\"><!ENTITY b \"&a;&a;&a;&a;&a;&a;&a;&a;&a;&a;\">]><w:document \(w)><w:body><w:p><w:r><w:t>&b;</w:t></w:r></w:p></w:body></w:document>")),
            ])
            do {
                _ = try convert(data)
                return "converted"
            } catch let e as WordError {
                return e.message.contains("isn't a Word document") ? nil : e.message
            }
        }
        check("deeply nested XML is refused, not a crash") {
            let deep = String(repeating: "<w:sdt><w:sdtContent>", count: 400) + p("Deep", "", "") + String(repeating: "</w:sdtContent></w:sdt>", count: 400)
            do {
                _ = try convert(docx(deep, [], ""))
                return "converted"
            } catch is WordError {
                return nil
            }
        }
        check("the sanitizer repeats until nothing changes") {
            let tricky = "<scr<script></script>ipt>alert(1)</scr<script></script>ipt><p>Hi</p><im<script></script>g src=x onerror=alert(1)>"
            let clean = HtmlSanitizer.clean(tricky)
            if clean.lowercased().contains("<script") || clean.lowercased().contains("onerror") { return "left: \(clean)" }
            return clean.contains("Hi") ? nil : "text lost"
        }
        check("a web page saved as .doc keeps its text, not its scripts") {
            let o = WordSource.htmlDocument("<html><head><title>Notice</title><script>alert(1)</script></head><body onload=\"x()\"><p>Hello</p><img src=\"https://example.com/a.png\"><script>bad()</script></body></html>", page: .a4)
            if o.html.contains("<script") || o.html.contains("onload") || o.html.contains("<img") { return "unsafe: \(o.html)" }
            return o.title == "Notice" ? missing(o.html, "Hello", "default-src 'none'") : "title \(o.title ?? "-")"
        }
        check("numbers in CSS are rounded like Android's") {
            let cases: [(Double, String)] = [(451.29999999999995, "451.3"), (2, "2"), (0.125, "0.13"), (-0.5 / 100, "0"), (14, "14"), (1.005, "1"), (-5.4, "-5.4")]
            for (v, want) in cases where fmt(v) != want { return "fmt(\(v)) = \(fmt(v)), want \(want)" }
            return nil
        }
        check("Word files are recognised by what they hold") {
            let dir = FileManager.default.temporaryDirectory.appendingPathComponent("printjet-word-checks-\(UUID().uuidString)")
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            defer { try? FileManager.default.removeItem(at: dir) }
            func file(_ name: String, _ d: Data) throws -> URL {
                let u = dir.appendingPathComponent(name)
                try d.write(to: u)
                return u
            }
            let ole = Data([0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1]) + Data(count: 1000)
            let cases: [(String, Data, WordFile.Kind)] = [
                ("a.docx", docx(p("x", "", ""), [], ""), .docx),
                ("b.bin", DocxWriter.zip([("[Content_Types].xml", WordSamples.text("<Types><Override PartName=\"/x/main.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/></Types>")), ("x/main.xml", WordSamples.text("<w:document/>"))]), .docx),
                ("c.odt", DocxWriter.zip([("mimetype", WordSamples.text("application/vnd.oasis.opendocument.text")), ("content.xml", WordSamples.text("<x/>"))]), .odt),
                ("d.xlsx", DocxWriter.zip([("xl/workbook.xml", WordSamples.text("<workbook/>"))]), .other),
                ("e.doc", ole + "WordDocument".data(using: .utf16LittleEndian)! + Data(count: 200), .doc),
                ("f.docx", ole + "EncryptedPackage".data(using: .utf16LittleEndian)! + Data(count: 200), .encrypted),
                ("g.xls", ole + "Workbook".data(using: .utf16LittleEndian)! + Data(count: 200), .other),
                ("h.doc", WordSamples.text("{\\rtf1\\ansi Hello}"), .rtf),
                ("i.doc", Data([0xEF, 0xBB, 0xBF]) + WordSamples.text("\n<HTML><body>Hi</body></HTML>"), .html),
                ("j.doc", WordSamples.text("<!DOCTYPE html><html></html>"), .html),
                ("k.doc", WordSamples.text("%PDF-1.7\n"), .other),
                ("l.doc", Data([1, 2]), .other),
            ]
            for (name, data, want) in cases {
                let got = WordFile.sniff(try file(name, data))
                if got != want { return "\(name): \(got), want \(want)" }
            }
            if WordFile.sniff(dir.appendingPathComponent("missing")) != .other { return "missing file" }
            if !WordFile.claims(mime: "application/vnd.openxmlformats-officedocument.wordprocessingml.document", name: nil) { return "docx type" }
            if !WordFile.claims(mime: "application/msword; charset=binary", name: nil) { return "doc type" }
            if !WordFile.claims(mime: "application/octet-stream", name: "Question paper.DOCX") { return "name" }
            if WordFile.claims(mime: "image/jpeg", name: "photo.jpg") || WordFile.claims(mime: nil, name: nil) { return "claimed a photo" }
            for k in [WordFile.Kind.doc, .encrypted, .rtf, .odt, .other] where WordFile.refusal(k) == nil { return "\(k) not refused" }
            if WordFile.refusal(.docx) != nil || WordFile.refusal(.html) != nil { return "refused a readable file" }
            return WordFile.refusal(.doc)!.contains(".docx") ? nil : "doc refusal wording"
        }
        return out
    }

    /// Rewrites the compression method of [entry] in both its headers (to make a damaged file).
    static func patchMethod(_ zip: Data, entry: String, method: UInt16) -> Data {
        patch(zip, entry: entry) { d, local, central in
            d[local + 8] = UInt8(method & 0xFF)
            d[local + 9] = UInt8(method >> 8)
            d[central + 10] = UInt8(method & 0xFF)
            d[central + 11] = UInt8(method >> 8)
        }
    }

    /// Rewrites the uncompressed size of [entry] in both its headers.
    static func patchSize(_ zip: Data, entry: String, size: UInt32) -> Data {
        patch(zip, entry: entry) { d, local, central in
            for (i, b) in [UInt8(size & 0xFF), UInt8((size >> 8) & 0xFF), UInt8((size >> 16) & 0xFF), UInt8(size >> 24)].enumerated() {
                d[local + 22 + i] = b
                d[central + 24 + i] = b
            }
        }
    }

    private static func patch(_ zip: Data, entry: String, _ edit: (inout [UInt8], Int, Int) -> Void) -> Data {
        var d = [UInt8](zip)
        let name = [UInt8](entry.utf8)
        var local = -1
        var central = -1
        var i = 0
        while i + 46 < d.count {
            if d[i] == 0x50 && d[i + 1] == 0x4B && d[i + 2] == 3 && d[i + 3] == 4, local < 0 {
                let n = Int(d[i + 26]) | Int(d[i + 27]) << 8
                if i + 30 + n <= d.count, Array(d[(i + 30)..<(i + 30 + n)]) == name { local = i }
            }
            if d[i] == 0x50 && d[i + 1] == 0x4B && d[i + 2] == 1 && d[i + 3] == 2 {
                let n = Int(d[i + 28]) | Int(d[i + 29]) << 8
                if i + 46 + n <= d.count, Array(d[(i + 46)..<(i + 46 + n)]) == name { central = i }
            }
            i += 1
        }
        if local >= 0 && central >= 0 { edit(&d, local, central) }
        return Data(d)
    }
}
