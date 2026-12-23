package app.printjet

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

/**
 * Tells the user about a new version without PrintJet being opened: "PrintJet 0.10.6 is ready"
 * when it can't install it alone (once per version, however often [UpdateWorker] looks), and a
 * silent "PrintJet was updated" when it could. Tapping the first opens Home, with the update card.
 */
object UpdateNotifications {

    const val CHANNEL = "updates"
    const val ID = 43
    const val ID_UPDATED = 44

    /** MainActivity: show the update card on Home (see [AppModel.openIntent]). */
    const val ACTION_SHOW = "app.printjet.SHOW_UPDATE"

    private fun ensureChannel(context: Context) {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "New versions", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "When a new version of PrintJet is ready or was installed"
            }
        )
    }

    /** Whether these would be seen: allowed for PrintJet, and their channel not turned off. */
    fun enabled(context: Context): Boolean {
        ensureChannel(context)
        return NotificationManagerCompat.from(context).areNotificationsEnabled() &&
            context.getSystemService(NotificationManager::class.java).getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    /** Android's screen to turn them on or off: the channel's own, or PrintJet's when all are off. */
    fun settings(context: Context): Intent =
        if (NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, CHANNEL)
        } else {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        }

    /** "PrintJet … is ready", unless this version was already announced. */
    fun ready(context: Context, info: UpdateInfo) {
        if (UpdateChecker.announced(context) == info.versionCode || !enabled(context)) return
        val text = listOf(info.notes, "Tap to update.").filter { it.isNotBlank() }.joinToString(" ")
        post(context, ID, builder(context, "PrintJet ${info.versionName} is ready", text).setContentIntent(showUpdate(context)).build())
        UpdateChecker.setAnnounced(context, info.versionCode)
    }

    /** After an update: what changed, without a sound. */
    fun updated(context: Context, info: UpdateInfo) {
        cancelReady(context)
        if (!enabled(context)) return
        val text = info.notes.ifBlank { "The new version is installed." }
        post(
            context, ID_UPDATED,
            builder(context, "PrintJet was updated to ${info.versionName}", text)
                .setSilent(true)
                .setContentIntent(JobNotifications.openApp(context))
                .build()
        )
    }

    /** Takes "is ready" away: it is being installed, or already was. */
    fun cancelReady(context: Context) = NotificationManagerCompat.from(context).cancel(ID)

    private fun builder(context: Context, title: String, text: String) =
        NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_print)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .setAutoCancel(true)

    private fun post(context: Context, id: Int, n: Notification) {
        // The permission can be taken away between the check and here.
        runCatching { NotificationManagerCompat.from(context).notify(id, n) }
    }

    private fun showUpdate(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 4,
        Intent(context, MainActivity::class.java)
            .setAction(ACTION_SHOW)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )
}
