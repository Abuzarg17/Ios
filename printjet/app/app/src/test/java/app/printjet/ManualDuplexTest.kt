package app.printjet

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.printjet.files.ItemLock
import app.printjet.files.Library
import app.printjet.lock.LOCKED_DOCUMENT
import app.printjet.ui.BacksActions
import app.printjet.ui.Unlock
import app.printjet.widget.PrinterWidgets
import app.printjet.widget.WidgetStore
import app.printjet.widget.statusLine
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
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

/**
 * Two-sided by hand through the foreground service: side 1, the turn-over pause with its
 * notification buttons, side 2 after PrintJet's process is gone, and Skip.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ManualDuplexTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val nm get() = shadowOf(app.getSystemService(NotificationManager::class.java))
    /** The Canon demo printer has no duplex unit. */
    private val printer = DemoPrinters.list[2]
    private val settings = PrintSettings(sides = TwoSided.MANUAL)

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
            val f = File(app.cacheDir, "duplex-$i.png")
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

    /** Prints side 1 of a 3-page document and returns the turn-over notification. */
    private fun printSideOne(on: DiscoveredPrinter = printer, settings: PrintSettings = this.settings): Notification {
        val doc = photos(3)
        assertTrue(PrintJobs.start(app, on, doc, listOf(0, 1, 2), settings))
        doc.close()
        val controller = runService(shadowOf(app).nextStartedService)
        waitFor("turn over") { PrintJobs.state.value?.stage is JobStage.TurnOver }
        assertEquals(2, (PrintJobs.state.value?.stage as JobStage.TurnOver).sheets)
        // The job posts its end to the main thread just after the stage changes.
        waitFor("the service to leave the foreground while waiting") { shadowOf(controller.get()).isForegroundStopped }
        assertTrue(shadowOf(controller.get()).isStoppedBySelf)
        assertFalse("a new job may start while side 2 waits", PrintJobs.running)
        return nm.getNotification(JobNotifications.ID_RESULT)
    }

    @Test
    fun sideTwoPrintsFromTheNotificationAfterTheProcessIsGone() {
        val turn = printSideOne()
        assertEquals("Turn the stack over", turn.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(listOf("Skip", "Print side 2"), turn.actions.map { it.title.toString() })
        assertTrue("nothing in Activity until both sides are done", PrintStore(app).history().isEmpty())
        val pending = ManualDuplex.current(app)!!
        assertEquals(2, pending.sheets)
        assertEquals(3, pending.pages)

        // PrintJet's process is killed: only what is on disk is left.
        PrintJobs.reset()
        ManualDuplex.forget()
        assertEquals(pending, ManualDuplex.current(app))

        val action = shadowOf(turn.actions[1].actionIntent)
        assertTrue("starts the foreground service", action.isForegroundService)
        runService(action.savedIntent, 2)
        val job = PrintJobs.state.value!!
        assertEquals(2, job.side)
        assertNull("the turn-over notification goes", nm.getNotification(JobNotifications.ID_RESULT))
        waitFor("side 2") { PrintJobs.state.value?.stage is JobStage.Done }
        val done = PrintJobs.state.value!!.stage as JobStage.Done
        assertEquals(PrintResult.Success("Both sides printed on ${printer.title}."), done.result)
        assertNull("nothing waits any more", ManualDuplex.current(app))
        assertEquals(1, PrintStore(app).history().size)
        assertEquals(3, PrintStore(app).history()[0].pages)
        assertEquals("Printed on ${printer.title}", nm.getNotification(JobNotifications.ID_RESULT).extras.getString(Notification.EXTRA_TITLE))
    }

    /** Side 1 of a job made from [name] in My files is out. [locked]: it has a PIN. */
    private fun waiting(name: String, locked: Boolean): PendingBacks {
        val library = Library.of(app)
        val file = File(app.cacheDir, "$name.txt").apply { writeText("made up") }
        val doc = runBlocking { library.add(file) { if (locked) it.copy(lock = ItemLock("kept", false)) else it } }
        printSideOne()
        val p = ManualDuplex.current(app)!!.let { it.copy(title = if (locked) LOCKED_DOCUMENT else it.title, from = listOf(doc.id)) }
        ManualDuplex.keep(app, p)
        return p
    }

    private fun lockIt(p: PendingBacks) = runBlocking { Library.of(app).update(p.from.single()) { it.copy(lock = ItemLock("kept", false)) } }

    @Test
    fun sideTwoOfAPrivateDocumentOpensPrintJetAlsoAfterTheProcessIsGone() {
        val p = waiting("Contract", locked = true)
        PrintJobs.reset()
        ManualDuplex.forget()
        for (n in listOf(
            JobNotifications.turnOver(app, ManualDuplex.current(app)!!),
            JobNotifications.result(app, JobState(p.jobId, p.title, p.printerName, JobStage.Connecting, side = 2, from = p.from), PrintResult.Failure("Out of paper"), retrySide2 = true)
        )) {
            val action = shadowOf(n.actions.last().actionIntent)
            assertTrue("a screen, which can ask for the PIN", action.isActivityIntent)
            assertEquals(JobNotifications.ACTION_SIDE_2, action.savedIntent.action)
            assertEquals(p.jobId, action.savedIntent.getLongExtra(JobNotifications.EXTRA_SIDE_2_OF, 0))
            assertFalse("no name", "Contract" in n.extras.toString() + n.extras.getString(Notification.EXTRA_BIG_TEXT) + n.extras.getString(Notification.EXTRA_TEXT))
        }
        // It lost its PIN since: it was private when side 1 was printed.
        runBlocking { Library.of(app).update(p.from.single()) { it.copy(lock = null) } }
        assertTrue(shadowOf(JobNotifications.printSide2Intent(app)).isActivityIntent)
    }

    @Test
    fun anOldNotificationDoesNotPrintSideTwoOfWhatIsPrivateNow() {
        val p = waiting("Letter", locked = false)
        val old = shadowOf(JobNotifications.turnOver(app, p).actions[1].actionIntent)
        assertTrue("not private: it prints at once", old.isForegroundService)
        lockIt(p)
        app.getSystemService(NotificationManager::class.java).cancelAll()
        val before = PrintJobs.state.value
        val service = shadowOf(runService(old.savedIntent, 2).get())
        waitFor("the service to stop") { service.isStoppedBySelf }
        assertEquals("nothing was started", before, PrintJobs.state.value)
        assertEquals("it goes on waiting", p.jobId, ManualDuplex.current(app)?.jobId)
        val new = nm.getNotification(JobNotifications.ID_RESULT)
        assertTrue("the new one opens PrintJet", shadowOf(new.actions[1].actionIntent).isActivityIntent)
        // From the app, after the PIN, it prints.
        assertTrue(ManualDuplex.printSide2(app))
        runService(shadowOf(app).nextStartedService, 3)
        waitFor("side 2") { PrintJobs.state.value?.stage is JobStage.Done }
        assertNull(ManualDuplex.current(app))
    }

    @Test
    fun aSecondTapDoesNotPrintSideTwoTwice() {
        val turn = printSideOne()
        val intent = shadowOf(turn.actions[1].actionIntent).savedIntent
        runService(intent, 2)
        val first = PrintJobs.state.value!!.id
        runService(intent, 3)
        assertEquals("the second tap found side 2 already going", first, PrintJobs.state.value!!.id)
        waitFor("side 2") { PrintJobs.state.value?.stage is JobStage.Done }
        Thread.sleep(300)
        ShadowLooper.idleMainLooper()
        assertEquals(1, PrintStore(app).history().size)
    }

    @Test
    fun aSecondTapKeepsTheServiceRunningUntilSideTwoIsDone() {
        val turn = printSideOne()
        val intent = shadowOf(turn.actions[1].actionIntent).savedIntent
        val controller = runService(intent, 2)
        val service = shadowOf(controller.get())
        // On a phone the same service gets the second tap (the same intent), as a newer start.
        controller.startCommand(0, 3)
        ShadowLooper.idleMainLooper()
        assertFalse("a stray start must not stop the service mid-job", service.isStoppedBySelf)
        assertFalse(service.isForegroundStopped)
        assertEquals(
            "the running job stays in the notification",
            "Printing side 2 of ${PrintJobs.state.value!!.title}",
            service.lastForegroundNotification.extras.getString(Notification.EXTRA_TITLE)
        )
        waitFor("side 2") { PrintJobs.state.value?.stage is JobStage.Done }
        waitFor("the service to stop") { service.isStoppedBySelf }
        assertEquals("stops with its newest start", 3, service.stopSelfId)
        assertTrue(service.isForegroundStopped)
    }

    @Test
    fun theAppStartsSideTwo() {
        printSideOne()
        assertTrue(ManualDuplex.printSide2(app))
        assertFalse("not twice", ManualDuplex.printSide2(app))
        val job = PrintJobs.state.value!!
        assertEquals(2, job.side)
        val intent = shadowOf(app).nextStartedService
        assertEquals(PrintJobService.ACTION_PRINT_BACKS, intent.action)
        runService(intent, 2)
        assertEquals("the service took the job the app set up", job.id, PrintJobs.state.value!!.id)
        waitFor("side 2") { PrintJobs.state.value?.stage is JobStage.Done }
        assertNull(ManualDuplex.current(app))
    }

    @Test
    fun sideTwoSkippedBeforeTheServiceStartsDoesNotHangTheApp() {
        printSideOne()
        assertTrue(ManualDuplex.printSide2(app))
        val intent = shadowOf(app).nextStartedService
        // Skip from the notification got in first (it checked before Print side 2 set the job up).
        ManualDuplex.clear(app)
        runService(intent, 2)
        ShadowLooper.idleMainLooper()
        assertTrue(PrintJobs.state.value?.stage is JobStage.Done)
        assertFalse("a new job can start", PrintJobs.running)
    }

    @Test
    fun sideTwoLeftByAKilledProcessIsCleanedUp() {
        val orphan = File(app.filesDir, "pending-backs/123").apply { mkdirs() }
        File(orphan, "side2.pdf").writeText("x")
        ManualDuplex.forget()
        val filling = ManualDuplex.newDir(app, 456)
        assertNull(ManualDuplex.current(app))
        assertFalse("nothing waits on it", orphan.exists())
        assertTrue("a job of this process may still be filling its folder", filling.exists())
    }

    @Test
    fun skipKeepsSideOneOnly() {
        val turn = printSideOne()
        val skip = shadowOf(turn.actions[0].actionIntent).savedIntent
        assertEquals(BacksReceiver.ACTION_SKIP, skip.action)
        BacksReceiver().onReceive(app, skip)
        waitFor("skip") { PrintJobs.state.value?.stage is JobStage.Done }
        assertNull(ManualDuplex.current(app))
        assertEquals(PrintResult.Success("Printed the first side only."), (PrintJobs.state.value!!.stage as JobStage.Done).result)
        assertNull(nm.getNotification(JobNotifications.ID_RESULT))
        assertEquals(1, PrintStore(app).history().size)
        assertFalse(File(app.filesDir, "pending-backs").exists())
    }

    /**
     * The Home Screen widgets follow a real job (sent to a printer on 127.0.0.1) through side 1,
     * the wait to turn the stack over, and side 2.
     */
    @Test
    fun theWidgetsFollowBothSidesOfARealJob() {
        FakeIppPrinter().use { fake ->
            val office = fake.printer()
            val small = settings.copy(paper = Paper.PHOTO_4X6)
            // Side 1 held at the printer: the widgets show the job running.
            fake.hold = CountDownLatch(1)
            fake.printJobArrived = CountDownLatch(1)
            val doc = photos(3)
            assertTrue(PrintJobs.start(app, office, doc, listOf(0, 1, 2), small))
            doc.close()
            val controller = runService(shadowOf(app).nextStartedService)
            assertTrue("side 1 reaches the printer", fake.printJobArrived!!.await(15, TimeUnit.SECONDS))
            WidgetStore.read(app).let {
                assertTrue(it.jobRunning)
                assertEquals("Printing 3 photos", it.job)
            }
            fake.hold!!.countDown()
            waitFor("turn over") { PrintJobs.state.value?.stage is JobStage.TurnOver }
            waitFor("the service to stop while side 2 waits") { shadowOf(controller.get()).isStoppedBySelf }
            WidgetStore.read(app).let {
                assertFalse("the printer is free while the stack is turned over", it.jobRunning)
                assertFalse(it.jobFailed)
                assertEquals("Side 2 of 3 photos is waiting", it.job)
            }

            // Side 2, held at the printer too.
            fake.hold = CountDownLatch(1)
            fake.printJobArrived = CountDownLatch(1)
            assertTrue(PrintJobs.startBacks(app))
            runService(shadowOf(app).nextStartedService, 2)
            assertTrue("side 2 reaches the printer", fake.printJobArrived!!.await(15, TimeUnit.SECONDS))
            WidgetStore.read(app).let {
                assertTrue(it.jobRunning)
                assertEquals("Printing side 2 of 3 photos", it.job)
            }
            fake.hold!!.countDown()
            waitFor("side 2") { PrintJobs.state.value?.stage is JobStage.Done }
            assertEquals(PrintResult.Success("Both sides printed on ${office.title}."), (PrintJobs.state.value!!.stage as JobStage.Done).result)
            WidgetStore.read(app).let {
                assertFalse(it.jobRunning)
                assertEquals("Printed 3 photos", it.job)
            }
            assertEquals("side 1 and side 2", 2, fake.printJobs)
        }
        // Side 2 while it prepares pages, as the widget's status line shows it.
        val side2 = JobState(9, "3 photos", "Office printer", JobStage.Preparing(1, 2), side = 2)
        PrinterWidgets.onJob(app, side2)
        assertEquals("Printing side 2 of 3 photos · 1/2", statusLine(WidgetStore.read(app)))
    }

    /**
     * Skip on a real printer's job ends it. The runner keeps side 2 under its own id (its
     * folder's), so Skip used to leave the job waiting for ever: the job screen stayed on "Side 1
     * printed" with both buttons off. Demo jobs, which every other test here uses, were keyed right.
     */
    @Test
    fun skippingSideTwoOfARealJobEndsIt() {
        FakeIppPrinter().use { fake ->
            printSideOne(fake.printer(), settings.copy(paper = Paper.PHOTO_4X6))
            val job = PrintJobs.state.value!!
            val kept = ManualDuplex.current(app)!!
            // Skip side 2 on the job screen.
            BacksActions(app, CoroutineScope(Dispatchers.IO), Unlock { _, then -> then() }).skip()
            waitFor("side 2 to be dropped") { ManualDuplex.current(app) == null }
            waitFor("the job to end") { PrintJobs.state.value?.stage is JobStage.Done }
            assertEquals(PrintResult.Success("Printed the first side only."), (PrintJobs.state.value!!.stage as JobStage.Done).result)
            assertEquals(job.id, PrintJobs.state.value!!.id)
            assertEquals("side 2 is kept under the job's own id", job.id, kept.jobId)
            assertEquals("side 2 was never sent", 1, fake.printJobs)
        }
    }

    @Test
    fun skippingSideTwoOfARealJobTellsTheWidgets() {
        FakeIppPrinter().use { fake ->
            val turn = printSideOne(fake.printer(), settings.copy(paper = Paper.PHOTO_4X6))
            BacksReceiver().onReceive(app, shadowOf(turn.actions[0].actionIntent).savedIntent)
            waitFor("skip") { ManualDuplex.current(app) == null && WidgetStore.read(app).job != "Side 2 of 3 photos is waiting" }
            WidgetStore.read(app).let {
                assertFalse(it.jobRunning)
                assertEquals("Printed side 1 of 3 photos", it.job)
            }
            assertEquals("side 2 was never sent", 1, fake.printJobs)
        }
    }

    /** A demo printer sends nothing, so neither side, nor Skip, shows on the Home Screen widgets. */
    @Test
    fun demoJobsNeverReachTheWidgets() {
        printSideOne()
        assertNull("side 1 of a demo job", WidgetStore.read(app).job)
        assertTrue(PrintJobs.startBacks(app))
        runService(shadowOf(app).nextStartedService, 2)
        waitFor("side 2") { PrintJobs.state.value?.stage is JobStage.Done }
        assertNull("side 2 of a demo job", WidgetStore.read(app).job)

        val turn = printSideOne()
        BacksReceiver().onReceive(app, shadowOf(turn.actions[0].actionIntent).savedIntent)
        waitFor("skip") { ManualDuplex.current(app) == null && PrintJobs.state.value?.stage is JobStage.Done }
        Thread.sleep(100)
        assertNull("Skip on a demo job", WidgetStore.read(app).job)
    }

    @Test
    fun aPendingSideTwoIsRecordedAndRead() {
        val p = PendingBacks(
            jobId = 7, title = "Report", printerKey = "k", printerName = "HP", httpUrl = "http://h:631/ipp/print",
            printerUri = "ipp://h:631/ipp/print", mime = "application/pdf", files = listOf("/x/side2.pdf"),
            options = JobOptions(color = false, sides = Sides.ONE_SIDED, mediaType = "stationery", mediaSize = 21000 to 29700, quality = 5),
            sheets = 4, pages = 7, flip = FlipEdge.SHORT, booklet = false
        )
        assertEquals(p, PendingBacks.fromJson(p.toJson()))
        assertNull(PendingBacks.fromJson("{"))
        assertEquals("Turn it over left-to-right, like a page in a book.", ManualDuplex.steps(p)[2])
        assertEquals("Turn it over left-to-right, like a page in a book.", ManualDuplex.steps(p.copy(booklet = true))[2])
    }

    @Test
    fun aPendingSideTwoKeepsEveryJobOption() {
        // Side 2 is read back from disk, so each option side 1 was sent with must survive it,
        // print-scaling too: without it side 2 of an actual-size job could be shrunk.
        val all = JobOptions(
            copies = 2, color = false, sides = Sides.ONE_SIDED, media = "na_index-4x6_4x6in", mediaType = "photographic",
            mediaSize = 10160 to 15240, quality = 5, documentHandling = "separate-documents-collated-copies",
            colorModeKeyword = "process-monochrome", scaling = "none"
        )
        JobOptions::class.java.declaredFields.filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }.forEach { f ->
            f.isAccessible = true
            assertNotNull("set ${f.name} in this test", f.get(all))
        }
        val p = PendingBacks(
            jobId = 8, title = "Passport photos", printerKey = "k", printerName = "HP", httpUrl = "http://h:631/ipp/print",
            printerUri = "ipp://h:631/ipp/print", mime = "image/jpeg", files = listOf("/x/side2-0.jpg"),
            options = all, sheets = 1, pages = 2, flip = FlipEdge.LONG, booklet = false
        )
        assertEquals(all, PendingBacks.fromJson(p.toJson())!!.options)
    }

    /**
     * The turn-over step and the backs' 180° turn together must give the binding asked for.
     * Turning the stack left-to-right keeps the front's top edge leading into the printer;
     * top-to-bottom swaps it, which is the same as turning the backs 180°. Long-edge binding
     * wants the back's top on the front's top edge, short-edge (and booklets, folded across
     * the paper's long side) the opposite edge.
     */
    @Test
    fun theStepsAndTheTurnedBacksGiveTheChosenBinding() {
        val portrait = { _: Int -> 595.0 to 842.0 }
        for ((s, shortEdge) in listOf(
            PrintSettings(sides = TwoSided.MANUAL, flip = FlipEdge.LONG) to false,
            PrintSettings(sides = TwoSided.MANUAL, flip = FlipEdge.SHORT) to true,
            PrintSettings(layout = Layout.BOOKLET) to true
        )) {
            val plan = Imposition.plan(Imposition.faces((0 until 4).toList(), portrait, s), s, printerDuplex = false)
            assertTrue(plan.isManual)
            val p = PendingBacks(
                jobId = 1, title = "t", printerKey = "k", printerName = "p", httpUrl = "", printerUri = "", mime = "",
                files = emptyList(), options = JobOptions(), sheets = plan.passes[0].size, pages = 4,
                flip = if (s.layout == Layout.BOOKLET) FlipEdge.SHORT else s.flip, booklet = s.layout == Layout.BOOKLET
            )
            val leftToRight = "left-to-right" in ManualDuplex.steps(p)[2]
            val turned = plan.passes[1].first().rotated180
            val backTopOnFrontTop = leftToRight != turned
            assertEquals("${s.layout} ${s.flip}", !shortEdge, backTopOnFrontTop)
        }
    }

    @Test
    fun onePageByHandHasNothingToTurnOver() {
        val doc = photos(1)
        val one = PrintRunner.plan(doc, listOf(0), settings, null, duplex = false, format = OutputFormat.PDF)
        assertFalse("no blank side 2 to wait for", one.isManual)
        assertEquals(listOf(listOf(listOf(0))), one.passes.map { pass -> pass.map { f -> f.placements.map { it.item } } })
        assertEquals(1, one.sheets)
        val copies = PrintRunner.plan(doc, listOf(0), settings.copy(copies = 2), null, duplex = false, format = OutputFormat.PDF)
        assertTrue(!copies.isManual && copies.passes.single().size == 2 && copies.sheets == 2)

        // Through the service: the job finishes without stopping to turn over.
        assertTrue(PrintJobs.start(app, printer, doc, listOf(0), settings))
        doc.close()
        runService(shadowOf(app).nextStartedService)
        waitFor("done") { PrintJobs.state.value?.stage is JobStage.Done }
        assertNull(ManualDuplex.current(app))
    }

    /**
     * Four pages at 9 to a sheet, two-sided by hand: one sheet with nothing on its back. It prints
     * on one side and finishes, as one page by hand does: no turn-over, no side 2 to print or skip.
     */
    @Test
    fun fourPagesNineToASheetByHandHaveNothingToTurnOver() {
        val doc = photos(4)
        val nineUp = settings.copy(layout = Layout.UP9, paper = Paper.PHOTO_4X6)
        val pages = listOf(0, 1, 2, 3)
        for (format in listOf(OutputFormat.PDF, OutputFormat.PWG, OutputFormat.JPEG)) {
            val plan = PrintRunner.plan(doc, pages, nineUp, null, duplex = false, format = format)
            assertFalse("$format", plan.isManual)
            assertEquals(TwoSided.ONE, plan.sides)
            assertEquals(listOf(listOf(pages)), plan.passes.map { pass -> pass.map { f -> f.placements.map { it.item } } })
            assertEquals(1, plan.sheets)
            val copies = PrintRunner.plan(doc, pages, nineUp.copy(copies = 2), null, duplex = false, format = format)
            assertTrue("$format, 2 copies", !copies.isManual && copies.passes.single().size == 2 && copies.sheets == 2)
        }

        // Through the service, to a printer: one job, and the job is over.
        FakeIppPrinter().use { fake ->
            assertTrue(PrintJobs.start(app, fake.printer(), doc, pages, nineUp))
            doc.close()
            runService(shadowOf(app).nextStartedService)
            var turnedOver = false
            waitFor("done") {
                turnedOver = turnedOver || PrintJobs.state.value?.stage is JobStage.TurnOver
                PrintJobs.state.value?.stage is JobStage.Done
            }
            assertFalse("never stopped to turn over", turnedOver)
            assertTrue((PrintJobs.state.value!!.stage as JobStage.Done).result is PrintResult.Success)
            assertNull("no side 2 kept", ManualDuplex.current(app))
            assertEquals("one job, one side", 1, fake.printJobs)
            assertEquals("Printed on ${fake.printer().title}", nm.getNotification(JobNotifications.ID_RESULT).extras.getString(Notification.EXTRA_TITLE))
            assertEquals(1, PrintStore(app).history().size)
        }
    }

    @Test
    fun jpegJobsCantUseThePrintersDuplex() {
        val doc = photos(3)
        val both = settings.copy(sides = TwoSided.PRINTER)
        val pdf = PrintRunner.plan(doc, listOf(0, 1, 2), both, null, duplex = true, format = OutputFormat.PDF)
        assertEquals(FlipEdge.LONG, pdf.printerDuplex)
        // One JPEG job per side: the printer would print every side on its own sheet.
        val jpeg = PrintRunner.plan(doc, listOf(0, 1, 2), both, null, duplex = true, format = OutputFormat.JPEG)
        assertTrue("turned over by hand instead", jpeg.isManual)
        doc.close()
    }

    @Test
    fun aBlackAndWhitePrinterGetsGreyPages() {
        assertFalse(PrintRunner.forPrinter(PrintSettings(color = true), printerColor = false).color)
        assertTrue(PrintRunner.forPrinter(PrintSettings(color = true), printerColor = null).color)
        assertFalse(PrintRunner.forPrinter(PrintSettings(color = false), printerColor = true).color)
    }

    @Test
    fun theRunnersPlanSplitsTheSides() {
        // PdfDocument has no Robolectric support, so the files themselves are left to the phone.
        val doc = photos(3)
        val plan = PrintRunner.plan(doc, listOf(0, 1, 2), settings, null, duplex = false, format = OutputFormat.PDF)
        assertTrue(plan.isManual)
        assertEquals(listOf(listOf(), listOf(1)), plan.passes[1].map { f -> f.placements.map { it.item } })
        doc.close()
    }
}
