package app.printjet.sign

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import app.printjet.pdftools.Face
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/** Made-up pages of paper for the tests of finding signatures: print, lines, stamps and signatures, and photos of them. */
class PaperPhoto(private val context: Context, val width: Int = 1240, val height: Int = 1754) {

    val page: Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.WHITE) }
    private val canvas = Canvas(page)

    /** Where the signatures were put. */
    val signed = mutableListOf<Rect>()

    private fun font(name: String) = Typeface.createFromAsset(context.assets, "word-fonts/PJ$name.ttf")

    fun print(text: String, x: Float, y: Float, size: Float, font: String = "ClassicSans-Regular", color: Int = 0xFF1A1A1A.toInt()) = apply {
        canvas.drawText(text, x, y, Paint(Paint.ANTI_ALIAS_FLAG).also { it.typeface = font(font); it.textSize = size; it.color = color })
    }

    /** Lines of made-up words from [from] to [to]. */
    fun body(from: Float, to: Float, size: Float = 26f, font: String = "ClassicSerif-Regular", seed: Int = 1) = apply {
        val r = Random(seed)
        var y = from
        while (y < to) {
            print(generateSequence { WORDS[r.nextInt(WORDS.size)] }.take(11 + r.nextInt(3)).joinToString(" ").take((1000 / (size * 0.48f)).toInt()), 120f, y, size, font)
            y += size * 1.45f
        }
    }

    fun line(x0: Float, y0: Float, x1: Float, y1: Float, thick: Float = 2f) = apply { canvas.drawLine(x0, y0, x1, y1, Paint().also { it.strokeWidth = thick; it.color = Color.BLACK }) }

    fun table(x: Float, y: Float, rows: Int, cols: Int, cw: Float = 220f, ch: Float = 52f) = apply {
        for (r in 0..rows) line(x, y + r * ch, x + cols * cw, y + r * ch)
        for (c in 0..cols) line(x + c * cw, y, x + c * cw, y + rows * ch)
        for (r in 0 until rows) for (c in 0 until cols) print(WORDS[(r * 7 + c * 3) % WORDS.size] + " ${r * 13 + c}", x + c * cw + 10, y + r * ch + 36, 24f)
    }

    fun stamp(x: Float, y: Float, r: Float) = apply {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).also { it.style = Paint.Style.STROKE; it.strokeWidth = 6f; it.color = 0xFF2040A0.toInt() }
        canvas.drawCircle(x, y, r, p)
        canvas.drawCircle(x, y, r * 0.72f, p)
        print("PAID", x - r * 0.5f, y + r * 0.15f, r * 0.45f, "ClassicSans-Bold", 0xFF2040A0.toInt())
    }

    /** A dark picture, as a photo or a filled logo. */
    fun picture(x: Float, y: Float, w: Float, h: Float) = apply {
        val r = Random(5)
        for (i in 0 until 400) canvas.drawRect(x + r.nextFloat() * w * 0.9f, y + r.nextFloat() * h * 0.9f, x + r.nextFloat() * w * 0.9f + w * 0.1f, y + r.nextFloat() * h * 0.9f + h * 0.1f, Paint().also { it.color = Color.rgb(r.nextInt(170), r.nextInt(170), r.nextInt(170)) })
    }

    /** A name in one of the handwriting fonts. */
    fun sign(name: String, x: Float, y: Float, w: Float, face: Face = Face.GREAT_VIBES, color: Int = 0xFF1C2F80.toInt(), angle: Float = -4f) = apply {
        put(Ink.typed(context, name, face, 0.1f)!!, x, y, w, color, angle)
    }

    /** A scrawl of loops and strokes, another for each [seed]. */
    fun scrawl(seed: Int, x: Float, y: Float, w: Float, color: Int = 0xFF151515.toInt(), pen: Float = 7f) = apply {
        val r = Random(seed)
        val lines = mutableListOf<InkLine>()
        var px = 40f
        repeat(1 + r.nextInt(3)) {
            val wide = 200f + r.nextFloat() * 350
            val tall = 60f + r.nextFloat() * 90
            val turns = 3 + r.nextInt(6)
            val slant = 0.2f + r.nextFloat() * 0.5f
            val a = r.nextFloat() * 6
            lines += InkLine((0..120).map { i ->
                val t = i / 120f
                val up = (sin(t * turns * 2 * PI + a) * tall * (1 - t * 0.6f) + sin(t * turns * 3.3 * PI) * tall * 0.3f).toFloat()
                InkPoint(px + t * wide - up * slant + (sin(t * turns * 2 * PI + a + 1.4) * 26).toFloat(), 240 - up, pen * (0.7f + 0.5f * r.nextFloat()))
            })
            px += wide * 0.7f
        }
        if (r.nextBoolean()) lines += InkLine((0..20).map { InkPoint(30f + it * px / 20, 330f + 40 * sin(it / 6f) - it * 3, pen) })
        put(Ink.drawn(lines, 1600, 520)!!, x, y, w, color, 0f)
    }

    private fun put(ink: Bitmap, x: Float, y: Float, w: Float, color: Int, angle: Float) {
        val m = Matrix().also { it.setScale(w / ink.width, w / ink.width); it.postRotate(angle, w / 2, 0f); it.postTranslate(x, y) }
        canvas.drawBitmap(ink, m, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).also { it.colorFilter = android.graphics.PorterDuffColorFilter(color, android.graphics.PorterDuff.Mode.SRC_IN) })
        val box = RectF(0f, 0f, ink.width.toFloat(), ink.height.toFloat()).also { m.mapRect(it) }
        signed += Rect(box.left.toInt(), box.top.toInt(), box.right.toInt(), box.bottom.toInt())
    }

    /**
     * A photo of the page on a dark table: a little askew, lit from one side, noisy. Returns it
     * with where the signatures are in it.
     */
    fun photo(seed: Int = 1, w: Int = 1800, h: Int = 2400, table: Int = 0xFF4A3A2C.toInt()): Pair<Bitmap, List<Rect>> {
        val r = Random(seed)
        fun j() = r.nextFloat() * 70
        val m = Matrix()
        val pw = width.toFloat()
        val ph = height.toFloat()
        m.setPolyToPoly(floatArrayOf(0f, 0f, pw, 0f, pw, ph, 0f, ph), 0, floatArrayOf(110 + j(), 90 + j(), w - 110 - j(), 90 + j(), w - 90 - j(), h - 90 - j(), 90 + j(), h - 90 - j()), 0, 4)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(table)
        for (i in 0 until 60) c.drawLine(0f, i * h / 60f + j(), w.toFloat(), i * h / 60f + j(), Paint().also { it.color = 0x30000000; it.strokeWidth = 2 + j() / 12 })
        c.drawBitmap(page, m, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        val px = IntArray(w * h)
        out.getPixels(px, 0, w, 0, 0, w, h)
        for (i in px.indices) {
            val light = 0.95f - 0.38f * (i % w) / w + 0.05f * (i / w) / h
            val n = r.nextInt(-7, 8)
            fun one(s: Int) = (((px[i] shr s and 255) * 0.88f + 14) * light + n).toInt().coerceIn(0, 255)
            px[i] = Color.rgb(one(16), one(8), (one(0) * 0.93f).toInt())
        }
        out.setPixels(px, 0, w, 0, 0, w, h)
        return out to signed.map { s -> RectF(s).also { m.mapRect(it) }.let { Rect(it.left.toInt(), it.top.toInt(), it.right.toInt(), it.bottom.toInt()) } }
    }

    private companion object {
        val WORDS = "the Tenant agrees to pay monthly rent before fifth day of each month and keep rooms clean Landlord gives notice in writing if any part must be repaired; both parties sign two copies, one for each. Payment by bank transfer 2026 (see page 4) is final".split(" ")
    }
}
