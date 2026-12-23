package app.printjet

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * A printer on 127.0.0.1 that says yes to every IPP request, so a real (not demo) job can run
 * through [PrintRunner] and [PrintJobService] in a test. Get-Printer-Attributes gets an answer
 * with no attributes, so the job goes where the advertisement says, as PWG raster (the app
 * writes raster itself; Robolectric's PdfDocument can't write a PDF).
 *
 * Set [hold] to keep Print-Job (or Send-Document) waiting until the test counts it down: the
 * job is then in the middle of sending, which is when a test can look at the job from outside.
 *
 * For Cancel print it also keeps its jobs as a real printer does (job-ids from 100; Cancel-Job,
 * Get-Jobs and Get-Job-Attributes answered from them). Set [operationsSupported] to make it an
 * IPP Everywhere printer that lists Create-Job and Send-Document; [stallAfter] stops it reading
 * an upload part-way, as a busy printer does, so the sender is stuck mid-upload.
 */
class FakeIppPrinter : AutoCloseable {

    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))

    /** The operation of every request received (0x0002 Print-Job, 0x000B Get-Printer-Attributes). */
    val operations: MutableList<Int> = java.util.Collections.synchronizedList(mutableListOf<Int>())

    /** Every request: its operation and body (attributes, then as much of the document as arrived). */
    val requests: MutableList<Request> = java.util.Collections.synchronizedList(mutableListOf<Request>())

    class Request(val op: Int, val body: ByteArray, /** False when the upload stopped part-way. */ val complete: Boolean) {
        /** The operation attributes, as the printer reads them. */
        val attributes: Map<String, List<String>>
            get() = IppQuery.groups(body).firstOrNull { it.tag == 0x01 }?.attributes.orEmpty()
        val jobId: Int? get() = attributes["job-id"]?.firstOrNull()?.toIntOrNull()
        fun has(text: String) = String(body, Charsets.ISO_8859_1).contains(text)
    }

    /** The requests of operation [op] so far. */
    fun requests(op: Int): List<Request> = synchronized(requests) { requests.filter { it.op == op } }

    /** Answers as the owner's HP Smart Tank does: every tank 100% full, always. */
    @Volatile var fullTanks = false

    @Volatile var hold: CountDownLatch? = null

    /** Counted down as each Print-Job arrives, before any [hold]. */
    @Volatile var printJobArrived: CountDownLatch? = null

    /** Counted down as each document (Print-Job or Send-Document) has arrived whole, before any [hold]. */
    @Volatile var documentArrived: CountDownLatch? = null

    /** Keeps Get-Printer-Attributes waiting until the test counts it down (the job is connecting). */
    @Volatile var holdAttributes: CountDownLatch? = null

    /** Counted down as each Get-Printer-Attributes arrives, before any [holdAttributes]. */
    @Volatile var attributesArrived: CountDownLatch? = null

    /** Keeps Get-Job-Attributes waiting until the test counts it down (a printer slow to say how far it is). */
    @Volatile var holdJobAttributes: CountDownLatch? = null

    /** Get-Job-Attributes is answered with this status and no job, when it isn't 0. */
    @Volatile var jobAttributesStatus = 0

    /** Counted down as each Get-Job-Attributes arrives, before any [holdJobAttributes]. */
    @Volatile var jobAttributesArrived: CountDownLatch? = null

    /** operations-supported in the Get-Printer-Attributes answer; empty: an answer with no attributes. */
    @Volatile var operationsSupported: List<Int> = emptyList()

    /** IPP status for Create-Job (0x0501 operation-not-supported: the printer turns it down). */
    @Volatile var createJobStatus = 0x0000

    /** IPP status for Send-Document. */
    @Volatile var sendDocumentStatus = 0x0000

    /** IPP status for Print-Job. */
    @Volatile var printJobStatus = 0x0000

    /**
     * Whether Print-Job answers carry the job's job-id, as every IPP printer's should. Off by
     * default, as this printer always was: the job then isn't followed after it is sent.
     */
    @Volatile var printJobGivesId = false

    /** The job-state a job reaches once its document has arrived: 5 processing, or 9 completed. */
    @Volatile var stateAfterDocument = JobInfo.JOB_COMPLETED

    /** Sheets a job reports once its document has arrived (job-media-sheets-completed), or null. */
    @Volatile var sheetsAfterDocument: Int? = null

    /** Stop reading an upload (Print-Job or Send-Document) after this many bytes, until [close]. */
    @Volatile var stallAfter: Int? = null

    /** Counted down when an upload has stalled. */
    @Volatile var stalled: CountDownLatch? = null

    /** Close the connection after this many bytes of an upload (Print-Job or Send-Document): it breaks part-way. */
    @Volatile var hangUpAfter: Int? = null

    /**
     * Take a Send-Document's pages, then close the connection without an answer: a printer that
     * does, or Wi-Fi that drops just then.
     */
    @Volatile var hangUpAfterDocument = false

    private val release = CountDownLatch(1)

    /** The printer's jobs, by job-id. */
    val jobs = ConcurrentHashMap<Int, Job>()
    private val nextId = AtomicInteger(100)

    class Job(val id: Int, val name: String, val user: String) {
        @Volatile var state = 3
        @Volatile var sheets: Int? = null
    }

    private val accepting: Thread

    init {
        accepting = Thread {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                // One thread per connection: Cancel-Job must get through while an upload is stuck.
                Thread { runCatching { socket.use { answer(it) } } }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true; start() }
    }

    private fun answer(s: Socket) {
        val input = DataInputStream(s.getInputStream().buffered())
        var length = 0
        while (true) {
            val line = generateSequence { input.read().takeIf { it >= 0 && it != '\n'.code } }
                .map { it.toChar() }.joinToString("").trimEnd('\r')
            if (line.isEmpty()) break
            if (line.startsWith("Content-Length:", ignoreCase = true)) length = line.substringAfter(':').trim().toInt()
        }
        val hangUp = hangUpAfter
        if (hangUp != null && length > hangUp) {
            val head = ByteArray(hangUp).also { input.readFully(it) }
            val op = op(head)
            if (op == OP_PRINT_JOB || op == OP_SEND_DOCUMENT) {
                operations += op
                requests += Request(op, head, complete = false)
                // Read no more: the connection closes under the sender's upload.
                return
            }
            val rest = ByteArray(length - hangUp).also { input.readFully(it) }
            handle(s, head + rest)
            return
        }
        val stall = stallAfter
        if (stall != null && length > stall) {
            val head = ByteArray(stall).also { input.readFully(it) }
            val op = op(head)
            if (op == OP_PRINT_JOB || op == OP_SEND_DOCUMENT) {
                operations += op
                val request = Request(op, head, complete = false)
                requests += request
                // A Print-Job has its job as soon as the request starts arriving.
                if (op == OP_PRINT_JOB) newJob(request).state = 5 else jobs[request.jobId]?.state = 5
                stalled?.countDown()
                // Read no more: the sender's socket buffer fills and its upload stops.
                release.await(30, TimeUnit.SECONDS)
                return
            }
            val rest = ByteArray(length - stall).also { input.readFully(it) }
            handle(s, head + rest)
            return
        }
        handle(s, ByteArray(length).also { input.readFully(it) })
    }

    private fun handle(s: Socket, body: ByteArray) {
        val op = op(body)
        operations += op
        val request = Request(op, body, complete = true)
        requests += request
        when (op) {
            OP_GET_PRINTER_ATTRIBUTES -> {
                attributesArrived?.countDown()
                holdAttributes?.await(15, TimeUnit.SECONDS)
                reply(s, 0, if (operationsSupported.isEmpty()) null else printerGroup())
            }
            OP_PRINT_JOB -> {
                val job = if (printJobStatus == 0) newJob(request) else null
                job?.let(::documentIn)
                printJobArrived?.countDown()
                documentArrived?.countDown()
                hold?.await(15, TimeUnit.SECONDS)
                reply(s, printJobStatus, job?.takeIf { printJobGivesId }?.let(::jobGroup))
            }
            OP_CREATE_JOB -> {
                if (createJobStatus != 0) reply(s, createJobStatus, null)
                else reply(s, 0, jobGroup(newJob(request).apply { state = 4 }))
            }
            OP_SEND_DOCUMENT -> {
                val job = jobs[request.jobId]
                documentArrived?.countDown()
                hold?.await(15, TimeUnit.SECONDS)
                when {
                    job == null -> reply(s, 0x0406, null)
                    sendDocumentStatus != 0 -> reply(s, sendDocumentStatus, null)
                    else -> {
                        documentIn(job)
                        if (!hangUpAfterDocument) reply(s, 0, jobGroup(job))
                    }
                }
            }
            OP_CANCEL_JOB -> {
                val job = jobs[request.jobId]
                when {
                    job == null -> reply(s, 0x0406, null)
                    // client-error-not-possible: already canceled, aborted or completed.
                    job.state >= JobInfo.JOB_CANCELED -> reply(s, 0x0404, null)
                    else -> {
                        job.state = JobInfo.JOB_CANCELED
                        reply(s, 0, null)
                    }
                }
            }
            OP_GET_JOB_ATTRIBUTES -> {
                jobAttributesArrived?.countDown()
                holdJobAttributes?.await(15, TimeUnit.SECONDS)
                val job = jobs[request.jobId]
                if (jobAttributesStatus != 0) reply(s, jobAttributesStatus, null) else if (job == null) reply(s, 0x0406, null) else reply(s, 0, jobGroup(job))
            }
            OP_GET_JOBS -> {
                val user = request.attributes["requesting-user-name"]?.firstOrNull()
                val open = jobs.values.filter { it.state < JobInfo.JOB_CANCELED && it.user == user }.sortedBy { it.id }
                reply(s, 0, open.map(::jobGroup))
            }
            else -> reply(s, 0, null)
        }
    }

    private fun documentIn(job: Job) {
        // A job cancelled while its document came in stays cancelled.
        if (job.state >= JobInfo.JOB_CANCELED) return
        job.state = stateAfterDocument
        job.sheets = sheetsAfterDocument
    }

    private fun newJob(request: Request): Job {
        val a = request.attributes
        val job = Job(
            nextId.getAndIncrement(),
            a["job-name"]?.firstOrNull().orEmpty(),
            a["requesting-user-name"]?.firstOrNull().orEmpty()
        )
        jobs[job.id] = job
        return job
    }

    private fun op(body: ByteArray) = if (body.size >= 4) ((body[2].toInt() and 0xff) shl 8) or (body[3].toInt() and 0xff) else -1

    /** One attribute group: its delimiter tag, then its attributes. */
    private class Group(val tag: Int, val write: DataOutputStream.() -> Unit)

    private fun reply(s: Socket, status: Int, group: Group?) = reply(s, status, listOfNotNull(group))

    private fun reply(s: Socket, status: Int, groups: List<Group>) {
        val reply = ByteArrayOutputStream().also { o ->
            DataOutputStream(o).apply {
                writeShort(0x0200)
                writeShort(status)
                writeInt(1)
                writeByte(0x01)
                groups.forEach { g ->
                    writeByte(g.tag)
                    g.write(this)
                }
                writeByte(0x03)
            }
        }.toByteArray()
        val out = s.getOutputStream()
        out.write("HTTP/1.1 200 OK\r\nContent-Type: application/ipp\r\nContent-Length: ${reply.size}\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(reply)
        out.flush()
    }

    private fun printerGroup() = Group(0x04) {
        text(0x49, "document-format-supported", Raster.PWG)
        text(0x42, "printer-name", "Office printer")
        if (fullTanks) {
            text(0x41, "printer-make-and-model", "HP Smart Tank 580-590 series")
            listOf("cyan ink" to "#00FFFF", "magenta ink" to "#FF00FF", "yellow ink" to "#FFFF00", "black ink" to "#000000").let { inks ->
                inks.forEachIndexed { i, (name, _) -> text(0x42, if (i == 0) "marker-names" else "", name) }
                inks.forEachIndexed { i, (_, color) -> text(0x42, if (i == 0) "marker-colors" else "", color) }
                inks.indices.forEach { text(0x44, if (it == 0) "marker-types" else "", "ink") }
                inks.indices.forEach { int(0x21, if (it == 0) "marker-levels" else "", 100) }
            }
        }
        text(0x44, "sides-supported", "one-sided")
        operationsSupported.forEachIndexed { i, op -> int(0x23, if (i == 0) "operations-supported" else "", op) }
    }

    private fun jobGroup(job: Job) = Group(0x02) {
        int(0x21, "job-id", job.id)
        int(0x23, "job-state", job.state)
        text(0x44, "job-state-reasons", "none")
        text(0x42, "job-name", job.name)
        text(0x42, "job-originating-user-name", job.user)
        job.sheets?.let { int(0x21, "job-media-sheets-completed", it) }
    }

    private fun DataOutputStream.text(tag: Int, name: String, value: String) {
        val v = value.toByteArray(Charsets.UTF_8)
        writeByte(tag)
        writeShort(name.length)
        writeBytes(name)
        writeShort(v.size)
        write(v)
    }

    private fun DataOutputStream.int(tag: Int, name: String, value: Int) {
        writeByte(tag)
        writeShort(name.length)
        writeBytes(name)
        writeShort(4)
        writeInt(value)
    }

    /** Print-Job requests received so far. */
    val printJobs: Int get() = operations.count { it == 0x0002 }

    /** The printer as discovery finds it: IPP at ipp/print, takes PWG raster, no duplex unit. */
    fun printer(name: String = "Office printer"): DiscoveredPrinter = DiscoveredPrinter(
        "fake-${server.localPort}",
        listOf(
            Endpoint(
                Transport.IPP, name, "127.0.0.1", server.localPort,
                mapOf("ty" to name, "rp" to "ipp/print", "pdl" to Raster.PWG, "Duplex" to "F", "Color" to "T")
            )
        )
    )

    /** Where jobs go, as the runner sends them: Create-Job when [operationsSupported] lists it. */
    fun target(): IppPrinter.Target = "127.0.0.1:${server.localPort}/ipp/print".let {
        IppPrinter.Target("http://$it", "ipp://$it", listOf(Raster.PWG), operationsSupported)
    }

    /** Stops answering: new connections are refused, as when the printer is switched off. */
    fun goAway() {
        server.close()
        // Closed, the port still lets a connection in until the thread that waited for one has ended.
        accepting.join()
    }

    override fun close() {
        release.countDown()
        server.close()
    }

    companion object {
        const val OP_PRINT_JOB = 0x0002
        const val OP_CREATE_JOB = 0x0005
        const val OP_SEND_DOCUMENT = 0x0006
        const val OP_CANCEL_JOB = 0x0008
        const val OP_GET_JOB_ATTRIBUTES = 0x0009
        const val OP_GET_JOBS = 0x000A
        const val OP_GET_PRINTER_ATTRIBUTES = 0x000B

        /** An IPP Everywhere printer's job operations. */
        val EVERYWHERE = listOf(OP_PRINT_JOB, OP_CREATE_JOB, OP_SEND_DOCUMENT, OP_CANCEL_JOB, OP_GET_JOB_ATTRIBUTES, OP_GET_JOBS, OP_GET_PRINTER_ATTRIBUTES)
    }
}
