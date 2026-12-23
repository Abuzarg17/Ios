package app.printjet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The page-layout maths, checked case by case against the iPhone app's
 * Tests/ImpositionChecks/main.swift so both apps print the same sheets.
 */
class ImpositionTest {

    private val portrait = { _: Int -> 595.0 to 842.0 }

    private fun opts(change: PrintSettings.() -> PrintSettings = { this }) =
        PrintSettings(paper = Paper.A4, margins = Margins.NONE).change()

    private fun items(f: Face) = f.placements.map { it.item }

    private fun choice(set: PageSet, reverse: Boolean = false, selected: Set<Int> = emptySet(), range: String = "") =
        PageChoice(set, range, reverse, selected)

    @Test
    fun whichPagesPrint() {
        assertEquals(listOf(0, 2, 4), Imposition.pages(5, choice(PageSet.ODD)))
        assertEquals(listOf(1, 3), Imposition.pages(5, choice(PageSet.EVEN)))
        assertEquals("selected keeps document order", listOf(1, 4), Imposition.pages(5, choice(PageSet.SELECTED, selected = setOf(4, 1))))
        assertEquals(listOf(3, 2, 1, 0), Imposition.pages(4, choice(PageSet.ALL, reverse = true)))
        assertEquals("odd pages, reversed", listOf(4, 2, 0), Imposition.pages(5, choice(PageSet.ODD, reverse = true)))
        assertEquals(listOf(4, 6), Imposition.pages(9, choice(PageSet.RANGE, range = "5,7")))
        assertEquals("unreadable range prints nothing", emptyList<Int>(), Imposition.pages(9, choice(PageSet.RANGE, range = "x")))
    }

    @Test
    fun pageRanges() {
        assertEquals(listOf(0, 1, 2, 4), Imposition.parseRange("1-3, 5", 9))
        assertEquals("open-ended", listOf(7, 8), Imposition.parseRange("8-", 9))
        assertEquals("from the start", listOf(0, 1), Imposition.parseRange("-2", 9))
        assertEquals("descending", listOf(2, 1, 0), Imposition.parseRange("3-1", 9))
        assertEquals("no repeats", listOf(1), Imposition.parseRange("2,2,2", 9))
        assertNull("beyond the document", Imposition.parseRange("12", 9))
        assertNull("unreadable", Imposition.parseRange("a-b", 9))
        assertNull("page 0", Imposition.parseRange("0-2", 9))
        assertNull("empty", Imposition.parseRange(" ", 9))
        assertEquals("clipped to the document", listOf(7, 8), Imposition.parseRange("8-100", 9))
        assertEquals("huge numbers stay quick", listOf(8), Imposition.parseRange("2000000000-9", 9))
    }

    @Test
    fun singlePagesFollowTheirOrientation() {
        val f = Imposition.faces(listOf(0, 1), { if (it == 0) 842.0 to 595.0 else 595.0 to 842.0 }, opts())
        assertTrue(f.size == 2 && f[0].landscape && !f[1].landscape)
        assertEquals("no margins: the full sheet", Box(0.0, 0.0, 595.0, 842.0), f[1].placements[0].cell)
        val m = Imposition.faces(listOf(0), portrait, opts { copy(margins = Margins.NORMAL) })
        assertEquals(34.0, m[0].placements[0].cell.x, 0.0)
        assertEquals(595.0 - 68, m[0].placements[0].cell.w, 0.0)
        val forced = Imposition.faces(listOf(0), { 842.0 to 595.0 }, opts { copy(orientation = Orientation.PORTRAIT) })
        assertFalse("portrait chosen by hand", forced[0].landscape)
    }

    @Test
    fun pagesPerSheet() {
        for ((n, cols, rows, landscape) in listOf(Quad(2, 2, 1, true), Quad(4, 2, 2, false), Quad(6, 3, 2, true), Quad(9, 3, 3, false))) {
            val layout = Layout.entries.first { it.isNUp && it.perSheet == n }
            val f = Imposition.faces((0 until 10).toList(), portrait, opts { copy(layout = layout) })
            assertEquals("$n-up sheet count", (10 + n - 1) / n, f.size)
            assertTrue("$n-up first sheet", f[0].landscape == landscape && f[0].placements.size == n)
            assertEquals(Triple(cols, rows, landscape), Imposition.grid(n))
            val rest = if (10 % n == 0) n else 10 % n
            assertEquals("$n-up last sheet holds the rest", ((10 - rest) until 10).toList(), items(f.last()))
        }
        // Reading order: left to right, then down.
        val four = Imposition.faces((0 until 4).toList(), portrait, opts { copy(layout = Layout.UP4) })[0]
        val cells = four.placements.map { it.cell }
        assertTrue(cells[0].x < cells[1].x && cells[0].y == cells[1].y)
        assertTrue(cells[2].y > cells[0].y && cells[2].x == cells[0].x)
        // 2-up on A4 sideways with no margins: two halves 8 pt apart.
        val two = Imposition.faces(listOf(0, 1), portrait, opts { copy(layout = Layout.UP2) })[0].placements.map { it.cell }
        assertEquals((842.0 - 8) / 2, two[0].w, 1e-9)
        assertEquals(two[0].right + 8, two[1].x, 1e-9)
    }

    @Test
    fun postersSplitAPageIntoTiles() {
        val f = Imposition.faces(listOf(0), portrait, opts { copy(layout = Layout.POSTER3) })
        assertEquals(9, f.size)
        assertEquals("every tile different", 9, f.map { it.placements[0].crop.x to it.placements[0].crop.y }.toSet().size)
        assertEquals(2.0 / 3, f[8].placements[0].crop.x, 1e-9)
        assertEquals(1.0 / 3, f[8].placements[0].crop.w, 1e-9)
        // The bottom-right tile shows the page laid out over 3 cells to the left and up.
        val area = Imposition.area(f[8].placements[0])
        assertEquals(-2 * 595.0, area.x, 1e-9)
        assertEquals(3 * 595.0, area.w, 1e-9)
    }

    @Test
    fun bookletsFoldInOrder() {
        val f = Imposition.faces((0 until 8).toList(), portrait, opts { copy(layout = Layout.BOOKLET) })
        assertEquals(listOf(listOf(7, 0), listOf(1, 6), listOf(5, 2), listOf(3, 4)), f.map(::items))
        val five = Imposition.faces((0 until 5).toList(), portrait, opts { copy(layout = Layout.BOOKLET) })
        assertEquals("5 pages pad to 8", listOf(listOf(0), listOf(1), listOf(2), listOf(3, 4)), five.map(::items))
    }

    @Test
    fun copiesAndCollation() {
        val three = Imposition.faces(listOf(0, 1, 2), portrait, opts())
        val collated = Imposition.plan(three, opts { copy(copies = 2) }, printerDuplex = false)
        assertEquals(listOf(listOf(0), listOf(1), listOf(2), listOf(0), listOf(1), listOf(2)), collated.passes[0].map(::items))
        val grouped = Imposition.plan(three, opts { copy(copies = 2, collate = false) }, printerDuplex = false)
        assertEquals(listOf(listOf(0), listOf(0), listOf(1), listOf(1), listOf(2), listOf(2)), grouped.passes[0].map(::items))
        val byPrinter = Imposition.plan(three, opts { copy(copies = 2) }, printerDuplex = false, printerCopies = true)
        assertEquals("the printer makes the copies", 3, byPrinter.passes[0].size)
        assertEquals(2, byPrinter.printerCopies)
        assertEquals("sheets count every copy", 6, byPrinter.sheets)
    }

    @Test
    fun twoSidedByThePrinter() {
        val three = Imposition.faces(listOf(0, 1, 2), portrait, opts())
        val duplex = Imposition.plan(three, opts { copy(sides = TwoSided.PRINTER, copies = 2) }, printerDuplex = true)
        assertTrue(duplex.passes.size == 1 && duplex.printerDuplex == FlipEdge.LONG && duplex.sheets == 4)
        assertEquals("each copy starts on a new sheet", listOf(listOf(0), listOf(1), listOf(2), listOf(), listOf(0), listOf(1), listOf(2), listOf()), duplex.passes[0].map(::items))
        val fallback = Imposition.plan(three, opts { copy(sides = TwoSided.PRINTER) }, printerDuplex = false)
        assertTrue("no duplex unit: turn over by hand", fallback.isManual)
        val short = Imposition.plan(three, opts { copy(sides = TwoSided.PRINTER, flip = FlipEdge.SHORT) }, printerDuplex = true)
        assertEquals(FlipEdge.SHORT, short.printerDuplex)
    }

    @Test
    fun twoSidedByHandPrintsFrontsThenReversedBacks() {
        val five = Imposition.faces((0 until 5).toList(), portrait, opts())
        val manual = Imposition.plan(five, opts { copy(sides = TwoSided.MANUAL) }, printerDuplex = false)
        assertEquals("fronts first: the odd pages", listOf(listOf(0), listOf(2), listOf(4)), manual.passes[0].map(::items))
        assertEquals("backs last-to-first, with a blank for page 5's back", listOf(listOf(), listOf(3), listOf(1)), manual.passes[1].map(::items))
        assertTrue("long-edge flip: backs upright", manual.passes[1].none { it.rotated180 })
        assertEquals(3, manual.sheets)
        assertEquals("no copies attribute by hand", 1, manual.printerCopies)

        val inOrder = Imposition.plan(five, opts { copy(sides = TwoSided.MANUAL, reverseBacks = false) }, printerDuplex = false)
        assertEquals(listOf(listOf(1), listOf(3), listOf()), inOrder.passes[1].map(::items))

        val two = Imposition.faces(listOf(0, 1), portrait, opts())
        val short = Imposition.plan(two, opts { copy(sides = TwoSided.MANUAL, flip = FlipEdge.SHORT, reverseBacks = false) }, printerDuplex = false)
        assertTrue("short-edge flip: backs turned 180°", short.passes[1].map(::items) == listOf(listOf(1)) && short.passes[1][0].rotated180)
        val turned = Imposition.plan(two, opts { copy(sides = TwoSided.MANUAL, rotateBacks = true) }, printerDuplex = false)
        assertTrue("Turn backs upside down", turned.passes[1][0].rotated180)
        val both = Imposition.plan(two, opts { copy(sides = TwoSided.MANUAL, flip = FlipEdge.SHORT, rotateBacks = true) }, printerDuplex = false)
        assertFalse("short edge and turned again: upright", both.passes[1][0].rotated180)

        // Copies by hand: each copy's sheets follow on, and the backs still line up.
        val copies = Imposition.plan(Imposition.faces(listOf(0, 1, 2), portrait, opts()), opts { copy(sides = TwoSided.MANUAL, copies = 2) }, printerDuplex = true, printerCopies = true)
        assertEquals(listOf(listOf(0), listOf(2), listOf(0), listOf(2)), copies.passes[0].map(::items))
        assertEquals(listOf(listOf(), listOf(1), listOf(), listOf(1)), copies.passes[1].map(::items))
        assertEquals(4, copies.sheets)
    }

    @Test
    fun oddAndEvenPagesWithReversedOutput() {
        // The old way of printing both sides: odd pages, then even pages reversed.
        val odd = Imposition.pages(6, choice(PageSet.ODD))
        val evenBack = Imposition.pages(6, choice(PageSet.EVEN, reverse = true))
        assertEquals(listOf(0, 2, 4), odd)
        assertEquals(listOf(5, 3, 1), evenBack)
        // Two-sided by hand makes the same two passes from all pages.
        val plan = Imposition.plan(Imposition.faces((0 until 6).toList(), portrait, opts()), opts { copy(sides = TwoSided.MANUAL) }, printerDuplex = false)
        assertEquals(odd, plan.passes[0].map { it.placements.single().item })
        assertEquals(evenBack, plan.passes[1].map { it.placements.single().item })
    }

    @Test
    fun nUpTwoSidedByHandKeepsSheetOrder() {
        // 10 pages, 4 per sheet: sides [0-3] [4-7] [8,9]; padded to 4 sides on 2 sheets.
        val faces = Imposition.faces((0 until 10).toList(), portrait, opts { copy(layout = Layout.UP4) })
        val plan = Imposition.plan(faces, opts { copy(layout = Layout.UP4, sides = TwoSided.MANUAL) }, printerDuplex = false)
        assertEquals(listOf(listOf(0, 1, 2, 3), listOf(8, 9)), plan.passes[0].map(::items))
        assertEquals(listOf(listOf(), listOf(4, 5, 6, 7)), plan.passes[1].map(::items))
        assertEquals(2, plan.sheets)
    }

    @Test
    fun bookletsAreAlwaysTwoSided() {
        val faces = Imposition.faces((0 until 8).toList(), portrait, opts { copy(layout = Layout.BOOKLET) })
        val booklet = Imposition.plan(faces, opts { copy(layout = Layout.BOOKLET) }, printerDuplex = true)
        assertTrue("on one side only, a booklet turns into two-sided by hand", booklet.isManual && booklet.sheets == 2)
        val duplex = Imposition.plan(emptyList(), opts { copy(layout = Layout.BOOKLET, sides = TwoSided.PRINTER) }, printerDuplex = true)
        assertEquals("booklets bind on the short edge", FlipEdge.SHORT, duplex.printerDuplex)
        // Booklet backs by hand are turned, as for a short-edge flip.
        assertTrue(booklet.passes[1].all { it.rotated180 })
    }

    @Test
    fun scalingInACell() {
        val cell = Box(0.0, 0.0, 200.0, 100.0)
        val page = 100.0 to 100.0
        val (fit, _) = Imposition.placeIn(cell, page, Fit.FIT, 100, Orientation.AUTO, Position.CENTER)
        assertEquals(Box(50.0, 0.0, 100.0, 100.0), fit)
        val (fill, _) = Imposition.placeIn(cell, page, Fit.FILL, 100, Orientation.AUTO, Position.CENTER)
        assertEquals(Box(0.0, -50.0, 200.0, 200.0), fill)
        val (stretch, _) = Imposition.placeIn(cell, page, Fit.STRETCH, 100, Orientation.AUTO, Position.CENTER)
        assertEquals(cell, stretch)
        val (actual, _) = Imposition.placeIn(cell, 40.0 to 20.0, Fit.ACTUAL, 150, Orientation.AUTO, Position.TOP)
        assertEquals("150% of true size, at the top", Box(70.0, 0.0, 60.0, 30.0), actual)
        // A portrait page in a landscape cell is turned to fit, unless orientation was chosen.
        val (_, turned) = Imposition.placeIn(cell, 50.0 to 100.0, Fit.FIT, 100, Orientation.AUTO, Position.CENTER)
        assertTrue(turned)
        val (_, kept) = Imposition.placeIn(cell, 50.0 to 100.0, Fit.FIT, 100, Orientation.PORTRAIT, Position.CENTER)
        assertFalse(kept)
    }

    private data class Quad(val n: Int, val cols: Int, val rows: Int, val landscape: Boolean)
}
