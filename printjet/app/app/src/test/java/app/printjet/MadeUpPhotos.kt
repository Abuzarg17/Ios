package app.printjet

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import app.printjet.scan.Pixels
import java.io.File
import java.io.FileOutputStream
import java.util.Random

/** Pixels in a plain array. */
class ArrayPixels(override val width: Int, override val height: Int, val argb: IntArray = IntArray(width * height)) : Pixels {
    override fun read(y: Int, rows: Int, into: IntArray) = argb.copyInto(into, 0, y * width, (y + rows) * width).let { }
    override fun write(y: Int, rows: Int, from: IntArray) = from.copyInto(argb, y * width, 0, rows * width).let { }

    fun toBitmap(): Bitmap = Bitmap.createBitmap(argb, width, height, Bitmap.Config.ARGB_8888)

    companion object {
        fun of(b: Bitmap) = ArrayPixels(b.width, b.height, IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) })
    }
}

/** Photos of paper that never existed, for the filters, the clean-up and the search for paper. */
object MadeUpPhotos {
    /** A page of made-up writing, 1200 x 1700: print, a line in blue ink, and what [with] says. */
    fun page(colours: Boolean = false, pencil: Boolean = false): Bitmap {
        val b = Bitmap.createBitmap(1200, 1700, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(Color.rgb(250, 249, 246))
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(35, 35, 38); textSize = 64f; typeface = Typeface.DEFAULT_BOLD }
        c.drawText("Garden club: plan for spring", 110f, 190f, p)
        p.typeface = Typeface.DEFAULT
        p.textSize = 34f
        for (i in 0 until 14) c.drawText("${i + 1}. Beds along the wall get ${3 + i * 7 % 11} bags of compost and new edging.", 110f, 300f + i * 56, p)
        p.color = Color.rgb(40, 60, 160)
        p.textSize = 50f
        p.typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
        c.drawText("Seen and agreed, A. Sample", 640f, 1180f, p)
        if (pencil) {
            p.color = Color.rgb(185, 184, 182)
            c.drawText("ask about the water butt!", 160f, 1260f, p)
        }
        if (colours) {
            val sky = Paint().apply { shader = android.graphics.LinearGradient(0f, 1300f, 0f, 1600f, Color.rgb(90, 160, 230), Color.rgb(250, 190, 120), android.graphics.Shader.TileMode.CLAMP) }
            c.drawRect(110f, 1300f, 700f, 1600f, sky)
            p.color = Color.rgb(60, 130, 60)
            c.drawOval(110f, 1500f, 700f, 1700f, p)
            c.drawRect(100f, 1600f, 720f, 1700f, Paint().apply { color = Color.rgb(250, 249, 246) })
            p.color = Color.rgb(200, 40, 50)
            c.drawCircle(950f, 1430f, 110f, p)
        }
        return b
    }

    /** The light of a real room over [b]: [warm] lamps, a [shadow] across the page, some camera noise. */
    fun lit(b: Bitmap, shadow: Boolean = false, warm: Boolean = false, noise: Int = 4): Bitmap {
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        val chance = Random(7)
        for (i in px.indices) {
            val x = i % b.width / b.width.toFloat()
            val y = i / b.width / b.height.toFloat()
            var light = 0.9f - 0.12f * x
            // A phone and an arm between the lamp and the page: a soft edge from corner to corner.
            if (shadow) light *= 1f - 0.5f * ((x + y - 0.85f) / 0.18f).coerceIn(0f, 1f)
            val n = ((chance.nextFloat() + chance.nextFloat() - 1f) * noise).toInt()
            fun one(shift: Int, tint: Float) = ((px[i] shr shift and 0xFF) * light * tint).toInt().plus(n).coerceIn(0, 255) shl shift
            px[i] = (0xFF shl 24) or one(16, 1f) or one(8, if (warm) 0.88f else 1f) or one(0, if (warm) 0.62f else 1f)
        }
        return Bitmap.createBitmap(px, b.width, b.height, Bitmap.Config.ARGB_8888)
    }

    /** [page] lying on a table of [w] x [h] with its corners at [at] (x, y of each, clockwise from the top left). */
    fun onTable(page: Bitmap, w: Int, h: Int, at: FloatArray, table: Int = Color.rgb(70, 50, 38), planks: Boolean = true): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(table)
        val line = Paint().apply { color = Color.argb(60, 0, 0, 0); strokeWidth = 3f }
        if (planks) for (y in 0..h step h / 7) c.drawLine(0f, y.toFloat(), w.toFloat(), y + h / 40f, line)
        val shade = Path().apply { moveTo(at[0] + 8, at[1] + 10); for (i in 1..3) lineTo(at[2 * i] + 8, at[2 * i + 1] + 10); close() }
        c.drawPath(shade, Paint().apply { color = Color.argb(120, 0, 0, 0); maskFilter = BlurMaskFilter(12f, BlurMaskFilter.Blur.NORMAL) })
        val pw = page.width.toFloat()
        val ph = page.height.toFloat()
        val m = Matrix().apply { setPolyToPoly(floatArrayOf(0f, 0f, pw, 0f, pw, ph, 0f, ph), 0, at, 0, 4) }
        c.drawBitmap(page, m, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        return b
    }

    /** A thumb from the left edge and a finger from below, in [skin]. */
    fun withFingers(page: Bitmap, skin: Int = Color.rgb(205, 150, 120)): Bitmap = page.copy(Bitmap.Config.ARGB_8888, true).also { b ->
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = skin; maskFilter = BlurMaskFilter(5f, BlurMaskFilter.Blur.NORMAL) }
        Canvas(b).apply {
            drawRoundRect(-120f, 700f, 95f, 830f, 65f, 65f, p)
            drawRoundRect(500f, 1610f, 610f, 1850f, 55f, 55f, p)
        }
    }

    /** Out of focus: every pixel the mean of those within [r]. */
    fun blurred(b: Bitmap, r: Int): Bitmap {
        val from = ArrayPixels.of(b)
        var px = from.argb
        for ((dx, dy) in listOf(1 to 0, 0 to 1, 1 to 0, 0 to 1)) px = IntArray(px.size) { i ->
            val x = i % b.width
            val y = i / b.width
            val sum = IntArray(3)
            for (d in -r..r) {
                val c = px[(y + d * dy).coerceIn(0, b.height - 1) * b.width + (x + d * dx).coerceIn(0, b.width - 1)]
                for (k in 0..2) sum[k] += c shr (16 - 8 * k) and 0xFF
            }
            val n = 2 * r + 1
            (0xFF shl 24) or (sum[0] / n shl 16) or (sum[1] / n shl 8) or sum[2] / n
        }
        return Bitmap.createBitmap(px, b.width, b.height, Bitmap.Config.ARGB_8888)
    }

    fun jpeg(b: Bitmap, file: File, quality: Int = 92): File = file.apply { FileOutputStream(this).use { b.compress(Bitmap.CompressFormat.JPEG, quality, it) } }

    /** With PRINTJET_SHOTS=<folder>: pictures side by side, half size, to be looked at. */
    fun show(name: String, vararg pictures: Bitmap) {
        val dir = System.getenv("PRINTJET_SHOTS")?.let(::File) ?: return
        dir.mkdirs()
        val h = 850
        val widths = pictures.map { it.width * h / it.height }
        val sheet = Bitmap.createBitmap(widths.sum() + 10 * pictures.size, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(sheet)
        c.drawColor(Color.MAGENTA)
        var x = 0
        pictures.forEachIndexed { i, p ->
            c.drawBitmap(Bitmap.createScaledBitmap(p, widths[i], h, true), x.toFloat(), 0f, null)
            x += widths[i] + 10
        }
        File(dir, "$name.png").outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
