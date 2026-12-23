package app.printjet.listen

import java.lang.Character.UnicodeScript
import java.text.BreakIterator
import java.util.Locale

/** A sentence of a [Script]: its place in the text, and the page and paragraph it is on (from 0). */
data class Sentence(val start: Int, val end: Int, val page: Int, val paragraph: Int)

/**
 * A document's text the way it is read aloud: lines joined to paragraphs, cut into sentences.
 * Places in it are characters of [text]. The phone's voice doesn't tell beforehand how long it
 * needs, so all times are estimates from the characters, at normal speed.
 */
class Script(val text: String, val sentences: List<Sentence>) {

    /** The sentences of each paragraph. */
    val paragraphs: List<List<Sentence>> = sentences.groupBy { it.paragraph }.values.toList()

    /** Seconds from the beginning to each character. */
    private val times = FloatArray(text.length + 1).also { t ->
        for (i in text.indices) t[i + 1] = t[i] + seconds(text[i])
    }

    val seconds: Float get() = times.last()

    fun secondsAt(place: Int): Float = times[place.coerceIn(0, text.length)]

    fun placeAt(seconds: Float): Int {
        val i = times.binarySearch(seconds)
        return (if (i >= 0) i else -i - 1).coerceIn(0, text.length)
    }

    /** The number of the sentence at [place], or of the next one if it is between two; the last one at the end. */
    fun sentenceAt(place: Int): Int {
        val i = sentences.binarySearch { if (it.end <= place) -1 else if (it.start > place) 1 else 0 }
        return (if (i >= 0) i else -i - 1).coerceAtMost(sentences.lastIndex)
    }

    /** The beginning of the word at [place]: reading can start there. */
    fun wordAt(place: Int): Int {
        if (place >= text.length || sentences.isEmpty()) return text.length
        val first = sentences[sentenceAt(place)].start
        if (place <= first) return first
        val space = text.lastIndexOf(' ', place)
        // Chinese and Japanese have no spaces: any character will do, but not half of one.
        return when {
            space >= first && place - space <= LONGEST_WORD -> space + 1
            place - first <= LONGEST_WORD -> first
            text[place].isLowSurrogate() -> place - 1
            else -> place
        }
    }

    companion object {
        private const val LONGEST_WORD = 30

        /** Longer ones are cut: the voice takes at most 4000 characters, and a mark over half a page shows nothing. */
        private const val LONGEST_SENTENCE = 600

        /** Lines up to this long may have been broken to fit a page. */
        private const val PAGE_WIDTH = 130

        /** About 150 words a minute, and a moment after a sentence. */
        private fun seconds(c: Char): Float = when {
            c == '\n' -> 0.4f
            c in ".!?:;" -> 0.3f
            c < '\u1100' -> 0.065f
            else -> when (UnicodeScript.of(c.code)) {
                UnicodeScript.HAN, UnicodeScript.HANGUL -> 0.21f
                UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA -> 0.14f
                else -> if (c in "。！？") 0.4f else 0.065f
            }
        }

        private val unspeakable = Regex("[\\u0000-\\u0008\\u000B\\u000E-\\u001F\\u200B\\uFEFF\\uFFFD]")

        /** The dots of a table of contents, lines to write on. */
        private val rules = Regex("([.·_=*\\-–—…~#])\\1{3,}|(?:\\. ?){4,}")
        private val spaces = Regex("[ \\t\\u00A0\\u2000-\\u200A\\u202F\\u3000]+")

        /** The first line of a point in a list. */
        private val point = Regex("^([•●▪◦‣*–-] ?|\\(?\\d{1,3}[.)] |[a-zA-Z]\\) ).*")

        /** "Dr. ", "No. ", "J. ": no end of a sentence. */
        private val short = Regex("(^|.*[\\s(])\\p{Lu}\\p{Ll}{0,2}\\.\\s*$", RegexOption.DOT_MATCHES_ALL)

        fun of(pages: List<String>, language: Locale): Script {
            val text = StringBuilder()
            val sentences = mutableListOf<Sentence>()
            var paragraph = 0
            pages.forEachIndexed { page, words ->
                for (p in paragraphs(words)) {
                    if (text.isNotEmpty()) text.append('\n')
                    val from = text.length
                    text.append(p)
                    for ((start, end) in cut(p, language)) sentences += Sentence(from + start, from + end, page, paragraph)
                    paragraph++
                }
            }
            return Script(text.toString(), sentences)
        }

        /** What was broken into lines to fit a page, put together again. */
        internal fun paragraphs(page: String): List<String> {
            val lines = page.replace(unspeakable, "").split('\n', '\r', '\u000B', '\u000C').map { it.replace(rules, " ").replace(spaces, " ").trim() }
            val lengths = lines.map { it.length }.filter { it > 0 }.sorted()
            val width = lengths.getOrElse(lengths.size * 9 / 10) { 0 }
            val found = mutableListOf<String>()
            val now = StringBuilder()
            var last = ""
            fun end() {
                // Something to say, not only a dash or a bullet.
                if (now.any(Char::isLetterOrDigit)) found += now.toString().trim()
                now.setLength(0)
            }
            for (line in lines) {
                // A sentence that ends well before the edge ends its paragraph: a PDF's text has no empty lines.
                val room = if (last.lastOrNull()?.let { it in ".!?:。" } == true) 0.9f else 0.6f
                if (line.isEmpty() || width > PAGE_WIDTH || last.length < width * room || point.matches(line)) end()
                if (now.isEmpty()) now.append(line)
                else {
                    val hyphen = (now.last() == '-' || now.last() == '\u00AD') && now.length > 1 && now[now.length - 2].isLetter()
                    if (hyphen && line[0].isLowerCase()) now.setLength(now.length - 1)
                    else if (!hyphen && !(isWide(now.last()) && isWide(line[0]))) now.append(' ')
                    now.append(line)
                }
                last = line
            }
            end()
            return found.map { it.replace("\u00AD", "") }
        }

        /** Written without spaces between words. */
        private fun isWide(c: Char) = c in '\u2E80'..'\u9FFF' || c in '\uF900'..'\uFAFF' || c in '\uFF00'..'\uFFEF'

        private fun cut(paragraph: String, language: Locale): List<Pair<Int, Int>> {
            val found = mutableListOf<Pair<Int, Int>>()
            val ends = BreakIterator.getSentenceInstance(language).apply { setText(paragraph) }
            var start = 0
            while (true) {
                val end = ends.next()
                if (end == BreakIterator.DONE) break
                val piece = paragraph.substring(start, end)
                if (end < paragraph.length && (piece.none(Char::isLetter) || short.matches(piece))) continue
                while (end - start > LONGEST_SENTENCE) {
                    val at = pause(paragraph, start)
                    found += start to at
                    start = at
                }
                found += start to end
                start = end
            }
            // The space after a sentence isn't part of it.
            return found.map { (s, e) -> s to s + paragraph.substring(s, e).trimEnd().length }.filter { (s, e) -> e > s }
        }

        private fun pause(text: String, start: Int): Int {
            val most = start + LONGEST_SENTENCE
            val least = start + LONGEST_SENTENCE / 2
            val at = text.lastIndexOfAny(charArrayOf(',', ';', '，', '、'), most - 1).takeIf { it >= least } ?: text.lastIndexOf(' ', most - 1).takeIf { it >= least }
            var cut = at?.plus(1) ?: most
            if (text[cut].isLowSurrogate()) cut--
            while (cut < text.length - 1 && text[cut] == ' ') cut++
            return cut
        }
    }
}
