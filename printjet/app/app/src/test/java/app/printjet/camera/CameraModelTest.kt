package app.printjet.camera

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Looper
import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import app.printjet.MadeUpPhotos
import app.printjet.scan.Corners
import app.printjet.ui.Tool
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The camera's photos: where they lie, who gets them, and that none stays behind. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class CameraModelTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val at = floatArrayOf(114f, 72f, 540f, 138f, 468f, 744f, 48f, 654f)
    private val page = MadeUpPhotos.lit(MadeUpPhotos.onTable(MadeUpPhotos.page(), 600, 800, at), noise = 12)
    private val camera by lazy { StandInCamera(page) }
    private val saved = SavedStateHandle()
    private val model by lazy { CameraModel(app, saved).also { it.room = { Long.MAX_VALUE } } }
    private val root = File(app.cacheDir, "camera")

    /** Not with walk(): it fails when a folder is deleted while it looks. */
    private fun files() = root.listFiles().orEmpty().flatMap { it.listFiles().orEmpty().toList() }

    private fun until(done: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!done()) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.currentTimeMillis() < end) { "Still not so: ${model.shots.size} photos, ${model.message}" }
            Thread.sleep(5)
        }
    }

    private fun take(live: Corners? = null, frame: Corners? = null) {
        val n = camera.taken
        model.take(camera, live, frame)
        until { camera.taken > n && !model.taking && !model.finishing }
    }

    private fun ask(mode: CameraMode, limit: Int = 1, tool: Tool? = null, to: String = "door") = Ask(to, mode, limit, tool)

    @Test
    fun aDocumentsPhotosComeWithTheirCornersAndNothingStays() {
        model.open(ask(CameraMode.DOCUMENTS, 10))
        take()
        take()
        assertEquals(2, model.shots.size)
        assertNotNull(model.last)
        assertFalse("another page may follow", model.isFull)
        model.finish()
        assertNull("the camera is closed", model.ask)
        assertNull(model.pickUp("another door"))
        val got = model.pickUp("door")!!
        assertEquals(2, got.size)
        assertNull("only once", model.pickUp("door"))
        got.forEach { s ->
            assertEquals("pictures", s.file.parentFile?.name)
            assertTrue(s.file.length() > 0)
            s.seen!!.all.forEachIndexed { i, p -> assertEquals("corner $i", 0f, (p - Offset(at[i * 2] / 600, at[i * 2 + 1] / 800)).getDistance(), 0.02f) }
        }
        until { files().isEmpty() }
    }

    @Test
    fun paperForAToolIsStraightenedAndAPhotoIsNot() {
        model.open(ask(CameraMode.PAPER))
        take()
        until { model.ask == null }
        val straight = BitmapFactory.decodeFile(model.pickUp("door")!!.single().file.path)
        assertTrue("cut to the page: ${straight.width} x ${straight.height}", straight.width in 405..460 && straight.height in 580..640)
        model.open(ask(CameraMode.PHOTO))
        take()
        val whole = model.pickUp("door")!!.single()
        assertEquals(600 to 800, BitmapFactory.decodeFile(whole.file.path).let { it.width to it.height })
        assertNull(whole.seen)
    }

    @Test
    fun aCardThatIsntFoundIsWhereTheFrameWas() {
        camera.show(Bitmap.createBitmap(600, 800, Bitmap.Config.ARGB_8888).apply { eraseColor(0xff5a4632.toInt()) })
        val frame = Corners(Offset(0.1f, 0.4f), Offset(0.9f, 0.4f), Offset(0.9f, 0.6f), Offset(0.1f, 0.6f))
        model.open(ask(CameraMode.ID_CARD))
        take(frame = frame)
        assertEquals(frame, model.pickUp("door")!!.single().seen)
        // Something else than what the frame is for, too: the page under the card.
        camera.show(page)
        model.open(ask(CameraMode.ID_CARD))
        take(frame = frame)
        assertEquals(frame, model.pickUp("door")!!.single().seen)
    }

    @Test
    fun closingDeletesThePhotosAndSaysThatThereAreNone() {
        model.open(ask(CameraMode.DOCUMENTS, 10))
        take()
        assertEquals(1, files().size)
        model.close()
        assertEquals("the door hears of it", emptyList<Shot>(), model.pickUp("door"))
        until { files().isEmpty() }
    }

    @Test
    fun aPhotoBeingTakenWhenTheCameraClosesIsDeletedToo() {
        model.open(ask(CameraMode.DOCUMENTS, 10))
        camera.wait = CompletableDeferred()
        model.take(camera, null, null)
        until { model.taking }
        model.close()
        camera.wait!!.complete(Unit)
        until { files().isEmpty() && root.listFiles().orEmpty().isEmpty() }
        assertTrue(model.shots.isEmpty())
        assertFalse(model.taking)
    }

    @Test
    fun aFailedPhotoIsSaidAndTheNextOneWorks() {
        model.open(ask(CameraMode.DOCUMENTS, 10))
        camera.fails = true
        model.take(camera, null, null)
        until { !model.taking }
        assertEquals("The photo couldn't be taken. Try again.", model.message)
        assertTrue(files().isEmpty())
        camera.fails = false
        take()
        assertNull(model.message)
        assertEquals(1, model.shots.size)
    }

    @Test
    fun aPhotoTooBigForTheMemoryIsSaidAndTheNextOneWorks() {
        model.open(ask(CameraMode.DOCUMENTS, 10))
        camera.huge = true
        model.take(camera, null, null)
        until { !model.taking }
        assertEquals("This photo is too big for the phone's memory.", model.message)
        assertTrue(files().isEmpty())
        camera.huge = false
        take()
        assertEquals(1, model.shots.size)
    }

    @Test
    fun aGalleryPictureTooBigForTheMemoryIsSaid() {
        model.open(ask(CameraMode.DOCUMENTS, 10))
        model.decode = { _, _ -> throw OutOfMemoryError("made up") }
        model.choose(listOf(MadeUpPhotos.jpeg(page, File(app.cacheDir, "chosen.jpg"))))
        until { !model.finishing }
        assertEquals("A picture is too big for the phone's memory.", model.message)
        assertTrue(model.shots.isEmpty() && model.ask != null)
        assertTrue(files().isEmpty())
    }

    /** As Android does it when it closes the screen but not the app. */
    private fun CameraModel.cleared() = CameraModel::class.java.getDeclaredMethod("onCleared").apply { isAccessible = true }.invoke(this)

    @Test
    fun thePhotosStayWhenAndroidClosesOnlyTheScreen() {
        model.open(ask(CameraMode.DOCUMENTS, 10, Tool.DOC_SCAN))
        take()
        model.cleared()
        val again = restarted()
        assertEquals(1, again.shots.size)
        assertTrue(again.shots.single().file.exists())
    }

    @Test
    fun privatePhotosGoWithTheScreen() {
        model.isSecret = { true }
        model.open(ask(CameraMode.DOCUMENTS, 10, Tool.DOC_SCAN))
        take()
        model.cleared()
        assertTrue(files().isEmpty())
    }

    @Test
    fun aFullPhoneTakesNoPhotoAndKeepsTheOthers() {
        model.open(ask(CameraMode.DOCUMENTS, 10))
        take()
        val first = files().single().length()
        model.room = { first * 3 + 50L * 1024 * 1024 - 1 }
        model.take(camera, null, null)
        assertTrue(model.noRoom)
        assertEquals("not said as if it were taken", "There isn't enough space for another photo.", model.message)
        assertEquals(1 to 1, camera.taken to model.shots.size)
        model.noRoom = false
        model.room = { first * 3 + 50L * 1024 * 1024 }
        take()
        assertEquals(2, model.shots.size)
    }

    @Test
    fun whoeverElseAsksForTheCameraDoesntCostThePhotos() {
        model.open(ask(CameraMode.DOCUMENTS, 10))
        take()
        model.open(ask(CameraMode.DOCUMENTS, 10))
        assertEquals("asked for again by the same: it goes on", 1, model.shots.size)
        model.open(ask(CameraMode.PHOTO, to = "other"))
        assertEquals("handed to those who had asked", 1, model.pickUp("door")!!.size)
        assertEquals("other" to 0, model.ask!!.to to model.shots.size)
    }

    @Test
    fun aToolThatIsLeftTakesItsPhotosWithIt() {
        model.open(ask(CameraMode.DOCUMENTS, 10, Tool.DOC_SCAN, "DOCUMENTS/DOC_SCAN"))
        take()
        model.finish()
        val waiting = File(app.cacheDir, "pictures").listFiles()!!.single()
        model.open(ask(CameraMode.DOCUMENTS, 10, Tool.DOC_SCAN, "DOCUMENTS/DOC_SCAN"))
        model.forget(Tool.QR)
        assertTrue(waiting.exists() && model.ask != null)
        model.forget(Tool.DOC_SCAN)
        assertFalse(waiting.exists())
        assertNull(model.ask)
        assertNull(model.pickUp("DOCUMENTS/DOC_SCAN"))
    }

    /** Android closed PrintJet, with the camera as [saved] knows it, and starts it again. */
    private fun restarted(): CameraModel {
        val state = saved.savedStateProvider().saveState()
        // As after a new start, no visit is known as open any more.
        CameraModel::class.java.getDeclaredField("alive").apply { isAccessible = true }.let { (it.get(null) as MutableSet<*>).clear() }
        val restored = SavedStateHandle.createHandle(state, null)
        return CameraModel(app, restored)
    }

    @Test
    fun afterARestartTheCameraIsThereWithItsPhotos() {
        root.mkdirs()
        val old = File(root, "an-older-visit").apply { mkdirs() }
        File(old, "left.jpg").writeText("made up")
        model.open(ask(CameraMode.DOCUMENTS, 10, Tool.DOC_SCAN).copy(strip = true))
        take()
        val seen = model.shots.single().seen!!
        val again = restarted()
        assertEquals(model.ask, again.ask)
        assertEquals(model.shots.single().file, again.shots.single().file)
        again.shots.single().seen!!.all.zip(seen.all).forEach { (a, b) -> assertEquals(0f, (a - b).getDistance(), 1e-5f) }
        until { again.last != null && !old.exists() }
        assertTrue("its photo stays", again.shots.single().file.exists())
    }

    @Test
    fun privatePhotosAreGoneAfterARestart() {
        model.isSecret = { true }
        model.open(ask(CameraMode.DOCUMENTS, 10, Tool.DOC_SCAN))
        assertTrue(model.ask!!.secret)
        take()
        assertEquals(1, files().size)
        val again = restarted()
        assertNull(again.ask)
        assertTrue(again.shots.isEmpty())
        until { files().isEmpty() }
    }

    @Test
    fun picturesFromTheGalleryGoWithThePhotos() {
        model.open(ask(CameraMode.DOCUMENTS, 10))
        take()
        val chosen = MadeUpPhotos.jpeg(page, File(app.cacheDir, "chosen.jpg"))
        val broken = File(app.cacheDir, "broken.jpg").apply { writeText("not a picture") }
        model.choose(listOf(chosen, broken))
        until { !model.finishing }
        assertEquals("what can't be read is said before it closes", "A picture can't be read.", model.message)
        assertEquals(listOf(false, true), model.shots.map { it.chosen })
        model.finish()
        assertEquals(2, model.pickUp("door")!!.size)
        assertFalse(chosen.exists() || broken.exists())
        // A signature chosen from the gallery: the user frames it.
        model.open(ask(CameraMode.SIGNATURE))
        model.choose(listOf(MadeUpPhotos.jpeg(page, chosen)))
        until { model.ask == null }
        assertNull(model.pickUp("door")!!.single().seen)
    }
}
