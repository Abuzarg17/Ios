package app.printjet.listen

import android.content.Context
import android.media.AudioAttributes
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale
import kotlin.concurrent.thread

/** Something that speaks. Used, and answers, on the main thread. */
interface Voice {

    interface Listener {
        /** It can be used now, or not at all if it doesn't [works]. */
        fun ready(works: Boolean)
        fun started(piece: Int)

        /** The word beginning at [at] in the piece is spoken; not every voice says so. */
        fun word(piece: Int, at: Int)
        fun finished(piece: Int)

        /** It broke off, for whatever reason but ours. */
        fun failed(piece: Int)
    }

    /** Once, before anything else. */
    fun open(listener: Listener)

    /** The languages it speaks on this phone without the internet; empty until it is ready. */
    val languages: List<Locale>

    /** Null if it can speak [language] now: NO_VOICE if it has none for it, FAILED if it doesn't answer any more. */
    fun use(language: Locale, speed: Float): Problem?

    /** Speaks [text] after what it was given before, or [now], instead of it. */
    fun say(piece: Int, text: String, now: Boolean)

    fun hush()
    fun close()
}

/** "eng" for en, en-GB and eng-GBR: phones write their voices' languages in different ways. */
internal val Locale.code: String get() = runCatching { isO3Language }.getOrDefault(language)

/**
 * The phone's own text to speech, with the voices that are on the phone: those that send the
 * text to a server are left out.
 */
class PhoneVoice(private val context: Context) : Voice {

    private val main = Handler(Looper.getMainLooper())
    private var speech: TextToSpeech? = null
    private var voices: List<android.speech.tts.Voice> = emptyList()
    private var listener: Voice.Listener? = null
    private var closed = false

    /** The name of the voice chosen in the phone's settings. */
    private var usual: String? = null
    private var used: android.speech.tts.Voice? = null

    override val languages: List<Locale> get() = voices.map { it.locale }.distinctBy { it.code to it.country }

    override fun open(listener: Voice.Listener) {
        this.listener = listener
        speech = TextToSpeech(context.applicationContext) { status -> main.post { opened(status, listener) } }
    }

    private fun opened(status: Int, listener: Voice.Listener) {
        val tts = speech ?: return
        if (status != TextToSpeech.SUCCESS) return listener.ready(false)
        tts.setAudioAttributes(speechSound)
        fun tell(id: String?, what: Voice.Listener.(Int) -> Unit) {
            val piece = id?.toIntOrNull() ?: return
            main.post { if (!closed) listener.what(piece) }
        }
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = tell(id) { started(it) }
            override fun onDone(id: String?) = tell(id) { finished(it) }
            override fun onRangeStart(id: String?, start: Int, end: Int, frame: Int) = tell(id) { word(it, start) }
            override fun onError(id: String?, code: Int) = tell(id) { failed(it) }

            // When we stop it, the reader has forgotten the piece by then: this is a screen reader, or the phone.
            override fun onStop(id: String?, interrupted: Boolean) = tell(id) { failed(it) }

            @Deprecated("Android calls the other one")
            override fun onError(id: String?) = tell(id) { failed(it) }
        })
        // Some engines have hundreds of voices, and take their time to list them; for the usual one they do it again.
        thread {
            val name = runCatching { tts.defaultVoice?.name }.getOrNull()
            val found = runCatching { tts.voices.orEmpty().filterNotNull() }.getOrDefault(emptyList())
                .filter { !it.isNetworkConnectionRequired && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty() }
            main.post {
                if (closed) return@post
                voices = found
                usual = name
                listener.ready(true)
            }
        }
    }

    override fun use(language: Locale, speed: Float): Problem? {
        val tts = speech ?: return Problem.FAILED
        val fitting = voices.filter { it.locale.code == language.code }
        if (fitting.isEmpty()) return Problem.NO_VOICE
        val country = language.country.ifEmpty { Locale.getDefault().takeIf { it.code == language.code }?.country.orEmpty() }
        val there = fitting.filter { it.locale.country == country || runCatching { it.locale.isO3Country == Locale("", country).isO3Country }.getOrDefault(false) }
        // The one chosen in the phone's settings, if it is on the phone.
        val voice = there.firstOrNull { it.name == usual } ?: there.maxByOrNull { it.quality }
            ?: fitting.firstOrNull { it.name == usual } ?: fitting.maxBy { it.quality }
        tts.setSpeechRate(speed)
        if (voice != used && tts.setVoice(voice) != TextToSpeech.SUCCESS) return Problem.FAILED
        used = voice
        return null
    }

    override fun say(piece: Int, text: String, now: Boolean) {
        val taken = speech?.speak(text, if (now) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, piece.toString())
        // The phone's speech service has stopped.
        if (taken != TextToSpeech.SUCCESS) main.post { if (!closed) listener?.failed(piece) }
    }

    override fun hush() {
        speech?.stop()
    }

    override fun close() {
        closed = true
        val tts = speech
        speech = null
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }.onFailure { Log.w("PrintJet", "voice not closed", it) }
    }
}

internal val speechSound: AudioAttributes =
    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
