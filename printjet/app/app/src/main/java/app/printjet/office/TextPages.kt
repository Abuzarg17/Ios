package app.printjet.office

import app.printjet.word.DocxHtml.Companion.esc
import app.printjet.word.DocxPackage
import app.printjet.word.PageSetup
import app.printjet.word.WordException
import app.printjet.word.WordHtml
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.Charset
import org.w3c.dom.Element
import org.w3c.dom.Node

/** Plain text, XML, web pages and CSV files. */
internal object TextPages {

    private const val MAX_BYTES = 32L * 1024 * 1024

    /** How much of a long text is shown; its PDF has all of it. */
    const val SHOWN = 600_000

    /** A PDF is written in parts of about this many letters: a browser lays out short pages faster. */
    private const val PART = 400_000

    /** What is in a text file, in whichever encoding it was saved. */
    fun decode(file: File): String {
        if (file.length() > MAX_BYTES) throw WordException(TOO_BIG)
        return decode(file.readBytes())
    }

    fun decode(b: ByteArray): String {
        fun at(i: Int) = b.getOrElse(i) { 1 }.toInt() and 0xFF
        val text = when {
            at(0) == 0xFF && at(1) == 0xFE -> String(b, 2, b.size - 2, Charsets.UTF_16LE)
            at(0) == 0xFE && at(1) == 0xFF -> String(b, 2, b.size - 2, Charsets.UTF_16BE)
            // Without a mark: every other byte of Western text in UTF-16 is 0.
            b.size >= 4 && at(1) == 0 && at(3) == 0 && at(0) != 0 -> String(b, Charsets.UTF_16LE)
            b.size >= 4 && at(0) == 0 && at(2) == 0 && at(1) != 0 -> String(b, Charsets.UTF_16BE)
            else -> runCatching { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(b)).toString() }.getOrElse { String(b, declared(b) ?: charset("windows-1252")) }
        }.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
        if (text.take(4000).count { it == '\u0000' || it == '\uFFFD' } > text.length.coerceAtMost(4000) / 50) throw WordException("There is no text in this file. It may be damaged or of another kind than its name says.")
        return text
    }

    /** The encoding an XML or HTML file names in its first lines. */
    private fun declared(b: ByteArray): Charset? {
        val head = String(b, 0, minOf(b.size, 2048), Charsets.ISO_8859_1)
        val name = Regex("(?i)(?:charset|encoding)\\s*=\\s*[\"']?([\\w.:-]+)").find(head)?.groupValues?.get(1) ?: return null
        return runCatching { Charset.forName(name) }.getOrNull()
    }

    /** Text as it is, on [paper] in as many parts as needed. */
    fun papers(text: String, paper: PageSetup): Sequence<WordHtml> = parts(text).map { OfficePages.document(body(it), css(text), page = paper.copy(top = MARGIN, right = MARGIN, bottom = MARGIN, left = MARGIN)) }

    fun screen(text: String, paper: PageSetup): WordHtml {
        val shown = if (text.length <= SHOWN) text else text.take(SHOWN).substringBeforeLast('\n')
        val more = if (shown.length < text.length) "<p class=\"more\">Only the beginning of this long text is shown. A PDF of this file has all of it.</p>" else ""
        return OfficePages.document(body(shown) + more, css(text) + ".more{color:#444;border-top:1px solid #C6C9CC;padding-top:12px;font-family:sans-serif}", page = paper.copy(top = MARGIN, right = MARGIN, bottom = MARGIN, left = MARGIN))
    }

    private fun parts(text: String): Sequence<String> = sequence {
        var from = 0
        while (text.length - from > PART) {
            val end = text.lastIndexOf('\n', from + PART).takeIf { it > from } ?: (from + PART)
            yield(text.substring(from, end))
            from = if (text[end] == '\n') end + 1 else end
        }
        yield(text.substring(from))
    }

    /** A form feed starts a new page. */
    private fun body(text: String): String = text.split('\u000C').joinToString("") { "<div class=\"text\">" + esc(it).ifEmpty { "<br>" } + "</div>" }

    /** Text laid out with spaces (a table, a program) needs letters of the same width. */
    private fun css(text: String): String {
        val columns = text.lineSequence().take(400).count { line -> line.trim().contains("   ") || '\t' in line.trim() || line.startsWith("    ") }
        val font = if (columns >= 3) "9.5pt/1.35 monospace" else "11pt/1.4 sans-serif"
        return ".text{white-space:pre-wrap;overflow-wrap:anywhere;unicode-bidi:plaintext;tab-size:8;font:$font}.text+.text{break-before:page}"
    }

    // ---- XML ----

    /** An XML file as text, each tag on a line of its own; as it was written if it isn't well formed. */
    fun tidyXml(text: String): String {
        if (text.contains("<!DOCTYPE", ignoreCase = true) || text.length > 4_000_000) return text
        val root = DocxPackage.parseXml(text.substringAfter("?>", text).takeIf { text.startsWith("<?xml") }?.toByteArray() ?: text.toByteArray()) ?: return text
        val out = StringBuilder(text.length * 2)
        if (text.startsWith("<?xml")) out.append(text.substringBefore("?>")).append("?>\n")
        for (n in root.ownerDocument.nodes()) { write(n, 0, out); if (!out.endsWith("\n")) out.append('\n') }
        return out.toString()
    }

    private fun Node.nodes(): List<Node> = generateSequence(firstChild) { it.nextSibling }.toList()

    /** One node, and what is in it, in the order of the file. */
    private fun write(n: Node, depth: Int, out: StringBuilder) {
        val indent = "  ".repeat(depth.coerceAtMost(40))
        val inner = n.nodes()
        // Where text and tags are mixed, a line break would be a change of the text.
        val mixed = inner.any { (it.nodeType == Node.TEXT_NODE || it.nodeType == Node.CDATA_SECTION_NODE) && it.nodeValue.isNotBlank() }
        out.append(indent)
        if (n !is Element || inner.isEmpty() || mixed) { asItIs(n, out); out.append('\n'); return }
        tag(n, out)
        out.append(">\n")
        inner.forEach { if (it.nodeType != Node.TEXT_NODE) write(it, depth + 1, out) }
        out.append(indent).append("</").append(n.nodeName).append(">\n")
    }

    private fun tag(e: Element, out: StringBuilder) {
        out.append('<').append(e.nodeName)
        for (i in 0 until e.attributes.length) e.attributes.item(i).let { out.append(' ').append(it.nodeName).append("=\"").append(it.nodeValue.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;")).append('"') }
    }

    private fun asItIs(n: Node, out: StringBuilder) {
        when (n.nodeType) {
            Node.TEXT_NODE -> out.append(n.nodeValue.replace("&", "&amp;").replace("<", "&lt;").replace("]]>", "]]&gt;"))
            Node.CDATA_SECTION_NODE -> out.append("<![CDATA[").append(n.nodeValue).append("]]>")
            Node.COMMENT_NODE -> out.append("<!--").append(n.nodeValue).append("-->")
            Node.PROCESSING_INSTRUCTION_NODE -> out.append("<?").append(n.nodeName).append(if (n.nodeValue.isNullOrEmpty()) "" else " ${n.nodeValue}").append("?>")
            Node.ENTITY_REFERENCE_NODE -> out.append('&').append(n.nodeName).append(';')
            Node.ELEMENT_NODE -> {
                tag(n as Element, out)
                val inner = n.nodes()
                if (inner.isEmpty()) out.append("/>") else {
                    out.append('>')
                    inner.forEach { asItIs(it, out) }
                    out.append("</").append(n.nodeName).append('>')
                }
            }
        }
    }

    // ---- HTML ----

    /** Whether a file's first letters are those of a web page with its pictures in one file, as mail programs and "Export to Word" write them. */
    fun isArchive(head: String): Boolean = Regex("(?im)^mime-version:").containsMatchIn(head) && Regex("(?im)^content-type:").containsMatchIn(head)

    /** The web page in [file], also in one that holds its pictures as well. */
    fun web(file: File): String {
        val head = file.inputStream().use { s -> ByteArray(1024).let { b -> String(b, 0, s.read(b).coerceAtLeast(0), Charsets.ISO_8859_1) } }
        if (!isArchive(head)) return decode(file)
        if (file.length() > MAX_BYTES) throw WordException(TOO_BIG)
        return archived(String(file.readBytes(), Charsets.ISO_8859_1), 0) ?: throw WordException("There is no text in this file. It may be damaged or of another kind than its name says.")
    }

    /** The first web page in a MIME message, whose letters are the file's bytes. */
    private fun archived(part: String, depth: Int): String? {
        val end = Regex("\r?\n\r?\n").find(part) ?: return null
        // A header goes on in lines that begin with a space.
        val headers = part.substring(0, end.range.first).replace(Regex("\r?\n[ \t]+"), " ").lines().associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':', "").trim() }
        val type = headers["content-type"].orEmpty()
        fun named(what: String) = Regex("$what\\s*=\\s*(?:\"([^\"]*)\"|([^;\\s]+))", RegexOption.IGNORE_CASE).find(type)?.let { it.groupValues[1] + it.groupValues[2] }
        val content = part.substring(end.range.last + 1)
        if (type.startsWith("multipart/", ignoreCase = true)) {
            val boundary = named("boundary")?.ifEmpty { null } ?: return null
            if (depth > 4) return null
            return content.splitToSequence("--$boundary").drop(1).take(2000).firstNotNullOfOrNull { archived(it.trimStart('\r', '\n'), depth + 1) }
        }
        if (!type.startsWith("text/html", ignoreCase = true)) return null
        val bytes = when (headers["content-transfer-encoding"]?.lowercase()) {
            "base64" -> runCatching { android.util.Base64.decode(content, android.util.Base64.DEFAULT) }.getOrNull() ?: return null
            "quoted-printable" -> plain(content)
            else -> content.toByteArray(Charsets.ISO_8859_1)
        }
        val charset = named("charset")?.let { runCatching { Charset.forName(it) }.getOrNull() }
        return if (charset != null) String(bytes, charset) else decode(bytes)
    }

    /** Quoted-printable: "=E9" for a byte, "=" at a line's end when the line goes on. */
    private fun plain(text: String): ByteArray {
        val out = java.io.ByteArrayOutputStream(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c != '=') { out.write(c.code); i++; continue }
            val high = Character.digit(text.getOrElse(i + 1) { ' ' }, 16)
            val low = Character.digit(text.getOrElse(i + 2) { ' ' }, 16)
            if (high >= 0 && low >= 0) { out.write(high * 16 + low); i += 3 }
            else i = text.indexOf('\n', i).let { if (it < 0) text.length else it + 1 }
        }
        return out.toByteArray()
    }

    private val AWAY = setOf("link", "script", "base", "iframe", "frame", "object", "embed")

    /**
     * [html] without what a page asks for before its policy is looked at (a connection made early),
     * what would lead away from it, and its own say in how wide it is and whether it can be zoomed.
     * In one pass, however many tags are never closed.
     */
    private fun tamed(html: String): String {
        val out = StringBuilder(html.length)
        var i = 0
        var scriptEnd = 0 // where the next </script begins; the length when there is none
        while (true) {
            val at = html.indexOf('<', i)
            if (at < 0) break
            out.append(html, i, at)
            var n = at + 1
            while (n < html.length && n < at + 12 && html[n].isLetter()) n++
            val name = html.substring(at + 1, n).lowercase()
            if (name !in AWAY && name != "meta") { out.append('<'); i = at + 1; continue }
            val end = html.indexOf('>', n).let { if (it < 0) html.length else it + 1 }
            if (name == "meta") {
                // A ">" in quotes doesn't end a tag.
                val whole = tagEnd(html, n)
                val said = html.substring(n, whole)
                if (!said.contains("http-equiv", ignoreCase = true) && !said.contains("viewport", ignoreCase = true)) { out.append(html, at, end); i = end; continue }
                i = whole
            } else if (name == "script") {
                if (scriptEnd < end) scriptEnd = html.indexOf("</script", end, ignoreCase = true).let { if (it < 0) html.length else it }
                i = if (scriptEnd == html.length) end else html.indexOf('>', scriptEnd).let { if (it < 0) html.length else it + 1 }
            } else i = end
            // A space, so that what is left on both sides can't join into another tag.
            out.append(' ')
        }
        return out.append(html, minOf(i, html.length), html.length).toString()
    }

    /** Behind the tag whose name ends at [from]; a tag longer than anyone writes ends at its first ">". */
    private fun tagEnd(html: String, from: Int): Int {
        var quote = ' '
        for (i in from until minOf(html.length, from + 4000)) {
            val c = html[i]
            when {
                quote != ' ' -> if (c == quote) quote = ' '
                c == '"' || c == '\'' -> quote = c
                c == '>' -> return i + 1
            }
        }
        return html.indexOf('>', from).let { if (it < 0) html.length else it + 1 }
    }

    /** A web page as it is, except that it can't run or load anything: the policy stands before all of it. It starts as wide as the screen and can be zoomed. */
    fun webPage(text: String, paper: PageSetup): WordHtml {
        val start = Regex("(?is)^\\s*(?:<\\?xml[^>]*>\\s*)?(<!doctype[^>]*>)?").find(text)!!
        val viewport = "<meta name=\"viewport\" content=\"${OfficePages.DEVICE}\">"
        val print = "<style media=\"print\">@page{size:${paper.widthPt}pt ${paper.heightPt}pt;margin:${MARGIN}pt}</style>"
        val html = start.groupValues[1] + "<meta charset=\"utf-8\">" + OfficePages.POLICY + viewport + print + tamed(text.substring(start.range.last + 1))
        return WordHtml(html, paper.copy(top = MARGIN, right = MARGIN, bottom = MARGIN, left = MARGIN), null, emptyMap(), emptySet(), emptyList(), false)
    }

    // ---- CSV ----

    /** A text table, its separator found out: the one that stands equally often in the first lines. */
    fun sheet(name: String, text: String, maxRows: Int, tabs: Boolean = false, going: () -> Unit = {}): Sheet {
        val sheet = Sheet(name)
        val named = Regex("^sep=(.)\\n", RegexOption.IGNORE_CASE).find(text)
        val separator = named?.groupValues?.get(1)?.first() ?: if (tabs) '\t' else separator(text)
        val number = Regex("[-+(]?[\\p{Sc}]? ?-?\\d[\\d.,' \u00A0]*\\)?(?: ?[%\\p{Sc}])?")
        var cells = 0
        var row = 0
        records(if (named != null) text.substring(named.range.last + 1) else text, separator) { fields ->
            if (row >= maxRows) { sheet.more = true; return@records false }
            going()
            val to = sheet.row(row++)
            fields.forEachIndexed { i, f ->
                if (f.isNotEmpty()) {
                    if (++cells > XlsxReader.MAX_CELLS) XlsxReader.tooBig()
                    to.cells += Cell(i, f, Look.PLAIN, number = f.length < 24 && number.matches(f.trim()))
                }
            }
            true
        }
        return sheet
    }

    private fun separator(text: String): Char {
        val head = text.take(20_000)
        // Of two that are equally regular the earlier: a comma may well be that of decimal numbers.
        return listOf('\t', ';', '|', ',').maxBy { s ->
            val counts = ArrayList<Int>()
            records(head, s) { counts += it.size; counts.size < 20 }
            // The last line may have been cut in the middle.
            val full = if (counts.size > 1 && head.length < text.length) counts.dropLast(1) else counts
            val usual = full.groupingBy { it }.eachCount().maxByOrNull { it.value } ?: return@maxBy 0.0
            if (usual.key < 2) 0.0 else usual.value.toDouble() / full.size
        }
    }

    /** Goes through the lines of a CSV file; quoted fields may hold separators, line breaks and doubled quotes. */
    private fun records(text: String, separator: Char, onRecord: (List<String>) -> Boolean) {
        val fields = ArrayList<String>()
        val field = StringBuilder()
        var quoted = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                quoted && c == '"' && text.getOrNull(i + 1) == '"' -> { field.append('"'); i++ }
                quoted && c == '"' -> quoted = false
                quoted -> field.append(c)
                c == '"' && field.isBlank() -> { field.clear(); quoted = true }
                c == separator -> { fields += field.toString(); field.clear() }
                c == '\n' -> {
                    fields += field.toString()
                    field.clear()
                    if (!onRecord(fields)) return
                    fields.clear()
                }
                else -> field.append(c)
            }
            i++
        }
        if (field.isNotEmpty() || fields.isNotEmpty()) onRecord(fields + field.toString())
    }

    private const val TOO_BIG = "This file is too big to open here (over 32 MB)."
    private const val MARGIN = 56.7
}
