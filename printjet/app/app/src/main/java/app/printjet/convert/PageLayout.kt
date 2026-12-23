package app.printjet.convert

import app.printjet.ai.Block
import app.printjet.ai.Run
import app.printjet.text.LittleText
import java.text.Bidi
import java.text.Normalizer
import kotlin.math.abs

/**
 * A word on a page, or a whole line where only lines are known (a photo that was read). Places
 * are in points from the top left; [middle] is the height of the middle of its small letters.
 */
internal data class Word(val text: String, val left: Float, val right: Float, val middle: Float, val size: Float, val bold: Boolean = false)

/** The words of one page. [exact]: their sizes are those of a font, not the heights of boxes in a photo. [mayBeMore]: they are few, beside a large picture (LittleText). */
internal class PageWords(val words: List<Word>, val exact: Boolean, val mayBeMore: Boolean = false) {
    val letters: Int get() = words.sumOf { LittleText.letters(it.text) }
}

/** Words with no wide gap between them: a line, or a cell of a table. In the order they are read. */
internal class Piece(val words: List<Word>) {
    val left = words.minOf { it.left }
    val right = words.maxOf { it.right }
    val text: String get() = words.joinToString(" ") { it.text }
}

/** A line across the page or column. */
internal class Row(words: List<Word>) {
    val rtl = PageLayout.isRtl(words.joinToString("") { it.text })
    val size = words.sortedBy { it.size }.let { s -> // the size of most of its letters
        val half = s.sumOf { it.text.length } / 2
        var seen = 0
        s.first { w -> seen += w.text.length; seen > half || w === s.last() }.size
    }
    val middle = words.maxBy { it.text.length }.middle
    val pieces: List<Piece> = PageLayout.pieces(words, size).let { if (rtl) it.asReversed() else it }
    val left = words.minOf { it.left }
    val right = words.maxOf { it.right }

    /** Its text; wide gaps are tabs. */
    val text: String get() = pieces.joinToString("\t") { it.text }
}

/** What stands on a page, from top to bottom, a column of text after the other. */
internal sealed interface Part {
    class Lines(val rows: List<Row>) : Part

    /** Rows of cells, all of the same number; a cell can be empty. */
    class Table(val rows: List<List<List<Word>>>) : Part
}

/**
 * Finds out from the places of the words what belongs together: lines, columns of text, simple
 * tables, paragraphs and headings. A PDF knows none of these. Where it isn't clear, lines stay
 * lines: words are never lost or guessed.
 */
internal object PageLayout {

    /** A gap wider than this many letter sizes parts two cells or columns. */
    private const val GAP = 1.2f

    fun parts(page: PageWords): List<Part> {
        val words = page.words.filter { it.text.isNotBlank() && it.size > 0f }
        return if (words.isEmpty()) emptyList() else parts(words, 0)
    }

    private fun parts(words: List<Word>, depth: Int): List<Part> {
        val rows = rows(words)
        val out = ArrayList<Part>()
        var from = 0
        var i = 0
        while (i < rows.size) {
            val columns = if (depth < MAX_DEPTH) textColumns(rows, i) else null
            if (columns == null) {
                i++
                continue
            }
            if (i > from) out += tablesAndLines(rows.subList(from, i))
            val sides = columns.sides
            for (side in if (isRtl(sides.flatten().joinToString("") { it.text })) sides.asReversed() else sides) out += parts(side, depth + 1)
            i = columns.end
            from = i
        }
        if (from < rows.size) out += tablesAndLines(rows.subList(from, rows.size))
        return out
    }

    /** Words grouped into lines, the lines from top to bottom, the words from left to right. */
    fun rows(words: List<Word>): List<Row> {
        val groups = ArrayList<MutableList<Word>>()
        for (w in words.sortedBy { it.middle }) {
            val row = groups.takeLast(3).lastOrNull { g ->
                val r = g.maxBy { it.text.length }
                abs(r.middle - w.middle) <= 0.5f * minOf(maxOf(r.size, w.size), 2 * minOf(r.size, w.size))
            }
            if (row != null) row += w else groups += mutableListOf(w)
        }
        return groups.map { g -> Row(g.sortedBy { it.left }) }.sortedBy { it.middle }
    }

    /** [words] of one line, from left to right, cut where a gap is wide. A list's sign stays with what follows it. */
    fun pieces(words: List<Word>, size: Float): List<Piece> {
        val out = ArrayList<MutableList<Word>>()
        var right = 0f
        for (w in words) {
            val last = out.lastOrNull()
            val sign = out.size == 1 && last!!.size == 1 && bullet.matches(last[0].text) && w.left - right < 4 * size
            if (last != null && (w.left - right <= GAP * size || sign)) last += w else out += mutableListOf(w)
            right = maxOf(right, w.right)
        }
        return out.map { Piece(readingOrder(it)) }
    }

    /**
     * From right to left where the writing does. Western words in between, with the numbers beside
     * them, keep their own order; numbers alone follow each other from the right as well.
     */
    private fun readingOrder(words: List<Word>): List<Word> {
        if (words.size < 2 || !isRtl(words.joinToString("") { it.text })) return words
        val near = words.firstNotNullOf { w -> w.text.firstOrNull(::isRtlLetter) }
        val out = ArrayList<Word>()
        val western = ArrayList<Word>()
        fun close() {
            out += if (western.any { w -> w.text.any(Char::isLetter) }) western.asReversed()
            else western.map { w -> w.copy(text = fromTheRight(w.text.map(Char::toString), near)) }
            western.clear()
        }
        for (w in words.asReversed()) {
            if (w.text.any(::isRtlLetter)) {
                close()
                out += w
            } else western += w
        }
        close()
        return out
    }

    // ---- columns of text ----

    private class Columns(val sides: List<List<Word>>, val end: Int)

    /**
     * Whether text in columns, as in a magazine, starts at line [start]: lines that leave a
     * stripe free from top to bottom, with enough long lines on each side of it. A table has
     * such stripes too, but short cells.
     */
    private fun textColumns(rows: List<Row>, start: Int): Columns? {
        val whole = rows.maxOf { it.right } - rows.minOf { it.left }
        var stripes: List<ClosedFloatingPointRange<Float>> = emptyList()
        val covered = ArrayList<ClosedFloatingPointRange<Float>>()
        var end = start
        while (end < rows.size) {
            val row = rows[end]
            // Something far below is another part of the page.
            if (end > start && row.middle - rows[end - 1].middle > 6 * row.size) break
            if (row.pieces.any { it.right - it.left > 0.62f * whole }) break
            val next = merged(covered + row.pieces.map { it.left..it.right }, GAP * row.size)
            if (stripes.isNotEmpty() && next.size < 2) break
            covered.clear()
            covered += next
            stripes = next.zipWithNext { a, b -> a.endInclusive..b.start }
            end++
        }
        if (stripes.isEmpty()) return null
        val region = rows.subList(start, end)
        // A stripe counts when there is text on both sides of it.
        val cuts = stripes.map { (it.start + it.endInclusive) / 2 }
        val bounds = listOf(Float.NEGATIVE_INFINITY) + cuts + Float.POSITIVE_INFINITY
        val sides = bounds.zipWithNext { a, b -> region.flatMap { r -> r.pieces.filter { it.left > a && it.right < b } } }
        if (sides.any { side -> side.size < 4 || side.map { it.text.length }.average() < LONG }) return null
        return Columns(sides.map { side -> side.flatMap { it.words } }, end)
    }

    private fun merged(ranges: List<ClosedFloatingPointRange<Float>>, gap: Float): List<ClosedFloatingPointRange<Float>> {
        val out = ArrayList<ClosedFloatingPointRange<Float>>()
        for (r in ranges.sortedBy { it.start }) {
            val last = out.lastOrNull()
            if (last != null && r.start - last.endInclusive < gap) out[out.lastIndex] = last.start..maxOf(last.endInclusive, r.endInclusive) else out += r
        }
        return out
    }

    // ---- tables ----

    private fun tablesAndLines(rows: List<Row>): List<Part> {
        val out = ArrayList<Part>()
        val lines = ArrayList<Row>()
        var i = 0
        while (i < rows.size) {
            val table = if (rows[i].pieces.size > 1) table(rows, i) else null
            if (table == null) {
                lines += rows[i++]
                continue
            }
            if (lines.isNotEmpty()) out += Part.Lines(lines.toList())
            lines.clear()
            out += table.first
            i = table.second
        }
        if (lines.isNotEmpty()) out += Part.Lines(lines.toList())
        return out
    }

    /** The table that starts at line [start], and the line after it; null if the lines don't stand in columns. */
    private fun table(rows: List<Row>, start: Int): Pair<Part.Table, Int>? {
        var end = start + 1
        while (end < rows.size) {
            val row = rows[end]
            val step = row.middle - rows[end - 1].middle
            if (row.pieces.size > 1 && step <= 4 * row.size) end++
            else if (step <= 2 * row.size) {
                // Lines of one piece are part of it when the table goes on right after them: a cell of several lines.
                var next = end + 1
                while (next < rows.size && next - end < CELL_LINES && rows[next].pieces.size == 1 && rows[next].middle - rows[next - 1].middle <= 2 * row.size) next++
                if (next < rows.size && rows[next].pieces.size > 1 && rows[next].middle - rows[next - 1].middle <= 3 * row.size) end = next + 1 else break
            } else break
        }
        // What follows may only look like a part of it: try with fewer lines.
        while (end - start >= 2) {
            val cuts = columns(rows.subList(start, end))
            // A line across the columns isn't in a cell.
            if (cuts != null && rows.subList(start, end).none { it.pieces.size == 1 && crosses(it, cuts) }) {
                // The last cells can have more lines too.
                val inside = rows.subList(start, end)
                while (end < rows.size && rows[end].pieces.size == 1 && !crosses(rows[end], cuts) && sameCell(rows[end - 1], rows[end], inside, cuts)) end++
                return cells(rows.subList(start, end), inside, cuts) to end
            }
            end--
            while (end > start && rows[end - 1].pieces.size == 1) end--
        }
        return null
    }

    /** Where the columns of these lines part: the middles of the stripes that (nearly) no line crosses. */
    private fun columns(rows: List<Row>): List<Float>? {
        val split = rows.filter { it.pieces.size > 1 }
        val size = split.map { it.size }.sorted()[split.size / 2]
        val left = split.minOf { it.left }
        val right = split.maxOf { it.right }
        // A long title in the head of a table may cross a stripe.
        val allowed = split.size / 8
        val edges = split.flatMap { r -> r.pieces.flatMap { listOf(it.left to 1, it.right to -1) } }.sortedWith(compareBy({ it.first }, { -it.second }))
        val cuts = ArrayList<Float>()
        var open = 0
        var free = Float.NaN
        for ((x, change) in edges) {
            val before = open
            open += change
            if (before > allowed && open <= allowed) free = x
            else if (before <= allowed && open > allowed && !free.isNaN()) {
                if (x - free >= 0.6f * size && free > left && x < right) cuts += (free + x) / 2
                free = Float.NaN
            }
        }
        val count = cuts.size + 1
        if (count < 2 || split.size < (if (count == 2) 3 else 2)) return null
        val filled = split.sumOf { r -> r.pieces.map { columnOf(it, cuts) }.distinct().size }
        // Every column in use, and most cells filled: otherwise it is only text with gaps.
        if (filled < 0.6f * count * split.size) return null
        return cuts
    }

    private fun crosses(row: Row, cuts: List<Float>) = cuts.any { row.left < it && row.right > it }

    /**
     * Whether [row], of one piece, goes on with the cell above it, in the [table] parted at
     * [cuts]: it stands nearer than the rows do, starts with a small
     * letter, or its first word didn't fit in there.
     */
    private fun sameCell(above: Row, row: Row, table: List<Row>, cuts: List<Float>): Boolean {
        val column = columnOf(row.pieces[0], cuts)
        val end = above.pieces.lastOrNull { columnOf(it, cuts) == column } ?: return false
        val step = row.middle - above.middle
        if (step > 2 * row.size) return false
        val steps = table.zipWithNext().filter { (_, b) -> b.pieces.size > 1 }.map { (a, b) -> b.middle - a.middle }.sorted()
        if (step < 0.9f * steps[steps.size / 4] || row.pieces[0].text.first().isLowerCase()) return true
        val next = table.flatMap { r -> r.pieces.filter { columnOf(it, cuts) == column + 1 } }.minOfOrNull { it.left } ?: return false
        return firstWord(row) + GAP * row.size > next - end.right
    }

    /** How wide the first word of a line is; where only lines are known, about. */
    private fun firstWord(row: Row): Float {
        val word = row.pieces[0].words[0]
        return word.text.substringBefore(' ').length.toFloat() / word.text.length * (word.right - word.left)
    }

    private fun columnOf(p: Piece, cuts: List<Float>): Int = cuts.count { it < (p.left + minOf(p.right, p.left + 1f)) / 2 }

    private fun cells(rows: List<Row>, table: List<Row>, cuts: List<Float>): Part.Table {
        val out = ArrayList<List<MutableList<Word>>>()
        for ((i, row) in rows.withIndex()) {
            val only = row.pieces.singleOrNull()?.let { columnOf(it, cuts) }
            // One piece goes on with the cell above it: always in a column other than the first, there if it is near.
            val line = if (only != null && (only > 0 || (i > 0 && sameCell(rows[i - 1], row, table, cuts))) && out.isNotEmpty() && out.last()[only].isNotEmpty()) out.last() else List(cuts.size + 1) { mutableListOf<Word>() }.also { out += it }
            for (p in row.pieces) line[columnOf(p, cuts)] += p.words
        }
        // In reading order, as a table from the AI is.
        return Part.Table(if (isRtlTable(out.map { r -> r.map { c -> c.joinToString(" ") { it.text } } })) out.map { it.asReversed() } else out)
    }

    // ---- paragraphs and headings ----

    /** The size of most letters in a document. */
    private fun bodySize(pages: List<PageWords>): Float {
        val letters = HashMap<Int, Int>()
        for (p in pages) for (w in p.words) letters.merge(Math.round(w.size * 2), w.text.length, Int::plus)
        return (letters.maxByOrNull { it.value }?.key ?: return 0f) / 2f
    }

    /** The sizes of a document's letters: of the text, and of its headings from the largest. */
    class Sizes(val body: Float, val headings: List<Float>)

    fun sizes(pages: List<PageWords>): Sizes {
        val body = bodySize(pages)
        val headings = ArrayList<Float>()
        if (body > 0f) for (s in pages.filter { it.exact }.flatMap { it.words }.map { it.size }.filter { it >= HEADING * body }.distinct().sortedDescending())
            if (headings.isEmpty() || s < 0.95f * headings.last()) headings += s
        return Sizes(body, headings)
    }

    /** Lines joined into paragraphs, headings by their size, lists, tables. */
    fun blocks(page: PageWords, sizes: Sizes): List<Block> {
        val out = ArrayList<Block>()
        for (p in parts(page)) when (p) {
            is Part.Table -> out += Block.Table(p.rows.map { r -> r.map { runs(it) } })
            is Part.Lines -> {
                val next = paragraphs(p.rows, sizes, page.exact)
                val before = out.lastOrNull() as? Block.Line
                val first = next.first() as? Block.Line
                // A paragraph that goes on at the top of the next column.
                if (before != null && first != null && before.level == 0 && first.level == 0 && first.bullet == null &&
                    before.runs.last().text.last().let { it.isLetterOrDigit() || it == ',' } && first.runs.first().text.first().isLowerCase()
                ) {
                    out[out.lastIndex] = before.copy(runs = (before.runs + Run(" ", before.runs.last().bold) + first.runs).joined())
                    out += next.drop(1)
                } else out += next
            }
        }
        return out
    }

    private fun paragraphs(rows: List<Row>, sizes: Sizes, exact: Boolean): List<Block> {
        val left = rows.minOf { it.left }
        val right = rows.maxOf { it.right }
        val steps = rows.zipWithNext { a, b -> (b.middle - a.middle) / maxOf(a.size, b.size) }.sorted()
        // Lines of one paragraph are as far apart as most are; text with double spacing too.
        val usual = if (steps.isEmpty()) 1.2f else steps[steps.size / 2].coerceIn(1f, 2.6f)
        val out = ArrayList<Block>()
        val open = ArrayList<Row>()

        fun close() {
            if (open.isEmpty()) return
            val words = open.first().pieces.flatMapIndexed { i, p -> if (i == 0) p.words else listOf(p.words.first().let { it.copy(text = "\t" + it.text) }) + p.words.drop(1) } + open.drop(1).flatMap { r -> r.pieces.flatMap { it.words } }
            val sign = words.first().text.takeIf { words.size > 1 && bullet.matches(it) }
            val level = if (sign == null) level(open, sizes, exact) else 0
            val text = if (sign != null) words.drop(1).let { w -> listOf(w[0].copy(text = w[0].text.trimStart('\t'))) + w.drop(1) } else words
            val runs = runs(text)
            val indent = if (sign == null) 0 else ((open.first().left - left) / (2 * open.first().size)).toInt().coerceIn(0, 4)
            out += Block.Line(if (level > 0) runs.map { it.copy(bold = false) }.joined() else runs, level, sign?.let { if (it[0].isLetterOrDigit() || it[0] == '(') it else "•" }, indent)
            open.clear()
        }

        for (row in rows) {
            val before = open.lastOrNull()
            if (before != null && !goesOn(before, row, open.first(), left, right, usual)) close()
            open += row
        }
        close()
        return out
    }

    /** Whether [next] carries on the paragraph that [before] is the last line of. */
    private fun goesOn(before: Row, next: Row, first: Row, left: Float, right: Float, usual: Float): Boolean {
        val size = before.size
        if (abs(next.size - size) > 0.12f * size || next.pieces.size > 1 || before.rtl != next.rtl) return false
        if (next.middle - before.middle > 1.3f * usual * size) return false
        // "Invoice        12 May" is a line of its own.
        if (before.pieces.size > 1 && before.pieces.last().let { it.right - it.left } < 15 * size) return false
        if (bullet.matches(next.pieces[0].words[0].text) && next.pieces[0].words.size > 1) return false
        if (before.pieces.all { p -> p.words.all { it.bold } } != next.pieces.all { p -> p.words.all { it.bold } } && first === before) return false
        // The first line of a paragraph can stand further in than the ones after it, not the other way round.
        val hangs = bullet.matches(first.pieces[0].words[0].text)
        val inset = if (next.rtl) before.right - next.right else next.left - before.left
        if (inset > size && !(hangs && first === before)) return false
        // A short line ends a paragraph: the next word would still have fitted. Short lines all
        // over, as in an address, aren't text that was broken to fit.
        if (right - left < 15 * size) return false
        val room = if (next.rtl) before.left - left else right - before.right
        return firstWord(next) + 0.2f * size > room
    }

    private fun level(rows: List<Row>, sizes: Sizes, exact: Boolean): Int {
        if (sizes.body <= 0f || rows.size > 3) return 0
        val size = rows.maxOf { it.size }
        val times = size / sizes.body
        return when {
            // The box around a line in a photo is higher when it has long letters: only clear cases.
            !exact -> if (times >= 2f) 1 else if (times >= 1.6f) 2 else 0
            times < HEADING -> 0
            else -> (sizes.headings.indexOfFirst { size >= 0.95f * it }.takeIf { it >= 0 } ?: 2).coerceAtMost(2) + 1
        }
    }

    /** Words as text, bold ones apart; a word broken at the end of a line is put together again. */
    private fun runs(words: List<Word>): List<Run> {
        val out = ArrayList<Run>()
        var before: Word? = null
        for (w in words) {
            val last = before
            val space = when {
                last == null || w.text.startsWith("\t") -> ""
                // On the next line: "docu-" and "ment".
                w.left < last.left && last.text.length > 2 && last.text.last() in "-\u00AD\u2010" && last.text[last.text.length - 2].isLowerCase() && w.text.first().isLowerCase() -> {
                    out[out.lastIndex] = out.last().let { it.copy(text = it.text.dropLast(1)) }
                    ""
                }
                isCjk(last.text.last()) && isCjk(w.text.first()) -> ""
                else -> " "
            }
            out += Run(space + w.text, w.bold)
            before = w
        }
        return out.joined()
    }

    private fun List<Run>.joined(): List<Run> {
        val out = ArrayList<Run>()
        for (r in this) if (out.lastOrNull()?.bold == r.bold) out[out.lastIndex] = Run(out.last().text + r.text, r.bold) else out += r
        return out
    }

    // ---- as plain text ----

    /** The page's lines; the cells of a table are parted by tabs. */
    fun plain(page: PageWords): String = parts(page).joinToString("\n") { p ->
        when (p) {
            is Part.Lines -> p.rows.joinToString("\n") { it.text }
            is Part.Table -> p.rows.joinToString("\n") { r -> r.joinToString("\t") { c -> c.joinToString(" ") { it.text } }.trimEnd() }
        }
    }

    // ---- letters ----

    private val bullet = Regex("[•●▪■◦‣·–—*-]|\\(?\\d{1,2}[.)]|\\(?[a-z][.)]")

    private fun isRtlLetter(c: Char) = Character.getDirectionality(c).let { it == Character.DIRECTIONALITY_RIGHT_TO_LEFT || it == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC }

    /** Mostly Arabic, Hebrew and the like. */
    fun isRtl(s: String): Boolean {
        val right = s.count(::isRtlLetter)
        return right > 0 && right * 2 > s.count { it.isLetter() }
    }

    /** Whether the first column of a table with these cells stands at the right. */
    fun isRtlTable(rows: List<List<String>>): Boolean = rows.count { r -> r.any(::isRtl) } * 2 > rows.size

    /**
     * Puts [letters], as they stand from left to right in a text that runs from the right, into
     * the order they are read in: that of numbers and Western words is kept, and brackets, which
     * are drawn the way they look, open and close again. The rules are those by which such text is
     * shown (Unicode's), the other way round. [near]: a letter of the text before.
     */
    private fun fromTheRight(letters: List<String>, near: Char? = null): String {
        val turned = letters.asReversed()
        val signs = listOfNotNull(near) + turned.map { l -> (l.firstOrNull(Char::isLetterOrDigit) ?: l.firstOrNull() ?: ' ').let { if (it.isSurrogate()) 'x' else it } }
        val bidi = Bidi(signs.joinToString(""), Bidi.DIRECTION_RIGHT_TO_LEFT)
        val skip = signs.size - turned.size
        return (0 until bidi.runCount).joinToString("") { r ->
            val run = turned.subList((bidi.getRunStart(r) - skip).coerceAtLeast(0), (bidi.getRunLimit(r) - skip).coerceAtLeast(0))
            if (bidi.getRunLevel(r) % 2 == 0) run.asReversed().joinToString("") else run.joinToString("") { l -> brackets.indexOf(l).let { if (it < 0 || l.isEmpty()) l else brackets[it xor 1].toString() } }
        }
    }

    /** Each beside its counterpart. */
    private const val brackets = "()[]{}<>«»‹›"

    private fun isCjk(c: Char) = c in '\u2E80'..'\u9FFF' || c in '\uF900'..'\uFAFF' || c in '\uFF00'..'\uFFEF'

    /**
     * A word from its letters as they stand on the page from left to right: right-to-left words
     * are turned round, but for numbers in them, and joined signs ("ﬁ", Arabic letter shapes) become letters again.
     */
    fun word(letters: List<String>): String {
        val s = if (letters.any { l -> l.any(::isRtlLetter) }) fromTheRight(letters) else letters.joinToString("")
        // Word draws the dots of its lists with a font of signs, which have no letters of their own.
        if (s.length == 1 && s[0] in '\uE000'..'\uF8FF') return "•"
        return if (s.any { it in '\uFB00'..'\uFDFF' || it in '\uFE70'..'\uFEFC' }) Normalizer.normalize(s, Normalizer.Form.NFKC) else s
    }

    private const val LONG = 25

    /** Letters larger than the text by this are a heading's. */
    private const val HEADING = 1.12f
    private const val CELL_LINES = 8
    private const val MAX_DEPTH = 3
}
