package app.printjet.pdftools

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.util.LruCache
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.printjet.ToolModel
import app.printjet.files.Doc
import app.printjet.files.Library
import app.printjet.files.clearFolder
import app.printjet.ui.Shortcut
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * A PDF the user picked: PrintJet's own copy, without its password. The original isn't touched.
 * [hadPassword] if it needed one: the new files won't. [from] is where it was picked. [traits]: what the one that was picked has besides its pages.
 * [version]: which state of a document of My files it is (Doc.changed); null for one from elsewhere.
 */
data class PdfFile(val name: String, val file: File, val pages: Int, val hadPassword: Boolean = false, val from: Uri? = null, val password: String? = null, val traits: PdfTraits = PdfTraits(), val version: Long? = null)

/** A picked PDF waiting for its password; [wrong] after one that didn't open it. */
data class LockedPdf(val name: String, val file: File, val wrong: Boolean = false, val from: Uri? = null, val version: Long? = null)

/** A page to work on: its size as shown, in points, and its picture, or null if it can't be drawn. */
class PagePicture(val bitmap: Bitmap?, val width: Float, val height: Float)

/**
 * A tool that works on PDFs the user picks: PrintJet's own copies of them, their passwords,
 * pictures of their pages, what it is busy with, and what to tell the user. Each such tool's
 * view model builds on this, with a [folder] of its own in the cache.
 */
abstract class PdfModel(app: Application, folder: String) : AndroidViewModel(app), ToolModel {

    protected val dir = File(app.cacheDir, folder)

    private val _files = MutableStateFlow<List<PdfFile>>(emptyList())
    val files: StateFlow<List<PdfFile>> = _files

    private val waiting = ArrayDeque<LockedPdf>()
    private val _locked = MutableStateFlow<LockedPdf?>(null)
    val locked: StateFlow<LockedPdf?> = _locked

    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = _busy

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message

    /** Opening files, or clearing up after them: one after the other, never at the same time. */
    protected var opening: Job? = null
        private set
    private var worker: Any? = null

    /** The next file that opens takes the place of those there are. */
    private var replacing = false

    init {
        // Copies left by an earlier run (Android closed PrintJet) are not needed.
        dir.deleteRecursively()
    }

    fun say(text: String?) {
        _message.value = text
    }

    /** The tool has written [doc], open here as the first file, anew: that is the version it goes on from. Its signature is gone. */
    open fun replaced(doc: Doc) {
        _files.update { all -> all.mapIndexed { i, f -> if (i == 0) f.copy(version = doc.changed, traits = f.traits.copy(signed = false)) else f } }
    }

    /** The files are replaced or left: forget what was set up for them. */
    protected open fun forgot() {}

    /** A file was opened; what is given back is worked on in its place. */
    protected open suspend fun loaded(file: PdfFile): PdfFile = file

    /** It stands in [files] now, as the last; still part of what the tool is busy with. A sentence that this throws is told to the user. */
    protected open suspend fun opened(file: PdfFile) {}

    /** Runs [block] off the main thread, with [what] shown as what the tool is busy with. */
    protected suspend fun <T> working(what: String, block: suspend () -> T): T = busyWith(what) { withContext(Dispatchers.IO) { block() } }

    /** The tool can be left and used again before the old work has stopped: that must not end the new work's mark. */
    private suspend fun <T> busyWith(what: String, block: suspend () -> T): T {
        val me = Any()
        worker = me
        _busy.value = what
        try {
            return block()
        } finally {
            if (worker === me) _busy.value = null
        }
    }

    private fun startOpening(block: suspend () -> Unit) {
        val before = opening
        opening = viewModelScope.launch {
            busyWith("Opening") {
                before?.join()
                block()
            }
        }
    }

    override fun open(files: List<Uri>, shortcut: Shortcut?) = add(files, single = true)

    /** Copies the picked PDFs in, in the order picked. [single] replaces the file there was, once a new one is open. */
    fun add(uris: List<Uri>, single: Boolean) {
        if (uris.isEmpty() || _busy.value != null) return
        _message.value = null
        startOpening {
            replacing = single
            for (uri in uris) {
                // Asked before it is copied: changed while that goes on, it counts as another one.
                val copy = LockedPdf(withContext(Dispatchers.IO) { nameOf(uri) }, newFile(), from = uri, version = Library.of(getApplication()).docAt(uri)?.changed)
                runCatching {
                    withContext(Dispatchers.IO) {
                        val input = getApplication<Application>().contentResolver.openInputStream(uri) ?: error("unreadable")
                        input.use { i -> FileOutputStream(copy.file).use { o -> i.copyTo(o) } }
                    }
                }.onSuccess { open(copy, "") }.onFailure { failed(copy, it) }
                currentCoroutineContext().ensureActive()
            }
        }
    }

    /** The password typed for [locked]. */
    fun unlock(password: String) {
        val file = _locked.value ?: return
        if (_busy.value != null) return
        startOpening { open(file, password) }
    }

    /** Leaves the locked file out. */
    fun skipLocked() {
        _locked.value?.file?.delete()
        _locked.value = waiting.removeFirstOrNull()
    }

    private suspend fun open(from: LockedPdf, password: String) {
        val to = newFile()
        var traits = PdfTraits()
        runCatching {
            withContext(Dispatchers.IO) {
                PdfTools.init(getApplication())
                PdfTools.unlock(from.file, to, password) { traits = PdfTraits.of(it) }
            }
        }.onSuccess { pages ->
            from.file.delete()
            if (replacing) forget()
            replacing = false
            val file = loaded(PdfFile(from.name, to, pages, password.isNotEmpty(), from.from, password.ifEmpty { null }, traits, from.version))
            _files.value += file
            if (_locked.value?.file == from.file) _locked.value = waiting.removeFirstOrNull()
            runCatching { opened(file) }.onFailure {
                _files.value -= file
                failed(LockedPdf(from.name, file.file), it)
            }
        }.onFailure { e ->
            to.delete()
            // Whoever has left the tool wants to hear nothing more about its files.
            currentCoroutineContext().ensureActive()
            when {
                e is LockedPdfException && (_locked.value == null || _locked.value?.file == from.file) ->
                    _locked.value = from.copy(wrong = e.wrong)
                e is LockedPdfException -> waiting += from
                else -> {
                    failed(from, e)
                    if (_locked.value?.file == from.file) _locked.value = waiting.removeFirstOrNull()
                }
            }
        }
    }

    private suspend fun failed(file: LockedPdf, e: Throwable) {
        file.file.delete()
        currentCoroutineContext().ensureActive()
        if (e is kotlinx.coroutines.CancellationException) throw e
        Log.w("PrintJet", "PDF not opened", e)
        // Our own reasons are sentences; a library's message would mean nothing to the user.
        _message.value = if (e is IllegalStateException && e.message?.endsWith(".") == true) "${file.name}: ${e.message}"
        else "${file.name} can't be read. It may be damaged, or not a PDF."
    }

    private fun nameOf(uri: Uri): String {
        val app = getApplication<Application>()
        val name = runCatching {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')
        return name?.removeSuffix(".pdf")?.removeSuffix(".PDF")?.takeIf { it.isNotBlank() } ?: "Document"
    }

    private fun newFile(): File {
        dir.mkdirs()
        return File.createTempFile("pdf", ".pdf", dir)
    }

    fun move(file: PdfFile, by: Int) {
        val list = _files.value.toMutableList()
        val at = list.indexOf(file)
        val to = at + by
        if (at < 0 || to !in list.indices) return
        list.add(to, list.removeAt(at))
        _files.value = list
    }

    fun remove(file: PdfFile) {
        _files.value -= file
        file.file.delete()
    }

    private suspend fun forget() {
        renderLock.withLock { closePages() }
        _files.value.forEach { it.file.delete() }
        _files.value = emptyList()
        forgot()
    }

    /** Leaving the screen: the copies go (some were locked files, now without their password). */
    override fun close() {
        val before = opening
        before?.cancel()
        worker = null
        _busy.value = null
        _message.value = null
        _locked.value = null
        waiting.clear()
        opening = viewModelScope.launch {
            before?.join()
            forget()
            withContext(Dispatchers.IO) { clearFolder(dir) }
        }
    }

    private val renderLock = Mutex()
    private var opened: Pair<File, PdfPages>? = null
    private val pictures = LruCache<Pair<File, Int>, Bitmap>(80)

    /** A small picture of a page, for a grid of pages; null if it can't be drawn. */
    suspend fun picture(file: PdfFile, page: Int): Bitmap? = renderLock.withLock {
        pictures.get(file.file to page) ?: withContext(Dispatchers.IO) {
            runCatching { pagesOf(file).fit(page, THUMB_EDGE) }.getOrNull()?.also { pictures.put(file.file to page, it) }
        }
    }

    private var large: Triple<File, Int, PagePicture>? = null

    /** A page to fill the screen; the last one is kept. */
    suspend fun page(file: PdfFile, page: Int): PagePicture = renderLock.withLock {
        large?.takeIf { it.first == file.file && it.second == page }?.third ?: withContext(Dispatchers.IO) {
            val made = runCatching {
                pagesOf(file).let { p -> PagePicture(p.fit(page, PAGE_EDGE), p.size(page).width, p.size(page).height) }
            }.getOrElse { e ->
                Log.w("PrintJet", "page not drawn", e)
                val (w, h) = runCatching { PdfTools.init(getApplication()); PdfStamp.sizeOf(file.file, page) }.getOrDefault(595f to 842f)
                PagePicture(null, w, h)
            }
            made.also { large = Triple(file.file, page, it) }
        }
    }

    private fun pagesOf(file: PdfFile): PdfPages = opened?.takeIf { it.first == file.file }?.second ?: run {
        closePages()
        PdfPictures.open(file.file).also { opened = file.file to it }
    }

    private fun closePages() {
        runCatching { opened?.second?.close() }
        opened = null
        pictures.evictAll()
        large = null
    }

    override fun onCleared() {
        closePages()
        clearFolder(dir)
    }

    private companion object {
        const val THUMB_EDGE = 420
        const val PAGE_EDGE = 1600
    }
}
