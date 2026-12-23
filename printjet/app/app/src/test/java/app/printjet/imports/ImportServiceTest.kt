package app.printjet.imports

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.CountDownLatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** A long import with PrintJet in the background: a silent notification for as long as it works. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ImportServiceTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun until(done: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!done()) {
            check(System.currentTimeMillis() < end) { "waited too long" }
            ShadowLooper.idleMainLooper()
            Thread.sleep(5)
        }
    }

    @Test
    fun theNotificationCountsTheFilesAndGoesWithTheWork() {
        val other = OtherApp.start().apply { slow = CountDownLatch(1) }
        val importer = Importer.of(app)
        importer.start(Incoming(listOf(other.give("A.txt", "a".toByteArray()), other.give("B.txt", "b".toByteArray()))))
        until { importer.step.value is ImportStep.Working }
        val started = shadowOf(app).nextStartedService
        assertEquals(ImportService::class.java.name, started.component?.className)
        // The files stay readable when the window they were shared with is closed.
        assertEquals(2, started.clipData?.itemCount)
        assertTrue(started.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)

        val service = Robolectric.buildService(ImportService::class.java, started).create().startCommand(0, 1).get()
        val shown = shadowOf(service).lastForegroundNotification
        assertEquals("Adding file 1 of 2", shown.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, service.foregroundServiceType)
        assertEquals("silent", NotificationManager.IMPORTANCE_LOW, app.getSystemService(NotificationManager::class.java).getNotificationChannel(ImportService.CHANNEL).importance)

        // PrintJet is left for good: work goes on.
        importer.leave()
        other.slow.countDown()
        until { importer.done.value != null }
        until { shadowOf(service).isStoppedBySelf }
        assertTrue(shadowOf(service).isForegroundStopped)
        importer.taken(importer.done.value!!)
    }
}
