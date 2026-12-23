package app.printjet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Live Update's progress bar: segments per page, then per part, always within its max. */
class LiveUpdateTest {

    @Test
    fun connectingIsIndeterminate() {
        val p = LiveUpdate.plan(JobStage.Connecting)
        assertTrue(p.indeterminate)
    }

    @Test
    fun preparingShowsOneSegmentPerPage() {
        val p = LiveUpdate.plan(JobStage.Preparing(page = 3, of = 5))
        assertEquals(List(5) { 1 }, p.segments)
        assertEquals(2, p.progress) // pages 1 and 2 are done
        assertFalse(p.indeterminate)
    }

    @Test
    fun aLongDocumentIsOneSmoothSegment() {
        val p = LiveUpdate.plan(JobStage.Preparing(page = 41, of = 120))
        assertEquals(listOf(120), p.segments)
        assertEquals(40, p.progress)
    }

    @Test
    fun printingCountsSheetsWhenThePrinterDoes() {
        assertTrue("the printer doesn't count", LiveUpdate.plan(JobStage.Printing(null, 3)).indeterminate)
        val p = LiveUpdate.plan(JobStage.Printing(1, 3))
        assertEquals(List(3) { 1 }, p.segments)
        assertEquals(1, p.progress)
        assertFalse(p.indeterminate)
        val long = LiveUpdate.plan(JobStage.Printing(5, 40))
        assertEquals(listOf(40), long.segments)
        assertEquals(5, long.progress)
        assertEquals("never past the end", 3, LiveUpdate.plan(JobStage.Printing(7, 3)).progress)
    }

    @Test
    fun sendingOneFileFillsByPercent() {
        val p = LiveUpdate.plan(JobStage.Sending(40))
        assertEquals(listOf(100), p.segments)
        assertEquals(40, p.progress)
    }

    @Test
    fun sendingSeveralPartsHasASegmentEach() {
        val p = LiveUpdate.plan(JobStage.Sending(percent = 50, part = 2, parts = 3))
        assertEquals(listOf(100, 100, 100), p.segments)
        assertEquals(150, p.progress)
    }

    @Test
    fun oddValuesStayInsideTheBar() {
        for (stage in listOf(
            JobStage.Preparing(page = 9, of = 5),
            JobStage.Preparing(page = 0, of = 0),
            JobStage.Sending(percent = 140, part = 5, parts = 3),
            JobStage.Sending(percent = -5),
            JobStage.TurnOver(sheets = 3),
            JobStage.Done(PrintResult.Success("ok"))
        )) {
            val p = LiveUpdate.plan(stage)
            assertTrue("$stage: ${p.progress} of ${p.max}", p.progress in 0..p.max)
            assertTrue(p.segments.all { it > 0 })
        }
    }

    @Test
    fun sideOneOutIsAFullBar() {
        val p = LiveUpdate.plan(JobStage.TurnOver(sheets = 2))
        assertEquals(p.max, p.progress)
        assertFalse(p.indeterminate)
    }

    @Test
    fun sideTwoHasItsOwnTitle() {
        val job = JobState(1, "Report.pdf", "HP OfficeJet", JobStage.Preparing(1, 3))
        assertEquals("Printing Report.pdf on HP OfficeJet", JobNotifications.ongoingTitle(job))
        assertEquals("Printing side 2 of Report.pdf", JobNotifications.ongoingTitle(job.copy(side = 2)))
    }

    @Test
    fun androidDrawsAtMostTenSegments() {
        // Notification.ProgressStyle merges more than 10 segments into one; plan for that.
        assertEquals(10, LiveUpdate.plan(JobStage.Preparing(page = 1, of = 10)).segments.size)
        assertEquals(listOf(11), LiveUpdate.plan(JobStage.Preparing(page = 4, of = 11)).segments)
        // Twelve photos sent one by one: one smooth bar for the whole job, not 0-100% twelve times.
        val twelve = LiveUpdate.plan(JobStage.Sending(percent = 30, part = 2, parts = 12))
        assertEquals(listOf(1200), twelve.segments)
        assertEquals(130, twelve.progress)
    }

    @Test
    fun theChipCountsPartsWhenAJobIsSentInParts() {
        assertEquals("2/5", JobNotifications.chipText(JobStage.Preparing(2, 5)))
        assertEquals("40%", JobNotifications.chipText(JobStage.Sending(40)))
        // Each part's percent restarts at 0, so a 3-photo job would show 100% three times.
        assertEquals("2/3", JobNotifications.chipText(JobStage.Sending(100, part = 2, parts = 3)))
        assertEquals(null, JobNotifications.chipText(JobStage.Connecting))
    }
}
