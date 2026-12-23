package app.printjet.measure

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.test.core.app.ApplicationProvider
import app.printjet.measure.Outline.Next
import app.printjet.pdftools.PdfTools
import app.printjet.scan.Corners
import app.printjet.scan.JpegInfo
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.roundToInt
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What is measured, and what of it is shown: the numbers behind the Measure tool. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class MeasureTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val usual = Locale.getDefault()

    @After
    fun back() = Locale.setDefault(usual)

    private fun Offset.toPixel() = Offset(x.roundToInt().toFloat(), y.roundToInt().toFloat())

    private fun assertNear(message: String, wanted: Double, got: Double, percent: Double) =
        assertEquals("$message: $got for $wanted", wanted, got, wanted * percent / 100)

    // The surface.

    @Test
    fun aRectangleInPerspectiveComesOutRight() {
        // A sheet of A4 beside a table top of 62.5 x 41 cm, however the camera is held.
        for (lean in listOf(0.0, 20.0, 45.0, 60.0)) for (spin in listOf(0.0, 33.0, -70.0)) for (lens in listOf(0.5, 0.75, 1.5)) {
            val camera = PinholeCamera(lean, spin, 2.0 * lens / 0.75, Place(0.4, 0.2), lens = lens)
            val plane = Plane(camera.see(0.0, 0.0, 0.210, 0.297), 0.210, 0.297)
            val seen = camera.see(0.25, -0.05, 0.625, 0.41).all
            val places = seen.map { plane.at(it)!! }
            val what = "lean $lean, spin $spin, lens $lens"
            assertNear(what, 0.625, places[0].to(places[1]), 0.5)
            assertNear(what, 0.41, places[1].to(places[2]), 0.5)
            assertNear("$what, across", hypot(0.625, 0.41), places[0].to(places[2]), 0.5)
            assertNear("$what, area", 0.625 * 0.41, Outline.area(places), 0.5)
            for ((p, there) in places.zip(seen)) assertEquals(0f, (plane.toPhoto(p) - there).getDistance(), 0.05f)
        }
    }

    @Test
    fun cornersSetToTheNearestPixelAreGoodEnough() {
        for (lean in listOf(0.0, 25.0, 45.0)) {
            val camera = PinholeCamera(lean, 12.0, 0.75, Place(0.2, 0.15))
            val plane = Plane(Corners.of(camera.see(0.0, 0.0, 0.297, 0.210).all.map { it.toPixel() }), 0.297, 0.210)
            val places = camera.see(0.1, 0.22, 0.3, 0.12).all.map { plane.at(it.toPixel())!! }
            assertNear("long side at $lean", 0.3, places[0].to(places[1]), 0.5)
            assertNear("short side at $lean", 0.12, places[1].to(places[2]), 0.5)
            assertNear("area at $lean", 0.036, Outline.area(places), 0.5)
        }
    }

    @Test
    fun beyondTheHorizonThereIsNoSurface() {
        val camera = PinholeCamera(80.0, 0.0, 1.0, Place(0.1, 0.1))
        val plane = Plane(camera.see(0.0, 0.0, 0.210, 0.297), 0.210, 0.297)
        assertNull("the wall behind the table", plane.at(Offset(1280f, 0f)))
        assertTrue(plane.at(Offset(1280f, 1900f)) != null)
        assertEquals(Next.NOTHING, Outline().next(Offset(1280f, 0f), plane))
    }

    @Test
    fun itSeesWhetherTheKnownThingLiesAcrossWithEveryLens() {
        // A phone's 0.5x, 1x, 2x and 3x lens, for a photo of 4:3.
        for (film in listOf(13, 26, 52, 70)) for (lean in listOf(0.0, 30.0, 45.0, 60.0)) for (known in listOf(Known.A4, Known.LETTER, Known.CARD)) {
            val lens = film / 43.27 * 1.25
            val camera = PinholeCamera(lean, 5.0, 1.2 * lens / 0.75, Place(0.1, 0.1), lens = lens)
            val told = Plane.lens(film, camera.size)
            val across = camera.see(0.0, 0.0, known.long, known.short)
            val upright = camera.see(0.0, 0.0, known.short, known.long)
            val what = "${known.kind} at $lean with $film mm"
            assertTrue("$what, across", Plane.shape(across, camera.size, told) > 1)
            assertTrue("$what, upright", Plane.shape(upright, camera.size, told) < 1)
            assertTrue(what, known.fits(across, camera.size, told) && known.fits(upright, camera.size, told))
        }
        val size = PinholeCamera(0.0, 0.0, 1.0, Place(0.0, 0.0)).size
        assertEquals("nothing in the photo: the main camera", 0.75f, Plane.lens(null, size), 0.002f)
        assertEquals("0 stands for not known", Plane.lens(26, size), Plane.lens(0, size), 0f)
        assertFalse("a square isn't a bank card", Known.CARD.fits(Corners.all(100f, 100f), size, Plane.lens(null, size)))
    }

    // The points. One pixel is a millimetre here.

    private val flat = Plane(Corners.all(210f, 297f), 0.210, 0.297)
    private fun Outline.at(x: Int, y: Int): Outline = Offset(x.toFloat(), y.toFloat()).let { p -> plus(near(p, 16f) ?: p, flat) }
    private val corner = Outline().at(0, 0).at(300, 0).at(300, 400)

    @Test
    fun plusSetsPointsAndMeasuresTheLines() {
        assertEquals(listOf(0.3, 0.4), corner.lengths(flat).map { Math.round(it!! * 1e6) / 1e6 })
        assertTrue(corner.drawing)
        assertEquals("the live line", 0.25, corner.live(Offset(300f, 150f), flat)!!.to(Place(0.3, 0.4)), 1e-6)
        assertNull(Outline().live(Offset(1f, 1f), flat))
    }

    @Test
    fun plusOnTheFirstPointClosesTheShape() {
        val closed = corner.at(10, 10)
        assertTrue(closed.closed)
        assertFalse(closed.drawing)
        assertEquals("the closing line counts too", 1.2, closed.lengths(flat).sumOf { it!! }, 1e-6)
        assertEquals(0.06, Measured(closed.places(flat)!!, true).area!!, 1e-6)
        assertEquals("then + is locked", closed, closed.at(500, 500))
        val two = Outline().at(0, 0).at(300, 0)
        assertEquals("two points enclose nothing", two, two.at(0, 0))
        assertNull(Measured(corner.places(flat)!!, false).area)
        assertNull("nor do three in a row", Measured(listOf(Place(0.0, 0.0), Place(1.0, 0.0), Place(2.0, 0.0)), true).area)
    }

    @Test
    fun plusOnTheLastPointStopsAndEitherEndGoesOn() {
        val stopped = corner.at(305, 395)
        assertFalse(stopped.drawing)
        assertEquals(3, stopped.spots.size)
        assertEquals("away from the ends + does nothing", stopped, stopped.at(100, 200))
        assertEquals("nor on a point in between", stopped, stopped.at(300, 0))
        val on = stopped.at(300, 400).at(0, 400)
        assertEquals(listOf(0.3, 0.4, 0.3), on.lengths(flat).map { Math.round(it!! * 1e6) / 1e6 })
        val fromFirst = stopped.at(0, 0)
        assertEquals("the live line starts at the first point", Offset.Zero, fromFirst.spots.last().at)
        assertEquals("and closing is at the other end now", Next.CLOSE, fromFirst.next(Offset(300f, 400f), flat))
        assertFalse("the only point: stop", Outline().at(5, 5).at(5, 5).drawing)
    }

    @Test
    fun undoStopsFirstAndThenTakesTheNewestPoint() {
        val fromFirst = corner.at(300, 400).at(0, 0).at(0, 500)
        assertEquals(4, fromFirst.spots.size)
        var o = fromFirst.undo()
        assertEquals("nothing goes at first", fromFirst.copy(drawing = false), o)
        o = o.undo()
        assertEquals("the newest is the one added at the first point", setOf(1, 2, 3), o.spots.map { it.n }.toSet())
        o = o.undo()
        assertEquals("then the last one of before", listOf(Offset(300f, 0f), Offset.Zero), o.spots.map { it.at })
        assertEquals("one goes on from what is left", Next.CARRY_ON, o.next(Offset(300f, 0f), flat))
        assertEquals(Outline(), o.undo().undo())

        val closed = corner.at(0, 0)
        assertEquals("a closed shape opens, with all its points", corner.copy(drawing = false), closed.undo())
        assertEquals(2, closed.undo().undo().spots.size)
    }

    @Test
    fun aHundredMetresAndNoMore() {
        val far = Outline().at(0, 0).at(60_000, 0)
        assertEquals(Next.ADD, far.next(Offset(60_000f, 40_000f), flat))
        assertEquals("a millimetre too far", Next.NOTHING, far.next(Offset(60_000f, 40_001f), flat))
        assertEquals("the live line stops at what is left", 40.0, far.live(Offset(60_000f, 90_000f), flat)!!.to(Place(60.0, 0.0)), 1e-3)
        assertEquals(far, far.at(60_000, 41_000))
        val angle = far.at(60_000, 25_000)
        assertEquals("closing would be 150 m", Next.NOTHING, angle.next(Offset.Zero, flat))
    }

    @Test
    fun aLineWithAnEndOffTheSurfaceHasNoLengthAndTheOthersKeepTheirs() {
        // Leaning far away: everything above y = 600 or so is beyond the horizon.
        val leaning = Plane(Corners(Offset(700f, 800f), Offset(900f, 800f), Offset(1300f, 1200f), Offset(300f, 1200f)), 0.210, 0.297)
        val (a, b, c) = listOf(Offset(800f, 60f), Offset(500f, 900f), Offset(900f, 1000f)).mapIndexed { i, p -> Spot(p, i + 1) }
        val own = leaning.at(b.at)!!.to(leaning.at(c.at)!!)
        assertEquals(listOf(null, own), Outline(listOf(a, b, c)).lengths(leaning))
        assertEquals(listOf(null, own, null), Outline(listOf(a, b, c), closed = true).lengths(leaning))
        assertNull(Outline(listOf(a, b, c)).places(leaning))
    }

    // The numbers.

    @Test
    fun numbersAreCutOffNotRounded() {
        Locale.setDefault(Locale.UK)
        assertEquals("1.23 m", LengthUnit.M.length(1.239))
        assertEquals("123.99 cm", LengthUnit.CM.length(1.23999))
        assertEquals("29.00 cm", LengthUnit.CM.length(0.29))
        assertEquals("1239.00 mm", LengthUnit.MM.length(1.239))
        assertEquals("3.28 ft", LengthUnit.FT.length(1.0))
        assertEquals("1.09 yd", LengthUnit.YD.length(1.0))
        assertEquals("0.9 m", LengthUnit.M.length(0.99, 1))
        assertEquals(listOf("2000000.00 mm", "20000.00 cm", "2.00 m", "21.52 ft", "2.39 yd"), LengthUnit.entries.map { it.area(2.0) })
        assertEquals(listOf("mm", "cm", "m", "ft", "yd"), LengthUnit.entries.map { it.sign })
        Locale.setDefault(Locale.GERMANY)
        assertEquals("1,23 m", LengthUnit.M.length(1.239))
    }

    @Test
    fun feetForAmericansAndTheBritishCentimetresForTheRest() {
        assertEquals(listOf(LengthUnit.FT, LengthUnit.FT, LengthUnit.CM, LengthUnit.CM), listOf(Locale.US, Locale.UK, Locale.CANADA, Locale.GERMANY).map(LengthUnit::first))
    }

    // The drawing.

    private val room = Measured(listOf(Place(0.0, 0.0), Place(4.0, 1.0), Place(3.4, 3.4), Place(1.8, 3.0), Place(1.6, 3.8), Place(-0.8, 3.2)), true)
    private val line = Measured(listOf(Place(0.0, 0.0), Place(1.0, 0.2), Place(1.6, 1.1)), false)

    private fun Bitmap.blue(x: Int, y: Int) = getPixel(x, y).let { Color.blue(it) > 140 && Color.red(it) < 120 && Color.green(it) < 120 }

    @Test
    fun theSheetHasTheSizeThatWasChosen() {
        fun size(s: SheetSize, lying: Boolean) = Drawing(room, LengthUnit.M, s, lying).run { width to height }
        assertEquals(595 to 842, size(SheetSize.A4, false))
        assertEquals(842 to 595, size(SheetSize.A4, true))
        assertEquals(612 to 792, size(SheetSize.LETTER, false))
        assertEquals(1008 to 612, size(SheetSize.LEGAL, true))
        assertTrue(size(SheetSize.ORIGINAL, false).let { (w, h) -> h >= w })
        assertTrue(size(SheetSize.ORIGINAL, true).let { (w, h) -> h <= w })
    }

    @Test
    fun theFirstLineIsParallelToASideAndEverythingIsOnTheSheet() {
        for (m in listOf(room, line)) for (size in SheetSize.entries) for (lying in listOf(false, true)) {
            val d = Drawing(m, LengthUnit.CM, size, lying)
            val b = d.picture(72f)
            val found = (0 until b.height).flatMap { y -> (0 until b.width).filter { x -> b.blue(x, y) }.map { it to y } }
            assertTrue("$size $lying has lines", found.size > 200)
            // 20 around the sheet and 6 % of the rest are free, on a screen 360 wide.
            val free = minOf(d.width, d.height) / 360.0 * 20
            assertTrue("$size $lying", found.all { (x, y) -> x > free && x < d.width - free && y > free && y < d.height - free })
            val most = maxOf(found.groupBy { it.first }.maxOf { it.value.size }, found.groupBy { it.second }.maxOf { it.value.size })
            assertTrue("$size $lying: a line along a side, $most", most > 60)
            System.getenv("PRINTJET_SHOTS")?.let { to -> File(to).mkdirs(); File(to, "drawing-${m.places.size}-$size-${if (lying) "lying" else "upright"}.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
            b.recycle()
        }
    }

    @Test
    fun withMoreDotsItIsTheSameDrawing() {
        val d = Drawing(room, LengthUnit.CM, SheetSize.A4, false)
        val (small, large) = d.picture(72f) to d.picture(216f)
        fun box(b: Bitmap, by: Int) = (0 until b.height step by).flatMap { y -> (0 until b.width step by).filter { x -> b.getPixel(x, y) != Color.WHITE }.map { it / by to y / by } }
            .let { p -> listOf(p.minOf { it.first }, p.maxOf { it.first }, p.minOf { it.second }, p.maxOf { it.second }) }
        for ((a, b) in box(small, 1).zip(box(large, 3))) assertEquals(a.toDouble(), b.toDouble(), 2.0)
    }

    @Test
    fun aStraightLineCanBeDrawnToo() {
        for (size in SheetSize.entries) for (lying in listOf(false, true)) {
            val d = Drawing(Measured(listOf(Place(0.0, 0.0), Place(0.0, 0.5)), false), LengthUnit.CM, size, lying)
            assertTrue(d.picture(72f).run { width == d.width && height == d.height })
        }
    }

    @Test
    fun theFilesAreMade() {
        val d = Drawing(room, LengthUnit.M, SheetSize.A4, false)
        val jpg = File(folder.root, "a.jpg").also { d.writeJpeg(it, 90) }
        val (w, h) = JpegInfo.read(jpg)!!.run { width to height }
        assertEquals("300 dots an inch", 2479 to 3508, w to h)
        val pdf = File(folder.root, "a.pdf").also { d.writePdf(it, 90) }
        System.getenv("PRINTJET_SHOTS")?.let { pdf.copyTo(File(File(it).apply { mkdirs() }, "drawing.pdf"), overwrite = true) }
        assertEquals("nothing is left beside it", setOf("a.jpg", "a.pdf"), folder.root.list()!!.toSet())
        PdfTools.init(ApplicationProvider.getApplicationContext())
        PDDocument.load(pdf).use { doc ->
            assertEquals(1, doc.numberOfPages)
            assertEquals(595f to 842f, doc.getPage(0).mediaBox.run { width to height })
            val words = PDFTextStripper().getText(doc)
            assertTrue(words, words.contains("Total length = ") && words.contains("Area = "))
        }
        assertTrue("Drawing. Total length = ".let { d.description.startsWith(it) } && d.description.endsWith("m²"))
    }
}
