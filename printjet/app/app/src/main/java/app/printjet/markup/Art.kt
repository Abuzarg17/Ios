package app.printjet.markup

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.util.LruCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import app.printjet.scan.Corners
import app.printjet.scan.ScanImaging
import app.printjet.scan.straightened
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Draws the objects of a page, on the screen and on pages that are saved as pictures; keeps the pictures it needs. */
class Art(private val context: Context) {

    private val pictures = object : LruCache<Any, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: Any, value: Bitmap) = value.byteCount
    }

    /** At most 240 x 240 pixels each. */
    private val blurs = LruCache<Any, Bitmap>(24)

    /** What a picture looks like depends on this, not on how it is flipped or how strong it is. */
    private fun keyOf(look: Look): Any? = when (look) {
        is Photo -> look.copy(opacity = 1f, flipX = false, flipY = false)
        is Signed -> look.signature.file
        else -> null
    }

    /** The picture of [look] for the screen, if it has been loaded. */
    fun loaded(look: Look): Bitmap? = keyOf(look)?.let(pictures::get)

    /**
     * Loads the pictures of a page's objects, the more there are the smaller, so that there is
     * room for all of them. True if there is something new. Blocking: call off the main thread.
     */
    fun load(looks: List<Look>): Boolean {
        val wanted = looks.mapNotNull { l -> keyOf(l)?.let { it to l } }.toMap()
        var edge = SCREEN
        var n = FULL
        while (n < wanted.size) { n *= 2; edge = (edge / 1.42f).toInt() }
        var new = false
        for ((key, look) in wanted) {
            if (pictures.get(key)?.let { maxOf(it.width, it.height) <= edge } == true) continue
            runCatching { make(look, edge) }.getOrNull()?.let { pictures.put(key, it); new = true }
        }
        return new
    }

    /** Another document: its pictures can have the same names. */
    fun clear() {
        pictures.evictAll()
        blurs.evictAll()
    }

    /** The picture of a photo or a signature (black), its long edge at most [edge]; not cached. */
    fun make(look: Look, edge: Int): Bitmap = when (look) {
        is Photo -> photo(look, edge)
        is Signed -> ScanImaging.decodeSampled(look.signature.file, edge, clear = true) ?: error("The signature can't be read.")
        else -> error("This has no picture.")
    }

    private fun photo(look: Photo, edge: Int): Bitmap {
        // With a frame around a part of it, that part gets the pixels.
        val part = look.crop?.let { c -> Corners.of(c).let { maxOf(it.width, it.height) } }?.coerceAtLeast(0.1f) ?: 1f
        var picture = ScanImaging.decodeUpright(look.source, (edge / part).roundToInt().coerceAtMost(MOST), clear = true) ?: error("A picture can't be read.")
        look.crop?.let { c ->
            val whole = picture
            picture = whole.straightened(Corners.of(c.map { Offset(it.x * whole.width, it.y * whole.height) }))
            // Cut out of a photo it is still one without holes, to be saved as a JPEG.
            picture.setHasAlpha(whole.hasAlpha())
            whole.recycle()
        }
        if (look.clear) picture = picture.withoutWhite()
        return picture
    }

    /**
     * Draws the objects of a page over its picture [paper]. What is blurred is worked out once
     * and used again until something under it changes.
     */
    fun draw(canvas: Canvas, items: List<Item>, page: Size, paper: Bitmap?) {
        items.count { it.look is Blur }.let { if (it * 2 > blurs.maxSize()) blurs.resize(it * 2) }

        /** What shows through [items] number [n]: what it touches, and what the blurred ones among that touch. */
        fun below(n: Int): List<Int> {
            val areas = mutableListOf(items[n].bounds)
            return (n - 1 downTo 0).filter { k -> areas.any { it.overlaps(items[k].bounds) }.also { if (it && items[k].look is Blur) areas += items[k].bounds } }.reversed()
        }

        fun draw(to: Canvas, n: Int, item: Item = items[n]) {
            if (item.look !is Blur) return draw(to, item, page) {}
            val under = below(n)
            // A picture that is still being read will change what is blurred.
            val same = Triple(System.identityHashCode(paper), under.map(items::get), under.map { loaded(items[it].look) != null })
            draw(to, item, page, same = same) { small ->
                paper?.let { small.drawBitmap(it, null, RectF(0f, 0f, page.width, page.height), null) }
                for (k in under) draw(small, k)
            }
        }
        items.forEachIndexed { n, item ->
            val look = item.look
            draw(canvas, n, if (look is Words && look.text.isEmpty()) item.copy(look = look.copy(text = Lettering.HINT, color = look.color.faded(0.4f))) else item)
        }
    }

    /** The colour that a page with [items] on it has [at] a place, as it is seen on the screen. */
    fun colorAt(at: Offset, items: List<Item>, page: Size, paper: Bitmap): Int {
        val scale = paper.width / page.width
        val spot = Bitmap.createBitmap(3, 3, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(spot)
        canvas.translate(1.5f - at.x * scale, 1.5f - at.y * scale)
        canvas.scale(scale, scale)
        canvas.drawBitmap(paper, null, RectF(0f, 0f, page.width, page.height), null)
        draw(canvas, items, page, paper)
        return spot.colorAround(1, 1, 1)
    }

    /**
     * Draws [item] on [canvas], whose units are the points of the [page]. [under] draws the page and what
     * is below the item, for Blur; as long as [same] stays equal, what that gave last is used again.
     * A picture that isn't loaded is left out, or made when [wait]ing.
     */
    fun draw(canvas: Canvas, item: Item, page: Size, wait: Boolean = false, same: Any? = null, under: (Canvas) -> Unit) {
        canvas.save()
        canvas.translate(item.x, item.y)
        canvas.rotate(item.angle)
        canvas.translate(-item.w / 2, -item.h / 2)
        val box = RectF(0f, 0f, item.w, item.h)
        when (val look = item.look) {
            is Words -> Lettering.draw(context, canvas, look, item.w, item.h)
            is Photo, is Signed -> {
                val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
                if (look is Photo) {
                    paint.alpha = (look.opacity * 255).roundToInt()
                    canvas.scale(if (look.flipX) -1f else 1f, if (look.flipY) -1f else 1f, item.w / 2, item.h / 2)
                } else if (look is Signed) paint.colorFilter = PorterDuffColorFilter(look.color, PorterDuff.Mode.SRC_IN)
                (loaded(look) ?: if (wait) make(look, SCREEN) else null)?.let { canvas.drawBitmap(it, null, box, paint) }
            }
            is Drawing -> {
                canvas.scale(item.w / look.width, item.h / look.height)
                strokes(canvas, look)
            }
            is Shape -> {
                val line = look.border(item.w, item.h)
                val path = Path().also { look.kind.trace(PathTracer(it), item.w, item.h, if (look.edge != null) line / 2 else 0f) }
                look.fill?.takeIf { look.kind.filled }?.let { canvas.drawPath(path, fill(it)) }
                look.edge?.let { canvas.drawPath(path, line(it, line, look.kind.filled)) }
            }
            is Mark -> {
                val path = Path().also { look.kind.trace(PathTracer(it), item.w, item.h) }
                canvas.drawPath(path, if (look.kind == MarkKind.DOT) fill(look.color) else line(look.color, look.kind.line * minOf(item.w, item.h), false))
            }
            is Patch -> canvas.drawRect(box, fill(look.color or OPAQUE))
            Blur -> {
                val key = same?.let { it to item }
                val b = key?.let(blurs::get) ?: blurred(item, page, under).also { if (key != null) blurs.put(key, it) }
                canvas.drawBitmap(b, null, box, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
            }
        }
        canvas.restore()
    }

    companion object {
        /** Long edge of a picture on the screen. */
        const val SCREEN = 1600

        /** As many can have that size. */
        private const val FULL = 4

        /** No picture is decoded larger than this. */
        private const val MOST = 6000

        const val OPAQUE = 0xFF000000.toInt()

        private fun fill(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).also { it.color = color }

        /** [sharp]: with pointed corners, as closed shapes have. */
        private fun line(color: Int, width: Float, sharp: Boolean) = fill(color).also {
            it.style = Paint.Style.STROKE
            it.strokeWidth = width
            it.strokeCap = Paint.Cap.ROUND
            it.strokeJoin = if (sharp) Paint.Join.MITER else Paint.Join.ROUND
        }

        fun strokes(canvas: Canvas, look: Drawing) {
            // What is rubbed out is rubbed out of the drawing, not of the page.
            val rubbed = look.strokes.any { it.erase }
            if (rubbed) canvas.saveLayer(null, null)
            for (s in look.strokes) stroke(canvas, s)
            if (rubbed) canvas.restore()
        }

        fun stroke(canvas: Canvas, s: Stroke) {
            val paint = line(if (s.erase) OPAQUE else s.color, s.width, false)
            if (s.erase) paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
            canvas.drawPath(Path().also { s.trace(PathTracer(it)) }, paint)
        }

        /** A drawing as a picture, [dots] pixels for each of its points; null if everything is rubbed out. */
        fun raster(look: Drawing, dots: Float): Bitmap? {
            val b = Bitmap.createBitmap(ceil(look.width * dots).toInt().coerceAtLeast(1), ceil(look.height * dots).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            Canvas(b).also { it.scale(b.width / look.width, b.height / look.height); strokes(it, look) }
            val row = IntArray(b.width)
            for (y in 0 until b.height) {
                b.getPixels(row, 0, b.width, 0, y, b.width, 1)
                if (row.any { it ushr 24 > 8 }) return b
            }
            b.recycle()
            return null
        }

        /** Part of a page made unreadable: drawn small, then smoothed over about a tenth of its width and height, or more. */
        private fun blurred(item: Item, page: Size, under: (Canvas) -> Unit): Bitmap {
            val k = minOf(SMALL / maxOf(item.w, item.h), 1f)
            val b = Bitmap.createBitmap((item.w * k).roundToInt().coerceAtLeast(1), (item.h * k).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            Canvas(b).also {
                it.drawColor(Color.WHITE)
                it.scale(b.width / item.w, b.height / item.h)
                it.translate(item.w / 2, item.h / 2)
                it.rotate(-item.angle)
                it.translate(-item.x, -item.y)
                under(it)
            }
            // Three times a plain average is almost a Gaussian. A close frame has few large letters or
            // one line of small ones in it: they need more than a tenth, whatever the size of the page.
            val least = maxOf(page.minDimension * 0.02f, minOf(minOf(item.w, item.h) * 0.18f, page.minDimension * 0.04f))
            fun reach(side: Float) = maxOf(side * 0.06f, least)
            return b.also { smooth(it, ceil(reach(item.w) * k).toInt(), ceil(reach(item.h) * k).toInt()) }
        }

        /** Averages every pixel with those up to [rx] and [ry] away, three times. Inside the picture only. */
        internal fun smooth(b: Bitmap, rx: Int, ry: Int) {
            val w = b.width
            val h = b.height
            val px = IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h) }
            val line = IntArray(maxOf(w, h))
            fun pass(start: Int, step: Int, n: Int, r: Int) {
                var red = 0; var green = 0; var blue = 0; var count = 0
                fun take(i: Int, sign: Int) {
                    if (i !in 0 until n) return
                    val c = px[start + i * step]
                    red += sign * (c shr 16 and 255); green += sign * (c shr 8 and 255); blue += sign * (c and 255); count += sign
                }
                for (i in 0 until r) take(i, 1)
                for (i in 0 until n) {
                    take(i + r, 1)
                    line[i] = OPAQUE or (red / count shl 16) or (green / count shl 8) or (blue / count)
                    take(i - r, -1)
                }
                for (i in 0 until n) px[start + i * step] = line[i]
            }
            repeat(3) {
                for (y in 0 until h) pass(y * w, 1, w, rx)
                for (x in 0 until w) pass(x, w, h, ry)
            }
            b.setPixels(px, 0, w, 0, 0, w, h)
        }

        /** Long edge of the small picture that is blurred: nothing sharper is ever kept. */
        private const val SMALL = 240f
    }
}

/** White paper becomes see-through, softly at the edges of what is on it. Recycles this picture. */
internal fun Bitmap.withoutWhite(): Bitmap {
    val out = if (isMutable && config == Bitmap.Config.ARGB_8888) this else copy(Bitmap.Config.ARGB_8888, true).also { recycle() }
    out.setHasAlpha(true)
    val row = IntArray(out.width)
    for (y in 0 until out.height) {
        out.getPixels(row, 0, out.width, 0, y, out.width, 1)
        for (x in row.indices) {
            val c = row[x]
            // Colours are kept: only where red, green and blue are all high it is white.
            val least = minOf(c shr 16 and 255, c shr 8 and 255, c and 255)
            if (least > SOLID) row[x] = c and 0xFFFFFF or ((c ushr 24) * (CLEAR - least).coerceAtLeast(0) / (CLEAR - SOLID) shl 24)
        }
        out.setPixels(row, 0, out.width, 0, y, out.width, 1)
    }
    return out
}

private const val SOLID = 215
private const val CLEAR = 245

/** The colour most of the pixels around ([x], [y]) have, a few more or less light ones counted as the same: the paper's, not a letter's edge. */
internal fun Bitmap.colorAround(x: Int, y: Int, reach: Int = 3): Int {
    val l = (x - reach).coerceIn(0, width - 1); val r = (x + reach).coerceIn(0, width - 1)
    val t = (y - reach).coerceIn(0, height - 1); val b = (y + reach).coerceIn(0, height - 1)
    return colorOf(l, t, r - l + 1, b - t + 1)
}

/** The colour most of the pixels in this part have. */
internal fun Bitmap.colorOf(x: Int, y: Int, w: Int, h: Int): Int {
    val px = IntArray(w * h).also { getPixels(it, 0, w, x, y, w, h) }
    val most = px.groupBy { it and 0xF0F0F0 }.maxBy { it.value.size }.value
    fun mean(shift: Int) = most.sumOf { it shr shift and 255 } / most.size
    return Art.OPAQUE or (mean(16) shl 16) or (mean(8) shl 8) or mean(0)
}
