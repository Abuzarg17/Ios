package app.printjet

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The sheets as drawn: n-up cells, turned backs, grey, and the old single-page look. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class RenderFaceTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    /** A portrait picture, [top] colour above [bottom] colour. */
    private fun picture(name: String, top: Int, bottom: Int): Uri {
        val bmp = Bitmap.createBitmap(300, 400, Bitmap.Config.ARGB_8888)
        Canvas(bmp).apply {
            drawRect(0f, 0f, 300f, 200f, Paint().apply { color = top })
            drawRect(0f, 200f, 300f, 400f, Paint().apply { color = bottom })
        }
        val f = File(app.cacheDir, name)
        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return Uri.fromFile(f)
    }

    private fun near(expected: Int, actual: Int) =
        Math.abs(Color.red(expected) - Color.red(actual)) < 40 &&
            Math.abs(Color.green(expected) - Color.green(actual)) < 40 &&
            Math.abs(Color.blue(expected) - Color.blue(actual)) < 40

    @Test
    fun twoPagesPerSheetSitInTheTopAndBottomHalves() {
        val doc = PrintDocument.open(app, listOf(picture("a.png", Color.RED, Color.RED), picture("b.png", Color.BLUE, Color.BLUE)), "image/png")
        val settings = PrintSettings(layout = Layout.UP2, margins = Margins.NONE)
        val face = Imposition.faces(listOf(0, 1), { doc.pageSizes()[it] }, settings).single()
        val sheet = doc.renderFace(face, settings, 595, 842)
        // The sheet is sideways: page 1 on its left half lands on the top half of the paper.
        assertTrue(near(Color.RED, sheet.getPixel(297, 200)))
        assertTrue(near(Color.BLUE, sheet.getPixel(297, 640)))
        assertTrue("the gap stays white", near(Color.WHITE, sheet.getPixel(297, 421)))
        doc.close()
    }

    @Test
    fun backsTurnedUpsideDown() {
        val doc = PrintDocument.open(app, listOf(picture("c.png", Color.RED, Color.BLUE)), "image/png")
        val settings = PrintSettings(margins = Margins.NONE, fit = Fit.STRETCH)
        val face = Imposition.faces(listOf(0), { doc.pageSizes()[it] }, settings).single()
        val upright = doc.renderFace(face, settings, 300, 424)
        assertTrue(near(Color.RED, upright.getPixel(150, 50)))
        val turned = doc.renderFace(face.copy(rotated180 = true), settings, 300, 424)
        assertTrue(near(Color.BLUE, turned.getPixel(150, 50)))
        val grey = doc.renderFace(face, settings, 300, 424, grey = true).getPixel(150, 50)
        assertEquals("grey has no colour", Color.red(grey), Color.blue(grey))
        doc.close()
    }

    @Test
    fun aLandscapePictureIsTurnedToFillAPortraitSheet() {
        val bmp = Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        val f = File(app.cacheDir, "wide.png")
        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val doc = PrintDocument.open(app, listOf(Uri.fromFile(f)), "image/png")
        val settings = PrintSettings(margins = Margins.NONE)
        val face = Imposition.faces(listOf(0), { doc.pageSizes()[it] }, settings).single()
        assertTrue(face.landscape)
        val sheet = doc.renderFace(face, settings, 300, 400)
        // Fitted sideways: 4:3 on the long A4 edge fills the width; a strip stays white at the top.
        assertTrue(near(Color.GREEN, sheet.getPixel(3, 200)))
        assertTrue(near(Color.GREEN, sheet.getPixel(296, 200)))
        assertTrue(near(Color.WHITE, sheet.getPixel(150, 3)))
        doc.close()
    }
}
