package app.printjet.convert

import android.app.Notification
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
import app.printjet.AppModel
import app.printjet.JobNotifications
import app.printjet.MainActivity
import app.printjet.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Shows the notification of the running conversion, with Cancel, and so keeps Android from
 * pausing it when PrintJet isn't on the screen. The work itself is done in [Conversions]. Of type
 * dataSync, which Android names for working on files on the phone.
 */
class ConvertService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watching: Job? = null

    /** The service alone doesn't keep the phone from sleeping once the screen is off: the conversion would stand still. */
    private val awake by lazy { getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PrintJet:convert").apply { setReferenceCounted(false) } }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ConvertNotes.ensureChannels(this)
        // Android wants this soon after every start, even when the work is over already.
        runCatching { ServiceCompat.startForeground(this, ConvertNotes.ID_RUNNING, ConvertNotes.running(this, Conversions.state.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) }
            .onFailure { Log.w("PrintJet", "convert service: ${it.javaClass.simpleName}") }
        if (intent?.action == CANCEL) Conversions.cancel()
        if (watching == null) watching = scope.launch {
            // Android drops notifications that change many times a second; what comes meanwhile is skipped.
            Conversions.state.collect { c ->
                if (c?.stage !is Conversion.Stage.Running) {
                    awake.release()
                    ServiceCompat.stopForeground(this@ConvertService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    watching = null
                    stopSelf()
                    cancel()
                } else {
                    // With each step anew: one that never ends doesn't keep the phone awake for ever.
                    awake.acquire(STEP_MS)
                    getSystemService(NotificationManager::class.java).notify(ConvertNotes.ID_RUNNING, ConvertNotes.running(this@ConvertService, c))
                    delay(400)
                }
            }
        }
        return START_NOT_STICKY
    }

    /** Android 15 and later give this kind of service six hours a day, then it has to end; the work goes on as long as PrintJet lives. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        awake.release()
    }

    companion object {
        const val CANCEL = "app.printjet.convert.CANCEL"

        /** More than any step takes: Claude has three tries of three minutes. */
        private const val STEP_MS = 10 * 60_000L
    }
}

/** The notifications of a conversion: while it runs, and its outcome when PrintJet isn't on the screen. */
internal object ConvertNotes {

    const val CHANNEL_RUNNING = "converting"
    const val CHANNEL_RESULT = "converted"

    /** Numbers that nothing else in PrintJet uses: a document may be read aloud meanwhile, and one notification would take the other's place. */
    const val ID_RUNNING = 91
    const val ID_RESULT = 92

    fun ensureChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL_RUNNING, "Converting now", NotificationManager.IMPORTANCE_LOW).apply {
            description = "While a file is converted"
            setShowBadge(false)
        })
        nm.createNotificationChannel(NotificationChannel(CHANNEL_RESULT, "Converted files", NotificationManager.IMPORTANCE_DEFAULT).apply { description = "When a file is converted" })
    }

    private fun builder(context: Context, channel: String) = NotificationCompat.Builder(context, channel).setSmallIcon(R.drawable.ic_widget_doc).setAutoCancel(true)

    fun running(context: Context, c: Conversion?): Notification {
        val progress = ((c?.stage as? Conversion.Stage.Running)?.progress ?: 0f) * 100
        val cancel = PendingIntent.getService(context, 0, Intent(context, ConvertService::class.java).setAction(ConvertService.CANCEL), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return builder(context, CHANNEL_RUNNING)
            .setContentTitle(if (c == null || c.private) "Converting a file" else "Converting ${c.name}")
            .setContentText(c?.change)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            // Until the first page is done nobody knows how long it takes.
            .setProgress(100, progress.toInt(), progress < 1f)
            .setContentIntent(JobNotifications.openApp(context))
            .addAction(0, "Cancel", cancel)
            .build()
    }

    /** A tap opens the new document, or PrintJet, which says what went wrong. */
    fun result(context: Context, c: Conversion) {
        ensureChannels(context)
        val b = builder(context, CHANNEL_RESULT)
        when (val s = c.stage) {
            is Conversion.Stage.Running -> return
            is Conversion.Stage.Done -> b.setContentTitle("File converted").setContentText(if (c.private) "Tap to open it." else "${s.doc.fileName}. Tap to open it.").setContentIntent(
                PendingIntent.getActivity(
                    context, ID_RESULT, Intent(context, MainActivity::class.java).putExtra(AppModel.EXTRA_DOC, s.doc.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            )
            is Conversion.Stage.Failed -> b.setContentTitle(if (c.private) "A file wasn't converted" else "${c.name} wasn't converted").setContentText(s.message).setStyle(NotificationCompat.BigTextStyle().bigText(s.message)).setContentIntent(JobNotifications.openApp(context))
        }
        // Without the permission it stays silent; the outcome shows when PrintJet is opened.
        runCatching { context.getSystemService(NotificationManager::class.java).notify(ID_RESULT, b.build()) }
    }

    fun clear(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(ID_RESULT)
}
