package app.printjet.receipt

import java.math.BigDecimal

/** Numbers as they stand on receipts. */
object Amounts {

    /** One number: groups set apart by spaces or apostrophes, or digits with points and commas; ".59" too, but not the point of "Rs.120". */
    private val NUMBER = Regex("(?<![\\p{L}\\d])[.,]\\d+(?![.,]?\\d)|\\d{1,3}(?:[ \u00A0\u202F'’]\\d{3})+(?!\\d)(?:[.,]\\d+)?|\\d+(?:[.,]\\d+)*")

    /**
     * The number in [text], whatever is written around it: "1.234,56 €", "$1,234.56", "2,00-",
     * "(2.00)". Null if there is none, or more than one ("2 x 1.50"), or a percentage. One point
     * or comma before exactly three digits sets thousands apart, but not in a [quantity]
     * ("1,250 kg"), nor if it is the [mark] that the receipt puts before its decimals ([markOf]).
     */
    fun parse(text: String, quantity: Boolean = false, mark: Char? = null): BigDecimal? {
        val plain = text.map { c ->
            when {
                c.isDigit() -> '0' + Character.digit(c, 10)
                c == '٫' -> '.'
                c == '٬' -> '\''
                else -> c
            }
        }.joinToString("")
        if ('%' in plain || '٪' in plain) return null
        val found = NUMBER.findAll(plain).toList().singleOrNull() ?: return null
        val n = found.value.filter { it.isDigit() || it == '.' || it == ',' }
        val last = n.indexOfLast { !it.isDigit() }
        val marks = n.filter { !it.isDigit() }
        val decimal = when {
            last < 0 -> false
            marks.toSet().size > 1 -> true
            marks.length > 1 -> false
            found.value.any { !it.isDigit() && it != '.' && it != ',' } -> true
            else -> quantity || marks[0] == mark || n.length - last - 1 != 3 || last > 3 || last == 0 || n.startsWith("0")
        }
        val number = if (decimal) BigDecimal(n.take(last).filter { it.isDigit() } + "." + n.drop(last + 1)) else BigDecimal(n.filter { it.isDigit() })
        val before = plain.take(found.range.first)
        val after = plain.drop(found.range.last + 1)
        val minus = before.any { it == '-' || it == '−' } || after.startsWith("-") || after.startsWith("−") || ('(' in before && ')' in after)
        return if (minus) number.negate() else number
    }

    /** Money with three decimals, such as "3.500 KWD". */
    fun decimals(currency: String): Int = if (currency.uppercase() in THREE) 3 else 2

    private val THREE = setOf("BHD", "IQD", "JOD", "KWD", "LYD", "OMR", "TND")

    /** What stands before the decimals in these amounts, a point or a comma; null if none has any, or they differ. */
    fun markOf(amounts: Collection<String>, currency: String): Char? {
        val end = Regex("([.,])\\d{${decimals(currency)}}(?![\\d.,])")
        return amounts.mapNotNull { end.find(it)?.value?.first() }.distinct().singleOrNull()
    }

    /** [text] with its currency behind it, unless it already says one: "12,50" becomes "12,50 EUR". */
    fun withCurrency(text: String, currency: String): String =
        if (text.isBlank() || currency.isBlank() || text.any { it.isLetter() || Character.getType(it) == Character.CURRENCY_SYMBOL.toInt() }) text else "$text $currency"
}
