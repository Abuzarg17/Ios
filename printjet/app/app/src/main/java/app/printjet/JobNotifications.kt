package app.printjet

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.printjet.files.Library
import app.printjet.lock.isPrivate

/**
 * The job's notifications: an ongoing one while it prints ("Printing <document> on <printer>",
 * "Preparing page 2 of 5", "Sending 40%"), with a Cancel button that works with PrintJet closed
 * ([CancelReceiver]), then the result.
 *
 * The ongoing one asks to be an Android 16 Live Update (a promoted notification, with a status
 * bar chip): it is ongoing, has a title, uses the standard style with a progress bar, isn't
 * colorized, sits in a channel above IMPORTANCE_MIN, sets EXTRA_REQUEST_PROMOTED_ONGOING, and
 * the app holds POST_PROMOTED_NOTIFICATIONS. Those are the platform's own checks
 * (Notification.hasPromotableCharacteristics, NotificationManagerService.isPromotable), and
 * none of them depends on targetSdk. Older Android ignores the extras. On Android 16+ the
 * notification comes from [LiveUpdate] instead, with Notification.ProgressStyle.
 */
object JobNotifications {

    const val CHANNEL_PROGRESS = "printing"
    const val CHANNEL_RESULT = "print-results"
    const val ID_ONGOING = 41
    const val ID_RESULT = 42
    const val EXTRA_JOB_TITLE = "app.printjet.jobTitle"
    const val EXTRA_JOB_FROM = "app.printjet.jobFrom"

    /** Opens PrintJet to print side 2 of a private document, once its PIN is entered; the extra says of which job. */
    const val ACTION_SIDE_2 = "app.printjet.action.ASK_FOR_SIDE_2"
    const val EXTRA_SIDE_2_OF = "app.printjet.extra.SIDE_2_OF"

    /** Notification.EXTRA_REQUEST_PROMOTED_ONGOING (Android 16). */
    const val EXTRA_REQUEST_PROMOTED = "android.requestPromotedOngoing"

    /** What Notification.Builder.setShortCriticalText (Android 16) stores: the status-bar chip's text. */
    const val EXTRA_SHORT_CRITICAL_TEXT = "android.shortCriticalText"

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_PROGRESS, "Printing now", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Progress of the job being printed"
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_RESULT, "Finished jobs", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "When a job is printed, fails, or needs the paper turned over"
            }
        )
    }

    fun enabled(context: Context): Boolean = NotificationManagerCompat.from(context).areNotificationsEnabled()

    /** "Preparing page 2 of 5", "Sending 40%" and the like. */
    fun stageText(stage: JobStage): String = when (stage) {
        JobStage.Connecting -> "Connecting to the printer"
        is JobStage.Preparing -> "Preparing page ${stage.page} of ${stage.of}"
        is JobStage.Sending -> if (stage.parts > 1) "Sending part ${stage.part} of ${stage.parts} · ${stage.percent}%" else "Sending ${stage.percent}%"
        is JobStage.Printing -> when {
            stage.stopped -> "The printer has stopped. Check it for paper or a message"
            stage.sheetsDone != null && stage.sheets != null -> "Printing · ${stage.sheetsDone} of ${stage.sheets} ${if (stage.sheets == 1) "sheet" else "sheets"}"
            else -> "The printer is printing it"
        }
        is JobStage.TurnOver -> "Side 1 is out. Turn the stack over to print side 2"
        is JobStage.Done -> stage.result.message
    }

    const val CANCELLING = "Cancelling\u2026"

    /** What the ongoing notification says: the stage, or "Cancelling…" once Cancel was pressed. */
    fun ongoingText(job: JobState): String = if (job.cancelling) CANCELLING else stageText(job.stage)

    /** Whether the ongoing notification has a Cancel button: while the job is prepared, sent or printed. */
    fun cancellable(job: JobState): Boolean = !job.cancelling && job.stage !is JobStage.Done && job.stage !is JobStage.TurnOver

    /** "Printing <document> on <printer>", or "Printing side 2 of <document>" for side 2 by hand. */
    fun ongoingTitle(job: JobState): String =
        if (job.side == 2) "Printing side 2 of ${job.title}" else "Printing ${job.title} on ${job.printer}"

    /**
     * The status-bar chip's few characters. A job sent in parts (one per page) counts parts, like
     * the pages before it: the percent is only the current part's, so it would run to 100% each time.
     */
    internal fun chipText(stage: JobStage): String? = when (stage) {
        is JobStage.Preparing -> "${stage.page}/${stage.of}"
        is JobStage.Sending -> if (stage.parts > 1) "${stage.part}/${stage.parts}" else "${stage.percent}%"
        is JobStage.Printing -> if (stage.sheetsDone != null && stage.sheets != null) "${stage.sheetsDone}/${stage.sheets}" else null
        else -> null
    }

    fun ongoing(context: Context, job: JobState): Notification {
        // Android 16+: a Live Update with a segmented, per-page progress bar (LiveUpdate.kt).
        if (Build.VERSION.SDK_INT >= 36) return LiveUpdate.build(context, job, if (job.cancelling) null else chipText(job.stage))
        val stage = job.stage
        val b = NotificationCompat.Builder(context, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_stat_print)
            .setContentTitle(ongoingTitle(job))
            .setContentText(ongoingText(job))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openApp(context))
        when {
            job.cancelling -> b.setProgress(0, 0, true)
            stage is JobStage.Preparing -> b.setProgress(stage.of, stage.page - 1, false)
            stage is JobStage.Sending -> b.setProgress(100, stage.percent, false)
            stage is JobStage.Printing && stage.sheetsDone != null && stage.sheets != null && stage.sheets > 0 ->
                b.setProgress(stage.sheets, stage.sheetsDone.coerceIn(0, stage.sheets), false)
            // Side 1 is out (only for a moment: the turn-over notification takes over).
            stage is JobStage.TurnOver -> b.setProgress(100, 100, false)
            else -> b.setProgress(0, 0, true)
        }
        if (cancellable(job)) b.addAction(0, "Cancel", cancelIntent(context, job.id))
        b.addExtras(Bundle().apply {
            putBoolean(EXTRA_REQUEST_PROMOTED, true)
            if (!job.cancelling) chipText(stage)?.let { putString(EXTRA_SHORT_CRITICAL_TEXT, it) }
        })
        return b.build()
    }

    /**
     * The ongoing notification's Cancel: a broadcast to [CancelReceiver], so it works with PrintJet
     * closed. One per job (the job is in the data), so an old notification can't cancel a new job.
     */
    fun cancelIntent(context: Context, jobId: Long): PendingIntent = PendingIntent.getBroadcast(
        context, 3,
        Intent(context, CancelReceiver::class.java)
            .setAction(CancelReceiver.ACTION_CANCEL)
            .setData(Uri.parse("printjet://job/$jobId"))
            .putExtra(CancelReceiver.EXTRA_JOB, jobId),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    /** Shown for the moment the service needs a notification before it knows the job. */
    fun starting(context: Context): Notification =
        NotificationCompat.Builder(context, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_stat_print)
            .setContentTitle("PrintJet")
            .setContentText("Getting ready to print")
            .setOngoing(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()

    /**
     * Two-sided by hand: side 1 is out. "Print side 2" and "Skip" work with PrintJet closed:
     * the first starts [PrintJobService] (a notification action may start a foreground service
     * from the background), the second goes to [BacksReceiver]. Of a private document
     * "Print side 2" opens PrintJet, which asks for its PIN.
     */
    fun turnOver(context: Context, p: PendingBacks): Notification {
        val steps = ManualDuplex.steps(p)
        return NotificationCompat.Builder(context, CHANNEL_RESULT)
            .setSmallIcon(R.drawable.ic_stat_print)
            .setContentTitle("Turn the stack over")
            .setContentText("Side 1 of ${p.title} is printed. Put the ${p.sheets} ${if (p.sheets == 1) "sheet" else "sheets"} back, then print side 2.")
            .setStyle(NotificationCompat.BigTextStyle().bigText(steps.mapIndexed { i, t -> "${i + 1}. $t" }.joinToString("\n")))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(false)
            .setContentIntent(openApp(context))
            .addExtras(about(p.title, p.from))
            .addAction(0, "Skip", skipIntent(context))
            .addAction(0, "Print side 2", printSide2Intent(context, p))
            .build()
    }

    /** Which document a result is about, to find it again when that becomes private (lock/PrivateNames.kt). */
    private fun about(title: String, from: List<String>) = Bundle().apply {
        putString(EXTRA_JOB_TITLE, title)
        putStringArray(EXTRA_JOB_FROM, from.toTypedArray())
    }

    fun printSide2Intent(context: Context, p: PendingBacks? = ManualDuplex.current(context)): PendingIntent {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        if (p != null && Library.of(context).tree.isPrivate(p)) return PendingIntent.getActivity(
            context, 5,
            Intent(context, MainActivity::class.java)
                .setAction(ACTION_SIDE_2)
                .putExtra(EXTRA_SIDE_2_OF, p.jobId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            flags
        )
        return PendingIntent.getForegroundService(context, 1, Intent(context, PrintJobService::class.java).setAction(PrintJobService.ACTION_PRINT_BACKS), flags)
    }

    private fun skipIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 2,
        Intent(context, BacksReceiver::class.java).setAction(BacksReceiver.ACTION_SKIP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    /**
     * "Printed on <printer>", "Print cancelled" (quietly: the user did it), or what went wrong;
     * [retrySide2] adds a button to send side 2 again.
     */
    fun result(context: Context, job: JobState, result: PrintResult, retrySide2: Boolean = false): Notification {
        if (result is PrintResult.Cancelled) {
            return NotificationCompat.Builder(context, CHANNEL_RESULT)
                .setSmallIcon(R.drawable.ic_stat_print)
                .setContentTitle("Print cancelled")
                .setContentText(result.message)
                .setStyle(NotificationCompat.BigTextStyle().bigText("${job.title}\n${result.message}"))
                .setSilent(true)
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setContentIntent(openApp(context))
                .addExtras(about(job.title, job.from))
                .build()
        }
        val ok = result is PrintResult.Success
        val message = result.message
        val title = if (ok) "Printed on ${job.printer}" else "Couldn't print ${job.title}"
        val text = if (ok) job.title else message
        val b = NotificationCompat.Builder(context, CHANNEL_RESULT)
            .setSmallIcon(R.drawable.ic_stat_print)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(if (ok) "${job.title}\n$message" else message))
            .setAutoCancel(true)
            .setCategory(if (ok) NotificationCompat.CATEGORY_STATUS else NotificationCompat.CATEGORY_ERROR)
            .setContentIntent(openApp(context))
            .addExtras(about(job.title, job.from))
        if (retrySide2) {
            b.addAction(0, "Skip", skipIntent(context))
            b.addAction(0, "Try side 2 again", printSide2Intent(context))
        }
        return b.build()
    }

    /** Brings PrintJet back as it was, like tapping its icon. */
    fun openApp(context: Context): PendingIntent {
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: Intent(context, MainActivity::class.java)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}
