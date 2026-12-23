package app.printjet.zip

import android.app.Application
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.printjet.ToolModel
import app.printjet.compress.CompressModel
import app.printjet.convert.Converters
import app.printjet.convert.Format
import app.printjet.convert.NoTextException
import app.printjet.files.Doc
import app.printjet.files.DocNames
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.files.NewDoc
import app.printjet.files.clearFolder
import app.printjet.imports.Pictures
import app.printjet.pdftools.LockedPdf
import app.printjet.pdftools.LockedPdfException
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.PdfTools
import app.printjet.scan.PageStore
import app.printjet.scan.ScanImaging
import app.printjet.ui.Shortcut
import java.io.File
import java.time.LocalDate
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class ZipTask { PACK, UNPACK }

/** Something to pack or unpack: of My files if it has a [doc], or else picked on the phone. [files]: how many a folder holds. */
data class ZipItem(val name: String, val size: Long, val uri: Uri, val doc: Doc? = null, val files: Int = 1) {
    val kind: Kind get() = Kind.of(name.substringAfterLast('.', ""))
    val isFolder: Boolean get() = doc?.isFolder == true
}

/** What goes on: its name and how far it is, 0 to 1; null while that isn't known. In the last step it is too late to stop. */
data class ZipWork(val title: String, val part: Float? = null, val canStop: Boolean = true)

/** What was made: the document or folder of My files to show, and what to say; [note] is to be read before that. */
data class ZipDone(val show: String, val text: String, val note: String? = null)

/**
 * Packing files and folders into a ZIP, which goes into the folder of My files they are in, and
 * unpacking archives, each into a new folder beside it.
 */
class ZipModel(app: Application) : AndroidViewModel(app), ToolModel {

    private val library = Library.of(app)
    private val dir = File(app.cacheDir, FOLDER)
    private val prefs = app.getSharedPreferences("printjet-zip", 0)

    /** Null until something is chosen. */
    val task = MutableStateFlow<ZipTask?>(null)

    private val _items = MutableStateFlow<List<ZipItem>>(emptyList())
    val items: StateFlow<List<ZipItem>> = _items

    private val _formats = MutableStateFlow<List<Format>>(emptyList())

    /** What the PDFs among the items can go into the ZIP as; empty if there is nothing to choose. */
    val formats: StateFlow<List<Format>> = _formats
    val format = MutableStateFlow(Format.PDF)

    private val _work = MutableStateFlow<ZipWork?>(null)
    val work: StateFlow<ZipWork?> = _work

    private val _leaving = MutableStateFlow(false)

    /** Whether to stop packing is being asked; the work waits meanwhile. */
    val leaving: StateFlow<Boolean> = _leaving

    private val _locked = MutableStateFlow<LockedPdf?>(null)

    /** An archive, or a PDF that was in one, waiting for its password. */
    val locked: StateFlow<LockedPdf?> = _locked
    private var answer: CompletableDeferred<String?>? = null

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message

    private val _done = MutableStateFlow<ZipDone?>(null)
    val done: StateFlow<ZipDone?> = _done

    private var job: Job? = null

    /** Unpacking ends because of Cancel, and not because the tool was left or got other files. */
    private var stopped = false

    /** Replaced in tests. */
    internal var formatsOf: (Kind) -> List<Format> = Converters::formats
    internal var convert: suspend (File, Format, File, String, (Float) -> Unit) -> List<File> = { file, to, dir, name, onProgress ->
        Converters.convert(getApplication(), listOf(file), to, dir, name, onNotes = { notes -> lost += notes.map { "“$name”: $it" } }, onProgress = onProgress)
    }

    /** What the converted files lack, in sentences. */
    private val lost = mutableListOf<String>()

    init {
        // Half-made files of an earlier run (Android closed PrintJet).
        dir.deleteRecursively()
    }

    fun say(text: String?) {
        _message.value = text
    }

    /** The result was shown. */
    fun takeDone(): ZipDone? = _done.value.also { _done.value = null }

    /** Archives only are unpacked, anything else is packed; at once if there is nothing to choose. */
    override fun open(files: List<Uri>, shortcut: Shortcut?) = begin(files, null)

    fun pack(files: List<Uri>) = begin(files, ZipTask.PACK)

    fun unpack(files: List<Uri>) = begin(files, ZipTask.UNPACK)

    private fun begin(files: List<Uri>, wanted: ZipTask?) {
        if (files.isEmpty()) return
        now {
            _done.value = null
            format.value = Format.PDF
            val found = withContext(Dispatchers.IO) { files.map(::itemOf) }
            val doing = wanted ?: if (found.all { it.kind == Kind.ARCHIVE && !it.isFolder }) ZipTask.UNPACK else ZipTask.PACK
            _items.value = found
            _formats.value = if (doing == ZipTask.PACK && found.any(::holdsPdf)) Format.entries.filter { it == Format.PDF || it in formatsOf(Kind.PDF) }.takeIf { it.size > 1 }.orEmpty() else emptyList()
            task.value = doing
            if (_formats.value.isEmpty()) work(doing)
        }
    }

    /** Packs or unpacks what is chosen. */
    fun start() {
        val doing = task.value ?: return
        now { work(doing) }
    }

    /** One thing after the other; what goes wrong is told, and what was half made goes. */
    private fun now(block: suspend () -> Unit) {
        val before = job
        stopped = false
        job = viewModelScope.launch {
            withContext(NonCancellable) { before?.cancelAndJoin() }
            _message.value = null
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _message.value = sentence(e)
            } catch (e: OutOfMemoryError) {
                _message.value = sentence(e)
            } finally {
                _work.value = null
                _leaving.value = false
                _locked.value = null
                withContext(NonCancellable + Dispatchers.IO) { clearFolder(dir) }
            }
        }
    }

    private suspend fun work(task: ZipTask) = when (task) {
        ZipTask.PACK -> packItems(_items.value, format.value)
        ZipTask.UNPACK -> unpackItems(_items.value)
    }

    /** Asks before packing is given up; unpacking stops at once, and the archives before stay unpacked. */
    fun cancel() {
        if (_work.value?.canStop == false) return
        if (task.value == ZipTask.PACK) {
            _leaving.value = true
        } else {
            stopped = true
            job?.cancel()
        }
    }

    /** The answer to [leaving]. */
    fun leave(yes: Boolean) {
        if (yes) job?.cancel()
        _leaving.value = false
    }

    private suspend fun waitForAnswer() {
        _leaving.first { !it }
        currentCoroutineContext().ensureActive()
    }

    /** The password typed for [locked]; null leaves it. */
    fun unlock(password: String?) {
        _locked.value = null
        answer?.complete(password)
    }

    private suspend fun ask(name: String, file: File, wrong: Boolean): String? {
        val waiting = CompletableDeferred<String?>().also { answer = it }
        _locked.value = LockedPdf(name, file, wrong)
        return waiting.await()
    }

    /** The tool was left. */
    override fun close() {
        stopped = false
        job?.cancel()
        task.value = null
        _items.value = emptyList()
        _formats.value = emptyList()
        _message.value = null
        _done.value = null
    }

    override fun onCleared() {
        clearFolder(dir)
    }

    private fun itemOf(uri: Uri): ZipItem {
        (library.docAt(uri) ?: library.docs.value.firstOrNull { it.isFolder && library.uriOf(it) == uri })?.let { doc ->
            if (!doc.isFolder) return ZipItem(doc.fileName, doc.size, uri, doc)
            val inside = library.tree.under(doc.id).filter { !it.isFolder }
            return ZipItem(doc.name, inside.sumOf { it.size }, uri, doc, inside.size)
        }
        if (uri.scheme == "file") return File(checkNotNull(uri.path)).let { ZipItem(it.name, it.length(), uri) }
        val found = runCatching {
            getApplication<Application>().contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
                if (it.moveToFirst()) (it.getString(0) to if (it.isNull(1)) 0L else it.getLong(1)) else null
            }
        }.getOrNull()
        return ZipItem(found?.first ?: uri.lastPathSegment?.substringAfterLast('/') ?: "File", found?.second ?: 0, uri)
    }

    private fun holdsPdf(item: ZipItem): Boolean =
        if (item.isFolder) library.tree.under(item.doc!!.id).any { it.kind == Kind.PDF && !it.isFolder } else item.kind == Kind.PDF

    /** Where the item's file is: of My files, or a copy of what was picked elsewhere. */
    private suspend fun fileOf(item: ZipItem, n: Int): File = withContext(Dispatchers.IO) {
        item.doc?.let { return@withContext library.fileNow(library.fileOf(it)) }
        val copy = File(File(dir, "in$n").apply { mkdirs() }, "file.${item.name.substringAfterLast('.', "")}")
        Space.check(copy, item.size)
        val from = runCatching { getApplication<Application>().contentResolver.openInputStream(item.uri) }.getOrNull() ?: error("${item.name} can't be read.")
        from.use { i ->
            copy.outputStream().use { o ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    ensureActive()
                    val n = i.read(buffer)
                    if (n < 0) break
                    o.write(buffer, 0, n)
                }
            }
        }
        copy
    }

    private suspend fun packItems(items: List<ZipItem>, format: Format) {
        _work.value = ZipWork("Creating ZIP")
        lost.clear()
        val files = mutableListOf<Packed>()
        val withoutText = mutableListOf<String>()
        suspend fun add(path: String, file: File) {
            if (format == Format.PDF || !file.extension.equals("pdf", ignoreCase = true)) {
                files += Packed(path, file)
                return
            }
            waitForAnswer()
            // A scan can get its name from the AI while it waits here.
            val file = library.fileNow(file)
            val name = path.substringAfterLast('/').substringBeforeLast('.')
            val title = "Converting $name"
            _work.value = ZipWork(title, 0f)
            val made = try {
                convert(file, format, File(dir, "out${files.size}").apply { mkdirs() }, name) { _work.value = ZipWork(title, it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: NoTextException) {
                // It goes in as it is, rather than that there is no ZIP.
                withoutText += name
                files += Packed(path, file)
                return
            } catch (e: Exception) {
                error("$name: ${sentence(e)}")
            }
            made.forEach { files += Packed(path.substringBeforeLast('/', "").let { p -> if (p.isEmpty()) it.name else "$p/${it.name}" }, it) }
        }
        val tree = library.tree
        suspend fun addFolder(folder: Doc, path: String) {
            val inside = tree.children(folder.id)
            if (inside.isEmpty()) files += Packed("$path/", dir)
            for (d in inside) if (d.isFolder) addFolder(d, "$path/${d.name}") else add("$path/${d.fileName}", library.fileOf(d))
        }
        items.forEachIndexed { n, item -> if (item.isFolder) addFolder(item.doc!!, item.name) else add(item.name, fileOf(item, n)) }
        check(files.any { !it.path.endsWith("/") }) { "There are no files in it to pack." }

        val zip = File(dir.apply { mkdirs() }, "archive.zip")
        Zipper.packWaiting(files, zip, null, library::fileNow) {
            waitForAnswer()
            _work.value = ZipWork("Creating ZIP", it)
        }
        waitForAnswer()
        // From here on it is there: too late to stop.
        _work.value = ZipWork("Saving", canStop = false)
        withContext(NonCancellable) {
            val folder = items.first().doc?.folder?.takeIf { Library.isSafe(it) || library.tree[it] != null }
            val doc = library.addAll(listOf(NewDoc(zip, nextName(folder), take = true)), folder, from = items.flatMap { it.doc?.let(::listOf) ?: library.sourcesOf(listOf(it.uri)) }).single()
            val note = when (withoutText.size) {
                0 -> null
                1 -> "No text was found in ${named(withoutText)}. It is in the ZIP as a PDF."
                else -> "No text was found in ${named(withoutText)}. They are in the ZIP as PDFs."
            }
            _done.value = ZipDone(doc.id, "“${doc.fileName}” is in My files", (listOfNotNull(note) + lost).joinToString(" ").ifEmpty { null })
        }
    }

    /** "Dec 22, Archive 3" for the third archive made that day. */
    private fun nextName(folder: String?): String {
        val today = LocalDate.now().toString()
        val made = if (prefs.getString("day", null) == today) prefs.getInt("made", 0) else 0
        prefs.edit().putString("day", today).putInt("made", made + 1).apply()
        var n = 0
        val tree = library.tree
        return DocNames.numbered("Archive") { name -> ++n <= made || tree.isTaken(name, "zip", isFolder = false, folder = folder) }
    }

    private suspend fun unpackItems(items: List<ZipItem>) {
        val made = mutableListOf<Pair<ZipItem, Doc>>()
        val problems = mutableListOf<String>()
        stillLocked.clear()
        for ((n, item) in items.withIndex()) {
            val title = if (items.size == 1) "Unpacking files" else "Unpacking ${n + 1} of ${items.size}"
            _work.value = ZipWork(title)
            try {
                made += item to (unpackOne(item, n, title) ?: break)
            } catch (e: CancellationException) {
                if (!stopped) throw e
                // What is unpacked already is shown, not offered a second time.
                break
            } catch (e: Exception) {
                problems += "${item.name}: ${sentence(e)}"
            } catch (e: OutOfMemoryError) {
                problems += "${item.name}: ${sentence(e)}"
            } finally {
                // One in the other: coming back from another thread throws when the work was cancelled, and the rest would be skipped.
                withContext(NonCancellable) { withContext(Dispatchers.IO) { clearFolder(dir) } }
            }
        }
        if (problems.isNotEmpty()) {
            _message.value = (problems + lockedNote()).filterNotNull().joinToString("\n")
            _items.value = items - made.map { it.first }.toSet()
        } else if (made.isNotEmpty()) {
            val (_, folder) = made.first()
            val show = if (made.size == 1) folder.id else folder.folder?.takeUnless(Library::isSafe) ?: folder.id
            _done.value = ZipDone(show, if (made.size == 1) "Unpacked into “${folder.name}”" else "${made.size} archives unpacked", lockedNote())
        }
    }

    /** PDFs that no password opened for good, and that the user therefore finds locked. */
    private val stillLocked = mutableListOf<String>()

    private fun lockedNote(): String? = when (stillLocked.size) {
        0 -> null
        1 -> "${named(stillLocked)} is still locked: its owner doesn't allow changing it, or it needs more than a password."
        else -> "${named(stillLocked)} are still locked: their owners don't allow changing them, or they need more than a password."
    }

    private fun named(names: List<String>) = names.take(5).joinToString { "“$it”" } + if (names.size > 5) " and ${names.size - 5} more" else ""

    /** The new folder with everything in it, or null if its password wasn't given. */
    private suspend fun unpackOne(item: ZipItem, n: Int, title: String): Doc? {
        val archive = fileOf(item, n)
        val into = File(dir, "unpacked")
        val passwords = mutableListOf<String>()
        val locked = mutableListOf<String>()
        var files: List<Unpacked>? = null
        while (files == null) {
            try {
                // It can get another name while its password is asked for.
                files = Unpacker.unpack(library.fileNow(archive), item.name, into, passwords.lastOrNull()) { _work.value = ZipWork(title, it) }
            } catch (e: LockedArchiveException) {
                withContext(Dispatchers.IO) { into.deleteRecursively() }
                passwords.clear()
                passwords += ask(item.name, archive, e.wrong) ?: return null
            }
        }
        val pictures = files.count { it.isPicture }
        var n = 0
        val open = files.map { f ->
            when {
                f.file == null -> null
                f.isPicture -> page(f.file, f.name).also { _work.value = ZipWork("Making pages", ++n / pictures.toFloat()) }
                f.file.extension.equals("pdf", ignoreCase = true) -> NewDoc(unlocked(f.file, f.name, passwords, locked), f.name, take = true)
                else -> NewDoc(f.file, f.name, take = true)
            }
        }

        _work.value = ZipWork("Saving")
        // What is beside the pages is copied.
        withContext(Dispatchers.IO) { Space.check(into, open.sumOf { d -> d?.side?.walk()?.sumOf { it.length() } ?: 0 }) }
        var top: Doc? = null
        try {
            // A document that is added can't be left half known, so adding one isn't cut short.
            suspend fun <T> whole(block: suspend () -> T): T {
                currentCoroutineContext().ensureActive()
                return withContext(NonCancellable) { block() }
            }
            // What was behind the PIN of the archive stays behind it.
            val lock = (item.doc?.let(::listOf) ?: library.sourcesOf(listOf(item.uri))).firstNotNullOfOrNull { it.lock }
            val root = whole { library.addFolder(folderName(item.name), item.doc?.folder) { it.copy(lock = lock) }.also { top = it } }
            val folders = mutableMapOf(emptyList<String>() to root.id)
            suspend fun folder(path: List<String>): String =
                folders[path] ?: folder(path.dropLast(1)).let { around -> whole { library.addFolder(path.last(), around) }.id }.also { folders[path] = it }
            val docs = files.zip(open).mapNotNull { (f, d) ->
                val around = f.folders.take(MAX_DEPTH)
                if (d == null) null.also { folder((around + f.name).take(MAX_DEPTH)) }
                else NewDoc(d.file, d.name, d.side, folder(around), take = true)
            }
            library.addAll(docs)
            stillLocked += locked
            // All is there: too late to stop, also while the copies are cleared away.
            _work.value = _work.value?.copy(canStop = false)
            return root
        } catch (e: Throwable) {
            top?.let { withContext(NonCancellable) { library.delete(listOf(it.id)) } }
            throw e
        }
    }

    private val Unpacked.isPicture get() = file != null && file.extension.lowercase() in PICTURES

    /** A picture as a document of one page, which can be edited, signed and merged like a scan; as it is if it can't be read. */
    private suspend fun page(picture: File, name: String): NewDoc = withContext(Dispatchers.IO) {
        Space.check(picture, picture.length() * 2)
        val side = File(picture.parentFile, "side")
        try {
            val store = PageStore(File(side, Library.SCAN))
            // A copy: one that can't be read is deleted there.
            ScanImaging.addPicture(store, picture.copyTo(store.newFile(picture.extension)), 0)
            val pdf = Pictures.pdf(store, File(picture.parentFile, "page.pdf"))
            picture.delete()
            NewDoc(pdf, name, side, take = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("PrintJet", "picture kept as a file", e)
            side.deleteRecursively()
            NewDoc(picture, name, take = true)
        } catch (e: OutOfMemoryError) {
            side.deleteRecursively()
            NewDoc(picture, name, take = true)
        }
    }

    /**
     * A PDF from an archive without its password, if it has one that opened something before or
     * that the user types. If they don't know it, the file stays locked, but it isn't lost. One that
     * no password opens is added to [locked].
     */
    private suspend fun unlocked(pdf: File, name: String, passwords: MutableList<String>, locked: MutableList<String>): File {
        val isLocked = withContext(Dispatchers.IO) { runCatching { PdfPictures.use(pdf) { it.count } }.exceptionOrNull() is SecurityException }
        if (!isLocked) return pdf
        val open = File(pdf.parentFile, "open.pdf")
        suspend fun opens(password: String): Boolean = withContext(Dispatchers.IO) {
            PdfTools.init(getApplication())
            try {
                PdfTools.unlock(pdf, open, password)
                true
            } catch (e: LockedPdfException) {
                false
            }
        }
        try {
            if (passwords.any { opens(it) }) return open
            var wrong = false
            while (true) {
                val typed = ask("$name.pdf", pdf, wrong) ?: return pdf
                if (opens(typed)) {
                    passwords += typed
                    return open
                }
                wrong = true
            }
        } catch (e: Throwable) {
            // Its owner forbids it, it takes a certificate, or it is too big for this phone: no reason to lose the other files.
            currentCoroutineContext().ensureActive()
            Log.w("PrintJet", "PDF kept locked", e)
            locked += name
            return pdf
        }
    }

    private fun folderName(archive: String): String =
        archive.replace(Regex("\\.(tar\\.gz|tgz|zip|rar|7z|tar|gz)$", RegexOption.IGNORE_CASE), "")

    /** Our own reasons are sentences; a library's message would mean nothing to the user. */
    private fun sentence(e: Throwable): String = when {
        e is OutOfMemoryError -> "This is too big for this phone."
        e.message?.endsWith(".") == true -> e.message!!
        else -> "Something went wrong. Try again.".also { Log.w("PrintJet", "ZIP tool", e) }
    }

    companion object {
        /**
         * What packing, unpacking and Compress left when Android closed PrintJet, some of it without
         * its password. For the start of the app: it is out of the way at once, and deleted off the main thread.
         */
        fun clearOld(context: Context) {
            val old = File(context.cacheDir, "$FOLDER-old").apply { mkdirs() }
            for (name in listOf(FOLDER) + CompressModel.FOLDERS) File(context.cacheDir, name).renameTo(File(old, "$name-${System.nanoTime()}"))
            thread { old.deleteRecursively() }
        }

        private const val FOLDER = "zip"
        private val PICTURES = setOf("jpg", "jpeg", "png", "webp")

        /** Folders within folders; anything deeper goes into the last one. */
        private const val MAX_DEPTH = 30
    }
}
