package app.printjet.text

import android.icu.lang.UCharacter
import app.printjet.pdftools.DrawingState
import app.printjet.pdftools.PdfStamp
import app.printjet.pdftools.dropSignatures
import app.printjet.scan.PdfWriter
import com.tom_roush.pdfbox.contentstream.PDContentStream
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdfwriter.ContentStreamWriter
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import java.io.File
import java.text.Bidi
import java.util.Locale

/**
 * Puts text unseen on the pages of a PDF, in the places it was read at: the pages look and print
 * as before, and can be searched, marked and copied. Blocking; PdfTools.init first.
 */
object SearchText {

    /**
     * Copies [from] to [out] with the text of [pages], by page number from 0. Unseen text that a
     * page had goes; text that can be seen stays as it is. Changed, it can't carry a digital
     * signature any more.
     */
    fun write(from: File, out: File, pages: Map<Int, TextPage>, step: () -> Unit = {}) {
        try {
            PDDocument.load(from, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                write(doc, pages, step)
                doc.dropSignatures()
                doc.save(out)
            }
        } catch (e: Throwable) {
            out.delete()
            throw e
        }
    }

    internal fun write(doc: PDDocument, pages: Map<Int, TextPage>, step: () -> Unit = {}) {
        val font by lazy { font(doc) }
        for ((n, text) in pages) {
            step()
            val page = doc.getPage(n)
            withoutText(doc, page)
            val content = content(page, text)
            if (content.isEmpty()) continue
            // Resources may be shared with, or inherited from, other pages: a copy is this page's own.
            val resources = COSDictionary(page.resources?.cosObject ?: COSDictionary())
            val fonts = COSDictionary(resources.getDictionaryObject(COSName.FONT) as? COSDictionary ?: COSDictionary())
            fonts.setItem(COSName.getPDFName(NAME), font)
            resources.setItem(COSName.FONT, fonts)
            page.resources = PDResources(resources)
            @Suppress("DEPRECATION")
            DrawingState.append(doc, page) { it.appendRawCommands(content) }
        }
    }

    private const val NAME = "PrintJetText"

    /** As PdfWriter.invisibleText: one run for each line, stretched to its width. */
    private fun content(page: PDPage, text: TextPage): String = buildString {
        val (w, h) = PdfStamp.shownSize(page)
        for ((line, box, fills) in text.placed()) {
            val units = line.filter { !it.isSurrogate() && !it.isISOControl() }
            // A cell is higher than its text.
            val size = if (fills) box.height * h else minOf(box.height * h * 0.8f, 14f)
            val width = box.width * w
            if (units.isEmpty() || size <= 0f || width <= 0f) continue
            val wide = 100f * width / (units.length * size * PdfWriter.GLYPH_WIDTH / 1000f)
            val stretch = if (fills) wide else minOf(wide, 100f)
            // Upright as the page is shown, however it is stored; the baseline is a fifth above the bottom.
            val at = PdfStamp.place(page, box.left * w + 0.5f, box.bottom * h - size * 0.2f - 0.5f, 1f, 1f, 0f)
            append("/$NAME ${num(size)} Tf ${num(stretch)} Tz ")
            for (v in listOf(at.scaleX, at.shearY, at.shearX, at.scaleY, at.translateX, at.translateY)) append(num(v)).append(' ')
            append("Tm <")
            asSeen(units).forEach { append("%04X".format(it.code)) }
            append("> Tj\n")
        }
        if (isNotEmpty()) insert(0, "BT 3 Tr\n").append("ET\n")
    }

    /**
     * The letters of a line from left to right as they would be seen. Readers of PDFs expect Arabic
     * and Hebrew like that and turn it round; in the order of reading it came out backwards. A
     * bracket is the one that is seen, too, as pdfium (Chrome, Android) and PdfBox expect it.
     */
    private fun asSeen(line: String): String {
        val bidi = Bidi(line, Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT)
        if (bidi.isLeftToRight) return line
        val runs = Array<Any>(bidi.runCount) { i ->
            val run = line.substring(bidi.getRunStart(i), bidi.getRunLimit(i))
            if (bidi.getRunLevel(i) % 2 == 1) run.reversed().map { UCharacter.getMirror(it.code).toChar() }.joinToString("") else run
        }
        Bidi.reorderVisually(ByteArray(runs.size) { bidi.getRunLevel(it).toByte() }, 0, runs, 0, runs.size)
        return runs.joinToString("")
    }

    private fun num(v: Float) = String.format(Locale.US, "%.4f", v)

    /** Takes out what writes unseen text (render mode 3); what can be seen isn't touched. */
    private fun withoutText(doc: PDDocument, page: PDPage) {
        if (!page.hasContents()) return
        val clean = clean(doc, page, page.resources, 0) ?: return
        page.setContents(PDStream(doc).also { write(it.cosObject, clean.tokens) })
        page.resources?.let { page.resources = clean.resources(it) }
    }

    /** What is left of a page or form; [forms] are those it draws that had unseen text, without it. */
    private class Clean(val tokens: List<Any>, val forms: Map<COSName, COSStream>) {
        /** Others may use the same resources, so these are a copy. */
        fun resources(old: PDResources): PDResources {
            if (forms.isEmpty()) return old
            val drawn = COSDictionary(old.cosObject.getDictionaryObject(COSName.XOBJECT) as COSDictionary)
            forms.forEach { (name, form) -> drawn.setItem(name, form) }
            return PDResources(COSDictionary(old.cosObject).apply { setItem(COSName.XOBJECT, drawn) })
        }
    }

    /** [content] without unseen text, or null if it has none. [first]: the render mode it starts with. */
    private fun clean(doc: PDDocument, content: PDContentStream, resources: PDResources?, first: Int, depth: Int = 0): Clean? {
        val parser = PDFStreamParser(content)
        parser.parse()
        val out = ArrayList<Any>()
        val forms = HashMap<COSName, COSStream>()
        val operands = ArrayList<Any>()
        var cut = false
        var mode = first
        val outer = ArrayDeque<Int>()
        for (token in parser.tokens) {
            operands.add(token)
            if (token !is Operator) continue
            when (token.name) {
                "q" -> outer.addLast(mode)
                "Q" -> mode = outer.removeLastOrNull() ?: first
                "Tr" -> mode = (operands.firstOrNull() as? COSNumber)?.intValue() ?: mode
                // Many scanning programs put the unseen text into a form that the page draws.
                "Do" -> (operands.firstOrNull() as? COSName)?.let { name -> if (depth < DEEPEST) form(doc, name, resources, mode, depth)?.let { forms[name] = it } }
            }
            if (mode == UNSEEN && token.name in SHOWS) cut = true else out.addAll(operands)
            operands.clear()
        }
        return if (cut || forms.isNotEmpty()) Clean(out, forms) else null
    }

    /** A copy without unseen text of the form called [name]; null if it is a picture, or has none. */
    private fun form(doc: PDDocument, name: COSName, resources: PDResources?, mode: Int, depth: Int): COSStream? {
        val old = (resources?.cosObject?.getDictionaryObject(COSName.XOBJECT) as? COSDictionary)?.getDictionaryObject(name) as? COSStream ?: return null
        if (old.getCOSName(COSName.SUBTYPE) != COSName.FORM) return null
        val form = PDFormXObject(old)
        val own = form.resources ?: resources
        val clean = clean(doc, form, own, mode, depth + 1) ?: return null
        return doc.document.createCOSStream().also { new ->
            for ((key, value) in old.entrySet()) if (key != COSName.LENGTH && key != COSName.FILTER && key != COSName.DECODE_PARMS) new.setItem(key, value)
            new.setItem(COSName.RESOURCES, clean.resources(own).cosObject)
            write(new, clean.tokens)
        }
    }

    private fun write(to: COSStream, tokens: List<Any>) = to.createOutputStream(COSName.FLATE_DECODE).use { ContentStreamWriter(it).writeTokens(tokens) }

    /** Forms in forms: no more than this, in case one draws itself. */
    private const val DEEPEST = 8
    private const val UNSEEN = 3
    private val SHOWS = setOf("Tj", "TJ", "'", "\"")

    /** The font of PdfWriter's unseen text; nothing is drawn with it, so it has no letters. */
    private fun font(doc: PDDocument): COSBase {
        fun dictionary(vararg entries: Pair<String, COSBase>) = COSDictionary().apply { entries.forEach { (k, v) -> setItem(COSName.getPDFName(k), v) } }
        fun name(s: String) = COSName.getPDFName(s)
        fun number(n: Int) = COSInteger.get(n.toLong())
        fun array(vararg v: COSBase) = COSArray().apply { v.forEach(::add) }
        val descriptor = dictionary(
            "Type" to name("FontDescriptor"), "FontName" to name(NAME), "Flags" to number(4), "FontBBox" to array(number(0), number(-200), number(PdfWriter.GLYPH_WIDTH), number(800)),
            "ItalicAngle" to number(0), "Ascent" to number(800), "Descent" to number(-200), "CapHeight" to number(700), "StemV" to number(80)
        )
        val letters = dictionary(
            "Type" to name("Font"), "Subtype" to name("CIDFontType2"), "BaseFont" to name(NAME),
            "CIDSystemInfo" to dictionary("Registry" to COSString("Adobe"), "Ordering" to COSString("Identity"), "Supplement" to number(0)),
            "FontDescriptor" to descriptor, "DW" to number(PdfWriter.GLYPH_WIDTH), "CIDToGIDMap" to name("Identity")
        )
        val map = PDStream(doc)
        map.createOutputStream(COSName.FLATE_DECODE).use { it.write(PdfWriter.UNICODE_MAP) }
        return dictionary(
            "Type" to name("Font"), "Subtype" to name("Type0"), "BaseFont" to name(NAME), "Encoding" to name("Identity-H"),
            "DescendantFonts" to array(letters), "ToUnicode" to map.cosObject
        )
    }
}
