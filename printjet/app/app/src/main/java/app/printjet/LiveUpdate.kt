package app.printjet

import android.app.Notification
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Bundle
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.toArgb
import app.printjet.ui.brandColor

/**
 * The job's ongoing notification on Android 16+, as a Live Update: Notification.ProgressStyle
 * with one segment per page while pages are prepared (up to 10), then one per part while they're
 * sent, and the short "2/5" or "40%" chip in the status bar. Side 2 of a two-sided-by-hand job is
 * a job of its own here ("Printing side 2 of …"), with its own pages; the wait to turn the stack
 * over is the separate "Turn the stack over" notification, with its buttons.
 *
 * Promotion is asked for with the EXTRA_REQUEST_PROMOTED_ONGOING extra rather than
 * Builder.setRequestPromotedOngoing: that setter only became public in API 36.1, and compileSdk
 * is 36. The platform reads the same extra either way. Older Android keeps the standard style
 * from [JobNotifications.ongoing].
 */
object LiveUpdate {

    /** How the bar is split and how far along it is; plain data so it can be tested on the JVM. */
    data class Plan(val segments: List<Int>, val progress: Int, val indeterminate: Boolean) {
        val max: Int get() = segments.sum()
    }

    /**
     * Android 16 draws at most 10 segments (ProgressStyle's MAX_PROGRESS_SEGMENT_LIMIT) and
     * merges more into one plain bar; above it the bar is one smooth segment from the start.
     */
    const val MAX_SEGMENTS = 10

    fun plan(stage: JobStage): Plan = when (stage) {
        JobStage.Connecting -> Plan(listOf(100), 0, indeterminate = true)
        is JobStage.Preparing -> {
            val pages = stage.of.coerceAtLeast(1)
            val done = (stage.page - 1).coerceIn(0, pages)
            if (pages <= MAX_SEGMENTS) Plan(List(pages) { 1 }, done, false)
            else Plan(listOf(pages), done, false)
        }
        is JobStage.Sending -> {
            val parts = stage.parts.coerceAtLeast(1)
            val part = stage.part.coerceIn(1, parts)
            val percent = stage.percent.coerceIn(0, 100)
            // Each part's percent restarts at 0; the bar shows the whole job.
            val done = (part - 1) * 100 + percent
            if (parts in 2..MAX_SEGMENTS) Plan(List(parts) { 100 }, done, false)
            else Plan(listOf(parts * 100), done, false)
        }
        // At the printer: one segment per sheet when it counts them, else an indeterminate bar.
        is JobStage.Printing -> {
            val sheets = stage.sheets ?: 0
            val done = stage.sheetsDone
            when {
                done == null || sheets < 1 -> Plan(listOf(100), 0, indeterminate = true)
                sheets <= MAX_SEGMENTS -> Plan(List(sheets) { 1 }, done.coerceIn(0, sheets), false)
                else -> Plan(listOf(sheets), done.coerceIn(0, sheets), false)
            }
        }
        // Two-sided by hand: side 1 is out and the stack waits to be turned over. The service
        // drops its notification at this point (the turn-over one takes over), so this only shows
        // for a moment; a full bar says side 1 is done.
        is JobStage.TurnOver -> Plan(listOf(100), 100, false)
        is JobStage.Done -> Plan(listOf(100), 100, false)
    }

    /**
     * The progress bar's colour: the chosen accent at the logo's strength (with wallpaper colours,
     * the wallpaper's), the same in light and dark, as Android draws the notification itself.
     * Blue is the launcher icon's #1F5EDC.
     */
    fun accentColor(context: Context): Int = brandColor(context, AppearanceStore.read(context)).toArgb()

    @RequiresApi(36)
    fun build(context: Context, job: JobState, chip: String?): Notification {
        val stage = job.stage
        // Cancelling: the bar stops meaning progress.
        val plan = if (job.cancelling) Plan(listOf(100), 0, indeterminate = true) else plan(stage)
        val brand = accentColor(context)
        val style = Notification.ProgressStyle()
            .setStyledByProgress(true)
            .setProgressSegments(plan.segments.map { Notification.ProgressStyle.Segment(it).setColor(brand) })
            .setProgress(plan.progress)
            .setProgressIndeterminate(plan.indeterminate)
            .setProgressTrackerIcon(Icon.createWithResource(context, R.drawable.ic_stat_print))
        val b = Notification.Builder(context, JobNotifications.CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_stat_print)
            .setContentTitle(JobNotifications.ongoingTitle(job))
            .setContentText(JobNotifications.ongoingText(job))
            .setStyle(style)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(JobNotifications.openApp(context))
            .addExtras(Bundle().apply { putBoolean(JobNotifications.EXTRA_REQUEST_PROMOTED, true) })
        if (chip != null) b.setShortCriticalText(chip)
        // Cancel, as on the notification before Android 16: to CancelReceiver, PrintJet open or not.
        if (JobNotifications.cancellable(job)) {
            b.addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(context, R.drawable.ic_stat_print), "Cancel", JobNotifications.cancelIntent(context, job.id)
                ).build()
            )
        }
        return b.build()
    }
}
