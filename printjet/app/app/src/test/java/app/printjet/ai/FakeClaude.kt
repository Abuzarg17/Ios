package app.printjet.ai

import org.json.JSONObject
import org.junit.rules.ExternalResource

/**
 * The AI in tests of the tools that use it: nothing is sent. As a rule
 * (`@get:Rule val ai = FakeClaude.Rule()`) the build counts as one with AI; [answers] are given
 * one after the other, the last one again and again, and [asked] holds what was sent.
 */
class FakeClaude private constructor(private val rule: Rule) : Claude(key = "test") {

    /** Of this one only, as in the real one: another may be asked already. */
    @Volatile
    private var stopped = false

    override fun extract(prompt: String, files: List<Attachment>, schema: JSONObject): JSONObject? = rule.next(prompt, files) { stopped }?.let(::JSONObject)

    override fun ask(turns: List<Turn>, onText: (String) -> Unit): String =
        rule.next(turns.last().text, turns.mapNotNull { it.attached }.flatMap { it.files }) { stopped }.orEmpty().also(onText)

    override fun stop() {
        stopped = true
    }

    /** One question: its words, and the files that went with it (they may be gone by now). */
    data class Asked(val prompt: String, val files: List<Attachment>)

    class Rule : ExternalResource() {
        val answers = mutableListOf<String>()
        val asked = mutableListOf<Asked>()

        /** Thrown instead of an answer, once. */
        var problem: Exception? = null

        /** Runs while the AI "thinks", on its own thread: to look at the busy screen, or to stop it. */
        var whileAsking: () -> Unit = {}

        override fun before() {
            Claude.available = true
            Claude.create = { FakeClaude(this) }
        }

        override fun after() {
            Claude.available = app.printjet.BuildConfig.ANTHROPIC_KEY.isNotEmpty()
            Claude.create = { Claude() }
        }

        internal fun next(prompt: String, files: List<Attachment>, stopped: () -> Boolean): String? {
            asked += Asked(prompt, files)
            whileAsking()
            if (stopped()) return null
            problem?.let {
                problem = null
                throw it
            }
            return if (answers.size > 1) answers.removeAt(0) else answers.single()
        }
    }
}
