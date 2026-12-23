package app.printjet.convert

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.printjet.ToolModel
import app.printjet.ai.Claude
import app.printjet.files.Doc
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.pdftools.LockedPdf
import app.printjet.pdftools.LockedPdfException
import app.printjet.pdftools.PdfTools
import app.printjet.text.DocText
import app.printjet.ui.Shortcut
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A chosen file: PrintJet's own copy, without its password. [doc]: the document of My files it is;
 * [from]: that, or those it was made from. [hadPassword]: one was typed for it; [secret]: here or in the tool it comes from.
 */
class ConvertSource(
    val name: String, val extension: String, val file: File, val pages: Int, val doc: Doc?, val known: List<String>?,
    val from: List<Doc> = listOfNotNull(doc), val hadPassword: Boolean = false, val secret: Boolean = hadPassword
)

/** Converting files between PDF, Word, Excel, PowerPoint, text and pictures. The work itself is done in [Conversions]. */
class ConvertModel(app: Application) : AndroidViewModel(app), ToolModel {

    /** The chosen file, or the scans and pictures that become one document together. */
    var sources by mutableStateOf<List<ConvertSource>>(emptyList())
        private set
    var opening by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var locked by mutableStateOf<LockedPdf?>(null)
        private set

    /** The format asked for before the file, from a "To Word" tile; it starts as soon as there is a file. */
    var target by mutableStateOf<Format?>(null)
        private set

    /** The screen should ask for the file now. */
    var asking by mutableStateOf(false)
        private set

    /** The format to start with, once the screen has asked what there is to ask. */
    var wanted by mutableStateOf<Format?>(null)
        private set

    /** Let Claude find out the layout: chosen anew for each file, as its pages are sent. */
    var ai by mutableStateOf(false)

    private var folder: File? = null
    private var loading: Job? = null

    init {
        Conversions.tidy(app)
    }

    /** What the chosen files can become. */
    val formats: List<Format>
        get() = when (sources.size) {
            0 -> emptyList()
            1 -> Converters.formats(sources[0].extension)
            else -> Converters.together(sources.map { it.extension to (it.doc?.scanned == true) })
        }

    val canUseAi: Boolean get() = Claude.available && Format.WORD in formats

    fun say(text: String?) {
        message = text
    }

    override fun open(files: List<Uri>, shortcut: Shortcut?) {
        forget()
        target = when (shortcut) {
            Shortcut.TO_TEXT -> Format.TEXT
            Shortcut.TO_EXCEL -> Format.EXCEL
            Shortcut.TO_WORD -> Format.WORD
            Shortcut.TO_PDF -> Format.PDF
            Shortcut.TO_SLIDES -> Format.SLIDES
            Shortcut.TO_JPG -> Format.JPG
            else -> null
        }
        if (files.isEmpty()) asking = target != null else load(files)
    }

    fun asked() {
        asking = false
    }

    /** Copies the chosen files in. Several have to fit together. */
    fun load(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val to = target
        forget()
        target = to
        val dir = File(Conversions.folder(getApplication()), "in-${System.nanoTime()}").also { folder = it }
        opening = true
        loading = viewModelScope.launch {
            val found = ArrayList<ConvertSource>()
            for ((n, uri) in uris.withIndex()) {
                var name = "This file"
                try {
                    val source = withContext(Dispatchers.IO) { copy(uri, File(dir, "$n")) { name = it } }
                    if (source is LockedPdf && uris.size == 1) locked = source
                    else if (source is LockedPdf) error("It has a password. Convert it by itself.")
                    else found += source as ConvertSource
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Nobody waits for it any more: what the screen shows now belongs to another file.
                    ensureActive()
                    problem(name, e)
                    // Together they would have been one document: without one of them it isn't what was asked for.
                    found.clear()
                    break
                }
            }
            opening = false
            use(found)
        }
    }

    /** The password typed for [locked]. */
    fun unlock(password: String) {
        val file = locked ?: return
        opening = true
        loading = viewModelScope.launch {
            try {
                val source = withContext(Dispatchers.IO) { open(file, password) }
                if (source is LockedPdf) locked = source else {
                    locked = null
                    opening = false
                    use(listOf(source as ConvertSource))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                locked = null
                problem(file.name, e)
            }
            opening = false
        }
    }

    fun skipLocked() {
        locked = null
        release()
    }

    private fun use(found: List<ConvertSource>) {
        sources = found
        if (found.isEmpty()) return
        val to = target
        target = null
        val can = formats
        when {
            can.isEmpty() && found.size > 1 -> {
                say("Only scans and pictures can be converted together. Choose one file at a time.")
                sources = emptyList()
            }
            can.isEmpty() -> {
                say("${found[0].extension.uppercase().ifEmpty { "These" }} files can't be converted.")
                sources = emptyList()
            }
            to != null && to !in can -> say("${found[0].name} can't become ${to.label}. Choose another format.")
            to != null -> wanted = to
        }
    }

    private fun problem(name: String, e: Exception) {
        Log.w("PrintJet", "not opened for converting", e)
        say(if (e is IllegalStateException && e.message?.endsWith(".") == true) "$name: ${e.message}" else "$name can't be read. It may be damaged.")
    }

    /** A [ConvertSource], or a [LockedPdf] that waits for its password. */
    private suspend fun copy(uri: Uri, dir: File, onName: (String) -> Unit): Any {
        val app = getApplication<Application>()
        val library = Library.of(app)
        val doc = library.docAt(uri)
        val full = doc?.fileName ?: nameOf(uri)
        var extension = full.substringAfterLast('.', "").lowercase()
        val known = Kind.of(extension) != Kind.OTHER
        // What follows the last point of "Rent 12.05.2026" isn't an ending.
        val name = (if (known) full.dropLast(extension.length + 1) else full).ifBlank { "Document" }
        if (!known) extension = extensionOf(uri) ?: extension.takeIf { it.all(Char::isLetterOrDigit) }.orEmpty()
        onName(name)
        dir.mkdirs()
        val file = File(dir, if (extension.isEmpty()) "file" else "file.$extension")
        (app.contentResolver.openInputStream(uri) ?: error("It can't be opened.")).use { i ->
            FileOutputStream(file).use { o ->
                val some = ByteArray(1 shl 16)
                while (true) {
                    val n = i.read(some)
                    if (n < 0) break
                    currentCoroutineContext().ensureActive()
                    o.write(some, 0, n)
                }
            }
        }
        val text = doc?.let { DocText.known(library, it) }
        if (extension != "pdf") return ConvertSource(name, extension, file, 0, doc, text, library.sourcesOf(listOf(uri)), secret = library.isPrivate(listOf(uri)))
        return open(LockedPdf(name, file, from = uri), "", doc, text)
    }

    private fun open(from: LockedPdf, password: String, doc: Doc? = null, known: List<String>? = null): Any {
        PdfTools.init(getApplication())
        val open = File(from.file.parentFile, "open.pdf")
        return try {
            val pages = PdfTools.unlock(from.file, open, password, reading = true)
            from.file.delete()
            val library = Library.of(getApplication())
            val of = doc ?: library.docAt(from.from)
            ConvertSource(from.name, "pdf", open, pages, of, known ?: of?.let { DocText.known(library, it) }, library.sourcesOf(listOfNotNull(from.from)), password.isNotEmpty(), password.isNotEmpty() || library.isPrivate(listOfNotNull(from.from)))
        } catch (e: LockedPdfException) {
            open.delete()
            from.copy(wrong = e.wrong)
        }
    }

    private fun nameOf(uri: Uri): String = runCatching {
        getApplication<Application>().contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Document"

    /** By what the other app says it is, for a name without an ending. */
    private fun extensionOf(uri: Uri): String? {
        val mime = runCatching { getApplication<Application>().contentResolver.getType(uri) }.getOrNull()?.lowercase() ?: return null
        return listOf("pdf", "jpg", "png", "txt", "rtf", "doc", "docx", "xls", "xlsx", "ppt", "pptx").firstOrNull { Kind.mime(it) == mime } ?: MimeTypeMap.getSingleton()?.getExtensionFromMimeType(mime)
    }

    /** Converting into [to] is asked for: the screen may have to ask something first, then calls [start]. */
    fun choose(to: Format) {
        wanted = to
    }

    fun leaveIt() {
        wanted = null
    }

    /** [into]: see [ConvertOrder]. */
    fun start(into: String? = null) {
        val to = wanted ?: return
        wanted = null
        val from = sources.ifEmpty { return }
        val dir = folder ?: return
        Conversions.start(
            getApplication(),
            ConvertOrder(from[0].name, from[0].extension, from.map { it.file }, dir, to, ai && canUseAi && (to == Format.WORD || to == Format.EXCEL), from.flatMap { it.from }.distinctBy { it.id }, from.map { it.known }, from.any { it.secret }, into)
        )
    }

    /** Another file is chosen, or the screen is left. */
    private fun forget() {
        loading?.cancel()
        opening = false
        sources = emptyList()
        locked = null
        message = null
        target = null
        asking = false
        wanted = null
        ai = false
        release()
    }

    private fun release() {
        folder?.let(Conversions::release)
        folder = null
    }

    /** A conversion that runs goes on. */
    override fun close() = forget()

    override fun onCleared() = release()
}
