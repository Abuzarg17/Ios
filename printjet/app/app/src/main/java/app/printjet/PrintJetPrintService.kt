package app.printjet

import android.os.Handler
import android.os.Looper
import android.print.PrintAttributes
import android.print.PrintJobId
import android.print.PrinterCapabilitiesInfo
import android.print.PrinterId
import android.print.PrinterInfo
import android.printservice.PrintJob
import android.printservice.PrintService
import android.printservice.PrinterDiscoverySession
import android.util.Log
import java.io.FileInputStream
import app.printjet.files.Library
import app.printjet.lock.publicTitle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Puts PrintJet in Android's system Print menu. It has no print screen of its own there: the
 * PDF goes straight to the printer over IPP with the settings chosen in the system dialog.
 */
class PrintJetPrintService : PrintService() {

    private val main = Handler(Looper.getMainLooper())

    // Printers seen by any discovery session, keyed by local id, so a queued job can find its target.
    private val known = HashMap<String, DiscoveredPrinter>()

    /** Cancel print for each job running here, by the system's job id. Main thread only. */
    private val controls = HashMap<PrintJobId, JobControl>()

    override fun onCreatePrinterDiscoverySession(): PrinterDiscoverySession = Session()

    /**
     * The system print notification's Cancel: the same Cancel print as PrintJet's own. The job's
     * thread stops preparing or sending, asks the printer to cancel what it has (Cancel-Job), and
     * then reports the job cancelled. A job not running here is just cancelled.
     */
    override fun onRequestCancelPrintJob(printJob: PrintJob) {
        val control = printJob.id?.let { controls[it] }
        if (control == null) printJob.cancel() else control.cancel()
    }

    override fun onPrintJobQueued(printJob: PrintJob) {
        val printer = printJob.info.printerId?.localId?.let { known[it] }
        Log.i(TAG, "job queued: '${printJob.info.label}' for ${printJob.info.printerId?.localId} (known: ${printer != null})")
        if (printer == null) {
            printJob.fail("PrintJet lost track of this printer. Open the print dialog again and pick it.")
            return
        }
        if (!printJob.start()) return
        val data = printJob.document.data
        if (data == null) {
            printJob.fail("The app sent an empty document.")
            return
        }
        val jobName = printJob.info.label ?: "PrintJet job"
        // PrintJob answers on the main thread only (it throws IllegalAccessError elsewhere), so
        // the job's settings are read here, not on the job's thread.
        val settings = settingsFor(printJob)
        val id = printJob.id
        val control = JobControl()
        if (id != null) controls[id] = control

        Thread {
            val sent = try {
                // Copy the app's PDF, then let PrintRunner send it as PDF, or as raster or JPEG
                // when that is all the printer takes.
                val file = java.io.File(cacheDir, "service-job-${System.nanoTime()}.pdf")
                FileInputStream(data.fileDescriptor).use { input -> file.outputStream().use { input.copyTo(it) } }
                try {
                    PrintDocument.fromPdf(file, jobName).use { doc ->
                        doc.jobTitle = Library.of(this).tree.publicTitle(jobName)
                        PrintRunner.run(this, printer, doc, (0 until doc.pageCount).toList(), settings, control = control) {}
                    }
                } finally {
                    file.delete()
                }
            } catch (e: Exception) {
                PrintResult.Failure("Couldn't read the document: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                runCatching { data.close() }
            }
            // The system's job stays open while the printer prints, so its Cancel still reaches the printer.
            val result = PrintRunner.watch(control, sent) {}
            Log.i(TAG, "job result: $result")
            // PrintJob methods must be called on the main thread.
            main.post {
                if (id != null) controls.remove(id)
                when (result) {
                    is PrintResult.Success -> printJob.complete()
                    is PrintResult.Failure -> printJob.fail(result.message)
                    is PrintResult.Cancelled -> printJob.cancel()
                }
            }
        }.start()
    }

    private fun settingsFor(job: PrintJob): PrintSettings {
        val o = optionsFor(job)
        val paper = Paper.entries.firstOrNull { it.keyword == o.media } ?: Paper.defaultFor(java.util.Locale.getDefault().country)
        return PrintSettings(
            copies = o.copies,
            color = o.color != false,
            paper = paper,
            sides = if (o.sides == Sides.LONG_EDGE || o.sides == Sides.SHORT_EDGE) TwoSided.PRINTER else TwoSided.ONE,
            flip = if (o.sides == Sides.SHORT_EDGE) FlipEdge.SHORT else FlipEdge.LONG
        )
    }

    private fun optionsFor(job: PrintJob): JobOptions {
        val attrs = job.info.attributes
        val sides = when (attrs.duplexMode) {
            PrintAttributes.DUPLEX_MODE_LONG_EDGE -> Sides.LONG_EDGE
            PrintAttributes.DUPLEX_MODE_SHORT_EDGE -> Sides.SHORT_EDGE
            PrintAttributes.DUPLEX_MODE_NONE -> Sides.ONE_SIDED
            else -> null
        }
        val color = when (attrs.colorMode) {
            PrintAttributes.COLOR_MODE_COLOR -> true
            PrintAttributes.COLOR_MODE_MONOCHROME -> false
            else -> null
        }
        val media = attrs.mediaSize?.id?.let { MEDIA_KEYWORDS[it] }
        return JobOptions(copies = job.info.copies.coerceAtLeast(1), color = color, sides = sides, media = media)
    }

    private inner class Session : PrinterDiscoverySession() {
        private val discovery = PrinterDiscovery(this@PrintJetPrintService)
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        private var collector: Job? = null

        override fun onStartPrinterDiscovery(priorityList: MutableList<PrinterId>) {
            collector?.cancel()
            collector = scope.launch {
                discovery.printers.collect { list ->
                    val infos = list.map { p ->
                        known[p.key] = p
                        infoFor(p, withCapabilities = false)
                    }
                    val currentIds = infos.map { it.id }.toSet()
                    val stale = printers.map { it.id }.filter { it !in currentIds }
                    if (stale.isNotEmpty()) removePrinters(stale)
                    if (infos.isNotEmpty()) addPrinters(infos)
                }
            }
            discovery.start(force = true)
        }

        override fun onStopPrinterDiscovery() {
            discovery.stop()
        }

        override fun onValidatePrinters(printerIds: MutableList<PrinterId>) {}

        override fun onStartPrinterStateTracking(printerId: PrinterId) {
            val p = known[printerId.localId] ?: return
            addPrinters(listOf(infoFor(p, withCapabilities = true)))
        }

        override fun onStopPrinterStateTracking(printerId: PrinterId) {}

        override fun onDestroy() {
            discovery.stop()
            scope.cancel()
        }

        private fun infoFor(p: DiscoveredPrinter, withCapabilities: Boolean): PrinterInfo {
            val id = generatePrinterId(p.key)
            val blocked = if (OutputFormat.choose(p.formats) != null) null
                else IppPrinter.unsupportedDocumentReason(p, "application/pdf")
            val builder = PrinterInfo.Builder(
                id,
                p.displayName,
                if (blocked == null) PrinterInfo.STATUS_IDLE else PrinterInfo.STATUS_UNAVAILABLE
            )
            builder.setDescription(blocked ?: p.subtitle)
            if (withCapabilities && blocked == null) builder.setCapabilities(capabilitiesFor(id, p))
            return builder.build()
        }

        private fun capabilitiesFor(id: PrinterId, p: DiscoveredPrinter): PrinterCapabilitiesInfo {
            val canColor = p.color != false
            val colorModes = if (canColor) {
                PrintAttributes.COLOR_MODE_COLOR or PrintAttributes.COLOR_MODE_MONOCHROME
            } else PrintAttributes.COLOR_MODE_MONOCHROME
            val builder = PrinterCapabilitiesInfo.Builder(id)
                .addMediaSize(PrintAttributes.MediaSize.ISO_A4, true)
                .addMediaSize(PrintAttributes.MediaSize.NA_LETTER, false)
                .addMediaSize(PrintAttributes.MediaSize.NA_LEGAL, false)
                .addMediaSize(PrintAttributes.MediaSize.ISO_A5, false)
                .addResolution(PrintAttributes.Resolution("300dpi", "300 dpi", 300, 300), true)
                .setColorModes(
                    colorModes,
                    if (canColor) PrintAttributes.COLOR_MODE_COLOR else PrintAttributes.COLOR_MODE_MONOCHROME
                )
                .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
            if (p.duplex == true) {
                builder.setDuplexModes(
                    PrintAttributes.DUPLEX_MODE_NONE or PrintAttributes.DUPLEX_MODE_LONG_EDGE or PrintAttributes.DUPLEX_MODE_SHORT_EDGE,
                    PrintAttributes.DUPLEX_MODE_NONE
                )
            }
            return builder.build()
        }
    }

    private companion object {
        const val TAG = "PrintJet"

        // Android media-size ids to IPP "media" keywords (PWG 5101.1).
        val MEDIA_KEYWORDS = mapOf(
            PrintAttributes.MediaSize.ISO_A4.id to "iso_a4_210x297mm",
            PrintAttributes.MediaSize.ISO_A5.id to "iso_a5_148x210mm",
            PrintAttributes.MediaSize.NA_LETTER.id to "na_letter_8.5x11in",
            PrintAttributes.MediaSize.NA_LEGAL.id to "na_legal_8.5x14in"
        )
    }
}
