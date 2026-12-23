package app.printjet

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import app.printjet.files.Library
import app.printjet.lock.jobTitle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** A print job as the job screen and the notification show it. */
data class JobState(
    val id: Long,
    val title: String,
    val printer: String,
    val stage: JobStage,
    /** 2 while side 2 of a two-sided-by-hand job is sent, 0 otherwise. */
    val side: Int = 0,
    /** Cancel print was pressed: the job is being stopped at the printer. */
    val cancelling: Boolean = false,
    /** The documents of My files it was made from, by their ids: if they get a PIN later, the title goes too. */
    val from: List<String> = emptyList()
)

/**
 * The print job in this process. Jobs run in [PrintJobService], a foreground service, so they
 * carry on when PrintJet is closed; the job screen and the notification both follow [state].
 */
object PrintJobs {

    /** What the service needs to run a job. The job holds its own reference to [doc]. */
    class Request(
        val id: Long,
        val printer: DiscoveredPrinter,
        val doc: PrintDocument,
        val pages: List<Int>,
        val settings: PrintSettings
    )

    private val _state = MutableStateFlow<JobState?>(null)
    val state: StateFlow<JobState?> = _state.asStateFlow()

    private var queued: Request? = null

    /** Each job's Cancel print, from Print until the service has finished the job. */
    private val controls = HashMap<Long, JobControl>()
    private var lastId = 0L

    /** True from Print until the job is finished, or waiting for the stack to be turned over. */
    val running: Boolean get() = state.value.let { it != null && it.stage !is JobStage.Done && it.stage !is JobStage.TurnOver }

    /**
     * True while a job is being prepared, sent or cancelled: no other job can start. A job the
     * printer already has ([JobStage.Printing]) doesn't count; a new job takes the screen over.
     */
    val busy: Boolean get() = blocks(state.value)

    /** Whether [job] keeps a new job from starting (see [busy]). */
    fun blocks(job: JobState?): Boolean = job != null &&
        (job.cancelling || (job.stage !is JobStage.Done && job.stage !is JobStage.TurnOver && job.stage !is JobStage.Printing))

    /**
     * Hands the job to [PrintJobService] and returns at once. False when another job is still
     * being prepared or sent ([busy] stays true), or when Android won't start the service: from
     * Android 12 it refuses while PrintJet is in the background, as when a copy's scan ends after
     * PrintJet was left. Then nothing is kept, so the next job isn't refused as still printing.
     */
    @Synchronized
    fun start(context: Context, printer: DiscoveredPrinter, doc: PrintDocument, pages: List<Int>, settings: PrintSettings): Boolean {
        if (busy) return false
        val before = _state.value
        doc.retain()
        doc.jobTitle = Library.of(context).tree.jobTitle(doc)
        val id = newId()
        queued = Request(id, printer, doc, pages, settings)
        controls[id] = JobControl()
        _state.value = JobState(id, doc.jobTitle, printer.displayName, JobStage.Connecting, from = doc.from.map { it.id })
        return try {
            ContextCompat.startForegroundService(context, Intent(context, PrintJobService::class.java).setAction(PrintJobService.ACTION_PRINT))
            takeOver(before)
            true
        } catch (e: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException is one.
            Log.w("PrintJet", "the print service wasn't started", e)
            queued = null
            controls.remove(id)
            _state.value = before
            doc.close()
            false
        }
    }

    /** A new job takes the screen: the one the printer is printing is no longer followed (it prints on). */
    private fun takeOver(old: JobState? = _state.value) {
        if (old != null && old.stage is JobStage.Printing) controls[old.id]?.release()
    }

    /** Job ids are the time they started, one apart at least, so two never share a Cancel print. */
    private fun newId(): Long = maxOf(System.currentTimeMillis(), lastId + 1).also { lastId = it }

    /** Job [id]'s Cancel print, while the job runs. */
    @Synchronized
    fun control(id: Long): JobControl? = controls[id]

    /** The service has finished job [id]. */
    @Synchronized
    fun ended(id: Long) {
        controls.remove(id)
    }

    /**
     * Cancel print for job [id], from the job screen or the notification. Returns at once: the
     * job's own thread stops it at the printer and ends it as [PrintResult.Cancelled]. Waiting
     * for the stack to be turned over, side 2 is dropped and side 1 stopped (on a thread of its
     * own). False when [id] can't be cancelled now (finished, or already being cancelled).
     */
    fun cancel(context: Context, id: Long): Boolean {
        var request: Request? = null
        var turnOver = false
        synchronized(this) {
            val job = _state.value
            // Not the job on screen: one a new job took over from, printing on its own.
            if (job == null || job.id != id) return controls[id]?.cancel() ?: false
            if (job.stage is JobStage.Done || job.cancelling) return false
            turnOver = job.stage is JobStage.TurnOver
            request = queued?.takeIf { it.id == id }?.also { queued = null }
            _state.value = job.copy(cancelling = true)
            if (!turnOver && request == null) controls[id]?.cancel()
        }
        val taken = request
        when {
            // The service hadn't taken the job yet: nothing was started, and it never will be.
            taken != null -> {
                taken.doc.close()
                ended(id)
                update(id, JobStage.Done(PrintResult.Cancelled(StopReport.NOTHING_SENT), 0))
            }
            turnOver -> {
                val app = context.applicationContext
                Thread({ ManualDuplex.cancelWaiting(app, id) }, "PrintJet-cancel").start()
            }
        }
        return true
    }

    /**
     * Two-sided by hand: side 1 of job [id] is out and the stack waits to be turned over. False
     * when Cancel print came first; the service then ends the job as cancelled.
     */
    @Synchronized
    fun turnOver(id: Long, sheets: Int): Boolean {
        if (controls[id]?.cancelled == true) return false
        update(id, JobStage.TurnOver(sheets))
        return true
    }

    /**
     * Two-sided by hand: sends the waiting side 2 ([ManualDuplex]) in [PrintJobService]. False
     * when nothing is waiting or another job is running.
     */
    @Synchronized
    fun startBacks(context: Context): Boolean {
        val p = ManualDuplex.current(context) ?: return false
        if (busy) return false
        takeOver()
        val job = JobState(newId(), p.title, p.printerName, JobStage.Connecting, side = 2, from = p.from)
        controls[job.id] = JobControl()
        _state.value = job
        handedOff = job.id
        ContextCompat.startForegroundService(
            context,
            Intent(context, PrintJobService::class.java).setAction(PrintJobService.ACTION_PRINT_BACKS)
                .putExtra(PrintJobService.EXTRA_JOB, job.id)
        )
        return true
    }

    /** The side-2 job [startBacks] set up that the service hasn't taken yet. */
    private var handedOff: Long? = null

    /**
     * The service takes the side-2 job: the one [startBacks] set up ([id]), or, from the
     * notification's button, a new one. Null when another job is running, so a second tap
     * never prints side 2 twice.
     */
    @Synchronized
    fun claimBacks(p: PendingBacks, id: Long?): JobState? {
        if (id != null && id == handedOff) {
            handedOff = null
            state.value?.takeIf { it.id == id }?.let { return it }
        }
        if (busy) return null
        takeOver()
        return JobState(newId(), p.title, p.printerName, JobStage.Connecting, side = 2, from = p.from).also {
            controls[it.id] = JobControl()
            _state.value = it
        }
    }

    /** Two-sided by hand: the waiting job [jobId] ends, printed or with side 2 skipped. */
    fun finishTurnOver(jobId: Long, result: PrintResult) {
        _state.update {
            val waiting = it != null && it.stage is JobStage.TurnOver && it.id == jobId
            // A side 2 that failed and is then skipped: the job screen shouldn't keep showing the failure.
            val failedSide2 = it != null && it.side == 2 && it.stage is JobStage.Done
            if (waiting || failedSide2) it!!.copy(stage = JobStage.Done(result), cancelling = false) else it
        }
    }

    /** The service takes the queued job. */
    @Synchronized
    fun take(): Request? = queued.also { queued = null }

    /** Job [id] moved on. Once it is done it is no longer being cancelled. */
    fun update(id: Long, stage: JobStage) {
        _state.update { if (it?.id == id) it.copy(stage = stage, cancelling = it.cancelling && stage !is JobStage.Done) else it }
    }

    /** Forgets a finished job (the job screen's Done). A running job is left alone. */
    fun dismiss() {
        _state.update { if (it != null && it.stage is JobStage.Done) null else it }
    }

    /** Test hook: forget everything. */
    @Synchronized
    internal fun reset() {
        queued?.doc?.close()
        queued = null
        controls.clear()
        _state.value = null
    }
}
