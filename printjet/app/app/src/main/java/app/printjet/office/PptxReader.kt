package app.printjet.office

import app.printjet.word.DocxHtml.Companion.esc
import app.printjet.word.DocxHtml.Companion.escAttr
import app.printjet.word.DocxPackage
import app.printjet.word.Rel
import app.printjet.word.Theme
import app.printjet.word.Turn
import app.printjet.word.WordException
import app.printjet.word.WordFonts
import app.printjet.word.WordHtml
import app.printjet.word.WordSymbols
import app.printjet.word.attr
import app.printjet.word.emu
import app.printjet.word.find
import app.printjet.word.fmt
import app.printjet.word.kid
import app.printjet.word.kids
import app.printjet.word.ln
import app.printjet.word.num
import kotlin.math.min
import org.w3c.dom.Element

/**
 * A PowerPoint file (.pptx, .ppsx, .potx) as one web page: its slides under each other, a page of
 * paper for each. Text boxes, pictures, tables, lines, common shapes, groups and SmartArt stand
 * where the file puts them, with what they inherit from the slide's layout and master. Left out:
 * charts, shadows and other effects, animations, notes and comments.
 */
internal class PptxReader(private val pkg: DocxPackage, private val going: () -> Unit = {}) {

    private val main = pkg.documentPath
    private val show = pkg.xml(main) ?: throw WordException("This PowerPoint file is damaged and can't be opened.")
    private val width = emu(show.kid("sldSz")?.num("cx"))?.coerceIn(72.0, 4000.0) ?: 720.0
    private val height = emu(show.kid("sldSz")?.num("cy"))?.coerceIn(72.0, 4000.0) ?: 540.0

    private val media = LinkedHashMap<String, String>()
    private val fonts = LinkedHashSet<String>()
    private val notes = LinkedHashSet<String>()
    private var ids = 0

    /** A master, a layout or a slide: its XML and where its links lead. */
    private inner class Part(val path: String) {
        val root: Element? = pkg.xml(path)
        val rels: Map<String, Rel> = pkg.rels(path)
        val tree: Element? = root?.kid("cSld")?.kid("spTree")
        fun target(kind: String): String? = rels.values.firstOrNull { it.kind == kind && !it.external }?.target

        /** The shape there that a placeholder of [type] and [idx] takes its place and style from. */
        fun placeholder(type: String?, idx: String?, exact: Boolean): Element? {
            val all = tree?.kids("sp").orEmpty().mapNotNull { sp -> sp.find("ph")?.let { sp to it } }
            val group = groupOf(type)
            return (all.firstOrNull { exact && idx != null && it.second.attr("idx") == idx }
                ?: all.firstOrNull { it.second.attr("type") == type }
                ?: all.firstOrNull { groupOf(it.second.attr("type")) == group && (!exact || group != "body") })?.first
        }
    }

    private class Master(val part: PptxReader.Part, val colors: OfficeColors, val theme: Theme)

    private val parts = HashMap<String, Part>()
    private val masters = HashMap<String, Master>()

    private fun part(path: String?): Part? = path?.let { parts.getOrPut(it) { Part(it) } }

    private fun master(path: String): Master = masters.getOrPut(path) {
        val part = part(path)!!
        val theme = part.target("theme")?.let(pkg::xml)
        val colors = OfficeColors(theme).mapped(names(part.root?.kid("clrMap")))
        Master(part, colors, Theme(theme))
    }

    /** What a master, a layout or a slide calls the theme's colours. */
    private fun names(map: Element?): Map<String, String> = map?.attributes?.let { a -> (0 until a.length).associate { a.item(it).nodeName to a.item(it).nodeValue } }.orEmpty()

    fun read(): WordHtml {
        val rels = pkg.rels(main)
        val slides = show.kid("sldIdLst")?.kids("sldId").orEmpty().mapNotNull { rels[(it.attributes.getNamedItemNS(RELS, "id") ?: it.attributes.getNamedItem("r:id"))?.nodeValue]?.target }
        if (slides.isEmpty()) throw WordException("There are no slides in this PowerPoint file.")
        val body = StringBuilder()
        slides.take(SlidePage.MAX_SLIDES).forEachIndexed { i, path ->
            going()
            body.append("<section class=\"slide\" aria-label=\"Slide ${i + 1}\"")
            val slide = Part(path)
            if (slide.tree == null) body.append("><p class=\"left\">This slide is damaged.</p>") else Slide(slide).write(body)
            body.append("</section>")
        }
        return SlidePage.document(body, width, height, fonts, notes.toList(), media, pkg.file)
    }

    /** Where shapes of a group stand on the slide: x * [sx] + [dx], in points. */
    private class Frame(val dx: Double = 0.0, val dy: Double = 0.0, val sx: Double = 1.0, val sy: Double = 1.0)

    private class Box(val x: Double, val y: Double, val w: Double, val h: Double, val turn: Double, val flipX: Boolean, val flipY: Boolean)

    private inner class Slide(private val slide: Part) {
        private val layout: Part? = part(slide.target("slideLayout"))
        private val master: Master? = layout?.target("slideMaster")?.let(::master)
        /** Dark slides of a light theme swap its colours by a list of names of their own. */
        private val colors = (master?.colors ?: OfficeColors(null)).let { usual ->
            listOf(slide, layout).firstNotNullOfOrNull { it?.root?.kid("clrMapOvr")?.kid("overrideClrMapping") }?.let { usual.mapped(names(it)) } ?: usual
        }
        private val theme = master?.theme ?: Theme(null)
        private var diagrams = slide.rels.values.filter { it.kind == "diagramDrawing" }.map { it.target }

        /** The part whose shapes are being written: its links and pictures are its own. */
        private var from: Part = slide

        fun write(out: StringBuilder) {
            val chain = listOfNotNull(slide, layout, master?.part)
            val back = chain.firstNotNullOfOrNull { p -> p.root?.kid("cSld")?.kid("bg")?.let { p to it } }
            var picture: String? = null
            back?.let { (p, bg) ->
                val pr = bg.kid("bgPr")
                val blip = pr?.kid("blipFill")?.kid("blip")?.attr("embed")
                picture = blip?.let { p.rels[it] }?.takeIf { !it.external }?.let { mediaUrl(it.target) }
                (if (pr != null) css(fill(pr)) else colors.ofDrawing(bg.kid("bgRef")))?.let { out.append(" style=\"background:").append(it).append('"') }
            }
            out.append('>').append(SlidePage.CLIP)
            picture?.let { out.append("<img alt=\"\" class=\"at\" style=\"left:0;top:0;width:100%;height:100%\" src=\"${SlidePage.ORIGIN}").append(it).append("\">") }
            val withMaster = slide.root?.attr("showMasterSp") != "0"
            if (withMaster && layout?.root?.attr("showMasterSp") != "0") master?.let { behind(it.part, out) }
            if (withMaster) layout?.let { behind(it, out) }
            from = slide
            tree(slide.tree!!, Frame(), out, 0)
            out.append("</div>")
        }

        /** What the master or the layout draws on each slide: all but its placeholders. */
        private fun behind(part: Part, out: StringBuilder) {
            from = part
            part.tree?.let { t -> for (k in t.kids()) if (k.find("ph") == null) shape(k, Frame(), out, 0) }
        }

        private fun tree(t: Element, frame: Frame, out: StringBuilder, depth: Int) {
            for (k in t.kids()) shape(k, frame, out, depth)
        }

        private fun shape(k: Element, frame: Frame, out: StringBuilder, depth: Int) {
            if (depth > SlidePage.MAX_DEPTH || k.kids().firstOrNull()?.kid("cNvPr")?.attr("hidden") in setOf("1", "true")) return
            when (k.ln) {
                "sp", "cxnSp" -> textShape(k, frame, out)
                "pic" -> picture(k, frame, out)
                "graphicFrame" -> graphic(k, frame, out, depth)
                "grpSp" -> {
                    val x = k.kid("grpSpPr")?.kid("xfrm")
                    val box = x?.let { box(it, frame) } ?: return tree(k, frame, out, depth + 1)
                    val inX = emu(x.kid("chOff")?.num("x")) ?: 0.0
                    val inY = emu(x.kid("chOff")?.num("y")) ?: 0.0
                    val inW = emu(x.kid("chExt")?.num("cx"))?.takeIf { it > 0 } ?: box.w
                    val inH = emu(x.kid("chExt")?.num("cy"))?.takeIf { it > 0 } ?: box.h
                    val sx = if (inW > 0) box.w / inW else 1.0
                    val sy = if (inH > 0) box.h / inH else 1.0
                    val turned = box.turn != 0.0 || box.flipX || box.flipY
                    if (turned) {
                        out.append("<div class=\"at\" style=\"").append(place(box)).append("\">")
                        tree(k, Frame(-inX * sx, -inY * sy, sx, sy), out, depth + 1)
                        out.append("</div>")
                    } else tree(k, Frame(box.x - inX * sx, box.y - inY * sy, sx, sy), out, depth + 1)
                }
                "AlternateContent" -> (k.kid("Fallback")?.takeIf { it.kids().isNotEmpty() } ?: k.kid("Choice"))?.let { tree(it, frame, out, depth + 1) }
            }
        }

        private fun box(xfrm: Element, f: Frame): Box? {
            val off = xfrm.kid("off") ?: return null
            val ext = xfrm.kid("ext") ?: return null
            return Box(
                (emu(off.num("x")) ?: 0.0) * f.sx + f.dx, (emu(off.num("y")) ?: 0.0) * f.sy + f.dy, (emu(ext.num("cx")) ?: 0.0) * f.sx, (emu(ext.num("cy")) ?: 0.0) * f.sy,
                (xfrm.num("rot") ?: 0.0) / 60000, xfrm.attr("flipH") in setOf("1", "true"), xfrm.attr("flipV") in setOf("1", "true")
            )
        }

        private fun place(b: Box, flips: Boolean = true) = buildString {
            append("left:${fmt(b.x)}pt;top:${fmt(b.y)}pt;width:${fmt(b.w)}pt;height:${fmt(b.h)}pt;")
            val turn = listOfNotNull("rotate(${fmt(b.turn)}deg)".takeIf { b.turn != 0.0 }, "scaleX(-1)".takeIf { flips && b.flipX }, "scaleY(-1)".takeIf { flips && b.flipY })
            if (turn.isNotEmpty()) append("transform:").append(turn.joinToString(" ")).append(';')
        }

        // ---- fills and lines ----

        private val paint = ShapePaint(colors) { ids++ }

        private fun fill(pr: Element) = paint.fill(pr)

        private fun css(f: Fill?): String? = f?.css

        /** The shape itself as an SVG behind its text. */
        private fun outline(k: Element, b: Box, out: StringBuilder) {
            out.append(paint.outline(k, b.w, b.h, Turn(0.0, b.flipX, b.flipY)))
        }

        // ---- text ----

        /** Where a text gets its style from, the nearest first: elements with lvl1pPr, lvl2pPr… in them. */
        private inner class Source(val lists: List<Element>, val bodies: List<Element>, /** What the shape's style says about the colour. */ val color: String?, val bold: Boolean = false) {
            fun body(name: String): String? = bodies.firstNotNullOfOrNull { it.attr(name) }
            fun level(n: Int): List<Element> = lists.mapNotNull { it.kid("lvl${n + 1}pPr") }
        }

        private fun textShape(k: Element, frame: Frame, out: StringBuilder) {
            val ph = k.kids().firstOrNull()?.find("ph")
            val type = ph?.attr("type")
            val above = if (ph == null) emptyList() else listOfNotNull(layout?.placeholder(type, ph.attr("idx"), exact = true), master?.part?.placeholder(type, null, exact = false))
            val pr = k.kid("spPr")
            val b = (listOf(k) + above).firstNotNullOfOrNull { it.kid("spPr")?.kid("xfrm")?.let { x -> box(x, frame) } } ?: return
            val body = k.kid("txBody")
            val hasText = body?.kids("p")?.any { p -> p.kids().any { it.ln == "r" || it.ln == "fld" } } == true
            out.append("<div class=\"at\" style=\"").append(place(b, flips = false)).append("\">")
            // A placeholder without a fill of its own has the layout's.
            val drawn = (listOf(k) + above).firstOrNull { s -> s.kid("spPr")?.kids().orEmpty().any { it.ln.endsWith("Fill") || it.ln == "ln" } || s.kid("style") != null } ?: k
            if (pr != null) {
                pr.kid("blipFill")?.kid("blip")?.attr("embed")?.let { image(it, null, out, "") }
                outline(drawn, b, out)
            }
            if (hasText) {
                val styles = master?.part?.root?.kid("txStyles")
                val usual = when (if (ph == null) null else groupOf(type)) { "title" -> styles?.kid("titleStyle"); "body" -> styles?.kid("bodyStyle"); else -> styles?.kid("otherStyle") }
                val source = Source(
                    (listOf(k) + above).mapNotNull { it.kid("txBody")?.kid("lstStyle") } + listOfNotNull(usual, show.kid("defaultTextStyle")),
                    (listOf(k) + above).mapNotNull { it.kid("txBody")?.kid("bodyPr") }, k.kid("style")?.kid("fontRef")?.let { colors.ofDrawing(it) }
                )
                text(body!!, source, out, drawn.kid("spPr")?.let { SlideShapes.textArea(it, b.w, b.h) })
            }
            out.append("</div>")
        }

        /** [area]: how far in from the top, right, bottom and left the text begins, in points. */
        private fun text(body: Element, s: Source, out: StringBuilder, area: List<Double>? = null) {
            fun inset(name: String, usual: Double) = fmt(emu(s.body(name)?.toDoubleOrNull()) ?: usual)
            out.append("<div class=\"text").append(if (s.body("wrap") == "none") " one" else "").append("\" style=\"").append(area?.let(SlidePage::inside).orEmpty()).append("padding:${inset("tIns", 3.6)}pt ${inset("rIns", 7.2)}pt ${inset("bIns", 3.6)}pt ${inset("lIns", 7.2)}pt;")
            when (s.body("anchor")) { "ctr" -> out.append("justify-content:center;"); "b" -> out.append("justify-content:flex-end;") }
            if (s.body("anchorCtr") == "1") out.append("align-items:center;")
            when (s.body("vert")) { "vert", "eaVert" -> out.append("writing-mode:vertical-rl;"); "vert270" -> out.append("writing-mode:vertical-rl;transform:rotate(180deg);") }
            out.append("\">")
            val fit = s.bodies.firstOrNull()?.kid("normAutofit")
            paragraphs(body, s, (fit?.num("fontScale") ?: 100000.0) / 100000, 1 - (fit?.num("lnSpcReduction") ?: 0.0) / 100000, out)
            out.append("</div>")
        }

        private fun paragraphs(body: Element, s: Source, scale: Double, tight: Double, out: StringBuilder) {
            val counts = IntArray(9)
            for (p in body.kids("p")) {
                val pPr = p.kid("pPr")
                val level = pPr?.attr("lvl")?.toIntOrNull()?.coerceIn(0, 8) ?: 0
                val chain = listOfNotNull(pPr) + s.level(level)
                fun <T> own(get: (Element) -> T?): T? = chain.firstNotNullOfOrNull(get)
                val runs = p.kids().filter { it.ln == "r" || it.ln == "fld" || it.ln == "br" }
                val size = ((runs.firstOrNull { it.ln != "br" }?.kid("rPr") ?: p.kid("endParaRPr"))?.num("sz") ?: chain.firstNotNullOfOrNull { it.kid("defRPr")?.num("sz") } ?: 1800.0) / 100 * scale
                val left = emu(own { it.num("marL") }) ?: 0.0
                val indent = emu(own { it.num("indent") }) ?: 0.0
                val css = StringBuilder("font-size:${fmt(size)}pt;")
                when (own { it.attr("algn") }) { "ctr" -> css.append("text-align:center;"); "r" -> css.append("text-align:right;"); "just", "dist" -> css.append("text-align:justify;") }
                if (left != 0.0) css.append("margin-inline-start:${fmt(left)}pt;")
                if (indent != 0.0) css.append("text-indent:${fmt(indent)}pt;")
                fun space(name: String): Double = own { it.kid(name) }?.let { e -> e.kid("spcPts")?.num("val")?.div(100) ?: e.kid("spcPct")?.num("val")?.let { it / 100000 * size * 1.2 } } ?: 0.0
                if (p !== body.kids("p").first()) space("spcBef").let { if (it > 0) css.append("padding-top:${fmt(it * scale)}pt;") }
                space("spcAft").let { if (it > 0) css.append("padding-bottom:${fmt(it * scale)}pt;") }
                val line = own { it.kid("lnSpc") }
                css.append("line-height:").append(line?.kid("spcPts")?.num("val")?.let { fmt(it / 100 * scale) + "pt" } ?: fmt(1.2 * tight * (line?.kid("spcPct")?.num("val") ?: 100000.0) / 100000)).append(';')
                out.append("<p style=\"").append(css).append('"').append(if (own { it.attr("rtl") } == "1") " dir=\"rtl\"" else "").append('>')

                val text = runs.any { it.ln != "br" && it.kid("t")?.textContent.orEmpty().isNotEmpty() }
                val bullet = own { e -> e.kids().firstOrNull { it.ln == "buNone" || it.ln == "buChar" || it.ln == "buAutoNum" || it.ln == "buBlip" } }
                for (deeper in level + 1..8) counts[deeper] = 0
                val mark = when (bullet?.ln) {
                    "buChar" -> WordSymbols.bullet(own { it.kid("buFont") }?.attr("typeface"), bullet.attr("char").orEmpty())
                    "buBlip" -> "•"
                    "buAutoNum" -> if (text) SlidePage.numbered(bullet.attr("type").orEmpty(), (bullet.attr("startAt")?.toIntOrNull() ?: 1) + counts[level]++) else null
                    else -> null
                }
                if (bullet?.ln != "buAutoNum") counts[level] = 0
                if (mark != null && text) {
                    out.append("<span class=\"b\" style=\"min-width:${fmt((-indent).coerceIn(0.0, 200.0))}pt;")
                    val first = runs.first { it.ln != "br" }
                    ((own { it.kid("buClr") }?.let { colors.ofDrawing(it) }) ?: runColor(first.kid("rPr"), chain, s))?.let { out.append("color:$it;") }
                    own { it.kid("buSzPct") }?.num("val")?.let { out.append("font-size:${fmt(it / 1000)}%;") }
                    out.append("\">").append(esc(mark)).append(if (indent < 0) "" else " ").append("</span>")
                }
                if (runs.isEmpty()) out.append("<br>")
                for (r in runs) if (r.ln == "br") out.append("<br>") else run(r, chain, s, scale, out)
                out.append("</p>")
            }
        }

        private fun runColor(rPr: Element?, chain: List<Element>, s: Source): String? {
            fun of(e: Element?) = e?.kids()?.firstOrNull { it.ln == "solidFill" || it.ln == "gradFill" }?.let { f -> if (f.ln == "solidFill") colors.ofDrawing(f) else colors.ofDrawing(f.kid("gsLst")?.kid("gs")) }
            return of(rPr) ?: of(chain.firstOrNull()?.takeIf { it.ln == "pPr" }?.kid("defRPr")) ?: s.color ?: chain.firstNotNullOfOrNull { of(it.kid("defRPr")) } ?: colors.named("tx1")?.let { "#$it" }
        }

        private fun run(r: Element, chain: List<Element>, s: Source, scale: Double, out: StringBuilder) {
            val text = r.kid("t")?.textContent.orEmpty()
            if (text.isEmpty()) return
            val rPr = r.kid("rPr")
            val all = listOfNotNull(rPr) + chain.mapNotNull { it.kid("defRPr") }
            fun <T> own(get: (Element) -> T?): T? = all.firstNotNullOfOrNull(get)
            val link = rPr?.kid("hlinkClick")?.attr("id")?.let { from.rels[it] }?.takeIf { it.external }?.target?.takeIf(OfficePages::isWebLink)
            val css = StringBuilder()
            css.append("font-size:${fmt((own { it.num("sz") } ?: 1800.0) / 100 * scale)}pt;")
            if (own { it.attr("b") }?.let { it == "1" || it == "true" } ?: s.bold) css.append("font-weight:bold;")
            if (own { it.attr("i") } in setOf("1", "true")) css.append("font-style:italic;")
            val under = link != null || own { it.attr("u") }.let { it != null && it != "none" }
            val strike = own { it.attr("strike") }.let { it != null && it != "noStrike" }
            if (under || strike) css.append("text-decoration:").append(listOfNotNull("underline".takeIf { under }, "line-through".takeIf { strike }).joinToString(" ")).append(';')
            (if (link != null) colors.named("hlink")?.let { "#$it" } else runColor(rPr, chain, s))?.let { css.append("color:$it;") }
            rPr?.kid("highlight")?.let { colors.ofDrawing(it) }?.let { css.append("background:$it;") }
            if (own { it.attr("cap") } == "all") css.append("text-transform:uppercase;")
            own { it.num("baseline") }?.let { if (it != 0.0) css.append("vertical-align:${fmt(it / 1000)}%;font-size:${fmt((own { e -> e.num("sz") } ?: 1800.0) / 150 * scale)}pt;") }
            own { it.num("spc") }?.let { if (it != 0.0) css.append("letter-spacing:${fmt(it / 100)}pt;") }
            val name = own { it.kid("latin")?.attr("typeface") }
            val font = when { name == null || name.startsWith("+mn") -> theme.font("minorLatin"); name.startsWith("+mj") -> theme.font("majorLatin"); else -> name }
            font?.takeUnless { WordSymbols.isSymbolFont(it) }?.let { f ->
                css.append("font-family:").append(WordFonts.css(f)).append(';')
                WordFonts.alias(f)?.let(fonts::add)
            }
            if (link != null) out.append("<a href=\"").append(escAttr(link)).append("\">")
            out.append("<span style=\"").append(css).append("\">").append(esc(WordSymbols.map(font, text)).replace("\t", "<span class=\"tab\"></span>").replace("\u000B", "<br>")).append("</span>")
            if (link != null) out.append("</a>")
        }

        // ---- pictures ----

        private fun mediaUrl(target: String): String? {
            val ending = target.substringAfterLast('.', "").lowercase()
            if (ending in setOf("emf", "wmf", "tif", "tiff", "wdp", "jxr", "pict") || !pkg.has(target)) {
                notes += "Pictures in old Windows formats are left out."
                return null
            }
            media.entries.firstOrNull { it.value == target }?.let { return it.key }
            return "/m/${media.size + 1}.$ending".also { media[it] = target }
        }

        private fun picture(k: Element, frame: Frame, out: StringBuilder) {
            val b = k.kid("spPr")?.kid("xfrm")?.let { box(it, frame) }
                ?: k.kids().firstOrNull()?.find("ph")?.let { ph -> layout?.placeholder(ph.attr("type"), ph.attr("idx"), exact = true)?.kid("spPr")?.kid("xfrm")?.let { box(it, frame) } } ?: return
            val fill = k.kid("blipFill")
            out.append("<div class=\"at\" style=\"").append(place(b)).append("\">")
            val round = when (k.kid("spPr")?.kid("prstGeom")?.attr("prst")) { "ellipse" -> "border-radius:50%;"; "roundRect" -> "border-radius:${fmt(min(b.w, b.h) * 0.1667)}pt;"; else -> "" }
            fill?.kid("blip")?.attr("embed")?.let { image(it, fill.kid("srcRect"), out, round, k.find("cNvPr")?.attr("descr").orEmpty()) }
            // Only its frame: the picture is the fill.
            if (k.kid("spPr")?.kid("ln") != null) outline(k, b, out)
            out.append("</div>")
        }

        private fun image(id: String, crop: Element?, out: StringBuilder, css: String, alt: String = "") {
            val url = from.rels[id]?.takeIf { !it.external }?.let { mediaUrl(it.target) } ?: return
            fun cut(side: String) = (crop?.num(side) ?: 0.0) / 100000
            val w = (1 - cut("l") - cut("r")).coerceAtLeast(0.01)
            val h = (1 - cut("t") - cut("b")).coerceAtLeast(0.01)
            out.append("<div class=\"at\" style=\"${SlidePage.WHOLE}overflow:hidden;$css\"><img class=\"at\" alt=\"").append(escAttr(alt)).append("\" style=\"width:${fmt(100 / w)}%;height:${fmt(100 / h)}%;left:${fmt(-100 * cut("l") / w)}%;top:${fmt(-100 * cut("t") / h)}%\" src=\"${SlidePage.ORIGIN}$url\"></div>")
        }

        // ---- tables, SmartArt and what can't be shown ----

        private fun graphic(k: Element, frame: Frame, out: StringBuilder, depth: Int) {
            val b = k.kid("xfrm")?.let { box(it, frame) } ?: return
            val data = k.kid("graphic")?.kid("graphicData") ?: return
            val table = data.kid("tbl")
            out.append("<div class=\"at\" style=\"").append(place(b)).append("\">")
            when {
                table != null -> table(table, out)
                data.kid("relIds") != null && diagrams.isNotEmpty() -> {
                    val before = from
                    from = Part(diagrams.first())
                    diagrams = diagrams.drop(1)
                    from.root?.kid("spTree")?.let { tree(it, Frame(), out, depth + 1) }
                    from = before
                }
                // An embedded object brings a picture of itself.
                data.find("pic")?.let { p -> p.find("blip")?.attr("embed")?.let { id -> image(id, null, out, ""); true } } == true -> {}
                else -> {
                    val chart = data.kid("chart") != null || data.attr("uri").orEmpty().contains("chart")
                    notes += if (chart) "Charts are left out." else "Some objects are left out."
                    out.append("<p class=\"left\">").append(if (chart) "Chart" else "Object").append("</p>")
                }
            }
            out.append("</div>")
        }

        private fun table(t: Element, out: StringBuilder) {
            val pr = t.kid("tblPr")
            fun on(name: String) = pr?.attr(name) in setOf("1", "true")
            val style = tableStyle(pr?.kid("tableStyleId")?.textContent?.trim())
            val widths = t.kid("tblGrid")?.kids("gridCol").orEmpty().map { emu(it.num("w")) ?: 0.0 }
            out.append("<table><colgroup>")
            widths.forEach { out.append("<col style=\"width:${fmt(it)}pt\">") }
            out.append("</colgroup>")
            val rows = t.kids("tr")
            rows.forEachIndexed { y, tr ->
                out.append("<tr style=\"height:${fmt(emu(tr.num("h")) ?: 20.0)}pt\">")
                tr.kids("tc").forEachIndexed { x, tc ->
                    if (tc.attr("hMerge") in setOf("1", "true") || tc.attr("vMerge") in setOf("1", "true")) return@forEachIndexed
                    val part = when {
                        on("firstRow") && y == 0 -> style.head
                        on("lastRow") && y == rows.lastIndex -> style.head
                        on("firstCol") && x == 0 -> style.head
                        on("bandRow") && (y - if (on("firstRow")) 1 else 0) % 2 == 0 -> style.band
                        else -> style.body
                    }
                    val c = tc.kid("tcPr")
                    val css = StringBuilder()
                    (if (c != null) css(fill(c)) ?: part.fill.takeIf { fill(c) == null } else part.fill)?.let { css.append("background:$it;") }
                    for ((name, side) in listOf("lnL" to "left", "lnR" to "right", "lnT" to "top", "lnB" to "bottom")) {
                        val l = c?.kid(name)
                        val color = l?.let { fill(it) }
                        if (color?.color != null) css.append("border-$side:${fmt((emu(l.num("w")) ?: 1.0).coerceAtLeast(0.5))}pt solid ${color.color};")
                        else if (color == null) style.line?.let { css.append("border-$side:1pt solid $it;") }
                    }
                    fun margin(name: String, usual: Double) = fmt(emu(c?.num(name)) ?: usual)
                    css.append("padding:${margin("marT", 3.6)}pt ${margin("marR", 7.2)}pt ${margin("marB", 3.6)}pt ${margin("marL", 7.2)}pt;vertical-align:${when (c?.attr("anchor")) { "ctr" -> "middle"; "b" -> "bottom"; else -> "top" }}")
                    out.append("<td style=\"").append(css).append('"')
                    tc.attr("gridSpan")?.toIntOrNull()?.let { if (it in 2..500) out.append(" colspan=\"$it\"") }
                    tc.attr("rowSpan")?.toIntOrNull()?.let { if (it in 2..500) out.append(" rowspan=\"$it\"") }
                    out.append('>')
                    tc.kid("txBody")?.let { paragraphs(it, Source(listOfNotNull(it.kid("lstStyle"), show.kid("defaultTextStyle")), emptyList(), part.color, part.bold), 1.0, 1.0, out) }
                    out.append("</td>")
                }
                out.append("</tr>")
            }
            out.append("</table>")
        }

        private inner class CellStyle(val fill: String? = null, val color: String? = null, val bold: Boolean = false)
        private inner class TableStyle(val body: CellStyle, val band: CellStyle, val head: CellStyle, val line: String?)

        /** A table style from the file, or PowerPoint's usual one, which files don't always describe. */
        private fun tableStyle(id: String?): TableStyle {
            val told = tableStyles?.kids("tblStyle")?.firstOrNull { it.attr("styleId") == id }
            if (told != null) {
                fun part(name: String, base: CellStyle?): CellStyle {
                    val e = told.kid(name) ?: return base ?: CellStyle()
                    val text = e.kid("tcTxStyle")
                    return CellStyle(
                        e.kid("tcStyle")?.kid("fill")?.let { css(fill(it)) } ?: base?.fill, text?.let { colors.ofDrawing(it) } ?: base?.color,
                        text?.attr("b")?.let { it == "on" } ?: base?.bold ?: false
                    )
                }
                val whole = part("wholeTbl", null)
                val line = told.kid("wholeTbl")?.find("insideH")?.kid("ln")?.let { fill(it)?.color }
                return TableStyle(whole, part("band1H", whole), part("firstRow", whole), line)
            }
            if (id != USUAL_TABLE) return TableStyle(CellStyle(), CellStyle(), CellStyle(), if (id == "{5940675A-B579-460E-94D1-54222C63F5DA}") "#000000" else null)
            fun tint(k: Int) = colors.named("accent1")?.let { hex -> "#" + hex.chunked(2).joinToString("") { (255 - (255 - it.toInt(16)) * k / 100).toString(16).padStart(2, '0') } }
            return TableStyle(CellStyle(tint(20)), CellStyle(tint(40)), CellStyle(tint(100), "#FFFFFF", true), "#FFFFFF")
        }
    }

    private val tableStyles: Element? by lazy { pkg.rels(main).values.firstOrNull { it.kind == "tableStyles" }?.let { pkg.xml(it.target) } }

    private companion object {
        const val RELS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        /** "Medium Style 2 - Accent 1" */
        const val USUAL_TABLE = "{5C22544A-7EE6-4342-B048-85BDC9FD1C3A}"

        /** Kinds of placeholders that stand in for each other. */
        fun groupOf(type: String?): String = when (type) {
            "title", "ctrTitle" -> "title"
            "dt", "ftr", "sldNum", "hdr" -> type
            else -> "body"
        }
    }
}
