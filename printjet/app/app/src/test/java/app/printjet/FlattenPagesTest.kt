package app.printjet

import android.app.Application
import android.graphics.Bitmap
import android.media.ExifInterface
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.geometry.Offset
import androidx.test.core.app.ApplicationProvider
import app.printjet.BentPages.Kind
import app.printjet.BentPages.Pose
import app.printjet.docscan.DocScanModel
import app.printjet.docscan.TextReader
import app.printjet.scan.Corners
import app.printjet.scan.DocFilter.Mode
import app.printjet.scan.Fix
import app.printjet.scan.Flat
import app.printjet.scan.Look
import app.printjet.scan.PageSize
import app.printjet.scan.PageStore
import app.printjet.scan.PageText
import app.printjet.scan.PictureQuality
import app.printjet.scan.ScanImaging
import app.printjet.scan.ScanPage
import app.printjet.scan.TextLine
import app.printjet.ui.ToolHost
import app.printjet.ui.openAsIdCard
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Curved pages in Scan document: from the switch to the PDF, without the screen. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class FlattenPagesTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val dir = Files.createTempDirectory("curves").toFile()
    private lateinit var doc: DocScanModel

    /** The size of each picture that was read. */
    private val read = java.util.Collections.synchronizedList(ArrayList<Pair<Int, Int>>())

    private val list get() = doc.pages.pages.value
    private fun page(n: Int) = list[n]

    @Before
    fun setUp() {
        app.getSharedPreferences("printjet-docscan", 0).edit().clear().commit()
        File(app.noBackupFilesDir, "scans").deleteRecursively()
        doc = DocScanModel(app)
        doc.reader = TextReader { b, _ -> read += b.width to b.height; PageText(b.width, b.height, listOf(TextLine("words", 5f, 5f, 60f, 20f))) }
    }

    private fun until(done: () -> Boolean) {
        val end = System.currentTimeMillis() + 30_000
        while (!done()) {
            assertTrue("in time", System.currentTimeMillis() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    private fun idle() = until { doc.busy.value == null }

    private fun add(vararg pictures: Bitmap) {
        val n = list.size
        doc.addPages(pictures.mapIndexed { i, b -> Uri.fromFile(MadeUpPhotos.jpeg(b, File(dir, "$n-$i.jpg"))) })
        until { list.size == n + pictures.size && doc.busy.value == null }
    }

    private val bent = BentPages.photo(BentPages.page(Kind.TEXT), Pose("book", pitch = 18.0, yaw = 4.0, roll = 2.0, slope = BentPages.BOOK))
    private val folded by lazy { BentPages.photo(BentPages.page(Kind.TWO_COLUMNS), Pose("folded", pitch = 15.0, roll = 3.0, slope = BentPages.FOLDED)) }
    private val white get() = Bitmap.createBitmap(300, 400, Bitmap.Config.ARGB_8888).apply { eraseColor(-1) }

    private fun crop(n: Int, photo: BentPages.Photo) {
        val id = page(n).id
        doc.pages.change(id) { it.copy(corners = photo.corners, size = PageSize.ORIGINAL) }
    }

    @Test
    fun aCurvedPageIsMadeFlatAndCurvedAgain() {
        add(bent.picture)
        crop(0, bent)
        val was = page(0)
        doc.cleanUp(was, Fix.CURVES)
        idle()
        val flat = page(0).flat!!
        assertEquals(setOf(Fix.CURVES), page(0).fixes)
        assertNull(doc.message.value)
        assertTrue("${bent.measure(flat)}", bent.measure(flat).first < 0.003)
        // The page has the flat sheet's shape, however large it is drawn, and stays as it was turned.
        doc.rotate(page(0), 90)
        until { page(0).rotation == 90 }
        for (edge in listOf(400, 2000)) ScanImaging.render(page(0), edge)!!.let { b ->
            assertEquals(flat.width / flat.height.toFloat(), b.height / b.width.toFloat(), 0.01f)
        }
        doc.cleanUp(page(0), Fix.CURVES)
        until { page(0).fixes.isEmpty() }
        assertEquals("as if it had never been", was.copy(rotation = 90), page(0))
    }

    @Test
    fun allPutsCurvesRightTogetherWithTheRest() {
        add(bent.picture, white)
        crop(0, bent)
        doc.cleanUp(page(0), null)
        idle()
        assertTrue("${page(0).fixes}", page(0).fixes.containsAll(setOf(Fix.CURVES, Fix.LIGHT)))
        assertNotNull(page(0).flat)
        doc.cleanUp(page(1), Fix.CURVES)
        idle()
        assertEquals(Fix.CURVES.none, doc.message.value)
        assertEquals(emptySet<Fix>(), page(1).fixes)
        doc.revertCleanUp()
        until { list.all { it.fixes.isEmpty() && it.flat == null } }
    }

    @Test
    fun onAllPagesEachGetsItsOwnShape() {
        add(bent.picture, folded.picture, white)
        crop(0, bent)
        crop(1, folded)
        doc.cleanUp(page(0), Fix.CURVES)
        idle()
        val first = page(0).flat
        doc.applyToAll()
        idle()
        assertEquals(listOf(true, true, false), list.map { it.unrolled != null })
        assertEquals("the first isn't looked at again", first, page(0).flat)
        assertTrue("${folded.measure(page(1).flat)}", folded.measure(page(1).flat).first < 0.003)
        assertEquals(emptySet<Fix>(), page(2).fixes)
        assertEquals("No curved lines of text were found on 1 page. Its shape stays as it is.", doc.message.value)
    }

    @Test
    fun lookingCanBeEndedAndThenNothingChanged() {
        add(bent.picture, folded.picture)
        val was = list
        doc.cleanUp(page(0), Fix.CURVES)
        assertTrue(doc.canStop)
        doc.stop()
        idle()
        assertFalse(doc.canStop)
        assertEquals(was, list)
        assertNull(doc.message.value)
        // On all pages as well; Back ends it, too, before it goes anywhere.
        doc.cleanUp(page(0), Fix.CURVES)
        idle()
        val one = list
        doc.applyToAll()
        assertTrue(doc.canStop)
        assertTrue(doc.back())
        idle()
        assertEquals(one, list)
    }

    @Test
    fun theSwitchInCropFollowsTheFrame() {
        add(bent.picture, white)
        crop(0, bent)
        doc.openCrop(page(0).id)
        until { doc.crop != null }
        val s = doc.crop!!
        val (p, empty) = s.pages
        doc.flatten(s, empty, true)
        idle()
        assertFalse(s.flattens(empty))
        assertEquals(Fix.CURVES.none, doc.message.value)
        assertFalse(s.changed)
        doc.flatten(s, p, true)
        idle()
        assertTrue(s.flattens(p) && s.changed)
        assertNull(doc.message.value)
        val before = s.cropped(p).flat!!
        doc.flatten(s, p, false)
        assertEquals("The page stays as curved as it is in the picture.", doc.message.value)
        assertFalse(s.changed)
        doc.flatten(s, p, true)
        assertTrue("known already, so at once", s.flattens(p) && doc.busy.value == null)
        // Another frame: the preview and Done look again.
        val smaller = s.corners(p).let { it.copy(topLeft = it.topLeft + Offset(60f, 40f), bottomLeft = it.bottomLeft + Offset(60f, -40f)) }
        s.drag(p, smaller)
        s.dragged(p)
        assertTrue(s.isShapeOpen(p))
        doc.previewCrop(s, p, true)
        idle()
        assertTrue(s.preview)
        assertNotEquals(before, s.cropped(p).flat)
        s.undo(p)
        doc.saveCrop()
        idle()
        until { page(0).flat != null }
        assertNull(doc.crop)
        assertEquals("the same crop, the same shape", before, page(0).flat)
        assertEquals(bent.corners, page(0).corners)
        assertEquals(emptySet<Fix>(), page(1).fixes)
    }

    @Test
    fun aFrameMovedWhileDoneLooksIsLookedAtAgain() {
        add(bent.picture)
        crop(0, bent)
        doc.cleanUp(page(0), Fix.CURVES)
        idle()
        doc.openCrop(page(0).id)
        until { doc.crop != null }
        val s = doc.crop!!
        val p = s.pages[0]
        fun frame(by: Float) = s.run { drag(p, p.start.copy(topLeft = p.start.topLeft + Offset(by, by))); dragged(p) }
        frame(30f)
        doc.saveCrop()
        assertTrue(doc.canStop)
        frame(60f)
        until { doc.crop == null && page(0).corners != bent.corners }
        assertEquals(bent.corners.topLeft + Offset(60f, 60f), page(0).corners!!.topLeft)
        assertTrue("${bent.measure(page(0).unrolled)}", page(0).unrolled != null && bent.measure(page(0).unrolled).first < 0.003)
    }

    @Test
    fun aNewCropWithoutLinesIsOnlyCropped() {
        add(bent.picture)
        crop(0, bent)
        doc.cleanUp(page(0), Fix.CURVES)
        idle()
        doc.openCrop(page(0).id)
        until { doc.crop != null }
        val s = doc.crop!!
        assertTrue("on already", s.flattens(s.pages[0]) && !s.changed)
        // The table beside the page.
        val corner = Corners(Offset(0f, 0f), Offset(250f, 0f), Offset(250f, 250f), Offset(0f, 250f))
        s.drag(s.pages[0], corner)
        s.dragged(s.pages[0])
        doc.saveCrop()
        idle()
        until { page(0).corners == corner }
        assertEquals(emptySet<Fix>(), page(0).fixes)
        assertNull(page(0).flat)
        assertEquals("No curved lines of text were found on 1 page, so it is only cropped.", doc.message.value)
    }

    @Test
    fun itSurvivesARestartAndPagesFromBeforeStillOpen() {
        add(bent.picture, white)
        crop(0, bent)
        doc.cleanUp(page(0), Fix.CURVES)
        idle()
        val index = File(doc.pages.dir, "pages.json")
        assertEquals(list, PageStore(doc.pages.dir).pages.value)
        assertTrue("${index.length()} bytes", index.length() < 20_000)
        // A page without the new entry, and one whose shape was damaged: they open, as they are in the picture.
        val a = JSONArray(index.readText())
        assertFalse(a.getJSONObject(1).has("flat"))
        for (broken in listOf(JSONObject(), JSONObject().put("width", 10).put("height", 10).put("points", JSONArray(listOf(1, 2, 3))))) {
            a.getJSONObject(0).put("flat", broken)
            index.writeText(a.toString())
            val read = PageStore(doc.pages.dir).pages.value
            assertEquals(listOf(null, null), read.map { it.flat })
            assertEquals(emptySet<Fix>(), read[0].fixes)
            assertEquals(bent.corners, read[0].corners)
        }
    }

    @Test
    fun textIsReadAgainFromTheFlatPage() {
        add(bent.picture)
        crop(0, bent)
        fun text() {
            val job = GlobalScope.async(Dispatchers.Default) { doc.buildPdf(searchable = true) }
            until { job.isCompleted }
            PDDocument.load(runBlocking { job.await() }).use { assertEquals("words", PDFTextStripper().getText(it).trim()) }
        }
        text()
        text()
        assertEquals("kept", 1, read.size)
        doc.cleanUp(page(0), Fix.CURVES)
        idle()
        text()
        assertEquals(2, read.size)
        val flat = page(0).flat!!
        assertEquals(flat.width / flat.height.toFloat(), read[1].first / read[1].second.toFloat(), 0.01f)
        // Another filter doesn't change where the words are.
        doc.pages.change { it.copy(look = Look(Mode.GREY), fixes = it.fixes + Fix.LIGHT) }
        text()
        assertEquals(2, read.size)
    }

    @Test
    fun thePdfHasTheFlatPageInTheSizeThatWasChosen() {
        add(bent.picture)
        crop(0, bent)
        doc.cleanUp(page(0), Fix.CURVES)
        idle()
        val flat = page(0).flat!!
        fun size(page: ScanPage): Pair<Float, Float> {
            val f = File(dir, "out.pdf")
            ScanImaging.writePdf(listOf(page), f, quality = PictureQuality.HIGH)
            return PDDocument.load(f).use { d ->
                val image = d.getPage(0).resources.let { r -> r.getXObject(r.xObjectNames.first()) as PDImageXObject }
                assertEquals(d.getPage(0).mediaBox.let { it.width / it.height }, image.width / image.height.toFloat(), 0.01f)
                d.getPage(0).mediaBox.width to d.getPage(0).mediaBox.height
            }
        }
        val (w, h) = size(page(0).copy(size = PageSize.ORIGINAL))
        assertEquals(flat.width / flat.height.toFloat(), w / h, 0.01f)
        assertEquals(612f to 1008f, size(page(0).copy(size = PageSize.LEGAL)))
    }

    @Test
    fun aLargePhotoGivesTheSameShapeAndTheLensIsTakenFromIt() {
        // 27 megapixels, as a file; the shape is found on a small copy.
        val large = MadeUpPhotos.jpeg(Bitmap.createScaledBitmap(bent.picture, 4500, 6000, true), File(dir, "large.jpg"))
        ExifInterface(large.path).apply { setAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, "26"); saveAttributes() }
        add(bent.picture)
        doc.addPages(listOf(Uri.fromFile(large)))
        until { list.size == 2 && doc.busy.value == null }
        val by = 4500f / bent.picture.width
        val small = ScanImaging.bentShape(page(0).copy(corners = bent.corners))!!
        val big = ScanImaging.bentShape(page(1).copy(corners = bent.corners.scaled(by)))!!
        assertEquals(small.width * by, big.width.toFloat(), small.width * by * 0.02f)
        assertEquals(small.height * by, big.height.toFloat(), small.height * by * 0.02f)
        assertTrue(bent.measure(big).first < 0.003)
        val drawn = ScanImaging.render(page(1).copy(corners = bent.corners.scaled(by)).flattened(big), 4200)!!
        assertEquals(big.height.coerceAtMost(4200), drawn.height)
    }

    /** What [DocScanModel.bent] says where it doesn't matter how the page is bent. */
    private val some = Flat(300, 400, (0..Flat.DOWN).flatMap { y -> (0..Flat.ACROSS).flatMap { x -> listOf(x * 100_000 / Flat.ACROSS, y * 100_000 / Flat.DOWN) } })

    @Test
    fun aFrameMovedWhileThePreviewLooksIsLookedAtAgain() {
        add(white, white)
        doc.openCrop(page(0).id)
        until { doc.crop != null }
        val s = doc.crop!!
        val p = s.pages[0]
        fun frame(by: Float) = s.drag(p, p.start.copy(topLeft = Offset(by, by)))
        val calls = AtomicInteger()
        var gate = CountDownLatch(0)
        doc.bent = { _, _ -> calls.incrementAndGet(); gate.await(); some }
        doc.flatten(s, p, true)
        idle()
        frame(20f)
        s.dragged(p)
        gate = CountDownLatch(1)
        doc.previewCrop(s, p, true)
        until { calls.get() == 2 }
        // The finger moves it on, and is still there when the preview takes the frame's place.
        frame(40f)
        gate.countDown()
        until { s.preview }
        assertEquals(3, calls.get())
        assertEquals(some, s.cropped(p).unrolled)
        // That drag is over: it doesn't lie over what comes next.
        assertEquals(Offset(40f, 40f), s.corners(p).topLeft)
        s.undo(p)
        assertEquals(Offset(20f, 20f), s.corners(p).topLeft)
        doc.previewCrop(s, p, false)
        doc.expandCrop(s, p)
        assertEquals(p.whole, s.corners(p))
        // Turned to the next page meanwhile: that one's frame stays.
        gate = CountDownLatch(1)
        doc.previewCrop(s, p, true)
        until { calls.get() == 4 }
        s.at = 1
        gate.countDown()
        idle()
        assertFalse(s.preview)
    }

    @Test
    fun whatAClosedToolStillLooksAtLeavesTheNextSearchAlone() {
        add(white)
        val calls = AtomicInteger()
        val gates = List(2) { CountDownLatch(1) }
        doc.bent = { _, _ -> gates[calls.getAndIncrement()].await(); null }
        doc.cleanUp(page(0), Fix.CURVES)
        until { calls.get() == 1 }
        doc.close()
        doc.cleanUp(page(0), Fix.CURVES)
        until { calls.get() == 2 }
        gates[0].countDown()
        // The first one ends in this time; the second one is still on, and can be ended.
        val end = System.currentTimeMillis() + 500
        until { assertTrue(doc.canStop && doc.busy.value != null); System.currentTimeMillis() > end }
        gates[1].countDown()
        idle()
        assertFalse(doc.canStop)
        assertEquals(Fix.CURVES.none, doc.message.value)
    }

    @Test
    fun aPageTooBigForThePhoneTakesNothingFromTheOthers() {
        add(white, white, white)
        val big = page(1).id
        doc.bent = { p, _ -> if (p.id == big) throw OutOfMemoryError() else some }
        doc.cleanUp(page(0), Fix.CURVES)
        idle()
        doc.applyToAll()
        idle()
        assertEquals(listOf(true, false, true), list.map { it.unrolled != null })
        assertEquals("No curved lines of text were found on 1 page. Its shape stays as it is.", doc.message.value)
        // By itself it hears what the matter is.
        doc.cleanUp(page(1), Fix.CURVES)
        idle()
        assertEquals("This page is too big for this phone.", doc.message.value)
    }

    @Test
    fun anIdCardPageIsMadeOfTheFlatPage() {
        // Without a crop, as pages come from Google's scanner.
        add(bent.picture)
        doc.cleanUp(page(0), Fix.CURVES)
        idle()
        assertTrue(page(0).corners == null && page(0).unrolled != null)
        var handed = emptyList<Uri>()
        val host = ToolHost(back = {}, print = {}, open = { _, files -> handed = files })
        val job = GlobalScope.async(Dispatchers.Default) { openAsIdCard(app, listOf(page(0)), host) }
        until { job.isCompleted }
        runBlocking { job.await() }
        assertNull("it is still curved", ScanImaging.bentShape(page(0).copy(file = File(handed.single().path!!))))
    }
}
