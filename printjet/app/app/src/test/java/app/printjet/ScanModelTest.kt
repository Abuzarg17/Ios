package app.printjet

import android.app.Application
import android.app.ForegroundServiceStartNotAllowedException
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import app.printjet.scan.Escl
import app.printjet.scan.ScanModel
import app.printjet.scan.ScanOptions
import app.printjet.scan.Scanner
import app.printjet.scan.ScannerState
import java.io.ByteArrayOutputStream
import java.util.Collections
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * The Scan and Copy view model against a fake eSCL scanner on localhost: what it sends, the
 * pages it keeps, Cancel, Copy's print job, Try again, and options that follow the scanner.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ScanModelTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var server: FakeHttpServer
    private lateinit var base: String
    private val log = Collections.synchronizedList(mutableListOf<String>())
    private val posted = Collections.synchronizedList(mutableListOf<String>())
    private val pages = ArrayDeque<ByteArray>()
    @Volatile private var capsOk = true
    @Volatile private var busyAnswers = 0
    private val models = mutableListOf<ScanModel>()

    private val status = """<?xml version="1.0" encoding="UTF-8"?>
        <scan:ScannerStatus xmlns:scan="${Escl.SCAN_NS}" xmlns:pwg="${Escl.PWG_NS}">
          <pwg:Version>2.63</pwg:Version><pwg:State>Idle</pwg:State><scan:AdfState>ScannerAdfLoaded</scan:AdfState>
        </scan:ScannerStatus>""".toByteArray()

    private fun sample(name: String): ByteArray =
        javaClass.classLoader!!.getResourceAsStream("escl/$name")!!.use { it.readBytes() }

    private fun jpeg(w: Int, h: Int): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFFFFFFFF.toInt()) }
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
    }

    @Before
    fun setUp() {
        PrintJobs.reset()
        for (p in listOf("printjet-scan", "printjet-scan-pins", "printjet-store")) app.getSharedPreferences(p, 0).edit().clear().commit()
        app.noBackupFilesDir.resolve("scans").deleteRecursively()
        val xml = mapOf("Content-Type" to "text/xml")
        server = FakeHttpServer { r ->
            log += "${r.method} ${r.path}"
            synchronized(pages) {
                when {
                    r.path == "/eSCL/ScannerCapabilities" ->
                        if (capsOk) FakeHttpServer.Response(200, sample("hp-officejet-adf-capabilities.xml"), xml) else FakeHttpServer.Response(500)
                    r.path == "/eSCL/ScannerStatus" -> FakeHttpServer.Response(200, status, xml)
                    r.path == "/eSCL/ScanJobs" && r.method == "POST" -> {
                        posted += r.body.toString(Charsets.UTF_8)
                        FakeHttpServer.Response(201, headers = mapOf("Location" to "http://localhost:9/eSCL/ScanJobs/job-1"))
                    }
                    r.path == "/eSCL/ScanJobs/job-1/NextDocument" -> when {
                        busyAnswers > 0 -> { busyAnswers--; FakeHttpServer.Response(503) }
                        pages.isNotEmpty() -> FakeHttpServer.Response(200, pages.removeFirst(), mapOf("Content-Type" to "image/jpeg"))
                        else -> FakeHttpServer.Response(404)
                    }
                    r.path == "/eSCL/ScanJobs/job-1" && r.method == "DELETE" -> FakeHttpServer.Response(200)
                    else -> FakeHttpServer.Response(404)
                }
            }
        }
        base = "http://127.0.0.1:${server.port}/eSCL"
    }

    @After
    fun tearDown() {
        models.forEach { it.cancel(); it.stop() }
        server.close()
        PrintJobs.reset()
    }

    private fun model() = ScanModel(app).also { models += it }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!condition()) {
            assertTrue("timed out waiting for $what", System.currentTimeMillis() < end)
            ShadowLooper.idleMainLooper()
            Thread.sleep(20)
        }
        ShadowLooper.idleMainLooper()
    }

    private fun ready(m: ScanModel) = waitFor("the scanner to be ready") { m.state.value is ScannerState.Ready }

    @Test
    fun theFeederScansEveryPageInOrder() {
        val m = model()
        m.found(Scanner("fake", "Fake OfficeJet", listOf(base)))
        ready(m)
        m.update(m.options.value.copy(source = Escl.Source.FEEDER, color = Escl.ColorMode.GRAY, resolution = 300, format = Escl.Format.PDF))
        val a = jpeg(255, 330)
        val b = jpeg(255, 331)
        synchronized(pages) { pages += a; pages += b; busyAnswers = 1 }
        m.scan()
        waitFor("the scan to finish") { m.work.value == null && m.pages.pages.value.size == 2 }

        assertNull(m.message.value)
        val xml = posted.single()
        assertTrue(xml.contains("<pwg:InputSource>Feeder</pwg:InputSource>"))
        assertTrue(xml.contains("<scan:ColorMode>Grayscale8</scan:ColorMode>"))
        assertTrue(xml.contains("<scan:XResolution>300</scan:XResolution>"))
        // The pages are the scanner's own JPEGs, in order, at the scan's resolution.
        val list = m.pages.pages.value
        assertTrue(a.contentEquals(list[0].file.readBytes()))
        assertTrue(b.contentEquals(list[1].file.readBytes()))
        assertEquals(listOf(300, 300), list.map { it.dpi })
        // One busy answer, two pages, then 404.
        assertEquals(4, log.count { it == "GET /eSCL/ScanJobs/job-1/NextDocument" })
    }

    @Test
    fun cancelStopsWaitingAndDeletesTheJob() {
        val m = model()
        m.found(Scanner("fake", "Fake OfficeJet", listOf(base)))
        ready(m)
        busyAnswers = 10_000
        m.scan()
        waitFor("the first NextDocument") { "GET /eSCL/ScanJobs/job-1/NextDocument" in log }
        m.cancel()
        waitFor("the scan to stop") { m.work.value == null }
        waitFor("the DELETE") { "DELETE /eSCL/ScanJobs/job-1" in log }
        assertNull("cancelling is not an error", m.message.value)
        assertTrue(m.pages.pages.value.isEmpty())
    }

    @Test
    fun copyScansThenStartsAPrintJobWithTheCopysSettings() {
        val m = model()
        m.found(Scanner("fake", "Fake OfficeJet", listOf(base)))
        ready(m)
        m.update(m.options.value.copy(source = Escl.Source.PLATEN, copies = 2, copyColor = false, size = Escl.Size.LETTER))
        synchronized(pages) { pages += jpeg(255, 330); pages += jpeg(255, 330) }
        var printing = false
        val printer = DemoPrinters.list[0]
        // Saved for this printer by earlier prints. A copy takes none of the layout, scaling,
        // margins, paper type or two-sided choice; it keeps the quality and how this printer's
        // backs come out when turned by hand.
        val saved = PrintSettings(
            copies = 1, color = true, paper = Paper.A4, sides = TwoSided.PRINTER, fit = Fit.FILL, collate = false,
            layout = Layout.UP4, borderLines = true, flip = FlipEdge.SHORT, reverseBacks = false, rotateBacks = true,
            docFit = Fit.ACTUAL, scalePercent = 50, orientation = Orientation.LANDSCAPE, margins = Margins.NORMAL,
            position = Position.TOP, paperType = PaperType.PHOTO, quality = Quality.BEST
        )
        m.copy(printer, saved, colorPrinter = true) { printing = true }
        waitFor("the copy's job") { printing }

        val xml = posted.single()
        assertTrue("black & white copies are scanned in grey", xml.contains("<scan:ColorMode>Grayscale8</scan:ColorMode>"))
        assertTrue(xml.contains("<scan:XResolution>300</scan:XResolution>"))
        assertTrue(xml.contains("<pwg:Width>2550</pwg:Width>"))
        // The glass holds one page: the second page the fake would send is never asked for.
        assertEquals(1, log.count { it.endsWith("/NextDocument") })
        val job = PrintJobs.take()!!
        assertEquals(printer.key, job.printer.key)
        // Robolectric has no PdfRenderer (pageCount reads 0), so the PDF is checked as text:
        // one page, the scanner's JPEG as it came, the page the size of the scan at 300 dpi.
        val pdf = String(job.doc.pdfFile!!.readBytes(), Charsets.ISO_8859_1)
        assertTrue(pdf.contains("/Count 1 "))
        assertTrue(pdf.contains("/Filter /DCTDecode"))
        assertTrue(pdf.contains("/MediaBox [0 0 61.2 79.2]"))
        // One page to a sheet, fitted with the usual margins, one side: printed as plainly as a PDF
        // with nothing changed, so a PDF printer gets the copy's PDF as it is.
        assertEquals(
            PrintSettings(copies = 2, color = false, paper = Paper.LETTER, quality = Quality.BEST, reverseBacks = false, rotateBacks = true),
            job.settings
        )
        assertEquals(TwoSided.ONE, job.settings.sides)
        // The scan's own pages are untouched, and the copy's pages are gone.
        assertTrue(m.pages.pages.value.isEmpty())
        assertFalse(app.noBackupFilesDir.resolve("scans/copy").listFiles().orEmpty().any { it.extension == "jpg" })
        job.doc.close()
    }

    @Test
    fun aCopyOfBothSidesFromTheFeederPrintsOnBothSides() {
        val m = model()
        m.found(Scanner("fake", "Fake OfficeJet", listOf(base)))
        ready(m)
        m.update(m.options.value.copy(source = Escl.Source.FEEDER, duplex = true))
        synchronized(pages) { pages += jpeg(255, 330); pages += jpeg(255, 330) }
        var printing = false
        m.copy(DemoPrinters.list[0], PrintSettings(), colorPrinter = true) { printing = true }
        waitFor("the copy's job") { printing }
        assertTrue(posted.single().contains("<scan:Duplex>true</scan:Duplex>"))
        val job = PrintJobs.take()!!
        assertTrue("printed two-sided", job.settings.twoSided)
        assertEquals(TwoSided.PRINTER, job.settings.sides)
        assertEquals(Layout.SINGLE, job.settings.layout)
        assertTrue(String(job.doc.pdfFile!!.readBytes(), Charsets.ISO_8859_1).contains("/Count 2 "))
        job.doc.close()
    }

    @Test
    fun aCopyAndroidWontPrintInTheBackgroundSaysSoAndLeavesNoJob() {
        // The scan ended after PrintJet was left: Android 12+ refuses to start the print service.
        val background = object : Application() {
            init { attachBaseContext(app) }
            override fun startForegroundService(service: Intent): ComponentName? =
                throw ForegroundServiceStartNotAllowedException("startForegroundService() not allowed due to mAllowStartForeground false")
        }
        val m = ScanModel(background).also { models += it }
        m.found(Scanner("fake", "Fake OfficeJet", listOf(base)))
        ready(m)
        m.update(m.options.value.copy(source = Escl.Source.PLATEN))
        synchronized(pages) { pages += jpeg(255, 330) }
        var printing = false
        m.copy(DemoPrinters.list[0], PrintSettings(), colorPrinter = true) { printing = true }
        waitFor("the copy to end") { m.work.value == null && m.message.value != null }

        assertFalse(printing)
        assertEquals(
            "Android doesn't let PrintJet start printing in the background, so the copy didn't print. Tap Copy to try again.",
            m.message.value
        )
        // Nothing stuck at Connecting: the next print or copy isn't refused as still printing.
        assertNull(PrintJobs.state.value)
        assertFalse(PrintJobs.running)
        assertNull(PrintJobs.take())
    }

    @Test
    fun aTwoSidedCopyIsTurnedOverByHandOnAPrinterThatCantPrintBothSides() {
        val o = ScanOptions(copies = 1, size = Escl.Size.A4)
        val both = ScanModel.copySettings(PrintSettings(), o, bothSides = true)
        val faces = Imposition.faces(listOf(0, 1, 2, 3), { 595.0 to 842.0 }, both)
        assertEquals(TwoSided.PRINTER, Imposition.plan(faces, both, printerDuplex = true).sides)
        assertEquals(TwoSided.MANUAL, Imposition.plan(faces, both, printerDuplex = false).sides)
        val one = ScanModel.copySettings(PrintSettings(sides = TwoSided.MANUAL, layout = Layout.BOOKLET), o, bothSides = false)
        val plan = Imposition.plan(Imposition.faces(listOf(0, 1, 2, 3), { 595.0 to 842.0 }, one), one, printerDuplex = false)
        assertEquals("one side, one page to a sheet", TwoSided.ONE to 4, plan.sides to plan.sheets)
    }

    @Test
    fun tryAgainReconnectsAScannerThatDidNotAnswer() {
        val m = model()
        capsOk = false
        // Found on the network (not picked by hand): the case where nothing else retries.
        m.found(Scanner("fake", "Fake OfficeJet", listOf(base)))
        waitFor("the scanner to fail") { m.state.value is ScannerState.Unreachable }
        capsOk = true
        m.refresh(emptyList(), null)
        ready(m)
        assertEquals("fake", (m.state.value as ScannerState.Ready).scanner.id)
    }

    @Test
    fun optionsFollowTheChosenSource() {
        val m = model()
        m.found(Scanner("fake", "Fake OfficeJet", listOf(base)))
        ready(m)
        m.update(m.options.value.copy(source = Escl.Source.PLATEN, resolution = 600))
        assertEquals(600, m.options.value.resolution)
        // This feeder scans at 150 or 300 dpi only: the screen must not show (or send) 600.
        m.update(m.options.value.copy(source = Escl.Source.FEEDER))
        assertEquals(300, m.options.value.resolution)
        assertTrue(m.options.value.color in (m.state.value as ScannerState.Ready).caps.colorModes(Escl.Source.FEEDER))
    }
}
