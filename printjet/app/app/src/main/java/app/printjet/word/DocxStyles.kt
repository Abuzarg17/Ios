package app.printjet.word

import org.w3c.dom.Element

/** A border line: w:top, w:bottom… with style, width (pt), colour and spacing (pt). */
internal data class Border(val style: String, val widthPt: Double, val color: String?, val spacePt: Double = 0.0) {
    val none get() = style == "nil" || style == "none"

    private val kind: String get() = when (style) {
        "double", "doubleWave", "triple", "thinThickSmallGap", "thickThinSmallGap", "thinThickMediumGap",
        "thickThinMediumGap", "thinThickLargeGap", "thickThinLargeGap", "thinThickThinSmallGap" -> "double"
        "dotted" -> "dotted"
        "dashed", "dashSmallGap", "dotDash", "dotDotDash", "dashDotStroked" -> "dashed"
        "inset" -> "inset"
        "outset" -> "outset"
        else -> "solid"
    }

    /** How thick it is drawn: a double line needs room for two strokes and the gap between. */
    val drawnPt: Double get() = if (none) 0.0 else maxOf(widthPt, if (kind == "double") 2.25 else 0.25)

    fun css(): String = if (none) "none" else "${fmt(drawnPt)}pt $kind ${color ?: "#000"}"

    /** As a layer of a CSS background: across it, [left] and [right] points from its sides and [y] from its [edge], "top" or "bottom". */
    fun layer(left: Double, right: Double, edge: String, y: Double): String {
        val ink = color ?: "#000"
        val strokes = if (kind == "double") "$ink 33%,transparent 33%,transparent 67%,$ink 67%" else "$ink,$ink"
        return "linear-gradient($strokes) no-repeat left ${fmt(left)}pt $edge ${fmt(y)}pt/calc(100% - ${fmt(left + right)}pt) ${fmt(drawnPt)}pt"
    }

    companion object {
        fun of(e: Element?): Border? {
            e ?: return null
            val style = e.v() ?: return null
            // w:sz is in eighths of a point (2..96).
            val sz = (e.num("sz") ?: 4.0) / 8.0
            return Border(style, sz, color(e.attr("color")), e.num("space") ?: 0.0)
        }
    }
}

internal data class TabStop(val posPt: Double, val align: String, val leader: String?)

/** Character formatting (w:rPr), every field optional so layers can be merged. */
internal data class RunProps(
    val styleId: String? = null,
    val bold: Boolean? = null,
    val italic: Boolean? = null,
    val underline: String? = null,
    val underlineColor: String? = null,
    val strike: Boolean? = null,
    val dstrike: Boolean? = null,
    val caps: Boolean? = null,
    val smallCaps: Boolean? = null,
    val hidden: Boolean? = null,
    val color: String? = null,
    val highlight: String? = null,
    val shading: String? = null,
    val sizePt: Double? = null,
    val sizeCsPt: Double? = null,
    val font: String? = null,
    val fontTheme: String? = null,
    val fontEa: String? = null,
    val fontCs: String? = null,
    val fontCsTheme: String? = null,
    val boldCs: Boolean? = null,
    val italicCs: Boolean? = null,
    val vertAlign: String? = null,
    val spacingPt: Double? = null,
    val positionPt: Double? = null,
    val rtl: Boolean? = null,
    val emboss: Boolean? = null,
    val border: Border? = null,
    /** Character scale (w:w) in per cent: letters stretched or squeezed sideways. */
    val scale: Double? = null
) {
    /** [over] wins wherever it says something. */
    fun with(over: RunProps?): RunProps {
        over ?: return this
        return RunProps(
            styleId = over.styleId ?: styleId,
            bold = over.bold ?: bold,
            italic = over.italic ?: italic,
            underline = over.underline ?: underline,
            underlineColor = over.underlineColor ?: underlineColor,
            strike = over.strike ?: strike,
            dstrike = over.dstrike ?: dstrike,
            caps = over.caps ?: caps,
            smallCaps = over.smallCaps ?: smallCaps,
            hidden = over.hidden ?: hidden,
            color = over.color ?: color,
            highlight = over.highlight ?: highlight,
            shading = over.shading ?: shading,
            sizePt = over.sizePt ?: sizePt,
            sizeCsPt = over.sizeCsPt ?: sizeCsPt,
            // Theme and named fonts replace each other: a later layer's choice wins whichever kind it is.
            font = if (over.font != null || over.fontTheme != null) over.font else font,
            fontTheme = if (over.font != null || over.fontTheme != null) over.fontTheme else fontTheme,
            fontEa = over.fontEa ?: fontEa,
            fontCs = if (over.fontCs != null || over.fontCsTheme != null) over.fontCs else fontCs,
            fontCsTheme = if (over.fontCs != null || over.fontCsTheme != null) over.fontCsTheme else fontCsTheme,
            boldCs = over.boldCs ?: boldCs,
            italicCs = over.italicCs ?: italicCs,
            vertAlign = over.vertAlign ?: vertAlign,
            spacingPt = over.spacingPt ?: spacingPt,
            positionPt = over.positionPt ?: positionPt,
            rtl = over.rtl ?: rtl,
            emboss = over.emboss ?: emboss,
            border = over.border ?: border,
            scale = over.scale ?: scale
        )
    }

    companion object {
        fun of(e: Element?): RunProps? {
            e ?: return null
            val fonts = e.kid("rFonts")
            return RunProps(
                styleId = e.kv("rStyle"),
                bold = e.flag("b"),
                italic = e.flag("i"),
                boldCs = e.flag("bCs"),
                italicCs = e.flag("iCs"),
                underline = e.kid("u")?.let { it.v() ?: "single" },
                underlineColor = e.kid("u")?.attr("color")?.let(::color),
                strike = e.flag("strike"),
                dstrike = e.flag("dstrike"),
                caps = e.flag("caps"),
                smallCaps = e.flag("smallCaps"),
                hidden = e.flag("vanish") ?: e.flag("specVanish"),
                color = e.kid("color")?.v()?.let(::color),
                highlight = e.kv("highlight")?.let(::highlightColor),
                shading = e.kid("shd")?.let(::shadingColor),
                sizePt = e.kid("sz")?.num("val")?.div(2),
                sizeCsPt = e.kid("szCs")?.num("val")?.div(2),
                font = fonts?.let { it.attr("ascii") ?: it.attr("hAnsi") },
                fontTheme = fonts?.let { if (it.attr("ascii") == null && it.attr("hAnsi") == null) it.attr("asciiTheme") ?: it.attr("hAnsiTheme") else null },
                fontEa = fonts?.attr("eastAsia"),
                fontCs = fonts?.attr("cs"),
                fontCsTheme = fonts?.let { if (it.attr("cs") == null) it.attr("cstheme") else null },
                vertAlign = e.kv("vertAlign"),
                spacingPt = twips(e.kid("spacing")?.num("val")),
                positionPt = e.kid("position")?.num("val")?.div(2),
                rtl = e.flag("rtl"),
                emboss = e.flag("emboss"),
                border = Border.of(e.kid("bdr")),
                scale = e.kid("w")?.num("val")?.takeIf { it in 1.0..600.0 }
            )
        }
    }
}

/** Paragraph formatting (w:pPr). */
internal data class ParaProps(
    val styleId: String? = null,
    val align: String? = null,
    val indLeft: Double? = null,
    val indRight: Double? = null,
    /** Positive: first line indent; negative: hanging indent. */
    val indFirst: Double? = null,
    val spaceBefore: Double? = null,
    val spaceAfter: Double? = null,
    val beforeAuto: Boolean? = null,
    val afterAuto: Boolean? = null,
    val line: Double? = null,
    val lineRule: String? = null,
    val keepNext: Boolean? = null,
    val keepLines: Boolean? = null,
    val pageBreakBefore: Boolean? = null,
    val widowControl: Boolean? = null,
    val contextualSpacing: Boolean? = null,
    val numId: String? = null,
    val ilvl: Int? = null,
    val tabs: List<Element>? = null,
    val shading: String? = null,
    val borders: Map<String, Border>? = null,
    val bidi: Boolean? = null,
    val outlineLvl: Int? = null,
    /** The paragraph mark's run properties: empty lines and list numbers use them. */
    val markRun: RunProps? = null
) {
    fun with(over: ParaProps?): ParaProps {
        over ?: return this
        return ParaProps(
            styleId = over.styleId ?: styleId,
            align = over.align ?: align,
            indLeft = over.indLeft ?: indLeft,
            indRight = over.indRight ?: indRight,
            indFirst = over.indFirst ?: indFirst,
            spaceBefore = over.spaceBefore ?: if (over.beforeAuto == true) null else spaceBefore,
            spaceAfter = over.spaceAfter ?: if (over.afterAuto == true) null else spaceAfter,
            beforeAuto = over.beforeAuto ?: if (over.spaceBefore != null) false else beforeAuto,
            afterAuto = over.afterAuto ?: if (over.spaceAfter != null) false else afterAuto,
            line = over.line ?: line,
            lineRule = if (over.line != null) over.lineRule else lineRule,
            keepNext = over.keepNext ?: keepNext,
            keepLines = over.keepLines ?: keepLines,
            pageBreakBefore = over.pageBreakBefore ?: pageBreakBefore,
            widowControl = over.widowControl ?: widowControl,
            contextualSpacing = over.contextualSpacing ?: contextualSpacing,
            numId = over.numId ?: numId,
            ilvl = over.ilvl ?: if (over.numId != null) null else ilvl,
            tabs = if (over.tabs != null) (tabs.orEmpty() + over.tabs) else tabs,
            shading = over.shading ?: shading,
            borders = if (over.borders != null) (borders.orEmpty() + over.borders) else borders,
            bidi = over.bidi ?: bidi,
            outlineLvl = over.outlineLvl ?: outlineLvl,
            markRun = markRun?.with(over.markRun) ?: over.markRun
        )
    }

    /** The tab stops in force: later layers add stops or clear ones set below them. */
    fun tabStops(): List<TabStop> {
        val stops = LinkedHashMap<Long, TabStop>()
        for (t in tabs.orEmpty()) {
            val pos = twips(t.num("pos")) ?: continue
            val key = Math.round(pos * 10)
            val v = t.v() ?: "left"
            if (v == "clear") stops.remove(key)
            else stops[key] = TabStop(pos, v, t.attr("leader")?.takeIf { it != "none" })
        }
        return stops.values.sortedBy { it.posPt }
    }

    companion object {
        fun of(e: Element?): ParaProps? {
            e ?: return null
            val ind = e.kid("ind")
            val spacing = e.kid("spacing")
            val numPr = e.kid("numPr")
            val first = ind?.let { i ->
                i.num("hanging")?.let { -it } ?: i.num("firstLine")
            }
            val borders = e.kid("pBdr")?.let { b ->
                b.kids().mapNotNull { k -> Border.of(k)?.let { k.ln to it } }.toMap()
            }
            return ParaProps(
                styleId = e.kv("pStyle"),
                align = e.kv("jc"),
                indLeft = twips(ind?.let { it.num("left") ?: it.num("start") }),
                indRight = twips(ind?.let { it.num("right") ?: it.num("end") }),
                indFirst = twips(first),
                spaceBefore = twips(spacing?.num("before")),
                spaceAfter = twips(spacing?.num("after")),
                beforeAuto = spacing?.attr("beforeAutospacing")?.let { it == "1" || it == "true" || it == "on" },
                afterAuto = spacing?.attr("afterAutospacing")?.let { it == "1" || it == "true" || it == "on" },
                line = spacing?.num("line"),
                lineRule = spacing?.attr("lineRule") ?: spacing?.num("line")?.let { "auto" },
                keepNext = e.flag("keepNext"),
                keepLines = e.flag("keepLines"),
                pageBreakBefore = e.flag("pageBreakBefore"),
                widowControl = e.flag("widowControl"),
                contextualSpacing = e.flag("contextualSpacing"),
                numId = numPr?.kv("numId"),
                ilvl = numPr?.kv("ilvl")?.toIntOrNull(),
                tabs = e.kid("tabs")?.kids("tab"),
                shading = e.kid("shd")?.let(::shadingColor),
                borders = borders?.takeIf { it.isNotEmpty() },
                bidi = e.flag("bidi"),
                outlineLvl = e.kv("outlineLvl")?.toIntOrNull(),
                markRun = RunProps.of(e.kid("rPr"))
            )
        }
    }
}

/** A conditional part of a table style (first row, banded rows…). */
internal class TableStylePart(
    val para: ParaProps?,
    val run: RunProps?,
    val cellShading: String?,
    val cellBorders: Map<String, Border>?,
    val tableBorders: Map<String, Border>?
)

internal class Style(
    val id: String,
    val type: String,
    val name: String?,
    val basedOn: String?,
    val para: ParaProps?,
    val run: RunProps?,
    val element: Element
)

/** styles.xml with inheritance (w:basedOn) resolved on demand. */
internal class StyleSheet(root: Element?, private val theme: Theme) {
    val styles: Map<String, Style>
    val defaultRun: RunProps
    val defaultPara: ParaProps
    private val defaults = HashMap<String, String>()

    init {
        val list = root?.kids("style").orEmpty().mapNotNull { s ->
            val id = s.attr("styleId") ?: return@mapNotNull null
            val type = s.attr("type") ?: "paragraph"
            if (s.attr("default") in setOf("1", "true", "on")) defaults.putIfAbsent(type, id)
            Style(id, type, s.kv("name"), s.kv("basedOn"), ParaProps.of(s.kid("pPr")), RunProps.of(s.kid("rPr")), s)
        }
        styles = list.associateBy { it.id }
        val dd = root?.kid("docDefaults")
        // Word's built-in defaults when styles.xml says nothing: 10 pt, single spacing, no space.
        defaultRun = RunProps(sizePt = 10.0).with(RunProps.of(dd?.kid("rPrDefault")?.kid("rPr")))
        defaultPara = ParaProps().with(ParaProps.of(dd?.kid("pPrDefault")?.kid("pPr")))
    }

    fun defaultStyle(type: String): String? = defaults[type]

    /** The chain from the root ancestor down to [id] (cycles and missing styles cut it short). */
    private fun chain(id: String?): List<Style> {
        val out = ArrayList<Style>()
        var cur = id
        val seen = HashSet<String>()
        while (cur != null && seen.add(cur)) {
            val s = styles[cur] ?: break
            out += s
            cur = s.basedOn
        }
        return out.asReversed()
    }

    private val paraCache = HashMap<String, Pair<ParaProps, RunProps>>()

    /** A paragraph style's own paragraph and run properties, inheritance applied (no defaults). */
    fun paragraph(id: String?): Pair<ParaProps, RunProps> {
        val key = id ?: ""
        paraCache[key]?.let { return it }
        var p = ParaProps()
        var r = RunProps()
        for (s in chain(id)) {
            p = p.with(s.para?.copy(styleId = null))
            r = r.with(s.run)
        }
        return (p to r).also { paraCache[key] = it }
    }

    /** A character style's run properties, inheritance applied. */
    fun character(id: String?): RunProps {
        var r = RunProps()
        for (s in chain(id)) r = r.with(s.run?.copy(styleId = null))
        return r
    }

    fun name(id: String?): String? = id?.let { styles[it]?.name }

    /** Heading level 1-6 for a "heading N" / "Title" style, by outline level or name. */
    fun headingLevel(id: String?, outline: Int?): Int? {
        outline?.let { if (it in 0..5) return it + 1 }
        var cur = id
        val seen = HashSet<String>()
        while (cur != null && seen.add(cur)) {
            val s = styles[cur] ?: break
            s.para?.outlineLvl?.let { if (it in 0..5) return it + 1 else return null }
            val n = s.name?.lowercase()?.trim()
            if (n != null) {
                Regex("^heading ([1-6])$").find(n)?.let { return it.groupValues[1].toInt() }
                if (n == "title") return 1
            }
            cur = s.basedOn
        }
        return null
    }

    /** A table style: its whole-table layer and its conditional parts, inheritance applied. */
    fun table(id: String?): TableStyle {
        var props = TableStyleProps()
        var para = ParaProps()
        var run = RunProps()
        val parts = HashMap<String, TableStylePart>()
        for (s in chain(id ?: defaultStyle("table"))) {
            if (s.type != "table") continue
            props = props.with(TableStyleProps.of(s.element.kid("tblPr")))
            para = para.with(s.para?.copy(styleId = null))
            run = run.with(s.run)
            s.element.kid("tcPr")?.kid("shd")?.let(::shadingColor)?.let { props = props.copy(cellShading = it) }
            for (c in s.element.kids("tblStylePr")) {
                val type = c.attr("type") ?: continue
                val tcPr = c.kid("tcPr")
                val prev = parts[type]
                parts[type] = TableStylePart(
                    para = (prev?.para ?: ParaProps()).with(ParaProps.of(c.kid("pPr"))),
                    run = (prev?.run ?: RunProps()).with(RunProps.of(c.kid("rPr"))),
                    cellShading = tcPr?.kid("shd")?.let(::shadingColor) ?: prev?.cellShading,
                    cellBorders = tcPr?.kid("tcBorders")?.let(::bordersOf) ?: prev?.cellBorders,
                    tableBorders = c.kid("tblPr")?.kid("tblBorders")?.let(::bordersOf) ?: prev?.tableBorders
                )
            }
        }
        return TableStyle(props, para, run, parts)
    }

    fun themeFont(theme: String?): String? = this.theme.font(theme)
}

internal data class TableStyleProps(
    val borders: Map<String, Border>? = null,
    val cellMargins: Map<String, Double>? = null,
    val cellShading: String? = null,
    val bandRows: Int? = null,
    val bandCols: Int? = null
) {
    fun with(o: TableStyleProps?): TableStyleProps {
        o ?: return this
        return TableStyleProps(
            borders = if (o.borders != null) borders.orEmpty() + o.borders else borders,
            cellMargins = if (o.cellMargins != null) cellMargins.orEmpty() + o.cellMargins else cellMargins,
            cellShading = o.cellShading ?: cellShading,
            bandRows = o.bandRows ?: bandRows,
            bandCols = o.bandCols ?: bandCols
        )
    }

    companion object {
        fun of(e: Element?): TableStyleProps? {
            e ?: return null
            return TableStyleProps(
                borders = e.kid("tblBorders")?.let(::bordersOf),
                cellMargins = e.kid("tblCellMar")?.let(::marginsOf),
                cellShading = e.kid("shd")?.let(::shadingColor),
                bandRows = e.kv("tblStyleRowBandSize")?.toIntOrNull(),
                bandCols = e.kv("tblStyleColBandSize")?.toIntOrNull()
            )
        }
    }
}

internal class TableStyle(val props: TableStyleProps, val para: ParaProps, val run: RunProps, val parts: Map<String, TableStylePart>)

internal fun bordersOf(e: Element): Map<String, Border> =
    e.kids().mapNotNull { k ->
        val name = when (k.ln) { "start" -> "left"; "end" -> "right"; else -> k.ln }
        Border.of(k)?.let { name to it }
    }.toMap()

/** Cell margins in points by side. */
internal fun marginsOf(e: Element): Map<String, Double> =
    e.kids().mapNotNull { k ->
        val name = when (k.ln) { "start" -> "left"; "end" -> "right"; else -> k.ln }
        val type = k.attr("type")
        if (type != null && type != "dxa") return@mapNotNull null
        twips(k.num("w"))?.let { name to it }
    }.toMap()

/** The major/minor fonts of theme1.xml, for asciiTheme="minorHAnsi" and the like. */
internal class Theme(root: Element?) {
    private val fonts = HashMap<String, String>()

    init {
        val scheme = root?.find("fontScheme")
        for (kind in listOf("major", "minor")) {
            val f = scheme?.kid("${kind}Font")
            f?.kid("latin")?.attr("typeface")?.takeIf { it.isNotBlank() }?.let { fonts["${kind}Latin"] = it }
            f?.kid("ea")?.attr("typeface")?.takeIf { it.isNotBlank() }?.let { fonts["${kind}Ea"] = it }
            f?.kid("cs")?.attr("typeface")?.takeIf { it.isNotBlank() }?.let { fonts["${kind}Cs"] = it }
        }
    }

    fun font(theme: String?): String? {
        theme ?: return null
        val kind = if (theme.startsWith("major")) "major" else "minor"
        return when {
            theme.endsWith("EastAsia") -> fonts["${kind}Ea"]
            theme.endsWith("Bidi") -> fonts["${kind}Cs"]
            else -> fonts["${kind}Latin"]
        } ?: fonts["${kind}Latin"]
    }
}

// ---- numbering.xml ----

internal class NumLevel(
    val start: Int,
    val format: String,
    val text: String?,
    val restart: Int?,
    val legal: Boolean,
    val suffix: String,
    val align: String?,
    val para: ParaProps?,
    val run: RunProps?
) {
    companion object {
        fun of(e: Element, base: NumLevel? = null): NumLevel = NumLevel(
            start = e.kv("start")?.toIntOrNull() ?: base?.start ?: 1,
            format = e.kv("numFmt") ?: base?.format ?: "decimal",
            text = e.kid("lvlText")?.v() ?: base?.text,
            restart = e.kv("lvlRestart")?.toIntOrNull() ?: base?.restart,
            legal = e.flag("isLgl") ?: base?.legal ?: false,
            suffix = e.kv("suff") ?: base?.suffix ?: "tab",
            align = e.kv("lvlJc") ?: base?.align,
            para = ParaProps.of(e.kid("pPr")) ?: base?.para,
            run = RunProps.of(e.kid("rPr")) ?: base?.run
        )
    }
}

/**
 * Numbered and bulleted lists. Counters are kept per abstract list, as Word does: two w:num
 * that share an abstract list continue each other unless one restarts with w:startOverride.
 */
internal class Numbering(root: Element?, private val styles: () -> StyleSheet?) {
    private val abstracts = HashMap<String, Element>()
    private val nums = HashMap<String, Element>()
    private val counters = HashMap<String, IntArray>()
    private val used = HashMap<String, BooleanArray>()
    private val overridden = HashSet<String>()

    init {
        root?.kids("abstractNum")?.forEach { a -> a.attr("abstractNumId")?.let { abstracts[it] = a } }
        root?.kids("num")?.forEach { n -> n.attr("numId")?.let { nums[it] = n } }
    }

    /** The abstract list behind [numId], following w:numStyleLink through numbering styles. */
    private fun abstractOf(numId: String, depth: Int = 0): Pair<String, Element>? {
        val num = nums[numId] ?: return null
        val absId = num.kv("abstractNumId") ?: return null
        val abs = abstracts[absId] ?: return null
        val link = abs.kv("numStyleLink")
        if (link != null && depth < 4) {
            val style = styles()?.styles?.get(link)
            val linked = style?.para?.numId
            if (linked != null && linked != numId) return abstractOf(linked, depth + 1)
        }
        return absId to abs
    }

    fun level(numId: String, ilvl: Int): NumLevel? {
        val (_, abs) = abstractOf(numId) ?: return null
        val base = abs.kids("lvl").firstOrNull { it.attr("ilvl")?.toIntOrNull() == ilvl }?.let { NumLevel.of(it) }
        val override = nums[numId]?.kids("lvlOverride")?.firstOrNull { it.attr("ilvl")?.toIntOrNull() == ilvl }
        val replaced = override?.kid("lvl")?.let { NumLevel.of(it, base) } ?: base
        return replaced
    }

    /** Counts one more paragraph at [ilvl] of list [numId] and returns its label, or null for none. */
    fun next(numId: String, ilvl: Int): String? {
        if (numId == "0") return null
        val (absId, _) = abstractOf(numId) ?: return null
        val lvl = level(numId, ilvl) ?: return null
        val c = counters.getOrPut(absId) { IntArray(9) }
        val u = used.getOrPut(absId) { BooleanArray(9) }
        // A w:startOverride restarts its level the first time this w:num is used.
        if (overridden.add(numId)) {
            nums[numId]?.kids("lvlOverride")?.forEach { o ->
                val l = o.attr("ilvl")?.toIntOrNull() ?: return@forEach
                val s = o.kv("startOverride")?.toIntOrNull() ?: o.kid("lvl")?.kv("start")?.toIntOrNull() ?: return@forEach
                if (l in 0..8) {
                    c[l] = s - 1
                    u[l] = true
                }
            }
        }
        val level = ilvl.coerceIn(0, 8)
        c[level] = if (u[level]) c[level] + 1 else lvl.start
        u[level] = true
        // Deeper levels start again (w:lvlRestart can delay that; 0 means never restart).
        for (d in level + 1..8) {
            val dl = level(numId, d)
            val restartAfter = dl?.restart
            if (restartAfter == 0) continue
            if (restartAfter == null || level < restartAfter) u[d] = false
        }
        if (lvl.format == "none") return lvl.text?.takeIf { '%' !in it }.orEmpty()
        val text = lvl.text ?: return ""
        return Regex("%([1-9])").replace(text) { m ->
            val k = m.groupValues[1].toInt() - 1
            val kl = if (k == level) lvl else level(numId, k)
            val value = if (k == level) c[level] else if (u.getOrNull(k) == true) c[k] else (kl?.start ?: 1)
            val format = if (lvl.legal && k != level) "decimal" else kl?.format ?: "decimal"
            if (format == "bullet") m.value else formatNumber(value, format)
        }
    }

    companion object {
        fun formatNumber(n: Int, format: String): String = when (format) {
            "decimal", "decimalHalfWidth", "decimalFullWidth" -> n.toString()
            "decimalZero" -> if (n in 0..9) "0$n" else n.toString()
            "upperRoman" -> roman(n)
            "lowerRoman" -> roman(n).lowercase()
            "upperLetter" -> letters(n)
            "lowerLetter" -> letters(n).lowercase()
            "ordinal" -> n.toString() + ordinalSuffix(n)
            "decimalEnclosedCircle", "decimalEnclosedCircleChinese" ->
                if (n in 1..20) (0x2460 + n - 1).toChar().toString() else n.toString()
            "decimalEnclosedParen" -> "($n)"
            "decimalEnclosedFullstop" -> "$n."
            "hindiNumbers", "hindiCounting" -> n.toString().map { if (it.isDigit()) (0x0966 + (it - '0')).toChar() else it }.joinToString("")
            "arabicAbjad", "arabicAlpha" -> n.toString().map { if (it.isDigit()) (0x0660 + (it - '0')).toChar() else it }.joinToString("")
            "none" -> ""
            else -> n.toString()
        }

        fun roman(n: Int): String {
            if (n <= 0 || n >= 4000) return n.toString()
            val v = intArrayOf(1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1)
            val s = arrayOf("M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I")
            var x = n
            val b = StringBuilder()
            for (i in v.indices) while (x >= v[i]) { b.append(s[i]); x -= v[i] }
            return b.toString()
        }

        /** Word's letters: A…Z, then AA…ZZ, AAA… (the letter repeats, it doesn't carry). */
        fun letters(n: Int): String {
            if (n <= 0) return n.toString()
            val letter = ('A' + (n - 1) % 26)
            return letter.toString().repeat((n - 1) / 26 + 1)
        }

        private fun ordinalSuffix(n: Int): String = when {
            n % 100 in 11..13 -> "th"
            n % 10 == 1 -> "st"
            n % 10 == 2 -> "nd"
            n % 10 == 3 -> "rd"
            else -> "th"
        }
    }
}

// ---- colours ----

/** "FF0000" -> "#ff0000"; "auto" -> null. */
internal fun color(v: String?): String? {
    if (v == null || v.equals("auto", true)) return null
    val hex = v.trim().removePrefix("#")
    return if (hex.length == 6 && hex.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) "#" + hex.lowercase() else null
}

/** The [color] of letters where nothing is drawn behind them: white ones, from a coloured bar, would be lost on paper. */
internal fun onPaper(color: String): String =
    if (color.length == 7 && (1..5 step 2).all { (color.substring(it, it + 2).toIntOrNull(16) ?: 0) > 0xD8 }) "#000000" else color

internal fun shadingColor(shd: Element): String? {
    val fill = color(shd.attr("fill"))
    val pattern = shd.v()
    val fg = color(shd.attr("color"))
    return when {
        pattern == "solid" -> fg ?: "#000000"
        pattern != null && pattern.startsWith("pct") -> shaded(fg, fill, (pattern.removePrefix("pct").toIntOrNull() ?: return fill) / 100.0)
        else -> fill
    }
}

/** A pattern of dots in the colour [fore] over [back], printed as the blend it looks like. [share]: how much of it the dots take, up to 1. Without a colour the dots are black and the ground is white. */
internal fun shaded(fore: String?, back: String?, share: Double): String? = when {
    share <= 0 -> back
    share >= 1 -> fore ?: "#000000"
    else -> blend(fore ?: "#000000", back ?: "#ffffff", share)
}

private fun blend(fg: String, bg: String, k: Double): String {
    fun ch(c: String, i: Int) = c.substring(1 + i * 2, 3 + i * 2).toInt(16)
    val out = (0..2).map { i -> (ch(fg, i) * k + ch(bg, i) * (1 - k)).toInt().coerceIn(0, 255) }
    return "#" + out.joinToString("") { "%02x".format(it) }
}

internal fun highlightColor(name: String): String? = when (name) {
    "yellow" -> "#ffff00"
    "green" -> "#00ff00"
    "cyan" -> "#00ffff"
    "magenta" -> "#ff00ff"
    "blue" -> "#0000ff"
    "red" -> "#ff0000"
    "darkBlue" -> "#000080"
    "darkCyan" -> "#008080"
    "darkGreen" -> "#008000"
    "darkMagenta" -> "#800080"
    "darkRed" -> "#800000"
    "darkYellow" -> "#808000"
    "darkGray" -> "#808080"
    "lightGray" -> "#c0c0c0"
    "black" -> "#000000"
    "white" -> "#ffffff"
    else -> null
}

/** A CSS number: no trailing zeros, at most 2 decimals. */
internal fun fmt(v: Double): String {
    val r = Math.round(v * 100) / 100.0
    return if (r == Math.floor(r)) r.toLong().toString() else r.toString()
}
