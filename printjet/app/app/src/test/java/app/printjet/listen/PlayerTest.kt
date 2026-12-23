package app.printjet.listen

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ContextWrapper
import android.content.Intent
import android.media.AudioManager
import android.os.Looper
import android.speech.tts.TextToSpeech
import androidx.test.core.app.ApplicationProvider
import java.time.Duration
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager
import org.robolectric.shadows.ShadowTextToSpeech

/** Reading on, sentence by sentence, with and without a screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayerTest {

    @get:Rule
    val voice = FakeVoice.Rule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val player get() = Player.of(app)
    private val now get() = player.now.value!!
    private val script = Script.of(listOf("The first sentence is here. The second one follows.\n\nA third."), Locale.UK)
    private val audio get() = shadowOf(app.getSystemService(AudioManager::class.java))

    private fun play() {
        player.load("Contract", script, Locale.ENGLISH)
        player.play()
    }

    private fun service(): ServiceController<ListenService> {
        val intent = shadowOf(app).nextStartedService
        assertEquals(ListenService::class.java.name, intent.component?.className)
        return Robolectric.buildService(ListenService::class.java, intent).create().startCommand(0, 1)
    }

    private fun ServiceController<ListenService>.tap(action: String) = withIntent(Intent(app, ListenService::class.java).setAction(action)).startCommand(0, 2)

    private fun shown(): Notification? = shadowOf(app.getSystemService(NotificationManager::class.java)).getNotification(ListenService.ID)

    @Test
    fun readsOneSentenceAfterTheOtherToTheEnd() {
        play()
        assertEquals(Status.PLAYING, now.status)
        assertEquals("the next one waits already", listOf("The first sentence is here.", "The second one follows."), voice.last.waiting.map { it.text })
        voice.word(4)
        assertEquals(4, now.place)
        voice.next()
        assertEquals(28, now.place)
        voice.next()
        voice.next()
        assertEquals(listOf("The first sentence is here.", "The second one follows.", "A third."), voice.said)
        assertEquals(Status.ENDED, now.status)
        assertEquals(now.total, now.elapsed, 0f)
        // Play again: from the beginning.
        player.play()
        assertEquals(0, now.place)
        assertEquals(Status.PLAYING, now.status)
    }

    @Test
    fun waitsUntilTheVoiceIsReady() {
        voice.quick = false
        play()
        assertEquals(Status.PREPARING, now.status)
        assertEquals(emptyList<String>(), voice.said)
        voice.last.listener.ready(true)
        assertEquals(Status.PREPARING, now.status)
        voice.last.listener.started(voice.last.waiting.first().piece)
        assertEquals(Status.PLAYING, now.status)
        assertEquals(4, now.languages.size)
    }

    /** The rest of the text can be there before a slow voice is. */
    @Test
    fun moreTextWaitsForTheVoiceToo() {
        voice.quick = false
        play()
        player.extend(Script.of(listOf(script.text, "Another page."), Locale.UK))
        assertEquals("nothing is said to a voice that isn't there yet", emptyList<String>(), voice.said)
        assertEquals(Status.PREPARING, now.status)
        assertNull(now.problem)
        voice.last.listener.ready(true)
        repeat(4) {
            voice.last.listener.started(voice.last.waiting.first().piece)
            voice.last.listener.finished(voice.last.waiting.removeFirst().piece)
        }
        assertEquals("Another page.", voice.said.last())
        assertEquals(Status.ENDED, now.status)
    }

    @Test
    fun aVoiceThatNeverComesIsNoticedAlsoAfterAPause() {
        voice.quick = false
        play()
        player.pause()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(90))
        assertNull("nobody waits for it", now.problem)
        player.play()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(90))
        assertEquals(Problem.FAILED, now.problem)
        assertEquals(Status.PAUSED, now.status)
        assertFalse("the phone may sleep", ShadowPowerManager.getLatestWakeLock().isHeld)
    }

    @Test
    fun goesOnAtTheWordWhereItWasPaused() {
        play()
        voice.word(10)
        player.pause()
        assertEquals(Status.PAUSED, now.status)
        assertTrue(voice.last.waiting.isEmpty())
        player.play()
        assertEquals("sentence is here.", voice.last.waiting.first().text)
        assertEquals(10, now.place)
        voice.word(9)
        assertEquals(19, now.place)
    }

    @Test
    fun aVoiceThatDoesntSayWhereItIsIsFollowedByTheClock() {
        play()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertEquals(1f, now.elapsed, 0.2f)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(60))
        assertEquals("not beyond the sentence", 26, now.place)
        voice.next()
        assertEquals(28, now.place)
    }

    @Test
    fun theSliderAndTheButtonsMoveThePlace() {
        play()
        player.seek(script.text.indexOf("second") + 2)
        assertEquals("second one follows.", voice.last.waiting.first().text)
        player.pause()
        player.seek(5)
        assertEquals(Status.PAUSED, now.status)
        assertEquals(4, now.place)
        player.skip(-10)
        assertEquals(0, now.place)
        player.skip(10)
        assertEquals("past the end", Status.ENDED, now.status)
        player.seekTo(0.5f)
        assertEquals("after the end it reads on from there", Status.PLAYING, now.status)
        assertEquals(4, now.place)
    }

    @Test
    fun tenSecondsAreTenSecondsAtEverySpeed() {
        val long = Script.of(listOf(List(500) { "house" }.joinToString(" ")), Locale.UK)
        for (speed in Player.SPEEDS) {
            player.load("Long", long, Locale.ENGLISH)
            player.speed(speed)
            player.skip(10)
            assertEquals(10f, now.elapsed, 0.8f)
            assertEquals(long.seconds / speed, now.total, 0.01f)
        }
    }

    @Test
    fun speedAndLanguageChangeWhileItReads() {
        play()
        voice.word(10)
        player.speed(1.5f)
        assertEquals(Locale.ENGLISH to 1.5f, voice.last.used)
        assertEquals("sentence is here.", voice.last.waiting.first().text)
        player.language(Locale.GERMAN)
        assertEquals(Locale.GERMAN to 1.5f, voice.last.used)
        player.load("Other", script, Locale.ENGLISH)
        assertEquals("the speed is remembered", 1.5f, now.speed)
    }

    @Test
    fun problemsAreToldAndPlayTriesAgain() {
        voice.works = false
        play()
        assertEquals(Problem.NO_SPEECH, now.problem)
        assertEquals(Status.PAUSED, now.status)
        voice.works = true
        voice.languages = listOf(Locale.GERMANY)
        player.play()
        assertEquals("a new voice was asked", 2, voice.made.size)
        assertEquals(Problem.NO_VOICE, now.problem)
        voice.languages = listOf(Locale.US)
        player.play()
        assertEquals(Status.PLAYING, now.status)
        assertNull(now.problem)
        // The speech service has died: that isn't a missing voice.
        voice.gone = true
        player.pause()
        player.play()
        assertEquals(Problem.FAILED, now.problem)
        voice.gone = false
        player.play()
        voice.last.listener.failed(voice.last.waiting.first().piece)
        assertEquals(Problem.FAILED, now.problem)
        assertTrue(voice.last.closed)
    }

    @Test
    fun aCallPausesItAndItGoesOnAfterwards() {
        play()
        val listener = audio.lastAudioFocusRequest.audioFocusRequest.run { audio.lastAudioFocusRequest.listener }
        fun focus(change: Int) = listener.onAudioFocusChange(change)
        focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(Status.PAUSED, now.status)
        focus(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(Status.PLAYING, now.status)
        focus(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(Status.PAUSED, now.status)
        focus(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals("another app plays for good: only the user starts it again", Status.PAUSED, now.status)
        // Paused by the user: a call that ends starts nothing.
        player.play()
        player.pause()
        focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        focus(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(Status.PAUSED, now.status)

        audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        player.play()
        assertEquals(Problem.SOUND_IN_USE, now.problem)
    }

    @Test
    fun headphonesPulledOutPauseIt() {
        play()
        assertTrue(ShadowPowerManager.getLatestWakeLock().isHeld)
        app.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(Status.PAUSED, now.status)
        assertFalse("the phone may sleep", ShadowPowerManager.getLatestWakeLock().isHeld)
    }

    /** A document must not be read out through the loudspeaker after a call. */
    @Test
    fun headphonesPulledOutDuringACallKeepItSilent() {
        play()
        val listener = audio.lastAudioFocusRequest.listener
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        app.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        shadowOf(Looper.getMainLooper()).idle()
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(Status.PAUSED, now.status)
        player.play()
        assertEquals(Status.PLAYING, now.status)
    }

    @Test
    fun aVoiceThatFallsSilentIsNoticed() {
        play()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(90))
        assertEquals(Problem.FAILED, now.problem)
        assertEquals(Status.PAUSED, now.status)
        assertFalse("the phone may sleep", ShadowPowerManager.getLatestWakeLock().isHeld)
        // One that goes on, slowly, isn't stopped.
        player.play()
        repeat(2) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(50))
            voice.next()
        }
        assertNull(now.problem)
        // Nor is one that is paused.
        player.pause()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(200))
        assertNull(now.problem)
    }

    /** Another app, or the phone, can stop what every app says. */
    @Test
    fun whenThePhoneStopsItsVoiceTheReaderIsTold() {
        ShadowTextToSpeech.addLanguageAvailability(Locale.UK)
        ShadowTextToSpeech.addVoice(android.speech.tts.Voice("one", Locale.UK, 400, 200, false, emptySet()))
        val heard = mutableListOf<String>()
        val voice = PhoneVoice(app)
        voice.open(object : Voice.Listener {
            override fun ready(works: Boolean) { heard += "ready $works" }
            override fun started(piece: Int) { heard += "started $piece" }
            override fun word(piece: Int, at: Int) = Unit
            override fun finished(piece: Int) { heard += "finished $piece" }
            override fun failed(piece: Int) { heard += "failed $piece" }
        })
        val tts = ShadowTextToSpeech.getLastTextToSpeechInstance()
        shadowOf(tts).onInitListener.onInit(TextToSpeech.SUCCESS)
        val end = System.currentTimeMillis() + 5000
        while ("ready true" !in heard && System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertEquals(listOf("ready true"), heard)
        assertEquals(Problem.NO_VOICE, voice.use(Locale.FRENCH, 1f))
        assertNull(voice.use(Locale.UK, 1f))
        shadowOf(tts).utteranceProgressListener.onStop("7", true)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("failed 7", heard.last())
        voice.close()
        assertEquals(Problem.FAILED, voice.use(Locale.UK, 1f))
    }

    /** The service is there before there is anything to read, while PrintJet is still on the screen. */
    @Test
    fun itGetsReadyInTheNotification() {
        var stopped = 0
        player.prepare { stopped++; player.prepared() }
        val service = service()
        assertEquals("Getting ready", shown()!!.extras.getString(Notification.EXTRA_TEXT))
        assertEquals("PrintJet", shown()!!.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(listOf("Close"), shown()!!.actions.map { it.title.toString() })
        play()
        player.prepared()
        assertEquals(Status.PLAYING, now.status)
        assertNull("the same service", shadowOf(app).nextStartedService)
        assertEquals("Contract", shown()!!.extras.getString(Notification.EXTRA_TITLE))
        assertFalse(shadowOf(service.get()).isStoppedBySelf)
        player.close()
        service.destroy()

        // Nothing came of it.
        player.prepare { stopped++; player.prepared() }
        val second = service()
        player.prepared()
        assertTrue(shadowOf(second.get()).isStoppedBySelf)
        second.destroy()

        player.prepare { stopped++; player.prepared() }
        val third = service()
        third.tap(ListenService.CLOSE)
        assertEquals(1, stopped)
        assertTrue(shadowOf(third.get()).isStoppedBySelf)
        third.destroy()
    }

    @Test
    fun outOfSightAndRefusedItSaysSo() {
        val refusing = Player(object : ContextWrapper(app) {
            override fun startForegroundService(service: Intent) = throw IllegalStateException("not allowed from the background")
        })
        refusing.load("Contract", script, Locale.ENGLISH)
        refusing.play()
        assertEquals(Problem.OUT_OF_SIGHT, refusing.now.value!!.problem)
        assertEquals(Status.PAUSED, refusing.now.value!!.status)
    }

    @Test
    fun theNotificationShowsItAndHasItsButtons() {
        play()
        val service = service()
        val n = shown()!!
        assertEquals("Contract", n.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(listOf("Back 10 seconds", "Pause", "Forward 10 seconds", "Close"), n.actions.map { it.title.toString() })
        assertEquals(listOf(1, 3), n.extras.getIntArray(Notification.EXTRA_COMPACT_ACTIONS)!!.toList())
        assertEquals(NotificationManager.IMPORTANCE_LOW, app.getSystemService(NotificationManager::class.java).getNotificationChannel(ListenService.CHANNEL).importance)
        assertTrue("can't be wiped away", n.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertNotNull("opens PrintJet", n.contentIntent)

        service.tap(ListenService.PAUSE)
        assertEquals(Status.PAUSED, now.status)
        assertEquals("Play", shown()!!.actions[1].title.toString())
        service.tap(ListenService.PLAY)
        assertEquals(Status.PLAYING, now.status)
        voice.next()
        assertEquals("the bar moves on", 28, shown()!!.extras.getInt(Notification.EXTRA_PROGRESS))
        service.tap(ListenService.BACK)
        assertEquals(0, now.place)
        service.tap(ListenService.CLOSE)
        assertEquals(Status.PAUSED, now.status)
        assertTrue(shadowOf(service.get()).isStoppedBySelf)
        assertTrue(voice.last.closed)
        // The reader is still open: Play starts the service again, at the same time as the old one goes.
        player.play()
        service.destroy()
        assertEquals(Status.PLAYING, now.status)
        service().destroy()
        assertEquals("ended by Android", Status.PAUSED, now.status)
    }

    @Test
    fun itEndsWithTheReaderAndWhenSwipedAway() {
        play()
        val first = service()
        player.close()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(shadowOf(first.get()).isStoppedBySelf)
        assertNull(player.now.value)
        first.destroy()

        play()
        val second = service()
        second.get().onTaskRemoved(null)
        assertNull("nothing of the document is left", player.now.value)
        assertTrue(shadowOf(second.get()).isStoppedBySelf)
        second.destroy()
    }

    @Test
    fun moreTextGoesOnWhereItIs() {
        play()
        voice.word(10)
        val more = Script.of(listOf(script.text, "Another page."), Locale.UK)
        player.extend(more)
        assertEquals("sentence is here.", voice.last.waiting.first().text)
        repeat(4) { voice.next() }
        assertEquals("Another page.", voice.said.last())
        player.extend(Script.of(listOf(script.text, "Another page.", "And one more."), Locale.UK))
        assertEquals("it was at the end, and goes on with the new page", "And one more.", voice.last.waiting.first().text)
        assertEquals(Status.PLAYING, now.status)
    }
}
