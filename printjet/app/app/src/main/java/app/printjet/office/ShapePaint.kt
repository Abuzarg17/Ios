package app.printjet.office

import app.printjet.word.Turn
import app.printjet.word.attr
import app.printjet.word.emu
import app.printjet.word.fmt
import app.printjet.word.kid
import app.printjet.word.kids
import app.printjet.word.kv
import app.printjet.word.ln
import app.printjet.word.num
import org.w3c.dom.Element
import kotlin.math.floor

/** What an area is filled with: a colour (null: nothing), or several that run into each other. */
internal class Fill(val color: String?, /** Colours with their places in percent, and the angle. */ val stops: List<Pair<Double, String>> = emptyList(), val angle: Double = 0.0) {
    /** As a CSS background. */
    val css: String? get() = if (stops.size > 1) "linear-gradient(${fmt(angle + 90)}deg,${stops.joinToString(",") { (p, c) -> "$c ${fmt(p)}%" }})" else color
}

/**
 * Fills and lines of the shapes in PowerPoint and Word files. [colors]: those of the file's theme;
 * [lines]: how thick the theme's lines are, in points; [id]: a new number for what needs a name in the page.
 */
internal class ShapePaint(private val colors: OfficeColors, private val lines: List<Double> = emptyList(), private val id: () -> Int) {

    fun fill(pr: Element, placeholder: String? = null): Fill? {
        for (k in pr.kids()) when (k.ln) {
            "noFill" -> return Fill(null)
            "solidFill" -> return Fill(colors.ofDrawing(k, placeholder))
            "gradFill" -> {
                val stops = k.kid("gsLst")?.kids("gs").orEmpty().mapNotNull { g -> colors.ofDrawing(g, placeholder)?.let { (g.num("pos") ?: 0.0) / 1000 to it } }.sortedBy { it.first }
                return Fill(stops.firstOrNull()?.second, stops, (k.kid("lin")?.num("ang") ?: 5400000.0) / 60000)
            }
            "pattFill" -> return Fill(colors.ofDrawing(k.kid("fgClr")))
        }
        return null
    }

    private fun isLine(shape: Element) = shape.ln == "cxnSp" || shape.kid("spPr")?.kid("prstGeom")?.attr("prst") in setOf("line", "straightConnector1")

    /** What [shape] is filled with: its own fill, or that of the style it is drawn in. */
    fun fillOf(shape: Element): Fill? {
        val pr = shape.kid("spPr") ?: return null
        if (isLine(shape)) return null
        return fill(pr) ?: shape.kid("style")?.kid("fillRef")?.takeIf { it.attr("idx") != "0" && pr.kids().none { k -> k.ln.endsWith("Fill") } }?.let { Fill(colors.ofDrawing(it)) }
    }

    /** The colour and the thickness of the line around [shape]; null when there is none. */
    fun lineOf(shape: Element): Pair<String, Double>? {
        val line = shape.kid("spPr")?.kid("ln")
        val ref = shape.kid("style")?.kid("lnRef")?.takeIf { it.attr("idx") != "0" }
        if (line?.kid("noFill") != null) return null
        val color = line?.let { fill(it)?.color } ?: ref?.let { colors.ofDrawing(it) } ?: return null
        return color to (emu(line?.num("w")) ?: ref?.attr("idx")?.toIntOrNull()?.let { lines.getOrNull(it - 1) } ?: 0.75)
    }

    /** The shape itself, [w] x [h] points large, as an SVG with [css], turned by [turn]; empty when nothing of it is seen. [stretched]: see [svg]. */
    fun outline(shape: Element, w: Double, h: Double, turn: Turn, css: String = "", stretched: Boolean = false): String {
        val pr = shape.kid("spPr") ?: return ""
        val fill = fillOf(shape)
        val line = lineOf(shape)
        if (fill?.color == null && line == null) return ""
        val path = SlideShapes.path(pr, w, h) ?: return ""
        val ln = pr.kid("ln")
        fun ended(end: String) = (ln?.kid(end)?.attr("type") ?: "none") != "none"
        val dash = ln?.kv("prstDash")?.takeIf { it != "solid" }?.let { if ("ot" in it && "ash" !in it) DOTS else DASHES }
        return svg(path, SlideShapes.isOpen(pr), w, h, fill, line, ended("headEnd"), ended("tailEnd"), dash, turn, css, stretched)
    }

    /**
     * The same for a shape of which [path] is the outline; [open]: a line, which isn't filled.
     * [head] and [tail] are arrows at its ends, [dash] the pieces of a broken line in its thickness.
     * [stretched]: [css] says how large it is seen, as large as a box that grows with its text.
     */
    fun svg(
        path: String, open: Boolean, w: Double, h: Double, fill: Fill?, line: Pair<String, Double>?, head: Boolean, tail: Boolean, dash: List<Int>?, turn: Turn, css: String = "", stretched: Boolean = false
    ): String {
        if (fill?.color == null && line == null) return ""
        val wide = if (stretched) maxOf(w, 0.1) else wholePixels(w)
        val high = if (stretched) maxOf(h, 0.1) else wholePixels(h)
        val out = StringBuilder("<svg width=\"${fmt(wide)}pt\" height=\"${fmt(high)}pt\" viewBox=\"0 0 ${fmt(wide)} ${fmt(high)}\" preserveAspectRatio=\"none\"")
        val style = StringBuilder()
        if (!stretched) {
            // It takes the room of the shape, and is turned around the shape's middle.
            if (fmt(wide) != fmt(w) || fmt(high) != fmt(h)) style.append("margin:0 ${fmt(w - wide)}pt ${fmt(h - high)}pt 0;")
            if (!turn.isNone) style.append("transform-origin:${fmt(w / 2)}pt ${fmt(h / 2)}pt;")
        }
        style.append(css)
        if (!turn.isNone) style.append("transform:").append(turn.css)
        if (style.isNotEmpty()) out.append(" style=\"").append(style).append('"')
        out.append('>')
        var paint = fill?.color ?: "none"
        if (fill != null && fill.stops.size > 1) {
            val id = "g${id()}"
            out.append("<linearGradient id=\"$id\" gradientTransform=\"rotate(${fmt(fill.angle)} .5 .5)\">")
            fill.stops.forEach { (p, c) -> out.append("<stop offset=\"${fmt(p)}%\" stop-color=\"$c\"/>") }
            out.append("</linearGradient>")
            paint = "url(#$id)"
        }
        val ends = StringBuilder()
        if (line != null) for ((end, name) in listOf(head to "marker-start", tail to "marker-end")) {
            if (!end) continue
            val id = "m${id()}"
            out.append("<marker id=\"$id\" viewBox=\"0 0 8 8\" refX=\"6\" refY=\"4\" markerWidth=\"5\" markerHeight=\"5\" orient=\"auto-start-reverse\"><path d=\"M0 0L8 4L0 8z\" fill=\"${line.first}\"/></marker>")
            ends.append(" $name=\"url(#$id)\"")
        }
        out.append("<path d=\"").append(path).append("\" fill=\"").append(if (open) "none" else paint).append('"')
        if (line != null) {
            val (color, thick) = line
            out.append(" stroke=\"$color\" stroke-width=\"${fmt(maxOf(thick, 0.25))}\"").append(ends)
            if (dash != null) out.append(" stroke-dasharray=\"").append(dash.joinToString(" ") { fmt(it * maxOf(thick, 0.5)) }).append('"')
        }
        return out.append("/></svg>").toString()
    }

    /**
     * As many whole pixels as fit in [length], in points; at least one. Older web engines round the box of
     * an SVG to whole pixels and stretch the drawing with it: a straight line, which has no height, was
     * either gone or many times too thick. What reaches out of the box is drawn too.
     */
    private fun wholePixels(length: Double): Double = maxOf(floor(length / PIXEL + 1e-6), 1.0) * PIXEL

    companion object {
        private const val PIXEL = 0.75
        val DOTS = listOf(1, 2)
        val DASHES = listOf(4, 3)
    }
}
