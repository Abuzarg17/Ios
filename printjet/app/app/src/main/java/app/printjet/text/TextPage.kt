package app.printjet.text

import org.json.JSONArray
import org.json.JSONObject

/** A place on a page as it is shown: parts of its width and height, from the top left. */
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top

    fun holds(x: Float, y: Float, margin: Float = 0f) = x in left - margin..right + margin && y in top - margin..bottom + margin
}

/** Where a page's text comes from; the PDF's own can be seen on the page, or lie unseen over a scan. */
enum class TextSource { PHONE, AI, SEEN, UNSEEN }

/** A piece of a page's text in its place. [id] is its own among the page's. */
sealed interface TextPart {
    val id: Int
    val box: Box

    /** As plain text; the cells of a table are parted by tabs. */
    val plain: String
}

/** A line of text; more than one if the user typed them. [hand]: written by hand, as the AI saw it. */
data class TextPiece(override val id: Int, override val box: Box, val text: String, val hand: Boolean = false) : TextPart {
    override val plain get() = text
}

/**
 * What one page says. [sure] is how well it was read, 0 to 1. [pictureRead]: the page has only
 * little text of its own beside a large picture (LittleText), and whether that was read; null for others.
 */
data class TextPage(val parts: List<TextPart>, val source: TextSource, val sure: Float = 1f, val pictureRead: Boolean? = null) {

    val text: String by lazy { parts.map { it.plain }.filter { it.isNotBlank() }.joinToString("\n") }

    val handwritten: Boolean get() = parts.any { it is TextPiece && it.hand && it.text.isNotBlank() }

    fun with(part: TextPart) = copy(parts = parts.map { if (it.id == part.id) part else it })

    fun without(id: Int) = copy(parts = parts.filter { it.id != id })

    /** Every line of text with its place, for the unseen text of a PDF. */
    fun placed(): List<Placed> = parts.flatMap { p ->
        when (p) {
            is TextPiece -> lines(p.text, p.box, true)
            is TextTable -> p.cells.flatMap { c -> c.at?.let { lines(c.text, it, true) } ?: lines(c.text, p.boxOf(c), false) }
        }
    }

    /** [fills]: the text is as wide as [box]; otherwise it only begins there. */
    data class Placed(val text: String, val box: Box, val fills: Boolean)

    private fun lines(text: String, box: Box, fills: Boolean): List<Placed> {
        val lines = text.lines()
        val each = box.height / lines.size
        return lines.mapIndexed { i, l -> Placed(l.trim(), box.copy(top = box.top + i * each, bottom = box.top + (i + 1) * each), fills) }.filter { it.text.isNotEmpty() }
    }

    internal fun toJson(): JSONObject = JSONObject().put("source", source.name).put("sure", sure.toDouble()).put("pictureRead", pictureRead ?: JSONObject.NULL).put("parts", JSONArray(parts.map { p ->
        val o = JSONObject().put("id", p.id).put("box", p.box.toJson())
        when (p) {
            is TextPiece -> o.put("text", p.text).put("hand", p.hand)
            is TextTable -> o.put("columns", JSONArray(p.columns.map { it.toDouble() })).put("rows", JSONArray(p.rows.map { it.toDouble() })).put("cells", JSONArray(p.cells.map { c ->
                JSONObject().put("row", c.row).put("column", c.column).put("text", c.text).put("down", c.down).put("across", c.across).put("at", c.at?.toJson())
            }))
        }
    }))

    internal companion object {
        fun of(o: JSONObject): TextPage = TextPage(
            o.getJSONArray("parts").objects().map { p ->
                val id = p.getInt("id")
                val box = box(p.getJSONArray("box"))
                if (!p.has("cells")) TextPiece(id, box, p.getString("text"), p.optBoolean("hand"))
                else TextTable(id, box, floats(p.getJSONArray("columns")), floats(p.getJSONArray("rows")), p.getJSONArray("cells").objects().map { c ->
                    Cell(c.getInt("row"), c.getInt("column"), c.getString("text"), c.getInt("down"), c.getInt("across"), c.optJSONArray("at")?.let(::box))
                })
            },
            TextSource.valueOf(o.getString("source")), o.optDouble("sure", 1.0).toFloat(), o.opt("pictureRead") as? Boolean
        ).let { p ->
            // Kept by a version that took one line on a scan for all its text: it has to be looked at again.
            val old = !o.has("pictureRead") && p.source == TextSource.SEEN && !p.handwritten && LittleText.letters(p.text) in LittleText.FEW until LittleText.LITTLE
            if (old) p.copy(pictureRead = false) else p
        }

        fun list(a: JSONArray): List<TextPage?> = (0 until a.length()).map { i -> a.optJSONObject(i)?.let(::of) }

        fun json(pages: List<TextPage?>) = JSONArray().apply { pages.forEach { put(it?.toJson() ?: JSONObject.NULL) } }

        private fun Box.toJson() = JSONArray(listOf(left, top, right, bottom).map { it.toDouble() })
        private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
        private fun floats(a: JSONArray) = (0 until a.length()).map { a.getDouble(it).toFloat() }
        private fun box(a: JSONArray) = floats(a).let { (l, t, r, b) -> Box(l, t, r, b) }
    }
}

/** All the pages' text, with an empty line between pages. */
fun List<TextPage?>.joined(): String = mapNotNull { it?.text }.filter { it.isNotBlank() }.joinToString("\n\n")
