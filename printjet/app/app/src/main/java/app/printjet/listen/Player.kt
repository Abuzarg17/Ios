package app.printjet.listen

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.core.content.ContextCompat
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class Status { PREPARING, PLAYING, PAUSED, ENDED }

/** Why nothing is spoken. */
enum class Problem { NO_SPEECH, NO_VOICE, FAILED, SOUND_IN_USE, OUT_OF_SIGHT }

/** What is being read aloud, and where it is. */
data class Playing(
    val title: String,
    val script: Script,
    val language: Locale,
    val speed: Float,
    /** The character in the script that is spoken now. */
    val place: Int = 0,
    val status: Status = Status.PAUSED,
    val problem: Problem? = null,
    /** What the phone has voices for, once it was asked. */
    val languages: List<Locale> = emptyList(),
    /** Counts the times the place was changed by hand. */
    val jumps: Int = 0
) {
    val isOn: Boolean get() = status == Status.PLAYING || status == Status.PREPARING

    /** Estimated, at the chosen speed. */
    val elapsed: Float get() = script.secondsAt(place) / speed
    val total: Float get() = script.seconds / speed
}

/**
 * Reads a [Script] aloud, sentence by sentence, and knows where it is. There is one in the
 * process, so it goes on without a screen while [ListenService] runs. Main thread only.
 */
class Player internal constructor(private val context: Context) : Voice.Listener {

    /** A sentence, or the rest of one, that the voice was given. */
    private class Piece(val id: Int, val start: Int, val end: Int)

    private val _now = MutableStateFlow<Playing?>(null)
    val now: StateFlow<Playing?> = _now

    private val _preparing = MutableStateFlow<(() -> Unit)?>(null)

    /** While a text to read is being got: stops that. */
    val preparing: StateFlow<(() -> Unit)?> = _preparing

    private val prefs = context.getSharedPreferences("printjet-listen", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private val sound = Sound(context, pause = ::interrupted, goOn = ::play)

    private var voice: Voice? = null
    private var ready = false
    private var count = 0

    /** What is spoken, and what comes after it: without the next one waiting there would be gaps. */
    private val given = ArrayDeque<Piece>()

    /** This voice says which word it is at: no need to guess. */
    private var tellsWords = false

    private fun change(by: (Playing) -> Playing) {
        _now.value = _now.value?.let(by)
    }

    /**
     * Something to read is coming. The service starts now, while PrintJet is on the screen: once it
     * is out of sight Android wouldn't let it. Until [prepared]; the notification's Close calls [stop].
     */
    fun prepare(stop: () -> Unit) {
        _preparing.value = stop
        ListenService.start(context)
    }

    fun prepared() {
        _preparing.value = null
    }

    /** Ready to read [script] from [place] on; [play] starts it. */
    fun load(title: String, script: Script, language: Locale, place: Int = 0) {
        silence()
        _now.value = Playing(title, script, language, prefs.getFloat("speed", 1f), place.coerceIn(0, script.text.length), languages = voice?.languages.orEmpty())
    }

    /** The same document with more of its text. */
    fun extend(script: Script) {
        val p = _now.value ?: return
        val ended = p.status == Status.ENDED
        change { it.copy(script = script, place = if (ended) minOf(it.place, script.text.length) else script.wordAt(it.place), status = if (ended) Status.PAUSED else it.status) }
        // A voice that is still starting reads the new text by itself.
        if (p.isOn && ready) speak() else if (ended) play()
    }

    fun play() {
        val p = _now.value ?: return
        if (p.isOn || p.script.sentences.isEmpty()) return
        // Without the service Android would stop it as soon as PrintJet is out of sight.
        if (!ListenService.start(context)) return change { it.copy(problem = Problem.OUT_OF_SIGHT) }
        if (!sound.take()) return change { it.copy(problem = Problem.SOUND_IN_USE) }
        change { it.copy(status = Status.PREPARING, problem = null, place = if (it.status == Status.ENDED) 0 else it.place) }
        if (voice == null) {
            ready = false
            val new = newVoice(context)
            voice = new
            expect(0f)
            new.open(this)
        } else if (ready) speak() else expect(0f)
    }

    fun pause() = pause(keepSound = false)

    private fun pause(keepSound: Boolean) {
        if (_now.value?.isOn != true) return
        silence(keepSound)
        change { it.copy(status = Status.PAUSED) }
    }

    /** By a call or another app; [again] if it will be over soon. */
    private fun interrupted(again: Boolean) = pause(keepSound = again)

    /** Goes on at [place]; stays paused if it was. After the end it reads on from there. */
    fun seek(place: Int) {
        val p = _now.value ?: return
        val at = p.script.wordAt(place)
        val ended = p.status == Status.ENDED
        change { it.copy(place = at, jumps = it.jumps + 1, status = if (ended) Status.PAUSED else it.status) }
        when {
            at >= p.script.text.length -> end()
            ended -> play()
            p.isOn && ready -> speak()
        }
    }

    fun seekTo(seconds: Float) = _now.value?.let { seek(it.script.placeAt(seconds * it.speed)) } ?: Unit

    fun skip(seconds: Int) = _now.value?.let { seekTo((it.elapsed + seconds).coerceAtLeast(0f)) } ?: Unit

    fun speed(speed: Float) {
        prefs.edit().putFloat("speed", speed).apply()
        change { it.copy(speed = speed, jumps = it.jumps + 1) }
        if (_now.value?.isOn == true && ready) speak()
    }

    fun language(language: Locale) {
        change { it.copy(language = language, problem = null) }
        if (_now.value?.isOn == true && ready) speak()
    }

    fun dismissProblem() = change { it.copy(problem = null) }

    /** From the notification: silent, but the reader, if it is open, can go on. */
    fun stop() {
        pause()
        closeVoice()
        sound.leave()
    }

    /** The reader was left. */
    fun close() {
        silence()
        closeVoice()
        _now.value = null
    }

    private fun closeVoice() {
        voice?.close()
        voice = null
        ready = false
    }

    private fun silence(keepSound: Boolean = false) {
        if (given.isNotEmpty()) voice?.hush()
        given.clear()
        main.removeCallbacks(tick)
        main.removeCallbacks(late)
        if (keepSound) sound.rest() else sound.leave()
    }

    private fun end() {
        silence()
        change { it.copy(status = Status.ENDED, place = it.script.text.length) }
    }

    private fun fail(problem: Problem) {
        silence()
        // A new one next time: the user may have added a voice, or the speech service has died.
        closeVoice()
        change { it.copy(status = Status.PAUSED, problem = problem) }
    }

    /** Reads on from the place where it is, whatever is being said now. */
    private fun speak() {
        val p = _now.value ?: return
        val v = voice ?: return
        v.use(p.language, p.speed)?.let { return fail(it) }
        given.clear()
        if (give(p, p.place, now = true)) expect() else end()
    }

    /** What is given next should be heard, or be over, in good time: a speech service that died says nothing. */
    private fun expect(seconds: Float? = null) {
        val p = _now.value ?: return
        val long = seconds ?: given.firstOrNull()?.let { (p.script.secondsAt(it.end) - p.script.secondsAt(it.start)) / p.speed } ?: 0f
        main.removeCallbacks(late)
        main.postDelayed(late, PATIENCE + (long * 4000).toLong())
    }

    private val late = Runnable { fail(Problem.FAILED) }

    private fun give(p: Playing, from: Int, now: Boolean): Boolean {
        val s = p.script.sentences[p.script.sentenceAt(from)]
        if (from >= s.end) return false
        val piece = Piece(++count, maxOf(from, s.start), s.end)
        given += piece
        voice?.say(piece.id, p.script.text.substring(piece.start, piece.end), now)
        return true
    }

    override fun ready(works: Boolean) {
        if (!works) return fail(Problem.NO_SPEECH)
        ready = true
        change { it.copy(languages = voice?.languages.orEmpty()) }
        if (_now.value?.status == Status.PREPARING) speak()
    }

    override fun started(piece: Int) {
        val now = given.firstOrNull { it.id == piece } ?: return
        while (given.first() !== now) given.removeFirst()
        change { it.copy(status = Status.PLAYING, place = now.start) }
        tellsWords = false
        main.removeCallbacks(tick)
        main.postDelayed(tick, TICK)
        expect()
        if (given.size == 1) _now.value?.let { give(it, now.end, now = false) }
    }

    override fun word(piece: Int, at: Int) {
        val now = given.firstOrNull()?.takeIf { it.id == piece } ?: return
        tellsWords = true
        expect()
        change { it.copy(place = (now.start + at).coerceIn(now.start, now.end - 1)) }
    }

    override fun finished(piece: Int) {
        if (given.firstOrNull()?.id != piece) return
        given.removeFirst()
        if (given.isEmpty()) end() else expect()
    }

    override fun failed(piece: Int) {
        if (given.any { it.id == piece }) fail(Problem.FAILED)
    }

    /** Moves on by the clock within a sentence, for voices that don't say where they are. */
    private val tick = object : Runnable {
        override fun run() {
            val now = given.firstOrNull() ?: return
            if (tellsWords) return
            change { it.copy(place = it.script.placeAt(it.script.secondsAt(it.place) + TICK / 1000f * it.speed).coerceIn(now.start, now.end - 1)) }
            main.postDelayed(this, TICK)
        }
    }

    companion object {
        val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
        private const val TICK = 500L

        /** Milliseconds; some voices load for a long time before the first word. */
        private const val PATIENCE = 60_000L

        /** Replaced in tests. */
        internal var newVoice: (Context) -> Voice = ::PhoneVoice

        private var one: Player? = null

        fun of(context: Context): Player = one ?: Player(context.applicationContext).also { one = it }

        /** For tests: each has an application of its own. */
        internal fun reset() {
            one?.close()
            one = null
        }
    }
}

/**
 * The phone's loudspeaker or headphones, shared with other apps: a call or other sound pauses the
 * reading ([pause], true if it is only for a while, and then [goOn]), and so do headphones pulled
 * out: then it doesn't go on by itself, also not after a call. The phone stays awake while it is taken.
 */
private class Sound(private val context: Context, private val pause: (Boolean) -> Unit, private val goOn: () -> Unit) {

    private val audio = context.getSystemService(AudioManager::class.java)
    private val awake = context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PrintJet:listen").apply { setReferenceCounted(false) }
    private var listening = false
    private var resting = false

    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(speechSound)
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener({ change ->
            when (change) {
                AudioManager.AUDIOFOCUS_GAIN -> if (resting) goOn()
                AudioManager.AUDIOFOCUS_LOSS -> {
                    pause(false)
                    leave()
                }
                else -> pause(true)
            }
        }, Handler(Looper.getMainLooper()))
        .build()

    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = if (resting) leave() else pause(false)
    }

    /** False if a call or something else that can't be interrupted has it. */
    fun take(): Boolean {
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        resting = false
        awake.acquire(LONGEST)
        if (!listening) ContextCompat.registerReceiver(context, unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
        listening = true
        return true
    }

    /** Silent, but to go on when the other sound is over. */
    fun rest() {
        sleep()
        resting = true
    }

    fun leave() {
        sleep()
        if (listening) context.unregisterReceiver(unplugged)
        listening = false
        resting = false
        audio.abandonAudioFocusRequest(focus)
    }

    private fun sleep() {
        if (awake.isHeld) awake.release()
    }

    private companion object {
        /** In case nothing ever says that it is over. */
        const val LONGEST = 12 * 60 * 60 * 1000L
    }
}
