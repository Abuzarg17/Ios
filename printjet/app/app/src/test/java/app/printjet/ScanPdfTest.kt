package app.printjet

import app.printjet.scan.DocFilter
import app.printjet.scan.JpegInfo
import app.printjet.scan.Look
import app.printjet.scan.PageStore
import app.printjet.scan.PageText
import app.printjet.scan.PdfWriter
import app.printjet.scan.TextLine
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The scan PDF writer, the camera scan's filters and the page list, on the JVM. */
class ScanPdfTest {

    /** The smallest JPEG header JpegInfo reads: SOI, an APP0, then a baseline frame header. */
    private fun fakeJpeg(w: Int, h: Int, components: Int, sof: Int = 0xC0): File {
        val b = ByteArrayOutputStream()
        b.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        b.write(byteArrayOf(0xFF.toByte(), 0xE0.toByte(), 0, 16)); b.write(ByteArray(14))
        b.write(byteArrayOf(0xFF.toByte(), sof.toByte(), 0, (8 + 3 * components).toByte(), 8))
        b.write(byteArrayOf((h shr 8).toByte(), h.toByte(), (w shr 8).toByte(), w.toByte(), components.toByte()))
        repeat(components) { b.write(byteArrayOf((it + 1).toByte(), 0x11, 0)) }
        b.write(byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 2, 0xFF.toByte(), 0xD9.toByte()))
        return File.createTempFile("fake", ".jpg").apply { writeBytes(b.toByteArray()) }
    }

    @Test
    fun jpegHeaders() {
        assertEquals(JpegInfo(2480, 3508, 3), JpegInfo.read(fakeJpeg(2480, 3508, 3)))
        assertEquals(JpegInfo(100, 50, 1), JpegInfo.read(fakeJpeg(100, 50, 1, sof = 0xC2)))
        assertNull(JpegInfo.read(fakeJpeg(100, 50, 4))) // CMYK: re-encoded instead
        assertNull(JpegInfo.read(File.createTempFile("notjpeg", ".png").apply { writeBytes(byteArrayOf(0x89.toByte(), 0x50)) }))
    }

    private fun near(expected: FloatArray, actual: FloatArray) {
        assertEquals(expected.size, actual.size)
        expected.indices.forEach { assertEquals("element $it", expected[it], actual[it], 0.01f) }
    }

    @Test
    fun placementTurnsClockwiseAndCentres() {
        // A 200x100 picture on a 200x100 page: drawn as is.
        near(floatArrayOf(200f, 0f, 0f, 100f, 0f, 0f), PdfWriter.placement(200f, 100f, 0, 200f, 100f))
        // Turned 90° on a 100x200 page: the picture's top-left lands top-right.
        val m = PdfWriter.placement(200f, 100f, 90, 100f, 200f)
        near(floatArrayOf(0f, -200f, 100f, 0f, 0f, 200f), m)
        fun map(u: Float, v: Float) = floatArrayOf(m[0] * u + m[2] * v + m[4], m[1] * u + m[3] * v + m[5])
        near(floatArrayOf(100f, 200f), map(0f, 1f))
        near(floatArrayOf(0f, 0f), map(1f, 0f))
        // A square picture on A4 is centred vertically.
        val a4 = PdfWriter.placement(10f, 10f, 0, 595f, 842f)
        near(floatArrayOf(595f, 0f, 0f, 595f, 0f, (842f - 595f) / 2), a4)
        // 180 and 270 keep the picture on the page.
        for (r in listOf(180, 270)) {
            val k = PdfWriter.placement(300f, 200f, r, 300f, 300f)
            for ((u, v) in listOf(0f to 0f, 1f to 1f, 0f to 1f, 1f to 0f)) {
                val x = k[0] * u + k[2] * v + k[4]
                val y = k[1] * u + k[3] * v + k[5]
                assertTrue("$r: $x,$y", x in -0.01f..300.01f && y in -0.01f..300.01f)
            }
        }
    }

    @Test
    fun pdfHasAValidCrossReferenceTable() {
        val jpeg = fakeJpeg(2480, 3508, 3)
        val grey = PdfWriter.Image.Gray(4, 2, byteArrayOf(0, 50, 100, 127, -1, -1, -1, 0))
        val out = ByteArrayOutputStream()
        PdfWriter(out).use { w ->
            w.addPage(595f, 842f, PdfWriter.Image.Jpeg(jpeg, JpegInfo.read(jpeg)!!))
            w.addPage(842f, 595f, grey, rotation = 90)
            w.finish()
        }
        val bytes = out.toByteArray()
        val text = String(bytes, Charsets.ISO_8859_1)
        assertTrue(text.startsWith("%PDF-1.4"))
        assertTrue(text.contains("/Count 2"))
        assertTrue(text.contains("/Filter /DCTDecode /Length ${jpeg.length()}"))
        assertTrue(text.contains("/Width 2480 /Height 3508 /ColorSpace /DeviceRGB"))
        // The JPEG is in the file byte for byte.
        val start = text.indexOf("stream\n", text.indexOf("/DCTDecode")) + "stream\n".length
        assertArrayEquals(jpeg.readBytes(), bytes.copyOfRange(start, start + jpeg.length().toInt()))
        // Every object starts where the xref table says.
        val xref = text.substring(text.lastIndexOf("startxref") + 10).trim().removeSuffix("%%EOF").trim().toInt()
        assertTrue(text.startsWith("xref", xref))
        val lines = text.substring(xref).lines()
        val count = lines[1].split(' ')[1].toInt()
        for (n in 1 until count) {
            val offset = lines[2 + n].substring(0, 10).toInt()
            assertTrue("object $n at $offset", text.startsWith("$n 0 obj", offset))
        }
    }

    @Test
    fun recognisedTextGoesInUnseenAndWhereItWasRead() {
        val grey = PdfWriter.Image.Gray(4, 2, ByteArray(8))
        // Read on a 1000x2000 upright picture, on a 500x1000 point page: half scale.
        val page = PageText(1000, 2000, listOf(TextLine("Hi \u0142", 100f, 200f, 500f, 300f), TextLine("  ", 0f, 0f, 9f, 9f)))
        val out = ByteArrayOutputStream()
        PdfWriter(out).use { w ->
            w.addPage(500f, 1000f, grey, text = page)
            w.addPage(500f, 1000f, grey, text = page)
            w.addPage(500f, 1000f, grey)
            w.finish()
        }
        val text = String(out.toByteArray(), Charsets.ISO_8859_1)
        // Four characters over 200 points at size 50: 100 points natural width, so stretched 200%.
        assertTrue(text.contains("BT 3 Tr\n/F0 50 Tf 200 Tz 1 0 0 1 50 860 Tm <0048006900200142> Tj\nET"))
        // One font for the whole file, used by the two pages that have text.
        assertEquals(1, Regex("/Subtype /Type0").findAll(text).count())
        assertEquals(2, Regex("/Font << /F0").findAll(text).count())
        assertTrue(text.contains("/ToUnicode"))
    }

    @Test
    fun aPdfWithoutTextIsUnchanged() {
        val grey = PdfWriter.Image.Gray(4, 2, ByteArray(8))
        fun pdf(text: PageText?) = ByteArrayOutputStream().also { o ->
            PdfWriter(o).use { it.addPage(595f, 842f, grey, text = text); it.finish() }
        }.toByteArray()
        assertArrayEquals(pdf(null), pdf(PageText(10, 10, emptyList())))
        assertTrue(!String(pdf(null), Charsets.ISO_8859_1).contains("/Font"))
    }

    /** With PRINTJET_PDF_OUT=<dir> holding a real in.jpg: writes it turned four ways, for pdftoppm. */
    @Test
    fun realJpegForManualCheck() {
        val dir = PRINTJET_PDF_OUT?.let(::File) ?: return
        val jpeg = File(dir, "in.jpg").takeIf { it.isFile } ?: return
        val info = JpegInfo.read(jpeg)!!
        val grey = PdfWriter.Image.Gray(256, 128, ByteArray(256 * 128) { (it % 256).toByte() })
        File(dir, "writer.pdf").outputStream().use { o ->
            PdfWriter(o).use { w ->
                w.addPage(595f, 842f, grey, 0, PageText(595, 842, listOf(TextLine("Invoice 42 za\u017C\u00F3\u0142\u0107 \u20AC9", 50f, 100f, 400f, 130f))))
                for (r in listOf(0, 90, 180, 270)) w.addPage(595f, 842f, PdfWriter.Image.Jpeg(jpeg, info), r)
                w.addPage(595f, 842f, grey, 90)
                w.finish()
            }
        }
    }

    /** A page in a shadow: paper 235 at the top falling to 110 at the bottom, with dark strokes. */
    private fun shadowedPage(w: Int, h: Int): Pair<ByteArray, (Int, Int) -> Boolean> {
        val ink = { x: Int, y: Int -> (x % 40) in 10..12 && (y % 60) in 10..40 }
        val g = ByteArray(w * h)
        for (y in 0 until h) {
            val paper = 235 - 125 * y / h
            for (x in 0 until w) g[y * w + x] = (if (ink(x, y)) paper * 30 / 100 else paper).toByte()
        }
        return g to ink
    }

    /** The grey page with a filter, as brightness again. */
    private fun filtered(page: ByteArray, w: Int, h: Int, look: Look): ByteArray {
        val from = ArrayPixels(w, h, IntArray(w * h) { val v = page[it].toInt() and 0xFF; (0xFF shl 24) or (v shl 16) or (v shl 8) or v })
        val to = ArrayPixels(w, h)
        DocFilter.apply(from, to, look)
        return ByteArray(w * h) { DocFilter.luma(to.argb[it]).toByte() }
    }

    @Test
    fun blackAndWhiteWhitensTheShadowAndKeepsTheText() {
        val w = 600
        val h = 800
        val (page, ink) = shadowedPage(w, h)
        val bw = filtered(page, w, h, Look(DocFilter.Mode.BLACK_WHITE))
        var paperWhite = 0
        var paperTotal = 0
        var inkBlack = 0
        var inkTotal = 0
        for (y in 0 until h) for (x in 0 until w) {
            val v = bw[y * w + x].toInt() and 0xFF
            if (ink(x, y)) { inkTotal++; if (v < 40) inkBlack++ } else { paperTotal++; if (v > 245) paperWhite++ }
        }
        assertTrue("paper white: $paperWhite of $paperTotal", paperWhite > paperTotal * 0.98)
        assertTrue("ink black: $inkBlack of $inkTotal", inkBlack > inkTotal * 0.95)

        // Greyscale keeps text dark and paper light, also in the shadow at the bottom.
        val grey = filtered(page, w, h, Look(DocFilter.Mode.GREY))
        val bottomPaper = grey[(h - 5) * w + 25].toInt() and 0xFF
        val bottomInk = grey[(h - 40) * w + 11].toInt() and 0xFF
        assertTrue("paper $bottomPaper", bottomPaper > 230)
        assertTrue("ink $bottomInk", bottomInk < 60)

        // Original is untouched.
        assertArrayEquals(page, filtered(page, w, h, Look(DocFilter.Mode.ORIGINAL, 0)))
    }

    @Test
    fun pageListKeepsOrderAndTurnsAcrossRestarts() {
        val dir = Files.createTempDirectory("pages").toFile()
        val store = PageStore(dir)
        val a = store.add(store.newFile().apply { writeText("a") }, dpi = 300)
        Thread.sleep(1)
        val b = store.add(store.newFile().apply { writeText("b") })
        Thread.sleep(1)
        val c = store.add(store.newFile().apply { writeText("c") })
        store.move(c.id, -5)
        store.rotate(a.id, 90)
        store.rotate(a.id, -180)
        store.remove(b.id)
        assertEquals(listOf(c.id, a.id), store.pages.value.map { it.id })
        assertEquals(270, store.pages.value[1].rotation)
        assertTrue(!b.file.exists())

        // A new store on the same folder (Android restarted PrintJet) sees the same pages.
        val again = PageStore(dir)
        assertEquals(store.pages.value, again.pages.value)
        assertEquals(300, again.pages.value[1].dpi)
        // Remove all: the pages and a scan left half-written go; the index stays, empty.
        val leftover = File(dir, "scan-123.jpg").apply { writeText("partial") }
        again.clear()
        assertTrue(PageStore(dir).pages.value.isEmpty())
        assertTrue(!leftover.exists() && !a.file.exists() && !c.file.exists())
        assertEquals("[]", File(dir, "pages.json").readText())
        dir.deleteRecursively()
    }

    companion object {
        private val PRINTJET_PDF_OUT: String? = System.getenv("PRINTJET_PDF_OUT")
    }
}
