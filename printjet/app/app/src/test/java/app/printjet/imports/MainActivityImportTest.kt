package app.printjet.imports

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import app.printjet.MainActivity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The whole of PrintJet, opened by another app's share. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MainActivityImportTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    @Test
    fun cancellingClosesTheWindowThatWasOpenedForIt() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        val file = OtherApp.start().give("Note.txt", "a".toByteArray(), "text/plain")
        val share = Intent(Intent.ACTION_SEND).setComponent(ComponentName(app, Entry.SAVE.className)).setType("text/plain").putExtra(Intent.EXTRA_STREAM, file)
        ActivityScenario.launch<MainActivity>(share).use { window ->
            rule.waitUntil(15_000) { rule.onAllNodesWithText("Add to My files?").fetchSemanticsNodes().isNotEmpty() }
            window.onActivity { assertFalse(it.isFinishing) }
            rule.onNodeWithText("Cancel").performClick()
            rule.waitForIdle()
            window.onActivity { assertTrue(it.isFinishing) }
        }
    }
}
