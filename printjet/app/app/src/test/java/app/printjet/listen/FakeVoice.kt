package app.printjet.listen

import java.util.Locale
import org.junit.rules.ExternalResource

/** A voice for tests: it says nothing, and the test tells it how far it is. */
class FakeVoice private constructor(private val rule: Rule) : Voice {

    data class Said(val piece: Int, val text: String)

    /** What it still has to say; the first is being said once [Rule.begin] was called. */
    val waiting = ArrayDeque<Said>()
    lateinit var listener: Voice.Listener
    var closed = false
    var used: Pair<Locale, Float>? = null

    override val languages: List<Locale> get() = rule.languages

    override fun open(listener: Voice.Listener) {
        this.listener = listener
        if (rule.quick) listener.ready(rule.works)
    }

    override fun use(language: Locale, speed: Float): Problem? {
        used = language to speed
        return if (rule.gone) Problem.FAILED else if (languages.any { it.code == language.code }) null else Problem.NO_VOICE
    }

    override fun say(piece: Int, text: String, now: Boolean) {
        if (now) waiting.clear()
        waiting += Said(piece, text)
        rule.said += text
        if (now && rule.quick) listener.started(piece)
    }

    override fun hush() = waiting.clear()

    override fun close() {
        closed = true
    }

    /** `@get:Rule val voice = FakeVoice.Rule()` */
    class Rule : ExternalResource() {
        val made = mutableListOf<FakeVoice>()
        val said = mutableListOf<String>()
        var languages = listOf(Locale("en", "GB"), Locale("en", "US"), Locale("de", "DE"), Locale("hi", "IN"))
        var works = true

        /** The phone's speech service has died. */
        var gone = false

        /** It is ready, and begins to speak, at once. */
        var quick = true

        val last: FakeVoice get() = made.last()

        override fun before() {
            ListenModel.reset()
            Player.newVoice = { FakeVoice(this).also { made += it } }
        }

        override fun after() {
            ListenModel.reset()
            Player.newVoice = ::PhoneVoice
        }

        fun word(at: Int) = last.listener.word(last.waiting.first().piece, at)

        /** The sentence is over, and the next begins. */
        fun next() {
            val v = last
            v.listener.finished(v.waiting.removeFirst().piece)
            v.waiting.firstOrNull()?.let { v.listener.started(it.piece) }
        }
    }
}
