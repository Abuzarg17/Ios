package app.printjet.markup

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import app.printjet.pdftools.Signature
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Objects on a page as numbers: where they are, and what pulling, turning and lining up make of them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MarksTest {

    private val page = Size(600f, 800f)
    private val box = Shape(ShapeKind.RECTANGLE, 1, null)
    private fun item(id: Long, x: Float, y: Float, w: Float = 100f, h: Float = 50f, look: Look = box, angle: Float = 0f) = Item(id, 0, x, y, w, h, look, angle)

    private fun near(a: Offset, b: Offset) = assertTrue("$a is not $b", (a - b).getDistance() < 0.01f)

    @Test
    fun theMiddleStaysOnThePage() {
        assertEquals(Offset(600f, 0f), item(1, 300f, 300f).moved(Offset(900f, -900f), page).middle)
        // Placed, all of it is on the page if there is room.
        assertEquals(Offset(550f, 25f), item(1, 600f, 0f).movedIn(page).middle)
        assertEquals(Offset(300f, 25f), item(1, 100f, 0f, w = 900f).movedIn(page).middle)
    }

    @Test
    fun cornersKeepTheShapeAndTheCornerAcross() {
        val was = item(1, 300f, 300f)
        val large = was.pulled(Hold.BOTTOM_RIGHT, Offset(100f, 50f), page)
        assertEquals(200f, large.w, 0.01f)
        assertEquals(100f, large.h, 0.01f)
        near(was.corners[0], large.corners[0])
        // A free shape gets what the finger gives it.
        val free = was.copy(look = box.copy(ratio = false)).pulled(Hold.BOTTOM_RIGHT, Offset(100f, 0f), page)
        assertEquals(200f, free.w, 0.01f)
        assertEquals(50f, free.h, 0.01f)
        // Turned, it is pulled along its own sides.
        val turned = was.copy(angle = 90f)
        val pulled = turned.pulled(Hold.BOTTOM_RIGHT, Offset(-50f, 100f), page)
        assertEquals(200f, pulled.w, 0.01f)
        near(turned.corners[0], pulled.corners[0])
        assertEquals(Item.LEAST, was.pulled(Hold.BOTTOM_RIGHT, Offset(-500f, -500f), page).h, 0.01f)
    }

    @Test
    fun almostLevelIsLevel() {
        assertEquals(90f, item(1, 0f, 0f).turnedTo(94.9f).angle, 0f)
        assertEquals(95.1f, item(1, 0f, 0f).turnedTo(95.1f).angle, 0.001f)
        assertEquals(0f, item(1, 0f, 0f).turnedTo(-4.9f).angle, 0f)
    }

    @Test
    fun aGroupIsLinedUpByItsOuterEdges() {
        val a = item(1, 100f, 100f)
        val b = item(2, 300f, 200f, angle = 90f)
        val left = listOf(a, b).aligned(Side.LEFT)
        assertEquals(50f, left[0].bounds.left, 0.01f)
        assertEquals("turned, it is 50 wide", 50f, left[1].bounds.left, 0.01f)
        assertEquals(75f, left[1].x, 0.01f)
        val middle = listOf(a, b).aligned(Side.MIDDLE)
        assertEquals(middle[0].y, middle[1].y, 0.01f)
        assertEquals((75f + 250f) / 2, middle[0].y, 0.01f)
    }

    @Test
    fun edgesAndMiddlesSnapWithinReach() {
        val s = snap(Rect(4f, 100f, 104f, 150f), page, listOf(Rect(200f, 153f, 300f, 200f)), 5f)
        assertEquals(Offset(-4f, 3f), s.by)
        assertEquals(0f, s.across!!, 0f)
        assertEquals(153f, s.down!!, 0f)
        val none = snap(Rect(6f, 100f, 104f, 150f), page, emptyList(), 5f)
        assertEquals(Offset.Zero, none.by)
        assertNull(none.across)
    }

    @Test
    fun forwardAndBackOnlySwapWithWhatTheyTouch() {
        val a = item(1, 100f, 100f)
        val far = item(2, 500f, 700f)
        val b = item(3, 120f, 110f)
        val marks = Marks(listOf(a, far, b))
        assertFalse(marks.canShift(a, up = false))
        assertFalse(marks.canShift(far, up = true))
        assertTrue(marks.canShift(a, up = true))
        assertEquals(listOf(2L, 3L, 1L), marks.shift(a, up = true).items.map { it.id })
        assertEquals(listOf(3L, 1L, 2L), marks.shift(b, up = false).items.map { it.id })
    }

    @Test
    fun aDrawingIsCutToItsStrokesAndErasedInItsOwnCoordinates() {
        val s = Stroke(listOf(Offset(100f, 100f), Offset(200f, 150f)), 20f, 5)
        val d = drawing(7, 2, listOf(s), covers = true)
        assertEquals(Rect(90f, 90f, 210f, 160f), d.bounds)
        assertEquals(Offset(10f, 10f), (d.look as Drawing).strokes.single().points[0])
        // Twice as large and moved, a stroke of the rubber lands on the same place of it.
        val large = d.copy(x = 300f, y = 300f, w = 240f, h = 140f)
        val rub = s.copy(points = listOf(large.corners[0] + Offset(20f, 20f)), width = 40f).within(large)
        near(Offset(10f, 10f), rub.points.single())
        assertEquals(20f, rub.width, 0.01f)
        assertTrue(d.isAt(Offset(150f, 125f), 1f))
        assertFalse("beside the line", d.isAt(Offset(200f, 100f), 1f))
    }

    @Test
    fun everyKindOfObjectComesBackFromItsFile() {
        val dir = File("/pictures")
        val looks = listOf(
            Words("Grüße\n你好", Font.BOOK, bold = true, size = 21f, color = 0x80123456.toInt(), back = -1, align = Align.END, fixed = true),
            Words("Two parts").changed(4, 9) { it.copy(bold = true, color = 7) },
            Words().on(20_000, DateStyle.LONG),
            Photo(File(dir, "a.jpg"), 30, 20, 0.5f, clear = true, flipX = true, crop = listOf(Offset(0f, 0f), Offset(1f, 0f), Offset(1f, 0.5f), Offset(0f, 0.5f))),
            Drawing(listOf(Stroke(listOf(Offset(1f, 2f), Offset(3f, 4f)), 5f, -9), Stroke(listOf(Offset(1f, 2f)), 5f, 0, erase = true)), 10f, 12f, covers = false),
            Shape(ShapeKind.WAVE, null, 77, 3f, ratio = false), Mark(MarkKind.CROSS, 3), Signed(Signature(File(dir, "s.png"), 1, 40, 10), 2), Patch(-1), Blur
        )
        for (l in looks) {
            val i = Item(1, 3, 10.5f, 20.25f, 30f, 40f, l, 45f)
            assertEquals(i, itemOf(1, JSONObject(i.json { it.name }.toString()), dir))
        }
    }

    @Test
    fun severalGrowAndTurnTogether() {
        val all = listOf(item(1, 100f, 100f), item(2, 300f, 200f, look = Words("Two", size = 20f)))
        val large = all.sized(2f, Offset(50f, 75f), page)
        near(Offset(150f, 125f), large[0].middle)
        near(Offset(550f, 325f), large[1].middle)
        assertEquals(200f, large[0].w, 0.01f)
        assertEquals(40f, (large[1].look as Words).size, 0.01f)
        assertTrue("never too small to hold", all.sized(0.001f, Offset.Zero, page).all { minOf(it.w, it.h) >= Item.LEAST - 0.01f })
        val turned = all.turned(90f, Offset(100f, 100f))
        near(Offset(0f, 300f), turned[1].middle)
        assertEquals(listOf(90f, 90f), turned.map { it.angle })
        assertEquals("nearly a quarter turn is one, for all of them", turned, all.turned(86f, Offset(100f, 100f)))
        assertEquals(listOf(84f, 84f), all.turned(84f, Offset(100f, 100f)).map { it.angle })
    }

    @Test
    fun everythingButFreeShapesAndBlurKeepsItsShape() {
        for (l in listOf<Look>(Photo(File("a"), 2, 1), Mark(MarkKind.CROSS, 1), Drawing(emptyList(), 2f, 1f, false))) {
            val i = item(1, 300f, 300f, look = l)
            for (h in i.holds) i.pulled(h, Offset(30f, 30f), page).let { assertEquals("$l $h", 2f, it.w / it.h, 0.01f) }
        }
        assertTrue(item(1, 0f, 0f, look = Blur).turns)
        assertEquals(0.5f, Shape(ShapeKind.LINE, null, 1, 30f).border(40f, 1f), 0f)
        assertEquals(9f, Shape(ShapeKind.OVAL, null, 1, 30f).border(40f, 10f), 0f)
    }
}
