package app.printjet.imports

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ClipData
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.printjet.JobNotifications
import app.printjet.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps PrintJet running while files are added to My files, with a silent notification that says
 * how far it is. It does no work itself (see [Importer]) and ends with it. Android 12 and later
 * show the notification only after ten seconds, so a short import never does.
 */
class ImportService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val importer = Importer.of(this)
        // Also when the work is over already: Android insists on seeing the notification once.
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        runCatching { ServiceCompat.startForeground(this, ID, notification(this, importer.step.value as? ImportStep.Working), type) }
            .onFailure { Log.w("PrintJet", "import goes on without a notification", it); stopSelf(); return START_NOT_STICKY }
        scope.coroutineContext[kotlinx.coroutines.Job]?.let { job -> job.children.forEach { it.cancel() } }
        scope.launch {
            importer.step.collect { step ->
                if (step is ImportStep.Working) runCatching { NotificationManagerCompat.from(this@ImportService).notify(ID, notification(this@ImportService, step)) }
                else {
                    ServiceCompat.stopForeground(this@ImportService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelf(startId)
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() = scope.cancel()

    companion object {
        const val CHANNEL = "imports"
        internal const val ID = 63

        /**
         * Called while PrintJet is on the screen; where Android refuses it all the same, the import
         * just goes on without it. The right to read [files] was given to the window they were
         * shared with, and goes with it: here the service gets it too.
         */
        fun start(context: Context, files: List<Uri>) {
            val service = Intent(context, ImportService::class.java)
            val given = files.filter { it.scheme == ContentResolver.SCHEME_CONTENT }.takeIf { it.isNotEmpty() }?.let { uris ->
                val clip = ClipData.newRawUri(null, uris.first()).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
                Intent(service).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = clip }
            }
            if (given != null && runCatching { ContextCompat.startForegroundService(context, given) }.isSuccess) return
            // Also when one of them may not be passed on.
            runCatching { ContextCompat.startForegroundService(context, service) }.onFailure { Log.w("PrintJet", "import service not started", it) }
        }

        fun notification(context: Context, step: ImportStep.Working?): Notification {
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Adding files", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) }
            )
            return NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_print)
                .setContentTitle(step?.let { "Adding file ${it.file} of ${it.of}" } ?: "Adding files")
                .setContentText(step?.let { "${it.percent}%" })
                .setProgress(100, step?.percent ?: 0, step == null)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setShowWhen(false)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setContentIntent(JobNotifications.openApp(context))
                .build()
        }
    }
}
