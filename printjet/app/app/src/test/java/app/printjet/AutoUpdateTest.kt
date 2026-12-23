package app.printjet

import android.app.Application
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AutoUpdateTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
    }

    @Test
    fun installSessionWritesTheApkAndCommitsIt() {
        val apk = File(app.cacheDir, "fake.apk").apply { writeBytes(ByteArray(4096) { it.toByte() }) }
        UpdateChecker.installSession(app, apk)
        val sessions = app.packageManager.packageInstaller.allSessions
        assertEquals(1, sessions.size)
        assertEquals(app.packageName, sessions[0].appPackageName)
    }

    @Test
    fun itKeepsLookingWithAutomaticInstallsOff() {
        UpdateChecker.setAutoUpdate(app, true)
        val wm = WorkManager.getInstance(app)
        val on = wm.getWorkInfosForUniqueWork("printjet-auto-update").get()
        assertEquals(1, on.size)
        assertEquals(WorkInfo.State.ENQUEUED, on[0].state)

        UpdateChecker.setAutoUpdate(app, false)
        val off = wm.getWorkInfosForUniqueWork("printjet-auto-update").get()
        assertEquals(listOf(WorkInfo.State.ENQUEUED), off.map { it.state }) // to say when one is ready
        assertFalse(UpdateChecker.autoUpdate(app))
        UpdateChecker.setAutoUpdate(app, true)
    }

    @Test
    fun installResultsAreRecordedForSettings() {
        val receiver = UpdateReceiver()
        receiver.onReceive(app, Intent(UpdateReceiver.ACTION).putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_SUCCESS))
        assertEquals("Updated automatically.", UpdateChecker.lastResult(app))
        receiver.onReceive(
            app,
            Intent(UpdateReceiver.ACTION)
                .putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE_CONFLICT)
                .putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, "signatures do not match")
        )
        assertEquals("The last update didn't install: signatures do not match.", UpdateChecker.lastResult(app))
    }
}
