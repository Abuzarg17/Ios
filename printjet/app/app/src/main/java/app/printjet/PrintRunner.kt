package app.printjet

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import app.printjet.passport.JpegFile
import java.io.File
import java.io.FileOutputStream

/** Where a running job is, for the progress screen. */
sealed class JobStage {
    data object Connecting : JobStage()
    data class Preparing(val page: Int, val of: Int) : JobStage()
    data class Sending(val percent: Int, val part: Int = 1, val parts: Int = 1) : JobStage()
    /**
     * Sent: the printer has the job and prints it ([PrintRunner.watch]). [sheetsDone] of [sheets]
     * when the printer counts them; [stopped] while it has stopped (paper out, a jam).
     */
    data class Printing(val sheetsDone: Int? = null, val sheets: Int? = null, val stopped: Boolean = false) : JobStage()
    /** Two-sided by hand: side 1 is out; waiting for the stack to be turned over. */
    data class TurnOver(val sheets: Int) : JobStage()
    /** [reached] is the last step the job got to: 0 connect, 1 prepare, 2 send, 3 print. */
    data class Done(val result: PrintResult, val reached: Int = 2) : JobStage()
}

/**
 * Turns a [PrintDocument] into what the printer accepts and sends it. Pages are laid out on
 * sheets by [Imposition] (n-up, posters, booklets, copies, two-sided by hand) and drawn by
 * [PrintDocument.renderFace], so the job matches the preview. A PDF goes as-is when every page
 * is printed with the plain settings; otherwise the sheets go as a new PDF, PWG or Apple raster
 * at 300 dpi, or one JPEG per sheet.
 */
object PrintRunner {

    private const val TAG = "PrintJet"
    private const val RASTER_DPI = 300

    /** How often [watch] asks the printer how far it is, and for how long at most. */
    private const val WATCH_EVERY_MS = 2_000L
    private const val WATCH_FOR_MS = 15 * 60_000L

    private val active = java.util.concurrent.atomic.AtomicInteger()

    /** True while any job is being prepared or sent, from the app or the print service. */
    val busy: Boolean get() = active.get() > 0

    /**
     * Blocking: run it off the main thread. For two-sided by hand, side 1 is sent and side 2 is
     * prepared and handed to [onBacks] to keep until the stack is turned over; without
     * [onBacks] (the system print menu) the job prints on one side.
     *
     * Returns once the printer has the job; [watch] follows it from there. [control] is the
     * job's Cancel print: preparing and sending stop at once, what already reached the printer
     * is cancelled there (Cancel-Job), and the job ends as [PrintResult.Cancelled].
     */
    fun run(
        context: Context,
        printer: DiscoveredPrinter,
        doc: PrintDocument,
        pages: List<Int>,
        settings: PrintSettings,
        onBacks: ((PendingBacks) -> Unit)? = null,
        control: JobControl = JobControl(),
        onStage: (JobStage) -> Unit
    ): PrintResult {
        active.incrementAndGet()
        try {
            val sent = try {
                runJob(context, printer, doc, pages, settings, onBacks, control, onStage)
            } catch (e: JobCancelledException) {
                null
            }
            // Cancelled, even as the last bytes went out: the printer is asked to drop the job.
            return if (sent == null || control.cancelled) PrinterStop.result(control) else sent
        } finally {
            active.decrementAndGet()
        }
    }

    /** Sends side 2 of a two-sided-by-hand job. Blocking: run it off the main thread. */
    fun sendBacks(p: PendingBacks, control: JobControl = JobControl(), onStage: (JobStage) -> Unit): PrintResult {
        active.incrementAndGet()
        try {
            val files = p.files.map { File(it) }
            control.scope = JobControl.Scope(
                StopPart.SIDE_TWO, p.sheets, perJob = if (files.size > 1) 1 else null, printer = p.printerName
            )
            val sent = try {
                onStage(JobStage.Connecting)
                control.throwIfCancelled()
                if (files.isEmpty() || files.any { !it.isFile }) return PrintResult.Failure("Side 2 was lost. Print the document again.")
                // Side 2 goes the way side 1 went: Create-Job where the printer took it.
                val ops = if (p.createJob) listOf(IppJobs.OP_CREATE_JOB, IppJobs.OP_SEND_DOCUMENT) else emptyList()
                val target = IppPrinter.Target(p.httpUrl, p.printerUri, emptyList(), ops)
                var last: PrintResult = PrintResult.Failure("Nothing was sent.")
                for ((n, f) in files.withIndex()) {
                    val name = if (files.size == 1) "${p.title} (side 2)" else "${p.title} (side 2, ${n + 1}/${files.size})"
                    last = IppPrinter.sendFile(target, p.mime, f, name, p.options, control) { onStage(JobStage.Sending(it, n + 1, files.size)) }
                    if (last !is PrintResult.Success) break
                }
                last
            } catch (e: JobCancelledException) {
                null
            }
            return if (sent == null || control.cancelled) PrinterStop.result(control) else sent
        } finally {
            active.decrementAndGet()
        }
    }

    /**
     * After the upload: follows the jobs the printer named for [control] (Get-Job-Attributes every
     * 2 seconds) while it prints them, as [JobStage.Printing], so Cancel print still has something
     * to stop. Ends with "Printed" once the printer has finished them; with [sent] when it can't
     * say, stops answering, after 15 minutes, or when a new job takes over ([JobControl.release]).
     * Blocking: off the main thread.
     */
    fun watch(control: JobControl, sent: PrintResult, onStage: (JobStage) -> Unit): PrintResult {
        if (sent !is PrintResult.Success || control.released) return sent
        val jobs = control.printerJobs()
        if (jobs.isEmpty()) return if (control.cancelled) PrinterStop.result(control) else sent
        active.incrementAndGet()
        try {
            val scope = control.scope
            val until = System.nanoTime() + WATCH_FOR_MS * 1_000_000L
            var index = 0
            var misses = 0
            var shown: JobStage? = null
            val show = { stage: JobStage ->
                if (stage != shown) {
                    shown = stage
                    onStage(stage)
                }
            }
            show(JobStage.Printing(null, scope.sheets))
            while (true) {
                if (control.cancelled) return PrinterStop.result(control)
                if (control.released || System.nanoTime() - until > 0) return sent
                val followed = try {
                    IppJobs.follow(jobs[index], control = control)
                } catch (e: JobCancelledException) {
                    return PrinterStop.result(control)
                }
                // Closed by Cancel print, the connection may give an answer that says nothing instead of failing.
                if (control.cancelled) continue
                when (val f = followed) {
                    is IppJobs.Followed.Known -> {
                        misses = 0
                        val info = f.info
                        when (info.state) {
                            null -> return sent
                            JobInfo.JOB_COMPLETED -> if (++index == jobs.size) return printed(scope) else continue
                            // Cancelled at the printer (its own Cancel button), unless it was ours.
                            JobInfo.JOB_CANCELED -> return if (control.cancelled) PrinterStop.result(control)
                                else PrintResult.Cancelled("The job was cancelled at the printer.")
                            JobInfo.JOB_ABORTED -> return PrintResult.Failure("The printer stopped the job before it finished. Check the printer for a message.")
                            else -> {
                                val now = info.sheetsDone(scope.twoSided)
                                // A job in parts (one JPEG per sheet): the parts already out, then this one.
                                val done = if (jobs.size > 1) index * (scope.perJob ?: 1) + (now ?: 0) else now
                                show(
                                    JobStage.Printing(
                                        done?.let { d -> scope.sheets?.let { d.coerceAtMost(it) } ?: d },
                                        scope.sheets,
                                        stopped = info.state == JobInfo.JOB_PROCESSING_STOPPED
                                    )
                                )
                            }
                        }
                    }
                    IppJobs.Followed.Unknown -> return sent
                    IppJobs.Followed.NoAnswer -> if (++misses >= 3) return sent
                }
                control.pause(WATCH_EVERY_MS)
            }
        } finally {
            active.decrementAndGet()
        }
    }

    private fun printed(scope: JobControl.Scope) = PrintResult.Success(
        if (scope.part == StopPart.SIDE_TWO) "Both sides printed on ${scope.printer}." else "Printed on ${scope.printer}.",
        printed = true
    )

    /** The sheets for [pages], and whether the printer makes the copies. Pure, for tests and the service. */
    fun plan(doc: PrintDocument, pages: List<Int>, requested: PrintSettings, caps: PrinterCaps?, duplex: Boolean, format: OutputFormat?): JobPlan {
        val settings = doc.settingsFor(requested)
        val sizes = doc.pageSizes()
        val faces = Imposition.faces(pages, { sizes[it] }, settings)
        val byPrinter = (caps ?: PrinterCaps()).printerMakesCopies(
            settings.copies, settings.collate,
            multiSheet = faces.size > 1 || settings.twoSided, jpegJobs = format == OutputFormat.JPEG
        )
        // JPEG goes as one job per side, and a printer never puts two jobs on one sheet, so its
        // own two-sided printing can't be used: the backs would print on sheets of their own.
        val printerDuplex = duplex && format != OutputFormat.JPEG
        return withoutBlankBacks(Imposition.plan(faces, settings, printerDuplex, byPrinter))
    }

    /**
     * Two-sided by hand when every back is empty (one page, or one page per copy): nothing to
     * turn over, so it prints on one side and finishes, instead of asking for a blank side 2.
     */
    fun withoutBlankBacks(plan: JobPlan): JobPlan =
        if (plan.isManual && plan.passes[1].all { it.placements.isEmpty() }) plan.copy(passes = plan.passes.take(1), sides = TwoSided.ONE)
        else plan

    /** The settings as this printer can print them: a black-and-white printer gets grey pages. */
    fun forPrinter(settings: PrintSettings, printerColor: Boolean?): PrintSettings =
        if (printerColor == false && settings.color) settings.copy(color = false) else settings

    /** Whether the document's own PDF can go as it is: all pages, in order, with the plain settings. */
    fun canSendOriginal(doc: PrintDocument, pages: List<Int>, settings: PrintSettings, plan: JobPlan): Boolean =
        doc.isPdf && doc.pdfFile != null && pages == (0 until doc.pageCount).toList() &&
            settings.layout == Layout.SINGLE && !plan.isManual && plan.printerCopies == settings.copies &&
            settings.scaling(photos = false) == Fit.FIT && settings.orientation == Orientation.AUTO &&
            settings.margins == Margins.NARROW && settings.position == Position.CENTER && !settings.borderLines

    private fun runJob(
        context: Context,
        printer: DiscoveredPrinter,
        doc: PrintDocument,
        pages: List<Int>,
        requested: PrintSettings,
        onBacks: ((PendingBacks) -> Unit)?,
        control: JobControl,
        onStage: (JobStage) -> Unit
    ): PrintResult {
        if (pages.isEmpty()) return PrintResult.Failure("Pick at least one page.")
        onStage(JobStage.Connecting)
        // Ask the printer what it supports (paper, quality, copies, Create-Job) and where it takes jobs.
        val facts = runCatching { IppPrinter.lookup(printer, control) }.getOrNull()
        control.throwIfCancelled()
        val advertised = IppPrinter.preparedTarget(printer, askPrinter = false)
        val target = facts?.let { f ->
            IppPrinter.Target(f.httpUrl, f.printerUri, f.formats.ifEmpty { advertised.first?.formats.orEmpty() }, f.operations)
        } ?: advertised.first ?: return PrintResult.Failure(advertised.second ?: "Couldn't reach the printer.")
        val caps = facts?.caps
        val duplex = (facts?.duplex ?: printer.duplex) == true

        val format = OutputFormat.choose(target.formats)
            ?: return PrintResult.Failure(
                "This printer only takes ${target.formats.joinToString { IppPrinter.shortFormat(it) }}, " +
                    "which PrintJet can't make yet."
            )
        // Saved settings may say colour; a black-and-white printer gets grey pages and is asked
        // for monochrome, as the print screen shows.
        var settings = forPrinter(doc.settingsFor(requested), facts?.color ?: printer.color)
        var plan = plan(doc, pages, settings, caps, duplex, format)
        if (plan.isManual && onBacks == null) {
            // Nobody to turn the stack over (the system print menu): one side only.
            settings = settings.copy(sides = TwoSided.ONE, layout = if (settings.layout == Layout.BOOKLET) Layout.SINGLE else settings.layout)
            plan = plan(doc, pages, settings, caps, duplex, format)
        }
        if (plan.sheets == 0) return PrintResult.Failure("Pick at least one page.")
        // What Cancel print will say it stopped: side 1 of a job by hand, else the whole job.
        control.scope = JobControl.Scope(
            part = if (plan.isManual) StopPart.SIDE_ONE else StopPart.WHOLE,
            sheets = if (plan.isManual) plan.passes[0].size else plan.sheets,
            perJob = if (format == OutputFormat.JPEG) (if (plan.isManual) 1 else plan.printerCopies) else null,
            twoSided = plan.printerDuplex != null,
            printer = printer.displayName
        )
        // Drawn at its real size (the passport sheet): the printer is asked not to shrink it into
        // its margins, which IPP's default "auto" scaling does to a full-page PDF or JPEG.
        val options = JobAttributes.options(settings, plan, caps, duplex, actualSize = doc.actualSize)
        // One folder per job: the app and the print service can run jobs at the same time.
        val dir = File(context.cacheDir, "print-output/${System.nanoTime()}").apply { mkdirs() }
        // How a duplex printer wants raster backs drawn; PDF backs are the printer's business.
        val back = (caps ?: PrinterCaps()).sheetBack(format, printer.urfTxt)
        val total = plan.faces.size
        var prepared = 0
        val preparing = { _: Int ->
            control.throwIfCancelled()
            onStage(JobStage.Preparing(minOf(++prepared, total), total))
        }
        Log.i(TAG, "job '${doc.jobTitle}': ${pages.size} pages on ${plan.sheets} sheets (${plan.sides}) as ${format.label} to ${target.httpUrl}")

        var backsDir: File? = null
        return try {
            val original = format == OutputFormat.PDF && canSendOriginal(doc, pages, settings, plan)
            val fronts = if (original) listOf(doc.pdfFile!!)
            else write(doc, plan.passes[0], settings, format, plan.printerDuplex, options, dir, "side1", preparing, control, back)
            var pending: PendingBacks? = null
            if (plan.isManual) {
                // Side 2 is made before side 1 is sent, so a problem doesn't waste paper, and kept
                // outside the cache so it is still there after PrintJet is closed.
                val id = System.currentTimeMillis()
                backsDir = ManualDuplex.newDir(context, id)
                val backs = write(doc, plan.passes[1], settings, format, null, options, backsDir, "side2", preparing, control)
                pending = PendingBacks(
                    jobId = id, title = doc.jobTitle, printerKey = printer.key, printerName = printer.displayName,
                    httpUrl = target.httpUrl, printerUri = target.printerUri, mime = format.mime,
                    files = backs.map { it.path }, options = options.copy(copies = 1),
                    sheets = plan.passes[0].size, pages = plan.faces.sumOf { it.placements.size },
                    flip = if (settings.layout == Layout.BOOKLET) FlipEdge.SHORT else settings.flip,
                    booklet = settings.layout == Layout.BOOKLET, from = doc.from.map { it.id }
                )
            }
            val sideOne = send(target, format, fronts, doc.jobTitle, if (plan.isManual) options.copy(copies = 1) else options, control, onStage)
            if (pending != null) {
                if (sideOne is PrintResult.Success) {
                    control.throwIfCancelled()
                    // Side 1's jobs, so Cancel print at the turn-over can stop side 1 if it is still printing.
                    onBacks?.invoke(pending.copy(sideOneJobs = control.printerJobs().map { it.id }, createJob = target.createsJobs))
                    backsDir = null
                    PrintResult.Success("Side 1 is printing. Turn the stack over, then print side 2.")
                } else sideOne
            } else sideOne
        } catch (e: JobCancelledException) {
            throw e
        } catch (e: OutOfMemoryError) {
            PrintResult.Failure("The page was too large to prepare on this phone. Try fewer pages at once.")
        } catch (e: Exception) {
            Log.w(TAG, "job failed", e)
            PrintResult.Failure("Couldn't prepare the document: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            dir.deleteRecursively()
            backsDir?.deleteRecursively()
        }
    }

    /** The dots for each inch of pages drawn again for a printer that takes PDF; an ID card has small print. */
    internal fun pdfDpi(doc: PrintDocument, settings: PrintSettings): Int =
        if (doc.kind == PrintDocument.Kind.IMAGES || doc.actualSize || settings.quality == Quality.BEST) 300 else 200

    /** One pass of faces as files to send: a PDF, a raster file, or one JPEG per face. */
    private fun write(
        doc: PrintDocument,
        faces: List<Face>,
        settings: PrintSettings,
        format: OutputFormat,
        printerDuplex: FlipEdge?,
        options: JobOptions,
        dir: File,
        name: String,
        onFace: (Int) -> Unit,
        control: JobControl,
        back: SheetBack = SheetBack.NORMAL
    ): List<File> = when (format) {
        OutputFormat.PDF -> {
            listOf(File(dir, "$name.pdf").also { doc.writeFacesPdf(it, faces, settings, pdfDpi(doc, settings), onFace) })
        }
        OutputFormat.PWG, OutputFormat.URF -> {
            val sheet = RasterSheet(
                widthPoints = settings.paper.widthPt,
                heightPoints = settings.paper.heightPt,
                mediaKeyword = options.media ?: settings.paper.keyword,
                duplex = printerDuplex != null,
                tumble = printerDuplex == FlipEdge.SHORT
            )
            listOf(File(dir, "$name.raster").also { writeRaster(doc, faces, settings, format, sheet, back, it, onFace, control) })
        }
        OutputFormat.JPEG -> {
            val (w, h) = sheetPixels(settings, RASTER_DPI)
            faces.mapIndexed { n, face ->
                onFace(n)
                val bmp = doc.renderFace(face, settings, w, h, grey = !settings.color)
                val file = File(dir, "$name-$n.jpg")
                val jpeg = try {
                    java.io.ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
                } finally {
                    bmp.recycle()
                }
                // With print-scaling "none" the printer sizes a JPEG by its density: give it the real one.
                file.writeBytes(if (doc.actualSize) JpegFile.settingDpi(jpeg, RASTER_DPI) else jpeg)
                file
            }
        }
    }

    private fun send(
        target: IppPrinter.Target,
        format: OutputFormat,
        files: List<File>,
        title: String,
        options: JobOptions,
        control: JobControl,
        onStage: (JobStage) -> Unit
    ): PrintResult {
        var last: PrintResult = PrintResult.Failure("Nothing was sent.")
        files.forEachIndexed { n, f ->
            val name = if (files.size == 1) title else "$title (${n + 1}/${files.size})"
            last = IppPrinter.sendFile(target, format.mime, f, name, options, control) {
                onStage(JobStage.Sending(it, n + 1, files.size))
            }
            if (last is PrintResult.Failure) return last
        }
        return last
    }

    private fun sheetPixels(settings: PrintSettings, dpi: Int) =
        settings.paper.widthPt * dpi / 72 to settings.paper.heightPt * dpi / 72

    private fun writeRaster(
        doc: PrintDocument,
        faces: List<Face>,
        settings: PrintSettings,
        format: OutputFormat,
        sheet: RasterSheet,
        back: SheetBack,
        file: File,
        onPage: (Int) -> Unit,
        control: JobControl
    ) {
        val (w, h) = sheetPixels(settings, RASTER_DPI)
        var current: Bitmap? = null
        val rowPixels = IntArray(w)
        val rasterPages = faces.mapIndexed { index, face ->
            val (flipX, flipY) = mirrorFor(index, sheet, back)
            RasterPage(w, h, RASTER_DPI, settings.color) { y, into ->
                // A page is 3,500 rows: Cancel print stops it within a few.
                if (y % 64 == 0) control.throwIfCancelled()
                if (y == 0) {
                    current?.recycle()
                    current = doc.renderFace(face, settings, w, h, grey = !settings.color)
                }
                val bmp = current!!
                rasterRow(y, h, settings.color, flipX, flipY, rowPixels, into) { srcY, px -> bmp.getPixels(px, 0, w, 0, srcY, w, 1) }
            }
        }
        try {
            FileOutputStream(file).use { out ->
                if (format == OutputFormat.PWG) Raster.writePwg(out, sheet, rasterPages, onPage)
                else Raster.writeUrf(out, sheet, rasterPages, onPage)
            }
        } finally {
            current?.recycle()
        }
    }

    /**
     * Whether the side at [index] of a raster job is mirrored left-right and top-bottom: only the
     * backs (odd sides) of a job the printer prints on both sides, as its [back] rule says.
     */
    internal fun mirrorFor(index: Int, sheet: RasterSheet, back: SheetBack): Pair<Boolean, Boolean> =
        if (sheet.duplex && index % 2 == 1) back.mirror(sheet.tumble) else false to false

    /**
     * Fills [into] with raster row [y] (RGB, or grey when not [color]) of a sheet [h] rows tall,
     * read with [readRow] into [row] as ARGB, mirrored as asked.
     */
    internal fun rasterRow(
        y: Int,
        h: Int,
        color: Boolean,
        flipX: Boolean,
        flipY: Boolean,
        row: IntArray,
        into: ByteArray,
        readRow: (srcY: Int, into: IntArray) -> Unit
    ) {
        readRow(if (flipY) h - 1 - y else y, row)
        val w = row.size
        var o = 0
        for (i in 0 until w) {
            val px = row[if (flipX) w - 1 - i else i]
            val r = (px shr 16) and 0xff
            val g = (px shr 8) and 0xff
            val b = px and 0xff
            if (color) {
                into[o++] = r.toByte()
                into[o++] = g.toByte()
                into[o++] = b.toByte()
            } else {
                into[o++] = ((r * 299 + g * 587 + b * 114) / 1000).toByte()
            }
        }
    }
}
