package app.printjet

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class RasterTest {

    /** Reference decoder for one packed line, written from PWG 5102.4 §4.3.5. */
    private fun unpack(packed: ByteArray, start: Int, width: Int, bpp: Int, out: ByteArray): Int {
        var i = start
        var x = 0
        while (x < width) {
            val c = packed[i++].toInt() and 0xff
            if (c <= 127) {
                repeat(c + 1) { System.arraycopy(packed, i, out, (x + it) * bpp, bpp) }
                i += bpp
                x += c + 1
            } else {
                val n = 257 - c
                System.arraycopy(packed, i, out, x * bpp, n * bpp)
                i += n * bpp
                x += n
            }
        }
        assertEquals("line overran its width", width, x)
        return i
    }

    @Test
    fun packLineRoundTripsEveryKindOfRun() {
        val rnd = Random(7)
        for (bpp in listOf(1, 3)) {
            for (width in listOf(1, 2, 3, 127, 128, 129, 130, 300, 1000)) {
                repeat(20) { trial ->
                    val line = ByteArray(width * bpp)
                    // Mix of noise, long runs and two-pixel runs.
                    var x = 0
                    while (x < width) {
                        val kind = (trial + rnd.nextInt(3)) % 3
                        val len = minOf(width - x, 1 + rnd.nextInt(if (kind == 1) 300 else 5))
                        val px = ByteArray(bpp).also { rnd.nextBytes(it) }
                        for (k in 0 until len) {
                            if (kind == 0) rnd.nextBytes(px)
                            System.arraycopy(px, 0, line, (x + k) * bpp, bpp)
                        }
                        x += len
                    }
                    val packed = ByteArray(line.size + width + 8)
                    val n = Raster.packLine(line, width, bpp, packed)
                    val back = ByteArray(line.size)
                    assertEquals(n, unpack(packed, 0, width, bpp, back))
                    assertArrayEquals("bpp=$bpp width=$width", line, back)
                }
            }
        }
    }

    @Test
    fun solidPageCompressesToAlmostNothing() {
        val page = RasterPage(2480, 3508, 300, color = true) { _, into -> into.fill(-1) }
        val out = ByteArrayOutputStream()
        Raster.writePwg(out, RasterSheet(595, 842, "iso_a4_210x297mm"), listOf(page))
        // 4 sync + 1796 header + 14 line groups of (1 + about 20 runs * 4 bytes).
        assertEquals(true, out.size() < 4 + 1796 + 2_000)
    }

    @Test
    fun pwgHeaderFieldsSitAtCupsOffsets() {
        val page = RasterPage(2550, 3300, 300, color = false) { _, _ -> }
        val h = Raster.pwgHeader(RasterSheet(612, 792, "na_letter_8.5x11in", duplex = true), page, 3)
        fun int(o: Int) = ((h[o].toInt() and 0xff) shl 24) or ((h[o + 1].toInt() and 0xff) shl 16) or
            ((h[o + 2].toInt() and 0xff) shl 8) or (h[o + 3].toInt() and 0xff)
        assertEquals(1796, h.size)
        assertEquals("PwgRaster", String(h, 0, 9, Charsets.US_ASCII))
        assertEquals(1, int(272))
        assertEquals(300, int(276))
        assertEquals(612, int(352))
        assertEquals(792, int(356))
        assertEquals(2550, int(372))
        assertEquals(3300, int(376))
        assertEquals(8, int(388))
        assertEquals(2550, int(392))
        assertEquals(18, int(400))
        assertEquals(3, int(452))
        assertEquals("na_letter_8.5x11in", String(h, 1732, 18, Charsets.US_ASCII))
    }

    /**
     * Writes sample PWG and Apple raster files plus the exact pixels they hold, so the CUPS
     * library can decode them and compare: see printjet/tools/check_raster.py.
     * Runs only when PRINTJET_RASTER_OUT names a folder.
     */
    @Test
    fun writeSamplesForCups() {
        val dir = System.getenv("PRINTJET_RASTER_OUT")?.let(::File) ?: return
        dir.mkdirs()
        for (color in listOf(true, false)) {
            val pages = (0 until 2).map { p -> samplePage(p, color) }
            val sheet = RasterSheet(288, 432, "na_index-4x6_4x6in")
            val tag = if (color) "rgb" else "gray"
            File(dir, "sample-$tag.pwg").outputStream().use { Raster.writePwg(it, sheet, pages) }
            File(dir, "sample-$tag.urf").outputStream().use { Raster.writeUrf(it, sheet, pages) }
            File(dir, "sample-$tag.raw").outputStream().use { o ->
                pages.forEach { page ->
                    val row = ByteArray(page.bytesPerLine)
                    for (y in 0 until page.height) { page.readRow(y, row); o.write(row) }
                }
            }
        }
    }

    private fun samplePage(p: Int, color: Boolean): RasterPage {
        val w = 301
        val h = 401
        val bpp = if (color) 3 else 1
        return RasterPage(w, h, 72, color) { y, into ->
            val rnd = Random((p * 10_000 + y).toLong())
            for (x in 0 until w) {
                for (k in 0 until bpp) {
                    into[x * bpp + k] = when {
                        y < 120 -> 255                                  // blank band: line repeats
                        y < 200 -> if ((x / 37 + k + p) % 2 == 0) 0 else 200 // bars: long runs
                        y < 300 -> rnd.nextInt(256)                     // noise: literals
                        else -> (x * 255 / w + k * 60 + p * 30) and 0xff // gradient
                    }.toByte()
                }
            }
        }
    }
}

/**
 * Sends the samples to a real IPP printer, e.g. CUPS's reference one:
 *   ippeveprinter -p 8632 -f image/pwg-raster,image/urf -d /tmp/spool TestRaster
 *   PRINTJET_IPPEVE=http://127.0.0.1:8632/ipp/print PRINTJET_RASTER_OUT=/tmp/r ./gradlew testDebugUnitTest --tests app.printjet.RasterJobTest
 */
class RasterJobTest {
    @Test
    fun rasterJobsAreAccepted() {
        val url = System.getenv("PRINTJET_IPPEVE") ?: return
        val dir = File(System.getenv("PRINTJET_RASTER_OUT") ?: return)
        RasterTest().writeSamplesForCups()
        val target = IppPrinter.Target(url, url.replaceFirst("http://", "ipp://"), listOf(Raster.PWG, Raster.URF))
        for ((file, mime) in listOf("sample-rgb.pwg" to Raster.PWG, "sample-gray.urf" to Raster.URF)) {
            var last = -1
            val result = IppPrinter.sendFile(target, mime, File(dir, file), "PrintJet $file", JobOptions(copies = 1, color = true)) { last = it }
            println("$file -> $result")
            assertEquals("$file: $result", true, result is PrintResult.Success)
            assertEquals(100, last)
        }
    }
}
