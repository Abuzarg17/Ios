package app.printjet.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.util.Log
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.Closeable
import java.io.File
import kotlinx.coroutines.delay

/** Plays a sound or a video. Times are milliseconds. */
interface DocPlayer : Closeable {
    val length: Int
    val at: Int
    val playing: Boolean

    /** Width by height; null for a sound. */
    val shape: Float?

    /** Why it stopped or didn't start, as a sentence; once, then null again. */
    fun problem(): String? = null
    fun play()
    fun pause()
    fun seek(to: Int)

    /** Where the pictures of a video go; null takes the place away. */
    fun show(on: Surface?)

    companion object {
        /** Opens a file, ready to play. Blocking. Replaced in tests: Android's player isn't there. */
        internal var open: (Context, File) -> DocPlayer = ::AndroidPlayer
    }
}

private class AndroidPlayer(context: Context, file: File) : DocPlayer {

    private val app = context.applicationContext
    private val audio = app.getSystemService(AudioManager::class.java)
    private val usage = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build()

    /** A call, or another app that plays: stop, and leave it to the user to go on. */
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(usage)
        .setOnAudioFocusChangeListener { if (it == AudioManager.AUDIOFOCUS_LOSS || it == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) pause() }.build()

    /** Headphones were pulled out. */
    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = pause()
    }

    private val player = MediaPlayer()
    private var closed = false
    private var broken = false
    private var said: String? = null

    init {
        try {
            player.setAudioAttributes(usage)
            player.setDataSource(file.path)
            player.prepare()
        } catch (e: Exception) {
            player.release()
            error("This file can't be played. It may be damaged.")
        }
        player.setOnErrorListener { _, what, extra ->
            Log.w("PrintJet", "playing failed: $what, $extra")
            broken = true
            said = BROKEN
            audio.abandonAudioFocusRequest(focus)
            true
        }
        ContextCompat.registerReceiver(app, unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override val length = player.duration.coerceAtLeast(0)
    override val shape = if (player.videoWidth > 0 && player.videoHeight > 0) player.videoWidth.toFloat() / player.videoHeight else null
    override val at get() = if (closed || broken) 0 else player.currentPosition
    override val playing get() = !closed && !broken && player.isPlaying

    override fun problem() = said.also { said = null }

    override fun play() {
        if (closed) return
        if (broken) said = BROKEN
        else if (audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) player.start()
        else said = "The phone doesn't let anything else be heard now, perhaps because of a call. Try again after it."
    }

    override fun pause() {
        if (playing) player.pause()
        audio.abandonAudioFocusRequest(focus)
    }

    override fun seek(to: Int) {
        if (!closed && !broken) player.seekTo(to.toLong(), MediaPlayer.SEEK_CLOSEST)
    }

    override fun show(on: Surface?) {
        if (!closed) player.setSurface(on)
    }

    override fun close() {
        if (closed) return
        pause()
        closed = true
        app.unregisterReceiver(unplugged)
        player.release()
    }

    private companion object {
        const val BROKEN = "This file can't be played to its end. It may be damaged, or of a kind this phone can't play."
    }
}

/** "3:07", "1:02:09". */
internal fun playTime(ms: Int): String {
    val s = ms / 1000
    return if (s < 3600) "%d:%02d".format(s / 60, s % 60) else "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
}

/** A sound or video with play, pause and its position. It stops when something [covered] it or the app is left. */
@Composable
internal fun DocPlayerView(player: DocPlayer, covered: Boolean, modifier: Modifier = Modifier, onProblem: (String) -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    var playing by remember(player) { mutableStateOf(player.playing) }
    var at by remember(player) { mutableIntStateOf(player.at) }
    var held by remember(player) { mutableFloatStateOf(-1f) }

    LaunchedEffect(covered) { if (covered) player.pause() }
    val life = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(life, player) {
        val leave = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP && context.findActivity()?.isChangingConfigurations != true) player.pause() }
        life.addObserver(leave)
        onDispose {
            life.removeObserver(leave)
            // Turning the phone changes nothing; the app PIN over it does.
            if (context.findActivity()?.isChangingConfigurations != true) player.pause()
        }
    }
    // It also stops by itself: at the end, for a call.
    LaunchedEffect(player) {
        while (true) {
            playing = player.playing
            at = player.at
            player.problem()?.let(onProblem)
            delay(200)
        }
    }
    DisposableEffect(playing, player) {
        val video = playing && player.shape != null
        if (video) view.keepScreenOn = true
        onDispose { if (video) view.keepScreenOn = false }
    }

    Column(modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth().background(if (player.shape != null) Color.Black else Color.Transparent), contentAlignment = Alignment.Center) {
            val shape = player.shape
            if (shape == null) IconBadge(Icons.Outlined.MusicNote, size = 112.dp)
            else AndroidView(
                factory = { c -> TextureView(c).apply { surfaceTextureListener = Showing(player) } },
                modifier = Modifier.aspectRatio(shape).semantics { contentDescription = "Video" }
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            FilledIconButton(
                onClick = {
                    if (player.playing) player.pause() else {
                        if (player.length > 0 && player.at >= player.length - 300) player.seek(0)
                        player.play()
                    }
                    playing = player.playing
                },
                modifier = Modifier.size(56.dp)
            ) { Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, contentDescription = if (playing) "Pause" else "Play") }
            Column(Modifier.weight(1f)) {
                val shown = if (held >= 0) held.toInt() else at
                Slider(
                    value = shown.toFloat().coerceIn(0f, player.length.toFloat()),
                    onValueChange = { held = it },
                    onValueChangeFinished = { player.seek(held.toInt()); at = held.toInt(); held = -1f },
                    valueRange = 0f..player.length.coerceAtLeast(1).toFloat(),
                    modifier = Modifier.semantics { contentDescription = "Position"; stateDescription = "${playTime(shown)} of ${playTime(player.length)}" }
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    for (t in listOf(shown, player.length)) Text(playTime(t), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** Gives the player the place for its pictures as soon as it is there. */
private class Showing(private val player: DocPlayer) : TextureView.SurfaceTextureListener {
    private var surface: Surface? = null
    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        surface = Surface(texture).also(player::show)
        // A paused video shows nothing until it moves.
        if (!player.playing) player.seek(player.at)
    }
    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        player.show(null)
        surface?.release()
        return true
    }
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
}
