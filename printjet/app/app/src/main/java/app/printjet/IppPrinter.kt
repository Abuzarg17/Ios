package app.printjet

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed class PrintResult {
    /** What the job screen, the notification and the activity list say. */
    abstract val message: String

    /** [printed]: the printer said it had finished the job, not only that it took it. */
    data class Success(override val message: String, val printed: Boolean = false) : PrintResult()
    data class Failure(override val message: String) : PrintResult()
    /** Stopped with Cancel print; [message] says what happened at the printer. */
    data class Cancelled(override val message: String) : PrintResult()
}

enum class Sides(val keyword: String) {
    ONE_SIDED("one-sided"),
    LONG_EDGE("two-sided-long-edge"),
    SHORT_EDGE("two-sided-short-edge")
}

/** Job settings sent as IPP job-template attributes. Null means "printer default". */
data class JobOptions(
    val copies: Int = 1,
    val color: Boolean? = null,
    val sides: Sides? = null,
    /** The media keyword. Left out of the request when [mediaType] sends the size in media-col. */
    val media: String? = null,
    /** media-type keyword; sent in media-col together with [mediaSize] (hundredths of a mm). */
    val mediaType: String? = null,
    val mediaSize: Pair<Int, Int>? = null,
    /** print-quality enum: 3 draft, 4 normal, 5 high. */
    val quality: Int? = null,
    /** multiple-document-handling, for collated or uncollated copies. */
    val documentHandling: String? = null,
    /** The printer's own monochrome keyword when it lacks plain "monochrome". */
    val colorModeKeyword: String? = null,
    /** print-scaling keyword; "none" for a picture drawn at its actual size (the passport sheet). */
    val scaling: String? = null
) {
    /** True when the job carries attributes that 0.8.0 never sent. */
    val hasExtras: Boolean get() = mediaType != null || mediaSize != null || quality != null || documentHandling != null

    /**
     * Only what 0.8.0 sent (copies, colour, sides, media keyword), for printers that refuse the rest.
     * print-scaling stays: without it an actual-size sheet (the passport photos) may be shrunk into
     * the printer's margins, and a printer that doesn't know it ignores it (RFC 8011 fidelity).
     */
    fun basic() = copy(mediaType = null, mediaSize = null, quality = null, documentHandling = null)
}

/**
 * Sends documents to an IPP printer (RFC 8011): Create-Job then Send-Document where the printer
 * lists both, so the job-id is known before the pages go out and Cancel print can name the job;
 * otherwise, or when the printer turns those down, Print-Job.
 */
object IppPrinter {

    /**
     * Where a job goes, what the printer said it accepts (empty = unknown) and the operations it
     * lists in operations-supported (empty = unknown: Print-Job, as always).
     */
    data class Target(
        val httpUrl: String,
        val printerUri: String,
        val formats: List<String>,
        val operations: List<Int> = emptyList()
    ) {
        /** The printer takes Create-Job and Send-Document, so it names the job before the pages go out. */
        val createsJobs: Boolean get() = IppJobs.OP_CREATE_JOB in operations && IppJobs.OP_SEND_DOCUMENT in operations
    }

    /** Why this printer can't take a test page in this build, or null if it can. */
    fun unsupportedReason(p: DiscoveredPrinter): String? {
        if (p.isDemo) return "This is a demo printer, not a real device. Turn off Demo mode and scan to print to a real one."
        if (p.host == null) return "The printer's address hasn't resolved yet. Scan again."
        val (target, _) = targetFor(p)
        val formats = target?.formats.orEmpty()
        return if (formats.isNotEmpty() && testPageFormat(formats) == null) {
            "This printer only accepts ${formats.joinToString { shortFormat(it) }}. The test page can be sent as PDF or JPEG for now."
        } else null
    }

    /**
     * Asks the printer which path and formats it actually supports.
     * Used when discovery didn't say, and to show state in the details sheet.
     */
    fun lookup(p: DiscoveredPrinter, control: JobControl? = null): PrinterFacts? {
        if (p.isDemo) return null
        val host = p.host ?: return null
        val endpoint = p.ippEndpoint ?: p.ippsEndpoint
        val port = if (endpoint == null || endpoint.transport != Transport.IPP) 631 else endpoint.port
        // The Bonjour name too: some printers leave the model out of their IPP answer.
        return lookup(host, port, endpoint?.attributes?.get("rp"), control)
            ?.let { it.copy(markers = InkTanks.withoutFalseFull(it.markers, listOf(p.title))) }
    }

    /** [control]: a job's Cancel print, which ends the question at once. */
    fun lookup(host: String, port: Int, hint: String?, control: JobControl? = null): PrinterFacts? {
        val hostPart = if (host.contains(':') && !host.startsWith('[')) "[$host]" else host
        for (path in IppQuery.paths(hint)) {
            val suffix = if (path.isEmpty()) "/" else "/$path"
            val httpUrl = "http://$hostPart:$port$suffix"
            val printerUri = "ipp://$hostPart:$port$suffix"
            val response = post(httpUrl, IppQuery.request(printerUri), connectMs = 1_500, readMs = 4_000, control = control)
            if (response.httpCode != 200 || response.status !in 0..0x00FF) continue
            val facts = IppQuery.facts(httpUrl, printerUri, response.body) ?: continue
            Log.i(TAG, "printer at $httpUrl is ${facts.state ?: "up"} formats=${facts.formats}")
            return facts
        }
        return null
    }

    /** Shown when a probed printer cannot take the PDF or JPEG test page. */
    fun testPageBlock(formats: List<String>): String? =
        if (formats.isNotEmpty() && testPageFormat(formats) == null) {
            "This printer only accepts ${formats.joinToString { shortFormat(it) }}. The test page can be sent as PDF or JPEG for now."
        } else null

    /** Why this printer can't take a document of [mime], or null if it can. */
    fun unsupportedDocumentReason(p: DiscoveredPrinter, mime: String): String? {
        val (target, reason) = targetFor(p)
        if (target == null) return reason
        return if (target.formats.isEmpty() || mime in target.formats) null
        else "This printer doesn't accept ${shortFormat(mime)} directly. It takes ${target.formats.joinToString { shortFormat(it) }}."
    }

    /** Blocking network call: run it off the main thread. [render] is replaceable for JVM tests. */
    fun printTestPage(
        p: DiscoveredPrinter,
        render: (mime: String, title: String) -> ByteArray = ::renderDocument
    ): PrintResult {
        val known = preparedTarget(p)
        val target = known.first ?: return PrintResult.Failure(known.second ?: "This printer can't take a test page.")
        val mime = testPageFormat(target.formats)
            ?: return PrintResult.Failure(unsupportedReason(p) ?: "This printer can't take a test page.")
        return send(target, mime, render(mime, p.title), "PrintJet test page", JobOptions())
    }

    /** Blocking network call: run it off the main thread. */
    fun printDocument(
        p: DiscoveredPrinter,
        mime: String,
        document: ByteArray,
        jobName: String,
        options: JobOptions = JobOptions()
    ): PrintResult {
        val known = preparedTarget(p)
        val target = known.first ?: return PrintResult.Failure(known.second ?: "This printer can't take this document.")
        if (target.formats.isNotEmpty() && mime !in target.formats) {
            return PrintResult.Failure(
                "This printer doesn't accept ${shortFormat(mime)} directly. It takes ${target.formats.joinToString { shortFormat(it) }}."
            )
        }
        return send(target, mime, document, jobName, options)
    }

    /**
     * Uses the advertised path when discovery already listed a format.
     * Otherwise asks the printer. A raw-only or hand-added printer is asked on port 631.
     */
    fun preparedTarget(p: DiscoveredPrinter, askPrinter: Boolean = true): Pair<Target?, String?> {
        val (advertised, reason) = targetFor(p)
        if (advertised != null && advertised.formats.isNotEmpty()) return advertised to null
        val facts = if (askPrinter) lookup(p) else null
        if (facts != null) return Target(facts.httpUrl, facts.printerUri, facts.formats) to null
        if (advertised != null) return advertised to null
        return null to (reason ?: "Couldn't reach an IPP printer at ${p.displayHost ?: "this address"}.")
    }

    private fun targetFor(p: DiscoveredPrinter): Pair<Target?, String?> {
        if (p.isDemo) return null to "This is a demo printer, not a real device. Turn off Demo mode and scan to print to a real one."
        // Plain IPP is preferred. Printers that only advertise IPPS usually still accept
        // plain IPP on port 631, so that is tried rather than trusting any TLS certificate.
        val endpoint = p.ippEndpoint ?: p.ippsEndpoint
            ?: return null to "Printing needs an IPP printer. This one only advertises ${p.transports.joinToString { it.label }}."
        val host = endpoint.host ?: return null to "The printer's address hasn't resolved yet. Scan again."
        val port = if (endpoint.transport == Transport.IPP) endpoint.port else 631
        val formats = (endpoint.attributes["pdl"] ?: "").split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        val hostPart = if (host.contains(':')) "[$host]" else host
        val rp = (endpoint.attributes["rp"] ?: "ipp/print").trim('/')
        val path = if (rp.isEmpty()) "/" else "/$rp"
        return Target("http://$hostPart:$port$path", "ipp://$hostPart:$port$path", formats) to null
    }

    private fun testPageFormat(formats: List<String>): String? = when {
        formats.isEmpty() || "application/pdf" in formats -> "application/pdf"
        "image/jpeg" in formats -> "image/jpeg"
        else -> null
    }

    /**
     * Sends [doc] from a file, so large raster jobs never sit in memory.
     * [onProgress] gets 0..100 as the bytes go out. Blocking: run it off the main thread.
     *
     * With a [control], Cancel print closes the connection at once (the upload or the wait for the
     * printer's answer ends) and this throws [JobCancelledException]; the jobs the printer named
     * on the way are in the control, for Cancel-Job.
     */
    fun sendFile(
        target: Target,
        mime: String,
        doc: java.io.File,
        jobName: String,
        options: JobOptions,
        control: JobControl? = null,
        onProgress: (Int) -> Unit = {}
    ): PrintResult = sendWith(target, mime, doc.length(), jobName, options, control) { out ->
        val buf = ByteArray(1 shl 16)
        var sent = 0L
        val total = doc.length().coerceAtLeast(1)
        doc.inputStream().use { input ->
            while (true) {
                control?.throwIfCancelled()
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                sent += n
                onProgress((sent * 100 / total).toInt())
            }
        }
    }

    private fun send(target: Target, mime: String, doc: ByteArray, jobName: String, options: JobOptions): PrintResult =
        sendWith(target, mime, doc.size.toLong(), jobName, options, null) { it.write(doc) }

    private fun sendWith(
        target: Target,
        mime: String,
        docSize: Long,
        jobName: String,
        options: JobOptions,
        control: JobControl?,
        writeDoc: (java.io.OutputStream) -> Unit
    ): PrintResult = try {
        (if (target.createsJobs) createAndSend(target, mime, docSize, jobName, options, control, writeDoc) else null)
            ?: printJob(target, mime, docSize, jobName, options, control, writeDoc)
    } catch (e: SocketTimeoutException) {
        if (control?.cancelled == true) throw JobCancelledException()
        Log.w(TAG, "IPP job timed out", e)
        PrintResult.Failure("The printer didn't answer in time at ${target.httpUrl}. Check that it's awake and on the same Wi-Fi.")
    } catch (e: IOException) {
        // Cancel print closed the connection: that is the cancel, not a network problem.
        if (control?.cancelled == true) throw JobCancelledException()
        Log.w(TAG, "IPP job failed", e)
        PrintResult.Failure("Couldn't reach the printer at ${target.httpUrl}: ${e.message ?: e.javaClass.simpleName}.")
    }

    /** Print-Job: the job's attributes and the document in one request. */
    private fun printJob(
        target: Target,
        mime: String,
        docSize: Long,
        jobName: String,
        options: JobOptions,
        control: JobControl?,
        writeDoc: (java.io.OutputStream) -> Unit
    ): PrintResult {
        Log.i(TAG, "Print-Job -> ${target.httpUrl} ($mime, $docSize bytes, $options)")
        // Until the printer answers, Cancel print can only find this job by its name (Get-Jobs).
        control?.inFlight(UnnamedJob(target.httpUrl, target.printerUri, jobName(jobName)))
        var version = 0x0101
        var response = post(target.httpUrl, buildRequest(version, target.printerUri, mime, jobName, options), docSize, writeDoc, CONNECT_MS, SEND_READ_MS, control)
        if (response.status == STATUS_VERSION_NOT_SUPPORTED) {
            version = 0x0200
            response = post(target.httpUrl, buildRequest(version, target.printerUri, mime, jobName, options), docSize, writeDoc, CONNECT_MS, SEND_READ_MS, control)
        }
        if (response.httpCode == 200 && response.status in ATTRIBUTES_REFUSED && options.hasExtras) {
            // IPP says a printer should ignore what it can't do, but some refuse the whole job
            // over media-col, print-quality or multiple-document-handling. A client error
            // means nothing was printed, so it is safe to send again without them.
            Log.i(TAG, "Print-Job refused (0x%04X); sending again without paper type, quality and collation".format(response.status))
            response = post(target.httpUrl, buildRequest(version, target.printerUri, mime, jobName, options.basic()), docSize, writeDoc, CONNECT_MS, SEND_READ_MS, control)
        }
        Log.i(TAG, "Print-Job reply: HTTP ${response.httpCode}, IPP status 0x%04X".format(response.status))
        val accepted = response.httpCode == 200 && response.status in 0..0x00FF
        control?.answered(
            if (accepted) IppJobs.jobId(response.body)?.let { PrinterJob(target.httpUrl, target.printerUri, it, jobName(jobName)) } else null,
            accepted
        )
        return when {
            response.httpCode != 200 ->
                PrintResult.Failure("The printer refused the request (HTTP ${response.httpCode}) at ${target.httpUrl}.")
            response.status < 0 ->
                PrintResult.Failure("The printer sent a reply PrintJet couldn't read.")
            response.status <= 0x00FF ->
                PrintResult.Success("The printer accepted the job (${statusName(response.status)}). It should come out in a moment.")
            else ->
                PrintResult.Failure("The printer rejected the job: ${statusName(response.status)} (0x%04X).".format(response.status))
        }
    }

    /**
     * Create-Job, then the document by Send-Document with last-document, so the printer has named
     * the job before the pages go out and Cancel print can stop it mid-upload. Null when the
     * printer turned Create-Job or Send-Document down for a reason Print-Job may get past (not
     * busy, not cancelled at the printer): the job then goes once more by Print-Job.
     */
    private fun createAndSend(
        target: Target,
        mime: String,
        docSize: Long,
        jobName: String,
        options: JobOptions,
        control: JobControl?,
        writeDoc: (java.io.OutputStream) -> Unit
    ): PrintResult? {
        Log.i(TAG, "Create-Job -> ${target.httpUrl} ($mime, $docSize bytes, $options)")
        val name = jobName(jobName)
        control?.inFlight(UnnamedJob(target.httpUrl, target.printerUri, name))
        var version = 0x0101
        val created = try {
            var r = post(target.httpUrl, createJobRequest(version, target.printerUri, jobName, options), CONNECT_MS, CREATE_READ_MS, control)
            if (r.status == STATUS_VERSION_NOT_SUPPORTED) {
                version = 0x0200
                r = post(target.httpUrl, createJobRequest(version, target.printerUri, jobName, options), CONNECT_MS, CREATE_READ_MS, control)
            }
            if (r.httpCode == 200 && r.status in ATTRIBUTES_REFUSED && options.hasExtras) {
                // As for Print-Job: a printer that refuses paper type, quality or collation gets the job without them.
                Log.i(TAG, "Create-Job refused (0x%04X); asking again without paper type, quality and collation".format(r.status))
                r = post(target.httpUrl, createJobRequest(version, target.printerUri, jobName, options.basic()), CONNECT_MS, CREATE_READ_MS, control)
            }
            r
        } catch (e: IOException) {
            if (control?.cancelled == true || e.unreachable) throw e
            // The printer closed the connection on Create-Job: Print-Job may still work.
            Log.w(TAG, "Create-Job failed; sending by Print-Job", e)
            null
        }
        val id = created?.takeIf { it.httpCode == 200 && it.status in 0..0x00FF }?.let { IppJobs.jobId(it.body) }
        if (created == null || id == null) {
            control?.answered(null, accepted = false)
            // The printer can't take a job now (busy, not accepting jobs, paused): Print-Job would
            // only get the same answer, after the whole document had gone.
            if (created != null && created.httpCode == 200 && created.status in NOT_TAKING_JOBS) {
                Log.i(TAG, "Create-Job reply: IPP status 0x%04X; not sending by Print-Job".format(created.status))
                return PrintResult.Failure("The printer rejected the job: ${statusName(created.status)} (0x%04X).".format(created.status))
            }
            if (created != null) Log.i(TAG, "Create-Job reply: HTTP ${created.httpCode}, IPP status 0x%04X, no job; sending by Print-Job".format(created.status))
            return null
        }
        val job = PrinterJob(target.httpUrl, target.printerUri, id, name)
        control?.answered(job)
        Log.i(TAG, "Send-Document -> job $id")
        var whole = false
        val sent = try {
            post(target.httpUrl, IppJobs.sendDocumentRequest(version, target.printerUri, id, mime), docSize, writeDoc, CONNECT_MS, SEND_READ_MS, control) { whole = true }
        } catch (e: IOException) {
            if (control?.cancelled == true) throw e
            // The upload broke. The half-sent job would hold the printer's queue until it times out.
            // Once the whole document went, only the answer was lost (a slow printer, a Wi-Fi drop):
            // the job has every page and is left to print, as it would by Print-Job.
            if (!whole) drop(job, control)
            throw e
        }
        Log.i(TAG, "Send-Document reply: HTTP ${sent.httpCode}, IPP status 0x%04X".format(sent.status))
        if (sent.httpCode == 200 && sent.status in 0..0x00FF) {
            return PrintResult.Success("The printer accepted the job (${statusName(sent.status)}). It should come out in a moment.")
        }
        // Turned down: drop the empty job.
        drop(job, control)
        // Busy, not taking jobs, or cancelled at the printer while the pages came in: Print-Job
        // would only send the whole document again, to the same answer or to print what was stopped.
        if (sent.httpCode == 200 && (sent.status in NOT_TAKING_JOBS || sent.status == STATUS_JOB_CANCELED)) {
            return PrintResult.Failure("The printer rejected the job: ${statusName(sent.status)} (0x%04X).".format(sent.status))
        }
        // Otherwise send it once more by Print-Job.
        return null
    }

    /** Cancel-Job for a job PrintJet gave up on itself, so it doesn't sit in the printer's queue. */
    private fun drop(job: PrinterJob, control: JobControl?) {
        control?.forget(job)
        Log.i(TAG, "dropping job ${job.id}: ${IppJobs.cancel(job, connectMs = 2_000, readMs = 3_000)}")
    }

    /** The printer isn't there (or didn't answer): Print-Job wouldn't get through either. */
    private val IOException.unreachable: Boolean
        get() = this is SocketTimeoutException || this is java.net.ConnectException ||
            this is java.net.NoRouteToHostException || this is java.net.UnknownHostException

    internal data class IppResponse(val httpCode: Int, val status: Int, val body: ByteArray)

    /** One request without a document. Blocking. */
    internal fun post(url: String, body: ByteArray, connectMs: Int, readMs: Int, control: JobControl? = null): IppResponse =
        post(url, body, 0L, {}, connectMs, readMs, control)

    private fun post(
        url: String,
        header: ByteArray,
        docSize: Long,
        writeDoc: (java.io.OutputStream) -> Unit,
        connectMs: Int,
        readMs: Int,
        control: JobControl? = null,
        /** Called once the whole request has gone, before the wait for the answer. */
        sent: () -> Unit = {}
    ): IppResponse {
        val conn = URL(url).openConnection() as HttpURLConnection
        val over = CountDownLatch(1)
        // Cancel print closes the connection from another thread: a blocked upload, or a wait for
        // the printer's answer, then ends at once with an IOException. Between two steps closing
        // may do nothing, so it goes on until this is over. Throws if already cancelled.
        val open = control?.whileOpen { do conn.disconnect() while (!over.await(100, TimeUnit.MILLISECONDS)) }
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = connectMs
            conn.readTimeout = readMs
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/ipp")
            // Many printers reject chunked uploads, so send a fixed Content-Length.
            conn.setFixedLengthStreamingMode(header.size + docSize)
            conn.outputStream.use {
                it.write(header)
                writeDoc(it)
            }
            sent()
            val code = conn.responseCode
            if (code != 200) return IppResponse(code, -1, ByteArray(0))
            val bytes = conn.inputStream.use { it.readBytes() }
            val status = if (bytes.size >= 4) {
                ((bytes[2].toInt() and 0xff) shl 8) or (bytes[3].toInt() and 0xff)
            } else -1
            return IppResponse(code, status, bytes)
        } catch (e: RuntimeException) {
            // Closed between two steps, a connection may fail with something else than an IOException.
            if (e !is JobCancelledException && control?.cancelled == true) throw IOException("Closed by Cancel print", e)
            throw e
        } finally {
            over.countDown()
            open?.close()
            // Cancel print's thread may be closing it at this very moment, and the JDK's connection
            // then fails here: that would take the place of the answer, or of the cancel.
            runCatching { conn.disconnect() }
        }
    }

    /** The job-name PrintJet sends for [jobName], which Get-Jobs looks for when the job-id is unknown. */
    internal fun jobName(jobName: String): String = jobName.ifBlank { "PrintJet job" }.take(255)

    /** Print-Job (RFC 8011 §4.2.1): the operation attributes, then the job template, then the document. */
    internal fun buildRequest(
        version: Int,
        printerUri: String,
        mime: String,
        jobName: String,
        options: JobOptions
    ): ByteArray = jobRequest(OP_PRINT_JOB, version, printerUri, mime, jobName, options)

    /**
     * Create-Job (RFC 8011 §4.2.4): as Print-Job without document-format, which goes with the
     * document in Send-Document.
     */
    internal fun createJobRequest(version: Int, printerUri: String, jobName: String, options: JobOptions): ByteArray =
        jobRequest(IppJobs.OP_CREATE_JOB, version, printerUri, null, jobName, options)

    private fun jobRequest(
        op: Int,
        version: Int,
        printerUri: String,
        mime: String?,
        jobName: String,
        options: JobOptions
    ): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply {
            writeShort(version)
            writeShort(op)
            writeInt(1)
            writeByte(TAG_OPERATION_ATTRIBUTES)
            attr(TAG_CHARSET, "attributes-charset", "utf-8")
            attr(TAG_NATURAL_LANGUAGE, "attributes-natural-language", "en")
            attr(TAG_URI, "printer-uri", printerUri)
            attr(TAG_NAME, "requesting-user-name", IppJobs.USER)
            attr(TAG_NAME, "job-name", jobName(jobName))
            mime?.let { attr(TAG_MIME, "document-format", it) }

            val mediaCol = options.mediaType != null && options.mediaSize != null
            val hasJobAttrs = options.copies > 1 || options.color != null || options.sides != null || options.media != null ||
                mediaCol || options.quality != null || options.documentHandling != null || options.scaling != null
            if (hasJobAttrs) {
                writeByte(TAG_JOB_ATTRIBUTES)
                if (options.copies > 1) intAttr("copies", options.copies)
                options.documentHandling?.let { attr(TAG_KEYWORD, "multiple-document-handling", it) }
                if (mediaCol) {
                    mediaCol(options.mediaSize!!, options.mediaType!!)
                } else {
                    options.media?.let { attr(TAG_KEYWORD, "media", it) }
                }
                options.sides?.let { attr(TAG_KEYWORD, "sides", it.keyword) }
                options.color?.let {
                    attr(TAG_KEYWORD, "print-color-mode", if (it) "color" else options.colorModeKeyword ?: "monochrome")
                }
                options.quality?.let { enumAttr("print-quality", it) }
                options.scaling?.let { attr(TAG_KEYWORD, "print-scaling", it) }
            }
            writeByte(TAG_END_OF_ATTRIBUTES)
            flush()
        }
        return out.toByteArray()
    }

    private fun DataOutputStream.attr(tag: Int, name: String, value: String) {
        val n = name.toByteArray(Charsets.US_ASCII)
        val v = value.toByteArray(Charsets.UTF_8)
        writeByte(tag)
        writeShort(n.size)
        write(n)
        writeShort(v.size)
        write(v)
    }

    private fun DataOutputStream.enumAttr(name: String, value: Int) {
        val n = name.toByteArray(Charsets.US_ASCII)
        writeByte(TAG_ENUM)
        writeShort(n.size)
        write(n)
        writeShort(4)
        writeInt(value)
    }

    /** media-col (PWG 5100.7): { media-size { x-dimension, y-dimension }, media-type }. */
    private fun DataOutputStream.mediaCol(size: Pair<Int, Int>, type: String) {
        attr(TAG_BEGIN_COLLECTION, "media-col", "")
        attr(TAG_MEMBER_NAME, "", "media-size")
        attr(TAG_BEGIN_COLLECTION, "", "")
        attr(TAG_MEMBER_NAME, "", "x-dimension")
        intAttr("", size.first)
        attr(TAG_MEMBER_NAME, "", "y-dimension")
        intAttr("", size.second)
        attr(TAG_END_COLLECTION, "", "")
        attr(TAG_MEMBER_NAME, "", "media-type")
        attr(TAG_KEYWORD, "", type)
        attr(TAG_END_COLLECTION, "", "")
    }

    private fun DataOutputStream.intAttr(name: String, value: Int) {
        val n = name.toByteArray(Charsets.US_ASCII)
        writeByte(TAG_INTEGER)
        writeShort(n.size)
        write(n)
        writeShort(4)
        writeInt(value)
    }

    private fun renderDocument(mime: String, title: String): ByteArray =
        if (mime == "application/pdf") renderPdf(title) else renderJpeg(title)

    private fun renderPdf(printerName: String): ByteArray {
        val pdf = PdfDocument()
        val page = pdf.startPage(PdfDocument.PageInfo.Builder(A4_W, A4_H, 1).create())
        drawTestPage(page.canvas, A4_W.toFloat(), A4_H.toFloat(), printerName)
        pdf.finishPage(page)
        val out = ByteArrayOutputStream()
        pdf.writeTo(out)
        pdf.close()
        return out.toByteArray()
    }

    private fun renderJpeg(printerName: String): ByteArray {
        val w = 1240
        val h = 1754
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)
        canvas.scale(w / A4_W.toFloat(), h / A4_H.toFloat())
        drawTestPage(canvas, A4_W.toFloat(), A4_H.toFloat(), printerName)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)
        bmp.recycle()
        return out.toByteArray()
    }

    fun drawTestPage(c: Canvas, w: Float, h: Float, printerName: String) {
        val ink = Color.rgb(15, 25, 48)
        val muted = Color.rgb(74, 84, 104)
        val margin = 48f

        val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f; color = ink }
        c.drawRect(margin / 2, margin / 2, w - margin / 2, h - margin / 2, frame)

        val title = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; textSize = 40f; typeface = Typeface.DEFAULT_BOLD }
        c.drawText("PrintJet", margin, margin + 48f, title)
        c.drawRect(margin, margin + 60f, margin + 80f, margin + 64f, Paint().apply { color = Color.rgb(255, 79, 59) })

        val body = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; textSize = 14f }
        val heading = Paint(body).apply { typeface = Typeface.DEFAULT_BOLD }
        val small = Paint(body).apply { color = muted; textSize = 11f }

        var y = margin + 100f
        c.drawText("Test page", margin, y, Paint(heading).apply { textSize = 20f }); y += 28f
        c.drawText("Printer: $printerName", margin, y, body); y += 20f
        c.drawText("Sent: " + SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault()).format(Date()), margin, y, body); y += 20f
        c.drawText("If you can read this, PrintJet reached your printer over IPP.", margin, y, small); y += 40f

        c.drawText("Colour", margin, y, heading); y += 12f
        val swatches = intArrayOf(Color.CYAN, Color.MAGENTA, Color.YELLOW, Color.BLACK, Color.RED, Color.GREEN, Color.BLUE)
        val sw = (w - 2 * margin) / swatches.size
        val fill = Paint()
        swatches.forEachIndexed { i, col ->
            fill.color = col
            c.drawRect(margin + i * sw, y, margin + (i + 1) * sw - 6f, y + 50f, fill)
        }
        y += 80f

        c.drawText("Greyscale", margin, y, heading); y += 12f
        val steps = 11
        val gw = (w - 2 * margin) / steps
        for (i in 0 until steps) {
            val v = 255 - i * 255 / (steps - 1)
            fill.color = Color.rgb(v, v, v)
            c.drawRect(margin + i * gw, y, margin + (i + 1) * gw, y + 30f, fill)
        }
        c.drawRect(margin, y, w - margin, y + 30f, frame)
        y += 60f

        c.drawText("Line detail", margin, y, heading); y += 14f
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink }
        for (i in 0 until 20) {
            line.strokeWidth = 0.25f + i * 0.1f
            c.drawLine(margin + i * 24f, y, margin + i * 24f + 12f, y + 60f, line)
        }

        c.drawText("PrintJet test build", margin, h - margin, small)
    }

    fun shortFormat(mime: String): String = when (mime.lowercase()) {
        "application/pdf" -> "PDF"
        "image/jpeg" -> "JPEG"
        "image/urf" -> "AirPrint raster"
        "image/pwg-raster" -> "PWG raster"
        "application/postscript" -> "PostScript"
        "application/vnd.hp-pcl" -> "PCL"
        "application/octet-stream" -> "raw"
        else -> mime.substringAfter('/')
    }

    internal fun statusName(code: Int): String = when (code) {
        0x0000 -> "successful-ok"
        0x0001 -> "successful-ok, some settings ignored"
        0x0002 -> "successful-ok, conflicting settings resolved"
        0x0400 -> "bad request"
        0x0401 -> "forbidden"
        0x0402 -> "sign-in required"
        0x0403 -> "not authorized"
        0x0404 -> "not possible"
        0x0406 -> "printer path not found"
        0x0408 -> "document too large"
        0x040A -> "document format not supported"
        0x040B -> "settings not supported"
        0x0500 -> "printer internal error"
        0x0501 -> "operation not supported"
        0x0502 -> "service unavailable"
        0x0503 -> "IPP version not supported"
        0x0504 -> "device error"
        0x0505 -> "temporary error, try again"
        0x0506 -> "not accepting jobs"
        0x0507 -> "printer busy"
        0x0508 -> "job cancelled"
        else -> "status 0x%04X".format(code)
    }

    private const val TAG = "PrintJet"
    private const val A4_W = 595
    private const val A4_H = 842
    private const val OP_PRINT_JOB = 0x0002
    private const val STATUS_VERSION_NOT_SUPPORTED = 0x0503
    /** server-error-job-canceled: the job was cancelled (at the printer) while its document came in. */
    private const val STATUS_JOB_CANCELED = 0x0508
    private const val CONNECT_MS = 5_000
    /**
     * Create-Job carries no document, so an awake printer answers at once; but a sleeping or busy
     * one (inkjets that take one connection at a time) can hold the answer as long as it would hold
     * Print-Job's. Waiting as long as Print-Job did keeps those printers printing; Cancel print
     * ends the wait at any time.
     */
    private const val CREATE_READ_MS = 120_000
    /** Some printers answer a document only once they have taken all of it in, at their own pace. */
    private const val SEND_READ_MS = 120_000

    /** client-error-bad-request and client-error-attributes-or-values-not-supported. */
    private val ATTRIBUTES_REFUSED = setOf(0x0400, 0x040B)
    /**
     * server-error-service-unavailable, -not-accepting-jobs, -busy, -printer-is-deactivated and
     * -too-many-jobs: no job is taken now, whichever operation brings it.
     */
    private val NOT_TAKING_JOBS = setOf(0x0502, 0x0506, 0x0507, 0x050A, 0x050B)
    private const val TAG_OPERATION_ATTRIBUTES = 0x01
    private const val TAG_JOB_ATTRIBUTES = 0x02
    private const val TAG_END_OF_ATTRIBUTES = 0x03
    private const val TAG_INTEGER = 0x21
    private const val TAG_ENUM = 0x23
    private const val TAG_BEGIN_COLLECTION = 0x34
    private const val TAG_END_COLLECTION = 0x37
    private const val TAG_MEMBER_NAME = 0x4A
    private const val TAG_NAME = 0x42
    private const val TAG_KEYWORD = 0x44
    private const val TAG_URI = 0x45
    private const val TAG_CHARSET = 0x47
    private const val TAG_NATURAL_LANGUAGE = 0x48
    private const val TAG_MIME = 0x49
}
