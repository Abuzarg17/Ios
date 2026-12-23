package app.printjet.pdftools

import app.printjet.whileTaken
import kotlinx.coroutines.Dispatchers
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.printjet.onMain
import app.printjet.sign.SignatureModel
import app.printjet.sign.SignatureStore
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.rendering.PDFRenderer
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Signatures and watermarks, checked in pictures of the finished pages. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PdfStampTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var signature: Signature

    @Before
    fun setUp() {
        PdfTools.init(app)
        // Ink on the left three quarters only, so a mirrored or upside down picture shows.
        val ink = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)
        for (y in 0 until 50) for (x in 0 until 200) ink.setPixel(x, y, Color.BLACK)
        signature = SignatureStore(app).save(ink, 0xFFFF0000.toInt())
    }

    /** Pages stored turned by 0, 90, 180 and 270 degrees, cut out of a larger sheet. */
    private fun turned(): File = File(tmp.root, "turned.pdf").also { f ->
        PDDocument().use { d ->
            for (turn in listOf(0, 90, 180, 270)) {
                val page = PDPage(PDRectangle(700f, 900f)).apply { cropBox = PDRectangle(50f, 70f, 400f, 600f); rotation = turn }
                d.addPage(page)
                // The page's own drawing leaves a changed state behind.
                PDPageContentStream(d, page).use { it.transform(com.tom_roush.pdfbox.util.Matrix(3f, 0f, 0f, 3f, 40f, 40f)); it.setNonStrokingColor(0.9f, 0.9f, 0.9f); it.addRect(0f, 0f, 5f, 5f); it.fill() }
            }
            d.save(f)
        }
    }

    private fun picture(f: File, page: Int) = PDDocument.load(f).use { PDFRenderer(it).renderImage(page) }

    /** Strong colour, red or blue: PdfBox's own drawing swaps the two in these tests. */
    private fun inked(c: Int) = maxOf(Color.red(c), Color.blue(c)) - Color.green(c) > 110

    /** The box around the coloured pixels, as parts of the page. */
    private fun red(b: Bitmap): List<Float> {
        var x0 = b.width; var x1 = -1; var y0 = b.height; var y1 = -1
        for (y in 0 until b.height) for (x in 0 until b.width) {
            if (inked(b.getPixel(x, y))) { x0 = minOf(x0, x); x1 = maxOf(x1, x); y0 = minOf(y0, y); y1 = maxOf(y1, y) }
        }
        return listOf(x0 / b.width.toFloat(), y0 / b.height.toFloat(), (x1 + 1) / b.width.toFloat(), (y1 + 1) / b.height.toFloat())
    }

    private fun near(expected: List<Float>, actual: List<Float>, what: String) =
        assertTrue("$what: expected $expected, was $actual", expected.zip(actual).all { (a, b) -> abs(a - b) < 0.012f })

    @Test
    fun aSignatureLandsWhereItWasPutWhateverWayThePageIsStored() {
        val out = File(tmp.root, "signed.pdf")
        PdfStamp.sign(turned(), out, (0..3).map { Stamp(it.toLong(), signature, it, 0.3f, 0.7f, width = 0.4f) })
        for (page in 0..3) {
            val b = picture(out, page)
            // 0.4 wide and half as high; the ink is the upper half of the picture.
            val h = 0.2f * b.width / b.height
            near(listOf(0.1f, 0.7f - h / 2, 0.5f, 0.7f), red(b), "page $page")
        }
        System.getenv("KEEP")?.let { out.copyTo(File(it, "signed.pdf"), overwrite = true) }
    }

    @Test
    fun aTurnedSignatureTurnsClockwise() {
        val out = File(tmp.root, "signed.pdf")
        PdfStamp.sign(turned(), out, listOf(Stamp(1, signature, 0, 0.5f, 0.5f, width = 0.4f, angle = 90f), Stamp(2, signature, 1, 0.5f, 0.5f, width = 0.4f, angle = 90f)))
        for (page in 0..1) {
            val b = picture(out, page)
            // Upright now; its upper half is on the right.
            near(listOf(0.5f, 0.5f - 0.2f * b.width / b.height, 0.6f, 0.5f + 0.2f * b.width / b.height), red(b), "page $page")
        }
    }

    @Test
    fun theColourOfAStampWins() {
        val out = File(tmp.root, "signed.pdf")
        PdfStamp.sign(turned(), out, listOf(Stamp(1, signature, 0, 0.5f, 0.5f, color = 0xFF0000FF.toInt())))
        PDDocument.load(out).use { d ->
            val res = d.getPage(0).resources
            val image = res.xObjectNames.map { res.getXObject(it) }.filterIsInstance<PDImageXObject>().single()
            // The first point of the ink, as red, green, blue in the file.
            assertEquals(listOf(0, 0, 255), image.createInputStream().use { i -> List(3) { i.read() } })
        }
    }

    @Test
    fun aWatermarkCoversItsPagesAndOnlyThose() {
        val out = File(tmp.root, "marked.pdf")
        val mark = Watermark("COPY नकल", color = 0xFFFF0000.toInt(), opacity = 1f, size = 30f, spacing = 20f, pages = setOf(0, 1, 3))
        PdfStamp.watermark(app, turned(), out, mark)
        System.getenv("KEEP")?.let { out.copyTo(File(it, "marked.pdf"), overwrite = true) }
        for (page in 0..3) {
            val b = picture(out, page)
            // Every sixth of the page, down and across, has some of it.
            val parts = (0 until 6).flatMap { r -> (0 until 6).map { c ->
                val w = b.width / 6; val h = b.height / 6
                (0 until h step 2).any { y -> (0 until w step 2).any { x -> inked(b.getPixel(c * w + x, r * h + y)) } }
            } }
            if (page == 2) assertTrue(parts.none { it }) else assertTrue("page $page: $parts", parts.count { it } >= 34)
        }
    }

    /** The next one looks like the last one; what it said is nobody else's business. */
    @Test
    fun aWatermarkBeginsWithTheLookOfTheLastOne() {
        val model = opened()
        assertEquals(Watermark(), model.watermark.value)
        model.watermark.value = Watermark("For Marta only", Face.SERIF, Color.RED, 72f, 0.5f, 90f, setOf(1))
        onMain { model.make(PdfTask.WATERMARK) }
        assertEquals(Watermark("", Face.SERIF, Color.RED, 72f, 0.5f, 90f), PdfToolsModel(app).watermark.value)
        assertTrue(app.getSharedPreferences(SignatureModel.PREFS, 0).all.values.none { "Marta" in "$it" })
    }

    @Test
    fun aWatermarkOutOfADamagedPdfStaysWithinWhatTheToolOffers() {
        val kept = Watermark("COPY", size = 30f, spacing = 20f)
        assertEquals(kept, Watermark.of(kept.toJson()))
        val mark = Watermark.of(kept.toJson().put("size", 1e9).put("opacity", -3).put("spacing", -500))
        assertEquals(listOf(144f, 0.05f, 5f), listOf(mark.size, mark.opacity, mark.spacing))
    }

    @Test
    fun opacityIsKept() {
        val out = File(tmp.root, "marked.pdf")
        PdfStamp.watermark(app, turned(), out, Watermark("MMMM", color = 0xFF000000.toInt(), opacity = 0.25f, size = 100f, spacing = 5f))
        System.getenv("KEEP")?.let { out.copyTo(File(it, "faint.pdf"), overwrite = true) }
        PDDocument.load(out).use { d ->
            val res = d.getPage(0).resources
            val drawing = res.xObjectNames.map { res.getXObject(it) }.filterIsInstance<PDFormXObject>().single()
            assertEquals(0.25f, drawing.resources.extGStateNames.map { drawing.resources.getExtGState(it).nonStrokingAlphaConstant }.single(), 0f)
        }
    }

    private fun PdfToolsModel.ready() {
        while (busy.value != null) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
    }

    /** With the pages of [turned]. */
    private fun opened() = PdfToolsModel(app).also { it.add(listOf(Uri.fromFile(turned())), single = true); it.ready() }

    @Test
    fun onAPageOfAnotherShapeACopyIsAsMuchSmaller() {
        val model = opened()
        // They show as 400 x 600, 600 x 400, 400 x 600 and 600 x 400.
        fun wide(s: Stamp) = s.width * if (s.page % 2 == 0) 400 else 600
        fun copied(id: Long): List<Float> {
            model.onAllPages(model.stamps.value.first { it.id == id })
            model.ready()
            assertTrue(model.stamps.value.all { it.x == 0.3f && it.y == 0.8f })
            return model.stamps.value.sortedBy { it.page }.map(::wide)
        }
        val upright = model.place(signature, 0, 0.3f, 0.8f, 400f, 600f)
        near(listOf(140f, 140f * 2 / 3, 140f, 140f * 2 / 3), copied(upright), "from an upright page")
        val lying = model.stamps.value.first { it.page == 3 }.id
        model.change(lying) { it.copy(width = 0.3f) }
        near(listOf(120f, 180f, 120f, 180f), copied(lying), "from one that lies")
    }

    /** The pages' sizes are read first, and that can take a moment. */
    @Test
    fun copyingToAllPagesTakesTheSignatureAsItIsWhenItIsDone() {
        val model = opened()
        val id = model.place(signature, 0, 0.5f, 0.5f, 400f, 600f)
        // Held: on a slow machine they can be read before onAllPages() is back.
        Dispatchers.IO.whileTaken {
            model.onAllPages(model.stamps.value.single())
            model.change(id) { it.copy(color = Color.BLUE) }
        }
        model.ready()
        assertEquals(List(4) { Color.BLUE }, model.stamps.value.map { it.color })
        // Left while they are read: nothing of it comes back with the next document.
        val other = opened()
        other.place(signature, 0, 0.5f, 0.5f, 400f, 600f)
        Dispatchers.IO.whileTaken {
            other.onAllPages(other.stamps.value.single())
            other.close()
        }
        other.add(listOf(Uri.fromFile(turned())), single = true)
        other.ready()
        repeat(40) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
        assertTrue(other.stamps.value.isEmpty())
        assertFalse(other.canUndo.value)
    }

    @Test
    fun allPagesIsNotDoubledAndIsRemovedTogether() {
        val model = opened()
        val id = model.place(signature, 1, 0.5f, 0.5f, 600f, 800f)
        model.place(signature, 1, 0.1f, 0.1f, 600f, 800f)
        model.onAllPages(model.stamps.value.first { it.id == id })
        model.ready()
        model.change(id) { it.copy(x = 0.8f) }
        model.onAllPages(model.stamps.value.first { it.id == id })
        model.ready()
        assertEquals(listOf(0, 1, 1, 2, 3), model.stamps.value.map { it.page }.sorted())
        assertEquals(4, model.stamps.value.count { it.x == 0.8f })
        var file: File? = null
        val making = Thread { file = runBlocking { model.make(PdfTask.SIGN).single() } }.apply { start() }
        while (making.isAlive) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
        assertEquals("turned (signed).pdf", file?.name)
        assertTrue("made, but nobody has kept it: saving can still fail", model.unsaved)
        model.saved()
        assertFalse("it is saved now", model.unsaved)
        model.delete(model.stamps.value.first { it.id == id }, everywhere = true)
        assertEquals(1, model.stamps.value.size)
        assertTrue(model.unsaved)
        model.undo()
        assertEquals(5, model.stamps.value.size)
        assertFalse(model.unsaved)
        while (model.canUndo.value) model.undo()
        assertTrue(model.stamps.value.isEmpty())
    }

    @Test
    fun aDuplicateLiesOnTopALittleLowerAndPlacesCanBeSwapped() {
        val model = PdfToolsModel(app)
        val (w, h) = 600f to 800f
        fun ids() = model.stamps.value.map { it.id }
        val a = model.place(signature, 0, 0.5f, 0.5f, 600f, 800f)
        val first = model.stamps.value.single()
        assertNull(model.neighbour(first, true, w, h))
        val b = model.duplicate(first, w, h)
        val copy = model.stamps.value.last()
        // 15 % of its height, to the right as well as down.
        val by = first.width * w * signature.height / signature.width * 0.15f
        assertEquals(by, (copy.x - first.x) * w, 0.01f)
        assertEquals(by, (copy.y - first.y) * h, 0.01f)
        assertEquals("a signature of its own: Remove from all pages leaves it", 1, model.copies(copy))
        val far = model.place(signature, 0, 0.5f, 0.05f, 600f, 800f)
        val c = model.place(signature, 0, 0.5f, 0.52f, 600f, 800f)
        model.place(signature, 1, 0.5f, 0.5f, 600f, 800f)

        // Forward: over the next one that touches it; what lies elsewhere doesn't count.
        assertEquals(b, model.neighbour(first, true, w, h)!!.id)
        assertNull(model.neighbour(first, false, w, h))
        model.swap(first, copy)
        assertEquals(listOf(b, a, far, c), ids().dropLast(1))
        model.swap(first, model.neighbour(first, true, w, h)!!)
        assertEquals(listOf(b, far, c, a), ids().dropLast(1))
        model.swap(first, model.neighbour(first, false, w, h)!!)
        assertEquals(listOf(b, far, a, c), ids().dropLast(1))
        assertNull(model.neighbour(model.stamps.value.first { it.id == far }, true, w, h))
        model.undo()
        assertEquals(listOf(b, far, c, a), ids().dropLast(1))
    }

    @Test
    fun aSignaturePutAtTheEdgeIsMovedOntoThePage() {
        val model = PdfToolsModel(app)
        fun put(x: Float, y: Float, w: Float, h: Float) = model.place(signature, 0, x, y, w, h).let { model.stamps.value.last() }
        for ((x, y) in listOf(0f to 0f, 1f to 1f, 0.02f to 0.99f, 0.98f to 0.01f)) for ((w, h) in listOf(600f to 800f, 800f to 600f)) {
            val s = put(x, y, w, h)
            val (a, b) = s.width / 2 to s.height(w, h) / 2
            assertTrue("$s", s.x - a >= -0.0001f && s.x + a <= 1.0001f && s.y - b >= -0.0001f && s.y + b <= 1.0001f)
        }
        val free = put(0.5f, 0.4f, 600f, 800f)
        assertEquals(0.5f to 0.4f, free.x to free.y)
        // A strip of paper lower than the signature: in the middle.
        assertEquals(0.5f, put(0.5f, 0.1f, 600f, 40f).y)
    }

    @Test
    fun turnedSignaturesOverlapByTheirFrames() {
        // Four times as wide as high.
        val flat = Stamp(1, signature.copy(width = 400, height = 100), 0, 0.5f, 0.5f, width = 0.4f)
        val beside = flat.copy(id = 2, y = 0.62f)
        assertFalse(flat.overlaps(beside, 1000f, 1000f))
        assertTrue(flat.overlaps(beside.copy(angle = 90f), 1000f, 1000f))
        assertFalse("their upright boxes would", flat.copy(angle = 45f).overlaps(flat.copy(angle = 45f, x = 0.6f, y = 0.4f), 1000f, 1000f))
    }
}
