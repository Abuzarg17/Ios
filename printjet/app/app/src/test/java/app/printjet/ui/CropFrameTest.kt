package app.printjet.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import app.printjet.scan.Corners
import app.printjet.scan.straightened
import app.printjet.screenRule
import app.printjet.shot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The frame over a picture: what each grip moves, where it stops, and what comes out of it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w432dp-h891dp-mdpi")
class CropFrameTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val photo = Size(1000f, 1000f)
    private val frame = Corners(Offset(200f, 100f), Offset(800f, 150f), Offset(850f, 900f), Offset(150f, 850f))

    /** A leaning sheet with a red corner on a dark table. */
    private fun picture(): Bitmap = Bitmap.createBitmap(1000, 1000, Bitmap.Config.ARGB_8888).also { b ->
        val c = Canvas(b)
        c.drawColor(Color.DKGRAY)
        val sheet = Path().apply { frame.all.forEachIndexed { i, p -> if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y) }; close() }
        c.drawPath(sheet, Paint().apply { color = Color.WHITE })
        c.save()
        c.clipPath(sheet)
        c.drawCircle(200f, 100f, 120f, Paint().apply { color = Color.RED })
        c.restore()
    }

    @Test
    fun eachGripMovesItsPartAndStopsInTime() {
        fun pulled(grip: Grip, x: Float, y: Float) = frame.pulled(grip, Offset(x, y), photo, 12f)
        assertEquals(frame.copy(topLeft = Offset(210f, 120f)), pulled(Grip.TOP_LEFT, 10f, 20f))
        assertEquals("a side only goes across", frame.copy(topRight = Offset(790f, 150f), bottomRight = Offset(840f, 900f)), pulled(Grip.RIGHT, -10f, 500f))
        assertEquals(frame.copy(topLeft = Offset(200f, 0f), topRight = Offset(800f, 0f)), pulled(Grip.TOP, 0f, -400f))
        assertEquals("the whole frame keeps its shape at the edge", Corners.of(frame.all.map { it + Offset(150f, -100f) }), pulled(Grip.ALL, 900f, -900f))
        assertEquals("a corner can't cross the frame", frame, pulled(Grip.TOP_LEFT, 700f, 700f))
        assertEquals("nor come too close to the next", frame, pulled(Grip.TOP_LEFT, 595f, 45f))
        assertFalse("almost a straight line", frame.copy(topLeft = Offset(490f, 480f)).isSound())
        assertTrue(Corners.all(10f, 10f).isSound())
    }

    @Test
    fun aCornerFollowsTheFingerUnderAMagnifier() {
        var now by mutableStateOf(frame)
        var steps = 0
        rule.setContent {
            PrintJetTheme(darkTheme = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box { CropFrame(picture().asImageBitmap(), now, { now = it }, Modifier.size(432.dp), "Photo", onDone = { steps++ }) }
                }
            }
        }
        // 432 less 16 on each side: 0.4 to one pixel of the picture.
        fun at(x: Float, y: Float) = Offset(16 + x * 0.4f, 16 + y * 0.4f)
        val photo = rule.onNodeWithContentDescription("Photo")
        photo.performTouchInput { down(at(230f, 130f)); moveTo(at(280f, 180f)); moveTo(at(330f, 230f)) }
        rule.waitForIdle()
        assertEquals("the corner went as far as the finger", 300f, now.topLeft.x, 0.5f)
        assertEquals(200f, now.topLeft.y, 0.5f)
        assertEquals("one drag isn't over yet", 0, steps)
        rule.shot("crop-frame")
        photo.performTouchInput { up() }
        rule.waitForIdle()
        assertEquals(1, steps)
        assertEquals(frame.copy(topLeft = now.topLeft), now)

        photo.performTouchInput { down(at(500f, 500f)); moveTo(at(500f, 600f)); moveTo(at(500f, 540f)); up() }
        rule.waitForIdle()
        assertEquals("in the middle all of it moves", frame.topRight.y + 40f, now.topRight.y, 0.5f)
        photo.performTouchInput { down(at(350f, 550f)); moveTo(at(350f, 700f)); up() }
        rule.waitForIdle()
        assertEquals("elsewhere nothing does", 2, steps)
    }

    @Test
    fun aCornerPulledTooFarGoesAlongItsLimit() {
        var now by mutableStateOf(frame)
        rule.setContent {
            PrintJetTheme(darkTheme = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box { CropFrame(picture().asImageBitmap(), now, { now = it }, Modifier.size(432.dp), "Photo") }
                }
            }
        }
        fun at(x: Float, y: Float) = Offset(16 + x * 0.4f, 16 + y * 0.4f)
        val photo = rule.onNodeWithContentDescription("Photo")
        // Across the frame in one go: the corner stops shortly before the line between its neighbours.
        photo.performTouchInput { down(at(230f, 130f)); moveTo(at(780f, 780f)) }
        rule.waitForIdle()
        val first = now
        assertTrue("$first", first.isSound(30f) && !first.copy(topLeft = first.topLeft + Offset(11f, 13f)).isSound(30f))
        // The finger goes up on the other side of that line, and the corner with it on this one.
        photo.performTouchInput { moveTo(at(780f, 480f)) }
        rule.waitForIdle()
        assertTrue("$now", now.isSound(30f) && now.topLeft.x > first.topLeft.x + 50 && now.topLeft.y < first.topLeft.y - 50)
        photo.performTouchInput { up() }
        rule.waitForIdle()
        assertEquals("nothing else moves", frame.copy(topLeft = now.topLeft), now)
    }

    @Test
    fun whatIsInTheFrameComesOutStraight() {
        val b = picture()
        val sheet = b.straightened(frame, 600, 800)
        assertEquals(listOf(600, 800), listOf(sheet.width, sheet.height))
        for ((x, y) in listOf(595 to 5, 595 to 795, 5 to 795, 300 to 400)) assertEquals("$x, $y", Color.WHITE, sheet.getPixel(x, y))
        assertEquals("the red corner is the left upper one", Color.RED, sheet.getPixel(5, 5))
        val own = b.straightened(frame)
        assertEquals(frame.width, own.width.toFloat(), 1f)
        assertEquals(frame.height, own.height.toFloat(), 1f)
    }
}
