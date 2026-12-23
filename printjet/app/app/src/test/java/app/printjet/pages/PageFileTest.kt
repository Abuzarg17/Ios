package app.printjet.pages

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.test.core.app.ApplicationProvider
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.PdfStamp
import app.printjet.pdftools.PdfTools
import app.printjet.pdftools.Watermark
import app.printjet.pdftools.fit
import app.printjet.scan.Corners
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentNameDictionary
import com.tom_roush.pdfbox.pdmodel.PDEmbeddedFilesNameTreeNode
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification
import com.tom_roush.pdfbox.pdmodel.common.filespecification.PDEmbeddedFile
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitRectangleDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitWidthDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The PDFs that the Pages tool writes, opened again. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PageFileTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var id = 0L

    @Before
    fun setUp() = PdfTools.init(app)

    /** Pages that say "alpha", "bravo"…, all with the same picture. */
    private fun words(name: String, vararg words: String, turn: (Int) -> Int = { 0 }): File = File(tmp.root, "$name.pdf").also { f ->
        PDDocument().use { d ->
            val noise = java.util.Random(1)
            val picture = LosslessFactory.createFromImage(d, Bitmap.createBitmap(IntArray(200 * 200) { noise.nextInt() or (0xFF shl 24) }, 200, 200, Bitmap.Config.ARGB_8888))
            words.forEachIndexed { i, word ->
                val page = PDPage(PDRectangle(600f, 800f)).also { it.rotation = turn(i) }
                d.addPage(page)
                PDPageContentStream(d, page).use { c ->
                    c.drawImage(picture, 400f, 100f, 50f, 50f)
                    c.beginText(); c.setFont(PDType1Font.HELVETICA, 24f); c.newLineAtOffset(100f, 700f); c.showText(word); c.endText()
                }
            }
            d.save(f)
        }
    }

    private fun edit(file: File): PagesEdit = PageFile.read(file).let { found ->
        PagesEdit(file, found.parts.mapIndexed { i, p -> EditPage(++id, p, back = found.backs[i]) }, found.numbering, found.footer, found.mark, found.mixed)
    }

    private fun PagesEdit.save(name: String): File = File(tmp.root, "$name.pdf").also { f ->
        PageFile.write(app, this, f)
        System.getenv("KEEP")?.let { f.copyTo(File(it, "$name.pdf"), overwrite = true) }
    }

    private fun texts(f: File): List<String> = PDDocument.load(f).use { d ->
        (1..d.numberOfPages).map { n -> PDFTextStripper().apply { sortByPosition = true; startPage = n; endPage = n }.getText(d).trim().lines().joinToString(" ") { it.trim() } }
    }

    private class Spot(val text: String, val x: Float, val y: Float, val size: Float, val end: Float)

    /** Every line on a page with its place from the left upper corner as shown. */
    private fun spots(f: File, page: Int): List<Spot> = PDDocument.load(f).use { d ->
        val out = ArrayList<Spot>()
        object : PDFTextStripper() {
            override fun writeString(text: String, at: List<TextPosition>) {
                out += Spot(text, at[0].xDirAdj, at[0].yDirAdj, kotlin.math.abs(at[0].yScale), at.last().xDirAdj + at.last().widthDirAdj)
            }
        }.apply { startPage = page + 1; endPage = page + 1; getText(d) }
        out
    }

    /** Everything in the file, unpacked. */
    private fun raw(f: File): String = PDDocument.load(f).use { d ->
        d.document.objects.joinToString("\n") { o ->
            val b = o.`object`
            "$b " + ((b as? COSStream)?.createInputStream()?.use { String(it.readBytes(), Charsets.ISO_8859_1) } ?: "")
        }
    }

    @Test
    fun aNewOrderKeepsTextAndSharesPictures() {
        val from = words("a", "alpha", "bravo", "charlie", "delta")
        val e = edit(from)
        val (a, b, c, d) = e.pages
        val out = e.copy(pages = listOf(d, b.copy(turn = 90), a, c, b.copy(id = 99))).save("order")
        assertEquals(listOf("delta", "bravo", "alpha", "charlie", "bravo"), texts(out))
        fun pictures(f: File) = PDDocument.load(f).use { doc -> doc.document.objects.count { (it.`object` as? COSDictionary)?.getCOSName(COSName.SUBTYPE) == COSName.IMAGE } }
        assertEquals("the picture is in the file once", pictures(from), pictures(out))
        PDDocument.load(out).use { doc -> assertEquals(listOf(0, 90, 0, 0, 0), doc.pages.map { it.rotation }) }
        assertTrue("${out.length()} of ${from.length()}", out.length() < from.length() * 1.1)
    }

    @Test
    fun filesAttachedToThePdfStayAlsoWithAPassword() {
        val from = words("attached", "alpha", "bravo")
        PDDocument.load(from).use { d ->
            val file = PDEmbeddedFile(d, "a,b\n1,2".byteInputStream()).also { it.subtype = "text/csv" }
            val spec = PDComplexFileSpecification().also { it.file = "table.csv"; it.embeddedFile = file }
            d.documentCatalog.names = PDDocumentNameDictionary(d.documentCatalog).also { n -> n.embeddedFiles = PDEmbeddedFilesNameTreeNode().also { it.names = mapOf("table.csv" to spec) } }
            d.save(from)
        }
        fun attached(f: File) = PDDocument.load(f).use { d -> d.documentCatalog.names?.embeddedFiles?.names.orEmpty().mapValues { (_, s) -> String(s.embeddedFile.toByteArray()) } }
        assertEquals(mapOf("table.csv" to "a,b\n1,2"), attached(from))
        val (locked, open, again, last) = listOf("locked", "open", "again", "last").map { File(tmp.root, "$it.pdf") }
        PdfTools.protect(from, locked, "secret")
        PdfTools.unlock(locked, open, "secret")
        val out = edit(open).let { e -> e.copy(pages = e.pages.drop(1), numbering = Numbering()) }.save("changed")
        PdfTools.protect(out, again, "secret")
        PdfTools.unlock(again, last, "secret")
        assertEquals(mapOf("table.csv" to "a,b\n1,2"), attached(last))
        // At the end of another document that has files of its own, too.
        val both = File(tmp.root, "both.pdf")
        PdfTools.merge(listOf(words("other", "charlie"), last), both)
        assertEquals(mapOf("table.csv" to "a,b\n1,2"), attached(both))
    }

    @Test
    fun whatIsLeftOutIsGoneAndWhatStaysKeepsItsLinksAndFields() {
        val from = words("b", "alpha", "bravo", "charlie")
        PDDocument.load(from).use { d ->
            fun link(from: Int, to: Int) = d.getPage(from).let { p ->
                p.annotations = p.annotations + PDAnnotationLink().also { l -> l.rectangle = PDRectangle(10f, 10f, 50f, 20f); l.destination = PDPageFitDestination().also { it.page = d.getPage(to) } }
            }
            link(0, 1); link(0, 2)
            val form = PDAcroForm(d).also { d.documentCatalog.acroForm = it }
            form.setNeedAppearances(true)
            for ((page, name) in listOf(0 to "stays", 1 to "secretfield")) {
                val field = PDTextField(form).also { it.partialName = name; it.cosObject.setString(COSName.V, "value of $name") }
                field.widgets[0].let { w -> w.rectangle = PDRectangle(100f, 300f, 100f, 20f); w.page = d.getPage(page); d.getPage(page).let { it.annotations = it.annotations + w } }
                form.fields = form.fields + field
            }
            d.documentCatalog.documentOutline = PDDocumentOutline().also { o ->
                for (i in 0..2) o.addLast(PDOutlineItem().also { it.title = "Chapter $i"; it.setDestination(d.getPage(i)) })
            }
            d.save(from)
        }
        val e = edit(from)
        val out = e.copy(pages = listOf(e.pages[2], e.pages[0])).save("left-out")
        assertEquals(listOf("charlie", "alpha"), texts(out).map { it.substringBefore(" ") })
        val all = raw(out)
        assertFalse("its text", "bravo" in all)
        assertFalse("its fields", "secretfield" in all)
        PDDocument.load(out).use { d ->
            assertEquals(listOf("stays"), d.documentCatalog.acroForm.fields.map { it.partialName })
            val links = d.getPage(1).annotations.filterIsInstance<PDAnnotationLink>()
            assertEquals("one link still leads to the page called charlie", listOf(0), links.mapNotNull { (it.destination as? PDPageFitDestination)?.page }.map { d.pages.indexOf(it) })
            val chapters = d.documentCatalog.documentOutline.children().map { it.title to it.findDestinationPage(d)?.let(d.pages::indexOf) }
            assertEquals("no bookmark to the page left out", listOf<Pair<String, Int?>>("Chapter 0" to 1, "Chapter 2" to 0), chapters)
            assertEquals(2, d.documentCatalog.documentOutline.openCount)
        }
    }

    @Test
    fun pagesOfOtherFilesAreAdded() {
        val e = edit(words("c", "alpha", "bravo"))
        val other = edit(words("d", "xray", "yankee", "zulu"))
        val blank = PageSources.blank(PageSize.A5, File(tmp.root, "blank.pdf"))
        val out = e.copy(pages = e.pages + other.pages.drop(1) + EditPage(50, blank)).save("added")
        assertEquals(listOf("alpha", "bravo", "yankee", "zulu", ""), texts(out))
        assertFalse("xray" in raw(out))
        PDDocument.load(out).use { d -> d.getPage(4).mediaBox.let { assertEquals(5.83f * 72, it.width, 0.1f); assertEquals(8.27f * 72, it.height, 0.1f) } }
    }

    @Test
    fun numbersStandWhereTheyShouldWhateverWayAPageIsStored() {
        val out = edit(words("e", "a", "b", "c", "d") { it * 90 }).copy(numbering = Numbering(NumberFormat.OF, side = Side.RIGHT, color = 0xFFCB160D.toInt())).save("numbers")
        for (page in 0..3) {
            val (w, h) = if (page % 2 == 0) 600f to 800f else 800f to 600f
            val n = spots(out, page).single { it.text.startsWith("Page") }
            assertEquals("Page ${page + 1} of 4", n.text)
            assertEquals("5 % from the right", w * 0.95f, n.end, 1f)
            assertEquals("64 / 2500 of the height", 64 * h / 2500, n.size, 0.05f)
            assertTrue("at the bottom: ${n.y} of $h", n.y > h * 0.94f && n.y < h * 0.97f)
        }
        val top = edit(words("f", "a", "b", "c")).copy(numbering = Numbering(size = 100, top = true, first = false)).save("numbers-top")
        assertEquals(listOf("a", "2 b", "3 c"), texts(top))
        spots(top, 1).first { it.text == "2" }.let { assertEquals(30f, it.x, 1f); assertTrue(it.y < 800 * 0.08f); assertEquals(32f, it.size, 0.05f) }
    }

    @Test
    fun numbersAreRightAgainAfterTheFileIsOpenedAndChanged() {
        val first = edit(words("g", "alpha", "bravo", "charlie")).copy(numbering = Numbering(NumberFormat.OF, side = Side.CENTRE), footer = Footer("Made by us", bold = true, first = false)).save("g1")
        assertEquals(listOf("alpha Page 1 of 3", "bravo Made by us Page 2 of 3", "charlie Made by us Page 3 of 3"), texts(first))
        val again = edit(first)
        assertEquals(Numbering(NumberFormat.OF, side = Side.CENTRE), again.numbering)
        assertEquals(Footer("Made by us", bold = true, first = false), again.footer)
        assertEquals("the copy to work on has none", listOf("alpha", "bravo", "charlie"), texts(first))
        val second = again.copy(pages = listOf(again.pages[2], again.pages[0])).save("g2")
        assertEquals(listOf("charlie Page 1 of 2", "alpha Made by us Page 2 of 2"), texts(second))
        // Also when Split has written the pages anew.
        val split = File(tmp.root, "split.pdf")
        PdfTools.extract(second, listOf(listOf(1)), listOf(split))
        assertEquals("alpha Made by us Page 2 of 2", texts(split).single())
        val part = edit(split)
        assertEquals(NumberFormat.OF, part.numbering?.format)
        assertEquals(listOf("alpha"), texts(split))
        assertEquals("nothing left on it", listOf("alpha"), texts(part.copy(numbering = null, footer = null).save("g3")))
    }

    @Test
    fun aFooterInAnyScriptIsNeverDropped() {
        val out = edit(words("h", "a", "b")).copy(footer = Footer("नमस्ते दुनिया")).save("script")
        PDDocument.load(out).use { d ->
            val stamp = d.getPage(0).resources.getXObject(COSName.getPDFName("PJStamp")) as PDFormXObject
            assertEquals("drawn as a picture", 1, stamp.resources.xObjectNames.count())
        }
    }

    @Test
    fun theFooterWrapsStaysInItsFrameAndOutOfTheNumbersWay() {
        val s = StampSetter(app)
        val long = Footer("one two three four five six seven eight nine ten eleven twelve", size = 100)
        val alone = s.on(1, 9, 600f, 800f, null, long.framed(0.3f, 0.7f).copy(lines = 4))
        assertEquals(4, alone.lines.size)
        assertTrue("it says that there is more", alone.cut && alone.lines.last().text.endsWith("…"))
        assertTrue(alone.lines.all { it.x >= 0.3f * 600 - 0.1f && it.x + it.width <= 0.7f * 600 + 0.1f })
        val both = s.on(1, 9, 600f, 800f, Numbering(), Footer("Short"))
        val (number, footer) = both.lines
        assertTrue("above the number: ${footer.baseline} and ${number.baseline}", footer.baseline < number.baseline - number.size)
        val apart = s.on(1, 9, 600f, 800f, Numbering(side = Side.RIGHT), Footer("Short"))
        assertEquals(apart.lines[0].baseline, apart.lines[1].baseline, 0.01f)
        Footer().framed(0.6f, 0.4f).let { assertEquals("at most 30 % from the edge", 0.3f, it.left, 0f); assertEquals("and at least 30 % wide", 0.4f, it.width, 0.001f) }
        assertEquals(listOf("abc", "def", "g h") to false, StampSetter.wrap("abcdefg h", 4) { 3 })
        assertEquals(listOf("a", "", "b") to false, StampSetter.wrap("a\n\nb", 4) { 3 })
        assertEquals("not between the halves of one character", listOf("a", "😀") to false, StampSetter.wrap("a😀", 4) { if (it == "😀") 2 else 2 })
    }

    @Test
    fun aCropKeepsTheTextAndCountsFromThePageAsShown() {
        val e = edit(words("i", "a", "b") { it * 90 })
        val frame = Corners(Offset(60f, 40f), Offset(300f, 40f), Offset(300f, 360f), Offset(60f, 360f))
        val out = e.edited(e.pages.map { it.id }.toSet()) { it.copy(crop = Crop(frame), turn = 90) }.save("crop")
        PDDocument.load(out).use { d ->
            assertEquals(listOf(90, 180), d.pages.map { it.rotation })
            val (upright, lying) = d.pages.map { it.cropBox }
            assertEquals(listOf(60f, 440f, 240f, 320f), upright.run { listOf(lowerLeftX, lowerLeftY, width, height) })
            // Shown turned clockwise: its left is the stored bottom, its top the stored left.
            assertEquals(listOf(40f, 60f, 320f, 240f), lying.run { listOf(lowerLeftX, lowerLeftY, width, height) })
        }
        assertEquals(listOf("a", "b"), texts(out))
        assertEquals(320f to 240f, e.pages[0].copy(crop = Crop(frame), turn = 90).shown)
    }

    @Test
    fun anotherPaperIsFilledOrKeepsTheShape() {
        val from = words("j", "a", "b")
        PDDocument.load(from).use { d ->
            val p = d.getPage(0)
            p.annotations = p.annotations + PDAnnotationLink().also { it.rectangle = PDRectangle(300f, 400f, 60f, 80f) }
            d.save(from)
        }
        val e = edit(from)
        val out = e.copy(pages = listOf(e.pages[0].copy(size = PageSize.LEGAL), e.pages[0].copy(id = 7, size = PageSize.CARD, turn = 90), e.pages[1].copy(size = PageSize.LEGAL, fit = true))).save("paper")
        PDDocument.load(out).use { d ->
            val (w, h) = PageSize.LEGAL.width to PageSize.LEGAL.height
            assertEquals(listOf(w, h), d.getPage(0).mediaBox.run { listOf(width, height) })
            val link = d.getPage(0).annotations.single().rectangle
            assertEquals(w / 2, link.lowerLeftX, 0.1f); assertEquals(h / 2, link.lowerLeftY, 0.1f); assertEquals(w / 10, link.width, 0.1f)
            // Turned, it lies: 3.75 by 2.25 inches as shown.
            assertEquals(90, d.getPage(1).rotation)
            assertEquals(PageSize.CARD.height to PageSize.CARD.width, e.pages[0].copy(size = PageSize.CARD, turn = 90).shown)
            assertEquals(PageSize.CARD.width, d.getPage(1).mediaBox.width, 0.1f)
        }
        // "a" stood at 100 of 600 and 100 of 800 from the top.
        spots(out, 0).single().let { assertEquals(PageSize.LEGAL.width / 6, it.x, 0.5f); assertEquals(PageSize.LEGAL.height / 8, it.y, 0.5f) }
        val k = PageSize.LEGAL.width / 600
        spots(out, 2).single().let { assertEquals(100 * k, it.x, 0.5f); assertEquals((PageSize.LEGAL.height - 800 * k) / 2 + 100 * k, it.y, 0.5f) }
    }

    @Test
    fun whatLinksLeadToGoesAlongToTheNewPaper() {
        val from = words("targets", "a", "b")
        PDDocument.load(from).use { d ->
            val page = d.getPage(0)
            // Half as high as the page, and a fifth of its width.
            val exact = PDPageXYZDestination().also { it.page = page; it.left = 120; it.top = 400; it.zoom = 2f }
            d.documentCatalog.documentOutline = PDDocumentOutline().also { o ->
                o.addLast(PDOutlineItem().also { it.title = "Exact"; it.destination = exact })
                o.addLast(PDOutlineItem().also { it.title = "Same one"; it.destination = exact })
                o.addLast(PDOutlineItem().also { it.title = "Elsewhere"; it.destination = PDPageXYZDestination().also { to -> to.page = d.getPage(1); to.top = 400 } })
            }
            val across = PDPageFitWidthDestination().also { it.page = page; it.top = 200 }
            val part = PDPageFitRectangleDestination().also { it.page = page; it.left = 60; it.bottom = 80; it.right = 300; it.top = 800 }
            d.getPage(1).annotations = listOf(
                PDAnnotationLink().also { it.rectangle = PDRectangle(9f, 9f); it.action = PDActionGoTo().also { a -> a.destination = across } },
                PDAnnotationLink().also { it.rectangle = PDRectangle(9f, 9f); it.destination = part }
            )
            // Its points are twice as large as usual, for this page.
            page.cosObject.setInt(COSName.getPDFName("UserUnit"), 2)
            d.save(from)
        }
        val e = edit(from)
        val out = e.copy(pages = listOf(e.pages[0].copy(size = PageSize.LEGAL), e.pages[1])).save("targets-legal")
        val (w, h) = PageSize.LEGAL.width to PageSize.LEGAL.height
        fun numbers(d: PDDestination) = (d.cosObject as COSArray).let { a -> (2 until a.size()).map { (a.getObject(it) as? COSNumber)?.floatValue()?.let(Math::round) } }
        PDDocument.load(out).use { d ->
            assertEquals("the paper that was asked for", listOf(w, h, 1f), d.getPage(0).run { listOf(mediaBox.width, mediaBox.height, userUnit) })
            val marks = d.documentCatalog.documentOutline.children().toList()
            val exact = listOf(w / 5, h / 2).map(Math::round) + 2
            assertEquals(listOf(exact, exact, listOf(null, 400, null)), marks.map { numbers(it.destination).let { n -> List(3) { i -> n.getOrNull(i) } } })
            val (across, part) = d.getPage(1).annotations.map { it as PDAnnotationLink }
            assertEquals(listOf(Math.round(h / 4)), numbers((across.action as PDActionGoTo).destination))
            assertEquals(listOf(w / 10, h / 10, w / 2, h).map(Math::round), numbers(part.destination))
        }
    }

    @Test
    fun aBackgroundKeepsTheTextAndComesOffAgain() {
        val e = edit(words("k", "alpha", "bravo", "charlie"))
        val out = e.copy(pages = listOf(e.pages[0].copy(back = Background.Paper.VINTAGE), e.pages[1].copy(back = Background.Plain(0xFF5E9D33.toInt())), e.pages[2]), numbering = Numbering()).save("background")
        assertEquals(listOf("alpha 1", "bravo 2", "charlie 3"), texts(out))
        PDDocument.load(out).use { d ->
            // The mask is what the page draws, on white; seen in pdfium, poppler and MuPDF, as PdfBox's own drawing knows no masks.
            fun drawing(page: Int) = d.getPage(page).resources.getXObject(COSName.getPDFName("PJBack")) as PDFormXObject
            val mask = drawing(0).resources.let { r -> r.getExtGState(r.extGStateNames.single()).cosObject.getCOSDictionary(COSName.SMASK) }
            assertEquals(COSName.LUMINOSITY, mask.getCOSName(COSName.S))
            val content = (mask.getDictionaryObject(COSName.G) as COSStream).createInputStream().use { String(it.readBytes()) }
            assertTrue("white, and then the page in its own colours", content.startsWith("q 1 1 1 rg 0.0 0.0 600.0 800.0 re f Q"))
            assertTrue("Tj" in content)
            val sheet = drawing(0).resources.let { r -> r.getXObject(r.xObjectNames.single()) }
            assertFalse("a mask of its own would switch this one off", sheet.cosObject.containsKey(COSName.SMASK))
        }
        val again = edit(out)
        assertEquals(listOf(Background.Paper.VINTAGE, Background.Plain(0xFF5E9D33.toInt()), null), again.pages.map { it.back })
        val off = again.copy(pages = again.pages.map { it.copy(back = null) }, numbering = null).save("background-off")
        assertFalse("PJBack" in raw(off))
    }

    @Test
    fun onlyBrightPointsBecomePaper() {
        val b = Bitmap.createBitmap(4, 1, Bitmap.Config.ARGB_8888)
        listOf(Color.WHITE, Color.rgb(231, 231, 231), Color.rgb(228, 228, 228), Color.BLACK).forEachIndexed { x, c -> b.setPixel(x, 0, c) }
        val green = 0xFF5E9D33.toInt()
        PagePapers.replaceWhite(b, Background.Plain(green))
        assertEquals(listOf(green, green, Color.rgb(228, 228, 228), Color.BLACK), (0..3).map { b.getPixel(it, 0) })
        assertEquals(listOf("Book", "Vintage", "Paper", "Beige", "Watercolour", "Pink"), Background.Paper.entries.map { it.label })
        for (p in Background.Paper.entries) assertEquals(p, Background.read(Background.write(p)))
        System.getenv("KEEP")?.let { dir -> for (p in Background.Paper.entries) File(dir, "paper-$p.png").outputStream().use { PagePapers.sheet(p).compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    @Test
    fun addedPagesGetTheWatermarkOfTheDocument() {
        val marked = File(tmp.root, "marked.pdf")
        PdfStamp.watermark(app, words("l", "alpha", "bravo"), marked, Watermark("COPY"))
        val e = edit(marked)
        assertEquals("COPY", e.mark?.text)
        val blank = PageSources.blank(PageSize.A4, File(tmp.root, "blank.pdf"))
        val out = e.copy(pages = e.pages + EditPage(9, blank)).save("watermark")
        PDDocument.load(out).use { d ->
            assertEquals("one watermark on each page", listOf(1, 1, 1), d.pages.map { p -> p.resources.xObjectNames.count { p.resources.isWatermark(it) } })
        }
        val some = File(tmp.root, "some.pdf")
        PdfStamp.watermark(app, words("m", "alpha", "bravo"), some, Watermark("COPY", pages = setOf(0)))
        assertNull("only on some pages", edit(some).mark)
    }

    private fun com.tom_roush.pdfbox.pdmodel.PDResources.isWatermark(name: COSName) = getXObject(name).cosObject.containsKey("PrintJetWatermark")

    @Test
    fun aTiltedFrameBecomesAStraightPicture() {
        val part = edit(words("n", "alpha")).pages[0].part
        val tilted = Corners(Offset(80f, 60f), Offset(330f, 90f), Offset(300f, 340f), Offset(50f, 310f))
        assertFalse(Crop.isStraight(tilted))
        assertTrue(Crop.isStraight(Corners(Offset(80f, 60f), Offset(330f, 64f), Offset(332f, 340f), Offset(78f, 338f))))
        val flat = PageSources.straightened(app, part, tilted, File(tmp.root, "flat.pdf"))
        assertEquals(tilted.width, flat.width, 0.1f)
        val e = PagesEdit(part.file, listOf(EditPage(1, part, crop = Crop(tilted, flat))))
        val out = e.save("tilted")
        assertEquals("a picture: no text any more", listOf(""), texts(out))
        assertFalse("alpha" in raw(out))
        PDDocument.load(out).use { d -> assertEquals(tilted.width, d.getPage(0).mediaBox.width, 0.1f) }
    }

    @Test
    fun threeHundredPagesAreWrittenQuickly() {
        val e = edit(words("o", *Array(300) { "page$it" }))
        val start = System.nanoTime()
        val out = e.copy(pages = e.pages.reversed(), numbering = Numbering(), footer = Footer("Footer")).save("many")
        val seconds = (System.nanoTime() - start) / 1e9
        assertEquals(300, PdfPictures.use(out) { it.count })
        assertTrue("$seconds s", seconds < 30)
    }

    @Test
    fun picturesFollowTheEdit() {
        val e = edit(words("p", "alpha"))
        val pictures = PagePictures()
        fun of(p: EditPage) = kotlinx.coroutines.runBlocking { pictures.of(p, 400)!! }
        assertEquals(300 to 400, of(e.pages[0]).run { width to height })
        assertEquals(400 to 300, of(e.pages[0].copy(turn = 90)).run { width to height })
        val frame = Corners(Offset(0f, 0f), Offset(300f, 0f), Offset(300f, 200f), Offset(0f, 200f))
        val cut = of(e.pages[0].copy(crop = Crop(frame), back = Background.Plain(Color.RED)))
        assertEquals(400f / 266, cut.width / cut.height.toFloat(), 0.02f)
        assertEquals(Color.RED, cut.getPixel(2, 2))
        assertEquals(PdfPictures.use(e.base) { it.fit(0, 400) }.height, 400)
    }

    /** On another paper, a page's drawings are written beside those it gets here: none may take the other's place. */
    @Test
    fun aPaperSizeGoesWithNumbersFooterBackgroundAndWatermark() {
        val marked = File(tmp.root, "all-marked.pdf")
        PdfStamp.watermark(app, words("q", "alpha", "bravo"), marked, Watermark("COPY"))
        val e = edit(marked)
        val sized = e.copy(pages = e.pages.map { it.copy(size = PageSize.LEGAL, back = Background.Paper.VINTAGE) }, numbering = Numbering(NumberFormat.OF, side = Side.RIGHT), footer = Footer("Made up"))
        val out = sized.save("all")
        assertEquals(listOf("alpha Made up Page 1 of 2", "bravo Made up Page 2 of 2"), texts(out))
        fun names(d: PDDocument, page: Int) = d.getPage(page).resources.xObjectNames.map { it.name }.toSet()
        PDDocument.load(out).use { d -> assertTrue("${names(d, 0)}", names(d, 0).containsAll(listOf("PJPage", "PJStamp", "PJBack"))) }
        // And once more, from what was written: everything comes off, and the watermark is still known.
        val again = edit(out)
        assertEquals(listOf("alpha", "bravo"), texts(out))
        assertEquals("COPY", again.mark?.text)
        val twice = again.copy(pages = again.pages.map { it.copy(size = PageSize.A4) }).save("all-twice")
        assertEquals(listOf("alpha Made up Page 1 of 2", "bravo Made up Page 2 of 2"), texts(twice))
        PDDocument.load(twice).use { d -> assertEquals("one watermark", 1, PdfStamp.marksOn(d.getPage(0)).size) }
    }

    /** A document with a chapter for each page, an attachment and a description that says what is on "secret". */
    private fun chaptered(name: String, vararg words: String): File = words(name, *words).also { f ->
        PDDocument.load(f).use { d ->
            d.documentCatalog.documentOutline = PDDocumentOutline().also { o ->
                words.forEachIndexed { i, w -> o.addLast(PDOutlineItem().also { it.title = "About $w"; it.setDestination(d.getPage(i)) }) }
                // One heading with two below it.
                o.addLast(PDOutlineItem().also { top ->
                    top.title = "Part of ${words[1]}"
                    top.setDestination(d.getPage(1))
                    for (i in 0..1) top.addLast(PDOutlineItem().also { it.title = "In ${words[i]}"; it.setDestination(d.getPage(i)) })
                    top.openNode()
                })
            }
            d.documentInformation.title = "All about ${words[1]}"
            d.documentInformation.author = "A made-up author"
            d.documentCatalog.names = com.tom_roush.pdfbox.pdmodel.PDDocumentNameDictionary(d.documentCatalog).also { n ->
                n.cosObject.setItem(COSName.getPDFName("EmbeddedFiles"), COSDictionary().also { it.setString(COSName.F, "attached secret") })
            }
            d.save(f)
        }
    }

    @Test
    fun aNewDocumentOfSomePagesTellsNothingAboutTheOthers() {
        val e = edit(chaptered("r", "alpha", "secret", "charlie")).copy(numbering = Numbering(NumberFormat.OF), footer = Footer("Made up"))
        val out = List(2) { File(tmp.root, "part$it.pdf") }
        PageFile.parts(app, e.copy(pages = e.pages.map { it.copy(back = Background.Plain(0xFF5E9D33.toInt()), size = PageSize.A5) }), listOf(setOf(e.pages[2].id, e.pages[0].id), setOf(e.pages[2].id)), out)
        assertEquals(listOf("alpha Made up Page 1 of 2", "charlie Made up Page 2 of 2"), texts(out[0]).map { it.trim() })
        assertEquals(listOf("charlie Made up Page 1 of 1"), texts(out[1]))
        for (f in out) {
            assertFalse("secret" in raw(f))
            PDDocument.load(f).use { d ->
                assertNull(d.documentCatalog.documentOutline)
                assertNull(d.documentCatalog.names)
                assertNull(d.documentInformation.title)
                assertNull(d.documentInformation.author)
                assertEquals(PageSize.A5.width, d.getPage(0).mediaBox.width, 0.1f)
            }
        }
        assertEquals("nothing else is left behind", emptyList<String>(), tmp.root.list().orEmpty().filter { it.endsWith(".all") || it.endsWith(".part") })
    }

    @Test
    fun workThatStopsLeavesNoFiles() {
        val e = edit(words("s", "alpha", "bravo", "charlie"))
        val out = List(3) { File(tmp.root, "stop$it.pdf") }
        var files = 0
        val stopped = runCatching { PageFile.parts(app, e, e.pages.map { setOf(it.id) }, out) { if (files++ == 2) error("enough") } }
        assertEquals("enough", stopped.exceptionOrNull()?.message)
        assertTrue(out.none { it.exists() })
    }

    @Test
    fun bookmarksGoWithTheirPagesAndHeadingsStay() {
        val e = edit(chaptered("t", "alpha", "secret", "charlie"))
        val out = e.copy(pages = listOf(e.pages[0], e.pages[2])).save("bookmarks")
        PDDocument.load(out).use { d ->
            val top = d.documentCatalog.documentOutline.children().toList()
            assertEquals("the heading still has one below it", listOf("About alpha", "About charlie", "Part of secret"), top.map { it.title })
            assertEquals(listOf("In alpha"), top[2].children().map { it.title })
            assertNull(top[2].findDestinationPage(d))
            assertEquals(4, d.documentCatalog.documentOutline.openCount)
            assertEquals("the document keeps the rest", "A made-up author", d.documentInformation.author)
        }
    }

    @Test
    fun pagesFromElsewhereLookLikeTheOthers() {
        fun marked(name: String, text: String, pages: Set<Int>? = null) = File(tmp.root, "$name.pdf").also { PdfStamp.watermark(app, words("$name-", "alpha", "bravo"), it, Watermark(text, pages = pages)) }
        fun marks(f: File) = PDDocument.load(f).use { d -> d.pages.map { p -> PdfStamp.marksOn(p).map { it.text } } }
        val other = edit(marked("other", "DRAFT"))
        val copy = edit(marked("copy", "COPY"))
        assertEquals("the document's in place of their own", List(4) { listOf("COPY") }, marks(copy.copy(pages = copy.pages + other.pages).save("one-mark")))
        val plain = edit(words("plain", "alpha"))
        assertEquals("none, as the document", List(3) { emptyList<String>() }, marks(plain.copy(pages = plain.pages + other.pages).save("no-mark")))
        val some = edit(marked("some", "COPY", setOf(0)))
        assertTrue(some.mixed)
        assertEquals("the document has no one look", listOf(listOf("COPY"), emptyList(), listOf("DRAFT"), listOf("DRAFT")), marks(some.copy(pages = some.pages + other.pages).save("mixed")))
    }

    @Test
    fun aPageThatDoesNotSayItIsOneCounts() {
        val f = words("u", "alpha", "bravo", "charlie")
        PDDocument.load(f).use { d -> d.getPage(1).cosObject.removeItem(COSName.TYPE); d.save(f) }
        val e = edit(f)
        assertEquals(3, e.pages.size)
        assertEquals(listOf("charlie", "bravo"), texts(e.copy(pages = listOf(e.pages[2], e.pages[1])).save("no-type")))
    }

    @Test
    fun anEmptyCropBoxIsNone() {
        val f = words("v", "alpha", "bravo")
        PDDocument.load(f).use { d -> d.getPage(0).cosObject.setItem(COSName.CROP_BOX, PDRectangle(0f, 0f, 0f, 0f)); d.save(f) }
        val e = edit(f)
        assertEquals(600f to 800f, e.pages[0].shown)
        val out = e.copy(numbering = Numbering()).save("no-crop")
        assertEquals(listOf("alpha 1", "bravo 2"), texts(out))
        PDDocument.load(out).use { d -> assertEquals(600f, d.getPage(0).cropBox.width, 0f) }
    }

    /** Another app wrote one page anew, with its number in it: no page may have lost its own by then. */
    @Test
    fun numbersThatCannotAllComeOffStay() {
        val f = edit(words("w", "alpha", "bravo", "charlie")).copy(numbering = Numbering()).save("half")
        PDDocument.load(f).use { d ->
            val page = d.getPage(1)
            val content = page.contents.use { String(it.readBytes(), Charsets.ISO_8859_1) }.lines().filterNot { it.startsWith("%PrintJet") }.joinToString("\n")
            page.setContents(com.tom_roush.pdfbox.pdmodel.common.PDStream(d, content.byteInputStream(Charsets.ISO_8859_1)))
            d.save(f)
        }
        val again = edit(f)
        assertNull(again.numbering)
        assertEquals(listOf("alpha 1", "bravo 2", "charlie 3"), texts(f))
    }

    @Test
    fun onlyAnOwnersLimitsCount() {
        val f = words("x", "alpha")
        assertFalse(PageFile.isRestricted(f))
        PDDocument.load(f).use { d ->
            d.protect(com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy("owner", "", com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission()))
            d.save(File(tmp.root, "limits.pdf"))
        }
        assertTrue(PageFile.isRestricted(File(tmp.root, "limits.pdf")))
    }

    @Test
    fun theNumbersFrameMovesThem() {
        val s = StampSetter(app)
        fun number(n: Numbering) = s.on(1, 9, 600f, 800f, n, null).run { lines.single() to numbers!! }
        val line = 64 * 800f / 2500 * 1.2f
        val (low, frame) = number(Numbering())
        val (high, tall) = number(Numbering(lines = 3, margin = 0.2f))
        assertEquals("two lines further in", 2 * line, low.baseline - high.baseline, 0.1f)
        assertEquals(120f, high.x, 0.1f)
        assertEquals(480f, number(Numbering(side = Side.RIGHT, margin = 0.2f)).first.run { x + width }, 0.1f)
        assertEquals("the outer edge stays", frame.bottom, tall.bottom, 0.01f)
        assertEquals(3 * line, tall.height(), 0.1f)
        assertEquals("at the top it goes down", 2 * line, number(Numbering(top = true, lines = 3)).first.baseline - number(Numbering(top = true)).first.baseline, 0.1f)
        val n = Numbering(margin = 0.2f, lines = 3)
        assertEquals(n, Numbering.of(n.toJson()))
        assertEquals("nothing outside the page", 0.3f to 4, Numbering.of(n.copy(margin = 9f, lines = 99).toJson()).run { margin to lines })
    }

    @Test
    fun theFooterBeginsAtItsUpperEdge() {
        val s = StampSetter(app)
        fun first(lines: Int) = s.on(1, 9, 600f, 800f, null, Footer("Short", lines = lines)).run { this.lines[0].baseline - frame!!.top to frame.top }
        val (one, top) = first(1)
        val (three, higher) = first(3)
        assertTrue(higher < top)
        assertEquals("pulling the edge up takes the text along", one, three, 0.01f)
        for (numbers in 1..4) for (lines in 1..4) {
            val (number, footer) = s.on(1, 9, 600f, 800f, Numbering(lines = numbers), Footer("Short", lines = lines)).lines
            assertTrue("$numbers and $lines: never on each other", kotlin.math.abs(number.baseline - footer.baseline) >= number.size)
        }
    }

    @Test
    fun aVeryLongFooterIsSetQuickly() {
        val s = StampSetter(app)
        val start = System.nanoTime()
        repeat(20) { s.on(it, 20, 600f, 800f, null, Footer.of(Footer("words and ".repeat(20_000), lines = 4).toJson())) }
        val seconds = (System.nanoTime() - start) / 1e9
        assertTrue("$seconds s", seconds < 5)
        assertEquals(Footer.LONGEST, Footer.of(Footer("a".repeat(9999)).toJson()).text.length)
    }

    @Test
    fun aWatermarkFromAFileStaysWithinWhatTheToolOffers() {
        val o = Watermark("COPY").toJson().put("size", 1e9).put("opacity", -3).put("spacing", 0)
        Watermark.of(o).let { assertEquals(listOf(144f, 0.05f, 5f), listOf(it.size, it.opacity, it.spacing)) }
    }
}
