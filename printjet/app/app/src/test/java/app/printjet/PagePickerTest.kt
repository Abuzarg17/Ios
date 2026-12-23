package app.printjet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The page picker's maths: ticking pages on the strip and in the grid of the print screen. */
class PagePickerTest {

    private fun choice(set: PageSet, selected: Set<Int> = emptySet(), range: String = "", reverse: Boolean = false) =
        PageChoice(set, range, reverse, selected)

    @Test
    fun theFirstTapStartsFromAllPages() {
        val c = PagePicker.toggle(PageChoice(), 6, 2)
        assertEquals(PageSet.SELECTED, c.set)
        assertEquals("only page 3 moved", setOf(0, 1, 3, 4, 5), c.selected)
        assertEquals(listOf(0, 1, 3, 4, 5), Imposition.pages(6, c))
    }

    @Test
    fun theFirstTapStartsFromOddOrEvenPages() {
        val odd = choice(PageSet.ODD)
        assertEquals("page 2 added to 1, 3, 5", setOf(0, 1, 2, 4), PagePicker.toggle(odd, 6, 1).selected)
        assertEquals("page 1 taken out of 1, 3, 5", setOf(2, 4), PagePicker.toggle(odd, 6, 0).selected)
        val even = choice(PageSet.EVEN)
        assertEquals("page 6 taken out of 2, 4, 6", setOf(1, 3), PagePicker.toggle(even, 6, 5).selected)
        assertEquals("page 1 added to 2, 4, 6", setOf(0, 1, 3, 5), PagePicker.toggle(even, 6, 0).selected)
    }

    @Test
    fun theFirstTapStartsFromARange() {
        val c = PagePicker.toggle(choice(PageSet.RANGE, range = "2-4"), 6, 5)
        assertEquals(setOf(1, 2, 3, 5), c.selected)
        assertEquals("the range text is kept for the Range row", "2-4", c.range)
        val unreadable = PagePicker.toggle(choice(PageSet.RANGE, range = "x"), 6, 0)
        assertEquals("an unreadable range printed nothing, so only the tapped page prints", setOf(0), unreadable.selected)
    }

    @Test
    fun aBackwardsRangeKeepsPrintingBackwards() {
        val c = PagePicker.toggle(choice(PageSet.RANGE, range = "3-1"), 6, 4)
        assertEquals(listOf(4, 2, 1, 0), Imposition.pages(6, c))
        // "Print in reverse order" on top of a backwards range prints forwards, before and after.
        val turned = PagePicker.toggle(choice(PageSet.RANGE, range = "3-1", reverse = true), 6, 4)
        assertEquals(listOf(0, 1, 2), Imposition.pages(6, choice(PageSet.RANGE, range = "3-1", reverse = true)))
        assertEquals(listOf(0, 1, 2, 4), Imposition.pages(6, turned))
    }

    @Test
    fun reverseOrderIsKept() {
        val c = PagePicker.toggle(choice(PageSet.ALL, reverse = true), 5, 0)
        assertEquals(listOf(4, 3, 2, 1), Imposition.pages(5, c))
    }

    @Test
    fun aSecondTapUndoesTheFirst() {
        val once = PagePicker.toggle(PageChoice(), 4, 1)
        val twice = PagePicker.toggle(once, 4, 1)
        assertEquals(PagePicker.ticked(4, PageChoice()), PagePicker.ticked(4, twice))
        assertEquals("picked pages from then on", PageSet.SELECTED, twice.set)
    }

    @Test
    fun allAndNone() {
        val picked = choice(PageSet.SELECTED, setOf(1, 3))
        val none = PagePicker.none(picked)
        assertTrue(PagePicker.ticked(5, none).isEmpty())
        assertEquals("Tick at least one page", PagePicker.nothingReason(none, 5))

        val all = PagePicker.all(picked, 5)
        assertEquals(PageSet.ALL, all.set)
        assertEquals((0 until 5).toSet(), PagePicker.ticked(5, all))
        assertNull(PagePicker.nothingReason(all, 5))
        assertEquals("Picked brings the picked pages back", setOf(1, 3), PagePicker.ticked(5, PagePicker.picked(all, 5)))

        val pickAll = PagePicker.pickAll(none, 5)
        assertEquals("the Pages sheet's All stays on picked pages", PageSet.SELECTED, pickAll.set)
        assertEquals((0 until 5).toSet(), pickAll.selected)
    }

    @Test
    fun pickedStartsFromWhatPrintsWhenNothingWasPicked() {
        val fromOdd = PagePicker.picked(choice(PageSet.ODD), 5)
        assertEquals(PageSet.SELECTED, fromOdd.set)
        assertEquals(setOf(0, 2, 4), fromOdd.selected)
        assertEquals("from all pages", (0 until 3).toSet(), PagePicker.picked(PageChoice(), 3).selected)
    }

    @Test
    fun choosingASetKeepsThePickedPagesForLater() {
        val picked = choice(PageSet.SELECTED, setOf(0, 4))
        val odd = PagePicker.show(picked, 6, PageSet.ODD)
        assertEquals(setOf(0, 2, 4), PagePicker.ticked(6, odd))
        assertEquals(setOf(0, 4), PagePicker.show(odd, 6, PageSet.SELECTED).selected)
    }

    @Test
    fun noIndexPastTheEndIsKept() {
        // The same choice on a shorter document (another document, or one restored with fewer pages).
        val stale = choice(PageSet.SELECTED, setOf(0, 5, 9, -1))
        assertEquals(setOf(0, 5), PagePicker.clamp(stale, 6).selected)
        assertEquals(setOf(0), PagePicker.ticked(3, stale))
        assertEquals("a tap drops what is past the end", setOf(0, 1), PagePicker.toggle(stale, 3, 1).selected)
        assertEquals("a tap past the end ticks nothing", setOf(0), PagePicker.toggle(stale, 3, 7).selected)
        assertEquals(setOf(0), PagePicker.all(stale, 3).selected)
        assertEquals(setOf(0), PagePicker.picked(choice(PageSet.ODD, setOf(0, 8)), 3).selected)
        assertEquals("an untouched choice is the same object", PageChoice(), PagePicker.clamp(PageChoice(), 0))
        for (count in 0..12) for (set in PageSet.entries) {
            val c = PagePicker.toggle(choice(set, setOf(3, 11, 40), range = "2-40"), count, count / 2)
            assertTrue("$set on $count pages", c.selected.all { it in 0 until count })
            assertTrue("$set on $count pages prints", Imposition.pages(count, c).all { it in 0 until count })
        }
    }

    @Test
    fun whyNothingPrints() {
        assertEquals("Type the pages to print in Pages", PagePicker.nothingReason(choice(PageSet.RANGE, range = " "), 4))
        assertEquals("Check the page range in Pages", PagePicker.nothingReason(choice(PageSet.RANGE, range = "9"), 4))
        assertEquals("This document has no even pages", PagePicker.nothingReason(choice(PageSet.EVEN), 1))
        assertEquals("This document has no pages", PagePicker.nothingReason(PageChoice(), 0))
        assertNull(PagePicker.nothingReason(choice(PageSet.RANGE, range = "2"), 4))
        // Every page unticked; for photos the words say photos.
        val none = PagePicker.none(PageChoice())
        assertEquals("Tick at least one page", PagePicker.nothingReason(none, 4))
        assertEquals("Tick at least one photo", PagePicker.nothingReason(none, 4, photos = true))
        assertNull(PagePicker.nothingReason(PagePicker.toggle(none, 4, 2), 4))
    }

    @Test
    fun hundredsOfPages() {
        var c = PageChoice()
        for (i in 0 until 500 step 3) c = PagePicker.toggle(c, 500, i)
        val ticked = PagePicker.ticked(500, c)
        assertEquals(500 - 167, ticked.size)
        assertTrue(ticked.none { it % 3 == 0 })
        assertEquals(ticked.sorted(), Imposition.pages(500, c))
    }

    @Test
    fun oddAndEvenNameOnlyPagesTheDocumentHas() {
        assertEquals("2, 4", PagePicker.setDetail(PageSet.EVEN, 5))
        assertEquals("1, 3, 5", PagePicker.setDetail(PageSet.ODD, 5))
        assertEquals("1, 3, 5", PagePicker.setDetail(PageSet.ODD, 6))
        assertEquals("2, 4, 6", PagePicker.setDetail(PageSet.EVEN, 6))
        assertEquals("1, 3, 5…", PagePicker.setDetail(PageSet.ODD, 7))
        assertEquals("2, 4, 6…", PagePicker.setDetail(PageSet.EVEN, 8))
        assertEquals("1", PagePicker.setDetail(PageSet.ODD, 1))
        assertEquals("This document has one page", PagePicker.setDetail(PageSet.EVEN, 1))
        assertEquals("2", PagePicker.setDetail(PageSet.EVEN, 2))
        assertNull(PagePicker.setDetail(PageSet.ALL, 5))
        assertNull(PagePicker.setDetail(PageSet.RANGE, 5))
    }
}
