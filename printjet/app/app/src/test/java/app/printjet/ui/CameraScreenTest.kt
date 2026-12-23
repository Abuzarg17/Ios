package app.printjet.ui

import android.Manifest
import android.app.Application
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaActionSound
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.height
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import app.printjet.AppModel
import app.printjet.MadeUpPhotos
import app.printjet.ai.AskModel
import app.printjet.ai.FakeClaude
import app.printjet.camera.CameraChoice
import app.printjet.camera.CameraHabits
import app.printjet.camera.CameraMode
import app.printjet.camera.CameraModel
import app.printjet.camera.Flash
import app.printjet.camera.StandInCamera
import app.printjet.count.CountKind
import app.printjet.count.CountModel
import app.printjet.docscan.DocScanModel
import app.printjet.files.Library
import app.printjet.idcard.IdCardModel
import app.printjet.idcard.IdType
import app.printjet.idcard.MadeUpCards
import app.printjet.math.MathModel
import app.printjet.measure.MeasureModel
import app.printjet.pages.PagesModel
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.sign.Making
import app.printjet.sign.SignatureModel
import app.printjet.text.TextModel
import app.printjet.translate.TranslateModel
import app.printjet.until
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import java.io.File
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.CompletableDeferred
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowMediaActionSound

/** PrintJet's own camera with every tool that takes photos, and a stand-in for the phone's. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h880dp-xhdpi")
class CameraScreenTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    @get:Rule
    val ai = FakeClaude.Rule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val table = Bitmap.createBitmap(600, 800, Bitmap.Config.ARGB_8888).apply { eraseColor(0xff5a4632.toInt()) }
    private val page = MadeUpPhotos.lit(MadeUpPhotos.onTable(MadeUpPhotos.page(), 600, 800, floatArrayOf(84f, 72f, 520f, 98f, 498f, 724f, 58f, 704f)), noise = 12)
    private val moved = MadeUpPhotos.lit(MadeUpPhotos.onTable(MadeUpPhotos.page(), 600, 800, floatArrayOf(134f, 122f, 560f, 138f, 558f, 754f, 118f, 754f)), noise = 12)
    private val small = MadeUpPhotos.lit(MadeUpPhotos.onTable(MadeUpPhotos.page(), 600, 800, floatArrayOf(200f, 200f, 420f, 205f, 415f, 510f, 195f, 505f)), noise = 12)

    /** A bank card where the frame is: 40 of 411 dp at the sides, in the middle. */
    private fun card(back: Boolean = false, by: Float = 0f) = MadeUpPhotos.lit(
        MadeUpPhotos.onTable(MadeUpCards.card(back), 600, 800, floatArrayOf(72f + by, 246f + by, 528f + by, 246f + by, 528f + by, 530f + by, 72f + by, 530f + by)), noise = 12
    )

    private val camera = StandInCamera(table)
    private lateinit var tools: Tools
    private val own by lazy { ViewModelProvider(rule.activity)[CameraModel::class.java] }
    private inline fun <reified T : androidx.lifecycle.ViewModel> model() = ViewModelProvider(rule.activity)[T::class.java]

    @Before
    fun ownCamera() {
        CameraChoice.choose(app, CameraChoice.OWN)
        CameraHabits(app).auto = false
        shadowOf(app.packageManager).setSystemFeature(android.content.pm.PackageManager.FEATURE_CAMERA_ANY, true)
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        cameraClock = { rule.mainClock.currentTime }
    }

    @After
    fun clockBack() {
        cameraClock = { android.os.SystemClock.elapsedRealtime() }
    }

    private fun show(auto: Boolean = false, scale: Float = 1f, first: Tool? = null) {
        CameraHabits(app).auto = auto
        val model = AppModel(app)
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                PrintJetTheme(darkTheme = false) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        AdaptiveBox { ProvideWindowLayout(it) {
                            tools = rememberTools()
                            val host = rememberHost(tools, model) { _, _ -> }
                            Box { ToolScreens(tools, model, host, camera) {} }
                        } }
                    }
                }
            }
        }
        own.room = { Long.MAX_VALUE }
        first?.let { open(it) }
    }

    private fun open(tool: Tool, shortcut: Shortcut? = null) {
        rule.runOnIdle { tools.open(tool, shortcut = shortcut) }
        rule.waitForIdle()
    }
    private fun button(name: String) = rule.onNodeWithContentDescription(name)
    private fun tap(text: String) = rule.onNodeWithText(text).performClick()
    private fun back() = rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
    private fun isThere(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    /** Lets the camera's clock run. */
    private fun pass(ms: Long) = repeat((ms / 100).toInt()) { rule.mainClock.advanceTimeBy(100); rule.waitForIdle() }

    private fun shoot() {
        val n = camera.taken
        button("Take the photo").performClick()
        rule.until { camera.taken > n && !own.taking && !own.finishing }
    }

    // ---- Auto and Manual ----

    @Test
    fun autoTakesOnePhotoOfAPageAndWaitsForTheNext() {
        show(auto = true, first = Tool.DOC_SCAN)
        pass(600)
        assertEquals("nothing there", 0, camera.taken)
        assertTrue(isThere("Looking for the edges…"))
        camera.show(small)
        pass(1000)
        assertTrue(isThere("Go closer."))
        rule.shot("camera-auto-closer")
        camera.show(page)
        pass(1900)
        assertTrue(isThere("Hold still."))
        assertEquals("it counts", 0, camera.taken)
        rule.shot("camera-auto-counts")
        pass(2500)
        rule.until { own.shots.size == 1 && !own.taking }
        pass(6000)
        assertEquals("the same page stays: no second photo", 1, camera.taken)
        assertTrue(isThere("Taken. Ready for the next one."))
        button("Done, 1 photo").assertIsDisplayed()
        rule.shot("camera-auto-taken")
        camera.show(table)
        pass(900)
        camera.show(moved)
        pass(4500)
        rule.until { own.shots.size == 2 && !own.taking }
        button("Done, 2 photos").performClick()
        val doc = model<DocScanModel>()
        rule.until { doc.pages.pages.value.size == 2 && doc.busy.value == null }
        assertNull("both have their edges: Crop doesn't open", doc.crop)
        assertTrue(doc.pages.pages.value.all { it.corners != null })
        assertNull(own.ask)
    }

    @Test
    fun afterFiveSecondsWithoutEdgesManualIsOffered() {
        show(auto = true, first = Tool.DOC_SCAN)
        pass(5600)
        assertTrue(isThere("No edges found. Manual takes the photo without them."))
        rule.shot("camera-not-found")
        tap("Auto")
        rule.onNodeWithText("Manual").assertIsDisplayed()
        assertFalse("and is remembered", CameraHabits(app).auto)
        assertFalse(camera.looks)
    }

    /** When it moved with every hint, the camera began anew each time, and a photo that was being taken was lost. */
    @Test
    @Config(qualifiers = "w360dp-h720dp-xhdpi")
    fun thePictureStaysWhereItIsWhateverTheHintSays() {
        show(auto = true, first = Tool.DOC_SCAN)
        fun picture() = rule.onNodeWithContentDescription("The live picture").getBoundsInRoot()
        fun hint(text: String): DpRect {
            val there = rule.onNodeWithText(text).assertIsDisplayed().getBoundsInRoot()
            val p = picture()
            assertTrue("$there at the top of $p", there.left >= p.left && there.right <= p.right && there.top >= p.top && there.bottom < p.top + p.height / 4)
            return there
        }
        val first = picture()
        val short = hint("Looking for the edges…")
        pass(5600)
        val long = hint("No edges found. Manual takes the photo without them.")
        assertTrue("two lines", long.height > short.height * 1.4f)
        assertEquals(first, picture())
        tap("Auto")
        camera.fails = true
        button("Take the photo").performClick()
        rule.until { isThere("The photo couldn't be taken. Try again.") }
        hint("The photo couldn't be taken. Try again.")
        assertEquals(first, picture())
    }

    @Test
    fun noPhotoIsTakenBehindTheListOfQualities() {
        show(auto = true, first = Tool.DOC_SCAN)
        camera.show(page)
        pass(1900)
        button("Picture quality").performClick()
        pass(5000)
        assertEquals(0, camera.taken)
        assertFalse(camera.looks)
        tap("Low")
        pass(4500)
        rule.until { own.shots.size == 1 && !own.taking }
    }

    @Test
    fun noPhotoIsTakenWhileSomethingElseIsPartlyInFront() {
        show(auto = true, first = Tool.DOC_SCAN)
        camera.show(page)
        pass(1900)
        rule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        pass(5000)
        assertEquals(0, camera.taken)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        pass(4500)
        rule.until { own.shots.size == 1 && !own.taking }
    }

    @Test
    fun manualTakesNothingByItself() {
        show(first = Tool.DOC_SCAN)
        camera.show(page)
        pass(6000)
        assertEquals(0, camera.taken)
        assertFalse("it doesn't even look", camera.looks)
        shoot()
        assertEquals(1, own.shots.size)
        // The volume keys do the same.
        rule.runOnIdle { KeyShortcuts.photo!!.invoke() }
        rule.until { own.shots.size == 2 }
    }

    // ---- its controls ----

    @Test
    fun flashGridZoomAndQuality() {
        show(first = Tool.DOC_SCAN)
        assertEquals(Flash.AUTO, camera.flash)
        button("Flash: automatic").performClick()
        button("Light on").performClick()
        button("Flash off").assertIsDisplayed()
        assertEquals(Flash.OFF, camera.flash)
        assertEquals(Flash.OFF, CameraHabits(app).flash)
        button("Grid").performClick()
        assertTrue(CameraHabits(app).grid)
        rule.shot("camera-grid")
        button("Zoom").performClick()
        rule.runOnIdle { assertEquals(2f, camera.zoom) }
        rule.onNodeWithText("2x").assertExists()
        button("Zoom").performClick()
        rule.runOnIdle { assertEquals(1f, camera.zoom) }
        button("The live picture").performTouchInput { pinch(center - Offset(40f, 0f), center - Offset(300f, 0f), center + Offset(40f, 0f), center + Offset(300f, 0f)) }
        rule.runOnIdle { assertEquals("never more than 2.5x", 2.5f, camera.zoom) }
        button("Picture quality").performClick()
        tap("Low")
        rule.onNodeWithText("Low").assertExists()
        // Another mode begins at 1x, and without the zoom's picture of before.
        tap("ID card")
        rule.runOnIdle { assertEquals(1f, camera.zoom) }
        rule.onNodeWithContentDescription("Picture quality").assertDoesNotExist()
    }

    @Test
    fun withoutFlashThereIsNoButtonForIt() {
        camera.hasFlash = false
        show(first = Tool.DOC_SCAN)
        rule.onNodeWithContentDescription("Flash: automatic").assertDoesNotExist()
        button("Grid").assertIsDisplayed()
    }

    // ---- leaving, and other modes ----

    @Test
    fun leavingAsksOnlyWhenThereArePhotos() {
        show(first = Tool.DOC_SCAN)
        back()
        rule.runOnIdle { assertNull("an empty scan closes with its camera", tools.current) }
        open(Tool.DOC_SCAN)
        shoot()
        button("Close the camera").performClick()
        rule.onNodeWithText("The photo you took is deleted.").assertIsDisplayed()
        rule.shot("camera-leave")
        tap("Stay")
        assertEquals(1, own.shots.size)
        back()
        tap("Close")
        rule.runOnIdle { assertNull(tools.current); assertNull(own.ask) }
        assertTrue(model<DocScanModel>().pages.pages.value.isEmpty())
    }

    @Test
    fun anotherModeGoesToItsToolAndAsksWhenThereArePhotos() {
        show(first = Tool.DOC_SCAN)
        rule.onNodeWithText("Documents").assertIsSelected()
        tap("Passport")
        rule.runOnIdle {
            assertEquals(Tool.ID_CARD to CameraMode.PASSPORT, tools.current to own.ask?.mode)
            assertEquals(IdType.PASSPORT, model<IdCardModel>().state.value.type)
        }
        shoot()
        rule.onNodeWithText("Area").performScrollTo().performClick()
        rule.onNodeWithText("Change to Area?").assertIsDisplayed()
        tap("Stay")
        rule.runOnIdle { assertEquals(CameraMode.PASSPORT, own.ask?.mode) }
        rule.onNodeWithText("Area").performScrollTo().performClick()
        tap("Change")
        rule.runOnIdle { assertEquals(Tool.MEASURE to CameraMode.AREA, tools.current to own.ask?.mode) }
        assertTrue(own.shots.isEmpty())
        // QR has a screen of its own, with the same strip.
        rule.onNodeWithText("QR code").performScrollTo().performClick()
        rule.runOnIdle { assertEquals(Tool.QR to null, tools.current to own.ask) }
        rule.onNodeWithText("Documents").performScrollTo().performClick()
        rule.runOnIdle { assertEquals(Tool.DOC_SCAN to CameraMode.DOCUMENTS, tools.current to own.ask?.mode) }
    }

    @Test
    fun fromWithinAToolThereIsNoStrip() {
        show(first = Tool.MEASURE)
        rule.onNodeWithText("Documents").assertExists()
        button("Close the camera").performClick()
        rule.runOnIdle { assertEquals("its own screen is there", Tool.MEASURE, tools.current) }
        tap("Take a photo")
        button("Take the photo").assertIsDisplayed()
        rule.onNodeWithText("Documents").assertDoesNotExist()
        back()
        rule.runOnIdle { assertEquals(Tool.MEASURE to null, tools.current to own.ask) }
    }

    @Test
    fun whatAWidgetAsksForDoesntCostThePhotos() {
        show(first = Tool.DOC_SCAN)
        shoot()
        rule.runOnIdle { tools.makeRoom(); tools.open(Tool.ZIP) }
        rule.onNodeWithContentDescription("Take the photo").assertDoesNotExist()
        assertFalse(camera.isOpen)
        rule.runOnIdle { tools.close() }
        button("Done, 1 photo").assertIsDisplayed()
    }

    // ---- problems ----

    @Test
    fun withoutPermissionItAsksThenExplains() {
        shadowOf(app).denyPermissions(Manifest.permission.CAMERA)
        show(first = Tool.DOC_SCAN)
        rule.waitForIdle()
        assertEquals("android.content.pm.action.REQUEST_PERMISSIONS", shadowOf(rule.activity).nextStartedActivity.action)
        rule.onNodeWithText("PrintJet may not use the camera").assertIsDisplayed()
        rule.shot("camera-not-allowed")
        rule.runOnIdle { own.message = "That picture can't be read." } // The gallery works without the camera.
        rule.onNodeWithText("That picture can't be read.").assertIsDisplayed()
        assertFalse(camera.isOpen)
        tap("Open settings")
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, shadowOf(rule.activity).nextStartedActivity.action)
    }

    @Test
    fun aCameraThatDidNotOpenCanBeTriedAgain() {
        camera.stuck = true
        show(first = Tool.DOC_SCAN)
        rule.onNodeWithText("The camera can't be used now.").assertIsDisplayed()
        rule.shot("camera-not-opened")
        tap("Try again")
        rule.onNodeWithText("The camera can't be used now.").assertIsDisplayed()
        camera.stuck = false
        tap("Try again")
        rule.onNodeWithText("The camera can't be used now.").assertDoesNotExist()
        rule.onNodeWithText("Try again").assertDoesNotExist()
        shoot()
        assertEquals(1, own.shots.size)
    }

    @Test
    fun thePhoneClicksWithThePhotoUnlessItIsSilent() {
        val audio = app.getSystemService(AudioManager::class.java)
        // The stand-in takes a photo in no time; a real one takes long enough to be heard.
        fun clicks(ringer: Int): Int {
            audio.ringerMode = ringer
            val before = ShadowMediaActionSound.getPlayCount(MediaActionSound.SHUTTER_CLICK)
            val n = camera.taken
            val held = CompletableDeferred<Unit>().also { camera.wait = it }
            button("Take the photo").performClick()
            rule.waitForIdle()
            held.complete(Unit)
            rule.until { camera.taken > n && !own.taking }
            return ShadowMediaActionSound.getPlayCount(MediaActionSound.SHUTTER_CLICK) - before
        }
        show(first = Tool.DOC_SCAN)
        assertEquals(1, clicks(AudioManager.RINGER_MODE_NORMAL))
        assertEquals("on silent", 0, clicks(AudioManager.RINGER_MODE_SILENT))
        assertEquals("vibrating only", 0, clicks(AudioManager.RINGER_MODE_VIBRATE))
        assertEquals("loud again", 1, clicks(AudioManager.RINGER_MODE_NORMAL))
    }

    @Test
    fun aCameraThatFailsSaysSoAndTakesNothing() {
        camera.broken = true
        show(first = Tool.DOC_SCAN)
        rule.onNodeWithText("The camera can't be used now.").assertIsDisplayed()
        button("Take the photo").performClick()
        assertEquals(0, camera.taken)
        camera.broken = false
        rule.waitForIdle()
        camera.fails = true
        button("Take the photo").performClick()
        rule.until { isThere("The photo couldn't be taken. Try again.") }
        camera.fails = false
        shoot()
        assertEquals(1, own.shots.size)
    }

    @Test
    fun aFullPhoneOffersToCleanUp() {
        show(auto = true, first = Tool.DOC_SCAN)
        own.room = { 1000 }
        camera.show(page)
        pass(4500)
        rule.onNodeWithText("The phone is almost full").assertIsDisplayed()
        assertEquals(0, camera.taken)
        rule.shot("camera-full")
        tap("Clean up")
        assertEquals(Settings.ACTION_INTERNAL_STORAGE_SETTINGS, shadowOf(rule.activity).nextStartedActivity.action)
        pass(6000)
        rule.onNodeWithText("The phone is almost full").assertDoesNotExist()
    }

    // ---- ID card ----

    /** [label] is over the picture after [act], and fades by itself. */
    private fun labelled(label: String, act: () -> Unit) {
        rule.mainClock.autoAdvance = false
        act()
        rule.mainClock.advanceTimeBy(800)
        rule.onNodeWithText(label).assertIsDisplayed()
        rule.shot("camera-side-$label")
        rule.mainClock.advanceTimeBy(2500)
        rule.onNodeWithText(label).assertDoesNotExist()
        rule.mainClock.autoAdvance = true
    }

    @Test
    fun bothSidesOfACardWithTheFrameBetween() {
        show(auto = true, first = Tool.ID_CARD)
        val id = model<IdCardModel>()
        labelled("Front") { tap("Both sides") }
        camera.show(card())
        pass(1500)
        rule.shot("camera-id-front")
        pass(3500)
        rule.until { own.ask == null && id.state.value.crop != null && id.busy.value == null }
        val side = id.state.value.pages.single().single()
        assertEquals("the frame begins where the card was seen", 0.12f, side.corners.topLeft.x / side.width, 0.02f)
        assertEquals(0.88f, side.corners.bottomRight.x / side.width, 0.02f)
        rule.onNodeWithText("First side: front").assertIsDisplayed()
        labelled("Back") { tap("Next") }
        rule.runOnIdle { assertEquals("straight to the back", CameraMode.ID_CARD, own.ask?.mode) }
        rule.onNodeWithText("Both sides").assertDoesNotExist()
        pass(6000)
        assertEquals("the front still lies there", 1, camera.taken)
        assertTrue(isThere("Turn the card over."))
        rule.shot("camera-id-back")
        camera.show(table)
        pass(900)
        camera.show(card(back = true, by = 3f))
        pass(5000)
        rule.until { own.ask == null && id.state.value.crop != null && id.busy.value == null }
        rule.onNodeWithText("Second side: back").assertIsDisplayed()
        tap("Continue")
        assertEquals(2, id.state.value.pages.single().size)
    }

    @Test
    fun retakeOpensTheCameraAndTheFrontCanBeEnough() {
        show(first = Tool.ID_CARD)
        val id = model<IdCardModel>()
        tap("Both sides")
        camera.show(card())
        shoot()
        rule.until { id.state.value.crop != null && id.busy.value == null }
        val first = id.state.value.pages.single().single().file
        rule.until { isThere("Retake") }
        labelled("Front") { tap("Retake") }
        // It is the front again: nothing to turn over, and no front to finish with.
        button("Finish with the front only").assertDoesNotExist()
        rule.onNodeWithText("Back").assertDoesNotExist()
        shoot()
        rule.until { id.busy.value == null && id.state.value.pages.single().single().file != first }
        assertEquals(1, id.state.value.pages.single().size)
        tap("Next")
        button("Finish with the front only").performClick()
        rule.runOnIdle { assertNull(own.ask); assertFalse(id.state.value.needsBack) }
        assertEquals(1, id.state.value.pages.single().size)
    }

    @Test
    fun severalCardsWithOneSideBecomeSeveralPages() {
        show(first = Tool.ID_CARD)
        val id = model<IdCardModel>()
        camera.show(card())
        shoot()
        rule.onNodeWithText("Both sides").assertDoesNotExist()
        shoot()
        button("Done, 2 photos").performClick()
        rule.until { id.state.value.pages.size == 2 && id.busy.value == null }
        assertNull(id.state.value.crop)
    }

    // ---- every other door ----

    @Test
    fun scanDocumentTakesAPageAgainInItsPlace() {
        show(first = Tool.DOC_SCAN)
        val doc = model<DocScanModel>()
        camera.show(page)
        shoot(); shoot()
        button("Done, 2 photos").performClick()
        rule.until { doc.pages.pages.value.size == 2 && doc.busy.value == null }
        val (first, second) = doc.pages.pages.value
        rule.runOnIdle { doc.retake(first); tools.scanWithCamera() }
        rule.onNodeWithText("Documents").assertDoesNotExist()
        shoot()
        rule.until { own.ask == null && doc.busy.value == null && doc.pages.pages.value.first().id != first.id }
        assertEquals("in its place", second.id, doc.pages.pages.value[1].id)
        assertEquals(2, doc.pages.pages.value.size)
        // Closed without a photo, the pages stay, and the next ones go to the end.
        rule.runOnIdle { doc.retake(second); tools.scanWithCamera() }
        back()
        rule.runOnIdle { assertEquals(Tool.DOC_SCAN, tools.current); assertFalse(doc.isRetaking) }
        // A photo without paper opens Crop.
        camera.show(table)
        rule.runOnIdle { tools.scanWithCamera() }
        shoot()
        button("Done, 1 photo").performClick()
        rule.until { doc.crop != null }
        assertEquals(3, doc.pages.pages.value.size)
    }

    @Test
    fun measureAndCountOpenWithTheirCamera() {
        show(first = Tool.MEASURE)
        shoot()
        val measure = model<MeasureModel>()
        rule.until { own.ask == null && !measure.busy.value && isThere("Known size") }
        rule.runOnIdle { tools.closeAll(); tools.open(Tool.COUNT) }
        val count = model<CountModel>()
        rule.onNodeWithText("Coins").performScrollTo().performClick()
        assertEquals(CountKind.COINS, count.state.value.kind)
        rule.shot("camera-count")
        shoot()
        rule.until { count.state.value.photo != null }
    }

    @Test
    fun mathBeginsWithTheFrameFromTheCamera() {
        show(first = Tool.MATH)
        val math = model<MathModel>()
        rule.shot("camera-math")
        // The right lower corner is pulled up and to the left.
        button("Frame around the exercise").performTouchInput {
            val w = width.toFloat(); val h = height.toFloat()
            down(Offset(0.9f * w, 0.65f * h)); repeat(20) { moveBy(Offset(-0.01f * w, -0.0025f * h)) }; up()
        }
        shoot()
        rule.until { math.photo.value != null }
        val p = math.photo.value!!
        val f = p.frame.all.map { Offset(it.x / p.picture.width, it.y / p.picture.height) }
        assertEquals(0.1f, f[0].x, 0.01f)
        assertEquals(0.35f, f[0].y, 0.01f)
        assertEquals(0.7f, f[2].x, 0.04f)
        assertEquals(0.6f, f[2].y, 0.03f)
    }

    @Test
    fun aSignatureIsLookedForInThePhoto() {
        show()
        rule.runOnIdle { tools.switchTo(CameraMode.SIGNATURE) }
        rule.runOnIdle { assertEquals(Tool.SIGN to CameraMode.SIGNATURE, tools.current to own.ask?.mode) }
        val sign = model<SignatureModel>()
        // Auto is the setting of the signature's own frame.
        tap("Auto")
        assertFalse(sign.auto)
        camera.show(page)
        shoot()
        rule.until { sign.making != null }
        assertTrue("the user frames it", sign.making is Making.Crop)
    }

    @Test
    fun aReceiptAndPaperForAskAiAreStraightened() {
        show()
        camera.show(page)
        rule.runOnIdle { tools.switchTo(CameraMode.RECEIPT) }
        ai.answers += "{}"
        shoot()
        rule.until { own.ask == null }
        rule.runOnIdle { tools.closeAll(); tools.open(Tool.ASK) }
        assertNull("Ask AI doesn't begin with a photo", own.ask)
        tap("Add a document")
        rule.until { isThere("Scan paper") }
        tap("Scan paper")
        rule.runOnIdle { assertEquals(CameraMode.PAPER, own.ask?.mode) }
        shoot()
        button("Done, 1 photo").performClick()
        rule.until { own.ask == null }
        val ask = model<AskModel>()
        rule.until { ask.attached.value != null }
    }

    @Test
    fun getTextAndTranslateGetStraightenedPaper() {
        show()
        camera.show(page)
        open(Tool.TEXT)
        assertNull("it has more to show first", own.ask)
        tap("Take a photo")
        rule.runOnIdle { assertEquals(CameraMode.PAPER, own.ask?.mode) }
        shoot()
        val text = model<TextModel>()
        rule.until { own.ask == null && text.pages.value.isNotEmpty() }
        rule.runOnIdle { tools.closeAll(); tools.open(Tool.TRANSLATE) }
        rule.onNodeWithText("Take photos of paper").performScrollTo().performClick()
        shoot(); shoot()
        button("Done, 2 photos").performClick()
        val translate = model<TranslateModel>()
        rule.until { own.ask == null && !translate.opening && !isThere("Take photos of paper") }
    }

    @Test
    fun paperBecomesPagesOfAPdf() {
        val pdf = File(app.cacheDir, "made-up.pdf")
        PDDocument().use { d -> d.addPage(PDPage()); d.save(pdf) }
        show()
        camera.show(page)
        rule.runOnIdle { tools.open(Tool.PAGES, listOf(Uri.fromFile(pdf)), Shortcut.ADD_PAGE) }
        val pages = model<PagesModel>()
        rule.until { pages.edit.value?.pages?.size == 1 }
        rule.runOnIdle { assertNull(own.ask) }
        rule.until { isThere("Scan paper") }
        tap("Scan paper")
        shoot(); shoot()
        button("Done, 2 photos").performClick()
        rule.until { pages.edit.value?.pages?.size == 3 }
        assertNull(own.ask)
    }

    @Test
    fun startWithCameraAndTheTilesOpenIt() {
        show()
        // What "Start with: Camera", the camera's widget and the tiles do (MainActivity).
        for ((tool, mode) in listOf(Tool.DOC_SCAN to CameraMode.DOCUMENTS, Tool.ID_CARD to CameraMode.ID_CARD, Tool.COUNT to CameraMode.COUNT)) {
            rule.runOnIdle { tools.makeRoom(); tools.open(tool) }
            rule.runOnIdle { assertEquals(tool.name, mode, own.ask?.mode); tools.closeAll() }
            rule.runOnIdle { assertNull("closed with its tool", own.ask) }
        }
    }

    @Test
    fun privatePhotosAreKnownAsPrivate() {
        show()
        rule.runOnIdle { tools.open(Tool.DOC_SCAN) }
        rule.runOnIdle { assertFalse(own.ask!!.secret); tools.closeAll(); tools.open(Tool.DOC_SCAN, into = Library.SAFE) }
        rule.runOnIdle { assertTrue(own.ask!!.secret) }
    }

    @Test
    fun withGooglesScannerNothingOfThisShows() {
        show()
        CameraChoice.choose(app, CameraChoice.GOOGLE)
        var asked = 0
        model<DocScanModel>().scanner = { _, _, _ -> asked++ }
        model<DocScanModel>().room = { Long.MAX_VALUE }
        open(Tool.DOC_SCAN)
        rule.runOnIdle { assertEquals(1, asked); assertNull(own.ask); tools.closeAll(); tools.open(Tool.MEASURE) }
        tap("Take a photo")
        rule.runOnIdle { assertNull(own.ask) }
        assertNotNull("the phone's camera app", shadowOf(rule.activity).nextStartedActivity)
    }

    // ---- how it looks ----

    private fun allStates(name: String, wide: Float? = null) {
        rule.shot("$name-documents")
        camera.show(page)
        pass(1900)
        rule.shot("$name-counts")
        tap("Auto")
        shoot()
        rule.shot("$name-taken")
        rule.runOnIdle { tools.switchTo(CameraMode.ID_CARD) }
        camera.show(card())
        rule.shot("$name-id")
        rule.runOnIdle { tools.switchTo(CameraMode.PASSPORT) }
        camera.show(MadeUpPhotos.lit(MadeUpPhotos.onTable(MadeUpCards.passport(), 600, 800, floatArrayOf(100f, 118f, 500f, 118f, 500f, 684f, 100f, 684f)), noise = 12))
        rule.shot("$name-passport")
        rule.runOnIdle { tools.switchTo(CameraMode.MATH) }
        rule.shot("$name-math")
        rule.runOnIdle { tools.switchTo(CameraMode.QR) }
        rule.shot("$name-qr")
        for (what in listOf("Take the photo", "Close the camera")) {
            rule.runOnIdle { tools.switchTo(CameraMode.RECEIPT) }
            val b = button(what).getBoundsInRoot()
            assertTrue("$what is on the screen: $b", b.right <= rule.activity.resources.configuration.screenWidthDp.let { androidx.compose.ui.unit.Dp(it + 0.5f) })
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h659dp-night-xhdpi")
    fun onAShortPhone() { show(auto = true, first = Tool.DOC_SCAN); allStates("camera-411x659") }

    @Test
    @Config(qualifiers = "w360dp-h740dp-night-xhdpi")
    fun withLargeText() { show(auto = true, scale = 2f, first = Tool.DOC_SCAN); allStates("camera-360-large") }

    @Test
    @Config(qualifiers = "w704dp-h932dp-night-xhdpi")
    fun unfolded() { show(auto = true, first = Tool.DOC_SCAN); allStates("camera-704x932") }

    @Test
    @Config(qualifiers = "w932dp-h704dp-night-xhdpi")
    fun unfoldedOnItsSide() { show(auto = true, first = Tool.DOC_SCAN); allStates("camera-932x704") }
}
