package app.printjet.math

import app.printjet.math.Term.Kind
import app.printjet.word.DocxHtml

/**
 * Formulas as MathML, which Chromium draws (version 109 and later). Everything in it is written
 * here, letter by letter: nothing of the AI's answer gets into the page as markup.
 */
internal object MathMl {

    /** CSS for the parts MathML has no element for in Chromium. */
    const val STYLE =
        ".fx{direction:ltr;unicode-bidi:isolate}math{font-family:PJMath,math,serif;font-size:1.1em}" +
            "math .st{background:linear-gradient(to top left,transparent calc(50% - .04em),currentColor calc(50% - .04em),currentColor calc(50% + .04em),transparent calc(50% + .04em));-webkit-print-color-adjust:exact;print-color-adjust:exact}" +
            "math .bx{border:1px solid;padding:.2em .3em}mtd.t{border-top:1px solid}mtd.v{border-left:1px solid}mtd.b{border-bottom:1px solid}mtd.w{border-right:1px solid}math .hd{visibility:hidden}" +
            ".fx>span{display:inline-block}mtd{padding:.25em .4em}mtable.eq mtd{padding:.25em 0}mtable.eq mtd.g{padding-left:2em}mtable.eq mtd.m{padding-left:.28em;padding-right:.28em}" +
            "math .ol{border-top:.07em solid;padding-top:.06em}math .ul{border-bottom:.07em solid;padding-bottom:.12em}math .bd{font-weight:700}" +
            // The line of a fraction is longer than those of the fractions in it: which one is the main line would be unclear.
            "mfrac{padding:0 .1em}" +
            // The font's own forms for what stands small above or below: a prime would be tiny and float over its letter.
            "msup>*+*,msub>*+*,msubsup>*+*,munderover>*+*{font-feature-settings:\"ssty\"}" +
            // Chromium takes a mark that grows for as narrow as it was and leaves out what is beyond, where two parts of the drawing meet.
            "mover>mo,munder>mo{outline:1px solid transparent;outline-offset:30em}"

    /**
     * [term] for a line of text, or, if [tall], for a line of its own. It is cut before its
     * equals signs, and between the parts of a sum, so a long one goes on in the next line:
     * Chromium itself never breaks a formula.
     */
    fun of(term: Term, tall: Boolean): String {
        val start = if (tall) "<math aria-hidden=\"true\" displaystyle=\"true\">" else "<math aria-hidden=\"true\">"
        val terms = (term as? Term.Row)?.terms ?: listOf(term)
        val each = pieces(terms, tall)
        val body = each.joinToString("<wbr>") { (from, to) -> "<span>" + start + row(terms, from, to) + "</math></span>" }
        return "<span class=\"fx\" role=\"math\" aria-label=\"${DocxHtml.escAttr(MathText.of(term).replace("\n", ", "))}\">$body</span>"
    }

    /** Where the parts of a formula start and end. On a line of its own even a short one may be too wide: fraction = fraction. */
    private fun pieces(terms: List<Term>, tall: Boolean): List<Pair<Int, Int>> {
        if (terms.size < LONG && !tall) return listOf(0 to terms.size)
        val cuts = mutableListOf(0)
        var open = 0
        terms.forEachIndexed { i, t ->
            if (t !is Term.Op) return@forEachIndexed
            if (t.kind == Kind.OPEN) open++
            if (t.kind == Kind.CLOSE && t.text != "!") open--
            // |x + 1| has no left and right: such a formula is cut at its equals signs only.
            val sum = terms.size >= LONG && t.text in "+−±" && !isSign(terms, i) && terms.none { it == BAR }
            if (open <= 0 && i > cuts.last() && (t.kind == Kind.RELATION || sum)) cuts += i
        }
        return cuts.mapIndexed { n, from -> from to (cuts.getOrNull(n + 1) ?: terms.size) }
    }

    private fun row(terms: List<Term>, from: Int = 0, to: Int = terms.size): String = buildString {
        for (i in from until to) {
            val t = terms[i]
            val before = terms.getOrNull(i - 1)
            // sin x and 2 sin x, but sin(x).
            if (t.isFunction() && before != null && before.ends()) append(THIN)
            append(if (t is Term.Op) op(t, if (isSign(terms, i)) "prefix" else if (t.kind == Kind.BINARY || t.kind == Kind.RELATION) "infix" else null) else one(t))
            val next = terms.getOrNull(i + 1)
            if (t.isFunction() && next != null && next !is Term.Op && next !is Term.Fence && next !is Term.Space && !next.isFunction()) append(THIN)
        }
    }

    private fun Term.isFunction(): Boolean = this is Term.Fn || this is Term.Script && base.isFunction()

    private fun Term.ends() = this !is Term.Op && this !is Term.Space || this is Term.Op && kind == Kind.CLOSE

    /** A minus that belongs to what follows (−3), not between two terms. */
    internal fun isSign(terms: List<Term>, i: Int): Boolean {
        val t = terms[i] as? Term.Op ?: return false
        if (t.text !in "+−±∓") return false
        return when (val before = terms.getOrNull(i - 1)) {
            null -> true
            // The first line of |−2| opens it, the second closes it.
            BAR -> terms.subList(0, i).count { it == BAR } % 2 == 1
            is Term.Op -> before.kind in setOf(Kind.BINARY, Kind.RELATION, Kind.OPEN, Kind.COMMA, Kind.BIG)
            else -> false
        }
    }

    private fun group(t: Term): String = "<mrow>" + (if (t is Term.Row) row(t.terms) else one(t)) + "</mrow>"

    private fun one(t: Term): String = when (t) {
        is Term.Row -> group(t)
        is Term.Num -> "<mn${if (t.bold) BOLD else ""}>${esc(t.text)}</mn>"
        is Term.Id -> {
            val own = if (t.bold) t.text.map(::bold).joinToString("") else t.text
            "<mi${if (t.bold && own == t.text) BOLD else ""}${if (t.upright) " mathvariant=\"normal\"" else ""}>${esc(own)}</mi>"
        }
        is Term.Fn -> "<mi mathvariant=\"normal\">${esc(t.name)}</mi>"
        is Term.Op -> op(t, null)
        // The spaces at its ends would be lost.
        is Term.Words -> "<mtext>${esc(t.text.replace(' ', '\u00A0'))}</mtext>"
        is Term.Space -> "<mspace width=\"${t.em}em\"></mspace>"
        is Term.Frac -> "<mfrac${if (t.line) "" else " linethickness=\"0\""}${if (t.big) " displaystyle=\"true\"" else ""}>${group(t.top)}${group(t.bottom)}</mfrac>"
        is Term.Root -> if (t.index == null) "<msqrt>${group(t.of)}</msqrt>" else "<mroot>${group(t.of)}${group(t.index)}</mroot>"
        is Term.Script -> script(t)
        is Term.Marked -> {
            val tag = if (t.under) "munder" else "mover"
            // A sign that grows is set beside a single narrow letter, not over it.
            val growing = if (t.under) null else WIDE[t.mark]
            val grows = t.wide && t.mark != "~" && (growing == null || MathText.of(t.of).let { it.codePointCount(0, it.length) } > 1)
            if (grows && t.mark in LINES) "<mrow class=\"${if (t.under) "ul" else "ol"}\">${group(t.of)}</mrow>"
            else "<$tag${if (t.under) "" else " accent=\"true\""}>${group(t.of)}<mo stretchy=\"$grows\" lspace=\"0\" rspace=\"0\">${esc(growing?.takeIf { grows } ?: t.mark)}</mo></$tag>"
        }
        is Term.Fence -> {
            // Chromium leaves room for the largest bracket around one that grows: (x) would be ( x ).
            val grows = !t.of.isLow()
            "<mrow>${edge(t.open, "prefix", grows)}${group(t.of)}${edge(t.close, "postfix", grows)}</mrow>"
        }
        is Term.Grid -> grid(t)
        is Term.Blank -> "<mrow class=\"hd\">${group(t.of)}</mrow>"
        is Term.Struck -> "<mrow class=\"st\">${group(t.of)}</mrow>"
        is Term.Boxed -> "<mrow class=\"bx\">${group(t.of)}</mrow>"
    }

    /** The font has bold letters of its own, but only Latin ones. */
    private fun bold(c: Char): String = when (c) {
        in 'A'..'Z' -> String(Character.toChars(0x1D400 + (c - 'A')))
        in 'a'..'z' -> String(Character.toChars(0x1D41A + (c - 'a')))
        else -> c.toString()
    }

    /** No higher than a usual bracket. */
    private fun Term.isLow(): Boolean = when (this) {
        is Term.Row -> terms.all { it.isLow() }
        is Term.Fence -> of.isLow()
        is Term.Script -> !limits && listOfNotNull(base, sub, sup).all { it.isLow() }
        is Term.Op -> kind != Kind.BIG && high == 0.0
        is Term.Num, is Term.Id, is Term.Fn, is Term.Words, is Term.Space -> true
        else -> false
    }

    private fun script(t: Term.Script): String {
        val (tag, parts) = when {
            t.sub == null -> (if (t.limits) "mover" else "msup") to listOf(t.sup)
            t.sup == null -> (if (t.limits) "munder" else "msub") to listOf(t.sub)
            else -> (if (t.limits) "munderover" else "msubsup") to listOf(t.sub, t.sup)
        }
        val base = when (val b = t.base) {
            // In a line of text the limits of a sum stand beside it, as in a book.
            is Term.Op -> if (b.high > 0) group(b) else op(b, if (b.kind == Kind.BIG) "prefix" else null)
            is Term.Fn -> if (t.limits) "<mo form=\"prefix\" movablelimits=\"true\" lspace=\"0\" rspace=\"0\">${esc(b.name)}</mo>" else one(b)
            else -> group(b)
        }
        return "<$tag>$base${parts.joinToString("") { group(it!!) }}</$tag>"
    }

    private fun op(t: Term.Op, form: String?): String {
        // The font has no slash to lay over a sign.
        if (t.text.endsWith(SLASH)) return "<mrow class=\"st\">${op(t.copy(text = t.text.dropLast(1)), form)}</mrow>"
        val how = when {
            t.high > 0 -> (if (t.kind == Kind.RELATION) " lspace=\".28em\" rspace=\".28em\"" else " lspace=\"0\" rspace=\"0\"") + " stretchy=\"true\" symmetric=\"true\" minsize=\"${t.high}em\" maxsize=\"${t.high}em\""
            // An ordinary sign, without space around it.
            t.kind == Kind.PLAIN -> " stretchy=\"false\" lspace=\"0\" rspace=\"0\""
            t.kind == Kind.OPEN || t.kind == Kind.CLOSE -> " stretchy=\"false\" form=\"${if (t.kind == Kind.OPEN) "prefix" else "postfix"}\""
            t.text == "mod" || t.text == ":" || t.text == "∣" || t.text == "∥" -> " form=\"infix\" stretchy=\"false\" lspace=\".28em\" rspace=\".28em\""
            form != null -> " form=\"$form\""
            else -> ""
        }
        return "<mo$how>${esc(t.text)}</mo>"
    }

    private fun edge(sign: String, form: String, grows: Boolean) =
        if (sign.isEmpty()) "" else "<mo form=\"$form\" stretchy=\"$grows\" symmetric=\"true\" fence=\"true\" lspace=\"0\" rspace=\"0\">${esc(sign)}</mo>"

    private fun grid(t: Term.Grid): String = buildString {
        val columns = t.rows.maxOfOrNull { it.size } ?: 0
        val sides = t.align.filter { it != '|' }
        val equations = t.kind != Term.Table.PLAIN
        append(if (equations) "<mtable class=\"eq\" displaystyle=\"true\">" else "<mtable>")
        t.rows.forEachIndexed { r, cells ->
            append("<mtr>")
            for (c in 0 until columns) {
                val side = if (columns == 1 && equations) 'l' else sides.getOrNull(c) ?: if (t.align == "rl" && equations) "rl"[c % 2] else sides.lastOrNull() ?: 'c'
                val classes = listOfNotNull(
                    "t".takeIf { r in t.lines },
                    "b".takeIf { r == t.rows.lastIndex && t.rows.size in t.lines },
                    // A second equation or a remark beside the first.
                    "g".takeIf { t.kind == Term.Table.ALIGN && c > 0 && c % 2 == 0 },
                    // An equals sign alone in its cell gets no space of its own.
                    "m".takeIf { t.kind == Term.Table.ARRAY && c == 1 },
                    "v".takeIf { t.lineBefore(c) },
                    "w".takeIf { c == columns - 1 && t.lineBefore(columns) }
                )
                append("<mtd style=\"text-align:-webkit-").append(when (side) { 'l' -> "left"; 'r' -> "right"; else -> "center" }).append("\"")
                if (classes.isNotEmpty()) append(" class=\"").append(classes.joinToString(" ")).append("\"")
                append(">")
                cells.getOrNull(c)?.let { cell ->
                    // The second column of an equation starts with its equals sign.
                    val terms = (cell as? Term.Row)?.terms ?: listOf(cell)
                    val first = terms.firstOrNull() as? Term.Op
                    if (c > 0 && equations && first?.kind == Kind.BINARY) append(op(first, "infix")).append(row(terms.drop(1))) else append(row(terms))
                }
                append("</mtd>")
            }
            append("</mtr>")
        }
        append("</mtable>")
    }

    /** Whether a line stands before column [n], or after the last one. */
    private fun Term.Grid.lineBefore(n: Int): Boolean {
        var column = 0
        for (c in align) if (c == '|') { if (column == n) return true } else column++
        return false
    }

    private fun esc(s: String) = DocxHtml.esc(s)

    private const val THIN = "<mspace width=\"0.17em\"></mspace>"

    /** The signs of the font that grow over several letters. */
    private val WIDE = mapOf("→" to "\u20D7", "←" to "\u20D6", "↔" to "\u20E1", "^" to "\u0302", "‾" to "‾")

    /** Drawn as the border of what they belong to: made of the font's sign they had notches. */
    private const val LINES = "‾_"
    private const val BOLD = " class=\"bd\""

    /** Shorter formulas stay in one piece within a sentence. */
    private const val LONG = 6
    private val BAR = Term.Op("|")
}

/** Formulas in plain characters: for a WebView too old for MathML, and for the screen reader. */
internal object MathText {

    fun of(t: Term): String = when (t) {
        is Term.Row -> row(t.terms).trim(' ')
        is Term.Num -> t.text
        is Term.Id -> t.text
        is Term.Fn -> t.name
        is Term.Op -> if (t.text == "⋅") "·" else t.text
        is Term.Words -> t.text
        is Term.Space -> if (t.em >= 0.5) "  " else " "
        is Term.Frac -> if (t.line) "${tight(t.top, twoX = true)}/${tight(t.bottom)}" else "${of(t.top)} over ${of(t.bottom)}"
        is Term.Root -> (t.index?.let { i -> of(i).let { ROOTS[it] ?: raised(it, UP)?.plus("√") ?: "$it-√" } } ?: "√") + tight(t.of)
        is Term.Script -> script(t)
        is Term.Marked -> marked(t)
        is Term.Fence -> t.open + of(t.of).replace("\n", "; ") + t.close
        is Term.Grid -> t.rows.joinToString("\n") { cells ->
            if (t.kind == Term.Table.PLAIN) cells.joinToString(", ") { of(it) }.trimEnd()
            // One row again, so that a plus at the start of a cell stands between two terms.
            else row(cells.flatMapIndexed { c, cell -> (if (c > 0) listOf(Term.Space(0.25)) else emptyList()) + ((cell as? Term.Row)?.terms ?: listOf(cell)) }).trim(' ').replace(Regex(" {2,}"), " ")
        }
        is Term.Blank -> "\u2007".repeat(of(t.of).length)
        is Term.Struck -> of(t.of)
        is Term.Boxed -> of(t.of)
    }

    private fun row(terms: List<Term>): String = buildString {
        terms.forEachIndexed { i, t ->
            val before = terms.getOrNull(i - 1)
            val sign = if (t is Term.Script && t.limits) t.base else t
            val spaced = sign is Term.Op && (sign.kind == Kind.RELATION || t is Term.Op && sign.kind == Kind.BINARY) && !MathMl.isSign(terms, i)
            val said = if (t is Term.Row) row(t.terms) else of(t)
            // 1/2 and 3/4 side by side are multiplied: 1/23/4 would be something else.
            val times = before != null && core(before) is Term.Frac && (core(t) is Term.Frac || said.firstOrNull()?.isDigit() == true)
            val function = t is Term.Fn || t is Term.Script && t.base is Term.Fn
            val afterFunction = (before is Term.Fn || before is Term.Script && before.base is Term.Fn) && t !is Term.Op && t !is Term.Fence
            // 2 and 3/4 side by side would read as 23/4.
            val mixed = before is Term.Num && (t is Term.Num || core(t) is Term.Frac)
            // The index of a root would be a power of what stands before it.
            val index = t is Term.Root && t.index != null && before != null && before !is Term.Op
            if (times) append(" · ")
            if (index || spaced || afterFunction || mixed || function && before != null && before !is Term.Op) gap()
            append(said)
            if (spaced || t is Term.Op && (t.kind == Kind.COMMA || t.kind == Kind.BIG) || t is Term.Script && (t.base as? Term.Op)?.kind == Kind.BIG) gap()
        }
    }

    private fun StringBuilder.gap() {
        if (isNotEmpty() && !last().isWhitespace()) append(' ')
    }

    /** The mark on every letter: 0.27 with a line over 27 isn't 0.27. */
    private fun marked(t: Term.Marked): String {
        val s = of(t.of)
        if (t.mark == "⏜") return "⌢$s"
        val mark = if (t.under) "\u0332".takeIf { t.mark == "_" } else if (t.mark == "‾" && t.wide) "\u0305" else MARKS[t.mark]
        return if (mark == null) s else s.codePoints().toArray().joinToString("") {
            String(Character.toChars(it)) + if (Character.isWhitespace(it) || Character.getType(it) == Character.NON_SPACING_MARK.toInt()) "" else mark
        }
    }

    /** What decides about brackets: a line through it, a box or a brace doesn't hold a sum together. */
    private fun core(t: Term): Term = when {
        t is Term.Struck -> core(t.of)
        t is Term.Boxed -> core(t.of)
        t is Term.Marked && t.mark in BRACES -> core(t.of)
        t is Term.Script && t.base.let { it is Term.Marked && it.mark in BRACES } -> Term.Row(listOf(t))
        t is Term.Row && t.terms.size == 1 -> core(t.terms[0])
        else -> t
    }

    /** m/s, which needs no brackets for its square. */
    private fun Term.isUnit() = this is Term.Row && terms.all { it is Term.Id && it.upright || it is Term.Op && it.text in "/⋅·" }

    /** In brackets unless it is one thing: (a + b)/2, and x/(2y), as x/2y could be half of xy. Above the line 2x is clear ([twoX]). */
    private fun tight(whole: Term, twoX: Boolean = false): String = of(whole).let { s ->
        val t = core(whole)
        val one = t !is Term.Row && t !is Term.Frac || twoX && t is Term.Row && t.terms.size == 2 && t.terms[0] is Term.Num && t.terms[1] is Term.Id
        if (one || s.length <= 1) s else "($s)"
    }

    private fun script(t: Term.Script): String {
        val inner = core(t.base)
        val base = of(t.base).let { if ((inner is Term.Row && !inner.isUnit() || inner is Term.Frac || inner is Term.Root) && it.length > 1) "($it)" else it }
        // What stands on an arrow or a brace is a remark, no power: → [· 2].
        if (t.limits && t.base.let { it is Term.Op && it.kind == Kind.RELATION || it is Term.Marked && it.mark in BRACES }) {
            val remark = listOfNotNull(t.sup, t.sub).map(::of).filter { it.isNotBlank() }.joinToString("; ")
            return if (remark.isEmpty()) base else "$base [$remark]"
        }
        fun put(part: Term?, small: Map<Char, Char>, mark: String) = if (part == null) "" else of(part).let { raised(it.replace(" ", ""), small) ?: (mark + if (it.length == 1) it else "($it)") }
        return base + put(t.sub, DOWN, "_") + put(t.sup, UP, "^")
    }

    private fun raised(s: String, small: Map<Char, Char>): String? = if (s.all { it in small }) s.map { small.getValue(it) }.joinToString("") else null

    private val UP = "0123456789+−=()nix′TabckmtdR".zip("⁰¹²³⁴⁵⁶⁷⁸⁹⁺⁻⁼⁽⁾ⁿⁱˣ′ᵀᵃᵇᶜᵏᵐᵗᵈᴿ").toMap()
    private val DOWN = "0123456789+−=()aeoxhklmnpstijruv".zip("₀₁₂₃₄₅₆₇₈₉₊₋₌₍₎ₐₑₒₓₕₖₗₘₙₚₛₜᵢⱼᵣᵤᵥ").toMap() + (',' to ',')
    private val ROOTS = mapOf("3" to "∛", "4" to "∜")
    private val MARKS = mapOf("→" to "\u20D7", "←" to "\u20D6", "↔" to "\u20E1", "‾" to "\u0304", "ˇ" to "\u030C", "˘" to "\u0306", "´" to "\u0301", "`" to "\u0300", "˚" to "\u030A", "^" to "\u0302", "~" to "\u0303", "˙" to "\u0307", "¨" to "\u0308")
}
