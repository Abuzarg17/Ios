package app.printjet.math

/** A formula, read from LaTeX; MathMl and MathText write it. */
internal sealed interface Term {
    data class Row(val terms: List<Term>) : Term
    data class Num(val text: String, val bold: Boolean = false) : Term

    /** A letter, set slanted as a variable unless [upright]. */
    data class Id(val text: String, val upright: Boolean = false, val bold: Boolean = false) : Term

    /** A function's name: sin, log. */
    data class Fn(val name: String) : Term

    /** [high]: how high \big and its like make a bracket, in em. */
    data class Op(val text: String, val kind: Kind = Kind.PLAIN, val high: Double = 0.0) : Term
    data class Words(val text: String) : Term
    data class Space(val em: Double) : Term

    /** [big]: full-sized in a line of text too. */
    data class Frac(val top: Term, val bottom: Term, val line: Boolean = true, val big: Boolean = false) : Term
    data class Root(val of: Term, val index: Term? = null) : Term

    /** [limits]: over and under the base, not beside it. */
    data class Script(val base: Term, val sub: Term?, val sup: Term?, val limits: Boolean) : Term

    /** A [mark] over or under [of]; a [wide] one covers all of it. */
    data class Marked(val of: Term, val mark: String, val wide: Boolean, val under: Boolean = false) : Term

    /** Brackets as high as what is in them; an empty one isn't there. */
    data class Fence(val open: String, val of: Term, val close: String) : Term

    /** [align]: l, c or r for each column, with | for a line before it or after the last one; [lines]: the rows with a line above, the number of rows for one at the end. */
    data class Grid(val rows: List<List<Term>>, val align: String, val lines: Set<Int> = emptySet(), val kind: Table = Table.PLAIN) : Term

    /** Equations below each other have their own spaces: ALIGN a wide one before every further equation, SYSTEM none, ARRAY is eqnarray. */
    enum class Table { PLAIN, ALIGN, SYSTEM, ARRAY }

    /** Leaves its space free. */
    data class Blank(val of: Term) : Term
    data class Struck(val of: Term) : Term
    data class Boxed(val of: Term) : Term

    /** What an operator is decides the space around it, and where a long formula may break. */
    enum class Kind { PLAIN, BINARY, RELATION, OPEN, CLOSE, COMMA, BIG }
}

/**
 * Reads the part of LaTeX that school and university mathematics needs. It never fails: a
 * command it doesn't know stands there as its name, a bracket that is missing is thought of.
 */
internal class Latex private constructor(private val s: String) {
    private var i = 0
    private var depth = 0

    companion object {
        fun read(latex: String): Term {
            val rows = Latex(repaired(latex).trim()).rows { false }
            return if (rows.size == 1 && rows[0].size == 1) rows[0][0] else Term.Grid(rows, "rl", kind = Term.Table.ALIGN)
        }

        /**
         * In JSON "\frac" is a form feed and "rac" unless the backslash was doubled; the same
         * goes for \beta, \theta, \right and \neq. \nu, \ni and \ne stay lost: a new line that starts
         * with the variable u, i or e is more common.
         */
        internal fun repaired(s: String) = s.replace("\u000C", "\\f").replace("\b", "\\b")
            .replace(Regex("\t(?=[a-zA-Z])"), "\\\\t")
            .replace(Regex("\r(?=[a-zA-Z])"), "\\\\r")
            .replace(Regex("\n(?=(eq|abla|ot|otin|eg|mid|leq|geq|parallel|subseteq|exists)(?![a-zA-Z]))"), "\\\\n")

        private const val DEEP = 40
        private val SPECIAL = Regex("""\\[%$#&_{},;: ]|\\[a-zA-Z]+ ?|[{}$~]""")

        /** Where a formula within words starts or ends. */
        private val FORMULA = Regex("""(?<!\\)\$|\\[()]""")
        private val EMPTY = Term.Row(emptyList())
    }

    private fun peek(text: String) = s.startsWith(text, i)

    private fun blanks() {
        while (i < s.length && s[i].isWhitespace()) i++
    }

    /** The command at [i], without its backslash, not yet taken: letters, or one other character. */
    private fun command(): String? {
        if (i >= s.length || s[i] != '\\') return null
        var to = i + 1
        while (to < s.length && s[to] in LETTERS) to++
        return if (to > i + 1) s.substring(i + 1, to) else s.substring(i + 1, minOf(i + 2, s.length))
    }

    private fun at(name: String) = command() == name

    private fun take(name: String) {
        i += 1 + name.length
        if (name.firstOrNull() in LETTERS) blanks()
        if (i > s.length) i = s.length
    }

    /** Rows of cells up to [end], for tables and for what has line breaks of its own. */
    private fun rows(lines: MutableSet<Int> = mutableSetOf(), end: () -> Boolean): List<List<Term>> {
        val rows = mutableListOf(mutableListOf<Term>())
        while (true) {
            blanks()
            while (command() in RULES) {
                val rule = command()!!
                take(rule)
                if (rule == "cline") words()
                blanks()
                lines += rows.size - 1
            }
            rows.last() += row { peek("&") || command() in BREAKS || command() in RULES || end() }
            when {
                i >= s.length || end() -> break
                peek("&") -> i++
                command() in RULES -> {}
                else -> {
                    take(command()!!)
                    // A distance to the next row: \\[4pt]
                    option()
                    rows += mutableListOf<Term>()
                }
            }
        }
        // The last row often ends with a break too.
        if (rows.size > 1 && rows.last().all { it == EMPTY }) rows.removeAt(rows.lastIndex)
        return rows
    }

    private fun row(end: () -> Boolean): Term {
        val out = mutableListOf<Term>()
        depth++
        while (true) {
            blanks()
            if (i >= s.length || end()) break
            val from = i
            val term = if (depth > DEEP) Term.Id(s[i++].toString()) else term(out)
            if (term != null) out += term
            if (i == from) i++
        }
        depth--
        return out.singleOrNull() ?: Term.Row(out)
    }

    /** Passes over a distance or a place in square brackets. */
    private fun option() {
        if (peek("[")) s.indexOf(']', i).let { if (it in 0..i + 8) i = it + 1 }
    }

    /** What a command works on: a group in braces, or the next sign. */
    private fun argument(): Term {
        blanks()
        if (i >= s.length) return EMPTY
        if (s[i] == '{') return group()
        if (s[i] == '}' || depth > DEEP) return EMPTY
        if (s[i].isDigit()) return Term.Num(s[i++].toString())
        depth++
        return (atom() ?: EMPTY).also { depth-- }
    }

    private fun group(): Term {
        i++
        return row { peek("}") }.also { if (peek("}")) i++ }
    }

    /** The words of a group, with the formulas in them: \text{if $x \ge 0$}. */
    private fun text(): Term {
        val parts = raw().split(FORMULA)
        val terms = parts.mapIndexed { n, part -> if (n % 2 == 1) read(part) else Term.Words(said(part)) }.filter { it != EMPTY && it != Term.Words("") }
        return terms.singleOrNull() ?: if (terms.isEmpty()) Term.Words("") else Term.Row(terms)
    }

    /** The plain text of a group. */
    private fun words(): String = said(raw())

    /** A group as it was written. */
    private fun raw(): String {
        blanks()
        if (!peek("{")) return if (i < s.length) s[i++].toString() else ""
        var open = 0
        val from = i + 1
        while (i < s.length) {
            when (s[i]) {
                '\\' -> i++
                '{' -> open++
                '}' -> if (--open == 0) break
            }
            i++
        }
        val text = s.substring(minOf(from, s.length), minOf(i, s.length))
        i = minOf(i + 1, s.length)
        return text
    }

    /** At once, so that \$ stays and a bare $ goes. */
    private fun said(text: String): String = text.replace(SPECIAL) { m ->
        val sign = m.value
        val name = sign.drop(1).trimEnd()
        when {
            sign == "~" || sign.length == 2 && sign[1] in ",;: " -> " "
            sign.length == 2 && sign[1] in "%$#&_{}" -> name
            else -> LETTER[name] ?: (BINARY[name] ?: RELATION[name])?.let { if (sign.endsWith(' ')) "$it " else it } ?: ""
        }
    }

    /** One term with what stands above and below its line. */
    private fun term(before: MutableList<Term>): Term? {
        val base = if (peek("^") || peek("_") || peek("'")) EMPTY else atom() ?: return null
        var sub: Term? = null
        var sup: Term? = null
        var limits = base is Term.Op && base.kind == Term.Kind.BIG && base.text !in INTEGRALS || base is Term.Fn && base.name in WITH_LIMITS ||
            base is Term.Marked && base.wide && base.mark in BRACES
        while (true) {
            blanks()
            when {
                at("limits") -> { take("limits"); limits = true }
                at("nolimits") -> { take("nolimits"); limits = false }
                peek("^") && (sup == null || sup.isPrimes()) -> { i++; sup = joined(sup, argument()) }
                peek("_") && sub == null -> { i++; sub = argument() }
                peek("'") && (sup == null || sup.isPrimes()) -> { i++; sup = joined(sup, Term.Op("′")) }
                else -> break
            }
        }
        if (sub == null && sup == null) return base
        // 90^\circ is ninety degrees, not ninety to the power of a ring.
        if (sup in RINGS && sub == null) {
            if (base != EMPTY) before += base
            return Term.Id("°", upright = true)
        }
        return Term.Script(base, sub, sup, limits)
    }

    private fun Term.isPrimes(): Boolean = this == Term.Op("′") || this is Term.Row && terms.isNotEmpty() && terms.all { it == Term.Op("′") }

    private fun joined(a: Term?, b: Term): Term = if (a == null) b else Term.Row((if (a is Term.Row) a.terms else listOf(a)) + b)

    private fun atom(): Term? {
        val c = s[i]
        return when {
            // Braces make a sign an ordinary one, without space around it: 0{,}5.
            c == '{' -> group().let { if (it is Term.Op && it.kind != Term.Kind.BIG) it.copy(kind = Term.Kind.PLAIN) else it }
            c == '\\' -> command()!!.let { take(it); command(it) }
            c.isDigit() || (c == '.' && s.getOrNull(i + 1)?.isDigit() == true) -> number()
            c in LETTERS -> { i++; Term.Id(c.toString()) }
            c == '}' || c == '&' || c == '$' -> { i++; null }
            c == '~' -> { i++; Term.Space(0.25) }
            c.isLetter() && c !in '\u0370'..'\u03FF' -> {
                val from = i
                while (i < s.length && (s[i].isLetter() && s[i] !in LETTERS || Character.getType(s[i]) == Character.NON_SPACING_MARK.toInt())) i++
                Term.Words(s.substring(from, i))
            }
            c.isLetter() -> { i++; Term.Id(c.toString()) }
            Character.isHighSurrogate(c) && i + 1 < s.length -> { i += 2; Term.Id(s.substring(i - 2, i), upright = true) }
            else -> { i++; sign(c) }
        }
    }

    /** Digits with their point, and what LaTeX needs braces for: 3{,}5 and 12{.}000. */
    private fun number(): Term {
        val b = StringBuilder()
        while (i < s.length) {
            val c = s[i]
            when {
                c.isDigit() || (c == '.' && s.getOrNull(i + 1)?.isDigit() == true) -> { b.append(c); i++ }
                c == '{' && s.getOrNull(i + 1) in setOf(',', '.') && s.getOrNull(i + 2) == '}' && s.getOrNull(i + 3)?.isDigit() == true -> { b.append(s[i + 1]); i += 3 }
                else -> break
            }
        }
        return Term.Num(b.toString())
    }

    private fun sign(c: Char): Term = when (c) {
        '-' -> Term.Op("−", Term.Kind.BINARY)
        '*' -> Term.Op("∗", Term.Kind.BINARY)
        '+', '±', '∓', '·', '×', '÷', '∘', '∩', '∪', '∧', '∨', '−', '⋅' -> Term.Op(c.toString(), Term.Kind.BINARY)
        '=', '<', '>', ':', '≤', '≥', '≠', '≈', '≡', '∼', '≅', '∈', '∉', '→', '⇒', '⇔', '⟹', '⟺', '⊂', '⊆', '∥', '⊥', '∣', '∝' -> Term.Op(c.toString(), Term.Kind.RELATION)
        '(', '[' -> Term.Op(c.toString(), Term.Kind.OPEN)
        ')', ']', '!' -> Term.Op(c.toString(), Term.Kind.CLOSE)
        ',', ';' -> Term.Op(c.toString(), Term.Kind.COMMA)
        '∑', '∏', '∫' -> Term.Op(c.toString(), Term.Kind.BIG)
        '%', '°', '∞', '€', '£', '∅' -> Term.Id(c.toString(), upright = true)
        else -> Term.Op(c.toString())
    }

    private fun command(name: String): Term? {
        LETTER[name]?.let { return Term.Id(it, upright = it[0] !in 'α'..'ω' && it[0] !in "ϵϑϕϖϱı") }
        BINARY[name]?.let { return Term.Op(it, Term.Kind.BINARY) }
        RELATION[name]?.let { return Term.Op(it, Term.Kind.RELATION) }
        BIG[name]?.let { return Term.Op(it, Term.Kind.BIG) }
        BRACKET[name]?.let { return Term.Op(it, if (name[0] in "r}") Term.Kind.CLOSE else if (name[0] in "l{") Term.Kind.OPEN else Term.Kind.PLAIN) }
        SPACE[name]?.let { return if (it == 0.0) null else Term.Space(it) }
        ACCENT[name]?.let { (mark, wide) ->
            val of = argument()
            return Term.Marked(of, mark, wide || of is Term.Row, under = name.startsWith("under"))
        }
        if (name in FUNCTIONS) return Term.Fn(name)
        HEIGHT[name.trimEnd('l', 'r', 'm')]?.let { high ->
            val mark = bracket()
            val kind = when (name.last()) {
                'l' -> Term.Kind.OPEN
                'r' -> Term.Kind.CLOSE
                'm' -> Term.Kind.RELATION
                else -> mark.firstOrNull()?.let { sign(it) as? Term.Op }?.kind ?: Term.Kind.PLAIN
            }
            return Term.Op(mark, kind, high)
        }
        return when (name) {
            "frac", "tfrac", "dfrac", "cfrac" -> Term.Frac(argument(), argument(), big = name[0] in "dc")
            "binom", "dbinom", "tbinom" -> Term.Fence("(", Term.Frac(argument(), argument(), line = false, big = name[0] == 'd'), ")")
            "sqrt" -> {
                blanks()
                val index = if (peek("[")) { i++; row { peek("]") }.also { if (peek("]")) i++ } } else null
                Term.Root(argument(), index)
            }
            "left" -> {
                val open = bracket()
                val inside = row { at("right") }
                if (at("right")) take("right")
                Term.Fence(open, inside, bracket())
            }
            "right" -> { bracket(); null }
            "middle" -> Term.Op(bracket(), Term.Kind.RELATION)
            "text", "textrm", "textbf", "textit", "textsf", "texttt", "textnormal", "mbox", "hbox", "emph" -> text()
            "mathrm", "mathsf", "mathtt" -> argument().upright()
            "operatorname" -> { if (peek("*")) i++; Term.Fn(words()) }
            "mathbb" -> Term.Id(words().map(::doubled).joinToString(""), upright = true)
            "mathbf", "boldsymbol", "bm", "pmb" -> argument().bold()
            "mathcal", "mathscr", "mathfrak", "mathit", "mathop", "mathbin", "mathrel", "mathord", "displaylines" -> argument()
            "phantom", "hphantom" -> Term.Blank(argument())
            "smash" -> { option(); argument() }
            // The number of an equation, which the text refers to.
            "tag" -> {
                val bare = peek("*").also { if (it) i++ }
                val number = text()
                Term.Row(listOf(Term.Space(2.0)) + if (bare) listOf(number) else listOf(Term.Words("("), number, Term.Words(")")))
            }
            "vphantom", "cline", "label", "vspace", "hspace", "require" -> { if (peek("*")) i++; words(); if (name == "hspace") Term.Space(1.0) else null }
            "color", "textcolor" -> { words(); if (name == "textcolor") argument() else null }
            "cancel", "bcancel", "xcancel", "sout" -> Term.Struck(argument())
            "boxed", "fbox" -> Term.Boxed(if (name == "fbox") text() else argument())
            "overset", "stackrel" -> {
                val over = argument()
                val of = argument()
                if (over is Term.Op && over.text == "⌢") Term.Marked(of, "⏜", wide = true) else Term.Script(of, null, over, limits = true)
            }
            "underset" -> { val under = argument(); Term.Script(argument(), under, null, limits = true) }
            "xrightarrow", "xleftarrow" -> {
                val under = if (peek("[")) { i++; row { peek("]") }.also { if (peek("]")) i++ } } else null
                Term.Script(Term.Op(if (name == "xrightarrow") "→" else "←", Term.Kind.RELATION), under, argument(), limits = true)
            }
            "substack" -> if (peek("{")) { i++; Term.Grid(rows { peek("}") }, "c").also { if (peek("}")) i++ } } else null
            "pmod" -> Term.Row(listOf(Term.Space(0.5), Term.Op("(", Term.Kind.OPEN), Term.Fn("mod"), Term.Space(0.2), argument(), Term.Op(")", Term.Kind.CLOSE)))
            "not" -> argument().let {
                when {
                    it is Term.Op -> it.copy(text = NOT[it.text] ?: (it.text + SLASH))
                    it is Term.Id && it.text in NOT -> it.copy(text = NOT.getValue(it.text))
                    else -> Term.Struck(it)
                }
            }
            "begin" -> table(words())
            "end" -> { words(); null }
            "%", "$", "#", "&", "_" -> Term.Id(name, upright = true)
            in BREAKS -> null
            "|" -> Term.Op("‖")
            else -> if (name.isBlank()) null else Term.Fn(name)
        }
    }

    /** The bracket after \left, \right and \big; empty for a dot. */
    private fun bracket(): String {
        blanks()
        if (i >= s.length) return ""
        command()?.let { take(it); return BRACKET[it] ?: if (it == "|") "‖" else "" }
        val c = s[i++]
        return if (c == '.') "" else c.toString()
    }

    private fun table(name: String): Term {
        val kind = name.removeSuffix("*")
        var align = when (kind) {
            "cases", "rcases", "dcases" -> "l"
            "aligned", "align", "split", "flalign", "alignedat", "alignat" -> "rl"
            "eqnarray" -> "rcl"
            else -> "c"
        }
        // Where the table stands in its line, as in \begin{array}[t]{cc}
        if (listOf("[t]", "[b]", "[c]", "[l]", "[r]").any(::peek)) option()
        if (kind == "array" || kind == "tabular") words().filter { it in "lcr|" }.let { if (it.isNotEmpty()) align = it }
        if (kind == "alignedat" || kind == "alignat") words()
        val lines = mutableSetOf<Int>()
        val rows = rows(lines) { at("end") }
        if (at("end")) { take("end"); words() }
        val grid = if (rows.size == 1 && rows[0].size == 1 && kind !in FENCES) rows[0][0] else Term.Grid(
            rows, align, lines,
            when (kind) {
                "aligned", "align", "split", "flalign" -> Term.Table.ALIGN
                "alignedat", "alignat" -> Term.Table.SYSTEM
                "eqnarray" -> Term.Table.ARRAY
                else -> Term.Table.PLAIN
            }
        )
        val (open, close) = FENCES[kind] ?: return grid
        return Term.Fence(open, grid, close)
    }

    /** Letters that belong together become one word: "cm", "kg". */
    private fun Term.upright(): Term = when (this) {
        is Term.Id -> copy(upright = true)
        is Term.Row -> terms.fold(mutableListOf<Term>()) { out, t ->
            val last = out.lastOrNull()
            if (t is Term.Id && last is Term.Id) out[out.lastIndex] = Term.Id(last.text + t.text, upright = true) else out += t.upright()
            out
        }.let { it.singleOrNull() ?: Term.Row(it) }
        is Term.Script -> copy(base = base.upright(), sub = sub?.upright(), sup = sup?.upright())
        is Term.Frac -> copy(top = top.upright(), bottom = bottom.upright())
        else -> this
    }

    /** Latin letters stand upright then, as in a book. */
    private fun Term.bold(): Term = when (this) {
        is Term.Row -> Term.Row(terms.map { it.bold() })
        is Term.Id -> copy(upright = upright || text.all { it in LETTERS }, bold = true)
        is Term.Num -> copy(bold = true)
        is Term.Script -> copy(base = base.bold(), sub = sub?.bold(), sup = sup?.bold())
        is Term.Frac -> copy(top = top.bold(), bottom = bottom.bold())
        else -> this
    }
}

private fun String(code: Int) = String(Character.toChars(code))

private fun doubled(c: Char): String = "ℂℍℕℙℚℝℤ".getOrNull("CHNPQRZ".indexOf(c))?.toString() ?: if (c in 'A'..'Z') String(0x1D538 + (c - 'A')) else c.toString()

private val LETTERS = ('a'..'z') + ('A'..'Z')
private val RINGS = setOf<Term?>(Term.Op("∘", Term.Kind.BINARY), Term.Id("°", upright = true))
private const val INTEGRALS = "∫∬∭∮∯"
internal const val BRACES = "⏞⏟"

/** Laid over the sign before it. */
internal const val SLASH = '\u0338'
private val RULES = setOf("hline", "cline", "toprule", "midrule", "bottomrule")

/** What ends a row. */
private val BREAKS = setOf("\\", "cr", "newline")

private fun table(text: String): Map<String, String> = text.trim().split(Regex("\\s+")).chunked(2).associate { (name, sign) -> name to sign }

private val LETTER = table(
    """alpha α beta β gamma γ delta δ epsilon ϵ varepsilon ε zeta ζ eta η theta θ vartheta ϑ iota ι kappa κ lambda λ mu μ nu ν xi ξ pi π varpi ϖ
    rho ρ varrho ϱ sigma σ varsigma ς tau τ upsilon υ phi ϕ varphi φ chi χ psi ψ omega ω Gamma Γ Delta Δ Theta Θ Lambda Λ Xi Ξ Pi Π Sigma Σ
    Upsilon Υ Phi Φ Psi Ψ Omega Ω infty ∞ partial ∂ nabla ∇ hbar ℏ ell ℓ Re ℜ Im ℑ aleph ℵ emptyset ∅ varnothing ∅ forall ∀ exists ∃ nexists ∄
    degree ° angle ∠ measuredangle ∡ triangle △ square □ Box □ blacksquare ■ qed ■ checkmark ✓ dots … ldots … dotsc … dotso … hdots … cdots ⋯ dotsb ⋯ dotsm ⋯ dotsi ⋯ vdots ⋮ ddots ⋱
    neg ¬ lnot ¬ top ⊤ bot ⊥ prime ′ euro € pounds £ imath ı bigcirc ○ star ⋆ bullet • sphericalangle ∢ blacktriangle ▲ triangledown ▽ bigtriangleup △ diamond ⋄
    lozenge ◊ Diamond ◊ bigstar ★ complement ∁ cent ¢ yen ¥ textdegree ° permil ‰ perthousand ‰ N ℕ Z ℤ Q ℚ R ℝ"""
)
private val BINARY = table(
    """pm ± mp ∓ cdot ⋅ times × div ÷ ast ∗ circ ∘ cap ∩ cup ∪ setminus ∖ backslash ∖ wedge ∧ land ∧ vee ∨ lor ∨ oplus ⊕ ominus ⊖ otimes ⊗ odot ⊙ bmod mod smallsetminus ∖ uplus ⊎ sqcap ⊓ sqcup ⊔ centerdot ⋅ dagger †"""
)
private val RELATION = table(
    """le ≤ leq ≤ leqslant ≤ ge ≥ geq ≥ geqslant ≥ ne ≠ neq ≠ approx ≈ equiv ≡ sim ∼ simeq ≃ cong ≅ propto ∝ ll ≪ gg ≫ lt < gt > colon : in ∈ notin ∉ ni ∋
    subset ⊂ subseteq ⊆ supset ⊃ supseteq ⊇ nsubseteq ⊈ to → rightarrow → leftarrow ← gets ← leftrightarrow ↔ mapsto ↦ longrightarrow ⟶ longmapsto ↦
    Rightarrow ⇒ implies ⟹ Longrightarrow ⟹ Leftarrow ⇐ impliedby ⇐ Leftrightarrow ⇔ iff ⟺ Longleftrightarrow ⟺ uparrow ↑ downarrow ↓ rightleftharpoons ⇌
    parallel ∥ nparallel ∦ perp ⊥ mid ∣ nmid ∤ vdash ⊢ models ⊨ therefore ∴ because ∵ doteq ≐ triangleq ≜ coloneqq ≔ prec ≺ succ ≻ nearrow ↗ searrow ↘ swarrow ↙ nwarrow ↖ updownarrow ↕ Uparrow ⇑ Downarrow ⇓ longleftrightarrow ⟷
    longleftarrow ⟵ Longleftarrow ⟸ hookrightarrow ↪ rightharpoonup ⇀ leftharpoonup ↼ frown ⌢ smile ⌣ subsetneq ⊊ supsetneq ⊋ nsupseteq ⊉ leqq ≦ geqq ≧
    lesssim ≲ gtrsim ≳ ncong ≇ nless ≮ ngtr ≯ nleq ≰ ngeq ≱ vDash ⊨ asymp ≍ risingdotseq ≓ fallingdotseq ≒"""
)
private val BIG = table("sum ∑ prod ∏ coprod ∐ int ∫ iint ∬ iiint ∭ oint ∮ bigcup ⋃ bigcap ⋂ bigvee ⋁ bigwedge ⋀ bigoplus ⨁ bigotimes ⨂ bigodot ⨀ oiint ∯")
private val BRACKET = table("{ { } } lbrace { rbrace } langle ⟨ rangle ⟩ lfloor ⌊ rfloor ⌋ lceil ⌈ rceil ⌉ lvert | rvert | vert | lVert ‖ rVert ‖ Vert ‖ lbrack [ rbrack ] lparen ( rparen )")
private val NOT = mapOf(
    "=" to "≠", "∈" to "∉", "∋" to "∌", "∣" to "∤", "∥" to "∦", "<" to "≮", ">" to "≯", "≤" to "≰", "≥" to "≱", "⊂" to "⊄", "⊃" to "⊅", "⊆" to "⊈", "⊇" to "⊉",
    "≡" to "≢", "≅" to "≇", "∃" to "∄"
)

/** In em: a letter's bracket is about 0.9 high. */
private val HEIGHT = mapOf("big" to 1.2, "Big" to 1.6, "bigg" to 2.0, "Bigg" to 2.5)

/** Zero: only for LaTeX, nothing to see. */
private val SPACE = mapOf(
    "," to 0.17, ":" to 0.22, ">" to 0.22, ";" to 0.28, " " to 0.25, "quad" to 1.0, "qquad" to 2.0, "enspace" to 0.5, "thinspace" to 0.17,
    "!" to 0.0, "displaystyle" to 0.0, "textstyle" to 0.0, "scriptstyle" to 0.0, "limits" to 0.0, "nolimits" to 0.0, "nonumber" to 0.0, "notag" to 0.0,
    "hline" to 0.0, "bf" to 0.0, "it" to 0.0, "rm" to 0.0, "small" to 0.0, "large" to 0.0, "strut" to 0.0, "mathstrut" to 0.0, "nobreak" to 0.0, "allowbreak" to 0.0, "hfill" to 1.0
)

/** The mark, and whether it covers all of what is under it. */
private val ACCENT = mapOf(
    "vec" to ("→" to false), "bar" to ("‾" to false), "hat" to ("^" to false), "tilde" to ("~" to false), "dot" to ("˙" to false), "ddot" to ("¨" to false),
    "overline" to ("‾" to true), "underline" to ("_" to true), "overrightarrow" to ("→" to true), "overleftarrow" to ("←" to true), "widehat" to ("^" to true), "widetilde" to ("~" to true),
    "overbrace" to ("⏞" to true), "underbrace" to ("⏟" to true),
    "overleftrightarrow" to ("↔" to true), "underrightarrow" to ("→" to true), "underleftarrow" to ("←" to true), "overparen" to ("⏜" to true), "wideparen" to ("⏜" to true),
    "overarc" to ("⏜" to true), "underparen" to ("⏝" to true), "check" to ("ˇ" to false), "breve" to ("˘" to false), "acute" to ("´" to false), "grave" to ("`" to false), "mathring" to ("˚" to false)
)
private val FUNCTIONS = ("sin cos tan cot sec csc arcsin arccos arctan sinh cosh tanh coth log ln lg exp lim limsup liminf max min sup inf det gcd lcm ggT kgV deg dim ker arg mod Pr " +
    "tg ctg arctg sh ch th").split(" ").toSet()
private val WITH_LIMITS = setOf("lim", "limsup", "liminf", "max", "min", "sup", "inf", "det", "gcd")
private val FENCES = mapOf(
    "pmatrix" to ("(" to ")"), "bmatrix" to ("[" to "]"), "Bmatrix" to ("{" to "}"), "vmatrix" to ("|" to "|"), "Vmatrix" to ("‖" to "‖"),
    "cases" to ("{" to ""), "dcases" to ("{" to ""), "rcases" to ("" to "}")
)
