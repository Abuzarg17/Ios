package app.printjet.ai

import android.content.Context
import app.printjet.files.Doc
import app.printjet.files.Library
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

/**
 * New scans named after what they say, by Claude. Off until the user switches it on in Settings,
 * as it sends text without a tap each time. ScanInsights runs it after a scan is kept.
 */
object SmartNames {

    private const val LONGEST = 60

    /** What can't be in a file's name, with the spaces around it. */
    private val UNFIT = Regex("[\\s/\\\\:*?\"<>|]+")

    private fun prefs(context: Context) = context.getSharedPreferences("printjet-insights", Context.MODE_PRIVATE)

    fun isOn(context: Context): Boolean = Claude.available && prefs(context).getBoolean("names", false)

    fun setOn(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("names", on).apply()
        if (!on) _naming.value = emptyMap()
    }

    private val _naming = MutableStateFlow(emptyMap<String, String>())

    /** The documents that are being named, by id, with the names they still have. */
    val naming: StateFlow<Map<String, String>> = _naming

    /** From the keeping of a scan until it has its name or the last try is over: ScanInsights says when. */
    internal fun begin(doc: String, name: String) = _naming.update { it + (doc to name) }
    internal fun end(doc: String) = _naming.update { it - doc }

    /**
     * Names [doc] after [text]. Its ordinary name stays if the AI finds none, or if the user
     * renamed it meanwhile: theirs wins. Blocking parts run where it is called from.
     */
    internal suspend fun name(library: Library, doc: Doc, text: String) {
        val answer = Claude.create().extract("$PROMPT\n\n<document>\n$text\n</document>", emptyList(), SCHEMA) ?: return
        val name = if (answer.isNull("name")) "" else answer.getString("name").replace(UNFIT, " ").trim().trimEnd('.').take(LONGEST).trim()
        if (name.isNotEmpty()) library.update(doc.id) { if (it.name == doc.name) it.copy(name = name) else it }
    }

    private const val PROMPT =
        "Below is the beginning of the text of a scanned document. Give a name for its file, in the language of the document: " +
            "what it is and whom or what it is about, such as \"Phone bill Nordtel March 2026\", in 2 to 6 words, without a file extension. " +
            "Null if the text doesn't say what it is."

    private val SCHEMA = JSONObject()
        .put("type", "object").put("additionalProperties", false).put("required", JSONArray(listOf("name")))
        .put("properties", JSONObject().put("name", JSONObject().put("type", JSONArray(listOf("string", "null")))))
}
