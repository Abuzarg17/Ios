package app.printjet

/**
 * Ticking pages on the print screen: the strip of pages under the preview, its larger grid and
 * the Pages sheet. Pure, so the maths is unit-tested on the JVM. Every function takes the
 * document's page count and never returns a choice that keeps an index past its end.
 */
object PagePicker {

    /** The pages that print with [choice], as the strip shows them ticked. */
    fun ticked(count: Int, choice: PageChoice): Set<Int> = Imposition.pages(count, clamp(choice, count)).toSet()

    /**
     * Ticks page [index] if it doesn't print, unticks it if it does. The first tap turns the
     * choice into picked pages, starting from what the current one (all, odd, even or a range)
     * would have printed, so no other tick moves.
     */
    fun toggle(choice: PageChoice, count: Int, index: Int): PageChoice {
        if (index !in 0 until count) return clamp(choice, count)
        val picking = picking(choice, count)
        val now = picking.selected
        return picking.copy(selected = if (index in now) now - index else now + index)
    }

    /**
     * The pages Odd or Even prints in a [count]-page document, for the Pages sheet: all of them
     * when there are three or fewer ("2, 4"), else the first three and "…". Null for other sets.
     */
    fun setDetail(set: PageSet, count: Int): String? {
        val first = when (set) {
            PageSet.ODD -> 1
            PageSet.EVEN -> 2
            else -> return null
        }
        if (set == PageSet.EVEN && count < 2) return "This document has one page"
        val pages = (first..count step 2).toList()
        if (pages.isEmpty()) return null
        return pages.take(3).joinToString(", ") + if (pages.size > 3) "…" else ""
    }

    /** Every page prints. The pages picked before are kept for the grid's Picked. */
    fun all(choice: PageChoice, count: Int): PageChoice = clamp(choice, count).copy(set = PageSet.ALL)

    /** No page prints until one is ticked again. */
    fun none(choice: PageChoice): PageChoice = choice.copy(set = PageSet.SELECTED, selected = emptySet())

    /** Every page ticked, still as picked pages (the Pages sheet's grid stays open). */
    fun pickAll(choice: PageChoice, count: Int): PageChoice =
        choice.copy(set = PageSet.SELECTED, selected = (0 until count.coerceAtLeast(0)).toSet())

    /**
     * Picked pages, as the grid's Picked and the Pages sheet's Choose pages ask for them: the
     * pages picked before, or when none were, what prints now.
     */
    fun picked(choice: PageChoice, count: Int): PageChoice {
        val clamped = clamp(choice, count)
        return when {
            clamped.set == PageSet.SELECTED -> clamped
            clamped.selected.isNotEmpty() -> clamped.copy(set = PageSet.SELECTED)
            else -> picking(clamped, count)
        }
    }

    /** All, odd, even, a range or picked pages, as the grid's buttons and the Pages sheet's rows choose them. */
    fun show(choice: PageChoice, count: Int, set: PageSet): PageChoice =
        if (set == PageSet.SELECTED) picked(choice, count) else clamp(choice, count).copy(set = set)

    /** Forgets picked pages past the end of a document of [count] pages. */
    fun clamp(choice: PageChoice, count: Int): PageChoice =
        if (choice.selected.all { it in 0 until count }) choice
        else choice.copy(selected = choice.selected.filterTo(HashSet()) { it in 0 until count })

    /**
     * Why nothing prints, for the footer under a disabled Print button; null when something does.
     * [photos]: the document is photos, and the words say so.
     */
    fun nothingReason(choice: PageChoice, count: Int, photos: Boolean = false): String? = when {
        count <= 0 -> if (photos) "There are no photos to print" else "This document has no pages"
        ticked(count, choice).isNotEmpty() -> null
        choice.set == PageSet.RANGE && choice.range.isBlank() -> "Type the pages to print in Pages"
        choice.set == PageSet.RANGE -> "Check the page range in Pages"
        choice.set == PageSet.EVEN -> if (photos) "There is no second photo" else "This document has no even pages"
        else -> if (photos) "Tick at least one photo" else "Tick at least one page"
    }

    /**
     * [choice] as picked pages ticking exactly what it prints. A backwards range ("3-1") keeps
     * printing backwards; any other order a range spells out becomes document order.
     */
    private fun picking(choice: PageChoice, count: Int): PageChoice {
        if (choice.set == PageSet.SELECTED) return clamp(choice, count)
        val pages = Imposition.pages(count, choice.copy(reverse = false))
        val backwards = choice.set == PageSet.RANGE && pages.size > 1 && pages.zipWithNext().all { (a, b) -> a > b }
        return choice.copy(set = PageSet.SELECTED, reverse = choice.reverse != backwards, selected = pages.toSet())
    }
}
