package app.printjet.passport

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Android drawing side of the passport maker, on the iPhone's demo sitter. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PassportEngineTest {

    private val photo by lazy { PassportEngine.prepare(DemoPortrait.draw()) }
    private val india = PassportPreset.all.first { it.id == "in" }
    private val white = PassportColor.all[0]

    @Test
    fun pixelsRoundTripThroughBitmaps() {
        val px = ByteArray(4 * 4 * 4) { (it * 37 % 256).toByte() }
        for (i in 3 until px.size step 4) px[i] = 255.toByte()
        assertTrue(px.contentEquals(PassportEngine.straightRGBA(PassportEngine.bitmap(px, 4, 4))))
    }

    @Test
    fun bigPhotosAreDecodedSmallAndShrunkTo1600() {
        assertEquals(1, PassportEngine.sampleSize(1600, 1200))
        assertEquals(1, PassportEngine.sampleSize(3199, 2000))
        assertEquals(2, PassportEngine.sampleSize(3200, 2400))
        assertEquals(4, PassportEngine.sampleSize(8000, 6000)) // 48 MP: decoded at 2000 × 1500
        val big = PassportEngine.prepare(Bitmap.createBitmap(4000, 3000, Bitmap.Config.ARGB_8888))
        assertEquals(1600, big.width)
        assertEquals(1200, big.height)
        assertEquals(1600 * 1200 * 4, big.pixels.size)
        val small = PassportEngine.prepare(Bitmap.createBitmap(900, 1200, Bitmap.Config.ARGB_8888))
        assertEquals(900, small.width)
    }

    @Test
    fun floodFillClearsTheWallAndTheNewColourShows() {
        // A plain wall with a dark "person" standing on the bottom edge.
        val src = Bitmap.createBitmap(300, 400, Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(src).apply {
            drawColor(Color.rgb(234, 237, 241))
            drawRect(100f, 120f, 200f, 400f, android.graphics.Paint().apply { color = Color.rgb(60, 50, 45) })
        }
        val wall = PassportEngine.prepare(src)
        val cut = PassportEngine.removeBackgroundFlood(wall, FloodFill.DEFAULT_TOLERANCE)
        assertEquals(0, cut.pixels[3].toInt() and 255)
        val body = (300 * wall.width + 150) * 4
        assertEquals(255, cut.pixels[body + 3].toInt() and 255)
        val blue = PassportColor.all.first { it.name == "Light blue" }
        val frame = india.frame
        val fit = PhotoFit.initial(wall.size, frame)
        val out = PassportEngine.composite(cut.bitmap, fit, frame, blue, 413, 531)
        assertEquals(0xFF000000.toInt() or blue.rgb, out.getPixel(206, 60))
        assertEquals(Color.rgb(60, 50, 45), out.getPixel(206, 400))
        val before = PassportEngine.composite(wall.bitmap, fit, frame, blue, 413, 531)
        assertEquals(Color.rgb(234, 237, 241), before.getPixel(206, 60))
    }

    @Test
    fun lightingChangesTheShownPhotoOnly() {
        val lit = PassportEngine.lit(photo, Lighting.AUTO)
        assertTrue(lit !== photo)
        assertTrue(!lit.pixels.contentEquals(photo.pixels))
        assertTrue(PassportEngine.lit(photo, Lighting()) === photo)
    }

    @Test
    fun theCheckSeesAFittedFace() {
        val fit = PhotoFit.autoFit(DemoPortrait.FACE, india, photo.size, india.frame)
        val stats = PassportEngine.stats(photo.bitmap, fit, india.frame, white, DemoPortrait.FACE)
        assertNotNull(stats)
        val rows = PhotoCheck.rows(DemoPortrait.FACE, fit, india, india.frame, removed = false, stats = stats)
        assertEquals("Head size looks right", rows[0].label)
        assertEquals("Eyes are level", rows[1].label)
        assertEquals("Face is centred", rows[2].label)
        assertEquals("Background looks plain", rows[3].label)
        assertEquals("Lighting looks good", rows[4].label)
    }

    @Test
    fun theSittersHairAndJacketAreNotTheWallInAnySize() {
        for (p in PassportPreset.all) {
            val frame = p.frame
            val fit = PhotoFit.autoFit(DemoPortrait.FACE, p, photo.size, frame)
            // The demo's wall is plain: with the head left out and the side strips stopping at the
            // chin, every size says so.
            val stats = PassportEngine.stats(photo.bitmap, fit, frame, white, DemoPortrait.FACE)!!
            assertTrue("${p.id}: wall spread ${stats.bgStd}", stats.bgStd!! < 22)
            val rows = PhotoCheck.rows(DemoPortrait.FACE, fit, p, frame, removed = false, stats = stats)
            assertEquals(p.id, "Background looks plain", rows[3].label)
            // SnapForge's sample took the jacket in the side strips, below the chin, for wall: in a
            // USA photo it said "Background not plain" (Canada and China too).
            if (p.id == "us") {
                val snapForge = PassportEngine.stats(photo.bitmap, fit, frame, white, face = null)!!
                assertTrue("SnapForge's spread ${snapForge.bgStd}", snapForge.bgStd!! > 42)
            }
        }
    }

    @Test
    fun indiasAutoFitKeepsTheWholeHeadHairIncludedInTheFrame() {
        val frame = india.frame
        val w = frame.width.toInt()
        val h = frame.height.toInt()
        val fit = PhotoFit.autoFit(DemoPortrait.FACE, india, photo.size, frame)
        val shot = PassportEngine.composite(photo.bitmap, fit, frame, white, w, h)
        // The sitter's hair (44, 32, 27) and everything else dark above the chin: hair, brows, eyes.
        val chin = DemoPortrait.FACE.chinY * fit.scale + fit.offY
        var top = h
        var left = w
        var right = -1
        for (y in 0 until chin.toInt()) for (x in 0 until w) {
            val c = shot.getPixel(x, y)
            if (Color.red(c) < 110 && Color.green(c) < 110 && Color.blue(c) < 110) {
                top = minOf(top, y); left = minOf(left, x); right = maxOf(right, x)
            }
        }
        // Wall above the hair and on both sides of it: nothing cut off.
        assertTrue("top of the hair at row $top", top >= 0.02 * h)
        assertTrue("hair from x $left to $right of $w", left > 0 && right < w - 1)
        // The top of the hair at the crown line, give or take the sitter's own proportions; the chin
        // on the chin line, inside the frame.
        assertEquals("top of the hair at the crown line", india.crownLine * h, top.toDouble(), 0.03 * h)
        assertEquals(india.chinLine * h, chin, 1e-9)
        assertTrue(chin < h)
    }

    @Test
    fun sheetsAreThe4x6InchSheetsAtTheRightSize() {
        val cell = PassportEngine.composite(photo.bitmap, PhotoFit.initial(photo.size, india.frame), india.frame, white, 413, 531)
        val (sheet, plan) = PassportEngine.printSheet(cell, india.cell)
        assertEquals(1800, sheet.width)
        assertEquals(1200, sheet.height)
        assertEquals(8, plan.count)
        val marks = PassportEngine.cutMarksSheet(cell, india.cell)
        assertEquals(1200, marks.width)
        assertEquals(1800, marks.height)
        // White outside the photos.
        assertEquals(Color.WHITE, sheet.getPixel(0, 0))
    }

    @Test
    fun jpegsCarryTheDpiAndStayInsideTheLimits() {
        val single = PassportEngine.composite(photo.bitmap, PhotoFit.initial(photo.size, india.frame), india.frame, white, india.w, india.h)
        val jpeg = PassportEngine.jpeg(single, india.dpi, india.minKb, india.maxKb)
        assertTrue(jpeg.size <= 240 * 1024)
        assertTrue(jpeg.size >= 12 * 1024)
        // JFIF density in dots per inch.
        assertEquals(1, jpeg[13].toInt())
        assertEquals(india.dpi, ((jpeg[14].toInt() and 255) shl 8) or (jpeg[15].toInt() and 255))
        val decoded = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        assertEquals(630, decoded.width)
        assertEquals(810, decoded.height)
    }

    @Test
    fun pdfPageIsThePrintSize() {
        // PdfDocument is native, so Robolectric can't write one; the page size is checked here.
        assertEquals(99 to 128, PassportEngine.pdfPage(india)) // 630 / 457 in × 810 / 457 in
        assertEquals(144 to 144, PassportEngine.pdfPage(PassportPreset.all.first { it.id == "us" })) // 2 × 2 in
    }

    @Test
    fun theMatteBlurKeepsFlatAreasAndSoftensEdges() {
        val w = 40
        val h = 10
        val mask = ByteArray(w * h) { if (it % w < 20) 0 else 255.toByte() }
        val out = Matte.blur(mask, w, h, 2.0)
        assertEquals(0, out[0].toInt() and 255)
        assertEquals(255, out[w - 1].toInt() and 255)
        val edge = out[19].toInt() and 255
        assertTrue(edge in 60..140)
    }
}
