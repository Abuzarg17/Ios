package app.printjet.word

/**
 * A paragraph with lines around it or a colour behind it, as Word draws it: a box around its text,
 * from indent to indent, that takes in a first line hanging out of it; the lines stand outside.
 */
internal object ParagraphBox {
    val SIDES = listOf("top", "right", "bottom", "left")

    /** Everything in points; [lines] by their side, [back] the colour behind the text. */
    fun css(left: Double, right: Double, first: Double, lines: Map<String, Border>, back: String?, rightToLeft: Boolean): Map<String, String> {
        val css = LinkedHashMap<String, String>()
        val hang = maxOf(-first, 0.0)
        val start = lines[if (rightToLeft) "right" else "left"]
        val end = lines[if (rightToLeft) "left" else "right"]
        fun edge(side: String, indent: Double, line: Border?) {
            val at = indent - (line?.let { it.spacePt + it.drawnPt } ?: 0.0)
            if (at > 0) css["margin-inline-$side"] = Fitted.inwards(at) else if (at < 0) css["margin-inline-$side"] = Fitted.outwards(at)
        }
        edge("start", left - hang, start)
        edge("end", right, end)
        val space = start?.spacePt ?: 0.0
        when {
            hang > 0 && space > 0 -> css["padding-inline-start"] = "calc(${Fitted.inwards(hang)} + ${fmt(space)}pt)"
            hang > 0 -> css["padding-inline-start"] = Fitted.inwards(hang)
            space > 0 -> css["padding-inline-start"] = "${fmt(space)}pt"
        }
        end?.spacePt?.takeIf { it > 0 }?.let { css["padding-inline-end"] = "${fmt(it)}pt" }
        if (first != 0.0) css["text-indent"] = Fitted.first(first, hang)
        back?.let { css["background-color"] = it }
        for (side in SIDES) lines[side]?.takeUnless { it.none }?.let { css["border-$side"] = it.css() }
        for (side in listOf("top", "bottom")) lines[side]?.spacePt?.takeIf { it > 0 }?.let { css["padding-$side"] = "${fmt(it)}pt" }
        return css
    }

    /** Two neighbours of the same key stand in one box. */
    fun key(left: Double, right: Double, first: Double, lines: Map<String, Border>, back: String?): String =
        "${fmt(left + minOf(first, 0.0))} ${fmt(right)} ${lines.toSortedMap()}" + if (lines.isEmpty()) " $back" else ""
}
