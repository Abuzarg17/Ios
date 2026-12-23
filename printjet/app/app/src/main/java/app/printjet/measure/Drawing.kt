package app.printjet.measure

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import app.printjet.Paper
import app.printjet.scan.JpegInfo
import app.printjet.scan.PageText
import app.printjet.scan.PdfWriter
import app.printjet.scan.TextLine
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/** The sheet the drawing is made on. [ORIGINAL] is cut to the drawing. */
enum class SheetSize(val title: String, val paper: Paper?) {
    ORIGINAL("Original", null), A4("A4", Paper.A4), LETTER("Letter", Paper.LETTER), LEGAL("Legal", Paper.LEGAL)
}

/**
 * A measurement as a clean drawing on white paper: its lines, each with its length, and the
 * total length and area below. [width] and [height] are the sheet's, in points; [draw] draws on
 * a canvas in points.
 *
 * The first line runs along or across the sheet, whichever fits larger, and otherwise as near as
 * possible to how it lay in the photo.
 */
class Drawing(private val measured: Measured, private val unit: LengthUnit, size: SheetSize, lying: Boolean) {

    val width: Int
    val height: Int

    /** The sizes below are for a phone's screen, 360 wide; the sheet is wider. */
    private val k: Float
    private val points: List<Pair<Float, Float>>

    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val totals = Paint(text).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }

    init {
        val (w, h) = (size.paper ?: Paper.A4).run { if (lying) heightPt to widthPt else widthPt to heightPt }
        k = minOf(w, h) / 360f
        text.textSize = 14 * k
        totals.textSize = 14 * k
        val below = GAP * k + totalLines() * LINE * k
        // Room for the drawing: 6 % free on each side, and at least enough for the lengths beside the lines.
        fun free(side: Float) = maxOf(side * 0.06f, (LABEL + 14) * k)
        val across = w - 2 * EDGE * k
        val down = when {
            size.paper != null -> h - 2 * EDGE * k - below
            // Cut to the drawing: an upright sheet isn't wider than high, a lying one not higher than wide.
            lying -> w - 2 * EDGE * k - below
            else -> 2 * w - 2 * EDGE * k - below
        }
        val room = across - 2 * free(across) to down - 2 * free(down)

        val best = turned(room.first, room.second)
        val left = best.minOf { it.first }
        val top = best.minOf { it.second }
        val wide = best.maxOf { it.first } - left
        val high = best.maxOf { it.second } - top
        val scale = minOf(room.first / wide.coerceAtLeast(TINY), room.second / high.coerceAtLeast(TINY))

        width = w
        height = if (size.paper != null) h else {
            val needed = high * scale + 2 * free(down) + 2 * EDGE * k + below
            needed.toFloat().roundToInt().coerceIn(if (lying) w / 2 else w, if (lying) w else 2 * w)
        }
        val middle = EDGE * k + (height - 2 * EDGE * k - below) / 2
        points = best.map { (x, y) -> (w / 2 + (x - left - wide / 2) * scale).toFloat() to (middle + (y - top - high / 2) * scale).toFloat() }
    }

    /** The points turned so that the first line is parallel to a side of the room it is for. */
    private fun turned(across: Float, down: Float): List<Pair<Double, Double>> {
        val (a, b) = measured.lines.first()
        val first = atan2(b.y - a.y, b.x - a.x)
        val ways = (0..3).map { quarter ->
            // Between -180 and 180 degrees.
            val angle = (quarter * PI / 2 - first).let { atan2(sin(it), cos(it)) }
            val turned = measured.places.map { (x, y) -> x * cos(angle) - y * sin(angle) to x * sin(angle) + y * cos(angle) }
            val wide = turned.maxOf { it.first } - turned.minOf { it.first }
            val high = turned.maxOf { it.second } - turned.minOf { it.second }
            Triple(minOf(across / wide.coerceAtLeast(TINY), down / high.coerceAtLeast(TINY)), abs(angle), turned)
        }
        val largest = ways.maxOf { it.first }
        return ways.filter { it.first > largest * 0.99 }.minBy { it.second }.third
    }

    private fun totalLines() = if (measured.area == null) 1 else 2

    fun draw(canvas: Canvas) {
        canvas.drawColor(Color.WHITE)
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = LINES; strokeWidth = 1.5f * k; strokeCap = Paint.Cap.ROUND }
        val ends = points.zipWithNext() + if (measured.lines.size == points.size) listOf(points.last() to points.first()) else emptyList()
        for ((a, b) in ends) canvas.drawLine(a.first, a.second, b.first, b.second, line)
        line.color = POINTS
        for ((x, y) in points) canvas.drawCircle(x, y, 3 * k, line)

        // The lengths stand outside the shape: on the left of each line when it runs clockwise.
        val turn = points.indices.sumOf { i -> val (a, b) = points[i] to points[(i + 1) % points.size]; (a.first * b.second - b.first * a.second).toDouble() }
        ends.forEachIndexed { i, (a, b) -> label(canvas, unit.length(measured.lines[i].let { (p, q) -> p.to(q) }), a, b, outsideLeft = turn >= 0) }
        totals(canvas)
    }

    private fun label(canvas: Canvas, words: String, a: Pair<Float, Float>, b: Pair<Float, Float>, outsideLeft: Boolean) {
        val far = hypot(b.first - a.first, b.second - a.second)
        val paint = Paint(text)
        // A short line gets smaller words, down to what can still be read.
        paint.textSize *= (far / paint.measureText(words).coerceAtLeast(1f)).coerceIn(0.6f, 1f)
        val angle = Math.toDegrees(atan2(b.second - a.second, b.first - a.first).toDouble()).toFloat()
        // Never upside down; then what was on the line's left is on its right.
        val over = angle > 90.5f || angle < -89.5f
        canvas.save()
        canvas.translate((a.first + b.first) / 2, (a.second + b.second) / 2)
        canvas.rotate(if (over) angle + 180 else angle)
        val above = outsideLeft != over
        canvas.drawText(words, -paint.measureText(words) / 2, if (above) -LABEL * k else LABEL * k - paint.ascent(), paint)
        canvas.restore()
    }

    private fun totals(canvas: Canvas) {
        fun row(words: String, raised: String, y: Float) {
            val small = Paint(totals).apply { textSize = 10 * k }
            val x = (width - totals.measureText(words) - small.measureText(raised)) / 2
            canvas.drawText(words, x, y, totals)
            canvas.drawText(raised, x + totals.measureText(words), y + totals.ascent() * 0.4f, small)
        }
        row(totalLength, "", totalsTop - totals.ascent())
        area?.let { row(it, "2", totalsTop + LINE * k - totals.ascent()) }
    }

    private val totalsTop get() = height - (EDGE + totalLines() * LINE) * k
    private val totalLength get() = "Total length = ${unit.length(measured.total)}"
    private val area get() = measured.area?.let { "Area = ${unit.area(it)}" }

    /** The totals, for a screen reader. */
    val description: String get() = listOfNotNull("Drawing", totalLength, area?.let { "$it²" }).joinToString(". ")

    /** With [dpi] dots an inch. Off the main thread. */
    fun picture(dpi: Float): Bitmap =
        Bitmap.createBitmap((width * dpi / 72).roundToInt(), (height * dpi / 72).roundToInt(), Bitmap.Config.ARGB_8888).also { b ->
            val canvas = Canvas(b)
            canvas.scale(b.width / width.toFloat(), b.height / height.toFloat())
            draw(canvas)
        }

    fun writeJpeg(to: File, quality: Int) {
        val b = picture(DPI)
        try {
            FileOutputStream(to).use { check(b.compress(Bitmap.CompressFormat.JPEG, quality, it)) { "The picture couldn't be made." } }
        } finally {
            b.recycle()
        }
    }

    /** One page with the picture, and the totals as unseen text, so that they can be searched and copied. */
    fun writePdf(to: File, quality: Int) {
        val jpeg = File(to.path + ".jpg")
        try {
            writeJpeg(jpeg, quality)
            val words = listOfNotNull(totalLength, area?.let { "$it²" }).mapIndexed { i, s ->
                val (x, y) = (width - totals.measureText(s)) / 2 to totalsTop + i * LINE * k
                TextLine(s, x, y, width - x, y + LINE * k)
            }
            FileOutputStream(to).use { out ->
                PdfWriter(out).use { pdf ->
                    pdf.addPage(width.toFloat(), height.toFloat(), PdfWriter.Image.Jpeg(jpeg, checkNotNull(JpegInfo.read(jpeg))), text = PageText(width, height, words))
                    pdf.finish()
                }
            }
        } finally {
            jpeg.delete()
        }
    }

    private companion object {
        const val DPI = 300f
        val LINES = Color.parseColor("#495795")
        val POINTS = Color.parseColor("#19B4FF")
        /** Around everything; between the drawing and the totals; for a line of the totals; between a line and its length. */
        const val EDGE = 20f
        const val GAP = 24f
        const val LINE = 20f
        const val LABEL = 6f
        const val TINY = 1e-6
    }
}
