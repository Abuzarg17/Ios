package app.printjet.count

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.test.core.app.ApplicationProvider
import app.printjet.Paper
import app.printjet.pdftools.PdfPictures
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The page with the photo and the total. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class CountPageTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun sizesAreOfferedInOrderAndStartWithOriginalUpright() {
        assertEquals(listOf("Original", "A4", "Letter", "Legal"), CountPage.SIZES.map { CountPage(paper = it).sizeName })
        assertEquals(CountPage(showMarks = true, paper = null, landscape = false), CountPage())
    }

    @Test
    fun theOriginalHasNoMarginAndTheOthersHave15() {
        val photo = Size(1600f, 1200f)
        CountPage().layout(photo, 24).let {
            assertEquals(listOf(0f, 0f, 533f, 400f), it.photo.run { listOf(left, top, right.toInt().toFloat(), bottom) })
            assertEquals(it.page.width, it.photo.width, 0.1f)
            assertTrue("the total stands under it", it.page.height > 480 && it.textTop == 400f)
        }
        CountPage(landscape = true).layout(photo, 24).let {
            assertEquals("the total stands beside it", 400f, it.page.height, 0.1f)
            assertTrue(it.page.width > it.photo.width + 60)
        }
        for (paper in listOf(Paper.A4, Paper.LETTER, Paper.LEGAL)) for (across in listOf(false, true)) for (p in listOf(photo, Size(1200f, 1600f))) {
            val l = CountPage(paper = paper, landscape = across).layout(p, 1234)
            val shape = paper.heightPt / paper.widthPt.toFloat()
            assertEquals(if (across) shape else 1 / shape, l.page.width / l.page.height, 0.01f)
            assertTrue("$paper $across", l.photo.left >= 14.9f && l.photo.top >= 14.9f && l.photo.right <= l.page.width - 14.9f && l.photo.bottom <= l.page.height - 14.9f)
            assertEquals("the photo keeps its shape", p.width / p.height, l.photo.width / l.photo.height, 0.01f)
            assertTrue("the words are on the page", l.textX + 60 < l.page.width && l.textTop + 100 < l.page.height)
        }
    }

    @Test
    fun oneNumberThatDoesNotFitMakesThemAllDots() {
        fun box(w: Float, h: Float) = RectF(0f, 0f, w, h)
        assertTrue(Marks.numbersFit(listOf(box(40f, 40f), box(40f, 40f)), 20f, 1f))
        assertFalse(Marks.numbersFit(listOf(box(40f, 40f), box(8f, 40f)), 20f, 1f))
        assertFalse(Marks.numbersFit(listOf(box(40f, 40f), box(40f, 12f)), 20f, 1f))
        assertTrue("on the photo there is 4 dp around the total's number", Marks.numbersFit(listOf(box(32f, 32f)), 20f, around = 4f))
        assertFalse(Marks.numbersFit(listOf(box(18f, 40f)), 20f, around = 4f))
        assertFalse("the first box too has to hold a 10", Marks.numbersFit(listOf(box(22f, 40f)) + List(9) { box(40f, 40f) }, 20f, around = 4f))
        assertFalse("on the page only 0.8 of a box may be filled", Marks.numbersFit(listOf(box(20f, 20f)), 20f, 0.8f))
    }

    @Test
    fun marksStandOnTheirObjectsUnlessTheyAreHidden() {
        val picture = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF00FF00.toInt()) }
        val photo = Photo(File("none"), 3200, 2400)
        val marks = listOf(Rect(1590f, 1190f, 1610f, 1210f))
        fun at(page: CountPage): Int = page.draw(picture, photo, marks, 1600).let { it.getPixel(it.width / 2, (it.width * 0.375f).toInt()) }
        assertEquals("a dot in the middle of the photo", Marks.BLUE, at(CountPage()))
        assertEquals(0xFF00FF00.toInt(), at(CountPage(showMarks = false)))
        assertEquals("white paper", Color.WHITE, CountPage(paper = Paper.A4).draw(picture, photo, marks, 1600).getPixel(5, 5))
    }

    @Test
    fun aThinBoxStandsAroundEveryObjectUnlessTheyAreHidden() {
        val picture = Bitmap.createBitmap(1600, 1600, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF00FF00.toInt()) }
        val photo = Photo(File("none"), 1600, 1600)
        // With numbers, and with dots because of a small one.
        for (marks in listOf(listOf(Rect(400f, 400f, 800f, 800f)), listOf(Rect(400f, 400f, 800f, 800f), Rect(1000f, 1000f, 1020f, 1020f)))) {
            fun blue(page: CountPage) = page.draw(picture, photo, marks, 4000).let { p ->
                val k = p.width / 1600f
                (0 until 40).count { p.getPixel((600 * k).toInt(), (400 * k).toInt() - 20 + it) == Marks.BLUE } to k
            }
            val (thick, k) = blue(CountPage())
            assertTrue("1 dp of 400: $thick", thick in (4 * k - 2).toInt()..(4 * k + 2).toInt())
            assertEquals(0, blue(CountPage(showMarks = false)).first)
        }
    }

    @Test
    fun marksEndWhereThePhotoEnds() {
        val picture = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF00FF00.toInt()) }
        val photo = Photo(File("none"), 1600, 1200)
        // Set by hand at the lower edge and at both sides: half of each lies beside the photo.
        val marks = listOf(Rect(700f, 1000f, 900f, 1400f), Rect(-100f, 500f, 100f, 700f), Rect(1500f, 500f, 1700f, 700f))
        for (page in listOf(CountPage(), CountPage(landscape = true), CountPage(paper = Paper.A4), CountPage(paper = Paper.A4, landscape = true))) {
            val p = page.draw(picture, photo, marks, 1600)
            val on = page.layout(Size(1600f, 1200f), marks.size)
            val dp = p.width / on.page.width
            val across = (on.photo.left * dp - 1).toInt()..(on.photo.right * dp + 1).toInt()
            val down = (on.photo.top * dp - 1).toInt()..(on.photo.bottom * dp + 1).toInt()
            val px = IntArray(p.width * p.height).also { p.getPixels(it, 0, p.width, 0, 0, p.width, p.height) }
            // Paper, words and photo have no blue of their own.
            val (inside, beside) = px.indices.filter { Color.blue(px[it]) - Color.red(px[it]) > 60 }.partition { it % p.width in across && it / p.width in down }
            System.getenv("PRINTJET_SHOTS")?.let { dir ->
                val f = File(File(dir).apply { mkdirs() }, "count-edge-${page.sizeName}${if (page.landscape) "-across" else ""}.png")
                FileOutputStream(f).use { p.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            assertTrue("$page has marks", inside.size > 100)
            assertEquals("$page", 0, beside.size)
        }
    }

    @Test
    fun thePdfIsOnePageOfTheRightSizeAndCanBeSearched() {
        val made = CountPhotos.coins()
        val photo = Photo(File("none"), made.picture.width, made.picture.height)
        val out = System.getenv("PRINTJET_SHOTS")?.let(::File) ?: app.cacheDir
        for ((page, size) in listOf(
            CountPage(paper = Paper.A4) to (595f to 842f), CountPage(paper = Paper.LEGAL, landscape = true) to (1008f to 612f),
            CountPage(landscape = true) to (842f to null), CountPage() to null
        )) {
            val f = File(out.apply { mkdirs() }, "count-${page.sizeName}${if (page.landscape) "-across" else ""}.pdf")
            page.writePdf(made.picture, photo, made.things, f, 90, app.cacheDir)
            PdfPictures.use(f) { p ->
                assertEquals(1, p.count)
                size?.let { (w, h) ->
                    assertEquals(w, p.size(0).width, 1f)
                    h?.let { assertEquals(it, p.size(0).height, 1f) }
                }
            }
            PDDocument.load(f).use { assertTrue("Objects: 23" in PDFTextStripper().getText(it)) }
        }
        assertEquals("nothing left behind", 0, app.cacheDir.listFiles().orEmpty().count { it.name.startsWith("count") && it.extension == "jpg" })
    }
}
