package app.printjet.files

import android.util.LruCache
import app.printjet.text.Box
import app.printjet.text.DocText
import app.printjet.text.TextPage

/** What the search of My files looks at. */
enum class SearchIn(val title: String, val hint: String) {
    ALL("All", "Names and text of documents"),
    NAME("Name", "Names of documents"),
    CONTENT("Content", "Text of documents")
}

/**
 * A document with the text that was searched for in it: on which page (from 0), and the words
 * around it. The found part is [excerpt] from [start] to [end].
 */
data class ContentHit(val doc: Doc, val page: Int, val excerpt: String, val start: Int, val end: Int)

/** One place in a document where the words stand; [marks] cover them on the page, in parts of its size, and are empty if nobody knows where they are. */
data class WordPlace(val hit: ContentHit, val marks: List<Box>)

/** The text as it is searched for: a line break counts as a space, and spaces around it don't count. */
fun searched(text: String): String = text.replace(SPACES, " ").trim()

private val SPACES = Regex("\\s+")

/** Documents and folders with [text] anywhere in their name, in any case. */
fun List<Doc>.named(text: String): List<Doc> = filter { it.name.contains(text, ignoreCase = true) }

/**
 * Finds words in the texts that were read from documents (DocText.known): it only looks, it never
 * reads a document. The texts of up to about 16 MB are kept in memory while somebody searches.
 */
class ContentSearch(private val library: Library) {

    /** [whole]: nothing on the pages is still to be read. */
    private class Text(val pages: List<String>, val whole: Boolean)

    private val texts = object : LruCache<String, Text>(MOST_LETTERS) {
        override fun sizeOf(key: String, value: Text) = value.pages.sumOf { it.length } + 100
    }

    /** The search is over, or a document was read again. */
    fun forget() = texts.evictAll()

    private fun textOf(doc: Doc): Text? {
        val key = "${doc.id} ${doc.changed}"
        return texts[key] ?: DocText.known(library, doc, all = false)?.map { it.replace(SPACES, " ") }
            ?.let { Text(it, DocText.known(library, doc) != null) }?.also { texts.put(key, it) }
    }

    /** A document whose text hasn't been read yet, or not all of it, but can be. */
    fun isUnread(doc: Doc): Boolean = !doc.isFolder && DocText.has(doc) && textOf(doc)?.whole != true

    /** The first place in [doc] where [text] stands; null if there is none, or the text isn't known. */
    fun find(doc: Doc, text: String): ContentHit? {
        if (text.isEmpty()) return null
        textOf(doc)?.pages?.forEachIndexed { page, words ->
            val at = words.indexOf(text, ignoreCase = true)
            if (at >= 0) return hit(doc, page, words, at, text.length)
        }
        return null
    }

    /** Every place in [doc] where [text] stands, in the order of the pages. */
    fun places(doc: Doc, text: String): List<WordPlace> {
        if (text.isEmpty()) return emptyList()
        val layout = DocText.layout(library, doc)
        return textOf(doc)?.pages.orEmpty().flatMapIndexed { page, words ->
            val at = words.places(text)
            val marks = layout.getOrNull(page)?.marks(text)?.takeIf { it.size == at.size }
            at.mapIndexed { i, start -> WordPlace(hit(doc, page, words, start, text.length), marks?.get(i).orEmpty()) }
        }
    }

    private fun hit(doc: Doc, page: Int, words: String, at: Int, length: Int): ContentHit {
        // Whole words before and after it.
        val from = if (at <= BEFORE) 0 else words.indexOf(' ', at - BEFORE).let { if (it in 0 until at) it + 1 else at }
        val end = at + length
        val to = if (words.length - end <= AFTER) words.length else words.lastIndexOf(' ', end + AFTER).let { if (it > end) it else end + AFTER }
        val before = if (from > 0) "…" else ""
        val start = before.length + at - from
        return ContentHit(doc, page, before + words.substring(from, to) + if (to < words.length) "…" else "", start, start + length)
    }

    private companion object {
        const val MOST_LETTERS = 8_000_000
        const val BEFORE = 40
        const val AFTER = 120
    }
}

/** Where [text] begins, each time it stands here. */
private fun String.places(text: String): List<Int> =
    generateSequence(indexOf(text, ignoreCase = true)) { indexOf(text, it + text.length, ignoreCase = true) }.takeWhile { it >= 0 }.toList()

/**
 * What covers [text] on the page, for each time it stands there: a box for every line it goes
 * over. A line is known as a whole, so each letter gets the same share of it.
 */
private fun TextPage.marks(text: String): List<List<Box>> {
    val lines = placed().map { it.copy(text = searched(it.text)) }
    val starts = lines.runningFold(0) { at, l -> at + l.text.length + 1 }
    return lines.joinToString(" ") { it.text }.places(text).map { at ->
        lines.mapIndexedNotNull { i, l ->
            val from = maxOf(at - starts[i], 0)
            val to = minOf(at + text.length - starts[i], l.text.length)
            if (from >= to) return@mapIndexedNotNull null
            // Where a text only begins in its box, a letter is about half as wide as the line is high.
            val width = if (l.fills) l.box.width else minOf(l.box.width, l.box.height * l.text.length / 2)
            val each = width / l.text.length
            if (l.text.any { Character.getDirectionality(it) in RIGHT_TO_LEFT }) l.box.copy(left = l.box.right - to * each, right = l.box.right - from * each)
            else l.box.copy(left = l.box.left + from * each, right = l.box.left + to * each)
        }
    }
}

private val RIGHT_TO_LEFT = setOf(Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC)
