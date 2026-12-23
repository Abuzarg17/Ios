package app.printjet.office

import app.printjet.word.attr
import app.printjet.word.find
import app.printjet.word.kids
import app.printjet.word.ln
import app.printjet.word.num
import app.printjet.word.v
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import org.w3c.dom.Element

/** The colours of a theme1.xml by name (dk1, lt1, accent1…), as six hex digits, and what files make of them. */
internal class OfficeColors private constructor(
    private val named: Map<String, String>,
    /** What a master calls its colours: "bg1" is "lt1" unless it says otherwise. */
    private val map: Map<String, String>
) {
    constructor(theme: Element?) : this(
        DEFAULTS + theme?.find("clrScheme")?.kids().orEmpty().mapNotNull { c ->
            val hex = c.kids().firstOrNull()?.let { it.attr("lastClr") ?: it.v() }
            if (hex != null && isHex(hex)) c.ln to hex.uppercase() else null
        },
        mapOf("bg1" to "lt1", "tx1" to "dk1", "bg2" to "lt2", "tx2" to "dk2")
    )

    /** The same colours for a slide that calls them by other names. */
    fun mapped(other: Map<String, String>): OfficeColors = OfficeColors(named, map + other)

    fun named(name: String): String? = named[map[name] ?: name]

    /** A spreadsheet's colour: rgb, theme with tint, or indexed. */
    fun ofCell(e: Element?, indexed: List<String> = PALETTE): String? {
        e ?: return null
        val hex = e.attr("rgb")?.takeLast(6)?.takeIf(::isHex)
            ?: e.attr("theme")?.toIntOrNull()?.let { named[THEME_ORDER.getOrNull(it)] }
            ?: e.attr("indexed")?.toIntOrNull()?.let(indexed::getOrNull)
            ?: return null
        val tint = e.num("tint") ?: 0.0
        return "#" + if (tint == 0.0) hex else light(hex) { if (tint < 0) it * (1 + tint) else it * (1 - tint) + tint }
    }

    /**
     * The colour in a drawing's element (a:solidFill, a:ln's fill, a:highlight…) as CSS.
     * [placeholder] stands for "phClr", the colour a style is used with.
     */
    fun ofDrawing(holder: Element?, placeholder: String? = null): String? {
        val c = holder?.kids()?.firstOrNull { it.ln.endsWith("Clr") } ?: return null
        var hex = when (c.ln) {
            "srgbClr" -> c.v()
            "sysClr" -> c.attr("lastClr") ?: if (c.v() == "window") "FFFFFF" else "000000"
            "schemeClr" -> if (c.v() == "phClr") placeholder?.removePrefix("#")?.take(6) else named(c.v().orEmpty())
            "prstClr" -> PRESETS[c.v()]
            "scrgbClr" -> listOf("r", "g", "b").joinToString("") { hex2((c.num(it) ?: 0.0) / 100000 * 255) }
            else -> null
        }?.takeIf(::isHex) ?: return null
        var alpha = 1.0
        for (t in c.kids()) {
            val k = (t.num("val") ?: continue) / 100000
            when (t.ln) {
                "lumMod" -> hex = light(hex) { it * k }
                "lumOff" -> hex = light(hex) { it + k }
                "tint" -> hex = channels(hex) { 1 - (1 - it) * k }
                "shade" -> hex = channels(hex) { it * k }
                "alpha" -> alpha = k.coerceIn(0.0, 1.0)
            }
        }
        return "#" + hex + if (alpha < 1) hex2(alpha * 255) else ""
    }

    companion object {
        private val THEME_ORDER = listOf("lt1", "dk1", "lt2", "dk2", "accent1", "accent2", "accent3", "accent4", "accent5", "accent6", "hlink", "folHlink")

        private val DEFAULTS = THEME_ORDER.zip("FFFFFF 000000 E7E6E6 44546A 4472C4 ED7D31 A5A5A5 FFC000 5B9BD5 70AD47 0563C1 954F72".split(' ')).toMap()

        private val PRESETS = mapOf(
            "black" to "000000", "white" to "FFFFFF", "red" to "FF0000", "green" to "008000", "blue" to "0000FF", "yellow" to "FFFF00",
            "gray" to "808080", "grey" to "808080", "orange" to "FFA500", "lightGray" to "D3D3D3", "darkGray" to "A9A9A9"
        )

        /** Excel's 64 numbered colours; the first eight stand twice. */
        val PALETTE: List<String> = ("000000 FFFFFF FF0000 00FF00 0000FF FFFF00 FF00FF 00FFFF".let { "$it $it" } +
            " 800000 008000 000080 808000 800080 008080 C0C0C0 808080 9999FF 993366 FFFFCC CCFFFF 660066 FF8080 0066CC CCCCFF" +
            " 000080 FF00FF FFFF00 00FFFF 800080 800000 008080 0000FF 00CCFF CCFFFF CCFFCC FFFF99 99CCFF FF99CC CC99FF FFCC99" +
            " 3366FF 33CCCC 99CC00 FFCC00 FF9900 FF6600 666699 969696 003366 339966 003300 333300 993300 993366 333399 333333" +
            " 000000 FFFFFF").split(' ')

        private fun isHex(s: String) = s.length == 6 && s.all { it in '0'..'9' || it in 'A'..'F' || it in 'a'..'f' }

        private fun hex2(v: Double) = v.roundToInt().coerceIn(0, 255).toString(16).padStart(2, '0').uppercase()

        private fun rgb(hex: String) = hex.chunked(2).map { it.toInt(16).toDouble() }

        /** [change] works on how much light there is (0 to 1), as PowerPoint does, not on the numbers in the file. */
        private fun channels(hex: String, change: (Double) -> Double) = rgb(hex).joinToString("") { v ->
            val s = v / 255
            val light = change(if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)).coerceIn(0.0, 1.0)
            hex2(255 * if (light <= 0.0031308) light * 12.92 else 1.055 * light.pow(1 / 2.4) - 0.055)
        }

        /** [hex] with its lightness (0 to 1, of hue, saturation and lightness) changed. */
        private fun light(hex: String, change: (Double) -> Double): String {
            val (r, g, b) = rgb(hex).map { it / 255 }
            val hi = maxOf(r, g, b)
            val lo = minOf(r, g, b)
            val l = (hi + lo) / 2
            val d = hi - lo
            val s = if (d == 0.0) 0.0 else d / (1 - abs(2 * l - 1))
            val h = when {
                d == 0.0 -> 0.0
                hi == r -> ((g - b) / d + 6) % 6
                hi == g -> (b - r) / d + 2
                else -> (r - g) / d + 4
            }
            val l2 = change(l).coerceIn(0.0, 1.0)
            val c = (1 - abs(2 * l2 - 1)) * s
            val x = c * (1 - abs(h % 2 - 1))
            val m = l2 - c / 2
            val (r2, g2, b2) = when (h.toInt()) {
                0 -> Triple(c, x, 0.0)
                1 -> Triple(x, c, 0.0)
                2 -> Triple(0.0, c, x)
                3 -> Triple(0.0, x, c)
                4 -> Triple(x, 0.0, c)
                else -> Triple(c, 0.0, x)
            }
            return listOf(r2, g2, b2).joinToString("") { hex2((it + m) * 255) }
        }
    }
}
