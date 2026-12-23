package app.printjet.text

import java.math.BigInteger
import java.text.DateFormatSymbols
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale

/** A kind of detail found in a text. */
enum class DetailKind(val many: String) {
    NAME("Names"), BUSINESS("Businesses"), PHONE("Phone numbers"), EMAIL("E-mails"), LINK("Links"),
    ADDRESS("Addresses"), IBAN("Bank accounts"), DATE("Dates")
}

/** Something of use in a text, as it is written there. [day] and [time]: what a date means. */
data class Detail(val kind: DetailKind, val value: String, val day: LocalDate? = null, val time: LocalTime? = null)

/** Finds details by rules, on the phone. Names and businesses have no such rules: see AiReader. */
object Details {

    /** What is in [text], each once, in the order it comes. [locale] tells which of 3/4 is the month. */
    fun find(text: String, locale: Locale = Locale.getDefault()): List<Detail> {
        val found = ArrayList<Pair<Int, Detail>>()
        val taken = ArrayList<IntRange>()
        fun add(at: IntRange, d: Detail) {
            if (taken.any { it.first <= at.last && at.first <= it.last }) return
            taken += at
            found += at.first to d
        }
        for (m in EMAIL.findAll(text)) add(m.range, Detail(DetailKind.EMAIL, m.value))
        for (m in LINK.findAll(text)) m.value.trimEnd('.', ',', ';', ':', ')', '!', '?').let { add(m.range.first until m.range.first + it.length, Detail(DetailKind.LINK, it)) }
        for (m in IBAN.findAll(text)) iban(m.value)?.let { add(m.range.first until m.range.first + it.length, Detail(DetailKind.IBAN, it)) }
        for (d in dates(text, locale)) add(d.first, d.second)
        for (a in addresses(text)) add(a.first, Detail(DetailKind.ADDRESS, a.second))
        for (m in PHONE.findAll(text)) if (isPhone(m.value, text, m.range.first)) add(m.range, Detail(DetailKind.PHONE, m.value.trim()))
        return found.sortedBy { it.first }.map { it.second }.distinctBy { d -> d.kind to if (d.kind == DetailKind.PHONE || d.kind == DetailKind.IBAN) d.value.filter { it.isLetterOrDigit() || it == '+' } else d.value.lowercase() }
    }

    private val EMAIL = Regex("[A-Za-z0-9][A-Za-z0-9._%+-]*@[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?(?:\\.[A-Za-z0-9-]+)*\\.[A-Za-z]{2,}")

    private const val ENDINGS = "com|org|net|info|eu|de|at|ch|fr|es|it|nl|be|pl|se|no|dk|uk|in|io|app|dev|gov|edu"

    /** With http or www, or a bare name with a well-known ending, all small or all capital: "here.It" is a missing space. */
    private val LINK = Regex(
        "(?<![\\w@.])(?:(?i:https?)://[^\\s<>\"]+|(?i:www)\\.[^\\s<>\"]+\\.[^\\s<>\"]+|[A-Za-z0-9][A-Za-z0-9-]*(?:\\.[A-Za-z0-9-]+)*\\.(?:$ENDINGS|${ENDINGS.uppercase()})(?:/[^\\s<>\"]*)?(?![\\w@]))"
    )

    /** The address to open for a link as it was written. */
    fun url(link: String) = if (link.startsWith("http://", true) || link.startsWith("https://", true)) link else "https://$link"

    private val IBAN = Regex("(?<![A-Za-z0-9])[A-Z]{2}[0-9]{2}(?: ?[A-Z0-9]){11,30}")

    /** Letters and digits of an IBAN in the countries that people here are likely to meet. */
    private val LENGTHS = ("AD24 AE23 AL28 AT20 AZ28 BA20 BE16 BG22 BH22 BR29 CH21 CY28 CZ24 DE22 DK18 EE20 EG29 ES24 FI18 FO18 FR27 GB22 GE22 GI23 GL18 GR27 HR21 HU28 IE22 IL23 IQ23 " +
        "IS26 IT27 JO30 KW30 KZ20 LB28 LI21 LT20 LU20 LV21 MC27 MD24 ME22 MK19 MT31 NL18 NO15 PK24 PL28 PS29 PT25 QA29 RO24 RS22 SA24 SE24 SI19 SK24 SM27 TN24 TR26 UA29 VA22 XK20")
        .split(' ').associate { it.take(2) to it.drop(2).toInt() }

    /** The IBAN at the start of [text], if its length and check digits are right. */
    private fun iban(text: String): String? {
        val wanted = LENGTHS[text.take(2)] ?: return null
        var n = 0
        val end = text.indexOfFirst { if (it != ' ') n++; n == wanted }
        if (end < 0) return null
        val s = text.substring(0, end + 1)
        // Something goes on without a space: not the number's end.
        if (text.getOrNull(end + 1)?.isLetterOrDigit() == true) return null
        val c = s.replace(" ", "")
        val digits = (c.drop(4) + c.take(4)).map { if (it.isDigit()) it.toString() else (it - 'A' + 10).toString() }.joinToString("")
        return s.takeIf { BigInteger(digits).mod(BigInteger.valueOf(97)) == BigInteger.ONE }
    }

    private val PHONE = Regex("(?<![\\w.,/+-])(?:\\+|\\()?\\d(?:[ ()/.\\-–]{0,3}\\d){6,14}(?![\\w]|[.,]\\d)")
    private val PHONE_WORD = Regex("(?i)(tel|phone|fon|mobil|cell|handy|fax|call|whatsapp|móvil|portable)[^\\n\\d]{0,16}$")
    private val GROUPED = Regex("\\(?\\d{3}\\)?[ .-]\\d{3}[ .-]\\d{4}")

    /** Digits alone may be anything: they need a +, a 0 before the area code, the American shape, or a word before them. */
    private fun isPhone(number: String, text: String, at: Int): Boolean {
        val digits = number.count(Char::isDigit)
        if (digits !in 7..15) return false
        val before = text.substring(maxOf(0, at - 30), at)
        if (PHONE_WORD.containsMatchIn(before)) return true
        if (number.startsWith("+")) return digits >= 8
        return GROUPED.matches(number.trim()) || (Regex("\\(?0\\d").matchesAt(number, 0) && digits >= 9 && number.any { it in " ()/-" })
    }

    private val MONTHS: Map<String, Int> by lazy {
        listOf("en", "de", "fr", "es", "it", "pt", "nl", "sv", "no", "tr", "in", "ms", "af").flatMap { l ->
            DateFormatSymbols(Locale(l)).let { s -> listOf(s.months, s.shortMonths) }.flatMap { names -> names.take(12).mapIndexed { i, n -> n.lowercase().trimEnd('.') to i + 1 } }
        }.filter { it.first.length >= 3 && it.first.none(Char::isDigit) }.reversed().toMap()
    }

    private val NUMBERS = Regex("(?<![\\d./-])(\\d{1,4})([./-])(\\d{1,2})\\2(\\d{4}|\\d{2})(?![\\d/-]|\\.\\d)")
    private val DAY_FIRST = Regex("(?<!\\d)(\\d{1,2})(?:\\.|st|nd|rd|th|er)?(?: (?:de|of)(?= ))? ?(\\p{L}{3,12})\\.?(?: de|,)? ?(\\d{4})(?!\\d)")
    private val MONTH_FIRST = Regex("(?<!\\p{L})(\\p{L}{3,12})\\.? (\\d{1,2})(?:st|nd|rd|th)?,? (\\d{4})(?!\\d)")
    private val TIME = Regex("^(?:,? ?(?:at|um|à|a las|alle|om|,|-|–)?) ?(\\d{1,2})[:.](\\d{2})(?!\\d|[.,]\\d)(?: ?([AaPp])\\.?[Mm]\\b)?")

    private fun dates(text: String, locale: Locale): List<Pair<IntRange, Detail>> {
        fun date(y: Int, m: Int, d: Int) = runCatching { LocalDate.of(if (y < 100) (if (y < 70) 2000 + y else 1900 + y) else y, m, d) }.getOrNull()?.takeIf { it.year in 1900..2199 }
        val monthFirst = locale.country in setOf("US", "PH")
        val out = ArrayList<Pair<IntRange, LocalDate>>()
        for (m in NUMBERS.findAll(text)) {
            val (a, sign, b, c) = m.destructured
            val day = when {
                a.length == 4 -> if (c.length == 2) date(a.toInt(), b.toInt(), c.toInt()) else null
                a.length == 3 -> null
                sign == "/" && monthFirst -> date(c.toInt(), a.toInt(), b.toInt()) ?: date(c.toInt(), b.toInt(), a.toInt())
                else -> date(c.toInt(), b.toInt(), a.toInt()) ?: if (sign == ".") null else date(c.toInt(), a.toInt(), b.toInt())
            }
            if (day != null) out += m.range to day
        }
        for (m in DAY_FIRST.findAll(text)) MONTHS[m.groupValues[2].lowercase()]?.let { date(m.groupValues[3].toInt(), it, m.groupValues[1].toInt()) }?.let { out += m.range to it }
        for (m in MONTH_FIRST.findAll(text)) MONTHS[m.groupValues[1].lowercase()]?.let { date(m.groupValues[3].toInt(), it, m.groupValues[2].toInt()) }?.let { out += m.range to it }
        return out.map { (at, day) ->
            val after = TIME.find(text.substring(at.last + 1, minOf(text.length, at.last + 25)))
            val time = after?.let { t ->
                val half = t.groupValues[3].lowercase()
                val hour = t.groupValues[1].toInt()
                runCatching { LocalTime.of(if (half.isEmpty()) hour else hour % 12 + if (half == "p") 12 else 0, t.groupValues[2].toInt()) }.getOrNull()
            }
            val all = if (time == null) at else at.first..at.last + after.value.length
            all to Detail(DetailKind.DATE, text.substring(all.first, all.last + 1), day, time)
        }
    }

    /** The line with the town: a postcode and a name, or the other way round. */
    private val TOWN = Regex(
        "(?:(?:[A-Z]{1,2}-)?\\d{5} \\p{Lu}[\\p{L}.' /-]{2,40}|\\d{4}(?: [A-Z]{2})? \\p{Lu}[\\p{L}.' /-]{2,40}" + // Berlin, Paris, Madrid; Wien, Amsterdam
            "|\\p{Lu}[\\p{L}.' -]{2,40},? [A-Z]{2} \\d{5}(?:-\\d{4})?" + // Springfield, IL 62704
            "|(?:\\p{Lu}[\\p{L}.' -]{2,40},? )?[A-Z]{1,2}\\d[A-Z\\d]? \\d[A-Z]{2}" + // London SW1A 1AA
            "|\\p{Lu}[\\p{L}.' -]{2,40}(?: ?[-–,] ?| )\\d{3} ?\\d{3})(?:,? \\p{Lu}[\\p{L} ]{3,25})?" // Bengaluru - 560 001
    )

    /** The line above it, or the part before it: a street with a house number. */
    private val STREET = Regex(
        "\\p{Lu}[\\p{L}\\d.' -]{2,40} \\d{1,4} ?[a-zA-Z]?(?:[-/ ]{1,3}\\d{1,4})?|\\d{1,5}[a-zA-Z]?(?:[-/]\\d{1,5})?,? (?:\\p{Lu}|\\d{1,3}(?:st|nd|rd|th))[\\p{L}\\d.', /#-]{2,60}"
    )

    /** A town alone could be anything; with a street before it, it is an address. */
    private fun addresses(text: String): List<Pair<IntRange, String>> {
        val out = ArrayList<Pair<IntRange, String>>()
        var at = 0
        var above: Pair<Int, String>? = null
        for (raw in text.split('\n')) {
            val line = raw.trim()
            val start = at + raw.indexOf(line).coerceAtLeast(0)
            val cut = line.indices.filter { line[it] == ',' || line[it] == '·' }.firstOrNull { i -> TOWN.matches(line.substring(i + 1).trim()) && STREET.matches(line.substring(0, i).trim()) }
            val town = TOWN.matches(line)
            if (cut != null) out += (start until start + line.length) to line
            else if (town && above != null && STREET.matches(above.second)) out += (above.first until start + line.length) to "${above.second}, $line"
            above = if (line.isEmpty()) null else start to line.trimEnd(',')
            at += raw.length + 1
        }
        return out
    }
}
