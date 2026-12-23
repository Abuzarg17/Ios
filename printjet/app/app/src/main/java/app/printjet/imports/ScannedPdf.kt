package app.printjet.imports

import app.printjet.scan.JpegInfo
import app.printjet.scan.PageStore
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * The pages of a PDF that is a scan, taken out as they are, so they can be edited like
 * PrintJet's own scans. Only when that is exact: every page is one JPEG and nothing else (no
 * text, drawings, notes or fields), over the whole page or placed as PrintJet would place it. The JPEGs are copied, never drawn again.
 */
internal object ScannedPdf {

    private class Shot(val image: PDImageXObject, val rotation: Int, val dpi: Int)

    /** Puts the pages into [store]; false, with nothing in it, if this isn't such a PDF. Blocking, after PdfTools.init. */
    fun pages(pdf: File, store: PageStore): Boolean = runCatching {
        PDDocument.load(pdf, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            if (doc.isEncrypted || doc.documentCatalog.acroForm?.fields?.isNotEmpty() == true) return@use false
            val shots = doc.pages.map { shot(it) ?: return@use false }
            shots.all { s ->
                val file = store.newFile()
                s.image.cosObject.createRawInputStream().use { i -> file.outputStream().use { i.copyTo(it) } }
                val info = JpegInfo.read(file) ?: return@all false
                store.add(file, s.rotation, s.dpi)
                info.width == s.image.width && info.height == s.image.height
            } && shots.isNotEmpty()
        }
    }.getOrDefault(false).also { if (!it) store.dir.deleteRecursively() }

    private fun shot(page: PDPage): Shot? {
        if (page.annotations.isNotEmpty()) return null
        // One by one: a map is millions of them, and the first line that is drawn says that it is no scan.
        val parser = PDFStreamParser(page)
        val operands = ArrayList<Any>()
        val saved = ArrayDeque<FloatArray>()
        var m = floatArrayOf(1f, 0f, 0f, 1f, 0f, 0f)
        var name: COSName? = null
        var at = m
        while (true) {
            val token = parser.parseNextToken() ?: break
            if (token !is Operator) {
                if (operands.size == MOST_OPERANDS) return null
                operands += token
                continue
            }
            when (token.name) {
                "q" -> saved.addLast(m)
                "Q" -> m = saved.removeLastOrNull() ?: return null
                "cm" -> m = times(FloatArray(6) { (operands[it] as COSNumber).floatValue() }, m)
                "Do" -> {
                    if (name != null) return null
                    name = operands.single() as COSName
                    at = m
                }
                // How lines and areas would look, if there were any.
                "w", "J", "j", "M", "d", "ri", "i", "g", "G", "rg", "RG", "cs", "CS", "sc", "SC", "scn", "SCN" -> {}
                else -> return null
            }
            operands.clear()
        }
        val image = page.resources.getXObject(name ?: return null) as? PDImageXObject ?: return null
        return if (isPlainJpeg(image)) placed(image, at, page) else null
    }

    /** No command that may be there takes more. */
    private const val MOST_OPERANDS = 32

    private fun isPlainJpeg(image: PDImageXObject): Boolean {
        val o = image.cosObject
        val filters = o.filters.let { if (it is COSArray) it.toList() else listOf(it) }
        if (filters != listOf(COSName.DCT_DECODE)) return false
        if (image.isStencil || listOf(COSName.SMASK, COSName.MASK, COSName.DECODE, COSName.DECODE_PARMS).any(o::containsKey)) return false
        val color = o.getDictionaryObject(COSName.COLORSPACE)
        if (color == COSName.DEVICERGB || color == COSName.DEVICEGRAY) return true
        // A colour profile is fine if it is the one a JPEG without a profile is shown in.
        if (color !is COSArray || color.getObject(0) != COSName.ICCBASED) return false
        val profile = (color.getObject(1) as? COSStream)?.createInputStream()?.use { it.readBytes() } ?: return false
        return "sRGB" in String(profile, Charsets.ISO_8859_1)
    }

    /**
     * How the picture lies on the page: turned by quarters, not mirrored, not stretched. It covers
     * the page, or it is as large as fits in the middle of this country's paper: then the page has
     * no resolution of its own, like a photo's.
     */
    private fun placed(image: PDImageXObject, m: FloatArray, page: PDPage): Shot? {
        val (a, b, c, d) = m
        val box = page.cropBox
        val near = maxOf(box.width, box.height) * 0.01f
        val turn = when {
            abs(b) < near && abs(c) < near && a > 0 && d > 0 -> 0
            abs(b) < near && abs(c) < near && a < 0 && d < 0 -> 180
            abs(a) < near && abs(d) < near && b < 0 && c > 0 -> 90
            abs(a) < near && abs(d) < near && b > 0 && c < 0 -> 270
            else -> return null
        }
        val left = m[4] + minOf(0f, a) + minOf(0f, c)
        val bottom = m[5] + minOf(0f, b) + minOf(0f, d)
        val wide = abs(a) + abs(c)
        val high = abs(b) + abs(d)
        val centred = abs(left - box.lowerLeftX - (box.width - wide) / 2) < near && abs(bottom - box.lowerLeftY - (box.height - high) / 2) < near
        val fullWidth = abs(wide - box.width) < near
        val fullHeight = abs(high - box.height) < near
        val across = image.width * 72f / hypot(a, b)
        val down = image.height * 72f / hypot(c, d)
        if (!centred || abs(across / down - 1) > 0.02f || across < 1) return null
        val dpi = when {
            fullWidth && fullHeight -> across.roundToInt()
            (fullWidth || fullHeight) && isPaper(box) && (wide > high) == (box.width > box.height) -> 0
            else -> return null
        }
        return Shot(image, (turn + page.rotation) % 360, dpi)
    }

    private fun isPaper(box: PDRectangle): Boolean {
        val paper = Pictures.paper()
        return abs(minOf(box.width, box.height) - paper.widthPt) < 2 && abs(maxOf(box.width, box.height) - paper.heightPt) < 2
    }

    /** [n] first, then [m], as PDF multiplies them. */
    private fun times(n: FloatArray, m: FloatArray) = floatArrayOf(
        n[0] * m[0] + n[1] * m[2], n[0] * m[1] + n[1] * m[3],
        n[2] * m[0] + n[3] * m[2], n[2] * m[1] + n[3] * m[3],
        n[4] * m[0] + n[5] * m[2] + m[4], n[4] * m[1] + n[5] * m[3] + m[5]
    )
}
