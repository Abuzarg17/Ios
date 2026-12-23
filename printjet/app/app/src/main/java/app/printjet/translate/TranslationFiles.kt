package app.printjet.translate

import android.content.Context
import android.text.TextDirectionHeuristics
import app.printjet.ai.Markdown
import app.printjet.convert.Format
import app.printjet.word.DocxHtml
import app.printjet.word.HtmlPdf
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Writes a translation as a PDF, a Word file or plain text: the translation first, the original after it. */
internal object TranslationFiles {

    val formats = listOf(Format.PDF, Format.WORD, Format.TEXT)

    suspend fun write(context: Context, t: Translation, to: Format, out: File) = when (to) {
        Format.WORD -> withContext(Dispatchers.IO) { Markdown.writeWord(word(t), out) }
        Format.TEXT -> withContext(Dispatchers.IO) { out.writeText("$TRANSLATION\n\n${t.text(original = false)}\n\n\n$ORIGINAL\n\n${t.text(original = true)}\n") }
        else -> HtmlPdf.write(context, withContext(Dispatchers.Default) { html(t) }, out, style = STYLE)
    }

    private const val TRANSLATION = "Translation"
    private const val ORIGINAL = "Original"
    internal const val STYLE = "h1{font:bold 16pt/1.3 sans-serif;margin:0 0 10pt}p{margin:0;min-height:1.3em;white-space:pre-wrap;tab-size:4}.new{break-before:page}"

    /** The direction of a line of the original, whose language nobody told us. */
    private fun rightToLeft(line: String) = TextDirectionHeuristics.FIRSTSTRONG_LTR.isRtl(line, 0, line.length)

    /** Both sides: their heading, and their pages as lines, each line with whether it goes from right to left. */
    private fun sides(t: Translation) = listOf(false, true).map { original ->
        (if (original) ORIGINAL else TRANSLATION) to t.pages(original).map { page ->
            page.trim('\n').lines().map { it to if (original || it == Translation.UNTRANSLATED) rightToLeft(it) else t.language?.rightToLeft == true }
        }
    }

    internal fun html(t: Translation): String = buildString {
        sides(t).forEachIndexed { s, (heading, pages) ->
            val lang = if (s == 0) t.language?.let { " lang=\"${it.code}\"" }.orEmpty() else ""
            append(if (s > 0) "<h1 class=\"new\">" else "<h1>").append(heading).append("</h1>")
            pages.forEachIndexed { n, lines ->
                append(if (n > 0) "<div class=\"new\"$lang>" else "<div$lang>")
                for ((line, rtl) in lines) append(if (rtl) "<p dir=\"rtl\">" else "<p dir=\"ltr\">").append(DocxHtml.esc(line)).append("</p>")
                append("</div>")
            }
        }
    }

    private fun word(t: Translation): String = buildString {
        sides(t).forEachIndexed { s, (heading, pages) ->
            append("<w:p><w:pPr>${if (s > 0) "<w:pageBreakBefore/>" else ""}<w:spacing w:after=\"160\"/></w:pPr><w:r><w:rPr><w:b/><w:sz w:val=\"32\"/></w:rPr><w:t>$heading</w:t></w:r></w:p>")
            pages.forEachIndexed { n, lines ->
                lines.forEachIndexed { i, (line, rtl) ->
                    val lang = if (s == 0) t.language?.let { "<w:lang w:val=\"${it.code}\" w:eastAsia=\"${it.code}\" w:bidi=\"${it.code}\"/>" }.orEmpty() else ""
                    append("<w:p><w:pPr>${if (n > 0 && i == 0) "<w:pageBreakBefore/>" else ""}${if (rtl) "<w:bidi/>" else ""}<w:spacing w:after=\"0\"/></w:pPr>")
                    line.split('\t').forEachIndexed { c, cell ->
                        append("<w:r><w:rPr><w:sz w:val=\"22\"/><w:szCs w:val=\"22\"/>${if (rtl) "<w:rtl/>" else ""}$lang</w:rPr>${if (c > 0) "<w:tab/>" else ""}<w:t xml:space=\"preserve\">${Markdown.xml(cell)}</w:t></w:r>")
                    }
                    append("</w:p>")
                }
            }
        }
    }
}
