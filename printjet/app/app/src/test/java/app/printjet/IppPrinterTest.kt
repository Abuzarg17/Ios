package app.printjet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class IppPrinterTest {

    private fun printer(
        rp: String,
        pdl: String,
        transport: Transport = Transport.IPP,
        port: Int = 8631,
        demo: Boolean = false
    ) = DiscoveredPrinter(
        key = "test",
        endpoints = listOf(
            Endpoint(transport, "Test queue", "127.0.0.1", port, mapOf("ty" to "Test queue", "rp" to rp, "pdl" to pdl))
        ),
        isDemo = demo
    )

    private val pdf = """
        %PDF-1.4
        1 0 obj<</Type/Catalog/Pages 2 0 R>>endobj
        2 0 obj<</Type/Pages/Kids[3 0 R]/Count 1>>endobj
        3 0 obj<</Type/Page/Parent 2 0 R/MediaBox[0 0 595 842]>>endobj
        trailer<</Root 1 0 R>>
        %%EOF
    """.trimIndent().toByteArray()

    // These two need a local CUPS queue on 127.0.0.1:8631 and PRINTJET_IPP_TEST=1 (HANDBOOK.md §10).
    private val serverUp = System.getenv("PRINTJET_IPP_TEST") != null

    @Test
    fun cupsAcceptsThePrintJob() {
        assumeTrue(serverUp)
        var sentMime: String? = null
        val result = IppPrinter.printTestPage(printer("printers/testq", "application/pdf")) { mime, _ ->
            sentMime = mime
            pdf
        }
        assertTrue("expected success, got $result", result is PrintResult.Success)
        assertEquals("application/pdf", sentMime)
    }

    @Test
    fun unknownQueueIsReportedNotThrown() {
        assumeTrue(serverUp)
        val result = IppPrinter.printTestPage(printer("printers/does-not-exist", "application/pdf")) { _, _ -> pdf }
        assertTrue("expected failure, got $result", result is PrintResult.Failure)
    }

    @Test
    fun unreachablePrinterIsReportedNotThrown() {
        val result = IppPrinter.printTestPage(printer("ipp/print", "application/pdf", port = 1)) { _, _ -> pdf }
        assertTrue("expected failure, got $result", result is PrintResult.Failure)
    }

    @Test
    fun jpegIsChosenWhenPdfIsNotAdvertised() {
        var sentMime: String? = null
        IppPrinter.printTestPage(printer("ipp/print", "image/urf,image/jpeg", port = 1)) { mime, _ ->
            sentMime = mime
            ByteArray(0)
        }
        assertEquals("image/jpeg", sentMime)
    }

    @Test
    fun rasterOnlyPrinterIsBlockedWithAReason() {
        val reason = IppPrinter.unsupportedReason(printer("ipp/print", "image/urf,image/pwg-raster"))
        assertNotNull(reason)
        assertTrue(reason!!.contains("AirPrint raster"))
    }

    @Test
    fun demoPrinterIsBlocked() {
        assertNotNull(IppPrinter.unsupportedReason(printer("ipp/print", "application/pdf", demo = true)))
    }

    @Test
    fun rawPrinterCanStillBeTriedOverIpp() {
        assertNull(IppPrinter.unsupportedReason(printer("", "", transport = Transport.APPSOCKET, port = 9100)))
    }

    @Test
    fun cupsTellsUsItAcceptsPdf() {
        assumeTrue(serverUp)
        val facts = IppPrinter.lookup("127.0.0.1", 8631, "printers/testq")
        assertNotNull(facts)
        assertTrue(facts!!.formats.contains("application/pdf"))
        assertEquals("Idle", facts.state)
    }

    @Test
    fun normalPrinterIsAllowed() {
        assertNull(IppPrinter.unsupportedReason(printer("ipp/print", "application/pdf")))
    }

    @Test
    fun cupsAcceptsADocumentWithJobOptions() {
        assumeTrue(serverUp)
        val result = IppPrinter.printDocument(
            printer("printers/testq", "application/pdf"),
            "application/pdf",
            pdf,
            "Two copies, two-sided",
            JobOptions(copies = 2, color = false, sides = Sides.LONG_EDGE, media = "iso_a4_210x297mm")
        )
        assertTrue("expected success, got $result", result is PrintResult.Success)
    }

    @Test
    fun documentInUnsupportedFormatIsRefusedBeforeSending() {
        val result = IppPrinter.printDocument(printer("ipp/print", "image/urf", port = 1), "application/pdf", pdf, "x")
        assertTrue("expected failure, got $result", result is PrintResult.Failure)
        assertTrue((result as PrintResult.Failure).message.contains("doesn't accept PDF"))
    }
}
