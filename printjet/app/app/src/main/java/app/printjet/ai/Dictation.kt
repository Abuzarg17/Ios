package app.printjet.ai

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.inputmethod.InputMethodManager
import java.util.Locale

/** Speech into text by the phone's own speech service, usually Google's. On the main thread only. */
interface Dictation {
    /** [onText] gets everything heard so far, again and again; [onEnd] comes once, with a sentence for the user if it failed. */
    fun start(onText: (String) -> Unit, onEnd: (problem: String?) -> Unit)

    /** No more speech: the last words still come. */
    fun stop()

    /** The screen is left: nothing more comes. */
    fun close()

    companion object {
        /** Null on a phone without a speech service. Tests put a stand-in here. */
        internal var create: (Context) -> Dictation? = { c -> if (SpeechRecognizer.isRecognitionAvailable(c)) PhoneDictation(c.applicationContext) else null }
    }
}

private class PhoneDictation(private val context: Context) : Dictation {

    private var recognizer: SpeechRecognizer? = null

    override fun start(onText: (String) -> Unit, onEnd: (String?) -> Unit) {
        close()
        fun end(problem: String?) {
            // Some services report more than one end.
            if (recognizer == null) return
            close()
            onEnd(problem)
        }
        fun heard(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let(onText)
        val r = SpeechRecognizer.createSpeechRecognizer(context)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onPartialResults(partial: Bundle?) {
                if (recognizer === r) heard(partial)
            }
            override fun onResults(results: Bundle?) {
                if (recognizer !== r) return
                heard(results)
                end(null)
            }
            override fun onError(error: Int) {
                if (recognizer !== r) return
                end(
                    when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Nothing was heard. Tap the microphone and speak."
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER -> "The speech service can't be reached. Check the internet, or type your question."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "The speech service may not use the microphone. Allow it in the phone's settings, or type your question."
                        else -> "The speech service didn't work. Try again, or type your question."
                    }
                )
            }
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        r.startListening(speechIntent(context, context.getSystemService(InputMethodManager::class.java)?.currentInputMethodSubtype?.languageTag))
    }

    override fun stop() {
        recognizer?.stopListening()
    }

    override fun close() {
        recognizer?.let { it.cancel(); it.destroy() }
        recognizer = null
    }
}

/** How long one may pause; the service can still end sooner. */
private const val SILENCE = 30_000L

/** Listens in the language of the [keyboard], or in the phone's if it names none ("zz" is Android's word for that). */
internal fun speechIntent(context: Context, keyboard: String?): Intent {
    val language = keyboard?.takeIf { it.isNotEmpty() && !it.startsWith("zz") } ?: Locale.getDefault().toLanguageTag()
    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, SILENCE)
        .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, SILENCE)
        .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
    // Somebody may type in one language and speak the phone's.
    val both = arrayListOf(language, Locale.getDefault().toLanguageTag()).distinctBy { it.substringBefore('-') }
    if (Build.VERSION.SDK_INT >= 34 && both.size > 1) intent
        .putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true)
        .putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH, RecognizerIntent.LANGUAGE_SWITCH_BALANCED)
        .putStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES, ArrayList(both))
        .putStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES, ArrayList(both))
    return intent
}
