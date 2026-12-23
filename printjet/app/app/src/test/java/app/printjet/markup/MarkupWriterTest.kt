package app.printjet.markup

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.test.core.app.ApplicationProvider
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.PdfTools
import app.printjet.pdftools.Signature
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.util.Matrix
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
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

/** What is saved into the PDF: read back as text, as pictures and byte by byte. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class MarkupWriterTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val writer by lazy { MarkupWriter(app, Art(app)) }

    @Before
    fun setUp() = PdfTools.init(app)

    private fun pdf(name: String, make: (PDDocument) -> Unit) = File(tmp.root, name).also { f -> PDDocument().use { make(it); it.save(f) } }

    private fun write(from: File, marks: Marks, name: String = "out.pdf"): File = File(tmp.root, name).also { out ->
        writer.write(from, marks, out, tmp.newFolder())
        System.getenv("KEEP")?.let { File(it).mkdirs(); out.copyTo(File(it, name), overwrite = true) }
    }

    private fun text(f: File) = PDDocument.load(f).use { PDFTextStripper().getText(it) }

    private fun picture(f: File, page: Int = 0): Bitmap = PdfPictures.use(f) { it.draw(page, 1f) }

    private fun words(text: String, x: Float, y: Float, page: Int = 0, look: Words = Words()): Item {
        val size = Lettering.measure(app, look.copy(text = text), null, 600f)
        return Item(1, page, x, y, size.width, size.height, look.copy(text = text))
    }

    private fun PDPageContentStream.say(text: String, x: Float, y: Float, size: Float = 14f) {
        beginText(); setFont(PDType1Font.HELVETICA, size); newLineAtOffset(x, y); showText(text); endText()
    }

    /** The box around the red pixels; PdfBox's own drawing mixes up red and blue in some places. */
    private fun red(b: Bitmap): List<Int> {
        var l = b.width; var t = b.height; var r = 0; var u = 0
        for (y in 0 until b.height) for (x in 0 until b.width) b.getPixel(x, y).let {
            if (maxOf(Color.red(it), Color.blue(it)) > 200 && Color.green(it) < 90 && minOf(Color.red(it), Color.blue(it)) < 90) { l = minOf(l, x); t = minOf(t, y); r = maxOf(r, x + 1); u = maxOf(u, y + 1) }
        }
        return listOf(l, t, r, u)
    }

    private fun near(expected: List<Int>, actual: List<Int>, what: String) = assertTrue("$what: expected $expected, was $actual", expected.zip(actual).all { (a, b) -> abs(a - b) <= 2 })

    /** Every string in the file, with all streams unpacked. */
    private fun everything(f: File): String = f.readBytes().toString(Charsets.ISO_8859_1) + PDDocument.load(f).use { d ->
        d.document.objects.mapNotNull { it.`object` as? COSStream }.joinToString("\n") { s ->
            runCatching { s.createInputStream().use { it.readBytes() }.toString(Charsets.ISO_8859_1) }.getOrDefault("")
        }
    }

    @Test
    fun objectsLandWhereTheyWerePutWhateverWayThePageIsStored() {
        val from = pdf("turned.pdf") { d ->
            for (turn in listOf(0, 90, 180, 270)) {
                val page = PDPage(PDRectangle(700f, 900f)).apply { cropBox = PDRectangle(50f, 70f, 400f, 600f); rotation = turn }
                d.addPage(page)
                // Its own drawing leaves a changed state behind.
                PDPageContentStream(d, page).use { it.transform(Matrix(3f, 0f, 0f, 3f, 40f, 40f)) }
            }
        }
        val red = 0xFFFF0000.toInt()
        val shape = Item(1, 0, 100f, 150f, 80f, 40f, Shape(ShapeKind.RECTANGLE, red, null))
        val marks = Marks((0..3).flatMap { listOf(shape.copy(id = it.toLong(), page = it), words("Page number $it", 150f, 300f, it).copy(id = 10L + it)) })
        val out = write(from, marks, "placed.pdf")
        for (page in 0..3) near(listOf(60, 130, 140, 170), red(picture(out, page)), "page $page")
        // Text runs the right way: read on a turned page it is found as written.
        assertEquals((0..3).map { "Page number $it" }, text(out).lines().map { it.trim() }.filter { it.isNotEmpty() })
    }

    @Test
    fun aTurnedObjectTurnsClockwise() {
        val from = pdf("one.pdf") { it.addPage(PDPage(PDRectangle(300f, 300f))) }
        val item = Item(1, 0, 150f, 150f, 100f, 20f, Shape(ShapeKind.RECTANGLE, 0xFFFF0000.toInt(), null), angle = 90f)
        near(listOf(140, 100, 160, 200), red(picture(write(from, Marks(listOf(item))))), "upright")
        // An arrow to the right points down now: its widest part is below the middle.
        val arrow = picture(write(from, Marks(listOf(item.copy(h = 40f, look = Shape(ShapeKind.ARROW, 0xFFFF0000.toInt(), null))))))
        fun wide(y: Int) = (0 until 300).count { Color.green(arrow.getPixel(it, y)) < 90 }
        assertTrue("${wide(120)} ${wide(160)}", wide(160) > wide(120) + 5)
    }

    @Test
    fun theScreenAndThePdfShowTheSame() {
        val from = pdf("one.pdf") { it.addPage(PDPage(PDRectangle(400f, 500f))) }
        val photo = File(tmp.root, "photo.png").also { f ->
            val b = Bitmap.createBitmap(60, 40, Bitmap.Config.ARGB_8888)
            for (y in 0 until 40) for (x in 0 until 60) b.setPixel(x, y, if (x < 30) Color.RED else if (y < 20) Color.BLUE else Color.WHITE)
            FileOutputStream(f).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val stroke = Stroke(listOf(Offset(20f, 400f), Offset(60f, 440f), Offset(120f, 390f), Offset(180f, 450f)), 16f, 0x4DDDF145)
        val solid = stroke.copy(points = stroke.points.map { it + Offset(180f, 0f) }, color = 0xFF10269A.toInt())
        val rubber = Stroke(listOf(Offset(270f, 380f), Offset(270f, 460f)), 20f, 0, erase = true)
        val items = ShapeKind.entries.mapIndexed { i, k -> Item(i.toLong(), 0, 50f + 75f * (i % 5), 45f + 70f * (i / 5), 60f, 50f, Shape(k, 0xFFDFDFE4.toInt(), Color.BLACK, 5f), i * 10f) } +
            MarkKind.entries.mapIndexed { i, k -> Item(20L + i, 0, 260f + 40 * i, 210f, 24f, 24f, Mark(k, 0xFFCB160D.toInt())) } +
            Item(30, 0, 60f, 280f, 90f, 60f, Photo(photo, 60, 40, flipX = true), 15f) +
            Item(31, 0, 170f, 280f, 60f, 60f, Photo(photo, 60, 40, clear = true, flipY = true, crop = listOf(Offset(0.25f, 0f), Offset(1f, 0f), Offset(1f, 1f), Offset(0.25f, 1f)))) +
            words("Brown fox, 25 €\nsecond line", 300f, 280f, look = Words(size = 18f, back = 0xFFFFF0A0.toInt(), align = Align.CENTRE, italic = true)).copy(id = 32) +
            words("नकल 复印 ok", 90f, 350f, look = Words(size = 20f, color = 0xFF10269A.toInt())).copy(id = 33) +
            words("שלום עולם 12", 300f, 350f, look = Words(size = 20f)).copy(id = 34) +
            drawing(40, 0, listOf(solid, rubber), false) + drawing(41, 0, listOf(stroke), false)
        val out = write(from, Marks(items), "all.pdf")
        val saved = picture(out)
        val shown = Bitmap.createBitmap(400, 500, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.WHITE) }
        val art = Art(app)
        android.graphics.Canvas(shown).also { c -> items.forEach { art.draw(c, it, Size(400f, 500f), wait = true) {} } }
        System.getenv("KEEP")?.let { k -> for ((n, b) in listOf("screen" to shown, "saved" to saved)) FileOutputStream(File(k, "$n.png")).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        // Edges are smoothed differently; areas must agree: compare averages of 5 x 5 points.
        var off = 0
        for (y in 0 until 100) for (x in 0 until 80) {
            fun mean(b: Bitmap) = (0 until 25).map { b.getPixel(x * 5 + it % 5, y * 5 + it / 5) }.let { p -> listOf(p.sumOf { Color.red(it) + Color.blue(it) } / 2, p.sumOf { Color.green(it) }).map { it / 25 } }
            if (mean(shown).zip(mean(saved)).any { (a, b) -> abs(a - b) > 40 }) off++
        }
        assertTrue("$off of 8000 squares differ", off < 40)
        val read = text(out)
        for (t in listOf("Brown fox, 25 €", "second line", "नकल", "复印", "ok")) assertTrue("$t in: $read", t in read)
    }

    @Test
    fun hiddenWordsAreNowhereInTheFile() {
        val from = pdf("secret.pdf") { d ->
            repeat(2) { d.addPage(PDPage(PDRectangle(400f, 500f))) }
            // Both pages list all drawings, as some programs write it, and have them from their folder.
            val form = PDFormXObject(d).also { f ->
                f.bBox = PDRectangle(400f, 500f)
                f.resources = PDResources()
                PDPageContentStream(d, f, f.stream.createOutputStream()).use { it.say("SECRETFORM", 50f, 300f) }
            }
            val shared = PDResources().also { it.put(COSName.getPDFName("X1"), form) }
            PDPageContentStream(d, d.getPage(0)).use { it.say("SECRETWORD here", 50f, 400f); it.say("Public heading", 50f, 460f) }
            PDPageContentStream(d, d.getPage(1)).use { it.say("Second page", 50f, 400f) }
            for (p in d.pages) (p.resources.cosObject).setItem(COSName.XOBJECT, shared.cosObject.getDictionaryObject(COSName.XOBJECT))
            PDPageContentStream(d, d.getPage(0), PDPageContentStream.AppendMode.APPEND, false).use { it.appendRawCommands("/X1 Do\n") }
            val both = d.getPage(0).resources.cosObject
            d.getPage(0).cosObject.removeItem(COSName.RESOURCES)
            (d.getPage(0).cosObject.getDictionaryObject(COSName.PARENT) as COSDictionary).setItem(COSName.RESOURCES, both)
            val fields = PDAcroForm(d).also { d.documentCatalog.acroForm = it }
            fields.defaultResources = PDResources().also { it.put(COSName.getPDFName("Helv"), PDType1Font.HELVETICA) }
            for ((n, value) in listOf("SECRETFIELD", "kept value").withIndex()) PDTextField(fields).also { t ->
                t.partialName = "field$n"
                t.defaultAppearance = "/Helv 12 Tf 0 g"
                fields.fields.add(t)
                t.widgets[0].rectangle = PDRectangle(50f, 200f, 150f, 20f)
                t.widgets[0].page = d.getPage(n)
                d.getPage(n).annotations.add(t.widgets[0])
                t.value = value
            }
            d.documentCatalog.documentOutline = PDDocumentOutline().also { o -> for (n in 0..1) o.addLast(PDOutlineItem().also { it.title = if (n == 0) "SECRETTITLE" else "Two"; it.setDestination(d.getPage(n)) }) }
            d.getPage(0).annotations.add(PDAnnotationLink().also { it.rectangle = PDRectangle(50f, 395f, 100f, 20f); it.contents = "SECRETLINK" })
            d.getPage(0).annotations.add(PDAnnotationLink().also { it.rectangle = PDRectangle(50f, 455f, 100f, 20f); it.contents = "open link" })
        }
        assertTrue("SECRETWORD" in everything(from))
        val hide = drawing(1, 0, listOf(Stroke(listOf(Offset(40f, 96f), Offset(200f, 96f)), 24f, Color.BLACK)), covers = true)
        val more = listOf(Item(2, 0, 120f, 196f, 180f, 24f, Blur), Item(3, 0, 125f, 290f, 170f, 30f, Blur))
        // Text below a cover is gone with it; text above it stays text.
        val out = write(from, Marks(listOf(words("SECRETNOTE", 100f, 96f).copy(id = 9), hide) + more + words("On top", 100f, 96f, look = Words(color = Color.WHITE)).copy(id = 10)), "hidden.pdf")
        val all = everything(out)
        for (s in listOf("SECRETWORD", "SECRETFORM", "SECRETFIELD", "SECRETTITLE", "SECRETLINK", "SECRETNOTE", "SECRET")) assertFalse(s, s in all)
        for (s in listOf("Second page", "kept value", "Two", "open link", "Page 1")) assertTrue(s, s in all)
        assertEquals(listOf("On top", "Second page"), text(out).lines().map { it.trim() }.filter { it.isNotEmpty() })
        // The page looks as before, but for what is covered.
        val b = picture(out)
        val before = picture(from)
        assertEquals(Color.BLACK, b.getPixel(60, 96) or 0xFF000000.toInt() and 0xFFF0F0F0.toInt() or 0xFF000000.toInt())
        fun dark(b: Bitmap, top: Int, bottom: Int) = (top until bottom).sumOf { y -> (50 until 200).count { Color.green(b.getPixel(it, y)) < 100 } }
        assertTrue(dark(b, 25, 45) > 50)
        assertTrue(dark(before, 180, 210) > 50)
        assertEquals("nothing sharp is left of blurred text", 0, dark(b, 180, 210))
        assertEquals("nor of a blurred field", 0, dark(b, 280, 300))
    }

    @Test
    fun onlyPagesWithChangesAreTouched() {
        val from = pdf("three.pdf") { d ->
            repeat(3) { n -> d.addPage(PDPage()); PDPageContentStream(d, d.getPage(n)).use { it.say("Page $n", 50f, 400f) } }
        }
        fun content(f: File) = PDDocument.load(f).use { d -> d.pages.map { p -> p.contents.use { it.readBytes().toString(Charsets.ISO_8859_1) } } }
        val out = write(from, Marks(listOf(words("New", 100f, 100f, 1), Item(5, 2, 100f, 100f, 50f, 50f, Blur))))
        assertEquals(content(from)[0], content(out)[0])
        assertTrue("Page 1" in text(out) && "New" in text(out) && "Page 2" !in text(out))
    }

    @Test
    fun aSignatureKeepsItsColour() {
        val from = pdf("one.pdf") { it.addPage(PDPage(PDRectangle(300f, 300f))) }
        val ink = File(tmp.root, "ink.png").also { f ->
            FileOutputStream(f).use { Bitmap.createBitmap(200, 80, Bitmap.Config.ARGB_8888).also { b -> b.eraseColor(Color.BLACK) }.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val out = write(from, Marks(listOf(Item(1, 0, 150f, 100f, 100f, 40f, Signed(Signature(ink, Color.BLACK, 200, 80), 0xFFFF0000.toInt())))))
        near(listOf(100, 80, 200, 120), red(picture(out)), "signature")
    }

    @Test
    fun aFailureLeavesNoFile() {
        val from = pdf("one.pdf") { it.addPage(PDPage()) }
        val out = File(tmp.root, "failed.pdf")
        val gone = Item(1, 0, 100f, 100f, 50f, 50f, Photo(File(tmp.root, "gone.jpg"), 10, 10))
        assertTrue(runCatching { writer.write(from, Marks(listOf(gone)), out, tmp.newFolder()) }.isFailure)
        assertFalse(out.exists())
    }

    // The page's own text and pictures.

    @Test
    fun ownTextAndPicturesAreFoundAndTakenOut() {
        val from = pdf("own.pdf") { d ->
            val page = PDPage(PDRectangle(400f, 500f)).also(d::addPage)
            val b = Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.RED) }
            val image = LosslessFactory.createFromImage(d, b)
            val form = PDFormXObject(d).also { f ->
                f.bBox = PDRectangle(400f, 500f)
                f.resources = PDResources()
                PDPageContentStream(d, f, f.stream.createOutputStream()).use { it.say("Inside the form", 50f, 100f) }
            }
            PDPageContentStream(d, page).use { c ->
                c.setNonStrokingColor(203, 22, 13)
                c.beginText(); c.setFont(PDType1Font.TIMES_BOLD, 20f); c.newLineAtOffset(50f, 400f)
                // Two commands on one line; the second goes on where the first has ended.
                c.showText("First "); c.showText("words"); c.newLineAtOffset(0f, -40f); c.setLeading(30f)
                c.showText("Next line"); c.endText()
                c.drawImage(image, 200f, 200f, 80f, 40f)
                c.drawForm(form)
            }
        }
        val pieces = PDDocument.load(from).use { PageContent.find(it, 0) }
        assertEquals(setOf("First words", "Next line", "Inside the form", null), pieces.map { it.text }.toSet())
        val first = pieces.single { it.text == "First words" }
        assertEquals(20f, first.size, 0.01f)
        assertEquals(Font.SERIF, first.font)
        assertTrue(first.bold)
        assertEquals(0xFFCB160D.toInt(), first.color)
        assertEquals(50f, first.x - first.w / 2, 0.5f)
        assertEquals("the baseline", 100f, first.y - first.h / 2 + first.base, 0.5f)
        val photo = pieces.single { it.text == null }
        assertEquals(listOf(240f, 280f, 80f, 40f, 0f), listOf(photo.x, photo.y, photo.w, photo.h, photo.angle))
        assertFalse(photo.flipX)
        PDDocument.load(from).use { d -> assertEquals(40, PageContent.picture(d, photo)!!.width) }

        // Only the first of the two commands: the other must stay in its place.
        fun left(b: Bitmap, top: Int, bottom: Int) = (0 until 400).first { x -> (top until bottom).any { Color.green(b.getPixel(x, it)) < 120 } }
        val half = write(from, Marks(gone = mapOf(0 to setOf(first.places.minBy { it.last() }))), "half.pdf")
        assertEquals(listOf("words", "Next line", "Inside the form"), text(half).lines().map { it.trim() }.filter { it.isNotEmpty() })
        val wide = PDType1Font.TIMES_BOLD.getStringWidth("First ") / 1000 * 20
        assertEquals(50 + wide, left(picture(half), 80, 105).toFloat(), 2f)

        val out = write(from, Marks(gone = mapOf(0 to (first.places + photo.places + pieces.single { it.text == "Inside the form" }.places))), "taken.pdf")
        assertEquals("Next line", text(out).trim())
        picture(out).let { b -> assertTrue("the picture is gone", (265 until 295).all { Color.green(b.getPixel(240, it)) > 250 }) }
        assertFalse("Inside the form" in everything(out))
    }

    @Test
    fun ownTextOnATurnedPageIsFoundWhereItIsSeen() {
        val from = pdf("side.pdf") { d ->
            val page = PDPage(PDRectangle(400f, 500f)).also { it.rotation = 90 }.also(d::addPage)
            PDPageContentStream(d, page).use { c ->
                c.beginText(); c.setFont(PDType1Font.HELVETICA, 12f); c.setTextMatrix(Matrix(0f, 1f, -1f, 0f, 100f, 60f)); c.showText("Upright here"); c.endText()
            }
        }
        val piece = PDDocument.load(from).use { PageContent.find(it, 0) }.single()
        assertEquals("Upright here", piece.text)
        assertEquals(0f, piece.angle, 0.1f)
        assertEquals(60f, piece.x - piece.w / 2, 0.5f)
        assertEquals(100f, piece.y - piece.h / 2 + piece.base, 0.5f)
    }

    /** Two large numbers on a page as wide as [side], and how much of them still stands out in a close blurred frame. */
    private fun blurredNumbers(side: Float): Pair<Int, Int> {
        val from = pdf("numbers.pdf") { d ->
            val page = PDPage(PDRectangle(side, side)).also(d::addPage)
            PDPageContentStream(d, page).use { it.say("47", side / 2, side / 2, side / 25) }
        }
        val frame = Item(1, 0, side / 2 + side * 0.0225f, side / 2 - side * 0.014f, side * 0.05f, side * 0.034f, Blur)
        fun contrast(f: File) = picture(f).let { b ->
            val all = (0..40).flatMap { x -> (0..20).map { y -> Color.green(b.getPixel((frame.bounds.left + frame.w * (0.1f + x / 50f)).toInt(), (frame.bounds.top + frame.h * (0.1f + y / 25f)).toInt())) } }
            all.max() - all.min()
        }
        return contrast(from) to contrast(write(from, Marks(listOf(frame)), "numbers-$side.pdf"))
    }

    @Test
    fun largeNumbersInACloseFrameAreUnreadableOnAnyPage() {
        for (side in listOf(595f, 3000f)) {
            val (before, after) = blurredNumbers(side)
            assertTrue("$before", before > 200)
            assertTrue("page of $side: $after of $before is left", after < 60)
        }
    }

    @Test
    fun manyBlurredPartsOverEachOtherAreDrawnInTime() {
        val art = Art(app)
        val items = List(18) { Item(it.toLong(), 0, 150f + it * 6, 150f + it * 6, 200f, 200f, Blur, it * 5f) }
        val at = System.currentTimeMillis()
        val b = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888)
        art.draw(android.graphics.Canvas(b), items, Size(400f, 400f), Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.WHITE) })
        assertTrue("${System.currentTimeMillis() - at} ms", System.currentTimeMillis() - at < 10_000)
    }

    @Test
    fun aTurnedBlurCoversAllOfItsTurnedFrame() {
        val from = pdf("secret.pdf") { d ->
            val page = PDPage(PDRectangle(400f, 400f)).also(d::addPage)
            PDPageContentStream(d, page).use { it.setNonStrokingColor(255, 0, 0); it.addRect(195f, 120f, 10f, 160f); it.fill() }
        }
        val out = write(from, Marks(listOf(Item(1, 0, 200f, 200f, 200f, 60f, Blur, angle = 90f))))
        assertEquals("nothing is as red as it was", listOf(400, 400, 0, 0), red(picture(out)).let { if (it[2] == 0) listOf(400, 400, 0, 0) else it })
    }

    /** A form with two filled-in fields on a yellow ground; the second one far from everything. */
    private fun form(drawn: Boolean = true) = pdf("form.pdf") { d ->
        val page = PDPage(PDRectangle(400f, 500f)).also(d::addPage)
        val form = PDAcroForm(d).also { d.documentCatalog.acroForm = it }
        form.defaultResources = PDResources().also { it.put(COSName.getPDFName("Helv"), PDType1Font.HELVETICA) }
        form.defaultAppearance = "/Helv 12 Tf 0 g"
        for ((i, name) in listOf("Name", "Town").withIndex()) {
            val field = PDTextField(form).also { it.partialName = name; form.fields.add(it) }
            val w = field.widgets[0]
            w.rectangle = PDRectangle(50f, 400f - i * 200, 200f, 40f)
            w.page = page
            w.appearanceCharacteristics = com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceCharacteristicsDictionary(COSDictionary()).also {
                it.background = com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor(floatArrayOf(1f, 1f, 0.6f), com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB.INSTANCE)
            }
            page.annotations = page.annotations + w
            field.value = "Filled $name"
            if (!drawn) w.cosObject.removeItem(COSName.AP)
        }
    }

    @Test
    fun whatIsPutOnAFieldStandsOverIt() {
        for (drawn in listOf(true, false)) {
            val out = write(form(drawn), Marks(listOf(Item(1, 0, 200f, 80f, 60f, 20f, Shape(ShapeKind.RECTANGLE, Color.RED, null)))), "field-$drawn.pdf")
            near(listOf(170, 70, 230, 90), red(picture(out)), "on the field")
            PDDocument.load(out).use { d ->
                assertEquals("the other one can still be filled in", listOf("Town"), d.documentCatalog.acroForm.fields.map { it.partialName })
                assertEquals(1, d.getPage(0).annotations.size)
            }
            assertTrue("what was typed stays", "Filled Name" in text(out))
        }
    }

    @Test
    fun partsOfATextLookDifferentAndListsHaveDots() {
        val from = pdf("one.pdf") { it.addPage(PDPage(PDRectangle(400f, 300f))) }
        val look = Words("plain red\nsecond", size = 24f).changed(6, 9) { it.copy(color = Color.RED, font = Font.SERIF, bold = true) }.listed(true).first
        val size = Lettering.measure(app, look, null, 400f)
        val item = Item(1, 0, 200f, 100f, size.width, size.height, look)
        val out = write(from, Marks(listOf(item)), "parts.pdf")
        assertTrue(text(out), listOf("• plain red", "• second").all { it in text(out) })
        val shown = Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.WHITE) }
        Art(app).draw(android.graphics.Canvas(shown), item, Size(400f, 300f)) {}
        val (l, _, r, _) = red(shown)
        assertTrue("$l $r", l > item.bounds.left + 60 && r > l + 20)
        near(red(shown), red(picture(out)), "the red word")
        val fonts = PDDocument.load(out).use { d -> everything(out) }
        assertTrue("both fonts are in it", listOf("Sans", "Serif").all { it in fonts })
    }

    @Test
    fun colouredSignsAreNotLost() {
        val from = pdf("one.pdf") { it.addPage(PDPage(PDRectangle(300f, 100f))) }
        for (sign in listOf("\u2705", "\u274C", "\u2B50", "\u2757")) {
            val b = picture(write(from, Marks(listOf(words(sign, 150f, 50f, look = Words(size = 40f))))))
            assertTrue(sign, (0 until 300).any { x -> (0 until 100).any { y -> b.getPixel(x, y) != Color.WHITE } })
        }
    }

    @Test
    fun wordsWithoutSpacesBetweenThemAreRead() {
        val from = pdf("gaps.pdf") { d ->
            val page = PDPage(PDRectangle(400f, 300f)).also(d::addPage)
            PDPageContentStream(d, page).use { c ->
                c.beginText(); c.setFont(PDType1Font.HELVETICA, 14f); c.newLineAtOffset(50f, 200f)
                c.showTextWithPositioning(arrayOf("Dear", -300f, "Mem", 20f, "ber", -280f, "Smith"))
                c.endText()
                c.beginText(); c.setCharacterSpacing(6f); c.newLineAtOffset(50f, 100f); c.showText("WIDE"); c.endText()
            }
        }
        val pieces = PDDocument.load(from).use { PageContent.find(it, 0) }
        assertEquals(listOf("Dear Member Smith", "WIDE"), pieces.mapNotNull { it.text })
    }
}
