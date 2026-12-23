package app.printjet.translate

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.printjet.Paper
import app.printjet.ToolModel
import app.printjet.ai.AiException
import app.printjet.convert.Format
import app.printjet.files.AutoFolder
import app.printjet.files.Doc
import app.printjet.files.DocNames
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.files.NewDoc
import app.printjet.pdftools.LockedPdf
import app.printjet.pdftools.LockedPdfException
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.PdfTools
import app.printjet.pdftools.fit
import app.printjet.scan.DocFilter
import app.printjet.scan.ScanImaging
import app.printjet.scan.ScanPage
import app.printjet.text.DocText
import app.printjet.ui.Shortcut
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Which screen of the tool shows; [Work] stands over it. */
enum class Step { START, LANGUAGES, PART, RESULT }

/** What would be lost if the tool were left now: a translation, photos that aren't in My files, or part of one into another language. */
enum class Loss { TRANSLATION, PHOTOS, ATTEMPT }

/** What is going on, with how much of it is done, 0 to 1. */
data class Work(val title: String, val detail: String, val done: Float)

/**
 * Translate: a document's text in another language, both to be read and corrected side by side.
 * The work so far is kept in a [draft folder][dir] until the tool is left, in case Android closes
 * PrintJet. All state is changed on the main thread.
 */
class TranslateModel(app: Application) : AndroidViewModel(app), ToolModel {

    private val library = Library.of(app)
    private val drafts = File(app.noBackupFilesDir, "translate")
    private val prefs = app.getSharedPreferences("printjet-translate", Context.MODE_PRIVATE)

    /** The copies of the document's files and the draft; a new one for each document. */
    @Volatile
    private var dir = File(drafts, UUID.randomUUID().toString())

    var step by mutableStateOf(Step.START)
        private set
    var work by mutableStateOf<Work?>(null)
        private set
    var opening by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var locked by mutableStateOf<LockedPdf?>(null)
        private set

    /** The document's name; null for photos just taken. */
    var name by mutableStateOf<String?>(null)
        private set

    /** Where the document's files were; the saved translation, if one was opened. */
    var from by mutableStateOf<List<Uri>>(emptyList())
        private set

    /** One that was saved before was opened: the changed one can take its place. */
    var reopened by mutableStateOf(false)
        private set

    /** The [Doc.changed] of that one as it was opened, or as this tool replaced it. */
    private var version by mutableStateOf<Long?>(null)
    var pieces by mutableStateOf<List<Piece>>(emptyList())
        private set

    /** The language of the translation; null as long as there is none. */
    var language by mutableStateOf<Language?>(null)
        private set

    /** The last ones used, the newest first. */
    var recent by mutableStateOf(prefs.getString("recent", "").orEmpty().split(',').mapNotNull(Languages::of))
        private set
    var search by mutableStateOf("")

    /** The language marked in the list. */
    var chosen by mutableStateOf<Language?>(null)

    /**
     * Whether the AI reads the pages from their pictures itself, and whether it can: any PDF or
     * picture. What text a scan holds unseen says nothing about how well the phone read it.
     */
    var aiReads by mutableStateOf(false)
    var aiCanRead by mutableStateOf(false)
        private set
    var noText by mutableStateOf(false)
        private set

    /** Asks what to do with unsaved work before leaving. */
    var leaving by mutableStateOf(false)
        private set

    /** Opens another document, which waits until the user has said what becomes of the unsaved work. */
    var next by mutableStateOf<(() -> Unit)?>(null)
        private set

    /** The photos were taken here and aren't in My files: nothing else has them. */
    private var taken by mutableStateOf(false)

    /** The tab that shows and how far both are scrolled: they stay while another tool lies over this one. */
    var tab by mutableIntStateOf(0)
    var list by mutableStateOf(LazyListState())
        private set

    /** The numbers of the [parts] to translate, when they are too many for once. */
    var part by mutableStateOf<Set<Int>>(emptySet())
        private set
    var format by mutableStateOf(Format.PDF)

    /** The files of the document, without passwords; none for a saved translation. */
    private var sources = emptyList<File>()
    private val waiting = ArrayDeque<Uri>()

    /** How [pieces] were read. */
    private var readByAi = false

    /** What was saved last, to know whether anything changed since, and what the last file was made of. */
    private var kept by mutableStateOf<Any?>(null)
    private var written: Any? = null

    /** All of the document as it was read, until there is a translation: the next try needn't read it again. */
    private class Read(val ai: Boolean, val pieces: List<Piece>)
    private var read: Read? = null

    /** A translation that isn't finished, while the screen still shows the one before it: the next try goes on with it. */
    private class Attempt(val to: Language, val ai: Boolean, val pieces: List<Piece>, val part: Boolean = false)
    private var attempt: Attempt? = null

    /** The attempt that is being worked on. */
    private var now: Attempt? = null

    private var job: Job? = null
    private var translator: Translator? = null
    private var saving: Job? = null
    private val writing = Any()

    /** The documents of My files behind it, by their ids. */
    private var behind = emptyList<String>()

    /** It was private, or had a password, when it was opened. */
    private var shut = false

    /**
     * From a document with a PIN or a password, or from the Safe: nothing of it is kept outside of
     * its place. It can have got the PIN after it was opened.
     */
    internal val secret: Boolean get() = shut || library.tree.let { tree -> behind.any { id -> tree[id]?.let(tree::isPrivate) == true } }

    /** One of the files had a password: its text isn't kept for the search either. */
    private var password = false

    /** Another tool or My files sent the document here. */
    private var outside = false

    /** The language that a document chosen instead of a too long one goes into at once. */
    private var into: Language? = null

    private val restoring: Job
    private var queued: Job? = null

    // After all that it needs: a short draft can be read before the next line runs.
    init {
        opening = true
        restoring = viewModelScope.launch {
            withContext(Dispatchers.IO) { restore() }?.let(::show)
            opening = false
        }
        job = restoring
        // A PIN is set in My files, once the tool was left: whoever opens it next would see the text without the PIN.
        viewModelScope.launch { library.docs.collect { if (secret && !shut) forget() } }
    }

    val translation: Translation get() = Translation(name, language, pieces)
    private fun content(): Any = language to pieces.map { it.text to it.translation }
    val unsaved: Boolean get() = language != null && content() != kept

    /** The first of what isn't saved. */
    val loss: Loss? get() = when {
        unsaved -> Loss.TRANSLATION
        taken && sources.isNotEmpty() -> Loss.PHOTOS
        attempt != null -> Loss.ATTEMPT
        else -> null
    }
    override val losesWork: Boolean get() = loss != null

    /** Whether leaving a translation behind takes photos along that are nowhere else. */
    val hasPhotos: Boolean get() = taken && sources.isNotEmpty()

    /** The language that an unfinished translation goes into while the one before it still shows. */
    val attemptInto: Language? get() = attempt?.to

    /** Pieces that have no translation yet, and those whose original was changed after it. */
    val missing: Int get() = pieces.count { it.open && it.translation == null }
    val outdated: Int get() = pieces.count { it.open && it.translation != null }

    fun say(text: String?) {
        message = text
    }

    override fun open(files: List<Uri>, shortcut: Shortcut?) = ask(files) { start(files, outside = true) }

    /** From this tool's own start screen. */
    fun choose(files: List<Uri>) = ask(files) { start(files) }

    /** Photos just taken: files of PrintJet's own, which are moved in. They have no name worth showing. */
    fun openPhotos(files: List<File>) = files.map(Uri::fromFile).let { ask(it) { start(it, photos = true) } }

    /** Another one for a document that is too long: it goes into the same language at once. */
    fun chooseInstead(files: List<Uri>) {
        val to = chosen
        val ai = aiReads
        ask(files) { start(files, to = to, ai = ai) }
    }

    /** Runs [then], after a question if that would take away work that isn't saved. */
    private fun ask(files: List<Uri>, then: () -> Unit) {
        if (files.isEmpty()) return
        fun go() {
            if (work != null) cancel()
            goOn(then)
        }
        if (restoring.isCompleted) go()
        else queued = viewModelScope.launch {
            // What Android's closing PrintJet left may be unsaved too.
            restoring.join()
            go()
        }
    }

    private fun goOn(then: () -> Unit) {
        if (loss != null) next = then else then()
    }

    fun openNext() {
        val then = next
        next = null
        then?.invoke()
    }

    fun dropNext() {
        next = null
    }

    /** Puts the unsaved translation into My files, or in the place of the saved one, then opens the one that waits. */
    fun saveThenNext(replace: Boolean = false) {
        val then = next ?: return
        next = null
        viewModelScope.launch {
            try {
                val sources = library.sourcesOf(origin)
                if (replace) {
                    val old = library.docAt(from.firstOrNull())?.takeIf { replaceable }
                    val f = write(savedAs ?: format, unread = true)
                    checkNotNull(old?.let { library.replace(it.id, f, side) }) { "This document was changed or is gone. Save it as a new one." }
                } else {
                    val f = write(format)
                    keepRest(library.add(f, folder = sources.firstOrNull { !library.tree.isBinned(it) }?.folder, side = side, from = sources))
                }
            } catch (e: Exception) {
                ensureActive()
                message = sentence(e, "The translation couldn't be saved. The phone may be full.")
                return@launch
            }
            if (replace) replaced() else saved()
            goOn(then)
        }
    }

    /** The photos go into My files, and then on: with [then], or with the document that waits. */
    fun keepPhotos(then: () -> Unit = {}) {
        if (opening) return
        val go = next
        next = null
        leaving = false
        opening = true
        viewModelScope.launch {
            val kept = try {
                photosTo(library.folderFor(AutoFolder.SCANS))
            } finally {
                opening = false
            }
            when {
                !kept -> message = "The photos couldn't be saved. The phone may be full."
                go != null -> goOn(go)
                loss != null -> leaving = true
                else -> then()
            }
        }
    }

    /** The photos as one PDF in [folder] of My files; false if that failed. */
    private suspend fun photosTo(folder: String?): Boolean {
        val photos = sources
        val words = pieces.any { it.text.isNotBlank() }
        val title = Translation(null, null, pieces).title
        val app = getApplication<Application>()
        try {
            val doc = withContext(Dispatchers.IO) {
                val f = File(dir, "photos.pdf")
                ScanImaging.writePdf(photos.map { ScanPage(it.name, it) }, f, DocFilter.Mode.ORIGINAL, Paper.A4)
                NewDoc(f, if (words) title else DocNames.next(app), take = true)
            }
            library.addAll(listOf(doc), folder)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            Log.w("PrintJet", "photos not kept", e)
            return false
        } catch (e: OutOfMemoryError) {
            return false
        }
        taken = false
        keepDraft()
        return true
    }

    /**
     * After the translation went into My files as [doc]: the pictures of the pages that the AI
     * hasn't read yet go with it, to finish it later, and photos taken here become a document too.
     */
    suspend fun keepRest(doc: Doc) {
        opening = true
        try {
            withContext(Dispatchers.IO) { unreadTo(library.side(doc)) }
            if (taken) photosTo(doc.folder)
        } finally {
            opening = false
        }
    }

    private suspend fun unreadTo(folder: File) {
        for (p in pieces) if (p.picture) try {
            val f = picture(p.page)
            folder.mkdirs()
            f.copyTo(File(folder, pictureName(p.page)), overwrite = true)
            f.delete()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            Log.w("PrintJet", "page not kept", e)
        } catch (e: OutOfMemoryError) {
            Log.w("PrintJet", "page not kept", e)
        }
    }

    private fun start(files: List<Uri>, outside: Boolean = false, photos: Boolean = false, to: Language? = null, ai: Boolean = false) {
        forget()
        from = files
        this.outside = outside
        taken = photos
        behind = library.sourcesOf(files).map { it.id }
        shut = library.isPrivate(files)
        val doc = library.docAt(files.first())
        load { dir ->
            val saved = if (files.size == 1 && doc != null) saved(doc, dir) else null
            if (saved != null) {
                name = saved.name
                pieces = saved.pieces
                language = saved.language
                reopened = true
                version = doc?.changed
                format = savedAs ?: Format.PDF
                kept = content()
                step = Step.RESULT
            } else {
                name = if (photos) null else withContext(Dispatchers.IO) { fileName(files.first()) }.substringBeforeLast('.')
                waiting += files
                chosen = to
                into = to
                aiReads = ai
                try {
                    take(dir)
                } finally {
                    if (photos) files.forEach { File(it.path.orEmpty()).delete() }
                }
            }
        }
    }

    /** The type of the saved translation that was opened. */
    val savedAs: Format? get() = if (!reopened) null else library.docAt(from.firstOrNull())?.let { d -> TranslationFiles.formats.firstOrNull { it.extension == d.extension } }

    /** Whether the changed translation can take the place of the saved one: not of one that another tool has changed since. */
    val replaceable: Boolean get() = savedAs != null && library.docAt(from.firstOrNull())?.let { !library.tree.isBinned(it) && it.changed == version } == true

    /** Copies in the files that wait, up to one that needs a password. */
    private suspend fun take(dir: File) {
        while (waiting.isNotEmpty()) {
            val uri = waiting.first()
            sources += withContext(Dispatchers.IO) { copyIn(uri, dir) }
            waiting.removeFirst()
        }
        aiCanRead = sources.any(::hasPages)
        aiReads = aiReads && aiCanRead
        step = Step.LANGUAGES
        keepDraft()
    }

    private fun load(block: suspend (dir: File) -> Unit) {
        opening = true
        message = null
        val before = job
        val dir = dir
        job = viewModelScope.launch {
            // It may still be clearing up in the folder of the drafts.
            before?.join()
            var problem: String? = null
            try {
                block(dir)
                locked = null
            } catch (e: NeedsPassword) {
                ensureActive()
                locked = e.pdf
            } catch (e: Exception) {
                ensureActive()
                problem = sentence(e, "This file can't be read. It may be damaged.")
            } catch (e: OutOfMemoryError) {
                ensureActive()
                problem = TOO_BIG
            }
            if (problem != null) {
                forget()
                message = problem
            }
            opening = false
            val to = into
            if (to != null && step == Step.LANGUAGES && locked == null) {
                into = null
                translate(to)
            }
        }
    }

    fun unlock(password: String) {
        val l = locked ?: return
        if (opening) return
        load { dir ->
            sources += withContext(Dispatchers.IO) { unlocked(l, password, dir) }
            this.password = true
            shut = true
            waiting.removeFirst()
            take(dir)
        }
    }

    /** Without its password there is nothing to translate. */
    fun skipLocked() = forget()

    private class NeedsPassword(val pdf: LockedPdf) : Exception()

    private fun copyIn(uri: Uri, dir: File): File {
        val name = fileName(uri)
        val extension = name.substringAfterLast('.', "").lowercase()
        check(DocText.has(Kind.of(extension))) { "Only PDFs, pictures, Word, PowerPoint and text files can be translated." }
        dir.mkdirs()
        val copy = File.createTempFile("source", ".$extension", dir)
        // A photo that only this tool has is moved: that works on a full phone too.
        if (taken && File(uri.path.orEmpty()).renameTo(copy)) return copy
        val input = getApplication<Application>().contentResolver.openInputStream(uri) ?: error("This file can't be opened.")
        input.use { i -> FileOutputStream(copy).use { o -> i.copyTo(o) } }
        return if (extension == "pdf") unlocked(LockedPdf(name.substringBeforeLast('.'), copy, from = uri), "", dir) else copy
    }

    /** The PDF without its password. */
    private fun unlocked(l: LockedPdf, password: String, dir: File): File {
        val to = File.createTempFile("source", ".pdf", dir)
        try {
            PdfTools.init(getApplication())
            PdfTools.unlock(l.file, to, password, reading = true)
        } catch (e: LockedPdfException) {
            to.delete()
            throw NeedsPassword(l.copy(wrong = e.wrong))
        }
        l.file.delete()
        return to
    }

    /** The name with its extension: from the type where the name has none. */
    private fun fileName(uri: Uri): String {
        val resolver = getApplication<Application>().contentResolver
        val name = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Document"
        if (Kind.of(name.substringAfterLast('.', "")) != Kind.OTHER) return name
        val type = resolver.getType(uri).orEmpty()
        val extension = when {
            type.startsWith("image/") -> "jpg"
            type == "text/plain" -> "txt"
            type == "application/pdf" -> "pdf"
            else -> MimeTypeMap.getSingleton().getExtensionFromMimeType(type)
        }
        return if (extension == null) name else "$name.$extension"
    }

    /** Whether the file has pages that the AI can look at. */
    private fun hasPages(file: File): Boolean = Kind.of(file.extension) in setOf(Kind.PDF, Kind.PICTURE)

    /** The list of languages again, over the translation there is, with its language marked. */
    fun chooseLanguage() {
        search = ""
        chosen = language
        aiReads = readByAi
        message = null
        step = Step.LANGUAGES
    }

    /** Whether translating into [to] now would change anything. */
    fun canTranslate(to: Language?): Boolean = to != null && (to != language || aiReads != readByAi || pieces.any { it.open })

    /** Whether something the user wrote would be replaced. */
    fun replacesEdits(to: Language): Boolean =
        if (aiReads != readByAi) pieces.any { it.edited || it.typed } else pieces.any { it.edited && (it.open || to != language) }

    /** Translates what is left to translate: all of it into a new language, or only what was changed or failed. */
    fun translate(to: Language) {
        if (work != null || opening) return
        val ai = aiReads
        recent = (listOf(to) + recent.filter { it != to }).take(RECENT)
        prefs.edit().putString("recent", recent.joinToString(",") { it.code }).apply()
        chosen = to
        if (offline()) return
        run {
            var start = attempt?.takeIf { it.to == to && it.ai == ai }
            if (start == null && (pieces.isEmpty() || ai != readByAi)) {
                val all = read?.takeIf { it.ai == ai } ?: Read(ai, if (ai) pictures() else read()).also { read = it }
                if (all.pieces.none { it.picture || it.text.isNotBlank() }) {
                    noText = true
                    return@run
                }
                if (all.pieces.sumOf { weight(it, ai) } > most(ai)) {
                    var size = 0
                    part = all.pieces.indices.takeWhile { i -> size += weight(all.pieces[i], ai); size <= most(ai) }.toSet()
                    step = Step.PART
                    return@run
                }
                start = Attempt(to, ai, all.pieces)
            }
            translate(start ?: Attempt(to, ai, if (to == language) pieces else pieces.map { it.copy(translation = null, of = null, edited = false, byHand = false) }))
        }
    }

    /** Goes on with the translation into another language that broke off. */
    fun finishAttempt() {
        val a = attempt ?: return
        next = null
        leaving = false
        aiReads = a.ai
        translate(a.to)
    }

    /** Says so when there is no network at all, before a long scan is read for nothing. */
    private fun offline(): Boolean {
        message = null
        val net = getApplication<Application>().getSystemService(ConnectivityManager::class.java)
        if (net.activeNetwork == null) message = "No connection to the AI. Check the internet and try again."
        return message != null
    }

    // Too long for once: the user chooses which parts.

    /** What can be chosen, when the document is too long. */
    val parts: List<Piece> get() = read?.pieces.orEmpty()
    val partSize: Int get() = parts.filterIndexed { i, _ -> i in part }.sumOf { weight(it, aiReads) }

    /** The most that is translated at once: characters, or pages that the AI reads from pictures. */
    val partLimit: Int get() = most(aiReads)
    private fun most(ai: Boolean) = if (ai) MOST_PICTURES else MOST_TEXT

    /** A piece of text among pictures counts as a page: it is about as long as one. So a page among texts counts as a full piece. */
    private fun weight(p: Piece, ai: Boolean) = if (ai) 1 else if (p.picture) Translation.MOST else p.text.length

    fun choosePart(i: Int, on: Boolean) {
        part = if (on) part + i else part - i
    }

    fun clearPart() {
        part = emptySet()
    }

    fun translatePart() {
        val to = chosen ?: return
        if (work != null || part.isEmpty() || partSize > partLimit || offline()) return
        val some = Attempt(to, aiReads, parts.filterIndexed { i, _ -> i in part }, part = true)
        run { translate(some) }
    }

    /** Runs [block] as the work of this tool. What it had done by the time it fails stays. */
    private fun run(block: suspend CoroutineScope.() -> Unit) {
        message = null
        work = Work(if (pieces.isEmpty() && read == null) READING else TRANSLATING, "", 0f)
        job = viewModelScope.launch {
            var problem: String? = null
            try {
                block()
            } catch (e: Exception) {
                ensureActive()
                problem = sentence(e, "Something went wrong. Try again.")
            } catch (e: OutOfMemoryError) {
                ensureActive()
                problem = TOO_BIG
            }
            settle()
            message = problem
        }
    }

    private suspend fun translate(a: Attempt) {
        now = a
        val whole = a.pieces.sumOf { if (it.open) weight(it, a.ai) else 0 }.coerceAtLeast(1)
        val all = a.pieces.count { it.open }
        fun show() {
            val left = now?.pieces.orEmpty().filter { it.open }
            val done = (whole - left.sumOf { weight(it, a.ai) }).coerceAtLeast(0)
            work = Work("$TRANSLATING into ${a.to.name}", if (all > 1) "${all - left.size} of $all parts done" else "", done.toFloat() / whole)
        }
        show()
        val t = Translator(a.to).also { translator = it }
        val left = t.run(a.pieces, ::picture) { i, p ->
            now = now?.let { n -> Attempt(n.to, n.ai, n.pieces.toMutableList().also { it[i] = p }, n.part) }
            show()
            keepDraft()
        }
        if (left > 0) throw AiException(if (left == 1) "The AI gave no usable translation of one part. Try it again." else "The AI gave no usable translation of $left parts. Try them again.")
    }

    /** After the work, or when it broke off: what is done is shown, unless that would take away a whole translation. */
    private fun settle() {
        val a = now
        now = null
        translator = null
        work = null
        if (a == null) return
        val done = a.pieces.any { !it.open && it.text.isNotBlank() }
        val whole = a.pieces.none { it.open }
        // One into another language can still be finished.
        if (attempt?.to == a.to && (done || attempt?.ai == a.ai)) attempt = null
        when {
            whole && !done -> {
                noText = true
                step = Step.LANGUAGES
            }
            whole || (language == null && done) || (language == a.to && a.ai == readByAi) -> {
                pieces = a.pieces
                readByAi = a.ai
                language = a.to
                read = null
                step = Step.RESULT
            }
            // Nothing yet of the chosen part: another one can be chosen.
            !done && a.part && read != null -> step = Step.PART
            else -> {
                if (done) attempt = a
                step = Step.LANGUAGES
            }
        }
        keepDraft()
    }

    /** Ends the work; what is done stays. */
    fun cancel() {
        job?.cancel()
        translator?.let { t -> viewModelScope.launch(Dispatchers.IO) { t.stop() } }
        settle()
    }

    /** The text of all pages, by the phone. */
    private suspend fun read(): List<Piece> = readable {
        val doc = from.singleOrNull()?.let(library::docAt)
        val pages = sources.flatMapIndexed { i, file ->
            // What was read of a document in My files before is there already.
            val known = if (doc != null && !password) withContext(Dispatchers.IO) { DocText.known(library, doc) } else null
            known ?: text(file, i).also { if (doc != null && !password) withContext(Dispatchers.IO) { DocText.keep(library, doc, it) } }
        }
        withContext(Dispatchers.Default) { Translation.pieces(pages) }
    }

    /** The text of one of the files, with the progress over all of them. */
    private suspend fun text(file: File, i: Int): List<String> {
        val scope = viewModelScope
        val me = currentCoroutineContext().job
        val files = sources.size
        // Heard on another thread, and maybe after Cancel.
        fun onPage(done: Int, of: Int) {
            scope.launch(Dispatchers.Main.immediate) {
                if (me.isActive && work != null && now == null) work = Work(
                    READING, if (files > 1) "${i + 1} of $files files" else if (of > 1) "$done of $of pages" else "",
                    (i + done.toFloat() / of.coerceAtLeast(1)) / files
                )
            }
        }
        onPage(0, 1)
        return DocText.read(getApplication(), file, onPage = ::onPage)
    }

    /** Google's reader fails in its own words, above all while the phone still downloads it. */
    private suspend fun <T> readable(block: suspend () -> T): T = try {
        block()
    } catch (e: Exception) {
        if (e !is ExecutionException && e !is TimeoutException) throw e
        Log.w("PrintJet", "text not read", e)
        error("The phone couldn't read the text. The first time, it may still be downloading its reader: try again later, or turn on “Handwriting or another script”.")
    }

    /** All pages as pictures that the AI has still to read; Word and text files as text. */
    private suspend fun pictures(): List<Piece> = readable {
        var page = 0
        sources.flatMapIndexed { i, file ->
            val first = page
            val count = withContext(Dispatchers.IO) { pagesIn(file) }
            page += count
            if (hasPages(file)) List(count) { Piece(first + it, "", picture = true) }
            else Translation.pieces(text(file, i)).map { it.copy(page = first) }
        }
    }

    private fun pagesIn(file: File) = if (Kind.of(file.extension) == Kind.PDF) PdfPictures.use(file) { it.count } else 1

    /** The picture of a page of all the files, for the AI. */
    private suspend fun picture(page: Int): File = withContext(Dispatchers.IO) {
        // Kept with a translation that was saved before it was finished.
        val kept = File(dir, pictureName(page))
        if (kept.isFile) return@withContext kept.copyTo(File.createTempFile("page", ".jpg", dir), overwrite = true)
        var n = page
        for (file in sources) {
            val count = pagesIn(file)
            if (n >= count) {
                n -= count
                continue
            }
            val bitmap = if (Kind.of(file.extension) == Kind.PDF) PdfPictures.use(file) { it.fit(n, EDGE) }
            else ScanImaging.decodeUpright(file, EDGE) ?: error("This picture can't be read.")
            return@withContext File.createTempFile("page", ".jpg", dir).also { f ->
                FileOutputStream(f).use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                bitmap.recycle()
            }
        }
        error("This page is gone. Translate the original document again.")
    }

    private fun pictureName(page: Int) = "page-$page.jpg"

    /** "Got it". True if the tool has nothing left to do: it goes back to where the document came from. */
    fun closeNoText(): Boolean {
        noText = false
        // Photos stay: the AI may read them, and nothing else has them.
        if (language != null || taken) return false
        val back = outside
        forget()
        return back
    }

    /** The phone found no text, but the AI may: handwriting, or a script the phone doesn't know. */
    fun readWithAi() {
        noText = false
        aiReads = true
        chosen?.let(::translate)
    }

    fun editText(i: Int, text: String) {
        if (pieces[i].text == text) return
        // An unfinished translation of the same parts gets the new text too: only this part is done again.
        attempt = attempt?.let { a ->
            if (a.ai != readByAi || a.pieces.map { it.page } != pieces.map { it.page }) a
            else Attempt(a.to, a.ai, a.pieces.toMutableList().also { it[i] = it[i].copy(text = text, typed = true) }, a.part)
        }
        pieces = pieces.toMutableList().also { it[i] = it[i].copy(text = text, typed = true) }
        keepDraft()
    }

    fun editTranslation(i: Int, text: String) {
        val p = pieces[i]
        if (p.translation == text || p.picture) return
        val new = when {
            p.translation == null -> p.copy(translation = text, of = p.text, edited = true, byHand = true)
            p.byHand && text.isBlank() && p.text.isNotBlank() -> p.copy(translation = null, of = null, edited = false, byHand = false)
            else -> p.copy(translation = text, edited = true)
        }
        pieces = pieces.toMutableList().also { it[i] = new }
        keepDraft()
    }

    /**
     * The whole as a file for sharing, saving or printing, and beside it what [side] gives My
     * files; [unread]: with the pictures of the pages that the AI hasn't read yet.
     */
    suspend fun write(to: Format, unread: Boolean = false): File {
        check(!opening) { "One moment, the last file is still being made." }
        val t = translation
        val app = getApplication<Application>()
        opening = true
        try {
            written = content()
            val out = withContext(Dispatchers.IO) {
                side.deleteRecursively()
                side.mkdirs()
                File(side, Translation.FILE).writeText(t.toJson().toString())
                if (unread) unreadTo(side)
                File(ScanImaging.sharedDir(app), "${t.title}.${to.extension}")
            }
            TranslationFiles.write(app, t, to, out)
            return out
        } finally {
            opening = false
        }
    }

    /** What is kept beside the saved file: both texts, to open them again. */
    val side: File get() = File(dir, "side")

    /** Gives the shown text alone as a file to [then], for reading aloud. */
    fun listen(original: Boolean, then: (Uri) -> Unit) {
        val t = translation
        val to = File(File(dir, "listen"), "${if (original) Library.clean(name ?: "Original") else t.title}.txt")
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    to.parentFile?.mkdirs()
                    to.writeText(t.text(original))
                    library.madeFrom(to, library.sourcesOf(origin), password)
                }
            } catch (e: IOException) {
                Log.w("PrintJet", "not written for reading aloud", e)
                message = "The text can't be read aloud now. The phone may be full."
                return@launch
            }
            then(Uri.fromFile(to))
        }
    }

    /** Where the files were, a private one first: the translation is kept beside that one. */
    val origin: List<Uri> get() = from.sortedByDescending { library.isPrivate(listOf(it)) }

    /** The last file made was saved. */
    fun saved() {
        kept = written
        keepDraft()
    }

    /** It was saved in the place of the one that was opened. */
    fun replaced() {
        version = library.docAt(from.firstOrNull())?.changed
        saved()
    }

    /** What Back does inside the tool; false if the tool can be left. */
    fun back(): Boolean {
        when {
            work != null -> cancel()
            step == Step.LANGUAGES && search.isNotEmpty() -> search = ""
            step == Step.LANGUAGES && language != null -> { aiReads = readByAi; message = null; step = Step.RESULT }
            step == Step.PART -> { message = null; step = Step.LANGUAGES }
            loss != null -> leaving = true
            else -> return false
        }
        return true
    }

    fun stay() {
        leaving = false
    }

    /**
     * The tool was left. Back has asked about unsaved work before. Whoever hasn't finds it here the
     * next time, unless it is of a private document.
     */
    override fun close() {
        queued?.cancel()
        // What Android's closing PrintJet left is still being read: it stays, whatever it is.
        if (!restoring.isCompleted) return
        if (work != null) cancel()
        leaving = false
        next = null
        if (loss == null || secret) forget()
    }

    /** Back to the start: the copies and the draft go. */
    fun forget() {
        val t = translator
        val old = dir
        val before = job
        before?.cancel()
        val draft = saving
        draft?.cancel()
        synchronized(writing) {
            dir = File(drafts, UUID.randomUUID().toString())
            // At once: Android may close PrintJet before the rest is cleared.
            File(old, DRAFT).delete()
        }
        step = Step.START
        work = null
        opening = false
        message = null
        locked = null
        name = null
        from = emptyList()
        reopened = false
        version = null
        pieces = emptyList()
        language = null
        search = ""
        chosen = null
        aiReads = false
        aiCanRead = false
        noText = false
        leaving = false
        next = null
        taken = false
        tab = 0
        list = LazyListState()
        part = emptySet()
        format = Format.PDF
        sources = emptyList()
        waiting.clear()
        readByAi = false
        kept = null
        written = null
        read = null
        attempt = null
        now = null
        translator = null
        behind = emptyList()
        shut = false
        password = false
        outside = false
        into = null
        viewModelScope.launch {
            withContext(Dispatchers.IO) { t?.stop() }
            // It may still be writing there.
            before?.join()
            draft?.join()
            withContext(Dispatchers.IO) { old.deleteRecursively() }
        }
    }

    /** Writes the draft a moment after the last change. */
    private fun keepDraft() {
        saving?.cancel()
        if (secret) return
        val to = dir
        saving = viewModelScope.launch {
            delay(800)
            val shown = translation
            val unfinished = listOf("attempt" to attempt, "now" to now)
            val o = JSONObject().put("from", JSONArray(from.map(Uri::toString))).put("sources", JSONArray(sources.map { it.name })).put("reopened", reopened)
                .put("version", version).put("behind", JSONArray(behind))
                .put("taken", taken).put("chosen", chosen?.code).put("ai", readByAi).put("saved", !unsaved).put("format", format.name)
            withContext(Dispatchers.IO) {
                runCatching {
                    to.mkdirs()
                    o.put("shown", shown.toJson())
                    for ((key, a) in unfinished) if (a != null) o.put(key, Translation(null, a.to, a.pieces).toJson().put("ai", a.ai))
                    val part = File(to, "$DRAFT.part")
                    part.writeText(o.toString())
                    // Not if it was thrown away meanwhile.
                    synchronized(writing) { if (to == dir) part.renameTo(File(to, DRAFT)) }
                }.onFailure { Log.w("PrintJet", "translation's draft not written", it) }
            }
        }
    }

    /** The draft of the last time, when Android closed PrintJet; other leftovers go. */
    private fun restore(): Pair<File, JSONObject>? {
        val left = drafts.listFiles().orEmpty()
        val draft = left.filter { File(it, DRAFT).isFile }.maxByOrNull { File(it, DRAFT).lastModified() }
        left.filter { it != draft }.forEach { it.deleteRecursively() }
        return draft?.let { d -> runCatching { d to JSONObject(File(d, DRAFT).readText()) }.getOrElse { d.deleteRecursively(); null } }
    }

    private fun show(draft: Pair<File, JSONObject>) = runCatching {
        val (folder, o) = draft
        fun list(key: String) = o.getJSONArray(key).let { a -> (0 until a.length()).map(a::getString) }
        val t = Translation.of(o.getJSONObject("shown"))
        dir = folder
        from = list("from").map(Uri::parse)
        // An older draft doesn't say what is behind it.
        behind = if (o.has("behind")) list("behind") else library.sourcesOf(from).map { it.id }
        if (secret) return@runCatching forget()
        name = t.name
        pieces = t.pieces
        language = t.language
        sources = list("sources").map { File(folder, it) }
        reopened = o.getBoolean("reopened")
        version = if (o.has("version")) o.getLong("version") else null
        aiCanRead = sources.any(::hasPages)
        taken = o.getBoolean("taken")
        chosen = Languages.of(o.optString("chosen"))
        readByAi = o.getBoolean("ai")
        format = Format.valueOf(o.getString("format"))
        if (o.getBoolean("saved")) kept = content()
        // What was being translated goes on as if it had been cancelled.
        for (key in listOf("attempt", "now")) o.optJSONObject(key)?.let { a ->
            now = Translation.of(a).let { Attempt(checkNotNull(it.language), a.getBoolean("ai"), it.pieces) }
            settle()
        }
        step = if (language == null) Step.LANGUAGES else Step.RESULT
        aiReads = readByAi
    }.onFailure { Log.w("PrintJet", "translation's draft not read", it); forget() }

    /** The two texts of a translation saved in My files, its unread pages copied to [dir]; null for any other document. */
    private suspend fun saved(doc: Doc, dir: File): Translation? = withContext(Dispatchers.IO) {
        val side = library.side(doc)
        val t = runCatching { Translation.of(JSONObject(File(side, Translation.FILE).readText())) }.getOrNull()?.takeIf { it.language != null } ?: return@withContext null
        for (p in t.pieces) if (p.picture) File(side, pictureName(p.page)).takeIf { it.isFile }?.copyTo(File(dir, pictureName(p.page)), overwrite = true)
        t
    }

    /** The translations saved in My files, the newest first; not those that are hidden there. */
    suspend fun savedOnes(docs: List<Doc>): List<Doc> = withContext(Dispatchers.IO) {
        val tree = library.tree
        docs.filter { !it.isFolder && !tree.isHidden(it) && File(library.side(it), Translation.FILE).isFile }.sortedByDescending { it.changed }
    }

    fun openSaved(doc: Doc) = choose(listOf(library.uriOf(doc)))

    private fun sentence(e: Exception, otherwise: String): String {
        Log.w("PrintJet", "not translated", e)
        // Our own reasons are sentences; a library's message would mean nothing to the user.
        return e.message?.takeIf { (e is AiException || e is IllegalStateException) && it.endsWith(".") } ?: otherwise
    }

    companion object {
        /** About 80 full pages. More takes too long at once, and too much of it could go wrong. */
        const val MOST_TEXT = 200_000
        const val MOST_PICTURES = 50
        private const val RECENT = 4

        /** Long edge of a page's picture: of a larger one the AI would see no more. */
        private const val EDGE = 2200
        private const val DRAFT = "draft.json"
        private const val READING = "Reading the text"
        private const val TRANSLATING = "Translating"
        private const val TOO_BIG = "This document is too big for this phone."
    }
}
