package app.printjet.ui

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Looper
import android.provider.Settings
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.testing.WorkManagerTestInitHelper
import app.printjet.AppModel
import app.printjet.MainActivity
import app.printjet.QuickAction
import app.printjet.lock.LockState
import app.printjet.lock.Locks
import app.printjet.lock.Pins
import java.time.Duration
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** PrintJet itself with an app PIN: a widget has to wait for it, and its own screens don't bring it up. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class LockedAppTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val locks get() = Locks.of(app)

    @Before
    fun setUp() = runBlocking {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        val kept = Pins.keep("1357")
        locks.change { LockState(app = kept) }
        locks.onStop(0)
    }

    @After
    fun tearDown() = runBlocking { locks.change { LockState() } }

    private fun wait(done: () -> Boolean) = rule.waitUntil(20_000) { shadowOf(Looper.getMainLooper()).idle(); done() }
    private fun locked() = rule.onAllNodesWithText("Enter your PIN").fetchSemanticsNodes().isNotEmpty()

    @Test
    fun ofTwoRequestsMadeWhileLockedTheLastOneCounts() {
        // Open already, and locked again since.
        locks.unlockApp()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            rule.waitForIdle()
            lateinit var activity: MainActivity
            scenario.onActivity { activity = it; locks.onStop(0) }
            wait { locked() }
            for (action in listOf(QuickAction.PHOTOS, QuickAction.DOCUMENTS)) {
                scenario.onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, action.intent(app)) }
                rule.waitForIdle()
            }
            scenario.onActivity { locks.unlockApp() }
            wait { shadowOf(activity).peekNextStartedActivityForResult() != null }
            val asked = shadowOf(activity).nextStartedActivityForResult.intent
            assertTrue("documents, not photos", "application/pdf" in asked.getStringArrayExtra(Intent.EXTRA_MIME_TYPES).orEmpty())
            rule.waitForIdle()
            assertNull(shadowOf(activity).nextStartedActivityForResult)
        }
    }

    @Test
    fun aFileOpenedLaterReplacesWhatAWidgetAskedFor() {
        val model = AppModel(app)
        fun send() = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Made up words")
        val requests = listOf(
            QuickAction.SCAN.intent(app), Intent().putExtra(AppModel.EXTRA_DOC, "some id"),
            send().putExtra(Intent.EXTRA_TEXT, "https://example.com/")
        )
        fun waiting() = listOfNotNull(model.quickAction.value, model.openDoc.value, model.webLink.value)
        for (first in requests) for (then in requests + send()) if (first !== then) {
            assertTrue(model.openIntent(first))
            assertEquals(1, waiting().size)
            val before = waiting()
            assertTrue(model.openIntent(then))
            assertEquals(if (then in requests) 1 else 0, waiting().size)
            assertTrue("the first one is gone", before != waiting())
        }
        // Coming back by the icon asks for nothing.
        model.openIntent(requests[0])
        assertFalse(model.openIntent(Intent(Intent.ACTION_MAIN)))
        assertEquals(QuickAction.SCAN, model.quickAction.value)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun aWidgetWaitsForThePinAndTheFilePickerBringsNoSecondOne() {
        val widget = QuickAction.PHOTOS.intent(app)
        ActivityScenario.launch<MainActivity>(widget).use { scenario ->
            wait { locked() }
            lateinit var activity: Activity
            scenario.onActivity { activity = it }
            assertNull("nothing opens over the lock screen", shadowOf(activity).peekNextStartedActivityForResult())
            for (d in "1357") rule.onNodeWithText("$d").performClick()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
            wait { shadowOf(activity).peekNextStartedActivityForResult() != null }
            assertNotNull(shadowOf(activity).nextStartedActivityForResult)

            scenario.moveToState(Lifecycle.State.CREATED)
            scenario.moveToState(Lifecycle.State.RESUMED)
            rule.waitForIdle()
            assertFalse("back from choosing photos", locked())

            scenario.onActivity { it.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND), null)) }
            scenario.moveToState(Lifecycle.State.CREATED)
            scenario.moveToState(Lifecycle.State.RESUMED)
            rule.waitForIdle()
            assertFalse("back from sharing", locked())

            // A web page or the phone's settings: that is leaving.
            scenario.onActivity { it.startActivity(Intent(Settings.ACTION_SETTINGS)) }
            scenario.moveToState(Lifecycle.State.CREATED)
            scenario.moveToState(Lifecycle.State.RESUMED)
            wait { locked() }
            assertTrue(locks.isAppLocked)
        }
    }
}
