package app.printjet.text

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.PdfTools
import app.printjet.pdftools.fit
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Text that goes unseen onto a page comes out at the same place, and the page looks as before. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class SearchTextTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun setUp() = PdfTools.init(app)

    /** Set to a folder, the files made here stay there, to be opened with other programs. */
    private fun file(name: String) = File(System.getenv("PRINTJET_FILES")?.let(::File)?.apply { mkdirs() } ?: tmp.root, name)

    private fun blank(turn: Int, crop: Boolean) = file("blank.pdf").also { f ->
        PDDocument().use { d ->
            val page = PDPage(PDRectangle(600f, 800f)).also(d::addPage)
            page.rotation = turn
            if (crop) page.cropBox = PDRectangle(50f, 100f, 400f, 500f)
            PDPageContentStream(d, page).use { it.setNonStrokingColor(0.2f); it.addRect(60f, 120f, 80f, 40f); it.fill() }
            d.save(f)
        }
    }

    private val read = TextPage(listOf(
        TextPiece(0, Box(.1f, .1f, .6f, .14f), "Grüße, Привет, 你好"), TextTable.of(1, Box(.1f, .5f, .9f, .62f), listOf(listOf("One", "1.00"), listOf("Two", "2.00"), listOf("Three", "3.00")))
    ), TextSource.PHONE)

    private fun assertNear(a: Box, b: Box) = listOf(a.left to b.left, a.top to b.top, a.right to b.right, a.bottom to b.bottom).forEach { assertEquals("$a $b", it.first, it.second, .012f) }

    private fun pixels(f: File) = PdfPictures.use(f) { p -> p.fit(0, 300) }.let { b -> IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }.toList() }

    @Test
    fun itStandsWhereItWasReadOnTurnedAndCroppedPages() {
        for (turn in listOf(0, 90, 180, 270)) for (crop in listOf(false, true)) {
            val from = blank(turn, crop)
            val out = file("search-$turn-$crop.pdf")
            SearchText.write(from, out, mapOf(0 to read))
            val back = OwnText.of(out).single()!!
            assertEquals("$turn $crop", TextSource.UNSEEN, back.source)
            assertEquals(read.text, back.text)
            assertNear(read.parts[0].box, back.parts[0].box)
            assertEquals("the page looks the same", pixels(from), pixels(out))
        }
    }

    @Test
    fun correctedTextTakesThePlaceOfTheOld() {
        val once = file("once.pdf")
        val twice = file("twice.pdf")
        SearchText.write(blank(0, false), once, mapOf(0 to read))
        SearchText.write(once, twice, mapOf(0 to TextPage(listOf(TextPiece(0, Box(.1f, .1f, .6f, .14f), "Corrected")), TextSource.UNSEEN)))
        assertEquals("Corrected", OwnText.of(twice).single()!!.text)
        assertEquals(pixels(once), pixels(twice))
    }

    @Test
    fun unseenTextInAFormGoesToo() {
        // As OCRmyPDF writes it: the page draws a form, and this one another, with the text in it.
        val from = file("form.pdf")
        PDDocument().use { d ->
            fun form(resources: PDResources, content: String) = PDFormXObject(d).apply {
                this.resources = resources
                bBox = PDRectangle.A4
                stream.createOutputStream(COSName.FLATE_DECODE).use { it.write(content.toByteArray()) }
            }
            val font = PDResources().apply { put(COSName.getPDFName("F"), PDType1Font.HELVETICA) }
            val inner = form(font, "BT /F 12 Tf 3 Tr 72 700 Td (Wrong words) Tj ET BT /F 12 Tf 0 Tr 72 400 Td (Stamp) Tj ET")
            val outer = form(PDResources().apply { put(COSName.getPDFName("In"), inner) }, "q /In Do Q")
            repeat(2) {
                val page = PDPage(PDRectangle.A4).also(d::addPage)
                PDPageContentStream(d, page).use { it.drawForm(outer) }
            }
            d.save(from)
        }
        assertTrue(OwnText.of(from)[0]!!.text.contains("Wrong words"))
        val out = file("form-out.pdf")
        SearchText.write(from, out, mapOf(0 to TextPage(listOf(TextPiece(0, Box(.1f, .1f, .6f, .14f), "Right words")), TextSource.UNSEEN)))
        val (one, two) = OwnText.of(out).map { it!!.text }
        assertEquals("Right words\nStamp", one)
        assertTrue("the other page keeps its own", two.contains("Wrong words"))
        assertEquals(pixels(from), pixels(out))
    }

    @Test
    fun linesFromRightToLeftCanBeFound() {
        val lines = listOf("שלום עולם", "مرحبا بالعالم", "מחיר 25 ש״ח", "Name: דוד כהן", "חשבונית (מקור) 2026")
        val out = file("right-to-left.pdf")
        SearchText.write(blank(0, false), out, mapOf(0 to TextPage(lines.mapIndexed { i, t -> TextPiece(i, Box(.1f, .1f + i * .1f, .6f, .14f + i * .1f), t) }, TextSource.AI)))
        assertEquals(lines, OwnText.of(out).single()!!.text.lines())
    }

    @Test
    fun aPdfsOwnTablesKeepTheirColumns() {
        val f = file("own.pdf")
        PDDocument().use { d ->
            val page = PDPage(PDRectangle.A4).also(d::addPage)
            PDPageContentStream(d, page).use { c ->
                fun write(x: Float, y: Float, s: String) { c.beginText(); c.setFont(PDType1Font.HELVETICA, 12f); c.newLineAtOffset(x, y); c.showText(s); c.endText() }
                write(72f, 760f, "Prices of the year")
                listOf("Pen" to "1.00", "Paper" to "4.50", "Ink" to "19.00").forEachIndexed { i, (a, b) -> write(72f, 700f - i * 18, a); write(300f, 700f - i * 18, b) }
            }
            d.save(f)
        }
        val page = OwnText.of(f).single()!!
        assertEquals("Prices of the year\nPen\t1.00\nPaper\t4.50\nInk\t19.00", page.text)
        assertEquals(TextSource.SEEN, page.source)
        assertEquals(72f / PDRectangle.A4.width, page.parts[0].box.left, .005f)
    }

    @Test
    fun theTextAsWordTextAndPdf() {
        val pages = listOf(read.copy(parts = read.parts.map { if (it is TextTable) it.merge(0..0, 0..1) else it }), null, TextPage(emptyList(), TextSource.PHONE), TextPage(listOf(TextPiece(0, Box(0f, 0f, 1f, 1f), "<second> & last\nשלום")), TextSource.AI))
        TextFiles.writeText(pages, file("text.txt"))
        assertEquals("Grüße, Привет, 你好\nOne 1.00\nTwo\t2.00\nThree\t3.00\n\n<second> & last\nשלום\n", file("text.txt").readText())
        TextFiles.writeWord(pages, file("text.docx"))
        assertTrue(runBlocking { DocText.read(app, file("text.docx")) }.single().contains("<second> & last"))
        val html = TextFiles.html(pages)
        assertEquals(2, html.split("class=\"page\"").size - 1)
        assertTrue(html.contains("colspan=\"2\">One 1.00</td>") && html.contains("&lt;second&gt; &amp; last<br>שלום"))
        runBlocking { TextFiles.writePdf(app, pages, file("text.pdf")) }
        assertTrue(OwnText.of(file("text.pdf")).single()!!.text.contains("second"))
    }

    @Test
    fun handwritingIsCoveredAndTyped() {
        val from = file("hand.pdf")
        PDDocument().use { d -> repeat(2) { d.addPage(PDPage(PDRectangle.A4)) }; d.save(from) }
        val hand = TextPage(listOf(TextPiece(0, Box(.1f, .1f, .6f, .14f), "Dear Ann", hand = true), TextPiece(1, Box(.1f, .2f, .6f, .24f), "printed")), TextSource.AI)
        val steps = mutableListOf<Pair<Int, Int>>()
        TypedPages.write(from, file("typed.pdf"), listOf(hand, read)) { a, b -> steps += a to b }
        assertEquals("only the page with handwriting", listOf(0 to 1), steps)
        assertEquals(listOf(hand.text, read.text), OwnText.of(file("typed.pdf")).map { it!!.text })

        val b = Bitmap.createBitmap(1000, 1400, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFFFFEEAA.toInt()) }
        for (x in 150..550) for (y in 150..180) b.setPixel(x, y, Color.BLUE)
        val t = TypedPages.typed(b, hand)
        assertFalse("the writing is gone", (150..550).any { x -> (145..190).any { y -> t.getPixel(x, y) == Color.BLUE } })
        assertEquals("in the paper's colour", 0xFFFFEEAA.toInt(), t.getPixel(590, 142))
        assertTrue("typed instead", (100..400).any { x -> (140..196).any { y -> Color.luminance(t.getPixel(x, y)) < .2f } })
    }

    /** Notes and fields are drawn over the page: the old writing would stand on the typed letters. */
    @Test
    fun oldWritingInNotesAndFieldsGoesIntoThePicture() {
        val from = file("notes.pdf")
        PDDocument().use { d ->
            val page = PDPage(PDRectangle.A4).also(d::addPage)
            fun look(red: Float, blue: Float) = PDAppearanceDictionary().also { a ->
                a.setNormalAppearance(PDAppearanceStream(d).also { s ->
                    s.bBox = PDRectangle(100f, 20f)
                    s.resources = PDResources()
                    PDPageContentStream(d, s).use { it.setNonStrokingColor(red, 0f, blue); it.addRect(0f, 0f, 100f, 20f); it.fill() }
                })
            }
            fun ink(top: Float) = PDAnnotationMarkup().also { it.cosObject.setName(COSName.SUBTYPE, "Ink"); it.rectangle = PDRectangle(100f, 842 - top, 100f, 20f); it.appearance = look(0f, 1f) }
            val form = PDAcroForm(d).also { d.documentCatalog.acroForm = it }
            val field = PDTextField(form).also { it.partialName = "name"; it.cosObject.setString(COSName.V, "Ann") }
            field.widgets.single().run { rectangle = PDRectangle(100f, 442f, 100f, 20f); appearance = look(1f, 0f); this.page = page }
            form.fields = listOf(field)
            val link = PDAnnotationLink().also { it.rectangle = PDRectangle(300f, 300f, 50f, 20f); it.action = PDActionURI().also { a -> a.uri = "https://example.org" } }
            // One under the typed line, one elsewhere on the page.
            page.annotations = listOf(ink(110f), ink(300f), link, field.widgets.single())
            PDPage(PDRectangle.A4).also(d::addPage).annotations = listOf(ink(300f))
            d.save(from)
        }
        val hand = TextPage(listOf(TextPiece(0, Box(.1f, .1f, .6f, .14f), "Dear Ann", hand = true)), TextSource.AI)
        TypedPages.write(from, file("notes-typed.pdf"), listOf(hand, null)) { _, _ -> }
        PDDocument.load(file("notes-typed.pdf")).use { d ->
            assertEquals("only the link is left", listOf("Link"), d.getPage(0).annotations.map { it.subtype })
            assertEquals("not on the page without handwriting", listOf("Ink"), d.getPage(1).annotations.map { it.subtype })
            assertEquals(0, d.documentCatalog.acroForm.fields.size)
        }
        val b = PdfPictures.use(file("notes-typed.pdf")) { it.draw(0, 1f) }
        fun blue(x: Int, y: Int) = b.getPixel(x, y).let { Color.blue(it) > 200 && Color.red(it) < 90 }
        assertFalse("covered", blue(190, 108))
        assertTrue("what isn't handwriting stays to be seen", blue(150, 290))
        assertTrue(b.getPixel(150, 390).let { Color.red(it) > 200 && Color.blue(it) < 90 })
        assertFalse(File(file("notes-typed.pdf").path + ".cut").exists())
    }

    @Test
    fun whatCanBeSeenStays() {
        PdfTools.init(ApplicationProvider.getApplicationContext())
        // A page number on a scan: too little to count as the page's text, but it is printed there.
        val from = Letters.typed(File(tmp.root, "number.pdf"), "Page 12")
        val out = File(tmp.root, "out.pdf")
        fun read(text: String) = mapOf(0 to TextPage(listOf(TextPiece(0, Box(0.1f, 0.5f, 0.6f, 0.52f), text)), TextSource.PHONE))
        SearchText.write(from, out, read("first words"))
        SearchText.write(out, from, read("other words"))
        assertEquals("Page 12\nother words", OwnText.of(from).single()!!.text)
    }
}
