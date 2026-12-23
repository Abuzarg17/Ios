package app.printjet

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import app.printjet.scan.PaperFinder
import kotlin.math.hypot
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The search for the paper in a photo, on made-up photos: found where it is, or not at all. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PaperFinderTest {

    private fun check(name: String, photo: Bitmap, at: FloatArray) {
        val found = PaperFinder.find(photo)
        MadeUpPhotos.show("paper-$name", photo.copy(Bitmap.Config.ARGB_8888, true).also { b ->
            found?.all?.let { p -> for (i in 0..3) Canvas(b).drawLine(p[i].x, p[i].y, p[(i + 1) % 4].x, p[(i + 1) % 4].y, Paint().apply { color = Color.GREEN; strokeWidth = 5f }) }
        })
        val off = found?.all?.mapIndexed { i, p -> hypot(p.x - at[2 * i], p.y - at[2 * i + 1]) }
        assertTrue("$name: off by $off", off != null && off.max() < photo.width * 0.015f)
    }

    private val straight = floatArrayOf(120f, 130f, 880f, 130f, 880f, 1210f, 120f, 1210f)
    private val tilted = floatArrayOf(190f, 120f, 900f, 230f, 780f, 1240f, 80f, 1090f)
    private val steep = floatArrayOf(230f, 250f, 770f, 240f, 930f, 1200f, 70f, 1220f)

    @Test
    fun findsPaperThatIsTiltedShadedOrOnAnotherTable() {
        val page = MadeUpPhotos.page()
        check("straight", MadeUpPhotos.lit(MadeUpPhotos.onTable(page, 1000, 1333, straight)), straight)
        check("tilted", MadeUpPhotos.lit(MadeUpPhotos.onTable(page, 1000, 1333, tilted)), tilted)
        check("steep", MadeUpPhotos.lit(MadeUpPhotos.onTable(page, 1000, 1333, steep)), steep)
        check("shadow", MadeUpPhotos.lit(MadeUpPhotos.onTable(page, 1000, 1333, tilted), shadow = true), tilted)
        check("warm", MadeUpPhotos.lit(MadeUpPhotos.onTable(page, 1000, 1333, tilted), shadow = true, warm = true), tilted)
        check("light table", MadeUpPhotos.lit(MadeUpPhotos.onTable(page, 1000, 1333, tilted, table = Color.rgb(196, 190, 180))), tilted)
        check("colours", MadeUpPhotos.lit(MadeUpPhotos.onTable(MadeUpPhotos.page(colours = true), 1000, 1333, steep)), steep)
        check("noisy", MadeUpPhotos.lit(MadeUpPhotos.onTable(page, 1000, 1333, steep), noise = 30), steep)
    }

    @Test
    fun saysNothingWhenThereIsNoPaper() {
        fun none(name: String, b: Bitmap) = PaperFinder.find(b).let { assertNull("$name: $it", it) }
        none("a table", MadeUpPhotos.lit(Bitmap.createBitmap(1000, 1333, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(90, 70, 50)) }, noise = 20))
        none("a page that fills the photo", MadeUpPhotos.lit(MadeUpPhotos.page(), shadow = true))
        none("a scene", Bitmap.createBitmap(1000, 1333, Bitmap.Config.ARGB_8888).also { b ->
            val c = Canvas(b)
            c.drawColor(Color.rgb(140, 180, 220))
            c.drawRect(0f, 800f, 1000f, 1333f, Paint().apply { color = Color.rgb(80, 130, 60) })
            c.drawCircle(300f, 500f, 180f, Paint().apply { color = Color.rgb(50, 100, 40) })
            c.drawCircle(760f, 200f, 70f, Paint().apply { color = Color.YELLOW })
        })
    }
}
