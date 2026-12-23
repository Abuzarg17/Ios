package app.printjet.listen

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.printjet.JobNotifications
import app.printjet.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch

/**
 * Lets the [Player] read on with PrintJet out of sight or the screen off, and shows it to the
 * phone: the notification, the lock screen, headphone buttons. Notifications of media sessions
 * need no permission. It is there from the moment a text is being got ([Player.preparing]), and
 * ends when the reader is closed, nothing came of it, or PrintJet is swiped away.
 */
class ListenService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var session: MediaSession
    private val player get() = Player.of(this)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Read aloud", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Play, pause and close while a document is read"
                setShowBadge(false)
            }
        )
        session = MediaSession(this, "PrintJet read aloud").apply {
            setSessionActivity(JobNotifications.openApp(this@ListenService))
            setPlaybackToLocal(speechSound)
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = player.play()
                override fun onPause() = player.pause()
                override fun onStop() = end()
                override fun onSeekTo(ms: Long) = player.seekTo(ms / 1000f)
                override fun onRewind() = player.skip(-STEP)
                override fun onFastForward() = player.skip(STEP)
                override fun onCustomAction(action: String, extras: Bundle?) = run(action)
            })
            isActive = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android wants the notification within seconds, whatever this is about.
        tell(player.now.value)
        ServiceCompat.startForeground(this, ID, notification(player.now.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        val action = intent?.action
        if (action == null) {
            if (!running) follow()
            running = true
        } else run(action)
        if (player.now.value == null && player.preparing.value == null) leave()
        return START_NOT_STICKY
    }

    private fun run(action: String) {
        when (action) {
            BACK -> player.skip(-STEP)
            PLAY -> player.play()
            PAUSE -> player.pause()
            FORWARD -> player.skip(STEP)
            CLOSE -> end()
        }
    }

    private fun end() {
        player.preparing.value?.invoke()
        player.stop()
        leave()
    }

    /** The next Play starts a new one, even if this one isn't gone yet. */
    private fun leave() {
        running = false
        stopSelf()
    }

    /** The place moves with every word; the phone counts on by itself between the sentences. */
    private fun follow() {
        scope.launch {
            val shown = player.now.distinctUntilChangedBy { p -> p?.let { listOf(it.title, it.status, it.jumps, it.script, it.script.sentenceAt(it.place)) } }
            combine(shown, player.preparing, ::Pair).collect { (p, preparing) ->
                if (p == null && preparing == null) leave()
                else {
                    tell(p)
                    getSystemService(NotificationManager::class.java).notify(ID, notification(p))
                }
            }
        }
    }

    private fun tell(p: Playing?) {
        if (p == null) {
            session.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "PrintJet").putString(MediaMetadata.METADATA_KEY_ARTIST, READY).build())
            session.setPlaybackState(
                PlaybackState.Builder().setActions(PlaybackState.ACTION_STOP).setState(PlaybackState.STATE_BUFFERING, 0, 0f)
                    .addCustomAction(PlaybackState.CustomAction.Builder(close.action, close.title, close.icon).build()).build()
            )
            return
        }
        session.setMetadata(
            MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, p.title).putString(MediaMetadata.METADATA_KEY_ARTIST, "PrintJet")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, (p.total * 1000).toLong()).build()
        )
        val state = when (p.status) {
            Status.PREPARING -> PlaybackState.STATE_BUFFERING
            Status.PLAYING -> PlaybackState.STATE_PLAYING
            Status.PAUSED, Status.ENDED -> PlaybackState.STATE_PAUSED
        }
        // Android 13 and later draws its own buttons from these: play or pause, then the custom ones.
        fun custom(b: Button) = PlaybackState.CustomAction.Builder(b.action, b.title, b.icon).build()
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP or
                        PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_REWIND or PlaybackState.ACTION_FAST_FORWARD
                )
                .addCustomAction(custom(back)).addCustomAction(custom(forward)).addCustomAction(custom(close))
                .setState(state, (p.elapsed * 1000).toLong(), if (p.status == Status.PLAYING) 1f else 0f)
                .build()
        )
    }

    private class Button(val action: String, val title: String, val icon: Int)

    private val back = Button(BACK, "Back 10 seconds", R.drawable.ic_listen_back)
    private val forward = Button(FORWARD, "Forward 10 seconds", R.drawable.ic_listen_forward)
    private val close = Button(CLOSE, "Close", R.drawable.ic_listen_close)

    private fun notification(p: Playing?): Notification {
        val middle = if (p?.isOn == true) Button(PAUSE, "Pause", R.drawable.ic_listen_pause) else Button(PLAY, "Play", R.drawable.ic_listen_play)
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_listen)
            .setContentTitle(p?.title ?: "PrintJet")
            .setContentText(if (p == null) READY else "Read aloud")
            .setContentIntent(JobNotifications.openApp(this))
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
        if (p != null) b.setProgress(p.script.text.length, p.place, false) else b.setProgress(0, 0, true)
        val buttons = if (p == null) listOf(close) else listOf(back, middle, forward, close)
        for (button in buttons) {
            val run = PendingIntent.getForegroundService(this, 0, Intent(this, ListenService::class.java).setAction(button.action), PendingIntent.FLAG_IMMUTABLE)
            b.addAction(Notification.Action.Builder(Icon.createWithResource(this, button.icon), button.title, run).build())
        }
        return b.setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(*if (p == null) intArrayOf(0) else intArrayOf(1, 3))).build()
    }

    /** Swiped away from the recent apps: whoever opens PrintJet next finds an empty reader. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        ListenModel.forget(this)
        leave()
    }

    override fun onDestroy() {
        scope.cancel()
        // Not by us: Android needed the room.
        if (running) player.pause()
        running = false
        session.release()
        super.onDestroy()
    }

    companion object {
        internal const val CHANNEL = "read-aloud"
        internal const val ID = 61
        private const val STEP = 10
        private const val READY = "Getting ready"

        internal const val BACK = "app.printjet.listen.BACK"
        internal const val PLAY = "app.printjet.listen.PLAY"
        internal const val PAUSE = "app.printjet.listen.PAUSE"
        internal const val FORWARD = "app.printjet.listen.FORWARD"
        internal const val CLOSE = "app.printjet.listen.CLOSE"

        internal var running = false
            private set

        /** False if Android doesn't allow it now, because PrintJet isn't on the screen. */
        internal fun start(context: Context): Boolean = running || runCatching {
            ContextCompat.startForegroundService(context, Intent(context, ListenService::class.java))
        }.onFailure { Log.w("PrintJet", "read aloud not started", it) }.isSuccess
    }
}
