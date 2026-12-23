package app.printjet.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.unit.dp
import app.printjet.screenRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A place on the picture stays the same place at any zoom, for a tap and for what is drawn there. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-mdpi")
class ZoomPictureTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    @Test
    fun tapsTellThePlaceOnThePicture() {
        val taps = mutableListOf<Offset>()
        var beside = 0
        lateinit var zoom: Zoom
        rule.setContent {
            zoom = rememberZoom()
            // 200 × 100 in a square of 400: twice as large, with 100 pixels free above and below.
            ZoomPicture(ImageBitmap(200, 100), "Photo", Modifier.size(400.dp), zoom, onTap = { taps += it }, onTapBeside = { beside++ })
        }
        val photo = rule.onNodeWithContentDescription("Photo")
        photo.performTouchInput { click(Offset(100f, 150f)) }
        rule.mainClock.advanceTimeBy(1000)
        assertEquals(Offset(50f, 25f), taps.single())
        photo.performTouchInput { click(Offset(100f, 50f)) }
        rule.mainClock.advanceTimeBy(1000)
        assertEquals("beside the picture nothing was tapped", 1, taps.size)
        assertEquals(1, beside)

        photo.performTouchInput { doubleClick(Offset(100f, 150f)) }
        rule.waitForIdle()
        assertTrue(zoom.level > 1f)
        photo.performTouchInput { click(zoom.toScreen(Offset(60f, 30f))) }
        rule.mainClock.advanceTimeBy(1000)
        assertEquals(60f, taps.last().x, 0.5f)
        assertEquals(30f, taps.last().y, 0.5f)
        photo.performTouchInput { doubleClick(Offset(200f, 200f)) }
        rule.waitForIdle()
        assertEquals("fitted again", 1f, zoom.level)
    }

    @Test
    fun anotherWindowShowsTheSamePlaceInTheMiddle() {
        val zoom = Zoom()
        zoom.picture = Size(200f, 100f)
        zoom.resize(Size(400f, 400f))
        zoom.by(4f, Offset(300f, 230f))
        val middle = zoom.toPicture(Offset(200f, 200f))
        zoom.resize(Size(900f, 600f))
        assertEquals(4f, zoom.level)
        assertEquals(middle.x, zoom.toPicture(Offset(450f, 300f)).x, 0.1f)
        assertEquals(middle.y, zoom.toPicture(Offset(450f, 300f)).y, 0.1f)
    }

    @Test
    fun twoFingersEnlargeUpToTheLimitAndNeverLoseThePicture() {
        lateinit var zoom: Zoom
        rule.setContent {
            zoom = rememberZoom(max = 3f)
            ZoomPicture(ImageBitmap(200, 100), "Photo", Modifier.size(400.dp), zoom, canMove = false)
        }
        val photo = rule.onNodeWithContentDescription("Photo")
        repeat(3) { photo.performTouchInput { pinch(Offset(180f, 200f), Offset(20f, 200f), Offset(220f, 200f), Offset(380f, 200f)) } }
        assertEquals(3f, zoom.level)
        zoom.by(1f, Offset(200f, 200f), Offset(5000f, 5000f))
        assertEquals("moved no further than its edge", Offset(0f, 0f).x, zoom.corner.x, 0.5f)
        zoom.by(0.01f, Offset(200f, 200f))
        assertEquals(1f, zoom.level)
        assertEquals(Offset(0f, 100f), zoom.corner)
    }

    /** As a page that can be swiped to the next one until it is enlarged: the first step changes canMove. */
    @Test
    fun aPinchGoesOnAfterItsFirstStep() {
        lateinit var zoom: Zoom
        rule.setContent {
            zoom = rememberZoom()
            ZoomPicture(ImageBitmap(200, 100), "Photo", Modifier.size(400.dp), zoom, canMove = zoom.level > 1f)
        }
        val photo = rule.onNodeWithContentDescription("Photo")
        // Drawn again between the steps, as on a phone.
        fun apart(from: Float, to: Float, steps: Int) {
            photo.performTouchInput { down(0, Offset(200f - from / 2, 200f)); down(1, Offset(200f + from / 2, 200f)) }
            for (i in 1..steps) {
                val d = (from + (to - from) * i / steps) / 2
                photo.performTouchInput { updatePointerTo(0, Offset(200f - d, 200f)); updatePointerTo(1, Offset(200f + d, 200f)); move() }
                rule.waitForIdle()
            }
            photo.performTouchInput { up(0); up(1) }
            rule.waitForIdle()
        }
        apart(100f, 101f, 1)
        assertEquals("two fingers that only lay there enlarge nothing", 1f, zoom.level)
        apart(100f, 300f, 8)
        assertEquals("the page is as large as the fingers went apart", 3f, zoom.level, 0.05f)
    }
}
