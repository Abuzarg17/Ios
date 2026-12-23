package app.printjet

import android.app.Application
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.printjet.FakeIppPrinter.Companion.OP_CANCEL_JOB
import app.printjet.FakeIppPrinter.Companion.OP_GET_PRINTER_ATTRIBUTES
import app.printjet.FakeIppPrinter.Companion.OP_SEND_DOCUMENT
import app.printjet.ui.cancelNote
import app.printjet.widget.WidgetStore
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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

/**
 * Cancel print through the foreground service, against a printer on 127.0.0.1: from the
 * notification's Cancel (PrintJet closed or not), while connecting, sending, printing, at the
 * turn-over and during side 2, and never touching another job.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class CancelPrintTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val nm get() = shadowOf(app.getSystemService(NotificationManager::class.java))
    /** Small paper keeps the raster small. */
    private val small = PrintSettings(paper = Paper.PHOTO_4X6)

    @Before
    fun setUp() {
        PrintJobs.reset()
        app.getSharedPreferences("printjet-store", 0).edit().clear().commit()
        ManualDuplex.clear(app)
        ManualDuplex.forget()
        WidgetStore.reset(app)
    }

    private fun photos(n: Int): PrintDocument {
        val uris = (0 until n).map { i ->
            val f = File(app.cacheDir, "cancel-$i.png")
            val bmp = Bitmap.createBitmap(30, 40, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF000000.toInt() or (i * 0x203040)) }
            FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            Uri.fromFile(f)
        }
        return PrintDocument.open(app, uris, "image/png")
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

    private fun runService(intent: Intent, startId: Int = 1) =
        Robolectric.buildService(PrintJobService::class.java, intent).create().startCommand(0, startId)

    /** Starts [pages] photos on [printer] in the service; returns the job and its service. */
    private fun start(printer: DiscoveredPrinter, pages: Int = 1, settings: PrintSettings = small): Pair<JobState, org.robolectric.android.controller.ServiceController<PrintJobService>> {
        val doc = photos(pages)
        assertTrue(PrintJobs.start(app, printer, doc, (0 until pages).toList(), settings))
        doc.close()
        val job = PrintJobs.state.value!!
        return job to runService(shadowOf(app).nextStartedService)
    }

    private fun done(): PrintResult = (PrintJobs.state.value!!.stage as JobStage.Done).result

    private fun noPrintOutputLeft() =
        File(app.cacheDir, "print-output").listFiles().orEmpty().none { it.walkTopDown().any { f -> f.isFile } }

    @Test
    fun theNotificationsCancelStopsTheJobAtThePrinter() {
        FakeIppPrinter().use { fake ->
            fake.operationsSupported = FakeIppPrinter.EVERYWHERE
            fake.hold = CountDownLatch(1)
            fake.documentArrived = CountDownLatch(1)
            val (job, controller) = start(fake.printer())
            assertTrue("the document reaches the printer", fake.documentArrived!!.await(15, TimeUnit.SECONDS))
            waitFor("the upload in the notification") { PrintJobs.state.value?.stage is JobStage.Sending }

            val ongoing = nm.getNotification(JobNotifications.ID_ONGOING)
            val cancel = ongoing.actions.single()
            assertEquals("Cancel", cancel.title.toString())
            val pending = shadowOf(cancel.actionIntent)
            assertTrue("a broadcast, so it works with PrintJet closed", pending.isBroadcast)
            assertTrue("immutable", pending.flags and PendingIntent.FLAG_IMMUTABLE != 0)
            val intent = pending.savedIntent
            assertEquals(CancelReceiver::class.java.name, intent.component?.className)
            assertEquals(CancelReceiver.ACTION_CANCEL, intent.action)
            assertEquals(job.id, intent.getLongExtra(CancelReceiver.EXTRA_JOB, 0))

            // Tapped: Android hands it to the receiver.
            cancel.actionIntent.send()
            waitFor("the job to end") { PrintJobs.state.value?.stage is JobStage.Done }
            val result = PrintResult.Cancelled("The printer cancelled the job. Pages it already received may still come out.")
            assertEquals(result, done())
            assertEquals("Cancel-Job for the job Create-Job made", listOf(100), fake.requests(OP_CANCEL_JOB).map { it.jobId })
            assertEquals(JobInfo.JOB_CANCELED, fake.jobs[100]!!.state)

            waitFor("the service to stop") { shadowOf(controller.get()).isStoppedBySelf }
            assertTrue("left the foreground", shadowOf(controller.get()).isForegroundStopped)
            assertNull("no progress notification", nm.getNotification(JobNotifications.ID_ONGOING))
            val told = nm.getNotification(JobNotifications.ID_RESULT)
            assertEquals("Print cancelled", told.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            assertEquals(result.message, told.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
            PrintStore(app).history().single().let {
                assertFalse("not printed", it.ok)
                assertEquals(result.message, it.message)
            }
            WidgetStore.read(app).let {
                assertFalse(it.jobRunning)
                assertFalse("cancelled is no failure", it.jobFailed)
                assertEquals("Cancelled ${job.title}", it.job)
            }
            assertTrue("the job's files are gone", noPrintOutputLeft())

            // The same notification tapped again (or a stale one): nothing more happens.
            CancelReceiver().onReceive(app, intent)
            Thread.sleep(300)
            assertEquals(1, fake.requests(OP_CANCEL_JOB).size)
            fake.hold!!.countDown()
        }
    }

    @Test
    fun cancelWhileConnectingSendsNothing() {
        FakeIppPrinter().use { fake ->
            fake.operationsSupported = FakeIppPrinter.EVERYWHERE
            fake.holdAttributes = CountDownLatch(1)
            fake.attributesArrived = CountDownLatch(1)
            val (job, controller) = start(fake.printer())
            assertTrue(fake.attributesArrived!!.await(15, TimeUnit.SECONDS))
            assertTrue(PrintJobs.cancel(app, job.id))
            assertTrue("the screen says Cancelling at once", PrintJobs.state.value!!.cancelling)
            assertTrue("no new job while it cancels", PrintJobs.busy)
            assertFalse("pressed twice: once is enough", PrintJobs.cancel(app, job.id))
            waitFor("the job to end") { PrintJobs.state.value?.stage is JobStage.Done }
            assertEquals(PrintResult.Cancelled("Nothing was sent to the printer."), done())
            assertEquals(0, (PrintJobs.state.value!!.stage as JobStage.Done).reached)
            assertFalse(PrintJobs.state.value!!.cancelling)
            assertTrue("only the question about the printer", fake.operations.all { it == OP_GET_PRINTER_ATTRIBUTES })
            waitFor("the service to stop") { shadowOf(controller.get()).isStoppedBySelf }
            assertTrue(noPrintOutputLeft())
            assertFalse(PrintJobs.busy)
            fake.holdAttributes!!.countDown()
        }
    }

    @Test
    fun aJobIsFollowedWhileItPrintsAndCancelStillStopsIt() {
        FakeIppPrinter().use { fake ->
            fake.operationsSupported = FakeIppPrinter.EVERYWHERE
            fake.stateAfterDocument = 5
            fake.sheetsAfterDocument = 1
            val (job, controller) = start(fake.printer(), pages = 2)
            waitFor("the printer to print it") { PrintJobs.state.value?.stage == JobStage.Printing(1, 2) }
            assertFalse("a new job could start: the printer has this one", PrintJobs.busy)
            assertTrue("but this one still runs", PrintJobs.running)
            // The sheet count came within the notification's rate limit: it follows once the limit allows.
            waitFor("the notification") {
                ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
                nm.getNotification(JobNotifications.ID_ONGOING)?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString() == "Printing · 1 of 2 sheets"
            }
            assertEquals("Cancel", nm.getNotification(JobNotifications.ID_ONGOING).actions.single().title.toString())

            assertTrue(PrintJobs.cancel(app, job.id))
            waitFor("the job to end") { PrintJobs.state.value?.stage is JobStage.Done }
            assertEquals(PrintResult.Cancelled("Stopped after 1 of 2 sheets. A sheet that's already printing may still come out."), done())
            assertEquals("the print step was reached", 3, (PrintJobs.state.value!!.stage as JobStage.Done).reached)
            assertEquals(listOf(100), fake.requests(OP_CANCEL_JOB).map { it.jobId })
            waitFor("the service to stop") { shadowOf(controller.get()).isStoppedBySelf }
            assertEquals("Print cancelled", nm.getNotification(JobNotifications.ID_RESULT).extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        }
    }

    @Test
    fun aJobThePrinterFinishesIsPrinted() {
        FakeIppPrinter().use { fake ->
            fake.operationsSupported = FakeIppPrinter.EVERYWHERE
            fake.sheetsAfterDocument = 1
            val printer = fake.printer()
            start(printer)
            waitFor("the job to end") { PrintJobs.state.value?.stage is JobStage.Done }
            assertEquals(PrintResult.Success("Printed on ${printer.title}.", printed = true), done())
            assertTrue("nothing cancelled", fake.requests(OP_CANCEL_JOB).isEmpty())
            assertTrue(PrintStore(app).history().single().ok)
        }
    }

    @Test
    fun aJobCancelledBeforeTheServiceTakesItNeverStarts() {
        FakeIppPrinter().use { fake ->
            val doc = photos(1)
            assertTrue(PrintJobs.start(app, fake.printer(), doc, listOf(0), small))
            doc.close()
            val id = PrintJobs.state.value!!.id
            assertTrue(PrintJobs.cancel(app, id))
            assertEquals(PrintResult.Cancelled("Nothing was sent to the printer."), done())
            val controller = runService(shadowOf(app).nextStartedService)
            ShadowLooper.idleMainLooper()
            assertTrue(shadowOf(controller.get()).isStoppedBySelf)
            Thread.sleep(200)
            assertTrue("nothing reached the printer", fake.operations.isEmpty())
            assertEquals(PrintResult.Cancelled("Nothing was sent to the printer."), done())
            assertFalse(PrintJobs.busy)
        }
    }

    @Test
    fun cancelAtTheTurnOverDropsSideTwoAndStopsSideOne() {
        FakeIppPrinter().use { fake ->
            fake.operationsSupported = FakeIppPrinter.EVERYWHERE
            // Side 1 is still printing: one of its two sheets is out.
            fake.stateAfterDocument = 5
            fake.sheetsAfterDocument = 1
            val (job, _) = start(fake.printer(), pages = 3, settings = small.copy(sides = TwoSided.MANUAL))
            waitFor("turn over") { PrintJobs.state.value?.stage is JobStage.TurnOver }
            assertEquals(listOf(100), ManualDuplex.current(app)!!.sideOneJobs)
            assertTrue("side 1 went by Create-Job: so will side 2", ManualDuplex.current(app)!!.createJob)

            assertTrue(PrintJobs.cancel(app, job.id))
            assertTrue("Print side 2 can't start meanwhile", PrintJobs.busy)
            assertFalse(PrintJobs.startBacks(app))
            waitFor("the job to end") { PrintJobs.state.value?.stage is JobStage.Done }
            val message = "The printer stopped side 1 after 1 of 2 sheets. Side 2 won't print."
            assertEquals(PrintResult.Cancelled(message), done())
            assertNull("side 2 is dropped", ManualDuplex.current(app))
            assertTrue("and its files", File(app.filesDir, "pending-backs").listFiles().isNullOrEmpty())
            assertNull("the turn-over notification goes", nm.getNotification(JobNotifications.ID_RESULT))
            assertEquals(listOf(100), fake.requests(OP_CANCEL_JOB).map { it.jobId })
            assertEquals("side 2 never went", 1, fake.requests(OP_SEND_DOCUMENT).size)
            PrintStore(app).history().single().let {
                assertFalse(it.ok)
                assertEquals(message, it.message)
            }
            assertEquals("Cancelled ${job.title}", WidgetStore.read(app).job)
            assertFalse(PrintJobs.busy)
        }
    }

    @Test
    fun cancelDuringSideTwoKeepsSideOneAndStopsOnlySideTwo() {
        FakeIppPrinter().use { fake ->
            fake.operationsSupported = FakeIppPrinter.EVERYWHERE
            start(fake.printer(), pages = 3, settings = small.copy(sides = TwoSided.MANUAL))
            waitFor("turn over") { PrintJobs.state.value?.stage is JobStage.TurnOver }
            assertEquals(JobInfo.JOB_COMPLETED, fake.jobs[100]!!.state)

            fake.hold = CountDownLatch(1)
            fake.documentArrived = CountDownLatch(1)
            assertTrue(PrintJobs.startBacks(app))
            val controller = runService(shadowOf(app).nextStartedService, 2)
            assertTrue("side 2 reaches the printer", fake.documentArrived!!.await(15, TimeUnit.SECONDS))
            val side2 = PrintJobs.state.value!!
            assertEquals(2, side2.side)
            assertTrue(PrintJobs.cancel(app, side2.id))
            waitFor("side 2 to end") { PrintJobs.state.value?.stage is JobStage.Done }
            assertEquals(
                PrintResult.Cancelled("Side 1 is printed. The printer cancelled the job. Pages it already received may still come out."),
                done()
            )
            assertEquals("side 2's job only", listOf(101), fake.requests(OP_CANCEL_JOB).map { it.jobId })
            assertEquals(JobInfo.JOB_COMPLETED, fake.jobs[100]!!.state)
            assertNull("a cancelled side 2 isn't kept for later", ManualDuplex.current(app))
            waitFor("the service to stop") { shadowOf(controller.get()).isStoppedBySelf }
            assertEquals("Print cancelled", nm.getNotification(JobNotifications.ID_RESULT).extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            assertFalse(PrintStore(app).history().single().ok)
            fake.hold!!.countDown()
        }
    }

    @Test
    fun cancellingOneJobLeavesAnotherAlone() {
        FakeIppPrinter().use { first ->
            FakeIppPrinter().use { second ->
                first.operationsSupported = FakeIppPrinter.EVERYWHERE
                first.stateAfterDocument = 5
                second.operationsSupported = FakeIppPrinter.EVERYWHERE
                second.hold = CountDownLatch(1)
                second.documentArrived = CountDownLatch(1)

                val (a, _) = start(first.printer("First printer"))
                waitFor("the first job to print") { PrintJobs.state.value?.stage is JobStage.Printing }
                val aCancel = shadowOf(nm.getNotification(JobNotifications.ID_ONGOING).actions.single().actionIntent).savedIntent

                // A second job takes the screen while the first prints on.
                val (b, _) = start(second.printer("Second printer"))
                assertNotEquals(a.id, b.id)
                assertTrue(second.documentArrived!!.await(15, TimeUnit.SECONDS))
                val bCancel = shadowOf(nm.getNotification(JobNotifications.ID_ONGOING).actions.single().actionIntent).savedIntent
                assertNotEquals("each job's Cancel is its own", aCancel.data, bCancel.data)

                // The first job's old Cancel: it is no longer followed, and the second goes on.
                waitFor("the first job to let go") { PrintJobs.control(a.id) == null }
                CancelReceiver().onReceive(app, aCancel)
                Thread.sleep(300)
                assertFalse(PrintJobs.state.value!!.cancelling)
                assertEquals(b.id, PrintJobs.state.value!!.id)

                assertTrue(PrintJobs.cancel(app, b.id))
                waitFor("the second job to end") { PrintJobs.state.value?.stage is JobStage.Done }
                assertEquals(listOf(100), second.requests(OP_CANCEL_JOB).map { it.jobId })
                assertTrue("the first printer's job is left alone", first.requests(OP_CANCEL_JOB).isEmpty())
                assertEquals(5, first.jobs[100]!!.state)
                second.hold!!.countDown()
            }
        }
    }

    /** Android won't start the service for a new job (PrintJet in the background): the one printing stays followed. */
    @Test
    fun aNewJobAndroidWontStartLeavesThePrintingOneFollowed() {
        FakeIppPrinter().use { fake ->
            fake.operationsSupported = FakeIppPrinter.EVERYWHERE
            fake.stateAfterDocument = 5
            val (job, _) = start(fake.printer())
            waitFor("the printer to print it") { PrintJobs.state.value?.stage is JobStage.Printing }
            val background = object : Application() {
                init { attachBaseContext(app) }
                override fun startForegroundService(service: Intent): ComponentName? =
                    throw ForegroundServiceStartNotAllowedException("startForegroundService() not allowed due to mAllowStartForeground false")
            }
            val doc = photos(1)
            assertFalse(PrintJobs.start(background, fake.printer(), doc, listOf(0), small))
            doc.close()
            assertEquals("the printing job is still on screen", job.id, PrintJobs.state.value!!.id)
            assertTrue(PrintJobs.state.value!!.stage is JobStage.Printing)
            assertFalse("and still followed", PrintJobs.control(job.id)!!.released)
            assertFalse(PrintJobs.busy)

            assertTrue("its Cancel print still works", PrintJobs.cancel(app, job.id))
            waitFor("the job to end") { PrintJobs.state.value?.stage is JobStage.Done }
            assertEquals(listOf(100), fake.requests(OP_CANCEL_JOB).map { it.jobId })
        }
    }

    @Test
    fun theNotificationWhileCancelling() {
        val sending = JobState(7, "Report", "Office printer", JobStage.Sending(40))
        assertTrue(JobNotifications.cancellable(sending))
        val cancelling = sending.copy(cancelling = true)
        assertFalse("no second Cancel", JobNotifications.cancellable(cancelling))
        val n = JobNotifications.ongoing(app, cancelling)
        assertEquals("Cancelling…", n.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertTrue(n.actions.isNullOrEmpty())
        assertTrue("the bar no longer means progress", n.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
        assertNull("no chip", n.extras.getString(JobNotifications.EXTRA_SHORT_CRITICAL_TEXT))

        val printing = JobNotifications.ongoing(app, JobState(7, "Report", "Office printer", JobStage.Printing(1, 3)))
        assertEquals("Printing · 1 of 3 sheets", printing.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals(3, printing.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
        assertEquals(1, printing.extras.getInt(Notification.EXTRA_PROGRESS))
        assertEquals("1/3", printing.extras.getString(JobNotifications.EXTRA_SHORT_CRITICAL_TEXT))
        assertEquals("Cancel", printing.actions.single().title.toString())

        assertFalse(JobNotifications.cancellable(sending.copy(stage = JobStage.TurnOver(2))))
        assertFalse(JobNotifications.cancellable(sending.copy(stage = JobStage.Done(PrintResult.Success("ok")))))
        assertEquals("The printer has stopped. Check it for paper or a message", JobNotifications.stageText(JobStage.Printing(1, 3, stopped = true)))
        assertEquals("The printer is printing it", JobNotifications.stageText(JobStage.Printing(null, 3)))
    }

    @Test
    fun theConfirmationSaysWhatCancelDoes() {
        assertEquals("Nothing has gone to the printer yet.", cancelNote(JobStage.Preparing(1, 3), side2 = false))
        assertEquals("Nothing of side 2 has gone to the printer yet. Side 1 stays as it is.", cancelNote(JobStage.Connecting, side2 = true))
        assertEquals(
            "PrintJet stops sending and asks the printer to cancel. Pages already sent may still come out.",
            cancelNote(JobStage.Sending(40), side2 = false)
        )
        assertEquals(
            "The printer is asked to cancel the job. A page already printing may still come out.",
            cancelNote(JobStage.Printing(1, 3), side2 = false)
        )
        assertEquals(
            "Side 2 won't print, and the printer is asked to stop side 1 if it's still printing.",
            cancelNote(JobStage.TurnOver(2), side2 = false)
        )
    }
}
