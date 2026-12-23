package app.printjet.pdftools

import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import java.io.ByteArrayOutputStream

/**
 * What a page draws may set more drawing states aside (q) than it takes back (Q). What is drawn
 * after it would then be moved and scaled as the page's own content is, and miss its place.
 */
internal object DrawingState {

    /** [open]: how many states are never taken back. [idle]: where a Q stands that has none to take back. */
    class Count(val open: Int, val idle: List<Int>)

    /**
     * Adds what is missing to a page. Programs pass over a Q too many; put between a q and a Q, as
     * the page is when something is added to it, it would undo more, so it gets a q of its own.
     */
    fun even(doc: PDDocument, page: PDPage) {
        val content = page.contents?.use { it.readBytes() } ?: return
        val count = count(content)
        if (count.open == 0 && count.idle.isEmpty()) return
        val whole = ByteArrayOutputStream(content.size + 64)
        var done = 0
        for (at in count.idle) {
            whole.write(content, done, at - done)
            whole.write("q ".toByteArray())
            done = at
        }
        whole.write(content, done, content.size - done)
        whole.write("\nQ".repeat(count.open).toByteArray())
        page.cosObject.setItem(COSName.CONTENTS, doc.document.createCOSStream().also { s -> s.createOutputStream(COSName.FLATE_DECODE).use(whole::writeTo) })
    }

    /** Draws over what the page has, whatever drawing state its own content leaves behind. */
    fun append(doc: PDDocument, page: PDPage, draw: (PDPageContentStream) -> Unit) {
        even(doc, page)
        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use(draw)
    }

    /** Only words count: a q can also stand in a text, a name, a comment or the data of a picture. */
    fun count(content: ByteArray): Count {
        var open = 0
        val idle = ArrayList<Int>()
        var picture = false
        var i = 0
        while (i < content.size) {
            when (content[i].toInt().toChar()) {
                '(' -> i = afterText(content, i)
                '%' -> while (i < content.size && content[i] != LINE && content[i] != RETURN) i++
                '/' -> i = afterWord(content, i + 1)
                '<' -> if (i + 1 < content.size && content[i + 1] == '<'.code.toByte()) i += 2 else while (i < content.size && content[i++] != '>'.code.toByte()) { /* letters by their numbers */ }
                else -> {
                    val end = afterWord(content, i)
                    val word = if (end - i in 1..2) String(content, i, end - i, Charsets.ISO_8859_1) else ""
                    when (word) {
                        "q" -> open++
                        "Q" -> if (open > 0) open-- else idle += i
                        "BI" -> picture = true
                    }
                    i = if (word == "ID" && picture) afterPicture(content, end).also { picture = false } else maxOf(end, i + 1)
                }
            }
        }
        return Count(open, idle)
    }

    private fun isGap(b: Byte) = b.toInt() in GAPS
    private fun ends(b: Byte) = isGap(b) || b.toInt().toChar() in "()<>[]{}/%"

    private fun afterWord(content: ByteArray, from: Int): Int {
        var i = from
        while (i < content.size && !ends(content[i])) i++
        return i
    }

    private fun afterText(content: ByteArray, from: Int): Int {
        var deep = 0
        var i = from
        while (i < content.size) {
            when (content[i++].toInt().toChar()) {
                '\\' -> i++
                '(' -> deep++
                ')' -> if (--deep == 0) return i
            }
        }
        return content.size
    }

    /** Its data ends with EI between gaps, and ordinary letters after it: the data itself may have an EI too. */
    private fun afterPicture(content: ByteArray, from: Int): Int {
        for (i in from + 1 until content.size - 1) {
            if (content[i] != 'E'.code.toByte() || content[i + 1] != 'I'.code.toByte() || !isGap(content[i - 1])) continue
            val after = content.asList().subList(i + 2, minOf(content.size, i + 12))
            if ((after.isEmpty() || isGap(after[0])) && after.all { it in 32..126 || isGap(it) }) return i + 2
        }
        return content.size
    }

    private const val LINE = '\n'.code.toByte()
    private const val RETURN = '\r'.code.toByte()
    private val GAPS = setOf(0, 9, 10, 12, 13, 32)
}
