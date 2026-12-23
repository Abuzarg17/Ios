package app.printjet.remind

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.printjet.AppModel
import app.printjet.MainActivity
import app.printjet.R
import app.printjet.files.Doc
import app.printjet.files.DocTree
import app.printjet.files.Library
import kotlinx.coroutines.CancellationException

/**
 * Reminders on documents. They are kept in [Doc.reminder]; here they become alarms and
 * notifications. The library calls [changed] after every change, so an alarm goes with its
 * document, whoever deletes, bins or restores it.
 *
 * Exact alarms: Android 13 and later grant USE_EXACT_ALARM without a question. (Google Play
 * allows it to alarm clocks and calendars only, but PrintJet isn't there.) Android 12 has only
 * SCHEDULE_EXACT_ALARM, on from the start, which the user can take away: see [mayBeExact].
 */
object Reminders {

    const val CHANNEL = "reminders"

    /** With the document's id as the tag: a document has one notification at most. */
    const val NOTIFICATION = 45

    /** One time of one document's reminder. */
    private data class Alarm(val doc: String, val at: Long)

    private fun alarms(docs: List<Doc>): Set<Alarm> {
        if (docs.none { it.reminder != null }) return emptySet()
        val tree = DocTree(docs)
        return docs.filter { it.reminder != null && !tree.isBinned(it) }
            .flatMap { d -> listOfNotNull(d.reminder?.at, d.reminder?.again).map { Alarm(d.id, it) } }.toSet()
    }

    /** Sets the alarms that are new, and takes back those that are gone with what they have shown. */
    fun changed(context: Context, before: List<Doc>, after: List<Doc>) {
        hideNames(context, before, after)
        val old = alarms(before)
        val new = alarms(after)
        if (old == new) return
        // Never in the way of what was done to the document.
        runCatching {
            val manager = context.getSystemService(AlarmManager::class.java)
            for (a in old - new) {
                manager.cancel(intent(context, a))
                NotificationManagerCompat.from(context).cancel(a.doc, NOTIFICATION)
            }
            val now = System.currentTimeMillis()
            for (a in new - old) if (a.at > now) set(context, manager, a)
        }.onFailure { Log.w("PrintJet", "reminders not set", it) }
    }

    /** A document that has become private while its notification shows: that goes on without its name and words. */
    @SuppressLint("MissingPermission")
    private fun hideNames(context: Context, before: List<Doc>, after: List<Doc>) {
        if (after.none { it.reminder != null }) return
        runCatching {
            val was = DocTree(before)
            val now = DocTree(after)
            val hidden = after.filter { d -> d.reminder != null && now.isPrivate(d) && was[d.id]?.let { !was.isPrivate(it) } == true }
            if (hidden.isEmpty()) return
            val shown = context.getSystemService(NotificationManager::class.java).activeNotifications.filter { it.id == NOTIFICATION }.map { it.tag }
            for (d in hidden) if (d.id in shown) NotificationManagerCompat.from(context).notify(d.id, NOTIFICATION, notification(context, d, "", true))
        }.onFailure { Log.w("PrintJet", "reminder's name not hidden", it) }
    }

    /** All that are still to come: after a restart, an update of PrintJet or a change of the clock. The others are left out. */
    fun setAll(context: Context) = changed(context, emptyList(), Library.of(context).docs.value)

    @SuppressLint("MissingPermission") // asked for in mayBeExact
    private fun set(context: Context, manager: AlarmManager, alarm: Alarm) {
        val intent = intent(context, alarm)
        if (mayBeExact(context)) manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, alarm.at, intent)
        else manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, alarm.at, intent)
    }

    private fun intent(context: Context, alarm: Alarm): PendingIntent = PendingIntent.getBroadcast(
        context, 0,
        Intent(context, ReminderReceiver::class.java).setData(Uri.fromParts("printjet-reminder", alarm.doc, alarm.at.toString())),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    fun mayBeExact(context: Context): Boolean =
        Build.VERSION.SDK_INT < 31 || context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    /** Notifications are allowed, and those of this kind aren't switched off. */
    fun mayNotify(context: Context): Boolean {
        ensureChannel(context)
        val channel = NotificationManagerCompat.from(context).getNotificationChannel(CHANNEL)
        return NotificationManagerCompat.from(context).areNotificationsEnabled() && channel?.importance != NotificationManager.IMPORTANCE_NONE
    }

    private fun ensureChannel(context: Context) = context.getSystemService(NotificationManager::class.java).createNotificationChannel(
        NotificationChannel(CHANNEL, "Reminders", NotificationManager.IMPORTANCE_HIGH).apply { description = "When it's time for a document you set a reminder on" }
    )

    /** The alarm [data] went off. Shows nothing if the document, or this time of its reminder, is gone by now. */
    @SuppressLint("MissingPermission") // without it Android shows nothing
    internal fun ring(context: Context, data: Uri) {
        val tree = Library.of(context).tree
        val doc = tree[data.schemeSpecificPart] ?: return
        val time = data.fragment?.toLongOrNull()
        val reminder = doc.reminder?.takeIf { time != null && (it.at == time || it.again == time) && !tree.isBinned(doc) } ?: return
        ensureChannel(context)
        val secret = tree.isPrivate(doc)
        runCatching { NotificationManagerCompat.from(context).notify(doc.id, NOTIFICATION, notification(context, doc, reminder.text, secret)) }
            .onFailure { Log.w("PrintJet", "reminder not shown", it) }
    }

    /** For a private document neither its name nor its words are in it: phones may show all of it on the lock screen. */
    private fun notification(context: Context, doc: Doc, text: String, secret: Boolean): Notification {
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java)
                .setAction("app.printjet.action.REMINDER").setData(Uri.fromParts("printjet-doc", doc.id, null))
                .putExtra(AppModel.EXTRA_DOC, doc.id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val words = if (secret) "It's time for a document." else text.ifEmpty { "It's time to look at this document." }
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_reminder)
            .setContentTitle(if (secret) context.getString(R.string.app_name) else doc.name)
            .setContentText(words)
            .setStyle(NotificationCompat.BigTextStyle().bigText(words))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open)
            .setAutoCancel(true)
            // Shown again without its name, it doesn't ring again.
            .setOnlyAlertOnce(secret)
            .build()
    }

    /** A document was opened: the times of its reminder that have passed are forgotten, and its notification goes. */
    suspend fun clearPassed(context: Context, id: String) {
        val library = Library.of(context)
        NotificationManagerCompat.from(context).cancel(id, NOTIFICATION)
        val reminder = library.tree[id]?.reminder ?: return
        // On a full phone they are forgotten another time: the document opens all the same.
        if (reminder.left() != reminder) try {
            library.update(id) { it.copy(reminder = it.reminder?.left()) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("PrintJet", "passed reminder not cleared: ${e.javaClass.simpleName}")
        }
    }
}
