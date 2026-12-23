package app.printjet.sign

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.core.app.ApplicationProvider
import app.printjet.pdftools.Face
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class InkTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private fun line(vararg p: Pair<Int, Int>, erase: Boolean = false, w: Float = 6f) = InkLine(p.map { InkPoint(it.first.toFloat(), it.second.toFloat(), w) }, erase)
    private fun inked(b: Bitmap) = (0 until b.height).sumOf { y -> (0 until b.width).count { x -> Color.alpha(b.getPixel(x, y)) > 128 } }

    @Test
    fun aDrawingIsCutToItsInk() {
        val b = Ink.drawn(listOf(line(100 to 100, 200 to 100, 300 to 100)), 800, 500)!!
        assertTrue("${b.width}x${b.height}", b.width in 205..220 && b.height in 10..20)
    }

    @Test
    fun theEraserTakesInkAway() {
        val full = Ink.drawn(listOf(line(100 to 100, 300 to 100)), 800, 500)!!
        val part = Ink.drawn(listOf(line(100 to 100, 300 to 100), line(200 to 50, 200 to 150, erase = true, w = 60f)), 800, 500)!!
        assertTrue(inked(part) < inked(full) * 0.8)
        assertNull(Ink.drawn(listOf(line(100 to 100, 300 to 100), line(80 to 100, 320 to 100, erase = true, w = 60f)), 800, 500))
        assertNull(Ink.drawn(listOf(line(1 to 1, 5 to 5, erase = true)), 800, 500))
    }

    @Test
    fun whatIsDrawnBesideAPhotographedSignatureIsKept() {
        val ink = Bitmap.createBitmap(400, 100, Bitmap.Config.ARGB_8888).also { Canvas(it).drawRect(100f, 40f, 300f, 60f, Paint()) }
        val b = Ink.drawn(listOf(line(100 to -80, 300 to -80), line(100 to 170, 300 to 170)), 400, 100, ink)!!
        assertTrue("${b.width}x${b.height}", b.width in 200..220 && b.height in 255..270)
        assertTrue(inked(b) > 200 * 20 + 2 * 200 * 5)
    }

    @Test
    fun fastStrokesAreThinner() {
        assertEquals(5f, Ink.width(0f, null), 0.01f)
        assertEquals(1.5f, Ink.width(9f, null), 0.01f)
        assertTrue(Ink.width(9f, 5f) in 3.5f..4.5f)
    }

    /** The setting can change after the lines were drawn: it isn't in their points. */
    @Test
    fun boldIsForThePensLinesAndNotForTheErasers() {
        val pen = line(100 to 100, 300 to 100)
        val thin = Ink.drawn(listOf(pen), 800, 500)!!
        val bold = Ink.drawn(listOf(pen), 800, 500, weight = 2.5f)!!
        assertTrue("${thin.height} ${bold.height}", bold.height - thin.height in 8..10)
        assertEquals("at the edge of the pad too", bold.height, Ink.drawn(listOf(line(100 to 2, 300 to 2)), 800, 500, weight = 2.5f)!!.height)
        val rubbed = Ink.drawn(listOf(pen, line(200 to 50, 200 to 150, erase = true, w = 60f)), 800, 500, weight = 2.5f)!!
        val gap = (0 until rubbed.width).count { Color.alpha(rubbed.getPixel(it, rubbed.height / 2)) < 128 }
        // With the four empty pixels at each end.
        assertTrue("$gap", gap in 65..71)
    }

    @Test
    fun everyHandwritingFontWritesTheName() {
        for (f in Face.entries.filter { it.handwriting }) {
            val thin = Ink.typed(app, "Test Person", f, 0f)
            assertNotNull(f.label, thin)
            assertTrue(f.label, inked(Ink.typed(app, "Test Person", f, 1f)!!) > inked(thin!!))
        }
        assertNull(Ink.typed(app, "  ", Face.CAVEAT, 0f))
    }

    /** Paper with a shadow across it, darker on one side than the ink is light on the other. */
    private fun paper(ink: Boolean) = Bitmap.createBitmap(1000, 500, Bitmap.Config.ARGB_8888).also { b ->
        for (y in 0 until 500) for (x in 0 until 1000) { val v = 235 - x / 8 + (x * 7 + y * 13) % 5; b.setPixel(x, y, Color.rgb(v, v, v - 8)) }
        if (ink) Canvas(b).drawLine(200f, 300f, 800f, 200f, Paint().apply { color = 0xFF20307A.toInt(); strokeWidth = 8f; strokeCap = Paint.Cap.ROUND })
    }

    @Test
    fun findsInkInAPhotoButNotTheShadow() {
        val b = Ink.fromPhoto(paper(true), 0.6f)!!
        assertTrue("${b.width}x${b.height}", b.width in 600..625 && b.height in 105..125)
        assertEquals(Ink.BLACK, b.getPixel(b.width / 2, b.height / 2))
        assertNull(Ink.fromPhoto(paper(false), 0.6f))
        assertNull(Ink.fromPhoto(paper(false), 1f))
    }

    @Test
    fun whatWasDeletedOrBeingWorkedWithGoesWhenPrintJetStarts() {
        fun put(dir: File, name: String) = File(dir.also { it.mkdirs() }, name).also { it.writeText("x") }
        val saved = File(app.noBackupFilesDir, "signatures")
        val gone = put(saved, "5_ff111111_9x9.png")
        val mark = put(saved, "5_ff111111_9x9.png.gone")
        val stays = put(saved, "6_ff111111_9x9.png")
        val page = put(File(app.cacheDir, "signature-photo"), "document1.pdf")
        SignatureStore.cleanUp(app)
        assertEquals(listOf(false, false, true, false), listOf(gone, mark, stays, page).map { it.exists() })
        // Only once while it runs: Undo needs what is deleted from now on.
        SignatureStore(app).let { it.delete(it.list().single()) }
        SignatureStore.cleanUp(app)
        assertTrue(stays.exists())
    }

    @Test
    fun savedSignaturesComeBackNewestFirst() {
        val store = SignatureStore(app)
        val a = store.save(Ink.typed(app, "One", Face.CAVEAT, 0f)!!, 0xFF1A46B8.toInt())
        Thread.sleep(3)
        val b = store.save(Ink.typed(app, "Two", Face.CAVEAT, 0f)!!, 0xFF111111.toInt())
        assertEquals(listOf(b, a), SignatureStore(app).list())
        store.delete(b)
        assertEquals(listOf(a), store.list())
    }
}
