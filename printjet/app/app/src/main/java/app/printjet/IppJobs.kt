package app.printjet

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException

/** A job a printer created for PrintJet: where it is and the job-id it gave (what Cancel-Job names). */
data class PrinterJob(val httpUrl: String, val printerUri: String, val id: Int, val name: String)

/** Where a job is going whose job-id the printer hasn't given yet (a Print-Job or Create-Job in flight). */
data class UnnamedJob(val httpUrl: String, val printerUri: String, val name: String)

/** What the printer said about one job (Get-Jobs, Get-Job-Attributes). */
data class JobInfo(
    val id: Int?,
    val name: String?,
    val user: String?,
    /** job-state: 3 pending, 4 held, 5 processing, 6 stopped, 7 canceled, 8 aborted, 9 completed. */
    val state: Int?,
    /** job-media-sheets-completed, or null when the printer doesn't count sheets. */
    val sheets: Int?,
    /** job-impressions-completed (sides printed), or null. */
    val impressions: Int?
) {
    /** canceled, aborted or completed: nothing more will come out. */
    val finished: Boolean get() = state != null && state >= JOB_CANCELED

    /**
     * Sheets that came out: job-media-sheets-completed, or else the sides printed, halved for a
     * job the printer prints on both sides. Null when the printer counts neither.
     */
    fun sheetsDone(twoSided: Boolean = false): Int? = sheets ?: impressions?.let { if (twoSided) (it + 1) / 2 else it }

    companion object {
        const val JOB_PROCESSING_STOPPED = 6
        const val JOB_CANCELED = 7
        const val JOB_ABORTED = 8
        const val JOB_COMPLETED = 9
    }
}

/**
 * The IPP operations around a job (RFC 8011): Create-Job and Send-Document, so the job-id is known
 * before the pages go out, then Cancel-Job, Get-Jobs and Get-Job-Attributes for Cancel print and
 * for following the job while the printer prints it.
 */
object IppJobs {

    const val OP_PRINT_JOB = 0x0002
    const val OP_CREATE_JOB = 0x0005
    const val OP_SEND_DOCUMENT = 0x0006
    const val OP_CANCEL_JOB = 0x0008
    const val OP_GET_JOB_ATTRIBUTES = 0x0009
    const val OP_GET_JOBS = 0x000A

    /** client-error-not-possible: Cancel-Job on a job that is already canceled, aborted or completed. */
    const val STATUS_NOT_POSSIBLE = 0x0404
    /** client-error-not-found: the printer no longer knows the job. */
    const val STATUS_NOT_FOUND = 0x0406
    const val STATUS_OPERATION_NOT_SUPPORTED = 0x0501
    const val STATUS_VERSION_NOT_SUPPORTED = 0x0503

    /** The name PrintJet sends as requesting-user-name, and looks for in Get-Jobs. */
    const val USER = "PrintJet"

    /**
     * Send-Document (RFC 8011 §4.3.1): the target (printer-uri, job-id) right after the charset and
     * language, then requesting-user-name, the format and last-document; the document follows.
     */
    fun sendDocumentRequest(version: Int, printerUri: String, jobId: Int, mime: String): ByteArray =
        Writer(OP_SEND_DOCUMENT, version)
            .string(TAG_URI, "printer-uri", printerUri)
            .integer("job-id", jobId)
            .string(TAG_NAME, "requesting-user-name", USER)
            .string(TAG_MIME, "document-format", mime)
            .boolean("last-document", true)
            .end()

    /** Cancel-Job (RFC 8011 §4.3.3), as the user who sent the job. */
    fun cancelJobRequest(version: Int, printerUri: String, jobId: Int): ByteArray =
        Writer(OP_CANCEL_JOB, version)
            .string(TAG_URI, "printer-uri", printerUri)
            .integer("job-id", jobId)
            .string(TAG_NAME, "requesting-user-name", USER)
            .end()

    /**
     * Get-Jobs (RFC 8011 §4.2.6): PrintJet's jobs the printer hasn't finished, to find one whose
     * upload was cut before the printer named it.
     */
    fun getJobsRequest(version: Int, printerUri: String): ByteArray =
        Writer(OP_GET_JOBS, version)
            .string(TAG_URI, "printer-uri", printerUri)
            .string(TAG_NAME, "requesting-user-name", USER)
            .string(TAG_KEYWORD, "which-jobs", "not-completed")
            .boolean("my-jobs", true)
            .keywords("requested-attributes", listOf("job-id", "job-name", "job-state", "job-originating-user-name"))
            .end()

    /** Get-Job-Attributes (RFC 8011 §4.3.4): how far the printer is with one job. */
    fun getJobAttributesRequest(version: Int, printerUri: String, jobId: Int): ByteArray =
        Writer(OP_GET_JOB_ATTRIBUTES, version)
            .string(TAG_URI, "printer-uri", printerUri)
            .integer("job-id", jobId)
            .string(TAG_NAME, "requesting-user-name", USER)
            .keywords(
                "requested-attributes",
                listOf("job-id", "job-state", "job-state-reasons", "job-media-sheets-completed", "job-impressions-completed")
            )
            .end()

    /** The job-id in a Print-Job or Create-Job answer, or null when there is none. */
    fun jobId(body: ByteArray): Int? =
        IppQuery.groups(body).firstOrNull { it.tag == TAG_JOB }?.attributes?.get("job-id")?.firstOrNull()?.toIntOrNull()
            ?: IppQuery.parse(body)["job-id"]?.firstOrNull()?.toIntOrNull()

    /** The jobs in a Get-Jobs answer, one per job group. */
    fun jobs(body: ByteArray): List<JobInfo> =
        IppQuery.groups(body).filter { it.tag == TAG_JOB }.map { info(it.attributes) }

    /** The job in a Get-Job-Attributes answer. */
    fun job(body: ByteArray): JobInfo? =
        IppQuery.groups(body).firstOrNull { it.tag == TAG_JOB }?.attributes?.let(::info)

    private fun info(a: Map<String, List<String>>) = JobInfo(
        id = a["job-id"]?.firstOrNull()?.toIntOrNull(),
        name = a["job-name"]?.firstOrNull(),
        user = a["job-originating-user-name"]?.firstOrNull(),
        state = a["job-state"]?.firstOrNull()?.toIntOrNull(),
        sheets = a["job-media-sheets-completed"]?.firstOrNull()?.toIntOrNull(),
        impressions = a["job-impressions-completed"]?.firstOrNull()?.toIntOrNull()
    )

    /**
     * The newest unfinished job PrintJet sent as [name], from a Get-Jobs answer. Printers may
     * shorten names, so a name that is the start of the other counts. A job that says it is
     * someone else's, or carries another name, is never picked; one with neither a name nor an
     * owner can't be told apart from anyone else's, so it isn't either. Nor is one of [except]:
     * job-ids that belong to other jobs PrintJet sent.
     */
    fun newestJob(jobs: List<JobInfo>, name: String, user: String = USER, except: Set<Int> = emptySet()): Int? =
        jobs.filter { j ->
            val id = j.id ?: return@filter false
            if (id <= 0 || j.finished || id in except) return@filter false
            val owner = j.user.orEmpty()
            if (owner.isNotEmpty() && owner != user) return@filter false
            val jobName = j.name.orEmpty()
            if (jobName.isEmpty()) owner.isNotEmpty()
            else jobName == name || name.startsWith(jobName) || jobName.startsWith(name)
        }.maxOfOrNull { it.id!! }

    // ---- Network calls. Blocking: run them off the main thread. ----

    /** What became of one Cancel-Job. */
    sealed class CancelOutcome {
        /** The printer cancelled the job; [info] is how far it got, when it says. */
        data class Stopped(val info: JobInfo?) : CancelOutcome()
        /** The printer had already finished it (completed, or gone from its list). */
        data class Finished(val info: JobInfo?) : CancelOutcome()
        /** The job is still going, but the printer says it can't be cancelled now. */
        data object NotPossible : CancelOutcome()
        /** The printer turned the request down: [why] in words. */
        data class Refused(val why: String) : CancelOutcome()
        /** No answer: the printer is off the network or asleep. */
        data object NoAnswer : CancelOutcome()
    }

    /**
     * Cancel-Job for [job]. client-error-not-possible and not-found are the normal answer for a
     * job that has already finished, so they are not errors: the job's state says which it was.
     */
    fun cancel(job: PrinterJob, connectMs: Int = 3_000, readMs: Int = 8_000): CancelOutcome {
        val r = try {
            request(job.httpUrl, connectMs, readMs) { v -> cancelJobRequest(v, job.printerUri, job.id) }
        } catch (e: IOException) {
            return CancelOutcome.NoAnswer
        }
        return when {
            r.httpCode != 200 -> CancelOutcome.Refused("HTTP ${r.httpCode}")
            r.status in 0..0x00FF -> CancelOutcome.Stopped(attributes(job, connectMs, readMs))
            r.status == STATUS_NOT_POSSIBLE || r.status == STATUS_NOT_FOUND -> {
                val now = attributes(job, connectMs, readMs)
                when {
                    // Gone from the printer's list: finished long enough ago to be forgotten.
                    r.status == STATUS_NOT_FOUND && now?.state == null -> CancelOutcome.Finished(null)
                    now?.state == JobInfo.JOB_COMPLETED -> CancelOutcome.Finished(now)
                    now?.state == JobInfo.JOB_CANCELED || now?.state == JobInfo.JOB_ABORTED -> CancelOutcome.Stopped(now)
                    else -> CancelOutcome.NotPossible
                }
            }
            else -> CancelOutcome.Refused(IppPrinter.statusName(r.status))
        }
    }

    /** What Get-Jobs found for a job cut before it was named. */
    sealed class Lookup {
        data class Found(val id: Int) : Lookup()
        data object NotFound : Lookup()
        data object NoAnswer : Lookup()
    }

    /**
     * Get-Jobs: PrintJet's newest unfinished job named like [job], never one the printer named for
     * another of PrintJet's jobs (the same document sent before and still printing).
     */
    fun find(job: UnnamedJob, connectMs: Int = 3_000, readMs: Int = 8_000): Lookup {
        val r = try {
            request(job.httpUrl, connectMs, readMs) { v -> getJobsRequest(v, job.printerUri) }
        } catch (e: IOException) {
            return Lookup.NoAnswer
        }
        if (r.httpCode != 200 || r.status !in 0..0x00FF) return Lookup.NotFound
        return newestJob(jobs(r.body), job.name, except = namedAt(job.httpUrl))?.let { Lookup.Found(it) } ?: Lookup.NotFound
    }

    /**
     * The job-ids printers gave PrintJet's jobs (the latest [NAMED_KEPT]), with the printer's
     * address. Each belongs to a job that knows its id and cancels it by that id, so a job looked
     * for by name ([find]) is never one of them.
     */
    private val named = LinkedHashSet<Pair<String, Int>>()

    /** The printer named [job] for one of PrintJet's jobs. */
    fun named(job: PrinterJob) {
        synchronized(named) {
            named += job.httpUrl to job.id
            if (named.size > NAMED_KEPT) named.remove(named.first())
        }
    }

    private fun namedAt(httpUrl: String): Set<Int> =
        synchronized(named) { named.filter { it.first == httpUrl }.mapTo(HashSet()) { it.second } }

    /** Test hook: forget the job-ids printers gave. */
    internal fun forgetNamed() {
        synchronized(named) { named.clear() }
    }

    /** Get-Job-Attributes for [job], or null when the printer doesn't answer or doesn't know it. */
    fun attributes(job: PrinterJob, connectMs: Int = 3_000, readMs: Int = 5_000): JobInfo? = try {
        val r = request(job.httpUrl, connectMs, readMs) { v -> getJobAttributesRequest(v, job.printerUri, job.id) }
        if (r.httpCode == 200 && r.status in 0..0x00FF) job(r.body) else null
    } catch (e: IOException) {
        null
    }

    /**
     * Get-Job-Attributes for following a job: the answer, [Followed.Unknown] when the printer
     * can't say (operation not supported, job not found), or [Followed.NoAnswer].
     */
    sealed class Followed {
        data class Known(val info: JobInfo) : Followed()
        data object Unknown : Followed()
        data object NoAnswer : Followed()
    }

    /**
     * [control]: the job's Cancel print closes the connection at once, so a printer that has gone
     * quiet doesn't hold Cancel up; this then throws [JobCancelledException].
     */
    fun follow(job: PrinterJob, connectMs: Int = 2_000, readMs: Int = 4_000, control: JobControl? = null): Followed = try {
        val r = request(job.httpUrl, connectMs, readMs, control) { v -> getJobAttributesRequest(v, job.printerUri, job.id) }
        val info = if (r.httpCode == 200 && r.status in 0..0x00FF) job(r.body) else null
        if (info != null) Followed.Known(info) else Followed.Unknown
    } catch (e: IOException) {
        control?.throwIfCancelled()
        Followed.NoAnswer
    }

    /** One small request, at IPP/1.1 and again at 2.0 for a printer that only speaks 2.0. */
    private fun request(
        url: String,
        connectMs: Int,
        readMs: Int,
        control: JobControl? = null,
        body: (version: Int) -> ByteArray
    ): IppPrinter.IppResponse {
        val first = IppPrinter.post(url, body(0x0101), connectMs, readMs, control)
        if (first.status != STATUS_VERSION_NOT_SUPPORTED) return first
        return IppPrinter.post(url, body(0x0200), connectMs, readMs, control)
    }

    /** Writes one request: the header, the operation group with charset and language, then what's added. */
    internal class Writer(op: Int, version: Int, requestId: Int = 1) {
        private val bytes = ByteArrayOutputStream()
        private val out = DataOutputStream(bytes)

        init {
            out.writeShort(version)
            out.writeShort(op)
            out.writeInt(requestId)
            out.writeByte(TAG_OPERATION)
            string(TAG_CHARSET, "attributes-charset", "utf-8")
            string(TAG_LANGUAGE, "attributes-natural-language", "en")
        }

        fun string(tag: Int, name: String, value: String) = apply { value(tag, name, value.toByteArray(Charsets.UTF_8)) }

        fun integer(name: String, value: Int) = apply {
            value(TAG_INTEGER, name, ByteArray(4) { i -> (value ushr (24 - 8 * i)).toByte() })
        }

        fun boolean(name: String, value: Boolean) = apply { value(TAG_BOOLEAN, name, byteArrayOf(if (value) 1 else 0)) }

        /** A 1setOf keyword: the first value carries the name, the others an empty one. */
        fun keywords(name: String, values: List<String>) = apply {
            values.forEachIndexed { i, v -> string(TAG_KEYWORD, if (i == 0) name else "", v) }
        }

        fun end(): ByteArray {
            out.writeByte(TAG_END)
            out.flush()
            return bytes.toByteArray()
        }

        private fun value(tag: Int, name: String, value: ByteArray) {
            val n = name.toByteArray(Charsets.US_ASCII)
            out.writeByte(tag)
            out.writeShort(n.size)
            out.write(n)
            out.writeShort(value.size)
            out.write(value)
        }
    }

    private const val TAG_OPERATION = 0x01
    private const val TAG_JOB = 0x02
    private const val TAG_END = 0x03
    private const val TAG_INTEGER = 0x21
    private const val TAG_BOOLEAN = 0x22
    private const val TAG_NAME = 0x42
    private const val TAG_KEYWORD = 0x44
    private const val TAG_URI = 0x45
    private const val TAG_CHARSET = 0x47
    private const val TAG_LANGUAGE = 0x48
    private const val TAG_MIME = 0x49
    private const val NAMED_KEPT = 64
}
