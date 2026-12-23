package app.printjet.office

import app.printjet.word.DocxHtml.Companion.esc
import app.printjet.word.DocxHtml.Companion.escAttr
import app.printjet.word.Slice
import app.printjet.word.Turn
import app.printjet.word.WordException
import app.printjet.word.WordFonts
import app.printjet.word.WordHtml
import app.printjet.word.WordSymbols
import app.printjet.word.fmt
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min

/**
 * An old PowerPoint file (.ppt, .pps, .pot; [MS-PPT]) as one web page of the same kind as
 * [PptxReader] makes: its slides under each other, text boxes, pictures, lines, common shapes,
 * groups and tables where the file puts them, with what they take from their masters. Left out:
 * charts and other objects without a picture of their own, shadows and other effects, animations,
 * sound, notes and comments.
 */
internal class PptReader(ole: OleFile, private val going: () -> Unit = {}, private val today: Date = Date()) {

    private val file = PptFile(ole)
    private val notes = LinkedHashSet<String>()
    private val fonts = LinkedHashSet<String>()
    private val pictures = LinkedHashMap<String, Slice>()
    private val addresses = HashMap<Int, String?>()
    /** One address for a picture that is stored once, under however many numbers. */
    private val placed = java.util.IdentityHashMap<Slice, String>()
    private var ids = 0

    fun read(): WordHtml {
        if (file.slides.isEmpty()) throw WordException("There are no slides in this PowerPoint file.")
        val body = StringBuilder()
        file.slides.forEachIndexed { i, entry ->
            going()
            body.append("<section class=\"slide\" aria-label=\"Slide ${i + 1}\"")
            val sheet = file.sheet(entry.persist)
            if (sheet == null) body.append("><p class=\"left\">This slide is damaged.</p>") else Slide(entry, sheet, file.firstNumber + i).write(body)
            body.append("</section>")
            room(body)
        }
        return SlidePage.document(body, file.width, file.height, fonts, notes.toList(), pictures = pictures)
    }

    /** Stops as soon as there is too much, not only after a whole slide. */
    private fun room(out: StringBuilder) {
        if (out.length > MAX_PAGE) throw WordException("This presentation has too much in it to show on this phone.")
    }

    /** The texts that shapes hold themselves, read once. */
    private val owned = HashMap<PptShape, PptText>()

    /** Where the shapes of a group stand on the slide: x * [sx] + [dx], in points. */
    private class Frame(val dx: Double = 0.0, val dy: Double = 0.0, val sx: Double = 1 / PptFile.UNITS, val sy: Double = 1 / PptFile.UNITS)

    private class Box(val x: Double, val y: Double, val w: Double, val h: Double)

    /** A stretch of a text that is set alike, up to the letter [end]. */
    private class Run<T>(val end: Int, val look: T, val level: Int = 0)

    private inner class Slide(private val entry: PptSlide, private val slide: PptSheet, private val number: Int) {

        /** The master the slide follows, then that one's own, if it is a master of title slides. */
        private val masters: List<PptSheet> = generateSequence(file.master(slide.masterId)) { if (it.masterId != 0) file.master(it.masterId) else null }.take(3).toList()

        /** The one that has the styles of text. */
        private val styled: PptSheet? = masters.firstOrNull { it.styles.isNotEmpty() && it.masterId == 0 } ?: masters.lastOrNull()

        /** The first of the slide and its masters that doesn't take [what] from the one above it. */
        private fun <T> inherited(follows: (PptSheet) -> Boolean, what: (PptSheet) -> T?): T? {
            var sheets = listOf(slide) + masters
            while (sheets.size > 1 && follows(sheets[0])) sheets = sheets.drop(1)
            return sheets.firstNotNullOfOrNull(what)
        }

        private val scheme: List<String> = inherited({ it.followsScheme }, { it.colors }) ?: USUAL_SCHEME
        private val paint = ShapePaint(OfficeColors(null)) { ids++ }
        private val back: PptShape? = inherited({ it.followsBackground }, { it.background })
        /** What is filled "like the background" takes this colour. */
        private val backColor: String = back?.let { color(it.values[FILL_COLOR] ?: WHITE, listOf(it)) } ?: scheme[0]

        /** How many of each automatic number have been written. */
        private val counts = IntArray(PptLevels.LEVELS)

        fun write(out: StringBuilder) {
            var picture: String? = null
            var css: String? = backColor
            back?.let { shape ->
                when (shape.values[FILL_TYPE] ?: 0) {
                    PICTURE, TEXTURE -> picture = shape.values[FILL_PICTURE]?.let(::url)
                    in SHADES -> css = fill(shape, listOf(shape))?.css
                }
            }
            out.append(" style=\"background:").append(css).append("\">").append(SlidePage.CLIP)
            picture?.let { out.append("<img alt=\"\" class=\"at\" style=\"left:0;top:0;width:100%;height:100%\" src=\"${SlidePage.ORIGIN}").append(it).append("\">") }

            // What the master draws on each slide, the older master first.
            val behind = StringBuilder()
            var follows = slide.followsObjects
            val drawn = ArrayList<PptSheet>()
            for (master in masters) {
                if (!follows) break
                drawn += master
                follows = master.followsObjects
            }
            for (master in drawn.asReversed()) for (shape in master.shapes) if (shape.placement == 0) shape(shape, Frame(), behind, 0, emptyList())
            footers(behind)

            // Titles come first in the page, so that they are read first, and lie on top as they would anyway.
            val titles = StringBuilder()
            val others = StringBuilder()
            for (shape in slide.shapes) {
                if (isTitle(shape)) shape(shape, Frame(), titles, 0, chain(shape), front = true)
                else shape(shape, Frame(), others, 0, chain(shape))
            }
            out.append(titles).append(behind).append(others).append("</div>")
        }

        private fun isTitle(shape: PptShape) = shape.children == null && (shape.placement in TITLES || shape.placement == 0 && text(shape)?.kind.let { it == 0 || it == 6 })

        /** The shapes of the masters that [shape] takes what it doesn't say from. */
        private fun chain(shape: PptShape): List<PptShape> {
            val out = ArrayList<PptShape>()
            var from = shape
            for (master in masters) {
                val places = when (from.placement) {
                    in 1..12 -> listOf(from.placement)
                    0 -> emptyList()
                    CENTER_TITLE -> listOf(3, 1)
                    in TITLES -> listOf(1, 3)
                    SUBTITLE -> listOf(4, 2)
                    else -> listOf(2)
                }
                val next = from.values[MASTER_SHAPE]?.let(master::shape) ?: places.firstNotNullOfOrNull(master::placeholder) ?: continue
                out += next
                from = next
            }
            return out
        }

        /** The master's date, number and footer, where the slide is to show them and has none of its own. */
        private fun footers(out: StringBuilder) {
            val told = slide.headers ?: file.headers ?: return
            if (file.omitsOnTitle && slide.geometry == 0) return
            for ((placement, wanted) in listOf(DATE to (told.hasDate && (told.hasToday || told.date.isNotEmpty())), NUMBER to told.hasNumber, FOOTER to (told.hasFooter && told.footer.isNotEmpty()))) {
                if (!wanted || slide.placeholder(placement) != null) continue
                val shape = (masters.firstNotNullOfOrNull { it.placeholder(placement) }) ?: continue
                shape(shape, Frame(), out, 0, chain(shape).filter { it !== shape })
            }
        }

        private fun mark(mark: PptMark): String {
            val told = slide.headers ?: file.headers
            return when (mark.kind) {
                PptMark.Kind.NUMBER -> number.toString()
                PptMark.Kind.DATE -> dated(mark.format ?: told?.format ?: 0)
                // The master's date: today's, or the one that was typed in.
                PptMark.Kind.MASTER_DATE -> if (told?.hasToday != false) dated(told?.format ?: 0) else told.date
                PptMark.Kind.HEADER -> told?.header.orEmpty()
                PptMark.Kind.FOOTER -> told?.footer.orEmpty()
            }
        }

        /** Today in the [format]th of PowerPoint's ways of writing a date or time, in the phone's language. */
        private fun dated(format: Int): String {
            val pattern = DATE_PATTERNS.getOrNull(format)?.takeIf { it.isNotEmpty() }
                ?: return DateFormat.getDateInstance(DateFormat.SHORT).format(today)
            return SimpleDateFormat(pattern, Locale.getDefault()).format(today)
        }

        // ---- shapes ----

        private fun box(shape: PptShape, frame: Frame): Box? {
            val a = shape.anchor ?: return null
            var x = a.left * frame.sx + frame.dx
            var y = a.top * frame.sy + frame.dy
            var w = a.width * frame.sx
            var h = a.height * frame.sy
            // A shape that stands more upright than it lies is kept by the room it takes when turned.
            val turn = angle(shape)
            if (turn >= 45 && turn < 135 || turn >= 225 && turn < 315) {
                x += (w - h) / 2
                y += (h - w) / 2
                w = h.also { h = w }
            }
            return Box(x.coerceIn(-20_000.0, 20_000.0), y.coerceIn(-20_000.0, 20_000.0), w.coerceIn(0.0, 20_000.0), h.coerceIn(0.0, 20_000.0))
        }

        /**
         * Nothing of it is on the slide. It isn't written: it wouldn't be seen, and Chromium makes
         * every page of a PDF smaller for what lies beside the paper.
         */
        private fun isOutside(b: Box, turn: Double): Boolean {
            // Turned, it may reach further than its frame.
            val more = if (turn == 0.0) 0.0 else maxOf(b.w, b.h) / 2
            return b.x - more > file.width || b.y - more > file.height || b.x + b.w + more < 0 || b.y + b.h + more < 0
        }

        private fun angle(shape: PptShape) = ((shape.values[ROTATION] ?: 0) / 65536.0).mod(360.0)

        private fun place(b: Box, turn: Double, flipX: Boolean = false, flipY: Boolean = false) = buildString {
            append("left:${fmt(b.x)}pt;top:${fmt(b.y)}pt;width:${fmt(b.w)}pt;height:${fmt(b.h)}pt;")
            val all = listOfNotNull("rotate(${fmt(turn)}deg)".takeIf { turn != 0.0 }, "scaleX(-1)".takeIf { flipX }, "scaleY(-1)".takeIf { flipY })
            if (all.isNotEmpty()) append("transform:").append(all.joinToString(" ")).append(';')
        }

        /** [chain]: the master's shapes that say what [shape] doesn't; [front]: it lies over what follows it in the page. */
        private fun shape(shape: PptShape, frame: Frame, out: StringBuilder, depth: Int, chain: List<PptShape>, front: Boolean = false) {
            going()
            room(out)
            if (depth > SlidePage.MAX_DEPTH || shape.deleted || flag(listOf(shape), GROUP_FLAGS, 0x02) == true) return
            val children = shape.children
            if (children != null) return group(shape, children, frame, out, depth)
            val all = listOf(shape) + chain
            val b = box(shape, frame) ?: chain.firstNotNullOfOrNull { box(it, Frame()) } ?: return
            if (isOutside(b, angle(shape))) return
            val picture = shape.values[PICTURE_NUMBER]?.takeIf { it > 0 }
            val text = text(shape)?.takeIf { it.visible }
            val html = StringBuilder()
            val flip = Turn(0.0, shape.flipX, shape.flipY)

            if (picture != null) {
                image(picture, shape, html)
                line(all)?.let { html.append(paint.svg(SlideShapes.path("rect", b.w, b.h) { null }, false, b.w, b.h, null, it, false, false, dashes(all), flip)) }
            } else {
                if (shape.embedded != 0 && shape.type != TEXT_BOX) {
                    val chart = shape.embedded in file.charts
                    notes += if (chart) "Charts are left out." else "Some objects are left out."
                    html.append("<p class=\"left\">").append(if (chart) "Chart" else "Object").append("</p>")
                } else {
                    outline(shape, all, b, html)
                }
            }
            if (text != null) text(text, shape, all, b, html)
            if (html.isEmpty()) return
            out.append("<div class=\"at\" style=\"").append(place(b, angle(shape), picture != null && shape.flipX, picture != null && shape.flipY))
            if (front) out.append("z-index:1;")
            out.append("\">").append(html).append("</div>")
        }

        private fun group(shape: PptShape, children: List<PptShape>, frame: Frame, out: StringBuilder, depth: Int) {
            val inner = shape.bounds
            val b = box(shape, frame)
            if (b != null && isOutside(b, angle(shape))) return
            val inside = if (inner == null || b == null) frame else {
                val sx = if (inner.width != 0) b.w / inner.width else frame.sx
                val sy = if (inner.height != 0) b.h / inner.height else frame.sy
                val turned = angle(shape) != 0.0 || shape.flipX || shape.flipY
                if (turned) {
                    out.append("<div class=\"at\" style=\"").append(place(b, angle(shape), shape.flipX, shape.flipY)).append("\">")
                    Frame(-inner.left * sx, -inner.top * sy, sx, sy).let { f -> children.forEach { shape(it, f, out, depth + 1, chain(it)) } }
                    out.append("</div>")
                    return
                }
                Frame(b.x - inner.left * sx, b.y - inner.top * sy, sx, sy)
            }
            // The cells of a table are read row by row, however they stand in the file.
            val ordered = if (shape.values[TABLE]?.and(1) == 1) children.sortedWith(compareBy({ it.type == LINE }, { it.anchor?.top ?: 0 }, { it.anchor?.left ?: 0 })) else children
            ordered.forEach { shape(it, inside, out, depth + 1, chain(it)) }
        }

        private fun image(number: Int, shape: PptShape, out: StringBuilder) {
            val url = url(number) ?: return
            fun cut(id: Int) = ((shape.values[id] ?: 0) / 65536.0).coerceIn(-10.0, 1.0)
            val w = (1 - cut(CROP_LEFT) - cut(CROP_RIGHT)).coerceAtLeast(0.01)
            val h = (1 - cut(CROP_TOP) - cut(CROP_BOTTOM)).coerceAtLeast(0.01)
            val round = if (shape.type == ELLIPSE) "border-radius:50%;" else ""
            out.append("<div class=\"at\" style=\"${SlidePage.WHOLE}overflow:hidden;$round\"><img class=\"at\" alt=\"\" style=\"width:${fmt(100 / w)}%;height:${fmt(100 / h)}%;left:${fmt(-100 * cut(CROP_LEFT) / w)}%;top:${fmt(-100 * cut(CROP_TOP) / h)}%\" src=\"${SlidePage.ORIGIN}$url\"></div>")
        }

        /** The address in the page of the [number]th stored picture; null, with a word about it, when it can't be shown. */
        private fun url(number: Int): String? = addresses.getOrPut(number) {
            val data = file.picture(number)
            if (data == null) {
                if (number > 0) notes += "Pictures in old Windows formats are left out."
                null
            } else {
                placed[data]?.let { return@getOrPut it }
                val ending = data.head().let { if (it.size > 1 && it[0] == 'B'.code.toByte()) "bmp" else if (it.isNotEmpty() && it[0] == 0xFF.toByte()) "jpg" else "png" }
                "/m/${pictures.size + 1}.$ending".also { pictures[it] = data; placed[data] = it }
            }
        }

        // ---- fills and lines ----

        /** A yes or no of a group of them: what the first of [all] says that says anything. */
        private fun flag(all: List<PptShape>, id: Int, bit: Int): Boolean? {
            for (s in all) {
                val v = s.values[id] ?: continue
                if (v and (bit shl 16) != 0) return v and bit != 0
            }
            return null
        }

        private fun value(all: List<PptShape>, id: Int): Int? = all.firstNotNullOfOrNull { it.values[id] }

        /** A colour of a drawing as CSS: written out, one of the scheme's, or made from another of the shape's. */
        private fun color(v: Int, all: List<PptShape>, depth: Int = 0): String {
            val kind = v ushr 24
            if (kind and 0x08 != 0) return scheme.getOrElse(v and 0xFF) { "#000000" }
            if (kind and 0x10 != 0) {
                if (depth > 1) return "#000000"
                val from = when (v and 0xFF) {
                    0xF0 -> value(all, FILL_COLOR) ?: WHITE
                    0xF5 -> value(all, BACK_COLOR) ?: WHITE
                    0xF7 -> if (flag(all, FILL_FLAGS, 0x10) != false) value(all, FILL_COLOR) ?: WHITE else value(all, LINE_COLOR) ?: 0
                    else -> value(all, LINE_COLOR) ?: 0
                }
                val base = color(from, all, depth + 1)
                val by = (v ushr 16 and 0xFF) / 255.0
                fun each(change: (Int) -> Double) = "#" + base.drop(1).take(6).chunked(2).joinToString("") { change(it.toInt(16)).toInt().coerceIn(0, 255).toString(16).padStart(2, '0').uppercase() }
                return when (v ushr 8 and 0x0F) {
                    1 -> each { it * by }
                    2 -> each { 255 - (255 - it) * by }
                    else -> base
                }
            }
            return String.format("#%02X%02X%02X", v and 0xFF, v ushr 8 and 0xFF, v ushr 16 and 0xFF)
        }

        private fun opaque(color: String, amount: Int?): String {
            val a = (amount ?: 0x10000).coerceIn(0, 0x10000) / 65536.0
            return if (a >= 1) color else color + (a * 255).toInt().toString(16).padStart(2, '0').uppercase()
        }

        private fun fill(shape: PptShape, all: List<PptShape>): Fill? {
            val bare = shape.type == TEXT_BOX || shape.type == PICTURE_FRAME || shape.type in LINES || shape.placement != 0
            if (!(flag(all, FILL_FLAGS, 0x10) ?: !bare) && !shape.isBackground) return null
            val amount = value(all, FILL_OPACITY)
            val first = opaque(color(value(all, FILL_COLOR) ?: WHITE, all), amount)
            return when (val type = value(all, FILL_TYPE) ?: 0) {
                in SHADES -> {
                    val second = opaque(color(value(all, BACK_COLOR) ?: WHITE, all), value(all, BACK_OPACITY) ?: amount)
                    // Without a focus the shade runs from the colour behind to the fill's; a focus says where
                    // the colour behind is at its fullest instead, in percent, or below zero the fill's.
                    val focus = (value(all, FILL_FOCUS) ?: 0).coerceIn(-100, 100)
                    val stops = when {
                        focus == 0 -> listOf(0.0 to second, 100.0 to first)
                        abs(focus) == 100 -> listOf(0.0 to first, 100.0 to second)
                        focus > 0 -> listOf(0.0 to first, focus.toDouble() to second, 100.0 to first)
                        else -> listOf(0.0 to second, -focus.toDouble() to first, 100.0 to second)
                    }
                    val angle = if (type >= 5 && type != 7) 0.0 else ((value(all, FILL_ANGLE) ?: 0) / 65536.0).mod(180.0)
                    Fill(stops.first().second, stops, 90 - angle)
                }
                BACKGROUND -> Fill(backColor)
                else -> Fill(first)
            }
        }

        private fun line(all: List<PptShape>): Pair<String, Double>? {
            val shape = all[0]
            val bare = shape.type == TEXT_BOX || shape.type == PICTURE_FRAME || shape.placement != 0
            if (!(flag(all, LINE_FLAGS, 0x08) ?: !bare)) return null
            return opaque(color(value(all, LINE_COLOR) ?: 0, all), value(all, LINE_OPACITY)) to ((value(all, LINE_WIDTH) ?: 9525) / EMU).coerceIn(0.0, 100.0)
        }

        private fun dashes(all: List<PptShape>): List<Int>? = when (value(all, LINE_DASH) ?: 0) {
            0 -> null
            2, 5 -> ShapePaint.DOTS
            else -> ShapePaint.DASHES
        }

        /** The shape itself as an SVG behind its text. */
        private fun outline(shape: PptShape, all: List<PptShape>, b: Box, out: StringBuilder) {
            val isLine = shape.type in LINES
            var fill = if (isLine) null else fill(shape, all)
            // A picture that fills a shape.
            if (fill != null && value(all, FILL_TYPE).let { it == PICTURE || it == TEXTURE }) {
                value(all, FILL_PICTURE)?.takeIf { it > 0 }?.let { number ->
                    url(number)?.let { out.append("<div class=\"at\" style=\"${SlidePage.WHOLE}overflow:hidden\"><img class=\"at\" alt=\"\" style=\"left:0;top:0;width:100%;height:100%\" src=\"${SlidePage.ORIGIN}$it\"></div>") }
                }
                fill = null
            }
            val line = line(all)
            if (fill == null && line == null) return
            val name = preset(shape.type)
            // A shape of a known kind is drawn as that; only others by the path written for them.
            val drawn = if (shape.type != RECTANGLE && name == "rect" && shape.arrays.containsKey(VERTICES)) freeform(shape, b.w, b.h) else null
            val path = drawn?.first ?: SlideShapes.path(name, b.w, b.h) { adjust(shape, b, it) }
            val open = drawn?.second ?: (isLine || SlideShapes.isOpen(name))
            fun arrow(id: Int) = (value(all, id) ?: 0) != 0
            // Trapezoids of these files are wide at the top.
            val turn = Turn(0.0, shape.flipX, shape.flipY != (shape.type == TRAPEZOID))
            out.append(paint.svg(path, open, b.w, b.h, fill, line, arrow(LINE_START), arrow(LINE_END), dashes(all), turn))
        }

        /**
         * An adjustment of a shape as the newer files count it (see [SlideShapes]), out of what
         * this one says in 21600ths of the shape's width or height.
         */
        private fun adjust(shape: PptShape, b: Box, name: String): Double? {
            val side = min(b.w, b.h).coerceAtLeast(0.1)
            fun own(n: Int) = shape.values[ADJUST + n]?.toDouble()
            fun part(n: Int, usual: Int) = ((own(n) ?: usual.toDouble()) / 21600).coerceIn(-10.0, 10.0)
            val first = name == "adj" || name == "adj1"
            return when (shape.type) {
                ROUNDED, ROUNDED_PROCESS -> if (first) part(0, 3600) else null
                TRIANGLE -> if (first) part(0, 10800) else null
                PARALLELOGRAM, HEXAGON, TRAPEZOID -> if (first) part(0, 5400) * b.w / side else null
                RIGHT_ARROW, LEFT_ARROW, UP_ARROW, DOWN_ARROW -> {
                    val across = shape.type == UP_ARROW || shape.type == DOWN_ARROW
                    val forward = shape.type == RIGHT_ARROW || shape.type == DOWN_ARROW
                    val head = if (forward) 1 - part(0, 16200) else part(0, 5400)
                    if (name == "adj2") head * (if (across) b.h else b.w) / side else 1 - 2 * part(1, 5400)
                }
                LEFT_RIGHT_ARROW -> if (name == "adj2") part(0, 4320) * b.w / side else 1 - 2 * part(1, 5400)
                CHEVRON, HOME_PLATE -> if (first) (1 - part(0, 16200)) * b.w / side else null
                PLUS, DONUT -> if (first) part(0, 5400) * b.w / side else null
                else -> null
            }
        }

        /** A shape drawn by hand: its path, and whether it stays open. Null when points are given by formulas, which aren't followed. */
        private fun freeform(shape: PptShape, w: Double, h: Double): Pair<String, Boolean>? {
            val points = array(shape, VERTICES) { r, at, size ->
                if (size == 4) r.s16(at).toDouble() to r.s16(at + 2).toDouble() else r.i32(at).toDouble() to r.i32(at + 4).toDouble()
            }.takeIf { it.isNotEmpty() } ?: return null
            // The number of a formula, not a place.
            if (points.any { abs(it.first) > 1_000_000 || abs(it.second) > 1_000_000 }) return null
            val left = shape.values[GEO_LEFT] ?: 0
            val top = shape.values[GEO_LEFT + 1] ?: 0
            val sx = w / ((shape.values[GEO_LEFT + 2] ?: 21600) - left).let { if (it == 0) points.maxOf { p -> p.first }.coerceAtLeast(1.0) else it.toDouble() }
            val sy = h / ((shape.values[GEO_LEFT + 3] ?: 21600) - top).let { if (it == 0) points.maxOf { p -> p.second }.coerceAtLeast(1.0) else it.toDouble() }
            fun at(p: Pair<Double, Double>) = "${fmt((p.first - left) * sx)} ${fmt((p.second - top) * sy)}"
            val segments = array(shape, SEGMENTS) { r, at, _ -> r.u16(at) }
            val out = StringBuilder()
            var next = 0
            var closed = false
            if (segments.isEmpty()) {
                points.forEachIndexed { i, p -> out.append(if (i == 0) 'M' else 'L').append(at(p)) }
                closed = (shape.values[SHAPE_PATH] ?: 1) == 1
                if (closed) out.append('z')
            } else for (segment in segments) {
                if (next > points.size || out.length > 100_000) break
                val count = segment and 0x1FFF
                when (segment ushr 13) {
                    0 -> repeat(count) { points.getOrNull(next++)?.let { out.append('L').append(at(it)) } }
                    1 -> repeat(count) {
                        if (next + 3 <= points.size) out.append('C').append(at(points[next])).append(' ').append(at(points[next + 1])).append(' ').append(at(points[next + 2]))
                        next += 3
                    }
                    2 -> points.getOrNull(next++)?.let { out.append('M').append(at(it)) }
                    3 -> { out.append('z'); closed = true }
                    // Arcs and the like: their points are passed over.
                    5, 6 -> next += segment and 0xFF
                }
            }
            val path = out.toString()
            // Some files leave out the first "move there".
            return if (path.isEmpty()) null else (if (path.startsWith("M")) path else "M${at(points[0])}$path") to !closed
        }

        private fun <T> array(shape: PptShape, id: Int, read: (Record, Int, Int) -> T): List<T> {
            val (at, record) = shape.arrays[id] ?: return emptyList()
            val count = record.u16(at)
            val size = record.u16(at + 4).let { if (it == 0xFFF0) 4 else it }
            if (size !in 2..8) return emptyList()
            return List(minOf(count, MAX_POINTS, (record.length - at - 6).coerceAtLeast(0) / size)) { read(record, at + 6 + it * size, size) }
        }

        // ---- text ----

        /** The text of [shape]: in the shape itself, or in the list of slides, which it points to. */
        private fun text(shape: PptShape): PptText? {
            val box = shape.textbox ?: return null
            val own = owned.getOrPut(shape) { file.text(box.children.take(2000).toList()) }
            val at = box.child(Ppt.OUTLINE_REF)?.i32(0) ?: return own
            val kept = entry.texts.getOrNull(at) ?: return own
            return PptText(kept.kind, kept.chars, kept.style, own.ruler ?: kept.ruler, kept.marks, kept.links, kept.visible, kept.edges)
        }

        /** The numbers of the paragraphs of a shape's text. */
        private fun numberings(shape: PptShape): List<PptNumbering?> {
            if (shape.numberings.isNotEmpty()) return shape.numberings
            if (file.outlineNumberings.isEmpty()) return emptyList()
            val at = shape.textbox?.child(Ppt.OUTLINE_REF)?.i32(0) ?: return emptyList()
            val kind = entry.texts.getOrNull(at)?.kind ?: return emptyList()
            val before = entry.texts.take(at).count { it.kind == kind }
            return file.outlineNumberings[entry.id to kind]?.getOrNull(before).orEmpty()
        }

        /** The looks that text of [kind] has, level by level, before it says anything itself. */
        private fun levels(kind: Int): PptLevels {
            val base = PptLevels(List(PptLevels.LEVELS) { file.defaultParagraph }, List(PptLevels.LEVELS) { file.defaultLetters })
            fun of(k: Int) = styled?.styles?.get(k) ?: PptLevels.NONE
            return when (kind) {
                5, 7, 8 -> of(kind).over(of(1).over(base))
                6 -> of(6).over(of(0).over(base))
                4 -> file.otherStyle.over(of(4).over(base))
                else -> of(kind).over(base)
            }
        }

        /** The stretches of a text's paragraphs and letters that are set alike. */
        private fun runs(style: Record?, length: Int): Pair<List<Run<PptParagraph>>, List<Run<PptLetters>>> {
            if (style == null) return emptyList<Run<PptParagraph>>() to emptyList()
            val c = Cursor(style)
            val paragraphs = ArrayList<Run<PptParagraph>>()
            val letters = ArrayList<Run<PptLetters>>()
            // One more than the text is long: the end of the last paragraph counts as a letter.
            var end = 0
            while (end <= length && !c.isOver) {
                val count = c.i32()
                if (count <= 0) break
                end = (end.toLong() + count).coerceAtMost(length + 1L).toInt()
                val level = c.u16().coerceIn(0, PptLevels.LEVELS - 1)
                paragraphs += Run(end, PptStyles.paragraph(c), level)
            }
            end = 0
            while (end <= length && !c.isOver) {
                val count = c.i32()
                if (count <= 0) break
                end = (end.toLong() + count).coerceAtMost(length + 1L).toInt()
                letters += Run(end, PptStyles.letters(c))
            }
            return paragraphs to letters
        }

        private fun text(t: PptText, shape: PptShape, all: List<PptShape>, b: Box, out: StringBuilder) {
            fun inset(id: Int, usual: Int) = fmt(((value(all, id) ?: usual) / EMU).coerceIn(-1000.0, 1000.0))
            val name = preset(shape.type)
            val area = if (shape.type == TEXT_BOX || shape.type == RECTANGLE) null else SlideShapes.textArea(name, b.w, b.h, adjust(shape, b, "adj"))
            out.append("<div class=\"text").append(if (value(all, WRAP) == 2) " one" else "").append("\" style=\"")
            area?.let { out.append(SlidePage.inside(it)) }
            out.append("padding:${inset(INSET_LEFT + 1, 45720)}pt ${inset(INSET_LEFT + 2, 91440)}pt ${inset(INSET_LEFT + 3, 45720)}pt ${inset(INSET_LEFT, 91440)}pt;")
            val anchor = value(all, ANCHOR) ?: 0
            when (anchor) { 1, 4 -> out.append("justify-content:center;"); 2, 5, 7, 9 -> out.append("justify-content:flex-end;") }
            if (anchor == 3 || anchor == 4 || anchor == 5 || anchor >= 8) out.append("align-items:center;")
            when (value(all, FLOW)) { 1, 3, 5 -> out.append("writing-mode:vertical-rl;"); 2 -> out.append("writing-mode:vertical-rl;transform:rotate(180deg);") }
            out.append("\">")
            paragraphs(t, shape, out)
            out.append("</div>")
        }

        private fun paragraphs(t: PptText, shape: PptShape, out: StringBuilder) {
            val chars = t.chars
            val (paragraphRuns, letterRuns) = runs(t.style, chars.length)
            val levels = levels(t.kind)
            val ruler = t.ruler?.let(PptStyles::ruler)
            val numberings = numberings(shape)
            counts.fill(0)
            var start = 0
            var paragraphRun = 0
            var letterRun = 0
            var first = true
            val edges = t.edges.value
            var edge = 0
            var link: Triple<Int, Int, Int>? = null
            var linkAfter = -1
            while (start <= chars.length) {
                room(out)
                val end = chars.indexOf('\r', start).let { if (it < 0) chars.length else it }
                // A break at the very end begins no paragraph of its own.
                if (start == chars.length && !first && end == start) break
                while (paragraphRun < paragraphRuns.size - 1 && paragraphRuns[paragraphRun].end <= start) paragraphRun++
                while (letterRun < letterRuns.size - 1 && letterRuns[letterRun].end <= start) letterRun++
                val set = paragraphRuns.getOrNull(paragraphRun)
                val level = set?.level ?: 0
                var p = levels.paragraph(level)
                ruler?.getOrNull(level)?.let { p = it.over(p) }
                set?.let { p = it.look.over(p) }
                val usual = levels.letters(level)
                val head = (letterRuns.getOrNull(letterRun)?.look ?: PptLetters()).over(usual)
                val size = size(head)

                val left = (p.left ?: 0) / PptFile.UNITS
                val indent = (p.indent ?: 0) / PptFile.UNITS - left
                val css = StringBuilder("font-size:${fmt(size)}pt;")
                when (p.align) { 1 -> css.append("text-align:center;"); 2 -> css.append("text-align:right;"); 3, 4, 5, 6 -> css.append("text-align:justify;") }
                if (left != 0.0) css.append("margin-inline-start:${fmt(left)}pt;")
                if (indent != 0.0) css.append("text-indent:${fmt(indent)}pt;")
                /** A distance above or below: in percent of a line, or below zero in master units. */
                fun space(v: Int?): Double = if (v == null) 0.0 else if (v >= 0) v.coerceAtMost(1000) / 100.0 * size * 1.2 else -v / PptFile.UNITS
                if (!first) space(p.before).let { if (it > 0) css.append("padding-top:${fmt(it)}pt;") }
                space(p.after).let { if (it > 0) css.append("padding-bottom:${fmt(it)}pt;") }
                val line = p.line ?: 100
                css.append("line-height:").append(if (line < 0) fmt(-line / PptFile.UNITS) + "pt" else fmt(1.2 * line.coerceIn(20, 1000) / 100)).append(';')
                out.append("<p style=\"").append(css).append('"').append(if (p.rtl == true) " dir=\"rtl\"" else "").append('>')

                val has = end > start
                for (deeper in level + 1 until PptLevels.LEVELS) counts[deeper] = 0
                val numbering = numberings.getOrNull(head.numbering)
                if (p.bullet == true && has) {
                    val mark = if (numbering != null) SlidePage.numbered(PptStyles.schemeName(numbering.scheme), numbering.from.coerceIn(1, 30_000) + counts[level]++)
                    else WordSymbols.bullet(p.markFont?.takeIf { p.ownFont != false }?.let(file.fonts::get), (p.mark ?: '•').toString())
                    out.append("<span class=\"b\" style=\"min-width:${fmt((-indent).coerceIn(0.0, 200.0))}pt;")
                    (p.markColor?.takeIf { p.ownColor == true }?.let(::textColor) ?: color(head, t.kind))?.let { out.append("color:$it;") }
                    p.markSize?.takeIf { p.ownSize == true }?.let { out.append("font-size:").append(if (it > 0) "${it.coerceIn(20, 400)}%;" else "${-it}pt;") }
                    out.append("\">").append(esc(mark)).append(if (indent < 0) "" else " ").append("</span>")
                }
                if (p.bullet != true || numbering == null) counts[level] = 0

                if (!has) out.append("<br>")
                var at = start
                while (at < end) {
                    while (letterRun < letterRuns.size - 1 && letterRuns[letterRun].end <= at) letterRun++
                    val run = letterRuns.getOrNull(letterRun)
                    var stop = run?.end?.takeIf { it > at }?.coerceAtMost(end) ?: end
                    while (edge < edges.size && edges[edge] <= at) edge++
                    // Which link holds the letter changes only at an edge.
                    if (edge != linkAfter) {
                        linkAfter = edge
                        link = t.links.firstOrNull { at >= it.first && at < it.second }
                    }
                    if (edge < edges.size && edges[edge] < stop) stop = edges[edge]
                    val mark = t.marks[at]
                    room(out)
                    val letters = (run?.look ?: PptLetters()).over(usual)
                    letters(if (mark != null) mark(mark) else chars.substring(at, stop), letters, t.kind, link?.let { file.link(it.third) }?.takeIf(OfficePages::isWebLink), out)
                    at = stop
                }
                out.append("</p>")
                first = false
                start = end + 1
            }
        }

        private fun size(l: PptLetters) = (l.size ?: 18).coerceIn(1, 4000).toDouble()

        /** A colour of text: written out, or one of the scheme's. */
        private fun textColor(v: Int): String? = when (val kind = v ushr 24) {
            0xFE -> String.format("#%02X%02X%02X", v and 0xFF, v ushr 8 and 0xFF, v ushr 16 and 0xFF)
            in 0..7 -> scheme[kind]
            else -> null
        }

        private fun color(l: PptLetters, kind: Int): String? = l.color?.let(::textColor) ?: scheme[if (kind == 0 || kind == 6) 3 else 1]

        private fun letters(text: String, l: PptLetters, kind: Int, link: String?, out: StringBuilder) {
            val size = size(l)
            val css = StringBuilder("font-size:${fmt(size)}pt;")
            if (l.bold == true) css.append("font-weight:bold;")
            if (l.italic == true) css.append("font-style:italic;")
            if (l.underline == true || link != null) css.append("text-decoration:underline;")
            (if (link != null) scheme[6] else color(l, kind))?.let { css.append("color:$it;") }
            val raised = l.raised ?: 0
            if (raised != 0) css.append("vertical-align:${raised.coerceIn(-100, 100)}%;font-size:${fmt(size / 1.5)}pt;")
            val font = l.font?.let(file.fonts::get)?.takeIf { it.isNotBlank() }
            font?.takeUnless { WordSymbols.isSymbolFont(it) }?.let { f ->
                css.append("font-family:").append(WordFonts.css(f)).append(';')
                WordFonts.alias(f)?.let(fonts::add)
            }
            if (link != null) out.append("<a href=\"").append(escAttr(link)).append("\">")
            val clean = text.filter { it >= ' ' || it == '\t' || it == '\u000B' }
            out.append("<span style=\"").append(css).append("\">").append(esc(WordSymbols.map(font, clean)).replace("\t", "<span class=\"tab\"></span>").replace("\u000B", "<br>")).append("</span>")
            if (link != null) out.append("</a>")
        }
    }

    private companion object {
        const val MAX_PAGE = 6_000_000
        const val MAX_POINTS = 5000
        const val EMU = 12700.0
        const val WHITE = 0x00FFFFFF
        val DATE_PATTERNS = listOf(
            "", "EEEE, d MMMM yyyy", "d MMMM yyyy", "MMMM d, yyyy", "d-MMM-yy", "MMMM yy", "MMM-yy",
            "dd/MM/yyyy HH:mm", "dd/MM/yyyy HH:mm:ss", "HH:mm", "HH:mm:ss", "h:mm a", "h:mm:ss a"
        )
        val USUAL_SCHEME = listOf("#FFFFFF", "#000000", "#808080", "#000000", "#BBE0E3", "#333399", "#009999", "#99CC00")

        // Placeholders ([MS-PPT] PlaceholderEnum)
        const val DATE = 7
        const val NUMBER = 8
        const val FOOTER = 9
        const val CENTER_TITLE = 15
        const val SUBTITLE = 16
        val TITLES = setOf(1, 3, 13, CENTER_TITLE, 17)

        // Kinds of shapes ([MS-ODRAW] MSOSPT)
        const val RECTANGLE = 1
        const val ROUNDED = 2
        const val ELLIPSE = 3
        const val TRIANGLE = 5
        const val PARALLELOGRAM = 7
        const val TRAPEZOID = 8
        const val HEXAGON = 9
        const val PLUS = 11
        const val RIGHT_ARROW = 13
        const val HOME_PLATE = 15
        const val LINE = 20
        const val DONUT = 23
        const val CHEVRON = 55
        const val LEFT_ARROW = 66
        const val DOWN_ARROW = 67
        const val UP_ARROW = 68
        const val LEFT_RIGHT_ARROW = 69
        const val PICTURE_FRAME = 75
        const val ROUNDED_PROCESS = 176
        const val TEXT_BOX = 202
        val LINES = setOf(LINE, 32, 33, 34, 35, 36, 37, 38, 39, 40)

        fun preset(type: Int): String = when (type) {
            ROUNDED -> "roundRect"; ELLIPSE -> "ellipse"; 4 -> "diamond"; TRIANGLE -> "triangle"; 6 -> "rtTriangle"; PARALLELOGRAM -> "parallelogram"
            TRAPEZOID -> "trapezoid"; HEXAGON -> "hexagon"; 10 -> "octagon"; PLUS -> "plus"; 12 -> "star5"; RIGHT_ARROW -> "rightArrow"; HOME_PLATE -> "homePlate"
            19 -> "arc"; LINE -> "line"; DONUT -> "donut"; 32 -> "straightConnector1"; 33 -> "bentConnector2"; 34 -> "bentConnector3"; 35 -> "bentConnector4"; 36 -> "bentConnector5"
            37 -> "curvedConnector2"; 38 -> "curvedConnector3"; 39 -> "curvedConnector4"; 40 -> "curvedConnector5"; CHEVRON -> "chevron"; 56 -> "pentagon"
            62 -> "wedgeRoundRectCallout"; 63 -> "ellipse"; LEFT_ARROW -> "leftArrow"; DOWN_ARROW -> "downArrow"; UP_ARROW -> "upArrow"; LEFT_RIGHT_ARROW -> "leftRightArrow"
            85 -> "leftBracket"; 86 -> "rightBracket"; 87 -> "leftBrace"; 88 -> "rightBrace"; 110 -> "flowChartDecision"; 111 -> "flowChartInputOutput"
            116 -> "flowChartTerminator"; 117 -> "flowChartPreparation"; 120 -> "flowChartConnector"; ROUNDED_PROCESS -> "flowChartAlternateProcess"
            else -> "rect"
        }

        // Properties of shapes ([MS-ODRAW])
        const val ROTATION = 0x004
        const val INSET_LEFT = 0x081
        const val WRAP = 0x085
        const val ANCHOR = 0x087
        const val FLOW = 0x088
        const val CROP_TOP = 0x100
        const val CROP_BOTTOM = 0x101
        const val CROP_LEFT = 0x102
        const val CROP_RIGHT = 0x103
        const val PICTURE_NUMBER = 0x104
        const val GEO_LEFT = 0x140
        const val SHAPE_PATH = 0x144
        const val VERTICES = 0x145
        const val SEGMENTS = 0x146
        const val ADJUST = 0x147
        const val FILL_TYPE = 0x180
        const val FILL_COLOR = 0x181
        const val FILL_OPACITY = 0x182
        const val BACK_COLOR = 0x183
        const val BACK_OPACITY = 0x184
        const val FILL_PICTURE = 0x186
        const val FILL_ANGLE = 0x18B
        const val FILL_FOCUS = 0x18C
        const val FILL_FLAGS = 0x1BF
        const val LINE_COLOR = 0x1C0
        const val LINE_OPACITY = 0x1C1
        const val LINE_WIDTH = 0x1CB
        const val LINE_DASH = 0x1CE
        const val LINE_START = 0x1D0
        const val LINE_END = 0x1D1
        const val LINE_FLAGS = 0x1FF
        const val MASTER_SHAPE = 0x301
        const val TABLE = 0x39F
        const val GROUP_FLAGS = 0x3BF

        // Kinds of fill
        const val TEXTURE = 2
        const val PICTURE = 3
        val SHADES = 4..8
        const val BACKGROUND = 9
    }
}
