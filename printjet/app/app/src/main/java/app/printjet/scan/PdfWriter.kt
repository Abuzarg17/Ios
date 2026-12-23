package app.printjet.scan

import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.OutputStream
import java.util.zip.Deflater

/**
 * A line of recognised text and where it sits on the upright page picture, in pixels from its top
 * left; [sure] is how well it was read, 0 to 1.
 */
data class TextLine(val text: String, val left: Float, val top: Float, val right: Float, val bottom: Float, val sure: Float = 1f)

/** The recognised lines of one page, measured on a [width] x [height] upright picture of it. */
data class PageText(val width: Int, val height: Int, val lines: List<TextLine>)

/**
 * Writes a PDF of pictures, one per page, without decoding JPEGs: a JPEG goes into the file as it
 * is (DCTDecode), so a 600 dpi scan never has to fit in memory, and the PDF is no bigger than the
 * pictures. Filtered pages (greyscale, black & white) go in as 8-bit grey, deflated.
 *
 * A page is turned by its drawing matrix, not by /Rotate, so every viewer and printer shows it
 * the same way. Pure Kotlin: checked on the JVM in ScanPdfTest.
 *
 * [realSize] says in the PDF that it is to be printed at its own size, not shrunk into the
 * printer's margins: once for other apps, and once as [REAL_SIZE] for PrintJet's print screen.
 */
class PdfWriter(output: OutputStream, private val realSize: Boolean = false) : Closeable {

    /** What one page shows. */
    sealed class Image {
        abstract val width: Int
        abstract val height: Int

        /** A baseline or progressive JPEG file with 1 (grey) or 3 (colour) components. */
        class Jpeg(val file: File, val info: JpegInfo) : Image() {
            override val width get() = info.width
            override val height get() = info.height
        }

        /** 8-bit grey pixels, row by row. */
        class Gray(override val width: Int, override val height: Int, val pixels: ByteArray) : Image() {
            init { require(pixels.size >= width * height) { "too few pixels" } }
        }
    }

    /** A picture at a place of its own on the page, in points from the page's left upper corner. */
    class Placed(val image: Image, val left: Float, val top: Float, val width: Float, val height: Float)

    private val out = CountingStream(output)
    private val offsets = ArrayList<Long>() // index = object number - 1
    private val pageIds = ArrayList<Int>()
    private var fontId = 0
    private var finished = false

    init {
        // Objects 1 (catalog) and 2 (page tree) are written last; reserve their numbers.
        offsets += -1L
        offsets += -1L
        out.write("%PDF-1.4\n%\u00e2\u00e3\u00cf\u00d3\n".toByteArray(Charsets.ISO_8859_1))
    }

    private fun begin(id: Int) {
        while (offsets.size < id) offsets += -1L
        offsets[id - 1] = out.count
        out.ascii("$id 0 obj\n")
    }

    private fun newId(): Int {
        offsets += -1L
        return offsets.size
    }

    /**
     * Adds a page of [pageWidth] x [pageHeight] points with [image] turned [rotation] degrees
     * clockwise (0, 90, 180, 270) and fitted inside it, centred; with [stretch] it fills the page,
     * whatever its own shape.
     */
    fun addPage(pageWidth: Float, pageHeight: Float, image: Image, rotation: Int = 0, text: PageText? = null, stretch: Boolean = false) {
        // A picture of exactly the page's shape fills it.
        val across = if (rotation % 180 != 0) pageHeight else pageWidth
        val m = if (stretch) placement(across, pageWidth + pageHeight - across, rotation, pageWidth, pageHeight)
        else placement(image.width.toFloat(), image.height.toFloat(), rotation, pageWidth, pageHeight)
        addPage(pageWidth, pageHeight, listOf(image to m), text, stretch)
    }

    /** Adds a page with pictures at places of their own; the [text] lines are in points, like them. */
    fun addPage(pageWidth: Float, pageHeight: Float, images: List<Placed>, text: List<TextLine>) {
        // The unseen text is measured on a picture of whole points, ten times the page so that nothing is lost.
        val page = PageText(Math.round(pageWidth * 10), Math.round(pageHeight * 10), text.map { TextLine(it.text, it.left * 10, it.top * 10, it.right * 10, it.bottom * 10) })
        addPage(pageWidth, pageHeight, images.map { it.image to floatArrayOf(it.width, 0f, 0f, it.height, it.left, pageHeight - it.top - it.height) }, page, stretch = false)
    }

    /** Pictures with the matrix that draws each. */
    private fun addPage(pageWidth: Float, pageHeight: Float, images: List<Pair<Image, FloatArray>>, text: PageText?, stretch: Boolean) {
        check(!finished)
        val layer = text?.takeIf { it.width > 0 && it.height > 0 && it.lines.any { l -> l.text.isNotBlank() } }
        if (layer != null && fontId == 0) fontId = writeTextFont()
        val imageIds = images.map { (image, _) -> newId().also { write(it, image) } }
        val contentId = newId()
        val pageId = newId()

        val drawing = images.withIndex().joinToString("") { (i, it) -> "q ${it.second.joinToString(" ") { n -> num(n) }} cm /Im$i Do Q\n" }
        val content = (drawing + (layer?.let { invisibleText(it, pageWidth, pageHeight, stretch) } ?: ""))
            .toByteArray(Charsets.US_ASCII)
        begin(contentId)
        out.ascii("<< /Length ${content.size} >>\nstream\n")
        out.write(content)
        out.ascii("\nendstream\nendobj\n")

        begin(pageId)
        out.ascii(
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 ${num(pageWidth)} ${num(pageHeight)}] " +
                "/Resources << /XObject << ${imageIds.withIndex().joinToString(" ") { (i, id) -> "/Im$i $id 0 R" }} >>" +
                (if (layer != null) " /Font << /F0 $fontId 0 R >>" else "") +
                " >> /Contents $contentId 0 R >>\nendobj\n"
        )
        pageIds += pageId
    }

    private fun write(imageId: Int, image: Image) {
        begin(imageId)
        when (image) {
            is Image.Jpeg -> {
                val space = if (image.info.components == 1) "/DeviceGray" else "/DeviceRGB"
                val length = image.file.length()
                out.ascii(
                    "<< /Type /XObject /Subtype /Image /Width ${image.width} /Height ${image.height} " +
                        "/ColorSpace $space /BitsPerComponent 8 /Filter /DCTDecode /Length $length >>\nstream\n"
                )
                FileInputStream(image.file).use { it.copyTo(out, 64 * 1024) }
            }
            is Image.Gray -> {
                val data = deflate(image.pixels, image.width * image.height)
                out.ascii(
                    "<< /Type /XObject /Subtype /Image /Width ${image.width} /Height ${image.height} " +
                        "/ColorSpace /DeviceGray /BitsPerComponent 8 /Filter /FlateDecode /Length ${data.size} >>\nstream\n"
                )
                out.write(data)
            }
        }
        out.ascii("\nendstream\nendobj\n")
    }

    /**
     * The font of the invisible text. Nothing is ever drawn with it, so no glyphs are embedded:
     * each two-byte code is a UTF-16 unit, and the ToUnicode map tells readers so, which is what
     * search, selection and copy use.
     */
    private fun writeTextFont(): Int {
        val type0 = newId()
        val cid = newId()
        val descriptor = newId()
        val map = newId()
        begin(type0)
        out.ascii(
            "<< /Type /Font /Subtype /Type0 /BaseFont /PrintJetText /Encoding /Identity-H " +
                "/DescendantFonts [$cid 0 R] /ToUnicode $map 0 R >>\nendobj\n"
        )
        begin(cid)
        out.ascii(
            "<< /Type /Font /Subtype /CIDFontType2 /BaseFont /PrintJetText /CIDSystemInfo " +
                "<< /Registry (Adobe) /Ordering (Identity) /Supplement 0 >> /FontDescriptor $descriptor 0 R " +
                "/DW $GLYPH_WIDTH /CIDToGIDMap /Identity >>\nendobj\n"
        )
        begin(descriptor)
        out.ascii(
            "<< /Type /FontDescriptor /FontName /PrintJetText /Flags 4 /FontBBox [0 -200 $GLYPH_WIDTH 800] " +
                "/ItalicAngle 0 /Ascent 800 /Descent -200 /CapHeight 700 /StemV 80 >>\nendobj\n"
        )
        val cmap = UNICODE_MAP
        begin(map)
        out.ascii("<< /Length ${cmap.size} >>\nstream\n")
        out.write(cmap)
        out.ascii("\nendstream\nendobj\n")
        return type0
    }

    /** Writes the page tree, catalog and cross-reference table. At least one page is needed. */
    fun finish() {
        if (finished) return
        check(pageIds.isNotEmpty()) { "A PDF needs at least one page." }
        finished = true
        begin(2)
        out.ascii("<< /Type /Pages /Kids [${pageIds.joinToString(" ") { "$it 0 R" }}] /Count ${pageIds.size} >>\nendobj\n")
        begin(1)
        out.ascii("<< /Type /Catalog /Pages 2 0 R${if (realSize) " /ViewerPreferences << /PrintScaling /None >> $REAL_SIZE" else ""} >>\nendobj\n")
        val xref = out.count
        out.ascii("xref\n0 ${offsets.size + 1}\n0000000000 65535 f \n")
        for (o in offsets) out.ascii("%010d 00000 n \n".format(o))
        out.ascii("trailer\n<< /Size ${offsets.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        out.flush()
    }

    override fun close() {
        out.close()
    }

    private class CountingStream(private val inner: OutputStream) : OutputStream() {
        var count = 0L
            private set

        override fun write(b: Int) { inner.write(b); count++ }
        override fun write(b: ByteArray, off: Int, len: Int) { inner.write(b, off, len); count += len }
        override fun flush() = inner.flush()
        override fun close() = inner.close()
        fun ascii(s: String) = write(s.toByteArray(Charsets.US_ASCII))
    }

    companion object {
        /** In the catalog of PDFs made with realSize. */
        internal const val REAL_SIZE = "/PrintJetRealSize true"

        /** Width of every character of the text font, in thousandths of the font size. */
        internal const val GLYPH_WIDTH = 500

        /** The ToUnicode map of the unseen text's font: every code is the UTF-16 unit itself. */
        internal val UNICODE_MAP: ByteArray by lazy { buildString {
            append("/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n")
            append("/CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def\n")
            append("/CMapName /Adobe-Identity-UCS def\n/CMapType 2 def\n")
            append("1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n")
            // One range per high byte (a range may not cross it), at most 100 per block.
            // Surrogates (D8..DF) are left out: they are not characters on their own.
            (0..255).filter { it !in 0xD8..0xDF }.chunked(100).forEach { block ->
                append("${block.size} beginbfrange\n")
                block.forEach { h -> append("<%02X00> <%02XFF> <%02X00>\n".format(h, h, h)) }
                append("endbfrange\n")
            }
            append("endcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n")
        }.toByteArray(Charsets.US_ASCII) }

        /**
         * PDF text in render mode 3 (neither filled nor stroked), one run per line, stretched
         * sideways to the line's width. The picture is upright on the page once turned, so the
         * lines are placed as they would be on an unturned picture of the same shape.
         */
        private fun invisibleText(text: PageText, pageW: Float, pageH: Float, fill: Boolean): String {
            val fit = minOf(pageW / text.width, pageH / text.height)
            val wide = if (fill) pageW / text.width else fit
            val high = if (fill) pageH / text.height else fit
            val x0 = (pageW - text.width * wide) / 2
            val y0 = (pageH - text.height * high) / 2
            return buildString {
                append("BT 3 Tr\n")
                for (line in text.lines) {
                    val units = line.text.trim().filter { !it.isSurrogate() && !it.isISOControl() }
                    val width = (line.right - line.left) * wide
                    val size = (line.bottom - line.top) * high
                    if (units.isEmpty() || width <= 0f || size <= 0f) continue
                    val stretch = 100f * width / (units.length * size * GLYPH_WIDTH / 1000f)
                    val x = x0 + line.left * wide
                    // The baseline sits about a fifth above the bottom of the box.
                    val y = y0 + (text.height - line.bottom) * high + size * 0.2f
                    append("/F0 ${num(size)} Tf ${num(stretch)} Tz 1 0 0 1 ${num(x)} ${num(y)} Tm <")
                    units.forEach { append("%04X".format(it.code)) }
                    append("> Tj\n")
                }
                append("ET\n")
            }
        }

        private fun num(v: Float): String {
            val r = Math.round(v * 1000.0) / 1000.0
            return if (r == Math.floor(r)) r.toLong().toString() else r.toString()
        }

        private fun deflate(data: ByteArray, length: Int): ByteArray {
            val d = Deflater(6)
            d.setInput(data, 0, length)
            d.finish()
            val buf = java.io.ByteArrayOutputStream(length / 8 + 64)
            val chunk = ByteArray(64 * 1024)
            while (!d.finished()) {
                val n = d.deflate(chunk)
                buf.write(chunk, 0, n)
            }
            d.end()
            return buf.toByteArray()
        }

        /**
         * The `cm` matrix that draws the image's unit square turned [rotation] degrees clockwise,
         * as large as fits on the page, centred.
         */
        fun placement(imageW: Float, imageH: Float, rotation: Int, pageW: Float, pageH: Float): FloatArray {
            val r = ((rotation % 360) + 360) % 360
            val turned = r == 90 || r == 270
            val rw = if (turned) imageH else imageW
            val rh = if (turned) imageW else imageH
            val s = minOf(pageW / rw, pageH / rh)
            val w = imageW * s
            val h = imageH * s
            val x0 = (pageW - rw * s) / 2
            val y0 = (pageH - rh * s) / 2
            val m = when (r) {
                90 -> floatArrayOf(0f, -w, h, 0f, 0f, w)
                180 -> floatArrayOf(-w, 0f, 0f, -h, w, h)
                270 -> floatArrayOf(0f, w, -h, 0f, h, 0f)
                else -> floatArrayOf(w, 0f, 0f, h, 0f, 0f)
            }
            m[4] += x0
            m[5] += y0
            return m
        }
    }
}

/** Size and colour components of a JPEG, read from its frame header. */
data class JpegInfo(val width: Int, val height: Int, val components: Int) {
    companion object {
        /** Null when [file] is not a JPEG PrintJet can put in a PDF as it is (e.g. CMYK). */
        fun read(file: File): JpegInfo? = runCatching {
            DataInputStream(FileInputStream(file).buffered()).use { s ->
                if (s.readUnsignedByte() != 0xFF || s.readUnsignedByte() != 0xD8) return null
                while (true) {
                    var marker = s.readUnsignedByte()
                    if (marker != 0xFF) return null
                    while (marker == 0xFF) marker = s.readUnsignedByte()
                    if (marker == 0xD8 || marker in 0xD0..0xD7 || marker == 0x01) continue
                    if (marker == 0xD9 || marker == 0xDA) return null
                    val length = s.readUnsignedShort()
                    if (length < 2) return null
                    // SOF0..SOF15 except DHT (C4), JPG (C8) and DAC (CC).
                    if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
                        s.readUnsignedByte() // precision
                        val h = s.readUnsignedShort()
                        val w = s.readUnsignedShort()
                        val n = s.readUnsignedByte()
                        // Arithmetic-coded and lossless JPEGs are rare and not all printers read them.
                        val usable = marker in listOf(0xC0, 0xC1, 0xC2) && (n == 1 || n == 3) && w > 0 && h > 0
                        return if (usable) JpegInfo(w, h, n) else null
                    }
                    s.skipFully(length - 2)
                }
                @Suppress("UNREACHABLE_CODE") null
            }
        }.getOrNull()

        private fun DataInputStream.skipFully(n: Int) {
            var left = n
            while (left > 0) {
                val k = skipBytes(left)
                if (k <= 0) throw IOException("truncated")
                left -= k
            }
        }
    }
}
