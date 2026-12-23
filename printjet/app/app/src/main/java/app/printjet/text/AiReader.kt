package app.printjet.text

import android.graphics.Bitmap
import app.printjet.ai.AiPictures
import app.printjet.ai.Claude
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * What the phone's own reader can't do, by Claude: handwriting, languages it doesn't know, tables,
 * and the names in a text. Sends the page's picture or the text, so only after the user said so.
 */
object AiReader {

    /** Reads one page. [picture] is recycled. Throws AiException with a sentence for the user. */
    suspend fun page(picture: Bitmap, languages: Languages, dir: File): TextPage = withContext(Dispatchers.IO) {
        val sent = AiPictures.of(picture, dir)
        try {
            val known = languages.chosen.filter { it != Language.DETECT }.joinToString { it.english.ifEmpty { it.label } }
            val answer = ask {
                it.extract(
                    "Copy out all text on this page, printed and handwritten, line by line in reading order." + (if (known.isEmpty()) "" else " It is probably in: $known.") +
                        " Keep the wording, spelling and language as they are. A line is one part with \"text\"; a table is one part with \"rows\", each row with all its cells, empty ones as \"\"." +
                        " Say for each part whether it is handwritten. Give its place on the picture in pixels; the picture is ${sent.width} wide and ${sent.height} high.",
                    listOf(sent.attachment), PAGE
                )
            }
            parse(answer, sent.width.toFloat(), sent.height.toFloat())
        } finally {
            sent.attachment.file.delete()
        }
    }

    internal fun parse(answer: JSONObject, width: Float, height: Float): TextPage {
        val all = answer.getJSONArray("parts")
        val parts = ArrayList<TextPart>()
        for (i in 0 until all.length()) {
            val p = all.getJSONObject(i)
            fun edge(key: String, of: Float) = (p.getDouble(key).toFloat() / of).coerceIn(0f, 1f)
            val (l, r) = listOf(edge("left", width), edge("right", width)).sorted()
            val (t, b) = listOf(edge("top", height), edge("bottom", height)).sorted()
            val box = Box(l, t, maxOf(r, l + 0.01f), maxOf(b, t + 0.005f))
            val rows = p.optJSONArray("rows")?.let { a -> (0 until a.length()).map { r2 -> a.getJSONArray(r2).let { c -> (0 until c.length()).map(c::getString) } } }.orEmpty().filter { it.isNotEmpty() }
            val text = if (p.isNull("text")) "" else p.getString("text").trim()
            if (rows.isNotEmpty()) parts += TextTable.of(parts.size, box, rows)
            else if (text.isNotEmpty()) parts += TextPiece(parts.size, box, text, p.optBoolean("handwritten"))
        }
        return TextPage(parts, TextSource.AI)
    }

    /** The people and businesses named in [text]. */
    suspend fun names(text: String): List<Detail> = withContext(Dispatchers.IO) {
        val answer = ask { it.extract("List the people and the businesses or organisations named in this text, each once, as they are written there.\n\n<text>\n${text.take(MOST)}\n</text>", emptyList(), NAMES) }
        fun all(key: String, kind: DetailKind) = answer.getJSONArray(key).let { a -> (0 until a.length()).map { Detail(kind, a.getString(it).trim()) } }.filter { it.value.isNotEmpty() }.distinct()
        all("people", DetailKind.NAME) + all("businesses", DetailKind.BUSINESS)
    }

    /** One question that ends when the work around it is cancelled. */
    private suspend fun ask(question: (Claude) -> JSONObject?): JSONObject = coroutineScope {
        val claude = Claude.create()
        var done = false
        val watch = launch(Dispatchers.Default) {
            try {
                awaitCancellation()
            } finally {
                if (!done) claude.stop()
            }
        }
        try {
            question(claude) ?: throw CancellationException("stopped")
        } finally {
            done = true
            watch.cancel()
        }
    }

    private const val MOST = 200_000

    private fun type(vararg t: Any) = if (t.size == 1) t[0] else JSONArray(t.toList())

    private fun thing(vararg fields: Pair<String, JSONObject>) = JSONObject().put("type", "object").put("additionalProperties", false)
        .put("properties", JSONObject().apply { fields.forEach { (k, v) -> put(k, v) } }).put("required", JSONArray(fields.map { it.first }))

    private fun list(of: JSONObject, orNull: Boolean = false) = JSONObject().put("type", if (orNull) type("array", "null") else "array").put("items", of)
    private fun of(vararg t: Any) = JSONObject().put("type", type(*t))

    private val PAGE = thing(
        "parts" to list(
            thing(
                "text" to of("string", "null"), "rows" to list(list(of("string")), orNull = true), "handwritten" to of("boolean"),
                "left" to of("integer"), "top" to of("integer"), "right" to of("integer"), "bottom" to of("integer")
            )
        )
    )

    private val NAMES = thing("people" to list(of("string")), "businesses" to list(of("string")))
}
