package app.printjet.office

import app.printjet.word.Border
import app.printjet.word.PageSetup
import app.printjet.word.WordException
import app.printjet.word.WordHtml
import app.printjet.word.WordSymbols
import app.printjet.word.shaded

/**
 * An old Word file (.doc, Word 97 to 2003) by Microsoft's description of the format, MS-DOC: its
 * text with fonts, sizes and colours, headings, numbered lists, lines and colours around it,
 * tables, links and the pictures in the text and beside it, footnotes and endnotes, headers and
 * footers. Drawings and text boxes are left out.
 * [pageNumbers] asks for "Page 1 of 3" when it has no numbers of its own; [going] throws when the
 * work was cancelled.
 */
internal class DocReader(ole: OleFile, private val fallback: PageSetup, private val pageNumbers: Boolean = false, private val going: () -> Unit = {}) {

    private val main = ole.stream("WordDocument") ?: OleFile.damaged()
    private val table: Bytes
    private val data = ole.stream("Data")
    private val notes = LinkedHashSet<String>()

    init {
        val flags = main.u16(0x0A)
        // Word 6 and 95 begin with a number of their own.
        if (main.u16(0) in setOf(0xA5DC, 0xA5DB) || main.u16(0) == 0xA5EC && main.u16(2) < 0xC1) throw WordException(TOO_OLD)
        if (main.u16(0) != 0xA5EC) OleFile.damaged()
        if (flags and 0x100 != 0) throw WordException("This Word file is locked with a password. Open it in Word, remove the password and try again.")
        table = ole.stream(if (flags and 0x200 != 0) "1Table" else "0Table") ?: OleFile.damaged()
    }

    /** Where the n-th table named in the file's head is, and its length. */
    private fun part(n: Int): Pair<Int, Int> = main.i32(0x9A + 8 * n) to main.i32(0x9E + 8 * n)

    // ---- the text, in pieces ----

    private class Piece(val from: Int, val to: Int, val at: Int, val narrow: Boolean) {
        fun place(cp: Int) = at + (cp - from) * if (narrow) 1 else 2
    }

    private val pieces: List<Piece> = run {
        val (start, length) = part(33)
        var i = start
        while (i < start + length && table.u8(i) == 1) i += 3 + table.u16(i + 1)
        if (table.u8(i) != 2) OleFile.damaged()
        val n = (table.i32(i + 1) - 4) / 12
        val cps = i + 5
        (0 until n.coerceIn(0, 200_000)).map { k ->
            val fc = table.i32(cps + 4 * (n + 1) + 8 * k + 2)
            val narrow = fc and 0x40000000 != 0
            val at = fc and 0x3FFFFFFF
            Piece(table.i32(cps + 4 * k), table.i32(cps + 4 * k + 4), if (narrow) at / 2 else at, narrow)
        }.filter { it.to > it.from && it.at >= 0 }
    }

    private fun letter(p: Piece, cp: Int): Char {
        val at = p.place(cp)
        if (!p.narrow) return main.u16(at).toChar()
        val c = main.u8(at)
        return if (c in 0x80..0x9F) WINDOWS[c - 0x80] else c.toChar()
    }

    // ---- properties: lists of changes ("sprm") to paragraphs and letters ----

    /** Calls [use] with each change's number and the place of its value (after a length, if it has one). */
    private inline fun changes(b: Bytes, from: Int, length: Int, use: (op: Int, at: Int, size: Int) -> Unit) {
        var i = from
        val end = minOf(from + length, b.size)
        while (i + 2 < end) {
            val op = b.u16(i)
            i += 2
            val size = when (op ushr 13) {
                0, 1 -> 1
                2, 4, 5 -> 2
                3 -> 4
                7 -> 3
                else -> when {
                    op == 0xD608 -> { i += 2; b.u16(i - 2) - 1 }
                    // So many tab stops that a byte can't hold their length: it follows from their numbers.
                    op == 0xC615 && b.u8(i) == 255 -> { i++; (1 + 4 * b.u8(i)).let { it + 1 + 3 * b.u8(i + it) } }
                    else -> { i++; b.u8(i - 1) }
                }
            }
            if (size < 0) return
            use(op, i, size)
            i += size
        }
    }

    /** What the changes to one paragraph add up to. */
    private data class Para(
        val look: Paragraph = Paragraph(), val inTable: Boolean = false, val rowEnd: Boolean = false, val depth: Int = 0, val list: Int = 0, val level: Int = 0,
        val cells: List<RowCell> = emptyList(), val row: RowLook = RowLook(),
        /** Ends a cell or a row of a table in a table. */ val innerCell: Boolean = false, val innerRowEnd: Boolean = false
    )

    private fun change(start: Para, b: Bytes, from: Int, length: Int, far: Boolean = false): Para {
        var p = start
        val fills = HashMap<Int, String?>()
        fun pt(at: Int) = b.s16(at) / 20.0
        changes(b, from, length) { op, at, size ->
            val l = p.look
            when (op) {
                0x2403, 0x2461 -> p = p.copy(look = l.copy(align = when (b.u8(at)) { 1 -> "center"; 2 -> if (op == 0x2461 && l.rightToLeft) "left" else "right"; 3, 4, 5 -> "justify"; else -> null }))
                0x840F, 0x845E -> p = p.copy(look = l.copy(left = pt(at)))
                0x840E, 0x845D -> p = p.copy(look = l.copy(right = pt(at)))
                0x8411, 0x8460 -> p = p.copy(look = l.copy(first = pt(at)))
                0xA413 -> p = p.copy(look = l.copy(before = b.u16(at) / 20.0))
                0xA414 -> p = p.copy(look = l.copy(after = b.u16(at) / 20.0))
                0x6412 -> if (b.u16(at + 2) == 1) p = p.copy(look = l.copy(line = b.s16(at) / 240.0))
                0x2407 -> p = p.copy(look = l.copy(newPage = b.u8(at) == 1))
                0x2441 -> p = p.copy(look = l.copy(rightToLeft = b.u8(at) == 1))
                0x2416 -> p = p.copy(inTable = b.u8(at) == 1)
                0x2417 -> p = p.copy(rowEnd = b.u8(at) == 1)
                0x6649 -> p = p.copy(depth = b.i32(at))
                0x260A -> p = p.copy(level = b.u8(at).coerceIn(0, 8))
                0x460B -> p = p.copy(list = b.u16(at))
                // Lines around it, and the colour behind it: as Word 97 wrote them, and as later ones do.
                in 0x6424..0x6428 -> p = p.copy(look = l.copy(lines = l.lines + (SIDES[op - 0x6424] to line(b, at, old = true))))
                in 0xC64E..0xC652 -> if (size >= 8) p = p.copy(look = l.copy(lines = l.lines + (SIDES[op - 0xC64E] to line(b, at, old = false))))
                0x442D -> p = p.copy(look = l.copy(back = oldShade(b, at)))
                0xC64D -> if (size >= 10) p = p.copy(look = l.copy(back = shade(b, at)))
                0xD605, 0xD613 -> {
                    val each = if (op == 0xD605) 4 else 8
                    p = p.copy(row = p.row.copy(lines = p.row.lines + TABLE_SIDES.indices.filter { each * (it + 1) <= size }.associate { TABLE_SIDES[it] to line(b, at + each * it, old = each == 4) }))
                }
                0xD608 -> {
                    val n = b.u8(at).coerceAtMost(64)
                    val shapes = at + 1 + 2 * (n + 1)
                    p = p.copy(cells = (0 until n).map { k ->
                        val shape = shapes + 20 * k
                        val told = shape + 20 <= at + size
                        // 1: joined to the cell above, 3: the first of such cells
                        RowCell(pt(at + 1 + 2 * k), pt(at + 3 + 2 * k), told && b.u16(shape) ushr 5 and 3 == 1, lines = if (told) lines(b, shape + 4) else emptyMap())
                    })
                }
                0xD62B -> b.u8(at).let { k -> p = p.copy(cells = p.cells.mapIndexed { i, c -> if (i == k) c.copy(goesOn = b.u8(at + 1) == 1) else c }) }
                // The same lines for some cells: the first, the one after the last, and which sides
                0xD620, 0xD62F -> if (size >= 7) {
                    val line = line(b, at + 3, old = op == 0xD620)
                    val sides = (0..3).filter { b.u8(at + 2) ushr it and 1 == 1 }.associate { SIDES[it] to line }
                    p = p.copy(cells = p.cells.mapIndexed { i, c -> if (i in b.u8(at) until b.u8(at + 1)) c.copy(lines = c.lines + sides) else c })
                }
                // The lines' true colours, one after the other for each cell
                in 0xD61A..0xD61D -> SIDES[op - 0xD61A].let { side ->
                    p = p.copy(cells = p.cells.mapIndexed { i, c -> c.lines[side]?.takeIf { 4 * (i + 1) <= size }?.let { c.copy(lines = c.lines + (side to it.copy(color = color(b, at + 4 * i)))) } ?: c })
                }
                // The first 22 cells, the next 22 and the rest
                0xD612, 0xD616, 0xD60C -> for (k in 0 until size / 10) fills[k + when (op) { 0xD612 -> 0; 0xD616 -> 22; else -> 44 }] = shade(b, at + 10 * k)
                0xD609 -> for (k in 0 until size / 2) if (k !in fills) fills[k] = oldShade(b, at + 2 * k)
                0x3404 -> p = p.copy(row = p.row.copy(isHead = b.u8(at) == 1))
                0x560B -> p = p.copy(row = p.row.copy(rightToLeft = b.u16(at) == 1))
                0x244B -> p = p.copy(innerCell = b.u8(at) == 1)
                0x244C -> p = p.copy(innerRowEnd = b.u8(at) == 1)
                0x246D -> p = p.copy(look = l.copy(close = b.u8(at) == 1))
                0xC60D, 0xC615 -> p = p.copy(look = l.copy(tabs = tabs(l.tabs, b, at, size, near = op == 0xC615)))
                // Too long for their usual place, as those of a wide table's rows: only where they are stands here.
                0x6645, 0x6646, 0x646B -> if (!far && data != null) b.i32(at).let { place -> if (place in 0..data.size - 2) p = change(p, data, place + 2, data.u16(place), far = true) }
            }
        }
        if (fills.isNotEmpty()) p = p.copy(cells = p.cells.mapIndexed { i, c -> if (i in fills) c.copy(fill = fills[i]) else c })
        return p
    }

    /** A line: how wide in eighths of a point, of what kind, its colour and how far it is from the text. */
    private fun line(b: Bytes, at: Int, old: Boolean): Border {
        // The colour comes first in the later form.
        val v = if (old) at else at + 4
        val kind = when (b.u8(v + 1)) { 0 -> "none"; 255 -> "nil"; 3, in 10..19, 21 -> "double"; 6 -> "dotted"; in 7..9, 22, 23 -> "dashed"; else -> "single" }
        return Border(kind, b.u8(v) / 8.0, if (old) INKS.getOrNull(b.u8(v + 2)) else color(b, at), (b.u8(v + if (old) 3 else 2) and 31).toDouble())
    }

    /** The lines of a cell; without a kind, the table's line is there. */
    private fun lines(b: Bytes, at: Int): Map<String, Border> = (0..3).map { SIDES[it] to line(b, at + 4 * it, old = true) }.filter { it.second.style != "none" }.toMap()

    /** Tab stops after some were taken away and others added; [near]: those within a distance of a place go, too. */
    private fun tabs(had: List<TabStop>, b: Bytes, at: Int, size: Int, near: Boolean): List<TabStop> {
        val gone = b.u8(at)
        val more = at + 1 + gone * if (near) 4 else 2
        val added = b.u8(more)
        if (more + 1 + 3 * added > at + size) return had
        val stops = had.filter { t -> (0 until gone).none { k -> kotlin.math.abs(t.at - b.s16(at + 1 + 2 * k) / 20.0) <= if (near) maxOf(b.s16(at + 1 + 2 * (gone + k)) / 20.0, 0.1) else 0.1 } }
        val new = (0 until added).mapNotNull { k ->
            val how = b.u8(more + 1 + 2 * added + k)
            val align = when (how and 7) { 0 -> "left"; 1 -> "center"; 2 -> "right"; 3 -> "decimal"; else -> return@mapNotNull null }
            TabStop(b.s16(more + 1 + 2 * k) / 20.0, align, listOf("", "dot", "hyphen", "underscore", "heavy", "middleDot").getOrElse(how ushr 3 and 7) { "" })
        }
        return stops.filter { t -> new.none { kotlin.math.abs(it.at - t.at) < 0.1 } } + new
    }

    /** The colour behind text or a cell: letters' colour, paper's colour, pattern. */
    private fun shade(b: Bytes, at: Int): String? = shaded(color(b, at), color(b, at + 4), dots(b.u16(at + 8)))

    /** The same as Word 97 wrote it: two numbers of colours and the pattern in one. */
    private fun oldShade(b: Bytes, at: Int): String? =
        b.u16(at).let { v -> if (v == 0xFFFF) null else shaded(INKS.getOrNull(v and 31), INKS.getOrNull(v ushr 5 and 31), dots(v ushr 10)) }

    /** How much of a pattern the letters' colour takes. */
    private fun dots(pattern: Int): Double = when (pattern) {
        1 -> 1.0
        in 2..13 -> DOTS[pattern - 2] / 100.0
        in 35..62 -> FINE_DOTS[pattern - 35] / 100.0
        else -> 0.0
    }

    private fun color(b: Bytes, at: Int): String? =
        if (b.u8(at + 3) == 0xFF) null else "#" + (0..2).joinToString("") { b.u8(at + it).toString(16).padStart(2, '0') }

    /** Letters, and what else is said about them: where their picture is, that they stand for something else, that they were deleted. */
    private class Ink(
        val look: Letters, val picture: Int? = null, val special: Boolean = false, val deleted: Boolean = false,
        /** [picture] leads to a form field. */ val data: Boolean = false, val symbol: String? = null
    )

    /** [style] is the look of the paragraph's style: "the other way round" refers to it. */
    private fun change(start: Letters, b: Bytes, from: Int, length: Int, style: Letters): Ink {
        var l = start
        var picture: Int? = null
        var special = false
        var deleted = false
        var data = false
        var symbol: String? = null
        fun on(at: Int, was: Boolean) = when (b.u8(at)) { 0 -> false; 1 -> true; 0x81 -> !was; else -> was }
        changes(b, from, length) { op, at, _ ->
            when (op) {
                0x4A30 -> styles.getOrNull(b.u16(at))?.takeIf { !it.isParagraph }?.let { l = inherit(b.u16(at), l) }
                0x0835 -> l = l.copy(bold = on(at, style.bold))
                0x0836 -> l = l.copy(italic = on(at, style.italic))
                0x0837 -> l = l.copy(strike = on(at, style.strike))
                0x083C -> l = l.copy(hidden = on(at, style.hidden))
                0x2A3E -> l = l.copy(underline = b.u8(at) != 0)
                0x4A43 -> l = l.copy(size = (b.u16(at) / 2.0).coerceIn(1.0, 400.0))
                0x2A42 -> l = l.copy(color = INKS.getOrNull(b.u8(at)))
                0x6870 -> l = l.copy(color = color(b, at))
                0x2A0C -> l = l.copy(back = INKS.getOrNull(b.u8(at)))
                0x4866 -> l = l.copy(back = oldShade(b, at))
                0xCA71 -> l = l.copy(back = shade(b, at))
                0x4A4F -> l = l.copy(font = fonts.getOrNull(b.u16(at)) ?: l.font)
                0x2A48 -> l = l.copy(script = when (b.u8(at)) { 1 -> 1; 2 -> -1; else -> 0 })
                0x6A03 -> picture = b.i32(at)
                0x0855 -> special = b.u8(at) == 1
                0x0800 -> deleted = b.u8(at) == 1
                0x0806 -> data = b.u8(at) == 1
                0x083A -> l = l.copy(smallCaps = on(at, style.smallCaps))
                0x083B -> l = l.copy(caps = on(at, style.caps))
                0x4845 -> l = l.copy(raised = (b.s16(at) / 2.0).coerceIn(-200.0, 200.0))
                0x6A09 -> symbol = WordSymbols.map(fonts.getOrNull(b.u16(at)), b.u16(at + 2).toChar().toString())
            }
        }
        return Ink(l, picture, special, deleted, data, symbol)
    }

    // ---- fonts, styles, lists ----

    private val fonts: List<String> = run {
        val (start, length) = part(15)
        var i = start + 4
        (0 until table.u16(start)).mapNotNull {
            if (i >= start + length) return@mapNotNull null
            val size = table.u8(i)
            table.utf16(i + 40, ((size - 39) / 2).coerceAtLeast(0)).substringBefore('\u0000').also { i += size + 1 }
        }
    }

    /** The font of all text that names none: only the style sheet's head says it. */
    private val usualFont: String? = part(1).let { (start, length) -> if (length > 16 && table.u16(start) >= 14) fonts.getOrNull(table.u16(start + 14)) else null }

    private class Style(val isParagraph: Boolean, val base: Int, val para: IntRange, val letters: IntRange)

    private val styles: List<Style?> = run {
        val (start, length) = part(1)
        val head = table.u16(start)
        val count = table.u16(start + 2)
        val baseSize = table.u16(start + 4)
        var i = start + 2 + head
        (0 until count).map {
            val size = table.u16(i)
            val at = i + 2
            i = at + size
            if (size == 0 || i > start + length) return@map null
            val kind = table.u16(at + 2) and 15
            var u = at + baseSize
            u += 2 + 2 * table.u16(u) + 2
            fun next(): IntRange {
                val n = table.u16(u)
                return (u + 2 until u + 2 + n).also { u += 2 + n + (n and 1) }
            }
            when (kind) {
                // A paragraph style's own number stands before its changes.
                1 -> { val p = next(); Style(true, table.u16(at + 2) ushr 4, p.first + 2..p.last, next()) }
                2 -> Style(false, table.u16(at + 2) ushr 4, IntRange.EMPTY, next())
                else -> null
            }
        }
    }

    /** The styles [n] is based on, the outermost first, and itself. */
    private fun family(n: Int): List<Style> = generateSequence(n) { styles.getOrNull(it)?.base }.take(12).takeWhile { it != 0xFFF }.mapNotNull(styles::getOrNull).toList().asReversed()

    private fun inherit(n: Int, start: Letters): Letters = family(n).fold(start) { l, s -> change(l, table, s.letters.first, s.letters.count(), l).look }

    private val paraStyles = HashMap<Int, Pair<Para, Letters>>()
    private fun style(n: Int): Pair<Para, Letters> = paraStyles.getOrPut(n) {
        val para = family(n).fold(Para()) { p, s -> change(p, table, s.para.first, s.para.count()) }
        // Styles 1 to 9 are always Heading 1 to 9.
        para.copy(look = para.look.copy(heading = if (n in 1..6) n else 0)) to inherit(n, Letters(font = usualFont, size = 10.0))
    }

    private class Level(val start: Int, val kind: Int, val text: String, val para: IntRange, val font: String?, val then: Label.Then, val end: Int)

    /** The description of a list's level at [i]. */
    private fun level(i: Int): Level {
        val letters = table.u8(i + 24)
        val para = table.u8(i + 25)
        val at = i + 28
        val text = at + para + letters
        val n = table.u16(text)
        var font: String? = null
        changes(table, at + para, letters) { op, v, _ -> if (op == 0x4A4F) font = fonts.getOrNull(table.u16(v)) }
        val then = when (table.u8(i + 15)) { 1 -> Label.Then.SPACE; 2 -> Label.Then.NOTHING; else -> Label.Then.TAB }
        return Level(table.i32(i), table.u8(i + 4), table.utf16(text + 2, n), at until at + para, font, then, text + 2 + 2 * n)
    }

    private val lists: Map<Int, List<Level>> = run {
        val (start, length) = part(73)
        if (length < 2) return@run emptyMap()
        val count = table.u16(start)
        var i = start + length
        (0 until count).associate { k ->
            val list = start + 2 + 28 * k
            table.i32(list) to (0 until if (table.u8(list + 26) and 1 != 0) 1 else 9).map { level(i).also { i = it.end } }
        }
    }

    /** A list as paragraphs use it: [id] says which one it is, [levels] with this use's own changes, [restarts] where its levels begin anew. */
    private class Use(val id: Int, val levels: List<Level>, val restarts: Map<Int, Int>)

    private val uses: List<Use> = part(74).let { (start, length) ->
        if (length < 4) return@let emptyList()
        val count = table.i32(start).coerceIn(0, length / 16)
        // What each use changes stands after all of them.
        var i = start + 4 + 16 * count
        (0 until count).map { k ->
            val at = start + 4 + 16 * k
            val id = table.i32(at)
            val levels = lists[id].orEmpty().toMutableList()
            val restarts = HashMap<Int, Int>()
            i += 4
            repeat(table.u8(at + 12).coerceAtMost(9)) {
                val from = table.i32(i)
                val bits = table.i32(i + 4)
                val n = (bits and 15).coerceAtMost(8)
                i += 8
                if (bits and 0x20 != 0) level(i).let { own -> i = own.end; if (n < levels.size) levels[n] = own; if (bits and 0x10 != 0) restarts[n] = own.start }
                else if (bits and 0x10 != 0) restarts[n] = from
            }
            Use(id, levels, restarts)
        }
    }

    private fun numbered(use: Int): List<Level>? = uses.getOrNull(use - 1)?.levels?.ifEmpty { null }

    private val counters = HashMap<Int, IntArray>()
    private val begun = HashSet<Int>()

    /** The number or bullet of the next paragraph that uses list [use] at [level]. */
    private fun label(use: Int, level: Int): Label? {
        val u = uses.getOrNull(use - 1) ?: return null
        val levels = u.levels.ifEmpty { return null }
        val own = levels.getOrNull(level) ?: levels.first()
        val at = counters.getOrPut(u.id) { IntArray(9) { levels.getOrNull(it)?.start?.minus(1) ?: 0 } }
        if (begun.add(use)) u.restarts.forEach { (n, from) -> at[n] = from - 1 }
        at[level]++
        for (k in level + 1..8) at[k] = (u.restarts[k] ?: levels.getOrNull(k)?.start ?: 1) - 1
        val text = when (own.kind) {
            23 -> WordSymbols.bullet(own.font, own.text).ifEmpty { "•" }
            255 -> return null
            else -> own.text.map { c -> if (c.code < 9) levels.getOrNull(c.code)?.let { number(maxOf(at[c.code], u.restarts[c.code] ?: it.start), it.kind) }.orEmpty() else c.toString() }.joinToString("")
        }
        return if (text.isEmpty()) null else Label(text, own.then)
    }

    private fun number(n: Int, kind: Int): String {
        fun letters() = if (n < 1) "" else ('a' + (n - 1) % 26).toString().repeat(((n - 1) / 26 + 1).coerceAtMost(5))
        return when (kind) { 1 -> roman(n); 2 -> roman(n).lowercase(); 3 -> letters().uppercase(); 4 -> letters(); 5 -> "$n" + when { n % 100 in 11..13 -> "th"; n % 10 == 1 -> "st"; n % 10 == 2 -> "nd"; n % 10 == 3 -> "rd"; else -> "th" }; 22 -> n.toString().padStart(2, '0'); else -> n.toString() }
    }

    // ---- which properties stand where ----

    /** Places in the file with their properties: from, to, and where the list of changes is. */
    private class Runs(val from: IntArray, val to: IntArray, val at: IntArray, val length: IntArray) {
        fun find(place: Int): Int {
            var lo = 0
            var hi = from.size - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                if (place < from[mid]) hi = mid - 1 else if (place >= to[mid]) lo = mid + 1 else return mid
            }
            return -1
        }
    }

    private fun runs(n: Int, paragraphs: Boolean): Runs {
        val (start, length) = part(n)
        val pages = (length - 4) / 8
        val all = ArrayList<IntArray>()
        for (k in 0 until pages.coerceAtLeast(0)) {
            val page = (table.i32(start + 4 * (pages + 1) + 4 * k) and 0x3FFFFF) * 512
            if (page + 512 > main.size) continue
            val count = main.u8(page + 511)
            for (r in 0 until count) {
                val offset = main.u8(page + 4 * (count + 1) + r * if (paragraphs) 13 else 1) * 2
                val at = page + offset
                val (from, size) = when {
                    offset == 0 -> at to 0
                    !paragraphs -> at + 1 to main.u8(at)
                    main.u8(at) == 0 -> at + 2 to 2 * main.u8(at + 1)
                    else -> at + 1 to 2 * main.u8(at) - 1
                }
                all += intArrayOf(main.i32(page + 4 * r), main.i32(page + 4 * r + 4), from, size)
            }
        }
        all.sortBy { it[0] }
        return Runs(IntArray(all.size) { all[it][0] }, IntArray(all.size) { all[it][1] }, IntArray(all.size) { all[it][2] }, IntArray(all.size) { all[it][3] })
    }

    // ---- the document ----

    private class Section(val end: Int, val at: Int)

    private val sections: List<Section> = part(6).let { (start, length) ->
        val n = (length - 4) / 16
        (0 until n.coerceIn(0, 100_000)).map { Section(table.i32(start + 4 * (it + 1)), table.i32(start + 4 * (n + 1) + 12 * it + 2)) }
    }

    private val page: PageSetup by lazy {
        var p = fallback
        change(sections.firstOrNull()) { op, v ->
            val pt = main.s16(v) / 20.0
            when (op) {
                0xB01F -> p = p.copy(widthPt = pt)
                0xB020 -> p = p.copy(heightPt = pt)
                0xB021 -> p = p.copy(left = pt)
                0xB022 -> p = p.copy(right = pt)
                0x9023 -> p = p.copy(top = kotlin.math.abs(pt))
                0x9024 -> p = p.copy(bottom = kotlin.math.abs(pt))
                0xB017 -> p = p.copy(header = pt)
                0xB018 -> p = p.copy(footer = pt)
            }
        }
        val sound = p.widthPt in 144.0..3456.0 && p.heightPt in 144.0..3456.0 && p.left >= 0 && p.right >= 0 && p.textWidth > 72 && p.top + p.bottom < p.heightPt - 72
        if (sound) p.copy(header = p.header.coerceIn(0.0, p.heightPt / 4), footer = p.footer.coerceIn(0.0, p.heightPt / 4)) else fallback
    }

    private inline fun change(s: Section?, use: (op: Int, at: Int) -> Unit) {
        if (s != null && s.at > 0) changes(main, s.at + 2, main.u16(s.at)) { op, v, _ -> use(op, v) }
    }

    /** Begins section [n] of the text: under what there is or on a new page, in one or more columns. */
    private fun begin(out: FlowHtml, n: Int) {
        var kind = 2
        var columns = 1
        var gap = 36.0
        var line = false
        change(sections.getOrNull(n)) { op, v ->
            when (op) {
                0x3009 -> kind = main.u8(v)
                0x500B -> columns = (main.u16(v) + 1).coerceIn(1, 12)
                0x900C -> gap = (main.u16(v) / 20.0).coerceIn(0.0, 200.0)
                0x3019 -> line = main.u8(v) == 1
            }
        }
        out.section(columns, gap, line, if (n == 0 || kind == 0) null else if (kind == 1) "column" else "page")
    }

    private val paragraphs = runs(13, paragraphs = true)
    private val inks = runs(12, paragraphs = false)
    private val drawings by lazy { DocDrawings(main, table, part(50)) }

    /** Bookmarks, by the number of the letter they stand at. */
    private val anchors: List<Pair<Int, String>> = run {
        val (names, length) = part(21)
        if (length < 6 || table.u16(names) != 0xFFFF) return@run emptyList()
        var i = names + 6
        val starts = part(22).first
        (0 until table.u16(names + 2)).mapNotNull { k ->
            if (i >= names + length) return@mapNotNull null
            val name = table.utf16(i + 2, table.u16(i))
            i += 2 + 2 * table.u16(i)
            table.i32(starts + 4 * k) to name
        }.filter { it.second != "_GoBack" }.sortedBy { it.first }
    }

    /** A footnote or an endnote: the letter its sign stands at, whether that is a number, and where its text is. */
    private class NoteAt(val sign: Int, val counted: Boolean, val atEnd: Boolean, val from: Int, val to: Int)

    /** The parts of the text follow each other: the main one, footnotes, headers, macros, comments, endnotes. */
    private val signs: Map<Int, NoteAt> = listOf(Triple(2, 3, 1), Triple(46, 47, 5)).flatMap { (at, texts, before) ->
        val (start, length) = part(at)
        val (text, size) = part(texts)
        val zero = (0 until before).sumOf { main.i32(0x4C + 4 * it) }
        val n = (length - 4) / 6
        (0 until n.coerceIn(0, 100_000)).mapNotNull { k ->
            if (4 * (k + 2) > size) return@mapNotNull null
            NoteAt(table.i32(start + 4 * k), table.u16(start + 4 * (n + 1) + 2 * k) != 0, at == 46, zero + table.i32(text + 4 * k), zero + table.i32(text + 4 * k + 4))
        }
    }.associateBy { it.sign }

    /** Signs that aren't numbers but letters of the text. */
    private val ownSigns = signs.values.filter { !it.counted }.map { it.sign }.toSet()

    /** Notes whose signs were met, and what their text goes to. */
    private val met = ArrayDeque<Pair<NoteAt, Flow>>()

    fun read(): WordHtml {
        val out = FlowHtml { page.textWidth }
        begin(out, 0)
        story(out, 0, main.i32(0x4C), part(40), 0)
        while (met.isNotEmpty()) met.removeFirst().let { (n, to) -> story(to, n.from, n.to, 0 to 0, 0) }
        return out.document(page, notes.toList(), margins(), (table.u16(part(31).first + 10) / 20.0).takeIf { part(31).second > 12 && it in 2.0..400.0 } ?: 36.0)
    }

    /**
     * Headers and footers. They stand one after the other in a part of their own: six that
     * belong to footnotes, then for each section those of even, odd and first pages. A section
     * without some has those of the one before.
     */
    private fun margins(): PageMargins {
        val (start, length) = part(11)
        val from = main.i32(0x4C) + main.i32(0x50)
        val count = length / 4 - 1
        fun story(k: Int): MarginText? {
            if (k >= count) return null
            val begin = table.i32(start + 4 * k)
            val end = table.i32(start + 4 * k + 4) - 1 // the last sign only ends it
            if (begin < 0 || end <= begin) return null
            return MarginText { page.textWidth }.also { story(it, from + begin, from + end, part(41), from) }.takeUnless { it.isEmpty }
        }
        fun one(section: Int): List<MarginText?> = (0 until 6).map { story(6 + 6 * section + it) }
        val all = (0 until sections.size.coerceIn(1, 50)).asSequence().map(::one)
        val some = all.firstOrNull { s -> s.any { it != null } } ?: return PageMargins(pageNumbers)
        var titlePage = false
        change(sections.firstOrNull()) { op, v -> if (op == 0x300A) titlePage = main.u8(v) == 1 }
        val facing = table.u8(part(31).first) and 1 == 1
        return PageMargins(pageNumbers, some[1], some[3], (some[4] to some[5]).takeIf { titlePage }, (some[0] to some[2]).takeIf { facing })
    }

    /** A stretch of text in the file: [cp] is the number of its first letter. */
    private class Stretch(val from: Int, val to: Int, val narrow: Boolean, val cp: Int) {
        val last get() = cp + (to - from) / if (narrow) 1 else 2
    }

    /** Writes the text from letter [start] to [end]. [places] leads to its drawings, whose places count from [zero]. */
    private fun story(out: Flow, start: Int, end: Int, places: Pair<Int, Int>, zero: Int) {
        // The paragraph's properties are known at its end only, so its text waits here.
        val waiting = ArrayList<Stretch>()
        val fields = ArrayDeque<Field>()
        var newPage = false
        var section = 0
        fun finish(mark: Char, place: Int) {
            going()
            val run = paragraphs.find(place)
            val at = if (run >= 0) paragraphs.at[run] else 0
            val size = if (run >= 0) paragraphs.length[run] else 0
            val number = if (size >= 2) main.u16(at) else 0
            val (base, letters) = style(number)
            val direct = change(base, main, at + 2, size - 2)
            val level = numbered(direct.list)?.let { it.getOrNull(direct.level) ?: it.firstOrNull() }
            // A list's indents stand between the style's and the paragraph's own.
            val p = if (level == null) direct else change(change(base, table, level.para.first, level.para.count()), main, at + 2, size - 2)
            if (waiting.isNotEmpty() && anchors.isNotEmpty()) {
                val first = waiting.first().cp
                var k = anchors.binarySearch { if (it.first < first) -1 else 1 }.inv()
                while (k < anchors.size && anchors[k].first <= waiting.last().last) out.anchor(anchors[k++].second)
            }
            for (s in waiting) write(out, s, letters, fields, places, zero)
            waiting.clear()
            val depth = if (p.depth > 0) p.depth else if (p.inTable) 1 else 0
            if (mark == '\u0007' && p.rowEnd) return out.endRow(p.cells, p.row, 1)
            if (mark == '\r' && p.innerRowEnd && depth > 1) return out.endRow(p.cells, p.row, depth)
            val label = if (level != null && (out.hasText || mark != '\u0007')) label(direct.list, direct.level) else null
            val look = p.look.copy(newPage = p.look.newPage || newPage, style = number, tabs = p.look.tabs.sortedBy { it.at })
            newPage = false
            when {
                mark == '\u0007' -> out.endCell(look, letters.size, 1, label)
                p.innerCell && depth > 1 -> out.endCell(look, letters.size, depth, label)
                else -> out.endParagraph(look, letters.size, depth, label)
            }
        }
        for (piece in pieces) {
            if (piece.from >= end) break
            if (piece.to <= start) continue
            val step = if (piece.narrow) 1 else 2
            val first = maxOf(piece.from, start)
            var from = first
            for (cp in first until minOf(piece.to, end)) {
                val at = piece.place(cp)
                if (at + step > main.size) break
                val c = letter(piece, cp)
                if (c != '\r' && c != '\u0007' && c != '\u000C') continue
                if (cp > from) waiting += Stretch(piece.place(from), at, piece.narrow, from)
                from = cp + 1
                if (c == '\u000C') {
                    val ends = out is FlowHtml && sections.getOrNull(section)?.end == cp + 1
                    // The sign that ends a section is also that of its last paragraph, which may hold nothing.
                    if (waiting.isNotEmpty() || out.hasText) finish('\r', at) else waiting.clear()
                    if (ends) begin(out as FlowHtml, ++section) else newPage = true
                } else finish(c, at)
            }
            val last = minOf(piece.to, end)
            if (last > from) waiting += Stretch(piece.place(from), minOf(piece.place(last), main.size), piece.narrow, from)
        }
        if (waiting.isNotEmpty()) finish('\r', waiting.last().to - 1)
    }

    /** [counts]: a page number that is counted anew; false for this page's, true for how many there are. */
    private class Field(val code: StringBuilder = StringBuilder(), var shown: Boolean = false, var link: String? = null, var counts: Boolean? = null, var written: Boolean = false)

    /** Writes a stretch of text, letters of the same look at once. */
    private fun write(out: Flow, s: Stretch, base: Letters, fields: ArrayDeque<Field>, places: Pair<Int, Int>, zero: Int) {
        val step = if (s.narrow) 1 else 2
        var at = s.from
        while (at < s.to) {
            val run = inks.find(at)
            val end = if (run >= 0) minOf(inks.to[run], s.to) else s.to
            val ink = if (run >= 0) change(base, main, inks.at[run], inks.length[run], base) else Ink(base)
            val text = StringBuilder()
            fun flush() {
                val link = fields.lastOrNull { it.link != null }?.link
                if (text.isNotEmpty()) out.text(text.toString(), if (link != null) ink.look.copy(link = link) else ink.look)
                text.clear()
            }
            while (at < end) {
                val c = if (s.narrow) main.u8(at).let { if (it in 0x80..0x9F) WINDOWS[it - 0x80] else it.toChar() } else main.u16(at).toChar()
                val cp = s.cp + (at - s.from) / step
                at += step
                if (ink.deleted) continue
                val field = fields.lastOrNull()
                when {
                    c == '\u0013' -> { flush(); fields += Field() }
                    c == '\u0014' -> {
                        flush()
                        field?.let {
                            it.shown = true
                            it.link = WordFields.link(it.code)
                            it.counts = PageMargins.counts(it.code.toString())?.takeIf { all -> out.pageNumber(all, ink.look) }
                        }
                    }
                    c == '\u0015' -> {
                        flush()
                        fields.removeLastOrNull()?.let { if (!it.shown && !it.written) without(it, out, ink.look) }
                    }
                    c == '\u0001' && ink.data -> { flush(); field?.written = true; ink.picture?.let(::formField)?.let { out.text(it, ink.look) } }
                    field != null && !field.shown -> field.code.append(c)
                    // The number the file has stored for it.
                    fields.any { it.counts != null } -> {}
                    c == '\u0001' -> { flush(); if (!ink.look.hidden) ink.picture?.let { picture(out, it) } }
                    c == '\u0008' -> if (ink.special) { flush(); drawing(out, cp - zero, places) }
                    // The number of a note: in the text, where it leads to the note, or in the note itself.
                    c == '\u0002' -> if (ink.special) { flush(); signs[cp]?.let { note(it, out, ink.look) } ?: out.noteNumber(ink.look) }
                    c == '(' && ink.special && ink.symbol != null -> { flush(); out.text(ink.symbol, ink.look) }
                    c == '\u000B' -> text.append('\n')
                    c == '\u001E' -> text.append('\u2011')
                    c == '\u001F' -> text.append('\u00AD')
                    c >= ' ' || c == '\t' -> {
                        text.append(c)
                        if (ownSigns.isNotEmpty() && cp in ownSigns) { flush(); signs[cp]?.let { note(it, out, ink.look) } }
                    }
                }
            }
            flush()
        }
    }

    private fun note(n: NoteAt, out: Flow, look: Letters) {
        out.note(n.atEnd, n.counted, look)?.let { met += n to it }
    }

    /** A field that ends without a result. */
    private fun without(field: Field, out: Flow, look: Letters) {
        if (PageMargins.counts(field.code.toString())?.let { out.pageNumber(it, look) } == true) return
        val text = WordFields.text(field.code)
        if (text != null) out.text(text, look) else if (!WordFields.isSilent(field.code)) notes += WordFields.LEFT_OUT
    }

    /** What a form's check box or drop-down list shows, from its data in the Data stream; null for a text field. */
    private fun formField(at: Int): String? {
        val d = data ?: return null
        val end = minOf(at.toLong() + maxOf(d.i32(at), 0), d.size.toLong()).toInt()
        var i = at + d.u16(at + 4)
        if (d.i32(i) != -1) return null
        val bits = d.u16(i + 4)
        val kind = bits and 3
        val chosen = bits ushr 2 and 31
        i += 10
        fun skip() { i += 2 + 2 * d.u16(i) + 2 }
        skip() // its name
        if (kind != 1 && kind != 2) return null
        val usual = d.u16(i)
        i += 2
        val value = if (chosen == 25) usual else chosen
        if (kind == 1) return if (value != 0) WordFields.TICKED else WordFields.EMPTY
        repeat(5) { skip() } // format, help, macros
        if (d.u16(i) != 0xFFFF) return null
        val count = d.u16(i + 2)
        i += 6
        repeat(count) { n ->
            if (i >= end) return null
            val length = d.u16(i)
            if (n == value) return d.utf16(i + 2, length)
            i += 2 + 2 * length
        }
        return null
    }

    private fun drawing(out: Flow, cp: Int, places: Pair<Int, Int>) {
        val d = drawings.at(cp, places, page.textWidth)
        if (d == null || d.pictures.isEmpty()) {
            notes += if (d?.unknown == true) OLD_PICTURES else "Drawings and text boxes are left out."
            return
        }
        // Several in a group share its place.
        val n = d.pictures.size
        for (p in d.pictures) if (!out.picture(p.data, d.width / n, if (n == 1) d.height else 0.0, d.side, p.crop)) notes += OLD_PICTURES
    }

    /** A picture from the Data stream: a head with its size, then drawing records with a PNG or JPEG in them. */
    private fun picture(out: Flow, at: Int) {
        val d = data ?: return
        val end = minOf(at.toLong() + maxOf(d.i32(at), 0), d.size.toLong()).toInt()
        var from = at + d.u16(at + 4)
        // A linked picture's name stands before it.
        if (d.u16(at + 6) == 0x66) from += 1 + d.u8(from)
        val image = DocDrawings.inText(d, from, end)
        val crop = image?.crop
        fun size(goal: Int, scale: Int, seen: Double?) = d.u16(at + goal) / 20.0 * (seen ?: 1.0) * (d.u16(at + scale).takeIf { it > 0 } ?: 1000) / 1000
        if (image == null || !out.picture(image.data, size(0x1C, 0x20, crop?.across), size(0x1E, 0x22, crop?.down), crop = crop)) notes += OLD_PICTURES
    }

    companion object {
        /** Windows' letters 0x80 to 0x9F, which aren't Unicode's. */
        private val WINDOWS = String(ByteArray(32) { (0x80 + it).toByte() }, charset("windows-1252"))
        private const val OLD_PICTURES = "Pictures in old Windows formats are left out."
        private const val TOO_OLD = "This is a very old Word file (from before Word 97), which can't be read here. Open it in Word or LibreOffice and save it as .docx."
        private val INKS = listOf(null, "#000000", "#0000FF", "#00FFFF", "#00FF00", "#FF00FF", "#FF0000", "#FFFF00", "#FFFFFF", "#000080", "#008080", "#008000", "#800080", "#800000", "#808000", "#808080", "#C0C0C0")
        private val SIDES = listOf("top", "left", "bottom", "right", "between")
        private val TABLE_SIDES = listOf("top", "left", "bottom", "right", "insideH", "insideV")
        /** Patterns of dots, in percent. */
        private val DOTS = listOf(5.0, 10.0, 20.0, 25.0, 30.0, 40.0, 50.0, 60.0, 70.0, 75.0, 80.0, 90.0)
        private val FINE_DOTS = listOf(
            2.5, 7.5, 12.5, 15.0, 17.5, 22.5, 27.5, 32.5, 35.0, 37.5, 42.5, 45.0, 47.5, 52.5, 55.0, 57.5, 62.5, 65.0, 67.5, 72.5, 77.5, 82.5, 85.0, 87.5, 92.5, 95.0, 97.5, 97.0
        )
        private val ROMAN = listOf(1000 to "M", 900 to "CM", 500 to "D", 400 to "CD", 100 to "C", 90 to "XC", 50 to "L", 40 to "XL", 10 to "X", 9 to "IX", 5 to "V", 4 to "IV", 1 to "I")

        fun roman(n: Int): String {
            var left = n.coerceIn(0, 3999)
            return ROMAN.joinToString("") { (v, s) -> s.repeat(left / v).also { left %= v } }
        }
    }
}
