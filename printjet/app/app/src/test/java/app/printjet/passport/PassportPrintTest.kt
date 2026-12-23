package app.printjet.passport

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import app.printjet.DiscoveredPrinter
import app.printjet.Endpoint
import app.printjet.Fit
import app.printjet.JobAttributes
import app.printjet.Layout
import app.printjet.Margins
import app.printjet.OutputFormat
import app.printjet.Paper
import app.printjet.Position
import app.printjet.PrintDocument
import app.printjet.PrintResult
import app.printjet.PrintRunner
import app.printjet.PrintSettings
import app.printjet.Sides
import app.printjet.Transport
import app.printjet.TwoSided
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.RobolectricTestRunner
import android.os.Looper
import java.time.Duration

/** The sheet printed at its actual size, and the editor coming back after Android ends the process. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PassportPrintTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    /** A 6 × 4 in sheet at 300 DPI, all black so its edges can be found. */
    private fun sheet(): Bitmap = Bitmap.createBitmap(1800, 1200, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLACK) }

    /** The black block's bounds on [b]. */
    private fun ink(b: Bitmap): IntArray {
        var l = b.width; var t = b.height; var r = -1; var bt = -1
        val row = IntArray(b.width)
        for (y in 0 until b.height) {
            b.getPixels(row, 0, b.width, 0, y, b.width, 1)
            for (x in 0 until b.width) if (Color.red(row[x]) < 128) {
                if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > bt) bt = y
            }
        }
        return intArrayOf(l, t, r - l + 1, bt - t + 1)
    }

    /**
     * Side 1 of [doc] on [settings]'s paper at [w] x [h] pixels, laid out and drawn the way the
     * preview and every output format do it ([PrintRunner.plan], then [PrintDocument.renderFace]).
     */
    private fun draw(doc: PrintDocument, settings: PrintSettings, w: Int, h: Int): Bitmap {
        val face = PrintRunner.plan(doc, listOf(0), settings, null, duplex = false, format = OutputFormat.JPEG).faces.single()
        return doc.renderFace(face, settings, w, h)
    }

    @Test
    fun theSheetPrintsAtSixByFourInchesOnAnyPaper() {
        val doc = PrintDocument.actualSizeImage(app, sheet(), 300, "Passport photos")
        try {
            // A4 at 300 dpi, as the raster and JPEG paths draw it: 6 × 4 in turned to fit, centred.
            val a4 = draw(doc, PrintSettings(paper = Paper.A4, fit = Fit.FIT), Paper.A4.widthPt * 300 / 72, Paper.A4.heightPt * 300 / 72)
            val box = ink(a4)
            assertEquals(1200.0, box[2].toDouble(), 2.0)
            assertEquals(1800.0, box[3].toDouble(), 2.0)
            assertEquals((a4.width - 1200) / 2.0, box[0].toDouble(), 2.0)
            // 4 × 6 photo paper: exactly the page.
            val photo = draw(doc, PrintSettings(paper = Paper.PHOTO_4X6, fit = Fit.FIT), 1200, 1800)
            val p = ink(photo)
            assertTrue(p.contentToString(), p[0] <= 1 && p[1] <= 1 && p[2] >= 1198 && p[3] >= 1798)
            // The preview (720 px wide Letter) keeps the same proportions.
            val preview = draw(doc, PrintSettings(paper = Paper.LETTER, fit = Fit.FIT), 720, 720 * 792 / 612)
            assertEquals(4.0 / 8.5 * 720, ink(preview)[2].toDouble(), 2.0)
            // Options saved for the printer that would shrink, move or tile it don't apply to it.
            val saved = PrintSettings(paper = Paper.A4, fit = Fit.FILL, layout = Layout.UP4, margins = Margins.NORMAL,
                docFit = Fit.FIT, scalePercent = 50, position = Position.TOP, borderLines = true)
            val kept = ink(draw(doc, saved, Paper.A4.widthPt * 300 / 72, Paper.A4.heightPt * 300 / 72))
            assertTrue(kept.contentToString(), box.contentEquals(kept))
        } finally {
            doc.close()
        }
        // The same picture opened as an ordinary photo still fits the sheet as before.
        val file = java.io.File(app.cacheDir, "sheet.png")
        java.io.FileOutputStream(file).use { sheet().compress(Bitmap.CompressFormat.PNG, 100, it) }
        val plain = PrintDocument.open(app, listOf(android.net.Uri.fromFile(file)), "image/png")
        try {
            assertTrue(ink(draw(plain, PrintSettings(paper = Paper.PHOTO_4X6, fit = Fit.FIT), 1200, 1800))[2] < 1200)
        } finally {
            plain.close()
        }
    }

    @Test
    fun theSheetPrintsOnOneSideEvenWhenThePrinterIsSetToBothSides() {
        // Both sides by the printer is often what's saved for it (0.8.0's "Two-sided" becomes it).
        // The sheet is one picture: no blank back for the printer to turn 4 × 6 photo paper over
        // for, and the printer is told one-sided.
        val doc = PrintDocument.actualSizeImage(app, sheet(), 300, "Passport photos")
        try {
            val saved = PrintSettings(paper = Paper.PHOTO_4X6, sides = TwoSided.PRINTER, copies = 2)
            for (format in listOf(OutputFormat.PDF, OutputFormat.PWG, OutputFormat.URF, OutputFormat.JPEG)) {
                val plan = PrintRunner.plan(doc, listOf(0), saved, null, duplex = true, format = format)
                assertEquals("$format", TwoSided.ONE, plan.sides)
                assertEquals("$format", null, plan.printerDuplex)
                assertTrue("$format", plan.passes.single().all { it.placements.isNotEmpty() })
                assertEquals("$format", 2, plan.sheets)
                val options = JobAttributes.options(doc.settingsFor(saved), plan, null, printerDuplex = true, actualSize = true)
                assertEquals("$format", Sides.ONE_SIDED, options.sides)
            }
            // Other documents still print on both sides as saved.
            val file = java.io.File(app.cacheDir, "two.png")
            java.io.FileOutputStream(file).use { sheet().compress(Bitmap.CompressFormat.PNG, 100, it) }
            val plain = PrintDocument.open(app, listOf(android.net.Uri.fromFile(file)), "image/png")
            try {
                assertEquals(TwoSided.PRINTER, PrintRunner.plan(plain, listOf(0), saved, null, duplex = true, format = OutputFormat.PDF).sides)
            } finally {
                plain.close()
            }
        } finally {
            doc.close()
        }
    }

    /** A printer on 127.0.0.1 that takes JPEG: records each Print-Job request and says OK. */
    private fun withPrinter(block: (DiscoveredPrinter, List<ByteArray>) -> Unit) {
        val requests = java.util.Collections.synchronizedList(ArrayList<ByteArray>())
        val server = java.net.ServerSocket(0, 4, java.net.InetAddress.getByName("127.0.0.1"))
        val thread = Thread {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                socket.use { s ->
                    val input = java.io.DataInputStream(s.getInputStream().buffered())
                    var length = 0
                    while (true) {
                        val line = StringBuilder()
                        while (true) {
                            val c = input.read()
                            if (c < 0 || c == '\n'.code) break
                            if (c != '\r'.code) line.append(c.toChar())
                        }
                        if (line.isEmpty()) break
                        if (line.startsWith("Content-Length:", ignoreCase = true)) length = line.substring(15).trim().toInt()
                    }
                    requests += ByteArray(length).also { input.readFully(it) }
                    val ok = byteArrayOf(2, 0, 0, 0, 0, 0, 0, 1, 3) // IPP 2.0, successful-ok, request 1, end
                    s.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Type: application/ipp\r\nContent-Length: ${ok.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(ok)
                        flush()
                    }
                }
            }
        }.apply { isDaemon = true; start() }
        try {
            val printer = DiscoveredPrinter(
                "test", listOf(Endpoint(Transport.IPP, "Test", "127.0.0.1", server.localPort, mapOf("rp" to "ipp/print", "pdl" to "image/jpeg")))
            )
            block(printer, requests)
        } finally {
            server.close()
            thread.join(2000)
        }
    }

    /** Print-Job requests only: each job first asks the printer for its attributes. */
    private fun printJobs(requests: List<ByteArray>) = synchronized(requests) {
        requests.filter { it.size > 4 && it[2].toInt() == 0 && it[3].toInt() == 0x02 }
    }

    private fun ByteArray.indexOf(part: ByteArray, from: Int = 0): Int =
        (from..size - part.size).firstOrNull { i -> part.indices.all { this[i + it] == part[it] } } ?: -1

    /** An IPP keyword attribute as it goes on the wire. */
    private fun keyword(name: String, value: String): ByteArray =
        byteArrayOf(0x44, 0, name.length.toByte()) + name.toByteArray() + byteArrayOf(0, value.length.toByte()) + value.toByteArray()

    @Test
    fun thePrinterIsAskedNotToShrinkTheSheet() {
        withPrinter { printer, requests ->
            // The passport sheet: print-scaling none, and the page JPEG says 300 dpi so "none" means real size.
            val doc = PrintDocument.actualSizeImage(app, sheet(), 300, "Passport photos")
            val result = try {
                PrintRunner.run(app, printer, doc, listOf(0), PrintSettings(paper = Paper.A4)) {}
            } finally {
                doc.close()
            }
            assertTrue("$result", result is PrintResult.Success)
            val body = printJobs(requests).single()
            assertTrue(body.indexOf(keyword("print-scaling", "none")) > 0)
            val jpeg = body.indexOf(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()))
            assertTrue(jpeg > 0)
            assertEquals(1, body[jpeg + 13].toInt()) // JFIF units: dots per inch
            assertEquals(300, ((body[jpeg + 14].toInt() and 255) shl 8) or (body[jpeg + 15].toInt() and 255))
            val page = BitmapFactory.decodeByteArray(body, jpeg, body.size - jpeg)
            assertEquals(Paper.A4.widthPt * 300 / 72, page.width)

            // Any other picture prints as before: no print-scaling, the printer's own default.
            val photo = java.io.File(app.cacheDir, "photo.png")
            java.io.FileOutputStream(photo).use { sheet().compress(Bitmap.CompressFormat.PNG, 100, it) }
            val other = PrintDocument.open(app, listOf(android.net.Uri.fromFile(photo)), "image/png")
            try {
                assertTrue(PrintRunner.run(app, printer, other, listOf(0), PrintSettings(paper = Paper.A4)) {} is PrintResult.Success)
            } finally {
                other.close()
            }
            val jobs = printJobs(requests)
            assertEquals(2, jobs.size)
            assertEquals(-1, jobs[1].indexOf("print-scaling".toByteArray()))
        }
    }

    private fun idle() {
        repeat(40) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
            Thread.sleep(25)
        }
    }

    @Test
    fun theEditorComesBackAfterTheProcessEnds() {
        val saved = SavedStateHandle()
        val vm = PassportViewModel(app, saved)
        vm.choosePreset(PassportPreset.all.first { it.id == "uk" })
        vm.loadDemo(DemoPortrait.draw(), DemoPortrait.FACE)
        vm.changeLighting(Lighting.AUTO)
        vm.chooseColor(PassportColor.all[2])
        idle()
        val fit = vm.fit
        assertNotNull(vm.shown)
        assertTrue(vm.checks.isNotEmpty())

        // A new process: only the saved state and the cache are left.
        val backSaved = SavedStateHandle(saved.keys().associateWith { saved.get<Any?>(it) })
        val back = PassportViewModel(app, backSaved)
        idle()
        assertTrue(back.hasPhoto)
        assertEquals("uk", back.preset.id)
        assertEquals(PassportColor.all[2], back.color)
        assertEquals(fit, back.fit)
        assertEquals(Lighting.AUTO, back.lighting)
        assertNotNull(back.face)
        assertNotNull(back.shown)
        assertEquals(900, back.original!!.width)

        back.clear()
        idle()
        val empty = PassportViewModel(app, SavedStateHandle(backSaved.keys().associateWith { backSaved.get<Any?>(it) }))
        idle()
        assertTrue(!empty.hasPhoto)
    }
}
