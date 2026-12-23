package app.printjet.office

import app.printjet.word.HtmlPdf
import app.printjet.word.LocalPage
import app.printjet.word.PageSetup
import app.printjet.word.Slice
import app.printjet.word.WordFonts
import app.printjet.word.WordHtml
import app.printjet.word.fmt
import java.io.File

/** The web pages all the readers here write: on their paper, with nothing in them that runs or loads. */
internal object OfficePages {

    /** What a page may load: PrintJet's own fonts, pictures from the file, styles written in it. */
    const val POLICY = "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; img-src https://printjet.local data:; " +
        "font-src https://printjet.local; style-src 'unsafe-inline'; form-action 'none'; base-uri 'none'\">"

    /** [body] as a whole page on [page]. [fonts] are those of Office's fonts it uses, by the names the file gives them. */
    fun document(
        body: CharSequence, css: String, fonts: Set<String> = emptySet(), page: PageSetup = HtmlPdf.paper(),
        media: Map<String, String> = emptyMap(), source: File? = null, notes: List<String> = emptyList(),
        pictures: Map<String, Slice> = emptyMap(), /** Rules for headers and footers. */ boxes: String = "", hasPageNumbers: Boolean = false, bodyAttributes: String = ""
    ): WordHtml {
        val html = StringBuilder(body.length + css.length + 2048)
            .append(START).append(POLICY).append("<style>")
            .append("html{-webkit-text-size-adjust:none;text-size-adjust:none;-webkit-print-color-adjust:exact;print-color-adjust:exact;background:#fff}")
            .append("body{margin:0;padding:0 ${fmt(page.reachRight)}pt 0 ${fmt(page.reachLeft)}pt;width:${fmt(page.textWidth)}pt;color:#000;font:11pt/1.25 sans-serif;overflow-wrap:break-word}")
            .append("@media print{body{width:auto}}")
            .append("@page{size:${fmt(page.widthPt)}pt ${fmt(page.heightPt)}pt;margin:${fmt(page.top)}pt ${fmt(page.printRight)}pt ${fmt(page.bottom)}pt ${fmt(page.printLeft)}pt}").append(boxes)
            .append(WordFonts.faces(fonts)).append(css).append("</style></head><body$bodyAttributes>").append(body).append("</body></html>")
        return WordHtml(html.toString(), page, null, media, fonts.flatMap(WordFonts::files).toSet(), notes, hasPageNumbers, source, pictures, needsLayout = bodyAttributes.isNotEmpty())
    }

    /** How every page here and DocxHtml's begins; [forScreen] adds to it. */
    private const val START = "<!DOCTYPE html><html><head><meta charset=\"utf-8\">"

    private fun viewport(content: String) = "<meta name=\"viewport\" content=\"$content\">"

    const val DEVICE = "width=device-width, initial-scale=1, minimum-scale=0.25, maximum-scale=8"

    /** What [forScreen] added before is taken away again. */
    private val ADDED = Regex("^" + Regex.escape(START) + "<meta name=\"viewport\"[^>]*>(?:<style media=\"screen\">.*?</style>)?", RegexOption.DOT_MATCHES_ALL)

    /** A page to look at, [width] CSS pixels wide, or as wide as the screen; [css] is for the screen only. */
    fun forScreen(page: WordHtml, css: String = "", width: Int? = null): WordHtml = page.with(
        START + viewport(if (width == null) DEVICE else "width=$width, minimum-scale=0.1, maximum-scale=8") +
            (if (css.isEmpty()) "" else "<style media=\"screen\">$css</style>") + page.html.replaceFirst(ADDED, START).removePrefix(START)
    )

    /**
     * A Word file (or another text) to look at: its text fitted to the screen, or as it stands on
     * its paper, with the paper's width and margins.
     */
    fun flowing(page: WordHtml, onPaper: Boolean): WordHtml {
        val p = page.page
        // "html body" and "!important" because the page's own rules come later.
        return if (onPaper) forScreen(
            page,
            "html{background:#E3E5E8!important}html body{background:#fff;margin:12px auto;box-sizing:content-box;box-shadow:0 1px 4px rgba(0,0,0,.3);" +
                "padding:${fmt(p.top)}pt ${fmt(p.right)}pt ${fmt(p.bottom)}pt ${fmt(p.left)}pt}" +
                // There is no page's end to fill the first column to.
                "html .sec{column-fill:balance!important}",
            width = (p.widthPt * 4 / 3).toInt() + 24
        ) else forScreen(
            page,
            // On an unfolded phone lines of the whole width would be hard to read: 640 dp, as in ui/Adaptive.kt.
            "html body{width:auto;max-width:640px;margin:0 auto;box-sizing:border-box;padding:16px}html img:not([style*=\"max-width:none\"]){height:auto!important}" +
            // Indents give way (word/Fitted.kt), and so do columns and photos with text beside them; frames keep the shape of what is in them.
            "html{--most:22vw;--reach:0pt;--room:calc(min(100vw,640px) - 32px)}html .sec{column-count:auto!important}html .fit{zoom:1!important}" +
            "@supports (aspect-ratio:1){html .pic{max-width:100%}html .pic[style*=\"aspect-ratio\"]{height:auto!important}}" +
            "html .side:not(.middle),html img[style*=\"float:\"],html .pic[style*=\"float:\"]{max-width:45%!important}" +
            // Text boxes stand among the text, as wide as it is; so does what stands anywhere on the paper, and the pieces of a group.
            "html .tb{max-width:100%!important;min-height:0!important}html .tb[style*=\"float:\"],html .at .tb{float:none!important;display:block!important;width:auto!important;margin:6pt 0!important}" +
            "html .at.in,html .at.in>span,html .g>span{display:contents!important}html .at.in>span>img,html .at.in>span>.pic{float:left!important;max-width:45%!important;margin:2pt 6pt 2pt 0!important}" +
            "html .g{width:auto!important;height:auto!important}html .g>.d{display:none!important}" +
            // Tables as narrow as the screen when their words allow it: columns by what is in them, not as on paper.
            "html table{max-width:100%!important;table-layout:auto!important;margin-left:0!important}html td table,html th table{width:100%!important}html col{width:auto!important}")
    }

    /** Slides under each other, with the whole width of a slide on the screen. */
    fun stacked(page: WordHtml): WordHtml = forScreen(
        page, "html{background:#E3E5E8!important}html .slide{margin-bottom:12px;box-shadow:0 1px 4px rgba(0,0,0,.3)}", width = (page.page.widthPt * 4 / 3).toInt()
    )

    /** The same page with other HTML. */
    fun WordHtml.with(html: String) = WordHtml(html, page, title, media, fonts, notes, hasPageNumbers, source, pictures, needsLayout)

    /** The same page with other [notes]. */
    fun WordHtml.with(notes: List<String>) = WordHtml(html, page, title, media, fonts, notes, hasPageNumbers, source, pictures, needsLayout)

    /** Whether [url], a link that was tapped, leaves the page: one without a full address leads to a file that isn't here. */
    fun opens(url: String): Boolean = isWebLink(url) && !Regex("(?i)https?://" + Regex.escape(LocalPage.HOST) + "([:/?#].*)?").matches(url.trim())

    /** A link that goes to the browser or to the mail or phone app; others lead nowhere here. */
    fun isWebLink(url: String): Boolean = listOf("https://", "http://", "mailto:", "tel:").any { url.trim().startsWith(it, ignoreCase = true) }
}
