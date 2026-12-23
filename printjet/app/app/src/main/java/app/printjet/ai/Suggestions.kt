package app.printjet.ai

import org.json.JSONArray
import org.json.JSONObject

/** Short things to ask next. They come from a second small request, and are left out if that goes wrong. */
internal object Suggestions {

    /** For a new document, and after an answer. */
    const val FOR_DOCUMENT = 5
    const val AFTER_ANSWER = 3
    private const val FEWEST = 3
    private const val LONGEST = 30

    private const val RULES = "Each has at most $LONGEST characters, is an instruction to you such as \"List the deadlines\", never a question, " +
        "and is about something that is really there. "

    val schema: JSONObject = JSONObject()
        .put("type", "object")
        .put("properties", JSONObject().put("suggestions", JSONObject().put("type", "array").put("items", JSONObject().put("type", "string"))))
        .put("required", JSONArray().put("suggestions"))
        .put("additionalProperties", false)

    /** That of the last question the user [typed], or the phone's: not the document's, which they may not read. */
    private fun language(typed: String?) =
        if (typed == null) "Write them in $phoneLanguage." else "Write them in the language of this sentence of mine: \"${typed.take(200).replace('\n', ' ')}\"."

    fun forDocument(done: List<String>, typed: String?) =
        "Suggest ${FOR_DOCUMENT + 2} things I could ask you to do with this document. They suit this kind of document; no plain summary. $RULES${language(typed)}" + without(done)

    /** Only the last question and answer go along, not the document. */
    fun afterAnswer(question: String, answer: String, done: List<String>, typed: String?) =
        "Suggest ${AFTER_ANSWER + 2} things I could ask you to do next. First what the answer itself offers, if it offers something, then something new. $RULES${language(typed)}" +
            without(done) + "\n\nMy last request:\n${question.take(1000)}\n\nYour answer:\n${answer.takeLast(6000)}"

    private fun without(done: List<String>) =
        if (done.isEmpty()) "" else " Leave out what was already done: " + done.takeLast(20).joinToString("; ") { it.take(100) } + "."

    /** The first [count] that can be used; none if there are fewer than three. */
    fun usable(reply: JSONObject?, count: Int, done: List<String>): List<String> {
        val all = reply?.optJSONArray("suggestions") ?: return emptyList()
        val old = done.map { it.lowercase() }
        return (0 until all.length()).map { all.optString(it).trim() }
            .filter { it.isNotEmpty() && it.length <= LONGEST && !it.endsWith("?") && it.lowercase() !in old }
            .distinctBy { it.lowercase() }
            .take(count).takeIf { it.size >= FEWEST }.orEmpty()
    }
}
