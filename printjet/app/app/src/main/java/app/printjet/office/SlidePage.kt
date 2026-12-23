package app.printjet.office

import app.printjet.word.PageSetup
import app.printjet.word.Slice
import app.printjet.word.WordHtml
import app.printjet.word.fmt
import java.io.File

/** What the web pages of both kinds of presentations have in common (.pptx and .ppt). */
internal object SlidePage {

    const val ORIGIN = "https://printjet.local"
    const val MAX_SLIDES = 1000
    const val MAX_DEPTH = 24

    /** A box as large as what it stands in. Not "inset", which web engines before 87 don't know. */
    const val WHOLE = "left:0;top:0;width:100%;height:100%;"

    /**
     * Holds what is on a slide. Without its containment a turned box that reaches past the paper before
     * it is turned is drawn elsewhere, and a box beside the paper makes every page of the PDF smaller.
     */
    const val CLIP = "<div class=\"at\" style=\"${WHOLE}overflow:hidden;contain:strict\">"

    /** The [area] for the text in a shape, its distances from the top, the right, the bottom and the left in points, as CSS. */
    fun inside(area: List<Double>): String = listOf("top", "right", "bottom", "left").zip(area).joinToString("") { (side, d) -> "$side:${fmt(d)}pt;" }

    /** [body], a section of class "slide" for each slide, as one page with slides of [width] x [height] points. */
    fun document(
        body: CharSequence, width: Double, height: Double, fonts: Set<String>, notes: List<String>,
        media: Map<String, String> = emptyMap(), source: File? = null, pictures: Map<String, Slice> = emptyMap()
    ): WordHtml {
        // A little lower than the page, so that rounding never pushes a slide onto a second one.
        val css = ".slide{position:relative;overflow:hidden;width:${fmt(width)}pt;height:${fmt(height - 0.6)}pt;background:#fff;break-inside:avoid}.slide+.slide{break-before:page}" +
            "@media print{.slide{width:100%}}.slide *{box-sizing:border-box}.at{position:absolute}.at>svg{position:absolute;left:0;top:0;overflow:visible}" +
            ".text{position:absolute;left:0;top:0;right:0;bottom:0;display:flex;flex-direction:column}.text p,td p{margin:0;white-space:pre-wrap;overflow-wrap:break-word}.one p{white-space:pre}" +
            ".b{display:inline-block;text-indent:0;white-space:pre}.tab{display:inline-block;width:36pt}table{border-collapse:collapse;table-layout:fixed;width:100%}" +
            ".left{position:absolute;left:0;top:0;right:0;bottom:0;display:flex;align-items:center;justify-content:center;margin:0;border:1px dashed #888;color:#555;font:14pt sans-serif;text-align:center}"
        return OfficePages.document(body, css, fonts, PageSetup(width, height, 0.0, 0.0, 0.0, 0.0), media, source, notes, pictures)
    }

    /** The [n]th mark of a numbered list, in one of the ways PowerPoint names them. */
    fun numbered(type: String, n: Int): String {
        val number = when {
            type.startsWith("alpha") -> ('a' + (n - 1).coerceAtLeast(0) % 26).toString().repeat(((n - 1) / 26 + 1).coerceIn(1, 5))
            type.startsWith("roman") -> DocReader.roman(n)
            else -> n.toString()
        }.let { if ("Uc" in type) it.uppercase() else it.lowercase() }
        return when { type.endsWith("ParenBoth") -> "($number)"; type.endsWith("ParenR") -> "$number)"; type.endsWith("Period") -> "$number."; else -> number }
    }
}
