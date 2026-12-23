package app.printjet

import java.io.DataOutputStream
import java.io.OutputStream

/**
 * One page of 8-bit pixels, rows top to bottom. [color] pages carry 3 bytes per pixel (sRGB),
 * grey pages 1 byte (sGray, 0 = black). Rows are pulled one at a time so a 300 dpi page never
 * has to sit in memory twice.
 */
class RasterPage(
    val width: Int,
    val height: Int,
    val dpi: Int,
    val color: Boolean,
    val readRow: (y: Int, into: ByteArray) -> Unit
) {
    val bytesPerPixel get() = if (color) 3 else 1
    val bytesPerLine get() = width * bytesPerPixel
}

/** What the page header needs to know about the sheet. */
data class RasterSheet(
    val widthPoints: Int,
    val heightPoints: Int,
    val mediaKeyword: String,
    val duplex: Boolean = false,
    val tumble: Boolean = false
)

/**
 * The two raster formats driverless printers take when they don't take PDF:
 * PWG Raster (`image/pwg-raster`, PWG 5102.4, required by IPP Everywhere) and
 * Apple Raster (`image/urf`, the AirPrint format). Both use the same PackBits-style
 * run-length coding per line, after a byte that repeats the whole line.
 */
object Raster {

    const val PWG = "image/pwg-raster"
    const val URF = "image/urf"

    private const val PWG_HEADER_SIZE = 1796
    private const val CSPACE_SGRAY = 18
    private const val CSPACE_SRGB = 19

    fun writePwg(out: OutputStream, sheet: RasterSheet, pages: List<RasterPage>, onPage: (Int) -> Unit = {}) {
        val w = DataOutputStream(out.buffered(1 shl 16))
        w.write("RaS2".toByteArray(Charsets.US_ASCII))
        pages.forEachIndexed { index, page ->
            onPage(index)
            w.write(pwgHeader(sheet, page, pages.size))
            encodeLines(w, page)
        }
        w.flush()
    }

    fun writeUrf(out: OutputStream, sheet: RasterSheet, pages: List<RasterPage>, onPage: (Int) -> Unit = {}) {
        val w = DataOutputStream(out.buffered(1 shl 16))
        w.write("UNIRAST".toByteArray(Charsets.US_ASCII))
        w.writeByte(0)
        w.writeInt(pages.size)
        pages.forEachIndexed { index, page ->
            onPage(index)
            w.writeByte(if (page.color) 24 else 8)
            w.writeByte(if (page.color) 1 else 0) // 1 = sRGB, 0 = sGray
            w.writeByte(if (!sheet.duplex) 1 else if (sheet.tumble) 2 else 3)
            w.writeByte(4) // quality: normal
            w.writeInt(0)
            w.writeInt(0)
            w.writeInt(page.width)
            w.writeInt(page.height)
            w.writeInt(page.dpi)
            w.writeInt(0)
            w.writeInt(0)
            encodeLines(w, page)
        }
        w.flush()
    }

    /** The 1796-byte cups_page_header2_t, big-endian, filled the way PWG 5102.4 asks. */
    fun pwgHeader(sheet: RasterSheet, page: RasterPage, totalPages: Int): ByteArray {
        val h = ByteArray(PWG_HEADER_SIZE)
        fun str(offset: Int, value: String) {
            val b = value.toByteArray(Charsets.US_ASCII)
            System.arraycopy(b, 0, h, offset, minOf(b.size, 63))
        }
        fun int(offset: Int, value: Int) {
            h[offset] = (value ushr 24).toByte()
            h[offset + 1] = (value ushr 16).toByte()
            h[offset + 2] = (value ushr 8).toByte()
            h[offset + 3] = value.toByte()
        }
        str(0, "PwgRaster")                          // MediaClass
        int(272, if (sheet.duplex) 1 else 0)         // Duplex
        int(276, page.dpi)                           // HWResolution
        int(280, page.dpi)
        int(340, 1)                                  // NumCopies (copies go in the IPP request)
        int(352, sheet.widthPoints)                  // PageSize
        int(356, sheet.heightPoints)
        int(368, if (sheet.tumble) 1 else 0)         // Tumble
        int(372, page.width)                         // cupsWidth
        int(376, page.height)                        // cupsHeight
        int(384, 8)                                  // cupsBitsPerColor
        int(388, page.bytesPerPixel * 8)             // cupsBitsPerPixel
        int(392, page.bytesPerLine)                  // cupsBytesPerLine
        int(396, 0)                                  // cupsColorOrder: chunky
        int(400, if (page.color) CSPACE_SRGB else CSPACE_SGRAY)
        int(420, page.bytesPerPixel)                 // cupsNumColors
        int(452, totalPages)                         // TotalPageCount
        int(456, 1)                                  // CrossFeedTransform
        int(460, 1)                                  // FeedTransform
        str(1732, sheet.mediaKeyword)                // cupsPageSizeName
        return h
    }

    private fun encodeLines(w: DataOutputStream, page: RasterPage) {
        val bpp = page.bytesPerPixel
        var current = ByteArray(page.bytesPerLine)
        var next = ByteArray(page.bytesPerLine)
        val packed = ByteArray(page.bytesPerLine + page.bytesPerLine / bpp + 8)
        var y = 0
        if (page.height == 0) return
        page.readRow(0, current)
        while (y < page.height) {
            var repeat = 1
            while (y + repeat < page.height && repeat < 256) {
                page.readRow(y + repeat, next)
                if (!next.contentEquals(current)) break
                repeat++
            }
            w.writeByte(repeat - 1)
            val n = packLine(current, page.width, bpp, packed)
            w.write(packed, 0, n)
            y += repeat
            if (y < page.height) {
                // `next` already holds row y unless every row up to the limit matched.
                if (repeat == 256) page.readRow(y, next)
                val t = current; current = next; next = t
            }
        }
    }

    /**
     * Packs one line. A control byte 0..127 repeats the next pixel n+1 times; 129..255 is
     * followed by 257-n literal pixels. Returns the number of bytes written to [out].
     */
    fun packLine(line: ByteArray, width: Int, bpp: Int, out: ByteArray): Int {
        var o = 0
        var x = 0
        fun same(a: Int, b: Int): Boolean {
            for (k in 0 until bpp) if (line[a * bpp + k] != line[b * bpp + k]) return false
            return true
        }
        while (x < width) {
            if (x + 1 < width && same(x, x + 1)) {
                var run = 2
                while (x + run < width && run < 128 && same(x, x + run)) run++
                out[o++] = (run - 1).toByte()
                System.arraycopy(line, x * bpp, out, o, bpp)
                o += bpp
                x += run
            } else {
                var run = 1
                while (x + run < width && run < 128 && !(x + run + 1 < width && same(x + run, x + run + 1))) run++
                if (run == 1) {
                    out[o++] = 0
                } else {
                    out[o++] = (257 - run).toByte()
                }
                System.arraycopy(line, x * bpp, out, o, run * bpp)
                o += run * bpp
                x += run
            }
        }
        return o
    }
}
