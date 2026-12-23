package app.printjet.office

import app.printjet.word.Border
import app.printjet.word.Crop
import app.printjet.word.PageSetup
import app.printjet.word.Slice
import app.printjet.word.WordException
import app.printjet.word.WordHtml
import app.printjet.word.shaded
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.Charset

/**
 * Rich Text Format, by Microsoft's description of version 1.9: text with fonts, sizes and
 * colours, lists as they are numbered in the file, lines and colours around the text, tables,
 * links, PNG or JPEG pictures, footnotes and endnotes, headers and footers. Drawings are left
 * out. [pageNumbers] asks for "Page 1 of 3" when it has no numbers of its own; [going] throws
 * when the work was cancelled.
 */
internal class RtfReader(file: File, private val fallback: PageSetup, private val pageNumbers: Boolean = false, private val going: () -> Unit = {}) {

    private val data: ByteArray
    private var at = 0

    init {
        if (file.length() > MAX) throw WordException("This file is too big to open here (over ${MAX / 1024 / 1024} MB).")
        data = file.readBytes()
    }

    /** What braces keep apart: what is changed within them ends with them. */
    private data class State(
        val look: Letters = Letters(), val para: Paragraph = Paragraph(), /** The colour behind the paragraph. */ val shade: Shade = Shade(),
        /** How many tables it stands in. */ val depth: Int = 0, val charset: Charset? = null,
        /** How many letters stand in for one Unicode letter, for old programs. */
        val spare: Int = 1, val into: Into = Into.TEXT
    )

    private enum class Into { TEXT, NOWHERE, FONTS, COLORS, PICTURE, FIELD, FORM, ENTRY, BOOKMARK }

    /** A pattern by the numbers of its two colours and how much of it the first one takes, in 10000ths. */
    private data class Shade(val fore: Int = 0, val back: Int = 0, val share: Int = 0)
    private fun Shade.color(): String? = shaded(colors.getOrNull(fore), colors.getOrNull(back), share / 10000.0)

    private class Font(val name: StringBuilder = StringBuilder(), var charset: Charset? = null)
    private class Picture(val bytes: ByteArrayOutputStream = ByteArrayOutputStream(), var known: Boolean = false) {
        /** The first of two hexadecimal digits, -1 when none waits. */
        var half = -1
        var width = 0.0
        var height = 0.0
        var scaleX = 100
        var scaleY = 100
        /** What is cut off: left, top, right, bottom, in points. */
        val cut = DoubleArray(4)
    }

    /** The document's text; [out] is that or the header or note being read. */
    private val body = FlowHtml { page.textWidth }
    private var out: Flow = body
    private val notes = LinkedHashSet<String>()
    private var state = State()
    private val stack = ArrayDeque<State>()
    private val fonts = HashMap<Int, Font>()
    private var font: Font? = null
    private var firstFont = 0
    private val colors = ArrayList<String?>()
    private var red: Int? = null
    private var green = 0
    private var blue = 0
    private var usual: Charset = charset("windows-1252")
    private var page = fallback
    private var landscape = false
    private var newPage = false

    /** How the section that begins with the next text stands. */
    private data class Section(val columns: Int = 1, val gap: Double = 36.0, val line: Boolean = false, val breakBefore: String? = "page")
    private var section = Section()
    private var beginning = true
    private var isFirst = true

    // Headers and footers by their names in the file; how deep in braces the one or the note being read stands
    private val margins = HashMap<String, MarginText>()
    private var asideDepth = -1
    /** The sign of the note that comes next is its number. */
    private var counted = false
    private val bookmark = StringBuilder()
    private var titlePage = false
    private var facing = false
    private var usualTab = 36.0
    private var stop = TabStop(0.0)

    // Letters waiting to be written in one go, and their bytes in the file's encoding
    private val text = StringBuilder()
    private val raw = ByteArrayOutputStream()
    private var skip = 0

    /** A field that is open, and how deep in braces it stands. [done]: what it shows is written, and its stored result isn't needed. */
    private class Field(val depth: Int) {
        val code = StringBuilder()
        var link: String? = null
        var done = false
        var hasResult = false
        // A form's check box (1) or drop-down list (2)
        var form = 0
        var chosen = 25
        var usual = 0
        val entries = ArrayList<StringBuilder>()
    }
    private val fields = ArrayDeque<Field>()
    private var picture = Picture()

    // The table row being described
    private var left = 0.0
    private val cells = ArrayList<RowCell>()
    private var goesOn = false
    private var fill = Shade()
    private var cellLines = emptyMap<String, Border>()
    private var row = RowLook()
    /** The outer row's cells and look while those of a row in it are described. */
    private var outer: Pair<List<RowCell>, RowLook>? = null

    /** The lines being described: whose they are, and on which sides. */
    private enum class Owner { NOBODY, PARAGRAPH, CELL, ROW }
    private var owner = Owner.NOBODY
    private var sides = emptyList<String>()

    private fun decode() {
        if (raw.size() == 0) return
        val bytes = raw.toByteArray()
        // Some programs name an East Asian font and write Western letters in it.
        text.append(String(bytes, state.charset ?: fonts[firstFont]?.charset ?: usual).let { if ('\uFFFD' in it) String(bytes, usual) else it })
        raw.reset()
    }

    private fun flush() {
        decode()
        if (text.isEmpty()) return
        when (state.into) {
            Into.TEXT -> { begin(); out.text(text.toString(), look()) }
            Into.FONTS -> font?.name?.append(text)
            Into.FIELD -> fields.lastOrNull()?.code?.append(text)
            Into.ENTRY -> fields.lastOrNull()?.entries?.lastOrNull()?.append(text)
            Into.BOOKMARK -> bookmark.append(text)
            else -> {}
        }
        text.clear()
    }

    /** The letters' look now; text that names no font has the document's. */
    private fun look(): Letters = state.look.let { it.copy(font = it.font ?: fontName(firstFont), link = fields.lastOrNull { f -> f.link != null }?.link) }

    /** Begins the section that was described, now that something stands in it. */
    private fun begin() {
        if (out !== body || !beginning) return
        beginning = false
        body.section(section.columns, section.gap, section.line, if (isFirst) null else section.breakBefore)
        isFirst = false
    }

    private fun put(s: String) {
        if (skip > 0) { skip--; return }
        decode()
        text.append(s)
    }

    private fun put(b: Int) {
        if (skip > 0) { skip--; return }
        raw.write(b)
    }

    fun read(): WordHtml {
        while (at < data.size) {
            when (val c = data[at++].toInt() and 0xFF) {
                '{'.code -> {
                    flush()
                    if (stack.size > MAX_DEPTH) OleFile.damaged()
                    going()
                    stack += state
                    skip = 0
                }
                '}'.code -> {
                    flush()
                    if (state.into == Into.PICTURE && stack.lastOrNull()?.into != Into.PICTURE) endPicture()
                    val ended = state
                    val before = ended.into
                    state = stack.removeLastOrNull() ?: break
                    if (before == Into.FIELD && state.into != Into.FIELD) fields.lastOrNull()?.let(::endCode)
                    if (before == Into.BOOKMARK && state.into != Into.BOOKMARK) {
                        out.anchor(bookmark.toString())
                        bookmark.clear()
                    }
                    // A field's own braces end: so does its link.
                    if (fields.isNotEmpty() && fields.last().depth > stack.size) endField(fields.removeLast())
                    if (asideDepth > stack.size) endAside(ended)
                    skip = 0
                }
                '\\'.code -> control()
                '\r'.code, '\n'.code -> {}
                else -> when (state.into) {
                    Into.PICTURE -> Character.digit(c, 16).let { d ->
                        if (d >= 0) picture.run { if (half < 0) half = d else { bytes.write(half * 16 + d); half = -1 } }
                    }
                    Into.COLORS -> if (c == ';'.code) {
                        colors += red?.let { r -> "#" + listOf(r, green, blue).joinToString("") { it.coerceIn(0, 255).toString(16).padStart(2, '0') } }
                        red = null
                        green = 0
                        blue = 0
                    }
                    Into.NOWHERE, Into.FORM -> {}
                    Into.FONTS -> if (c != ';'.code) put(c)
                    else -> put(c)
                }
            }
        }
        flush()
        val p = if (landscape && page.widthPt < page.heightPt) page.copy(widthPt = page.heightPt, heightPt = page.widthPt) else page
        val sound = p.widthPt in 144.0..3456.0 && p.heightPt in 144.0..3456.0 && p.textWidth > 72 && p.top + p.bottom < p.heightPt - 72 && p.left >= 0 && p.right >= 0
        val even = if (facing) margins["headerl"] to margins["footerl"] else null
        return body.document(
            if (sound) p else fallback, notes.toList(),
            PageMargins(
                pageNumbers, margins["header"] ?: margins["headerr"], margins["footer"] ?: margins["footerr"],
                if (titlePage) margins["headerf"] to margins["footerf"] else null, even
            ), usualTab
        )
    }

    /** The code of a field is known: a link, a number that is counted anew, or a part of a form. */
    private fun endCode(f: Field) {
        f.link = WordFields.link(f.code)
        val counts = PageMargins.counts(f.code.toString())
        begin()
        if (counts != null && out.pageNumber(counts, look())) f.done = true
        else if (f.form == 1 || f.form == 2) {
            val value = if (f.chosen == 25) f.usual else f.chosen
            val shown = if (f.form == 1) (if (value != 0) WordFields.TICKED else WordFields.EMPTY) else f.entries.getOrNull(value)?.toString().orEmpty()
            out.text(shown, look())
            f.done = true
        } else if (WordFields.isForm(f.code)) { notes += WordFields.LEFT_OUT; f.done = true }
    }

    private fun endField(f: Field) {
        if (f.done || f.hasResult || state.into != Into.TEXT) return
        val text = WordFields.text(f.code)
        if (text != null) out.text(text, look()) else if (!WordFields.isSilent(f.code)) notes += WordFields.LEFT_OUT
    }

    /** The end of a header or a note; its last paragraph may have no sign of its own. */
    private fun endAside(last: State) {
        if (out.hasText) out.endParagraph(last.para.copy(back = last.shade.color()), last.look.size)
        out = body
        asideDepth = -1
    }

    /** What follows, up to the end of the braces, goes [to] a header or a note. */
    private fun aside(to: Flow) {
        out = to
        asideDepth = stack.size
        state = State(charset = state.charset, spare = state.spare)
    }

    /** A footnote or an endnote; in a header there is no place for one. */
    private fun note() {
        if (out !== body || state.into != Into.TEXT) return into(Into.NOWHERE)
        flush()
        begin()
        val atEnd = Regex("\\s*\\\\ftnalt\\b").matchesAt(String(data, at, minOf(24, data.size - at), Charsets.ISO_8859_1), 0)
        body.note(atEnd, counted, look())?.let(::aside)
        counted = false
    }

    /** A header or footer; that of a later section is only taken when no earlier one has any. */
    private fun margin(name: String) {
        if (name in margins && margins[name]?.isEmpty == false || out !== body || state.into != Into.TEXT) return into(Into.NOWHERE)
        flush()
        // What stands in the text's line stays there.
        aside(MarginText { page.textWidth }.also { margins[name] = it })
    }

    private fun control() {
        if (at >= data.size) return
        val c = data[at].toInt().toChar()
        if (!c.isLetter()) {
            at++
            when (c) {
                '\'' -> {
                    val b = String(data, at, minOf(2, data.size - at), Charsets.ISO_8859_1).toIntOrNull(16)
                    at = minOf(at + 2, data.size)
                    if (b != null) put(b)
                }
                '\\', '{', '}' -> put(c.code)
                '~' -> put("\u00A0")
                '_' -> put("\u2011")
                '-' -> put("\u00AD")
                '*' -> {
                    // What comes is new since the first version of the format: only known groups are read.
                    val next = String(data, at, minOf(24, data.size - at), Charsets.ISO_8859_1)
                    if (Regex("\\s*\\\\(shppict|fldinst|cs\\d|formfield|ffl\\b|nesttableprops|bkmkstart|footnote)").matchesAt(next, 0).not()) state = state.copy(into = Into.NOWHERE)
                }
                '\r', '\n' -> paragraph()
            }
            return
        }
        val start = at
        while (at < data.size && data[at].toInt().toChar().let { it in 'a'..'z' || it in 'A'..'Z' }) at++
        val word = String(data, start, at - start, Charsets.ISO_8859_1)
        val from = at
        if (at < data.size && data[at] == '-'.code.toByte()) at++
        while (at < data.size && data[at] in '0'.code.toByte()..'9'.code.toByte()) at++
        val value = String(data, from, at - from, Charsets.ISO_8859_1).toIntOrNull()
        if (at < data.size && data[at] == ' '.code.toByte()) at++
        if (word == "bin") {
            val n = (value ?: 0).coerceIn(0, data.size - at)
            if (state.into == Into.PICTURE) picture.bytes.write(data, at, n)
            at += n
            return
        }
        if (state.into != Into.NOWHERE) word(word, value)
    }

    private fun look(change: Letters.() -> Letters) {
        flush()
        state = state.copy(look = state.look.change())
    }

    private fun para(change: Paragraph.() -> Paragraph) {
        state = state.copy(para = state.para.change())
    }

    private fun into(to: Into) {
        flush()
        state = state.copy(into = to)
    }

    private fun lines(of: Owner, vararg on: String) {
        owner = of
        sides = on.toList()
    }

    /** Describes the lines named last. */
    private fun line(change: Border.() -> Border) {
        fun Map<String, Border>.changed() = this + sides.associateWith { (this[it] ?: Border("none", 0.5, null)).change() }
        when (owner) {
            Owner.PARAGRAPH -> para { copy(lines = lines.changed()) }
            Owner.CELL -> cellLines = cellLines.changed()
            Owner.ROW -> row = row.copy(lines = row.lines.changed())
            Owner.NOBODY -> {}
        }
    }

    private fun word(word: String, value: Int?) {
        val on = value != 0
        val pt = (value ?: 0) / 20.0
        when (word) {
            // Groups that aren't text on the page
            "fonttbl" -> into(Into.FONTS)
            "colortbl" -> into(Into.COLORS)
            "stylesheet", "info", "nonesttables", "nonshppict", "objdata", "listtable", "listoverridetable", "revtbl", "ftnsep", "ftnsepc", "aftnsep", "aftnsepc", "xe", "tc" -> into(Into.NOWHERE)
            "footnote" -> note()
            "chftn" -> { flush(); if (out === body) counted = true else if (state.into == Into.TEXT) out.noteNumber(look()) }
            "bkmkstart" -> into(Into.BOOKMARK)
            "shp", "do" -> { into(Into.NOWHERE); notes += "Drawings are left out." }
            "pict" -> { into(Into.PICTURE); picture = Picture() }
            "header", "headerl", "headerr", "headerf", "footer", "footerl", "footerr", "footerf" -> margin(word)
            "field" -> { flush(); fields += Field(stack.size) }
            "fldinst" -> into(Into.FIELD)
            "fldrslt" -> fields.lastOrNull()?.let { if (it.done) into(Into.NOWHERE) else it.hasResult = true }
            "formfield" -> into(Into.FORM)
            "fftype" -> fields.lastOrNull()?.form = value ?: 0
            "ffres" -> fields.lastOrNull()?.chosen = value ?: 25
            "ffdefres" -> fields.lastOrNull()?.usual = value ?: 0
            "ffl" -> { into(Into.ENTRY); fields.lastOrNull()?.entries?.add(StringBuilder()) }
            "chpgn" -> { flush(); if (state.into == Into.TEXT) out.pageNumber(false, look()) }

            // Letters
            "ansicpg" -> value?.let { runCatching { Charset.forName("windows-$it") }.getOrNull() ?: runCatching { Charset.forName("cp$it") }.getOrNull() }?.let { usual = it }
            "ansi" -> {}
            "mac" -> runCatching { Charset.forName("x-MacRoman") }.getOrNull()?.let { usual = it }
            "deff" -> firstFont = value ?: 0
            "f" -> if (state.into == Into.FONTS) { flush(); font = fonts.getOrPut(value ?: 0) { Font() } }
            else { look { copy(font = fontName(value ?: 0)) }; state = state.copy(charset = fonts[value ?: 0]?.charset ?: usual) }
            "fcharset" -> font?.charset = CHARSETS[value]?.let { runCatching { Charset.forName(it) }.getOrNull() }
            "plain" -> { look { Letters(font = fontName(firstFont)) }; state = state.copy(charset = fonts[firstFont]?.charset ?: usual) }
            "fs" -> look { copy(size = ((value ?: 24) / 2.0).coerceIn(1.0, 400.0)) }
            "b" -> look { copy(bold = on) }
            "i" -> look { copy(italic = on) }
            "strike", "striked" -> look { copy(strike = on) }
            "ulnone" -> look { copy(underline = false) }
            "ul", "uld", "uldash", "uldashd", "uldashdd", "uldb", "ulhwave", "ulldash", "ulth", "ulw", "ulwave" -> look { copy(underline = on) }
            "v", "deleted" -> look { copy(hidden = on) }
            "super" -> look { copy(script = if (on) 1 else 0) }
            "sub" -> look { copy(script = if (on) -1 else 0) }
            "caps" -> look { copy(caps = on) }
            "scaps" -> look { copy(smallCaps = on) }
            "up" -> look { copy(raised = ((value ?: 6) / 2.0).coerceIn(0.0, 200.0)) }
            "dn" -> look { copy(raised = -((value ?: 6) / 2.0).coerceIn(0.0, 200.0)) }
            "nosupersub" -> look { copy(script = 0) }
            "cf" -> look { copy(color = colors.getOrNull(value ?: 0)) }
            "highlight", "chcbpat", "cb" -> look { copy(back = colors.getOrNull(value ?: 0)) }
            "red" -> red = value ?: 0
            "green" -> { green = value ?: 0; red = red ?: 0 }
            "blue" -> { blue = value ?: 0; red = red ?: 0 }
            "uc" -> state = state.copy(spare = (value ?: 1).coerceIn(0, 10))
            "u" -> if (value != null) {
                skip = 0
                put((value and 0xFFFF).toChar().toString())
                skip = state.spare
            }
            "tab" -> put("\t")
            "line" -> put("\n")
            "emdash" -> put("—")
            "endash" -> put("–")
            "bullet" -> put("•")
            "lquote" -> put("‘")
            "rquote" -> put("’")
            "ldblquote" -> put("“")
            "rdblquote" -> put("”")
            "emspace", "enspace" -> put(" ")

            // Paragraphs
            "par" -> paragraph()
            "pard" -> { flush(); state = state.copy(para = Paragraph(), shade = Shade(), depth = 0); stop = TabStop(0.0); lines(Owner.NOBODY) }
            "page" -> {
                flush()
                if (out.hasText) paragraph()
                newPage = true
            }
            "sect" -> {
                flush()
                if (out.hasText) paragraph()
                begin() // a section with nothing in it
                beginning = true
            }
            "sectd" -> section = Section()
            "sbknone" -> section = section.copy(breakBefore = null)
            "sbkcol" -> section = section.copy(breakBefore = "column")
            "sbkpage", "sbkeven", "sbkodd" -> section = section.copy(breakBefore = "page")
            "cols" -> section = section.copy(columns = (value ?: 1).coerceIn(1, 12))
            "colsx" -> section = section.copy(gap = pt.coerceIn(0.0, 200.0))
            "linebetcol" -> section = section.copy(line = true)
            "titlepg" -> titlePage = titlePage || isFirst
            "facingp" -> facing = true
            "deftab" -> if (pt in 2.0..400.0) usualTab = pt
            "tqr" -> stop = stop.copy(align = "right")
            "tqc" -> stop = stop.copy(align = "center")
            "tqdec" -> stop = stop.copy(align = "decimal")
            "tldot" -> stop = stop.copy(leader = "dot")
            "tlmdot" -> stop = stop.copy(leader = "middleDot")
            "tlhyph" -> stop = stop.copy(leader = "hyphen")
            "tlul", "tleq" -> stop = stop.copy(leader = "underscore")
            "tlth" -> stop = stop.copy(leader = "heavy")
            "tx" -> { val s = stop.copy(at = pt); stop = TabStop(0.0); para { if (tabs.size < 100) copy(tabs = (tabs + s).sortedBy { it.at }) else this } }
            "s" -> if (state.into == Into.TEXT) para { copy(style = value ?: 0) }
            "contextualspace" -> para { copy(close = on) }
            "pagebb" -> para { copy(newPage = on) }
            "ql", "qr", "qc", "qj" -> para { copy(align = when (word) { "qr" -> "right"; "qc" -> "center"; "qj" -> "justify"; else -> null }) }
            "li", "lin" -> para { copy(left = pt) }
            "ri", "rin" -> para { copy(right = pt) }
            "fi" -> para { copy(first = pt) }
            "sb" -> para { copy(before = pt) }
            "sa" -> para { copy(after = pt) }
            "slmult" -> para { if (value == 1) this else copy(line = 1.0) }
            "sl" -> para { copy(line = if ((value ?: 0) > 0) value!! / 240.0 else 1.0) }
            "rtlpar" -> para { copy(rightToLeft = true) }
            "ltrpar" -> para { copy(rightToLeft = false) }
            "outlinelevel" -> para { copy(heading = if (value in 0..5) value!! + 1 else 0) }
            "intbl" -> state = state.copy(depth = maxOf(state.depth, 1))
            "itap" -> state = state.copy(depth = (value ?: 1).coerceIn(0, 8))

            // Lines around paragraphs, cells and rows, and the colours behind them
            "brdrt" -> lines(Owner.PARAGRAPH, "top")
            "brdrb" -> lines(Owner.PARAGRAPH, "bottom")
            "brdrl" -> lines(Owner.PARAGRAPH, "left")
            "brdrr" -> lines(Owner.PARAGRAPH, "right")
            "box" -> lines(Owner.PARAGRAPH, "top", "bottom", "left", "right")
            "brdrbtw" -> lines(Owner.PARAGRAPH, "between")
            "clbrdrt" -> lines(Owner.CELL, "top")
            "clbrdrb" -> lines(Owner.CELL, "bottom")
            "clbrdrl" -> lines(Owner.CELL, "left")
            "clbrdrr" -> lines(Owner.CELL, "right")
            "trbrdrt" -> lines(Owner.ROW, "top")
            "trbrdrb" -> lines(Owner.ROW, "bottom")
            "trbrdrl" -> lines(Owner.ROW, "left")
            "trbrdrr" -> lines(Owner.ROW, "right")
            "trbrdrh" -> lines(Owner.ROW, "insideH")
            "trbrdrv" -> lines(Owner.ROW, "insideV")
            "brdrbar", "chbrdr", "cldglu", "cldgll", "pgbrdrt", "pgbrdrb", "pgbrdrl", "pgbrdrr" -> lines(Owner.NOBODY)
            "brdrs", "brdrth", "brdrhair", "brdrwavy", "brdremboss", "brdrengrave", "brdroutset", "brdrinset" -> line { copy(style = "single") }
            "brdrdb", "brdrtriple", "brdrwavydb" -> line { copy(style = "double") }
            "brdrdot" -> line { copy(style = "dotted") }
            "brdrdash", "brdrdashsm", "brdrdashd", "brdrdashdd", "brdrdashdotstr" -> line { copy(style = "dashed") }
            "brdrnone", "brdrnil", "brdrtbl" -> line { copy(style = "none") }
            "brdrw" -> line { copy(widthPt = pt.coerceIn(0.0, 12.0)) }
            "brdrcf" -> line { copy(color = colors.getOrNull(value ?: 0)) }
            "brsp" -> line { copy(spacePt = pt.coerceIn(0.0, 31.0)) }
            "cbpat" -> state = state.copy(shade = state.shade.copy(back = value ?: 0))
            "cfpat" -> state = state.copy(shade = state.shade.copy(fore = value ?: 0))
            "shading" -> state = state.copy(shade = state.shade.copy(share = value ?: 0))
            "clcbpat" -> fill = fill.copy(back = value ?: 0)
            "clcfpat" -> fill = fill.copy(fore = value ?: 0)
            "clshdng" -> fill = fill.copy(share = value ?: 0)

            // Tables
            "nesttableprops" -> outer = cells.toList() to row
            "rtlrow" -> row = row.copy(rightToLeft = true)
            "ltrrow" -> row = row.copy(rightToLeft = false)
            "trhdr" -> row = row.copy(isHead = true)
            "trowd" -> { row = RowLook(); cells.clear(); left = 0.0; goesOn = false; fill = Shade(); cellLines = emptyMap(); lines(Owner.NOBODY) }
            "trleft" -> left = pt
            "clvmrg" -> goesOn = true
            "cellx" -> {
                if (cells.size < 200) cells += RowCell(cells.lastOrNull()?.right ?: left, maxOf(pt, cells.lastOrNull()?.right ?: left), goesOn, fill.color(), cellLines)
                goesOn = false
                fill = Shade()
                cellLines = emptyMap()
            }
            "cell" -> { flush(); begin(); out.endCell(now(), state.look.size) }
            "nestcell" -> { flush(); begin(); out.endCell(now(), state.look.size, maxOf(state.depth, 2)) }
            "nestrow" -> {
                flush()
                out.endRow(cells.toList(), row, maxOf(state.depth, 2))
                outer?.let { (c, r) -> cells.clear(); cells += c; row = r }
                outer = null
            }
            "row" -> { flush(); out.endRow(cells.toList(), row) }

            // Pictures, in hexadecimal digits
            "pngblip", "jpegblip" -> picture.known = true
            "picwgoal" -> picture.width = pt
            "pichgoal" -> picture.height = pt
            "picscalex" -> picture.scaleX = value ?: 100
            "picscaley" -> picture.scaleY = value ?: 100
            "piccropl" -> picture.cut[0] = pt
            "piccropt" -> picture.cut[1] = pt
            "piccropr" -> picture.cut[2] = pt
            "piccropb" -> picture.cut[3] = pt

            // The page
            "paperw" -> page = page.copy(widthPt = pt)
            "paperh" -> page = page.copy(heightPt = pt)
            "margl" -> page = page.copy(left = pt)
            "margr" -> page = page.copy(right = pt)
            "margt" -> page = page.copy(top = kotlin.math.abs(pt))
            "margb" -> page = page.copy(bottom = kotlin.math.abs(pt))
            "landscape" -> landscape = true
            "headery" -> if (pt in 0.0..200.0) page = page.copy(header = pt)
            "footery" -> if (pt in 0.0..200.0) page = page.copy(footer = pt)
        }
    }

    private fun fontName(n: Int): String? = fonts[n]?.name?.toString()?.trim()?.ifEmpty { null }

    /** The paragraph as it is described now. */
    private fun now(): Paragraph = state.para.copy(back = state.shade.color())

    private fun paragraph() {
        flush()
        if (state.into != Into.TEXT) return
        begin()
        val breaks = newPage && out === body
        out.endParagraph(if (breaks) now().copy(newPage = true) else now(), state.look.size, state.depth)
        if (breaks) newPage = false
    }

    private fun endPicture() {
        val p = picture
        begin()
        val crop = if (p.width > 1 && p.height > 1) Crop(p.cut[0] / p.width, p.cut[1] / p.height, p.cut[2] / p.width, p.cut[3] / p.height).takeUnless { it.isNone } else null
        val width = p.width * p.scaleX / 100 * (crop?.across ?: 1.0)
        val height = p.height * p.scaleY / 100 * (crop?.down ?: 1.0)
        if (!p.known || !out.picture(Slice(p.bytes.toByteArray()), width, height, crop = crop)) notes += "Pictures in old Windows formats are left out."
        picture = Picture()
    }

    private companion object {
        const val MAX = 64L * 1024 * 1024
        const val MAX_DEPTH = 2000
        val CHARSETS = mapOf(
            0 to "windows-1252", 128 to "windows-31j", 129 to "x-windows-949", 134 to "GBK", 136 to "Big5", 161 to "windows-1253", 162 to "windows-1254",
            163 to "windows-1258", 177 to "windows-1255", 178 to "windows-1256", 186 to "windows-1257", 204 to "windows-1251", 222 to "x-windows-874", 238 to "windows-1250"
        )
    }
}
