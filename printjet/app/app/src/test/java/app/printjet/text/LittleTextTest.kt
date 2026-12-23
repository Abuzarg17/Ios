package app.printjet.text

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import app.printjet.docscan.OcrScript
import app.printjet.docscan.TextReader
import app.printjet.files.ContentSearch
import app.printjet.files.Library
import app.printjet.pdftools.PdfPages
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.PdfTools
import app.printjet.scan.PageText
import app.printjet.scan.TextLine
import app.printjet.ui.DocPages
import app.printjet.ui.DocWords
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

/** A line printed on a scan isn't all its text, and a page with a photo keeps its own words. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class LittleTextTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val usual = PdfPictures.opener

    /** The pages that were drawn. */
    private val drawn = mutableListOf<Int>()

    /** What the reader finds on every picture; nothing at all: it fails. */
    private var found: List<String>? = LETTER

    @Before
    fun before() {
        PdfTools.init(app)
        DocText.reader = TextReader { b, _ ->
            val k = b.width / 100f
            PageText(b.width, b.height, checkNotNull(found) { "not there yet" }.mapIndexed { i, l -> TextLine(l, 10 * k, (20 + 5 * i) * k, (10 + l.length) * k, (23 + 5 * i) * k) })
        }
        PdfPictures.opener = { f ->
            val pages = usual(f)
            object : PdfPages by pages {
                override fun draw(page: Int, scale: Float) = pages.draw(page, scale).also { drawn += page }
            }
        }
    }

    @After
    fun after() {
        DocText.reader = TextReader.MlKit
        PdfPictures.opener = usual
    }

    private fun file(): File = File.createTempFile("page", ".pdf", tmp.root)

    private fun read(f: File) = runBlocking { DocText.read(app, f, OcrScript.LATIN) }

    @Test
    fun aScanWithAPrintedLineIsRead() {
        for (line in listOf("Scanned with CamScanner", "https://court.example.org/filings/2026/0815", "Filed 03/14/2026 Page 2 of 9")) {
            drawn.clear()
            assertEquals(line, listOf(LETTER.joinToString("\n")), read(scan(file(), line)))
            assertEquals(listOf(0), drawn)
        }
    }

    /** The printed line can be longer than what the scan says. */
    @Test
    fun aShortNoteUnderALongLineIsRead() {
        val line = "Case 3:26-cv-00815 Document 47 Filed 03/14/2026 Page 2 of 9 PageID 1204"
        found = listOf(line, "Received with thanks, Ann")
        assertEquals(listOf(found!!.joinToString("\n")), read(scan(file(), line)))
    }

    @Test
    fun alsoInAFormOrInStrips() {
        val inForm = page(file(), LINE) { d, page, c -> picture(d).let { p -> c.drawForm(form(d, page) { it.drawImage(p, 0f, 0f, 595f, 842f) }) } }
        val strips = page(file(), LINE) { d, _, c -> for (i in 0 until 10) c.drawImage(picture(d, 800, 100), 0f, i * 84f, 595f, 84f) }
        for (f in listOf(inForm, strips)) assertEquals(listOf(LETTER.joinToString("\n")), read(f))
    }

    @Test
    fun aTitlePageWithAPhotoKeepsItsOwnWords() {
        found = listOf("Annua1 Rep0rt", "of the Garden C1ub", "EXIT")
        assertEquals(listOf(TITLE), read(scan(file(), TITLE)))
        found = emptyList()
        assertEquals(listOf(TITLE), read(scan(file(), TITLE)))
    }

    @Test
    fun noOtherPageIsDrawn() {
        val long = "The members met in the old library and talked about the summer party and the broken window. ".repeat(3)
        val scanned = File(tmp.root, "read.pdf").also { to -> SearchText.write(scan(file(), ""), to, mapOf(0 to TextPage(listOf(TextPiece(0, Box(.1f, .1f, .6f, .14f), "Bread 3.20 Milk 1.10")), TextSource.PHONE))) }
        val files = listOf(
            "a full page with a photo" to scan(file(), *long.chunked(70).toTypedArray()),
            "a small picture" to page(file(), TITLE) { d, _, c -> c.drawImage(picture(d, 300, 100), 60f, 60f, 150f, 50f) },
            "a scan that was read before" to scanned
        )
        for ((what, f) in files) {
            assertTrue(what, read(f).single().isNotEmpty())
            assertEquals(what, emptyList<Int>(), drawn)
        }
    }

    /** As LibreOffice writes them: all pages have one list of pictures, whether they draw them or not. */
    @Test
    fun aPictureOfAnotherPageDoesntCount() {
        val f = file()
        PDDocument().use { d ->
            val shared = PDResources()
            for (n in 0..2) PDPage(PDRectangle.A4).also(d::addPage).let { page ->
                page.resources = shared
                PDPageContentStream(d, page).use { c ->
                    if (n == 1) c.drawImage(picture(d), 0f, 0f, 595f, 842f)
                    c.line(700f, "Chapter $n of the story")
                }
            }
            d.save(f)
        }
        assertEquals(listOf("Chapter 0 of the story", LETTER.joinToString("\n"), "Chapter 2 of the story"), read(f))
        assertEquals(listOf(1), drawn)
    }

    @Test
    fun whatWasFoundIsKeptAndNotReadAgain() = runBlocking {
        val library = Library(File(tmp.root, "library"))
        val scan = library.add(scan(tmp.newFile("scan.pdf"), LINE))
        assertEquals(LETTER.joinToString("\n"), DocText.of(app, library, scan).single())
        found = listOf("EXIT")
        val title = library.add(scan(tmp.newFile("title.pdf"), TITLE))
        assertEquals(TITLE, DocText.of(app, library, title).single())
        assertEquals(listOf(0, 0), drawn)
        for (doc in listOf(scan, title)) {
            assertEquals(DocText.known(library, doc), DocText.of(app, library, doc))
            assertNotNull(DocText.layout(library, doc).single())
        }
        assertEquals("each once", listOf(0, 0), drawn)
        val search = ContentSearch(library)
        assertFalse(search.isUnread(title))
        assertNotNull(search.find(scan, "summer fair"))
    }

    @Test
    fun whatAnOlderVersionKeptIsLookedAtAgain() = runBlocking {
        val library = Library(File(tmp.root, "library"))
        val doc = library.add(scan(tmp.newFile("scan.pdf"), LINE))
        val old = org.json.JSONObject().put("layout", TextPage.json(listOf(TextPage(listOf(TextPiece(0, Box(.1f, .1f, .6f, .14f), LINE)), TextSource.SEEN))).also { it.getJSONObject(0).remove("pictureRead") })
            .put("pages", org.json.JSONArray(listOf(LINE)))
        File(library.side(doc).apply { mkdirs() }, "text.json").writeText(old.toString())
        assertNull(DocText.known(library, doc))
        val search = ContentSearch(library)
        assertTrue("search offers to read it", search.isUnread(doc))
        assertNotNull("and finds what is there until then", search.find(doc, "camscanner"))
        assertEquals(LETTER.joinToString("\n"), DocText.of(app, library, doc).single())
        assertNotNull(DocText.known(library, doc))
    }

    @Test
    fun whenThePictureCantBeReadItsOwnWordsStayButItIsTriedAgain() = runBlocking {
        val library = Library(File(tmp.root, "library"))
        val typed = page(file(), "This page was written on a computer") { _, _, _ -> }
        val doc = library.add(tmp.newFile("both.pdf").also { PdfTools.merge(listOf(typed, scan(file(), TITLE)), it) })
        found = null
        assertEquals(listOf("This page was written on a computer", TITLE), DocText.of(app, library, doc))
        assertNull("not all of it is read", DocText.known(library, doc))
        found = listOf("EXIT")
        assertEquals(TITLE, DocText.of(app, library, doc)[1])
        assertNotNull(DocText.known(library, doc))
        found = null
        assertThrows("a scan alone", IllegalStateException::class.java) { read(scan(file(), LINE)) }
        Unit
    }

    @Test
    fun wordsAreMarkedOnTheScanAndNotOnlyInItsLine() = runBlocking {
        suspend fun words(f: File) = DocPages(PdfPictures.open(f)).use { DocWords.of(app, f, it, 0) }.joinToString(" ") { it.text }
        assertEquals(LETTER.joinToString(" "), words(scan(file(), LINE)))
        found = listOf("Annua1 Rep0rt of the Garden C1ub")
        assertEquals(TITLE, words(scan(file(), TITLE)))
        found = null
        assertEquals("without the reader", TITLE, words(scan(file(), TITLE)))
    }

    companion object {
        const val LINE = "Scanned with CamScanner"
        const val TITLE = "Annual Report of the Garden Club"
        val LETTER = listOf("Dear Ms Carter,", "thank you for the friendly welcome last week.", "We look forward to the summer fair.")

        fun PDPageContentStream.line(y: Float, text: String) {
            beginText()
            setFont(PDType1Font.HELVETICA, 11f)
            newLineAtOffset(60f, y)
            showText(text)
            endText()
        }

        fun picture(d: PDDocument, w: Int = 800, h: Int = 1100): PDImageXObject = JPEGFactory.createFromImage(d, Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.LTGRAY) }, 0.8f)

        /** One page with [lines] of its own at the foot, over what [draw] puts there. */
        fun page(to: File, vararg lines: String, draw: (PDDocument, PDPage, PDPageContentStream) -> Unit): File = to.also { f ->
            PDDocument().use { d ->
                val page = PDPage(PDRectangle.A4).also(d::addPage)
                PDPageContentStream(d, page).use { c ->
                    draw(d, page, c)
                    lines.forEachIndexed { i, l -> if (l.isNotEmpty()) c.line(200f - i * 14, l) }
                }
                d.save(f)
            }
        }

        /** A picture that fills the page, with [lines] printed over it. */
        fun scan(to: File, vararg lines: String) = page(to, *lines) { d, _, c -> c.drawImage(picture(d), 0f, 0f, 595f, 842f) }

        private fun form(d: PDDocument, page: PDPage, draw: (PDPageContentStream) -> Unit) = PDFormXObject(d).also { form ->
            form.bBox = page.mediaBox
            form.resources = PDResources()
            form.stream.createOutputStream().use { o -> PDPageContentStream(d, form, o).use(draw) }
        }
    }
}
