package app.printjet

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.FileOutputStream
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The page picker's pictures: drawn off the main thread, once per page and size, kept within a budget. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PageThumbnailsTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()
    /** The one drawing thread. (Its name gets the coroutine's added while one runs, so it's told by identity.) */
    @Volatile
    private var drawingThread: Thread? = null
    private val pool = Executors.newSingleThreadExecutor { Thread(it, "thumbs").also { t -> drawingThread = t } }
    private val dispatcher = pool.asCoroutineDispatcher()
    private val docs = mutableListOf<PrintDocument>()

    @After
    fun tearDown() {
        docs.forEach { it.close() }
        pool.shutdownNow()
    }

    /** What was drawn: page, size and thread, in order. */
    private data class Drawn(val page: Int, val edge: Int, val thread: Thread)

    private val drawn = Collections.synchronizedList(mutableListOf<Drawn>())

    /** Draws a plain page [scale] times the size asked, noting it. */
    private fun recorder(scale: Double = 1.0): (PrintDocument, Int, Int) -> Bitmap = { _, page, edge ->
        drawn += Drawn(page, edge, Thread.currentThread())
        val h = (edge * scale).toInt()
        Bitmap.createBitmap(h * 3 / 4, h, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
    }

    private fun picture(name: String, w: Int, h: Int): Uri {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(bmp).apply {
            drawColor(Color.WHITE)
            drawRect(0f, 0f, w.toFloat(), h / 2f, Paint().apply { color = Color.BLUE })
        }
        val f = File(app.cacheDir, name)
        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return Uri.fromFile(f)
    }

    private fun doc(pages: Int, w: Int = 120, h: Int = 160): PrintDocument =
        PrintDocument.open(app, (0 until pages).map { picture("thumb-$it-${docs.size}.png", w, h) }, "image/png").also { docs += it }

    @Test
    fun drawsEachPageOnceForEachSize() {
        val doc = doc(3)
        val thumbs = PageThumbnails(dispatcher, draw = recorder())
        thumbs.show(doc)
        runBlocking {
            val first = thumbs.load(doc, 0, 100)
            assertNotNull(first)
            assertSame("the second time comes from the cache", first, thumbs.load(doc, 0, 100))
            assertSame(first, thumbs.cached(doc, 0, 100))
            thumbs.load(doc, 0, 200)
            thumbs.load(doc, 1, 100)
        }
        assertEquals(listOf(0 to 100, 0 to 200, 1 to 100), drawn.map { it.page to it.edge })
        assertNull("never asked for", thumbs.cached(doc, 2, 100))
    }

    @Test
    fun drawsOffTheMainThread() {
        // Robolectric runs the test on the main thread: what the screen's composition uses.
        assertTrue(Looper.getMainLooper().isCurrentThread)
        val doc = doc(2)
        val thumbs = PageThumbnails(dispatcher, draw = recorder())
        thumbs.show(doc)
        runBlocking { thumbs.load(doc, 0, 100); thumbs.load(doc, 1, 100) }
        assertEquals(2, drawn.size)
        assertTrue(drawn.all { it.thread === drawingThread })
        assertTrue(drawn.none { it.thread === Looper.getMainLooper().thread })
    }

    @Test
    fun keepsToItsMemoryBudget() {
        val doc = doc(5)
        // A picture at 100 px is 75 × 100 × 4 bytes: three fit in 100 000.
        val thumbs = PageThumbnails(dispatcher, maxBytes = 100_000, draw = recorder())
        thumbs.show(doc)
        runBlocking { for (p in 0 until 5) thumbs.load(doc, p, 100) }
        assertEquals(3, thumbs.size)
        assertNull("the least recently used went first", thumbs.cached(doc, 0, 100))
        assertNotNull(thumbs.cached(doc, 4, 100))
        runBlocking { thumbs.load(doc, 0, 100) }
        assertEquals("drawn again once let go", 6, drawn.size)
        assertEquals(3, thumbs.size)
    }

    @Test
    fun aPageScrolledAwayBeforeItsTurnIsNeverDrawn() {
        val doc = doc(3)
        val thumbs = PageThumbnails(dispatcher, draw = recorder())
        thumbs.show(doc)
        val gate = CountDownLatch(1)
        runBlocking {
            // Something else is being drawn: the one drawing thread is busy.
            val busy = launch(dispatcher) { gate.await() }
            val waiting = async(start = CoroutineStart.UNDISPATCHED) { thumbs.load(doc, 2, 100) }
            // The page leaves the screen while it waits for its turn.
            waiting.cancel()
            gate.countDown()
            busy.join()
            waiting.join()
            // Something drawn after it shows the thread went past where it would have been drawn.
            thumbs.load(doc, 1, 100)
        }
        assertEquals(listOf(1), drawn.map { it.page })
    }

    @Test
    fun bigPicturesAreKeptAtTheSizeShown() {
        val doc = doc(1)
        // Pictures decode at a power-of-two scale: up to twice the size asked.
        val thumbs = PageThumbnails(dispatcher, draw = recorder(scale = 2.0))
        thumbs.show(doc)
        val picture = runBlocking { thumbs.load(doc, 0, 160) }!!
        assertEquals(160, picture.height)
        assertEquals(120, picture.width)
    }

    @Test
    fun onlyTheOpenDocumentsPicturesAreKept() {
        val a = doc(2)
        val b = doc(2)
        val thumbs = PageThumbnails(dispatcher, draw = recorder())
        thumbs.show(a)
        runBlocking { thumbs.load(a, 0, 100) }
        assertEquals(1, thumbs.size)
        thumbs.show(b)
        assertEquals("another document: the old pictures are let go", 0, thumbs.size)
        // A screen still sliding away asks for a page of the old one: drawn, but not kept.
        assertNotNull(runBlocking { thumbs.load(a, 1, 100) })
        assertEquals(0, thumbs.size)
        runBlocking { thumbs.load(b, 0, 100) }
        assertEquals(1, thumbs.size)
        thumbs.show(null)
        assertEquals(0, thumbs.size)
    }

    @Test
    fun drawsRealPagesSmall() {
        // A big photo as a page: drawn with its long edge near the size asked, not the photo's.
        val doc = doc(1, w = 1500, h = 2000)
        val thumbs = PageThumbnails(dispatcher)
        thumbs.show(doc)
        val picture = runBlocking { thumbs.load(doc, 0, 200) }!!
        assertTrue("${picture.width} × ${picture.height}", maxOf(picture.width, picture.height) in 200..250)
        assertEquals(3f / 4f, picture.width.toFloat() / picture.height, 0.02f)
        assertFalse(picture.asAndroidBitmap().isRecycled)
    }
}
