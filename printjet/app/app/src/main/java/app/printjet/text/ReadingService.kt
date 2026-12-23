package app.printjet.text

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.printjet.MainActivity
import app.printjet.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Keeps PrintJet awake while a document is read in Get text, and shows how far it is, so that
 * the reading goes on when another app is opened. The work itself is TextModel's.
 */
class ReadingService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watching: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val reading = state
        ServiceCompat.startForeground(this, ID, notification(reading?.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        watching?.cancel()
        watching = scope.launch {
            reading?.collect { r ->
                if (r == null) end() else {
                    // For each page anew: a page that never ends doesn't keep the phone awake for ever.
                    awake.acquire(PAGE_MS)
                    getSystemService(NotificationManager::class.java).notify(ID, notification(r))
                }
            } ?: end()
        }
        return START_NOT_STICKY
    }

    /** The service alone doesn't keep the phone from sleeping once the screen is off. */
    private val awake by lazy { getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PrintJet:reading").apply { setReferenceCounted(false) } }

    private fun end() {
        awake.release()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** Android 15 ends it after 6 hours. */
    override fun onTimeout(startId: Int, fgsType: Int) = end()

    override fun onDestroy() {
        scope.cancel()
        awake.release()
    }

    private fun notification(r: Reading?) = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_stat_print)
        .setContentTitle("Reading text")
        .setContentText(r?.let { "Page ${it.page} of ${it.pages}" })
        .setProgress(r?.of ?: 0, r?.done ?: 0, r == null)
        .setOngoing(true).setOnlyAlertOnce(true).setSilent(true).setShowWhen(false)
        .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        .setContentIntent(PendingIntent.getActivity(this, ID, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE))
        .build()

    companion object {
        internal const val ID = 62
        private const val CHANNEL = "reading"

        /** More than any page takes: Claude has three tries of three minutes. */
        private const val PAGE_MS = 10 * 60_000L

        @Volatile
        private var state: StateFlow<Reading?>? = null

        /** Whether a document is being read by hand: reading in the background waits. */
        val active: Boolean get() = state?.value != null

        fun show(context: Context, reading: StateFlow<Reading?>) {
            state = reading
            if (reading.value?.isLong != true) return
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Reading text", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "How far the text of a document is read"
                    setSound(null, null)
                    setShowBadge(false)
                }
            )
            runCatching { ContextCompat.startForegroundService(context, Intent(context, ReadingService::class.java)) }
                .onFailure { Log.w("PrintJet", "reading only while PrintJet is open", it) }
        }
    }
}
