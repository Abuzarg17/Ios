package app.printjet

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import app.printjet.widget.PrinterWidgets
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Side 2 of a two-sided-by-hand job, ready to send once the stack is turned over. Kept on disk
 * (files in filesDir, this record in SharedPreferences), so "Print side 2" works from the
 * notification or Home after Android has closed PrintJet.
 */
data class PendingBacks(
    val jobId: Long,
    val title: String,
    val printerKey: String,
    val printerName: String,
    /** Where side 1 went; side 2 goes to the same queue. */
    val httpUrl: String,
    val printerUri: String,
    val mime: String,
    val files: List<String>,
    val options: JobOptions,
    /** Sheets in the stack to turn over. */
    val sheets: Int,
    /** Pages on both sides, for the activity list. */
    val pages: Int,
    val flip: FlipEdge,
    val booklet: Boolean,
    /** Demo printers walk through the steps without sending anything. */
    val demo: Boolean = false,
    /** The job-ids side 1 got from the printer, so Cancel print at the turn-over can stop it. */
    val sideOneJobs: List<Int> = emptyList(),
    /** Side 1 went by Create-Job and Send-Document; side 2 goes the same way. */
    val createJob: Boolean = false,
    /** The documents of My files it was made from, by their ids: if they get a PIN later, the title goes too. */
    val from: List<String> = emptyList()
) {
    fun toJson(): String = JSONObject()
        .put("jobId", jobId).put("title", title).put("printerKey", printerKey).put("printerName", printerName)
        .put("httpUrl", httpUrl).put("printerUri", printerUri).put("mime", mime)
        .put("files", JSONArray(files))
        .put("options", optionsJson(options))
        .put("sheets", sheets).put("pages", pages).put("flip", flip.name).put("booklet", booklet).put("demo", demo)
        .put("sideOneJobs", JSONArray(sideOneJobs)).put("createJob", createJob).put("from", JSONArray(from))
        .toString()

    companion object {
        fun fromJson(text: String?): PendingBacks? {
            if (text.isNullOrBlank()) return null
            return runCatching {
                val o = JSONObject(text)
                val files = o.getJSONArray("files")
                PendingBacks(
                    jobId = o.getLong("jobId"),
                    title = o.getString("title"),
                    printerKey = o.optString("printerKey"),
                    printerName = o.getString("printerName"),
                    httpUrl = o.getString("httpUrl"),
                    printerUri = o.getString("printerUri"),
                    mime = o.getString("mime"),
                    files = (0 until files.length()).map { files.getString(it) },
                    options = optionsFrom(o.getJSONObject("options")),
                    sheets = o.getInt("sheets"),
                    pages = o.getInt("pages"),
                    flip = runCatching { FlipEdge.valueOf(o.getString("flip")) }.getOrDefault(FlipEdge.LONG),
                    booklet = o.optBoolean("booklet"),
                    demo = o.optBoolean("demo"),
                    // Kept by 0.8 and earlier without these: nothing to cancel, Print-Job.
                    sideOneJobs = o.optJSONArray("sideOneJobs")?.let { a -> (0 until a.length()).map { a.getInt(it) } }.orEmpty(),
                    createJob = o.optBoolean("createJob"),
                    from = o.optJSONArray("from")?.let { a -> (0 until a.length()).map(a::getString) }.orEmpty()
                )
            }.getOrNull()
        }

        private fun optionsJson(j: JobOptions) = JSONObject().apply {
            put("copies", j.copies)
            j.color?.let { put("color", it) }
            j.sides?.let { put("sides", it.name) }
            j.media?.let { put("media", it) }
            j.mediaType?.let { put("mediaType", it) }
            j.mediaSize?.let { put("mediaW", it.first); put("mediaH", it.second) }
            j.quality?.let { put("quality", it) }
            j.documentHandling?.let { put("documentHandling", it) }
            j.colorModeKeyword?.let { put("colorModeKeyword", it) }
            j.scaling?.let { put("scaling", it) }
        }

        private fun optionsFrom(o: JSONObject) = JobOptions(
            copies = o.optInt("copies", 1),
            color = if (o.has("color")) o.getBoolean("color") else null,
            sides = o.optString("sides").takeIf { it.isNotEmpty() }?.let { n -> Sides.entries.firstOrNull { it.name == n } },
            media = o.optString("media").takeIf { it.isNotEmpty() },
            mediaType = o.optString("mediaType").takeIf { it.isNotEmpty() },
            mediaSize = if (o.has("mediaW") && o.has("mediaH")) o.getInt("mediaW") to o.getInt("mediaH") else null,
            quality = if (o.has("quality")) o.getInt("quality") else null,
            documentHandling = o.optString("documentHandling").takeIf { it.isNotEmpty() },
            colorModeKeyword = o.optString("colorModeKeyword").takeIf { it.isNotEmpty() },
            scaling = o.optString("scaling").takeIf { it.isNotEmpty() }
        )
    }
}

/**
 * Two-sided printing by hand: holds the waiting side 2, and the two answers to "Turn the stack
 * over": Print side 2, or Skip. The job screen, the Home card and the notification's buttons all
 * come here.
 */
object ManualDuplex {

    private const val PREFS = "printjet-backs"
    private const val KEY = "pending"

    private val _pending = MutableStateFlow<PendingBacks?>(null)
    @Volatile private var loaded = false

    /** The waiting side 2, read from disk on first use. */
    fun pending(context: Context): StateFlow<PendingBacks?> {
        load(context)
        return _pending.asStateFlow()
    }

    fun current(context: Context): PendingBacks? = pending(context).value

    @Synchronized
    private fun load(context: Context) {
        if (loaded) return
        val p = PendingBacks.fromJson(prefs(context).getString(KEY, null))
        // Files gone (cleared storage): nothing can be sent.
        _pending.value = p?.takeIf { it.demo || it.files.all { f -> File(f).isFile } }
        if (p != null && _pending.value == null) clear(context)
        // Side 2 made by an earlier run that ended before side 1 was sent (the process was
        // killed): nobody will print it.
        val keepDir = _pending.value?.files?.firstOrNull()?.let { File(it).parentFile }
        root(context).listFiles()?.filter { it != keepDir && it !in madeHere }?.forEach { it.deleteRecursively() }
        loaded = true
    }

    /** Side-2 folders made in this process, which a job may still be filling. */
    private val madeHere = java.util.Collections.synchronizedSet(HashSet<File>())

    /** Test hook: forget what is in memory, as a new process would. */
    internal fun forget() {
        loaded = false
        _pending.value = null
        madeHere.clear()
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun root(context: Context) = File(context.filesDir, "pending-backs")

    /** A folder for side 2 of job [id]. Older ones go when a side 2 is kept with [keep]. */
    fun newDir(context: Context, id: Long): File = File(root(context), id.toString()).apply { mkdirs(); madeHere += this }

    /** Keeps [p] until it is printed or skipped; replaces any older side 2. */
    @Synchronized
    fun keep(context: Context, p: PendingBacks) {
        load(context)
        val keepDir = p.files.firstOrNull()?.let { File(it).parentFile }
        root(context).listFiles()?.filter { it != keepDir }?.forEach { it.deleteRecursively() }
        // commit(), not apply(): the process may be gone before an apply() is written.
        prefs(context).edit().putString(KEY, p.toJson()).commit()
        _pending.value = p
    }

    /** Keeps [p] in the place of the same job's side 2; false if that no longer waits. */
    @Synchronized
    fun replace(context: Context, p: PendingBacks): Boolean {
        if (current(context)?.jobId != p.jobId) return false
        keep(context, p)
        return true
    }

    @Synchronized
    fun clear(context: Context) {
        prefs(context).edit().remove(KEY).commit()
        root(context).deleteRecursively()
        _pending.value = null
    }

    /** Drops side 2 of job [jobId] (cancelled), leaving another job's side 2 alone. */
    @Synchronized
    fun drop(context: Context, jobId: Long) {
        if (current(context)?.jobId == jobId) clear(context)
    }

    /** Starts sending side 2 in [PrintJobService]. False when nothing is waiting or another job runs. */
    fun printSide2(context: Context): Boolean {
        if (current(context) == null) return false
        return PrintJobs.startBacks(context)
    }

    /** Keeps side 1 only. */
    fun skip(context: Context) {
        val p = current(context) ?: return
        if (PrintJobs.busy) return
        clear(context)
        context.getSystemService(NotificationManager::class.java)?.cancel(JobNotifications.ID_RESULT)
        val message = "Printed the first side only."
        PrintStore(context).addHistory(
            HistoryEntry(p.title, p.sheets, p.printerName, System.currentTimeMillis(), ok = true, message = message, from = p.from)
        )
        PrintJobs.finishTurnOver(p.jobId, PrintResult.Success(message))
        // Demo jobs send nothing, so the widgets never show them.
        if (!p.demo) PrinterWidgets.onSideTwoSkipped(context, p.title, p.from)
        Log.i("PrintJet", "side 2 of '${p.title}' skipped")
    }

    /**
     * Cancel print while the stack waits to be turned over ([jobId]): side 2 is dropped, and side 1
     * is cancelled at the printer if it is still printing. Blocking (network): off the main thread.
     */
    fun cancelWaiting(context: Context, jobId: Long) {
        val p = current(context)?.takeIf { it.jobId == jobId }
        var message = "Side 2 won't print."
        if (p != null) {
            clear(context)
            context.getSystemService(NotificationManager::class.java)?.cancel(JobNotifications.ID_RESULT)
            val report = if (p.demo || p.sideOneJobs.isEmpty()) StopReport(StopReport.Kind.NOTHING_SENT)
            else PrinterStop.stop(
                p.sideOneJobs.map { PrinterJob(p.httpUrl, p.printerUri, it, p.title) }, null,
                perJob = if (p.sideOneJobs.size > 1) 1 else null
            )
            message = report.message(StopPart.TURN_OVER, p.sheets)
            PrintStore(context).addHistory(
                HistoryEntry(p.title, p.sheets, p.printerName, System.currentTimeMillis(), ok = false, message = message, from = p.from)
            )
            // Demo jobs send nothing, so the widgets never show them.
            if (!p.demo) PrinterWidgets.onJob(context, JobState(jobId, p.title, p.printerName, JobStage.Done(PrintResult.Cancelled(message)), from = p.from))
            Log.i("PrintJet", "'${p.title}' cancelled at the turn-over: $message")
        }
        PrintJobs.finishTurnOver(jobId, PrintResult.Cancelled(message))
    }

    /**
     * What to do with the stack, in steps, for the job screen and the notification.
     *
     * The stack is always turned left-to-right. Binding on the short edge (and booklets) is
     * already in side 2: those backs are drawn turned 180° ([Imposition.plan]). Turning the stack
     * top-to-bottom as well would turn them a second time, giving long-edge binding.
     */
    fun steps(p: PendingBacks): List<String> = listOf(
        when (p.sheets) {
            1 -> "Wait until the sheet has come out."
            2 -> "Wait until both sheets have come out."
            else -> "Wait until all ${p.sheets} sheets have come out."
        },
        "Pick up the stack without changing its order.",
        "Turn it over left-to-right, like a page in a book.",
        "Put it back in the paper tray the way you load blank paper, then tap Print side 2."
    )
}

/** The notification's Skip button. */
class BacksReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_SKIP) return
        // Skipping writes the history and deletes side 2's files: keep that off the main thread.
        val result: PendingResult? = goAsync()
        val app = context.applicationContext
        Thread {
            try {
                ManualDuplex.skip(app)
            } finally {
                result?.finish()
            }
        }.start()
    }

    companion object {
        const val ACTION_SKIP = "app.printjet.action.SKIP_SIDE_2"
    }
}
