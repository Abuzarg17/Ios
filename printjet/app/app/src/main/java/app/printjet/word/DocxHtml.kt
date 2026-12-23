package app.printjet.word

import app.printjet.office.OfficeColors
import app.printjet.office.ShapePaint
import app.printjet.office.SlideShapes
import app.printjet.office.WordFields
import java.io.File
import org.w3c.dom.Element

/** Page size and margins in points. */
data class PageSetup(
    val widthPt: Double,
    val heightPt: Double,
    val top: Double,
    val right: Double,
    val bottom: Double,
    val left: Double,
    val header: Double = 36.0,
    val footer: Double = 36.0,
    /** How far something stands out into each side margin. */
    val intoLeft: Double = 36.0,
    val intoRight: Double = 36.0
) {
    val textWidth get() = widthPt - left - right

    /**
     * How far the printed area reaches into each side margin. Chromium cuts off whatever lies
     * outside the page area, but Word lets tables (by a cell margin) and negative indents hang
     * into the margin, so the page area is this much wider and the body is inset by as much.
     */
    val reachLeft get() = minOf(left, intoLeft)
    val reachRight get() = minOf(right, intoRight)

    /** Side margins to print with: the document's, less the reach. */
    val printLeft get() = left - reachLeft
    val printRight get() = right - reachRight

    companion object {
        val A4 = PageSetup(595.3, 841.9, 72.0, 72.0, 72.0, 72.0)
        val LETTER = PageSetup(612.0, 792.0, 72.0, 72.0, 72.0, 72.0)
    }
}

/**
 * What the converter adds to tidy up a document that wasn't laid out for paper.
 *
 * [fallbackPage] is used when the file names no page size (common in files made by phone apps
 * and web tools). [pageNumbers] adds "Page 1 of 3" at the foot of each page when the document
 * has no page number of its own. [tidy] drops blank paragraphs and page breaks at the very end
 * (no empty last sheet), scales tables and pictures wider than the page down to fit, keeps
 * table rows whole, and repeats a long table's heading row on every page.
 */
data class WordOptions(
    val fallbackPage: PageSetup = PageSetup.A4,
    val pageNumbers: Boolean = false,
    val tidy: Boolean = true
)

/** A converted document: HTML for the print engine, and what it needs to serve. */
class WordHtml internal constructor(
    val html: String,
    val page: PageSetup,
    val title: String?,
    /** URL path ("/m/3.png") to the zip part holding that picture. */
    val media: Map<String, String>,
    /** Font files under assets/word-fonts the HTML uses. */
    val fonts: Set<String>,
    /** Plain-words notes about what couldn't be printed, for the print screen. */
    val notes: List<String>,
    /** Whether the document has its own page numbers (so adding ours would repeat them). */
    val hasPageNumbers: Boolean,
    /** The file [media] is in, for pages that are laid out or looked at after it was read. */
    val source: File? = null,
    /** Pictures of files that aren't zips, by their URL path. */
    internal val pictures: Map<String, Slice> = emptyMap(),
    /** Written by PrintJet for assets/word/layout.js, also on the screen: it sizes tabs, and sets drawings that stand free of the text to their places. */
    needsLayout: Boolean = false
) {
    internal val needsLayout: Boolean by lazy { needsLayout && ("class=\"t\"" in html || "class=\"at" in html) }

    /** Whether something stands in the margins of its pages, which only paper has. */
    internal val hasMarginText: Boolean by lazy { Regex("@(?:top|bottom)-(?:left|center|right)\\{(?!content:none)").containsMatchIn(html.substringBefore("</style></head>")) }
}

/** Bytes in the middle of others, not copied. */
internal class Slice(private val data: ByteArray, private val from: Int = 0, val size: Int = data.size) {
    fun stream(): java.io.InputStream = java.io.ByteArrayInputStream(data, from, size)
    fun head(): ByteArray = data.copyOfRange(from, from + minOf(size, 16))
}

/**
 * Word (.docx) to HTML laid out for printing by Chromium (Android's WebView).
 *
 * The page model comes from the file: page size and margins from the first section, styles with
 * their inheritance, numbered lists counted as Word counts them, tables on their own column grid,
 * pictures at their stored size. Chromium then flows the text onto pages, honouring the keep
 * rules (keep with next, keep lines together, widow control). Headers and footers become CSS
 * page-margin boxes, with PAGE and NUMPAGES fields as page counters.
 *
 * Fonts: Calibri, Cambria, Arial, Times New Roman and Courier New are mapped to the bundled
 * metric-compatible fonts ([WordFonts]), so lines break where they do in Word.
 */
class DocxHtml internal constructor(private val pkg: DocxPackage, private val options: WordOptions, /** Throws when nobody waits for the document any more. */ private val going: () -> Unit = {}) {

    private val docPath = pkg.documentPath
    private val docRels = pkg.rels(docPath)
    private val themeXml = docRels.values.firstOrNull { it.kind == "theme" }?.let { pkg.xml(it.target) }
    private val theme = Theme(themeXml)
    private val styles = StyleSheet(docRels.values.firstOrNull { it.kind == "styles" }?.let { pkg.xml(it.target) }, theme)
    private val numbering = Numbering(docRels.values.firstOrNull { it.kind == "numbering" }?.let { pkg.xml(it.target) }) { styles }
    private val settings = docRels.values.firstOrNull { it.kind == "settings" }?.let { pkg.xml(it.target) }
    private val defaultTab = twips(settings?.kid("defaultTabStop")?.num("val"))?.takeIf { it > 1 } ?: 36.0
    /** Word 2013 and later lay tables out a little differently (15); older files have no setting. */
    private val compatMode = settings?.kid("compat")?.kids("compatSetting")
        ?.firstOrNull { it.attr("name") == "compatibilityMode" }?.attr("val")?.toIntOrNull() ?: 12
    private val defaultParaStyle = styles.defaultStyle("paragraph")
    private val defaultCharStyle = styles.defaultStyle("character")

    private val media = LinkedHashMap<String, String>()
    private val mediaByPart = HashMap<String, String>()
    private val fontsUsed = HashSet<String>()
    private val notes = LinkedHashSet<String>()
    private var unsupportedPictures = 0
    private var charts = 0
    private var hasOwnPageNumbers = false
    private val colors = OfficeColors(themeXml)
    private var ids = 0
    private val paint = ShapePaint(colors, themeXml?.find("lnStyleLst")?.kids("ln").orEmpty().map { emu(it.num("w")) ?: 0.75 }) { ids++ }

    // Footnotes and endnotes, numbered in the order they are referenced.
    private val footnoteParts: Map<String, Element> = notesOf("footnotes", "footnote")
    private val endnoteParts: Map<String, Element> = notesOf("endnotes", "endnote")
    private val noteOrder = ArrayList<Triple<String, String, Int>>() // kind, id, number
    private var footnoteCount = 0
    private var endnoteCount = 0

    // Complex fields (w:fldChar) can span runs and paragraphs.
    private class Field(var instr: StringBuilder = StringBuilder(), var result: Boolean = false, var link: String? = null, var linkOpen: Boolean = false, /** A form field's w:ffData. */ val form: Element? = null)
    private val fields = ArrayDeque<Field>()

    /** The paper; its margins make room for headers and footers higher than those of the file. */
    private lateinit var page: PageSetup
    private var firstTop = 0.0

    /** Converts the whole document. */
    fun convert(): WordHtml {
        val root = pkg.xml(docPath) ?: throw WordException("This file isn't a Word document PrintJet can read.")
        val body = root.kid("body") ?: throw WordException("This Word document is empty.")
        val sections = splitSections(body)
        val firstSect = sections.firstOrNull()?.sectPr
        page = pageOf(firstSect)
        page = reaching(body)
        val pageCss = pageCss(firstSect)

        val out = StringBuilder(64 * 1024)
        sections.forEachIndexed { i, sec ->
            val cols = sec.sectPr?.kid("cols")
            val count = cols?.attr("num")?.toIntOrNull()?.coerceIn(1, 45) ?: 1
            val gap = twips(cols?.num("space")) ?: 36.0
            val column = ((page.textWidth - gap * (count - 1)) / count).coerceAtLeast(24.0)
            val blocks = blocks(sec.content, Ctx(column, reach = column + if (count > 1) 0.0 else page.reachRight))
            if (i == sections.lastIndex && options.tidy) trimEnd(blocks)
            val css = StringBuilder()
            if (i > 0 && sec.sectPr?.kv("type") != "continuous" && sec.sectPr?.kv("type") != "nextColumn") css.append("break-before:page;")
            if (count > 1) {
                css.append("column-count:$count;column-gap:${fmt(gap)}pt;column-fill:${if (sections.getOrNull(i + 1)?.sectPr?.kv("type") == "continuous") "balance" else "auto"};")
                if (cols?.attr("sep") in setOf("1", "true", "on")) css.append("column-rule:0.5pt solid #000;")
            }
            out.append("<div class=\"sec\"")
            if (css.isNotEmpty()) out.append(" style=\"").append(css).append('"')
            out.append('>')
            val trailing = serialize(blocks, out)
            // A break at a section's end: the next section starts a page anyway unless it's continuous.
            val next = sections.getOrNull(i + 1)?.sectPr?.kv("type")
            if (trailing != null && (next == "continuous" || (i < sections.lastIndex && !options.tidy))) out.append("<div style=\"break-before:$trailing\"></div>")
            out.append("</div>")
        }
        // Notes at the end, numbered as referenced (CSS can't put them at the foot of their page).
        if (noteOrder.isNotEmpty()) {
            out.append("<div class=\"notes\"><hr>")
            var i = 0
            while (i < noteOrder.size) {
                val (kind, id, n) = noteOrder[i]
                val el = (if (kind == "f") footnoteParts else endnoteParts)[id]
                if (el != null) {
                    currentNote = "${kind}n$n" to if (kind == "f") n.toString() else Numbering.roman(n).lowercase()
                    currentRels = docRels.values.firstOrNull { it.kind == if (kind == "f") "footnotes" else "endnotes" }?.let { pkg.rels(it.target) }
                    out.append("<div class=\"note\" id=\"${kind}n$n\">")
                    serialize(blocks(el, Ctx(page.textWidth)), out)
                    out.append("</div>")
                    currentRels = null
                }
                i++
            }
            out.append("</div>")
        }

        if (unsupportedPictures > 0) {
            notes += if (unsupportedPictures == 1) "1 picture is in an old Windows format (EMF/WMF) PrintJet can't draw, so it was left blank."
            else "$unsupportedPictures pictures are in an old Windows format (EMF/WMF) PrintJet can't draw, so they were left blank."
        }
        if (charts > 0) notes += if (charts == 1) "1 chart was left out." else "$charts charts were left out."

        val title = coreTitle()
        val html = buildString(out.length + 8192) {
            append("<!DOCTYPE html><html><head><meta charset=\"utf-8\">")
            append("<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; img-src https://printjet.local data:; font-src https://printjet.local; style-src 'unsafe-inline'\">")
            title?.let { append("<title>").append(esc(it)).append("</title>") }
            append("<style>").append(baseCss()).append(fontFaces()).append(pageCss).append("</style></head>")
            append("<body data-deftab=\"").append(fmt(defaultTab)).append("\">")
            append(out)
            append("</body></html>")
        }
        return WordHtml(html, page, title, media, fontsUsed.flatMap { WordFonts.files(it) }.toSet(), notes.toList(), hasOwnPageNumbers, pkg.file, needsLayout = true)
    }

    // ---- sections and page ----

    private class Section(val content: Element, val sectPr: Element?)

    /**
     * Splits the body at section breaks (a w:sectPr in a paragraph's properties ends a section;
     * the body's own w:sectPr is the last one). Each part is a detached copy of its blocks.
     */
    private fun splitSections(body: Element): List<Section> {
        val doc = body.ownerDocument
        val out = ArrayList<Section>()
        var cur = doc.createElementNS(body.namespaceURI, "w:body")
        for (k in body.kids()) {
            if (k.ln == "sectPr") continue
            cur.appendChild(k.cloneNode(true))
            val sect = if (k.ln == "p") k.kid("pPr")?.kid("sectPr") else null
            if (sect != null) {
                out += Section(cur, sect)
                cur = doc.createElementNS(body.namespaceURI, "w:body")
            }
        }
        out += Section(cur, body.kid("sectPr"))
        // A last section with nothing in it (the body's sectPr after the final break) adds no page.
        if (out.size > 1 && out.last().content.kids().isEmpty()) out.removeAt(out.lastIndex)
        return out
    }

    private fun pageOf(sect: Element?): PageSetup {
        val fb = options.fallbackPage
        val sz = sect?.kid("pgSz")
        val mar = sect?.kid("pgMar")
        var w = twips(sz?.num("w")) ?: fb.widthPt
        var h = twips(sz?.num("h")) ?: fb.heightPt
        if (sz?.attr("orient") == "landscape" && w < h) w = h.also { h = w }
        w = w.coerceIn(144.0, 3456.0)
        h = h.coerceIn(144.0, 3456.0)
        fun m(name: String, d: Double) = twips(mar?.num(name))?.let { Math.abs(it) } ?: if (mar == null) d else 0.0
        var left = m("left", fb.left) + (twips(mar?.num("gutter")) ?: 0.0)
        var right = m("right", fb.right)
        val top = m("top", fb.top).coerceAtMost(h / 3)
        val bottom = m("bottom", fb.bottom).coerceAtMost(h / 3)
        // At least an inch of text column, whatever the margins say.
        if (w - left - right < 72) {
            val k = (w - 72) / (left + right).coerceAtLeast(1.0)
            left *= k
            right *= k
        }
        return PageSetup(
            w, h, top, right, bottom, left,
            header = twips(mar?.num("header"))?.coerceIn(0.0, top) ?: minOf(36.0, top / 2),
            footer = twips(mar?.num("footer"))?.coerceIn(0.0, bottom) ?: minOf(36.0, bottom / 2)
        )
    }

    // ---- blocks ----

    /** Where block content goes: its width, and the table style layers in force there. [reach]: how far drawings may stand out to the right, for what stands on the page itself. */
    private class Ctx(val availPt: Double, val tablePara: ParaProps? = null, val tableRun: RunProps? = null, reach: Double? = null) {
        val onPage = reach != null
        val reachPt = reach ?: (availPt + 6)
    }

    private sealed class Block
    private class Para(
        val tag: String,
        val css: LinkedHashMap<String, String>,
        val attrs: String,
        /** HTML of each piece, split at page and column breaks inside the paragraph. */
        var pieces: List<Pair<String, String?>>,
        var before: Double,
        var after: Double,
        val useMargins: Boolean,
        val contextual: Boolean,
        val styleId: String?,
        val empty: Boolean,
        /** Drawings that stand free of the text, from the top of the paragraph. */
        val free: String = "",
        /** Neighbours with the same lines or colour around them, and as far in, stand in one box; [between]: the line inside of it. */
        val box: String? = null,
        val between: String? = null,
        var breakBefore: String? = null
    ) : Block() {
        var follows = false
        var goesOn = false
    }
    private class Raw(val html: String, var breakBefore: String? = null) : Block()

    private fun blocks(container: Element, ctx: Ctx): MutableList<Block> {
        val out = ArrayList<Block>()
        for (k in container.kids()) block(k, ctx, out)
        return out
    }

    private fun block(k: Element, ctx: Ctx, out: MutableList<Block>) {
        going()
        when (k.ln) {
            "p" -> {
                paragraph(k, ctx, out)
                if (ctx.onPage) isFirst = false
            }
            "tbl" -> {
                if (ctx.onPage) isFirst = false
                out += Raw(table(k, ctx))
            }
            "sdt" -> k.kid("sdtContent")?.let { for (c in it.kids()) block(c, ctx, out) }
            "customXml", "ins", "moveTo", "smartTag" -> for (c in k.kids()) block(c, ctx, out)
            "altChunk" -> altChunk(k)?.let { out += Raw(it) }
            "bookmarkStart" -> anchor(k)?.let { out += Raw(it) }
            else -> {}
        }
    }

    private fun anchor(k: Element): String? {
        val name = k.attr("name") ?: return null
        if (name == "_GoBack") return null
        return "<a id=\"${escAttr(name)}\"></a>"
    }

    /** Embedded HTML (w:altChunk), as web tools that make .docx files often use: printed as HTML. */
    private fun altChunk(k: Element): String? {
        val rel = docRels[k.attr("id") ?: return null] ?: return null
        val data = pkg.bytes(rel.target, 8L * 1024 * 1024) ?: return null
        val text = String(data, Charsets.UTF_8)
        if (!text.contains("<html", true) && !text.contains("<body", true)) return null
        val bodyHtml = Regex("(?is)<body[^>]*>(.*?)</body>").find(text)?.groupValues?.get(1) ?: text
        return "<div class=\"chunk\">" + HtmlSanitizer.clean(bodyHtml) + "</div>"
    }

    // ---- paragraphs ----

    /** A paragraph's resolved properties: style + numbering + direct, and its base run. */
    /**
     * A paragraph's formatting. [styleRun] is what its runs inherit; [cssBase] is the run the
     * paragraph's own CSS describes, which runs only write their differences from.
     */
    private class Resolved(val p: ParaProps, val styleRun: RunProps, val styleId: String?, val cssBase: RunProps = styleRun)

    private fun resolve(pPr: Element?, ctx: Ctx): Resolved {
        val direct = ParaProps.of(pPr)
        val styleId = direct?.styleId ?: defaultParaStyle
        val (sp, sr) = styles.paragraph(styleId)
        val isDefaultStyle = styleId == null || styleId == defaultParaStyle
        var p = styles.defaultPara
        var r = styles.defaultRun.with(styles.character(defaultCharStyle))
        // A table style sits between the defaults and the paragraph style, except that it beats
        // the default paragraph style (Normal), as in Word (Table Grid's single spacing wins).
        if (isDefaultStyle) {
            p = p.with(sp).with(ctx.tablePara)
            r = r.with(sr).with(ctx.tableRun)
        } else {
            p = p.with(ctx.tablePara).with(sp)
            r = r.with(ctx.tableRun).with(sr)
        }
        // Numbering's indents sit between the style and direct formatting.
        val numId = direct?.numId ?: p.numId
        val ilvl = direct?.ilvl ?: p.ilvl ?: 0
        if (numId != null && numId != "0") numbering.level(numId, ilvl)?.para?.let { lp ->
            p = p.with(ParaProps(indLeft = lp.indLeft, indRight = lp.indRight, indFirst = lp.indFirst, tabs = lp.tabs))
        }
        p = p.with(direct?.copy(styleId = null)).copy(styleId = styleId, numId = numId, ilvl = ilvl)
        return Resolved(p, r, styleId)
    }

    /** The note being written: its name in the page and its number. */
    private var currentNote: Pair<String, String>? = null

    /**
     * Word sizes each line by the text on it, but CSS also counts the paragraph's own font size
     * (its strut), so 10 pt text in an 11 pt paragraph would get 11 pt lines. The paragraph's CSS
     * takes its smallest text's size instead, and larger runs write their own.
     */
    private fun smallestRun(e: Element, res: Resolved): Resolved {
        var min = Double.MAX_VALUE
        var minCs = Double.MAX_VALUE
        fun visit(n: Element) {
            for (k in n.kids()) when (k.ln) {
                "r" -> {
                    if (k.kids().none { it.ln == "t" && !it.textContent.isNullOrEmpty() }) continue
                    val direct = RunProps.of(k.kid("rPr"))
                    val rp = res.styleRun.with(direct?.styleId?.let { styles.character(it) }).with(direct?.copy(styleId = null))
                    if (rp.hidden == true) continue
                    rp.sizePt?.let { if (it < min) min = it }
                    (rp.sizeCsPt ?: rp.sizePt)?.let { if (it < minCs) minCs = it }
                }
                "pPr", "rPr", "txbxContent", "drawing", "pict", "object", "oMath", "oMathPara" -> {}
                else -> visit(k)
            }
        }
        visit(e)
        val base = res.styleRun
        val size = min.takeIf { it < (base.sizePt ?: Double.MAX_VALUE) }
        val sizeCs = minCs.takeIf { it < (base.sizeCsPt ?: base.sizePt ?: Double.MAX_VALUE) }
        if (size == null && sizeCs == null) return res
        return Resolved(res.p, base, res.styleId, base.copy(sizePt = size ?: base.sizePt, sizeCsPt = sizeCs ?: base.sizeCsPt))
    }

    private fun paragraph(e: Element, ctx: Ctx, out: MutableList<Block>) {
        val res = smallestRun(e, resolve(e.kid("pPr"), ctx))
        val p = res.p
        val base = res.styleRun
        val cssBase = res.cssBase
        val markRun = base.with(p.markRun?.copy(styleId = null))
        if (markRun.hidden == true && e.kids().none { it.ln == "r" || it.ln == "hyperlink" }) return

        // List label.
        val label = StringBuilder()
        val numId = p.numId
        if (numId != null && numId != "0") {
            val lvl = numbering.level(numId, p.ilvl ?: 0)
            val text = numbering.next(numId, p.ilvl ?: 0)
            if (lvl != null && text != null) {
                val lr = markRun.with(lvl.run)
                val shown = if (lvl.format == "bullet") WordSymbols.bullet(lr.font, text) else text
                val labelRun = if (WordSymbols.isSymbolFont(lr.font)) lr.copy(font = base.font, fontTheme = base.fontTheme) else lr
                val css = runCss(labelRun, cssBase, shown).let { if (lvl.format == "bullet") it.replace(Regex("text-decoration:[^;]*;"), "") else it }
                if (shown.isNotEmpty()) {
                    label.append("<span class=\"n\"")
                    if (css.isNotEmpty()) label.append(" style=\"").append(css).append('"')
                    label.append('>').append(esc(shown)).append("</span>")
                }
                when (lvl.suffix) {
                    "space" -> label.append(' ')
                    "nothing" -> {}
                    else -> label.append("<span class=\"t\"></span>")
                }
            }
        }

        val left = p.indLeft ?: 0.0
        val right = p.indRight ?: 0.0
        val inner = StringBuilder()
        val outside = free
        val before = if (p.beforeAuto == true) 14.0 else p.spaceBefore ?: 0.0
        free = Free(if (p.bidi == true) right else left, before)
        inlines(e, ctx, res, inner)
        val standing = free.html.toString()
        free = outside
        // A complex field's link still open at the paragraph's end is closed with it.
        fields.lastOrNull()?.let { f -> if (f.linkOpen) { inner.append("</a>"); f.linkOpen = false } }

        val content = label.toString() + inner.toString()
        val pieces = splitBreaks(content)
        val empty = pieces.all { visibleEmpty(it.first) } && label.isEmpty() && standing.isEmpty()

        val css = LinkedHashMap<String, String>()
        val heading = styles.headingLevel(res.styleId, p.outlineLvl)
        val tag = if (heading != null && ctx.tablePara == null) "h$heading" else "p"
        // Base font for the paragraph (runs only write what differs from it).
        val baseForCss = if (empty) markRun else cssBase
        fontCss(baseForCss, css, content)
        // Line spacing.
        val sizePt = baseForCss.sizePt ?: 11.0
        val factor = WordFonts.lineFactor(fontName(baseForCss))
        val line = p.line
        when {
            line == null -> css["line-height"] = fmt(factor)
            p.lineRule == "exact" -> css["line-height"] = fmt(line / 20) + "pt"
            p.lineRule == "atLeast" -> css["line-height"] = fmt(maxOf(line / 20, sizePt * factor)) + "pt"
            else -> css["line-height"] = fmt(factor * line / 240.0)
        }
        // Indents (negative ones reach into the margin, as in Word).
        val lines = p.borders.orEmpty().filterValues { !it.none }
        val boxed = p.shading != null || ParagraphBox.SIDES.any { it in lines }
        if (boxed) css.putAll(ParagraphBox.css(maxOf(left, -page.left), maxOf(right, -page.right), p.indFirst ?: 0.0, lines, p.shading, p.bidi == true)) else {
            if (left > 0) css["padding-inline-start"] = Fitted.inwards(left) else if (left < 0) css["margin-inline-start"] = Fitted.outwards(maxOf(left, -page.left))
            if (right > 0) css["padding-inline-end"] = Fitted.inwards(right) else if (right < 0) css["margin-inline-end"] = Fitted.outwards(maxOf(right, -page.right))
            p.indFirst?.takeIf { it != 0.0 }?.let { css["text-indent"] = Fitted.first(it, left) }
        }
        when (p.align) {
            "center" -> css["text-align"] = "center"
            "right", "end" -> css["text-align"] = if (p.bidi == true) "left" else "right"
            "both", "distribute", "lowKashida", "mediumKashida", "highKashida", "thaiDistribute" -> css["text-align"] = "justify"
            "left", "start" -> if (p.bidi == true) css["text-align"] = "right"
        }
        if (p.bidi == true) css["direction"] = "rtl"
        if (p.keepNext == true) css["break-after"] = "avoid"
        if (p.keepLines == true) css["break-inside"] = "avoid"
        if (p.widowControl == false) { css["widows"] = "1"; css["orphans"] = "1" }

        val attrs = StringBuilder()
        if (content.contains("class=\"t\"")) {
            val stops = p.tabStops().filter { it.align != "bar" }
            // Alignment and leader are the file's own words, so they are escaped like any text.
            if (stops.isNotEmpty()) attrs.append(" data-tabs=\"").append(escAttr(stops.joinToString(";") { "${fmt(it.posPt)},${it.align},${it.leader ?: ""}" })).append('"')
            val first = p.indFirst ?: 0.0
            if (first < 0) attrs.append(" data-hang=\"").append(fmt(left)).append('"')
        }

        val after = if (p.afterAuto == true) 14.0 else p.spaceAfter ?: 0.0
        out += Para(
            tag, css, attrs.toString(), pieces, before, after,
            useMargins = boxed,
            contextual = p.contextualSpacing == true,
            styleId = res.styleId,
            empty = empty,
            free = standing,
            box = if (boxed) ParagraphBox.key(left, right, p.indFirst ?: 0.0, lines, p.shading) else null,
            between = lines["between"]?.css()
        ).also { if (p.pageBreakBefore == true) it.breakBefore = "page" }
    }

    private fun visibleEmpty(html: String): Boolean {
        if (html.isEmpty()) return true
        if (SEEN.containsMatchIn(html)) return false
        val text = html.replace(Regex("<[^>]*>"), "").replace("&nbsp;", " ")
        return text.isBlank()
    }

    private fun splitBreaks(html: String): List<Pair<String, String?>> {
        if (!html.contains(BREAK_MARK)) return listOf(html to null)
        val out = ArrayList<Pair<String, String?>>()
        var kind: String? = null
        var rest = html
        while (true) {
            val i = rest.indexOf(BREAK_MARK)
            if (i < 0) { out += rest to kind; break }
            out += rest.substring(0, i) to kind
            val end = rest.indexOf(BREAK_MARK, i + 1)
            kind = rest.substring(i + 1, end)
            rest = rest.substring(end + 1)
        }
        return out
    }

    // ---- runs ----

    private fun inlines(parent: Element, ctx: Ctx, res: Resolved, out: StringBuilder, linkDepth: Int = 0) {
        for (k in parent.kids()) {
            when (k.ln) {
                "pPr", "rPr" -> {}
                "r" -> run(k, ctx, res, out)
                "hyperlink" -> {
                    val href = k.attr("id")?.let { rels()[it] }?.takeIf { it.external }?.target
                        ?: k.attr("anchor")?.let { "#$it" }
                    val safe = href?.let(::safeHref)
                    if (safe != null && linkDepth == 0 && !inFieldInstr()) {
                        out.append("<a href=\"").append(escAttr(safe)).append("\">")
                        inlines(k, ctx, res, out, linkDepth + 1)
                        out.append("</a>")
                    } else inlines(k, ctx, res, out, linkDepth)
                }
                "fldSimple" -> inlines(k, ctx, res, out, linkDepth)
                "ins", "moveTo", "smartTag", "customXml", "dir", "bdo" -> inlines(k, ctx, res, out, linkDepth)
                "sdt" -> k.kid("sdtContent")?.let { inlines(it, ctx, res, out, linkDepth) }
                "del", "moveFrom", "proofErr", "permStart", "permEnd", "commentRangeStart", "commentRangeEnd" -> {}
                "bookmarkStart" -> if (!inFieldInstr()) anchor(k)?.let { out.append(it) }
                "oMathPara" -> out.append("<span class=\"mathp\">").append(OmmlMath.block(k)).append("</span>")
                "oMath" -> out.append(OmmlMath.inline(k))
                "AlternateContent" -> alternate(k)?.let { inlines(it, ctx, res, out, linkDepth) }
                else -> {}
            }
        }
    }

    /** mc:AlternateContent: the Choice when it's one we draw, otherwise the Fallback. */
    private fun alternate(k: Element): Element? {
        val choice = k.kid("Choice")
        val req = choice?.attr("Requires").orEmpty()
        val known = req.split(' ').all { it in setOf("wps", "wpg", "wpc", "w14", "w15", "wp14", "a14", "v", "o", "") }
        return if (choice != null && known) choice else k.kid("Fallback") ?: choice
    }

    private fun inFieldInstr() = fields.any { !it.result }

    private fun run(r: Element, ctx: Ctx, res: Resolved, out: StringBuilder) {
        val direct = RunProps.of(r.kid("rPr"))
        val charStyle = direct?.styleId?.let { styles.character(it) }
        val rp = res.styleRun.with(charStyle).with(direct?.copy(styleId = null))
        if (rp.hidden == true) {
            // Hidden text isn't printed, but a field inside it still has to be followed.
            for (k in r.kids()) if (k.ln == "fldChar" || k.ln == "instrText") fieldPart(k, out)
            return
        }
        // Text is gathered into one span per run.
        val text = StringBuilder()
        fun flush() {
            if (text.isEmpty()) return
            val s = text.toString()
            text.setLength(0)
            val shown = if (WordSymbols.isSymbolFont(rp.font)) WordSymbols.map(rp.font, s) else s
            val css = runCss(if (WordSymbols.isSymbolFont(rp.font)) rp.copy(font = res.styleRun.font, fontTheme = res.styleRun.fontTheme) else rp, res.cssBase, shown)
            val escaped = esc(shown)
            if (css.isEmpty()) out.append(escaped) else out.append("<span style=\"").append(css).append("\">").append(escaped).append("</span>")
        }
        for (k in r.kids()) {
            if (k.ln == "fldChar" || k.ln == "instrText") {
                flush()
                fieldPart(k, out)
                continue
            }
            if (inFieldInstr()) continue
            when (k.ln) {
                "t" -> text.append(k.textContent ?: "")
                "tab" -> { flush(); out.append("<span class=\"t\"></span>") }
                "ptab" -> { flush(); out.append("<span class=\"t\" data-p=\"${escAttr(k.attr("alignment") ?: "left")}\"></span>") }
                "br", "cr" -> {
                    flush()
                    when (k.attr("type")) {
                        "page" -> out.append(BREAK_MARK).append("page").append(BREAK_MARK)
                        "column" -> out.append(BREAK_MARK).append("column").append(BREAK_MARK)
                        else -> out.append("<br>")
                    }
                }
                "noBreakHyphen" -> text.append('\u2011')
                "softHyphen" -> text.append('\u00AD')
                "sym" -> {
                    flush()
                    val code = k.attr("char")?.toIntOrNull(16) ?: continue
                    val ch = WordSymbols.map(k.attr("font"), code.toChar().toString())
                    val css = runCss(rp.copy(font = res.styleRun.font, fontTheme = res.styleRun.fontTheme), res.cssBase, ch)
                    out.append("<span style=\"").append(css).append("\">").append(esc(ch)).append("</span>")
                }
                "drawing" -> { flush(); drawing(k, ctx, out) }
                "pict", "object" -> { flush(); vml(k, ctx, out) }
                "footnoteReference", "endnoteReference" -> {
                    flush()
                    val id = k.attr("id") ?: continue
                    val f = k.ln == "footnoteReference"
                    val n = if (f) ++footnoteCount else ++endnoteCount
                    noteOrder += Triple(if (f) "f" else "e", id, n)
                    val mark = if (f) n.toString() else Numbering.roman(n).lowercase()
                    val name = "${if (f) "f" else "e"}n$n"
                    out.append("<sup class=\"fnr\" id=\"$name-\"><a href=\"#$name\">").append(mark).append("</a></sup>")
                }
                "footnoteRef", "endnoteRef" -> {
                    flush()
                    currentNote?.let { (name, mark) -> out.append("<sup><a href=\"#$name-\">").append(mark).append("</a></sup> ") }
                }
                "AlternateContent" -> { flush(); alternate(k)?.let { alt -> for (c in alt.kids()) if (c.ln == "drawing") drawing(c, ctx, out) else if (c.ln == "pict") vml(c, ctx, out) } }
                // Words with their reading above them, as in Japanese.
                "ruby" -> {
                    flush()
                    out.append("<ruby>")
                    k.kid("rubyBase")?.let { inlines(it, ctx, res, out) }
                    out.append("<rt>")
                    k.kid("rt")?.let { inlines(it, ctx, res, out) }
                    out.append("</rt></ruby>")
                }
                "lastRenderedPageBreak", "rPr", "separator", "continuationSeparator", "annotationRef", "commentReference" -> {}
                else -> {}
            }
        }
        flush()
    }

    /** Follows w:fldChar / w:instrText. Only results are printed; a HYPERLINK result becomes a link. */
    private fun fieldPart(k: Element, out: StringBuilder) {
        when (k.ln) {
            "instrText" -> fields.lastOrNull()?.takeIf { !it.result }?.instr?.append(k.textContent ?: "")
            "fldChar" -> when (k.attr("fldCharType")) {
                "begin" -> fields.addLast(Field(form = k.kid("ffData")))
                "separate" -> fields.lastOrNull()?.let { f ->
                    f.result = true
                    val instr = f.instr.toString().trim()
                    val name = instr.substringBefore(' ').uppercase()
                    if (name == "HYPERLINK" && fields.size == 1) {
                        val url = Regex("\"([^\"]+)\"").find(instr)?.groupValues?.get(1)
                        val anchor = Regex("\\\\l\\s+\"([^\"]+)\"").find(instr)?.groupValues?.get(1)
                        val href = safeHref(anchor?.let { "#$it" } ?: url ?: "")
                        if (href != null) { out.append("<a href=\"").append(escAttr(href)).append("\">"); f.linkOpen = true }
                    }
                }
                "end" -> {
                    val f = fields.removeLastOrNull() ?: return
                    if (f.linkOpen) out.append("</a>")
                    formValue(f.form)?.let { out.append(esc(it)); return }
                    if (!f.result) {
                        // A field with no stored result: a few can be printed anyway.
                        val instr = f.instr.toString().trim()
                        val name = instr.substringBefore(' ').uppercase()
                        if (name == "SYMBOL") {
                            val code = instr.split(Regex("\\s+")).getOrNull(1)?.let { s -> if (s.startsWith("0x", true)) s.drop(2).toIntOrNull(16) else s.toIntOrNull() }
                            val font = Regex("\\\\f\\s+\"([^\"]+)\"").find(instr)?.groupValues?.get(1)
                            if (code != null) out.append(esc(WordSymbols.map(font, code.toChar().toString())))
                        } else WordFields.text(instr)?.let { out.append(esc(it)) }
                    }
                }
            }
        }
    }

    /** What a form's check box or drop-down list shows; null for its text fields, whose text is in the file. */
    private fun formValue(form: Element?): String? {
        form?.kid("checkBox")?.let { b -> return if (b.flag("checked") ?: b.flag("default") ?: false) WordFields.TICKED else WordFields.EMPTY }
        val list = form?.kid("ddList") ?: return null
        val chosen = (list.kv("result") ?: list.kv("default"))?.toIntOrNull() ?: 0
        return list.kids("listEntry").getOrNull(chosen)?.attr("val").orEmpty()
    }

    // ---- run formatting ----

    private fun isComplex(text: String): Boolean = text.any { c ->
        val x = c.code
        x in 0x0590..0x08FF || x in 0x0900..0x0DFF || x in 0x0E00..0x0EFF || x in 0xFB1D..0xFDFF || x in 0xFE70..0xFEFF
    }

    /** The font family Word would use for [rp]. */
    private fun fontName(rp: RunProps, complex: Boolean = false): String? =
        if (complex) rp.fontCs ?: styles.themeFont(rp.fontCsTheme) ?: rp.font ?: styles.themeFont(rp.fontTheme)
        else rp.font ?: styles.themeFont(rp.fontTheme)

    private fun fontCss(rp: RunProps, css: MutableMap<String, String>, text: String) {
        val complex = isComplex(text)
        fontName(rp, complex)?.let { name ->
            css["font-family"] = WordFonts.css(name)
            WordFonts.alias(name)?.let { fontsUsed += it }
        }
        val size = if (complex) rp.sizeCsPt ?: rp.sizePt else rp.sizePt
        size?.let { css["font-size"] = fmt(it) + "pt" }
        val bold = if (complex) rp.boldCs ?: rp.bold else rp.bold
        val italic = if (complex) rp.italicCs ?: rp.italic else rp.italic
        if (bold == true) css["font-weight"] = "bold"
        if (italic == true) css["font-style"] = "italic"
        rp.color?.let { css["color"] = it }
    }

    /** CSS for a run: only what differs from the paragraph's [base] run, which the paragraph sets. */
    private fun runCss(rp: RunProps, base: RunProps, text: String): String {
        val complex = isComplex(text)
        val b = StringBuilder()
        val name = fontName(rp, complex)
        if (name != fontName(base, complex)) {
            name?.let {
                b.append("font-family:").append(WordFonts.css(it)).append(';')
                WordFonts.alias(it)?.let { a -> fontsUsed += a }
            }
        }
        val size = if (complex) rp.sizeCsPt ?: rp.sizePt else rp.sizePt
        val baseSize = if (complex) base.sizeCsPt ?: base.sizePt else base.sizePt
        if (size != null && size != baseSize) b.append("font-size:").append(fmt(size)).append("pt;")
        val bold = (if (complex) rp.boldCs ?: rp.bold else rp.bold) == true
        val baseBold = (if (complex) base.boldCs ?: base.bold else base.bold) == true
        if (bold != baseBold) b.append(if (bold) "font-weight:bold;" else "font-weight:normal;")
        val italic = (if (complex) rp.italicCs ?: rp.italic else rp.italic) == true
        val baseItalic = (if (complex) base.italicCs ?: base.italic else base.italic) == true
        if (italic != baseItalic) b.append(if (italic) "font-style:italic;" else "font-style:normal;")
        if (rp.color != base.color) b.append("color:").append(rp.color ?: "#000").append(';')
        val deco = ArrayList<String>()
        val u = rp.underline?.takeIf { it != "none" }
        if (u != null) deco += "underline"
        if (rp.strike == true || rp.dstrike == true) deco += "line-through"
        if (deco.isNotEmpty()) {
            b.append("text-decoration:").append(deco.joinToString(" "))
            when {
                u == "double" || rp.dstrike == true -> b.append(" double")
                u == "dotted" || u == "dottedHeavy" -> b.append(" dotted")
                u != null && u.startsWith("dash") -> b.append(" dashed")
                u != null && u.startsWith("wav") -> b.append(" wavy")
            }
            rp.underlineColor?.let { b.append(' ').append(it) }
            b.append(';')
            if (u == "thick" || u?.endsWith("Heavy") == true) b.append("text-decoration-thickness:0.12em;")
        } else if (base.underline != null && base.underline != "none" || base.strike == true) {
            b.append("text-decoration:none;")
        }
        val bg = rp.highlight ?: rp.shading
        if (bg != null && bg != (base.highlight ?: base.shading)) b.append("background-color:").append(bg).append(';')
        if (rp.caps == true && base.caps != true) b.append("text-transform:uppercase;")
        if (rp.smallCaps == true && base.smallCaps != true) b.append("font-variant:small-caps;")
        rp.spacingPt?.takeIf { it != 0.0 && it != base.spacingPt }?.let { b.append("letter-spacing:").append(fmt(it)).append("pt;") }
        // Stretched letters: layout.js widens the run's spacing to the stretched width, so lines
        // break where Word breaks them.
        rp.scale?.takeIf { it != 100.0 }?.let { b.append("--w:").append(fmt(it / 100)).append(';') }
        when (rp.vertAlign) {
            "superscript" -> b.append("vertical-align:super;font-size:").append(fmt((size ?: 11.0) * 0.65)).append("pt;line-height:0;")
            "subscript" -> b.append("vertical-align:sub;font-size:").append(fmt((size ?: 11.0) * 0.65)).append("pt;line-height:0;")
        }
        rp.positionPt?.takeIf { it != 0.0 }?.let { b.append("vertical-align:").append(fmt(it)).append("pt;") }
        rp.border?.takeIf { !it.none }?.let { b.append("border:").append(it.css()).append(';') }
        return b.toString()
    }

    // ---- pictures and drawings ----

    private fun mediaUrl(part: String): String? {
        mediaByPart[part]?.let { return it }
        val ext = part.substringAfterLast('.', "").lowercase()
        if (ext in setOf("emf", "wmf", "tif", "tiff", "wdp", "jxr", "pict")) return null
        if (!pkg.has(part)) return null
        val url = "/m/${media.size + 1}.${ext.ifEmpty { "bin" }}"
        media[url] = part
        mediaByPart[part] = url
        return url
    }

    /** What stands free of the text of the paragraph being read, in front of it or behind it; the paragraph's text starts [indent] points from the column's edge, and [before] under what is above it. */
    private class Free(val indent: Double = 0.0, val before: Double = 0.0) { val html = StringBuilder() }
    private var free = Free()

    /** Nothing was written before the paragraph being read: its top is that of the first page's text. */
    private var isFirst = true

    /**
     * Puts [html] at a place of its own: [x] points from the left edge of the column, [y] under
     * the top of the paragraph. Fitted to a screen, what can be read or looked at stands among
     * the text (OfficePages.flowing); what is only [drawn] keeps its place.
     */
    private fun place(html: String, x: Double, y: Double, behind: Boolean, drawn: Boolean) {
        if (html.isEmpty()) return
        free.html.append("<span class=\"at${if (drawn) "" else " in"}\"><span style=\"left:${fmt(x - free.indent)}pt;top:${fmt(y)}pt;")
        if (drawn) free.html.append("max-width:calc(var(--room,9999pt) - ${fmt(x)}pt);")
        if (behind) free.html.append("z-index:-1;")
        free.html.append("\">").append(html).append("</span></span>")
    }

    /** CSS of something [w] points wide, [x] from the column's left edge, that text runs around, or only stands above and below. */
    private fun amongText(x: Double, w: Double, before: Double, after: Double, around: Boolean, ctx: Ctx): String = when {
        // Word puts no text beside it where less than an inch is left.
        !around || maxOf(x - before, ctx.availPt - x - w - after) < 72 -> {
            val share = (x / (ctx.availPt - w).coerceAtLeast(0.01)).coerceIn(0.0, 1.0)
            "display:block;margin:4pt 0;" + if (share > 0) "margin-left:max(0px,(100% - ${fmt(w)}pt)*${fmt(share * 1000)}/1000);" else ""
        }
        x + w / 2 > ctx.availPt / 2 -> "float:right;margin:2pt 0 2pt ${fmt(before)}pt;"
        else -> "float:left;margin:2pt ${fmt(after)}pt 2pt 0;"
    }

    /** Whether something [w] x [h] large behind the text is a page's background or a watermark. */
    private fun isBackground(w: Double, h: Double): Boolean = w > page.textWidth * 0.6 || h > page.heightPt * 0.4

    /** "positionH" or "positionV" of an anchored drawing. For one placed in percent of the page, Word writes the same in points beside it. */
    private fun position(anchor: Element, name: String): Element? =
        anchor.kid(name) ?: anchor.kids("AlternateContent").firstNotNullOfOrNull { a -> listOf("Fallback", "Choice").firstNotNullOfOrNull { a.kid(it)?.kid(name) } }

    /** Where an anchored drawing [w] points wide begins, from the left edge of its column. */
    private fun across(anchor: Element, w: Double, avail: Double): Double {
        val pos = position(anchor, "positionH")
        val (from, room) = when (pos?.attr("relativeFrom")) {
            "page" -> -page.left to page.widthPt
            "leftMargin", "insideMargin" -> -page.left to page.left
            "rightMargin", "outsideMargin" -> page.textWidth to page.right
            else -> 0.0 to avail
        }
        fun told(name: String) = pos?.kid(name)?.textContent?.trim()?.toDoubleOrNull()
        return from + when (pos?.kid("align")?.textContent?.trim()) {
            "center" -> (room - w) / 2
            "right", "outside" -> room - w
            "left", "inside" -> 0.0
            else -> emu(told("posOffset")) ?: told("pctPosHOffset")?.let { room * it / 100000 } ?: 0.0
        }
    }

    /** How far under the top of its paragraph an anchored drawing [h] points high stands; null when only the page tells. */
    private fun down(anchor: Element, h: Double): Double? {
        val pos = position(anchor, "positionV")
        val offset = emu(pos?.kid("posOffset")?.textContent?.trim()?.toDoubleOrNull())
        // Only the first paragraph is known to stand at the top of a page.
        fun onPage(room: Double): Double? = if (!isFirst) null else offset ?: when (pos?.kid("align")?.textContent?.trim()) {
            "top" -> 0.0
            "center" -> (room - h) / 2
            "bottom" -> room - h
            else -> null
        }
        val y = when (pos?.attr("relativeFrom")) {
            "paragraph", "line" -> offset ?: 0.0
            "margin" -> onPage(page.heightPt - firstTop - page.bottom)?.minus(free.before)
            "page" -> onPage(page.heightPt)?.minus(firstTop + free.before)
            else -> null
        }
        // Nothing prints above the first page's text.
        return y?.takeUnless { isFirst && it < -2 - free.before }
    }

    /** Whether something [w] points wide at [x] stands beside the column, where no text runs around it. */
    private fun isBeside(x: Double, w: Double, avail: Double): Boolean = x + w <= 1 || x >= avail - 1

    /** The paper, printed as far into its side margins as something stands there: Word's templates for CVs have a column of text boxes in a wide margin. */
    private fun reaching(body: Element): PageSetup {
        var left = page.intoLeft
        var right = page.intoRight
        for (a in body.findAll("anchor")) {
            val w = emu(a.kid("extent")?.num("cx")) ?: continue
            val h = emu(a.kid("extent")?.num("cy")) ?: continue
            if (a.attr("behindDoc") in ON && isBackground(w, h)) continue
            val x = across(a, w, page.textWidth)
            if (!isBeside(x, w, page.textWidth)) continue
            if (x < 0) left = maxOf(left, -x) else right = maxOf(right, x + w - page.textWidth)
        }
        return page.copy(intoLeft = left, intoRight = right)
    }

    private fun drawing(d: Element, ctx: Ctx, out: StringBuilder) {
        val holder = d.kids().firstOrNull { it.ln == "inline" || it.ln == "anchor" } ?: return
        val ext = holder.kid("extent")
        var w = emu(ext?.num("cx")) ?: return
        var h = emu(ext?.num("cy")) ?: return
        val data = holder.find("graphicData") ?: return
        val uri = data.attr("uri").orEmpty()
        val isShape = uri.endsWith("wordprocessingShape")
        val drawn = isShape && data.find("txbxContent") == null && data.find("blip") == null
        // Only a straight line has no width or no height.
        if (w < 0 || h < 0 || w + h <= 0 || !drawn && w * h <= 0) return

        val wrap = if (holder.ln == "anchor") holder.kids().firstOrNull { it.ln.startsWith("wrap") }?.ln ?: "wrapNone" else ""
        val behind = holder.attr("behindDoc") in setOf("1", "true")
        if (wrap == "wrapNone" && behind && isBackground(w, h)) {
            notes += BACKGROUND
            return
        }
        val isFree = wrap == "wrapNone" || wrap.isNotEmpty() && isBeside(across(holder, w, ctx.availPt), w, ctx.availPt)
        val y = if (!isFree) null else down(holder, h) ?: if (drawn) 0.0 else null
        // Wider than the column, or than the paper when it stands free: scaled down to fit, keeping its shape.
        val room = if (y == null) ctx.availPt else page.reachLeft + ctx.reachPt
        if (options.tidy && w > room && room > 0 && !(drawn && y != null)) {
            h *= room / w
            w = room
        }
        val x = if (wrap.isEmpty()) 0.0 else across(holder, w, ctx.availPt)
        val style = if (wrap.isEmpty() || y != null) "" else
            amongText(x, w, emu(holder.num("distL")) ?: 9.0, emu(holder.num("distR")) ?: 9.0, wrap != "wrapTopAndBottom" && wrap != "wrapNone", ctx)
        val html = when {
            uri.endsWith("/picture") -> picture(data, w, h, style, holder.kid("docPr")?.attr("descr").orEmpty())
            isShape -> shape(data, if (drawn && y != null) minOf(w, ctx.reachPt - x) else w, minOf(h, page.heightPt), style, ctx)
            uri.endsWith("wordprocessingGroup") || uri.endsWith("wordprocessingCanvas") -> group(data, w, h, style, ctx)
            uri.contains("chart") -> { charts++; "" }
            else -> if (data.find("blip") != null) picture(data, w, h, style) else ""
        }
        if (y == null) out.append(html) else place(html, if (drawn) x else x.coerceIn(-page.reachLeft, maxOf(ctx.reachPt - w, -page.reachLeft)), y, behind, drawn)
    }

    /** A picture (pic:pic) at w × h points. */
    private fun picture(container: Element, w: Double, h: Double, style: String = "", alt: String = ""): String {
        val rel = container.find("blip")?.attr("embed")?.let { rels()[it] }?.takeIf { !it.external } ?: return ""
        val url = mediaUrl(rel.target)
        if (url == null) {
            unsupportedPictures++
            return "<span class=\"pic\" style=\"${frameCss(w, h)}$style\"></span>"
        }
        val cut = container.find("srcRect")
        fun part(side: String) = (cut?.num(side) ?: 0.0) / 100000
        val xfrm = (if (container.ln == "pic") container else container.find("pic"))?.kid("spPr")?.kid("xfrm")
        return pictureHtml(
            url, w, h, style, alt = alt, crop = Crop(part("l"), part("t"), part("r"), part("b")),
            turn = Turn((xfrm?.num("rot") ?: 0.0) / 60000, xfrm?.attr("flipH") in ON, xfrm?.attr("flipV") in ON)
        )
    }

    /** Relationships of the part being converted when it isn't the main document (headers, notes). */
    private var currentRels: Map<String, Rel>? = null

    private fun rels(): Map<String, Rel> = currentRels ?: docRels

    /** A drawn shape, with the text or the picture in it. */
    private fun shape(data: Element, w: Double, h: Double, style: String, ctx: Ctx): String {
        val shape = if (data.ln == "wsp") data else data.kid("wsp") ?: data
        val content = shape.find("txbxContent")
        if (content == null && shape.find("blip") != null) return picture(shape, w, h, style)
        val pr = shape.kid("spPr")
        val xfrm = pr?.kid("xfrm")
        val turn = Turn((xfrm?.num("rot") ?: 0.0) / 60000, xfrm?.attr("flipH") in ON, xfrm?.attr("flipV") in ON)
        if (content == null) return if (w < 0) "" else paint.outline(shape, w, h, turn, "vertical-align:middle;overflow:visible;$style")
        val body = shape.kid("bodyPr")
        fun inset(name: String, usual: Double) = emu(body?.num(name)) ?: usual
        val geometry = pr?.kid("prstGeom")?.attr("prst")
        val isBox = pr?.kid("custGeom") == null && (geometry == null || geometry == "rect" || geometry == "textNoShape")
        val area = if (isBox || pr == null) null else SlideShapes.textArea(pr, w, h)
        return textBox(
            content, w, h, ctx,
            look = (if (isBox) boxCss(paint.lineOf(shape), paint.fillOf(shape)?.css) else "") + style,
            insets = listOf(inset("tIns", 3.6), inset("rIns", 7.2), inset("bIns", 3.6), inset("lIns", 7.2)).mapIndexed { i, v -> v + (area?.get(i) ?: 0.0) },
            // The text of a shape in one of the theme's styles has that style's colour: white on blue.
            ink = shape.kid("style")?.kid("fontRef")?.let { colors.ofDrawing(it) },
            down = when (body?.attr("anchor")) { "ctr" -> "center"; "b" -> "flex-end"; else -> null },
            under = if (isBox) "" else paint.outline(shape, w, h, turn, "position:absolute;left:0;top:0;width:100%;height:100%;overflow:visible;z-index:-1;", stretched = true)
        )
    }

    private fun boxCss(line: Pair<String, Double>?, fill: String?): String =
        (fill?.let { "background:$it;" }.orEmpty()) + line?.let { (color, thick) -> "border:${fmt(thick.coerceAtLeast(0.25))}pt solid $color;" }.orEmpty()

    /**
     * A text box, or the text in a shape. [look]: the CSS of its line, its colour and its place;
     * [insets]: the room around the text, clockwise from the top; [ink]: the colour of text that
     * has none; [down]: where the text stands in a higher box; [under]: what is drawn behind it.
     */
    private fun textBox(
        content: Element, w: Double?, h: Double?, ctx: Ctx, look: String, insets: List<Double> = USUAL_INSETS, ink: String? = null, down: String? = null, under: String = ""
    ): String {
        val inner = StringBuilder()
        serialize(blocks(content, Ctx(((w ?: ctx.availPt) - insets[1] - insets[3]).coerceAtLeast(12.0), tableRun = ink?.let { RunProps(color = it) })), inner)
        val size = (w?.let { "width:${fmt(it)}pt;" }.orEmpty()) + h?.let { "min-height:${fmt(it)}pt;" }.orEmpty()
        // Blocks inside an inline box: kept as blocks with display:block spans.
        val text = BLOCK.replace(inner) { m -> if (m.value.startsWith("</")) "</span>" else "<span class=\"${("bp " + m.groupValues[1]).trim()}\"" }
        // Not "align-content", which web engines before 123 don't know for text.
        val display = if (down == null) "inline-block" else "inline-flex;flex-direction:column;justify-content:$down"
        return "<span class=\"tb\" style=\"display:$display;padding:${insets.joinToString(" ") { fmt(it) + "pt" }};$size$look\">$under${if (down == null) text else "<span style=\"display:block\">$text</span>"}</span>"
    }

    /** Where a piece of a group stands in it, on paper; on a screen the pieces come one after another, without those only [drawn]. */
    private fun StringBuilder.piece(html: String, x: Double, y: Double, drawn: Boolean) {
        if (html.isNotEmpty()) append("<span${if (drawn) " class=\"d\"" else ""} style=\"left:${fmt(x)}pt;top:${fmt(y)}pt\">").append(html).append("</span>")
    }

    private fun grouped(pieces: CharSequence, w: Double, h: Double, style: String): String =
        if (pieces.isEmpty()) "" else "<span class=\"tb g\" style=\"display:inline-block;width:${fmt(w)}pt;height:${fmt(h)}pt;$style\">$pieces</span>"

    /** The pictures, texts and shapes of a group. */
    private fun group(data: Element, w: Double, h: Double, style: String, ctx: Ctx): String {
        val out = StringBuilder()
        /** [g] stands at [left], [top] and is [wide] x [high] points large; what is in it is placed in units of its own. */
        fun pieces(g: Element, left: Double, top: Double, wide: Double, high: Double, depth: Int) {
            val frame = g.kid("grpSpPr")?.kid("xfrm")
            fun inside(kid: String, name: String) = emu(frame?.kid(kid)?.num(name))
            val sx = inside("chExt", "cx")?.takeIf { it > 0 }?.let { wide / it } ?: 1.0
            val sy = inside("chExt", "cy")?.takeIf { it > 0 }?.let { high / it } ?: 1.0
            for (k in g.kids()) {
                val xfrm = (k.kid("spPr") ?: k.kid("grpSpPr"))?.kid("xfrm") ?: continue
                fun told(kid: String, name: String) = emu(xfrm.kid(kid)?.num(name)) ?: 0.0
                val x = left + (told("off", "x") - (inside("chOff", "x") ?: 0.0)) * sx
                val y = top + (told("off", "y") - (inside("chOff", "y") ?: 0.0)) * sy
                val kw = told("ext", "cx") * sx
                val kh = told("ext", "cy") * sy
                when (k.ln) {
                    "pic" -> if (kw > 0 && kh > 0) out.piece(picture(k, kw, kh), x, y, false)
                    "wsp" -> if (kw + kh > 0) out.piece(shape(k, kw, kh, "", Ctx(maxOf(kw, 24.0))), x, y, k.find("txbxContent") == null && k.find("blip") == null)
                    "grpSp" -> if (depth < 8) pieces(k, x, y, kw, kh, depth + 1)
                }
            }
        }
        data.kids().firstOrNull { it.ln == "wgp" || it.ln == "wpc" }?.let { pieces(it, 0.0, 0.0, w, h, 0) }
        return grouped(out, w, h, style)
    }

    // ---- drawings of older files (VML) ----

    /** Pictures, text boxes, groups and drawn lines and boxes (w:pict, w:object). */
    private fun vml(k: Element, ctx: Ctx, out: StringBuilder) {
        val shape = k.kid("group") ?: VML.firstNotNullOfOrNull { k.find(it) } ?: return
        val props = vmlProps(shape.attr("style").orEmpty())
        val st = vmlStyle(shape.attr("style").orEmpty())
        if (shape.attr("hr") in ON) { out.append(rule(shape, st)); return }
        if (shape.ln != "group" && !hasContent(shape)) { vmlDrawn(shape, props, st, ctx, out); return }
        var w = st["width"]
        var h = st["height"]
        if (options.tidy && w != null && w > ctx.availPt) { h = h?.times(ctx.availPt / w); w = ctx.availPt }
        var style = ""
        var y: Double? = null
        var x = 0.0
        val behind = (props["z-index"]?.toIntOrNull() ?: 0) < 0
        if (props["position"] == "absolute" && w != null && h != null) {
            val wrap = shape.kid("wrap")?.attr("type") ?: "none"
            if (wrap == "none" && behind && isBackground(w, h)) {
                notes += BACKGROUND
                return
            }
            x = when (props["mso-position-horizontal"]) {
                "center" -> (ctx.availPt - w) / 2
                "right", "outside" -> ctx.availPt - w
                "left", "inside" -> 0.0
                else -> (st["margin-left"] ?: st["left"] ?: 0.0) - if (props["mso-position-horizontal-relative"] == "page") page.left else 0.0
            }
            val near = props["mso-position-vertical-relative"].let { it == null || it == "text" || it == "line" } && props["mso-position-vertical"].let { it == null || it == "absolute" }
            if (wrap == "none" && near) y = (st["margin-top"] ?: st["top"] ?: 0.0).takeUnless { isFirst && it < -2 }
            if (y == null) style = amongText(x, w, 9.0, 9.0, wrap != "none" && wrap != "topAndBottom", ctx)
        }
        val html = when {
            shape.ln != "group" -> vmlHtml(shape, w, h, ctx, style)
            w == null || h == null -> return
            else -> {
                val pieces = StringBuilder()
                vmlGroup(shape, 0.0, 0.0, w, h, pieces, 0)
                grouped(pieces, w, h, style)
            }
        }
        if (y == null || w == null) out.append(html) else place(html, x.coerceIn(-page.reachLeft, maxOf(ctx.reachPt - w, -page.reachLeft)), y, behind, drawn = false)
    }

    /** A line across the column, as Word's own "Horizontal line": it has no width of its own, or a share of the column's. */
    private fun rule(shape: Element, st: Map<String, Double>): String {
        val wide = shape.num("hrpct")?.takeIf { it > 0 }?.let { "${fmt(minOf(it / 10, 100.0))}%" } ?: st["width"]?.takeIf { it > 0 }?.let { "min(100%,${fmt(it)}pt)" } ?: "100%"
        val before = when (shape.attr("hralign")) { "center" -> "calc((100% - $wide)/2)"; "right" -> "calc(100% - $wide)"; else -> "0" }
        val (line, fill) = vmlLook(shape)
        return "<span class=\"pic\" style=\"display:inline-block;vertical-align:middle;box-sizing:border-box;margin-left:$before;width:$wide;height:${fmt(maxOf(st["height"] ?: 0.0, 0.75))}pt;${boxCss(line, fill)}\"></span>"
    }

    private fun hasContent(shape: Element) = shape.find("txbxContent") != null || shape.find("imagedata") != null

    /** The text or the picture in a shape. */
    private fun vmlHtml(shape: Element, w: Double?, h: Double?, ctx: Ctx, style: String = ""): String {
        val box = shape.find("textbox")
        val content = box?.find("txbxContent")
        if (box != null && content != null) {
            val told = box.attr("inset")?.split(',')?.map { vmlPt(it.trim()) }.orEmpty()
            val (line, fill) = vmlLook(shape)
            // From the left clockwise there, from the top here.
            return textBox(content, w, h, ctx, boxCss(line, fill) + style, USUAL_INSETS.mapIndexed { i, usual -> told.getOrNull((i + 1) % 4) ?: usual })
        }
        val img = shape.find("imagedata") ?: return ""
        val rel = img.attr("id")?.let { rels()[it] }?.takeIf { !it.external } ?: return ""
        if (w == null || h == null) return ""
        val url = mediaUrl(rel.target)
        if (url == null) {
            unsupportedPictures++
            return "<span class=\"pic\" style=\"${frameCss(w, h)}$style\"></span>"
        }
        // "15073f" is so many 65536ths; a plain number is a part of 1.
        fun part(side: String) = img.attr("crop$side")?.trim()?.let { v -> if (v.endsWith("f")) v.dropLast(1).toDoubleOrNull()?.div(65536) else v.toDoubleOrNull() } ?: 0.0
        return pictureHtml(url, w, h, style, crop = Crop(part("left"), part("top"), part("right"), part("bottom")))
    }

    /** The shapes in a group [w] x [h] points large, whose places and sizes are in the group's own units. */
    private fun vmlGroup(group: Element, left: Double, top: Double, w: Double, h: Double, out: StringBuilder, depth: Int) {
        fun two(name: String, usual: Double) = group.attr(name)?.split(',').orEmpty().map { it.trim().toDoubleOrNull() }.let { (it.getOrNull(0) ?: usual) to (it.getOrNull(1) ?: usual) }
        val (x0, y0) = two("coordorigin", 0.0)
        val (wide, high) = two("coordsize", 1000.0)
        val sx = w / wide.coerceAtLeast(1.0)
        val sy = h / high.coerceAtLeast(1.0)
        for (k in group.kids()) {
            if (k.ln != "group" && k.ln !in VML) continue
            val props = vmlProps(k.attr("style").orEmpty())
            fun units(name: String) = props[name]?.toDoubleOrNull()
            var x = units("left") ?: 0.0
            var y = units("top") ?: 0.0
            var kw = units("width") ?: 0.0
            var kh = units("height") ?: 0.0
            if (k.ln == "line") {
                fun point(name: String) = k.attr(name).orEmpty().split(',').map { it.trim().toDoubleOrNull() ?: 0.0 }
                val (a, b) = point("from") to point("to")
                if (a.size < 2 || b.size < 2) continue
                x = minOf(a[0], b[0]); y = minOf(a[1], b[1])
                kw = kotlin.math.abs(a[0] - b[0]); kh = kotlin.math.abs(a[1] - b[1])
            }
            x = left + (x - x0) * sx
            y = top + (y - y0) * sy
            kw *= sx
            kh *= sy
            if (k.ln == "group") { if (depth < 8) vmlGroup(k, x, y, kw, kh, out, depth + 1); continue }
            if (hasContent(k)) out.piece(vmlHtml(k, kw, kh, Ctx(maxOf(kw, 24.0))), x, y, false)
            else vmlLook(k).let { (line, fill) -> out.piece(drawn(k.ln == "line", kw, kh, line, fill, k.ln == "oval"), x, y, true) }
        }
    }

    private fun vmlProps(s: String): Map<String, String> = s.split(';').mapNotNull { kv ->
        val name = kv.substringBefore(':').trim().lowercase()
        if (name.isEmpty()) null else name to kv.substringAfter(':', "").trim()
    }.toMap()

    private fun vmlPt(v: String?): Double? {
        v ?: return null
        return parseMeasure(v)?.let { tw -> if (v.toDoubleOrNull() != null) tw * 0.75 else tw / 20 }
            ?: v.removeSuffix("px").toDoubleOrNull()?.times(0.75)
    }

    private fun vmlStyle(s: String): Map<String, Double> = vmlProps(s).mapNotNull { (name, v) ->
        if (name in setOf("width", "height", "left", "top", "margin-left", "margin-top")) vmlPt(v)?.let { name to it } else null
    }.toMap()

    /** A shape's line, and what it is filled with. */
    private fun vmlLook(shape: Element): Pair<Pair<String, Double>?, String?> {
        fun on(v: String?) = v == null || v.lowercase() !in setOf("f", "false", "0", "off")
        fun vmlColor(v: String?, default: String): String {
            val c = v?.trim()?.substringBefore(' ')?.lowercase() ?: return default
            return when {
                c.startsWith("#") && (c.length == 7 || c.length == 4) && c.drop(1).all { it.isLetterOrDigit() } -> c
                c.matches(Regex("[a-z]{3,20}")) -> c
                else -> default
            }
        }
        val line = if (on(shape.attr("stroked"))) vmlColor(shape.attr("strokecolor") ?: shape.kid("stroke")?.attr("color"), "#000") to (vmlPt(shape.attr("strokeweight")) ?: 0.75) else null
        return line to if (shape.ln != "line" && on(shape.attr("filled"))) vmlColor(shape.attr("fillcolor") ?: shape.kid("fill")?.attr("color"), "#fff") else null
    }

    /** A line, rectangle or oval with no text or picture: rules under headings, coloured bars. */
    private fun vmlDrawn(shape: Element, props: Map<String, String>, st: Map<String, Double>, ctx: Ctx, out: StringBuilder) {
        val w: Double
        val h: Double
        var x = st["margin-left"] ?: st["left"] ?: 0.0
        var y = st["margin-top"] ?: st["top"] ?: 0.0
        if (shape.ln == "line") {
            val from = shape.attr("from").orEmpty().split(',').map { vmlPt(it.trim()) ?: 0.0 }
            val to = shape.attr("to").orEmpty().split(',').map { vmlPt(it.trim()) ?: 0.0 }
            if (from.size < 2 || to.size < 2) return
            x = minOf(from[0], to[0]); y = minOf(from[1], to[1])
            w = kotlin.math.abs(to[0] - from[0]); h = kotlin.math.abs(to[1] - from[1])
        } else {
            w = st["width"] ?: return
            h = st["height"] ?: return
        }
        val (line, fill) = vmlLook(shape)
        val absolute = props["position"] == "absolute"
        // Placed against the page: measured from the text column instead.
        if (absolute && props["mso-position-horizontal-relative"] == "page") x -= page.left
        // A thin box is a line, unless only its filling is seen.
        val isLine = shape.ln == "line" || line != null && (h <= 1.5 || w <= 1.5)
        val html = drawn(isLine, minOf(w, if (absolute) ctx.reachPt - x else ctx.availPt), h, line, fill, shape.ln == "oval")
        if (absolute) place(html, x, y, (props["z-index"]?.toIntOrNull() ?: 0) < 0, drawn = true) else out.append(html)
    }

    /** A drawn line, box or oval, [w] x [h] points large. */
    private fun drawn(isLine: Boolean, w: Double, h: Double, line: Pair<String, Double>?, fill: String?, round: Boolean): String {
        if (w < 0 || line == null && (isLine || fill == null)) return ""
        val high = minOf(h, page.heightPt)
        val pen = line?.let { (color, thick) -> "${fmt(thick.coerceAtLeast(0.25))}pt solid $color" }
        val css = when {
            isLine && w >= h -> "width:${fmt(w)}pt;height:0;border-top:$pen;"
            isLine -> "width:0;height:${fmt(high)}pt;border-left:$pen;"
            else -> "width:${fmt(w)}pt;height:${fmt(high)}pt;${boxCss(line, fill)}${if (round) "border-radius:50%;" else ""}"
        }
        return "<span class=\"pic\" style=\"display:inline-block;vertical-align:middle;box-sizing:border-box;$css\"></span>"
    }

    // ---- tables ----

    private class Cell(val tc: Element, val col: Int, val span: Int, val vMerge: String?)

    private fun table(tbl: Element, ctx: Ctx): String {
        val tblPr = tbl.kid("tblPr")
        val ts = styles.table(tblPr?.kv("tblStyle"))
        val look = tblPr?.kid("tblLook")
        fun lookFlag(name: String, bit: Int, default: Boolean): Boolean {
            look?.attr(name)?.let { return it == "1" || it == "true" || it == "on" }
            look?.v()?.toIntOrNull(16)?.let { return it and bit != 0 }
            return default
        }
        val firstRowOn = lookFlag("firstRow", 0x0020, true)
        val lastRowOn = lookFlag("lastRow", 0x0040, false)
        val firstColOn = lookFlag("firstColumn", 0x0080, true)
        val lastColOn = lookFlag("lastColumn", 0x0100, false)
        val hBand = !lookFlag("noHBand", 0x0200, false)
        val vBand = !lookFlag("noVBand", 0x0400, true)

        val tblBorders = (ts.props.borders.orEmpty()) + (tblPr?.kid("tblBorders")?.let(::bordersOf).orEmpty())
        val defMargins = mapOf("left" to 5.4, "right" to 5.4, "top" to 0.0, "bottom" to 0.0) +
            ts.props.cellMargins.orEmpty() + (tblPr?.kid("tblCellMar")?.let(::marginsOf).orEmpty())

        // Column grid.
        var grid = tbl.kid("tblGrid")?.kids("gridCol")?.map { twips(it.num("w")) ?: 0.0 }.orEmpty()
        val rows = tbl.kids().flatMap { r ->
            when (r.ln) {
                "tr" -> listOf(r)
                "sdt" -> r.kid("sdtContent")?.kids("tr").orEmpty()
                "customXml" -> r.kids("tr")
                else -> emptyList()
            }
        }
        if (rows.isEmpty()) return ""
        val cellsByRow = rows.map { tr ->
            val trPr = tr.kid("trPr")
            var col = trPr?.kv("gridBefore")?.toIntOrNull() ?: 0
            val cells = ArrayList<Cell>()
            for (tc in tr.kids().flatMap { c -> if (c.ln == "sdt") c.kid("sdtContent")?.kids("tc").orEmpty() else if (c.ln == "tc") listOf(c) else if (c.ln == "customXml") c.kids("tc") else emptyList() }) {
                val tcPr = tc.kid("tcPr")
                val span = tcPr?.kv("gridSpan")?.toIntOrNull()?.coerceAtLeast(1) ?: 1
                val vm = tcPr?.kid("vMerge")?.let { it.v() ?: "continue" }
                // Old files merge across with w:hMerge.
                val hm = tcPr?.kid("hMerge")?.let { it.v() ?: "continue" }
                if (hm == "continue" && cells.isNotEmpty()) {
                    val last = cells.removeAt(cells.lastIndex)
                    cells += Cell(last.tc, last.col, last.span + span, last.vMerge)
                } else cells += Cell(tc, col, span, vm)
                col += span
            }
            cells
        }
        val columns = maxOf(grid.size, cellsByRow.maxOf { r -> r.lastOrNull()?.let { it.col + it.span } ?: 0 })
        if (grid.size < columns || grid.any { it <= 0.0 }) {
            // Columns without a width: as wide as a cell in them says, or an even share.
            val even = ctx.availPt / columns.coerceAtLeast(1)
            val told = HashMap<Int, Double>()
            for (c in cellsByRow.flatten()) if (c.span == 1 && c.col !in told) c.tc.kid("tcPr")?.kid("tcW")?.takeIf { it.attr("type").let { t -> t == null || t == "dxa" } }?.let { twips(it.num("w")) }?.takeIf { it > 0 }?.let { told[c.col] = it }
            grid = List(columns) { i -> grid.getOrNull(i)?.takeIf { it > 0 } ?: told[i] ?: even }
        }
        val tblW = tblPr?.kid("tblW")
        val wType = tblW?.attr("type")
        val gridSum = grid.sum()
        var width = when (wType) {
            "pct" -> (tblW.num("w") ?: 5000.0).let { v -> if (tblW.attr("w")?.endsWith("%") == true) v else v / 50.0 } / 100.0 * ctx.availPt
            "dxa" -> twips(tblW.num("w"))?.takeIf { it > 0 } ?: gridSum
            else -> gridSum
        }
        if (width <= 0) width = ctx.availPt
        val colW = grid.map { it * width / gridSum.coerceAtLeast(0.01) }
        val jc = tblPr?.kv("jc")
        // Before Word 2013 the indent was measured to the first cell's text, so the table's edge
        // sits one cell margin left of it (and of the page margin when there's no indent).
        val shift = if (compatMode < 15 && jc !in setOf("center", "right", "end")) defMargins["left"] ?: 0.0 else 0.0
        val indent = (twips(tblPr?.kid("tblInd")?.num("w")) ?: 0.0) - shift

        // Fit: a table wider than the column is scaled down as a whole (text included), so it
        // keeps its layout and doesn't run off the paper.
        var zoom = 1.0
        val needed = width + maxOf(indent, 0.0)
        if (options.tidy && needed > ctx.availPt + 1) zoom = (ctx.availPt / needed).coerceAtLeast(0.5)
        val effWidth = if (needed * zoom > ctx.availPt + 1) ctx.availPt / zoom - maxOf(indent, 0.0) else width
        val colScale = effWidth / width

        // vMerge: how many rows each restarting cell spans.
        val rowspans = HashMap<Pair<Int, Int>, Int>()
        for ((ri, cells) in cellsByRow.withIndex()) for (c in cells) {
            if (c.vMerge != "restart") continue
            var n = 1
            while (ri + n < cellsByRow.size && cellsByRow[ri + n].any { it.col == c.col && it.vMerge == "continue" }) n++
            rowspans[ri to c.col] = n
        }

        // Heading rows: those marked to repeat, or (tidy) a long table's first row that looks like one.
        var headRows = rows.takeWhile { it.kid("trPr")?.flag("tblHeader") == true }.size
        if (headRows == 0 && options.tidy && rows.size >= 8 && looksLikeHeading(rows[0], rows[1])) headRows = 1

        val sb = StringBuilder()
        val tableCss = StringBuilder("table-layout:fixed;border-collapse:collapse;width:${fmt(effWidth)}pt;")
        when (jc) {
            "center" -> tableCss.append("margin-left:auto;margin-right:auto;")
            "right", "end" -> tableCss.append("margin-left:auto;")
            else -> if (indent != 0.0) tableCss.append("margin-left:${fmt(indent)}pt;")
        }
        tblPr?.kid("shd")?.let(::shadingColor)?.let { tableCss.append("background-color:$it;") }
        if (zoom < 1.0) sb.append("<div class=\"fit\" data-z=\"${fmt(zoom)}\" style=\"zoom:${fmt(zoom)}\">")
        if (tblPr?.flag("bidiVisual") == true) tableCss.append("direction:rtl;")
        sb.append("<table style=\"").append(tableCss).append("\"><colgroup>")
        for (cw in colW) sb.append("<col style=\"width:${fmt(cw * colScale)}pt\">")
        sb.append("</colgroup>")

        val bandRows = ts.props.bandRows ?: 1
        val bandCols = ts.props.bandCols ?: 1
        for ((ri, tr) in rows.withIndex()) {
            if (ri == 0 && headRows > 0) sb.append("<thead>")
            if (ri == headRows) sb.append("<tbody>")
            val trPr = tr.kid("trPr")
            val rowCss = StringBuilder()
            if (options.tidy || trPr?.flag("cantSplit") == true) rowCss.append("break-inside:avoid;")
            trPr?.kid("trHeight")?.let { th -> twips(th.num("val"))?.takeIf { it > 0 }?.let { rowCss.append("height:${fmt(it)}pt;") } }
            sb.append("<tr")
            if (rowCss.isNotEmpty()) sb.append(" style=\"").append(rowCss).append('"')
            sb.append('>')
            val cells = cellsByRow[ri]
            val before = trPr?.kv("gridBefore")?.toIntOrNull() ?: 0
            if (before > 0) sb.append("<td colspan=\"$before\" style=\"border:none\"></td>")
            val isFirstRow = ri < maxOf(headRows, 1) && firstRowOn
            val isLastRow = ri == rows.lastIndex && lastRowOn
            for (c in cells) {
                if (c.vMerge == "continue" && rowspans.keys.any { it.second == c.col && it.first < ri && it.first + rowspans[it]!! > ri }) continue
                val tcPr = c.tc.kid("tcPr")
                // Conditional formatting from the table style, in Word's order of precedence.
                val parts = ArrayList<TableStylePart>()
                val bodyRow = ri - (if (firstRowOn) 1 else 0)
                if (vBand && !(firstColOn && c.col == 0) && !(lastColOn && c.col + c.span == columns)) {
                    val bc = c.col - (if (firstColOn) 1 else 0)
                    ts.parts[if ((bc / bandCols) % 2 == 0) "band1Vert" else "band2Vert"]?.let { parts += it }
                }
                if (hBand && !isFirstRow && !isLastRow && bodyRow >= 0) ts.parts[if ((bodyRow / bandRows) % 2 == 0) "band1Horz" else "band2Horz"]?.let { parts += it }
                if (firstColOn && c.col == 0) ts.parts["firstCol"]?.let { parts += it }
                if (lastColOn && c.col + c.span == columns) ts.parts["lastCol"]?.let { parts += it }
                if (isFirstRow) ts.parts["firstRow"]?.let { parts += it }
                if (isLastRow) ts.parts["lastRow"]?.let { parts += it }
                if (isFirstRow && firstColOn && c.col == 0) ts.parts["nwCell"]?.let { parts += it }
                if (isFirstRow && lastColOn && c.col + c.span == columns) ts.parts["neCell"]?.let { parts += it }
                if (isLastRow && firstColOn && c.col == 0) ts.parts["swCell"]?.let { parts += it }
                if (isLastRow && lastColOn && c.col + c.span == columns) ts.parts["seCell"]?.let { parts += it }

                var cellPara = ts.para
                var cellRun = ts.run
                var shade = ts.props.cellShading
                var condBorders: Map<String, Border> = emptyMap()
                var tableBorders = tblBorders
                for (pt in parts) {
                    cellPara = cellPara.with(pt.para)
                    cellRun = cellRun.with(pt.run)
                    pt.cellShading?.let { shade = it }
                    pt.cellBorders?.let { condBorders = condBorders + it }
                    pt.tableBorders?.let { tableBorders = tableBorders + it }
                }
                tcPr?.kid("shd")?.let(::shadingColor)?.let { shade = it }
                val own = tcPr?.kid("tcBorders")?.let(::bordersOf).orEmpty()
                val rs = rowspans[ri to c.col] ?: 1
                val top = own["top"] ?: condBorders["top"] ?: if (ri == 0) tableBorders["top"] else tableBorders["insideH"]
                val bottom = own["bottom"] ?: condBorders["bottom"] ?: if (ri + rs - 1 == rows.lastIndex) tableBorders["bottom"] else tableBorders["insideH"]
                val left = own["left"] ?: condBorders["left"] ?: if (c.col == 0) tableBorders["left"] else tableBorders["insideV"]
                val right = own["right"] ?: condBorders["right"] ?: if (c.col + c.span >= columns) tableBorders["right"] else tableBorders["insideV"]
                val margins = defMargins + (tcPr?.kid("tcMar")?.let(::marginsOf).orEmpty())
                val css = StringBuilder()
                css.append("padding:${fmt(margins["top"] ?: 0.0)}pt ${fmt(margins["right"] ?: 5.4)}pt ${fmt(margins["bottom"] ?: 0.0)}pt ${fmt(margins["left"] ?: 5.4)}pt;")
                css.append("border-top:${top?.css() ?: "none"};border-bottom:${bottom?.css() ?: "none"};border-left:${left?.css() ?: "none"};border-right:${right?.css() ?: "none"};")
                shade?.let { css.append("background-color:$it;") }
                when (tcPr?.kv("vAlign")) {
                    "center" -> css.append("vertical-align:middle;")
                    "bottom" -> css.append("vertical-align:bottom;")
                    else -> css.append("vertical-align:top;")
                }
                if (tcPr?.flag("noWrap") == true) css.append("white-space:nowrap;")
                val cw = (c.col until minOf(c.col + c.span, colW.size)).sumOf { colW[it] } * colScale
                val inner = (cw - (margins["left"] ?: 5.4) - (margins["right"] ?: 5.4)).coerceAtLeast(12.0)
                val tag = if (ri < headRows) "th" else "td"
                sb.append('<').append(tag)
                if (c.span > 1) sb.append(" colspan=\"${c.span}\"")
                if (rs > 1) sb.append(" rowspan=\"$rs\"")
                sb.append(" style=\"").append(css).append("\">")
                val blocks = blocks(c.tc, Ctx(inner, cellPara, cellRun))
                serialize(blocks, sb)
                sb.append("</").append(tag).append('>')
            }
            val after = trPr?.kv("gridAfter")?.toIntOrNull() ?: 0
            if (after > 0) sb.append("<td colspan=\"$after\" style=\"border:none\"></td>")
            sb.append("</tr>")
            if (ri == headRows - 1) sb.append("</thead>")
        }
        if (rows.size > headRows) sb.append("</tbody>")
        sb.append("</table>")
        if (zoom < 1.0) sb.append("</div>")
        return sb.toString()
    }

    /** A first row that is all bold, or shaded unlike the row under it: a heading row. */
    private fun looksLikeHeading(first: Element, second: Element): Boolean {
        fun shade(tr: Element) = tr.kids("tc").map { it.kid("tcPr")?.kid("shd")?.let(::shadingColor) }
        val s1 = shade(first)
        if (s1.isNotEmpty() && s1.all { it != null && it != "#ffffff" } && s1 != shade(second)) return true
        val runs = first.findAll("r").filter { r -> r.kids("t").any { !it.textContent.isNullOrBlank() } }
        if (runs.isNotEmpty() && runs.all { r -> r.kid("rPr")?.flag("b") == true }) return true
        // Plain labels over figures: "No. | Name | Amount" above "1 | Asha | 120.00".
        val number = Regex("^[\\p{Sc}+-]?[\\d.,/:%-]+\\p{Sc}?$")
        val t1 = first.kids("tc").map { it.allText().trim() }
        val t2 = second.kids("tc").map { it.allText().trim() }
        return t1.size == t2.size && t1.size >= 2 && t1.all { it.isNotEmpty() && it.length <= 40 && !number.matches(it) } &&
            t2.any { number.matches(it) }
    }

    // ---- serialising blocks ----

    /** Drops blank paragraphs and breaks at the very end: they would only add an empty page. */
    private fun trimEnd(blocks: MutableList<Block>) {
        while (blocks.isNotEmpty()) {
            val last = blocks.last()
            if (last is Para && last.empty && last.box == null) blocks.removeAt(blocks.lastIndex) else break
        }
        val last = blocks.lastOrNull() as? Para ?: return
        // A page break at the end of the last paragraph.
        if (last.pieces.size > 1 && visibleEmpty(last.pieces.last().first)) last.pieces = last.pieces.dropLast(1)
    }

    /**
     * Writes [blocks]. Returns the kind of a break left at the very end ("page", "column") that
     * wasn't written, for the caller to decide on (a section that starts a new page anyway
     * needs no second break).
     */
    private fun serialize(blocks: List<Block>, out: StringBuilder): String? {
        // Word's "don't add space between paragraphs of the same style".
        for (i in blocks.indices) {
            val p = blocks[i] as? Para ?: continue
            if (!p.contextual) continue
            (blocks.getOrNull(i - 1) as? Para)?.let { if (it.styleId == p.styleId) p.before = 0.0 }
            (blocks.getOrNull(i + 1) as? Para)?.let { if (it.styleId == p.styleId) p.after = 0.0 }
        }
        for (i in 1 until blocks.size) {
            val p = blocks[i - 1] as? Para ?: continue
            val next = blocks[i] as? Para ?: continue
            if (p.box != null && p.box == next.box && next.breakBefore == null) {
                p.goesOn = true
                next.follows = true
            }
        }
        var pending: String? = null
        for (b in blocks) {
            when (b) {
                is Raw -> {
                    val brk = b.breakBefore ?: pending
                    pending = null
                    if (brk != null) out.append("<div style=\"break-before:$brk\"></div>")
                    out.append(b.html)
                }
                is Para -> pending = writePara(b, b.breakBefore ?: pending, out)
            }
        }
        return pending
    }

    /**
     * One paragraph, split into pieces at its page and column breaks. A break at the start of a
     * paragraph moves the whole paragraph; one at its end moves what follows (returned). Two
     * breaks with nothing between them make one break, not a blank page.
     */
    private fun writePara(b: Para, breakBefore: String?, out: StringBuilder): String? {
        val pieces = b.pieces
        val visible = if (pieces.size == 1) listOf(0) else pieces.indices.filter { !visibleEmpty(pieces[it].first) || it == 0 && b.free.isNotEmpty() }
        if (visible.isEmpty()) return pieces.last().second ?: breakBefore
        for ((n, idx) in visible.withIndex()) {
            val (html, kind) = pieces[idx]
            val brk = if (n == 0) (if (idx == 0) breakBefore else kind ?: breakBefore) else kind
            val css = LinkedHashMap(b.css)
            if (brk != null) css["break-before"] = brk
            if (idx != 0) css.remove("text-indent")
            if (n != 0) css.remove("border-top")
            if (n != visible.lastIndex) css.remove("border-bottom")
            // Between paragraphs in one box there is no line and no gap in the sides.
            if (n == 0 && b.follows) {
                css.remove("border-top")
                css.remove("padding-top")
                b.between?.let { css["border-top"] = it }
            }
            if (n == visible.lastIndex && b.goesOn) {
                css.remove("border-bottom")
                css.remove("padding-bottom")
            }
            // Space before as a margin (dropped at the top of a page, as in Word); space after as
            // padding, so the two add up between paragraphs as they do in Word.
            if (n == 0 && b.before > 0) css[if (b.follows) "padding-top" else "margin-top"] = fmt(b.before) + "pt"
            if (n == visible.lastIndex && b.after > 0) css[if (b.useMargins && !b.goesOn) "margin-bottom" else "padding-bottom"] = fmt(b.after) + "pt"
            // A table in a text box would end a <p>.
            val tag = if (b.tag == "p" && ("<table" in html || "<table" in b.free)) "div" else b.tag
            out.append('<').append(tag)
            if (tag == "div") out.append(" class=\"bp\"")
            if (css.isNotEmpty()) out.append(" style=\"").append(css.entries.joinToString("") { "${it.key}:${it.value};" }).append('"')
            out.append(b.attrs).append('>')
            if (n == 0) out.append(b.free)
            out.append(html)
            // An empty line still takes a line's height.
            if (visibleEmpty(html) && !html.endsWith("<br>")) out.append("<br>")
            out.append("</").append(tag).append('>')
        }
        return if (visible.last() != pieces.lastIndex) pieces.last().second else null
    }

    // ---- notes, headers, footers ----

    private fun notesOf(kind: String, tag: String): Map<String, Element> {
        val rel = docRels.values.firstOrNull { it.kind == kind } ?: return emptyMap()
        val root = pkg.xml(rel.target) ?: return emptyMap()
        return root.kids(tag).filter { it.attr("type") == null || it.attr("type") == "normal" }
            .mapNotNull { n -> n.attr("id")?.let { it to n } }.toMap()
    }

    private fun coreTitle(): String? {
        val core = pkg.rels("").values.firstOrNull { it.kind == "core-properties" }?.target ?: "docProps/core.xml"
        return pkg.xml(core)?.kid("title")?.textContent?.trim()?.takeIf { it.isNotEmpty() }
    }

    private class Logo(val url: String, val w: Double, val h: Double)

    /** One thing printed in a page margin: text with page counters, and maybe a picture. */
    private class Slot(val content: StringBuilder = StringBuilder(), var image: Logo? = null, var css: String = "", var hasText: Boolean = false) {
        var lines = 0
        var size = 0.0
    }

    /** The line across a header or footer, and the points above that; there is room for one in each. */
    private val rules = java.util.IdentityHashMap<Map<String, Slot>, Pair<Border, Double>>()

    /** About how high a header or footer is, in points. */
    private fun heightOf(slots: Map<String, Slot>): Double = slots.values.maxOfOrNull { s -> maxOf(s.lines * s.size * 1.25, s.image?.let { it.h * shrink(slots, it) + 3 } ?: 0.0) } ?: 0.0

    /** How much smaller a header's picture gets: the whole width for one that stands alone, and never higher than two inches. */
    private fun shrink(slots: Map<String, Slot>, image: Logo): Double = minOf(1.0, page.textWidth * (if (slots.size == 1) 1.0 else 0.45) / image.w, 150 / image.h)

    /**
     * A header or footer part as up to three margin boxes (left, centre, right). Tabs split a
     * line the way Word's Header style does (centre stop, right stop); a table's cells go left,
     * centre, right.
     */
    private fun marginSlots(partPath: String?): MutableMap<String, Slot> {
        partPath ?: return LinkedHashMap()
        val root = pkg.xml(partPath) ?: return LinkedHashMap()
        val rels = pkg.rels(partPath)
        val slots = LinkedHashMap<String, Slot>()
        fun slot(name: String) = slots.getOrPut(name) { Slot() }

        fun paraInto(p: Element, place: String?) {
            val res = resolve(p.kid("pPr"), Ctx(page.textWidth))
            fun ruled(side: String) = res.p.borders?.get(side)?.takeUnless { it.none }?.let { rules[slots] = it to heightOf(slots) }
            ruled("top")
            // A page number that Word put on the right is a paragraph in a frame there.
            val fixed = place ?: p.kid("pPr")?.kid("framePr")?.attr("xAlign")?.let { when (it) { "right", "outside" -> "right"; "center" -> "center"; else -> null } }
            val segs = ArrayList<StringBuilder>().apply { add(StringBuilder()) }
            /** Pictures, the side they stand on if they aren't in the line, and after how many tabs they come. */
            val images = ArrayList<Triple<Logo, String?, Int>>()
            val boxes = ArrayList<Pair<Element, String?>>()
            fun drawing(d: Element) {
                val ext = d.find("extent")
                val old = d.find("shape")?.attr("style").orEmpty()
                val w = emu(ext?.num("cx")) ?: vmlStyle(old)["width"] ?: return
                val h = emu(ext?.num("cy")) ?: vmlStyle(old)["height"] ?: return
                val anchor = d.kid("anchor")
                // Where something that isn't in the line stands: left, right or between.
                val side = anchor?.let { (across(it, w, page.textWidth) + w / 2) / page.textWidth }?.let { if (it < 0.36) "left" else if (it > 0.64) "right" else "center" }
                d.find("txbxContent")?.let { boxes += it to side }
                val target = (d.find("blip")?.attr("embed") ?: d.find("imagedata")?.attr("id"))?.let { rels[it] }?.takeIf { !it.external }?.target ?: return
                val behind = anchor?.attr("behindDoc") in ON || (vmlProps(old)["z-index"]?.toIntOrNull() ?: 0) < 0
                if (behind && isBackground(w, h)) { notes += BACKGROUND; return }
                val url = mediaUrl(target)
                if (url == null) unsupportedPictures++ else if (w > 0 && h > 0) images += Triple(Logo(url, w, h), side, segs.lastIndex)
            }
            var any = false
            val stack = ArrayDeque<Field>()
            var firstRun: RunProps? = null
            fun walk(e: Element) {
                for (k in e.kids()) when (k.ln) {
                    "r" -> {
                        if (firstRun == null && k.kids("t").any { !it.textContent.isNullOrBlank() }) {
                            firstRun = res.styleRun.with(RunProps.of(k.kid("rPr"))?.let { d -> d.styleId?.let { styles.character(it) }?.with(d) ?: d })
                        }
                        for (c in k.kids()) when (c.ln) {
                            "fldChar" -> when (c.attr("fldCharType")) {
                                "begin" -> stack.addLast(Field())
                                "separate" -> stack.lastOrNull()?.let { f ->
                                    f.result = true
                                    val name = f.instr.toString().trim().substringBefore(' ').uppercase()
                                    if (name == "PAGE") { segs.last().append(" counter(page) "); any = true; hasOwnPageNumbers = true; f.link = "skip" }
                                    if (name == "NUMPAGES" || name == "SECTIONPAGES") { segs.last().append(" counter(pages) "); any = true; f.link = "skip" }
                                }
                                "end" -> stack.removeLastOrNull()?.let { f ->
                                    if (!f.result) {
                                        val name = f.instr.toString().trim().substringBefore(' ').uppercase()
                                        if (name == "PAGE") { segs.last().append(" counter(page) "); any = true; hasOwnPageNumbers = true }
                                        if (name == "NUMPAGES" || name == "SECTIONPAGES") { segs.last().append(" counter(pages) "); any = true }
                                    }
                                }
                            }
                            "instrText" -> stack.lastOrNull()?.takeIf { !it.result }?.instr?.append(c.textContent ?: "")
                            else -> {
                                if (stack.any { !it.result || it.link == "skip" }) continue
                                when (c.ln) {
                                    "t" -> c.textContent?.takeIf { it.isNotEmpty() }?.let { segs.last().append(' ').append(cssString(it)).append(' '); any = true }
                                    "tab", "ptab" -> segs += StringBuilder()
                                    "br", "cr" -> segs.last().append(" \"\\A\" ")
                                    "drawing", "pict" -> drawing(c)
                                    "AlternateContent" -> alternate(c)?.kids()?.forEach { if (it.ln == "drawing" || it.ln == "pict") drawing(it) }
                                }
                            }
                        }
                    }
                    "fldSimple" -> {
                        val name = k.attr("instr").orEmpty().trim().substringBefore(' ').uppercase()
                        when (name) {
                            "PAGE" -> { segs.last().append(" counter(page) "); any = true; hasOwnPageNumbers = true }
                            "NUMPAGES", "SECTIONPAGES" -> { segs.last().append(" counter(pages) "); any = true }
                            else -> walk(k)
                        }
                    }
                    "hyperlink", "ins", "smartTag", "sdt", "sdtContent", "customXml", "AlternateContent", "Choice" -> walk(k)
                    else -> {}
                }
            }
            walk(p)
            val nonEmpty = segs.map { it.toString().trim() }
            val font = firstRun ?: res.styleRun
            val css = StringBuilder()
            val fcss = LinkedHashMap<String, String>()
            fontCss(font, fcss, nonEmpty.joinToString(""))
            // The bar or the shape that white letters stand on isn't drawn here.
            fcss["color"]?.let { fcss["color"] = onPaper(it) }
            fcss.forEach { (k, v) -> css.append(k).append(':').append(v).append(';') }
            for ((box, side) in boxes) box.findAll("p").forEach { paraInto(it, place ?: side) }
            if (!any && images.isEmpty()) {
                ruled("bottom")
                return
            }
            val names: List<String> = when {
                fixed != null -> listOf(fixed)
                nonEmpty.size == 1 -> listOf(when (res.p.align) { "center" -> "center"; "right", "end" -> "right"; else -> "left" })
                nonEmpty.size == 2 -> {
                    // "A<tab>B": B goes where the first tab stop says (Word's Header style: centre).
                    val stop = res.p.tabStops().firstOrNull()
                    listOf("left", if (stop?.align == "center") "center" else "right")
                }
                else -> listOf("left", "center", "right")
            }
            for ((i, seg) in nonEmpty.withIndex()) {
                if (seg.isEmpty()) continue
                val s = slot(names.getOrElse(i) { "right" })
                if (s.content.isNotEmpty()) s.content.append(" \"\\A\" ")
                s.content.append(seg)
                s.hasText = true
                s.lines += seg.split("\"\\A\"").size
                s.size = maxOf(s.size, font.sizePt ?: 11.0)
                if (s.css.isEmpty()) s.css = css.toString()
            }
            for ((image, side, tabs) in images) slot(fixed ?: side ?: names.getOrElse(tabs) { "right" }).let { if (it.image == null) it.image = image }
            ruled("bottom")
        }

        /** Cells go left, in the middle and right; a table in one of them stands where that does. */
        fun tableInto(table: Element, place: String?) {
            val rows = table.kids("tr").map { it.kids("tc") }
            fun isEmpty(cell: Element) = listOf("t", "blip", "imagedata", "fldSimple", "instrText").none { name -> cell.findAll(name).any { name != "t" || !it.textContent.isNullOrBlank() } }
            val names = when {
                // Reports put everything into the first cell, with an empty one beside it.
                rows.isNotEmpty() && rows.all { row -> row.drop(1).all(::isEmpty) } -> emptyList()
                rows[0].size == 2 -> listOf("left", "right")
                else -> listOf("left", "center", "right")
            }
            for (row in rows) row.forEachIndexed { i, cell ->
                val at = place ?: if (names.isEmpty()) null else names.getOrElse(i) { "right" }
                for (k in cell.kids()) when (k.ln) { "p" -> paraInto(k, at); "tbl" -> tableInto(k, at) }
            }
        }

        currentRels = rels
        try {
            for (k in root.kids()) when (k.ln) {
                "p" -> paraInto(k, null)
                "tbl" -> tableInto(k, null)
                "sdt" -> k.kid("sdtContent")?.kids("p")?.forEach { paraInto(it, null) }
            }
        } finally {
            currentRels = null
        }
        return slots
    }

    /** The rules for the paper, its margins and what stands in them. */
    private fun pageCss(sect: Element?): String {
        val b = StringBuilder()
        fun ref(kind: String, type: String): String? {
            val id = sect?.kids("${kind}Reference")?.firstOrNull { (it.attr("type") ?: "default") == type }?.attr("id") ?: return null
            return docRels[id]?.target
        }
        val titlePg = sect?.flag("titlePg") == true
        val evenOdd = settings?.flag("evenAndOddHeaders") == true
        val head = marginSlots(ref("header", "default"))
        val foot = marginSlots(ref("footer", "default"))
        val headFirst = if (titlePg) marginSlots(ref("header", "first")) else null
        val footFirst = if (titlePg) marginSlots(ref("footer", "first")) else null
        val headEven = if (evenOdd) marginSlots(ref("header", "even")) else null
        val footEven = if (evenOdd) marginSlots(ref("footer", "even")) else null

        // Word pushes the text away from a header or footer higher than its margin, unless that is negative.
        fun room(side: String, margin: Double, edge: Double, vararg slots: Map<String, Slot>?): Double {
            val high = slots.maxOf { it?.let(::heightOf) ?: 0.0 }
            return if (high <= 0 || (sect?.kid("pgMar")?.num(side) ?: 0.0) < 0) margin else maxOf(margin, minOf(page.heightPt / 3, edge + high))
        }
        val told = page
        page = told.copy(top = room("top", told.top, told.header, head, headEven), bottom = room("bottom", told.bottom, told.footer, foot, footEven))
        firstTop = if (titlePg) room("top", told.top, told.header, headFirst) else page.top
        val firstBottom = room("bottom", told.bottom, told.footer, footFirst)
        b.append("@page{size:${fmt(page.widthPt)}pt ${fmt(page.heightPt)}pt;margin:${fmt(page.top)}pt ${fmt(page.printRight)}pt ${fmt(page.bottom)}pt ${fmt(page.printLeft)}pt;")

        // "Page 1 of 3" where the document has no page number of its own.
        if (options.pageNumbers && !hasOwnPageNumbers) {
            for (m in listOfNotNull(foot, footFirst, footEven)) {
                val name = listOf("center", "right", "left").firstOrNull { m[it] == null } ?: continue
                m[name] = Slot(StringBuilder("\"Page \" counter(page) \" of \" counter(pages)"), css = "font-family:sans-serif;font-size:9pt;color:#444;", hasText = true)
            }
        }

        fun boxes(slots: Map<String, Slot>?, top: Boolean, all: Boolean) {
            val rule = slots?.let { rules[it] }
            val names = listOf("left", "center", "right")
            val filled = names.filter { slots?.get(it) != null }
            // For a line across, the boxes have to be as wide as the page together: beside one in the middle that takes both others.
            val shown = if (rule == null) filled else if (filled.isEmpty()) listOf("center") else if ("center" in filled) names else filled
            for (name in names) {
                val box = "@${if (top) "top" else "bottom"}-$name"
                if (name !in shown) { if (all) b.append("$box{content:none}"); continue }
                val s = slots?.get(name) ?: Slot()
                b.append(box).append('{')
                b.append("content:").append(if (s.hasText) s.content.toString().trim() else "\"\"").append(';')
                b.append(s.css)
                b.append("white-space:pre-wrap;text-align:$name;")
                // The boxes span the widened page area: inset them back to the document's margins.
                var padLeft = if (name == "left") page.reachLeft else 0.0
                var padRight = if (name == "right") page.reachRight else 0.0
                if (top) b.append("vertical-align:top;padding-top:${fmt(page.header)}pt;") else b.append("vertical-align:bottom;padding-bottom:${fmt(page.footer)}pt;")
                val behind = ArrayList<String>()
                rule?.let { (line, above) ->
                    val y = if (top) page.header + above else page.footer + heightOf(slots.orEmpty()) - above
                    behind += line.layer(if (name == shown.first()) page.reachLeft else 0.0, if (name == shown.last()) page.reachRight else 0.0, if (top) "top" else "bottom", y)
                }
                s.image?.let { image ->
                    val k = shrink(slots.orEmpty(), image)
                    val iw = image.w * k
                    val ih = image.h * k
                    val pos = if (top) "top ${fmt(page.header)}pt" else "bottom ${fmt(page.footer)}pt"
                    val across = when (name) { "left" -> "left ${fmt(padLeft)}pt"; "right" -> "right ${fmt(padRight)}pt"; else -> "center" }
                    behind += "url(https://printjet.local${image.url}) no-repeat $across $pos/${fmt(iw)}pt ${fmt(ih)}pt"
                    if (!s.hasText) b.append("min-width:${fmt(iw + padLeft + padRight)}pt;min-height:${fmt(ih)}pt;")
                    else if (name == "left") padLeft += iw + 6 else if (name == "right") padRight += iw + 6
                }
                if (behind.isNotEmpty()) b.append("background:").append(behind.joinToString(",")).append(';')
                if (padLeft > 0) b.append("padding-left:${fmt(padLeft)}pt;")
                if (padRight > 0) b.append("padding-right:${fmt(padRight)}pt;")
                b.append('}')
            }
        }
        boxes(head, top = true, all = false)
        boxes(foot, top = false, all = false)
        b.append('}')
        if (titlePg) {
            b.append("@page:first{")
            if (firstTop != page.top) b.append("margin-top:${fmt(firstTop)}pt;")
            if (firstBottom != page.bottom) b.append("margin-bottom:${fmt(firstBottom)}pt;")
            boxes(headFirst, top = true, all = true)
            boxes(footFirst, top = false, all = true)
            b.append('}')
        }
        if (evenOdd) {
            b.append("@page:left{")
            boxes(headEven, top = true, all = true)
            boxes(footEven, top = false, all = true)
            b.append('}')
        }
        return b.toString()
    }

    // ---- stylesheet ----

    private fun baseCss(): String {
        val dr = styles.defaultRun.with(styles.paragraph(defaultParaStyle).second)
        val bodyFont = fontName(dr)?.let { WordFonts.alias(it)?.let { a -> fontsUsed += a }; WordFonts.css(it) } ?: "sans-serif"
        val size = dr.sizePt ?: 11.0
        return "html{-webkit-text-size-adjust:none;text-size-adjust:none;-webkit-print-color-adjust:exact;print-color-adjust:exact;background:#fff}" +
            // On screen the text column is exactly as wide as on paper, so tab stops measured
            // there hold when the page is printed.
            "body{margin:0;padding:0 ${fmt(page.reachRight)}pt 0 ${fmt(page.reachLeft)}pt;width:${fmt(page.textWidth)}pt;color:#000;font-family:$bodyFont;font-size:${fmt(size)}pt;" +
            "white-space:pre-wrap;overflow-wrap:break-word;widows:2;orphans:2;font-kerning:normal;text-rendering:geometricPrecision}" +
            "@media print{body{width:auto}}" +
            "p,h1,h2,h3,h4,h5,h6{margin:0;font-size:inherit;font-weight:normal;}" +
            "h1,h2,h3,h4,h5,h6{break-after:avoid}" +
            "a{color:inherit;text-decoration:inherit}" +
            "img{max-width:100%;vertical-align:baseline}" +
            "table{border-spacing:0;margin:0}td,th{text-align:inherit;font-weight:inherit;overflow-wrap:break-word}" +
            "td>p,th>p{white-space:pre-wrap}" +
            "thead{display:table-header-group}" +
            Fitted.tabs(defaultTab) +
            ".n{white-space:pre}" +
            ".bp{display:block}" +
            // Text boxes are written inside a paragraph, but don't look like it.
            ".tb{position:relative;isolation:isolate;box-sizing:border-box;vertical-align:top;text-indent:0;text-align:start;direction:ltr;line-height:normal;font-weight:normal;font-style:normal;color:#000}" +
            // What stands free of the text, and the pieces of a group.
            ".at{float:left;position:relative;width:0;height:0;text-indent:0}.at>span,.g>span{position:absolute;width:max-content;line-height:0}.at>span>*,.g>span>*{vertical-align:top!important}.at svg,.at .pic{max-width:100%}" +
            ".sec{display:flow-root}" +
            ".notes{margin-top:12pt;font-size:0.9em}.notes hr{border:none;border-top:0.5pt solid #000;width:33%;margin:0 0 6pt}" +
            ".mathp{display:block;text-align:center;margin:3pt 0}" +
            "math{font-size:1.05em}" +
            ".chunk{white-space:normal}.chunk img{max-width:100%;height:auto}.chunk table{max-width:100%}"
    }

    private fun fontFaces(): String = WordFonts.faces(fontsUsed)

    companion object {
        /** Marks a page or column break inside a paragraph's HTML, split out when it's written. */
        private const val BREAK_MARK = "\u0001"

        private const val BACKGROUND = "A background picture behind the text was left out."

        /** What is seen in a paragraph without words. */
        private val SEEN = Regex("<(?:img|math|svg)\\b|class=\"(?:tb|pic)\\b")

        /** The tags of blocks, and their class. */
        private val BLOCK = Regex("</(?:p|h[1-6]|div)>|<(?:p|h[1-6]|div)\\b(?: class=\"([^\"]*)\")?")

        private val VML = listOf("shape", "rect", "roundrect", "line", "oval")
        private val ON = setOf("1", "true", "t")

        /** The room around the text of a box, clockwise from the top, where the file says nothing. */
        private val USUAL_INSETS = listOf(3.6, 7.2, 3.6, 7.2)

        fun esc(s: String): String {
            val b = StringBuilder(s.length + 16)
            for (c in s) when (c) {
                '<' -> b.append("&lt;")
                '>' -> b.append("&gt;")
                '&' -> b.append("&amp;")
                '\u0001' -> {}
                else -> b.append(c)
            }
            return b.toString()
        }

        fun escAttr(s: String): String = esc(s).replace("\"", "&quot;")

        /**
         * [s] as a quoted CSS string, for text inside a <style> element (headers and footers
         * drawn in the page margins). "<" and ">" are escaped too, so the text can't close the
         * style element and start markup of its own; control characters are written as escapes.
         */
        fun cssString(s: String): String {
            val b = StringBuilder(s.length + 8).append('"')
            for (c in s) when {
                c == '\\' -> b.append("\\\\")
                c == '"' -> b.append("\\\"")
                c == '\n' -> b.append("\\A ")
                c == '\u0001' -> {}
                c == '<' || c == '>' || c < ' ' || c == '\u007f' -> b.append('\\').append(Integer.toHexString(c.code)).append(' ')
                else -> b.append(c)
            }
            return b.append('"').toString()
        }

        /** Links kept in the PDF: web, mail, phone and places in the document only. */
        fun safeHref(h: String): String? {
            val t = h.trim()
            if (t.startsWith("#")) return t
            val scheme = t.substringBefore(':', "").lowercase()
            return if (scheme in setOf("http", "https", "mailto", "tel")) t else null
        }
    }
}

/** A problem worth showing to the person as it is. */
class WordException(message: String) : IllegalStateException(message)
