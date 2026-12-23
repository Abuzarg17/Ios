package app.printjet.convert

import app.printjet.ai.Block
import app.printjet.ai.Run
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What belongs together on a page, found from the places of its words. */
class PageLayoutTest {

    private val words = ArrayList<Word>()

    /** Words from ([x], [y]) on, each letter half as wide as the size, a gap of 0.3 between words. */
    private fun at(x: Float, y: Float, text: String, size: Float = 10f, bold: Boolean = false): Float {
        var left = x
        for (w in text.split(' ')) {
            val right = left + w.length * size / 2
            words += Word(w, left, right, y, size, bold)
            left = right + 0.3f * size
        }
        return left
    }

    private fun page(exact: Boolean = true) = PageWords(words.toList(), exact)
    private fun blocks(exact: Boolean = true) = page(exact).let { PageLayout.blocks(it, PageLayout.sizes(listOf(it))) }
    private fun text(b: Block) = (b as Block.Line).runs.joinToString("") { it.text }
    private fun cells(b: Block) = (b as Block.Table).rows.map { r -> r.map { c -> c.joinToString("") { it.text } } }

    @Test
    fun linesThatWereBrokenToFitAreOneParagraph() {
        at(50f, 100f, "This is a line of text that runs to the very end of the")
        at(50f, 113f, "column and goes on in the next one, where it stops.")
        at(50f, 126f, "A new paragraph starts here and it is a long one with some")
        at(50f, 139f, "docu- words.")
        at(50f, 170f, "Far below.")
        assertEquals(
            listOf(
                "This is a line of text that runs to the very end of the column and goes on in the next one, where it stops.",
                "A new paragraph starts here and it is a long one with some docu- words.", "Far below."
            ), blocks().map(::text)
        )
    }

    @Test
    fun aBrokenWordIsPutTogether() {
        at(50f, 100f, "This is a line of text that runs to the end with a docu-")
        at(50f, 113f, "ment that nobody has read.")
        assertEquals("This is a line of text that runs to the end with a document that nobody has read.", text(blocks().single()))
    }

    /** It is seen only at the end of a line, and says itself that the word goes on. */
    @Test
    fun aSoftHyphenPutsWordsTogetherToo() {
        at(50f, 100f, "This is a line of text that runs to the end with Nord\u00AD")
        at(50f, 113f, "See, and a hy\u00AD phen")
        at(50f, 160f, "Lost half\u00AD")
        assertEquals(listOf("This is a line of text that runs to the end with NordSee, and a hy phen", "Lost half-"), blocks().map(::text))
        assertEquals("This is a line of text that runs to the end with Nord-\nSee, and a hy phen\nLost half-", PageLayout.plain(page()))
        words.clear()
        for ((r, row) in listOf(listOf("Item", "Notes"), listOf("Lamp", "stands in the gar\u00AD"), listOf("", "den house"), listOf("Oil", "docu-"), listOf("", "ment")).withIndex()) row.forEachIndexed { c, t -> if (t.isNotEmpty()) at(50f + 150 * c, 100f + 13 * r, t) }
        val whole = listOf(listOf("Item", "Notes"), listOf("Lamp", "stands in the garden house"), listOf("Oil", "document"))
        assertEquals(whole, cells(blocks().single()))
        assertEquals("in Excel", whole, Sheets.of(listOf(page())).single().map { r -> r.map { it.text } })
        assertEquals("as text", whole.joinToString("\n") { it.joinToString("\t") }, PageLayout.plain(page()))
    }

    @Test
    fun anAddressKeepsItsLines() {
        for ((i, l) in listOf("Ann Example", "12 Long Garden Street", "London").withIndex()) at(50f, 100f + 13 * i, l)
        assertEquals(listOf("Ann Example", "12 Long Garden Street", "London"), blocks().map(::text))
    }

    @Test
    fun headingsAreKnownByTheirSizeAndBoldWordsStay() {
        at(50f, 60f, "The title", 18f, bold = true)
        at(50f, 90f, "A chapter", 14f)
        at(50f, 110f, "A part", 11.5f)
        val x = at(50f, 130f, "Total is")
        at(x, 130f, "very high", bold = true)
        val b = blocks()
        assertEquals(listOf(1, 2, 3, 0), b.map { (it as Block.Line).level })
        assertEquals(listOf(Run("Total is"), Run(" very high", bold = true)), (b[3] as Block.Line).runs)
        assertEquals("boxes in a photo vary too much for the small steps", listOf(1, 0, 0, 0), run { words.replaceAll { if (it.size == 18f) it.copy(size = 20f) else it }; blocks(exact = false) }.map { (it as Block.Line).level })
    }

    @Test
    fun aListKeepsItsSigns() {
        at(50f, 100f, "•"); at(70f, 100f, "Milk and two loaves of bread and a piece of cheese for")
        at(70f, 113f, "the evening")
        at(50f, 126f, "•"); at(70f, 126f, "Eggs")
        at(50f, 139f, "3."); at(75f, 139f, "Tea")
        val b = blocks().map { it as Block.Line }
        assertEquals(listOf("•", "•", "3."), b.map { it.bullet })
        assertEquals(listOf("Milk and two loaves of bread and a piece of cheese for the evening", "Eggs", "Tea"), b.map(::text))
    }

    @Test
    fun wordsUnderEachOtherAreATable() {
        at(50f, 80f, "What we bought")
        val rows = listOf(listOf("Item", "Number", "Price"), listOf("Window", "1", "250.00"), listOf("Garden chair", "", "49.50"), listOf("Paint", "3", "8.25"))
        rows.forEachIndexed { r, row -> row.forEachIndexed { c, t -> if (t.isNotEmpty()) at(50f + 150 * c, 100f + 15 * r, t) } }
        at(200f, 157f, "tins") // goes on in the cell above
        at(50f, 172f, "Sum"); at(350f, 172f, "307.75")
        at(50f, 220f, "Thank you")
        val b = blocks()
        assertEquals("What we bought", text(b[0]))
        assertEquals(rows.dropLast(1) + listOf(listOf("Paint", "3 tins", "8.25"), listOf("Sum", "", "307.75")), cells(b[1]))
        assertEquals("Thank you", text(b[2]))
        assertEquals("What we bought\nItem\tNumber\tPrice\nWindow\t1\t250.00\nGarden chair\t\t49.50\nPaint\t3 tins\t8.25\nSum\t\t307.75\nThank you", PageLayout.plain(page()))
    }

    @Test
    fun cellsOfSeveralLinesStayWhole() {
        for ((c, t) in listOf("Item", "Number", "Price").withIndex()) at(50f + 150 * c, 100f, t)
        at(50f, 120f, "A rose that"); at(200f, 120f, "12"); at(350f, 120f, "250.00")
        at(50f, 132f, "climbs, two"); at(50f, 144f, "years old")
        at(50f, 164f, "Spade"); at(200f, 164f, "1"); at(350f, 164f, "8.00")
        at(50f, 184f, "Soil for"); at(200f, 184f, "3"); at(350f, 184f, "9.00")
        at(50f, 196f, "the roses")
        at(50f, 225f, "Below the table the text goes on across all of its columns.")
        val b = blocks()
        assertEquals(listOf(listOf("Item", "Number", "Price"), listOf("A rose that climbs, two years old", "12", "250.00"), listOf("Spade", "1", "8.00"), listOf("Soil for the roses", "3", "9.00")), cells(b[0]))
        assertEquals("Below the table the text goes on across all of its columns.", text(b[1]))
        assertEquals(2, b.size)
    }

    @Test
    fun aParagraphGoesOnInTheNextColumn() {
        for (i in 0..5) at(50f, 100f + 13 * i, if (i == 5) "of text of a story that goes" else "a line of text of a story that goes on")
        for (i in 0..5) at(300f, 100f + 13 * i, "in the other column until it ends")
        assertEquals(1, blocks().size)
        assertTrue(text(blocks()[0]).contains("goes in the other"))
    }

    @Test
    fun wordsOwnListSignsAreDots() = assertEquals("•", PageLayout.word(listOf("\uF0B7")))

    @Test
    fun oneWideGapIsNoTable() {
        at(50f, 100f, "Invoice"); at(400f, 100f, "12 May")
        at(50f, 130f, "Dear Ann")
        assertEquals(listOf("Invoice\t12 May", "Dear Ann"), blocks().map(::text))
    }

    @Test
    fun columnsOfTextAreReadOneAfterTheOther() {
        at(50f, 60f, "A title over both of the columns that is really quite long and wide", 14f)
        // The right column stands a little lower, and is longer.
        for (i in 0..5) at(50f, 100f + 13 * i, "left $i is a line of text of a story")
        for (i in 0..7) at(300f, 106f + 13 * i, "right $i is a line of text of a story")
        val lines = PageLayout.plain(page()).lines()
        assertEquals(15, lines.size)
        assertTrue(lines[0].startsWith("A title"))
        assertEquals((0..5).map { "left $it" } + (0..7).map { "right $it" }, lines.drop(1).map { it.substringBefore(" is") })
    }

    @Test
    fun arabicAndHebrewAreReadFromTheRight() {
        // As the page shows them: the first word is on the right.
        words += Word("שלום", 200f, 230f, 100f, 10f)
        words += Word("עולם", 160f, 195f, 100f, 10f)
        words += Word("PDF", 130f, 155f, 100f, 10f)
        words += Word("2", 120f, 126f, 100f, 10f)
        assertEquals("שלום עולם 2 PDF", text(blocks().single()))
        assertEquals("letters stand from left to right on the page", "שלום", PageLayout.word(listOf("ם", "ו", "ל", "ש")))
        assertEquals("office", PageLayout.word(listOf("o", "ﬃ", "c", "e")))
    }

    @Test
    fun smallSignsBesideALineStayInIt() {
        val x = at(50f, 100f, "10 m")
        words += Word("2", x, x + 3, 96.5f, 6f)
        at(50f, 113f, "next")
        assertEquals("10 m 2\nnext", PageLayout.plain(page()))
    }

    @Test
    fun anEmptyPageHasNothing() = assertEquals(emptyList<Block>(), blocks())

    /** How [text] stands on a page, sign by sign from left to right, by the rules every program shows it with. */
    private fun shown(text: String): List<String> {
        val bidi = java.text.Bidi(text, java.text.Bidi.DIRECTION_RIGHT_TO_LEFT)
        val mirror = "()[]"
        return (0 until bidi.runCount).reversed().flatMap { r ->
            val run = text.substring(bidi.getRunStart(r), bidi.getRunLimit(r)).map { it.toString() }
            if (bidi.getRunLevel(r) % 2 == 0) run else run.reversed().map { s -> mirror.indexOf(s).let { if (it < 0) s else mirror[it xor 1].toString() } }
        }
    }

    @Test
    fun numbersInHebrewAndArabicWordsStayAsTheyAre() {
        assertEquals("a year", "ב-2024", PageLayout.word("2024-ב".map { it.toString() }))
        assertEquals("a phone number", "טל:03-1234567", PageLayout.word("03-1234567:לט".map { it.toString() }))
        assertEquals("an account", "رقم:12345", PageLayout.word("12345:مقر".map { it.toString() }))
        assertEquals("brackets", "(שלום)", PageLayout.word("(םולש)".map { it.toString() }))
        for (t in listOf("ב-2024", "טל:03-1234567", "(ב-2024)", "ת.ז.012345678", "ב-12.05.2024", "כ-50%", "מ-A4", "[גרסה-PDF]", "רقم:12345", "رقم:12345", "هاتف:03-1234567", "(عام2024)", "٢٠٢٤م", "سعر:1,250.00"))
            assertEquals(t, PageLayout.word(shown(t)))
    }

    /** A chat or a web page can be one page of a PDF. Before, all of its lines were tried, then one less, and so on from each line. */
    @Test
    fun aVeryLongPageTakesNoTime() {
        val from = System.nanoTime()
        for (r in 0 until 1600) for (c in 0 until 6) at(50f + 90 * c, 100f + 15 * r, "cell${r % 7}")
        assertEquals(1600, cells(blocks().single()).size)
        words.clear()
        // Gaps all over, but no columns.
        val any = Random(1)
        for (r in 0 until 1600) {
            var x = 50f + any.nextInt(100)
            while (x < 480) x = at(x, 100f + 15 * r, "words of a chat".take(5 + any.nextInt(8)).trim()) + 15 + any.nextInt(80)
        }
        assertEquals(1600, PageLayout.plain(page()).lines().size)
        val took = (System.nanoTime() - from) / 1_000_000
        assertTrue("$took ms", took < 20_000)
    }

    /** A long title may cross its columns, text that follows doesn't belong to it. */
    @Test
    fun aTableEndsWhereItsColumnsEnd() {
        for (r in 0..20) if (r != 10) for (c in 0..2) at(50f + 120 * c, 100f + 15 * r, "cell$r")
        at(50f, 250f, "A long title across them")
        at(290f, 250f, "cell10")
        for (r in 21..30) at(50f, 100f + 15 * r, "Some words in a line that goes on to its end, number $r")
        val all = blocks()
        assertEquals(21, cells(all.first()).size)
        assertEquals(listOf("A long title across them", "", "cell10"), cells(all.first())[10])
        assertTrue(all.drop(1).joinToString { text(it) }.endsWith("number 30"))
    }

    /** [text] on a line as it is shown, its right end at [right]. */
    private fun fromRight(right: Float, y: Float, text: String) {
        val signs = shown(text)
        val from = right - 5f * signs.size
        var i = 0
        while (i < signs.size) {
            if (signs[i] == " ") { i++; continue }
            val start = i
            while (i < signs.size && signs[i] != " ") i++
            words += Word(PageLayout.word(signs.subList(start, i)), from + 5f * start, from + 5f * i - 1, y, 10f)
        }
    }

    @Test
    fun numbersInALineFromTheRightKeepTheirPlaces() {
        for ((i, t) in listOf("בשנת 2024 היו 12 חברים", "טלפון 054 1234567 בבית", "הקובץ Word 2024 נשמר", "رقم الهاتف 03-1234567 في البيت", "חלק (3) מתוך 12").withIndex()) {
            words.clear()
            fromRight(500f, 100f + i, t)
            assertEquals(t, PageLayout.plain(page()))
        }
    }

    /** By Unicode's rules it would stand the other way round after Arabic; most programs are told not to. */
    @Test
    fun aTelephoneNumberBesideArabicStaysAsItIsSeen() {
        words += Word("هاتف", 200f, 230f, 100f, 10f)
        words += Word("03-1234567", 140f, 195f, 100f, 10f)
        assertEquals("هاتف \u200E03-1234567", PageLayout.plain(page()))
    }

    @Test
    fun aHebrewTableStartsAtTheRight() {
        for ((i, r) in listOf(listOf("מוצר", "כמות", "מחיר"), listOf("לחם", "3", "12.50"), listOf("חלב", "2", "6.90")).withIndex()) r.forEachIndexed { c, t -> fromRight(500f - 150 * c, 100f + 16 * i, t) }
        assertEquals(listOf(listOf("מוצר", "כמות", "מחיר"), listOf("לחם", "3", "12.50"), listOf("חלב", "2", "6.90")), cells(blocks().single()))
        assertEquals("לחם\t3\t12.50", PageLayout.plain(page()).lines()[1])
    }

    @Test
    fun hebrewColumnsOfTextStartAtTheRight() {
        for (i in 0..5) {
            fromRight(260f, 100f + 13 * i, "שמאל זאת שורה ארוכה של סיפור $i")
            fromRight(500f, 100f + 13 * i, "ימין זאת שורה ארוכה של סיפור $i")
        }
        assertEquals(List(6) { "ימין" } + List(6) { "שמאל" }, PageLayout.plain(page()).lines().map { it.substringBefore(' ') })
    }
}
