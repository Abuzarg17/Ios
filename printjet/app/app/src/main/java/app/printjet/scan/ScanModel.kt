package app.printjet.scan

import android.app.Application
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.printjet.DiscoveredPrinter
import app.printjet.Paper
import app.printjet.PrintDocument
import app.printjet.PrintJobs
import app.printjet.PrintSettings
import app.printjet.TwoSided
import app.printjet.files.DocNames
import app.printjet.files.Library
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the user picks on the Scan and Copy screens. Remembered between runs. */
data class ScanOptions(
    val source: Escl.Source = Escl.Source.PLATEN,
    val color: Escl.ColorMode = Escl.ColorMode.COLOR,
    val resolution: Int = 300,
    val size: Escl.Size = Escl.Size.A4,
    val format: Escl.Format = Escl.Format.PDF,
    val duplex: Boolean = false,
    val copies: Int = 1,
    val copyColor: Boolean = false
) {
    val paper: Paper get() = if (size == Escl.Size.LETTER) Paper.LETTER else Paper.A4
}

/** The chosen scanner, as the screen's scanner card shows it. */
sealed class ScannerState {
    data object Looking : ScannerState()
    data class Connecting(val scanner: Scanner) : ScannerState()
    data class Ready(val scanner: Scanner, val caps: Escl.Capabilities, internal val client: ScannerClient?) : ScannerState()
    data class Unreachable(val scanner: Scanner, val message: String) : ScannerState()
}

/** A scan or copy in progress. */
data class ScanWork(val copy: Boolean, val pages: Int, val stage: String)

/** Remembers each local scanner's certificate (see [LocalPinTrust]). */
class PrefsPinStore(context: Context) : PinStore {
    private val prefs = context.getSharedPreferences("printjet-scan-pins", Context.MODE_PRIVATE)
    override fun pin(host: String) = prefs.getString(host, null)
    override fun save(host: String, pin: String) { prefs.edit().putString(host, pin).apply() }
    override fun forget(host: String) { prefs.edit().remove(host).apply() }
}

/**
 * Scanning over Wi-Fi (eSCL) and Copy. Outlives the screen, so a scan carries on and its pages
 * stay when the user looks at something else; pages are kept on disk ([PageStore]).
 */
class ScanModel(app: Application) : AndroidViewModel(app) {

    private val prefs = app.getSharedPreferences("printjet-scan", Context.MODE_PRIVATE)
    val pins = PrefsPinStore(app)
    private val discovery = ScannerDiscovery(app)

    /** Pages of the scan being put together. */
    val pages = PageStore(
        // "scan" in a folder of its own, as it goes beside a document in My files (Library.side).
        File(app.noBackupFilesDir, "scans/printer/${Library.SCAN}").also { dir ->
            val before = File(app.noBackupFilesDir, "scans/escl")
            if (before.isDirectory && !dir.exists()) {
                dir.parentFile?.mkdirs()
                before.renameTo(dir)
            }
        }
    )
    /** A copy's pages, cleared for each copy. */
    private val copyPages = PageStore(File(app.noBackupFilesDir, "scans/copy"))

    private val probed = MutableStateFlow<List<Scanner>>(emptyList())
    private val demo = MutableStateFlow(false)

    val scanners: StateFlow<List<Scanner>> = combine(discovery.scanners, probed, demo) { found, extra, d ->
        if (d) listOf(DEMO_SCANNER)
        else (found + extra.filter { e -> found.none { it.host == e.host } }).distinctBy { it.id }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _state = MutableStateFlow<ScannerState>(ScannerState.Looking)
    val state: StateFlow<ScannerState> = _state

    private val _options = MutableStateFlow(loadOptions())
    val options: StateFlow<ScanOptions> = _options

    private val _work = MutableStateFlow<ScanWork?>(null)
    val work: StateFlow<ScanWork?> = _work

    /** A message for the user (an error, or what happened); cleared when read. */
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message

    private var chosenId: String? = prefs.getString("scanner", null)
    private var preferredHost: String? = null
    private var probeJob: Job? = null
    private var connectJob: Job? = null
    private var scanJob: Job? = null
    private var activeClient: ScannerClient? = null
    private var started = false

    init {
        viewModelScope.launch {
            scanners.collect { list -> pickScanner(list) }
        }
    }

    // ---- finding the scanner ----

    /**
     * Starts looking for scanners. [printerHosts] are the addresses of printers PrintJet knows,
     * tried at /eSCL if nothing advertises a scanner within a few seconds; [chosenHost] is the
     * printer chosen on Home, whose scanner is preferred.
     */
    fun start(printerHosts: List<String>, chosenHost: String?) {
        if (demo.value) return
        preferredHost = chosenHost
        if (!started) {
            started = true
            discovery.start()
        }
        probeJob?.cancel()
        probeJob = viewModelScope.launch {
            delay(3_000)
            val hosts = (listOfNotNull(chosenHost) + printerHosts).distinct()
                .filter { h -> scanners.value.none { it.host == h } }
            // In parallel: a printer that is off costs a few seconds per address tried.
            val answered = withContext(Dispatchers.IO) {
                hosts.take(8).map { host -> async { probe(host) } }.awaitAll().filterNotNull()
            }
            answered.forEach { found(it) }
            if (scanners.value.isEmpty() && _state.value is ScannerState.Looking) {
                _state.value = ScannerState.Unreachable(
                    Scanner("none", "No scanner found", emptyList()),
                    "No scanner answered on this Wi-Fi. Turn the printer on, or choose it in Printers first."
                )
            }
        }
    }

    /** Whether scanner discovery is running (for tests). */
    internal val isLooking: Boolean get() = started

    fun stop() {
        started = false
        probeJob?.cancel()
        discovery.stop()
    }

    /**
     * Looks again, e.g. after the printer was turned on: connects to the scanner that didn't
     * answer (or the one picked by hand) at once. The scanner list itself may not change, so
     * waiting for it to pick a scanner would leave the card at "Looking" for good.
     */
    fun refresh(printerHosts: List<String>, chosenHost: String?) {
        val failed = (_state.value as? ScannerState.Unreachable)?.scanner?.takeIf { it.bases.isNotEmpty() }
        stop()
        start(printerHosts, chosenHost)
        val list = scanners.value
        val target = list.firstOrNull { it.id == chosenId }
            ?: failed?.let { f -> list.firstOrNull { it.id == f.id } ?: f }
        if (target != null) {
            connect(target)
        } else {
            _state.value = ScannerState.Looking
            pickScanner(list)
        }
    }

    /** A scanner found at a printer's address; also the test hook for "found on the network". */
    internal fun found(scanner: Scanner) {
        probed.value = (probed.value + scanner).distinctBy { it.id }
    }

    private fun probe(host: String): Scanner? {
        for (base in ScannerDiscovery.candidates(host)) {
            val caps = runCatching { ScannerClient(base, pins).capabilities(3_000) }.getOrNull() ?: continue
            Log.i(TAG, "eSCL found at $base: ${caps.makeAndModel}")
            return Scanner("printer:$host", caps.makeAndModel.ifBlank { host }, listOf(base))
        }
        return null
    }

    private fun pickScanner(list: List<Scanner>) {
        val current = when (val s = _state.value) {
            is ScannerState.Connecting -> s.scanner
            is ScannerState.Ready -> s.scanner
            is ScannerState.Unreachable -> s.scanner
            ScannerState.Looking -> null
        }
        if (current != null && list.any { it.id == current.id && it.bases == current.bases } && _state.value !is ScannerState.Unreachable) return
        val pick = list.firstOrNull { it.id == chosenId }
            ?: list.firstOrNull { it.host == preferredHost }
            ?: list.firstOrNull()
            ?: return
        connect(pick)
    }

    fun choose(scanner: Scanner) {
        chosenId = scanner.id
        if (!scanner.isDemo) prefs.edit().putString("scanner", scanner.id).apply()
        connect(scanner)
    }

    private fun connect(scanner: Scanner) {
        if (scanner.isDemo) {
            _state.value = ScannerState.Ready(scanner, DEMO_CAPS, null)
            return
        }
        connectJob?.cancel()
        _state.value = ScannerState.Connecting(scanner)
        connectJob = viewModelScope.launch {
            var problem: String = ScanException.Unreachable().message!!
            for (base in scanner.bases) {
                val client = ScannerClient(base, pins)
                val caps = withContext(Dispatchers.IO) {
                    runCatching { client.capabilities(5_000) }
                        .onFailure { if (it is ScanException.Certificate) problem = it.message!! }
                        .getOrNull()
                }
                if (!isActive) return@launch
                if (caps != null) {
                    _state.value = ScannerState.Ready(scanner, caps, client)
                    fitOptions(caps)
                    return@launch
                }
            }
            _state.value = ScannerState.Unreachable(scanner, problem)
        }
    }

    /** Forgets the scanner's remembered certificate (after a printer reset) and connects again. */
    fun forgetCertificate() {
        val s = when (val st = _state.value) {
            is ScannerState.Unreachable -> st.scanner
            is ScannerState.Ready -> st.scanner
            else -> return
        }
        pins.forget(s.host)
        connect(s)
    }

    /** Keeps the options to what the scanner has (e.g. no feeder: back to the glass). */
    private fun fitOptions(caps: Escl.Capabilities) {
        val o = _options.value
        val n = fitted(o, caps)
        if (n != o) update(n)
    }

    fun setDemo(on: Boolean) {
        if (demo.value == on) return
        demo.value = on
        if (on) stop()
        _state.value = if (on) ScannerState.Ready(DEMO_SCANNER, DEMO_CAPS, null) else ScannerState.Looking
    }

    // ---- options ----

    /**
     * Changes the options, kept to what the connected scanner has: switching to a feeder that
     * scans at 150 or 300 dpi moves 600 to 300, rather than showing a value the menu doesn't
     * list and the scan won't use.
     */
    fun update(options: ScanOptions) {
        val caps = (_state.value as? ScannerState.Ready)?.caps
        val o = if (caps != null) fitted(options, caps) else options
        _options.value = o
        prefs.edit()
            .putString("source", o.source.name).putString("color", o.color.name).putInt("resolution", o.resolution)
            .putString("size", o.size.name).putString("format", o.format.name).putBoolean("duplex", o.duplex)
            .putInt("copies", o.copies).putBoolean("copyColor", o.copyColor)
            .apply()
    }

    private fun fitted(o: ScanOptions, caps: Escl.Capabilities): ScanOptions {
        var n = o
        if (caps.sources.isNotEmpty() && n.source !in caps.sources) n = n.copy(source = caps.sources.first())
        val res = caps.resolutions(n.source)
        if (n.resolution !in res) n = n.copy(resolution = Escl.closest(n.resolution, res))
        val modes = caps.colorModes(n.source)
        if (n.color !in modes) n = n.copy(color = modes.first())
        return n
    }

    private fun loadOptions(): ScanOptions {
        fun <T : Enum<T>> pick(key: String, values: Array<T>, fallback: T) =
            values.firstOrNull { it.name == prefs.getString(key, null) } ?: fallback
        return ScanOptions(
            source = pick("source", Escl.Source.entries.toTypedArray(), Escl.Source.PLATEN),
            color = pick("color", Escl.ColorMode.entries.toTypedArray(), Escl.ColorMode.COLOR),
            resolution = prefs.getInt("resolution", 300),
            size = pick("size", Escl.Size.entries.toTypedArray(), Escl.Size.defaultFor(Locale.getDefault().country)),
            format = pick("format", Escl.Format.entries.toTypedArray(), Escl.Format.PDF),
            duplex = prefs.getBoolean("duplex", false),
            copies = prefs.getInt("copies", 1).coerceIn(1, 99),
            copyColor = prefs.getBoolean("copyColor", false)
        )
    }

    fun consumeMessage() {
        _message.value = null
    }

    fun say(text: String) {
        _message.value = text
    }

    // ---- scanning ----

    /** Scans into the page list. */
    fun scan() = run(copy = false, printer = null, base = null, onCopy = {}, colorCopy = false)

    /**
     * Copy: scans (grey for black & white) at 300 dpi, then prints the pages on [printer] with
     * [copySettings] made from [base], the printer's saved settings. The user's saved print
     * settings are not changed. [onPrinting] runs once the job has started.
     */
    fun copy(printer: DiscoveredPrinter?, base: PrintSettings, colorPrinter: Boolean, onPrinting: () -> Unit) {
        if (printer == null) {
            say("Choose a printer for the copy first.")
            return
        }
        run(copy = true, printer = printer, base = base, onCopy = onPrinting, colorCopy = _options.value.copyColor && colorPrinter)
    }

    private fun run(copy: Boolean, printer: DiscoveredPrinter?, base: PrintSettings?, onCopy: () -> Unit, colorCopy: Boolean) {
        val ready = _state.value as? ScannerState.Ready ?: return
        if (_work.value != null) return
        val client = ready.client
        if (client == null) {
            say("This is the demo scanner. Turn off demo printers in Settings to scan from your printer.")
            return
        }
        val o = _options.value
        val settings = Escl.Settings(
            source = o.source,
            color = if (copy) (if (colorCopy) Escl.ColorMode.COLOR else Escl.ColorMode.GRAY) else o.color,
            resolution = if (copy) 300 else o.resolution,
            size = o.size,
            duplex = o.duplex
        )
        val store = if (copy) copyPages else pages
        val app = getApplication<Application>()
        _work.value = ScanWork(copy, 0, "Starting the scanner")
        activeClient = client
        scanJob = viewModelScope.launch {
            var jobUrl: String? = null
            try {
                val added = withContext(Dispatchers.IO) {
                    client.resume()
                    if (copy) copyPages.clear()
                    client.status()?.problem(settings.source)?.let { throw ScanException.NotReady(it) }
                    val xml = Escl.scanSettingsXml(settings, ready.caps)
                    jobUrl = try {
                        client.start(xml)
                    } catch (e: ScanException.Refused) {
                        // Some scanners list a 1-bit mode but refuse it for JPEG: try grey.
                        if (!xml.contains("BlackAndWhite1")) throw e
                        client.start(Escl.scanSettingsXml(settings, ready.caps, forceMode = "Grayscale8"))
                    }
                    val res = Escl.resolutionFor(settings.resolution, ready.caps.caps(settings.source))
                    var count = 0
                    _work.value = ScanWork(copy, 0, "Scanning page 1")
                    try {
                        while (true) {
                            val file = client.nextDocument(jobUrl!!, store.dir.apply { mkdirs() }) ?: break
                            count += if (file.mime.contains("pdf")) ScanImaging.addPdf(store, file.file, res).size
                            else { ScanImaging.addPicture(store, file.file, res); 1 }
                            _work.value = ScanWork(copy, count, "Scanning page ${count + 1}")
                            // The glass holds one page; some scanners scan it again on a second request.
                            if (settings.source == Escl.Source.PLATEN) break
                        }
                    } catch (e: ScanException) {
                        // A feeder that stops part way: keep the pages that came.
                        if (count == 0 || e is ScanException.Cancelled) throw e
                        _message.value = "The scanner stopped after $count ${if (count == 1) "page" else "pages"}: ${e.message}"
                    }
                    if (count == 0) throw ScanException.NothingScanned()
                    count
                }
                if (copy) {
                    _work.value = ScanWork(true, added, "Sending to the printer")
                    // Both sides scanned from the feeder: printed on both sides too (where the printer can).
                    val bothSides = settings.source == Escl.Source.FEEDER && settings.duplex && ready.caps.feederDuplex
                    printCopy(app, printer!!, base!!, o.copy(copyColor = colorCopy), bothSides, onCopy)
                }
            } catch (e: ScanException.Cancelled) {
                withContext(Dispatchers.IO) {
                    client.resume()
                    jobUrl?.let { client.cancel(it) }
                }
            } catch (e: ScanException) {
                _message.value = e.message
            } catch (e: Exception) {
                Log.w(TAG, "scan failed", e)
                _message.value = "The scan didn't finish: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                _work.value = null
                activeClient = null
            }
        }
    }

    private suspend fun printCopy(
        app: Application,
        printer: DiscoveredPrinter,
        base: PrintSettings,
        o: ScanOptions,
        twoSided: Boolean,
        onPrinting: () -> Unit
    ) {
        val doc = withContext(Dispatchers.IO) {
            val dir = File(app.cacheDir, "copy").apply { listFiles()?.forEach { it.delete() }; mkdirs() }
            val pdf = File(dir, "${ScanImaging.fileName("Copy")}.pdf")
            ScanImaging.writePdf(copyPages.pages.value, pdf, DocFilter.Mode.ORIGINAL, o.paper)
            PrintDocument.open(app, listOf(Uri.fromFile(pdf)), "application/pdf").also { pdf.delete() }
        }
        val started = PrintJobs.start(app, printer, doc, (0 until doc.pageCount).toList(), copySettings(base, o, twoSided))
        doc.close()
        withContext(Dispatchers.IO) { copyPages.clear() }
        when {
            started -> onPrinting()
            PrintJobs.busy -> _message.value = "Another job is still printing. Try the copy again when it's done."
            // Android 12+ doesn't let PrintJet start printing from the background, e.g. when the
            // scan ended after PrintJet was left.
            else -> _message.value = "Android doesn't let PrintJet start printing in the background, so the copy " +
                "didn't print. Tap Copy to try again."
        }
    }

    /** Stops the scan in progress; the scanner's job is cancelled too. */
    fun cancel() {
        activeClient?.abort()
    }

    // ---- pages out ----

    /** The pages as one PDF in the shared folder. */
    suspend fun buildPdf(): File = withContext(Dispatchers.IO) {
        val f = File(ScanImaging.sharedDir(getApplication()), "${DocNames.next(getApplication())}.pdf")
        ScanImaging.writePdf(pages.pages.value, f, DocFilter.Mode.ORIGINAL, _options.value.paper, quality = PictureQuality.chosen(getApplication()))
        f
    }

    /** One JPEG per page in the shared folder. */
    suspend fun buildJpegs(): List<File> = withContext(Dispatchers.IO) {
        ScanImaging.writeJpegs(pages.pages.value, ScanImaging.sharedDir(getApplication()), DocNames.next(getApplication()), PictureQuality.chosen(getApplication()))
    }

    // The page index is a small file, but it is still disk work: kept off the main thread.
    fun rotate(page: ScanPage, degrees: Int) = viewModelScope.launch(Dispatchers.IO) { pages.rotate(page.id, degrees) }
    fun move(page: ScanPage, by: Int) = viewModelScope.launch(Dispatchers.IO) { pages.move(page.id, by) }
    fun remove(page: ScanPage) = viewModelScope.launch(Dispatchers.IO) { pages.remove(page.id) }
    fun clear() = viewModelScope.launch(Dispatchers.IO) { pages.clear() }

    override fun onCleared() {
        stop()
        activeClient?.abort()
    }

    companion object {
        private const val TAG = "PrintJet"

        /**
         * A copy's print settings: its copies, colour and paper, printed plainly, one page to a
         * sheet, fitted with the usual narrow margins, centred, whatever layout, scaling, margins
         * or paper type were last used to print on this printer. So a PDF printer gets the copy's
         * PDF as it is (the scanner's own JPEGs) and fits it to its printable area; raster and
         * JPEG printers get the narrow margins, about 5% smaller than the original. Two-sided when
         * both sides were scanned: by the printer, or by hand where it can't (the print engine's
         * rule for every job). Kept from [saved]: the print quality, and how this printer's backs
         * come out when turned by hand.
         */
        internal fun copySettings(saved: PrintSettings, o: ScanOptions, bothSides: Boolean): PrintSettings =
            PrintSettings(
                copies = o.copies,
                color = o.copyColor,
                paper = o.paper,
                sides = if (bothSides) TwoSided.PRINTER else TwoSided.ONE,
                quality = saved.quality,
                reverseBacks = saved.reverseBacks,
                rotateBacks = saved.rotateBacks
            )

        val DEMO_SCANNER = Scanner("demo", "HP OfficeJet Pro 9010 series", listOf("http://192.168.1.42:80/eSCL"), "platen,adf", isDemo = true)

        val DEMO_CAPS = Escl.Capabilities(
            version = "2.63",
            makeAndModel = "HP OfficeJet Pro 9010 series",
            platen = Escl.InputCaps(listOf("BlackAndWhite1", "Grayscale8", "RGB24"), listOf("image/jpeg", "application/pdf"), listOf(150, 300, 600), 2550, 3508),
            feeder = Escl.InputCaps(listOf("Grayscale8", "RGB24"), listOf("image/jpeg", "application/pdf"), listOf(150, 300), 2550, 4200),
            feederDuplex = true
        )
    }
}
