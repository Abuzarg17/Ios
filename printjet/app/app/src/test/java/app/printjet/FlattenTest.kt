package app.printjet

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.ui.geometry.Offset
import app.printjet.BentPages.Kind
import app.printjet.BentPages.Photo
import app.printjet.BentPages.Pose
import app.printjet.scan.Corners
import app.printjet.scan.Flat
import app.printjet.scan.Flatten
import app.printjet.scan.Lines
import app.printjet.scan.TextRow
import app.printjet.scan.flattened
import app.printjet.scan.straightened
import java.io.File
import java.util.concurrent.CancellationException
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Made-up pages, bent in a known way: how straight they are afterwards is measured against what is
 * known of them, not against what the code thinks. `PRINTJET_SHOTS` keeps some as pictures;
 * `PRINTJET_FLATTEN_ALL=1` bends every kind of page in all eight ways, not in every other one.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class FlattenTest {
    private val all = System.getenv("PRINTJET_FLATTEN_ALL") == "1"
    private val out = System.getenv("PRINTJET_SHOTS")?.let(::File)

    private fun keep(name: String, photo: Photo, flat: Flat?) {
        val folder = out ?: return
        folder.mkdirs()
        fun save(end: String, b: Bitmap) = File(folder, "${name.replace(' ', '_')}-$end.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        save("before", photo.picture.straightened(photo.corners))
        if (flat != null) save("after", photo.picture.flattened(flat, flat.width, flat.height))
    }

    private val fromBelow = Pose("book from below", pitch = 18.0, yaw = 4.0, roll = 2.0, slope = BentPages.BOOK)
    private val fromTop = Pose("book from top", pitch = -14.0, yaw = -7.0, roll = -4.0, slope = BentPages.BOOK)
    private val rolled = Pose("rolled below", pitch = 20.0, yaw = 8.0, slope = BentPages.ROLLED)
    private val folded = Pose("folded", pitch = 15.0, roll = 3.0, slope = BentPages.FOLDED)
    private val poses = listOf(
        Pose("book above", slope = BentPages.BOOK), fromBelow, fromTop, Pose("rolled above", slope = BentPages.ROLLED), rolled, folded,
        Pose("wave", pitch = 12.0, yaw = -5.0, slope = BentPages.WAVE),
        Pose("tele", pitch = 15.0, far = 2.0, lens = 1.1, slope = BentPages.BOOK)
    )

    /** What is wrong with the page after flattening; empty if it is as it should be. [most]: how far from straight, in % of the page's height. */
    private fun faults(name: String, photo: Photo, flat: Flat?, most: Double, side: Boolean = false, widths: Double = 1.2): List<String> {
        val (bent, uneven) = photo.measure(null, side)
        if (flat == null) return listOf("$name: nothing found")
        val (left, letters) = photo.measure(flat, side)
        println("%-44s %5.2f %% -> %4.2f %%   letters %.2f -> %.2f".format(name, bent * 100, left * 100, uneven, letters))
        return listOfNotNull(
            "$name: still $left bent".takeIf { left * 100 > most || left > bent / 2 },
            "$name: letters ${letters}x as wide as others".takeIf { letters > widths },
            "$name: not sound".takeIf { !flat.isSound }
        )
    }

    private fun assertBent(kinds: List<Kind>) {
        val faults = kinds.flatMap { k -> poses.filterIndexed { i, _ -> all || (i + k.ordinal) % 2 == 0 }.map { k to it } }.map { (kind, pose) ->
            val photo = BentPages.photo(BentPages.page(kind), pose)
            listOf(true, false).flatMap { cropped ->
                val flat = Flatten.find(photo.picture, photo.corners.takeIf { cropped }, lens = pose.lens.toFloat())
                val name = "$kind ${pose.name}${if (cropped) "" else " whole"}"
                if (cropped && (pose === fromTop || pose === folded)) keep(name, photo, flat)
                // The page is 1500 x 2100; cropped it has to come out in about that shape.
                val shape = flat?.takeIf { cropped }?.let { it.width / it.height.toFloat() } ?: 0.714f
                faults(name, photo, flat, 0.3) + listOfNotNull("$name: shape $shape".takeIf { abs(shape - 0.714f) > 0.022f })
            }.also { photo.picture.recycle() }
        }.flatten()
        assertEquals("", faults.joinToString("\n"))
    }

    @Test
    fun textInOneAndTwoColumnsComesOutStraight() = assertBent(listOf(Kind.TEXT, Kind.SMALL, Kind.TWO_COLUMNS))

    @Test
    fun tablesAndLargePrintComeOutStraight() = assertBent(listOf(Kind.TABLE, Kind.LARGE))

    @Test
    fun arabicAndPagesWithAPhotoComeOutStraight() = assertBent(listOf(Kind.ARABIC, Kind.PHOTO_AND_LINES))

    @Test
    fun pagesThatLieOrWereCroppedInAnUnusualWay() {
        val text = BentPages.page(Kind.TEXT)
        val book = BentPages.photo(text, fromBelow)
        fun case(name: String, photo: Photo, cropped: Boolean, most: Double, side: Boolean = false, lens: Float = Flatten.LENS, widths: Double = 1.2): List<String> {
            val flat = Flatten.find(photo.picture, photo.corners.takeIf { cropped }, lens = lens)
            keep(name, photo, flat)
            return faults(name, photo, flat, most, side, widths)
        }
        val spread = Pose("open", pitch = 16.0, yaw = 3.0, slope = BentPages.OPEN)
        val cases = listOf<() -> List<String>>(
            { case("on its side", book.onItsSide(), true, 0.2, side = true) },
            { case("on its side whole", BentPages.photo(text, fromTop).onItsSide(), false, 0.2, side = true) },
            // As Google's scanner hands pages over.
            { case("cut out book", BentPages.photo(text, fromTop).cutOut(), false, 0.15) },
            { case("cut out rolled", BentPages.photo(text, rolled).cutOut(), false, 0.15) },
            { case("cut out folded", BentPages.photo(BentPages.page(Kind.TWO_COLUMNS), folded).cutOut(), false, 0.15) },
            { case("ruled paper", BentPages.photo(BentPages.page(Kind.RULED), fromBelow), true, 0.2) },
            { case("lens too long", book, true, 0.35, lens = 1.2f) },
            { case("lens too wide", book, true, 0.35, lens = 0.5f, widths = 1.3) },
            { case("crop beside the page", book.with(book.corners.let { it.copy(topLeft = it.topLeft + Offset(120f, 60f), bottomRight = it.bottomRight + Offset(-70f, -110f)) }), true, 0.35, widths = 1.2) },
            { case("crop of a part", book.with(Corners(Offset(500f, 700f), Offset(1400f, 700f), Offset(1400f, 1500f), Offset(500f, 1500f))), true, 0.3) },
            // Measured across the fold itself, where the paper has a sharp edge and nothing is written, and beyond the poem's lines.
            { case("open book", BentPages.photo(BentPages.page(Kind.SPREAD), spread), true, 0.6, widths = 1.4) },
            { case("poem", BentPages.photo(BentPages.page(Kind.POEM), fromBelow), true, 0.6) }
        )
        assertEquals("", cases.flatMap { it() }.joinToString("\n"))
    }

    @Test
    fun whatIsFlatOrCannotBeToldStaysAsItIs() {
        val level = Pose("flat", slope = BentPages.FLAT)
        val askew = Pose("flat askew", pitch = 20.0, yaw = 10.0, roll = 5.0, slope = BentPages.FLAT)
        val unclear = listOf(Kind.HANDWRITING, Kind.PHOTO, Kind.EMPTY, Kind.DRAWING, Kind.FEW_LINES)
        val touched = (Kind.entries.flatMap { listOf(it to level, it to askew) } + unclear.map { it to fromBelow }).map { (kind, pose) ->
            val photo = BentPages.photo(BentPages.page(kind), pose)
            listOf(photo.corners, null).filter { Flatten.find(photo.picture, it) != null }.map { "$kind ${pose.name} ${if (it == null) "whole" else "cropped"}" }.also { photo.picture.recycle() }
        }.flatten()
        assertEquals(emptyList<String>(), touched)
    }

    @Test
    fun aFlattenedPageIsFlatWhenLookedAtAgain() {
        val photo = BentPages.photo(BentPages.page(Kind.TEXT), fromBelow)
        val flat = Flatten.find(photo.picture, photo.corners)!!
        assertEquals(null, Flatten.find(photo.picture.flattened(flat, flat.width, flat.height)))
    }

    @Test
    fun aCopyGivesTheSameShapeAsThePictureItself() {
        val photo = BentPages.photo(BentPages.page(Kind.TEXT), fromBelow)
        val half = Bitmap.createScaledBitmap(photo.picture, photo.picture.width / 2, photo.picture.height / 2, true)
        val corners = Corners.of(photo.corners.all.map { it / 2f })
        val large = Flatten.find(photo.picture, photo.corners)!!
        val small = Flatten.find(half, corners, scale = 2f)!!
        assertEquals(large.width.toFloat(), small.width.toFloat(), large.width * 0.03f)
        assertEquals(large.height.toFloat(), small.height.toFloat(), large.height * 0.03f)
        assertTrue(photo.measure(small).first < 0.004)
    }

    @Test
    fun itCanBeEndedOnTheWay() {
        val photo = BentPages.photo(BentPages.page(Kind.TEXT), fromBelow)
        var calls = 0
        assertThrows(CancellationException::class.java) { Flatten.find(photo.picture, photo.corners) { if (++calls == 5) throw CancellationException() } }
        assertEquals(5, calls)
    }

    @Test
    fun aGridThatChangesNothingDrawsThePictureAsItIs() {
        // Wider than one tile, and with a colour of its own at every place.
        val b = Bitmap.createBitmap(IntArray(300 * 200) { Color.rgb(it % 300 * 255 / 299, it / 300, 90) }, 300, 200, Bitmap.Config.ARGB_8888)
        val same = Flat(300, 200, (0..Flat.DOWN).flatMap { y -> (0..Flat.ACROSS).flatMap { x -> listOf(x * 100_000 / Flat.ACROSS, y * 100_000 / Flat.DOWN) } })
        assertTrue(same.isSound)
        assertFalse(same.copy(points = same.points.drop(1)).isSound)
        assertEquals(Offset(0.25f, 0.6f), same.at(0.25f, 0.6f))
        val drawn = b.flattened(same, 300, 200)
        for (y in 0 until 200 step 7) for (x in 0 until 300) for (shift in listOf(16, 8, 0)) {
            assertEquals("$x $y", (b.getPixel(x, y) shr shift and 0xFF).toFloat(), (drawn.getPixel(x, y) shr shift and 0xFF).toFloat(), 1f)
        }
        assertNotNull(b.flattened(same, 1, 1))
    }

    @Test
    fun whatWasCroppedAwayStaysAway() {
        // Along the page's own lines, with more of the text on every side.
        val photo = BentPages.photo(BentPages.page(Kind.TEXT), fromBelow, crop = listOf(0.2 to 0.3, 0.8 to 0.3, 0.8 to 0.7, 0.2 to 0.7))
        val flat = Flatten.find(photo.picture, photo.corners)!!
        val along = (0..20).map { it / 20f }
        // How far the flat page goes beyond the crop, as a part of the crop's own size.
        val beyond = listOf(
            along.maxOf { 0.2 - photo.place(flat, 0f, it).first } / 0.6,
            along.maxOf { photo.place(flat, 1f, it).first - 0.8 } / 0.6,
            along.maxOf { 0.3 - photo.place(flat, it, 0f).second } / 0.4,
            along.maxOf { photo.place(flat, it, 1f).second - 0.7 } / 0.4
        )
        assertTrue("left, right, above, below: $beyond", beyond.max() < 0.03)
    }

    @Test
    fun aPageNumberInTheCornerStaysOnThePage() {
        val page = BentPages.page(Kind.TEXT)
        Canvas(page).drawText("27", 80f, 2030f, Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 34f })
        // Cropped askew: the number is in the crop, but lower than the middle of the crop's lower edge.
        val photo = BentPages.photo(page, fromBelow, crop = listOf(0.0 to 0.0, 1.0 to 0.0, 1.0 to 0.9, 0.0 to 1.0))
        val flat = Flatten.find(photo.picture, photo.corners)!!
        val end = photo.place(flat, 0.06f, 1f).second
        assertTrue("$end", end > 2032 / 2100.0)
    }

    @Test
    fun theGrainOfAWoodenTableIsNoPartOfThePage() {
        val photo = BentPages.photo(BentPages.page(Kind.TEXT), fromBelow, table = BentPages.WOOD)
        val flat = Flatten.find(photo.picture, photo.corners)
        assertEquals("", faults("on wood", photo, flat, 0.3).joinToString("\n"))
        val (top, bottom) = listOf(0f, 1f).map { photo.place(flat!!, 0.5f, it).second }
        assertTrue("$top to $bottom", top > -0.03 && bottom < 1.03)
    }

    @Test
    fun aFullPageIsJudgedByEnoughOfItsLines() {
        fun lines(n: Int) = Lines(List(n) { i -> TextRow(FloatArray(20) { it * 10f }, FloatArray(20) { i * 7f }, Offset(0f, i * 7f), Offset(190f, i * 7f)) }, emptyList(), 8f, 1f, emptyList())
        assertEquals(150, lines(150).enough().all.size)
        val some = lines(400).enough().all
        assertTrue("${some.size}", some.size in 75..150)
        // From all over it.
        assertTrue(some.first().y[0] < 25 && some.last().y[0] > 397 * 7f - 25)
    }
}
