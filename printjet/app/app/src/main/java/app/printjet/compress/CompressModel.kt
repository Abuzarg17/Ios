package app.printjet.compress

import android.app.Application
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import app.printjet.files.Doc
import app.printjet.files.Library
import app.printjet.pdftools.PdfFile
import app.printjet.pdftools.PdfModel
import app.printjet.scan.ScanImaging
import app.printjet.zip.ZipWork
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What is known about the chosen PDF: about how large it gets at each level, and what to watch out for. */
class ToCompress(val size: Long, val estimates: Map<Level, Long>, val signed: Boolean, val tooBig: Boolean, val scan: Boolean)

/** Compress: a smaller copy of a PDF. It is made first, so what it saves is known before it is kept. */
class CompressModel(app: Application) : PdfModel(app, COPIES) {

    private val library = Library.of(app)

    /** Starts at Optimal for each file. */
    private val _level = MutableStateFlow(Level.OPTIMAL)
    val level: StateFlow<Level> = _level

    private val _work = MutableStateFlow<ZipWork?>(null)
    val work: StateFlow<ZipWork?> = _work

    private val _result = MutableStateFlow<File?>(null)

    /** The smaller PDF, until another level or file is chosen. */
    val result: StateFlow<File?> = _result

    /** The levels that made this file no smaller: nothing is promised for them any more. */
    var noSmaller by mutableStateOf(emptySet<Level>())
        private set

    /** The result is only here: neither saved nor shared yet. */
    var unsaved by mutableStateOf(false)
        private set
    override val losesWork: Boolean get() = unsaved

    /** What is kept beside the old document, for the new one: its page pictures are smaller too. */
    val side: File? get() = (handed ?: made)?.let { File(it, "side") }?.takeIf { it.isDirectory }

    /** Whether the result is being saved right now; it stays until that is over, also when the tool is left. */
    var saving: () -> Boolean = { false }

    /** The folder of the result: one for each, so that an old one can still be saved while the next is made. */
    private var made: File? = null

    /** The one being saved: its [side] is asked for a moment after its PDF, when the tool may be closed. */
    private var handed: File? = null
    private var job: Job? = null

    init {
        File(app.cacheDir, MADE).listFiles { f -> !f.name.startsWith(RUN) }?.forEach { it.deleteRecursively() }
    }

    /** The document in My files it came from. */
    fun docOf(file: PdfFile): Doc? = library.docAt(file.from)

    suspend fun look(file: PdfFile): ToCompress = withContext(Dispatchers.IO) {
        val scan = docOf(file)?.scanned == true
        val tooBig = Compressor.isTooBig(file.file, scan)
        if (tooBig) say(Compressor.TOO_BIG)
        ToCompress(
            file.file.length(), Level.entries.associateWith { Compressor.estimate(file.file.length(), file.pages, it, scan, SCAN_PART) },
            signed = !tooBig && Compressor.isSigned(getApplication(), file.file), tooBig = tooBig, scan = scan
        )
    }

    fun choose(level: Level) {
        if (level == _level.value || _work.value != null) return
        _level.value = level
        drop()
    }

    private fun drop() {
        _result.value = null
        unsaved = false
        made?.let(::clear)
        made = null
    }

    private fun clear(folder: File) {
        val saving = saving
        clearing.launch {
            while (saving()) delay(50)
            folder.deleteRecursively()
        }
    }

    /** It was saved, or handed to another app. */
    fun given() {
        unsaved = false
    }

    override fun forgot() {
        _level.value = Level.OPTIMAL
        noSmaller = emptySet()
        job?.cancel()
        drop()
    }

    fun compress() {
        val file = files.value.firstOrNull() ?: return
        if (_work.value != null) return
        say(null)
        val level = _level.value
        val before = job
        _work.value = ZipWork("Compressing", 0f)
        job = viewModelScope.launch {
            var folder: File? = null
            try {
                before?.cancelAndJoin()
                // What lies beside a newer version belongs to other pages.
                val doc = docOf(file)?.takeIf { it.changed == file.version }
                drop()
                val to = File(File(getApplication<Application>().cacheDir, MADE), "$RUN-${System.nanoTime()}").also { folder = it }
                val out = File(to, "${Library.clean(file.name)}.pdf")
                val scan = doc?.scanned == true
                val old = doc?.let(library::side)?.takeIf { it.isDirectory }
                // Making the pictures beside a scan smaller takes about as long as the pages do.
                val beside = withContext(Dispatchers.IO) { to.mkdirs(); old?.let { Compressor.sidePictures(it).size } ?: 0 }
                val all = file.pages + beside
                Compressor.compress(getApplication(), file.file, level, out, scan) { n, _ -> _work.value = ZipWork("Compressing", n.toFloat() / all) }
                var n = file.pages
                if (old != null) Compressor.compressSide(getApplication(), old, level, File(to, "side"), scan) { _work.value = ZipWork("Compressing", (++n).toFloat() / all) }
                library.madeFrom(out, library.sourcesOf(listOfNotNull(file.from)), secret = file.hadPassword)
                made = to
                handed = null
                folder = null
                unsaved = true
                _result.value = out
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("PrintJet", "not compressed", e)
                if (e is NotSmallerException) noSmaller = noSmaller + level
                say(
                    if (e is NotSmallerException && level != Level.HIGH) "With this level the PDF doesn't get any smaller."
                    else if (e.message?.endsWith(".") == true) e.message else "This PDF couldn't be compressed. Try again."
                )
            } finally {
                folder?.let(::clear)
                _work.value = null
            }
        }
    }

    fun cancel() {
        job?.cancel()
    }

    /** The result where other apps may read it. */
    suspend fun shared(): List<File> = withContext(Dispatchers.IO) {
        val from = checkNotNull(_result.value) { "Compress the PDF first." }
        handed = from.parentFile
        listOf(from.copyTo(File(ScanImaging.sharedDir(getApplication()), from.name), overwrite = true))
    }

    override fun close() {
        job?.cancel()
        _level.value = Level.OPTIMAL
        noSmaller = emptySet()
        drop()
        super.close()
    }

    override fun onCleared() {
        drop()
        super.onCleared()
    }

    companion object {
        private const val COPIES = "compress"
        private const val MADE = "compressed"

        /** Where its files are, in the cache. */
        internal val FOLDERS = listOf(COPIES, MADE)

        /** Tells this run's folders from those that were left when Android closed PrintJet. */
        private val RUN = System.currentTimeMillis().toString()

        /** The size of a scan here, which is less than for one that is shared. */
        private const val SCAN_PART = 0.6

        /** Goes on after the tool and its screen are gone. */
        private val clearing = CoroutineScope(Dispatchers.IO + SupervisorJob())
    }
}
