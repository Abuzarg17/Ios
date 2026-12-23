package app.printjet.ai

import java.io.File
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MarkdownTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val text = "# Bill\n\nTotal is **12 < 15** & `x`\n\n- one\n  - two\n3. three\n\n| Item | Price |\n|:---|---:|\n| Pen | **5** |\n\n---\n5 * 3 - 2 = 13"

    @Test
    fun readsTheShapesTheAiWrites() {
        val b = Markdown.parse(text)
        assertEquals(Block.Line(listOf(Run("Bill")), level = 1), b[0])
        assertEquals(Block.Line(listOf(Run("Total is "), Run("12 < 15", true), Run(" & "), Run("x"))), b[1])
        assertEquals(listOf("•" to 0, "•" to 1, "3." to 0), b.subList(2, 5).map { (it as Block.Line).bullet to it.indent })
        assertEquals(listOf(listOf(listOf(Run("Item")), listOf(Run("Price"))), listOf(listOf(Run("Pen")), listOf(Run("5", true)))), (b[5] as Block.Table).rows)
        assertEquals("5 * 3 - 2 = 13", (b[6] as Block.Line).runs.single().text)
    }

    @Test
    fun anEmptyCellKeepsItsPlace() {
        val rows = (Markdown.parse("| a | | c |\n| | b | |").single() as Block.Table).rows
        assertEquals(listOf(listOf("a", "", "c"), listOf("", "b", "")), rows.map { r -> r.map { c -> c.joinToString("") { it.text } } })
    }

    /** As the AI writes a list without titles over its columns: the empty row isn't part of the paper. */
    @Test
    fun aTableWithoutAHeadHasNoEmptyRow() {
        val t = Markdown.parse("|  |  |\n|---|---|\n| Paint, white | 12 |\n|| 3 |\n| one \\| two | 4 |").single() as Block.Table
        assertFalse(t.head)
        assertEquals(listOf(listOf("Paint, white", "12"), listOf("", "3"), listOf("one | two", "4")), t.rows.map { r -> r.map { c -> c.joinToString("") { it.text } } })
        assertTrue((Markdown.parse("| Item | Price |\n|---|---|\n| Pen | 5 |").single() as Block.Table).head)
    }

    @Test
    fun copiesWithoutSigns() =
        assertEquals("Bill\n\nTotal is 12 < 15 & x\n\n• one\n  • two\n3. three\n\nItem\tPrice\nPen\t5\n\n5 * 3 - 2 = 13", Markdown.plain(text))

    /** What is copied goes into a mail: its paragraphs stay apart, and the lines of an address together. */
    @Test
    fun aCopiedLetterKeepsItsEmptyLines() {
        val letter = "Asha Example\nHill Road 1\n\nDear Mr Sample,\n\nthe heating is broken.\n\n\nKind regards"
        assertEquals("Asha Example\nHill Road 1\n\nDear Mr Sample,\n\nthe heating is broken.\n\nKind regards", Markdown.plain(letter))
        assertEquals("Here it is:\n\nDear Mr Sample,\n\n  1 * 2 # 3", Markdown.plain("Here it is:\n```\nDear Mr Sample,\n\n  1 * 2 # 3\n```"))
    }

    private fun runs(text: String) = (Markdown.parse(text).single() as Block.Line).runs

    @Test
    fun italics() {
        assertEquals(listOf(Run("One "), Run("two", italic = true), Run(" "), Run("three", italic = true), Run(" "), Run("four", true, true), Run(".")), runs("One *two* _three_ ***four***."))
        assertEquals(listOf(Run("The ", italic = true), Run("rent", true, true), Run(" is due", italic = true)), runs("*The **rent** is due*"))
        for (s in listOf("2*3*4 = 24", "2 ** 3 ** 2", "scan_of_page_2.pdf", "Name: ____ Date: ____", "Card **** **** **** 1234", "Price* with tax* added", "C:\\_old_\\a.pdf", "https://example.com/_a_/*b*"))
            assertEquals(listOf(Run(s)), runs(s))
    }

    @Test
    fun aLinkSaysWhereItLeads() {
        assertEquals("See the form (https://example.com/a_(b)_c), or write to office@example.com.", Markdown.plain("See [the **form**](https://example.com/a_(b)_c), or write to [office@example.com](mailto:office@example.com)."))
        assertEquals("www.example.com or 12345 (+4912345)", Markdown.plain("[www.example.com](https://example.com/) or [12345](tel:+4912345)"))
        assertEquals("Leave [your name] (see [1]) and [a](b).", Markdown.plain("Leave [your name] (see [1]) and [a](b)."))
    }

    @Test
    fun quotesStandFurtherIn() {
        assertEquals(
            listOf(Block.Line(listOf(Run("The letter says:"))), Block.Line(listOf(Run("Pay "), Run("now", true)), indent = 1), Block.Line(listOf(Run("in cash")), bullet = "•", indent = 1)),
            Markdown.parse("The letter says:\n> Pay **now**\n>\n> - in cash")
        )
        assertEquals("> 5 kg: 7.50", Markdown.plain("> 5 kg: 7.50"))
        // What stands on a paper stays as it is.
        assertEquals(listOf(Block.Line(listOf(Run("> next page")))), Markdown.parse("> next page", quotes = false))
    }

    @Test
    fun whatStandsBetweenTicksStaysAsItIs() {
        val sum = "  12 * 3\n#  | 4 |\n---"
        assertEquals(sum.lines().map { Block.Line(listOf(Run(it, code = true))) } + Block.Line(listOf(Run("Done", true))), Markdown.parse("```text\n$sum\n```\n**Done**"))
        assertEquals(listOf(Run("Type "), Run("a*b*"), Run(" or "), Run("c"), Run(".")), runs("Type `a*b*` or ``c``."))
        assertEquals("an answer that stands in them as a whole", listOf(Block.Line(listOf(Run("Bill")), level = 1)), Markdown.parse("```markdown\n# Bill\n```"))
    }

    @Test
    fun listsToTickAndBreaksInATable() {
        assertEquals("☐ Pay the rent\n☑ Read the meter", Markdown.plain("- [ ] Pay the rent\n- [x] Read the meter"))
        val table = "| To | Sum |\n|---|---|\n| Asha<br>Hill Road 1 | 5 |"
        assertEquals("Asha\nHill Road 1", (Markdown.parse(table).single() as Block.Table).rows[1][0].joinToString("") { it.text })
        assertEquals("one line for each row", "To\tSum\nAsha Hill Road 1\t5", Markdown.plain(table))
    }

    private fun word(text: String): String {
        val f = File(tmp.root, "b.docx")
        Markdown.writeDocx(text, f)
        return ZipFile(f).use { String(it.getInputStream(it.getEntry("word/document.xml")).readBytes()) }
    }

    @Test
    fun wordShowsTheSameShapes() {
        val xml = word("*slanted*\n\n```\n1  2\n```\n\n| a<br>b |\n|---|")
        assertTrue(Regex("<w:i/>[^t]*<w:t xml:space=\"preserve\">slanted").containsMatchIn(xml))
        assertTrue(Regex("Courier New[^t]*<w:t xml:space=\"preserve\">1  2").containsMatchIn(xml))
        assertTrue("<w:br/>" in xml)
    }

    /** Urdu and Arabic are among the languages that Translate offers. */
    @Test
    fun wordWritesUrduFromTheRight() {
        val xml = word("# کرایہ\n\n- مکان کا کرایہ\n\nThe rent\n\n| کرایہ | 640 |\n|---|---|")
        val paragraphs = Regex("<w:p>.*?</w:p>").findAll(xml).map { it.value }.toList()
        assertEquals(listOf(true, true, false, true, false), paragraphs.map { "<w:bidi/>" in it && "<w:rtl/>" in it })
        assertTrue("the first column stands on the right", "<w:bidiVisual/>" in xml)
        assertFalse("<w:bidiVisual/>" in word("| Rent | 640 |\n|---|---|"))
    }

    @Test
    fun writesAWordFileWithValidXml() {
        val f = File(tmp.root, "a.docx")
        Markdown.writeDocx("$text\nbad \u0001 sign 😀", f)
        System.getenv("KEEP")?.let { f.copyTo(File(it, "answer.docx"), overwrite = true) }
        ZipFile(f).use { zip ->
            assertEquals(3, zip.entries().asSequence().onEach { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(zip.getInputStream(it)) }.count())
            assertTrue(String(zip.getInputStream(zip.getEntry("word/document.xml")).readBytes()).contains("😀"))
        }
    }
}
