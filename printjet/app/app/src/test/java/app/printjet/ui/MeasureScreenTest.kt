package app.printjet.ui

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.IntSize
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import app.printjet.MadeUpPhotos
import app.printjet.files.ItemLock
import app.printjet.files.Library
import app.printjet.measure.Known
import app.printjet.measure.LengthUnit
import app.printjet.measure.MeasureModel
import app.printjet.measure.PinholeCamera
import app.printjet.measure.Place
import app.printjet.measure.SheetSize
import app.printjet.measure.Step
import app.printjet.scan.Corners
import app.printjet.scan.PaperFinder
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.until
import java.io.File
import java.util.Locale
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Measure from the photo to the drawing in My files, as a user goes through it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w432dp-h891dp-mdpi")
class MeasureScreenTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val saved = SavedStateHandle()
    private lateinit var model: MeasureModel
    private var backs = 0
    private var dark by mutableStateOf(false)
    private val shown = mutableListOf<String>()
    private val usual = Locale.getDefault()

    /** A sheet of A4 and a wooden board of 60 x 40 cm on a table, from an angle. */
    private val camera = PinholeCamera(38.0, 8.0, 1.25, Place(0.42, 0.2), Size(1600f, 1600f))
    private val sheet = camera.see(0.0, 0.0, 0.210, 0.297)
    private val board = camera.see(0.27, -0.03, 0.6, 0.4)

    @Before
    fun german() = Locale.setDefault(Locale.GERMANY)

    @After
    fun back() = Locale.setDefault(usual)

    private fun photo(): File = File.createTempFile("photo", ".jpg", app.cacheDir).also { f ->
        val b = camera.photo(listOf(sheet to Color.WHITE, board to Color.rgb(222, 184, 120)))
        f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        b.recycle()
    }

    /** Something lies over the tool. */
    private var covered by mutableStateOf(false)

    /** The phone's file picker: it always has the same place, at once. */
    private val picker = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(Uri.parse("content://phone/document/1")))
            }
        }
    }

    /** That place is slow: each file waits there until it may [go]. */
    class SlowPhone : ToolGridTest.Phone() {
        val go = Semaphore(0)
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            if ('w' in mode) go.tryAcquire(20, TimeUnit.SECONDS)
            return super.openFile(uri, mode)
        }
    }

    private fun start() {
        model = MeasureModel(app, saved)
        rule.setContent {
            PrintJetTheme(darkTheme = dark) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                        BackLayer(covered) {
                            AdaptiveBox { layout -> ProvideWindowLayout(layout) { MeasureScreen(model, ToolHost(back = { backs++ }, print = {}, show = { shown += it })) } }
                        }
                    }
                }
            }
        }
    }

    private fun loaded() = rule.until { !model.busy.value && model.photo.value != null }.also { rule.waitForIdle() }

    /** The photo is measured from the sheet's corners. */
    private fun ready() {
        start()
        rule.runOnIdle { model.take(photo()) }
        loaded()
        rule.runOnIdle { model.setCorners(sheet) }
        button("Next").performClick()
        rule.waitForIdle()
    }

    private fun button(text: String) = rule.onNodeWithText(text)
    private fun icon(name: String) = rule.onNodeWithContentDescription(name)
    private val picture: SemanticsNodeInteraction get() = rule.onNode(hasContentDescription("Photo with", substring = true))
    private val plus get() = icon("Set a point")
    private val points get() = model.now.value.outline
    private val photos get() = File(app.cacheDir, "measure").list().orEmpty().toList()
    private val Corners.center get() = all.reduce(Offset::plus) / 4f

    /** Where a place in the photo is on the screen while it isn't enlarged. */
    private fun onScreen(p: Offset): Offset {
        val frame = picture.fetchSemanticsNode().size
        val scale = minOf(frame.width - 16f, frame.height - 16f) / 1600f
        return Offset(frame.width / 2 + (p.x - 800) * scale, frame.height / 2 + (p.y - 800) * scale)
    }

    private fun aim(p: Offset) {
        val at = onScreen(p)
        picture.performTouchInput { down(at); up() }
        // A double tap enlarges: a single one counts after a moment.
        rule.mainClock.advanceTimeBy(500)
        rule.waitForIdle()
    }

    private fun set(p: Offset) {
        aim(p)
        plus.performClick()
        rule.waitForIdle()
    }

    /** The sheet is drawn on another thread: time for that, before somebody looks at a picture. */
    private fun settle() {
        if (System.getenv("PRINTJET_SHOTS") == null) return
        val from = System.nanoTime()
        rule.until { System.nanoTime() - from > 700_000_000 }
    }

    /** Until the screen shows the sheet like that; the old one stays while the new one is drawn. */
    private fun untilSheet(like: (IntSize) -> Boolean) =
        rule.until { rule.onAllNodes(hasContentDescription("Drawing. ", substring = true)).fetchSemanticsNodes().any { like(it.size) } }

    private fun Offset.toward(other: Offset, by: Float) = this + (other - this) * by

    @Test
    fun fromThePhotoToTheDrawingInMyFiles() {
        start()
        rule.shot("measure-start")
        rule.runOnIdle { model.take(photo()) }
        loaded()
        button("Next").assertIsNotEnabled()
        rule.shot("measure-found")
        rule.runOnIdle { model.setCorners(sheet) }
        rule.shot("measure-known")
        button("Upper edge 21 cm, side 29,7 cm").assertExists()
        button("Next").assertIsEnabled().performClick()

        plus.assertIsEnabled()
        icon("Undo").assertIsNotEnabled()
        icon("Delete all points").assertIsNotEnabled()
        set(board.topLeft)
        assertTrue(rule.onAllNodes(hasText("Next")).fetchSemanticsNodes().isEmpty())
        icon("Hide lengths").assertIsNotEnabled()
        aim(board.topRight)
        rule.shot("measure-live")
        plus.performClick()
        button("Next").assertIsEnabled()
        icon("Hide lengths").performClick()
        aim(board.bottomRight)
        // Only the line being drawn keeps its length.
        rule.shot("measure-hidden")
        icon("Show lengths").performClick()
        set(board.bottomRight)
        set(board.bottomLeft)
        aim(board.topLeft.toward(board.topRight, 0.02f))
        button("Tap + to close the shape.").assertExists()
        plus.performClick()
        rule.waitForIdle()
        assertTrue(points.closed)
        plus.assertIsNotEnabled()
        rule.shot("measure-closed")
        icon("Hide lengths").performClick()
        assertFalse(model.now.value.lengths)
        icon("Show lengths").performClick()
        dark = true
        rule.shot("measure-closed-dark")
        dark = false

        button("Next").performClick()
        rule.waitForIdle()
        // Fingers are good to a pixel or two of this small screen; the numbers are cut off.
        val drawing = model.drawing()!!.description
        val (total, area) = Regex("[0-9]+,[0-9]{2}").findAll(drawing).map { it.value.replace(',', '.').toDouble() }.toList()
        assertEquals(drawing, 200.0, total, 2.0)
        assertEquals(drawing, 2400.0, area, 48.0)
        rule.until { rule.onAllNodes(hasContentDescription(drawing)).fetchSemanticsNodes().isNotEmpty() }
        rule.shot("measure-result")
        dark = true
        rule.shot("measure-result-dark")
        dark = false

        button("Save").performClick()
        button("In My files").performClick()
        rule.until { shown.isNotEmpty() }
        val doc = Library.of(app).docs.value.first { it.id == shown.single() }
        assertEquals("pdf", doc.extension)
        assertEquals("Measurements", Library.of(app).tree[doc.folder!!]!!.name)
    }

    @Test
    fun unitSizeTurnAndTypeChangeTheDrawing() {
        ready()
        set(board.topLeft)
        set(board.topRight)
        button("Next").performClick()
        rule.waitForIdle()
        icon("Unit: Centimetres").performClick()
        rule.shot("measure-units")
        button("Metres").performClick()
        assertTrue(model.drawing()!!.description.let { it.contains("= 0,59 m") || it.contains("= 0,60 m") })
        icon("Size: Original").performClick()
        button("Legal").performClick()
        assertEquals(612 to 1008, model.drawing()!!.run { width to height })
        // The Legal sheet itself is there, 1.65 times as high as wide; the one before was twice as high.
        untilSheet { it.height in it.width * 3 / 2..it.width * 7 / 4 }
        button("Turn").performClick()
        assertEquals(1008 to 612, model.drawing()!!.run { width to height })
        untilSheet { it.width > it.height }
        rule.shot("measure-result-lying")
        icon("Type: PDF").performScrollTo().performClick()
        button("Picture (JPG)").performClick()
        assertTrue(model.fileName().endsWith(".jpg"))
        button("Save").performClick()
        button("In My files").performClick()
        rule.until { shown.isNotEmpty() }
        assertEquals("jpg", Library.of(app).docs.value.first { it.id == shown.single() }.extension)

        val next = MeasureModel(app, SavedStateHandle())
        assertEquals(listOf(LengthUnit.M, SheetSize.LEGAL, true, false), listOf(next.unit.value, next.size.value, next.asPicture.value, next.now.value.lying))
    }

    @Test
    fun undoDeleteAndTheWaysBack() {
        ready()
        set(board.topLeft)
        set(board.topRight)
        set(board.bottomRight)
        icon("Undo").performClick()
        assertEquals("only stops", 3, points.spots.size)
        assertFalse(points.drawing)
        aim(board.topRight.toward(board.bottomLeft, 0.5f))
        plus.assertIsNotEnabled()
        rule.shot("measure-stopped")
        icon("Undo").performClick()
        assertEquals(2, points.spots.size)
        icon("Hide lengths").performClick()
        icon("Undo").performClick()
        assertTrue("with one point there is nothing to hide", model.now.value.lengths)
        icon("Undo").performClick()
        assertTrue(points.spots.isEmpty())
        icon("Undo").assertIsNotEnabled()

        set(board.topLeft)
        set(board.topRight)
        val two = points
        icon("Delete all points").performClick()
        assertTrue("at once, without asking", points.spots.isEmpty())
        icon("Undo").performClick()
        assertEquals("but not for ever", two, points)
        button("Next").performClick()
        rule.runOnIdle { model.turn(); model.deleteDrawing() }
        set(board.topLeft)
        assertFalse("the next drawing is upright again", model.now.value.lying)
        rule.runOnIdle { model.turn() }
        icon("Delete all points").performClick()
        icon("Undo").performClick()
        assertTrue("the same drawing as before", model.now.value.lying)
        icon("Delete all points").performClick()
        set(board.topLeft)
        assertFalse("upright, however the old points went", model.now.value.lying)
        rule.runOnIdle { model.turn() }
        while (points.spots.isNotEmpty()) icon("Undo").performClick().also { rule.waitForIdle() }
        set(board.topLeft)
        assertFalse(model.now.value.lying)
        icon("Delete all points").performClick()

        set(board.topLeft)
        set(board.topRight)
        button("Next").performClick()
        rule.waitForIdle()
        button("Delete").performScrollTo().performClick()
        settle()
        rule.shot("measure-delete")
        button("Cancel").performClick()
        assertEquals(Step.RESULT, model.now.value.step)
        button("Delete").performClick()
        rule.onAllNodes(hasText("Delete")).let { it[it.fetchSemanticsNodes().size - 1].performClick() }
        rule.waitForIdle()
        assertEquals(Step.POINTS, model.now.value.step)
        assertTrue(points.spots.isEmpty())

        set(board.topLeft)
        set(board.topRight)
        button("Next").performClick()
        fun back() = rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }.also { rule.waitForIdle() }
        back()
        assertEquals("Back from the drawing loses nothing", Step.POINTS to 2, model.now.value.step to points.spots.size)
        back()
        assertEquals(Step.KNOWN to 2, model.now.value.step to points.spots.size)
        back()
        button("Leave this photo?").assertExists()
        button("Cancel").performClick()
        assertNotNull(model.photo.value)
        back()
        button("Leave").performClick()
        rule.waitForIdle()
        assertEquals(Step.PHOTO, model.now.value.step)
        rule.until { photos.isEmpty() }
        assertEquals("still in the tool", 0, backs)

        // While the print screen lies over the tool, Back is its own.
        rule.runOnIdle { model.take(photo()) }
        loaded()
        covered = true
        rule.waitForIdle()
        assertFalse(rule.runOnUiThread<Boolean> { rule.activity.onBackPressedDispatcher.hasEnabledCallbacks() })
    }

    private fun goBack() = rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }.also { rule.waitForIdle() }

    /** A line from the board's one corner to the next, and its drawing, ready to be saved. */
    private fun drawn() {
        ready()
        set(board.topLeft)
        set(board.topRight)
        button("Next").performClick()
        untilSheet { true }
    }

    private fun saveOnThePhone() {
        button("Save").performClick()
        button("On the phone or Drive").performClick()
        rule.waitForIdle()
    }

    private fun untilSaved() = rule.until { rule.onAllNodes(hasText("Save") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun whileTheFileIsSavedNothingChangesAndBackAsks() {
        val phone = Robolectric.setupContentProvider(SlowPhone::class.java, "phone")
        drawn()
        saveOnThePhone()
        for (name in listOf("Turn", "Delete", "Save")) button(name).assertIsNotEnabled()
        for (name in listOf("Unit: Centimetres", "Size: Original", "Type: PDF", "Print", "Share")) icon(name).assertIsNotEnabled()
        goBack()
        button("Go back now?").assertExists()
        rule.shot("measure-saving")
        button("Cancel").performClick()
        assertEquals("it goes on", Step.RESULT, model.now.value.step)
        icon("Back").performClick()
        button("Go back now?").assertExists()
        phone.go.release()
        untilSaved()
        assertTrue(phone.file.length() > 0)
        button("Go back now?").assertDoesNotExist()
        button("Turn").assertIsEnabled()

        saveOnThePhone()
        button("Go back now?").assertDoesNotExist()
        goBack()
        button("Go back").performClick()
        rule.waitForIdle()
        assertEquals(Step.POINTS to 2, model.now.value.step to points.spots.size)
        phone.go.release()
        goBack()
        assertEquals("the points are there to be measured with another frame", Step.KNOWN, model.now.value.step)
    }

    @Test
    fun onlyPointsThatAreNotSavedAreAskedAbout() {
        val phone = Robolectric.setupContentProvider(SlowPhone::class.java, "phone")
        phone.go.release()
        drawn()
        saveOnThePhone()
        untilSaved()
        goBack()
        set(board.bottomRight)
        goBack()
        goBack()
        button("Leave this photo?").assertExists()
        button("Cancel").performClick()
        button("Next").performClick()
        // The first tap only ends the line.
        icon("Undo").performClick()
        icon("Undo").performClick()
        assertEquals(2, points.spots.size)
        goBack()
        button("Swap").performClick()
        goBack()
        button("Leave this photo?").assertExists()
        button("Cancel").performClick()
        button("Swap").performClick()
        goBack()
        assertEquals("these are saved", Step.PHOTO, model.now.value.step)
        assertEquals(0, backs)
    }

    @Test
    fun aPointThatIsNoLongerOnTheSurfaceIsNotLeftOutInSilence() {
        ready()
        set(Offset(800f, 60f))
        set(board.bottomRight)
        set(board.bottomLeft)
        assertNotNull(model.drawing())
        // A frame that leans far away: its horizon is under the first point.
        rule.runOnIdle { model.setCorners(Corners(Offset(700f, 800f), Offset(900f, 800f), Offset(1300f, 1200f), Offset(300f, 1200f))) }
        assertNull(model.drawing())
        button("A point isn't on the flat surface any more. Go back and check the frame.").assertExists()
        button("Next").performClick()
        button("These points can't be measured. Go back and check the frame.").assertExists()
        button("Save").assertIsNotEnabled()
    }

    @Test
    fun aDragPushesThePointerUnderAMagnifier() {
        ready()
        aim(board.topLeft)
        plus.performClick()
        rule.waitForIdle()
        val far = onScreen(board.bottomRight) - onScreen(board.topLeft)
        val at = onScreen(Offset(300f, 1300f))
        // The finger is elsewhere; the pointer goes as far as it does.
        picture.performTouchInput { down(at); moveTo(at + far / 2f); moveTo(at + far) }
        rule.waitForIdle()
        rule.shot("measure-lens")
        picture.performTouchInput { up() }
        plus.performClick()
        rule.waitForIdle()
        assertEquals(0f, (points.spots.last().at - board.bottomRight).getDistance(), 6f)
    }

    @Test
    fun aGivenPhotoGoesBackToWhereItCameFromAndAChosenOneToTheStart() {
        start()
        rule.runOnIdle { model.open(listOf(Uri.fromFile(photo()))) }
        loaded()
        icon("Back").performClick()
        assertEquals(1, backs)
        rule.runOnIdle { model.open(Uri.fromFile(photo()), given = false) }
        loaded()
        icon("Back").performClick()
        rule.waitForIdle()
        assertEquals(1, backs)
        button("Take a photo").assertExists()
        // Taps that come a moment after closing.
        rule.runOnIdle { model.go(Step.POINTS); model.deleteDrawing(); model.deleteAll(); model.undo() }
        assertEquals(Step.PHOTO, model.now.value.step)
    }

    @Test
    fun theDrawingOfADocumentIsKeptBesideItAndNeverInItsPlace() {
        val library = Library.of(app)
        val folder = runBlocking { library.addFolder("Kitchen") }
        val doc = runBlocking { library.add(photo(), "Table", folder.id) }
        start()
        rule.runOnIdle { model.setAsPicture(true); model.open(listOf(library.uriOf(doc))) }
        loaded()
        rule.runOnIdle { model.setCorners(sheet); model.go(Step.POINTS) }
        rule.waitForIdle()
        set(board.topLeft)
        set(board.topRight)
        button("Next").performClick()
        button("Save").performClick()
        assertTrue(rule.onAllNodes(hasText("Replace", substring = true)).fetchSemanticsNodes().isEmpty())
        button("In My files").performClick()
        rule.until { shown.isNotEmpty() }
        assertEquals(folder.id, library.tree[shown.single()]!!.folder)
        val again = MeasureModel(app, saved)
        assertEquals("known after Android closed the app", library.uriOf(doc), again.now.value.from)
    }

    @Test
    fun nothingOfAPrivateDocumentIsKept() {
        val library = Library.of(app)
        val doc = runBlocking { library.add(photo(), "Secret").let { d -> library.update(d.id) { it.copy(lock = ItemLock("made-up", false)) }!! } }
        assertTrue(library.isPrivate(listOf(library.uriOf(doc))))
        ready()
        rule.runOnIdle { model.open(listOf(library.uriOf(doc))) }
        rule.until { model.now.value.given }
        loaded()
        rule.runOnIdle { model.setCorners(sheet) }
        val again = MeasureModel(app, saved)
        assertEquals(Step.PHOTO, again.now.value.step)
        assertTrue(photos.isEmpty())
    }

    @Test
    fun aFreshStartOfTheAppLeavesNoOldPhoto() {
        ready()
        assertEquals(1, photos.size)
        MeasureModel.clearOld(app, here = 7)
        assertFalse(File(app.cacheDir, "measure").exists())
    }

    @Test
    fun aPhotoGoesOnlyWhenNoOtherWindowCanWantIt() {
        fun clears(vararg windows: Pair<Int, Int>) = MeasureModel.nobodyWaits(windows.map { (id, screens) -> MeasureModel.Companion.Window(id, screens) }, here = 7)
        assertTrue(clears(7 to 1))
        assertTrue("not in Recents", clears())
        assertFalse("something was shared to PrintJet while a measurement waits", clears(7 to 1, 5 to 1))
        assertFalse("closed by Android, but still in Recents", clears(7 to 1, -1 to 0))
        assertFalse("two screens in one window", clears(7 to 2))
    }

    @Test
    fun aMeasurementWithoutItsPhotoSaysSo() {
        ready()
        set(board.topLeft)
        File(app.cacheDir, "measure").deleteRecursively()
        val again = MeasureModel(app, saved)
        assertEquals(Step.PHOTO, again.now.value.step)
        assertEquals("This photo is gone. Take it again.", again.message.value)
        assertNull("said once", MeasureModel(app, saved).message.value)
    }

    @Test
    fun twoWindowsMeasureInTheirOwnPhotos() {
        ready()
        val other = MeasureModel(app, SavedStateHandle())
        rule.runOnIdle { other.take(photo()) }
        rule.until { other.photo.value != null && !other.busy.value }
        assertEquals(2, photos.size)
        rule.runOnIdle { other.close() }
        rule.until { photos.size == 1 }
        val again = MeasureModel(app, saved)
        rule.until { again.photo.value != null }
        assertEquals(model.now.value, again.now.value)
    }

    /** Where the photo is, with everything that a longer sentence below it could move. */
    private fun place() = picture.fetchSemanticsNode().boundsInRoot

    private fun nothingMovesThePhoto() {
        start()
        rule.runOnIdle { model.take(photo()) }
        loaded()
        rule.runOnIdle { model.setCorners(sheet) }
        rule.waitForIdle()
        val known = place()
        val note = "The frame has another shape than the sheet. Check its corners and the size."
        rule.onNodeWithText(note).assertDoesNotExist()
        val zoom = minOf(known.width - 32, known.height - 32) / 1600f
        val corner = Offset(known.width / 2 + (sheet.bottomRight.x - 800) * zoom, known.height / 2 + (sheet.bottomRight.y - 800) * zoom)
        var seen = 0
        picture.performTouchInput { down(corner) }
        for (step in 1..24) {
            picture.performTouchInput { moveTo(corner + Offset(1.5f * step, 0.6f * step)) }
            rule.waitForIdle()
            seen += rule.onAllNodes(hasText(note)).fetchSemanticsNodes().size
            assertEquals("step $step", known, place())
        }
        assertTrue("the limit was passed: $seen", seen in 1..23)
        picture.performTouchInput { up() }
        rule.runOnIdle { model.setCorners(sheet); model.go(Step.POINTS) }
        rule.waitForIdle()

        val points = place()
        for (p in listOf(board.topLeft, board.topRight, board.bottomRight)) {
            set(p)
            assertEquals(points, place())
        }
        aim(board.center)
        button("Set the next point with +. The first point closes the shape.").assertExists()
        assertEquals(points, place())
        aim(board.topLeft)
        button("Tap + to close the shape.").assertExists()
        assertEquals(points, place())
        aim(board.bottomRight)
        button("Aim at the next point, or tap + here to end the line.").assertExists()
        assertEquals(points, place())
    }

    @Test
    fun aSentenceNeverMovesThePhoto() = nothingMovesThePhoto()

    @Test
    @Config(qualifiers = "w411dp-h659dp-mdpi", fontScale = 2f)
    fun aSentenceNeverMovesThePhotoOnACoverScreenWithLargeText() = nothingMovesThePhoto()

    @Test
    @Config(qualifiers = "w360dp-h640dp-mdpi", fontScale = 2f)
    fun aSentenceNeverMovesThePhotoOnASmallPhoneWithLargeText() = nothingMovesThePhoto()

    /** A sheet that is cut off by the photo's edge would be measured as a whole one, and everything else with it. */
    @Test
    fun onlyASheetThatIsWhollyInThePhotoIsFound() {
        start()
        fun take(vararg at: Float): Bitmap = MadeUpPhotos.lit(MadeUpPhotos.onTable(MadeUpPhotos.page(), 1000, 1333, at)).also { photo ->
            rule.runOnIdle { model.take(MadeUpPhotos.jpeg(photo, File.createTempFile("sheet", ".jpg", app.cacheDir))) }
            loaded()
        }
        take(190f, 120f, 900f, 230f, 780f, 1240f, 80f, 1090f)
        rule.shot("measure-found-sheet")
        assertTrue(model.now.value.set)
        assertEquals(0f, (model.now.value.corners!!.bottomRight - Offset(780f, 1240f)).getDistance(), 15f)
        button("Next").assertIsEnabled()

        val cut = take(120f, 130f, 880f, 130f, 880f, 1500f, 120f, 1500f)
        assertNotNull("the scanner takes it, too", PaperFinder.find(cut))
        assertFalse(model.now.value.set)
        button("Next").assertIsNotEnabled()
    }

    /** The photo's own note about its lens settles which side is the long one. */
    @Test
    fun aWideLensDoesNotSwapTheSides() {
        val lens = 13 / 43.27 * kotlin.math.sqrt(2.0)
        val wide = PinholeCamera(50.0, 0.0, 0.6, Place(0.15, 0.1), Size(1600f, 1600f), lens)
        val across = wide.see(0.0, 0.0, 0.297, 0.210)
        val file = File.createTempFile("wide", ".jpg", app.cacheDir)
        wide.photo(listOf(across to Color.WHITE)).let { b -> file.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 95, it) }; b.recycle() }
        ExifInterface(file.path).apply { setAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, "13"); saveAttributes() }
        start()
        rule.runOnIdle { model.take(file) }
        loaded()
        rule.runOnIdle { model.setCorners(across) }
        button("Upper edge 29,7 cm, side 21 cm").assertExists()
    }

    @Test
    fun theTipNamesTheLimitWhereClosingWouldPassIt() {
        ready()
        // A sheet that is taken for one 30 m long: the board is 200 m around then.
        rule.runOnIdle { model.choose(Known.own(21.0, 29.7)) }
        set(board.topLeft)
        set(board.bottomLeft)
        button("Aim at the next point, or tap + here to end the line.").assertExists()
        aim(board.topLeft)
        button("Set one more point before you close the shape.").assertExists()
        set(board.bottomLeft.toward(board.bottomRight, 0.3f))
        set(board.topLeft.toward(board.topRight, 0.3f).toward(board.bottomLeft, 0.2f))
        aim(board.topLeft)
        plus.assertIsNotEnabled()
        button("All lines together can be 100 m long at most.").assertExists()
    }

    private fun wholeWay(name: String) {
        ready()
        val height = picture.fetchSemanticsNode().size.height
        rule.shot("measure-$name-points-0")
        set(board.topLeft)
        set(board.topRight)
        aim(board.bottomRight)
        rule.shot("measure-$name-points")
        rule.runOnIdle { model.go(Step.KNOWN) }
        rule.shot("measure-$name-known")
        val frame = rule.onNode(hasContentDescription("Photo with a frame", substring = true)).fetchSemanticsNode().size
        assertTrue("$name: $height and $frame", height >= 220 && frame.height >= 220 && frame.width >= 320)
        rule.runOnIdle { model.go(Step.RESULT) }
        settle()
        rule.shot("measure-$name-result")
        button("Save").assertIsEnabled()
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-land-mdpi")
    fun aPhoneOnItsSide() = wholeWay("side")

    @Test
    @Config(qualifiers = "w932dp-h704dp-land-mdpi")
    fun anUnfoldedFoldAcross() = wholeWay("fold-across")

    @Test
    @Config(qualifiers = "w704dp-h932dp-mdpi")
    fun anUnfoldedFold() = wholeWay("fold")

    @Test
    fun whatIsNoPictureIsSaidAndTheOldPhotoStays() {
        start()
        val text = File(app.cacheDir, "notes.txt").apply { writeText("no picture") }
        rule.runOnIdle { model.open(listOf(Uri.fromFile(text))) }
        rule.until { model.message.value != null }
        rule.waitForIdle()
        button("This picture can't be read.").assertExists()
        assertNull(model.photo.value)
        rule.runOnIdle { model.take(photo()) }
        loaded()
        rule.runOnIdle { model.setCorners(sheet); model.open(listOf(Uri.fromFile(text))) }
        rule.until { model.message.value != null }
        assertEquals(sheet, model.now.value.corners)
        assertNotNull(model.photo.value)
    }

    @Test
    fun theKnownThingIsRememberedAndItsSidesCanBeSwapped() {
        start()
        rule.runOnIdle { model.take(photo()) }
        loaded()
        button("Bank card").performScrollTo().performClick()
        button("Upper edge 5,4 cm, side 8,56 cm").assertExists()
        rule.runOnIdle { model.choose(Known.own(0.08, 0.125)) }
        button("Upper edge 8 cm, side 12,5 cm").assertExists()
        button("Swap").performClick()
        button("Upper edge 12,5 cm, side 8 cm").assertExists()
        rule.runOnIdle { model.setCorners(sheet.copy(topRight = sheet.topRight + Offset(400f, 0f), bottomRight = sheet.bottomRight + Offset(400f, 0f))) }
        button("The frame has another shape than the thing. Check its corners and the size.").assertExists()
        val next = MeasureModel(app, SavedStateHandle()).known.value
        assertEquals(Known.Kind.OWN, next.kind)
        assertEquals(0.125, next.long, 1e-6)
    }

    @Test
    fun itCarriesOnAfterAndroidClosedTheApp() {
        ready()
        set(board.topLeft)
        set(board.topRight)
        val before = model.now.value
        val again = MeasureModel(app, saved)
        rule.until { again.photo.value != null }
        assertEquals(before, again.now.value)
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-mdpi", fontScale = 2f)
    fun itFitsASmallPhoneWithLargeText() {
        start()
        rule.shot("measure-small-start")
        rule.runOnIdle { model.take(photo()) }
        loaded()
        rule.runOnIdle { model.setCorners(sheet) }
        rule.shot("measure-small-known")
        button("Next").performClick()
        rule.waitForIdle()
        set(board.topLeft)
        set(board.topRight)
        aim(board.bottomRight)
        rule.shot("measure-small-points")
        button("Next").performClick()
        rule.waitForIdle()
        settle()
        rule.shot("measure-small-result")
        button("Save").assertIsEnabled()
    }
}
