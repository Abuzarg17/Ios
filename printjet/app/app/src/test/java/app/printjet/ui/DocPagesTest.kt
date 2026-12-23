package app.printjet.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.SizeF
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.exifinterface.media.ExifInterface
import app.printjet.pdftools.PdfPages
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A photo as an open document: the enlarged part is the same place as in the whole picture, however the camera was held. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class DocPagesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    /** Eight fields of different colours, 800 x 400, with a note on how to turn it. */
    private fun photo(orientation: Int) = File(tmp.root, "photo$orientation.jpg").also { f ->
        val b = Bitmap.createBitmap(800, 400, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        for (x in 0..3) for (y in 0..1) c.drawRect(x * 200f, y * 200f, x * 200f + 200, y * 200f + 200, Paint().apply { color = Color.rgb(60 * x + 20, 180 * y + 40, 250 - 70 * x) })
        f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        ExifInterface(f).run { setAttribute(ExifInterface.TAG_ORIENTATION, "$orientation"); saveAttributes() }
    }

    private fun alike(a: Int, b: Int) = listOf<(Int) -> Int>(Color::red, Color::green, Color::blue).all { abs(it(a) - it(b)) < 12 }

    /** Robolectric cuts nothing out of a file, so the place is compared, not the picture. */
    @Test
    fun aPartOfAPhotoIsWhereItIsInTheWhole() {
        for ((orientation, turn) in listOf(1 to 0, 6 to 90, 3 to 180, 8 to 270)) PicturePage { photo(orientation) }.use { p ->
            val whole = p.draw(0, 1f)
            assertEquals(p.size(0).run { width.toInt() to height.toInt() }, whole.width to whole.height)
            assertEquals("turned $turn", turn % 180 == 0, whole.width > whole.height)
            val stored = BitmapFactory.decodeFile(photo(1).path)
            for (left in 0 until whole.width step 200) for (top in 0 until whole.height step 200) {
                val there = inFile(android.graphics.Rect(left, top, left + 200, top + 200), turn, 800, 400)
                assertEquals(200 to 200, there.width() to there.height())
                assertTrue("turned $turn, at $left, $top", alike(whole.getPixel(left + 100, top + 100), stored.getPixel(there.centerX(), there.centerY())))
            }
        }
    }

    @Test
    fun onlyEnlargedPagesNeedAPartAndNothingComesAfterClosing() = runBlocking {
        val pages = DocPages(PicturePage { photo(1) }, most = 1f)
        val all = Rect(0f, 0f, 800f, 400f)
        assertNull("as wide as the screen", pages.sharp(0, all, 0.5f, 400))
        val part = pages.sharp(0, Rect(200f, 0f, 400f, 200f), 3f, 400)
        assertEquals("a photo has no more than its own pixels", 200, part?.picture?.width)
        assertEquals(Rect(200f, 0f, 400f, 200f), part?.place)
        assertNotNull(pages.picture(0, 400))
        pages.close()
        Thread.sleep(300)
        assertNull(pages.picture(0, 800))
    }

    /** A PDF of which some pages can't be opened. */
    private class Torn(override val count: Int, private val bad: Set<Int>) : PdfPages {
        var asked = 0
        override fun size(page: Int): SizeF { asked++; check(page !in bad) { "cannot load page" }; return SizeF(300f, 500f) }
        override fun draw(page: Int, scale: Float): Bitmap = error("not drawn")
        override fun close() = Unit
    }

    @Test
    fun onePageThatCannotBeOpenedLeavesTheOthers() {
        assertEquals(List(4) { Size(300f, 500f) }, DocPages(Torn(4, setOf(2))).sizes)
        assertEquals("the first one: A4", Size(595f, 842f), DocPages(Torn(2, setOf(0))).sizes[0])
        assertThrows(IllegalStateException::class.java) { DocPages(Torn(2, setOf(0, 1))) }
        // Who has left is not measured for any longer.
        val long = Torn(500, emptySet())
        assertThrows(CancellationException::class.java) { DocPages(long, next = { if (long.asked == 3) throw CancellationException() }) }
        assertEquals(3, long.asked)
    }
}
