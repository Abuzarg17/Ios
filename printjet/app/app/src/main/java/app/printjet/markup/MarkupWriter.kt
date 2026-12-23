package app.printjet.markup

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.text.Layout
import android.text.TextPaint
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.PdfStamp
import app.printjet.pdftools.dropSignatures
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.util.Matrix
import java.io.File
import java.io.FileOutputStream
import java.text.Bidi
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Writes the objects into the PDF: text as text, lines and shapes as vectors, in the coordinates
 * of each page. A page with Hide or Blur becomes a picture up to the topmost of these; what
 * stands above is written as on any page. Blocking: call off the main thread.
 */
class MarkupWriter(private val context: Context, private val art: Art) {

    /** [base] is the document with what can't be undone any more, and [items] what was put on it after that. */
    class Written(val base: File, val items: List<Item>)

    /** [temp] is an empty folder for files on the way; it must stay as long as the result is used. */
    fun write(from: File, marks: Marks, out: File, temp: File): Written {
        var base = from
        val covered = marks.covered
        val gone = marks.gone.filterValues { it.isNotEmpty() }
        if (covered.isNotEmpty() || gone.isNotEmpty()) {
            val cut = File(temp, "cut.pdf")
            load(from) { doc ->
                for ((page, places) in gone) PageContent.remove(doc, page, places)
                for (page in covered) Redaction.drawAnnotations(doc, doc.getPage(page))
                doc.saveChanged(cut)
            }
            base = cut
        }
        var items = marks.items
        if (covered.isNotEmpty()) {
            val pictures = covered.associateWith { page -> File(temp, "page-$page.jpg").also { flatten(base, page, below(marks.on(page)), it) } }
            val flat = File(temp, "base.pdf")
            load(base) { doc ->
                val covers = covered.associateWith { p -> marks.on(p).filter { it.look.covers }.map { it.bounds } }
                Redaction.replace(doc, pictures, covers)
                doc.saveChanged(flat)
            }
            pictures.values.forEach { it.delete() }
            // It still has what was covered.
            base.takeIf { it != from }?.delete()
            base = flat
            val baked = covered.flatMap { below(marks.on(it)) }.map { it.id }.toSet()
            items = items.filterNot { it.id in baked }
        }
        if (items.isEmpty()) base.copyTo(out, overwrite = true) else add(base, items, out)
        return Written(base, items)
    }

    /** The objects of a page up to the last one that covers something. */
    private fun below(items: List<Item>) = items.take(items.indexOfLast { it.look.covers } + 1)

    private fun load(file: File, work: (PDDocument) -> Unit) = PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly()).use(work)

    /** Changed, it can't carry a digital signature any more. */
    private fun PDDocument.saveChanged(to: File) {
        dropSignatures()
        save(to)
    }

    /** The part [area] of a page as it looks now, with everything on it. [temp] is an empty folder for files on the way. */
    fun part(from: File, marks: Marks, page: Int, area: Rect, temp: File): Bitmap {
        val gone = marks.gone[page].orEmpty()
        val file = if (gone.isEmpty()) from else File(temp, "cut.pdf").also { cut -> load(from) { doc -> PageContent.remove(doc, page, gone); doc.save(cut) } }
        val size = PdfPictures.use(file) { it.size(page) }
        val whole = drawn(file, page, marks.on(page))
        val kx = whole.width / size.width
        val ky = whole.height / size.height
        val x = (area.left * kx).toInt().coerceIn(0, whole.width - 1)
        val y = (area.top * ky).toInt().coerceIn(0, whole.height - 1)
        val part = Bitmap.createBitmap(whole, x, y, (area.width * kx).roundToInt().coerceIn(1, whole.width - x), (area.height * ky).roundToInt().coerceIn(1, whole.height - y))
        if (part !== whole) whole.recycle()
        part.setHasAlpha(false)
        return part
    }

    /** A PDF of one page, [size] in points, with nothing but [picture] on it. */
    fun sheet(picture: Bitmap, size: Size, out: File) = PDDocument().use { doc ->
        val page = PDPage(PDRectangle(size.width, size.height)).also(doc::addPage)
        PDPageContentStream(doc, page).use { it.drawImage(JPEGFactory.createFromImage(doc, picture, 0.92f), 0f, 0f, size.width, size.height) }
        doc.save(out)
    }

    private fun flatten(file: File, page: Int, items: List<Item>, to: File) {
        val picture = drawn(file, page, items)
        FileOutputStream(to).use { check(picture.compress(Bitmap.CompressFormat.JPEG, 92, it)) { "Page ${page + 1} couldn't be saved." } }
        picture.recycle()
    }

    /** The picture of a page with [items] on it, to be printed. */
    private fun drawn(file: File, page: Int, items: List<Item>): Bitmap = PdfPictures.use(file) { pages ->
        val size = pages.size(page)
        val scale = minOf(PRINT / 72, MOST / maxOf(size.width, size.height))
        val picture = try {
            pages.draw(page, scale)
        } catch (e: OutOfMemoryError) {
            pages.draw(page, scale / 2)
        }.let { if (it.isMutable) it else it.copy(Bitmap.Config.ARGB_8888, true).also { _ -> it.recycle() } }
        val canvas = Canvas(picture)
        canvas.scale(picture.width / size.width, picture.height / size.height)
        for (item in items) art.draw(canvas, item, Size(size.width, size.height), wait = true) { small ->
            // The page so far, with every object below this one on it.
            small.scale(size.width / picture.width, size.height / picture.height)
            small.drawBitmap(picture, 0f, 0f, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        }
        picture
    }

    private fun add(from: File, items: List<Item>, out: File) {
        val byPage = items.groupBy { it.page }
        // Android rounds a page's size; the objects were placed on the rounded one.
        val sizes = PdfPictures.use(from) { p -> byPage.keys.associateWith(p::size) }
        try {
            load(from) { doc ->
                val ink = PdfInk(doc)
                for ((n, own) in byPage) {
                    val page = doc.getPage(n)
                    val shown = page.shownSize()
                    val size = sizes.getValue(n)
                    Redaction.drawAnnotations(doc, page, own.map { i -> i.bounds.let { b -> Rect(b.left * shown.width / size.width, b.top * shown.height / size.height, b.right * shown.width / size.width, b.bottom * shown.height / size.height) } })
                    PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { c ->
                        c.transform(page.fromShown())
                        c.transform(Matrix(shown.width / size.width, 0f, 0f, shown.height / size.height, 0f, 0f))
                        for (item in own) {
                            c.saveGraphicsState()
                            ink.draw(c, page, item)
                            c.restoreGraphicsState()
                        }
                    }
                }
                doc.saveChanged(out)
            }
        } catch (e: Throwable) {
            out.delete()
            throw e
        }
    }

    private class PdfTracer(private val c: PDPageContentStream) : Tracer {
        override fun move(x: Float, y: Float) = c.moveTo(x, y)
        override fun line(x: Float, y: Float) = c.lineTo(x, y)
        override fun curve(x1: Float, y1: Float, x2: Float, y2: Float, x: Float, y: Float) = c.curveTo(x1, y1, x2, y2, x, y)
        override fun close() = c.closePath()
    }

    /** What the pages of one document share: fonts, pictures, degrees of transparency. */
    private inner class PdfInk(private val doc: PDDocument) {

        private val fonts = HashMap<String, PDType0Font>()
        private val pictures = HashMap<Any, PDImageXObject>()
        private val faint = HashMap<Int, PDExtendedGraphicsState>()
        private val unseen by lazy(::unseenFont)

        fun draw(c: PDPageContentStream, page: PDPage, item: Item) {
            val a = Math.toRadians(item.angle.toDouble())
            c.transform(Matrix(cos(a).toFloat(), sin(a).toFloat(), -sin(a).toFloat(), cos(a).toFloat(), item.x, item.y))
            c.transform(Matrix(1f, 0f, 0f, 1f, -item.w / 2, -item.h / 2))
            val to = PdfTracer(c)
            when (val look = item.look) {
                is Words -> words(c, page, item, look)
                is Photo -> {
                    val edge = edge(item)
                    val picture = pictures.getOrPut(look.copy(opacity = 1f, flipX = false, flipY = false) to edge) {
                        val b = art.make(look, edge)
                        try {
                            if (b.hasAlpha()) LosslessFactory.createFromImage(doc, b) else JPEGFactory.createFromImage(doc, b, 0.92f)
                        } finally {
                            b.recycle()
                        }
                    }
                    opacity(c, (look.opacity * 255).toInt())
                    if (look.flipX) c.transform(Matrix(-1f, 0f, 0f, 1f, item.w, 0f))
                    if (look.flipY) c.transform(Matrix(1f, 0f, 0f, -1f, 0f, item.h))
                    picture(c, picture, item.w, item.h)
                }
                is Signed -> picture(c, pictures.getOrPut(look.signature.file to look.color) {
                    val b = PdfStamp.tinted(look.signature, look.color)
                    LosslessFactory.createFromImage(doc, b).also { b.recycle() }
                }, item.w, item.h)
                is Drawing ->
                    if (look.strokes.any { it.erase }) {
                        // What was rubbed out of lines leaves shapes that only a picture can have.
                        val dots = minOf(PRINT / 72 * item.w / look.width, 3000 / maxOf(look.width, look.height))
                        Art.raster(look, dots)?.let { b ->
                            val image = LosslessFactory.createFromImage(doc, b)
                            b.recycle()
                            picture(c, image, item.w, item.h)
                        }
                    } else {
                        c.transform(Matrix(item.w / look.width, 0f, 0f, item.h / look.height, 0f, 0f))
                        for (s in look.strokes) {
                            line(c, s.color, s.width, false)
                            s.trace(to)
                            c.stroke()
                        }
                    }
                is Shape -> {
                    val border = look.border(item.w, item.h)
                    fun trace() = look.kind.trace(to, item.w, item.h, if (look.edge != null) border / 2 else 0f)
                    look.fill?.takeIf { look.kind.filled }?.let { fill(c, it); trace(); c.fill() }
                    look.edge?.let { line(c, it, border, look.kind.filled); trace(); c.stroke() }
                }
                is Mark -> if (look.kind == MarkKind.DOT) {
                    fill(c, look.color)
                    look.kind.trace(to, item.w, item.h)
                    c.fill()
                } else {
                    line(c, look.color, look.kind.line * minOf(item.w, item.h), false)
                    look.kind.trace(to, item.w, item.h)
                    c.stroke()
                }
                is Patch, Blur -> error("Covers are part of the page's picture.")
            }
        }

        private fun opacity(c: PDPageContentStream, alpha: Int) = c.setGraphicsStateParameters(faint.getOrPut(alpha) {
            PDExtendedGraphicsState().also { it.nonStrokingAlphaConstant = alpha / 255f; it.strokingAlphaConstant = alpha / 255f }
        })

        private fun fill(c: PDPageContentStream, color: Int) {
            opacity(c, color ushr 24)
            c.setNonStrokingColor(color shr 16 and 255, color shr 8 and 255, color and 255)
        }

        private fun line(c: PDPageContentStream, color: Int, width: Float, sharp: Boolean) {
            opacity(c, color ushr 24)
            c.setStrokingColor(color shr 16 and 255, color shr 8 and 255, color and 255)
            c.setLineWidth(width)
            c.setLineCapStyle(1)
            c.setLineJoinStyle(if (sharp) 0 else 1)
            c.setMiterLimit(4f)
        }

        /** Pictures stand on their feet in a PDF; here down is down. */
        private fun picture(c: PDPageContentStream, image: PDImageXObject, w: Float, h: Float, x: Float = 0f, y: Float = 0f) =
            c.drawImage(image, Matrix(w, 0f, 0f, -h, x, y + h))

        private fun edge(item: Item) = ceil(maxOf(item.w, item.h) * PRINT / 72).toInt().coerceIn(300, MOST.toInt())

        /** Lines as they were laid out on the screen, each in runs that the font has and runs that it lacks. */
        private fun words(c: PDPageContentStream, page: PDPage, item: Item, look: Words) {
            look.back?.let { fill(c, it); c.addRect(0f, 0f, item.w, item.h); c.fill() }
            val layout = Lettering.layout(context, look, item.w, item.w)
            for (n in 0 until layout.lineCount) {
                val start = layout.getLineStart(n)
                val line = look.text.substring(start, layout.getLineEnd(n)).trimEnd()
                if (line.isBlank()) continue
                val y = Lettering.PAD + layout.getLineBaseline(n)
                val parts = look.parts(start, start + line.length)
                val rightToLeft = layout.getParagraphDirection(n) < 0
                if (rightToLeft || line.runsLeft()) {
                    if (parts.size == 1) {
                        fill(c, parts[0].second.color)
                        drawn(c, page, Lettering.paint(context, parts[0].second), line, Lettering.PAD + layout.getLineLeft(n), y, rightToLeft)
                    } else leftwards(c, page, layout, look.text, parts, start, y, rightToLeft)
                    continue
                }
                for ((range, letters) in parts) {
                    fill(c, letters.color)
                    val font = fonts.getOrPut(letters.font.file(letters.bold, letters.italic)) {
                        context.assets.open(letters.font.file(letters.bold, letters.italic)).use { PDType0Font.load(doc, it, true) }
                    }
                    for (run in runs(look.text.substring(range)) { font.has(it) }) {
                        val from = range.first + run.range.first
                        val text = look.text.substring(from, range.first + run.range.last + 1)
                        val x = Lettering.PAD + layout.getPrimaryHorizontal(from)
                        if (run.has) {
                            c.beginText()
                            c.setFont(font, letters.size)
                            c.setTextMatrix(Matrix(1f, 0f, 0f, -1f, x, y))
                            c.showText(text)
                            c.endText()
                        } else drawn(c, page, Lettering.paint(context, letters), text, x, y, false)
                    }
                }
            }
        }

        /** A line with Hebrew or Arabic whose [parts] look different: each stands where Android puts it, those that run the other way for themselves. */
        private fun leftwards(c: PDPageContentStream, page: PDPage, layout: Layout, all: String, parts: List<Pair<IntRange, Letters>>, start: Int, y: Float, rightToLeft: Boolean) {
            val line = all.substring(start, parts.last().first.last + 1)
            val bidi = Bidi(line, if (rightToLeft) Bidi.DIRECTION_RIGHT_TO_LEFT else Bidi.DIRECTION_LEFT_TO_RIGHT)
            for ((range, letters) in parts) {
                fill(c, letters.color)
                for (r in 0 until bidi.runCount) {
                    val from = maxOf(range.first, start + bidi.getRunStart(r))
                    val to = minOf(range.last + 1, start + bidi.getRunLimit(r))
                    if (from >= to || all.substring(from, to).isBlank()) continue
                    val place = RectF().also { box -> Path().also { layout.getSelectionPath(from, to, it) }.computeBounds(box, true) }
                    drawn(c, page, Lettering.paint(context, letters), all.substring(from, to), Lettering.PAD + place.left, y, bidi.getRunLevel(r) % 2 == 1)
                }
            }
        }

        private fun PDType0Font.has(c: String) = known.getOrPut(this to c) { runCatching { encode(c) }.isSuccess }
        private val known = HashMap<Pair<PDType0Font, String>, Boolean>()

        /**
         * Text that the font lacks, or that needs joined or combined letters: its outlines from
         * Android's own fonts, or a picture for emoji, and over it the same text unseen, so that
         * it can be found and copied.
         */
        private fun drawn(c: PDPageContentStream, page: PDPage, paint: TextPaint, text: String, x: Float, y: Float, rightToLeft: Boolean) {
            // The mark says which way the line runs, whatever its first letter is.
            val marked = if (rightToLeft) "\u200F$text" else text
            val width = paint.measureText(marked)
            val path = Path().also { if (text.none { ch -> ch.isSurrogate() || ch == '\uFE0F' } && paint.hasOutlines(text)) paint.getTextPath(marked, 0, marked.length, x, y, it) }
            if (!path.isEmpty) {
                outline(c, path, paint.textSize * 0.002f)
                c.fill()
            } else {
                val up = paint.textSize * 1.2f
                val high = paint.textSize * 1.6f
                val k = minOf(PRINT / 72 * 2, 3000 / maxOf(width, 1f))
                val b = Bitmap.createBitmap(ceil(width * k).toInt().coerceAtLeast(1), ceil(high * k).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                Canvas(b).also { it.scale(k, k); it.drawText(marked, 0f, up, paint) }
                picture(c, LosslessFactory.createFromImage(doc, b), b.width / k, b.height / k, x, y - up)
                b.recycle()
            }
            unseen(c, page, text, x, y, width, paint.textSize)
        }

        /** Coloured letters, such as a green tick, are pictures: they have none. */
        private fun TextPaint.hasOutlines(text: String) = text.filter { Character.isDefined(it) && !it.isWhitespace() && Character.getType(it) !in UNSEEN }.toSet().all { ch ->
            Path().also { getTextPath(ch.toString(), 0, 1, 0f, 0f, it) }.let { !it.isEmpty }
        }

        /** An outline of Android's, one closed line after the other, not more than [error] off its curves. */
        private fun outline(c: PDPageContentStream, path: Path, error: Float) {
            val measure = PathMeasure(path, true)
            do {
                val part = Path()
                if (measure.length <= 0f || !measure.getSegment(0f, measure.length, part, true)) continue
                val p = part.approximate(error)
                c.moveTo(p[1], p[2])
                for (i in 3 until p.size step 3) c.lineTo(p[i + 1], p[i + 2])
                c.closePath()
            } while (measure.nextContour())
        }

        @Suppress("DEPRECATION")
        private fun unseen(c: PDPageContentStream, page: PDPage, text: String, x: Float, y: Float, width: Float, size: Float) {
            val units = text.filter { !it.isISOControl() }
            val resources = page.resources ?: PDResources().also { page.resources = it }
            val list = resources.cosObject.getDictionaryObject(COSName.FONT) as? COSDictionary ?: COSDictionary().also { resources.cosObject.setItem(COSName.FONT, it) }
            list.setItem(COSName.getPDFName("PJText"), unseen)
            val stretch = 100 * width / (units.length * size * 0.5f)
            val hex = units.map { "%04X".format(it.code) }.joinToString("")
            c.appendRawCommands("q BT 3 Tr /PJText ${size.plain()} Tf ${stretch.plain()} Tz 1 0 0 -1 ${x.plain()} ${y.plain()} Tm <$hex> Tj ET Q\n")
        }

        private fun Float.plain() = "%.3f".format(java.util.Locale.ROOT, this)

        /** A font without letters, as scan/PdfWriter.kt has it: each two bytes are a UTF-16 unit, half as wide as high. */
        private fun unseenFont(): COSDictionary {
            fun name(s: String) = COSName.getPDFName(s)
            val map = buildString {
                append("/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n/CMapName /Adobe-Identity-UCS def\n/CMapType 2 def\n")
                append("1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n")
                (0..255).chunked(100).forEach { block ->
                    append("${block.size} beginbfrange\n")
                    block.forEach { h -> append("<%02X00> <%02XFF> <%02X00>\n".format(h, h, h)) }
                    append("endbfrange\n")
                }
                append("endcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n")
            }
            val about = COSDictionary().also {
                it.setItem(COSName.TYPE, COSName.FONT_DESC); it.setItem(COSName.FONT_NAME, name("PrintJetText")); it.setInt(COSName.FLAGS, 4)
                it.setItem(COSName.FONT_BBOX, COSArray().also { a -> listOf(0L, -200L, 500L, 800L).forEach { v -> a.add(COSInteger.get(v)) } })
                it.setInt(COSName.ITALIC_ANGLE, 0); it.setInt(COSName.ASCENT, 800); it.setInt(COSName.DESCENT, -200); it.setInt(COSName.CAP_HEIGHT, 700); it.setInt(COSName.STEM_V, 80)
            }
            val letters = COSDictionary().also {
                it.setItem(COSName.TYPE, COSName.FONT); it.setItem(COSName.SUBTYPE, name("CIDFontType2")); it.setItem(COSName.BASE_FONT, name("PrintJetText"))
                it.setItem(name("CIDSystemInfo"), COSDictionary().also { i ->
                    i.setItem(name("Registry"), COSString("Adobe")); i.setItem(name("Ordering"), COSString("Identity")); i.setInt(name("Supplement"), 0)
                })
                it.setItem(COSName.FONT_DESC, about); it.setInt(COSName.DW, 500); it.setItem(name("CIDToGIDMap"), name("Identity"))
            }
            return COSDictionary().also {
                it.setItem(COSName.TYPE, COSName.FONT); it.setItem(COSName.SUBTYPE, name("Type0")); it.setItem(COSName.BASE_FONT, name("PrintJetText"))
                it.setItem(COSName.ENCODING, name("Identity-H")); it.setItem(name("DescendantFonts"), COSArray().also { a -> a.add(letters) })
                it.setItem(COSName.TO_UNICODE, PDStream(doc).also { s -> s.createOutputStream(COSName.FLATE_DECODE).use { o -> o.write(map.toByteArray(Charsets.US_ASCII)) } })
            }
        }
    }

    internal class TextRun(val range: IntRange, val has: Boolean)

    internal companion object {
        /** Dots per inch of what becomes a picture. */
        const val PRINT = 300f

        /** Long edge of a page's picture: A4 at 300 dpi, and a little more. */
        const val MOST = 4000f

        /** Letters without a form of their own. */
        private val UNSEEN = setOf(Character.FORMAT, Character.CONTROL, Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.COMBINING_SPACING_MARK).map { it.toInt() }

        /** [line] word by word: whether the font [has] all letters of a word, and none is an accent to be put over another. */
        fun runs(line: String, has: (String) -> Boolean): List<TextRun> {
            fun simple(word: String) = word.codePoints().allMatch { cp ->
                val kind = Character.getType(cp)
                kind != Character.NON_SPACING_MARK.toInt() && kind != Character.COMBINING_SPACING_MARK.toInt() && has(String(Character.toChars(cp)))
            }
            val out = mutableListOf<TextRun>()
            for (m in Regex("\\s*\\S+").findAll(line)) {
                val ok = simple(m.value.trim())
                val space = m.value.takeWhile { it.isWhitespace() }
                val last = out.lastOrNull()
                if (last?.has == ok && space.all { it == ' ' }) out[out.lastIndex] = TextRun(last.range.first..m.range.last, ok)
                else {
                    // The space before it belongs to neither.
                    out += TextRun(m.range.first + space.length..m.range.last, ok)
                }
            }
            return out
        }
    }
}
