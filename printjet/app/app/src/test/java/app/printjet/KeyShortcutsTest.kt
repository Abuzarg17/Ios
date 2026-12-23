package app.printjet

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** Ctrl+P on a keyboard (a Fold in a keyboard case, a Bluetooth keyboard, DeX). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w932dp-h704dp-xhdpi")
class KeyShortcutsTest {

    private val app: Application get() = ApplicationProvider.getApplicationContext()

    private val rule = screenRule<MainActivity>()

    // MainActivity schedules the update check as it starts: WorkManager first.
    @get:Rule
    val chain: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
            ApplicationProvider.getApplicationContext<Application>().getSharedPreferences("printjet-store", 0).edit().clear().commit()
            PrintJobs.reset()
        }

        override fun after() = PrintJobs.reset()
    }).around(rule)

    private val ctrlP = KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_P, 0, KeyEvent.META_CTRL_ON)

    /**
     * Ctrl+P prints from the print screen, as its Print button does, and only there: not from
     * under the job screen (printing, done, or waiting for the stack to be turned over), where
     * it would start a second job. When it does nothing the key is left to Android.
     */
    @Test
    fun ctrlPPrintsFromThePrintScreenOnly() {
        val activity = rule.activity
        val model = ViewModelProvider(activity)[AppModel::class.java]
        model.setDemo(true)
        model.choose(DemoPrinters.list[1])
        model.notificationsAsked = true
        // Nothing open.
        assertFalse(key(ctrlP))

        model.open(listOf(Uri.fromFile(photo("keys.png"))))
        waitFor { model.document.value is DocState.Ready }
        // Until Print is enabled: the sheets are worked out.
        val print = hasText("Print") and hasClickAction()
        val end = System.currentTimeMillis() + 15_000
        do frames() while (
            runCatching { SemanticsProperties.Disabled in rule.onNode(print).fetchSemanticsNode().config }.getOrDefault(true) &&
            System.currentTimeMillis() < end
        )
        // P alone isn't the shortcut.
        assertFalse(key(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_P)))

        val services = Shadows.shadowOf(app)
        services.clearStartedServices()
        assertTrue("Ctrl+P is taken on the print screen", key(ctrlP))
        frames()
        assertEquals(PrintJobService::class.java.name, services.nextStartedService?.component?.className)
        val job = model.job.value!!
        assertTrue(model.jobShown.value)

        for (stage in listOf(
            JobStage.Printing(),
            JobStage.TurnOver(sheets = 2),
            JobStage.Done(PrintResult.Success("Sent"), reached = 3)
        )) {
            PrintJobs.update(job.id, stage)
            frames()
            assertFalse("Ctrl+P under the job screen ($stage) is left to Android", key(ctrlP))
            frames()
            assertNull("no second job ($stage)", services.nextStartedService)
            assertEquals(job.id, model.job.value?.id)
        }
    }

    private fun key(event: KeyEvent): Boolean {
        var taken = false
        rule.runOnUiThread { taken = rule.activity.onKeyShortcut(event.keyCode, event) }
        return taken
    }

    private fun frames() {
        repeat(3) {
            rule.mainClock.advanceTimeBy(200)
            rule.waitForIdle()
            ShadowLooper.idleMainLooper()
            Thread.sleep(30)
        }
    }

    private fun photo(name: String) = File(app.cacheDir, name).also { f ->
        val bmp = Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(0xFF0A4D8C.toInt())
        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun waitFor(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!condition() && System.currentTimeMillis() < end) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(50)
        }
    }
}
