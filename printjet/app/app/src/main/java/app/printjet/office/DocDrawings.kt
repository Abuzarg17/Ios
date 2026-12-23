package app.printjet.office

import app.printjet.word.Crop
import app.printjet.word.Slice

/**
 * The pictures that stand freely on the page of an old Word file (MS-DOC with MS-ODRAW): the
 * text holds a sign, a table leads from its place to a shape, the shape has a picture's number,
 * and the pictures lie in the main stream.
 */
internal class DocDrawings(private val main: Bytes, private val table: Bytes, private val art: Pair<Int, Int>) {

    class Picture(val data: Slice, val crop: Crop?)

    /** [side]: where the text runs around it, or "middle" when it stands there above and below text; null when neither is so. */
    class Drawing(val pictures: List<Picture>, val width: Double, val height: Double, val side: String?, /** Has a picture in a format that isn't shown. */ val unknown: Boolean)

    /** What a shape's description says that matters here: the number of its picture and what is cut off it; [across]: 1 when it stands left, 2 in the middle, 3 right, else at its own place. */
    private class Shape(val picture: Int, val crop: Crop?, val across: Int)

    private val pictures = ArrayList<Slice?>()
    /** The shapes with pictures in each shape or group of shapes. */
    private val shapes = HashMap<Int, List<Shape>>()

    init {
        val (start, length) = art
        val end = minOf(start.toLong() + length, table.size.toLong()).toInt()
        if (length > 8) {
            var at = start
            at += 8 + record(at, end, 0)
            // One part for the text's drawings and one for those of headers, each after a byte that says which.
            while (at + 9 < end) at += 9 + record(at + 1, end, 0)
        }
    }

    /** Reads one record and what is in it; gives its length. */
    private fun record(at: Int, end: Int, depth: Int): Int {
        val type = table.u16(at + 2)
        val length = table.i32(at + 4).coerceIn(0, maxOf(end - at - 8, 0))
        val inner = at + 8
        when {
            type == 0xF007 -> pictures += picture(inner, length)
            type == 0xF003 || type == 0xF004 -> { val found = ArrayList<Shape>(); val id = shape(at, end, found, 0); if (id != null) shapes[id] = found }
            table.u8(at) and 15 == 15 && depth < 8 -> {
                var i = inner
                while (i + 8 <= inner + length) {
                    // The outermost group is the page itself: its shapes stand on their own.
                    if (table.u16(i + 2) == 0xF003 && depth == 0) {
                        var k = i + 8
                        val last = i + 8 + table.i32(i + 4).coerceIn(0, inner + length - i - 8)
                        while (k + 8 <= last) k += 8 + record(k, last, depth + 1)
                    } else record(i, inner + length, depth + 1)
                    i += 8 + table.i32(i + 4).coerceIn(0, inner + length)
                }
            }
        }
        return length
    }

    /** The number of a shape, or of the first one in a group, which stands for the group; [found] gets their pictures. */
    private fun shape(at: Int, end: Int, found: MutableList<Shape>, depth: Int): Int? {
        read(table, at, end)?.let { found += it }
        var id: Int? = null
        var i = at + 8
        val last = i + table.i32(at + 4).coerceIn(0, maxOf(end - i, 0))
        while (i + 8 <= last) {
            when (table.u16(i + 2)) {
                0xF00A -> id = id ?: table.i32(i + 8)
                0xF003, 0xF004 -> if (depth < 8) shape(i, last, found, depth + 1).let { id = id ?: it }
            }
            i += 8 + table.i32(i + 4).coerceIn(0, last)
        }
        return id
    }

    /** A stored picture: in the main stream, or right after its description. Null when it isn't PNG or JPEG. */
    private fun picture(at: Int, length: Int): Slice? {
        val far = table.i32(at + 28)
        val name = table.u8(at + 33)
        if (length > 44 + name) blip(table, at + 36 + name, at + length)?.let { return it }
        return if (far >= 0) blip(main, far, main.size) else null
    }

    /** The drawing at the place [cp], by the table [places] of the text or of the headers. */
    fun at(cp: Int, places: Pair<Int, Int>, textWidth: Double): Drawing? {
        val (start, length) = places
        val n = (length - 4) / 30
        val k = (0 until n).firstOrNull { table.i32(start + 4 * it) == cp } ?: return null
        val spa = start + 4 * (n + 1) + 26 * k
        val left = table.i32(spa + 4) / 20.0
        val width = (table.i32(spa + 12) - table.i32(spa + 4)) / 20.0
        val height = (table.i32(spa + 16) - table.i32(spa + 8)) / 20.0
        val wrap = table.u16(spa + 20) ushr 5 and 15
        val found = shapes[table.i32(spa)].orEmpty()
        val across = found.firstOrNull()?.across ?: 0
        val beside = wrap != 1 && wrap != 3 && width in 1.0..textWidth * 0.7
        val side = when {
            across == 2 -> "middle"
            !beside -> null
            across == 1 -> "left"
            across == 3 -> "right"
            else -> if (left + width / 2 > textWidth / 2) "right" else "left"
        }
        val shown = found.mapNotNull { s -> pictures.getOrNull(s.picture - 1)?.let { Picture(it, s.crop) } }
        return Drawing(shown, width, height, side, shown.size < found.size)
    }

    companion object {
        /** The picture of the shape described at [at], if it has one. */
        private fun read(b: Bytes, at: Int, end: Int): Shape? {
            var picture = 0
            val cut = DoubleArray(4)
            var across = 0
            var i = at + 8
            val last = i + b.i32(at + 4).coerceIn(0, maxOf(end - i, 0))
            while (i + 8 <= last) {
                if (b.u16(i + 2) in setOf(0xF00B, 0xF122)) for (k in 0 until (b.u16(i) ushr 4)) {
                    val value = b.i32(i + 10 + 6 * k)
                    when (val what = b.u16(i + 8 + 6 * k) and 0x3FFF) {
                        0x104 -> picture = value
                        // Top, bottom, left, right: parts of the picture in 65536ths
                        in 0x100..0x103 -> cut[what - 0x100] = value / 65536.0
                        0x38F -> across = value
                    }
                }
                i += 8 + b.i32(i + 4).coerceIn(0, last)
            }
            return if (picture == 0) null else Shape(picture, Crop(cut[2], cut[0], cut[3], cut[1]).takeUnless { it.isNone }, across)
        }

        /** The picture that stands in the text itself: its shape, and then the picture. Null when it isn't PNG or JPEG. */
        fun inText(b: Bytes, from: Int, end: Int): Picture? {
            var shape: Shape? = null
            var known = false
            var i = from
            while (i + 8 <= end) {
                val next = i + 8 + b.i32(i + 4).coerceIn(0, end - i - 8)
                when (val type = b.u16(i + 2)) {
                    0xF004 -> { known = true; shape = read(b, i, end) }
                    0xF007 -> return blip(b, i + 44 + b.u8(i + 41), next)?.let { Picture(it, shape?.crop) }
                    else -> if (type in BLIPS) return blip(b, i, next)?.let { Picture(it, shape?.crop) }
                }
                i = next
            }
            // Other programs don't always write these records.
            return if (known) null else imageIn(b, from, end, end)?.let { Picture(it, null) }
        }

        private val BLIPS = 0xF018..0xF117
        private val JPEG = setOf(0xF01D, 0xF02A)
        private const val PNG = 0xF01E

        /** The picture in the record at [at]. */
        private fun blip(b: Bytes, at: Int, limit: Int): Slice? {
            val type = b.u16(at + 2)
            // Old Windows formats are packed in their records.
            if (type in BLIPS && type !in JPEG && type != PNG) return null
            val end = minOf(at + 8L + maxOf(b.i32(at + 4), 0), limit.toLong(), b.size.toLong()).toInt()
            return imageIn(b, at + 8, minOf(end, at + 8 + 60), end)
        }

        /** A PNG or JPEG that begins between [from] and [until], up to [end]. */
        private fun imageIn(b: Bytes, from: Int, until: Int, end: Int): Slice? {
            // After its first mark a JPEG has another one with a length, and one more after that.
            fun isJpeg(i: Int) = b.u8(i) == 0xFF && b.u8(i + 1) == 0xD8 && b.u8(i + 2) == 0xFF && b.u8(i + 3) in 0xC0..0xFE && b.u8(i + 4 + (b.u8(i + 4) shl 8 or b.u8(i + 5))) == 0xFF
            val at = (from until minOf(until, end - 8)).firstOrNull { i -> b.u8(i) == 0x89 && b.i32(i) == 0x474E5089 || isJpeg(i) } ?: return null
            return Slice(b.data, at, end - at)
        }
    }
}
