package app.printjet.word

/**
 * Indents that hold on paper as the file gives them, and give way when the text is fitted to a
 * phone's screen: there the page's style sets --most, the widest an indent may be, and --reach,
 * how far text may stand left of its column (OfficePages.flowing). Without them nothing changes.
 */
internal object Fitted {
    /** Up to this many points an indent does no harm on any screen. */
    private const val SMALL = 40.0

    /** An indent of [pt] points into the column. */
    fun inwards(pt: Double): String = if (pt <= SMALL) "${fmt(pt)}pt" else "min(${fmt(pt)}pt,var(--most,9999pt))"

    /** One that hangs out of the column; [pt] is negative. */
    fun outwards(pt: Double): String = "max(${fmt(pt)}pt,var(--reach,-9999pt))"

    /** The first line's indent; a hanging one never starts further left than the column in a paragraph indented by [left]. */
    fun first(pt: Double, left: Double): String = when {
        pt >= 0 -> inwards(pt)
        // It stays inside whatever the screen does to the paragraph's own indent.
        left <= SMALL && -pt <= left -> "${fmt(pt)}pt"
        else -> "max(${fmt(pt)}pt,calc(${if (left > 0) inwards(left) else "0pt"}*-1 + var(--reach,-9999pt)))"
    }

    /** CSS of tabs (span.t): sized by assets/word/layout.js, [usual] points apart where there is no stop. */
    fun tabs(usual: Double): String =
        ".t{display:inline-block;width:${fmt(usual / 2)}pt;height:0.8em}" +
            ".t.l-dot{background:radial-gradient(circle,currentColor 0.5pt,transparent 0.7pt) left bottom/3.6pt 1.6pt repeat-x}" +
            ".t.l-middleDot{background:radial-gradient(circle,currentColor 0.5pt,transparent 0.7pt) left 60%/3.6pt 1.6pt repeat-x}" +
            ".t.l-hyphen{background:linear-gradient(currentColor,currentColor) left 60%/100% 0.6pt repeat-x}" +
            ".t.l-underscore,.t.l-heavy{border-bottom:0.75pt solid currentColor}"
}
