package app.printjet

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Thrown where a job stops for Cancel print; the runner turns it into [PrintResult.Cancelled]. */
class JobCancelledException : RuntimeException("Cancelled") {
    // Thrown to unwind, never logged: no stack trace to fill.
    override fun fillInStackTrace(): Throwable = this
}

/** Which part of a job Cancel print stopped, for what the "Print cancelled" screen says. */
enum class StopPart {
    /** A job in one pass. */
    WHOLE,
    /** Two-sided by hand, while side 1 was prepared or sent. */
    SIDE_ONE,
    /** Two-sided by hand, side 1 sent and the stack waiting to be turned over. */
    TURN_OVER,
    /** Two-sided by hand, while side 2 was sent. */
    SIDE_TWO
}

/**
 * Cancel print for one run of a job: the switch the runner checks between steps, the connection
 * it closes at once (which ends a blocked upload or a wait for the printer's answer), and the jobs
 * the printer created for it, which Cancel-Job names. One per job, so cancelling one job never
 * touches another.
 */
class JobControl {

    /** What the job is, for the cancel message: set by the runner once it has planned the job. */
    data class Scope(
        val part: StopPart = StopPart.WHOLE,
        /** Sheets in the part being printed (copies included), or null when unknown. */
        val sheets: Int? = null,
        /** Sheets each printer job holds when the job goes in parts (one JPEG per sheet), else null. */
        val perJob: Int? = null,
        /** The printer prints on both sides of each sheet, so two sides it counts make one sheet. */
        val twoSided: Boolean = false,
        /** The printer's name, for "Printed on …". */
        val printer: String = ""
    )

    @Volatile var scope = Scope()

    @Volatile var cancelled = false
        private set

    /** Another job took over: stop following this one at the printer. Nothing is cancelled. */
    @Volatile var released = false
        private set

    private val latch = CountDownLatch(1)
    private val actions = LinkedHashSet<() -> Unit>()
    private val jobs = mutableListOf<PrinterJob>()
    private var unnamed: UnnamedJob? = null
    private val anonymous = mutableListOf<UnnamedJob>()

    /**
     * Cancel print. Returns at once (the connection is closed on another thread, so it is safe on
     * the main thread). False when the job was already cancelled.
     */
    fun cancel(): Boolean {
        val run = synchronized(this) {
            if (cancelled) return false
            cancelled = true
            actions.toList().also { actions.clear() }
        }
        latch.countDown()
        if (run.isNotEmpty()) closer.execute { run.forEach { action -> runCatching(action).onFailure { Log.w(TAG, "cancel step failed", it) } } }
        return true
    }

    fun throwIfCancelled() {
        if (cancelled) throw JobCancelledException()
    }

    /** Ends [PrintRunner.watch] for this job (a new job is starting); the job prints on. */
    fun release() {
        released = true
        latch.countDown()
    }

    /**
     * Runs [action] if the job is cancelled while the returned handle is open (the connection in
     * flight). Throws at once when the job is already cancelled, so nothing new is started.
     */
    fun whileOpen(action: () -> Unit): AutoCloseable {
        synchronized(this) {
            if (cancelled) throw JobCancelledException()
            actions += action
        }
        return AutoCloseable { synchronized(this) { actions -= action } }
    }

    /** Like [whileOpen] for something that only wants to hear of a cancel: nothing happens if it already was. */
    fun listen(action: () -> Unit): AutoCloseable {
        synchronized(this) {
            if (cancelled) return AutoCloseable {}
            actions += action
        }
        return AutoCloseable { synchronized(this) { actions -= action } }
    }

    /** Waits [ms], or less when the job is cancelled or released meanwhile. */
    fun pause(ms: Long) {
        latch.await(ms, TimeUnit.MILLISECONDS)
    }

    /**
     * A Print-Job or Create-Job is on its way: until the printer answers, its job can only be found
     * by name. Throws when the job is already cancelled, so nothing is sent.
     */
    @Synchronized
    fun inFlight(job: UnnamedJob) {
        if (cancelled) throw JobCancelledException()
        unnamed = job
    }

    /**
     * The printer answered the job in flight: [job] is the one it named, or null. [accepted] with
     * no job: the printer took the job without giving its job-id (it should), so Cancel print
     * looks for it by name.
     */
    @Synchronized
    fun answered(job: PrinterJob?, accepted: Boolean = job != null) {
        val was = unnamed
        unnamed = null
        if (job != null) {
            if (job !in jobs) jobs += job
            // Never taken for another job's when that one is looked for by name.
            IppJobs.named(job)
        } else if (accepted && was != null) {
            anonymous += was
        }
    }

    /** [job] needs no Cancel-Job any more (it was dropped already). */
    @Synchronized
    fun forget(job: PrinterJob) {
        jobs.remove(job)
    }

    /** Every job the printer created for this run, in the order they were sent. */
    @Synchronized
    fun printerJobs(): List<PrinterJob> = jobs.toList()

    /** The job whose upload was cut before the printer named it, if any. */
    @Synchronized
    fun unnamed(): UnnamedJob? = unnamed

    /** Jobs the printer took without naming them. */
    @Synchronized
    fun anonymous(): List<UnnamedJob> = anonymous.toList()

    private companion object {
        const val TAG = "PrintJet"

        /** Closes connections for Cancel print, so the caller (often the main thread) never waits on a socket. */
        val closer = Executors.newCachedThreadPool { r -> Thread(r, "PrintJet-cancel").apply { isDaemon = true } }
    }
}

/** What Cancel print managed to stop at the printer. */
data class StopReport(
    val kind: Kind,
    /** Sheets the printer says came out, when it counts them. */
    val sheetsDone: Int? = null,
    /** Why the printer turned Cancel-Job down, in words. */
    val why: String? = null
) {
    enum class Kind {
        /** Stopped before anything went to the printer. */
        NOTHING_SENT,
        /** The printer cancelled its job. */
        STOPPED,
        /** The upload was cut before the printer named the job, and it has nothing of it left to print. */
        STOPPED_SENDING,
        /** The printer had already finished the job. */
        FINISHED,
        /** The printer says the job can't be cancelled now. */
        NOT_POSSIBLE,
        /** The printer turned the request down. */
        REFUSED,
        /** The printer didn't answer. */
        NO_ANSWER
    }

    /** What the "Print cancelled" screen says. [sheets]: the sheets in the part that was stopped. */
    fun message(part: StopPart, sheets: Int?): String = when (part) {
        StopPart.WHOLE -> printerLine(sheets)
        StopPart.SIDE_ONE -> if (kind == Kind.NOTHING_SENT) printerLine(sheets) else "${printerLine(sheets)} Side 2 won't print."
        StopPart.TURN_OVER -> when {
            kind == Kind.FINISHED -> "Side 1 had already printed. Side 2 won't print."
            // No side-1 job to stop (a printer that gave no job-id, or a demo printer).
            kind == Kind.NOTHING_SENT -> "Side 2 won't print."
            kind == Kind.STOPPED && sheets != null && sheetsDone != null && sheetsDone in 1 until sheets ->
                "The printer stopped side 1 after $sheetsDone of $sheets ${sheetsWord(sheets)}. Side 2 won't print."
            kind == Kind.STOPPED -> "The printer cancelled the rest of side 1. Side 2 won't print."
            else -> "${printerLine(sheets)} Side 2 won't print."
        }
        StopPart.SIDE_TWO -> when (kind) {
            Kind.NOTHING_SENT -> "Side 1 is printed. Side 2 was stopped before anything was sent."
            Kind.FINISHED -> "Both sides had already printed."
            else -> "Side 1 is printed. ${printerLine(sheets)}"
        }
    }

    /** Whether the job printed after all: the printer had finished it when Cancel reached it. */
    fun printedAnyway(part: StopPart): Boolean = kind == Kind.FINISHED && (part == StopPart.WHOLE || part == StopPart.SIDE_TWO)

    private fun printerLine(sheets: Int?): String {
        val counted = sheets != null && sheetsDone != null && sheetsDone in 1 until sheets
        return when (kind) {
            Kind.NOTHING_SENT -> NOTHING_SENT
            Kind.STOPPED, Kind.STOPPED_SENDING -> when {
                counted -> "Stopped after $sheetsDone of $sheets ${sheetsWord(sheets!!)}. A sheet that's already printing may still come out."
                kind == Kind.STOPPED -> "The printer cancelled the job. Pages it already received may still come out."
                else -> "Stopped sending. Pages the printer already received may still come out."
            }
            Kind.FINISHED -> "The printer had already printed it."
            Kind.NOT_POSSIBLE -> "The printer says it can't stop the job now. If pages keep coming out, press Cancel on the printer."
            Kind.REFUSED -> "The printer didn't cancel the job${why?.let { " ($it)" } ?: ""}. To stop it, press Cancel on the printer."
            Kind.NO_ANSWER -> "The printer didn't answer. If pages keep coming out, press Cancel on the printer."
        }
    }

    private fun sheetsWord(n: Int) = if (n == 1) "sheet" else "sheets"

    companion object {
        const val NOTHING_SENT = "Nothing was sent to the printer."
    }
}

/** Asks the printer to drop what Cancel print stopped. */
object PrinterStop {

    private const val TAG = "PrintJet"

    /**
     * Cancel-Job for each of [jobs], and for [unnamed] (an upload cut before the printer named its
     * job) the newest unfinished job of that name that Get-Jobs lists. Stops asking once the printer
     * doesn't answer, so an unplugged printer costs one timeout. [perJob]: sheets in each job when
     * the job went in parts, to count the parts that had printed. Blocking: off the main thread.
     */
    fun stop(
        jobs: List<PrinterJob>,
        unnamed: UnnamedJob?,
        perJob: Int? = null,
        anonymous: List<UnnamedJob> = emptyList(),
        twoSided: Boolean = false
    ): StopReport {
        if (jobs.isEmpty() && unnamed == null && anonymous.isEmpty()) return StopReport(StopReport.Kind.NOTHING_SENT)
        val outcomes = mutableListOf<IppJobs.CancelOutcome>()
        var away = false
        for (job in jobs) {
            if (away) break
            val o = IppJobs.cancel(job)
            Log.i(TAG, "Cancel-Job ${job.id} at ${job.httpUrl}: $o")
            outcomes += o
            away = o == IppJobs.CancelOutcome.NoAnswer
        }
        var lost = false
        for (job in anonymous + listOfNotNull(unnamed)) {
            if (away) break
            when (val found = IppJobs.find(job)) {
                is IppJobs.Lookup.Found -> {
                    val o = IppJobs.cancel(PrinterJob(job.httpUrl, job.printerUri, found.id, job.name))
                    Log.i(TAG, "Cancel-Job ${found.id} (found by Get-Jobs) at ${job.httpUrl}: $o")
                    outcomes += o
                }
                // A job the printer took and no longer lists as unfinished has printed; one whose
                // upload was cut, and that it doesn't list, it threw away.
                IppJobs.Lookup.NotFound -> if (job === unnamed) lost = true else outcomes += IppJobs.CancelOutcome.Finished(null)
                IppJobs.Lookup.NoAnswer -> {
                    outcomes += IppJobs.CancelOutcome.NoAnswer
                    away = true
                }
            }
        }
        // Sheets out, over all the parts: a part that finished counts whole when the printer
        // doesn't say; a part it cancelled without saying makes the count unknown, unless the
        // job went in parts, where it most likely stopped before its one sheet.
        var sheets: Int? = 0
        for (o in outcomes) {
            val s = when (o) {
                is IppJobs.CancelOutcome.Stopped -> o.info?.sheetsDone(twoSided) ?: if (perJob != null) 0 else null
                is IppJobs.CancelOutcome.Finished -> o.info?.sheetsDone(twoSided) ?: perJob
                else -> 0
            }
            sheets = if (sheets == null || s == null) null else sheets + s
        }
        val refused = outcomes.filterIsInstance<IppJobs.CancelOutcome.Refused>().firstOrNull()
        val kind = when {
            outcomes.any { it == IppJobs.CancelOutcome.NoAnswer } -> StopReport.Kind.NO_ANSWER
            refused != null -> StopReport.Kind.REFUSED
            outcomes.any { it == IppJobs.CancelOutcome.NotPossible } -> StopReport.Kind.NOT_POSSIBLE
            outcomes.any { it is IppJobs.CancelOutcome.Stopped } -> StopReport.Kind.STOPPED
            lost -> StopReport.Kind.STOPPED_SENDING
            else -> StopReport.Kind.FINISHED
        }
        return StopReport(kind, sheetsDone = sheets, why = refused?.why)
    }

    /**
     * After Cancel print: stops at the printer what [control] sent, and says what happened, for its
     * [JobControl.scope]. Blocking: off the main thread.
     */
    fun result(control: JobControl): PrintResult {
        val scope = control.scope
        val report = stop(control.printerJobs(), control.unnamed(), scope.perJob, control.anonymous(), scope.twoSided)
        val message = report.message(scope.part, scope.sheets)
        Log.i(TAG, "cancelled: $report -> $message")
        // The printer had finished it when Cancel reached it: it printed, and says so.
        return if (report.printedAnyway(scope.part)) {
            PrintResult.Success(if (scope.part == StopPart.SIDE_TWO) "Both sides printed on ${scope.printer}." else message, printed = true)
        } else PrintResult.Cancelled(message)
    }
}

/** The ongoing notification's and the Live Update's Cancel button. Works with PrintJet closed. */
class CancelReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_CANCEL) return
        val id = intent.getLongExtra(EXTRA_JOB, 0L).takeIf { it != 0L } ?: return
        val result: PendingResult? = goAsync()
        val app = context.applicationContext
        // Cancel at the turn-over writes the history and deletes side 2's files: off the main thread.
        Thread {
            try {
                Log.i("PrintJet", "Cancel from the notification: job $id -> ${PrintJobs.cancel(app, id)}")
            } finally {
                result?.finish()
            }
        }.start()
    }

    companion object {
        const val ACTION_CANCEL = "app.printjet.action.CANCEL_JOB"
        const val EXTRA_JOB = "app.printjet.extra.JOB"
    }
}
