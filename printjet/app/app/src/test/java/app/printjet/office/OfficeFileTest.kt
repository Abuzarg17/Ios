package app.printjet.office

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import app.printjet.word.LocalPage
import app.printjet.word.WordException
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The readers of Office and text files. The files in resources/office were made for this with
 * python-docx, openpyxl, python-pptx and LibreOffice.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OfficeFileTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val before = Locale.getDefault()

    @After
    fun tearDown() = Locale.setDefault(before)

    private fun bytes(name: String): ByteArray = javaClass.getResourceAsStream("/office/$name")!!.readBytes()
    private fun file(name: String, bytes: ByteArray = bytes(name)): File = folder.newFile().parentFile!!.resolve(name).apply { writeBytes(bytes) }
    private fun file(name: String, text: String) = file(name, text.toByteArray())
    private fun read(file: File) = whileMainRuns { OfficeFile.read(app, file) }
    private fun html(name: String, text: String) = read(file(name, text)).single().html

    /** What stands in the page, without its tags and styles. */
    private fun words(part: OfficePart) = part.html.substringAfter("<body").substringAfter('>').replace(Regex("<[^>]*>"), " ")
        .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace(Regex("\\s+"), " ").trim()

    private fun refused(file: File): String {
        assertThrows { read(file) }
        val out = folder.newFile().apply { writeText("before") }
        val said = assertThrows { whileMainRuns { OfficeFile.toPdf(app, file, out) } }
        assertEquals("a PDF that failed leaves the old file", "before", out.readText())
        assertFalse(File(out.path + ".part").exists())
        assertTrue(app.cacheDir.listFiles().orEmpty().none { it.name.startsWith("office-") })
        assertTrue(File(app.cacheDir, "office").list().orEmpty().isEmpty())
        return said
    }

    private fun assertThrows(block: () -> Unit): String {
        try {
            block()
        } catch (e: WordException) {
            return e.message!!
        }
        fail("It was read")
        throw AssertionError()
    }

    private class Pdf(val pages: Int, val width: Float, val text: String)

    private fun pdf(file: File, context: Context = app): Pdf {
        val out = folder.newFile()
        whileMainRuns { OfficeFile.toPdf(context, file, out) }
        return PDDocument.load(out).use { Pdf(it.numberOfPages, it.getPage(0).mediaBox.width, PDFTextStripper().getText(it).replace(Regex("\\s+"), " ")) }
    }

    private fun zip(vararg parts: Pair<String, String>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> parts.forEach { (name, text) -> z.putNextEntry(ZipEntry(name)); z.write(text.toByteArray()) } }
    }.toByteArray()

    private fun xlsx(sheet: String, more: String = "", styles: String = "<styleSheet/>") = zip(
        "_rels/.rels" to "<Relationships xmlns=\"$PACKAGE\"><Relationship Id=\"a\" Type=\"$OFFICE/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>",
        "xl/workbook.xml" to "$more<workbook xmlns:r=\"$OFFICE\"><sheets><sheet name=\"One\" sheetId=\"1\" r:id=\"s1\"/></sheets></workbook>",
        "xl/_rels/workbook.xml.rels" to "<Relationships xmlns=\"$PACKAGE\"><Relationship Id=\"s1\" Type=\"$OFFICE/worksheet\" Target=\"worksheets/sheet1.xml\"/><Relationship Id=\"s2\" Type=\"$OFFICE/styles\" Target=\"styles.xml\"/></Relationships>",
        "xl/styles.xml" to styles,
        "xl/worksheets/sheet1.xml" to "<worksheet>$sheet</worksheet>"
    )

    // ---- Word ----

    @Test
    fun aWordFileOpensWithItsTextPicturesAndTables() {
        for (name in listOf("report.docx", "report.doc", "report.rtf")) {
            val part = read(file(name)).single()
            val words = words(part)
            for (t in listOf("Quarterly report", "Sales grew in all regions", "Centred text — “quotes”, €5 and naïve café", "First point", "Merged across", "हिन्दी में एक वाक्य।")) assertTrue("$name: $t", t in words)
            assertEquals(name, OfficePart.Shape.WORD, part.shape)
            assertTrue("$name: bullet", "•" in words || "·" in words)
            assertTrue("$name: numbers", "1." in words && "3." in words)
            assertTrue("$name: bold", Regex("font-weight:(bold|700)[^>]*>all regions").containsMatchIn(part.html))
            assertTrue("$name: table", "<table" in part.html && "colspan" in part.html && "rowspan" in part.html)
            // The picture comes from the file or is written in the page, and nothing else is served.
            val local = LocalPage(app, part.page)
            val picture = Regex("src=\"(https://printjet.local/m/|data:image/)([^\"]+)").find(part.html)
            assertNotNull("$name: picture", picture)
            if (picture!!.groupValues[1].startsWith("https")) assertTrue(name, local.answer(android.net.Uri.parse(picture.groupValues[1] + picture.groupValues[2])).data.readBytes().size > 1000)
            else assertTrue(name, picture.groupValues[2].length > 1000)
            assertEquals(404, local.answer(android.net.Uri.parse("https://example.com/x.png")).statusCode)
            assertTrue(name, pdf(file(name)).let { it.width > 590 && "Quarterly report" in it.text })
        }
    }

    @Test
    fun aWordFileIsFittedToTheScreenOrOnItsPaper() {
        val page = read(file("report.docx")).single().page
        assertTrue("width=device-width" in page.html)
        val paper = OfficePages.flowing(page, onPaper = true)
        assertTrue("Letter is 816 pixels wide", "width=840" in paper.html)
        assertFalse("width=device-width" in paper.html)
        assertEquals("back as it was", page.html, OfficePages.flowing(paper, onPaper = false).html)
    }

    @Test
    fun aWebPageOrTextNamedDocOrXlsIsRead() {
        assertTrue("Hello" in html("a.doc", "<html><body><b>Hello</b></body></html>"))
        assertTrue("Cell" in html("a.xls", "<html><table><tr><td>Cell</td></tr></table></html>"))
        assertEquals(OfficePart.Shape.SHEET, read(file("b.xls", "a\tb\n1\t2")).single().shape)
    }

    @Test
    fun rtfWithCodePagesUnicodeAndDeepGroups() {
        val rtf = "{\\rtf1\\ansi\\ansicpg1252{\\fonttbl{\\f0 Arial;}{\\f1\\fcharset204 Arial;}}\\f0 caf\\'e9 \\u8364? {\\*\\secret hidden}{\\f1 \\'cf\\'f0\\'e8}\\par{\\b bold} plain\\par}"
        val words = words(read(file("a.rtf", rtf)).single())
        assertTrue(words, "café €" in words && "При" in words && "bold plain" in words)
        assertFalse("hidden" in words)
        assertTrue("damaged" in refused(file("deep.rtf", "{\\rtf1" + "{".repeat(200_000))))
    }

    // ---- Excel ----

    @Test
    fun aSpreadsheetHasATabForEverySheet() {
        for (name in listOf("sales.xlsx", "sales.xls")) {
            val parts = read(file(name))
            assertEquals(name, listOf("Sales", "Wide", "Empty", "Big"), parts.map { it.title })
            val words = words(parts[0])
            for (t in listOf("Sales overview 2026", "10/01/2026", "-3,703.50", "3.0%", "FALSE", "Customer number 7 Ltd")) assertTrue("$name: $t in $words", t in words)
            assertTrue(name, Regex("colspan=\"6\"[^>]*>Sales overview").containsMatchIn(parts[0].html))
            assertTrue("$name: red", Regex("color:#FF0000\"[^>]*>-3,703").containsMatchIn(parts[0].html))
            assertTrue("$name: link", "href=\"https://example.com/a?b=1&amp;c=2\"" in parts[0].html)
            assertEquals(name, "This sheet is empty.", words(parts[2]))
            assertFalse(name, parts.any { "secret" in it.html })
        }
    }

    @Test
    fun aSheetThatIsOneChartKeepsItsTab() {
        val parts = read(file("curve.xlsx", zip(
            "_rels/.rels" to "<Relationships xmlns=\"$PACKAGE\"><Relationship Id=\"a\" Type=\"$OFFICE/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>",
            "xl/workbook.xml" to "<workbook xmlns:r=\"$OFFICE\"><sheets><sheet name=\"Numbers\" sheetId=\"1\" r:id=\"s1\"/><sheet name=\"Curve\" sheetId=\"2\" r:id=\"s2\"/></sheets></workbook>",
            "xl/_rels/workbook.xml.rels" to "<Relationships xmlns=\"$PACKAGE\"><Relationship Id=\"s1\" Type=\"$OFFICE/worksheet\" Target=\"worksheets/sheet1.xml\"/>" +
                "<Relationship Id=\"s2\" Type=\"$OFFICE/chartsheet\" Target=\"chartsheets/sheet1.xml\"/></Relationships>",
            "xl/worksheets/sheet1.xml" to "<worksheet><sheetData><row r=\"1\"><c r=\"A1\"><v>7</v></c></row></sheetData></worksheet>",
            "xl/chartsheets/sheet1.xml" to "<chartsheet/>"
        )))
        assertEquals(listOf("Numbers", "Curve"), parts.map { it.title })
        assertEquals(listOf("Charts in sheets are left out."), parts[1].page.notes)
    }

    @Test
    fun longSheetsAreCutOnTheScreenAndWholeInThePdf() {
        val rows = (1..2600).joinToString("") { "<row r=\"$it\"><c r=\"A$it\"><v>$it</v></c></row>" }
        val book = file("long.xlsx", xlsx("<sheetData>$rows</sheetData>"))
        val part = read(book).single()
        assertTrue("Only the first 2,000 rows are shown." in part.html)
        assertTrue(">2000<" in part.html && ">2001<" !in part.html)
        val pdf = pdf(book)
        assertTrue("2001" in pdf.text && "2600" in pdf.text)
        val csv = file("long.csv", (1..2600).joinToString("\n") { "$it,x" })
        assertTrue("Only the first" in read(csv).single().html)
        assertTrue("2600" in pdf(csv).text)
    }

    @Test
    fun aWideSheetLiesAcrossThePaper() {
        val cells = (0 until 14).joinToString("") { "<c r=\"${columnName(it)}1\"><v>$it</v></c>" }
        assertTrue(pdf(file("wide.xlsx", xlsx("<sheetData><row r=\"1\">$cells</row></sheetData>"))).width > 700)
        assertTrue(pdf(file("slim.xlsx", xlsx("<sheetData><row r=\"1\"><c r=\"A1\"><v>1</v></c></row></sheetData>"))).width < 700)
    }

    @Test
    fun formulasShowTheirStoredResult() {
        val html = read(
            file(
                "f.xlsx", xlsx(
                    "<sheetData><row r=\"1\"><c r=\"A1\"><f>1+1</f><v>2</v></c><c r=\"B1\"><f>NOW()</f><v></v></c><c r=\"C1\" t=\"str\"><f>\"\"</f><v></v></c>" +
                        "<c r=\"D1\" t=\"inlineStr\"><is><t>A &lt;b&gt;</t></is></c><c r=\"E1\" t=\"e\"><v>#N/A</v></c></row></sheetData>"
                )
            )
        ).single().html
        assertTrue(">2<" in html && ">=NOW()<" in html && "1+1" !in html && ">A &lt;b&gt;<" in html && ">#N/A<" in html)
        assertFalse("=\"\"" in html.substringAfter("<tbody>").replace("class=\"", ""))
    }

    @Test
    fun longTextRunsOverEmptyCellsAlsoAfterTheLastColumn() {
        val text = "A note that is much longer than its own narrow column can hold"
        val sheet = "<cols><col min=\"1\" max=\"1\" width=\"8\" customWidth=\"1\"/></cols><sheetData><row r=\"1\"><c r=\"A1\" t=\"inlineStr\"><is><t>$text</t></is></c></row>" +
            "<row r=\"2\"><c r=\"A2\" t=\"inlineStr\"><is><t>$text</t></is></c><c r=\"B2\"><v>5</v></c></row></sheetData>"
        val html = read(file("run.xlsx", xlsx(sheet))).single().html
        assertTrue(Regex("colspan=\"[5-9]\"[^>]*>A note").containsMatchIn(html))
        assertTrue("where the next cell is full it goes on in a new line", Regex("class=\"[^\"]*w\">A note").containsMatchIn(html))
    }

    @Test
    fun csvWithAnySeparator() {
        for ((name, text) in listOf(
            "semi.csv" to "Name;Amount\r\n\"Müller; Söhne\";1.234,50\r\n", "comma.csv" to "Name,Amount\n\"Müller; Söhne\",\"1.234,50\"\n",
            "tab.tsv" to "Name\tAmount\nMüller; Söhne\t1.234,50\n", "told.csv" to "sep=|\nName|Amount\nMüller; Söhne|1.234,50\n"
        )) for (bytes in listOf(text.toByteArray(), text.toByteArray(charset("windows-1252")), "\uFEFF$text".toByteArray(Charsets.UTF_16LE))) {
            val html = read(file(name, bytes)).single().html
            assertTrue(name, Regex(">Müller; Söhne</td><td[^>]*>1\\.234,50</td>").containsMatchIn(html))
        }
        assertTrue(">He said \"hi\"<" in html("q.csv", "a,\"He said \"\"hi\"\"\"\n").replace("&quot;", "\""))
    }

    // ---- PowerPoint ----

    @Test
    fun slidesShowTextPicturesAndTables() {
        val part = read(file("deck.pptx")).single()
        val words = words(part)
        for (t in listOf("Project kickoff", "Agenda", "Finish the plan", "Turned", "Head 1", "Cell 3,2")) assertTrue(t, t in words)
        assertEquals(5, Regex("class=\"slide\"").findAll(part.html).count())
        assertTrue("rotate(20deg)" in part.html && "/m/" in part.html)
        assertEquals(listOf("Charts are left out."), part.page.notes)
        assertEquals("the slides' own size", 720f, pdf(file("deck.pptx")).width, 1f)
    }

    /** Else a turned shape at the edge is printed elsewhere, and one beside the slide makes every page of the PDF smaller. */
    @Test
    fun whatIsOnASlideIsHeldByIt() {
        for (name in listOf("deck.pptx", "shapes.ppt")) {
            val html = read(file(name)).single().html
            val slides = html.split("<section class=\"slide\"").drop(1)
            assertTrue(name, slides.isNotEmpty())
            for (s in slides) s.substringAfter('>').substringBefore('>').let { assertTrue("$name: $it", "overflow:hidden;contain:strict" in it) }
            assertFalse("$name: web engines before 87 don't know it", Regex("[;\"{]inset:").containsMatchIn(html))
        }
    }

    /** Older web engines round the box of a drawing to whole pixels and stretch the drawing with it: lines were gone, or many times too thick. */
    @Test
    fun drawingsStandInWholePixels() {
        for (name in listOf("deck.pptx", "basic.ppt", "shapes.ppt")) {
            val boxes = Regex("<svg width=\"([\\d.]+)pt\" height=\"([\\d.]+)pt\" viewBox=\"0 0 ([\\d.]+) ([\\d.]+)\"").findAll(read(file(name)).single().html).toList()
            assertTrue(name, boxes.isNotEmpty())
            for (box in boxes) {
                val (w, h, across, down) = box.destructured
                assertEquals("$name: not stretched", w to h, across to down)
                for (side in listOf(w, h)) assertTrue("$name: $side", side.toDouble() / 0.75 >= 1 && side.toDouble() / 0.75 % 1 == 0.0)
            }
        }
        // The lines of the table: as thick as the file says, in a box of one pixel that takes no room.
        assertTrue(Regex("<svg width=\"0\\.75pt\" height=\"39\\.75pt\"[^>]* style=\"margin:0 -0\\.75pt 0\\.29pt 0;\"><path d=\"M0 0L0 40\\.04\"[^>]*stroke-width=\"0\\.96\"").containsMatchIn(read(file("basic.ppt")).single().html))
    }

    // ---- text ----

    @Test
    fun textFilesInAnyEncoding() {
        for (bytes in listOf("Grüße".toByteArray(), "Grüße".toByteArray(charset("windows-1252")), "\uFEFFGrüße".toByteArray(Charsets.UTF_16BE), "\uFEFFGrüße".toByteArray())) assertEquals("Grüße", words(read(file("a.txt", bytes)).single()))
        assertEquals("a < b & c", words(read(file("a.txt", "a < b & c")).single()))
        assertEquals("a form feed starts a new page", 2, Regex("<div class=\"text\">").findAll(html("a.txt", "one\u000Ctwo")).count())
    }

    @Test
    fun xmlIsShownWithItsNesting() {
        val html = html("a.xml", "<?xml version=\"1.0\"?><a><b x=\"1\">t</b><c/></a>")
        assertTrue(html, Regex("&lt;a&gt;\\n {2}&lt;b x=(\"|&quot;)1(\"|&quot;)&gt;t&lt;/b&gt;\\n {2}&lt;c").containsMatchIn(html))
        assertTrue("not well-formed: as it is", "&lt;a&gt;&lt;b&gt;" in html("b.xml", "<a><b></a>"))
    }

    @Test
    fun aWebPageRunsAndLoadsNothing() {
        val html = html(
            "a.html", "<html><head><script>x()</script><meta http-equiv=\"refresh\" content=\"0;url=https://example.com\"><base href=\"https://example.com\"><link rel=\"stylesheet\" href=\"https://example.com/a.css\"></head>" +
                "<body onload=\"y()\"><h1>Hi</h1><iframe src=\"https://example.com\"></iframe></body></html>"
        )
        assertTrue("Hi" in html && html.indexOf("Content-Security-Policy") in 0..200)
        for (t in listOf("<script", "refresh", "<base", "<link", "<iframe")) assertFalse(t, t in html.lowercase())
    }

    @Test
    fun letterInTheUsaAndCanadaByTheSimCard() {
        val phone = shadowOf(app.getSystemService(TelephonyManager::class.java))
        val note = file("a.txt", "Hello")
        Locale.setDefault(Locale.UK)
        for ((country, width) in listOf("us" to 612f, "ca" to 612f, "in" to 595f, "de" to 595f)) {
            phone.setSimCountryIso(country)
            assertEquals(country, width, pdf(note).width, 1f)
            assertEquals("rtf, $country", width, pdf(file("a.rtf", "{\\rtf1 Hello\\par}")).width, 1f)
        }
        phone.setSimCountryIso("")
        phone.setNetworkCountryIso("us")
        assertEquals("no SIM card: the network", 612f, pdf(note).width, 1f)
        phone.setNetworkCountryIso("")
        assertEquals("neither: the phone's region", 595f, pdf(note).width, 1f)
    }

    @Test
    fun aDeviceThatCannotPhoneUsesItsRegion() {
        val tablet = object : ContextWrapper(app) {
            override fun getSystemService(name: String): Any? = if (name == Context.TELEPHONY_SERVICE) throw UnsupportedOperationException("no telephone") else super.getSystemService(name)
        }
        val note = file("a.txt", "Hello")
        for ((region, width) in listOf(Locale.UK to 595f, Locale.US to 612f)) {
            Locale.setDefault(region)
            assertEquals(region.country, width, pdf(note, tablet).width, 1f)
        }
    }

    // ---- what can't be read ----

    @Test
    fun damagedFilesAreRefusedWithASentence() {
        for (name in listOf("report.docx", "sales.xlsx", "deck.pptx", "report.doc", "sales.xls")) {
            val whole = bytes(name)
            assertTrue(name, "damaged" in refused(file(name, whole.copyOf(whole.size / 3))))
            // An .xls may well be a table of text.
            if (name != "sales.xls") refused(file(name, "just text")).let { assertTrue("$name: $it", "damaged" in it) }
            assertTrue(name, "empty" in refused(file(name, "")))
        }
        assertTrue("PDF" in refused(file("x.docx", "%PDF-1.4")))
        assertTrue("another kind" in refused(file("x.xlsx", zip("a.txt" to "a"))))
        assertTrue("no text" in refused(file("x.txt", ByteArray(500))))
    }

    @Test
    fun brokenBytesNeverCrash() {
        val random = java.util.Random(7)
        for (name in listOf("report.doc", "sales.xls", "report.rtf", "deck.pptx", "sales.xlsx")) repeat(40) { round ->
            val b = bytes(name)
            repeat(1 + round) { b[random.nextInt(b.size)] = random.nextInt(256).toByte() }
            try {
                assertNotNull(read(file(name, b)))
            } catch (_: WordException) {
                // A sentence is as good as an answer.
            }
        }
    }

    @Test
    fun lockedAndOldFilesSayWhatToDo() {
        val doc = bytes("report.doc")
        // The flag for a password in Word's file header.
        val head = (0 until doc.size step 512).first { doc[it] == 0xEC.toByte() && doc[it + 1] == 0xA5.toByte() }
        refused(file("locked.doc", doc.copyOf().also { it[head + 11] = (it[head + 11].toInt() or 1).toByte() })).let { assertTrue(it, "password" in it) }
        // The same container with PowerPoint's or a locked file's stream in it.
        fun named(name: String) = doc.copyOf().also { b ->
            val at = String(b, Charsets.ISO_8859_1).indexOf("WordDocument".toList().joinToString("\u0000"))
            b.fill(0, at, at + 64)
            name.toByteArray(Charsets.UTF_16LE).copyInto(b, at)
            b[at + 64] = (name.length * 2 + 2).toByte()
        }
        // PowerPoint's files open now; a Word file's insides under that name are no presentation.
        refused(file("deck.ppt", named("PowerPoint Document"))).let { assertTrue(it, "PowerPoint" in it) }
        refused(file("older.ppt", named("PP40"))).let { assertTrue(it, ".pptx" in it) }
        assertTrue("password" in refused(file("locked.xlsx", named("EncryptedPackage"))))
        assertTrue(listOf("DOCX", "doc", "rtf", "xls", "xlsx", "csv", "ppt", "pptx", "txt", "html", "xml").all(OfficeFile::canRead))
        assertFalse(listOf("pdf", "", "odt", "jpg").any(OfficeFile::canRead))
        // The viewer, which doesn't open files with these names, says it too.
        assertNull(OfficeFile.wayOut(file("shown.ppt", named("PowerPoint Document"))))
        assertTrue("LibreOffice" in OfficeFile.wayOut(file("letter.odt", zip("mimetype" to "x", "content.xml" to "<x/>")))!!)
        assertNull(OfficeFile.wayOut(file("a.xyz", "?")))
    }

    @Test
    fun outsideEntitiesAndEndlessNestingAreRefused() {
        val doctype = "<!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/hosts\">]>"
        assertTrue("damaged" in refused(file("dtd.xlsx", xlsx("<sheetData/>", more = doctype))))
        val deep = "<sheetData><row><c>" + "<x>".repeat(20_000) + "</x>".repeat(20_000) + "</c></row></sheetData>"
        assertTrue("damaged" in refused(file("deep.xlsx", xlsx(deep))))
        // A sheet's own entities are not looked up either.
        val sheet = zip(*listOf("_rels/.rels", "xl/workbook.xml", "xl/_rels/workbook.xml.rels", "xl/styles.xml").map { n -> n to unzip(xlsx(""), n) }.toTypedArray(),
            "xl/worksheets/sheet1.xml" to "$doctype<worksheet><sheetData><row><c t=\"inlineStr\"><is><t>&e;</t></is></c></row></sheetData></worksheet>")
        try {
            assertFalse("localhost" in read(file("entity.xlsx", sheet)).single().html)
        } catch (_: WordException) {
            // Refused is fine too.
        }
    }

    private fun unzip(zip: ByteArray, name: String): String = java.util.zip.ZipInputStream(zip.inputStream()).use { z ->
        generateSequence { z.nextEntry }.first { it.name == name }
        z.readBytes().decodeToString()
    }

    private companion object {
        const val PACKAGE = "http://schemas.openxmlformats.org/package/2006/relationships"
        const val OFFICE = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    }
}
