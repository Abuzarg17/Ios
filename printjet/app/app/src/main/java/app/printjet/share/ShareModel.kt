package app.printjet.share

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import app.printjet.ToolModel
import app.printjet.compress.Level
import app.printjet.convert.Format
import app.printjet.eco.Eco
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.files.clearFolder
import app.printjet.pdftools.LockedPdf
import app.printjet.pdftools.LockedPdfException
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.PdfTools
import app.printjet.scan.ScanImaging
import app.printjet.ui.Shortcut
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the made files are for. */
enum class ShareTarget { SAVE, GALLERY, PRINT, COPY, APP, MORE }

/**
 * Files that are ready, for the screen to hand over: that takes an activity. They save the paper of
 * [pages]; [subject] is for emails. They lie in [folder], if they go once they are handed over.
 */
class MadeFiles(
    val target: ShareTarget, val files: List<File>, val pages: Int, val what: String, val app: ComponentName? = null, val subject: String = "", internal val folder: File? = null
)

/** What is being done, and how far it is, 0 to 1. */
data class ShareWork(val label: String, val progress: Float? = null)

/** The files' size now, and about what they will have with each level; null if that can't be told. */
data class SizeGuess(val now: Long, val then: Map<Level, Long>?) {
    /** How much smaller they get, in per cent. */
    fun saved(level: Level): Int? = then?.get(level)?.let { if (now <= 0) 0 else ((now - it) * 100.0 / now).roundToInt() }
}

/**
 * The share screen: which files, in what form, and making them. My files' own documents are read
 * where they are; other files are copied in first, as the right to read them may end.
 */
class ShareModel(app: Application, private val saved: SavedStateHandle = SavedStateHandle()) : AndroidViewModel(app), ToolModel {

    private val app: Application get() = getApplication()
    private val root = File(app.cacheDir, "share")

    /** The folder for the files that are shared now; a new one each time, so that clearing up can't meet new work. */
    private var dir = File(root, "none")

    private val _rules = MutableStateFlow(ShareRules(emptyList()) { emptyList() })
    val rules: StateFlow<ShareRules> = _rules

    private val _options = MutableStateFlow(ShareOptions())
    val options: StateFlow<ShareOptions> = _options

    private val _work = MutableStateFlow<ShareWork?>(null)
    val work: StateFlow<ShareWork?> = _work

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message

    private val _made = MutableStateFlow<MadeFiles?>(null)
    val made: StateFlow<MadeFiles?> = _made

    /** The files are where they were to go, and no message has to be read: the screen can close. */
    private val _finished = MutableStateFlow(false)
    val finished: StateFlow<Boolean> = _finished

    /** The PDF whose password is needed now. */
    private val _locked = MutableStateFlow<LockedPdf?>(null)
    val locked: StateFlow<LockedPdf?> = _locked
    private var answer = CompletableDeferred<String?>()

    /** Null while it is being worked out, and when nothing can be made smaller. */
    private val _guess = MutableStateFlow<SizeGuess?>(null)
    val guess: StateFlow<SizeGuess?> = _guess

    private var job: Job? = null
    private var guessing: Job? = null

    /** Android's share sheet was opened: waits for an app to be chosen in it. */
    private var choosing: Job? = null

    /** What [guess] is for. */
    private var guessed: Format? = null

    /** Those typed for locked PDFs, so that each is asked for once. */
    private val passwords = mutableMapOf<String, String>()

    /** The files as they were given, and what was found in them. */
    private var given: List<Uri> = emptyList()

    /** The file that waits for the place the user is choosing. */
    private var toSave: MadeFiles? = null

    init {
        // Copies left by an earlier run (Android closed PrintJet) are not needed.
        clear(root.listFiles().orEmpty().filter { it !in inUse })
        saved.get<ArrayList<Uri>>(FILES)?.let { open(it, null) }
        // The AI names a scan a few seconds after it was made: here, and in what is sent, it gets that name too.
        viewModelScope.launch { Library.of(app).docs.collect { docs -> _rules.value = _rules.value.renamed(docs, Library.of(app)::fileOf) } }
    }

    fun say(text: String?) {
        _message.value = text
    }

    override fun open(files: List<Uri>, shortcut: Shortcut?) {
        close()
        if (files.isEmpty()) return
        val to = File(root, UUID.randomUUID().toString()).also { dir = it; inUse += it }
        run("Opening") {
            val library = Library.of(app)
            // Several things together have no name; a folder has one, whatever is in it.
            val folder = library.tree.docs.firstOrNull { it.isFolder && library.uriOf(it) == files.singleOrNull() }?.name
            val items = withContext(Dispatchers.IO) { items(files, to) }
            given = files + items.map { Uri.fromFile(it.file) }
            // To find them again if Android closes PrintJet; not what is private, as nobody would ask for its PIN then.
            if (withContext(Dispatchers.IO) { !library.isPrivate(given) }) saved[FILES] = ArrayList(files)
            val rules = ShareRules(items, folder, ShareTools.current::formats)
            _rules.value = rules.renamed(library.docs.value, library::fileOf)
            if (items.isNotEmpty()) set(rules.first)
        }
    }

    override fun close() {
        job?.cancel()
        guessing?.cancel()
        choosing?.cancel()
        job = null
        _work.value = null
        _message.value = null
        _made.value = null
        _finished.value = false
        _locked.value = null
        _guess.value = null
        guessed = null
        _rules.value = ShareRules(emptyList()) { emptyList() }
        _options.value = ShareOptions()
        passwords.clear()
        toSave = null
        saved.remove<ArrayList<Uri>>(FILES)
        clear(listOf(dir))
    }

    override fun onCleared() = clear(listOf(dir))

    /** Deletes [folders] off the main thread, and to the end even if this model is gone. */
    private fun clear(folders: List<File>) {
        inUse -= folders.toSet()
        viewModelScope.launch(Dispatchers.IO + NonCancellable) { folders.forEach(::clearFolder) }
    }

    private suspend fun items(uris: List<Uri>, to: File): List<ShareItem> {
        val library = Library.of(app)
        val tree = library.tree
        val items = mutableListOf<ShareItem>()
        val unread = mutableListOf<String>()
        for ((i, uri) in uris.withIndex()) {
            currentCoroutineContext().ensureActive()
            val doc = library.docAt(uri) ?: tree.docs.firstOrNull { it.isFolder && library.uriOf(it) == uri }
            if (doc != null) {
                // Of a folder: all that is in it, without the folder.
                val docs = if (doc.isFolder) tree.under(doc.id).filter { !it.isFolder } else listOf(doc)
                items += docs.map { d ->
                    val file = library.fileOf(d)
                    val pages = if (d.kind == Kind.PDF && d.pages == 0) pages(file) else d.pages
                    ShareItem(d.name, file, file.length(), d.id, d.scanned, pages.coerceAtLeast(0), locked = pages < 0)
                }
                continue
            }
            val name = nameOf(uri)
            val file = File(File(to, "in-$i").apply { mkdirs() }, name)
            try {
                checkNotNull(app.contentResolver.openInputStream(uri)).use { from -> file.outputStream().use { from.copyTo(it) } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isFull(e)) throw e
                Log.w(TAG, "not opened to share", e)
                file.delete()
                unread += file.nameWithoutExtension
                continue
            }
            val pages = if (Kind.of(file.extension) == Kind.PDF) pages(file) else 0
            items += ShareItem(file.nameWithoutExtension, file, file.length(), pages = pages.coerceAtLeast(0), locked = pages < 0)
        }
        if (unread.isNotEmpty()) _message.value = "${ShareRules.few(unread)} can't be opened, and may have been moved or deleted."
        else check(items.isNotEmpty()) { "There are no files in this folder." }
        // A folder and something in it can both be chosen.
        return items.distinctBy { it.key }
    }

    /** How many pages a PDF has; -1 if it has a password, 0 if it can't be read. */
    private fun pages(file: File): Int = try {
        PdfPictures.use(file) { it.count }
    } catch (e: SecurityException) {
        -1
    } catch (e: Exception) {
        0
    }

    private fun nameOf(uri: Uri): String {
        val name = runCatching {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/').orEmpty()
        val types = MimeTypeMap.getSingleton()
        val own = name.substringAfterLast('.', "")
        // "Statement 03.2024": what looks like an ending is part of the name, if the other app knows better.
        val given = if (Kind.of(own) != Kind.OTHER || types.hasExtension(own.lowercase())) null
        else app.contentResolver.getType(uri)?.takeIf { it != "application/octet-stream" }?.let(types::getExtensionFromMimeType)
        val ending = given ?: own
        val title = Library.clean(if (given != null || own.isEmpty()) name else name.removeSuffix(".$own"))
        return if (ending.isEmpty()) title else "$title.${Library.clean(ending)}"
    }

    // What is set

    fun set(options: ShareOptions) {
        val now = rules.value.settle(options)
        _options.value = now
        // Also while Compress is off: the sizes say whether it is worth it.
        val small = rules.value.settle(now.copy(compress = true))
        val format = small.format.takeIf { small.compress }
        if (format != guessed) {
            guessed = format
            guess(small)
        }
    }

    /** The options for [recent] with everything else as it is set now, and set; false if they no longer go together. */
    fun repeat(recent: Recent): Boolean {
        set(rules.value.again(recent, _options.value) ?: return false)
        return true
    }

    private fun guess(o: ShareOptions) {
        guessing?.cancel()
        _guess.value = null
        if (!o.compress) return
        val rules = rules.value
        guessing = viewModelScope.launch {
            suspend fun size(level: Level): Long? = if (o.format == Format.JPG) rules.picturesSize(o.copy(level = level)) else rules.items.sumOf { i ->
                if (i.kind == Kind.PICTURE) ShareRules.pictureSize(i.size, level, ShareRules.AS_PDF)
                else ShareTools.current.estimate(app, Library.of(app).fileNow(i.file), level, i.scanned)
            }
            val now = rules.items.sumOf { it.size }
            val then = try {
                withContext(Dispatchers.IO) { Level.entries.associateWith { minOf(now, size(it) ?: return@withContext null) } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "size not estimated", e)
                null
            }
            _guess.value = SizeGuess(now, then)
        }
    }

    // Making the files

    /**
     * Makes the files with [options] and brings them to [target]; [app] for ShareTarget.APP. With a
     * [name] for the one document its files go straight to Downloads: the user was asked already.
     */
    fun start(target: ShareTarget, app: ComponentName? = null, name: String? = null) {
        val rules = if (name == null) rules.value else rules.value.named(Library.clean(name))
        val o = _options.value
        if (_work.value != null || rules.items.isEmpty()) return
        _message.value = null
        _finished.value = false
        choosing?.cancel()
        toSave = null
        val into = dir
        run(if (target == ShareTarget.PRINT) "Preparing to print" else "Making ${if (rules.several(o)) "the files" else "the file"}") {
            val out = File(into, "$OUT${UUID.randomUUID()}")
            var waits = false
            try {
                lateinit var maker: ShareMaker
                val (files, pages) = withContext(Dispatchers.IO) {
                    into.listFiles()?.filter { it.name.startsWith(OUT) }?.forEach { it.deleteRecursively() }
                    maker = ShareMaker(this@ShareModel.app, rules, out, { item, need -> content(item, need, out) }) { p ->
                        if (into == dir) _work.value = _work.value?.copy(progress = p.coerceIn(0f, 1f))
                    }
                    make(target, maker, o, out).let { it to paper(rules.items, it) }
                }
                val kept = if (maker.kept.isEmpty()) null else "${ShareRules.few(maker.kept)} can't get any smaller, so ${if (maker.kept.size == 1) "it was" else "they were"} left as ${if (maker.kept.size == 1) "it is" else "they are"}."
                (listOfNotNull(kept) + maker.lost).takeIf { it.isNotEmpty() }?.let { _message.value = it.joinToString(" ") }
                val what = rules.what(o, target)
                when {
                    target == ShareTarget.COPY -> remember(target, what)
                    target == ShareTarget.GALLERY -> shelve(target, Shelf.GALLERY, files, pages, "pictures", what)
                    // One file: the user names it and says where. Several go where they are found again.
                    target == ShareTarget.SAVE && (files.size > 1 || name != null) -> shelve(target, Shelf.DOWNLOADS, files, pages, "files", what)
                    else -> {
                        waits = target == ShareTarget.SAVE || target == ShareTarget.PRINT
                        val made = MadeFiles(target, files, pages, what, app, rules.subject(o), out.takeIf { waits })
                        if (target == ShareTarget.SAVE) toSave = made
                        _made.value = made
                    }
                }
            } finally {
                // Among them can be copies without their password: they stay no longer than needed.
                if (!waits) withContext(Dispatchers.IO + NonCancellable) { out.deleteRecursively() }
            }
        }
    }

    /** The files for [target], and nothing else left in [out]. */
    private suspend fun make(target: ShareTarget, maker: ShareMaker, o: ShareOptions, out: File): List<File> = when (target) {
        ShareTarget.COPY -> {
            copy(maker.text(o))
            emptyList()
        }
        ShareTarget.PRINT -> listOf(maker.printable(o).also { Library.of(app).run { madeFrom(it, sourcesOf(given), secret = passwords.isNotEmpty()) } })
        ShareTarget.SAVE, ShareTarget.GALLERY -> maker.make(o)
        ShareTarget.APP, ShareTarget.MORE -> {
            val made = maker.make(o)
            // Other apps read them later, so they don't go when this screen is left.
            val shared = ScanImaging.sharedDir(app)
            made.map { f -> File(shared, f.name).also { if (!f.renameTo(it)) f.copyTo(it) } }
        }
    }.also { files -> out.listFiles()?.filter { part -> files.none { it.startsWith(part) } }?.forEach { it.deleteRecursively() } }

    /**
     * How many pages need no paper: all those of the documents, also in a ZIP or as text. How many a
     * locked PDF or a Word file has, only what was [made] of it can tell. Blocking.
     */
    private fun paper(items: List<ShareItem>, made: List<File>): Int =
        maxOf(items.sumOf { if (it.pages > 0) it.pages else Eco.pagesIn(it.file) }, made.sumOf(Eco::pagesIn))

    /** [made] is where it should be: what was made for it goes. */
    fun done(made: MadeFiles) {
        viewModelScope.launch(Dispatchers.IO + NonCancellable) { made.folder?.deleteRecursively() }
    }

    fun cancel() {
        job?.cancel()
    }

    /** The screen has [made]: it is handed over once. */
    fun taken() {
        _made.value = null
    }

    /** The files went to an app or the print screen, or to Android's share sheet, which tells ShareChosen the rest. */
    fun sent(made: MadeFiles) {
        if (made.target == ShareTarget.MORE) {
            choosing = viewModelScope.launch {
                ShareChosen.heard.first { it == made.files }
                finish()
            }
            return
        }
        if (made.target == ShareTarget.APP) {
            mark()
            Eco.count(app, made.pages)
        }
        remember(made.target, made.what, made.app)
    }

    /** The files are at their [target], which is offered again the next time. Only the print screen leads back here. */
    private fun remember(target: ShareTarget, what: String, to: ComponentName? = null) {
        Recents.add(app, Recent(what, target, to))
        if (target != ShareTarget.PRINT) finish()
    }

    /** Not if it was left at the same moment: that would close the tool under it. */
    private fun finish() {
        _finished.value = _message.value == null && rules.value.items.isNotEmpty()
    }

    val docs: List<String> get() = rules.value.items.mapNotNull { it.doc }

    private fun mark() {
        val docs = docs
        viewModelScope.launch(NonCancellable) { markShared(app, docs) }
    }

    /** Writes the file that waits to the place the user chose, or drops it if they chose none. */
    fun saveTo(uri: Uri?) {
        val made = toSave
        toSave = null
        if (uri == null) {
            made?.let(::done)
            return
        }
        if (made == null) {
            // Android closed PrintJet meanwhile: the empty file it made there goes again.
            viewModelScope.launch(Dispatchers.IO) { if (isEmpty(uri)) discard(uri) }
            _message.value = "The file wasn't saved, because Android closed PrintJet in between. Try again."
            return
        }
        run("Saving") {
            try {
                val name = withContext(Dispatchers.IO) {
                    write(made.files.single(), uri)
                    Eco.count(app, made.pages)
                    nameOf(uri)
                }
                toast("Saved “$name”${folderOf(uri)?.let { " to $it" }.orEmpty()}")
                mark()
                remember(made.target, made.what)
            } finally {
                done(made)
            }
        }
    }

    /**
     * Copies [file] there. After a failure nothing half written stays; but the user can have chosen
     * a file that was there before, and as long as nothing was written to it, it isn't ours to delete.
     */
    private suspend fun write(file: File, uri: Uri) {
        var begun = false
        try {
            checkNotNull(app.contentResolver.openOutputStream(uri, "wt")) { "Nothing can be saved in this place. Choose another one." }.use { to ->
                begun = true
                file.inputStream().use { it.copyTo(to) }
            }
            currentCoroutineContext().ensureActive()
        } catch (e: Exception) {
            if (begun || isEmpty(uri)) discard(uri)
            throw e
        }
    }

    /** False also when it can't be told. */
    private fun isEmpty(uri: Uri): Boolean = runCatching {
        val size = app.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && c.moveToFirst() && !c.isNull(it) }?.let(c::getLong)
        }
        (size ?: app.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize }) == 0L
    }.getOrDefault(false)

    private fun discard(uri: Uri) {
        runCatching { DocumentsContract.deleteDocument(app.contentResolver, uri) }
    }

    /** "Download/Bills", for a file on the phone itself; null for one elsewhere, such as Drive. */
    private fun folderOf(uri: Uri): String? = runCatching {
        if (uri.authority != "com.android.externalstorage.documents") return null
        DocumentsContract.getDocumentId(uri).substringAfter(':').substringBeforeLast('/', "").ifEmpty { null }
    }.getOrNull()

    private suspend fun shelve(target: ShareTarget, shelf: Shelf, files: List<File>, pages: Int, noun: String, what: String) {
        withContext(Dispatchers.IO) {
            shelf.keep(app, files)
            Eco.count(app, pages)
        }
        toast(if (files.size == 1) "Saved “${files[0].name}” to ${shelf.title}" else "${files.size} $noun saved to ${shelf.title}")
        mark()
        remember(target, what)
    }

    private suspend fun copy(text: String) {
        check(text.isNotBlank()) { "There is no text to copy." }
        check(text.length <= MOST_TEXT) { "This is too much text to copy. Send or save it as a file." }
        withContext(Dispatchers.Main) {
            app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Text", text))
            // Later Androids say it themselves.
            if (Build.VERSION.SDK_INT < 33) toast("Text copied")
        }
    }

    /** The file of [item] to work on: a PDF without its password, if its owner allows what it is needed for. */
    private suspend fun content(item: ShareItem, need: Need, into: File): File {
        val library = Library.of(app)
        fun file() = library.fileNow(item.file)
        if (item.kind != Kind.PDF) return file()
        PdfTools.init(app)
        if (!item.locked && !PDDocument.load(file(), MemoryUsageSetting.setupTempFileOnly()).use { it.isEncrypted }) return file()
        val copy = File(File(into, "open-${UUID.randomUUID()}").apply { mkdirs() }, "${item.title}.pdf")
        var password = passwords[item.key] ?: if (item.locked) ask(item, wrong = false) else ""
        while (true) {
            try {
                PdfTools.unlock(file(), copy, password, reading = need == Need.READ, printing = need == Need.PRINT)
                if (password.isNotEmpty()) {
                    passwords[item.key] = password
                    // From now on it is as private as a document with a PIN.
                    saved.remove<ArrayList<Uri>>(FILES)
                }
                return copy
            } catch (e: LockedPdfException) {
                password = ask(item, e.wrong)
            }
        }
    }

    private suspend fun ask(item: ShareItem, wrong: Boolean): String {
        answer = CompletableDeferred()
        _locked.value = LockedPdf(item.title, Library.of(app).fileNow(item.file), wrong)
        return try {
            answer.await()
        } finally {
            _locked.value = null
        } ?: throw CancellationException("No password")
    }

    /** The password typed for [locked], or null: then nothing is made. */
    fun unlock(password: String?) {
        answer.complete(password)
    }

    private fun run(label: String, block: suspend () -> Unit) {
        _work.value = ShareWork(label)
        lateinit var me: Job
        me = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "$label failed", e)
                _message.value = problem(e)
            } catch (e: OutOfMemoryError) {
                _message.value = "This file is too big for this phone."
            } finally {
                // Left and used again before this ended: the new work's mark stays.
                if (job === me) _work.value = null
            }
        }
        job = me
        me.start()
    }

    private fun problem(e: Exception): String = when {
        isFull(e) -> "The phone is full. Delete something you no longer need, then try again."
        // Our own reasons are sentences.
        e.message?.endsWith(".") == true && (e is IllegalStateException || e is IllegalArgumentException) -> e.message!!
        else -> "That didn't work. Try again, or choose another format."
    }

    private fun isFull(e: Throwable): Boolean =
        generateSequence(e) { it.cause }.take(8).any { (it as? ErrnoException)?.errno == OsConstants.ENOSPC || it.message?.contains("ENOSPC") == true || it.message?.contains("No space left") == true }

    private fun toast(text: String) = Toast.makeText(app, text, Toast.LENGTH_LONG).show()

    internal companion object {
        /** The folders of the share screens that are open: there can be two, one of them inside the app that shared a file. */
        val inUse = mutableSetOf<File>()

        private const val TAG = "PrintJet"
        private const val FILES = "share-files"

        /** What the folders with the files made start with. */
        private const val OUT = "out-"

        /** Android hands a copied text over in one piece of at most 1 MB, two bytes a letter. */
        private const val MOST_TEXT = 300_000
    }
}
