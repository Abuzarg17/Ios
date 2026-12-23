package app.printjet.office

import app.printjet.word.attr
import app.printjet.word.fmt
import app.printjet.word.kid
import app.printjet.word.kids
import app.printjet.word.ln
import app.printjet.word.num
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import org.w3c.dom.Element

/** The outlines of PowerPoint's shapes as SVG paths, [w] by [h] points large. Shapes that aren't here are drawn as a rectangle. */
internal object SlideShapes {

    fun isOpen(pr: Element): Boolean = isOpen(pr.kid("prstGeom")?.attr("prst"))

    /** Whether the preset [name] is a line, which isn't filled. */
    fun isOpen(name: String?): Boolean = name != null && ("onnector" in name || name == "line" || name == "arc" || "racket" in name || "race" in name)

    fun path(pr: Element, w: Double, h: Double): String? {
        pr.kid("custGeom")?.let { return drawn(it, w, h) }
        val geometry = pr.kid("prstGeom")
        return path(geometry?.attr("prst"), w, h) { name ->
            val told = geometry?.kid("avLst")?.kids("gd")?.firstOrNull { it.attr("name") == name || name == "adj1" && it.attr("name") == "adj" }
            told?.attr("fmla")?.removePrefix("val ")?.trim()?.toDoubleOrNull()?.div(100000)
        }
    }

    /** The preset [name]; [told] gives the shape's own adjustment of a name, as a part of one, or null. */
    fun path(name: String?, w: Double, h: Double, told: (String) -> Double?): String {
        /** An adjustment: the shape's own, or its usual value, in 1/100000. */
        fun adjust(name: String, usual: Int): Double = told(name) ?: (usual / 100000.0)
        fun polygon(vararg points: Pair<Double, Double>) = points.joinToString("L", "M", "z") { (x, y) -> "${fmt(x * w)} ${fmt(y * h)}" }
        val side = min(w, h)
        return when (name) {
            "line", "straightConnector1" -> "M0 0L${fmt(w)} ${fmt(h)}"
            "bentConnector2" -> "M0 0H${fmt(w)}V${fmt(h)}"
            "bentConnector3", "bentConnector4", "bentConnector5" -> "M0 0H${fmt(w * adjust("adj1", 50000))}V${fmt(h)}H${fmt(w)}"
            "curvedConnector2", "curvedConnector3", "curvedConnector4", "curvedConnector5" -> "M0 0C${fmt(w / 2)} 0 ${fmt(w / 2)} ${fmt(h)} ${fmt(w)} ${fmt(h)}"
            "ellipse", "flowChartConnector" -> oval(w, h)
            "roundRect", "flowChartAlternateProcess", "wedgeRoundRectCallout" -> rounded(w, h, side * adjust("adj", 16667).coerceIn(0.0, 0.5))
            "flowChartTerminator" -> rounded(w, h, side / 2)
            "triangle", "flowChartExtract" -> adjust("adj", 50000).let { polygon(it to 0.0, 1.0 to 1.0, 0.0 to 1.0) }
            "flowChartMerge" -> polygon(0.0 to 0.0, 1.0 to 0.0, 0.5 to 1.0)
            "rtTriangle" -> polygon(0.0 to 0.0, 1.0 to 1.0, 0.0 to 1.0)
            "diamond", "flowChartDecision" -> polygon(0.5 to 0.0, 1.0 to 0.5, 0.5 to 1.0, 0.0 to 0.5)
            "parallelogram", "flowChartInputOutput" -> (adjust("adj", 25000) * side / w).coerceIn(0.0, 1.0).let { polygon(it to 0.0, 1.0 to 0.0, 1 - it to 1.0, 0.0 to 1.0) }
            "trapezoid" -> (adjust("adj", 25000) * side / w).coerceIn(0.0, 0.5).let { polygon(it to 0.0, 1 - it to 0.0, 1.0 to 1.0, 0.0 to 1.0) }
            "hexagon", "flowChartPreparation" -> (adjust("adj", 25000) * side / w).coerceIn(0.0, 0.5).let { polygon(it to 0.0, 1 - it to 0.0, 1.0 to 0.5, 1 - it to 1.0, it to 1.0, 0.0 to 0.5) }
            "pentagon" -> polygon(0.5 to 0.0, 1.0 to 0.382, 0.809 to 1.0, 0.191 to 1.0, 0.0 to 0.382)
            "octagon" -> (0.29289 * side).let { d -> (d / w to d / h).let { (x, y) -> polygon(x to 0.0, 1 - x to 0.0, 1.0 to y, 1.0 to 1 - y, 1 - x to 1.0, x to 1.0, 0.0 to 1 - y, 0.0 to y) } }
            "homePlate" -> (1 - adjust("adj", 50000) * side / w).coerceIn(0.0, 1.0).let { polygon(0.0 to 0.0, it to 0.0, 1.0 to 0.5, it to 1.0, 0.0 to 1.0) }
            "chevron" -> (adjust("adj", 50000) * side / w).coerceIn(0.0, 1.0).let { polygon(0.0 to 0.0, 1 - it to 0.0, 1.0 to 0.5, 1 - it to 1.0, 0.0 to 1.0, it to 0.5) }
            "rightArrow", "leftArrow", "upArrow", "downArrow" -> {
                val across = name in setOf("upArrow", "downArrow")
                val head = (adjust("adj2", 50000) * side / if (across) h else w).coerceIn(0.0, 1.0)
                val edge = (1 - adjust("adj1", 50000).coerceIn(0.0, 1.0)) / 2
                val right = listOf(0.0 to edge, 1 - head to edge, 1 - head to 0.0, 1.0 to 0.5, 1 - head to 1.0, 1 - head to 1 - edge, 0.0 to 1 - edge)
                val turned = when (name) {
                    "leftArrow" -> right.map { (x, y) -> 1 - x to y }
                    "downArrow" -> right.map { (x, y) -> y to x }
                    "upArrow" -> right.map { (x, y) -> y to 1 - x }
                    else -> right
                }
                polygon(*turned.toTypedArray())
            }
            "leftRightArrow" -> {
                val head = (adjust("adj2", 50000) * side / w).coerceIn(0.0, 0.5)
                val edge = (1 - adjust("adj1", 50000).coerceIn(0.0, 1.0)) / 2
                polygon(0.0 to 0.5, head to 0.0, head to edge, 1 - head to edge, 1 - head to 0.0, 1.0 to 0.5, 1 - head to 1.0, 1 - head to 1 - edge, head to 1 - edge, head to 1.0)
            }
            "mathPlus", "plus" -> (adjust("adj", 25000) * side).let { d -> (d / w to d / h).let { (x, y) -> polygon(x to 0.0, 1 - x to 0.0, 1 - x to y, 1.0 to y, 1.0 to 1 - y, 1 - x to 1 - y, 1 - x to 1.0, x to 1.0, x to 1 - y, 0.0 to 1 - y, 0.0 to y, x to y) } }
            "star5" -> polygon(*Array(10) { i -> (PI * i / 5).let { a -> (if (i % 2 == 0) 0.5 else 0.2).let { r -> 0.5 + r * sin(a) to 0.5 - r * cos(a) } } })
            "donut" -> oval(w, h) + (adjust("adj", 25000).coerceIn(0.0, 0.5) * side).let { d -> "M${fmt(d)} ${fmt(h / 2)}a${fmt(w / 2 - d)} ${fmt(h / 2 - d)} 0 1 0 ${fmt(w - 2 * d)} 0a${fmt(w / 2 - d)} ${fmt(h / 2 - d)} 0 1 0 ${fmt(2 * d - w)} 0z" }
            "leftBrace", "leftBracket" -> "M${fmt(w)} 0H0V${fmt(h)}H${fmt(w)}"
            "rightBrace", "rightBracket" -> "M0 0H${fmt(w)}V${fmt(h)}H0"
            "arc" -> "M${fmt(w / 2)} 0A${fmt(w / 2)} ${fmt(h / 2)} 0 0 1 ${fmt(w)} ${fmt(h / 2)}"
            else -> "M0 0H${fmt(w)}V${fmt(h)}H0z"
        }
    }

    /** Where text stands in a shape that isn't a rectangle: how far in from the top, right, bottom and left, in points. Null: all of it. */
    fun textArea(pr: Element, w: Double, h: Double): List<Double>? {
        val geometry = pr.kid("prstGeom") ?: return null
        val told = geometry.kid("avLst")?.kids("gd")?.firstOrNull { it.attr("name") == "adj" || it.attr("name") == "adj1" }
            ?.attr("fmla")?.removePrefix("val ")?.trim()?.toDoubleOrNull()?.div(100000)
        return textArea(geometry.attr("prst"), w, h, told)
    }

    /** The same for the preset [name] with its first adjustment [told]. */
    fun textArea(name: String?, w: Double, h: Double, told: Double?): List<Double>? {
        val side = min(w, h)
        fun inside(top: Double, right: Double, bottom: Double, left: Double) = listOf(top * h, right * w, bottom * h, left * w)
        return when (name) {
            "ellipse", "flowChartConnector", "donut" -> inside(0.146, 0.146, 0.146, 0.146)
            "diamond", "flowChartDecision" -> inside(0.25, 0.25, 0.25, 0.25)
            "triangle", "flowChartExtract" -> inside(0.5, 0.25, 0.0, 0.25)
            "flowChartMerge" -> inside(0.0, 0.25, 0.5, 0.25)
            "pentagon" -> inside(0.2, 0.19, 0.0, 0.19)
            "star5" -> inside(0.38, 0.31, 0.24, 0.31)
            "octagon" -> List(4) { side * 0.146 }
            "roundRect", "flowChartAlternateProcess" -> List(4) { side * (told ?: 0.16667).coerceIn(0.0, 0.5) * 0.293 }
            "hexagon", "flowChartPreparation", "parallelogram", "flowChartInputOutput" -> (side * (told ?: 0.25) / 2).coerceIn(0.0, w / 3).let { listOf(it * h / w, it, it * h / w, it) }
            "chevron" -> (side * (told ?: 0.5)).coerceIn(0.0, w * 0.45).let { listOf(0.0, it / 2, 0.0, it) }
            "homePlate" -> listOf(0.0, (side * (told ?: 0.5) / 2).coerceIn(0.0, w / 2), 0.0, 0.0)
            "rightArrow", "leftArrow", "leftRightArrow" -> (h * (1 - (told ?: 0.5).coerceIn(0.0, 1.0)) / 2).let { listOf(it, 0.0, it, 0.0) }
            "upArrow", "downArrow" -> (w * (1 - (told ?: 0.5).coerceIn(0.0, 1.0)) / 2).let { listOf(0.0, it, 0.0, it) }
            else -> null
        }
    }

    private fun oval(w: Double, h: Double) = "M0 ${fmt(h / 2)}a${fmt(w / 2)} ${fmt(h / 2)} 0 1 1 ${fmt(w)} 0a${fmt(w / 2)} ${fmt(h / 2)} 0 1 1 ${fmt(-w)} 0z"

    private fun rounded(w: Double, h: Double, r: Double): String {
        val a = "a${fmt(r)} ${fmt(r)} 0 0 1"
        return "M${fmt(r)} 0H${fmt(w - r)}$a ${fmt(r)} ${fmt(r)}V${fmt(h - r)}$a ${fmt(-r)} ${fmt(r)}H${fmt(r)}$a ${fmt(-r)} ${fmt(-r)}V${fmt(r)}$a ${fmt(r)} ${fmt(-r)}z"
    }

    /** A shape drawn by hand. Points given by formulas ("guides") are only understood when they are plain numbers. */
    private fun drawn(e: Element, w: Double, h: Double): String? {
        val out = StringBuilder()
        for (path in e.kid("pathLst")?.kids("path").orEmpty()) {
            val sx = w / (path.num("w")?.takeIf { it > 0 } ?: (w * 12700))
            val sy = h / (path.num("h")?.takeIf { it > 0 } ?: (h * 12700))
            var x = 0.0
            var y = 0.0
            for (step in path.kids()) {
                val points = step.kids("pt").map { p -> (p.num("x") ?: return null) * sx to (p.num("y") ?: return null) * sy }
                points.lastOrNull()?.let { x = it.first; y = it.second }
                val at = points.joinToString(" ") { "${fmt(it.first)} ${fmt(it.second)}" }
                when (step.ln) {
                    "moveTo" -> out.append('M').append(at)
                    "lnTo" -> out.append('L').append(at)
                    "cubicBezTo" -> out.append('C').append(at)
                    "quadBezTo" -> out.append('Q').append(at)
                    "close" -> out.append('z')
                    "arcTo" -> {
                        val rx = (step.num("wR") ?: return null) * sx
                        val ry = (step.num("hR") ?: return null) * sy
                        val from = (step.num("stAng") ?: return null) / 60000 * PI / 180
                        val by = (step.num("swAng") ?: return null) / 60000 * PI / 180
                        // In two halves: an arc all the way round has no direction of its own.
                        for (half in 1..2) {
                            val a = from + by * (half - 1) / 2
                            val b = from + by * half / 2
                            x += rx * (cos(b) - cos(a))
                            y += ry * (sin(b) - sin(a))
                            out.append("A${fmt(rx)} ${fmt(ry)} 0 ${if (abs(b - a) > PI) 1 else 0} ${if (by > 0) 1 else 0} ${fmt(x)} ${fmt(y)}")
                        }
                    }
                }
            }
        }
        return out.toString().ifEmpty { null }
    }
}
