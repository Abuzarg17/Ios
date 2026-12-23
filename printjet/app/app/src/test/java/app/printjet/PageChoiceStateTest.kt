package app.printjet

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Parcel
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CyclicBarrier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * Which pages print belongs to the open document: kept by the model with it, through Android
 * closing PrintJet in the background, and never carried over to another document.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PageChoiceStateTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun setUp() {
        PrintJobs.reset()
    }

    private fun photos(n: Int, tag: String): List<Uri> = (0 until n).map { i ->
        val f = File(app.cacheDir, "$tag-$i.png")
        FileOutputStream(f).use { Bitmap.createBitmap(60, 80, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
        Uri.fromFile(f)
    }

    private fun waitFor(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!condition() && System.currentTimeMillis() < end) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(20)
        }
    }

    private fun AppModel.openNow(n: Int, tag: String): PrintDocument {
        open(photos(n, tag))
        waitFor { document.value is DocState.Ready }
        return (document.value as DocState.Ready).doc
    }

    /** What Android keeps of the saved state when it closes the app: parcelled and read back. */
    private fun afterProcessDeath(handle: SavedStateHandle): SavedStateHandle {
        val out = Bundle()
        for (key in handle.keys()) out.putBundle(key, handle.get<Bundle>(key))
        val parcel = Parcel.obtain()
        try {
            out.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            val back = Bundle.CREATOR.createFromParcel(parcel)
            back.classLoader = javaClass.classLoader
            return SavedStateHandle(back.keySet().associateWith { back.getBundle(it) })
        } finally {
            parcel.recycle()
        }
    }

    @Test
    fun theDocumentAndItsTicksComeBackAfterAndroidClosesTheApp() {
        val handle = SavedStateHandle()
        val before = AppModel(app, handle)
        val doc = before.openNow(5, "death")
        before.choosePages(doc) { PagePicker.toggle(it, 5, 1) }
        before.choosePages(doc) { PagePicker.toggle(it, 5, 3) }

        val after = AppModel(app, afterProcessDeath(handle))
        waitFor { after.document.value is DocState.Ready }
        val again = (after.document.value as DocState.Ready).doc
        assertEquals(doc.id, again.id)
        assertEquals(doc.title, again.title)
        assertEquals(5, again.pageCount)
        assertEquals(PageChoice(PageSet.SELECTED, selected = setOf(0, 2, 4)), after.pageChoice)
        // The reopened document prints like the first.
        assertEquals(doc.pageSizes(), again.pageSizes())
        assertNotNull(again.thumbnail(4, 64))
    }

    @Test
    fun anotherDocumentStartsWithEveryPage() {
        val handle = SavedStateHandle()
        val model = AppModel(app, handle)
        val first = model.openNow(4, "first")
        model.choosePages(first) { PagePicker.none(it) }
        assertEquals(emptySet<Int>(), PagePicker.ticked(4, model.pageChoice))

        val second = model.openNow(3, "second")
        assertEquals(PageChoice(), model.pageChoice)
        // A tap that arrives late, for the page strip of the document just closed, changes nothing.
        model.choosePages(first) { PagePicker.toggle(it, 4, 0) }
        assertEquals(PageChoice(), model.pageChoice)
        model.choosePages(second) { PagePicker.toggle(it, 3, 0) }
        assertEquals(setOf(1, 2), PagePicker.ticked(3, model.pageChoice))

        // Only the open document is saved for later, with its own ticks.
        val after = AppModel(app, afterProcessDeath(handle))
        waitFor { after.document.value is DocState.Ready }
        assertEquals(second.id, (after.document.value as DocState.Ready).doc.id)
        assertEquals(setOf(1, 2), PagePicker.ticked(3, after.pageChoice))
    }

    @Test
    fun noPagePastTheEndIsKept() {
        val handle = SavedStateHandle()
        val model = AppModel(app, handle)
        val doc = model.openNow(3, "clamp")
        model.choosePages(doc) { it.copy(set = PageSet.SELECTED, selected = setOf(0, 2, 3, 40, -1)) }
        assertEquals(setOf(0, 2), model.pageChoice.selected)

        // A saved choice from elsewhere with pages this document doesn't have.
        handle.get<Bundle>("pages")!!.putIntArray("selected", intArrayOf(1, 7, 12))
        val after = AppModel(app, afterProcessDeath(handle))
        waitFor { after.document.value is DocState.Ready }
        assertEquals(setOf(1), after.pageChoice.selected)
    }

    @Test
    fun closingTheDocumentForgetsItsTicks() {
        val handle = SavedStateHandle()
        val model = AppModel(app, handle)
        val doc = model.openNow(3, "close")
        model.choosePages(doc) { PagePicker.toggle(it, 3, 2) }
        model.closeDocument()
        assertEquals(PageChoice(), model.pageChoice)
        assertFalse(handle.contains("document"))
        assertFalse(handle.contains("pages"))
        val after = AppModel(app, afterProcessDeath(handle))
        ShadowLooper.idleMainLooper()
        assertNull(after.document.value)
    }

    @Test
    fun aDocumentWhoseFilesAreGoneQuietlyStaysClosed() {
        val handle = SavedStateHandle()
        val model = AppModel(app, handle)
        model.openNow(2, "gone")
        val saved = afterProcessDeath(handle)
        // The cache was cleared while PrintJet was away.
        File(saved.get<Bundle>("document")!!.getString("dir")!!).deleteRecursively()
        val after = AppModel(app, saved)
        waitFor { after.document.value != DocState.Loading }
        assertNull("no error screen for a document nobody just opened", after.document.value)
    }

    @Test
    fun aSavedDocumentOutsidePrintJetsFolderIsNotOpened() {
        val handle = SavedStateHandle()
        val model = AppModel(app, handle)
        model.openNow(1, "outside")
        val saved = afterProcessDeath(handle)
        val elsewhere = File(app.filesDir, "elsewhere").apply { mkdirs() }
        val picture = File(elsewhere, "secret.png")
        FileOutputStream(picture).use { Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
        saved.get<Bundle>("document")!!.apply {
            putString("dir", elsewhere.path)
            putStringArray("images", arrayOf(picture.path))
        }
        val after = AppModel(app, saved)
        waitFor { after.document.value != DocState.Loading }
        assertNull(after.document.value)
        assertTrue("left alone", picture.exists())
    }

    @Test
    fun aSavedNameCantClimbOutOfTheDocumentsFolder() {
        val handle = SavedStateHandle()
        val model = AppModel(app, handle)
        model.openNow(1, "climb")
        val saved = afterProcessDeath(handle)
        val picture = File(app.filesDir, "secret.png")
        FileOutputStream(picture).use { Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
        val dir = File(saved.get<Bundle>("document")!!.getString("dir")!!)
        val climb = picture.relativeTo(dir).path
        assertTrue(climb, climb.startsWith(".."))
        saved.get<Bundle>("document")!!.putStringArray("images", arrayOf(climb))
        val after = AppModel(app, saved)
        waitFor { after.document.value != DocState.Loading }
        assertNull(after.document.value)
    }

    /** Both delete the document's folder; the second to come once stumbled over what the first had just taken away. */
    @Test
    fun aDocumentClosesWhileOldFilesAreCleared() {
        repeat(150) { i ->
            val doc = PrintDocument.open(app, photos(3, "both"), null)
            val together = CyclicBarrier(2)
            var failed: Throwable? = null
            val closing = Thread {
                together.await()
                failed = runCatching { doc.close() }.exceptionOrNull()
            }.apply { start() }
            together.await()
            PrintDocument.clearOldInputs(app)
            closing.join()
            assertNull("time $i", failed)
        }
    }

    @Test
    fun notReopenedWhileAJobInThisProcessHoldsIt() {
        val handle = SavedStateHandle()
        val model = AppModel(app, handle)
        model.setDemo(true)
        model.choose(DemoPrinters.list[1])
        waitFor { model.selected.value != null }
        val doc = model.openNow(2, "job")
        model.print(listOf(0, 1))
        assertNotNull(PrintJobs.state.value)
        // Only the screen was closed (PrintJet kept running): the job owns the files now.
        val after = AppModel(app, afterProcessDeath(handle))
        ShadowLooper.idleMainLooper()
        assertNull(after.document.value)
        assertTrue("the job's files are left alone", doc.pageSizes().size == 2 && doc.thumbnail(1, 32).width > 0)
    }

    @Test
    fun thousandsOfPhotosStillFitTheSavedState() {
        val handle = SavedStateHandle()
        val model = AppModel(app, handle)
        val doc = model.openNow(3, "names")
        val state = handle.get<Bundle>("document")!!
        // By name in the document's folder, not by full path.
        assertEquals(listOf("img0", "img1", "img2"), state.getStringArray("images")!!.toList())
        assertEquals(doc.id, File(state.getString("dir")!!).name)
    }
}
