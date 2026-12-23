package app.printjet.word

import app.printjet.word.DocxHtml.Companion.escAttr
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** What is cut off a picture at each side, in parts of its whole width or height; below zero, room is added there. */
internal class Crop(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    val isNone: Boolean get() = listOf(left, top, right, bottom).all { abs(it) < 0.001 }

    // Something of the picture is always left, whatever a damaged file says.
    val across: Double get() = (1 - left - right).coerceAtLeast(0.01)
    val down: Double get() = (1 - top - bottom).coerceAtLeast(0.01)
}

/** How a picture is turned, clockwise in degrees, and mirrored. */
internal class Turn(val degrees: Double, val flipX: Boolean, val flipY: Boolean) {
    val isNone: Boolean get() = degrees % 360 == 0.0 && !flipX && !flipY
    val css: String get() = listOfNotNull("rotate(${fmt(degrees)}deg)".takeIf { degrees != 0.0 }, "scaleX(-1)".takeIf { flipX }, "scaleY(-1)".takeIf { flipY }).joinToString(" ")

    /** The room something [w] x [h] large takes when it is turned. */
    fun room(w: Double, h: Double): Pair<Double, Double> {
        val sin = abs(sin(degrees * PI / 180))
        val cos = abs(cos(degrees * PI / 180))
        return w * cos + h * sin to w * sin + h * cos
    }
}

/** The style of something that keeps its shape when a narrow screen makes it smaller. */
internal fun frameCss(w: Double, h: Double): String = "display:inline-block;width:${fmt(w)}pt;height:${fmt(h)}pt;aspect-ratio:${fmt(w)}/${fmt(h)};"

/**
 * A picture of a Word file, [w] x [h] points large, or its own size when the file has none. A
 * cropped or turned one stands in a frame, and its own size and place are parts of the frame's:
 * they hold when the frame gets smaller. [css] and [kind], a class, are for what is seen of it.
 */
internal fun pictureHtml(url: String, w: Double, h: Double, css: String = "", kind: String = "", alt: String = "", crop: Crop? = null, turn: Turn? = null): String {
    val image = "<img src=\"https://printjet.local$url\" alt=\"${escAttr(alt)}\""
    val sized = w > 1 && h > 1
    val cut = crop?.takeUnless { it.isNone || !sized }
    val turned = turn?.takeUnless { it.isNone || !sized }
    if (cut == null && turned == null) return image + (if (kind.isEmpty()) "" else " class=\"$kind\"") + " style=\"${if (sized) "width:${fmt(w)}pt;height:${fmt(h)}pt;" else ""}$css\">"
    fun part(v: Double) = "${fmt(v * 100)}%"
    // CSS measures the margins above and below by the width, too.
    val inside = "$image style=\"display:block;max-width:none;" + if (cut == null) "width:100%;height:100%\">" else
        "width:${part(1 / cut.across)};height:${part(1 / cut.down)};margin:${part(-cut.top / cut.down * h / w)} 0 0 ${part(-cut.left / cut.across)}\">"
    val frame = "<span class=\"${"pic $kind".trim()}\" style=\""
    if (turned == null) return "$frame${frameCss(w, h)}overflow:hidden;$css\">$inside</span>"
    val (wide, high) = turned.room(w, h)
    return "$frame${frameCss(wide, high)}position:relative;$css\"><span style=\"position:absolute;left:50%;top:50%;width:${part(w / wide)};height:${part(h / high)};" +
        "overflow:hidden;transform:translate(-50%,-50%) ${turned.css}\">$inside</span></span>"
}
