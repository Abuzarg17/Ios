package app.printjet

import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.app.ServiceCompat
import app.printjet.files.Library
import app.printjet.lock.isPrivate
import app.printjet.widget.PrinterWidgets
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Runs print jobs in the background, so a job carries on when PrintJet is closed.
 *
 * It is a foreground service of type connectedDevice: Android 14+ asks every foreground service
 * for a type, and connectedDevice is the one for "interactions with external devices that
 * require a Bluetooth, NFC, IR, USB, or network connection", which a Wi-Fi printer is. Its
 * prerequisite permission is one PrintJet already holds (CHANGE_WIFI_MULTICAST_STATE, for
 * printer discovery). dataSync was the other candidate, but it is meant for moving data to and
 * from the cloud and Android 15 caps it at 6 hours a day; shortService stops after 3 minutes,
 * too short for a big raster job on a slow printer.
 *
 * Plain service rather than WorkManager: a job must never run twice. WorkManager re-runs work
 * that was interrupted, which would print the document again.
 */
class PrintJobService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    /** Jobs running in this service, and its newest start. Main thread only. */
    private var jobs = 0
    private var lastStartId = 0

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        JobNotifications.ensureChannels(this)
        if (intent?.action == ACTION_PRINT_BACKS) return startBacks(intent)
        val request = if (intent?.action == ACTION_PRINT) PrintJobs.take() else null
        val job = PrintJobs.state.value?.takeIf { request != null && it.id == request.id }
        // startForegroundService() must be followed by startForeground(), even with nothing to do.
        goForeground(job)
        if (request == null || job == null) {
            main.post(::stopIfIdle)
            return START_NOT_STICKY
        }
        jobs++
        scope.launch {
            try {
                run(request, job)
            } finally {
                finish()
            }
        }
        // If Android ever kills the service mid-job, don't restart it: that would print twice.
        return START_NOT_STICKY
    }

    /**
     * The foreground notification for [job], or, for a start with nothing to do (a second tap on
     * "Print side 2"), the job already running here, so its progress stays on screen.
     */
    private fun goForeground(job: JobState?) {
        val shown = job ?: PrintJobs.state.value?.takeIf { jobs > 0 }
        ServiceCompat.startForeground(
            this, JobNotifications.ID_ONGOING,
            if (shown != null) JobNotifications.ongoing(this, shown) else JobNotifications.starting(this),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        )
    }

    /** Two-sided by hand: "Print side 2", from the app or the notification's button. */
    private fun startBacks(intent: Intent): Int {
        val pending = ManualDuplex.current(this)
        val id = intent.getLongExtra(EXTRA_JOB, 0L).takeIf { it != 0L }
        if (id == null && pending != null && Library.of(this).tree.isPrivate(pending)) {
            // From a notification that is older than the document's PIN: nobody has entered that. The new one opens PrintJet for it.
            goForeground(null)
            if (!PrintJobs.busy) getSystemService(NotificationManager::class.java).notify(JobNotifications.ID_RESULT, JobNotifications.turnOver(this, pending))
            main.post(::stopIfIdle)
            return START_NOT_STICKY
        }
        val job = pending?.let { PrintJobs.claimBacks(it, id) }
        goForeground(job)
        if (pending == null || job == null) {
            // The app set up this side 2, but it was skipped in the meantime (Skip in the
            // notification): end it, so the job screen doesn't wait on it for ever.
            if (pending == null && id != null) PrintJobs.update(id, JobStage.Done(PrintResult.Failure("Side 2 was skipped, so nothing was sent."), 0))
            main.post(::stopIfIdle)
            return START_NOT_STICKY
        }
        getSystemService(NotificationManager::class.java).cancel(JobNotifications.ID_RESULT)
        jobs++
        scope.launch {
            try {
                runBacks(pending, job)
            } finally {
                finish()
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun runBacks(p: PendingBacks, job: JobState) {
        val nm = getSystemService(NotificationManager::class.java)
        val control = PrintJobs.control(job.id) ?: JobControl()
        val ended = AtomicBoolean(false)
        val (onStage, reached) = progress(nm, job, control, ended)
        val cancelling = showCancelling(nm, job, control, ended)
        try {
            val widgets = !p.demo
            if (widgets) PrinterWidgets.onJob(this, job)
            val sent = try {
                if (p.demo) demoRun(0, StopPart.SIDE_TWO, control, onStage) else PrintRunner.sendBacks(p, control, onStage)
            } catch (e: Exception) {
                Log.w(TAG, "side 2 crashed", e)
                PrintResult.Failure("Couldn't print side 2: ${e.message ?: e.javaClass.simpleName}")
            }
            val lost = sent is PrintResult.Failure && p.files.any { !java.io.File(it).isFile } && !p.demo
            // Out, lost or cancelled: nothing is kept for later (a cancelled side 2 isn't wanted).
            if (sent !is PrintResult.Failure || lost) ManualDuplex.drop(this, p.jobId)
            // The printer has side 2: follow it while it prints, with Cancel print still there.
            val watched = if (sent is PrintResult.Success && !p.demo) PrintRunner.watch(control, sent, onStage) else sent
            val result = when (watched) {
                is PrintResult.Success -> PrintResult.Success("Both sides printed on ${p.printerName}.", printed = watched.printed)
                is PrintResult.Cancelled -> watched
                is PrintResult.Failure -> if (lost || sent is PrintResult.Success) watched
                    else PrintResult.Failure(watched.message + " Side 2 is kept, so you can try again.")
            }
            Log.i(TAG, "side 2 finished: $result")
            ended.set(true)
            PrintStore(this).addHistory(
                HistoryEntry(
                    title = p.title, pages = p.pages, printer = p.printerName, time = System.currentTimeMillis(),
                    ok = result is PrintResult.Success, message = result.message, from = p.from
                )
            )
            val kept = result is PrintResult.Failure && !lost && sent !is PrintResult.Success
            nm.notify(JobNotifications.ID_RESULT, JobNotifications.result(this, job, result, retrySide2 = kept))
            // A job a new one took over from leaves the widgets to the new one.
            if (widgets && !control.released) PrinterWidgets.onJob(this, job.copy(stage = JobStage.Done(result)))
            PrintJobs.update(job.id, JobStage.Done(result, if (p.demo) 2 else reached()))
        } finally {
            cancelling.close()
            PrintJobs.ended(job.id)
        }
    }

    /**
     * Posts each stage to the job state and the ongoing notification; the second value is the
     * furthest step. After Cancel print the job only winds down, so later stages are dropped: the
     * screen and the notification say "Cancelling…" until it ends.
     */
    private fun progress(
        nm: NotificationManager,
        job: JobState,
        control: JobControl,
        ended: AtomicBoolean
    ): Pair<(JobStage) -> Unit, () -> Int> {
        var reached = 0
        val lock = Any()
        var lastPosted = 0L
        var lastKind: Class<*>? = null
        // The newest stage held back by the rate limit, posted when the limit allows.
        var held: JobStage? = null
        fun post(stage: JobStage) {
            lastKind = stage.javaClass
            lastPosted = SystemClock.elapsedRealtime()
            // A job a new one took over from (still printing) leaves the notification to the new one.
            if (control.cancelled || ended.get() || PrintJobs.state.value?.id != job.id) return
            nm.notify(JobNotifications.ID_ONGOING, JobNotifications.ongoing(this, job.copy(stage = stage)))
        }
        val onStage = { stage: JobStage ->
            if (!control.cancelled) {
                reached = maxOf(reached, stepOf(stage))
                PrintJobs.update(job.id, stage)
                // Android drops updates past a few a second; post each new step and then ~3 a second.
                synchronized(lock) {
                    val wait = 300 - (SystemClock.elapsedRealtime() - lastPosted)
                    if (stage.javaClass != lastKind || wait <= 0) {
                        held = null
                        post(stage)
                    } else {
                        // Held back, not dropped: the printer's sheet count may not change again for a while.
                        if (held == null) main.postDelayed({ synchronized(lock) { held?.let { held = null; post(it) } } }, wait)
                        held = stage
                    }
                }
            }
        }
        return onStage to { reached }
    }

    /**
     * The ongoing notification says "Cancelling…" (without its Cancel button) as soon as Cancel
     * print is pressed, until the job has [ended]. Close it when the job is done.
     */
    private fun showCancelling(nm: NotificationManager, job: JobState, control: JobControl, ended: AtomicBoolean): AutoCloseable =
        control.listen {
            main.post {
                val now = PrintJobs.state.value
                if (!ended.get() && now?.id == job.id) {
                    nm.notify(JobNotifications.ID_ONGOING, JobNotifications.ongoing(this, now.copy(cancelling = true)))
                }
            }
        }

    private suspend fun run(request: PrintJobs.Request, job: JobState) {
        val nm = getSystemService(NotificationManager::class.java)
        val control = PrintJobs.control(request.id) ?: JobControl()
        val ended = AtomicBoolean(false)
        val (onStage, reached) = progress(nm, job, control, ended)
        val cancelling = showCancelling(nm, job, control, ended)
        try {
            var backs: PendingBacks? = null
            // Side 2 is kept under this job's id (the runner names it after its own folder), so
            // Skip, from the notification, Home or the job screen, ends this job.
            val keep = { p: PendingBacks -> val mine = p.copy(jobId = request.id); ManualDuplex.keep(this, mine); backs = mine }
            // Demo jobs send nothing, so the widgets never show them ("Printed" would be untrue).
            val widgets = !request.printer.isDemo
            if (widgets) PrinterWidgets.onJob(this, job)
            var result = try {
                if (request.printer.isDemo) demoJob(request, keep, control, onStage)
                else PrintRunner.run(this, request.printer, request.doc, request.pages, request.settings, keep, control, onStage)
            } catch (e: Exception) {
                Log.w(TAG, "job crashed", e)
                PrintResult.Failure("Couldn't print: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                request.doc.close()
            }
            Log.i(TAG, "print finished: $result")
            val waiting = backs
            if (waiting != null) {
                if (result is PrintResult.Success && !control.cancelled) {
                    // Side 1 is out. The service stops; side 2 waits for the stack, from the
                    // notification's buttons, the job screen or Home.
                    nm.notify(JobNotifications.ID_RESULT, JobNotifications.turnOver(this, waiting))
                    if (PrintJobs.turnOver(request.id, waiting.sheets)) {
                        ended.set(true)
                        if (widgets) PrinterWidgets.onJob(this, job.copy(stage = JobStage.TurnOver(waiting.sheets)))
                        return
                    }
                    // Cancel print came as side 1 finished sending.
                    nm.cancel(JobNotifications.ID_RESULT)
                }
                // Cancelled with side 2 already kept: nobody will print it, and side 1 is stopped.
                ManualDuplex.drop(this, request.id)
                if (result is PrintResult.Success) result = PrinterStop.result(control)
            }
            // The printer has the job: follow it while it prints, with Cancel print still there.
            if (!request.printer.isDemo) result = PrintRunner.watch(control, result, onStage)
            Log.i(TAG, "job finished: $result")
            ended.set(true)
            PrintStore(this).addHistory(
                HistoryEntry(
                    title = request.doc.jobTitle,
                    pages = request.pages.size * request.settings.copies,
                    printer = request.printer.displayName,
                    time = System.currentTimeMillis(),
                    ok = result is PrintResult.Success,
                    message = result.message,
                    from = request.doc.from.map { it.id }
                )
            )
            nm.notify(JobNotifications.ID_RESULT, JobNotifications.result(this, job, result))
            // A job a new one took over from leaves the widgets to the new one.
            if (widgets && !control.released) PrinterWidgets.onJob(this, job.copy(stage = JobStage.Done(result)))
            PrintJobs.update(request.id, JobStage.Done(result, if (request.printer.isDemo) 2 else reached()))
        } finally {
            cancelling.close()
            PrintJobs.ended(request.id)
        }
    }

    /** A job ended, however it ended. */
    private fun finish() {
        main.post {
            jobs--
            stopIfIdle()
        }
    }

    /**
     * Stops once no job runs here. stopSelf(startId) only stops when no newer start has come in,
     * so a start still on its way (a new job queued as this one ends) keeps the service alive.
     */
    private fun stopIfIdle() {
        if (jobs > 0) return
        // A new job may already be queued for this service; leave its notification alone.
        if (!PrintJobs.running) ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf(lastStartId)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    /** A demo job: the real layout (so two-sided by hand stops to turn over), nothing sent. */
    private suspend fun demoJob(request: PrintJobs.Request, keep: (PendingBacks) -> Unit, control: JobControl, onStage: (JobStage) -> Unit): PrintResult {
        val duplex = request.printer.duplex == true
        val plan = PrintRunner.plan(request.doc, request.pages, request.settings, null, duplex, null)
        val result = demoRun(plan.passes[0].size, if (plan.isManual) StopPart.SIDE_ONE else StopPart.WHOLE, control, onStage)
        if (plan.isManual && result is PrintResult.Success) {
            keep(
                PendingBacks(
                    jobId = request.id, title = request.doc.jobTitle, printerKey = request.printer.key,
                    printerName = request.printer.displayName, httpUrl = "", printerUri = "", mime = "", files = emptyList(),
                    options = JobOptions(), sheets = plan.passes[0].size, pages = plan.faces.sumOf { it.placements.size },
                    flip = if (request.settings.layout == Layout.BOOKLET) FlipEdge.SHORT else request.settings.flip,
                    booklet = request.settings.layout == Layout.BOOKLET, demo = true, from = request.doc.from.map { it.id }
                )
            )
        }
        return result
    }

    /** Demo printers walk through the same stages without touching the network, and stop for Cancel print. */
    private suspend fun demoRun(pages: Int, part: StopPart, control: JobControl, onStage: (JobStage) -> Unit): PrintResult {
        val cancelled = PrintResult.Cancelled(StopReport(StopReport.Kind.NOTHING_SENT).message(part, null))
        onStage(JobStage.Connecting)
        delay(400)
        for (n in 1..pages.coerceAtLeast(0)) {
            if (control.cancelled) return cancelled
            onStage(JobStage.Preparing(n, pages))
            delay(300)
        }
        for (p in 0..100 step 5) {
            if (control.cancelled) return cancelled
            onStage(JobStage.Sending(p))
            delay(40)
        }
        if (control.cancelled) return cancelled
        return PrintResult.Success("Demo printer: nothing was sent. Turn off demo printers to print for real.")
    }

    companion object {
        private const val TAG = "PrintJet"
        const val ACTION_PRINT = "app.printjet.action.PRINT"
        const val ACTION_PRINT_BACKS = "app.printjet.action.PRINT_SIDE_2"
        const val EXTRA_JOB = "app.printjet.extra.JOB"

        /** The job screen's checklist step: 0 connect, 1 prepare, 2 send, 3 print. */
        fun stepOf(stage: JobStage) = when (stage) {
            JobStage.Connecting -> 0
            is JobStage.Preparing -> 1
            is JobStage.Sending -> 2
            is JobStage.Printing -> 3
            is JobStage.TurnOver -> 2
            is JobStage.Done -> stage.reached
        }
    }
}
