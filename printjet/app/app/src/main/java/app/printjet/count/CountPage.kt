package app.printjet.count

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import app.printjet.Paper
import app.printjet.scan.JpegInfo
import app.printjet.scan.PageText
import app.printjet.scan.PdfWriter
import app.printjet.scan.TextLine
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Marks as they stand on the photo, on the screen and on the page. [dp]: how many pixels one is. */
internal object Marks {
    const val BLUE = 0xFF1A73E8.toInt()
    private const val RED = 0xFFE53935.toInt()

    private fun text(size: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }

    /**
     * Whether each number fits into its box; if one doesn't, all of them are dots. Its own number
     * may fill [room] of a box or, with [around], every box has to hold the highest number with
     * so much free on each side.
     */
    fun numbersFit(boxes: List<RectF>, size: Float, room: Float = 1f, around: Float? = null): Boolean {
        val p = text(size)
        val high = p.fontMetrics.let { -it.ascent }
        if (around != null) {
            val wide = p.measureText("${boxes.size}")
            return boxes.all { it.height() >= high + 2 * around && it.width() >= wide + 2 * around }
        }
        return boxes.withIndex().all { (i, b) -> b.height() * room >= high && b.width() * room >= p.measureText("${i + 1}") }
    }

    /**
     * The boxes, with a [line] so many dp wide, and in them numbers of [size] dp from 1, or dots
     * ([room] and [around], in dp: see [numbersFit]). Those at the places [red] are about to be removed.
     */
    fun draw(c: Canvas, boxes: List<RectF>, dp: Float, size: Float, line: Float, room: Float = 1f, around: Float? = null, red: Set<Int> = emptySet()) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        boxes.forEachIndexed { i, b ->
            if (i in red) {
                paint.style = Paint.Style.FILL
                paint.color = RED and 0xFFFFFF or (0x4D shl 24)
                c.drawRect(b, paint)
            }
            paint.style = Paint.Style.STROKE
            paint.color = if (i in red) RED else BLUE
            paint.strokeWidth = dp * if (i in red) 2f else line
            c.drawRect(b, paint)
        }
        if (numbersFit(boxes, size * dp, room, around?.let { it * dp })) {
            val p = text(size * dp)
            val down = p.fontMetrics.let { -(it.ascent + it.descent) / 2 }
            boxes.forEachIndexed { i, b ->
                // A dark edge, so white can be read on anything.
                p.style = Paint.Style.STROKE
                p.strokeWidth = 3 * dp
                p.strokeJoin = Paint.Join.ROUND
                p.color = 0xB3000000.toInt()
                c.drawText("${i + 1}", b.centerX(), b.centerY() + down, p)
                p.style = Paint.Style.FILL
                p.color = Color.WHITE
                c.drawText("${i + 1}", b.centerX(), b.centerY() + down, p)
            }
        } else {
            paint.style = Paint.Style.FILL
            for (b in boxes) {
                paint.color = Color.WHITE
                c.drawCircle(b.centerX(), b.centerY(), 4 * dp, paint)
                paint.color = BLUE
                c.drawCircle(b.centerX(), b.centerY(), 3 * dp, paint)
            }
        }
    }
}

/**
 * The page that is saved: the photo with its marks and the total, under it or, on a page across,
 * beside it. [paper] null is "Original": as large as what is on it.
 */
data class CountPage(val showMarks: Boolean = true, val paper: Paper? = null, val landscape: Boolean = false) {

    val sizeName get() = paper?.label ?: "Original"

    /** Places on the page, in dp of a page [SHORT] wide. */
    internal class Layout(val page: Size, val photo: Rect, val textX: Float, val textTop: Float)

    internal fun layout(photo: Size, total: Int): Layout {
        val words = max(paint(LABEL).measureText("Objects:"), paint(TOTAL).measureText("$total")) + 2 * GAP
        val high = GAP + LABEL * LINE + GAP + TOTAL * LINE + GAP
        if (paper == null) {
            val k = SHORT / min(photo.width, photo.height)
            val at = Rect(0f, 0f, photo.width * k, photo.height * k)
            return if (landscape) Layout(Size(at.width + words, max(at.height, high)), at, at.width + words / 2, (max(at.height, high) - high) / 2)
            else Layout(Size(max(at.width, words), at.height + high), at, max(at.width, words) / 2, at.height)
        }
        val long = SHORT * paper.heightPt / paper.widthPt
        val page = if (landscape) Size(long, SHORT) else Size(SHORT, long)
        val room = Size(page.width - 2 * MARGIN - if (landscape) words else 0f, page.height - 2 * MARGIN - if (landscape) 0f else high)
        val k = min(room.width / photo.width, room.height / photo.height)
        val w = photo.width * k
        val h = photo.height * k
        return if (landscape) {
            val top = (page.height - h) / 2
            val left = (page.width - w - words) / 2
            Layout(page, Rect(left, top, left + w, top + h), left + w + words / 2, (page.height - high) / 2)
        } else {
            val left = (page.width - w) / 2
            Layout(page, Rect(left, MARGIN, left + w, MARGIN + h), page.width / 2, MARGIN + h)
        }
    }

    /** The page as a picture whose long edge is at most [edge]; [picture] is [photo], of any size. */
    fun draw(picture: Bitmap, photo: Photo, marks: List<Rect>, edge: Int): Bitmap = draw(picture, photo, marks, edge, layout(Size(photo.width.toFloat(), photo.height.toFloat()), marks.size))

    private fun draw(picture: Bitmap, photo: Photo, marks: List<Rect>, edge: Int, on: Layout): Bitmap {
        val dp = scale(picture, edge, on)
        val out = Bitmap.createBitmap((on.page.width * dp).roundToInt(), (on.page.height * dp).roundToInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(Color.WHITE)
        val place = RectF(on.photo.left * dp, on.photo.top * dp, on.photo.right * dp, on.photo.bottom * dp)
        c.drawBitmap(picture, null, place, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        if (showMarks) {
            val k = place.width() / photo.width
            val boxes = marks.map { RectF(place.left + it.left * k, place.top + it.top * k, place.left + it.right * k, place.top + it.bottom * k) }
            // One set by hand near the photo's edge would reach over the paper and the total.
            c.save()
            c.clipRect(place)
            Marks.draw(c, boxes, dp, NUMBER, line = 1f, room = ROOM)
            c.restore()
        }
        c.drawText("Objects:", on.textX * dp, (on.textTop + GAP + LABEL) * dp, paint(LABEL * dp))
        c.drawText("${marks.size}", on.textX * dp, (on.textTop + 2 * GAP + LABEL * LINE + TOTAL * 0.9f) * dp, paint(TOTAL * dp))
        return out
    }

    /** A page the size of its photo gets no more pixels than the photo has. */
    private fun scale(picture: Bitmap, edge: Int, on: Layout): Float {
        val most = edge / max(on.page.width, on.page.height)
        return if (paper == null) min(most, picture.width / on.photo.width) else most
    }

    /** A PDF of one page, in which "Objects: 24" can be searched. */
    fun writePdf(picture: Bitmap, photo: Photo, marks: List<Rect>, to: File, quality: Int, work: File) {
        val on = layout(Size(photo.width.toFloat(), photo.height.toFloat()), marks.size)
        val jpeg = File.createTempFile("count", ".jpg", work)
        try {
            val drawn = draw(picture, photo, marks, EDGE, on)
            val dp = drawn.width / on.page.width
            check(FileOutputStream(jpeg).use { drawn.compress(Bitmap.CompressFormat.JPEG, quality, it) }) { "The page couldn't be made. The phone may be full." }
            val line = TextLine("Objects: ${marks.size}", (on.textX - 40) * dp, (on.textTop + GAP) * dp, (on.textX + 40) * dp, (on.textTop + GAP + LABEL * LINE) * dp)
            val text = PageText(drawn.width, drawn.height, listOf(line))
            drawn.recycle()
            // An Original page is as long as A4.
            val pt = (if (paper == null) Paper.A4.heightPt else paper.heightPt) / max(on.page.width, on.page.height)
            FileOutputStream(to).use { o ->
                PdfWriter(o).use {
                    it.addPage(on.page.width * pt, on.page.height * pt, PdfWriter.Image.Jpeg(jpeg, checkNotNull(JpegInfo.read(jpeg)) { "The page couldn't be made." }), 0, text)
                    it.finish()
                }
            }
        } catch (e: Throwable) {
            to.delete()
            throw e
        } finally {
            jpeg.delete()
        }
    }

    companion object {
        /** In the order they are offered. */
        val SIZES = listOf(null, Paper.A4, Paper.LETTER, Paper.LEGAL)

        /** Long edge of the saved page: 300 dots an inch on A4. */
        const val EDGE = 3508
        const val PREVIEW_EDGE = 1600

        private const val SHORT = 400f
        private const val MARGIN = 15f
        private const val GAP = 10f
        private const val LABEL = 12f
        private const val TOTAL = 60f
        private const val LINE = 1.2f
        private const val NUMBER = 15f

        /** A number may fill this much of its box. */
        private const val ROOM = 0.8f

        private fun paint(size: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = size
            textAlign = Paint.Align.CENTER
        }
    }
}
