package app.printjet.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.util.Log
import androidx.glance.appwidget.updateAll
import app.printjet.DiscoveredPrinter
import app.printjet.JobStage
import app.printjet.JobState
import app.printjet.PrintJobs
import app.printjet.PrintResult
import app.printjet.PrinterFacts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Keeps the widgets and tiles in step with the app: the chosen printer's status answers, and the
 * start and end of every job. Each call updates [WidgetStore] at once and redraws the widgets in
 * the background; nothing here touches the network.
 */
object PrinterWidgets {
    private const val TAG = "PrintJet"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var redraw: Job? = null

    /** The chosen printer answered (or didn't answer) a status request. */
    fun onStatus(context: Context, p: DiscoveredPrinter, f: PrinterFacts?) {
        if (p.isDemo) return
        val away = f == null && !WidgetWorker.onLocalNetwork(context)
        WidgetStore.update(context) { s ->
            // The app is open again after Android stopped it mid-job: that job is over.
            WidgetSnapshot.forPrinter(p, s).withoutStaleJob(PrintJobs.running).withFacts(f)
                .let { if (away) it.copy(state = GlanceState.NOT_ON_WIFI) else it }
        }
        render(context)
    }

    /** The printer got a new name; the widgets show it at once when it is theirs. */
    fun onRenamed(context: Context, p: DiscoveredPrinter) {
        WidgetStore.update(context) { s ->
            if (s.printerKey == p.key) s.copy(printerName = p.displayName, printerModel = p.title) else s
        }
        render(context)
    }

    /**
     * The widget's job line: "Printing Holiday.pdf · 2/5", "Printing side 2 of Holiday.pdf",
     * "Side 2 of Holiday.pdf is waiting", "Printed Holiday.pdf", "Couldn't print Holiday.pdf",
     * "Cancelled Holiday.pdf".
     */
    fun jobLine(job: JobState): String {
        val what = if (job.side == 2) "side 2 of ${job.title}" else job.title
        return when (val stage = job.stage) {
            is JobStage.Done -> when (stage.result) {
                // Side 2 printed: both sides are out, so the document is printed.
                is PrintResult.Success -> "Printed ${job.title}"
                is PrintResult.Failure -> "Couldn't print $what"
                is PrintResult.Cancelled -> "Cancelled $what"
            }
            is JobStage.TurnOver -> "Side 2 of ${job.title} is waiting"
            is JobStage.Preparing -> "Printing $what · ${stage.page}/${stage.of}"
            is JobStage.Printing -> if (stage.sheetsDone != null && stage.sheets != null) "Printing $what · ${stage.sheetsDone}/${stage.sheets}" else "Printing $what"
            else -> "Printing $what"
        }
    }

    /**
     * A job started or moved on. Two-sided by hand: side 1 ending at the turn-over is not a
     * running job (the printer is free and the app waits for the stack), so it reads like a
     * finished one, and the status check after it runs as it does after any job.
     */
    fun onJob(context: Context, job: JobState) {
        val stage = job.stage
        val running = stage !is JobStage.Done && stage !is JobStage.TurnOver
        val failed = (stage as? JobStage.Done)?.result is PrintResult.Failure
        show(context, jobLine(job), running = running, failed = failed, printer = job.printer, title = job.title, from = job.from)
    }

    /** Two-sided by hand: side 2 was skipped, so only side 1 was printed. */
    fun onSideTwoSkipped(context: Context, title: String, from: List<String> = emptyList()) {
        show(context, "Printed side 1 of $title", running = false, failed = false, printer = null, title = title, from = from)
    }

    /** Clears the line about a job that has ended if its document must not be named any more. */
    fun forgetJob(context: Context, isPrivate: (WidgetSnapshot) -> Boolean) {
        val before = WidgetStore.read(context)
        val after = WidgetStore.update(context) { s -> if (!s.jobRunning && s.job != null && isPrivate(s)) s.copy(job = null, jobFailed = false) else s }
        if (after != before) render(context)
    }

    private fun show(context: Context, text: String, running: Boolean, failed: Boolean, printer: String?, title: String, from: List<String>) {
        val before = WidgetStore.read(context)
        val after = WidgetStore.update(context) {
            it.copy(
                job = text,
                jobTitle = title,
                jobFrom = from,
                jobRunning = running,
                jobFailed = failed,
                // The job's printer is busy while it runs. Afterwards "Ready" until the status
                // check a few seconds later says otherwise, so the widget never sticks on Printing.
                state = when {
                    running && it.printerName == printer -> GlanceState.PRINTING
                    !running && it.state == GlanceState.PRINTING -> GlanceState.READY
                    else -> it.state
                }
            )
        }
        if (after != before) render(context)
        // Ask the printer how it is once it has had a moment with the job (ink used, paper out…).
        if (!running) WidgetWorker.refreshSoon(context)
    }

    /** Whether any PrintJet widget is on the Home Screen. */
    fun anyPlaced(context: Context): Boolean = runCatching {
        val m = AppWidgetManager.getInstance(context) ?: return false
        listOf(StatusWidgetReceiver::class.java, ActionsWidgetReceiver::class.java).any {
            m.getAppWidgetIds(ComponentName(context, it)).isNotEmpty()
        }
    }.getOrDefault(false)

    /** Redraws every placed widget from [WidgetStore]; the latest call wins. */
    @Synchronized
    fun render(context: Context) {
        val app = context.applicationContext
        if (!anyPlaced(app)) return
        redraw?.cancel()
        redraw = scope.launch {
            runCatching {
                StatusWidget().updateAll(app)
                ActionsWidget().updateAll(app)
            }.onFailure { Log.w(TAG, "widget update failed: ${it.message}") }
        }
    }

    /** Same as [render], for callers that are already in a coroutine (the worker). */
    suspend fun renderNow(context: Context) {
        val app = context.applicationContext
        if (!anyPlaced(app)) return
        runCatching {
            StatusWidget().updateAll(app)
            ActionsWidget().updateAll(app)
        }.onFailure { Log.w(TAG, "widget update failed: ${it.message}") }
    }
}
