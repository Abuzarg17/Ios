package app.printjet.qr

import android.icu.text.IDNA
import android.util.Patterns
import app.printjet.files.Kind
import app.printjet.web.WebLink
import java.lang.Character.UnicodeScript

/** A web address in a code's text: where it stands, and what opens. */
data class CodeLink(val start: Int, val end: Int, val url: String)

/** The text of a code as it is shown, and the web addresses in it. A code can come from anybody. */
object CodeLinks {

    /**
     * [text] without what could make an address look like another one: the unseen signs that turn
     * the direction of writing, and letters of several scripts in a site's name (a Cyrillic "a" in
     * "bank.com"), which stands here in the form that browsers send, "xn--...".
     */
    fun shown(text: String): String {
        val plain = text.filterNot { it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069' || it == '\u200E' || it == '\u200F' || it == '\u061C' }
        return buildString {
            append(plain)
            for ((start, word) in words(plain).asReversed()) {
                if (url(word) == null) continue
                val site = site(word)
                if (mixed(word.substring(site))) replace(start + site.first, start + site.last + 1, ascii(word.substring(site)))
            }
        }
    }

    /**
     * The words that are web addresses: with http, https, ftp or rtsp, or like "example.com/a",
     * which gets the https:// that it needs to open. Nothing else in a code can be opened: no
     * intent:, file:, javascript: or tel:.
     */
    fun find(text: String): List<CodeLink> = words(text).mapNotNull { (at, word) -> url(word)?.let { CodeLink(at, at + word.length, it) } }

    /** The words of [text], and where each starts. */
    private fun words(text: String): List<Pair<Int, String>> = buildList {
        var at = 0
        while (at < text.length) {
            if (text[at].isWhitespace() || text[at] in "([<\"'") { at++; continue }
            var end = at
            while (end < text.length && !text[end].isWhitespace()) end++
            val all = text.substring(at, end)
            // The dot or bracket after an address belongs to the sentence around it, if there is one.
            add(at to if (all.length == text.trim().length) all else bare(all))
            at = end
        }
    }

    private fun bare(word: String): String {
        var w = word
        while (w.length > 1 && (w.last() in ".,;!'\">]" || w.last() == ')' && w.count { it == ')' } > w.count { it == '(' })) w = w.dropLast(1)
        return w
    }

    private fun url(word: String): String? {
        // The pattern below is slow, and the AI's answers can be long.
        if ('.' !in word && "://" !in word) return null
        if (word.any { it.isISOControl() || it.category == CharCategory.FORMAT }) return null
        val site = site(word)
        // Letters outside a to z in the site's name: every browser takes the "xn--" form.
        val address = word.replaceRange(site, ascii(word.substring(site)) ?: return null)
        val scheme = word.substringBefore("://", "").lowercase()
        return when (scheme) {
            // In small letters: Android looks for "https", and codes often write it in capitals.
            "http", "https" -> WebLink.normalize(address)?.let { scheme + it.drop(scheme.length) }
            "ftp", "rtsp" -> if (address.getOrNull(scheme.length + 3)?.isLetterOrDigit() == true) scheme + address.drop(scheme.length) else null
            // "report.pdf" is the name of a file.
            "" -> if (Patterns.WEB_URL.matcher(address).matches() && ('/' in word || Kind.of(word.substringAfterLast('.')) == Kind.OTHER)) WebLink.normalize(address) else null
            else -> null
        }
    }

    /** Where the site's name stands in an address: after https:// and a user's name, before the port and the page. */
    private fun site(word: String): IntRange {
        val from = word.indexOf("://").let { if (it < 0) 0 else it + 3 }
        val end = word.indexOfAny(charArrayOf('/', '?', '#', '\\'), from).let { if (it < 0) word.length else it }
        val start = maxOf(from, word.lastIndexOf('@', end - 1) + 1)
        val port = Regex(":\\d*$").find(word.substring(start, maxOf(start, end)))?.range?.first
        return start until if (port == null) maxOf(start, end) else start + port
    }

    /** A site's name as it is sent, or null if it can't be one. */
    private fun ascii(site: String): String? {
        if (site.all { it.code < 128 }) return site
        // Signs that look like a slash or a dot have no place in a name.
        if (!site.all { it.isLetterOrDigit() || it.isSurrogate() || it == '-' || it == '.' || it.category in MARKS }) return null
        val info = IDNA.Info()
        val name = StringBuilder()
        IDNA.getUTS46Instance(IDNA.NONTRANSITIONAL_TO_ASCII or IDNA.USE_STD3_RULES or IDNA.CHECK_BIDI or IDNA.CHECK_CONTEXTJ).nameToASCII(site, name, info)
        return name.toString().takeUnless { info.hasErrors() }
    }

    private fun mixed(site: String): Boolean {
        val scripts = site.codePoints().toArray().map(UnicodeScript::of).toSet() - setOf(UnicodeScript.COMMON, UnicodeScript.INHERITED)
        return scripts.size > 1 && !TOGETHER.containsAll(scripts)
    }

    private val MARKS = setOf(CharCategory.NON_SPACING_MARK, CharCategory.COMBINING_SPACING_MARK)

    /** Written side by side in Japanese, Korean and Chinese, and not alike. */
    private val TOGETHER = setOf(UnicodeScript.LATIN, UnicodeScript.HAN, UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA, UnicodeScript.HANGUL, UnicodeScript.BOPOMOFO)
}
