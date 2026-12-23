package app.printjet.markup

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import app.printjet.pdftools.Signature
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import org.json.JSONArray
import org.json.JSONObject

/** Where the lines of a text stand in its box. */
enum class Align { START, CENTRE, END }

enum class DateStyle(val label: String, val format: Int) {
    SHORT("Short", java.text.DateFormat.SHORT), MEDIUM("Medium", java.text.DateFormat.MEDIUM), LONG("Long", java.text.DateFormat.LONG);

    /** [day] (days since 1970) as the phone's language writes it. */
    fun write(day: Long): String = java.text.DateFormat.getDateInstance(format)
        .format(java.util.Date.from(java.time.LocalDate.ofEpochDay(day).atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant()))
}

/** One movement of the finger. [color] has its transparency in it; [erase] rubs out what is below it in the same drawing. */
data class Stroke(val points: List<Offset>, val width: Float, val color: Int, val erase: Boolean = false)

/** What an object on a page is. Colours are 0xAARRGGBB. */
sealed interface Look {
    /** It takes away what is below it: the page is saved as a picture. */
    val covers: Boolean get() = false
}

/**
 * Text, or a date if [day] is set (days since 1970), whose text follows from [style]. [fixed]: its
 * width was set by hand. Where [spans] say nothing else, all letters look the same.
 */
data class Words(
    val text: String = "",
    val font: Font = Font.SANS,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val size: Float = 16f,
    val color: Int = 0xFF000000.toInt(),
    val back: Int? = null,
    val align: Align = Align.START,
    val fixed: Boolean = false,
    val day: Long? = null,
    val style: DateStyle = DateStyle.SHORT,
    val spans: List<Span> = emptyList()
) : Look {
    fun on(day: Long, style: DateStyle) = copy(day = day, style = style, text = style.write(day))
}

/** A picture: [crop] is four corners as parts of [source], [clear] makes its white see-through. */
data class Photo(
    val source: File, val width: Int, val height: Int, val opacity: Float = 1f, val clear: Boolean = false,
    val flipX: Boolean = false, val flipY: Boolean = false, val crop: List<Offset>? = null
) : Look

/** What was drawn before Done, on paper of [width] x [height]; Hide's drawings are [covers]. */
data class Drawing(val strokes: List<Stroke>, val width: Float, val height: Float, override val covers: Boolean) : Look

data class Shape(val kind: ShapeKind, val fill: Int?, val edge: Int?, val line: Float = 10f, val ratio: Boolean = true) : Look {
    /** How thick its border is in a box of [w] x [h]: thicker than the shape it would be a blot. */
    fun border(w: Float, h: Float) = line.coerceAtMost((minOf(w, h) - 1).coerceAtLeast(0.5f))
}

data class Mark(val kind: MarkKind, val color: Int) : Look

data class Signed(val signature: Signature, val color: Int) : Look

data object Blur : Look {
    override val covers get() = true
}

/** A piece of paper over text in a picture, for new text to go on. */
data class Patch(val color: Int) : Look {
    override val covers get() = true
}

/** Which part of an object's frame is held; [x] and [y] say which way it is from the middle. */
enum class Hold(val x: Int, val y: Int) {
    TOP_LEFT(-1, -1), TOP_RIGHT(1, -1), BOTTOM_RIGHT(1, 1), BOTTOM_LEFT(-1, 1), TOP(0, -1), RIGHT(1, 0), BOTTOM(0, 1), LEFT(-1, 0);

    val corner: Boolean get() = x != 0 && y != 0
}

/**
 * An object on a page. Its middle ([x], [y]) and size are in points on the page as it is shown,
 * from its left upper corner; [angle] is in degrees, clockwise. An object and its copies on the
 * other pages have the same [set].
 */
data class Item(val id: Long, val page: Int, val x: Float, val y: Float, val w: Float, val h: Float, val look: Look, val angle: Float = 0f, val set: Long? = null) {

    val middle: Offset get() = Offset(x, y)

    /** [p] as seen from the middle, with the turn undone. */
    fun inside(p: Offset): Offset = (p - middle).turned(-angle)

    /** The other way: a place in the object's own box, on the page. */
    fun outside(p: Offset): Offset = middle + p.turned(angle)

    /** Clockwise from the left upper one. */
    val corners: List<Offset> get() = listOf(Offset(-w / 2, -h / 2), Offset(w / 2, -h / 2), Offset(w / 2, h / 2), Offset(-w / 2, h / 2)).map(::outside)

    /** Its outer edges. */
    val bounds: Rect get() = corners.let { c -> Rect(c.minOf { it.x }, c.minOf { it.y }, c.maxOf { it.x }, c.maxOf { it.y }) }

    /** The parts of the frame to pull: all of them, but text only gets wider or narrower, and a signature keeps its shape. */
    val holds: List<Hold>
        get() = when (look) {
            is Words -> listOf(Hold.LEFT, Hold.RIGHT)
            is Signed -> Hold.entries.filter { it.corner }
            else -> Hold.entries
        }

    val turns: Boolean get() = look !is Patch

    /** Moved, but its middle stays on the page. */
    fun moved(by: Offset, page: Size) = copy(x = (x + by.x).coerceIn(0f, page.width), y = (y + by.y).coerceIn(0f, page.height))

    /** All of it on the page, if it fits there. */
    fun movedIn(page: Size): Item {
        fun shift(from: Float, to: Float, most: Float) = if (to - from > most) most / 2 - (from + to) / 2 else if (from < 0) -from else if (to > most) most - to else 0f
        val b = bounds
        return copy(x = x + shift(b.left, b.right, page.width), y = y + shift(b.top, b.bottom, page.height))
    }

    /**
     * Pulled at [hold] by [by] (on the page): the side across from it stays where it is. Everything
     * keeps its shape but free shapes, blurred parts, and text, which only gets wider or narrower.
     */
    fun pulled(hold: Hold, by: Offset, page: Size): Item {
        val d = by.turned(-angle)
        val free = look is Blur || look is Patch || look is Words || look is Shape && !look.ratio
        val most = maxOf(page.width, page.height) * 3
        var nw = w + hold.x * d.x
        var nh = h + hold.y * d.y
        if (!free) {
            val k = when {
                hold.corner -> (nw * w + nh * h) / (w * w + h * h)
                hold.x != 0 -> nw / w
                else -> nh / h
            }.coerceIn(LEAST / minOf(w, h).coerceAtLeast(LEAST), most / maxOf(w, h))
            nw = w * k
            nh = h * k
        }
        nw = nw.coerceIn(LEAST, most)
        nh = nh.coerceIn(LEAST, most)
        val to = outside(Offset((nw - w) / 2 * hold.x, (nh - h) / 2 * hold.y))
        return copy(w = nw, h = nh, x = to.x.coerceIn(0f, page.width), y = to.y.coerceIn(0f, page.height))
    }

    /** Turned to [to] degrees; nearly level or upright becomes exactly so. */
    fun turnedTo(to: Float): Item {
        val level = (to / 90).roundToInt() * 90f
        return copy(angle = (if (abs(to - level) < 5f) level else to).mod(360f))
    }

    /** Whether a finger at [p] means this object; [near] is how far off it may be. */
    fun isAt(p: Offset, near: Float): Boolean {
        val q = inside(p)
        if (abs(q.x) > maxOf(w / 2, near) + near / 2 || abs(q.y) > maxOf(h / 2, near) + near / 2) return false
        if (look !is Drawing) return true
        // What lies between the lines of a large drawing can still be reached.
        val kx = look.width / w
        val ky = look.height / h
        val at = Offset((q.x + w / 2) * kx, (q.y + h / 2) * ky)
        return look.strokes.any { s -> !s.erase && s.isNear(at, s.width / 2 + near * kx) }
    }

    companion object {
        /** No object gets smaller than this. */
        const val LEAST = 6f
    }
}

private fun Stroke.isNear(p: Offset, reach: Float): Boolean {
    if (points.size == 1) return (points[0] - p).getDistance() <= reach
    return points.zipWithNext().any { (a, b) ->
        val d = b - a
        val l = d.getDistanceSquared()
        val t = if (l == 0f) 0f else (((p - a).x * d.x + (p - a).y * d.y) / l).coerceIn(0f, 1f)
        (a + d * t - p).getDistance() <= reach
    }
}

fun Offset.turned(degrees: Float): Offset {
    if (degrees == 0f) return this
    val a = Math.toRadians(degrees.toDouble())
    return Offset((x * cos(a) - y * sin(a)).toFloat(), (x * sin(a) + y * cos(a)).toFloat())
}

/**
 * All that was changed in a document: the objects on its pages, the lowest first, and what was
 * taken out of the pages themselves ([gone]: for each page, the places in its content).
 */
data class Marks(val items: List<Item> = emptyList(), val gone: Map<Int, Set<List<Int>>> = emptyMap()) {

    val isEmpty: Boolean get() = items.isEmpty() && gone.values.all { it.isEmpty() }

    fun on(page: Int): List<Item> = items.filter { it.page == page }

    operator fun get(id: Long?): Item? = items.firstOrNull { it.id == id }

    /** The pages that will be saved as pictures. */
    val covered: Set<Int> get() = items.filter { it.look.covers }.map { it.page }.toSet()

    fun change(ids: Set<Long>, by: (Item) -> Item) = copy(items = items.map { if (it.id in ids) by(it) else it })

    fun without(ids: Set<Long>) = copy(items = items.filterNot { it.id in ids })

    fun takeOut(page: Int, places: Set<List<Int>>) = copy(gone = gone + (page to gone[page].orEmpty() + places))

    /** The nearest object above ([up]) or below that overlaps this one: what it changes places with. */
    private fun neighbour(item: Item, up: Boolean): Int? {
        val at = items.indexOf(item)
        if (at < 0) return null
        val way = if (up) at + 1..items.lastIndex else at - 1 downTo 0
        return way.firstOrNull { items[it].page == item.page && items[it].bounds.overlaps(item.bounds) }
    }

    fun canShift(item: Item, up: Boolean) = neighbour(item, up) != null

    /** Just above or just below the nearest object that overlaps it. */
    fun shift(item: Item, up: Boolean): Marks {
        val to = neighbour(item, up) ?: return this
        // Taking it out moves what was above it down by one.
        return copy(items = (items - item).toMutableList().also { it.add(to, item) })
    }
}

/** What several objects must have in common to be changed together. */
val Look.kind: Any get() = if (this is Words && day != null) DateStyle::class else this::class

/** The sizes of its letters or its border [k] times as large. */
internal fun Look.enlarged(k: Float): Look = when (this) {
    is Words -> scaled(k)
    is Shape -> copy(line = line * k)
    else -> this
}

/**
 * Points for letters and borders on this page for one on paper. On paper a point is a point; a
 * photo as a page can be ten times as large, and is looked at as if it were A4.
 */
internal val Size.enlarged: Float get() = (minDimension / 595).let { if (it > 1.5f) it else 1f }

/** All of them [by] times as large, and as much further from [about]; as far as none gets too small or too large for [page]. */
fun List<Item>.sized(by: Float, about: Offset, page: Size): List<Item> {
    val least = maxOf { i -> maxOf(Item.LEAST / minOf(i.w, i.h), (i.look as? Words)?.let { 4 / it.size } ?: 0f) }.coerceAtMost(1f)
    val most = minOf { maxOf(page.width, page.height) * 3 / maxOf(it.w, it.h) }.coerceAtLeast(1f)
    val k = by.coerceIn(least, most)
    return map { i ->
        val at = about + (i.middle - about) * k
        i.copy(x = at.x, y = at.y, w = i.w * k, h = i.h * k, look = (i.look as? Words)?.scaled(k) ?: i.look)
    }
}

/** All of them turned together, by [by] degrees around [about]; if the first one is then nearly level or upright, so far that it is. */
fun List<Item>.turned(by: Float, about: Offset): List<Item> {
    val turn = first().let { it.turnedTo(it.angle + by).angle - it.angle }
    return map { i -> (about + (i.middle - about).turned(turn)).let { i.copy(x = it.x, y = it.y, angle = (i.angle + turn).mod(360f)) } }
}

/** The sides that several objects can be lined up on, in the frame around them. */
enum class Side(val label: String) { LEFT("Align left"), CENTRE("Align centre"), RIGHT("Align right"), TOP("Align top"), MIDDLE("Align middle"), BOTTOM("Align bottom") }

/** The frame around several objects, turned ones by their outer edges. */
fun List<Item>.frame(): Rect = map { it.bounds }.let { b -> Rect(b.minOf { it.left }, b.minOf { it.top }, b.maxOf { it.right }, b.maxOf { it.bottom }) }

fun List<Item>.aligned(side: Side): List<Item> {
    val f = frame()
    return map { i ->
        val b = i.bounds
        when (side) {
            Side.LEFT -> i.copy(x = i.x + f.left - b.left)
            Side.CENTRE -> i.copy(x = i.x + f.center.x - b.center.x)
            Side.RIGHT -> i.copy(x = i.x + f.right - b.right)
            Side.TOP -> i.copy(y = i.y + f.top - b.top)
            Side.MIDDLE -> i.copy(y = i.y + f.center.y - b.center.y)
            Side.BOTTOM -> i.copy(y = i.y + f.bottom - b.bottom)
        }
    }
}

/** How far to move [box] so that it meets a guide line, and those lines: x values and y values on the page. */
class Snap(val by: Offset, val across: Float?, val down: Float?)

/** Snaps the edges and the middle of [box] to those of the page and of [others], if they are within [reach]. */
fun snap(box: Rect, page: Size, others: List<Rect>, reach: Float): Snap {
    fun best(own: List<Float>, lines: List<Float>): Pair<Float, Float>? =
        lines.flatMap { l -> own.map { o -> l - o to l } }.filter { abs(it.first) <= reach }.minByOrNull { abs(it.first) }
    val x = best(listOf(box.left, box.center.x, box.right), listOf(0f, page.width / 2, page.width) + others.flatMap { listOf(it.left, it.center.x, it.right) })
    val y = best(listOf(box.top, box.center.y, box.bottom), listOf(0f, page.height / 2, page.height) + others.flatMap { listOf(it.top, it.center.y, it.bottom) })
    return Snap(Offset(x?.first ?: 0f, y?.first ?: 0f), x?.second, y?.second)
}

/** The strokes of one page as one object, cut to what was drawn; [id] is the new object's. */
fun drawing(id: Long, page: Int, strokes: List<Stroke>, covers: Boolean): Item {
    val left = strokes.minOf { s -> s.points.minOf { it.x } - s.width / 2 }
    val top = strokes.minOf { s -> s.points.minOf { it.y } - s.width / 2 }
    val w = strokes.maxOf { s -> s.points.maxOf { it.x } + s.width / 2 } - left
    val h = strokes.maxOf { s -> s.points.maxOf { it.y } + s.width / 2 } - top
    val own = strokes.map { s -> s.copy(points = s.points.map { it - Offset(left, top) }) }
    return Item(id, page, left + w / 2, top + h / 2, w, h, Drawing(own, w, h, covers))
}

/** A stroke on the page, in the coordinates of the drawing [item]. */
fun Stroke.within(item: Item): Stroke {
    val look = item.look as Drawing
    val kx = look.width / item.w
    val ky = look.height / item.h
    return copy(points = points.map { p -> item.inside(p).let { Offset((it.x + item.w / 2) * kx, (it.y + item.h / 2) * ky) } }, width = width * (kx + ky) / 2)
}

/** A movement without the points that change nothing: less than [least] from the last one. */
fun List<Offset>.thinned(least: Float): List<Offset> {
    if (size < 3) return this
    val out = mutableListOf(first())
    for (i in 1 until lastIndex) if (hypot(this[i].x - out.last().x, this[i].y - out.last().y) >= least) out += this[i]
    return out + last()
}

// Objects as JSON: kept beside a document of My files so they can be changed again, and as each tool's last options.

private fun num(v: Float) = (v * 100).roundToInt() / 100.0

private fun List<Offset>.json() = JSONArray().also { a -> forEach { a.put(num(it.x)); a.put(num(it.y)) } }

private fun JSONArray.offsets() = (0 until length() / 2).map { Offset(getDouble(it * 2).toFloat(), getDouble(it * 2 + 1).toFloat()) }

private fun JSONObject.float(key: String) = getDouble(key).toFloat()

private fun JSONObject.color(key: String): Int? = if (isNull(key)) null else getLong(key).toInt()

private fun Letters.json() = JSONObject().put("font", font.name).put("bold", bold).put("italic", italic).put("size", num(size)).put("color", color)

private fun lettersOf(o: JSONObject) = Letters(Font.valueOf(o.getString("font")), o.getBoolean("bold"), o.getBoolean("italic"), o.float("size"), o.getInt("color"))

/** [keep] puts a picture's file away and returns the name it has there. */
internal fun Look.json(keep: (File) -> String = { it.name }): JSONObject = JSONObject().apply {
    when (val l = this@json) {
        is Words -> put("is", "Words").put("text", l.text).put("font", l.font.name).put("bold", l.bold).put("italic", l.italic).put("size", num(l.size)).put("color", l.color)
            .put("back", l.back).put("align", l.align.name).put("fixed", l.fixed).put("day", l.day).put("style", l.style.name)
            .put("spans", JSONArray().also { a -> l.spans.forEach { a.put(it.letters.json().put("from", it.from).put("to", it.to)) } })
        is Photo -> put("is", "Photo").put("file", keep(l.source)).put("width", l.width).put("height", l.height).put("opacity", num(l.opacity)).put("clear", l.clear)
            .put("flipX", l.flipX).put("flipY", l.flipY).put("crop", l.crop?.let { c -> JSONArray().also { a -> c.forEach { a.put(it.x.toDouble()); a.put(it.y.toDouble()) } } })
        is Drawing -> put("is", "Drawing").put("width", num(l.width)).put("height", num(l.height)).put("covers", l.covers).put("strokes", JSONArray().also { a ->
            l.strokes.forEach { a.put(JSONObject().put("at", it.points.json()).put("width", num(it.width)).put("color", it.color).put("erase", it.erase)) }
        })
        is Shape -> put("is", "Shape").put("kind", l.kind.name).put("fill", l.fill).put("edge", l.edge).put("line", num(l.line)).put("ratio", l.ratio)
        is Mark -> put("is", "Mark").put("kind", l.kind.name).put("color", l.color)
        is Signed -> put("is", "Signed").put("file", keep(l.signature.file)).put("own", l.signature.color).put("width", l.signature.width).put("height", l.signature.height).put("color", l.color)
        is Patch -> put("is", "Patch").put("color", l.color)
        Blur -> put("is", "Blur")
    }
}

/** [dir] is where the pictures are. Throws if it isn't one of ours. */
internal fun lookOf(o: JSONObject, dir: File = File("")): Look = when (val kind = o.getString("is")) {
    "Words" -> Words(
        o.getString("text"), Font.valueOf(o.getString("font")), o.getBoolean("bold"), o.getBoolean("italic"), o.float("size"), o.getInt("color"), o.color("back"),
        Align.valueOf(o.getString("align")), o.getBoolean("fixed"), if (o.isNull("day")) null else o.getLong("day"), DateStyle.valueOf(o.getString("style")),
        o.optJSONArray("spans")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) }.map { Span(it.getInt("from"), it.getInt("to"), lettersOf(it)) } }.orEmpty()
    )
    "Photo" -> Photo(
        File(dir, o.getString("file")), o.getInt("width"), o.getInt("height"), o.float("opacity"), o.getBoolean("clear"), o.getBoolean("flipX"), o.getBoolean("flipY"),
        o.optJSONArray("crop")?.offsets()
    )
    "Drawing" -> Drawing(
        o.getJSONArray("strokes").let { a -> (0 until a.length()).map { i -> a.getJSONObject(i).let { Stroke(it.getJSONArray("at").offsets(), it.float("width"), it.getInt("color"), it.getBoolean("erase")) } } },
        o.float("width"), o.float("height"), o.getBoolean("covers")
    )
    "Shape" -> Shape(ShapeKind.valueOf(o.getString("kind")), o.color("fill"), o.color("edge"), o.float("line"), o.getBoolean("ratio"))
    "Mark" -> Mark(MarkKind.valueOf(o.getString("kind")), o.getInt("color"))
    "Signed" -> Signed(Signature(File(dir, o.getString("file")), o.getInt("own"), o.getInt("width"), o.getInt("height")), o.getInt("color"))
    "Patch" -> Patch(o.getInt("color"))
    "Blur" -> Blur
    else -> error("Unknown object $kind")
}

internal fun Item.json(keep: (File) -> String): JSONObject = JSONObject().put("page", page).put("x", num(x)).put("y", num(y)).put("w", num(w)).put("h", num(h))
    .put("angle", num(angle)).put("set", set).put("look", look.json(keep))

internal fun itemOf(id: Long, o: JSONObject, dir: File) =
    Item(id, o.getInt("page"), o.float("x"), o.float("y"), o.float("w"), o.float("h"), lookOf(o.getJSONObject("look"), dir), o.float("angle"), if (o.isNull("set")) null else o.getLong("set"))
