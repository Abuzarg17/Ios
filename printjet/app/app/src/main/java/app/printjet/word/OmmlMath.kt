package app.printjet.word

import org.w3c.dom.Element

/**
 * Word equations (Office Math, m:oMath) as MathML, which Chromium draws (version 109 and later):
 * fractions, scripts, roots, brackets, big operators, accents, matrices and equation arrays.
 * Anything else keeps its text.
 */
internal object OmmlMath {

    fun inline(e: Element): String = "<math>" + row(e) + "</math>"

    fun block(e: Element): String = e.kids("oMath").joinToString("<br>") { "<math display=\"block\">" + row(it) + "</math>" }

    private fun row(e: Element?): String {
        e ?: return "<mrow></mrow>"
        val inner = e.kids().joinToString("") { node(it) }
        return "<mrow>$inner</mrow>"
    }

    private fun arg(e: Element, name: String) = row(e.kid(name))

    private fun chr(e: Element, prop: String, name: String, default: String): String {
        val p = e.kid(prop)?.kid(name) ?: return default
        return p.attr("val") ?: ""
    }

    private fun node(e: Element): String = when (e.ln) {
        "r" -> run(e)
        "f" -> {
            val type = e.kid("fPr")?.kid("type")?.attr("val")
            if (type == "lin") arg(e, "num") + "<mo>/</mo>" + arg(e, "den")
            else "<mfrac${if (type == "noBar") " linethickness=\"0\"" else ""}>" + arg(e, "num") + arg(e, "den") + "</mfrac>"
        }
        "sSup" -> "<msup>" + arg(e, "e") + arg(e, "sup") + "</msup>"
        "sSub" -> "<msub>" + arg(e, "e") + arg(e, "sub") + "</msub>"
        "sSubSup" -> "<msubsup>" + arg(e, "e") + arg(e, "sub") + arg(e, "sup") + "</msubsup>"
        "sPre" -> "<mmultiscripts>" + arg(e, "e") + "<mprescripts/>" + arg(e, "sub") + arg(e, "sup") + "</mmultiscripts>"
        "rad" -> {
            val hide = e.kid("radPr")?.kid("degHide")?.attr("val") in setOf("1", "on", "true")
            val deg = e.kid("deg")
            if (hide || deg == null || deg.kids().isEmpty()) "<msqrt>" + arg(e, "e") + "</msqrt>"
            else "<mroot>" + arg(e, "e") + row(deg) + "</mroot>"
        }
        "d" -> {
            val beg = chr(e, "dPr", "begChr", "(")
            val end = chr(e, "dPr", "endChr", ")")
            val sep = chr(e, "dPr", "sepChr", "|")
            val parts = e.kids("e").joinToString("<mo>${esc(sep)}</mo>") { row(it) }
            "<mrow><mo fence=\"true\">${esc(beg)}</mo>$parts<mo fence=\"true\">${esc(end)}</mo></mrow>"
        }
        "nary" -> {
            val op = chr(e, "naryPr", "chr", "∫")
            val limLoc = e.kid("naryPr")?.kid("limLoc")?.attr("val")
            val sub = e.kid("sub")
            val sup = e.kid("sup")
            val subHide = e.kid("naryPr")?.kid("subHide")?.attr("val") in setOf("1", "on", "true")
            val supHide = e.kid("naryPr")?.kid("supHide")?.attr("val") in setOf("1", "on", "true")
            val base = "<mo largeop=\"true\">${esc(op)}</mo>"
            val under = limLoc == "undOvr" || (limLoc == null && op != "∫" && op != "∬" && op != "∭" && op != "∮")
            val withLimits = when {
                subHide && supHide -> base
                supHide -> (if (under) "<munder>" else "<msub>") + base + row(sub) + (if (under) "</munder>" else "</msub>")
                subHide -> (if (under) "<mover>" else "<msup>") + base + row(sup) + (if (under) "</mover>" else "</msup>")
                else -> (if (under) "<munderover>" else "<msubsup>") + base + row(sub) + row(sup) + (if (under) "</munderover>" else "</msubsup>")
            }
            "<mrow>$withLimits${arg(e, "e")}</mrow>"
        }
        "func" -> "<mrow>" + arg(e, "fName") + "<mo>&#x2061;</mo>" + arg(e, "e") + "</mrow>"
        "acc" -> "<mover accent=\"true\">" + arg(e, "e") + "<mo>${esc(chr(e, "accPr", "chr", "\u0302"))}</mo></mover>"
        "bar" -> if (e.kid("barPr")?.kid("pos")?.attr("val") == "bot") "<munder>" + arg(e, "e") + "<mo>_</mo></munder>" else "<mover>" + arg(e, "e") + "<mo>¯</mo></mover>"
        "groupChr" -> {
            val c = chr(e, "groupChrPr", "chr", "⏟")
            if (e.kid("groupChrPr")?.kid("pos")?.attr("val") == "top") "<mover>" + arg(e, "e") + "<mo>${esc(c)}</mo></mover>"
            else "<munder>" + arg(e, "e") + "<mo>${esc(c)}</mo></munder>"
        }
        "limLow" -> "<munder>" + arg(e, "e") + arg(e, "lim") + "</munder>"
        "limUpp" -> "<mover>" + arg(e, "e") + arg(e, "lim") + "</mover>"
        "eqArr" -> "<mtable>" + e.kids("e").joinToString("") { "<mtr><mtd>" + row(it) + "</mtd></mtr>" } + "</mtable>"
        "m" -> "<mrow><mo>(</mo><mtable>" + e.kids("mr").joinToString("") { r -> "<mtr>" + r.kids("e").joinToString("") { "<mtd>" + row(it) + "</mtd>" } + "</mtr>" } + "</mtable><mo>)</mo></mrow>"
        "box", "borderBox", "phant" -> arg(e, "e")
        "e", "num", "den", "sub", "sup", "deg", "fName", "lim", "oMath" -> row(e)
        else -> if (e.ln.endsWith("Pr")) "" else e.kids().joinToString("") { node(it) }
    }

    /** A run's text as identifiers, numbers and operators. */
    private fun run(r: Element): String {
        val text = r.kids("t").joinToString("") { it.textContent ?: "" }
        val plain = r.kid("rPr")?.kid("sty")?.attr("val") == "p"
        val b = StringBuilder()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c.isDigit() || (c == '.' && i + 1 < text.length && text[i + 1].isDigit()) -> {
                    val start = i
                    while (i < text.length && (text[i].isDigit() || text[i] == '.')) i++
                    b.append("<mn>").append(esc(text.substring(start, i))).append("</mn>")
                    continue
                }
                c.isLetter() -> {
                    if (plain) {
                        val start = i
                        while (i < text.length && text[i].isLetter()) i++
                        b.append("<mi mathvariant=\"normal\">").append(esc(text.substring(start, i))).append("</mi>")
                        continue
                    }
                    b.append("<mi>").append(esc(c.toString())).append("</mi>")
                }
                c == ' ' -> b.append("<mspace width=\"0.25em\"/>")
                else -> b.append("<mo>").append(esc(c.toString())).append("</mo>")
            }
            i++
        }
        return b.toString()
    }

    private fun esc(s: String) = DocxHtml.esc(s)
}
