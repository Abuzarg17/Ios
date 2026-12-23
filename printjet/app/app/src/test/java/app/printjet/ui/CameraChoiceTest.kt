package app.printjet.ui

import android.app.Application
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import app.printjet.MainActivity
import app.printjet.camera.CameraChoice
import app.printjet.screenRule
import app.printjet.shot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Settings → Documents → Camera for photos, and the frame the user pulls. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class CameraChoiceTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    @Test
    fun googlesScannerComesFirstAndPrintJetsCanBeChosen() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        rule.setContent { PrintJetTheme(darkTheme = false) { Column(Modifier.verticalScroll(rememberScrollState())) { FileSettings() } } }
        assertEquals(CameraChoice.GOOGLE, CameraChoice.chosen(app))
        rule.onNode(hasText("Camera for photos") and hasClickAction()).performClick()
        rule.shot("camera-choice")
        rule.onNode(hasText("PrintJet's camera") and hasClickAction()).performClick()
        assertEquals(CameraChoice.OWN, CameraChoice.chosen(app))
        rule.onNode(hasText("Camera for photos") and hasText("PrintJet's camera")).assertExists()
    }

    @Test
    fun thePulledFrameStaysInThePictureAndKeepsASize() {
        val r = Rect(0.2f, 0.2f, 0.6f, 0.6f)
        val least = Size(0.1f, 0.1f)
        assertEquals(Rect(0f, 0f, 0.6f, 0.6f), r.pulled(Grip.TOP_LEFT, Offset(-1f, -1f), least))
        assertEquals(Rect(0.2f, 0.2f, 0.3f, 0.3f), r.pulled(Grip.BOTTOM_RIGHT, Offset(-1f, -1f), least))
        assertEquals(Rect(0.2f, 0f, 1f, 0.6f), r.pulled(Grip.TOP_RIGHT, Offset(1f, -1f), least))
        val moved = r.pulled(Grip.ALL, Offset(1f, 0.1f), least)
        listOf(0.6f, 0.3f, 1f, 0.7f).zip(listOf(moved.left, moved.top, moved.right, moved.bottom)).forEach { (a, b) -> assertEquals(a, b, 1e-5f) }
    }
}

/** The volume keys, as Android gives them to PrintJet. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h880dp-xhdpi")
class CameraKeysTest {

    private val rule = screenRule<MainActivity>()

    // MainActivity schedules the update check as it starts: WorkManager first.
    @get:Rule
    val chain: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() = WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        override fun after() { KeyShortcuts.photo = null }
    }).around(rule)

    @Test
    fun aVolumeKeyTakesOnePhotoHoweverLongItIsHeld() {
        var photos = 0
        fun key(action: Int, code: Int, repeat: Int = 0): Boolean {
            var taken = false
            rule.runOnIdle { taken = rule.activity.dispatchKeyEvent(KeyEvent(0, 0, action, code, repeat)) }
            return taken
        }
        rule.runOnIdle { KeyShortcuts.photo = { photos++ } }
        for (k in listOf(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN)) {
            assertTrue(key(KeyEvent.ACTION_DOWN, k))
            assertTrue(key(KeyEvent.ACTION_DOWN, k, repeat = 1))
            assertTrue(key(KeyEvent.ACTION_UP, k))
        }
        assertEquals(2, photos)
        rule.runOnIdle { KeyShortcuts.photo = null }
        assertFalse("without a camera the volume changes", key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP))
    }
}
