package app.printjet.sign

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import androidx.test.core.app.ApplicationProvider
import app.printjet.pdftools.Face
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Signatures on made-up pages, as they are and as photos of them; and pages where there is nothing to find. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class SignatureFinderTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun contract(seed: Int = 1, font: String = "ClassicSerif-Regular") = PaperPhoto(app)
        .print("RENTAL AGREEMENT", 330f, 170f, 58f, "ClassicSans-Bold")
        .print("1. The flat", 120f, 260f, 36f, "ClassicSans-Bold")
        .body(310f, 1150f, font = font, seed = seed)
        .line(120f, 1450f, 520f, 1450f).line(720f, 1450f, 1120f, 1450f)
        .print("Landlord", 120f, 1485f, 24f).print("Tenant", 720f, 1485f, 24f)

    /** Draws what was found, for looking at. */
    private fun check(name: String, picture: Bitmap, there: List<Rect>) {
        val found = SignatureFinder.find(picture)
        System.getenv("PRINTJET_SHOTS")?.let { dir ->
            val b = Bitmap.createScaledBitmap(picture, picture.width / 2, picture.height / 2, true).copy(Bitmap.Config.ARGB_8888, true)
            val p = Paint().also { it.style = Paint.Style.STROKE; it.strokeWidth = 4f }
            val c = Canvas(b).also { it.scale(0.5f, 0.5f) }
            there.forEach { c.drawRect(it, p.also { p -> p.color = Color.GREEN }) }
            found.forEach { c.drawRect(it, p.also { p -> p.color = Color.RED }) }
            File(dir).mkdirs()
            FileOutputStream(File(dir, "find-$name.png")).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val hit = there.count { t -> found.any { f -> covers(f, t) } }
        val wrong = found.count { f -> there.none { covers(f, it) } }
        problems += buildList {
            if (hit < there.size) add("$name: ${there.size - hit} missed")
            if (wrong > 0) add("$name: $wrong wrong")
        }
    }

    private val problems = mutableListOf<String>()

    /** Most of the signature is in the box, and the box isn't much larger. */
    private fun covers(found: Rect, there: Rect): Boolean {
        val both = Rect()
        if (!both.setIntersect(found, there)) return false
        fun size(r: Rect) = r.width().toFloat() * r.height()
        return size(both) > size(there) * 0.85f && size(found) < size(there) * 1.9f
    }

    private fun both(name: String, p: PaperPhoto) {
        check(name, p.page, p.signed)
        val (photo, there) = p.photo(name.hashCode())
        check("$name-photo", photo, there)
    }

    @Test
    fun namesInHandwritingAreFound() {
        both("vibes", contract().sign("Marta Kowalska", 150f, 1330f, 330f))
        both("separate", contract(3, "OfficeSans-Regular").sign("Peter Miller", 740f, 1360f, 300f, Face.CAVEAT, 0xFF202020.toInt()))
        both("sacramento", contract(4).sign("Anna Test", 740f, 1350f, 260f, Face.SACRAMENTO))
        both("close-name", PaperPhoto(app, 1600, 900).sign("Marta Kowalska", 200f, 250f, 1100f))
        assertEquals(emptyList<String>(), problems)
    }

    @Test
    fun severalOnOnePageAreAllFoundInReadingOrder() {
        val page = contract(2, "ClassicSans-Regular").sign("Jan Nowak", 140f, 1340f, 260f, Face.DANCING, Color.BLACK).scrawl(3, 740f, 1330f, 320f)
        both("two", page)
        assertEquals(emptyList<String>(), problems)
        assertEquals(page.signed.map { it.left }.sorted(), SignatureFinder.find(page.page).map { f -> page.signed.first { covers(f, it) }.left })
    }

    @Test
    fun scrawlsOnTheLineAreFound() {
        for (i in 10..15) both("scrawl$i", contract(i).scrawl(i, 150f + i * 20, 1330f, 330f, if (i % 2 == 0) 0xFF1C2F80.toInt() else 0xFF151515.toInt(), 5f + i % 4))
        // Into the print under the line; pale; hardly larger than the print; under a page of italics; in a form.
        both("onprint", contract(5).scrawl(21, 700f, 1370f, 360f, pen = 5f))
        both("pale", contract(6).scrawl(22, 200f, 1330f, 330f, 0xFF8890B0.toInt(), 5f))
        both("small", contract(7).scrawl(23, 200f, 1370f, 200f, pen = 6f))
        both("italics", PaperPhoto(app).body(200f, 1500f, 30f, "OfficeSerif-Italic").scrawl(24, 300f, 1550f, 300f))
        both("form", PaperPhoto(app).print("Name:", 120f, 200f, 34f).line(260f, 205f, 1000f, 205f).scrawl(25, 300f, 110f, 280f))
        both("close", PaperPhoto(app, 1600, 900).scrawl(12, 200f, 200f, 1200f, pen = 8f))
        assertEquals(emptyList<String>(), problems)
    }

    @Test
    fun tablesSealsPicturesAndHeadingsAreNotSignatures() {
        both("table", PaperPhoto(app).print("Invoice", 120f, 160f, 80f, "ClassicSans-Bold").print("No. 2026-114", 120f, 230f, 30f).table(120f, 300f, 12, 4).body(1000f, 1200f).stamp(980f, 1430f, 120f).scrawl(7, 200f, 1380f, 330f))
        both("none", contract())
        both("none-table", PaperPhoto(app).print("Invoice", 120f, 160f, 80f, "ClassicSerif-Bold").table(120f, 300f, 14, 4).body(1100f, 1500f, 22f, "ClassicMono-Regular").picture(800f, 60f, 300f, 200f))
        both("none-big", PaperPhoto(app).print("SALE", 100f, 400f, 380f, "ClassicSans-Bold").print("from Monday", 120f, 840f, 130f, "OfficeSans-Regular").body(1000f, 1200f))
        both("blank", PaperPhoto(app))
        assertEquals(emptyList<String>(), problems)
    }

    @Test
    fun aPictureOfAnyShapeIsNoProblem() {
        for ((w, h) in listOf(50 to 50, 50 to 3000, 3000 to 60, 1400 to 1400)) {
            assertEquals("$w x $h", emptyList<Rect>(), SignatureFinder.find(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.LTGRAY) }))
        }
    }
}
