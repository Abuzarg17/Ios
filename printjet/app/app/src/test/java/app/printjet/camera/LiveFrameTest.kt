package app.printjet.camera

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Rect
import androidx.compose.ui.geometry.Offset
import app.printjet.MadeUpPhotos
import app.printjet.scan.Corners
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What is seen is what is taken: where the paper of the live picture lies on the screen, and in the photo's file. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class LiveFrameTest {

    /** Dark, with a white sheet at [at], upright, as somebody sees it. */
    private fun scene(w: Int, h: Int, at: Rect): Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b ->
        b.eraseColor(0xff463226.toInt())
        for (y in at.top until at.bottom) for (x in at.left until at.right) b.setPixel(x, y, 0xfff4f2ee.toInt())
    }

    /** The bytes of a sensor that has to be turned by [degrees] to show [scene], with [spare] bytes at the end of each row. */
    private fun bytes(scene: Bitmap, degrees: Int, spare: Int = 0): Triple<ByteBuffer, Int, Bitmap> {
        val sensor = if (degrees == 0) scene else Bitmap.createBitmap(scene, 0, 0, scene.width, scene.height, Matrix().apply { postRotate(-degrees.toFloat()) }, false)
        val stride = sensor.width * 4 + spare
        val out = ByteBuffer.allocateDirect(stride * sensor.height)
        for (y in 0 until sensor.height) {
            out.position(y * stride)
            for (x in 0 until sensor.width) sensor.getPixel(x, y).let { c -> out.put((c shr 16).toByte()).put((c shr 8).toByte()).put(c.toByte()).put(-1) }
        }
        return Triple(out, stride, sensor)
    }

    private fun assertAt(message: String, left: Float, top: Float, right: Float, bottom: Float, found: Corners?) {
        assertNotNull(message, found)
        val wanted = listOf(Offset(left, top), Offset(right, top), Offset(right, bottom), Offset(left, bottom))
        wanted.zip(found!!.all).forEach { (w, f) -> assertEquals("$message: $w is at $f", 0f, (w - f).getDistance(), 0.012f) }
    }

    @Test
    fun thePaperIsAtTheSamePlaceOnTheScreenHoweverThePhoneIsHeld() {
        // Upright 3:4 on a phone, wide 4:3 with the phone on its side.
        for ((degrees, w, h) in listOf(Triple(90, 480, 640), Triple(270, 480, 640), Triple(0, 640, 480), Triple(180, 640, 480))) {
            val scene = scene(w, h, Rect(w / 8, h / 10, w * 3 / 4, h * 7 / 10))
            val (raw, stride, sensor) = bytes(scene, degrees, spare = 64)
            val frame = LiveFrame.of(raw, stride, Rect(0, 0, sensor.width, sensor.height), degrees)
            assertEquals("turned by $degrees", w / 2 to h / 2, frame.width to frame.height)
            assertAt("turned by $degrees", 0.125f, 0.1f, 0.75f, 0.7f, frame.paper())
        }
    }

    /** Unfolded or in a window the preview may show only a part: CameraX says which, and only that counts. */
    @Test
    fun onlyThePartOnTheScreenCounts() {
        val scene = scene(480, 640, Rect(90, 150, 400, 480))
        val (raw, stride, _) = bytes(scene, 90)
        // The screen shows x 40..440 and y 100..600 of the upright picture; the sensor lies on its side.
        val frame = LiveFrame.of(raw, stride, Rect(100, 480 - 440, 600, 480 - 40), 90)
        assertEquals(200 to 250, frame.width to frame.height)
        assertAt("cut", 50 / 400f, 50 / 500f, 360 / 400f, 380 / 500f, frame.paper())
    }

    /** 2x shows the middle half: the camera gives the live picture, the preview and the photo the same part. */
    @Test
    fun withTwiceTheZoomThePlaceIsThatInTheMiddleHalf() {
        val far = scene(480, 640, Rect(160, 220, 330, 440))
        val near = Bitmap.createScaledBitmap(Bitmap.createBitmap(far, 120, 160, 240, 320), 480, 640, false)
        val (raw, stride, sensor) = bytes(near, 90)
        assertAt("2x", 40 / 240f, 60 / 320f, 210 / 240f, 280 / 320f, LiveFrame.of(raw, stride, Rect(0, 0, sensor.width, sensor.height), 90).paper())
    }

    @Test
    fun aRealisticPageIsFoundInTheSmallPictureAndAnEmptyTableIsNot() {
        val at = floatArrayOf(91f, 58f, 432f, 110f, 374f, 595f, 38f, 523f)
        val (raw, stride, sensor) = bytes(MadeUpPhotos.lit(MadeUpPhotos.onTable(MadeUpPhotos.page(), 480, 640, at), noise = 12), 90)
        val found = LiveFrame.of(raw, stride, Rect(0, 0, sensor.width, sensor.height), 90).paper()
        assertNotNull(found)
        found!!.all.forEachIndexed { i, p -> assertEquals("corner $i", 0f, (p - Offset(at[i * 2] / 480, at[i * 2 + 1] / 640)).getDistance(), 0.015f) }
        val table = MadeUpPhotos.lit(Bitmap.createBitmap(480, 640, Bitmap.Config.ARGB_8888).apply { eraseColor(0xff5a4632.toInt()) }, noise = 12)
        val (empty, row, s) = bytes(table, 90)
        assertNull(LiveFrame.of(empty, row, Rect(0, 0, s.width, s.height), 90).paper())
    }

    @Test
    fun placesInTheUprightPhotoBecomePixelsOfItsFile() {
        val c = Corners(Offset(0.1f, 0.2f), Offset(0.9f, 0.2f), Offset(0.9f, 0.7f), Offset(0.1f, 0.7f))
        fun Corners.numbers() = all.map { Math.round(it.x) to Math.round(it.y) }
        assertEquals(listOf(300 to 800, 2700 to 800, 2700 to 2800, 300 to 2800), c.inFile(3000, 4000, 0).numbers())
        // A phone's photo: 4000 x 3000 in the file, turned to the right by 90 to stand upright.
        assertEquals(listOf(800 to 300, 2800 to 300, 2800 to 2700, 800 to 2700), c.inFile(4000, 3000, 90).numbers())
        assertEquals(listOf(300 to 1200, 2700 to 1200, 2700 to 3200, 300 to 3200), c.inFile(3000, 4000, 180).numbers())
        assertEquals(listOf(1200 to 300, 3200 to 300, 3200 to 2700, 1200 to 2700), c.inFile(4000, 3000, 270).numbers())
        // Not a mirror image: which corner is which.
        val odd = Corners(Offset(0.2f, 0.1f), Offset(0.9f, 0.2f), Offset(0.8f, 0.9f), Offset(0.1f, 0.7f))
        assertEquals("the upright left lower corner is the file's left upper one… of a photo turned by 270", 1200 to 300, odd.inFile(4000, 3000, 270).numbers().first())
        assertEquals("the upright right upper one, turned by 90", 800 to 300, odd.inFile(4000, 3000, 90).numbers().first())
    }
}
