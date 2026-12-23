package app.printjet

import app.printjet.FakeIppPrinter.Companion.OP_CANCEL_JOB
import app.printjet.FakeIppPrinter.Companion.OP_CREATE_JOB
import app.printjet.FakeIppPrinter.Companion.OP_GET_JOBS
import app.printjet.FakeIppPrinter.Companion.OP_GET_JOB_ATTRIBUTES
import app.printjet.FakeIppPrinter.Companion.OP_PRINT_JOB
import app.printjet.FakeIppPrinter.Companion.OP_SEND_DOCUMENT
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Cancel print against a printer on 127.0.0.1: the upload, or the wait for the printer's answer,
 * ends at once, and the job the printer made is cancelled by its job-id (Cancel-Job), or found
 * with Get-Jobs when the printer hadn't named it yet.
 */
class IppCancelTest {

    private val files = mutableListOf<File>()

    @After
    fun cleanUp() {
        files.forEach { it.delete() }
        // A later fake printer may get this one's port: its job-ids are not PrintJet's.
        IppJobs.forgetNamed()
    }

    /** 32 MB: more than the sockets between here and the printer hold, so a printer that stops reading stops the upload. */
    private fun big(): File = File.createTempFile("cancel", ".pwg").also { f ->
        files += f
        RandomAccessFile(f, "rw").use { it.setLength(32L shl 20) }
    }

    private fun small(): File = File.createTempFile("cancel", ".pwg").also { f ->
        files += f
        f.writeBytes(ByteArray(4096) { it.toByte() })
    }

    /** A send on a thread of its own, as the runner does it. */
    private class Send(block: (onProgress: (Int) -> Unit) -> PrintResult) {
        @Volatile var result: PrintResult? = null
        @Volatile var error: Throwable? = null
        @Volatile var percent = -1
        private val thread = Thread {
            try {
                result = block { percent = it }
            } catch (t: Throwable) {
                error = t
            }
        }.apply {
            isDaemon = true
            start()
        }

        fun ended(ms: Long): Boolean {
            thread.join(ms)
            return !thread.isAlive
        }

        /** Waits until the upload is stuck: the printer stopped reading and the sockets are full. */
        fun stuck() {
            var last = -2
            val end = System.currentTimeMillis() + 10_000
            while (System.currentTimeMillis() < end) {
                Thread.sleep(250)
                val now = percent
                if (now in 0..99 && now == last) return
                last = now
            }
            fail("the upload never got stuck (at $percent%)")
        }
    }

    private fun send(fake: FakeIppPrinter, control: JobControl, doc: File, name: String = "Report") =
        Send { progress -> IppPrinter.sendFile(fake.target(), Raster.PWG, doc, name, JobOptions(), control, progress) }

    private val cancelledJob = PrintResult.Cancelled("The printer cancelled the job. Pages it already received may still come out.")

    @Test
    fun cancelMidUploadEndsItAtOnceAndCancelsTheJobCreateJobNamed() {
        FakeIppPrinter().use { fake ->
            fake.operationsSupported = FakeIppPrinter.EVERYWHERE
            fake.stallAfter = 64 * 1024
            fake.stalled = CountDownLatch(1)
            val control = JobControl()
            val run = send(fake, control, big())
            assertTrue("the upload starts", fake.stalled!!.await(10, TimeUnit.SECONDS))
            // Blocked in a write that only closing the connection can end.
            run.stuck()
            assertTrue(control.cancel())
            assertTrue("the upload ends at once", run.ended(3_000))
            assertTrue("${run.result} ${run.error}", run.error is JobCancelledException)
            assertEquals("Create-Job named the job before the pages went", listOf(100), control.printerJobs().map { it.id })

            assertEquals(cancelledJob, PrinterStop.result(control))
            val cancel = fake.requests(OP_CANCEL_JOB).single()
            assertEquals(100, cancel.jobId)
            assertEquals(listOf(fake.target().printerUri), cancel.attributes["printer-uri"])
            assertEquals(listOf("PrintJet"), cancel.attributes["requesting-user-name"])
            assertEquals(JobInfo.JOB_CANCELED, fake.jobs[100]!!.state)
            assertEquals(listOf(OP_CREATE_JOB, OP_SEND_DOCUMENT), fake.operations.take(2))
            assertFalse("the document never arrived whole", fake.requests(OP_SEND_DOCUMENT).single().complete)
            assertTrue("no Get-Jobs needed: the job-id was known", fake.requests(OP_GET_JOBS).isEmpty())
            assertTrue(fake.requests(OP_PRINT_JOB).isEmpty())
        }
    }

    @Test
    fun cancelWhileThePrinterHoldsItsAnswerCancelsTheJobByItsId() {
        FakeIppPrinter().use { fake ->
            fake.operationsSupported = FakeIppPrinter.EVERYWHERE
            fake.hold = CountDownLatch(1)
            fake.documentArrived = CountDownLatch(1)
            val control = JobControl()
            val run = send(fake, control, small())
            assertTrue(fake.documentArrived!!.await(10, TimeUnit.SECONDS))
            assertTrue(control.cancel())
            assertTrue("the wait for the printer's answer ends at once", run.ended(3_000))
            assertTrue("${run.result} ${run.error}", run.error is JobCancelledException)
            assertEquals(cancelledJob, PrinterStop.result(control))
            assertEquals(listOf(100), fake.requests(OP_CANCEL_JOB).map { it.jobId })
            assertTrue(fake.requests(OP_SEND_DOCUMENT).single().complete)
            fake.hold!!.countDown()
        }
    }

    /** What [cancelAtAnyMomentIsACancelAndNoError] meets now and then, every time. */
    @Test
    fun aDisconnectThatFailsAfterTheAnswerChangesNothing() {
        val before = System.getProperty("java.protocol.handler.pkgs")
        System.setProperty("java.protocol.handler.pkgs", "app.printjet.testproto")
        try {
            assertEquals(500, IppPrinter.post("twice://printer", ByteArray(1), 1_000, 1_000).httpCode)
        } finally {
            if (before == null) System.clearProperty("java.protocol.handler.pkgs") else System.setProperty("java.protocol.handler.pkgs", before)
        }
    }

    @Test
    fun cancelAtAnyMomentIsACancelAndNoError() {
        FakeIppPrinter().use { fake ->
            fake.operationsSupported = FakeIppPrinter.EVERYWHERE
            val doc = small()
            // Around the moment when the document has gone and the wait for the answer begins.
            repeat(ROUNDS) { round ->
                fake.hold = CountDownLatch(1)
                val control = JobControl()
                val gone = CountDownLatch(1)
                val run = Send { IppPrinter.sendFile(fake.target(), Raster.PWG, doc, "Report", JobOptions(), control) { if (it == 100) gone.countDown() } }
                assertTrue(gone.await(10, TimeUnit.SECONDS))
                val until = System.nanoTime() + round * 10_000L
                while (System.nanoTime() < until) Thread.onSpinWait()
                control.cancel()
                assertTrue(run.ended(3_000))
                assertTrue("round $round: ${run.result} ${run.error?.stackTraceToString()}", run.error is JobCancelledException)
                fake.hold!!.countDown()
            }
        }
    }

    @Test
    fun cancelWhileItPrintsSaysHowManySheetsCameOut() {
        FakeIppPrinter().use { fake ->
            fake.operationsSupported = FakeIppPrinter.EVERYWHERE
            fake.stateAfterDocument = 5
            fake.sheetsAfterDocument = 3
            val control = JobControl().apply { scope = JobControl.Scope(sheets = 6, printer = "Office printer") }
            val sent = IppPrinter.sendFile(fake.target(), Raster.PWG, small(), "Report", JobOptions(), control)
            assertTrue(sent.toString(), sent is PrintResult.Success)
            assertTrue(control.cancel())
            assertEquals(
                PrintResult.Cancelled("Stopped after 3 of 6 sheets. A sheet that's already printing may still come out."),
                PrinterStop.result(control)
            )
            assertEquals(JobInfo.JOB_CANCELED, fake.jobs[100]!!.state)
        }
    }

    /** While the printer prints: a printer slow to say how far it is doesn't hold Cancel up. */
    @Test
    fun cancelWhileThePrinterIsSlowToAnswerEndsAtOnce() {
        FakeIppPrinter().use { fake ->
            fake.operationsSupported = FakeIppPrinter.EVERYWHERE
            fake.stateAfterDocument = 5
            val control = JobControl().apply { scope = JobControl.Scope(sheets = 2, printer = "Office printer") }
            val sent = IppPrinter.sendFile(fake.target(), Raster.PWG, small(), "Report", JobOptions(), control)
            val hold = CountDownLatch(1)
            fake.holdJobAttributes = hold
            fake.jobAttributesArrived = CountDownLatch(1)
            val stages = java.util.concurrent.CopyOnWriteArrayList<JobStage>()
            val run = Send { PrintRunner.watch(control, sent) { stages += it } }
            assertTrue("the printer is asked how far it is", fake.jobAttributesArrived!!.await(10, TimeUnit.SECONDS))
            fake.holdJobAttributes = null
            assertTrue(control.cancel())
            assertTrue("Cancel doesn't wait for the printer's answer", run.ended(2_000))
            assertEquals(cancelledJob, run.result)
            assertEquals(listOf(100), fake.requests(OP_CANCEL_JOB).map { it.jobId })
            assertEquals(JobStage.Printing(null, 2), stages.first())
            hold.countDown()
        }
    }

    /** Closing the connection doesn't always make the request fail: an answer that says nothing can still come. */
    @Test
    fun anAnswerThatSaysNothingAfterCancelDoesNotEndTheCancel() {
        FakeIppPrinter().use { fake ->
            fake.operationsSupported = FakeIppPrinter.EVERYWHERE
            fake.stateAfterDocument = 5
            val control = JobControl().apply { scope = JobControl.Scope(sheets = 2, printer = "Office printer") }
            val sent = IppPrinter.sendFile(fake.target(), Raster.PWG, small(), "Report", JobOptions(), control)
            // Runs before the connection is closed, and holds that back until the answer is in.
            val close = CountDownLatch(1)
            control.listen { close.await(10, TimeUnit.SECONDS) }
            val hold = CountDownLatch(1)
            fake.holdJobAttributes = hold
            fake.jobAttributesArrived = CountDownLatch(1)
            val run = Send { PrintRunner.watch(control, sent) {} }
            assertTrue(fake.jobAttributesArrived!!.await(10, TimeUnit.SECONDS))
            fake.holdJobAttributes = null
            fake.jobAttributesStatus = 0x0500
            assertTrue(control.cancel())
            hold.countDown()
            assertTrue(run.ended(5_000))
            close.countDown()
            assertEquals(cancelledJob, run.result)
            assertEquals(listOf(100), fake.requests(OP_CANCEL_JOB).map { it.jobId })
        }
    }

    @Test
    fun aPrintJobCutMidUploadIsFoundWithGetJobsAndCancelled() {
        FakeIppPrinter().use { fake ->
            // No operations listed: Print-Job, which names the job only in its answer.
            fake.stallAfter = 64 * 1024
            fake.stalled = CountDownLatch(1)
            val control = JobControl()
            val run = send(fake, control, big(), name = "Holiday photos")
            assertTrue(fake.stalled!!.await(10, TimeUnit.SECONDS))
            run.stuck()
            assertTrue(control.cancel())
            assertTrue(run.ended(3_000))
            assertTrue("${run.result} ${run.error}", run.error is JobCancelledException)
            assertTrue("no job-id yet", control.printerJobs().isEmpty())
            assertEquals("Holiday photos", control.unnamed()?.name)

            assertEquals(cancelledJob, PrinterStop.result(control))
            val getJobs = fake.requests(OP_GET_JOBS).single().attributes
            assertEquals(listOf("not-completed"), getJobs["which-jobs"])
            assertEquals("my-jobs", listOf("1"), getJobs["my-jobs"])
            assertEquals(listOf("PrintJet"), getJobs["requesting-user-name"])
            assertEquals(listOf(100), fake.requests(OP_CANCEL_JOB).map { it.jobId })
            assertEquals(JobInfo.JOB_CANCELED, fake.jobs[100]!!.state)
        }
    }

    /**
     * The same document sent again while the first copy still prints, and the second cancelled
     * before the printer named it: Get-Jobs lists only the first, which is not the one to cancel.
     */
    @Test
    fun cancellingTheSecondSendLeavesTheFirstPrinting() {
        FakeIppPrinter().use { fake ->
            // Print-Job, which names a job only in its answer.
            fake.printJobGivesId = true
            fake.stateAfterDocument = 5
            val first = JobControl()
            assertTrue(IppPrinter.sendFile(fake.target(), Raster.PWG, small(), "Report", JobOptions(), first) is PrintResult.Success)
            assertEquals(listOf(100), first.printerJobs().map { it.id })

            fake.stallAfter = 64 * 1024
            fake.stalled = CountDownLatch(1)
            val second = JobControl()
            val run = send(fake, second, big())
            assertTrue(fake.stalled!!.await(10, TimeUnit.SECONDS))
            run.stuck()
            assertTrue(second.cancel())
            assertTrue(run.ended(3_000))
            // The printer threw the half-sent job away.
            fake.jobs[101]!!.state = JobInfo.JOB_ABORTED
            assertEquals(
                PrintResult.Cancelled("Stopped sending. Pages the printer already received may still come out."),
                PrinterStop.result(second)
            )
            assertTrue("the first job is not cancelled", fake.requests(OP_CANCEL_JOB).isEmpty())
            assertEquals(5, fake.jobs[100]!!.state)
        }
    }

    @Test
    fun anUploadThePrinterThrewAwayIsSaidToBeStopped() {
        FakeIppPrinter().use { fake ->
            fake.stallAfter = 64 * 1024
            fake.stalled = CountDownLatch(1)
            val control = JobControl()
            val run = send(fake, control, big())
            assertTrue(fake.stalled!!.await(10, TimeUnit.SECONDS))
            run.stuck()
            assertTrue(control.cancel())
            assertTrue(run.ended(3_000))
            // The printer dropped the half-sent job itself: Get-Jobs no longer lists it.
            fake.jobs[100]!!.state = JobInfo.JOB_ABORTED
            assertEquals(
                PrintResult.Cancelled("Stopped sending. Pages the printer already received may still come out."),
                PrinterStop.result(control)
            )
            assertTrue("nothing to cancel", fake.requests(OP_CANCEL_JOB).isEmpty())
        }
    }

    @Test
    fun aPrinterThatTurnsCreateJobDownGetsPrintJob() {
        // server-error-operation-not-supported, and a printer whose Create-Job has an error of its own.
        for (status in listOf(0x0501, 0x0500)) FakeIppPrinter().use { fake ->
            fake.operationsSupported = FakeIppPrinter.EVERYWHERE
            fake.createJobStatus = status
            fake.printJobGivesId = true
            val control = JobControl()
            val result = IppPrinter.sendFile(fake.target(), Raster.PWG, small(), "Report", JobOptions(), control)
            assertEquals(PrintResult.Success("The printer accepted the job (successful-ok). It should come out in a moment."), result)
            assertEquals(listOf(OP_CREATE_JOB, OP_PRINT_JOB), fake.operations.toList())
            assertTrue(fake.requests(OP_PRINT_JOB).single().has("Report"))
            assertEquals("the job Print-Job made, for Cancel print", listOf(100), control.printerJobs().map { it.id })
            assertNull(control.unnamed())
        }
    }

    /** Busy or not accepting jobs: Print-Job would get the same answer after the whole upload. */
    @Test
    fun aBusyPrinterIsNotSentTheJobByPrintJobToo() {
        val answers = mapOf(0x0507 to "printer busy", 0x0506 to "not accepting jobs")
        for ((status, name) in answers) FakeIppPrinter().use { fake ->
            fake.operationsSupported = FakeIppPrinter.EVERYWHERE
            fake.createJobStatus = status
            val control = JobControl()
            val result = IppPrinter.sendFile(fake.target(), Raster.PWG, small(), "Report", JobOptions(), control)
            assertEquals(PrintResult.Failure("The printer rejected the job: $name (0x%04X).".format(status)), result)
            assertEquals(listOf(OP_CREATE_JOB), fake.operations.toList())
            assertNull(control.unnamed())
            assertEquals(PrintResult.Cancelled("Nothing was sent to the printer."), PrinterStop.result(control))
        }
    }

    @Test
    fun aPrinterThatTurnsTheDocumentDownLosesTheEmptyJobAndGetsPrintJob() {
        FakeIppPrinter().use { fake ->
            fake.operationsSupported = FakeIppPrinter.EVERYWHERE
            fake.sendDocumentStatus = 0x040A // client-error-document-format-not-supported
            fake.printJobGivesId = true
            val control = JobControl()
            val result = IppPrinter.sendFile(fake.target(), Raster.PWG, small(), "Report", JobOptions(), control)
            assertTrue(result.toString(), result is PrintResult.Success)
            assertEquals(
                listOf(OP_CREATE_JOB, OP_SEND_DOCUMENT, OP_CANCEL_JOB, OP_PRINT_JOB),
                fake.operations.filter { it != OP_GET_JOB_ATTRIBUTES }
            )
            assertEquals("the empty job is cancelled", 100, fake.requests(OP_CANCEL_JOB).single().jobId)
            assertEquals(JobInfo.JOB_CANCELED, fake.jobs[100]!!.state)
            assertEquals("only the job that has the pages is left to Cancel print", listOf(101), control.printerJobs().map { it.id })
        }
    }

    /**
     * The document went whole, then the printer said busy, not accepting jobs, or that the job was
     * cancelled there meanwhile: Print-Job would only send it all again, to the same answer, or
     * print what someone stopped at the printer.
     */
    @Test
    fun aDocumentTurnedDownAsBusyIsNotSentAgainByPrintJob() {
        val answers = mapOf(0x0507 to "printer busy", 0x0506 to "not accepting jobs", 0x0508 to "job cancelled")
        for ((status, name) in answers) FakeIppPrinter().use { fake ->
            fake.operationsSupported = FakeIppPrinter.EVERYWHERE
            fake.sendDocumentStatus = status
            fake.printJobGivesId = true
            val control = JobControl()
            val result = IppPrinter.sendFile(fake.target(), Raster.PWG, small(), "Report", JobOptions(), control)
            assertEquals(PrintResult.Failure("The printer rejected the job: $name (0x%04X).".format(status)), result)
            assertEquals(
                "one upload",
                listOf(OP_CREATE_JOB, OP_SEND_DOCUMENT, OP_CANCEL_JOB),
                fake.operations.filter { it != OP_GET_JOB_ATTRIBUTES }
            )
            assertEquals("the empty job is cancelled", JobInfo.JOB_CANCELED, fake.jobs[100]!!.state)
        }
    }

    /**
     * The whole document went, then the answer was lost (a printer that closes the connection
     * instead, Wi-Fi that drops, an answer later than the wait): the job has every page and
     * prints, as it did by Print-Job. Only an upload that broke part-way leaves a job to drop.
     */
    @Test
    fun aJobWithEveryPageIsNotCancelledWhenOnlyTheAnswerIsLost() {
        FakeIppPrinter().use { fake ->
            fake.operationsSupported = FakeIppPrinter.EVERYWHERE
            fake.stateAfterDocument = 5
            fake.hangUpAfterDocument = true
            val control = JobControl()
            val result = IppPrinter.sendFile(fake.target(), Raster.PWG, small(), "Report", JobOptions(), control)
            assertTrue(result.toString(), (result as PrintResult.Failure).message.startsWith("Couldn't reach the printer at "))
            assertTrue(fake.requests(OP_SEND_DOCUMENT).single().complete)
            assertTrue("no Cancel-Job", fake.requests(OP_CANCEL_JOB).isEmpty())
            assertEquals("the job prints on", 5, fake.jobs[100]!!.state)
            assertTrue("sent once", fake.requests(OP_PRINT_JOB).isEmpty())
        }
        FakeIppPrinter().use { fake ->
            fake.operationsSupported = FakeIppPrinter.EVERYWHERE
            fake.hangUpAfter = 64 * 1024
            val control = JobControl()
            val result = IppPrinter.sendFile(fake.target(), Raster.PWG, big(), "Report", JobOptions(), control)
            assertTrue(result.toString(), (result as PrintResult.Failure).message.startsWith("Couldn't reach the printer at "))
            assertFalse(fake.requests(OP_SEND_DOCUMENT).single().complete)
            assertEquals("the half-sent job is dropped", 100, fake.requests(OP_CANCEL_JOB).single().jobId)
            assertEquals(JobInfo.JOB_CANCELED, fake.jobs[100]!!.state)
        }
    }

    @Test
    fun aJobThatFinishedAsCancelReachedItHasPrinted() {
        FakeIppPrinter().use { fake ->
            fake.operationsSupported = FakeIppPrinter.EVERYWHERE
            fake.sheetsAfterDocument = 2
            val control = JobControl().apply { scope = JobControl.Scope(sheets = 2, printer = "Office printer") }
            assertTrue(IppPrinter.sendFile(fake.target(), Raster.PWG, small(), "Report", JobOptions(), control) is PrintResult.Success)
            assertTrue(control.cancel())
            // client-error-not-possible: the job was completed. That is no error.
            assertEquals(PrintResult.Success("The printer had already printed it.", printed = true), PrinterStop.result(control))
            control.scope = control.scope.copy(part = StopPart.SIDE_TWO)
            assertEquals(PrintResult.Success("Both sides printed on Office printer.", printed = true), PrinterStop.result(control))
            control.scope = control.scope.copy(part = StopPart.TURN_OVER)
            assertEquals(PrintResult.Cancelled("Side 1 had already printed. Side 2 won't print."), PrinterStop.result(control))
            assertEquals(JobInfo.JOB_COMPLETED, fake.jobs[100]!!.state)
        }
    }

    @Test
    fun aPrinterSwitchedOffMidCancelIsSaidSoAtOnce() {
        FakeIppPrinter().use { fake ->
            fake.operationsSupported = FakeIppPrinter.EVERYWHERE
            fake.stallAfter = 64 * 1024
            fake.stalled = CountDownLatch(1)
            val control = JobControl()
            val run = send(fake, control, big())
            assertTrue(fake.stalled!!.await(10, TimeUnit.SECONDS))
            run.stuck()
            fake.goAway()
            assertTrue(control.cancel())
            assertTrue(run.ended(3_000))
            val started = System.nanoTime()
            assertEquals(
                PrintResult.Cancelled("The printer didn't answer. If pages keep coming out, press Cancel on the printer."),
                PrinterStop.result(control)
            )
            assertTrue("no wait for a printer that is gone", System.nanoTime() - started < 3_000_000_000L)
        }
    }

    @Test
    fun aJobCancelledBeforeItIsSentSendsNothing() {
        FakeIppPrinter().use { fake ->
            fake.operationsSupported = FakeIppPrinter.EVERYWHERE
            val control = JobControl()
            assertTrue(control.cancel())
            try {
                IppPrinter.sendFile(fake.target(), Raster.PWG, small(), "Report", JobOptions(), control)
                fail("sent after Cancel print")
            } catch (e: JobCancelledException) {
                // expected
            }
            assertNull("no job in flight to look for", control.unnamed())
            assertEquals(PrintResult.Cancelled("Nothing was sent to the printer."), PrinterStop.result(control))
            assertTrue(fake.operations.isEmpty())
        }
    }

    /** A job in parts (one JPEG per sheet): the parts that printed count whole, the cancelled one not. */
    @Test
    fun aJobInPartsCountsThePartsThatPrinted() {
        FakeIppPrinter().use { fake ->
            fake.jobs[100] = FakeIppPrinter.Job(100, "Photos (1/3)", "PrintJet").apply { state = JobInfo.JOB_COMPLETED }
            fake.jobs[101] = FakeIppPrinter.Job(101, "Photos (2/3)", "PrintJet").apply { state = 5 }
            val t = fake.target()
            val report = PrinterStop.stop(
                listOf(100, 101).map { PrinterJob(t.httpUrl, t.printerUri, it, "Photos") }, null, perJob = 1
            )
            assertEquals(StopReport(StopReport.Kind.STOPPED, sheetsDone = 1), report)
            assertEquals("Stopped after 1 of 3 sheets. A sheet that's already printing may still come out.", report.message(StopPart.WHOLE, 3))
            assertEquals(JobInfo.JOB_COMPLETED, fake.jobs[100]!!.state)
            assertEquals(JobInfo.JOB_CANCELED, fake.jobs[101]!!.state)
        }
    }

    @Test
    fun cancelHappensOnceAndClosesWhatIsOpen() {
        val control = JobControl()
        val closed = CountDownLatch(1)
        val heard = CountDownLatch(2)
        val open = control.whileOpen { closed.countDown(); heard.countDown() }
        control.listen { heard.countDown() }
        val shut = control.whileOpen { fail("closed after it was done with") }
        shut.close()
        assertTrue(control.cancel())
        assertFalse("a second Cancel print does nothing", control.cancel())
        assertTrue("the connection is closed, on a thread of its own", closed.await(2, TimeUnit.SECONDS))
        assertTrue(heard.await(2, TimeUnit.SECONDS))
        open.close()
        try {
            control.whileOpen {}
            fail("nothing new is opened after Cancel print")
        } catch (e: JobCancelledException) {
            // expected
        }
        try {
            control.inFlight(UnnamedJob("http://h/p", "ipp://h/p", "Report"))
            fail("no job is sent after Cancel print")
        } catch (e: JobCancelledException) {
            // expected
        }
        control.listen { fail("heard twice") }.close()
        assertTrue(control.cancelled)
        assertFalse(control.released)
    }

    @Test
    fun aJobThePrinterTookWithoutAJobIdIsLookedForByName() {
        val control = JobControl()
        val job = UnnamedJob("http://h/p", "ipp://h/p", "Report")
        control.inFlight(job)
        control.answered(null, accepted = true)
        assertEquals(listOf(job), control.anonymous())
        assertNull(control.unnamed())
        control.inFlight(job)
        control.answered(null, accepted = false)
        assertEquals("a refused job is nothing to cancel", listOf(job), control.anonymous())
        val named = PrinterJob("http://h/p", "ipp://h/p", 5, "Report")
        control.answered(named)
        control.answered(named)
        assertEquals(listOf(named), control.printerJobs())
        control.forget(named)
        assertTrue(control.printerJobs().isEmpty())
    }

    @Test
    fun whatThePrintCancelledScreenSays() {
        val counted = StopReport(StopReport.Kind.STOPPED, sheetsDone = 3)
        val stopped = StopReport(StopReport.Kind.STOPPED)
        val nothing = StopReport(StopReport.Kind.NOTHING_SENT)
        val finished = StopReport(StopReport.Kind.FINISHED)
        assertEquals("Stopped after 3 of 6 sheets. A sheet that's already printing may still come out.", counted.message(StopPart.WHOLE, 6))
        assertEquals("every sheet out is no stop part-way", stopped.message(StopPart.WHOLE, 3), counted.message(StopPart.WHOLE, 3))
        assertEquals("The printer cancelled the job. Pages it already received may still come out.", stopped.message(StopPart.WHOLE, 6))
        assertEquals("Nothing was sent to the printer.", nothing.message(StopPart.WHOLE, 6))
        assertEquals("Nothing was sent to the printer.", nothing.message(StopPart.SIDE_ONE, 6))
        assertEquals(
            "Stopped after 3 of 6 sheets. A sheet that's already printing may still come out. Side 2 won't print.",
            counted.message(StopPart.SIDE_ONE, 6)
        )
        assertEquals("The printer stopped side 1 after 3 of 6 sheets. Side 2 won't print.", counted.message(StopPart.TURN_OVER, 6))
        assertEquals("The printer cancelled the rest of side 1. Side 2 won't print.", stopped.message(StopPart.TURN_OVER, 6))
        assertEquals("Side 1 had already printed. Side 2 won't print.", finished.message(StopPart.TURN_OVER, 6))
        assertEquals("Side 2 won't print.", nothing.message(StopPart.TURN_OVER, 6))
        assertEquals("Side 1 is printed. Side 2 was stopped before anything was sent.", nothing.message(StopPart.SIDE_TWO, 6))
        assertEquals(
            "Side 1 is printed. The printer cancelled the job. Pages it already received may still come out.",
            stopped.message(StopPart.SIDE_TWO, 6)
        )
        assertEquals("Both sides had already printed.", finished.message(StopPart.SIDE_TWO, 6))
        assertEquals(
            "The printer didn't cancel the job (not authorized). To stop it, press Cancel on the printer.",
            StopReport(StopReport.Kind.REFUSED, why = "not authorized").message(StopPart.WHOLE, null)
        )
        assertEquals(
            "The printer says it can't stop the job now. If pages keep coming out, press Cancel on the printer.",
            StopReport(StopReport.Kind.NOT_POSSIBLE).message(StopPart.WHOLE, null)
        )
        assertTrue(finished.printedAnyway(StopPart.WHOLE))
        assertTrue(finished.printedAnyway(StopPart.SIDE_TWO))
        assertFalse("side 2 still won't print", finished.printedAnyway(StopPart.TURN_OVER))
        assertFalse(finished.printedAnyway(StopPart.SIDE_ONE))
        assertFalse(stopped.printedAnyway(StopPart.WHOLE))
    }

    private companion object {
        const val ROUNDS = 100
    }
}
