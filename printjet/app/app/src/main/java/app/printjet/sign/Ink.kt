package app.printjet.sign

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import app.printjet.pdftools.Face
import app.printjet.pdftools.Signature
import app.printjet.scan.ScanImaging
import java.io.File
import java.io.FileOutputStream
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot

/** A point of a drawn line and how thick the line is there, in the pad's pixels. */
data class InkPoint(val x: Float, val y: Float, val width: Float)

/** One movement of the finger; [erase] rubs out what is below it. */
data class InkLine(val points: List<InkPoint>, val erase: Boolean = false)

/** Makes signatures from drawing, typing and photos: black ink on nothing, trimmed to the ink. */
object Ink {

    /**
     * How thick the pen is at [speed] (dp a millisecond): a fast stroke is thin, as with a real
     * pen. The change from [before] is gradual.
     */
    fun width(speed: Float, before: Float?): Float {
        val now = 5f - 3.5f * (speed / 2.5f).coerceIn(0f, 1f)
        return if (before == null) now else before + (now - before) * 0.3f
    }

    /** [weight] is the thin to bold setting: the pen's lines get that many times as thick, the eraser's stay. */
    fun draw(canvas: Canvas, lines: List<InkLine>, color: Int, weight: Float = 1f) {
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).also { it.style = Paint.Style.STROKE; it.strokeCap = Paint.Cap.ROUND; it.color = color }
        val rubber = Paint(pen).also { it.xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
        for (line in lines) if (line.erase) line(canvas, line.points, rubber, 1f) else line(canvas, line.points, pen, weight)
    }

    /** Curves through the middles between the points, so the line has no corners. */
    private fun line(canvas: Canvas, p: List<InkPoint>, paint: Paint, weight: Float) {
        if (p.isEmpty()) return
        fun middle(a: InkPoint, b: InkPoint) = InkPoint((a.x + b.x) / 2, (a.y + b.y) / 2, (a.width + b.width) / 2)
        var at = p[0]
        fun to(b: InkPoint) {
            paint.strokeWidth = (at.width + b.width) / 2 * weight
            canvas.drawLine(at.x, at.y, b.x, b.y, paint)
            at = b
        }
        if (p.size == 1) {
            paint.strokeWidth = at.width * weight
            canvas.drawPoint(at.x, at.y, paint)
            return
        }
        to(middle(p[0], p[1]))
        for (i in 1 until p.size - 1) {
            val from = at
            val by = p[i]
            val end = middle(p[i], p[i + 1])
            val steps = ceil(hypot(end.x - from.x, end.y - from.y) / 3f).toInt().coerceIn(1, 40)
            for (s in 1..steps) {
                val t = s / steps.toFloat()
                val a = (1 - t) * (1 - t)
                val b = 2 * t * (1 - t)
                val c = t * t
                to(InkPoint(a * from.x + b * by.x + c * end.x, a * from.y + b * by.y + c * end.y, a * from.width + b * by.width + c * end.width))
            }
        }
        to(p.last())
    }

    /**
     * The drawing, [over] the ink of a photo if there is one, as a signature picture; null if
     * nothing is left of it. What was drawn beside [width] x [height] makes the picture larger;
     * [weight] is as for [draw].
     */
    fun drawn(lines: List<InkLine>, width: Int, height: Int, over: Bitmap? = null, weight: Float = 1f): Bitmap? {
        if (width <= 0 || height <= 0 || over == null && lines.none { !it.erase }) return null
        val drawn = lines.filter { !it.erase }.flatMap { it.points }
        val left = floor(minOf(0f, drawn.minOfOrNull { it.x - it.width * weight } ?: 0f)).toInt()
        val top = floor(minOf(0f, drawn.minOfOrNull { it.y - it.width * weight } ?: 0f)).toInt()
        val right = ceil(maxOf(width.toFloat(), drawn.maxOfOrNull { it.x + it.width * weight } ?: 0f)).toInt()
        val bottom = ceil(maxOf(height.toFloat(), drawn.maxOfOrNull { it.y + it.width * weight } ?: 0f)).toInt()
        val b = Bitmap.createBitmap(right - left, bottom - top, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(b)
        canvas.translate(-left.toFloat(), -top.toFloat())
        over?.let { canvas.drawBitmap(it, 0f, 0f, null) }
        draw(canvas, lines, BLACK, weight)
        return trimmed(b, if (over == null) 1 else 3)
    }

    /**
     * The width of the pen that touches up a photographed signature, in dp, for [thickness] 0 to
     * 100: at the start, 20, about as thick as a ballpoint's line looks there. The eraser is three
     * times as wide.
     */
    fun touch(thickness: Float, erase: Boolean): Float = (1f + thickness.coerceIn(0f, 100f) * 0.15f) * if (erase) 3f else 1f

    /** [text] in a handwriting font; [weight] 0 (as the font is) to 1 (bold). */
    fun typed(context: Context, text: String, face: Face, weight: Float): Bitmap? {
        if (text.isBlank()) return null
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).also { it.typeface = face.load(context); it.color = BLACK; it.textSize = 200f }
        paint.textSize = minOf(200f, 200f * 1800 / paint.measureText(text.trim()))
        if (weight > 0) {
            paint.style = Paint.Style.FILL_AND_STROKE
            paint.strokeWidth = paint.textSize * 0.04f * weight
            paint.strokeJoin = Paint.Join.ROUND
        }
        // Handwriting fonts swing far outside their letters' boxes.
        val pad = paint.textSize
        val b = Bitmap.createBitmap((paint.measureText(text.trim()) + 2 * pad).toInt(), (paint.textSize * 3).toInt(), Bitmap.Config.ARGB_8888)
        Canvas(b).drawText(text.trim(), pad, paint.textSize * 1.8f, paint)
        return trimmed(b, 1)
    }

    /**
     * The ink in a photo of a signature on paper: what is darker than the paper around it, so
     * shadows don't count. [strength] 0 to 1 takes in fainter ink. Null when there is none.
     */
    fun fromPhoto(photo: Bitmap, strength: Float): Bitmap? = trimmed(lifted(photo, strength), 3)

    /** The same, as large as the photo, whether there is any ink or not. */
    fun lifted(photo: Bitmap, strength: Float): Bitmap {
        val w = photo.width
        val h = photo.height
        val luma = ScanImaging.lumaOf(photo)
        val sum = LongArray((w + 1) * (h + 1))
        for (y in 0 until h) {
            var row = 0L
            for (x in 0 until w) {
                row += luma[y * w + x].toInt() and 0xFF
                sum[(y + 1) * (w + 1) + x + 1] = sum[y * (w + 1) + x + 1] + row
            }
        }
        val r = maxOf(w, h) / 12 + 1
        val least = 70f - 55f * strength.coerceIn(0f, 1f)
        val pixels = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val x0 = maxOf(0, x - r); val x1 = minOf(w, x + r + 1)
            val y0 = maxOf(0, y - r); val y1 = minOf(h, y + r + 1)
            val around = (sum[y1 * (w + 1) + x1] - sum[y0 * (w + 1) + x1] - sum[y1 * (w + 1) + x0] + sum[y0 * (w + 1) + x0]).toFloat() / ((x1 - x0) * (y1 - y0))
            val darker = around - (luma[y * w + x].toInt() and 0xFF)
            pixels[y * w + x] = (((darker - least) / 25f).coerceIn(0f, 1f) * 255).toInt() shl 24
        }
        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }

    /** Cuts to the ink: from the first to the last row and column with at least [least] inked pixels. */
    private fun trimmed(b: Bitmap, least: Int): Bitmap? {
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        val rows = IntArray(b.height)
        val cols = IntArray(b.width)
        for (i in px.indices) if (px[i] ushr 24 > 60) { rows[i / b.width]++; cols[i % b.width]++ }
        val top = rows.indexOfFirst { it >= least }
        val left = cols.indexOfFirst { it >= least }
        if (top < 0 || left < 0) return null
        val bottom = rows.indexOfLast { it >= least }
        val right = cols.indexOfLast { it >= least }
        if (right - left < 4 && bottom - top < 4) return null
        val pad = 4
        val x0 = maxOf(0, left - pad); val y0 = maxOf(0, top - pad)
        return Bitmap.createBitmap(b, x0, y0, minOf(b.width, right + pad + 1) - x0, minOf(b.height, bottom + pad + 1) - y0)
    }

    const val BLACK = 0xFF000000.toInt()
}

/** The saved signatures, newest first; only on this phone, and not in its backups. Blocking. */
class SignatureStore(context: Context) {
    private val dir = File(context.noBackupFilesDir, "signatures")

    fun list(): List<Signature> {
        clean(dir)
        val names = dir.list().orEmpty().toSet()
        return names.filter { it + GONE !in names }.mapNotNull { name ->
            NAME.matchEntire(name)?.let { m -> name to Signature(File(dir, name), m.groupValues[2].toLong(16).toInt(), m.groupValues[3].toInt(), m.groupValues[4].toInt()) }
        }.sortedByDescending { (name, _) -> name.substringBefore('_').toLong() }.map { it.second }
    }

    fun save(ink: Bitmap, color: Int): Signature {
        dir.mkdirs()
        val file = File(dir, "%d_%08x_%dx%d.png".format(java.util.Locale.ROOT, System.currentTimeMillis(), color, ink.width, ink.height))
        try {
            FileOutputStream(file).use { check(ink.compress(Bitmap.CompressFormat.PNG, 100, it)) { "The signature couldn't be saved." } }
        } catch (e: Throwable) {
            file.delete()
            throw e
        }
        return Signature(file, color, ink.width, ink.height)
    }

    /**
     * Off the list. Its picture goes only when PrintJet starts the next time: until then it can be
     * brought [back], and pages being signed with it keep it.
     */
    fun delete(s: Signature) {
        val mark = File(s.file.path + GONE)
        check(mark.exists() || mark.createNewFile()) { "The signature couldn't be deleted." }
    }

    fun back(s: Signature) {
        File(s.file.path + GONE).delete()
    }

    companion object {
        /** When PrintJet starts: what was deleted goes for good, and so does what was being worked with. */
        fun cleanUp(context: Context) {
            clean(File(context.noBackupFilesDir, "signatures"))
            clean(File(context.cacheDir, SignatureModel.WORK)) { it.deleteRecursively() }
        }

        private val NAME = Regex("(\\d+)_([0-9a-f]{8})_(\\d+)x(\\d+)\\.png")

        /** Added to a picture's name, on an empty file beside it: deleted. */
        private const val GONE = ".gone"

        private val cleaned = mutableSetOf<File>()

        /** Once each time PrintJet runs, before anything can use what was deleted. */
        private fun clean(dir: File, how: (File) -> Unit = ::forget) = synchronized(cleaned) {
            if (cleaned.add(dir)) how(dir)
        }

        private fun forget(dir: File) {
            dir.listFiles { f -> f.name.endsWith(GONE) }.orEmpty().forEach {
                // The mark last: a picture without it would be back on the list.
                val picture = File(it.path.removeSuffix(GONE))
                if (picture.delete() || !picture.exists()) it.delete()
            }
        }
    }
}
