package app.printjet.office

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DateFormat
import java.text.DecimalFormatSymbols
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * A spreadsheet's numbers and dates as Excel shows them: by the cell's format ("#,##0.00",
 * "dd/mm/yyyy", "0.0%;[Red]-0.0%"), with this phone's decimal and thousands signs.
 */
internal class NumberFormats(private val locale: Locale, private val from1904: Boolean = false) {

    /** What to show, and the colour the format asks for. */
    class Shown(val text: String, val color: String? = null)

    private sealed class Token
    private class Text(val text: String) : Token()
    /** 0, # or ? */
    private class Digit(val sign: Char) : Token()
    /** One of . , % E / @, or "General" as G. */
    private class Sign(val sign: Char, val text: String = "") : Token()
    /** y, m, d, h, s with how many letters; A for AM/PM; f for parts of a second; [elapsed] hours, minutes or seconds. */
    private class Time(val letter: Char, val count: Int, val elapsed: Boolean = false) : Token()

    private class Section(val tokens: List<Token>, val color: String?, val condition: ((Double) -> Boolean)?, val language: Locale?) {
        val isTime = tokens.any { it is Time }
        val isGeneral = tokens.any { it is Sign && it.sign == 'G' }
    }

    private val sections = HashMap<String, List<Section>>()
    private val symbols = DecimalFormatSymbols.getInstance(locale)

    /** Excel's format number [id] when the file doesn't spell it out. */
    fun builtIn(id: Int): String = when (id) {
        14 -> shortDate
        22 -> "$shortDate h:mm"
        else -> BUILT_IN[id] ?: "General"
    }

    private val shortDate: String by lazy {
        val pattern = (DateFormat.getDateInstance(DateFormat.SHORT, locale) as? SimpleDateFormat)?.toPattern() ?: "d/M/yy"
        pattern.replace('M', 'm').replace(Regex("y+"), "yyyy").takeIf { p -> p.all { it in "dmy" || !it.isLetter() } && "yyyy" in p } ?: "d/m/yyyy"
    }

    fun show(value: Double, code: String): Shown {
        val all = sections.getOrPut(code) { split(code).take(4).map(::section) }
        val numeric = if (all.size == 4) all.take(3) else all
        val conditions = numeric.any { it.condition != null }
        val section = when {
            conditions -> numeric.firstOrNull { it.condition?.invoke(value) ?: true } ?: return Shown(general(value))
            numeric.size == 1 -> numeric[0]
            value < 0 -> numeric[1]
            value == 0.0 && numeric.size > 2 -> numeric[2]
            else -> numeric[0]
        }
        // The second part is for negative numbers and brings its own minus sign or brackets.
        val unsigned = !conditions && numeric.size > 1 && section === numeric[1]
        val shown = when {
            section.isTime -> time(value, section)
            else -> number(if (unsigned) abs(value) else value, section)
        }
        return Shown(shown.trimEnd(), section.color)
    }

    /** Text in a cell: as it is, unless the format's fourth part says more. */
    fun show(text: String, code: String): String {
        val all = sections.getOrPut(code) { split(code).take(4).map(::section) }
        val s = all.getOrNull(3) ?: return text
        return s.tokens.joinToString("") { if (it is Sign && it.sign == '@') text else (it as? Text)?.text.orEmpty() }.trim()
    }

    fun general(value: Double): String {
        val size = abs(value)
        if (value.isNaN() || value.isInfinite()) return "#NUM!"
        if (size == 0.0) return "0"
        if (size >= 1e11 || size < 1e-9) return number(value, section("0.#####E+00")).replace("${symbols.decimalSeparator}E", "E")
        val whole = if (size < 1) 1 else floor(log10(size)).toInt() + 1
        val rounded = BigDecimal(value.toString()).setScale((10 - whole).coerceIn(0, 9), RoundingMode.HALF_UP).stripTrailingZeros()
        return rounded.toPlainString().replace('.', symbols.decimalSeparator)
    }

    // ---- reading a format ----

    private fun split(code: String): List<String> {
        val out = ArrayList<String>()
        val part = StringBuilder()
        var i = 0
        var quoted = false
        while (i < code.length) {
            val c = code[i]
            when {
                c == '"' -> { quoted = !quoted; part.append(c) }
                !quoted && (c == '\\' || c == '_' || c == '*') && i + 1 < code.length -> part.append(c).append(code[++i])
                !quoted && c == ';' -> { out += part.toString(); part.clear() }
                else -> part.append(c)
            }
            i++
        }
        return out + part.toString()
    }

    private fun section(code: String): Section {
        val tokens = ArrayList<Token>()
        var color: String? = null
        var condition: ((Double) -> Boolean)? = null
        var language: Locale? = null
        var i = 0
        while (i < code.length) {
            val c = code[i]
            val low = c.lowercaseChar()
            when {
                c == '"' -> {
                    val end = code.indexOf('"', i + 1).let { if (it < 0) code.length else it }
                    tokens += Text(code.substring(i + 1, end))
                    i = end
                }
                c == '\\' -> { i++; code.getOrNull(i)?.let { tokens += Text(it.toString()) } }
                c == '_' -> { i++; tokens += Text(" ") }
                c == '*' -> i++
                c == '[' -> {
                    val end = code.indexOf(']', i).let { if (it < 0) code.length else it }
                    val inner = code.substring(i + 1, end)
                    val lower = inner.lowercase()
                    when {
                        inner.startsWith("$") -> {
                            inner.drop(1).substringBefore('-').takeIf { it.isNotEmpty() }?.let { tokens += Text(it) }
                            language = inner.substringAfter('-', "").toLongOrNull(16)?.let { LANGUAGES[(it and 0x3FF).toInt()] }?.let { Locale(it) }
                        }
                        lower.isNotEmpty() && lower.all { it == lower[0] } && lower[0] in "hms" -> tokens += Time(lower[0], lower.length, elapsed = true)
                        lower in COLORS -> color = COLORS[lower]
                        lower.startsWith("color") -> color = lower.drop(5).trim().toIntOrNull()?.let { OfficeColors.PALETTE.getOrNull(it + 7) }?.let { "#$it" }
                        else -> condition = condition(inner) ?: condition
                    }
                    i = end
                }
                code.startsWith("General", i, ignoreCase = true) -> { tokens += Sign('G'); i += 6 }
                code.startsWith("AM/PM", i, ignoreCase = true) -> { tokens += Time('A', 2); i += 4 }
                code.startsWith("A/P", i, ignoreCase = true) -> { tokens += Time('A', 1); i += 2 }
                c == '0' && (tokens.lastOrNull() as? Sign)?.sign == '.' && (tokens.getOrNull(tokens.size - 2) as? Time)?.letter == 's' -> {
                    val end = (i until code.length).firstOrNull { code[it] != '0' } ?: code.length
                    tokens.removeAt(tokens.lastIndex)
                    tokens += Time('f', end - i)
                    i = end - 1
                }
                c == '0' || c == '#' || c == '?' -> tokens += Digit(c)
                c == 'E' && (code.getOrNull(i + 1) == '+' || code.getOrNull(i + 1) == '-') -> { tokens += Sign('E', code[i + 1].toString()); i++ }
                c in ".,%/@" -> tokens += Sign(c, c.toString())
                low in "ymdhs" -> {
                    val end = (i until code.length).firstOrNull { code[it].lowercaseChar() != low } ?: code.length
                    tokens += Time(low, end - i)
                    i = end - 1
                }
                else -> tokens += Text(c.toString())
            }
            i++
        }
        return Section(tokens, color, condition, language)
    }

    private fun condition(s: String): ((Double) -> Boolean)? {
        val m = Regex("(<=|>=|<>|<|>|=)\\s*(-?[0-9.]+)").matchEntire(s.trim()) ?: return null
        val to = m.groupValues[2].toDoubleOrNull() ?: return null
        return when (m.groupValues[1]) {
            "<" -> { v -> v < to }
            "<=" -> { v -> v <= to }
            ">" -> { v -> v > to }
            ">=" -> { v -> v >= to }
            "=" -> { v -> v == to }
            else -> { v -> v != to }
        }
    }

    // ---- numbers ----

    private fun number(value: Double, s: Section): String {
        val t = s.tokens
        if (s.isGeneral) return t.joinToString("") { if (it is Sign && it.sign == 'G') general(value) else (it as? Text)?.text.orEmpty() }
        if (t.none { it is Digit }) {
            // Only words ("Yes"), or the number as text.
            val words = t.joinToString("") { if (it is Sign) if (it.sign == '@') general(value) else it.text else (it as? Text)?.text.orEmpty() }
            return if (value < 0 && t.any { it is Text } && t.none { it is Sign && it.sign == '@' }) "-$words" else words
        }
        if (value.isNaN() || value.isInfinite()) return "#NUM!"
        val slash = t.indexOfFirst { it is Sign && it.sign == '/' }
        if (slash > 0 && t.take(slash).any { it is Digit }) return fraction(value, t, slash)

        val exponent = t.indexOfFirst { it is Sign && it.sign == 'E' }
        val mantissa = if (exponent >= 0) t.take(exponent) else t
        val point = mantissa.indexOfFirst { it is Sign && it.sign == '.' }
        val left = if (point >= 0) mantissa.take(point) else mantissa
        val right = if (point >= 0) mantissa.drop(point + 1) else emptyList()
        val lastDigit = left.indexOfLast { it is Digit }
        val firstDigit = left.indexOfFirst { it is Digit }
        val commas = left.withIndex().filter { (_, k) -> k is Sign && k.sign == ',' }.map { it.index }
        val grouped = commas.any { it in firstDigit..lastDigit }
        // Commas after the last digit show thousands, millions.
        val thousands = commas.count { it > lastDigit } + right.count { it is Sign && it.sign == ',' }
        val percent = t.count { it is Sign && it.sign == '%' }
        val decimals = right.count { it is Digit }

        var size = BigDecimal(abs(value).toString()).movePointRight(2 * percent - 3 * thousands)
        var power = 0
        if (exponent >= 0 && size.signum() != 0) {
            val wholes = left.count { it is Digit }.coerceAtLeast(1)
            power = Math.floorDiv(size.precision() - size.scale() - 1, wholes) * wholes
            size = size.movePointLeft(power)
            if (size.setScale(decimals, RoundingMode.HALF_UP) >= BigDecimal.TEN.pow(wholes)) {
                power += wholes
                size = size.movePointLeft(wholes)
            }
        }
        size = size.setScale(decimals, RoundingMode.HALF_UP)
        val digits = size.toPlainString()
        val out = StringBuilder()
        if (value < 0 && size.signum() != 0) out.append('-')
        out.append(whole(digits.substringBefore('.').trimStart('0'), left, grouped))
        if (point >= 0) {
            out.append(symbols.decimalSeparator)
            out.append(parts(digits.substringAfter('.', ""), right))
        }
        if (exponent >= 0) {
            val plus = (t[exponent] as Sign).text == "+"
            out.append('E').append(if (power < 0) "-" else if (plus) "+" else "")
            out.append(whole(abs(power).toString().trimStart('0'), t.drop(exponent + 1), false))
        }
        return out.toString()
    }

    /** The digits before the point, put into the places of [t] from the right. */
    private fun whole(digits: String, t: List<Token>, grouped: Boolean): String {
        val out = StringBuilder()
        var left = digits.length
        var placed = 0
        var places = t.count { it is Digit }
        fun put(c: Char) {
            if (grouped && placed > 0 && placed % 3 == 0) out.append(symbols.groupingSeparator)
            out.append(c)
            placed++
        }
        for (k in t.asReversed()) when (k) {
            is Digit -> {
                places--
                if (left > 0) put(digits[--left]) else if (k.sign == '0') put('0') else if (k.sign == '?') out.append(' ')
                // What has no place of its own goes before the first one.
                if (places == 0) while (left > 0) put(digits[--left])
            }
            is Text -> out.append(k.text.reversed())
            is Sign -> if (k.sign != ',') out.append(k.text)
            is Time -> {}
        }
        return out.reverse().toString()
    }

    private fun parts(digits: String, t: List<Token>): String {
        val kept = digits.trimEnd('0').length
        var at = 0
        return t.joinToString("") { k ->
            when (k) {
                is Digit -> {
                    val i = at++
                    if (i < kept || k.sign == '0') digits[i].toString() else if (k.sign == '?') " " else ""
                }
                is Text -> k.text
                is Sign -> if (k.sign == ',') "" else k.text
                is Time -> ""
            }
        }
    }

    private fun fraction(value: Double, t: List<Token>, slash: Int): String {
        val size = abs(value)
        // "# ?/?" has a place for the whole number, "?/?" doesn't.
        val upper = (slash - 1 downTo 0).takeWhile { t[it] is Digit }.lastOrNull() ?: slash
        val hasWhole = t.take(upper).any { it is Digit }
        val fixed = t.drop(slash + 1).takeWhile { it is Digit || it is Text && it.text.all(Char::isDigit) }
            .joinToString("") { (it as? Text)?.text ?: "0" }.toIntOrNull()?.takeIf { it > 0 }
        val room = t.drop(slash + 1).count { it is Digit }.coerceIn(1, 3)
        val whole = if (hasWhole) floor(size) else 0.0
        val rest = size - whole
        val bottom = fixed ?: (1 until 10.0.pow(room).toInt()).minBy { d -> abs(rest - (rest * d).roundToLong() / d.toDouble()) }
        val top = (rest * bottom).roundToLong()
        val (w, n) = if (hasWhole && top == bottom.toLong()) whole + 1 to 0L else whole to top
        val sign = if (value < 0) "-" else ""
        return sign + when {
            n == 0L -> w.toLong().toString()
            w > 0 -> "${w.toLong()} $n/$bottom"
            else -> "$n/$bottom"
        }
    }

    // ---- dates and times ----

    private fun time(value: Double, s: Section): String {
        if (value < 0 || value > MAX_DAY) return "########"
        val parts = s.tokens.filterIsInstance<Time>()
        val fine = parts.firstOrNull { it.letter == 'f' }?.count?.coerceAtMost(3) ?: 0
        // Whole seconds (or the parts asked for), so 11:59:59.9999 isn't a second short.
        val unit = 10.0.pow(fine).toLong()
        val total = (value * 86400 * unit).roundToLong()
        val days = total / (86400 * unit)
        val second = total / unit
        // Excel believes that 1900 had a 29 February, so its first two months are a day off.
        val date = if (from1904) LocalDate.of(1904, 1, 1).plusDays(days) else LocalDate.of(1899, 12, if (days < 60) 31 else 30).plusDays(days)
        val hour = (second / 3600 % 24).toInt()
        val half = parts.any { it.letter == 'A' }
        val language = s.language ?: locale
        fun two(v: Long, count: Int) = v.toString().padStart(count.coerceAtMost(2), '0')
        return s.tokens.withIndex().joinToString("") { (i, k) ->
            when (k) {
                is Text -> k.text
                is Digit -> k.sign.toString()
                is Sign -> k.text
                is Time -> when (k.letter) {
                    'y' -> if (k.count > 2) date.year.toString() else two((date.year % 100).toLong(), 2)
                    'd' -> when (k.count) {
                        1, 2 -> two(if (days == 60L && !from1904) 29 else date.dayOfMonth.toLong(), k.count)
                        3 -> date.dayOfWeek.getDisplayName(TextStyle.SHORT, language)
                        else -> date.dayOfWeek.getDisplayName(TextStyle.FULL, language)
                    }
                    'h' -> if (k.elapsed) (second / 3600).toString().padStart(k.count, '0') else two(if (half) ((hour + 11) % 12 + 1).toLong() else hour.toLong(), k.count)
                    's' -> if (k.elapsed) second.toString().padStart(k.count, '0') else two(second % 60, k.count)
                    'f' -> symbols.decimalSeparator + (total % unit).toString().padStart(fine, '0')
                    'A' -> if (k.count == 1) (if (hour < 12) "A" else "P") else (if (hour < 12) "AM" else "PM")
                    else -> {
                        val before = s.tokens.take(i).filterIsInstance<Time>().lastOrNull()
                        val after = s.tokens.drop(i + 1).filterIsInstance<Time>().firstOrNull()
                        when {
                            k.elapsed -> (second / 60).toString().padStart(k.count, '0')
                            k.count < 3 && (before?.letter == 'h' || after?.letter == 's') -> two(second / 60 % 60, k.count)
                            k.count < 3 -> two(date.monthValue.toLong(), k.count)
                            k.count == 3 -> date.month.getDisplayName(TextStyle.SHORT, language)
                            k.count == 4 -> date.month.getDisplayName(TextStyle.FULL, language)
                            else -> date.month.getDisplayName(TextStyle.FULL, language).take(1)
                        }
                    }
                }
            }
        }
    }

    companion object {
        /** 31 December 9999. */
        private const val MAX_DAY = 2958466.0

        private val COLORS = mapOf(
            "black" to "#000000", "red" to "#FF0000", "blue" to "#0000FF", "green" to "#00A000",
            "yellow" to "#C0A000", "magenta" to "#FF00FF", "cyan" to "#00A0A0", "white" to "#FFFFFF"
        )

        /** Languages of the month names, by the low bits of Windows' number for them. */
        private val LANGUAGES = mapOf(
            0x01 to "ar", 0x04 to "zh", 0x07 to "de", 0x09 to "en", 0x0A to "es", 0x0C to "fr", 0x10 to "it", 0x11 to "ja", 0x12 to "ko",
            0x13 to "nl", 0x15 to "pl", 0x16 to "pt", 0x19 to "ru", 0x1F to "tr", 0x20 to "ur", 0x39 to "hi", 0x45 to "bn", 0x49 to "ta", 0x4A to "te"
        )

        private val BUILT_IN = mapOf(
            1 to "0", 2 to "0.00", 3 to "#,##0", 4 to "#,##0.00", 5 to "\"$\"#,##0_);(\"$\"#,##0)", 6 to "\"$\"#,##0_);[Red](\"$\"#,##0)",
            7 to "\"$\"#,##0.00_);(\"$\"#,##0.00)", 8 to "\"$\"#,##0.00_);[Red](\"$\"#,##0.00)", 9 to "0%", 10 to "0.00%", 11 to "0.00E+00",
            12 to "# ?/?", 13 to "# ??/??", 15 to "d-mmm-yy", 16 to "d-mmm", 17 to "mmm-yy", 18 to "h:mm AM/PM", 19 to "h:mm:ss AM/PM",
            20 to "h:mm", 21 to "h:mm:ss", 37 to "#,##0_);(#,##0)", 38 to "#,##0_);[Red](#,##0)", 39 to "#,##0.00_);(#,##0.00)",
            40 to "#,##0.00_);[Red](#,##0.00)", 41 to "_(* #,##0_);_(* (#,##0);_(* \"-\"_);_(@_)", 42 to "_(\"$\"* #,##0_);_(\"$\"* (#,##0);_(\"$\"* \"-\"_);_(@_)",
            43 to "_(* #,##0.00_);_(* (#,##0.00);_(* \"-\"??_);_(@_)", 44 to "_(\"$\"* #,##0.00_);_(\"$\"* (#,##0.00);_(\"$\"* \"-\"??_);_(@_)",
            45 to "mm:ss", 46 to "[h]:mm:ss", 47 to "mm:ss.0", 48 to "##0.0E+0", 49 to "@"
        )
    }
}
