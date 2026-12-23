package app.printjet.text

import app.printjet.scan.TextLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lines and tables from the places of what was read, and what can be done to a table. */
class PageLayoutTest {

    private fun at(text: String, left: Int, top: Int, width: Int = text.length * 10, high: Int = 20) =
        TextLine(text, left.toFloat(), top.toFloat(), (left + width).toFloat(), (top + high).toFloat())

    private fun page(vararg lines: TextLine) = PageLayout.of(lines.map { listOf(it) }, 1000f, 1000f, TextSource.PHONE)

    @Test
    fun pricesUnderEachOtherAreATable() {
        // As Google's reader gives them: first all of the left column, then the right one.
        val p = page(
            at("Corner Shop", 100, 50), at("Coffee", 100, 100), at("Bread and rolls", 100, 130), at("Milk", 100, 160),
            at("3.50", 600, 102), at("12.00", 590, 131), at("1.20", 600, 160), at("Thank you for your visit", 100, 300)
        )
        assertEquals("Corner Shop\nCoffee\t3.50\nBread and rolls\t12.00\nMilk\t1.20\nThank you for your visit", p.text)
        val t = p.parts[1] as TextTable
        assertEquals(3 to 2, t.rowCount to t.columnCount)
        assertEquals(Box(.1f, .1f, .64f, .18f), t.box)
        assertEquals("the text's own place", Box(.59f, .131f, .64f, .151f), t.cellAt(1, 1).at)
    }

    @Test
    fun aHeadingAcrossTheColumnsStaysOut() {
        val p = page(
            at("Invoice for things bought in May and June", 100, 40, 500), at("No. 12", 700, 40),
            at("Item", 100, 100), at("Pieces", 300, 100), at("Price", 600, 100), at("Pen", 100, 130), at("2", 320, 130), at("4.00", 600, 130),
            at("Long name of a", 100, 160), at("1", 320, 160), at("9.00", 600, 160), at("thing", 100, 182)
        )
        assertEquals("Invoice for things bought in May and June\nNo. 12\nItem\tPieces\tPrice\nPen\t2\t4.00\nLong name of a thing\t1\t9.00", p.text)
    }

    @Test
    fun columnsOfRunningTextAndListsAreNoTables() {
        val prose = (0..5).flatMap { listOf(at("the quick brown fox jumps over", 50, 100 + it * 30, 420), at("a lazy dog in the other column", 530, 100 + it * 30, 420)) }
        assertTrue(page(*prose.toTypedArray()).parts.none { it is TextTable })
        val list = (1..5).flatMap { listOf(at("$it.", 50, 100 + it * 30), at("item no $it", 120, 100 + it * 30)) }
        assertTrue(page(*list.toTypedArray()).parts.none { it is TextTable })
        assertTrue("two rows could be anything", page(at("From", 50, 100), at("Ann", 300, 100), at("To", 50, 130), at("Bo", 300, 130)).parts.none { it is TextTable })
        assertTrue(page().run { parts.isEmpty() && text.isEmpty() && sure == 1f })
    }

    /** A web page can be one page of a PDF. */
    @Test
    fun aVeryLongPageTakesNoTime() {
        val from = System.nanoTime()
        val p = page(*(0 until 1600).flatMap { listOf(at("the quick brown fox jumps over", 50, 100 + it * 30, 420), at("a lazy dog in the other column", 530, 100 + it * 30, 420)) }.toTypedArray())
        assertTrue(p.parts.none { it is TextTable })
        val took = (System.nanoTime() - from) / 1_000_000
        assertTrue("$took ms", took < 20_000)
    }

    @Test
    fun blocksComeFromTopToBottomAndLeftToRight() {
        val blocks = listOf(listOf(at("footer", 0, 900)), listOf(at("right", 500, 95), at("right 2", 500, 125)), listOf(at("left", 0, 100), at("left 2", 0, 130)), listOf(at("title", 0, 10)))
        assertEquals(listOf("title", "left", "left 2", "right", "right 2", "footer"), PageLayout.ordered(blocks).map { it.text })
    }

    private val table = TextTable.of(1, Box(0f, 0f, .9f, .6f), listOf(listOf("a", "b", "c"), listOf("d", "e", "f"), listOf("g", "h")))

    private fun TextTable.check() {
        for (r in 0 until rowCount) for (c in 0 until columnCount) assertEquals("$r,$c belongs to one cell", 1, cells.count { it.isIn(r..r, c..c) })
        assertEquals(box, Box(columns.first(), rows.first(), columns.last(), rows.last()))
        assertEquals(columns.sorted(), columns)
        assertEquals(rows.sorted(), rows)
    }

    @Test
    fun rowsAndColumnsComeAndGo() {
        table.insertRow(1).let { it.check(); assertEquals("a\tb\tc\n\nd\te\tf\ng\th", it.plain) }
        table.insertRow(3).let { it.check(); assertEquals("a\tb\tc\nd\te\tf\ng\th\n", it.plain) }
        table.insertColumn(0).let { it.check(); assertEquals("\ta\tb\tc\n\td\te\tf\n\tg\th", it.plain) }
        table.deleteRows(0..1)!!.let { it.check(); assertEquals("g\th", it.plain) }
        table.deleteColumns(1..1)!!.let { it.check(); assertEquals("a\tc\nd\tf\ng", it.plain) }
        assertNull(table.deleteRows(0..2))
        assertNull(table.deleteColumns(0..2))
        assertEquals("a\t\tc\nd\t\tf\ng", table.clear(0..2, 1..1).plain)
        assertEquals("X", table.write(1, 1, "X").cellAt(1, 1).text)
    }

    @Test
    fun mergedCells() {
        val m = table.merge(0..1, 1..2)
        m.check()
        assertEquals("b c e f", m.cellAt(1, 2).text)
        assertEquals("a\tb c e f\nd\ng\th", m.plain)
        m.insertRow(1).let { it.check(); assertEquals(3, it.cellAt(1, 1).down) }
        m.insertColumn(2).let { it.check(); assertEquals(3, it.cellAt(0, 1).across) }
        m.deleteRows(0..0)!!.let { it.check(); assertEquals("the merged cell keeps its text", "d\tb c e f\ng\th", it.plain) }
        m.deleteColumns(1..2)!!.let { it.check(); assertEquals("a\nd\ng", it.plain) }
        assertEquals("a part of a merged cell takes all of it", (0..2) to (0..2), m.whole(1..2, 0..1))
        m.split(1, 2).let { it.check(); assertEquals("a\tb c e f\nd\ng\th", it.plain); assertEquals(9, it.cells.size) }
    }

    @Test(timeout = 10_000)
    fun aLineWithoutAHeightIsPutInOrderToo() {
        val flat = TextLine("flat", 10f, 50f, 300f, 50f)
        assertEquals(listOf("flat", "below"), PageLayout.ordered(listOf(listOf(TextLine("below", 10f, 80f, 300f, 100f)), listOf(flat))).map { it.text })
    }

    @Test
    fun aPageGoesIntoAFileAndBack() {
        val p = TextPage(listOf(TextPiece(0, Box(0f, .1f, .5f, .2f), "Zeile „eins“\nzwei", hand = true), table.merge(0..0, 0..1), table.copy(id = 2, cells = table.cells.map { it.copy(at = Box(0f, 0f, .1f, .1f)) })), TextSource.AI, .5f)
        assertEquals(p, TextPage.of(org.json.JSONObject(p.toJson().toString())))
        assertEquals(listOf(null, p), TextPage.list(org.json.JSONArray(TextPage.json(listOf(null, p)).toString())))
        assertEquals("typed lines share the place", listOf(TextPage.Placed("Zeile „eins“", Box(0f, .1f, .5f, .15f), true), TextPage.Placed("zwei", Box(0f, .15f, .5f, .2f), true)), p.placed().take(2))
    }
}
