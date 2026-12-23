package app.printjet

import android.app.Application
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.printjet.widget.WidgetStore
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** A job runs in the foreground service, with its notifications, and finishes on its own. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PrintJobServiceTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val nm get() = shadowOf(app.getSystemService(NotificationManager::class.java))

    @Before
    fun setUp() {
        PrintJobs.reset()
        app.getSharedPreferences("printjet-store", 0).edit().clear().commit()
        WidgetStore.reset(app)
    }

    private fun photo(): PrintDocument {
        val f = File(app.cacheDir, "job-photo.png")
        val bmp = Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF3366CC.toInt()) }
        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return PrintDocument.open(app, listOf(Uri.fromFile(f)), "image/png")
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!condition()) {
            assertTrue("timed out waiting for $what", System.currentTimeMillis() < end)
            ShadowLooper.idleMainLooper()
            Thread.sleep(20)
        }
        ShadowLooper.idleMainLooper()
    }

    @Test
    fun aJobPrintsInTheBackgroundWithItsProgressInANotification() {
        val printer = DemoPrinters.list[0]
        val doc = photo()
        assertTrue(PrintJobs.start(app, printer, doc, listOf(0), PrintSettings()))
        assertFalse("one job at a time", PrintJobs.start(app, printer, doc, listOf(0), PrintSettings()))

        val intent = shadowOf(app).nextStartedService
        assertEquals(PrintJobService::class.java.name, intent.component?.className)
        val controller = Robolectric.buildService(PrintJobService::class.java, intent).create().startCommand(0, 1)
        val service = shadowOf(controller.get())

        // Foreground at once, with the job in the notification.
        val first = service.lastForegroundNotification
        assertNotNull(first)
        assertEquals("Printing ${doc.title} on ${printer.title}", first.extras.getString(Notification.EXTRA_TITLE))
        assertTrue("ongoing", first.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertTrue("asks to be a Live Update", first.extras.getBoolean(JobNotifications.EXTRA_REQUEST_PROMOTED))
        assertFalse("Live Updates must not be colorized", first.extras.getBoolean(Notification.EXTRA_COLORIZED))

        waitFor("sending") { (PrintJobs.state.value?.stage as? JobStage.Sending)?.percent?.let { it >= 20 } == true }
        val sending = nm.getNotification(JobNotifications.ID_ONGOING)
        assertTrue(sending.extras.getString(Notification.EXTRA_TEXT)!!.startsWith("Sending "))
        assertTrue(sending.extras.getString(JobNotifications.EXTRA_SHORT_CRITICAL_TEXT)!!.endsWith("%"))
        assertEquals(100, sending.extras.getInt(Notification.EXTRA_PROGRESS_MAX))

        waitFor("the result") { PrintJobs.state.value?.stage is JobStage.Done }
        val result = nm.getNotification(JobNotifications.ID_RESULT)
        assertEquals("Printed on ${printer.title}", result.extras.getString(Notification.EXTRA_TITLE))
        // The job says Done on its own thread; the service stops itself on the main one after that.
        waitFor("the service to stop") { service.isStoppedBySelf }
        assertTrue("left the foreground", service.isForegroundStopped)
        assertTrue("stopped itself", service.isStoppedBySelf)
        assertNull("progress notification gone", nm.getNotification(JobNotifications.ID_ONGOING))
        assertEquals(1, PrintStore(app).history().size)
        assertEquals(printer.title, PrintStore(app).history()[0].printer)
        // A demo job sends nothing; the Home Screen widgets don't claim it printed.
        assertNull(WidgetStore.read(app).job)

        // The screen still holds the document after the job let go of it.
        assertEquals(1, doc.pageCount)
        doc.close()
        PrintJobs.dismiss()
        assertNull(PrintJobs.state.value)
    }

    @Test
    fun aJobAndroidWontStartLeavesNothingBehind() {
        val printer = DemoPrinters.list[0]
        val doc = photo()
        // Android 12+ refuses to start a foreground service while the app is in the background.
        val background = object : ContextWrapper(app) {
            override fun startForegroundService(service: Intent): ComponentName? =
                throw ForegroundServiceStartNotAllowedException("startForegroundService() not allowed due to mAllowStartForeground false")
        }
        assertFalse(PrintJobs.start(background, printer, doc, listOf(0), PrintSettings()))
        assertNull("no job left at Connecting", PrintJobs.state.value)
        assertFalse(PrintJobs.running)
        assertNull("nothing waiting for the service", PrintJobs.take())

        // The next job isn't refused as still printing.
        assertTrue(PrintJobs.start(app, printer, doc, listOf(0), PrintSettings()))
        assertEquals(PrintJobService::class.java.name, shadowOf(app).nextStartedService.component?.className)
        PrintJobs.reset()
        doc.close()
    }

    @Test
    fun aStrayStartStillGoesForegroundThenStops() {
        val intent = android.content.Intent(app, PrintJobService::class.java).setAction(PrintJobService.ACTION_PRINT)
        val controller = Robolectric.buildService(PrintJobService::class.java, intent).create().startCommand(0, 1)
        ShadowLooper.idleMainLooper()
        // It went foreground (Android requires it after startForegroundService) and left again.
        assertTrue(shadowOf(controller.get()).isForegroundStopped)
        assertTrue(shadowOf(controller.get()).isStoppedBySelf)
        assertNull(PrintJobs.state.value)
    }
}
