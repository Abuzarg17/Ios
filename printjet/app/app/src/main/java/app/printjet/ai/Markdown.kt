package app.printjet.ai

import app.printjet.convert.PageLayout
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The few Markdown shapes the AI writes, for the screen and for Word. */
sealed interface Block {
    /** [level] 1 to 3 for a heading, 0 for a paragraph; [bullet] such as "•" or "2." for a list line. */
    data class Line(val runs: List<Run>, val level: Int = 0, val bullet: String? = null, val indent: Int = 0) : Block
    /** [head]: the first row says what stands in the columns. */
    data class Table(val rows: List<List<List<Run>>>, val head: Boolean = true) : Block
}

/** [code]: in letters of equal width, as what stands under each other there belongs together. */
data class Run(val text: String, val bold: Boolean = false, val italic: Boolean = false, val code: Boolean = false)

object Markdown {

    private val heading = Regex("^(#{1,6})\\s+(.*)$")
    private val item = Regex("^(\\s*)([-*+](?:\\s+\\[[ xX]\\])?|\\d+[.)])\\s+(.*)$")

    /** "> said"; "> 5 kg" isn't a quote. */
    private val quote = Regex("^\\s*(>\\s*)+(?=[^\\s\\d>=]|$)")
    private val fence = Regex("^`{3,}([^`]*)$")
    private val divider = Regex("^\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)*\\|?$")
    private val column = Regex("(?<!\\\\)\\|")

    /** Beside these a * or _ is no sign: 2*3*4, file_name_2, C:\_old_\a. */
    private const val NEAR = "[\\p{L}\\p{N}*_/\\\\]"

    /** What has a look of its own in a line: `code`, **bold**, *italic*, _italic_, [words](address), a break in a table. */
    private val shape = Regex(
        "`+([^`]+)`+" +
            "|(?<!\\*)\\*\\*(?=\\*?[^\\s*])(.+?)(?<!\\s)\\*\\*(?!\\*)" +
            "|(?<!$NEAR)\\*(?![\\s*])([^*]+(?:\\*\\*[^*]+\\*\\*[^*]*)*)(?<!\\s)\\*(?!$NEAR)" +
            "|(?<!$NEAR)_(?![\\s_])([^_]+)(?<!\\s)_(?!$NEAR)" +
            "|\\[([^\\[\\]]+)\\]\\(((?:https?://|mailto:|tel:)[^\\s()]*(?:\\([^\\s()]*\\)[^\\s()]*)*)\\)" +
            "|<br ?/?>" +
            // Here so that it stays as it is, whatever signs are in it.
            "|https?://\\S+"
    )

    /** [quotes]: a > before a line makes it a quote. In the text of a paper it is only a sign. */
    fun parse(text: String, quotes: Boolean = true): List<Block> = read(text, quotes).map { it.first }

    /** The blocks, and for each whether something parts it from the one before: mostly an empty line. */
    private fun read(text: String, quotes: Boolean): List<Pair<Block, Boolean>> {
        val out = ArrayList<Pair<Block, Boolean>>()
        val table = ArrayList<List<List<Run>>>()
        var apart = false
        // After a line with ```, until the next one: what is named beside it, mostly nothing or a language.
        var fenced: String? = null
        fun add(b: Block) {
            out += b to apart
            apart = false
        }
        fun endTable() {
            // Markdown can't leave the head out: a table without one begins with an empty row.
            val head = table.firstOrNull()?.any { cell -> cell.isNotEmpty() } == true
            val rows = if (head) table.toList() else table.drop(1)
            if (rows.isNotEmpty()) add(Block.Table(rows, head))
            table.clear()
        }
        for (raw in text.lines()) {
            // Between such lines everything stays as it is; but a whole answer can stand there too.
            val code = fenced != null && fenced != "markdown" && fenced != "md"
            val quoted = if (quotes && !code) quote.find(raw)?.value.orEmpty() else ""
            val line = raw.drop(quoted.length).trimEnd()
            val t = line.trim()
            if (!code && t.startsWith("|") && t.length > 1) {
                if (!divider.matches(t)) table += t.removePrefix("|").let { if (it.endsWith("|") && !it.endsWith("\\|")) it.dropLast(1) else it }.split(column).map { runs(it.trim().replace("\\|", "|")) }
                continue
            }
            endTable()
            val ticks = fence.find(t)
            if (ticks != null) fenced = if (fenced == null) ticks.groupValues[1].trim().lowercase() else null
            if (ticks != null || t.isEmpty() || !code && (t == "---" || t == "***")) {
                apart = true
                continue
            }
            val h = heading.find(t)
            val i = item.find(line)
            val deeper = quoted.count { it == '>' }
            add(
                when {
                    code -> Block.Line(listOf(Run(line, code = true)))
                    h != null -> Block.Line(runs(h.groupValues[2]), level = h.groupValues[1].length.coerceAtMost(3), indent = deeper)
                    i != null -> Block.Line(runs(i.groupValues[3]), bullet = bullet(i.groupValues[2]), indent = (i.groupValues[1].length / 2 + deeper).coerceAtMost(4))
                    else -> Block.Line(runs(t), indent = deeper)
                }
            )
        }
        endTable()
        return out
    }

    private fun bullet(sign: String) = if (sign[0].isDigit()) sign else if ("[ ]" in sign) "☐" else if ('[' in sign) "☑" else "•"

    private fun runs(s: String, bold: Boolean = false, italic: Boolean = false): List<Run> = buildList {
        var at = 0
        // Most lines of a long answer have no sign in them, and looking for the shapes takes a while.
        if (s.any { it in "`*_[<" }) for (m in shape.findAll(s)) {
            if (m.value.startsWith("http")) continue
            val (code, strong, star, line, words, address) = m.destructured
            if (m.range.first > at) add(Run(s.substring(at, m.range.first), bold, italic))
            when {
                code.isNotEmpty() -> add(Run(code, bold, italic))
                strong.isNotEmpty() -> addAll(runs(strong, true, italic))
                words.isNotEmpty() -> addAll(runs(link(words, address), bold, italic))
                m.value[0] == '<' -> add(Run("\n"))
                else -> addAll(runs(star + line, bold, true))
            }
            at = m.range.last + 1
        }
        if (at < s.length) add(Run(s.substring(at), bold, italic))
    }

    /** [words] and where they lead: they could name one address and open another. */
    private fun link(words: String, address: String): String {
        val to = address.removePrefix("mailto:").removePrefix("tel:")
        fun short(s: String) = s.lowercase().substringAfter("://").removePrefix("www.").removeSuffix("/")
        return if (short(words) == short(to)) words else "$words ($to)"
    }

    private fun words(runs: List<Run>) = runs.joinToString("") { it.text }

    /** Whether [b] is written from right to left. */
    fun rightToLeft(b: Block): Boolean = PageLayout.isRtl(
        when (b) {
            is Block.Line -> words(b.runs)
            is Block.Table -> b.rows.flatten().joinToString("", transform = ::words)
        }
    )

    /** The text without Markdown signs, for Copy and Share: with its empty lines, and tabs between the cells of a table. */
    fun plain(text: String): String = read(text, quotes = true).withIndex().joinToString("\n") { (n, found) ->
        val (b, apart) = found
        (if (apart && n > 0) "\n" else "") + when (b) {
            is Block.Line -> "  ".repeat(b.indent) + (b.bullet?.let { "$it " } ?: "") + words(b.runs)
            is Block.Table -> b.rows.joinToString("\n") { r -> r.joinToString("\t") { words(it).replace('\n', ' ') } }
        }
    }

    /** Writes [text] as a Word file. */
    fun writeDocx(text: String, out: File) {
        val body = parse(text).joinToString("") { b ->
            when (b) {
                is Block.Line -> paragraph(b)
                is Block.Table -> table(b)
            }
        }
        writeWord(body, out)
    }

    /** A Word file of these paragraphs and tables, written as in word/document.xml. */
    internal fun writeWord(body: String, out: File) {
        val parts = mapOf(
            "[Content_Types].xml" to "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/></Types>",
            "_rels/.rels" to "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/></Relationships>",
            "word/document.xml" to "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>$body<w:sectPr><w:pgMar w:top=\"1134\" w:right=\"1134\" w:bottom=\"1134\" w:left=\"1134\" w:header=\"709\" w:footer=\"709\" w:gutter=\"0\"/></w:sectPr></w:body></w:document>"
        )
        ZipOutputStream(out.outputStream()).use { zip ->
            for ((name, xml) in parts) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n$xml").toByteArray())
                zip.closeEntry()
            }
        }
    }

    private fun paragraph(l: Block.Line): String {
        val left = 360 * l.indent + if (l.bullet != null) 360 else 0
        val hanging = if (l.bullet != null) " w:hanging=\"360\"" else ""
        val size = when (l.level) { 1 -> 32; 2 -> 28; 3 -> 24; else -> 22 }
        val rtl = rightToLeft(l)
        val runs = l.runs.joinToString("") { run(it, size, rtl, it.bold || l.level > 0) }
        val bullet = l.bullet?.let { run(Run(it), size, rtl) + "<w:r><w:tab/></w:r>" } ?: ""
        return "<w:p><w:pPr>${if (rtl) "<w:bidi/>" else ""}<w:spacing w:before=\"${if (l.level > 0) 200 else 0}\" w:after=\"100\"/><w:ind w:left=\"$left\"$hanging/></w:pPr>$bullet$runs</w:p>"
    }

    private fun table(t: Block.Table): String {
        val columns = t.rows.maxOf { it.size }
        val edges = listOf("top", "left", "bottom", "right", "insideH", "insideV").joinToString("") { "<w:$it w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"999999\"/>" }
        val rows = t.rows.mapIndexed { n, r ->
            "<w:tr>" + (0 until columns).joinToString("") { c ->
                val cell = r.getOrNull(c).orEmpty()
                val rtl = PageLayout.isRtl(words(cell))
                "<w:tc><w:tcPr><w:tcW w:w=\"${9600 / columns}\" w:type=\"dxa\"/></w:tcPr><w:p>${if (rtl) "<w:pPr><w:bidi/></w:pPr>" else ""}" +
                    cell.joinToString("") { run(it, 20, rtl, it.bold || t.head && n == 0) } + "</w:p></w:tc>"
            } + "</w:tr>"
        }.joinToString("")
        val grid = "<w:gridCol w:w=\"${9600 / columns}\"/>".repeat(columns)
        return "<w:tbl><w:tblPr>${if (rightToLeft(t)) "<w:bidiVisual/>" else ""}<w:tblW w:w=\"0\" w:type=\"auto\"/><w:tblBorders>$edges</w:tblBorders></w:tblPr><w:tblGrid>$grid</w:tblGrid>$rows</w:tbl><w:p/>"
    }

    /** Word takes the looks of Hindi, Arabic and the like from the second of each pair. */
    private fun run(r: Run, size: Int, rtl: Boolean, bold: Boolean = r.bold): String {
        val look = (if (r.code) "<w:rFonts w:ascii=\"Courier New\" w:hAnsi=\"Courier New\"/>" else "") +
            (if (bold) "<w:b/><w:bCs/>" else "") + (if (r.italic) "<w:i/><w:iCs/>" else "") +
            "<w:sz w:val=\"$size\"/><w:szCs w:val=\"$size\"/>" + if (rtl) "<w:rtl/>" else ""
        return "<w:r><w:rPr>$look</w:rPr>${r.text.split('\n').joinToString("<w:br/>") { "<w:t xml:space=\"preserve\">${xml(it)}</w:t>" }}</w:r>"
    }

    /** Escaped, and without the control characters that XML 1.0 can't hold. */
    internal fun xml(s: String) = s.filter { it >= ' ' || it == '\t' }
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
