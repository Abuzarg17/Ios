package app.printjet

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The IPP requests around a job, byte for byte (RFC 8011): Create-Job, Send-Document,
 * Cancel-Job, Get-Jobs and Get-Job-Attributes; and reading the printer's answers.
 */
class IppJobsTest {

    private val uri = "ipp://h/p"

    /** An attribute as RFC 8010 lays it out: tag, name length, name, value length, value. */
    private fun attr(tag: Int, name: String, value: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply {
            writeByte(tag)
            writeShort(name.length)
            writeBytes(name)
            writeShort(value.size)
            write(value)
        }
        return out.toByteArray()
    }

    private fun text(tag: Int, name: String, value: String) = attr(tag, name, value.toByteArray(Charsets.UTF_8))
    private fun int(name: String, value: Int) = attr(0x21, name, byteArrayOf((value ushr 24).toByte(), (value ushr 16).toByte(), (value ushr 8).toByte(), value.toByte()))
    private fun bool(name: String, value: Boolean) = attr(0x22, name, byteArrayOf(if (value) 1 else 0))

    /** Version, operation, request-id 1, the operation group with charset and language first. */
    private fun head(op: Int, version: Int = 0x0101): ByteArray =
        byteArrayOf((version shr 8).toByte(), version.toByte(), (op shr 8).toByte(), op.toByte(), 0, 0, 0, 1, 0x01) +
            text(0x47, "attributes-charset", "utf-8") + text(0x48, "attributes-natural-language", "en")

    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun cancelJobIsTheRfcRequest() {
        // Written out by hand: charset and language first, then the target (printer-uri and
        // job-id as an integer) and the user who sent the job.
        val expected = hex(
            "0101" + "0008" + "00000001" + "01" +
                "47" + "0012" + "617474726962757465732d63686172736574" + "0005" + "7574662d38" +
                "48" + "001b" + "617474726962757465732d6e61747572616c2d6c616e6775616765" + "0002" + "656e" +
                "45" + "000b" + "7072696e7465722d757269" + "0009" + "6970703a2f2f682f70" +
                "21" + "0006" + "6a6f622d6964" + "0004" + "0000007b" +
                "42" + "0014" + "72657175657374696e672d757365722d6e616d65" + "0008" + "5072696e744a6574" +
                "03"
        )
        assertArrayEquals(expected, IppJobs.cancelJobRequest(0x0101, uri, 123))
        // IPP/2.0 differs only in the version.
        val two = IppJobs.cancelJobRequest(0x0200, uri, 123)
        assertEquals(2, two[0].toInt())
        assertArrayEquals(expected.copyOfRange(2, expected.size), two.copyOfRange(2, two.size))
    }

    @Test
    fun sendDocumentNamesTheJobAndIsTheLastDocument() {
        val expected = head(0x0006) +
            text(0x45, "printer-uri", uri) +
            int("job-id", 7) +
            text(0x42, "requesting-user-name", "PrintJet") +
            text(0x49, "document-format", "image/pwg-raster") +
            bool("last-document", true) +
            byteArrayOf(0x03)
        assertArrayEquals(expected, IppJobs.sendDocumentRequest(0x0101, uri, 7, "image/pwg-raster"))
    }

    @Test
    fun createJobIsPrintJobWithoutTheDocumentFormat() {
        val options = JobOptions(copies = 2, color = false, sides = Sides.ONE_SIDED, media = "iso_a4_210x297mm")
        val operation = text(0x45, "printer-uri", uri) +
            text(0x42, "requesting-user-name", "PrintJet") +
            text(0x42, "job-name", "Holiday")
        val template = byteArrayOf(0x02) +
            int("copies", 2) +
            text(0x44, "media", "iso_a4_210x297mm") +
            text(0x44, "sides", "one-sided") +
            text(0x44, "print-color-mode", "monochrome") +
            byteArrayOf(0x03)
        assertArrayEquals(head(0x0005) + operation + template, IppPrinter.createJobRequest(0x0101, uri, "Holiday", options))
        // Print-Job, as before: the same, with document-format after the job-name.
        assertArrayEquals(
            head(0x0002) + operation + text(0x49, "document-format", "image/urf") + template,
            IppPrinter.buildRequest(0x0101, uri, "image/urf", "Holiday", options)
        )
    }

    @Test
    fun getJobsAsksForPrintJetsUnfinishedJobs() {
        val expected = head(0x000A) +
            text(0x45, "printer-uri", uri) +
            text(0x42, "requesting-user-name", "PrintJet") +
            text(0x44, "which-jobs", "not-completed") +
            bool("my-jobs", true) +
            text(0x44, "requested-attributes", "job-id") +
            text(0x44, "", "job-name") +
            text(0x44, "", "job-state") +
            text(0x44, "", "job-originating-user-name") +
            byteArrayOf(0x03)
        assertArrayEquals(expected, IppJobs.getJobsRequest(0x0101, uri))
    }

    @Test
    fun getJobAttributesAsksHowFarTheJobIs() {
        val expected = head(0x0009) +
            text(0x45, "printer-uri", uri) +
            int("job-id", 42) +
            text(0x42, "requesting-user-name", "PrintJet") +
            text(0x44, "requested-attributes", "job-id") +
            text(0x44, "", "job-state") +
            text(0x44, "", "job-state-reasons") +
            text(0x44, "", "job-media-sheets-completed") +
            text(0x44, "", "job-impressions-completed") +
            byteArrayOf(0x03)
        assertArrayEquals(expected, IppJobs.getJobAttributesRequest(0x0101, uri, 42))
    }

    /** An answer: status, the operation group, then [groups] (each starting with its tag). */
    private fun answer(status: Int, vararg groups: ByteArray): ByteArray =
        byteArrayOf(0x02, 0x00, (status shr 8).toByte(), status.toByte(), 0, 0, 0, 1, 0x01) +
            text(0x47, "attributes-charset", "utf-8") + text(0x48, "attributes-natural-language", "en") +
            groups.fold(ByteArray(0)) { acc, g -> acc + g } + byteArrayOf(0x03)

    private fun job(id: Int, name: String, user: String, state: Int, sheets: Int? = null) = byteArrayOf(0x02) +
        int("job-id", id) +
        text(0x42, "job-name", name) +
        text(0x42, "job-originating-user-name", user) +
        attr(0x23, "job-state", byteArrayOf(0, 0, 0, state.toByte())) +
        (sheets?.let { int("job-media-sheets-completed", it) } ?: ByteArray(0))

    @Test
    fun aGetJobsAnswerIsOneJobPerGroup() {
        val body = answer(0, job(5, "Holiday", "PrintJet", 5, sheets = 2), job(6, "Report", "anna", 3))
        val jobs = IppJobs.jobs(body)
        assertEquals(2, jobs.size)
        assertEquals(JobInfo(5, "Holiday", "PrintJet", 5, 2, null), jobs[0])
        assertEquals(JobInfo(6, "Report", "anna", 3, null, null), jobs[1])
        assertEquals("a Create-Job answer's job-id", 5, IppJobs.jobId(answer(0, job(5, "Holiday", "PrintJet", 4))))
        assertNull("no job group, no job", IppJobs.jobId(answer(0)))
    }

    @Test
    fun aCollectionInAnAnswerDoesNotLeakIntoTheJob() {
        // media-col { media-size { x-dimension } }: its members are not attributes of the job.
        val col = byteArrayOf(0x02) +
            int("job-id", 9) +
            attr(0x34, "media-col", ByteArray(0)) +
            text(0x4A, "", "media-size") + attr(0x34, "", ByteArray(0)) +
            text(0x4A, "", "job-id") + int("", 77) +
            attr(0x37, "", ByteArray(0)) +
            attr(0x37, "", ByteArray(0)) +
            attr(0x23, "job-state", byteArrayOf(0, 0, 0, 9))
        val info = IppJobs.job(answer(0, col))!!
        assertEquals(9, info.id)
        assertEquals(JobInfo.JOB_COMPLETED, info.state)
        assertTrue(info.finished)
    }

    @Test
    fun theNewestUnfinishedJobOfThatNameIsPicked() {
        val jobs = listOf(
            JobInfo(10, "Holiday", "PrintJet", 9, null, null), // finished
            JobInfo(11, "Holiday", "PrintJet", 5, null, null),
            JobInfo(12, "Holiday", "anna", 5, null, null), // someone else's
            JobInfo(13, "Report", "PrintJet", 5, null, null), // another document
            JobInfo(14, "Holi", "PrintJet", 3, null, null), // the printer shortened the name
            JobInfo(15, "", "", 3, null, null) // can't tell whose
        )
        assertEquals(14, IppJobs.newestJob(jobs, "Holiday"))
        assertEquals(11, IppJobs.newestJob(jobs.filter { it.id != 14 }, "Holiday"))
        assertNull(IppJobs.newestJob(jobs.take(1), "Holiday"))
        assertNull("never another user's", IppJobs.newestJob(listOf(jobs[2]), "Holiday"))
        assertNull("never one that can't be told apart", IppJobs.newestJob(listOf(jobs[5]), "Holiday"))
        assertEquals("a printer that doesn't say whose: the name decides", 16, IppJobs.newestJob(listOf(JobInfo(16, "Holiday", null, 5, null, null)), "Holiday"))
        assertEquals("never one another job of PrintJet's knows by its id", 11, IppJobs.newestJob(jobs, "Holiday", except = setOf(14)))
    }

    @Test
    fun operationsSupportedComeFromTheAnswer() {
        val printer = byteArrayOf(0x04) +
            text(0x49, "document-format-supported", "image/pwg-raster") +
            attr(0x23, "operations-supported", byteArrayOf(0, 0, 0, 2)) +
            attr(0x23, "", byteArrayOf(0, 0, 0, 5)) +
            attr(0x23, "", byteArrayOf(0, 0, 0, 6)) +
            attr(0x23, "", byteArrayOf(0, 0, 0, 8))
        val facts = IppQuery.facts("http://h/p", uri, answer(0, printer))!!
        assertEquals(listOf(2, 5, 6, 8), facts.operations)
        val target = IppPrinter.Target("http://h/p", uri, facts.formats, facts.operations)
        assertTrue(target.createsJobs)
        assertFalse("Create-Job without Send-Document is no use", target.copy(operations = listOf(2, 5)).createsJobs)
        assertFalse("not listed: Print-Job, as before", target.copy(operations = emptyList()).createsJobs)
        assertTrue("PrintJet asks for it", String(IppQuery.request(uri), Charsets.ISO_8859_1).contains("operations-supported"))
    }

    @Test
    fun sheetsComeFromSheetsOrSides() {
        assertEquals(3, JobInfo(1, null, null, 5, 3, 6).sheetsDone(twoSided = true))
        assertEquals(3, JobInfo(1, null, null, 5, null, 3).sheetsDone())
        assertEquals("two sides to a sheet", 2, JobInfo(1, null, null, 5, null, 3).sheetsDone(twoSided = true))
        assertNull(JobInfo(1, null, null, 5, null, null).sheetsDone())
    }
}
