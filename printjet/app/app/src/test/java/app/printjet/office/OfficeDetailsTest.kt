package app.printjet.office

import android.app.Application
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.util.AndroidRuntimeException
import androidx.test.core.app.ApplicationProvider
import app.printjet.word.DocxHtml
import app.printjet.word.DocxPackage
import app.printjet.word.HtmlPdf
import app.printjet.word.LocalPage
import app.printjet.word.WordException
import app.printjet.word.WordFile
import app.printjet.word.WordHtml
import app.printjet.word.WordOptions
import app.printjet.word.WordToPdf
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Details of the old formats, one by one. The files are made up: python-docx, openpyxl and
 * python-pptx wrote them, LibreOffice the .doc, .rtf and .xls ones.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OfficeDetailsTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val usual = HtmlPdf.writer

    @After
    fun tearDown() {
        HtmlPdf.writer = usual
        OfficeFile.tidy(app)
    }

    private fun file(name: String, bytes: ByteArray = javaClass.getResourceAsStream("/office/$name")!!.readBytes()) = File(folder.root, name).apply { writeBytes(bytes) }
    private fun file(name: String, text: String) = file(name, text.toByteArray(Charsets.ISO_8859_1))
    private fun read(file: File) = whileMainRuns { OfficeFile.read(app, file) }
    private fun body(html: String) = html.substringAfter("<body").substringAfter('>')
    private fun plain(html: String) = body(html).replace("<span class=\"t\"></span>", "\t").replace(Regex("</(p|td|h\\d)>"), "\n").replace(Regex("<[^>]*>"), "").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
    private fun rtf(text: String) = read(file("a.rtf", "{\\rtf1\\ansi\\deff0{\\fonttbl{\\f0 Georgia;}{\\f1 Arial;}}$text}")).single()

    /** The pages a PDF is made of, and what was said about it. */
    private fun paper(file: File): Pair<List<WordHtml>, List<String>> {
        val pages = ArrayList<WordHtml>()
        HtmlPdf.writer = { context, page, out -> pages += page; usual(context, page, out) }
        val notes = whileMainRuns { OfficeFile.toPdf(app, file, File(folder.root, "out.pdf")) }
        return pages to notes
    }

    private fun refused(file: File): String {
        try {
            read(file)
        } catch (e: WordException) {
            return e.message!!
        }
        throw AssertionError("It was read")
    }

    @Test
    fun wideTablesOfOldWordFilesKeepTheirCells() {
        for (name in listOf("tables.doc", "tables.rtf")) {
            val html = read(file(name)).single().html
            val rows = Regex("<tr.*?</tr>").findAll(html).map { r -> Regex("<td").findAll(r.value).count() }.toList()
            assertEquals(name, List(3) { 10 } + List(3) { 24 }, rows.take(6))
        }
    }

    @Test
    fun aTableInATableStaysInItsCell() {
        for (name in listOf("tables.doc", "tables.rtf")) {
            val html = body(read(file(name)).single().html)
            val outer = html.substring(html.lastIndexOf("<td", html.indexOf("out 1.2")), html.indexOf("after it"))
            assertTrue(name, "<table" in outer && "</table>" in outer && "in 2.2" in outer)
        }
    }

    @Test
    fun aTableFromTheRightStaysSo() {
        for (name in listOf("tables.doc", "tables.rtf")) {
            val html = body(read(file(name)).single().html)
            assertTrue(name, "rtl" in html.substring(html.lastIndexOf("<table"), html.lastIndexOf("<table") + 200))
        }
    }

    @Test
    fun aLetterKeepsItsLooks() {
        for (name in listOf("letter.doc", "letter.rtf", "letter.docx")) {
            val part = read(file(name)).single()
            val text = plain(part.html)
            assertTrue(name, "Tick \u2713 phone \u260E done" in text || "Tick \u2714 phone \u260E done" in text)
            assertTrue(name, "Paper\t12\t1,250.00" in text)
            assertTrue(name, "Colour: green (please choose)" in text)
            assertTrue(name, "text-transform:uppercase" in part.html && "small-caps" in part.html)
            assertTrue(name, Regex("data-tabs=\"14[12][^\"]*425[^\"]*right[^\"]*dot").containsMatchIn(part.html))
            assertTrue("a page with tabs has them sized", part.page.needsLayout)
            if (name != "letter.rtf") assertTrue(name, "Married \u2612 yes \u2610 no" in text)
        }
        assertTrue("a box without its state is not guessed", WordFields.LEFT_OUT in read(file("letter.rtf")).single().page.notes)
    }

    @Test
    fun noScriptOfAFileRuns() {
        for (name in listOf("letter.doc", "letter.rtf", "letter.docx")) read(file(name)).single().html.let {
            assertTrue(name, "default-src 'none'" in it && "script-src" !in it && "<script" !in it)
        }
        assertFalse("a web page never gets PrintJet's script", read(file("a.html", "<span class=\"t\"></span>")).single().page.needsLayout)
    }

    @Test
    fun aListThatStartsAgainDoesSo() {
        val text = plain(read(file("letter.doc")).single().html)
        assertTrue(Regex("3\\.\\s*First list three\\s+1\\.\\s*Second list one").containsMatchIn(text))
    }

    @Test
    fun picturesBesideTheTextOfAnOldWordFileAreShown() {
        val page = read(file("letter.doc")).single().page
        assertEquals(2, page.pictures.size)
        assertTrue("float:left" in page.html && "float:right" in page.html)
        for (path in page.pictures.keys) {
            val answer = LocalPage(app, page).answer(Uri.parse("https://printjet.local$path"))
            assertEquals("image/png", answer.mimeType)
            assertEquals("PNG", String(answer.data.readBytes(), 1, 3))
        }
        assertFalse("no copy of them in the page's text", "base64" in page.html)
    }

    @Test
    fun headersAndFootersAreOnPaper() {
        for (name in listOf("letter.doc", "letter.rtf")) {
            val (pages, _) = paper(file(name))
            val html = pages.single().html
            assertTrue(name, Regex("@top-left[^}]*Miller Office").containsMatchIn(html) && Regex("@top-right[^}]*12 May 2026").containsMatchIn(html))
            assertTrue(name, Regex("@bottom-center[^}]*counter\\(page\\)[^}]*counter\\(pages\\)").containsMatchIn(html))
            assertTrue(name, pages.single().hasPageNumbers)
            assertFalse("not in the text", "Miller" in body(html))
        }
        assertTrue(read(file("letter.docx")).single().page.notes.any { "Headers and footers" in it })
    }

    @Test
    fun pageNumbersCanBeAddedToOldWordFiles() {
        val source = file("sections.doc")
        fun html(numbers: Boolean) = DocReader(OleFile(source), HtmlPdf.paper(), numbers).read().html
        assertTrue("counter(page)" in html(true))
        assertFalse("counter(page)" in html(false))
        assertTrue("counter(page)" in RtfReader(file("b.rtf", "{\\rtf1 Hello}"), HtmlPdf.paper(), true).read().html)
    }

    @Test
    fun sectionsGoOnOnTheSamePageInColumns() {
        for (name in listOf("sections.doc", "sections.docx")) {
            val html = body(paper(file(name)).first.single().html)
            assertEquals(name, 1, Regex("break-before:page").findAll(html).count())
            assertTrue(name, Regex("column-count:2[^\"]*").find(html)!!.let { "balance" in html.substring(it.range.first - 60, it.range.last + 1) })
            assertTrue(name, html.indexOf("One column again") < html.indexOf("break-before:page"))
        }
        val r = rtf("One\\par\\sect\\sectd\\sbknone\\cols2\\colsx400 Two\\par\\sect\\sectd Three\\par").html
        assertTrue("column-count:2" in r)
        assertEquals(1, Regex("break-before:page").findAll(body(r)).count())
    }

    @Test
    fun rtfWithoutALookHasTheFilesFont() {
        assertTrue("Georgia" in rtf("Plain words\\par").html)
    }

    @Test
    fun rtfFields() {
        val part = rtf("{\\field{\\*\\fldinst FORMCHECKBOX {\\*\\formfield{\\fftype1\\ffres1\\ffdefres0}}}{\\fldrslt }} yes {\\field{\\*\\fldinst {EQ \\\\o(a,b)}}{\\fldrslt }}{\\field{\\*\\fldinst {HYPERLINK \"https://example.com\"}}{\\fldrslt here}}\\par")
        assertTrue("\u2612 yes" in plain(part.html))
        assertTrue("href=\"https://example.com\"" in part.html)
    }

    @Test
    fun notesStandAtTheEndAndLeadBack() {
        val part = rtf("Words{\\super\\chftn}{\\footnote\\pard\\plain{\\super\\chftn} Under it}\\par")
        val html = body(part.html)
        assertTrue("href=\"#fn1\"" in html && "id=\"fn1\"" in html)
        assertTrue("href=\"#fn1-\"" in html && "id=\"fn1-\"" in html)
        assertTrue(html.indexOf("Words") < html.indexOf("class=\"notes\"") && html.indexOf("class=\"notes\"") < html.indexOf("Under it"))
        assertEquals("nothing is left out", emptyList<String>(), part.page.notes)
        val atEnd = body(rtf("Words{\\super\\chftn}{\\footnote\\ftnalt\\pard\\plain{\\super\\chftn} At the end}\\par").html)
        assertTrue("endnotes have numbers of their own", "href=\"#en1\"" in atEnd && ">i</span>" in atEnd)
    }

    @Test
    fun linksInARtfFileLeadToTheirPlace() {
        val html = rtf("{\\*\\bkmkstart place}{\\*\\bkmkend place}Here\\par{\\field{\\*\\fldinst {HYPERLINK \\\\l \"place\"}}{\\fldrslt there}}\\par").html
        assertTrue("id=\"place\"" in html && "href=\"#place\"" in html)
    }

    @Test
    fun linesStandAroundParagraphs() {
        assertTrue("border-bottom:1pt solid #000;padding-bottom:1pt;" in rtf("\\pard\\brdrb\\brdrs\\brdrw20\\brsp20 Under\\par").html)
        val box = body(rtf("\\pard\\box\\brdrs\\brdrw10 One\\par Two\\par\\pard Three\\par").html)
        assertEquals("two paragraphs in one box", listOf(1, 1, 2), listOf("top", "bottom", "left").map { Regex("border-$it:").findAll(box).count() })
    }

    @Test
    fun cellsHaveTheirOwnLinesAndHeadingsRepeat() {
        val html = body(rtf("\\trowd\\clbrdrb\\brdrs\\brdrw10\\cellx3000\\cellx6000\\pard\\intbl A\\cell B\\cell\\row\\pard After\\par").html)
        assertTrue("<td style=\"border-bottom:0.5pt solid #000;\">" in html)
        assertFalse("not all around", "class=\"line\"" in html)
        val table = body(rtf("\\trowd\\trhdr\\cellx3000\\pard\\intbl Name\\cell\\row\\trowd\\cellx3000\\pard\\intbl Ann\\cell\\row\\pard\\par").html)
        assertTrue(Regex("<thead>.*>Name<.*</thead><tbody>.*>Ann<").containsMatchIn(table))
    }

    @Test
    fun aCroppedPictureShowsItsPart() {
        val html = rtf("{\\pict\\pngblip\\picwgoal2000\\pichgoal1000\\piccropl500\\piccropr500 $PNG}\\par").html
        assertTrue("width:50pt;height:50pt;aspect-ratio:50/50;overflow:hidden;" in html)
        assertTrue("width:200%;height:100%;margin:0% 0 0 -50%" in html)
    }

    @Test
    fun westernLettersInAnEastAsianFontStayReadable() {
        val file = file("a.rtf", "{\\rtf1\\ansi\\deff0{\\fonttbl{\\f0\\fcharset128 Example;}}caf\\'e9 au lait\\par}")
        assertTrue("caf\u00E9 au lait" in plain(read(file).single().html))
    }

    @Test
    fun aHighHeaderOnTheFirstPageTakesRoomThereOnly() {
        val part = rtf("\\titlepg{\\headerf\\pard\\plain {\\pict\\pngblip\\picwgoal4000\\pichgoal4000 $PNG}\\par}Body\\par")
        assertTrue("@page:first{margin-top:192pt;margin-bottom:72pt;" in part.html)
        assertEquals(72.0, part.page.page.top, 0.01)
    }

    @Test
    fun aLineUnderAHeaderCrossesThePage() {
        val html = rtf("{\\header\\pard\\brdrb\\brdrs\\brdrw10 Letterhead\\par}Body\\par").html
        assertTrue(Regex("@top-left\\{[^}]*linear-gradient\\(#000,#000\\) no-repeat left 36pt top 51pt/calc\\(100% - 72pt\\) 0\\.5pt").containsMatchIn(html))
    }

    @Test
    fun indentsGiveWayOnASmallScreen() {
        val page = rtf("\\pard\\li5100 Jane Example\\par\\pard\\li567 A little\\par")
        assertTrue("255pt can't take the whole screen", Regex("padding-inline-start:min\\([^;\"]*--most").containsMatchIn(page.html))
        assertTrue("html{--most:22vw" in page.html)
        assertTrue("column-count:auto!important" in page.html)
        assertFalse("on paper they are the file's", "--most:22vw" in OfficePages.flowing(page.page, onPaper = true).html)
    }

    @Test
    fun aMergedCellThatBeginsHiddenShowsItsText() {
        val html = read(file("hidden.xlsx")).single().html
        assertTrue("Quarter report" in body(html))
        assertFalse("what is hidden stays so", "secret" in html)
        assertEquals("only once", 1, Regex("Quarter report").findAll(html).count())
    }

    @Test
    fun chartsAreMissedAloud() {
        for (name in listOf("charts.xls", "charts.xlsx")) {
            val parts = read(file(name))
            assertEquals(name, listOf("Charts and pictures in sheets are left out."), parts[0].page.notes)
            assertTrue(name, "no filled cells" in parts[1].html && "empty" !in body(parts[1].html))
            assertEquals(name, listOf("Charts and pictures in sheets are left out.", "Charts in sheets are left out."), paper(file(name)).second)
        }
    }

    @Test
    fun aVeryWideSheetIsWholeInThePdf() {
        val csv = file("wide.csv", (1..620).joinToString(";") { "c$it" })
        val screen = read(csv).single().html
        assertTrue(">c500<" in screen && ">c501<" !in screen)
        assertTrue("Only the first 500 columns are shown." in screen)
        assertTrue(paper(csv).first.any { ">c620<" in it.html })
    }

    @Test
    fun aSheetWhoseLastRowsAreEmptyIsNotCalledCut() {
        val rows = (1..OfficeFile.ROWS).joinToString("\n") { "a$it" }
        assertFalse("Only the first" in read(file("a.csv", rows)).single().html)
        assertTrue("Only the first" in read(file("b.csv", "$rows\nlast")).single().html)
    }

    @Test
    fun decimalCommasDontSplitATable() {
        val html = read(file("a.csv", "Name;Price\nPaper;1,50\nToner;2,75\n")).single().html
        assertTrue(">1,50<" in html && ">2,75<" in html)
        val tabs = read(file("b.csv", "a,b\tc\nd,e\tf\n")).single().html
        assertTrue(">a,b<" in tabs)
    }

    @Test
    fun aSpreadsheetWithAWordFileInItIsASpreadsheet() {
        val f = file("embedded.xls")
        assertTrue(read(f).size > 1)
        assertEquals(WordFile.Kind.OTHER, WordFile.sniff(f))
        assertEquals(WordFile.Kind.DOC, WordFile.sniff(file("report.doc")))
    }

    @Test
    fun filesOfOtherKindsThanTheirNamesSayWhatToDo() {
        assertTrue(".docx" in refused(file("a.doc", "<?xml version=\"1.0\"?><?mso-application progid=\"Word.Document\"?><w:wordDocument/>")))
        assertTrue(".xlsx" in refused(file("a.xls", "<?xml version=\"1.0\"?><?mso-application progid=\"Excel.Sheet\"?><Workbook xmlns=\"urn:schemas-microsoft-com:office:spreadsheet\"/>")))
        val old = file("report.doc").readBytes()
        // The document's stream begins with these two bytes, at the start of a sector.
        val at = (512 until old.size step 512).first { old[it] == 0xEC.toByte() && old[it + 1] == 0xA5.toByte() }
        old[at] = 0xDC.toByte()
        assertTrue("before Word 97" in refused(file("old.doc", old)))
    }

    @Test
    fun aWebPageWithItsPicturesInOneFile() {
        val mail = "MIME-Version: 1.0\r\nContent-Type: multipart/related;\r\n boundary=\"--_X\"\r\n\r\nintro\r\n----_X\r\nContent-Transfer-Encoding: quoted-printable\r\nContent-Type: text/html; charset=\"utf-8\"\r\n\r\n" +
            "<html><body><p class=3D\"a\">Gr=C3=BC=\r\n=C3=9Fe</p></body></html>\r\n----_X\r\nContent-Type: image/png\r\n\r\nAAAA\r\n----_X--\r\n"
        for (name in listOf("mail.doc", "mail.xls")) assertTrue("<p class=\"a\">Gr\u00FC\u00DFe</p>" in read(file(name, mail)).single().html)
        assertTrue(">1</td>" in read(file("wide.xls", byteArrayOf(-1, -2) + "<html><table><tr><td>1</td></tr></table></html>".toByteArray(Charsets.UTF_16LE))).single().html)
    }

    @Test
    fun xmlKeepsTheOrderOfItsText() {
        val html = read(file("a.xml", "<?xml version=\"1.0\"?><!-- made up --><doc><p>One <b>bold</b> word</p><c><![CDATA[a<b]]></c><i n=\"1\"/></doc>")).single().html
        val text = plain(html)
        assertTrue("<p>One <b>bold</b> word</p>" in text)
        assertTrue("<!-- made up -->" in text && "<![CDATA[a<b]]>" in text && "<i n=\"1\"/>" in text)
    }

    @Test
    fun aWebPageIsTamedInOnePass() {
        val html = read(file("a.html", "<meta name=viewport content='user-scalable=no'><meta http-equiv=refresh content='0;url=a>b'><script>if (a<b) x()</script><scr<script></script>ipt>1</script><p>Text<iframe src=x></p><b>bold</b>")).single().html
        assertFalse(Regex("user-scalable|http-equiv=refresh|<script|<iframe|b'>").containsMatchIn(html))
        assertEquals(1, Regex("name=.?viewport").findAll(html).count())
        assertTrue("maximum-scale=8" in html && "<b>bold</b>" in html)
        // Quadratic work on this would take minutes.
        val began = System.nanoTime()
        TextPages.webPage("<script ".repeat(300_000) + "<meta \"".repeat(200_000), HtmlPdf.paper())
        assertTrue((System.nanoTime() - began) / 1e9 < 20)
    }

    @Test
    fun linksToTheDocumentsOwnPlaceDoNothing() {
        assertTrue(OfficePages.opens("https://example.com/a") && OfficePages.opens("mailto:a@example.com"))
        assertFalse(OfficePages.opens("https://printjet.local/other.doc") || OfficePages.opens("https://PRINTJET.local") || OfficePages.opens("file:///a"))
        assertTrue(OfficePages.opens("https://printjet.local.example.com/"))
    }

    @Test
    fun aDarkSlideOfALightTheme() {
        val html = body(read(file("override.pptx")).single().html)
        val (light, dark) = html.split("<section").drop(1)
        assertTrue("#FFFFFF" in dark.uppercase() && "#000000" in dark.uppercase())
        assertTrue(light != dark && Regex("(?i)background[^;\"]*#000000").containsMatchIn(dark))
        assertFalse(Regex("(?i)background[^;\"]*#000000").containsMatchIn(light))
    }

    @Test
    fun nothingOfAnEndedJobIsLeftBehind() {
        val old = File(app.cacheDir, "office/old").apply { mkdirs() }
        File(old, "private.pdf").writeText("private")
        OfficeFile.forgetTidied()
        OfficeFile.tidy(app)
        assertFalse(old.exists())
        // Not again while PrintJet runs: another job may be using it.
        old.mkdirs()
        OfficeFile.tidy(app)
        assertTrue(old.exists())
        old.delete()
        paper(file("a.txt", "Hello"))
        assertTrue(File(app.cacheDir, "office").list().orEmpty().isEmpty())
    }

    @Test
    fun readingStopsWhenItIsCancelled() {
        var rows = 0
        for (work in listOf<(() -> Unit) -> Unit>(
            { DocReader(OleFile(file("letter.doc")), HtmlPdf.paper(), going = it).read() },
            { RtfReader(file("letter.rtf"), HtmlPdf.paper(), going = it).read() },
            { DocxPackage(file("letter.docx")).use { p -> DocxHtml(p, WordOptions(), it).convert() } },
            { XlsReader(OleFile(file("sales.xls")), 100, java.util.Locale.US, it).read() },
            { TextPages.sheet("a", "a;b\nc;d\ne;f", 100, going = it) }
        )) {
            rows = 0
            try {
                work { if (++rows == 2) throw CancellationException("stopped") }
                fail("It went on")
            } catch (e: CancellationException) {
                assertEquals(2, rows)
            }
        }
    }

    @Test
    fun aDeadWebEngineEndsTheWorkWithASentence() = runBlocking {
        val gone = CompletableDeferred<Unit>()
        val job = CoroutineScope(Dispatchers.Default).launch { gone.complete(Unit) }
        try {
            WordToPdf.whileItLives(gone) { awaitCancellation() }
            fail("It waited")
        } catch (e: WordException) {
            assertTrue("memory" in e.message!!)
        }
        job.join()
        assertEquals("work that ends in time is given back", 5, WordToPdf.whileItLives(CompletableDeferred()) { 5 })
        assertNotNull(coroutineContext[Job])
    }

    @Test
    fun withoutAWebViewNoPdfButASentence() {
        val page = read(file("a.txt", "Hello")).single().page
        // What making one runs into while Android updates it.
        val none = object : ContextWrapper(app) {
            override fun getApplicationInfo(): ApplicationInfo = throw AndroidRuntimeException("no WebView")
        }
        try {
            whileMainRuns { withContext(Dispatchers.Main.immediate) { WordToPdf.render(none, page, File(folder.root, "out.pdf")) {} } }
            fail("It was made")
        } catch (e: WordException) {
            assertEquals(WordToPdf.NO_WEB, e.message)
        }
    }

    private companion object {
        /** The beginning of a picture, enough to know it by. */
        const val PNG = "89504e470d0a1a0a0000"
    }
}
