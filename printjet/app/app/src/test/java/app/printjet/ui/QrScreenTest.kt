package app.printjet.ui

import android.Manifest
import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.height
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import app.printjet.lock.Locks
import app.printjet.lock.Pins
import app.printjet.qr.Code
import app.printjet.qr.CodeCamera
import app.printjet.qr.Codes
import app.printjet.qr.Focus
import app.printjet.qr.QrModel
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.until
import java.io.File
import kotlinx.coroutines.runBlocking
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
import org.robolectric.shadows.ShadowToast

/** Stands in for the phone's camera: shows a picture, and sees the codes it is told to. */
private class StandIn(private val picture: Bitmap? = null) : CodeCamera {
    var shown = false
    var opened = 0
    var frame = IntRect.Zero
    var reading = false
    var torch = false
    var light = true
    var focus: Focus? = null
    lateinit var problem: (String?) -> Unit
    lateinit var see: (Code) -> Unit

    @Composable
    override fun Picture(size: IntSize, frame: IntRect, reading: Boolean, torch: Boolean, focus: Focus?, onLight: (Boolean) -> Unit, onProblem: (String?) -> Unit, onCode: (Code) -> Unit, modifier: Modifier) {
        SideEffect {
            shown = true
            this.frame = frame
            this.reading = reading
            this.torch = torch
            this.focus = focus
            problem = onProblem
            see = onCode
        }
        LaunchedEffect(Unit) { onLight(light) }
        DisposableEffect(Unit) {
            opened++
            onDispose { shown = false }
        }
        val sheet = remember(size) { picture?.let { Codes.on(size.width, size.height, it, sheet = Color.rgb(205, 200, 190)) } ?: return@remember null }
        sheet?.let { Image(it.asImageBitmap(), null, modifier, contentScale = ContentScale.FillBounds) }
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class QrScreenTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val camera = StandIn(Codes.draw("https://example.com/menu", unit = 8))
    private val model get() = ViewModelProvider(rule.activity)[QrModel::class.java]
    private val link = "https://example.com/events/summer-party/tickets?table=7&seats=4&from=poster"

    @Before
    fun aPhoneWithACamera() {
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, true)
    }

    private val covered = mutableStateOf(false)
    private val felt = mutableListOf<HapticFeedbackType>()
    private val haptics = object : HapticFeedback {
        override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) { felt += hapticFeedbackType }
    }

    private fun show(allowed: Boolean = true, dark: Boolean = false, text: Float = 1f, back: () -> Unit = {}) {
        if (allowed) shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        rule.setContent {
            val d = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides Density(d.density, text), LocalHapticFeedback provides haptics) {
                PrintJetTheme(darkTheme = dark) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { BackLayer(covered.value) { QrScreen(model, ToolHost(back, {}), camera) } }
                }
            }
        }
        rule.waitForIdle()
    }

    private fun see(text: String, sure: Boolean = true) {
        rule.runOnIdle { camera.see(Code(text, sure)) }
        rule.waitForIdle()
    }

    private fun button(name: String) = rule.onNodeWithContentDescription(name)
    private fun SemanticsNodeInteraction.tapStart() = performTouchInput { down(androidx.compose.ui.geometry.Offset(60f, 20f)); up() }
    private fun started(): Intent? = shadowOf(rule.activity).nextStartedActivity
    private fun picture(name: String, of: Bitmap) = Uri.fromFile(File(app.cacheDir, name).also { f -> f.outputStream().use { of.compress(Bitmap.CompressFormat.PNG, 100, it) } })

    @Test
    fun theFirstCodeStopsReadingAndDeleteStartsItAgain() {
        show()
        assertTrue(camera.reading)
        rule.onNodeWithText("Hold the code inside the square").assertExists()
        rule.shot("qr-camera")
        see("Table 7")
        rule.shot("qr-card")
        rule.onNodeWithText("Table 7").assertExists()
        assertFalse("reading stops", camera.reading)
        assertTrue("the camera stays open", camera.shown)
        see("Table 8")
        rule.onNodeWithText("Table 8").assertDoesNotExist()
        button("Delete").performClick()
        rule.onNodeWithText("Table 7").assertDoesNotExist()
        assertTrue(camera.reading)
        see("Table 8")
        rule.onNodeWithText("Table 8").assertExists()
        assertEquals("one tick for each", 2, model.hits.value)
        assertEquals("strong enough to be felt", listOf(HapticFeedbackType.LongPress, HapticFeedbackType.LongPress), felt)
    }

    @Test
    fun aBarCodeIsBelievedWhenItIsSeenTwice() {
        show()
        see("5901234123457", sure = false)
        assertNull(model.code.value)
        see("5901234123450", sure = false)
        assertNull("it said something else", model.code.value)
        see("5901234123450", sure = false)
        assertEquals("5901234123450", model.code.value)
    }

    @Test
    fun copyAndShareGiveTheTextAndTheCardStays() {
        val wifi = "WIFI:T:WPA;S:Home;P:secret;;"
        show()
        see(wifi)
        button("Copy").performClick()
        val clip = (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip!!
        assertEquals(wifi, clip.getItemAt(0).text.toString())
        assertNull("from Android 13 on, the phone says it itself", ShadowToast.getTextOfLatestToast())
        button("Share").performClick()
        @Suppress("DEPRECATION")
        val sent = started()!!.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals(listOf(Intent.ACTION_SEND, "text/plain", wifi), listOf(sent.action, sent.type, sent.getStringExtra(Intent.EXTRA_TEXT)))
        rule.onNodeWithText(wifi).assertExists()
    }

    @Test
    fun aLinkOpensOnlyAfterATapAndPutsTheLightOut() {
        show()
        button("Light").assertIsOff().performClick()
        button("Light").assertIsOn()
        assertTrue(camera.torch)
        see("example.com/menu")
        assertNull("nothing opens by itself", started())
        assertTrue(camera.torch)
        rule.onNodeWithText("example.com/menu").tapStart()
        val intent = started()!!
        assertEquals(listOf(Intent.ACTION_VIEW, "https://example.com/menu"), listOf(intent.action, intent.dataString))
        rule.waitForIdle()
        assertFalse(camera.torch)
        rule.onNodeWithText("example.com/menu").assertExists()
    }

    @Test
    fun aCutAddressIsShownWholeBeforeItOpens() {
        show()
        see(link)
        rule.shot("qr-folded")
        val folded = rule.onNodeWithText(link).getBoundsInRoot().height
        rule.onNodeWithText(link).tapStart()
        rule.waitForIdle()
        assertNull(started())
        assertTrue(rule.onNodeWithText(link).getBoundsInRoot().height > folded)
        rule.shot("qr-open")
        rule.onNodeWithText(link).tapStart()
        assertEquals(link, started()!!.dataString)
        button("Show one line").performClick()
        assertEquals(folded, rule.onNodeWithText(link).getBoundsInRoot().height)
        button("Show all").performClick()
        assertTrue(rule.onNodeWithText(link).getBoundsInRoot().height > folded)
    }

    @Test
    fun aLongTextLeavesTheButtonsInReach() {
        val card = "BEGIN:VCARD\n" + (1..60).joinToString("\n") { "NOTE:Line $it of a long made-up card" } + "\nEND:VCARD"
        show(dark = true)
        see(card)
        button("Show all").performClick()
        rule.shot("qr-long-dark")
        button("Delete").performClick()
        assertNull(model.code.value)
    }

    @Test
    fun noAppForALinkIsSaid() {
        show()
        shadowOf(app).checkActivities(true)
        see("rtsp://example.com/live")
        rule.onNodeWithText("rtsp://example.com/live").tapStart()
        rule.onNodeWithText("No app on this phone opens this address.").assertExists()
        rule.shot("qr-no-app")
    }

    @Test
    fun withoutPermissionItAsksThenExplains() {
        show(allowed = false)
        val asked = started()!!
        assertEquals("android.content.pm.action.REQUEST_PERMISSIONS", asked.action)
        answer(asked, false)
        rule.waitForIdle()
        rule.onNodeWithText("PrintJet may not use the camera").assertExists()
        assertFalse(camera.shown)
        rule.shot("qr-no-permission")
        rule.onNodeWithText("Choose a picture").assertExists()
        rule.onNodeWithText("Allow the camera").assertExists()
        rule.onNodeWithText("Open settings").performClick()
        val settings = started()!!
        assertEquals(listOf(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${app.packageName}"), listOf(settings.action, settings.dataString))
        // Allowed there, and back.
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        rule.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED).moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        rule.waitForIdle()
        assertTrue(camera.reading)
    }

    private fun answer(asked: Intent, yes: Boolean) {
        if (yes) shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        shadowOf(rule.activity).receiveResult(asked, 0, Intent()
            .putExtra("android.content.pm.extra.REQUEST_PERMISSIONS_NAMES", arrayOf(Manifest.permission.CAMERA))
            .putExtra("android.content.pm.extra.REQUEST_PERMISSIONS_RESULTS", intArrayOf(if (yes) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED)))
        rule.waitForIdle()
    }

    private fun awayAndBack() {
        rule.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED).moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        rule.waitForIdle()
    }

    @Test
    fun onlyThisTimeIsAskedAgain() {
        show(allowed = false)
        answer(started()!!, true)
        assertTrue(camera.reading)
        shadowOf(app).denyPermissions(Manifest.permission.CAMERA)
        awayAndBack()
        assertEquals("android.content.pm.action.REQUEST_PERMISSIONS", started()?.action)
    }

    @Test
    fun aRefusalThatIsNotFinalCanBeTakenBack() {
        shadowOf(app.packageManager).setShouldShowRequestPermissionRationale(Manifest.permission.CAMERA, true)
        show(allowed = false)
        answer(started()!!, false)
        rule.onNodeWithText("Open settings").assertDoesNotExist()
        rule.onNodeWithText("Allow the camera").performClick()
        answer(started()!!, true)
        assertTrue(camera.reading)
    }

    @Test
    fun whatTheCameraSeesAfterLeavingIsThrownAway() {
        show()
        see("Table 7")
        // As Tools does it: the model is closed, and the screen is covered while it slides away.
        rule.runOnIdle { model.close(); covered.value = true; model.found(Code("Table 7")) }
        rule.waitForIdle()
        assertFalse("the camera is off", camera.shown)
        rule.runOnIdle { model.found(Code("Table 7")) }
        assertNull(model.code.value)
        assertEquals("no tick", 1, model.hits.value)
        rule.runOnIdle { covered.value = false }
        rule.waitForIdle()
        assertTrue("open again, and empty", camera.reading)
        // Closed and opened in one go.
        rule.runOnIdle { model.close() }
        rule.waitForIdle()
        assertTrue(camera.reading)
    }

    @Test
    fun theCameraIsOffWhileSomethingLiesOverTheTool() {
        show()
        button("Light").performClick()
        rule.runOnIdle { covered.value = true }
        rule.waitForIdle()
        assertFalse(camera.shown)
        assertFalse(model.torch.value)
        rule.runOnIdle { covered.value = false }
        rule.waitForIdle()
        assertTrue(camera.reading)
        val locks = Locks.of(app)
        runBlocking { val pin = Pins.keep("1234"); locks.change { it.copy(app = pin) } }
        rule.runOnIdle { locks.onStop(0) }
        rule.waitForIdle()
        assertFalse("nor behind the lock", camera.shown)
        rule.runOnIdle { locks.unlockApp() }
        rule.waitForIdle()
        assertTrue(camera.reading)
    }

    @Test
    fun aTapOnThePictureMakesItSharpThere() {
        show()
        rule.onRoot().performTouchInput { down(androidx.compose.ui.geometry.Offset(300f, 500f)); up() }
        rule.waitForIdle()
        val first = camera.focus!!
        assertEquals(300f, first.at.x)
        assertTrue("in the picture, which begins below the bar", first.at.y < 500f)
        rule.onRoot().performTouchInput { down(androidx.compose.ui.geometry.Offset(300f, 500f)); up() }
        rule.waitForIdle()
        assertTrue("the same place once more", camera.focus !== first)
        rule.shot("qr-focus")
    }

    /** How light the screen is there, from 0 to 255. */
    private fun lightAt(place: Offset): Int {
        val there = rule.onRoot().fetchSemanticsNode().positionInWindow + place
        val window = rule.activity.window.decorView
        val screen = Bitmap.createBitmap(window.width, window.height, Bitmap.Config.ARGB_8888)
        rule.runOnIdle { window.draw(android.graphics.Canvas(screen)) }
        return Color.green(screen.getPixel(there.x.toInt(), there.y.toInt()))
    }

    @Test
    fun theRingAroundATapStaysForASecondAndFades() {
        show()
        val onTheRing = Offset(300f + 64f, 500f)
        rule.mainClock.autoAdvance = false
        rule.onRoot().performTouchInput { down(Offset(300f, 500f)); up() }
        Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeBy(950)
        assertTrue("white for a whole second", lightAt(onTheRing) > 240)
        rule.mainClock.advanceTimeBy(600)
        assertTrue("then it is gone", lightAt(onTheRing) < 120)
        rule.mainClock.autoAdvance = true
    }

    @Test
    fun theTipGoesAfterThreeSecondsAndStaysAway() {
        show()
        rule.mainClock.advanceTimeBy(2500)
        rule.onNodeWithText("Hold the code inside the square").assertExists()
        rule.mainClock.advanceTimeBy(1500)
        rule.onNodeWithText("Hold the code inside the square").assertDoesNotExist()
        see("Table 7")
        button("Delete").performClick()
        rule.onNodeWithText("Hold the code inside the square").assertDoesNotExist()
        rule.runOnIdle { camera.problem("The camera can't be used now.") }
        rule.onNodeWithText("The camera can't be used now.").assertExists()
    }

    @Test
    fun theTipDoesNotComeBackWhenSomethingLayOverTheTool() {
        show()
        rule.mainClock.advanceTimeBy(4000)
        rule.runOnIdle { covered.value = true }
        rule.waitForIdle()
        assertFalse(camera.shown)
        rule.runOnIdle { covered.value = false }
        rule.waitForIdle()
        assertTrue(camera.reading)
        rule.onNodeWithText("Hold the code inside the square").assertDoesNotExist()
    }

    @Test
    fun copiesThatWereLeftAreGone() {
        val left = File(app.cacheDir, "codes/code1.tmp").apply { parentFile!!.mkdirs(); writeText("a private picture") }
        show()
        rule.until { !left.exists() }
    }

    @Test
    @Config(qualifiers = "w932dp-h704dp-xhdpi")
    fun aFoldOpenAndTurned() {
        show()
        see(link)
        rule.shot("qr-fold-wide")
        button("Copy").assertExists()
    }

    @Test
    @Config(qualifiers = "w704dp-h932dp-xhdpi")
    fun aFoldOpen() {
        show(dark = true)
        rule.shot("qr-fold")
        assertEquals("290 dp", 580, camera.frame.width)
    }

    @Test
    fun aPictureIsReadWithoutTheCamera() {
        val photo = Codes.on(3000, 2000, Codes.draw("Shelf 12", unit = 5), degrees = 8f, sheet = Color.LTGRAY)
        model.open(listOf(picture("photo.png", photo)))
        show(allowed = false)
        rule.until { !model.busy.value }
        rule.onNodeWithText("Shelf 12").assertExists()
        rule.shot("qr-picture")
        assertNull("the camera isn't asked for over the answer", started())
        button("Delete").performClick()
        rule.waitForIdle()
        assertNotNull(started())
        assertEquals("no copies are left", emptyList<String>(), File(app.cacheDir, "codes").list().orEmpty().toList())
    }

    @Test
    fun aPictureWithoutACodeOrThatIsNoneIsSaid() {
        show()
        rule.runOnIdle { model.open(listOf(picture("empty.png", Codes.on(600, 400, Codes.draw("x", light = Color.WHITE, dark = Color.WHITE))))) }
        rule.until { !model.busy.value }
        rule.onNodeWithText("No code was found in this picture. Try a sharper one, or crop it to the code.").assertExists()
        rule.shot("qr-nothing")
        val broken = File(app.cacheDir, "broken.png").apply { writeText("not a picture") }
        rule.runOnIdle { model.open(listOf(Uri.fromFile(broken))) }
        rule.until { !model.busy.value }
        rule.onNodeWithText("This picture can't be read.").assertExists()
        rule.runOnIdle { model.close() }
        assertNull(model.message.value)
        assertTrue(camera.reading)
    }

    @Test
    fun aBarCodeInAPictureAndTheFirstPictureThatHasACode() {
        val bars = Codes.on(1600, 1200, Codes.draw("5901234123457", com.google.zxing.BarcodeFormat.EAN_13, unit = 4), degrees = 90f)
        rule.runOnIdle { model.open(listOf(picture("none.png", Codes.on(500, 500, Codes.draw("x", dark = Color.WHITE))), picture("bars.png", bars))) }
        rule.until { !model.busy.value }
        assertEquals("5901234123457", model.code.value)
    }

    @Test
    fun aPhoneWithoutACameraStillReadsPictures() {
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, false)
        show(allowed = false)
        assertNull(started())
        rule.onNodeWithText("This phone has no camera").assertExists()
        rule.onNodeWithText("Choose a picture").performClick()
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, started()!!.action)
    }

    @Test
    fun aCameraThatIsTakenIsSaid() {
        camera.light = false
        show()
        button("Light").assertDoesNotExist()
        rule.runOnIdle { camera.problem("The camera can't be used now.") }
        rule.onNodeWithText("The camera can't be used now.").assertExists()
        rule.runOnIdle { camera.problem(null) }
        rule.onNodeWithText("Hold the code inside the square").assertExists()
        rule.onNodeWithText("Try again").assertDoesNotExist()
    }

    @Test
    fun aCameraThatDidNotOpenIsOpenedAgain() {
        show()
        assertEquals(1, camera.opened)
        rule.runOnIdle { camera.problem("The camera can't be used now. Close other apps that use it, then try again.") }
        rule.shot("qr-camera-not-opened")
        rule.onNodeWithText("Try again").performClick()
        rule.onNodeWithText("Try again").assertDoesNotExist()
        assertEquals(2, camera.opened)
        assertTrue(camera.shown)
        see("Table 7")
        rule.onNodeWithText("Table 7").assertExists()
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-xhdpi")
    fun aSmallPhoneWithLargeText() {
        show(text = 2f)
        rule.shot("qr-small-camera")
        see(link)
        button("Show all").performClick()
        rule.shot("qr-small-open")
        button("Copy").assertExists()
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-land-xhdpi")
    fun aPhoneOnItsSide() {
        show(dark = true)
        see("Table 7")
        rule.shot("qr-side")
        rule.onNodeWithText("Table 7").assertExists()
    }

    @Test
    fun theFrameHasTheSizeAndPlaceItShould() {
        val d = Density(2f)
        assertEquals("180 dp, 36 dp above the middle", IntRect(231, 548, 591, 908), codeFrame(IntSize(822, 1600), d, tablet = false))
        assertEquals("290 dp on a tablet", 580, codeFrame(IntSize(1600, 2000), d, tablet = true).width)
        val little = codeFrame(IntSize(700, 300), d, tablet = false)
        assertEquals("no room: smaller, and inside", listOf(236, 32, 268), listOf(little.width, little.top, little.bottom))
    }
}
