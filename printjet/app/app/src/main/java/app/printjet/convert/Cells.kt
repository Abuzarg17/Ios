package app.printjet.convert

import java.text.DecimalFormatSymbols
import java.util.Locale

/** A cell of a sheet: text, or a [number] with the [format] it is shown in, so it looks as it did. */
internal data class Cell(val text: String, val bold: Boolean = false, val number: Double? = null, val format: String? = null)

/**
 * Tells numbers from text. "1.234" is one thousand in one country and little more than one in
 * another: [comma] says what this document does.
 */
internal class Numbers(private val comma: Boolean) {

    fun cell(text: String, bold: Boolean = false): Cell {
        val t = text.trim()
        val none = Cell(t, bold)
        val m = shape.matchEntire(t) ?: return none
        val (open, minus, before, minusAfter, digits, after, close) = m.destructured
        if (open.isEmpty() != close.isEmpty() || (before.isNotEmpty() && after.isNotEmpty())) return none
        val money = before.ifEmpty { after.takeIf { it != "%" }.orEmpty() }
        val parts = (if (comma) withComma else withPoint).matchEntire(digits) ?: return none
        val whole = parts.groupValues[1]
        val fraction = parts.groupValues[2]
        val plain = whole.filter(Char::isDigit)
        val grouped = plain.length != whole.length
        // 007 and 0123 are names, and long rows of digits are phone or account numbers.
        if (plain.length > 1 && plain[0] == '0' || (!grouped && fraction.isEmpty() && plain.length > 9) || plain.length > 15) return none
        // "12 345" could be a phone number.
        if (whole.any { it.isWhitespace() } && fraction.isEmpty() && money.isEmpty()) return none
        val negative = open.isNotEmpty() || minus.isNotEmpty() || minusAfter.isNotEmpty()
        val percent = after == "%"
        val value = "$plain.${fraction.ifEmpty { "0" }}".toDouble() * (if (negative) -1 else 1) / (if (percent) 100 else 1)
        val number = (if (grouped) "#,##0" else "0") + if (fraction.isEmpty()) "" else "." + "0".repeat(fraction.length)
        val sign = if (money.isEmpty()) "" else "\"$money\""
        val shown = when {
            percent -> if (t.any { it.isWhitespace() }) "$number\\ %" else "$number%"
            before.isNotEmpty() -> "$sign$number"
            money.isNotEmpty() -> "$number\\ $sign"
            else -> number
        }
        return Cell(t, bold, value, if (open.isEmpty()) shown else "$shown;($shown)")
    }

    companion object {
        private const val SPACE = "[ \\u00A0\\u202F]"
        private const val MONEY = "[€$£¥₹₺₽]"
        private val shape = Regex("(\\()?([-−–]?)$SPACE?($MONEY?)$SPACE?([-−]?)(\\d[\\d.,'’ \\u00A0\\u202F]*?)$SPACE?(%|$MONEY|)(\\))?")
        private val withPoint = Regex("(\\d{1,3}(?:[,'’ \\u00A0\\u202F]\\d{2,3})*[,'’ \\u00A0\\u202F]\\d{3}|\\d+)(?:\\.(\\d{1,10}))?")
        private val withComma = Regex("(\\d{1,3}(?:[.'’ \\u00A0\\u202F]\\d{3})+|\\d+)(?:,(\\d{1,10}))?")

        /** How the numbers among [texts] are written; where they don't tell, as in this country. */
        fun of(texts: Sequence<String>, locale: Locale = Locale.getDefault()): Numbers {
            var comma = 0
            for (t in texts) {
                val digits = shape.matchEntire(t.trim())?.groupValues?.get(5) ?: continue
                val c = digits.lastIndexOf(',')
                val p = digits.lastIndexOf('.')
                when {
                    c >= 0 && p >= 0 -> comma += if (c > p) 1 else -1
                    // One sign with other than three digits after it can't part thousands.
                    c >= 0 && digits.length - c - 1 != 3 -> comma++
                    p >= 0 && digits.length - p - 1 != 3 -> comma--
                }
            }
            return Numbers(if (comma == 0) DecimalFormatSymbols.getInstance(locale).decimalSeparator == ',' else comma > 0)
        }
    }
}

/** What goes into the sheet of a page: tables as cells, every other line as a row of its own in column A. */
internal object Sheets {

    fun of(pages: List<PageWords>): List<List<List<Cell>>> {
        val parts = pages.map(PageLayout::parts)
        val numbers = Numbers.of(parts.asSequence().flatten().filterIsInstance<Part.Table>().flatMap { t -> t.rows.flatMap { r -> r.map(::text) } })
        return parts.map { page ->
            page.flatMap { p ->
                when (p) {
                    is Part.Lines -> p.rows.map { r -> listOf(Cell(r.pieces.joinToString("  ") { it.text }, r.pieces.all { it.words.all(Word::bold) })) }
                    is Part.Table -> p.rows.map { r -> r.map { c -> numbers.cell(text(c), c.isNotEmpty() && c.all(Word::bold)) } }
                }
            }
        }
    }

    /** The same for sheets the AI read: every cell as it is written. */
    fun ofTexts(pages: List<List<List<String>>>): List<List<List<Cell>>> {
        val numbers = Numbers.of(pages.asSequence().flatten().filter { it.size > 1 }.flatten())
        return pages.map { rows -> rows.map { r -> if (r.size > 1) r.map { numbers.cell(it) } else r.map { Cell(it) } } }
    }

    private fun text(words: List<Word>) = words.joinToString(" ") { it.text }
}
