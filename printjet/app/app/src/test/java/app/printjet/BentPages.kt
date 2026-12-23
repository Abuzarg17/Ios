package app.printjet

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import androidx.compose.ui.geometry.Offset
import app.printjet.scan.Corners
import app.printjet.scan.Flat
import app.printjet.scan.straightened
import java.util.Random
import java.util.stream.IntStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Made-up pages, bent in a known way and seen by a camera from a known place: every point of the photo is known on the page. */
object BentPages {

    private val WORDS = ("the garden beds along wall get compost and new edging before spring because heavy rain washed soil away last year " +
        "neighbours bring tools gloves seeds small trees for planting near gate where children play every quiet afternoon while others paint " +
        "old benches repair fence count pots label rows water young plants keep list what grows best without much shade").split(" ")
    private const val ARABIC = "حديقة الحي تحتاج إلى تربة جديدة قبل الربيع لأن المطر الغزير جرف التراب في العام الماضي ويأتي الجيران بالأدوات والبذور الصغيرة"

    fun words(seed: Int) = Random(seed.toLong()).let { r -> generateSequence { WORDS[r.nextInt(WORDS.size)] } }

    enum class Kind { TEXT, TWO_COLUMNS, TABLE, LARGE, ARABIC, PHOTO_AND_LINES, SMALL, SPREAD, RULED, SLANTED, ROUND, POEM, HANDWRITING, PHOTO, EMPTY, FEW_LINES, DRAWING }

    /** A flat page of 1500 x 2100 pixels: A5 at about 250 dots an inch, or A4 at 180. */
    fun page(kind: Kind, seed: Int = 1): Bitmap {
        val b = Bitmap.createBitmap(1500, 2100, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(Color.rgb(250, 248, 243))
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(35, 35, 38); typeface = Typeface.SERIF }
        val next = words(seed).iterator()
        fun lines(left: Float, right: Float, top: Float, bottom: Float, size: Float, justified: Boolean = true) {
            p.textSize = size
            var y = top + size
            var n = 0
            while (y < bottom) {
                val line = ArrayList<String>()
                val indent = if (n % 7 == 0) size * 1.5f else 0f
                while (p.measureText((line + "xxxxxx").joinToString(" ")) < right - left - indent) line += next.next()
                val last = n % 7 == 6
                val spare = if (justified && !last) (right - left - indent - p.measureText(line.joinToString(" "))) / max(1, line.size - 1) else 0f
                var x = left + indent
                for (w in if (last) line.take(line.size / 2) else line) { c.drawText(w, x, y, p); x += p.measureText("$w ") + spare }
                y += size * 1.45f
                n++
            }
        }
        fun photo(l: Float, t: Float, r: Float, bottom: Float) {
            c.drawRect(l, t, r, bottom, Paint().apply { shader = LinearGradient(l, t, r, bottom, Color.rgb(80, 130, 190), Color.rgb(190, 170, 90), Shader.TileMode.CLAMP) })
            val chance = Random(seed.toLong())
            repeat(60) {
                p.color = Color.rgb(chance.nextInt(200), chance.nextInt(200), chance.nextInt(200))
                c.drawCircle(l + 60 + chance.nextFloat() * (r - l - 120), t + 60 + chance.nextFloat() * (bottom - t - 120), 8 + chance.nextFloat() * 50, p)
            }
            p.color = Color.rgb(35, 35, 38)
        }
        when (kind) {
            Kind.TEXT -> { p.textSize = 70f; c.drawText("The garden club", 160f, 240f, p); lines(160f, 1340f, 300f, 1940f, 34f) }
            Kind.SMALL -> lines(130f, 1370f, 130f, 1970f, 23f)
            Kind.LARGE -> lines(140f, 1360f, 160f, 1950f, 84f, justified = false)
            Kind.TWO_COLUMNS -> { lines(120f, 710f, 160f, 1950f, 29f); lines(790f, 1380f, 160f, 1950f, 29f) }
            Kind.ARABIC -> {
                p.textSize = 44f
                p.textAlign = Paint.Align.RIGHT
                val w = ARABIC.split(" ")
                for (n in 0 until 24) c.drawText(List(11) { w[(n * 7 + it * 3) % w.size] }.joinToString(" "), 1350f, 220f + n * 74, p)
            }
            Kind.TABLE -> {
                p.textSize = 32f
                val line = Paint().apply { color = Color.rgb(60, 60, 60); strokeWidth = 3f }
                for (r in 0..24) c.drawLine(150f, 200f + r * 70, 1350f, 200f + r * 70, line)
                for (k in 0..4) c.drawLine(150f + k * 300, 200f, 150f + k * 300, 200f + 24 * 70, line)
                for (r in 0 until 24) for (k in 0 until 4) c.drawText(if (k == 0) next.next() + " " + next.next() else "${(r * 37 + k * 91) % 900 + 100}.${k}0", 170f + k * 300, 247f + r * 70, p)
            }
            Kind.PHOTO_AND_LINES -> { photo(160f, 180f, 1340f, 1250f); lines(160f, 1340f, 1300f, 1920f, 34f) }
            Kind.PHOTO -> photo(60f, 60f, 1440f, 2040f)
            Kind.DRAWING -> {
                val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(40, 40, 50); strokeWidth = 5f; style = Paint.Style.STROKE }
                val chance = Random(seed.toLong())
                repeat(40) { c.drawOval(chance.nextFloat() * 1200, chance.nextFloat() * 1800, 200 + chance.nextFloat() * 1200, 200 + chance.nextFloat() * 1800, pen) }
            }
            Kind.FEW_LINES -> lines(160f, 1340f, 300f, 460f, 34f)
            Kind.HANDWRITING -> {
                val chance = Random(seed.toLong())
                p.typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
                p.textSize = 48f
                for (n in 0 until 20) {
                    var x = 150f + chance.nextInt(60)
                    val up = (chance.nextFloat() - 0.5f) * 0.09f
                    val wave = 8 + chance.nextFloat() * 14
                    val phase = chance.nextFloat() * 6
                    while (x < 1200) { val w = next.next(); c.drawText(w, x, 240f + n * 86 + (x - 150) * up + wave * sin(x / 160 + phase), p); x += p.measureText("$w ") }
                }
            }
            Kind.SPREAD -> { lines(90f, 680f, 160f, 1950f, 28f); lines(820f, 1410f, 160f, 1950f, 28f) }
            Kind.POEM -> { p.textSize = 40f; p.textAlign = Paint.Align.CENTER; for (n in 0 until 26) if (n % 5 != 4) c.drawText(List(3 + n * 7 % 5) { next.next() }.joinToString(" "), 750f, 260f + n * 64, p) }
            Kind.RULED -> {
                val line = Paint().apply { color = Color.rgb(150, 170, 200); strokeWidth = 3f }
                for (n in 0 until 24) c.drawLine(0f, 230f + n * 75, 1500f, 230f + n * 75, line)
                p.typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
                p.textSize = 50f
                val chance = Random(seed.toLong())
                for (n in 0 until 20) { var x = 180f; while (x < 1150) { val w = next.next(); c.drawText(w, x, 222f + n * 75 - chance.nextInt(12), p); x += p.measureText("$w ") } }
            }
            // Flat, but not what one expects of lines: text at different angles, and round a seal.
            Kind.SLANTED -> for ((k, turn) in listOf(-8f, 5f, 0f, 11f).withIndex()) { c.save(); c.rotate(turn, 750f, 300f + k * 480); lines(200f, 1300f, 120f + k * 480, 420f + k * 480, 34f); c.restore() }
            Kind.ROUND -> {
                p.textSize = 40f
                for (k in 0 until 9) {
                    val way = android.graphics.Path().apply { addArc(150f - k * 20, 300f + k * 130, 1350f + k * 20, 1500f + k * 130, 210f, 120f) }
                    c.drawTextOnPath(words(k).take(9).joinToString(" "), way, 0f, 0f, p)
                }
            }
            Kind.EMPTY -> {}
        }
        return b
    }

    /**
     * How a page lies: its slope (up from the table, in radians) at each part of its width. [pitch],
     * [yaw] and [roll]: the camera's turns in degrees. [far]: its distance in page heights.
     */
    class Pose(val name: String, val pitch: Double = 0.0, val yaw: Double = 0.0, val roll: Double = 0.0, val far: Double = 1.35, val lens: Double = 0.75, val slope: (Double) -> Double)

    /** As a book's page: steep at the fold (left), then falling a little to the outer edge. */
    val BOOK = { s: Double -> 0.95 * exp(-s / 0.16) - 0.22 * s }
    /** A sheet that was rolled up: higher in the middle. */
    val ROLLED = { s: Double -> 0.75 * (0.5 - s) }
    /** Once folded in the middle, and opened again. */
    val FOLDED = { s: Double -> -0.28 * kotlin.math.tanh((s - 0.5) / 0.035) }
    /** A slight S. */
    val WAVE = { s: Double -> 0.3 * cos(2 * PI * s) }
    val FLAT = { _: Double -> 0.0 }
    /** An open book: both pages rise from the fold in the middle. */
    val OPEN = { s: Double -> val d = abs(s - 0.5); (if (s > 0.5) 1 else -1) * (0.8 * exp(-d / 0.09) - 0.16 * d) }

    /** The photo, and where each of its places is on the page. */
    class Photo(val picture: Bitmap, val corners: Corners, private val on: (Double, Double) -> Pair<Double, Double>) {

        /** The same with the phone turned: the page lies on its side, its top to the right. */
        fun onItsSide(): Photo {
            val h = picture.height
            val b = Bitmap.createBitmap(picture, 0, 0, picture.width, h, android.graphics.Matrix().apply { postRotate(90f) }, true)
            return Photo(b, Corners.of(corners.all.map { Offset(h - it.y, it.x) }.let { listOf(it[3], it[0], it[1], it[2]) })) { x, y -> on(y, h - x) }
        }

        /** As Google's scanner hands it over: cut out between its corners, and nothing else kept. */
        fun cutOut(): Photo {
            val b = picture.straightened(corners)
            val m = android.graphics.Matrix().apply { setPolyToPoly(Corners.all(b.width.toFloat(), b.height.toFloat()).all.flatMap { listOf(it.x, it.y) }.toFloatArray(), 0, corners.all.flatMap { listOf(it.x, it.y) }.toFloatArray(), 0, 4) }
            return Photo(b, Corners.all(b.width.toFloat(), b.height.toFloat())) { x, y -> floatArrayOf(x.toFloat(), y.toFloat()).also { m.mapPoints(it) }.let { on(it[0].toDouble(), it[1].toDouble()) } }
        }

        fun with(corners: Corners) = Photo(picture, corners, on)

        /** Where on the page (0..1 of its width and height) a place on the [flat] one comes from. */
        fun place(flat: Flat, x: Float, y: Float) = flat.at(x, y).let { on((it.x * picture.width).toDouble(), (it.y * picture.height).toDouble()) }

        /** How far lines of the flattened page are from straight, as a part of the page's height, and the widest letter against the narrowest. */
        fun measure(flat: Flat?, onItsSide: Boolean = false): Pair<Double, Double> {
            var worst = 0.0
            val widths = ArrayList<Double>()
            val frame = corners.all
            for (j in 1..19) {
                val row = (1..79).mapNotNull { i ->
                    val x = if (onItsSide) 1 - j / 20f else i / 80f
                    val y = if (onItsSide) i / 80f else j / 20f
                    val at = if (flat != null) flat.at(x, y).let { Offset(it.x * picture.width, it.y * picture.height) } else {
                        // As the crop leaves it (the corners are taken as a parallelogram's: near enough here).
                        val m = android.graphics.Matrix().apply { setPolyToPoly(floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f), 0, frame.flatMap { listOf(it.x, it.y) }.toFloatArray(), 0, 4) }
                        floatArrayOf(x, y).also { m.mapPoints(it) }.let { Offset(it[0], it[1]) }
                    }
                    on(at.x.toDouble(), at.y.toDouble()).takeIf { it.first in 0.1..0.9 && it.second in 0.06..0.94 }
                }
                if (row.size < 20) continue
                worst = max(worst, (row.maxOf { it.second } - row.minOf { it.second }) / 2)
                widths += row.zipWithNext { a, b -> b.first - a.first }
            }
            widths.sort()
            return worst to widths[widths.size * 98 / 100] / widths[widths.size * 2 / 100]
        }
    }

    /** A dark table without a pattern. */
    val PLAIN = { _: Int, _: Int -> Color.rgb(78, 58, 44) }
    /** A wooden one, with dark and light grain along it. */
    val WOOD = { u: Int, v: Int -> (21 * (sin(v * 0.9 + 6 * sin(u * 0.004) + 3 * sin(v * 0.013 + u * 0.002)) + sin(v * 0.31 + u * 0.01))).toInt().let { Color.rgb(128 + it, 98 + it, 70 + it) } }
    private val WHOLE = listOf(0.0 to 0.0, 1.0 to 0.0, 1.0 to 1.0, 0.0 to 1.0)

    /** [page] as it is photographed on a [table], [long] pixels high. [crop]: the corners it is cropped at, as places on the page (0..1 of its width and height). */
    fun photo(page: Bitmap, pose: Pose, long: Int = 2400, shadow: Boolean = true, noise: Int = 5, table: (Int, Int) -> Int = PLAIN, crop: List<Pair<Double, Double>> = WHOLE): Photo {
        val ratio = page.width / page.height.toDouble()
        val n = 2000
        val xs = DoubleArray(n + 1)
        val zs = DoubleArray(n + 1)
        for (i in 1..n) {
            val a = pose.slope((i - 0.5) / n)
            xs[i] = xs[i - 1] + cos(a) * ratio / n
            zs[i] = zs[i - 1] - sin(a) * ratio / n
        }
        val mid = xs[n] / 2
        val low = zs.max()
        for (i in 0..n) { xs[i] -= mid; zs[i] -= low }
        val (a, b, g) = listOf(pose.pitch, pose.yaw, pose.roll).map { Math.toRadians(it) }
        // From the camera's space into the page's: about x, then y, then z.
        fun turn(x: Double, y: Double, z: Double): DoubleArray {
            val y1 = y * cos(a) - z * sin(a); val z1 = y * sin(a) + z * cos(a)
            val x2 = x * cos(b) + z1 * sin(b); val z2 = -x * sin(b) + z1 * cos(b)
            return doubleArrayOf(x2 * cos(g) - y1 * sin(g), x2 * sin(g) + y1 * cos(g), z2)
        }
        fun back(x: Double, y: Double, z: Double): DoubleArray {
            val x1 = x * cos(g) + y * sin(g); val y1 = -x * sin(g) + y * cos(g)
            val x2 = x1 * cos(b) - z * sin(b); val z2 = x1 * sin(b) + z * cos(b)
            return doubleArrayOf(x2, y1 * cos(a) + z2 * sin(a), -y1 * sin(a) + z2 * cos(a))
        }
        val eye = turn(0.0, 0.0, -pose.far)
        val h = long
        val w = long * 3 / 4
        val f = pose.lens * long
        val angle = DoubleArray(n + 1) { atan2(xs[it] - eye[0], zs[it] - eye[2]) }
        fun on(u: Double, v: Double): Pair<Double, Double> {
            val d = turn((u - w / 2.0) / f, (v - h / 2.0) / f, 1.0)
            val want = atan2(d[0], d[2])
            var i = java.util.Arrays.binarySearch(angle, want)
            if (i < 0) i = (-i - 2)
            if (i < 0) return -1.0 to 0.0
            if (i >= n) return 2.0 to 0.0
            val t = (want - angle[i]) / (angle[i + 1] - angle[i])
            val z = zs[i] + (zs[i + 1] - zs[i]) * t
            return (i + t) / n to (eye[1] + d[1] * (z - eye[2]) / d[2]) + 0.5
        }
        fun seen(s: Double, y: Double): Offset {
            val i = (s * n).toInt()
            val c = back(xs[i] - eye[0], y - 0.5 - eye[1], zs[i] - eye[2])
            return Offset((c[0] / c[2] * f + w / 2).toFloat(), (c[1] / c[2] * f + h / 2).toFloat())
        }
        val from = ArrayPixels.of(page)
        val to = IntArray(w * h)
        IntStream.range(0, h).parallel().forEach { v ->
            val chance = Random(v * 31L)
            for (u in 0 until w) {
                val (s, y) = on(u + 0.5, v + 0.5)
                val n0 = ((chance.nextFloat() + chance.nextFloat() - 1f) * noise)
                fun grey(k: Double, c: Int, sh: Int) = ((c shr sh and 0xFF) * k + n0).toInt().coerceIn(0, 255) shl sh
                if (s < 0 || s >= 1 || y < 0 || y >= 1) {
                    val under = table(u, v)
                    to[v * w + u] = (0xFF shl 24) or grey(1.0, under, 16) or grey(1.0, under, 8) or grey(1.0, under, 0)
                    continue
                }
                // Lit from the right: what faces away is darker.
                val slope = pose.slope(s)
                var light = 0.86 - 0.35 * max(0.0, slope) + 0.1 * min(0.0, slope)
                if (shadow) light *= 1 - 0.35 * ((u.toDouble() / w + v.toDouble() / h - 1.1) / 0.3).coerceIn(0.0, 1.0)
                val fx = (s * page.width - 0.5).coerceIn(0.0, page.width - 1.001)
                val fy = (y * page.height - 0.5).coerceIn(0.0, page.height - 1.001)
                val x0 = fx.toInt(); val y0 = fy.toInt()
                val tx = fx - x0; val ty = fy - y0
                var c = 0
                for (sh in intArrayOf(16, 8, 0)) {
                    fun q(xx: Int, yy: Int) = (from.argb[min(yy, page.height - 1) * page.width + min(xx, page.width - 1)] shr sh and 0xFF)
                    val m = (q(x0, y0) * (1 - tx) + q(x0 + 1, y0) * tx) * (1 - ty) + (q(x0, y0 + 1) * (1 - tx) + q(x0 + 1, y0 + 1) * tx) * ty
                    c = c or ((m * light + n0).toInt().coerceIn(0, 255) shl sh)
                }
                to[v * w + u] = (0xFF shl 24) or c
            }
        }
        return Photo(Bitmap.createBitmap(to, w, h, Bitmap.Config.ARGB_8888), Corners.of(crop.map { (s, y) -> seen(s, y) }), ::on)
    }
}
