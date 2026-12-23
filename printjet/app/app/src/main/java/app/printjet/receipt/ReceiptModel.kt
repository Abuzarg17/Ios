package app.printjet.receipt

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.printjet.Paper
import app.printjet.ToolModel
import app.printjet.ai.AiException
import app.printjet.ai.Attachment
import app.printjet.ai.Claude
import app.printjet.ai.ScanInsights
import app.printjet.files.AutoFolder
import app.printjet.files.Doc
import app.printjet.files.DocNames
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.pdftools.LockedPdf
import app.printjet.pdftools.LockedPdfException
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.PdfTools
import app.printjet.pdftools.fit
import app.printjet.scan.DocFilter
import app.printjet.scan.JpegInfo
import app.printjet.scan.PageStore
import app.printjet.scan.ScanImaging
import app.printjet.ui.PageInView
import app.printjet.ui.Shortcut
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale
import kotlin.math.ceil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A document with receipts, one on each page. */
class Opened internal constructor(
    val name: String,
    val pages: Int,
    /** The document in My files; null for a file from elsewhere until it is read, which keeps it there. */
    val doc: Doc?,
    /** What was read, in page order. */
    val read: List<ReadPage>,
    /** Chosen on the tool's own start screen, where Back returns to. */
    val fromStart: Boolean,
    /** Our copies: the folder they are in, the file as it came, and its pages: a PDF without its password, or pictures. */
    internal val dir: File,
    internal val file: File?,
    internal val pdf: File?,
    internal val pictures: PageStore?,
    /** The documents of My files that a file from elsewhere was made from. */
    internal val from: List<Doc> = emptyList(),
    /** New pages from the camera or the gallery, which are nowhere else. */
    internal val isNew: Boolean = false,
    /** A password was typed to open it. */
    internal val secret: Boolean = false
) {
    /** What was scanned but couldn't be kept yet: leaving loses it. */
    val isUnsaved: Boolean get() = isNew && doc == null
    val receipts: List<ReadPage> get() = read.filter { it.receipt != null }
    val unread: List<Int> get() = (0 until pages) - read.map { it.page }.toSet()

    /** Pages on which the AI saw no receipt. It can be wrong, so they can be read once more. */
    val without: List<Int> get() = read.filter { it.receipt == null }.map { it.page }

    internal fun with(doc: Doc? = this.doc, read: List<ReadPage> = this.read) = Opened(name, pages, doc, read, fromStart, dir, file, pdf, pictures, from, isNew, secret)
}

/** A document of My files with receipts: those that were read, none if none was yet. [isRead]: every page was looked at. */
class SavedReceipts(val doc: Doc, val receipts: List<Receipt>, val isRead: Boolean)

/**
 * Amounts and items of receipts. The AI reads them, page by page, when the user asks for it; what
 * it finds is kept with the document in My files and can be edited there.
 */
class ReceiptModel(app: Application) : AndroidViewModel(app), ToolModel {

    private val library = Library.of(app)

    /** Our copies. One for each model: an older one may still be saving. */
    private val dir = File(root(app), "${System.nanoTime()}").also { inUse += it }

    private val _opened = MutableStateFlow<Opened?>(null)
    val opened: StateFlow<Opened?> = _opened

    /** Which of the read receipts shows. */
    private val _at = MutableStateFlow(0)
    val at: StateFlow<Int> = _at

    /** The shown receipt while it is edited. Not a flow: what is typed has to be there at once. */
    var draft: Receipt? by mutableStateOf(null)
        private set

    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = _busy

    /** The AI is reading, which can be cancelled. */
    private val _reading = MutableStateFlow(false)
    val reading: StateFlow<Boolean> = _reading
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message
    private val _locked = MutableStateFlow<LockedPdf?>(null)
    val locked: StateFlow<LockedPdf?> = _locked

    /** Every document with receipts, the newest document first, without what is locked or hidden. */
    private val _saved = MutableStateFlow<List<SavedReceipts>>(emptyList())
    val saved: StateFlow<List<SavedReceipts>> = _saved

    private var job: Job? = null
    private var claude: Claude? = null
    private var fromStart = false
    private val drawing = Mutex()

    init {
        clearOld(app)
    }

    fun say(text: String?) {
        _message.value = text
    }

    /**
     * Runs [block] after what ran before has ended; problems are told ([failed] if they have no
     * sentence of their own), and the busy state ends with it. [surely]: it begins even if it is
     * stopped before, to save something.
     */
    internal fun start(what: String, failed: String = "This file can't be read. It may be damaged.", surely: Boolean = false, block: suspend CoroutineScope.() -> Unit) {
        val before = job
        _busy.value = what
        _message.value = null
        job = viewModelScope.launch(Dispatchers.Main, if (surely) CoroutineStart.UNDISPATCHED else CoroutineStart.DEFAULT) {
            // Known before it begins. On a busy phone each step in the background can be done before
            // this thread waits for it: then all of it, to the last line, runs before launch comes back.
            if (surely) job = coroutineContext[Job]
            try {
                if (surely) withContext(NonCancellable) { before?.join() } else before?.join()
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Stopped meanwhile: nothing to tell.
                ensureActive()
                Log.w("PrintJet", "receipt", e)
                // Our own reasons are sentences; a library's message would mean nothing to the user.
                _message.value = e.message?.takeIf { (e is IllegalStateException || e is AiException) && it.endsWith(".") } ?: failed
            } catch (e: OutOfMemoryError) {
                _message.value = "This file is too big for this phone."
            } finally {
                if (isAt(this)) {
                    _busy.value = null
                    _reading.value = false
                }
            }
        }
    }

    /** Whether [work] is still what the tool is at: nothing else has begun since. */
    internal fun isAt(work: CoroutineScope) = job === work.coroutineContext[Job]

    override fun open(files: List<Uri>, shortcut: Shortcut?) = open(files, fromStart = false)

    /** One PDF, or pictures as the pages of one document. */
    fun open(files: List<Uri>, fromStart: Boolean) {
        if (files.isEmpty()) return
        stop()
        forget()
        this.fromStart = fromStart
        val at = PageInView.take(files.singleOrNull())
        start("Opening") {
            val doc = library.docAt(files.singleOrNull())
            // It may have got another name since.
            val now = if (doc != null) listOf(library.uriOf(doc)) else files
            val folder = newFolder()
            try {
                val name = doc?.name ?: withContext(Dispatchers.IO) { nameOf(now[0]) }
                if (withContext(Dispatchers.IO) { now.any(::isPdf) }) {
                    check(files.size == 1) { "Choose one PDF, or pictures only." }
                    val copy = LockedPdf(name, File(folder, "${Library.clean(name)}.pdf"), from = now[0])
                    withContext(Dispatchers.IO) { copyIn(now[0], copy.file) }
                    openPdf(copy, "", at)
                } else {
                    val pages = withContext(Dispatchers.IO) { picturesIn(folder, now.map { uri -> { f: File -> copyIn(uri, f) } }) }
                    val read = withContext(Dispatchers.IO) { known(doc) }
                    show(Opened(name, pages.pages.value.size, doc, read, fromStart, folder, null, null, pages, library.sourcesOf(now)), at)
                }
            } finally {
                if (_opened.value?.dir != folder && _locked.value?.file?.parentFile != folder) folder.deleteRecursively()
            }
        }
    }

    /**
     * New receipts from the camera or the gallery, one on each picture: kept in My files at once,
     * also if the tool is left meanwhile. If that fails, the pages stay here. The [files] are ours
     * to delete. What was said about pictures that didn't come stays on the screen.
     */
    fun add(files: List<File>) {
        val said = _message.value
        stop()
        forget()
        fromStart = true
        start("Saving", surely = true) {
            val folder = newFolder()
            var bad = 0
            val made = withContext(NonCancellable) {
                val pages = withContext(Dispatchers.IO) {
                    // Moved, not copied: that needs no room.
                    picturesIn(folder, files.map { from -> { f: File -> if (!from.renameTo(f)) { from.copyTo(f, overwrite = true); from.delete() } } }) { bad++ }
                }
                val n = pages.pages.value.size
                if (n == 0) null else Opened(DocNames.next(getApplication()), n, null, emptyList(), true, folder, null, null, pages, isNew = true).let {
                    try {
                        keep(it)
                    } catch (e: Exception) {
                        Log.w("PrintJet", "receipt not kept", e)
                        it
                    } catch (e: OutOfMemoryError) {
                        it
                    }
                }
            }
            // Left meanwhile: what is in My files is safe, and the rest waits here.
            if (made != null && (made.isUnsaved || isActive) && isAt(this)) show(made)
            if (_opened.value?.dir != folder) withContext(NonCancellable + Dispatchers.IO) { folder.deleteRecursively() }
            if (_opened.value !== made && !isActive) return@start
            _message.value = listOfNotNull(
                said,
                when (bad) { 0 -> null; 1 -> if (files.size == 1) "This picture can't be read." else "1 picture can't be read."; else -> "$bad pictures can't be read." },
                if (made?.isUnsaved == true) NOT_KEPT else null
            ).joinToString(" ").ifEmpty { null }
        }
    }

    /** Tries once more to put new pages into My files. */
    fun keepNow() {
        val o = _opened.value?.takeIf { it.isUnsaved } ?: return
        if (_busy.value == null) start("Saving", NOT_KEPT, surely = true) { keepShown(o) }
    }

    /** [keep]s the shown document, and knows it then, also when the user stops in between: it isn't kept twice. */
    private suspend fun keepShown(o: Opened): Opened = withContext(NonCancellable) { keep(o).also { if (_opened.value === o) _opened.value = it } }

    /** A picture page has its own shape, and no size of its own: the largest that fits on A4. */
    private fun picturesIn(folder: File, files: List<(File) -> Unit>, unreadable: () -> Unit = { error("This picture can't be read.") }): PageStore {
        val store = PageStore(File(folder, "side/${Library.SCAN}"))
        for (copy in files) {
            val f = store.newFile()
            copy(f)
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.path, o)
            if (o.outWidth <= 0) {
                f.delete()
                unreadable()
                continue
            }
            // What isn't a usable JPEG is written anew, no larger than A4 at 300 dpi.
            val dots = dpi(o.outWidth, o.outHeight).let { if (JpegInfo.read(f) == null) minOf(it, 300) else it }
            if (runCatching { ScanImaging.addPicture(store, f, dots) }.isFailure) unreadable()
        }
        return store
    }

    private fun known(doc: Doc?): List<ReadPage> = doc?.let { ReceiptData.known(library, it) }.orEmpty()

    fun unlock(password: String) {
        val l = _locked.value ?: return
        if (_busy.value == null) start("Opening") { openPdf(l, password) }
    }

    fun skipLocked() {
        _locked.value?.file?.parentFile?.deleteRecursively()
        _locked.value = null
    }

    private suspend fun openPdf(from: LockedPdf, password: String, at: Int = 0) {
        val folder = checkNotNull(from.file.parentFile)
        val plain = File(folder, "plain.pdf")
        try {
            val pages = withContext(Dispatchers.IO) {
                PdfTools.init(getApplication())
                PdfTools.unlock(from.file, plain, password, reading = true)
            }
            val doc = library.docAt(from.from)
            val read = withContext(Dispatchers.IO) { known(doc) }.filter { it.page < pages }
            show(Opened(from.name, pages, doc, read, fromStart, folder, from.file, plain, null, library.sourcesOf(listOfNotNull(from.from)), secret = password.isNotEmpty()), at)
            _locked.value = null
        } catch (e: LockedPdfException) {
            _locked.value = from.copy(wrong = e.wrong)
        } catch (e: Exception) {
            _locked.value = null
            folder.deleteRecursively()
            throw e
        }
    }

    /** Beginning with the receipt on [page], if there is one. */
    private fun show(o: Opened, page: Int = 0) {
        _opened.value = o
        _at.value = maxOf(0, o.receipts.indexOfFirst { it.page == page })
    }

    /** The document as it is now, without losing the receipt that shows: one before it may have come. */
    private fun update(o: Opened) {
        val page = shown?.page
        _opened.value = o
        if (page != null) _at.value = maxOf(0, o.receipts.indexOfFirst { it.page == page })
    }

    /** Puts what came from elsewhere into My files: pictures as a PDF with its editable pages, a PDF as it is. A new scan gets its name and its reminder like any other. */
    private suspend fun keep(o: Opened): Opened {
        val side = File(o.dir, "side")
        withContext(Dispatchers.IO) { ReceiptData.begin(side) }
        val folder = library.folderFor(AutoFolder.RECEIPTS)
        val doc = if (o.pictures != null) {
            val pdf = File(o.dir, "receipt.pdf")
            withContext(Dispatchers.IO) { ScanImaging.writePdf(o.pictures.pages.value, pdf, DocFilter.Mode.ORIGINAL, Paper.A4) }
            library.add(pdf, o.name, folder, side = side, from = o.from).also { pdf.delete() }
        } else library.add(checkNotNull(o.file), o.name, folder, side = side, from = o.from)
        if (o.isNew) ScanInsights.start(getApplication(), doc)
        return o.with(doc = doc)
    }

    /**
     * Has the AI read [pages], if nothing else is said those that weren't read yet, or when there
     * are none, those without a receipt. One after the other, each kept as soon as it is there.
     */
    fun read(pages: List<Int>? = null) {
        val opened = _opened.value ?: return
        if (_busy.value != null || draft != null) return
        val which = pages ?: opened.unread.ifEmpty { opened.without }
        start("Starting", "The receipt couldn't be kept in My files. The phone may be full.") {
            _reading.value = true
            var now = if (opened.doc == null) keepShown(opened) else opened
            ensureActive()
            val without = mutableListOf<Int>()
            var problem: AiException? = null
            // The last one that isn't about a page.
            var last: String? = null
            for ((i, page) in which.withIndex()) {
                _busy.value = if (which.size == 1) "Reading the receipt" else "Reading page ${i + 1} of ${which.size}"
                val asked = Claude.create()
                claude = asked
                val answer = try {
                    // Stopped by the user, who sees that it stopped.
                    withContext(Dispatchers.IO) { ask(asked, now, page) { ensureActive() } } ?: return@start
                } catch (e: AiException) {
                    Log.w("PrintJet", "receipt not read: ${e.message}")
                    if (problem == null || problem.thisOnly) problem = e
                    if (e.thisOnly) continue
                    // Twice, with no page read in between: no connection, or no credit left.
                    if (e.message == last) break
                    last = e.message
                    continue
                }
                last = null
                val receipt = (answer as? Answer.Read)?.receipt
                if (receipt == null) without += page
                // Read again, but nothing found: what was there is better.
                if (receipt == null && now.receipts.any { it.page == page }) continue
                now = now.with(read = (now.read.filter { it.page != page } + ReadPage(page, receipt)).sortedBy { it.page })
                update(now)
                now.doc?.let { doc -> withContext(Dispatchers.IO) { ReceiptData.keep(library, doc, now.read) } }
            }
            // Beside receipts that were found, the screen says by itself where there are none.
            val untold = if (now.receipts.isEmpty()) without else without - now.without.toSet()
            _message.value = listOfNotNull(
                if (problem != null && now.pages > 1 && now.read.isNotEmpty() && now.read.size < now.pages) "Pages read: ${now.read.size} of ${now.pages}." else null,
                problem?.message,
                when {
                    untold.isEmpty() -> null
                    now.pages == 1 -> "The AI found no receipt in this picture."
                    untold.size == 1 -> "The AI found no receipt on page ${untold[0] + 1}."
                    else -> "The AI found no receipt on pages ${untold.sorted().map { it + 1 }.joinToString(", ")}."
                }
            ).joinToString(" ").ifEmpty { null }
        }
    }

    /** Has the shown receipt read once more; what is found then replaces it. */
    fun readAgain() {
        shown?.let { read(listOf(it.page)) }
    }

    /** Blocking; null if stopped. [check] ends it when the user has cancelled: drawing takes a moment, and nothing may be sent after that. */
    private fun ask(claude: Claude, o: Opened, page: Int, check: () -> Unit): Answer? {
        val picture = try {
            draw(o, page, EDGE)
        } catch (e: Exception) {
            null
        } ?: throw AiException("Page ${page + 1} can't be read.", thisOnly = true)
        check()
        val f = File.createTempFile("page", ".jpg", o.dir)
        try {
            FileOutputStream(f).use { picture.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            picture.recycle()
            check()
            return ReceiptReader.read(claude, Attachment(f, "image/jpeg"))
        } finally {
            f.delete()
        }
    }

    private fun draw(o: Opened, page: Int, edge: Int): Bitmap? =
        if (o.pdf != null) PdfPictures.use(o.pdf) { it.fit(page, edge) } else o.pictures?.pages?.value?.getOrNull(page)?.let { ScanImaging.render(it, edge, DocFilter.Mode.ORIGINAL) }

    /** A page's picture with a long edge of [edge], or null if it can't be drawn. */
    suspend fun picture(o: Opened, page: Int, edge: Int): Bitmap? = drawing.withLock {
        withContext(Dispatchers.IO) { runCatching { draw(o, page, edge) }.onFailure { Log.w("PrintJet", "page not drawn", it) }.getOrNull() }
    }

    /** Ends the reading; the pages read so far stay. */
    fun stop() {
        job?.cancel()
        _busy.value = null
        _reading.value = false
        // Closing a connection can block, and Android forbids network work on the main thread.
        val c = claude ?: return
        claude = null
        viewModelScope.launch(Dispatchers.IO) { c.stop() }
    }

    fun turn(by: Int) {
        val last = _opened.value?.receipts?.lastIndex ?: return
        if (draft == null) _at.value = (_at.value + by).coerceIn(0, maxOf(0, last))
    }

    private val shown: ReadPage? get() = _opened.value?.receipts?.getOrNull(_at.value)

    fun edit() {
        val r = shown?.receipt ?: return
        if (_busy.value == null) draft = if (r.items.isEmpty()) r.copy(items = listOf(Item())) else r
    }

    fun change(by: (Receipt) -> Receipt) {
        draft = draft?.let(by)
    }

    fun cancelEdit() {
        draft = null
    }

    /** Whether the edited receipt differs from the kept one, and whether it may be saved: not when everything was emptied. */
    fun isChanged(draft: Receipt): Boolean = shown?.receipt?.let { !draft.edited(it).hasTextOf(it) } ?: false

    override val losesWork: Boolean get() = _opened.value?.isUnsaved == true || draft?.let(::isChanged) == true

    fun canSave(draft: Receipt): Boolean = isChanged(draft) && draft.isFilled

    /** Keeps the shown receipt as it was edited; the other pages stay as they are. */
    fun save() {
        val o = _opened.value ?: return
        val page = shown ?: return
        val new = draft ?: return
        val before = page.receipt ?: return
        if (_busy.value != null || !canSave(new)) return
        start("Saving", "The data couldn't be kept. The phone may be full.") {
            val now = o.with(read = o.read.map { if (it.page == page.page) it.copy(receipt = new.edited(before)) else it })
            o.doc?.let { doc -> withContext(Dispatchers.IO) { ReceiptData.keep(library, doc, now.read) } }
            _opened.value = now
            draft = null
        }
    }

    /**
     * Looks for documents with receipts, as My files are now. What asks for a PIN or a password
     * isn't among them: a PDF with a password has no pages for us.
     */
    suspend fun findSaved() {
        _saved.value = withContext(Dispatchers.IO) {
            val tree = library.tree
            tree.docs.filter { !it.isFolder && !tree.isPrivate(it) && !tree.isBinned(it) && !(it.kind == Kind.PDF && it.pages == 0) && ReceiptData.has(library, it) }.sortedByDescending { it.created }
                .map { doc -> ReceiptData.known(library, doc).let { read -> SavedReceipts(doc, read.mapNotNull { it.receipt }, read.size >= maxOf(1, doc.pages)) } }
        }
    }

    fun openSaved(saved: SavedReceipts) = open(listOf(library.uriOf(saved.doc)), fromStart = true)

    /** The document's name now: a new scan gets one from the AI a moment later. */
    private fun nameOf(o: Opened) = o.doc?.let { library.tree[it.id] }?.name ?: o.name

    private val fileName: String get() = _opened.value?.let { Library.clean(nameOf(it), " data") } ?: Library.clean("Receipts ${SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())}")
    val pdfName: String get() = "$fileName.pdf"
    val tableName: String get() = "$fileName.xlsx"

    /** Files are being made: the line runs, and nothing else starts. */
    private suspend fun <T> making(what: String, block: suspend () -> T): T {
        _busy.value = what
        try {
            return block()
        } finally {
            if (_busy.value == what) _busy.value = null
        }
    }

    /** The data of all read receipts of the document as a PDF in [folder]. */
    suspend fun pdf(folder: () -> File = { ScanImaging.sharedDir(getApplication()) }): File = making("Making the PDF") {
        val receipts = _opened.value?.receipts.orEmpty().mapNotNull { it.receipt }
        val out = withContext(Dispatchers.IO) { File(folder(), pdfName) }
        ReceiptPdf.write(getApplication(), receipts, out)
        out
    }

    /** As [pdf], in a folder of ours that lasts until the document is left: the Share tool gets it. */
    suspend fun pdfToShare(): File {
        val o = checkNotNull(_opened.value) { "This receipt was closed." }
        return pdf { File(o.dir, "share").apply { mkdirs() } }.also { library.madeFrom(it, listOfNotNull(o.doc) + o.from, o.secret) }
    }

    /** The same as an Excel file; on the start screen, of all receipts. */
    suspend fun table(): File = making("Making the table") { withContext(Dispatchers.IO) {
        val receipts = _opened.value?.receipts?.mapNotNull { it.receipt } ?: _saved.value.asReversed().flatMap { it.receipts }
        File(ScanImaging.sharedDir(getApplication()), tableName).also { ReceiptTable.write(receipts, it) }
    } }

    /** Back to the start screen, or out of the tool. */
    override fun close() {
        stop()
        forget()
        _message.value = null
    }

    private fun forget() {
        val old = _opened.value
        _opened.value = null
        draft = null
        _at.value = 0
        skipLocked()
        if (old != null) {
            // The page being read may still need its picture.
            val before = job
            viewModelScope.launch {
                before?.join()
                withContext(Dispatchers.IO) { old.dir.deleteRecursively() }
            }
        }
    }

    /** What is being saved is saved first. */
    override fun onCleared() {
        val last = job
        CoroutineScope(Dispatchers.IO).launch {
            last?.join()
            dir.deleteRecursively()
            inUse -= dir
        }
    }

    private fun newFolder() = File(dir, "${System.nanoTime()}").apply { mkdirs() }

    private fun copyIn(uri: Uri, to: File) {
        val input = getApplication<Application>().contentResolver.openInputStream(uri) ?: error("This file can't be opened.")
        input.use { i -> FileOutputStream(to).use { o -> i.copyTo(o) } }
    }

    private fun isPdf(uri: Uri) = getApplication<Application>().contentResolver.getType(uri)?.let { it == Kind.mime("pdf") } ?: uri.path.orEmpty().endsWith(".pdf", ignoreCase = true)

    private fun nameOf(uri: Uri): String {
        val name = runCatching {
            getApplication<Application>().contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')
        return name?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: "Receipt"
    }

    internal companion object {
        private const val NOT_KEPT = "The pages couldn't be put into My files. The phone may be full."

        private fun root(context: Context) = File(context.cacheDir, "receipt")

        /** The folders of models that are at work. */
        private val inUse = Collections.synchronizedSet(mutableSetOf<File>())

        /** Copies left by an earlier run, which Android closed: some were made from a PDF with a password. */
        fun clearOld(context: Context) {
            root(context).listFiles()?.filter { it !in inUse }?.forEach { it.deleteRecursively() }
        }

        /** The most the AI looks at. */
        private const val EDGE = 2576

        /** Dots an inch with which a picture just fits on A4, its long side along the paper's. */
        fun dpi(width: Int, height: Int): Int = maxOf(1, ceil(maxOf(maxOf(width, height) / 11.69, minOf(width, height) / 8.27)).toInt())
    }
}
