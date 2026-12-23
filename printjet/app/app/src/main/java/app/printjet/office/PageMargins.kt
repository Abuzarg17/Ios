package app.printjet.office

import app.printjet.word.Border
import app.printjet.word.Crop
import app.printjet.word.DocxHtml.Companion.cssString
import app.printjet.word.PageSetup
import app.printjet.word.Slice
import app.printjet.word.onPaper
import app.printjet.word.WordSymbols
import app.printjet.word.fmt

/**
 * One header or footer of an old Word or RTF file, sorted into what stands left, in the middle
 * and right: CSS has these three boxes in a page's margin, each with one font.
 */
internal class MarginText(private val textWidth: () -> Double) : Flow {

    class Picture(val data: Slice, val width: Double, val height: Double)
    class Slot {
        val content = StringBuilder()
        var css = ""
        var size = 0.0
        var lines = 0
        var picture: Picture? = null
        val isEmpty get() = content.isBlank() && picture == null
    }

    /** A stretch of a line, up to a tab. */
    private class Stretch {
        val content = StringBuilder()
        var look: Letters? = null
        var picture: Picture? = null
    }
    private class Line(val stretches: List<Stretch>, val p: Paragraph)

    val slots = linkedMapOf("left" to Slot(), "center" to Slot(), "right" to Slot())
    val fonts = LinkedHashSet<String>()
    var hasNumbers = false
        private set
    var lines = 0
        private set
    /** A line across it, and the points above that; there is room for one. */
    var rule: Pair<Border, Double>? = null
        private set

    private var stretches = arrayListOf(Stretch())
    private val cell = ArrayList<Line>()
    private val cells = ArrayList<List<Line>>()

    val isEmpty get() = rule == null && slots.values.all { it.isEmpty }
    override val hasText get() = stretches.any { it.content.isNotBlank() || it.picture != null }

    override fun text(s: String, look: Letters) {
        if (look.hidden) return
        look.shown(s).let { if (look.caps) it.uppercase() else it }.split('\t').forEachIndexed { i, part ->
            if (i > 0) stretches += Stretch()
            if (part.isNotEmpty()) stretches.last().run { content.append(cssString(part)).append(' '); if (this.look == null) this.look = look }
        }
    }

    override fun picture(data: Slice, width: Double, height: Double, side: String?, crop: Crop?): Boolean {
        if (!data.isShown()) return false
        val at = if (side == "right") Stretch().also { stretches += it } else stretches.last()
        // All of it is shown here, in the size its part would have.
        at.picture = Picture(data, (width.takeIf { it > 1 } ?: 72.0) / (crop?.across ?: 1.0), (height.takeIf { it > 1 } ?: 72.0) / (crop?.down ?: 1.0))
        return true
    }

    override fun pageNumber(ofAll: Boolean, look: Letters): Boolean {
        stretches.last().run { content.append(if (ofAll) "counter(pages) " else "counter(page) "); if (this.look == null) this.look = look }
        if (!ofAll) hasNumbers = true
        return true
    }

    private fun line(p: Paragraph) = Line(stretches, p).also { stretches = arrayListOf(Stretch()) }

    override fun endParagraph(p: Paragraph, size: Double, depth: Int, label: Label?) {
        val l = line(p)
        if (depth > 0) { cell += l; return }
        fun ruled(side: String) = p.lines[side]?.takeUnless { it.none }?.let { rule = it to height() }
        ruled("top")
        put(l, null, lines)
        lines++
        ruled("bottom")
    }

    override fun endCell(p: Paragraph, size: Double, depth: Int, label: Label?) {
        cell += line(p)
        if (depth > 1) return
        cells += cell.toList()
        cell.clear()
    }

    override fun endRow(shape: List<RowCell>, look: RowLook, depth: Int) {
        if (depth > 1) return
        val names = when (cells.size) { 1 -> listOf(null); 2 -> listOf("left", "right"); else -> listOf("left", "center", "right") }
        cells.forEachIndexed { i, c -> c.forEachIndexed { n, l -> put(l, names.getOrElse(i) { "right" }, lines + n) } }
        lines += cells.maxOfOrNull { it.size } ?: 0
        cells.clear()
    }

    /** Sorts the stretches of a line by where its tabs lead. */
    private fun put(line: Line, fixed: String?, n: Int) {
        var name = fixed ?: line.p.align?.takeIf { it in slots } ?: "left"
        line.stretches.forEachIndexed { i, s ->
            val stop = line.p.tabs.sortedBy { it.at }.getOrNull(i - 1)
            val before = name
            if (i > 0 && fixed == null) name = when {
                stop == null -> if (s.picture != null) "right" else name
                stop.align == "center" -> "center"
                stop.align == "right" -> "right"
                else -> stop.at.div(textWidth()).let { if (it > 0.6) "right" else if (it > 0.3) "center" else name }
            }
            if (s.content.isEmpty() && s.picture == null) return@forEachIndexed
            val slot = slots.getValue(name)
            s.picture?.let { if (slot.picture == null) slot.picture = it }
            if (s.content.isEmpty()) return@forEachIndexed
            // Lines without anything here keep what stands in the other boxes beside its own line.
            if (slot.lines <= n) { slot.content.append("\"${"\\A ".repeat(n - maxOf(slot.lines - 1, 0))}\" "); slot.lines = n + 1 } else if (i > 0 && before == name) slot.content.append("\"  \" ")
            slot.content.append(s.content)
            s.look?.let { l ->
                slot.size = maxOf(slot.size, l.size)
                if (slot.css.isEmpty()) slot.css = l.fontCss(fonts) + "font-size:${fmt(l.size)}pt;" + (if (l.bold) "font-weight:bold;" else "") + (if (l.italic) "font-style:italic;" else "") +
                    (l.color?.let { "color:${onPaper(it)};" } ?: "") + if (l.smallCaps) "font-variant:small-caps;" else ""
            }
        }
    }

    /** About how high it is, in points. */
    fun height(): Double = slots.values.maxOf { s -> maxOf(s.lines * s.size * 1.25, s.picture?.let { it.height * shrink(it) } ?: 0.0) }

    fun shrink(p: Picture): Double = minOf(1.0, textWidth() * (if (slots.values.count { !it.isEmpty } == 1) 1.0 else 0.45) / p.width, 150 / p.height)
}

/** The headers and footers of a document: usual ones, those of the first page and of even pages. "Page 1 of 3" at the foot when [added] and the file has no number of its own. */
internal class PageMargins(
    private val added: Boolean, private val header: MarginText? = null, private val footer: MarginText? = null,
    private val first: Pair<MarginText?, MarginText?>? = null, private val even: Pair<MarginText?, MarginText?>? = null
) {
    private val all = listOfNotNull(header, footer, first?.first, first?.second, even?.first, even?.second)
    val hasOwnNumbers: Boolean = all.any { it.hasNumbers }
    val fonts: Set<String> = all.flatMap { it.fonts }.toSet()
    private val urls = HashMap<MarginText.Picture, String>()
    val pictures: Map<String, Slice> = all.flatMap { m -> m.slots.values.mapNotNull { it.picture } }.withIndex().associate { (i, p) -> "/m/margin$i".also { urls[p] = it } to p.data }

    /** [page] with room for them; the first one has its own ([boxes]). */
    fun page(page: PageSetup): PageSetup = room(page, listOf(header, even?.first), listOf(footer, even?.second))

    /** Word pushes the text away from a header or footer higher than its margin. */
    private fun room(page: PageSetup, above: List<MarginText?>, below: List<MarginText?>): PageSetup {
        fun margin(least: Double, edge: Double, texts: List<MarginText?>): Double {
            val high = texts.maxOf { it?.height() ?: 0.0 }
            return if (high > 0) maxOf(least, minOf(page.heightPt / 3, edge + high + 6)) else least
        }
        return page.copy(top = margin(page.top, page.header, above), bottom = margin(page.bottom, page.footer, below))
    }

    /** The rules for the page's margins. */
    fun boxes(page: PageSetup): String = buildString {
        append("@page{").append(boxes(page, header, true, false)).append(boxes(page, footer, false, false)).append('}')
        first?.let { (above, below) ->
            val own = room(page, listOf(above), listOf(below))
            append("@page:first{margin-top:${fmt(own.top)}pt;margin-bottom:${fmt(own.bottom)}pt;").append(boxes(page, above, true, true)).append(boxes(page, below, false, true)).append('}')
        }
        even?.let { append("@page:left{").append(boxes(page, it.first, true, true)).append(boxes(page, it.second, false, true)).append('}') }
    }

    private fun boxes(page: PageSetup, text: MarginText?, top: Boolean, all: Boolean): String = buildString {
        val number = if (!top && added && !hasOwnNumbers) listOf("center", "right", "left").firstOrNull { text?.slots?.get(it)?.isEmpty != false } else null
        val names = listOf("left", "center", "right")
        val filled = names.filter { it == number || text?.slots?.get(it)?.isEmpty == false }
        val rule = text?.rule
        // For a line across, the boxes have to be as wide as the page together: beside one in the middle that takes both others.
        val shown = if (rule == null) filled else if (filled.isEmpty()) listOf("center") else if ("center" in filled) names else filled
        for (name in names) {
            val slot = text?.slots?.get(name)?.takeIf { !it.isEmpty }
            append(if (top) "@top-" else "@bottom-").append(name).append('{')
            if (name !in shown) { append("content:none}"); continue }
            val side = if (top) "top" else "bottom"
            val edge = if (top) page.header else page.footer
            append("white-space:pre-wrap;text-align:$name;vertical-align:$side;padding-$side:${fmt(edge)}pt;")
            var before = if (name == "left") page.reachLeft else 0.0
            var after = if (name == "right") page.reachRight else 0.0
            val behind = ArrayList<String>()
            rule?.let { (line, above) ->
                val y = if (top) edge + above else edge + (text?.height() ?: 0.0) - above
                behind += line.layer(if (name == shown.first()) page.reachLeft else 0.0, if (name == shown.last()) page.reachRight else 0.0, side, y)
            }
            if (slot == null) append(if (name == number) "content:\"Page \" counter(page) \" of \" counter(pages);font:9pt sans-serif;color:#444;" else "content:\"\";")
            else {
                // A footer's lines count from the top, too.
                val rest = if (top || slot.lines == 0) "" else "\"${"\\A ".repeat((text.lines - slot.lines).coerceAtLeast(0))}\""
                append("content:").append(slot.content.toString().trim().ifEmpty { "\"\"" }).append(rest.takeIf { it.length > 2 }.orEmpty()).append(";line-height:1.2;").append(slot.css)
                slot.picture?.let { p ->
                    val w = p.width * text.shrink(p)
                    val h = p.height * text.shrink(p)
                    val across = when (name) { "left" -> "left ${fmt(before)}pt"; "right" -> "right ${fmt(after)}pt"; else -> "center" }
                    behind += "url(https://printjet.local${urls[p]}) no-repeat $across $side ${fmt(edge)}pt/${fmt(w)}pt ${fmt(h)}pt"
                    if (slot.content.isBlank()) append("min-width:${fmt(w + before + after)}pt;min-height:${fmt(h)}pt;") else if (name == "right") after += w + 6 else if (name == "left") before += w + 6
                }
            }
            if (behind.isNotEmpty()) append("background:").append(behind.joinToString(",")).append(';')
            if (before > 0) append("padding-left:${fmt(before)}pt;")
            if (after > 0) append("padding-right:${fmt(after)}pt;")
            append('}')
        }
    }

    companion object {
        /** What the numbers of Word's own fields do in a header; null for other fields. */
        fun counts(code: String): Boolean? = when (code.trim().substringBefore(' ').substringBefore('\\').uppercase()) { "PAGE" -> false; "NUMPAGES", "SECTIONPAGES" -> true; else -> null }
    }
}

/** What fields in old Word and RTF files show when no result is stored with them. */
internal object WordFields {
    private val LINK = Regex("HYPERLINK\\s+\"([^\"]+)\"", RegexOption.IGNORE_CASE)
    /** One to a bookmark in the same file. */
    private val INSIDE = Regex("HYPERLINK\\s+\\\\l\\s+\"([^\"]+)\"", RegexOption.IGNORE_CASE)
    /** A word with its reading above it: EQ \* jc2 \o\ad(\s\up 9(reading),word). */
    private val READING = Regex("\\\\o\\s*(?:\\\\a[a-z]\\s*)?\\(\\s*\\\\s\\s*\\\\up\\s*\\d+\\s*\\((.*?)\\)\\s*[,;](.*)\\)\\s*$", RegexOption.IGNORE_CASE)
    private val SYMBOL = Regex("SYMBOL\\s+(0x[0-9a-f]+|\\d+)(?:.*?\\\\f\\s*\"?([^\"\\\\]+)\"?)?", RegexOption.IGNORE_CASE)

    /** Fields that only mark or set something. */
    private val SILENT = setOf("", "TC", "XE", "RD", "TA", "SET", "ASK", "PRIVATE", "FORMTEXT", "FORMCHECKBOX", "FORMDROPDOWN", "TOC", "INDEX", "ADVANCE", "HYPERLINK", "GOTOBUTTON", "MACROBUTTON", "PRINT", "NEXT", "LISTNUM", "AUTONUM", "BIDIOUTLINE", "ADDIN", "DATA", "SHAPE", "CONTROL", "EMBED")

    fun link(code: CharSequence): String? = LINK.find(code)?.groupValues?.get(1)?.takeIf(OfficePages::isWebLink) ?: INSIDE.find(code)?.let { "#${it.groupValues[1]}" }

    fun text(code: CharSequence): String? = READING.find(code)?.groupValues?.get(2)?.trim()
        ?: SYMBOL.find(code)?.takeIf { it.range.first <= 1 }?.let { m ->
            val n = m.groupValues[1].let { if (it.startsWith("0x", true)) it.drop(2).toIntOrNull(16) else it.toIntOrNull() }?.takeIf { it in 32..0xFFFF } ?: return@let null
            WordSymbols.map(m.groupValues[2].trim().ifEmpty { "Symbol" }, n.toChar().toString())
        }

    /** A form's field that shows nothing without its own data. */
    fun isForm(code: CharSequence): Boolean = code.trim().toString().uppercase() in setOf("FORMCHECKBOX", "FORMDROPDOWN")

    fun isSilent(code: CharSequence): Boolean = code.trim().toString().substringBefore(' ').substringBefore('\\').uppercase() in SILENT

    const val LEFT_OUT = "A field without a stored result is left out."
    const val TICKED = "\u2612"
    const val EMPTY = "\u2610"
}
