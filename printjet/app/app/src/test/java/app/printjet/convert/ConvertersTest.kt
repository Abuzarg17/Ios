package app.printjet.convert

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.core.app.ApplicationProvider
import app.printjet.ai.Claude
import app.printjet.ai.FakeClaude
import app.printjet.docscan.TextReader
import app.printjet.files.Doc
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.office.OfficeFile
import app.printjet.pdftools.LockedPdfException
import app.printjet.pdftools.PdfTools
import app.printjet.scan.PageText
import app.printjet.scan.PdfWriter
import app.printjet.scan.JpegInfo
import app.printjet.scan.TextLine
import app.printjet.text.DocText
import app.printjet.text.LittleTextTest
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import java.io.File
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Every conversion, from made-up files to the parts of what comes out. With $KEEP set, the results stay there for other programs to open. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ConvertersTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val ai = FakeClaude.Rule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val out by lazy { tmp.newFolder("out") }
    private var read = 0

    /** What the reader finds on each picture, one after the other. */
    private var found = mutableListOf(listOf("Ann & Bo", "Line two"))

    @Before
    fun setUp() {
        PdfTools.init(app)
        DocText.reader = TextReader { picture, _ ->
            read++
            val lines = if (found.size > 1) found.removeAt(0) else found[0]
            if (lines.isEmpty()) error("not there yet")
            PageText(picture.width, picture.height, lines.mapIndexed { i, l -> TextLine(l, 20f, 20f + 40 * i, 20f + 12 * l.length, 44f + 40 * i) })
        }
        Converters.office = { _, from, to -> Samples.pdf(to, { at(60f, 80f, "From ${from.name}") }, { at(60f, 80f, "Second") }) }
    }

    @After
    fun after() {
        DocText.reader = TextReader.MlKit
        Converters.office = OfficeFile::toPdf
    }

    private fun convert(file: File, to: Format, name: String = "Report") = convert(listOf(file), to, name)
    private fun convert(files: List<File>, to: Format, name: String = "Report", ai: Boolean = false): List<File> = runBlocking {
        Converters.convert(app, files, to, out, name, ai).onEach { f -> System.getenv("KEEP")?.let { f.copyTo(File(File(it).apply { mkdirs() }, "${from()}-${f.name}"), overwrite = true) } }
    }

    private fun from() = Thread.currentThread().stackTrace.first { s -> s.className == javaClass.name && s.methodName !in setOf("from", "convert", "invokeSuspend", "getStackTrace") && !s.methodName.contains("$") }.methodName

    private fun part(file: File, name: String): String = ZipFile(file).use { z ->
        z.entries().asSequence().filter { it.name.endsWith(".xml") || it.name.endsWith(".rels") }.forEach { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(z.getInputStream(it)) }
        String(z.getInputStream(z.getEntry(name)).readBytes())
    }

    private fun report() = Samples.report(File(tmp.root, "in.pdf"))
    private fun scan(vararg pages: File) = File(tmp.root, "scan.pdf").also { f ->
        f.outputStream().use { o -> PdfWriter(o).use { w -> pages.forEach { p -> w.addPage(595f, 842f, PdfWriter.Image.Jpeg(p, JpegInfo.read(p)!!)) }; w.finish() } }
    }

    /** A PDF with empty pages of these widths and heights, in points. */
    private fun pages(vararg sizes: Pair<Float, Float>) = File(tmp.root, "pages.pdf").also { f ->
        PDDocument().use { d -> sizes.forEach { (w, h) -> d.addPage(PDPage(PDRectangle(w, h))) }; d.save(f) }
    }

    private fun picture(name: String = "photo.jpg", width: Int = 600, height: Int = 800) = Samples.picture(File(tmp.root, name), width, height, "Ann & Bo", "Line two")

    @Test
    fun onlyWhatIsPossibleIsOffered() {
        // The screen shows them in this order.
        assertEquals(listOf(Format.TEXT, Format.WORD, Format.EXCEL, Format.SLIDES, Format.JPG), Converters.formats("pdf"))
        assertEquals(listOf(Format.WORD, Format.EXCEL, Format.TEXT, Format.SLIDES, Format.PDF), Converters.formats("JPG"))
        for (e in listOf("doc", "docx", "xls", "xlsx", "ppt", "pptx")) assertEquals(e, listOf(Format.PDF, Format.JPG), Converters.formats(e))
        for (e in listOf("txt", "rtf")) assertEquals(e, listOf(Format.PDF), Converters.formats(e))
        for (e in listOf("csv", "html", "xml", "zip", "mp3", "mp4", "", "bin")) assertEquals(e, emptyList<Format>(), Converters.formats(e))
        assertEquals(emptyList<Format>(), Converters.formats(Kind.EXCEL, "CSV"))
        assertEquals(listOf(Format.PDF, Format.JPG), Converters.formats(Kind.EXCEL))
        assertEquals(setOf(Kind.PDF, Kind.WORD, Kind.EXCEL, Kind.SLIDES), Converters.sources(Format.JPG))
        assertEquals(setOf(Kind.PDF, Kind.PICTURE), Converters.sources(Format.WORD))
        assertEquals(setOf(Kind.PICTURE, Kind.WORD, Kind.EXCEL, Kind.SLIDES, Kind.TEXT), Converters.sources(Format.PDF))
    }

    @Test
    fun severalOnlyWhenAllAreScansOrPictures() {
        fun doc(extension: String, scanned: Boolean = false) = Doc("$extension$scanned", "a", extension, 1, 1, 1, scanned = scanned)
        assertEquals(setOf(Format.PDF, Format.WORD, Format.EXCEL, Format.TEXT, Format.SLIDES), Converters.formats(listOf(doc("pdf", true), doc("jpg"))).toSet())
        assertEquals(emptyList<Format>(), Converters.formats(listOf(doc("pdf", true), doc("pdf"))))
        assertEquals(emptyList<Format>(), Converters.formats(listOf(doc("docx"), doc("docx"))))
        assertEquals(Converters.formats("pdf"), Converters.formats(listOf(doc("pdf"))))
    }

    @Test
    fun aPdfAsWord() {
        val f = convert(report(), Format.WORD).single()
        assertEquals("Report.docx", f.name)
        val xml = part(f, "word/document.xml")
        assertTrue(xml.contains("<w:pStyle w:val=\"Heading1\"/></w:pPr><w:r><w:t xml:space=\"preserve\">Report of the meeting"))
        assertTrue("one paragraph", xml.contains(">${Samples.FIRST}<") && xml.contains(">${Samples.SECOND}<"))
        assertTrue(xml.contains("Heading2") && xml.contains("Costs"))
        assertEquals(1, Regex("<w:tbl>").findAll(xml).count())
        assertEquals(12, Regex("<w:tc>").findAll(xml).count())
        assertEquals("one page break, before the second page", 1, Regex("<w:pageBreakBefore/>").findAll(xml).count())
        assertTrue(xml.substringAfter("pageBreakBefore").contains("The next meeting is in March."))
        assertTrue("on its own paper", xml.contains("w:w=\"11906\" w:h=\"16838\""))
        assertEquals("its own text, nothing was recognized", 0, read)
    }

    @Test
    fun aPdfAsExcel() {
        val f = convert(report(), Format.EXCEL).single()
        assertTrue(part(f, "xl/workbook.xml").contains("<sheet name=\"Sheet 1\" sheetId=\"1\" r:id=\"rId1\"/><sheet name=\"Sheet 2\" sheetId=\"2\" r:id=\"rId2\"/>"))
        val sheet = part(f, "xl/worksheets/sheet1.xml")
        assertTrue(sheet.contains("<v>1250.0</v>") && sheet.contains("<v>49.5</v>") && sheet.contains("<v>12.0</v>"))
        assertTrue(part(f, "xl/sharedStrings.xml").contains("Paint, white"))
    }

    @Test
    fun aPdfAsText() {
        val text = convert(report(), Format.TEXT).single().readText()
        assertTrue(text, text.startsWith("Report of the meeting\nThe club met"))
        assertTrue("pages are parted by an empty line", text.endsWith("Paint, white\t3\t8.25\n\nThe next meeting is in March.\n"))
    }

    @Test
    fun aPdfAsJpg() {
        val files = convert(report(), Format.JPG)
        assertEquals(listOf("Report_1.jpg", "Report_2.jpg"), files.map { it.name })
        BitmapFactory.decodeFile(files[0].path).let { assertEquals("200 dots an inch", 1653 to 2338, it.width to it.height) }
        assertEquals(listOf("One.jpg"), convert(Samples.pdf(File(tmp.root, "one.pdf"), { at(60f, 80f, "Alone") }), Format.JPG, "One").map { it.name })
    }

    @Test
    fun smallAndLongPagesCanBeReadAsJpg() {
        // A bank card and a till receipt of 50 cm: with 200 dots an inch their short sides would have only 425 and 630 pixels.
        val made = convert(pages(243f to 153f, 227f to 1417f), Format.JPG).map { f -> BitmapFactory.decodeFile(f.path).let { it.width to it.height } }
        assertEquals("the card's height", 1080f, made[0].second.toFloat(), 1f)
        assertEquals("the receipt's width", 1080f, made[1].first.toFloat(), 1f)
        // Others by their scale alone, in pixels to a point.
        assertEquals("A4 has 200 dots an inch", 200 / 72f, Converters.scale(595.28f, 841.89f), 0.001f)
        assertEquals("a receipt of 2 metres is a little narrower", 841f, 227f * Converters.scale(227f, 5669f), 1f)
        assertEquals("a tiny label", 60f, Converters.scale(20f, 10f), 0.001f)
        val poster = Converters.scale(2384f, 3370f)
        assertEquals("a poster fits in the memory", 5000f, 3370f * poster, 5f)
    }

    @Test
    fun aPdfAsSlides() {
        val f = convert(report(), Format.SLIDES).single()
        assertTrue(part(f, "ppt/presentation.xml").contains("<p:sldSz cx=\"12192000\" cy=\"6858000\"/>"))
        assertTrue(part(f, "ppt/slides/slide2.xml").contains("cy=\"6858000\"/></a:xfrm>"))
        ZipFile(f).use { z ->
            val b = BitmapFactory.decodeStream(z.getInputStream(z.getEntry("ppt/media/page1.jpg")))
            assertEquals("sharp on a big screen too", 2560f, b.height.toFloat(), 1f)
        }
    }

    @Test
    fun aPresentationSavedAsAPdfFillsItsSlides() {
        // 16:9 like the slide, but 10 inches wide where that has 13.3.
        val f = convert(pages(720f to 405f), Format.SLIDES).single()
        assertTrue(part(f, "ppt/slides/slide1.xml").contains("<a:off x=\"0\" y=\"0\"/><a:ext cx=\"12192000\" cy=\"6858000\"/>"))
        ZipFile(f).use { z ->
            val b = BitmapFactory.decodeStream(z.getInputStream(z.getEntry("ppt/media/page1.jpg")))
            assertEquals(2560f, b.width.toFloat(), 1f)
        }
    }

    @Test
    fun aScanIsReadFirst() {
        found = mutableListOf(listOf("Ann & Bo", "Line two"), listOf("Page 2"))
        val f = scan(picture(), picture("b.jpg"))
        val text = convert(f, Format.TEXT).single().readText()
        assertEquals("Ann & Bo\nLine two\n\nPage 2\n", text)
        assertEquals(2, read)
        found = mutableListOf(listOf("Ann & Bo", "Line two"), listOf("Page 2"))
        val xml = part(convert(f, Format.WORD).single(), "word/document.xml")
        assertEquals(listOf("Ann &amp; Bo", "Line two", "Page 2"), Regex("<w:t [^>]*>([^<]*)").findAll(xml).map { it.groupValues[1] }.toList())
        found = mutableListOf(listOf("Ann & Bo", "Line two"), listOf("Page 2"))
        val sheet = part(convert(f, Format.EXCEL).single(), "xl/worksheets/sheet1.xml")
        assertEquals("each line in column A", listOf("A1", "A2"), Regex("<c r=\"(\\w+)\"").findAll(sheet).map { it.groupValues[1] }.toList())
    }

    @Test
    fun textThatWasReadBeforeIsNotReadAgain() = runBlocking {
        val library = Library.of(app)
        val doc = library.add(scan(picture()))
        DocText.keep(library, doc, listOf("Ann & Bea\nLine 2"))
        assertEquals("Ann & Bea\nLine 2\n", Converters.convert(app, library.fileOf(doc), Format.TEXT, out).single().readText())
        assertEquals(0, read)
        // Word needs the places, so it is read; the corrected words are used.
        val xml = part(Converters.convert(app, library.fileOf(doc), Format.WORD, out).single(), "word/document.xml")
        assertTrue(xml.contains("Ann &amp; Bea") && !xml.contains("Bo<"))
    }

    @Test
    fun correctedTextOfAScanWithUnseenTextCounts() = runBlocking {
        val library = Library.of(app)
        val p = picture()
        val f = File(tmp.root, "seen.pdf")
        f.outputStream().use { o -> PdfWriter(o).use { w -> w.addPage(595f, 842f, PdfWriter.Image.Jpeg(p, JpegInfo.read(p)!!), text = PageText(600, 800, listOf(TextLine("A 1ine of the scan", 50f, 60f, 400f, 90f), TextLine("and another", 50f, 100f, 300f, 130f)))); w.finish() } }
        val doc = library.add(f)
        suspend fun words(text: String): List<String> {
            DocText.keep(library, doc, listOf(text))
            val xml = part(Converters.convert(app, library.fileOf(doc), Format.WORD, out).single(), "word/document.xml")
            return Regex("<w:t [^>]*>([^<]*)").findAll(xml).map { it.groupValues[1] }.toList()
        }
        assertEquals(listOf("A line of the scan", "and another"), words("A line of the scan\nand another"))
        assertEquals("a line was added", listOf("A line of the scan", "a new one", "and another"), words("A line of the scan\na new one\nand another"))
        assertEquals(0, read)
    }

    @Test
    fun aPdfsOwnTextIsLaidOutAlsoWhenItWasReadBefore() = runBlocking {
        val library = Library.of(app)
        val doc = library.add(Samples.pdf(File(tmp.root, "columns.pdf"), {
            for (i in 0..7) at(60f, 80f + 14 * i, "left $i is a line of text of a story", 10f)
            for (i in 0..7) at(320f, 80f + 14 * i, "right $i is a line of text of a story", 10f)
        }, { for ((i, r) in listOf("Pen" to "1.20", "Ink" to "3.40", "Pad" to "2.00").withIndex()) { at(60f, 80f + 16 * i, r.first); at(300f, 80f + 16 * i, r.second) } }))
        DocText.keep(library, doc, listOf((0..7).joinToString("\n") { "left $it is a line of text of a story right $it is a line of text of a story" }, "Pen 1.20\nInk 3.40\nPad 2.00"))
        val lines = Converters.convert(app, library.fileOf(doc), Format.TEXT, out).single().readText().trim().lines()
        assertEquals((0..7).map { "left $it" } + (0..7).map { "right $it" }, lines.take(16).map { it.substringBefore(" is") })
        assertEquals(listOf("Pen\t1.20", "Ink\t3.40", "Pad\t2.00"), lines.takeLast(3))
    }

    @Test
    fun onePageThatCantBeReadStaysEmpty() {
        found = mutableListOf(emptyList(), listOf("Page 2"))
        assertEquals("Page 2\n", convert(scan(picture(), picture("b.jpg")), Format.TEXT).single().readText())
        found = mutableListOf(emptyList())
        val e = assertThrows(IllegalStateException::class.java) { convert(scan(picture()), Format.TEXT) }
        assertTrue(e.message!!.startsWith("The text couldn't be read."))
        assertEquals("nothing half-made", 1, out.list()!!.size)
    }

    @Test
    fun aPageThatCantBeReadIsNamed() {
        fun notes(to: Format, files: List<File>): List<String> = ArrayList<String>().also { n -> runBlocking { Converters.convert(app, files, to, out, "Report", onNotes = { n += it }) } }
        for (to in listOf(Format.TEXT, Format.WORD, Format.EXCEL)) {
            found = mutableListOf(listOf("Page 1"), emptyList(), listOf("Page 3"))
            assertEquals(listOf("Page 2 couldn't be read and is missing."), notes(to, listOf(scan(picture(), picture("b.jpg"), picture("c.jpg")))))
        }
        found = mutableListOf(emptyList(), listOf("Two"), emptyList(), emptyList(), listOf("Five"))
        assertEquals("over all files", listOf("Pages 1, 3 and 4 couldn't be read and are missing."), notes(Format.TEXT, listOf(scan(picture(), picture("b.jpg"), picture("c.jpg")), picture("d.jpg"), picture("e.jpg"))))
        found = mutableListOf(listOf("All of it"))
        assertEquals(emptyList<String>(), notes(Format.TEXT, listOf(picture())))
    }

    @Test
    fun aScanWithAPrintedLineIsReadAndATitlePageKeepsItsWords() {
        val scan = LittleTextTest.scan(File(tmp.root, "scan.pdf"), LittleTextTest.LINE)
        val title = LittleTextTest.scan(File(tmp.root, "title.pdf"), LittleTextTest.TITLE)
        found = mutableListOf(LittleTextTest.LETTER)
        assertEquals(LittleTextTest.LETTER.joinToString("\n", postfix = "\n"), convert(scan, Format.TEXT).single().readText())
        assertTrue("summer fair" in part(convert(scan, Format.WORD).single(), "word/document.xml"))
        found = mutableListOf(listOf("EXIT"))
        assertEquals(LittleTextTest.TITLE + "\n", convert(title, Format.TEXT).single().readText())
        assertEquals(3, read)

        // The reader isn't there yet: the line alone, but not without a word.
        found = mutableListOf(emptyList())
        val notes = ArrayList<String>()
        val text = runBlocking { Converters.convert(app, listOf(scan), Format.TEXT, out, "Report", onNotes = { notes += it }) }.single().readText()
        assertEquals(LittleTextTest.LINE + "\n", text)
        assertEquals(listOf("The picture on page 1 couldn't be read, so text may be missing there."), notes)
    }

    @Test
    fun whatIsKnownOfAScanWithAPrintedLineCounts() = runBlocking {
        val library = Library.of(app)
        val scan = library.add(LittleTextTest.scan(File(tmp.root, "scan.pdf"), LittleTextTest.LINE))
        DocText.keep(library, scan, listOf(LittleTextTest.LETTER.joinToString("\n").replace("Carter", "Cartwright")))
        assertTrue("Ms Cartwright," in Converters.convert(app, library.fileOf(scan), Format.TEXT, out).single().readText())
        val title = library.add(LittleTextTest.scan(File(tmp.root, "title.pdf"), LittleTextTest.TITLE))
        DocText.keep(library, title, listOf(LittleTextTest.TITLE))
        assertEquals(LittleTextTest.TITLE + "\n", Converters.convert(app, library.fileOf(title), Format.TEXT, out).single().readText())
        assertEquals("both were read before", 0, read)
        found = mutableListOf(emptyList())
        val notes = ArrayList<String>()
        val word = Converters.convert(app, listOf(library.fileOf(scan)), Format.WORD, out, "Report", onNotes = { notes += it }).single()
        assertTrue("known, only without its places", "Cartwright" in part(word, "word/document.xml") && notes.isEmpty())
    }

    @Test
    fun aPictureAsEverything() {
        val p = picture()
        assertEquals("Ann & Bo\nLine two\n", convert(p, Format.TEXT).single().readText())
        assertTrue(part(convert(p, Format.WORD).single(), "word/document.xml").contains("Line two"))
        assertTrue(part(convert(p, Format.EXCEL).single(), "xl/sharedStrings.xml").contains("Ann &amp; Bo"))
        // 600 x 800 at 144 dots an inch is 300 x 400 points: smaller than the slide, and it stays so.
        assertTrue(part(convert(p, Format.SLIDES).single(), "ppt/slides/slide1.xml").contains("<a:ext cx=\"3810000\" cy=\"5080000\"/>"))
        PDDocument.load(convert(picture("wide.png", 800, 600), Format.PDF).single()).use {
            assertEquals(1, it.numberOfPages)
            assertTrue("a wide picture on a wide page", it.getPage(0).mediaBox.width > it.getPage(0).mediaBox.height)
        }
    }

    @Test
    fun severalScansBecomeOneFile() {
        val files = listOf(scan(picture()), picture("two.jpg"))
        PDDocument.load(convert(files, Format.PDF).single()).use { assertEquals(2, it.numberOfPages) }
        val slides = convert(files, Format.SLIDES).single()
        ZipFile(slides).use { z -> assertEquals(2, z.entries().asSequence().count { it.name.startsWith("ppt/slides/slide") }) }
        found = mutableListOf(listOf("One"), listOf("Two"))
        assertEquals("One\n\nTwo\n", convert(files, Format.TEXT).single().readText())
    }

    @Test
    fun officeFilesGoOverPdf() {
        val word = File(tmp.root, "Letter.docx").apply { writeText("x") }
        PDDocument.load(convert(word, Format.PDF).single()).use { assertEquals(2, it.numberOfPages) }
        assertEquals(listOf("Report_1.jpg", "Report_2.jpg"), convert(word, Format.JPG).map { it.name })
        val e = assertThrows(IllegalStateException::class.java) { convert(word, Format.EXCEL) }
        assertEquals("This kind of file can't become Excel.", e.message)
    }

    @Test
    fun aFailureLeavesNothing() {
        val broken = File(tmp.root, "broken.pdf").apply { writeText("not a PDF") }
        for (f in Converters.formats("pdf")) {
            val e = assertThrows(Exception::class.java) { convert(broken, f) }
            assertEquals("This file can't be converted. It may be damaged.", e.message)
        }
        Converters.office = { _, _, to -> to.writeText("half"); error("It has a password.") }
        assertEquals("It has a password.", assertThrows(IllegalStateException::class.java) { convert(File(tmp.root, "a.xlsx").apply { writeText("x") }, Format.PDF) }.message)
        PdfTools.protect(report(), File(tmp.root, "locked.pdf"), "1234")
        for (f in Converters.formats("pdf")) assertThrows(LockedPdfException::class.java) { convert(File(tmp.root, "locked.pdf"), f) }
        found = mutableListOf(listOf(" "))
        for (f in listOf(Format.WORD, Format.EXCEL, Format.TEXT)) assertTrue(assertThrows(NoTextException::class.java) { convert(picture(), f) }.message!!.startsWith("No text was found"))
        assertEquals(emptyList<String>(), out.list()!!.toList())
    }

    @Test
    fun cancellingLeavesNothing() = runBlocking {
        lateinit var job: kotlinx.coroutines.Deferred<List<File>>
        job = async(Dispatchers.Default, CoroutineStart.LAZY) { Converters.convert(app, report(), Format.JPG, out) { if (it > 0f) job.cancel() } }
        assertThrows(CancellationException::class.java) { runBlocking { job.await() } }
        job.join()
        assertEquals(emptyList<String>(), out.list()!!.toList())
    }

    @Test
    fun withAiThePagesAreSentAndItsLayoutIsUsed() {
        ai.answers += """{"pages":["# Bill\n\n| Item | Price |\n|---|---|\n| Pen | 5 |","Page two"]}"""
        val xml = part(convert(listOf(report()), Format.WORD, ai = true).single(), "word/document.xml")
        assertTrue(xml.contains("Heading1") && xml.contains("<w:tbl>") && xml.contains("Page two"))
        assertEquals("application/pdf", ai.asked.single().files.single().mime)
        assertTrue(ai.asked.single().prompt.endsWith("There are 2 pages."))
        ai.answers.clear()
        ai.answers += """{"pages":[[["Pen","1,250.00"]],[["Total"]]]}"""
        assertTrue(part(convert(listOf(report()), Format.EXCEL, ai = true).single(), "xl/worksheets/sheet1.xml").contains("<v>1250.0</v>"))
        ai.answers.clear()
        ai.answers += """{"pages":["Only one"]}"""
        assertEquals("The AI left out a page. Try again, or convert without it.", assertThrows(Exception::class.java) { convert(listOf(report()), Format.WORD, ai = true) }.message)
        val before = ai.asked.size
        convert(report(), Format.WORD)
        assertEquals("nothing is sent without it", before, ai.asked.size)
    }

    @Test
    fun aLongFileIsSentInPartsAndCancellingStopsTheAi() {
        val long = Samples.pdf(File(tmp.root, "long.pdf"), *Array(10) { { at(60f, 80f, "Page $it of the long one") } })
        ai.answers += org.json.JSONObject().put("pages", org.json.JSONArray(List(8) { "a$it" })).toString()
        ai.answers += org.json.JSONObject().put("pages", org.json.JSONArray(List(2) { "b$it" })).toString()
        val xml = part(convert(listOf(long), Format.WORD, ai = true).single(), "word/document.xml")
        assertEquals(2, ai.asked.size)
        assertEquals(9, Regex("pageBreakBefore").findAll(xml).count())
    }

    @Test
    fun theUnseenTextOfAScanIsEnough() {
        val p = picture()
        val f = File(tmp.root, "searchable.pdf")
        f.outputStream().use { o -> PdfWriter(o).use { w -> w.addPage(595f, 842f, PdfWriter.Image.Jpeg(p, JpegInfo.read(p)!!), text = PageText(600, 800, listOf(TextLine("A line of the scan", 50f, 60f, 400f, 90f), TextLine("and another", 50f, 100f, 300f, 130f)))); w.finish() } }
        assertEquals("A line of the scan\nand another\n", convert(f, Format.TEXT).single().readText())
        assertEquals(0, read)
        assertFalse(part(convert(f, Format.WORD).single(), "word/document.xml").contains("Heading"))
    }

    @Test
    fun whatIsSeeThroughBecomesWhite() {
        val logo = File(tmp.root, "logo.png")
        val b = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888)
        Canvas(b).drawRect(100f, 100f, 300f, 300f, Paint().apply { color = Color.BLACK })
        logo.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val corners = ArrayList<Int>()
        DocText.reader = TextReader { picture, _ ->
            corners += picture.getPixel(2, 2)
            PageText(picture.width, picture.height, listOf(TextLine("LOGO", 20f, 20f, 100f, 44f)))
        }
        convert(logo, Format.TEXT)
        ZipFile(convert(logo, Format.SLIDES).single()).use { z ->
            corners += BitmapFactory.decodeStream(z.getInputStream(z.entries().asSequence().first { it.name.endsWith(".jpg") || it.name.endsWith(".jpeg") })).getPixel(2, 2)
        }
        val page = convert(convert(logo, Format.PDF, "Logo").single(), Format.JPG).single()
        BitmapFactory.decodeFile(page.path).let { p -> corners += p.getPixel(p.width / 2 - p.width / 5, p.height / 2 - p.width / 3) }
        for (c in corners) assertTrue(Integer.toHexString(c), Color.red(c) > 250 && Color.green(c) > 250)
        assertEquals(3, corners.size)
    }

    @Test
    fun aHebrewTableStartsAtTheRightInWordAndExcel() {
        val table = listOf(listOf("לחם", "3", "12.50"), listOf("חלב", "2", "6.90"))
        val x = File(out, "a.xlsx").also { f -> XlsxWriter.write(listOf(table.map { r -> r.map { Cell(it) } }, listOf(listOf(Cell("a"), Cell("b")))), f) }
        assertTrue(part(x, "xl/worksheets/sheet1.xml").contains("rightToLeft=\"1\""))
        assertFalse(part(x, "xl/worksheets/sheet2.xml").contains("rightToLeft"))
        System.getenv("KEEP")?.let { x.copyTo(File(File(it).apply { mkdirs() }, "hebrew.xlsx"), overwrite = true) }
    }

    @Test
    fun bigScansAreSentInMoreQuestionsAndOneTooBigAsAPicture() {
        fun answer(n: Int) = org.json.JSONObject().put("pages", org.json.JSONArray(List(n) { "text" })).toString()
        val noisy = List(5) { n ->
            val b = Bitmap.createBitmap(500, 700, Bitmap.Config.ARGB_8888)
            val some = java.util.Random(n.toLong())
            b.setPixels(IntArray(500 * 700) { some.nextInt() or (0xFF shl 24) }, 0, 500, 0, 0, 500, 700)
            File(tmp.root, "n$n.jpg").also { f -> f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 95, it) } }
        }
        val f = scan(*noisy.toTypedArray())
        val page = f.length() / 5
        try {
            AiLayout.room = page * 5 / 2
            // Five pages: 1 and 2 and 3 are too much together, so 1-2, 3, 4-5.
            ai.answers += listOf(2, 1, 2).map(::answer)
            convert(listOf(f), Format.WORD, ai = true)
            assertEquals(listOf(2, 1, 2), ai.asked.map { Regex("\\d+").findAll(it.prompt).last().value.toInt() })
            assertTrue(ai.asked.all { it.files.single().mime == "application/pdf" })
            ai.asked.clear()
            ai.answers.clear()
            ai.answers += answer(1)
            AiLayout.room = page / 2
            convert(listOf(f), Format.WORD, ai = true)
            assertEquals(List(5) { "image/jpeg" }, ai.asked.map { it.files.single().mime })
        } finally {
            AiLayout.room = Claude.MAX_BYTES
        }
    }

    @Test
    fun gettingPagesReadyForTheAiCanBeStopped() = runBlocking {
        ai.answers += "{}"
        val files = List(12) { picture("p$it.jpg", 300, 400) }
        lateinit var job: kotlinx.coroutines.Deferred<List<File>>
        val heard = ArrayList<Float>()
        job = async(Dispatchers.Default, CoroutineStart.LAZY) { Converters.convert(app, files, Format.WORD, out, "a", ai = true) { heard += it; if (it > 0f) job.cancel() } }
        assertThrows(CancellationException::class.java) { runBlocking { job.await() } }
        job.join()
        assertEquals("stopped after the first page", 1, heard.count { it > 0f })
        assertEquals(0, ai.asked.size)
        assertEquals(emptyList<String>(), out.list()!!.toList())
    }

    @Test
    fun aFullPhoneIsNamed() {
        val full = java.io.FileNotFoundException("/data/pages.zip: open failed: ENOSPC (No space left on device)")
        assertEquals("There isn't enough room on the phone.", Converters.reason(full))
        assertEquals("There isn't enough room on the phone.", Converters.reason(java.io.IOException("write failed", full)))
        assertEquals("Try again.", Converters.reason(java.io.IOException("x."), "Try again."))
    }
}
