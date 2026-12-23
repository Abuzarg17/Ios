package app.printjet.text

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import app.printjet.markup.Redaction
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.PdfStamp
import app.printjet.pdftools.dropSignatures
import app.printjet.pdftools.fit
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import java.io.File

/**
 * Pages with their handwriting replaced by typed letters. Such a page becomes a picture at 300
 * dpi, because the phone's own letters are needed for all scripts; the others stay as they are.
 */
object TypedPages {

    /** 300 dpi on A4. */
    private const val EDGE = 3508

    /** Copies [from] to [out]; [pages] are all its pages as read. [step] runs before each page that is changed. Blocking. */
    fun write(from: File, out: File, pages: List<TextPage?>, step: (done: Int, of: Int) -> Unit) {
        val hand = pages.indices.filter { pages[it]?.handwritten == true }
        val cut = File(out.path + ".cut")
        try {
            // Programs draw notes, stamps and filled-in fields over the page: there the old writing would stand on the typed letters.
            val base = if (withoutNotes(from, hand, cut)) cut else from
            PDDocument.load(base, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                PdfPictures.use(base) { pictures ->
                    hand.forEachIndexed { i, n ->
                        step(i, hand.size)
                        val page = doc.getPage(n)
                        val drawn = typed(try { pictures.fit(n, EDGE) } catch (e: OutOfMemoryError) { pictures.fit(n, EDGE / 2) }, pages[n]!!)
                        val image = JPEGFactory.createFromImage(doc, drawn, 0.9f)
                        drawn.recycle()
                        val (w, h) = PdfStamp.shownSize(page)
                        page.resources = PDResources()
                        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.OVERWRITE, true).use { it.drawImage(image, PdfStamp.place(page, w / 2, h / 2, w, h, 0f)) }
                    }
                }
                SearchText.write(doc, pages.withIndex().filter { (_, p) -> p != null && (p.source != TextSource.SEEN || p.handwritten) }.associate { (i, p) -> i to p!! })
                doc.dropSignatures()
                doc.save(out)
            }
        } catch (e: Throwable) {
            out.delete()
            throw e
        } finally {
            cut.delete()
        }
    }

    /** Writes [from] to [out] with everything that lies over [pages] in the pages themselves, but for links. False if there is nothing. */
    private fun withoutNotes(from: File, pages: List<Int>, out: File): Boolean = PDDocument.load(from, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
        val with = pages.map(doc::getPage).filter { p -> p.annotations.any { it !is PDAnnotationLink } }
        with.forEach { Redaction.drawAnnotations(doc, it) }
        if (with.isNotEmpty()) doc.save(out)
        with.isNotEmpty()
    }

    /** [picture] with each handwritten line covered in the paper's colour and written again. */
    internal fun typed(picture: Bitmap, page: TextPage): Bitmap {
        val b = if (picture.isMutable) picture else picture.copy(Bitmap.Config.ARGB_8888, true).also { picture.recycle() }
        val lines = page.parts.filterIsInstance<TextPiece>().filter { it.hand && it.text.isNotBlank() }
        fun on(box: Box) = RectF(box.left * b.width, box.top * b.height, box.right * b.width, box.bottom * b.height)
        val covers = lines.map { l -> on(l.box).apply { inset(-height() * 0.12f, -height() * 0.12f) }.let { it to paper(b, it) } }
        val canvas = Canvas(b)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        for ((where, color) in covers) canvas.drawRect(where, paint.apply { this.color = color })
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.SANS_SERIF }
        // One size for the page, as far as the lines have room for it.
        val high = lines.map { it.box.height * b.height / it.text.lines().size }.sorted().let { it[it.size / 2] } * 0.68f
        for ((line, cover) in lines.zip(covers)) {
            val rows = line.text.lines()
            val where = on(line.box)
            pen.color = if (Color.luminance(cover.second) < 0.4f) Color.WHITE else 0xFF111111.toInt()
            rows.forEachIndexed { i, row ->
                pen.textSize = minOf(high, where.height() / rows.size * 0.85f)
                val wide = pen.measureText(row)
                if (wide > where.width()) pen.textSize *= where.width() / wide
                val middle = where.top + where.height() / rows.size * (i + 0.5f)
                canvas.drawText(row, where.left, middle - (pen.fontMetrics.ascent + pen.fontMetrics.descent) / 2, pen)
            }
        }
        return b
    }

    /** The colour around a line of writing: the middle one of the points on its frame. */
    private fun paper(b: Bitmap, r: RectF): Int {
        fun x(v: Float) = v.toInt().coerceIn(0, b.width - 1)
        fun y(v: Float) = v.toInt().coerceIn(0, b.height - 1)
        val points = (0..40).flatMap { i ->
            val px = x(r.left + r.width() * i / 40)
            val py = y(r.top + r.height() * i / 40)
            listOf(b.getPixel(px, y(r.top)), b.getPixel(px, y(r.bottom)), b.getPixel(x(r.left), py), b.getPixel(x(r.right), py))
        }
        fun middle(part: (Int) -> Int) = points.map(part).sorted()[points.size / 2]
        return Color.rgb(middle(Color::red), middle(Color::green), middle(Color::blue))
    }
}
