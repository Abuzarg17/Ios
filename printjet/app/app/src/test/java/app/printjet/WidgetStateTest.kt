package app.printjet

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import app.printjet.widget.GlanceState
import app.printjet.widget.PrintTileService
import app.printjet.widget.PrinterWidgets
import app.printjet.widget.WidgetSnapshot
import app.printjet.widget.WidgetStore
import app.printjet.widget.WidgetWorker
import app.printjet.widget.detailLine
import app.printjet.widget.shortStatusLine
import app.printjet.widget.statusLine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the widgets and tiles show, how it's stored, and how widget buttons open the app. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WidgetStateTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    private val hp = DiscoveredPrinter(
        key = "192.168.1.20",
        endpoints = listOf(
            Endpoint(Transport.IPP, "HP OfficeJet Pro 9010", "192.168.1.20", 631, mapOf("ty" to "HP OfficeJet Pro 9010 series", "rp" to "ipp/print"))
        )
    )

    private val inks = listOf(
        Marker("black ink", 70, listOf("#000000"), "ink-cartridge"),
        Marker("yellow ink", 6, listOf("#FFFF00"), "ink-cartridge")
    )

    private fun facts(state: String? = "Idle", reasons: String? = null, markers: List<Marker> = inks) = PrinterFacts(
        httpUrl = "http://192.168.1.20:631/ipp/print", printerUri = "ipp://192.168.1.20:631/ipp/print",
        name = null, model = null, state = state, reasons = reasons, formats = listOf("application/pdf"),
        color = true, duplex = true, markers = markers
    )

    @Before
    fun setUp() {
        WidgetStore.reset(app)
        PrintJobs.reset()
    }

    @Test
    fun theSnapshotSurvivesStorage() {
        val s = WidgetSnapshot.forPrinter(hp, WidgetSnapshot()).withFacts(facts(), now = 1234)
        val back = WidgetSnapshot.fromJson(s.toJson())
        assertEquals(s, back)
        assertEquals("ipp/print", back.pathHint)
        assertEquals("192.168.1.20", back.host)
        assertEquals(1234, back.checkedAt)
        // Unreadable data starts afresh instead of crashing a widget.
        assertEquals(WidgetSnapshot(), WidgetSnapshot.fromJson("{not json"))
        assertEquals(WidgetSnapshot(), WidgetSnapshot.fromJson(null))
    }

    @Test
    fun statusAnswersBecomeWidgetStates() {
        val base = WidgetSnapshot.forPrinter(hp, WidgetSnapshot())
        assertEquals(GlanceState.READY, base.withFacts(facts()).state)
        assertEquals("Yellow ink low · 6% left", base.withFacts(facts()).detail)
        assertEquals(GlanceState.PRINTING, base.withFacts(facts(state = "Printing")).state)
        assertEquals(GlanceState.ATTENTION, base.withFacts(facts(reasons = "media-jam-error")).state)
        assertEquals(GlanceState.ATTENTION, base.withFacts(facts(state = "Stopped")).state)
        val silent = base.withFacts(facts()).withFacts(null)
        assertEquals(GlanceState.NOT_RESPONDING, silent.state)
        assertEquals("the last ink levels stay", inks, silent.markers)
        assertEquals(inks, base.withFacts(facts()).withFacts(facts(markers = emptyList())).markers)
    }

    @Test
    fun choosingAnotherPrinterForgetsTheOldOnesInk() {
        val old = WidgetSnapshot.forPrinter(hp, WidgetSnapshot()).withFacts(facts())
        val other = DemoPrinters.list[0].copy(isDemo = false, key = "192.168.1.42")
        val next = WidgetSnapshot.forPrinter(other, old)
        assertEquals("192.168.1.42", next.printerKey)
        assertTrue(next.markers.isEmpty())
        assertEquals(GlanceState.NO_PRINTER, next.state)
    }

    @Test
    fun appStatusAndJobsUpdateTheStore() {
        PrinterWidgets.onStatus(app, hp, facts())
        assertEquals(GlanceState.READY, WidgetStore.read(app).state)
        assertEquals("HP OfficeJet Pro 9010 series", WidgetStore.read(app).printerName)

        val job = JobState(1, "Holiday.pdf", "HP OfficeJet Pro 9010 series", JobStage.Preparing(2, 5))
        PrinterWidgets.onJob(app, job)
        WidgetStore.read(app).let {
            assertTrue(it.jobRunning)
            assertEquals(GlanceState.PRINTING, it.state)
            assertEquals("Printing Holiday.pdf · 2/5", statusLine(it))
        }

        PrinterWidgets.onJob(app, job.copy(stage = JobStage.Done(PrintResult.Failure("Out of paper"))))
        WidgetStore.read(app).let {
            assertFalse(it.jobRunning)
            assertTrue(it.jobFailed)
            assertEquals("Ready", statusLine(it))
            // The ink warning comes before the last job.
            assertEquals("Yellow ink low · 6% left", detailLine(it))
        }

        // Demo printers never reach the widgets.
        PrinterWidgets.onStatus(app, DemoPrinters.list[1], DemoInk.facts(DemoPrinters.list[1]))
        assertEquals("HP OfficeJet Pro 9010 series", WidgetStore.read(app).printerName)
    }

    @Test
    fun withoutAPrinterTheWidgetSaysWhatToDo() {
        val s = WidgetSnapshot()
        assertEquals("No printer", statusLine(s))
        assertEquals("Open PrintJet to choose one", detailLine(s))
        assertEquals("PrintJet", PrintTileService.subtitle(s))
    }

    @Test
    fun tileSubtitles() {
        val ready = WidgetSnapshot.forPrinter(hp, WidgetSnapshot()).withFacts(facts())
        assertEquals("Ink low", PrintTileService.subtitle(ready))
        assertEquals("Ready", PrintTileService.subtitle(ready.withFacts(facts(markers = listOf(inks[0])))))
        assertEquals("Printing", PrintTileService.subtitle(ready.copy(jobRunning = true)))
        assertEquals("Not on Wi-Fi", PrintTileService.subtitle(ready.copy(state = GlanceState.NOT_ON_WIFI)))
    }

    @Test
    fun widgetButtonsOpenTheAppOnTheirAction() {
        for (a in QuickAction.entries) {
            val i = a.intent(app)
            assertEquals(MainActivity::class.java.name, i.component?.className)
            assertEquals(a, QuickAction.from(i))
            // Reaches the running PrintJet even with its photo picker on top, not a second copy.
            val flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            assertEquals(flags, i.flags and flags)
        }
        assertNull(QuickAction.from(Intent(Intent.ACTION_MAIN)))
        assertNull(QuickAction.from(null))

        val model = AppModel(app)
        assertTrue(model.openIntent(QuickAction.TEST_PAGE.intent(app)))
        assertEquals(QuickAction.TEST_PAGE, model.quickAction.value)
        assertNull("a quick action opens no document by itself", model.document.value)
    }

    @Test
    fun theWorkerWithoutAPrinterJustRedraws() = runBlocking {
        val worker = TestListenableWorkerBuilder<WidgetWorker>(app).build()
        assertEquals(ListenableWorker.Result.success(), worker.doWork())
        assertFalse(PrinterWidgets.anyPlaced(app))
    }

    @Test
    fun aJobCutOffByProcessDeathIsClearedWhenTheAppAsksAgain() {
        // The snapshot from before Android stopped PrintJet mid-job; this process runs no job.
        WidgetStore.update(app) {
            WidgetSnapshot.forPrinter(hp, it).withFacts(facts())
                .copy(job = "Printing Holiday.pdf", jobRunning = true, state = GlanceState.PRINTING)
        }
        assertFalse(PrintJobs.running)
        // Reopened, the app's status answer says nothing about jobs, and the printer doesn't answer.
        PrinterWidgets.onStatus(app, hp, null)
        WidgetStore.read(app).let {
            assertFalse(it.jobRunning)
            assertNull(it.job)
            assertTrue(it.state != GlanceState.PRINTING)
        }
    }

    @Test
    fun theWorkerClearsAJobCutOffByProcessDeath() = runBlocking {
        // A printer that refuses at once (nothing listens on port 9 here), so either branch runs fast.
        WidgetStore.update(app) {
            WidgetSnapshot.forPrinter(hp, it).copy(host = "127.0.0.1", port = 9, job = "Printing Holiday.pdf", jobRunning = true)
        }
        val worker = TestListenableWorkerBuilder<WidgetWorker>(app).build()
        assertEquals(ListenableWorker.Result.success(), worker.doWork())
        WidgetStore.read(app).let {
            assertFalse(it.jobRunning)
            assertNull(it.job)
            assertTrue(it.state == GlanceState.NOT_RESPONDING || it.state == GlanceState.NOT_ON_WIFI)
        }
    }

    @Test
    fun theShortStatusSaysWhatNeedsDoing() {
        val base = WidgetSnapshot.forPrinter(hp, WidgetSnapshot())
        assertEquals("Out of paper", shortStatusLine(base.withFacts(facts(reasons = "media-empty-error", markers = emptyList()))))
        assertEquals("Ready", shortStatusLine(base.withFacts(facts(markers = emptyList()))))
        assertEquals("Printing Holiday.pdf", shortStatusLine(base.withFacts(facts()).copy(job = "Printing Holiday.pdf", jobRunning = true)))
        assertEquals("Not on Wi-Fi", shortStatusLine(base.withFacts(facts()).copy(state = GlanceState.NOT_ON_WIFI)))
        assertEquals("No printer", shortStatusLine(WidgetSnapshot()))
        // A "-report" reason is information only: the widget doesn't call the printer stuck.
        assertEquals(GlanceState.READY, base.withFacts(facts(reasons = "media-empty-report", markers = emptyList())).state)
    }

    @Test
    fun theStatusCheckRunsWithoutAnInternetConnection() {
        // CONNECTED would wait for validated internet: never on a Wi-Fi whose internet is down,
        // and never with no network, where the widget should say "Not on Wi-Fi" instead.
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        WidgetWorker.schedule(app)
        val periodic = WorkManager.getInstance(app).getWorkInfosForUniqueWork(WidgetWorker.PERIODIC).get()
        assertEquals(1, periodic.size)
        // With nothing to wait for, the test WorkManager may already be running it.
        assertTrue(periodic[0].state in setOf(WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING))
        assertEquals(NetworkType.NOT_REQUIRED, periodic[0].constraints.requiredNetworkType)
        WidgetWorker.cancel(app)
        assertTrue(WorkManager.getInstance(app).getWorkInfosForUniqueWork(WidgetWorker.PERIODIC).get().all { it.state == WorkInfo.State.CANCELLED })
    }
}
