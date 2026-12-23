package app.printjet.translate

import app.printjet.files.Library
import org.json.JSONArray
import org.json.JSONObject

/**
 * A part of a document as it goes to the AI, at most a few thousand characters of one [page].
 * The texts and how they were cut stay together, so an edited part is translated anew by itself.
 */
data class Piece(
    /** From 0, in the document. */
    val page: Int,
    /** The original, as read or as the user corrected it. */
    val text: String,
    /** What stood between this piece and the next one of the page: a blank line, a space… */
    val glue: String = "",
    /** Null until it is translated. */
    val translation: String? = null,
    /** The [text] that [translation] belongs to. */
    val of: String? = null,
    /** The AI still has to read this page itself, from its picture. */
    val picture: Boolean = false,
    /** The user changed the translation, or the original. */
    val edited: Boolean = false,
    val typed: Boolean = false,
    /** The user wrote the [translation] where there was none: without it the piece is open again. */
    val byHand: Boolean = false
) {
    /** Whether there is something left to translate. */
    val open: Boolean get() = picture || of != text
}

/** A document's text and its translation, as it is kept beside the saved file (Library.side). */
data class Translation(
    /** The document's name; null for photos just taken. */
    val name: String?,
    val language: Language?,
    val pieces: List<Piece>
) {
    /** "<document> <language>", or the first words when there is no document. */
    val title: String
        get() {
            val from = name ?: pieces.joinToString(" ") { it.text }.replace(Regex("\\s+"), " ").trim().take(15).trim()
            return Library.clean(listOfNotNull(from.ifEmpty { null }, language?.name).joinToString(" "))
        }

    /** One whole side as plain text. */
    fun text(original: Boolean): String = pages(original).joinToString("\n\n").trim()

    /** One side, page by page. */
    fun pages(original: Boolean): List<String> = pieces.groupBy { it.page }.values.map { page ->
        page.mapIndexed { i, p -> (if (original) p.text else p.translation ?: UNTRANSLATED) + if (i < page.lastIndex) p.glue else "" }.joinToString("")
    }

    fun toJson(): JSONObject = JSONObject().put("name", name).put("language", language?.code).put("pieces", JSONArray(pieces.map {
        JSONObject().put("page", it.page).put("text", it.text).put("glue", it.glue).put("translation", it.translation).put("of", it.of)
            .put("picture", it.picture).put("edited", it.edited).put("typed", it.typed).put("byHand", it.byHand)
    }))

    companion object {
        /** In the side folder of a saved translation. */
        const val FILE = "translation.json"

        /** Stands in the files for a part that isn't translated yet. */
        const val UNTRANSLATED = "[Not translated yet]"

        /** How long a piece may be. */
        const val MOST = 3000

        fun of(o: JSONObject): Translation {
            fun JSONObject.text(key: String) = if (isNull(key)) null else getString(key)
            val a = o.getJSONArray("pieces")
            return Translation(o.text("name"), o.text("language")?.let(Languages::of), (0 until a.length()).map { a.getJSONObject(it) }.map {
                Piece(it.getInt("page"), it.getString("text"), it.getString("glue"), it.text("translation"), it.text("of"), it.optBoolean("picture"), it.optBoolean("edited"), it.optBoolean("typed"), it.optBoolean("byHand"))
            })
        }

        /** The pages of a document as pieces; an empty page stays as an empty piece, already done. */
        fun pieces(pages: List<String>): List<Piece> = pages.flatMapIndexed { n, page -> cut(page).map { (text, glue) -> if (text.isEmpty()) Piece(n, "", glue, "", "") else Piece(n, text, glue) } }

        /**
         * Cuts [page] into texts of at most [most] characters, each with what stood behind it: at
         * a blank line, else at the end of a line, of a sentence, of a word; else anywhere.
         */
        internal fun cut(page: String, most: Int = MOST): List<Pair<String, String>> {
            var rest = page.lines().joinToString("\n") { it.trimEnd() }.trim('\n')
            val out = mutableListOf<Pair<String, String>>()
            while (rest.length > most) {
                val part = rest.substring(0, most)
                // Not too early either: a heading alone would leave the rest as long as before.
                val early = most / 4
                val at = sequenceOf(part.lastIndexOf("\n\n"), part.lastIndexOf('\n'), sentence.findAll(part).lastOrNull()?.range?.last?.plus(1) ?: -1, part.lastIndexOf(' '))
                    .firstOrNull { it > early } ?: if (part.last().isHighSurrogate()) most - 1 else most
                val text = rest.substring(0, at).trimEnd()
                val next = rest.substring(at).trimStart('\n', ' ')
                out += text to rest.substring(text.length, rest.length - next.length)
                rest = next
            }
            return out + (rest to "")
        }

        private val sentence = Regex("[.!?…।؟۔](?=\\s)|[。！？]")
    }
}
