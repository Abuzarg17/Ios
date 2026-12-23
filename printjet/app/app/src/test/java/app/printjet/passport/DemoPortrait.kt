package app.printjet.passport

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF

/**
 * The iPhone app's screenshot sitter (DemoMode.portrait()): a flat-illustration head and shoulders,
 * 900 × 1200, against a light grey wall. Eyes and chin are at [FACE].
 */
object DemoPortrait {
    val FACE = FaceMarks(eyeX = 450.0, eyeY = 549.0, rY = 549.0, lY = 549.0, chinY = 778.0)

    fun draw(): Bitmap {
        val bmp = Bitmap.createBitmap(900, 1200, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        val skin = rgb(226, 183, 152)
        val shade = rgb(206, 160, 128)
        val hair = rgb(44, 32, 27)
        val suit = rgb(42, 55, 80)
        val suitDark = rgb(33, 44, 64)
        val shirt = rgb(247, 248, 250)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        fun fill(color: Int, path: Path) { p.style = Paint.Style.FILL; p.color = color; c.drawPath(path, p) }
        fun stroke(color: Int, width: Float, path: Path) {
            p.style = Paint.Style.STROKE; p.strokeWidth = width; p.strokeCap = Paint.Cap.ROUND; p.color = color; c.drawPath(path, p)
        }
        fun poly(vararg pts: Pair<Number, Number>) = Path().apply {
            moveTo(pts[0].first.toFloat(), pts[0].second.toFloat())
            for (q in pts.drop(1)) lineTo(q.first.toFloat(), q.second.toFloat())
            close()
        }
        fun oval(x: Float, y: Float, w: Float, h: Float) = Path().apply { addOval(RectF(x, y, x + w, y + h), Path.Direction.CW) }

        c.drawColor(rgb(234, 237, 241))
        fill(suit, smooth(listOf(20 to 1230, 40 to 1000, 140 to 900, 300 to 845, 450 to 835, 600 to 845, 760 to 900, 860 to 1000, 880 to 1230)))
        fill(shade, smooth(listOf(372 to 735, 368 to 820, 450 to 858, 532 to 820, 528 to 735)))
        fill(shirt, poly(366 to 838, 450 to 940, 534 to 838, 566 to 862, 450 to 995, 334 to 862))
        fill(shade, poly(388 to 836, 450 to 915, 512 to 836, 484 to 818, 416 to 818))
        fill(suitDark, poly(334 to 862, 450 to 995, 440 to 1017, 312 to 877))
        fill(suitDark, poly(566 to 862, 450 to 995, 460 to 1017, 588 to 877))
        fill(shade, oval(280f, 520f, 42f, 92f))
        fill(shade, oval(578f, 520f, 42f, 92f))
        fill(skin, smooth(listOf(450 to 352, 548 to 372, 598 to 450, 604 to 540, 592 to 628, 560 to 705, 505 to 762, 450 to 778,
            395 to 762, 340 to 705, 308 to 628, 296 to 540, 302 to 450, 352 to 372)))
        fill(hair, smooth(listOf(450 to 290, 540 to 302, 604 to 350, 632 to 430, 624 to 520, 604 to 548, 596 to 470, 570 to 418,
            510 to 402, 440 to 396, 392 to 420, 352 to 412, 318 to 440, 300 to 520, 282 to 548, 272 to 450, 296 to 352, 362 to 305)))
        fill(hair, smooth(listOf(350 to 512, 382 to 498, 420 to 502, 418 to 511, 382 to 508, 352 to 519)))
        fill(hair, smooth(listOf(550 to 512, 518 to 498, 480 to 502, 482 to 511, 518 to 508, 548 to 519)))
        for (cx in listOf(386f, 514f)) {
            fill(rgb(251, 251, 251), smooth(listOf(cx - 27 to 550, cx to 538, cx + 27 to 550, cx to 560)))
            fill(rgb(84, 58, 42), oval(cx - 10, 539f, 20f, 20f))
            fill(rgb(18, 14, 12), oval(cx - 4.5f, 544.5f, 9f, 9f))
            stroke(rgb(60, 40, 32), 3f, smooth(listOf(cx - 28 to 551, cx to 536, cx + 28 to 551), closed = false))
        }
        stroke(shade, 4f, smooth(listOf(458 to 560, 462 to 610, 470 to 640), closed = false))
        stroke(shade, 4f, smooth(listOf(432 to 646, 450 to 654, 468 to 646), closed = false))
        fill(rgb(176, 108, 98), smooth(listOf(410 to 694, 432 to 688, 450 to 691, 468 to 688, 490 to 694, 450 to 708)))
        stroke(rgb(140, 80, 72), 2f, smooth(listOf(410 to 694, 450 to 697, 490 to 694), closed = false))
        return bmp
    }

    /** A smooth curve through [pts] (Catmull-Rom as cubic Béziers). */
    private fun smooth(pts: List<Pair<Number, Number>>, closed: Boolean = true): Path {
        val p = pts.map { it.first.toFloat() to it.second.toFloat() }
        val n = p.size
        val path = Path()
        if (n < 2) return path
        path.moveTo(p[0].first, p[0].second)
        val segments = if (closed) n else n - 1
        for (i in 0 until segments) {
            val p0 = if (closed) p[(i - 1 + n) % n] else p[maxOf(i - 1, 0)]
            val p1 = p[i]
            val p2 = p[(i + 1) % n]
            val p3 = if (closed) p[(i + 2) % n] else p[minOf(i + 2, n - 1)]
            path.cubicTo(
                p1.first + (p2.first - p0.first) / 6, p1.second + (p2.second - p0.second) / 6,
                p2.first - (p3.first - p1.first) / 6, p2.second - (p3.second - p1.second) / 6,
                p2.first, p2.second
            )
        }
        if (closed) path.close()
        return path
    }
}
