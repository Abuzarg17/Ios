package app.printjet.word

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DocxHtmlTest {
    @get:Rule val tmp = TemporaryFolder()

    private val w = "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\" " +
        "xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\""

    private fun docx(body: String, parts: Map<String, String> = emptyMap(), rels: String = ""): File {
        val f = tmp.newFile("t${System.nanoTime()}.docx")
        ZipOutputStream(f.outputStream()).use { z ->
            fun put(name: String, text: String) { z.putNextEntry(ZipEntry(name)); z.write(text.toByteArray()); z.closeEntry() }
            put("[Content_Types].xml", "<?xml version=\"1.0\"?><Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
                "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/></Types>")
            put("_rels/.rels", "<?xml version=\"1.0\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
                "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/></Relationships>")
            put("word/_rels/document.xml.rels", "<?xml version=\"1.0\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">$rels</Relationships>")
            put("word/document.xml", "<?xml version=\"1.0\"?><w:document $w><w:body>$body</w:body></w:document>")
            parts.forEach { (k, v) -> put(k, v) }
        }
        return f
    }

    private fun convert(f: File, options: WordOptions = WordOptions()) = DocxPackage(f).use { DocxHtml(it, options).convert() }

    private fun p(text: String, ppr: String = "", rpr: String = "") =
        "<w:p><w:pPr>$ppr</w:pPr><w:r><w:rPr>$rpr</w:rPr><w:t xml:space=\"preserve\">$text</w:t></w:r></w:p>"

    @Test fun pageSizeAndMarginsComeFromTheFile() {
        val sect = "<w:sectPr><w:pgSz w:w=\"12240\" w:h=\"15840\"/><w:pgMar w:top=\"720\" w:right=\"1080\" w:bottom=\"720\" w:left=\"1080\" w:header=\"360\" w:footer=\"360\"/></w:sectPr>"
        val out = convert(docx(p("Hello") + sect))
        assertEquals(612.0, out.page.widthPt, 0.01)
        assertEquals(792.0, out.page.heightPt, 0.01)
        assertEquals(54.0, out.page.left, 0.01)
        assertEquals(36.0, out.page.top, 0.01)
        assertTrue(out.html.contains("@page{size:612pt 792pt"))
        assertTrue(out.html.contains("Hello"))
    }

    @Test fun landscapeSwapsTheSides() {
        val sect = "<w:sectPr><w:pgSz w:w=\"16838\" w:h=\"11906\" w:orient=\"landscape\"/><w:pgMar w:top=\"1440\" w:right=\"1440\" w:bottom=\"1440\" w:left=\"1440\"/></w:sectPr>"
        val out = convert(docx(p("Wide") + sect))
        assertTrue(out.page.widthPt > out.page.heightPt)
    }

    @Test fun aFileWithoutPageSetupUsesTheFallbackPaper() {
        val out = convert(docx(p("No section")), WordOptions(fallbackPage = PageSetup.LETTER))
        assertEquals(612.0, out.page.widthPt, 0.01)
    }

    @Test fun textIsEscapedAndScriptsNeverReachThePage() {
        val out = convert(docx(p("&lt;script&gt;alert(1)&lt;/script&gt; &amp; more")))
        assertFalse(out.html.contains("<script"))
        assertTrue(out.html.contains("&lt;script&gt;"))
        assertTrue(out.html.contains("default-src 'none'"))
    }

    @Test fun boldItalicUnderlineAndColour() {
        val out = convert(docx(p("Styled", rpr = "<w:b/><w:i/><w:u w:val=\"single\"/><w:color w:val=\"FF0000\"/><w:sz w:val=\"28\"/>")))
        val html = out.html
        assertTrue(html, html.contains("font-weight:bold") || html.contains("font-weight:700"))
        assertTrue(html.contains("font-style:italic"))
        assertTrue(html.contains("underline"))
        assertTrue(html, html.contains("#FF0000", ignoreCase = true))
        assertTrue(html.contains("font-size:14pt"))
    }

    @Test fun calibriIsDrawnWithItsStandIn() {
        val out = convert(docx(p("Body", rpr = "<w:rFonts w:ascii=\"Calibri\" w:hAnsi=\"Calibri\"/>")))
        assertTrue(out.fonts.contains("PJOfficeSans-Regular.ttf"))
        assertTrue(out.html.contains("@font-face{font-family:\"Calibri\""))
        assertTrue(out.html, out.html.contains("font-family:'Calibri',sans-serif"))
    }

    @Test fun tabStopsAreHandedToTheLayoutPass() {
        val ppr = "<w:tabs><w:tab w:val=\"right\" w:leader=\"dot\" w:pos=\"9000\"/></w:tabs>"
        val body = "<w:p><w:pPr>$ppr</w:pPr><w:r><w:t>Name</w:t></w:r><w:r><w:tab/><w:t>12</w:t></w:r></w:p>"
        val out = convert(docx(body))
        assertTrue(out.html, out.html.contains("data-tabs=\"450,right,dot\""))
        assertTrue(out.html.contains("<span class=\"t\"></span>"))
    }

    @Test fun pageBreakSplitsTheParagraph() {
        val body = "<w:p><w:r><w:t>One</w:t></w:r><w:r><w:br w:type=\"page\"/></w:r><w:r><w:t>Two</w:t></w:r></w:p>"
        val html = convert(docx(body)).html
        assertTrue(html, html.contains("break-before:page"))
        assertTrue(html.indexOf("One") < html.indexOf("Two"))
    }

    @Test fun trailingBlankParagraphsAndBreaksAreDropped() {
        val body = p("Content") + p("") + p("") + "<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>" + p("")
        val tidy = convert(docx(body)).html
        assertFalse(tidy, tidy.contains("break-before:page"))
        val raw = convert(docx(body), WordOptions(tidy = false)).html
        assertTrue(raw.contains("break-before:page"))
    }

    @Test fun numberedListsCountLikeWord() {
        val numbering = "<?xml version=\"1.0\"?><w:numbering $w>" +
            "<w:abstractNum w:abstractNumId=\"0\"><w:lvl w:ilvl=\"0\"><w:start w:val=\"1\"/><w:numFmt w:val=\"decimal\"/><w:lvlText w:val=\"%1.\"/><w:pPr><w:ind w:left=\"720\" w:hanging=\"360\"/></w:pPr></w:lvl>" +
            "<w:lvl w:ilvl=\"1\"><w:start w:val=\"1\"/><w:numFmt w:val=\"lowerLetter\"/><w:lvlText w:val=\"(%2)\"/></w:lvl></w:abstractNum>" +
            "<w:num w:numId=\"1\"><w:abstractNumId w:val=\"0\"/></w:num></w:numbering>"
        val rels = "<Relationship Id=\"rIdN\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/numbering\" Target=\"numbering.xml\"/>"
        fun item(text: String, lvl: Int) = p(text, "<w:numPr><w:ilvl w:val=\"$lvl\"/><w:numId w:val=\"1\"/></w:numPr>")
        val body = item("First", 0) + item("Sub one", 1) + item("Sub two", 1) + item("Second", 0) + item("Sub again", 1)
        val html = convert(docx(body, mapOf("word/numbering.xml" to numbering), rels)).html
        assertTrue(html.contains(">1.</span>"))
        assertTrue(html.contains(">(a)</span>"))
        assertTrue(html.contains(">(b)</span>"))
        assertTrue(html.contains(">2.</span>"))
        // The sub-list starts again under the second item.
        assertEquals(2, Regex(">\\(a\\)</span>").findAll(html).count())
        assertTrue(html.contains("data-hang=\"36\""))
    }

    @Test fun tablesKeepTheirGridAndMergedCells() {
        val tbl = "<w:tbl><w:tblPr><w:tblW w:w=\"0\" w:type=\"auto\"/><w:tblBorders><w:top w:val=\"single\" w:sz=\"4\" w:color=\"000000\"/></w:tblBorders></w:tblPr>" +
            "<w:tblGrid><w:gridCol w:w=\"2000\"/><w:gridCol w:w=\"3000\"/></w:tblGrid>" +
            "<w:tr><w:tc><w:tcPr><w:gridSpan w:val=\"2\"/></w:tcPr>${p("Merged")}</w:tc></w:tr>" +
            "<w:tr><w:tc><w:tcPr><w:vMerge w:val=\"restart\"/></w:tcPr>${p("Down")}</w:tc><w:tc>${p("A")}</w:tc></w:tr>" +
            "<w:tr><w:tc><w:tcPr><w:vMerge/></w:tcPr>${p("")}</w:tc><w:tc>${p("B")}</w:tc></w:tr></w:tbl>"
        val html = convert(docx(tbl + p(""))).html
        assertTrue(html, html.contains("colspan=\"2\""))
        assertTrue(html, html.contains("rowspan=\"2\""))
        assertTrue(html.contains("<col style=\"width:100pt\">") || html.contains("width:100pt"))
    }

    @Test fun tablesWiderThanThePageAreShrunk() {
        val cols = (1..12).joinToString("") { "<w:gridCol w:w=\"1600\"/>" }
        val cells = (1..12).joinToString("") { "<w:tc>${p("Cell")}</w:tc>" }
        val tbl = "<w:tbl><w:tblPr><w:tblW w:w=\"19200\" w:type=\"dxa\"/></w:tblPr><w:tblGrid>$cols</w:tblGrid><w:tr>$cells</w:tr></w:tbl>"
        val html = convert(docx(tbl + p(""))).html
        assertTrue(html, html.contains("class=\"fit\" data-z=\""))
        assertFalse(convert(docx(tbl + p("")), WordOptions(tidy = false)).html.contains("class=\"fit\""))
    }

    @Test fun aLongTablesPlainLabelRowRepeatsOnEveryPage() {
        fun row(vararg v: String) = "<w:tr>" + v.joinToString("") { "<w:tc>${p(it)}</w:tc>" } + "</w:tr>"
        val rows = row("No.", "Name", "Amount") + (1..12).joinToString("") { row("$it", "Customer $it", "$it.00") }
        val tbl = "<w:tbl><w:tblGrid><w:gridCol w:w=\"1000\"/><w:gridCol w:w=\"3000\"/><w:gridCol w:w=\"2000\"/></w:tblGrid>$rows</w:tbl>"
        val html = convert(docx(tbl + p(""))).html
        assertTrue(html, html.contains("<thead><tr"))
        assertTrue(html.indexOf("<thead>") < html.indexOf("Amount") && html.indexOf("Amount") < html.indexOf("</thead>"))
        // A short table, or one whose first row holds figures, is left alone.
        val figures = row("1", "2", "3") + (1..12).joinToString("") { row("$it", "x", "y") }
        assertFalse(convert(docx("<w:tbl>$figures</w:tbl>" + p(""))).html.contains("<thead>"))
    }

    @Test fun olderFilesHangTablesOutByTheCellMargin() {
        val tbl = "<w:tbl><w:tblGrid><w:gridCol w:w=\"2000\"/></w:tblGrid><w:tr><w:tc>${p("A")}</w:tc></w:tr></w:tbl>"
        assertTrue(convert(docx(tbl + p(""))).html.contains("margin-left:-5.4pt"))
        val settings = "<?xml version=\"1.0\"?><w:settings $w><w:compat><w:compatSetting w:name=\"compatibilityMode\" w:uri=\"http://schemas.microsoft.com/office/word\" w:val=\"15\"/></w:compat></w:settings>"
        val rels = "<Relationship Id=\"rIdS\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/settings\" Target=\"settings.xml\"/>"
        assertFalse(convert(docx(tbl + p(""), mapOf("word/settings.xml" to settings), rels)).html.contains("margin-left:-5.4pt"))
    }

    @Test fun headerAndFooterBecomePageBoxesWithCounters() {
        val footer = "<?xml version=\"1.0\"?><w:ftr $w><w:p><w:pPr><w:jc w:val=\"center\"/></w:pPr><w:r><w:t xml:space=\"preserve\">Page </w:t></w:r>" +
            "<w:fldSimple w:instr=\" PAGE \"><w:r><w:t>1</w:t></w:r></w:fldSimple><w:r><w:t xml:space=\"preserve\"> of </w:t></w:r>" +
            "<w:fldSimple w:instr=\" NUMPAGES \"><w:r><w:t>1</w:t></w:r></w:fldSimple></w:p></w:ftr>"
        val rels = "<Relationship Id=\"rIdF\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/footer\" Target=\"footer1.xml\"/>"
        val sect = "<w:sectPr><w:footerReference w:type=\"default\" r:id=\"rIdF\"/><w:pgSz w:w=\"11906\" w:h=\"16838\"/><w:pgMar w:top=\"1440\" w:right=\"1440\" w:bottom=\"1440\" w:left=\"1440\" w:footer=\"708\"/></w:sectPr>"
        val out = convert(docx(p("Body") + sect, mapOf("word/footer1.xml" to footer), rels))
        assertTrue(out.hasPageNumbers)
        assertTrue(out.html, out.html.contains("@bottom-center"))
        assertTrue(out.html.contains("counter(page)"))
        assertTrue(out.html.contains("counter(pages)"))
    }

    @Test fun tabStopWordsFromTheFileCantBreakOutOfTheAttribute() {
        val ppr = "<w:tabs><w:tab w:val=\"right&quot;&gt;&lt;img src=x&gt;\" w:leader=\"&quot; onmouseover=&quot;x\" w:pos=\"9000\"/></w:tabs>"
        val body = "<w:p><w:pPr>$ppr</w:pPr><w:r><w:t>Name</w:t></w:r><w:r><w:tab/><w:t>12</w:t></w:r></w:p>"
        val html = convert(docx(body)).html
        assertFalse(html, html.contains("<img src=x"))
        assertFalse(html, html.contains("\" onmouseover="))
        assertTrue(html, html.contains("data-tabs=\"450,right&quot;&gt;&lt;img src=x&gt;,&quot; onmouseover=&quot;x\""))
    }

    @Test fun headerTextCantCloseTheStyleElement() {
        val header = "<?xml version=\"1.0\"?><w:hdr $w><w:p><w:r><w:t xml:space=\"preserve\">&lt;/style&gt;&lt;base href=\"https://evil.example/\"&gt;\\</w:t></w:r></w:p></w:hdr>"
        val rels = "<Relationship Id=\"rIdH\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/header\" Target=\"header1.xml\"/>"
        val sect = "<w:sectPr><w:headerReference w:type=\"default\" r:id=\"rIdH\"/><w:pgSz w:w=\"11906\" w:h=\"16838\"/><w:pgMar w:top=\"1440\" w:right=\"1440\" w:bottom=\"1440\" w:left=\"1440\" w:header=\"708\"/></w:sectPr>"
        val html = convert(docx(p("Body") + sect, mapOf("word/header1.xml" to header), rels)).html
        assertFalse(html, html.contains("<base"))
        assertEquals(html, 1, Regex("</style", RegexOption.IGNORE_CASE).findAll(html).count())
        assertTrue(html, html.contains("\\3c /style\\3e "))
    }

    @Test fun cssStringsEscapeQuotesBackslashesAndControls() {
        assertEquals("\"a\\\"b\\\\c\\A d\\3c \\9 e\"", DocxHtml.cssString("a\"b\\c\nd<\te"))
    }

    @Test fun pageNumbersAreAddedOnlyWhenAsked() {
        assertFalse(convert(docx(p("Body"))).html.contains("counter(page)"))
        assertTrue(convert(docx(p("Body")), WordOptions(pageNumbers = true)).html.contains("counter(page)"))
    }

    @Test fun hyperlinksKeepOnlySafeSchemes() {
        val rels = "<Relationship Id=\"rIdL\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/hyperlink\" Target=\"https://example.com/\" TargetMode=\"External\"/>" +
            "<Relationship Id=\"rIdJ\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/hyperlink\" Target=\"javascript:alert(1)\" TargetMode=\"External\"/>"
        val body = "<w:p><w:hyperlink r:id=\"rIdL\"><w:r><w:t>Site</w:t></w:r></w:hyperlink><w:hyperlink r:id=\"rIdJ\"><w:r><w:t>Bad</w:t></w:r></w:hyperlink></w:p>"
        val html = convert(docx(body, rels = rels)).html
        assertTrue(html.contains("href=\"https://example.com/\""))
        assertFalse(html.contains("javascript:"))
        assertTrue(html.contains("Bad"))
    }

    @Test fun rightToLeftParagraphs() {
        val html = convert(docx(p("سلام", "<w:bidi/>", "<w:rtl/>"))).html
        assertTrue(html, html.contains("direction:rtl"))
    }

    @Test fun equationsBecomeMathMl() {
        val m = "xmlns:m=\"http://schemas.openxmlformats.org/officeDocument/2006/math\""
        val body = "<w:p><m:oMath $m><m:f><m:num><m:r><m:t>a</m:t></m:r></m:num><m:den><m:r><m:t>2</m:t></m:r></m:den></m:f>" +
            "<m:sSup><m:e><m:r><m:t>x</m:t></m:r></m:e><m:sup><m:r><m:t>2</m:t></m:r></m:sup></m:sSup></m:oMath></w:p>"
        val html = convert(docx(body)).html
        assertTrue(html, html.contains("<math><mrow><mfrac><mrow><mi>a</mi></mrow><mrow><mn>2</mn></mrow></mfrac>"))
        assertTrue(html.contains("<msup>"))
    }

    @Test fun pictureIsServedFromThePackage() {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
        val f = tmp.newFile("pic.docx")
        val rels = "<Relationship Id=\"rIdP\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/image\" Target=\"media/image1.png\"/>"
        val drawing = "<w:p><w:r><w:drawing><wp:inline xmlns:wp=\"http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing\">" +
            "<wp:extent cx=\"9144000\" cy=\"4572000\"/><a:graphic xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\"><a:graphicData uri=\"http://schemas.openxmlformats.org/drawingml/2006/picture\">" +
            "<pic:pic xmlns:pic=\"http://schemas.openxmlformats.org/drawingml/2006/picture\"><pic:blipFill><a:blip r:embed=\"rIdP\"/></pic:blipFill></pic:pic>" +
            "</a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>"
        docx(drawing, rels = rels).copyTo(f, overwrite = true)
        ZipOutputStream(tmp.newFile("pic2.docx").outputStream()).use { z ->
            java.util.zip.ZipFile(f).use { src ->
                src.entries().asSequence().forEach { e -> z.putNextEntry(ZipEntry(e.name)); src.getInputStream(e).copyTo(z); z.closeEntry() }
            }
            z.putNextEntry(ZipEntry("word/media/image1.png")); z.write(png); z.closeEntry()
        }
        val out = convert(File(tmp.root, "pic2.docx"))
        val path = out.media.keys.single()
        assertEquals("word/media/image1.png", out.media[path])
        assertTrue(out.html.contains("src=\"https://printjet.local$path\""))
        // 10 in wide, scaled down to the 6.27 in text column of an A4 page with 1 in margins.
        assertTrue(out.html, out.html.contains("width:451.3pt") || out.html.contains("max-width"))
    }

    private val office = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private val drawingMl = "http://schemas.openxmlformats.org/drawingml/2006"
    private val imageRel = "<Relationship Id=\"rIdP\" Type=\"$office/image\" Target=\"media/image1.png\"/>"
    private val image = mapOf("word/media/image1.png" to "x")

    /** A run with a picture [cx] x [cy] EMU large; [crop] and [look] are what the picture itself says. */
    private fun picture(cx: Int, cy: Int, crop: String = "", look: String = "") =
        "<w:r><w:drawing><wp:inline xmlns:wp=\"$drawingMl/wordprocessingDrawing\"><wp:extent cx=\"$cx\" cy=\"$cy\"/>" +
            "<a:graphic xmlns:a=\"$drawingMl/main\"><a:graphicData uri=\"$drawingMl/picture\"><pic:pic xmlns:pic=\"$drawingMl/picture\">" +
            "<pic:blipFill><a:blip r:embed=\"rIdP\"/>$crop</pic:blipFill>$look</pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r>"

    @Test fun aCroppedPictureShowsItsPart() {
        val html = convert(docx("<w:p>${picture(1270000, 635000, crop = "<a:srcRect l=\"25000\" r=\"25000\"/>")}</w:p>", image, imageRel)).html
        assertTrue(html, "width:100pt;height:50pt;aspect-ratio:100/50;overflow:hidden;" in html)
        assertTrue(html, "width:200%;height:100%;margin:0% 0 0 -50%" in html)
    }

    @Test fun aTurnedPictureTakesTheRoomItNeeds() {
        val html = convert(docx("<w:p>${picture(1270000, 635000, look = "<pic:spPr><a:xfrm rot=\"5400000\"/></pic:spPr>")}</w:p>", image, imageRel)).html
        assertTrue(html, "width:50pt;height:100pt;aspect-ratio:50/100;position:relative;" in html)
        assertTrue(html, "rotate(90deg)" in html)
    }

    /** An A4 page with [content] as its header of the kind [type]. */
    private fun withHeader(content: String, type: String = "default", more: String = ""): WordHtml = convert(docx(
        p("Body") + "<w:sectPr><w:headerReference w:type=\"$type\" r:id=\"rIdH\"/><w:pgSz w:w=\"11906\" w:h=\"16838\"/>" +
            "<w:pgMar w:top=\"1440\" w:right=\"1440\" w:bottom=\"1440\" w:left=\"1440\" w:header=\"720\" w:footer=\"720\"/>$more</w:sectPr>",
        image + mapOf(
            "word/header1.xml" to "<w:hdr $w>$content</w:hdr>",
            "word/_rels/header1.xml.rels" to "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">$imageRel</Relationships>"
        ),
        "<Relationship Id=\"rIdH\" Type=\"$office/header\" Target=\"header1.xml\"/>"
    ))

    @Test fun aHighHeaderPushesTheTextDown() {
        val logo = "<w:p>${picture(1270000, 1270000)}</w:p>"
        assertEquals(139.0, withHeader(logo).page.top, 0.01)
        val first = withHeader(logo, "first", "<w:titlePg/>")
        assertEquals("the other pages have none", 72.0, first.page.top, 0.01)
        assertTrue(first.html, "@page:first{margin-top:139pt;" in first.html)
    }

    @Test fun whiteLettersOfAHeadersBarAreNotLost() {
        // Reports put a table into the first cell of another, white on a dark bar.
        fun table(cells: String) = "<w:tbl><w:tr>$cells</w:tr></w:tbl>"
        val title = "<w:tc><w:tcPr><w:shd w:val=\"clear\" w:fill=\"000066\"/></w:tcPr>${p("Report", "<w:jc w:val=\"center\"/>", "<w:color w:val=\"FFFFFF\"/>")}</w:tc>"
        val html = withHeader(table("<w:tc>${table(title)}<w:p/></w:tc><w:tc><w:p/></w:tc>")).html
        val box = Regex("@top-center\\{[^}]*").find(html)?.value.orEmpty()
        assertTrue(html, "\"Report\"" in box && "color:#000000;" in box)
    }

    @Test fun aLineUnderAHeaderCrossesThePage() {
        val html = withHeader(p("Letterhead", "<w:pBdr><w:bottom w:val=\"single\" w:sz=\"6\" w:space=\"1\" w:color=\"C00000\"/></w:pBdr>", "<w:sz w:val=\"20\"/>")).html
        assertTrue(html, "linear-gradient(#c00000,#c00000) no-repeat left 36pt top 48.5pt/calc(100% - 72pt) 0.75pt" in html)
    }

    @Test fun wordsHorizontalLineRunsAcross() {
        val line = "<w:p><w:r><w:pict><v:rect xmlns:v=\"urn:schemas-microsoft-com:vml\" xmlns:o=\"urn:schemas-microsoft-com:office:office\" " +
            "style=\"width:0;height:1.5pt\" o:hralign=\"center\" o:hr=\"t\" fillcolor=\"#a0a0a0\" stroked=\"f\"/></w:pict></w:r></w:p>"
        val html = convert(docx(line + p("After"))).html
        assertTrue(html, "width:100%;height:1.5pt;background:#a0a0a0;" in html)
    }

    @Test fun neighboursWithTheSameLinesStandInOneBox() {
        val lines = "<w:pBdr>" + listOf("top", "left", "bottom", "right").joinToString("") { "<w:$it w:val=\"single\" w:sz=\"4\" w:space=\"1\" w:color=\"auto\"/>" } + "</w:pBdr>"
        val html = convert(docx(p("One", lines) + p("Two", lines) + p("After"))).html.substringAfter("<body")
        assertEquals(html, listOf(1, 1, 2), listOf("top", "bottom", "left").map { Regex("border-$it:").findAll(html).count() })
    }

    @Test fun aPatternWithoutColoursIsGrey() {
        val html = convert(docx(p("Shaded", "<w:shd w:val=\"pct10\" w:color=\"auto\" w:fill=\"auto\"/>"))).html
        assertTrue(html, "background-color:#e5e5e5" in html)
    }

    @Test fun aReadingStandsAboveItsWord() {
        fun run(text: String) = "<w:r><w:t>$text</w:t></w:r>"
        val html = convert(docx("<w:p><w:r><w:ruby><w:rt>${run("kanji")}</w:rt><w:rubyBase>${run("\u6F22\u5B57")}</w:rubyBase></w:ruby></w:r></w:p>")).html
        assertTrue(html, "<ruby>\u6F22\u5B57<rt>kanji</rt></ruby>" in html)
    }

    @Test fun columnsWithoutAWidthAskTheirCells() {
        fun cell(text: String, w: Int) = "<w:tc><w:tcPr><w:tcW w:w=\"$w\" w:type=\"dxa\"/></w:tcPr>${p(text)}</w:tc>"
        val table = "<w:tbl><w:tblPr><w:tblW w:w=\"0\" w:type=\"auto\"/></w:tblPr><w:tblGrid><w:gridCol/><w:gridCol w:w=\"3000\"/></w:tblGrid><w:tr>${cell("A", 2000)}${cell("B", 3000)}</w:tr></w:tbl>"
        val html = convert(docx(table + p("After"))).html
        assertTrue(html, "<col style=\"width:100pt\"><col style=\"width:150pt\">" in html)
    }

    /** A paragraph with "Text" and a text box, 100 by 50 points large, that stands by [place]. */
    private fun textBox(place: String, wrap: String = "<wp:wrapNone/>"): String {
        val shape = "http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
        return "<w:p><w:r><w:drawing><wp:anchor xmlns:wp=\"$drawingMl/wordprocessingDrawing\" behindDoc=\"0\">$place" +
            "<wp:extent cx=\"1270000\" cy=\"635000\"/>$wrap<a:graphic xmlns:a=\"$drawingMl/main\"><a:graphicData uri=\"$shape\"><wps:wsp xmlns:wps=\"$shape\">" +
            "<wps:spPr><a:prstGeom prst=\"rect\"/></wps:spPr><wps:txbx><w:txbxContent>${p("Boxed")}</w:txbxContent></wps:txbx><wps:bodyPr/></wps:wsp>" +
            "</a:graphicData></a:graphic></wp:anchor></w:drawing></w:r><w:r><w:t>Text</w:t></w:r></w:p>"
    }

    @Test fun aFreeTextBoxStandsAtItsPlace() {
        val page = convert(docx(textBox(
            "<wp:positionH relativeFrom=\"column\"><wp:posOffset>1270000</wp:posOffset></wp:positionH><wp:positionV relativeFrom=\"paragraph\"><wp:posOffset>254000</wp:posOffset></wp:positionV>"
        )))
        assertTrue(page.html, "<span class=\"at in\"><span style=\"left:100pt;top:20pt;\">" in page.html)
        assertTrue(page.html, "Boxed" in page.html)
        assertTrue("layout.js holds it to its paragraph and to the paper", page.needsLayout)
    }

    /** Older web engines round the box of a drawing to whole pixels and stretch the drawing with it, and don't know "align-content" for text. */
    @Test fun linesAndTextAtTheBottomOfABoxInOlderWebEngines() {
        val free = "<wp:positionH relativeFrom=\"column\"><wp:posOffset>0</wp:posOffset></wp:positionH><wp:positionV relativeFrom=\"paragraph\"><wp:posOffset>254000</wp:posOffset></wp:positionV>"
        val line = textBox(free).replace("cy=\"635000\"", "cy=\"0\"").replace("<a:prstGeom prst=\"rect\"/>", "<a:prstGeom prst=\"line\"/><a:ln w=\"19050\"><a:solidFill><a:srgbClr val=\"C00000\"/></a:solidFill></a:ln>")
            .replace(Regex("<wps:txbx>.*</wps:txbx>"), "")
        val html = convert(docx(line)).html
        assertTrue(html, "<svg width=\"99.75pt\" height=\"0.75pt\" viewBox=\"0 0 99.75 0.75\" preserveAspectRatio=\"none\" style=\"margin:0 0.25pt -0.75pt 0;" in html)
        assertTrue(html, "<path d=\"M0 0L100 0\" fill=\"none\" stroke=\"#C00000\" stroke-width=\"1.5\"/>" in html)

        val low = convert(docx(textBox(free).replace("<wps:bodyPr/>", "<wps:bodyPr anchor=\"b\"/>"))).html
        assertTrue(low, "display:inline-flex;flex-direction:column;justify-content:flex-end;" in low)
        assertTrue(low, Regex("<span class=\"tb\"[^>]*><span style=\"display:block\"><span class=\"bp[^>]*>.*Boxed").containsMatchIn(low))
        assertFalse(low, "align-content" in low)
    }

    @Test fun aColumnOfTextInAWideMarginIsPrintedThere() {
        // As in Word's own templates for CVs: placed in percent of the page, and in points for older programs.
        val across = "<mc:AlternateContent xmlns:mc=\"http://schemas.openxmlformats.org/markup-compatibility/2006\">" +
            "<mc:Choice Requires=\"wp14\"><wp:positionH relativeFrom=\"page\"><wp14:pctPosHOffset xmlns:wp14=\"http://schemas.microsoft.com/office/word/2010/wordprocessingDrawing\">5900</wp14:pctPosHOffset></wp:positionH></mc:Choice>" +
            "<mc:Fallback><wp:positionH relativeFrom=\"page\"><wp:posOffset>508000</wp:posOffset></wp:positionH></mc:Fallback></mc:AlternateContent>"
        val page = convert(docx(
            textBox("$across<wp:positionV relativeFrom=\"margin\"><wp:align>top</wp:align></wp:positionV>", "<wp:wrapSquare wrapText=\"bothSides\"/>") +
                "<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/><w:pgMar w:top=\"1440\" w:right=\"1440\" w:bottom=\"1440\" w:left=\"4000\" w:header=\"720\" w:footer=\"720\"/></w:sectPr>"
        ))
        // 40 points from the paper's edge, and so 160 from the text, which it leaves alone.
        assertTrue(page.html, "<span class=\"at in\"><span style=\"left:-160pt;top:0pt;\">" in page.html)
        assertEquals(40.0, page.page.printLeft, 0.01)
        assertTrue(page.html, "padding:0 36pt 0 160pt;" in page.html)
    }

    @Test fun gothicFontsHaveNoSerifs() {
        assertEquals("'Century Gothic',sans-serif", WordFonts.css("Century Gothic"))
        assertEquals("'Century',serif", WordFonts.css("Century"))
    }

    @Test fun notAZipIsAClearError() {
        val f = tmp.newFile("bad.docx").apply { writeText("not a zip") }
        val e = runCatching { convert(f) }.exceptionOrNull()
        assertNotNull(e)
    }

    /** Converts every Word file in $PJ_WORD_CORPUS to HTML next to it (for looking at in Chromium). */
    @Test fun dumpCorpus() {
        val dir = System.getenv("PJ_WORD_CORPUS")?.let(::File) ?: return
        val out = File(dir, "html").apply { mkdirs() }
        dir.listFiles { f -> f.name.endsWith(".docx") }!!.sorted().forEach { f ->
            val res = runCatching { convert(f, WordOptions(pageNumbers = System.getenv("PJ_WORD_PAGENUM") == "1")) }
            res.onSuccess { h ->
                File(out, f.nameWithoutExtension + ".html").writeText(h.html)
                File(out, f.nameWithoutExtension + ".json").writeText(
                    "{\"media\":{" + h.media.entries.joinToString(",") { "\"${it.key}\":\"${it.value}\"" } + "}," +
                        "\"page\":[${h.page.widthPt},${h.page.heightPt},${h.page.top},${h.page.right},${h.page.bottom},${h.page.left}]," +
                        "\"notes\":[" + h.notes.joinToString(",") { "\"" + it.replace("\"", "'") + "\"" } + "]}"
                )
            }.onFailure { e -> File(out, f.nameWithoutExtension + ".error.txt").writeText(e.stackTraceToString()) }
        }
    }
}
