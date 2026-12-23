package app.printjet

import android.graphics.Bitmap
import android.graphics.Color
import app.printjet.scan.CleanUp
import app.printjet.scan.DocFilter
import app.printjet.scan.DocFilter.Mode
import app.printjet.scan.Fix
import app.printjet.scan.Look
import app.printjet.scan.ScanImaging
import app.printjet.scan.Small
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The filters and the clean-up, on made-up photos. PRINTJET_SHOTS=<folder> keeps the results to be looked at. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ScanLooksTest {

    private fun with(b: Bitmap, look: Look, vararg fixes: Fix): Bitmap {
        val to = ArrayPixels(b.width, b.height)
        DocFilter.apply(ArrayPixels.of(b), to, look, fixes.toSet())
        return to.toBitmap()
    }

    private fun Bitmap.luma(x: Int, y: Int) = DocFilter.luma(getPixel(x, y))

    /** Mean brightness of a patch of bare paper: top left, or bottom right where the shadow is. */
    private fun Bitmap.paper(x: Int, y: Int): Int = (0 until 400).sumOf { luma(x + it % 20, y + it / 20) } / 400

    private val TOP = 40 to 40
    private val SHADE = 1140 to 1500

    @Test
    fun everyFilterOnEveryKindOfPhoto() {
        val shadow = MadeUpPhotos.lit(MadeUpPhotos.page(pencil = true), shadow = true)
        val warm = MadeUpPhotos.lit(MadeUpPhotos.page(colours = true), warm = true)
        val colour = MadeUpPhotos.lit(MadeUpPhotos.page(colours = true), shadow = true)
        for ((name, photo) in listOf("shadow" to shadow, "warm" to warm, "colour" to colour)) {
            MadeUpPhotos.show("look-$name", *Mode.entries.map { with(photo, Look(it)) }.toTypedArray())
        }
        MadeUpPhotos.show("office", *(0..3).map { with(shadow, Look(Mode.OFFICE, texture = it)) }.toTypedArray())
        for (mode in listOf(Mode.BLACK_WHITE, Mode.CLEAR, Mode.GREY, Mode.BRIGHT, Mode.ORIGINAL))
            MadeUpPhotos.show("strength-$mode", *listOf(0, 25, 50, 75, 100).map { with(shadow, Look(mode, it)) }.toTypedArray())
    }

    @Test
    fun shadowsGoWhereTheFilterWhitensThePaper() {
        val photo = MadeUpPhotos.lit(MadeUpPhotos.page(), shadow = true)
        assertTrue(photo.paper(SHADE.first, SHADE.second) < 130)
        for (mode in listOf(Mode.BLACK_WHITE, Mode.CLEAR, Mode.GREY)) {
            val done = with(photo, Look(mode))
            assertTrue("$mode top", done.paper(TOP.first, TOP.second) > 240)
            assertTrue("$mode shade ${done.paper(SHADE.first, SHADE.second)}", done.paper(SHADE.first, SHADE.second) > 235)
            // And at its soft edge, all along a row without writing.
            val darkest = (0..1180 step 20).minOf { done.paper(it, 1300) }
            assertTrue("$mode edge $darkest", darkest > 235)
        }
    }

    @Test
    fun originalAtZeroIsThePictureItself() {
        val photo = MadeUpPhotos.lit(MadeUpPhotos.page(colours = true))
        assertTrue(with(photo, Look.PLAIN).sameAs(photo))
    }

    @Test
    fun brightMakesGreyPaperWhiteAndTextDarkInSteps() {
        fun at(strength: Int) = DocFilter.curve(Mode.BRIGHT, strength / 100f, strength)
        for (s in listOf(0, 19)) assertEquals((0..255).toList(), at(s).toList())
        assertTrue("grey paper ${at(50)[190]}", at(50)[190] >= 250)
        assertTrue("text ${at(50)[90]}", at(50)[90] <= 30)
        assertEquals(255, at(100)[190])
        assertTrue("grey text ${at(100)[110]}", at(100)[110] <= 30)
        assertTrue(at(20)[190] < at(40)[190])
    }

    @Test
    fun aBigPhotoIsDecodedAtHalfItsSize() {
        assertEquals("48 megapixels for a page", 4000, ScanImaging.decodeEdge(8000, 4200))
        assertEquals("and for a paper cut out of it", 4000, ScanImaging.decodeEdge(8000, 5600))
        assertEquals("12 megapixels stay as they are", 4000, ScanImaging.decodeEdge(4000, 4000))
        assertEquals("a half would be too coarse", 4200, ScanImaging.decodeEdge(6000, 4200))
        assertEquals("a small preview", 1000, ScanImaging.decodeEdge(8000, 1000))
    }

    @Test
    fun autoKeepsColoursAndMakesTheRestBlackAndWhite() {
        fun colourful(b: Bitmap) = DocFilter.isColourful(Small.of(ArrayPixels.of(b)))
        assertFalse(colourful(MadeUpPhotos.lit(MadeUpPhotos.page(), shadow = true)))
        assertFalse("yellow light is not a colour", colourful(MadeUpPhotos.lit(MadeUpPhotos.page(), warm = true)))
        assertTrue(colourful(MadeUpPhotos.lit(MadeUpPhotos.page(colours = true))))
        assertTrue(colourful(MadeUpPhotos.lit(MadeUpPhotos.page(colours = true), shadow = true, warm = true)))
    }

    @Test
    fun aTwelveMegapixelPageIsFast() {
        val b = Bitmap.createScaledBitmap(MadeUpPhotos.lit(MadeUpPhotos.page(), shadow = true), 3000, 4000, true)
        val from = ArrayPixels.of(b)
        val to = ArrayPixels(3000, 4000)
        for (mode in Mode.entries) {
            DocFilter.apply(from, to, Look(mode))
            val start = System.nanoTime()
            DocFilter.apply(from, to, Look(mode))
            println("12 MP $mode: ${(System.nanoTime() - start) / 1_000_000} ms")
        }
    }

    @Test
    fun cleanUpFindsOnlyWhatIsThere() {
        fun needed(b: Bitmap) = CleanUp.needed(ArrayPixels.of(b)).also { println("needed $it soft ${CleanUp.softness(ArrayPixels.of(b))}") }
        val clean = MadeUpPhotos.page()
        assertEquals(emptySet<Fix>(), needed(clean))
        assertEquals("a colour picture is no finger", emptySet<Fix>(), needed(MadeUpPhotos.page(colours = true)))
        assertEquals(setOf(Fix.LIGHT), needed(MadeUpPhotos.lit(clean, shadow = true)))
        assertEquals(setOf(Fix.LIGHT), needed(MadeUpPhotos.lit(clean, warm = true)))
        assertEquals(setOf(Fix.SHARPEN), needed(MadeUpPhotos.blurred(clean, 2)))
        for (skin in SKINS) assertEquals(setOf(Fix.FINGERS), needed(MadeUpPhotos.withFingers(clean, skin)) - Fix.EDGES)
        // A brown table has the colour of skin, too; either fix covers it.
        assertEquals(setOf(Fix.EDGES), needed(foldedCorner()) - Fix.FINGERS)
    }

    @Test
    fun cleanUpPutsThePageRight() {
        val clean = MadeUpPhotos.page()
        val fingers = SKINS.map { MadeUpPhotos.withFingers(MadeUpPhotos.lit(clean, shadow = true), it) }
        val without = fingers.map { with(it, Look.PLAIN, Fix.FINGERS) }
        MadeUpPhotos.show("fix-fingers", *fingers.zip(without).flatMap { listOf(it.first, it.second) }.toTypedArray())
        without.forEach { b ->
            assertTrue("thumb ${b.luma(40, 765)} paper ${b.luma(40, 900)}", kotlin.math.abs(b.luma(40, 765) - b.luma(40, 900)) < 14)
            assertEquals("the text stays", fingers[0].getPixel(300, 300), b.getPixel(300, 300))
        }
        val shade = MadeUpPhotos.lit(MadeUpPhotos.page(colours = true), shadow = true, warm = true)
        val even = with(shade, Look.PLAIN, Fix.LIGHT)
        MadeUpPhotos.show("fix-light", shade, even)
        assertTrue(kotlin.math.abs(even.paper(TOP.first, TOP.second) - even.paper(SHADE.first, SHADE.second)) < 8)
        val soft = MadeUpPhotos.lit(MadeUpPhotos.blurred(clean, 2))
        val crisp = with(soft, Look.PLAIN, Fix.SHARPEN)
        MadeUpPhotos.show("fix-blur", *listOf(soft, crisp).map { Bitmap.createBitmap(it, 100, 120, 500, 420) }.toTypedArray())
        val before = CleanUp.softness(ArrayPixels.of(soft))
        val after = CleanUp.softness(ArrayPixels.of(crisp))
        assertTrue("softness $before -> $after", after < before * 0.85f)
        val folded = foldedCorner()
        val whole = with(folded, Look.PLAIN, Fix.EDGES)
        MadeUpPhotos.show("fix-edges", folded, whole)
        assertTrue(whole.luma(1190, 10) > 235)
    }

    /** The top right corner is folded away and shows the table. */
    private fun foldedCorner() = MadeUpPhotos.page().also { b ->
        android.graphics.Canvas(b).drawPath(
            android.graphics.Path().apply { moveTo(1040f, 0f); lineTo(1200f, 0f); lineTo(1200f, 190f); close() },
            android.graphics.Paint().apply { color = Color.rgb(60, 45, 35) }
        )
    }

    private companion object {
        val SKINS = listOf(Color.rgb(225, 175, 150), Color.rgb(205, 150, 120), Color.rgb(140, 90, 65), Color.rgb(85, 55, 42))
    }
}
