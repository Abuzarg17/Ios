package app.printjet.listen

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.printjet.ToolModel
import app.printjet.ai.AiException
import app.printjet.ai.Claude
import app.printjet.ai.Turn
import app.printjet.docscan.OcrScript
import app.printjet.files.Doc
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.pdftools.LockedPdf
import app.printjet.pdftools.LockedPdfException
import app.printjet.pdftools.PdfPages
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.PdfTools
import app.printjet.pdftools.fit
import app.printjet.scan.ScanImaging
import app.printjet.text.DocText
import app.printjet.text.OwnText
import app.printjet.ui.PageInView
import app.printjet.ui.Shortcut
import app.printjet.ui.Tool
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** What of a document is read aloud. */
enum class Part { TEXT, SUMMARY }

/** What the reader is busy with before it can speak. */
sealed interface Work {
    data object Opening : Work

    /** Reading pictures of text; [percent] never goes down. */
    data class Recognising(val percent: Int) : Work
    data object Summarising : Work
}

/** The document in the reader. */
data class Reading(
    val name: String,
    /** PrintJet's own copy, without its password. */
    val file: File,
    val kind: Kind,
    /** The document in My files it is, if any. */
    val doc: Doc? = null,
    /** That, or those it was made from. */
    val from: List<Doc> = listOfNotNull(doc),
    /** Private: from a document with a PIN or in the Safe, or a password was typed for it. */
    val secret: Boolean = false,
    /** Its text may be kept with [doc]; not if it has a password, or its owner forbids copying from it. */
    val keeps: Boolean = true,
    /** The page that was in view, where reading begins. */
    val start: Int = 0,
    val pageCount: Int = 1,
    val part: Part = Part.TEXT,
    val pages: List<String> = emptyList(),
    /** Only the beginning was read. */
    val more: Boolean = false,
    /** Its text came from pictures, so the kind of writing matters. */
    val recognised: Boolean = false,
    /** Another writing was chosen, and it isn't read in that yet. */
    val wrong: Boolean = false,
    val script: Script? = null,
    val language: Locale = Locale.getDefault(),
    /** By the user, if the one found was wrong. */
    val chosen: Locale? = null,
    val summary: Script? = null,
    /** Where the full text was when the summary was asked for. */
    val place: Int = 0
) {
    val paged: Boolean get() = kind == Kind.PDF || kind == Kind.PICTURE

    /** There are words to read. */
    val hasText: Boolean get() = script?.sentences?.isNotEmpty() == true
}

/**
 * Read aloud: opens a document, gets its text or has a summary written, and gives it to the
 * [Player]. It takes the first 10 pages, or 12,000 characters of a file without
 * pages; the rest when asked ([readAll]). Opened at a later page, it takes 10 more from there.
 */
class ListenModel(app: Application) : AndroidViewModel(app), ToolModel {

    val player = Player.of(app)

    /** The document outlives this model: reading goes on when Android closes the screen behind it. */
    val reading: StateFlow<Reading?> = open

    private val _work = MutableStateFlow<Work?>(null)
    val work: StateFlow<Work?> = _work
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message
    private val _locked = MutableStateFlow<LockedPdf?>(null)
    val locked: StateFlow<LockedPdf?> = _locked

    /** There is nothing to read in the document. */
    private val _empty = MutableStateFlow(false)
    val empty: StateFlow<Boolean> = _empty

    /** What the next [open] is for, when it was asked before (see ui/ListenScreen.kt, rememberListen). */
    var next = Part.TEXT

    private val dir = dir(app)
    private var job: Job? = null
    private var claude: Claude? = null

    /** Where the document that is open, or being opened, is copied to. */
    private var folder: File? = null

    /** The one [locked] is about. */
    private var waiting: Reading? = null

    init {
        // Android closed the screen before there was a text, or this is a new run: the copies are of no use.
        if (open.value?.script == null) {
            open.value = null
            dir.deleteRecursively()
        }
    }

    fun say(text: String?) {
        _message.value = text
    }

    override fun open(files: List<Uri>, shortcut: Shortcut?) {
        val part = next.takeIf { Claude.available } ?: Part.TEXT
        val uri = files.firstOrNull() ?: return
        val page = PageInView.take(uri)
        close()
        val to = File(dir, "doc-${System.nanoTime()}").also { folder = it }
        start(Work.Opening) {
            val library = Library.of(getApplication())
            val doc = withContext(Dispatchers.IO) { library.docAt(uri) }
            val copy = withContext(Dispatchers.IO) { copyIn(uri, to) }
            val kind = Kind.of(copy.extension)
            if (kind !in Tool.LISTEN.takes) {
                to.deleteRecursively()
                error("PrintJet can't read this kind of file aloud. Choose a PDF, a picture, a Word file or a text file.")
            }
            val reading = Reading(copy.nameWithoutExtension, copy, kind, doc, library.sourcesOf(listOf(uri)), secret = library.isPrivate(listOf(uri)), start = page, part = part)
            if (kind == Kind.PDF) openPdf(reading, "") else begin(reading)
        }
    }

    /** The password typed for [locked]. */
    fun unlock(password: String) {
        val r = waiting ?: return
        if (_work.value == null) start(Work.Opening) { openPdf(r, password) }
    }

    private suspend fun openPdf(reading: Reading, password: String) {
        val to = File(reading.file.parentFile, "open.pdf")
        try {
            var keeps = password.isEmpty()
            val pages = withContext(Dispatchers.IO) {
                PdfTools.init(getApplication())
                try {
                    PdfTools.unlock(reading.file, to, password, reading = true)
                } catch (e: IllegalStateException) {
                    // Its owner forbids copying from it. That is no reason not to read it aloud, but its text stays here.
                    keeps = false
                    PdfTools.unlock(reading.file, to, password, aloud = true)
                }
            }
            waiting = null
            _locked.value = null
            begin(reading.copy(file = to, pageCount = pages, secret = reading.secret || password.isNotEmpty(), keeps = keeps, start = reading.start.coerceIn(0, pages - 1)))
        } catch (e: LockedPdfException) {
            waiting = reading
            _locked.value = LockedPdf(reading.name, reading.file, e.wrong)
        } catch (e: Exception) {
            _locked.value = null
            throw e
        }
    }

    private suspend fun begin(reading: Reading) {
        open.value = reading
        read(reading, all = false)
        if (_empty.value) return
        if (reading.part == Part.SUMMARY) summarise() else play()
    }

    /** Gets the text; [anew]: in the writing that was chosen now, whatever was found before. */
    private suspend fun read(reading: Reading, all: Boolean, anew: Boolean = false) {
        val library = Library.of(getApplication())
        val doc = reading.doc?.takeIf { reading.keeps }
        val most = if (all || !reading.paged) Int.MAX_VALUE else reading.start + MOST_PAGES
        val known = if (anew || doc == null) null else withContext(Dispatchers.IO) { DocText.known(library, doc) }?.takeIf { it.any(String::isNotBlank) }
        val read: List<String>
        val recognised: Boolean
        if (known != null) {
            read = known
            recognised = reading.kind == Kind.PDF && doc?.scanned != true && withContext(Dispatchers.IO) {
                DocText.layout(library, doc!!).ifEmpty { OwnText.of(reading.file, MOST_PAGES) }.any { it.isFromPicture() }
            }
        } else {
            val found = PageTexts(getApplication(), reading, doc).read(most, anew) { done, of ->
                if (done < of) {
                    val percent = done * 100 / of
                    _work.update { w -> if (w is Work.Recognising) Work.Recognising(maxOf(w.percent, percent)) else if (w == null) null else Work.Recognising(percent) }
                }
            }
            read = found.map { it?.text.orEmpty() }
            recognised = found.any { it.isFromPicture() }
        }
        val pages = if (all) read else if (reading.paged) read.take(most) else listOf(read.joinToString("\n").beginning())
        val more = if (reading.paged) pages.size < reading.pageCount else !all && read.sumOf { it.length + 1 } - 1 > MOST_CHARACTERS
        val (language, script) = withContext(Dispatchers.Default) {
            val language = Languages.of(pages.joinToString("\n")) ?: Locale.getDefault()
            language to Script.of(pages, language)
        }
        _empty.value = script.sentences.isEmpty()
        open.value = open.value?.let {
            it.copy(
                pages = pages, more = more, recognised = recognised || reading.kind == Kind.PICTURE || reading.doc?.scanned == true, wrong = false,
                script = script, language = language, summary = null,
                // The rest was added behind what is being read; otherwise it begins at the page that was in view.
                place = if (it.hasText && !anew) it.place else script.sentences.firstOrNull { s -> s.page >= reading.start }?.takeIf { reading.start > 0 }?.start ?: 0
            )
        }
    }

    /** The first 12,000 characters, not in the middle of a word. */
    private fun String.beginning(): String =
        if (length <= MOST_CHARACTERS) this else take(MOST_CHARACTERS).let { cut -> cut.take(cut.indexOfLast(Char::isWhitespace).takeIf { it > MOST_CHARACTERS / 2 } ?: cut.length) }

    /** All pages, going on where it is. */
    fun readAll() {
        val r = open.value ?: return
        if (_work.value != null || !r.more) return
        start(Work.Opening) {
            read(r, all = true, anew = r.wrong)
            val now = open.value ?: return@start
            val script = now.script ?: return@start
            if (r.part == Part.SUMMARY) summarise() else if (player.now.value != null) player.extend(script) else if (!_empty.value) play()
        }
    }

    /** Recognised as the wrong kind of writing: once more. Also in the one that was chosen already: it may have failed. */
    fun recogniseAs(script: OcrScript) {
        val r = open.value ?: return
        OcrScript.choose(getApplication(), script)
        open.value = r.copy(wrong = true)
        readAnew()
    }

    private fun readAnew() {
        val r = open.value ?: return
        _empty.value = false
        player.close()
        start(Work.Recognising(0)) {
            read(r, all = !r.more && r.pages.size > r.start + MOST_PAGES, anew = true)
            if (!_empty.value) if (r.part == Part.SUMMARY) summarise() else play()
        }
    }

    /** The full text or the summary, from the tabs. */
    fun choose(part: Part) {
        val r = open.value ?: return
        if (r.part == part || r.script == null || _work.value.let { it != null && it != Work.Summarising }) return
        if (r.wrong) {
            open.value = r.copy(part = part)
            readAnew()
        } else if (part == Part.SUMMARY) {
            open.value = r.copy(part = part, place = player.now.value?.takeIf { it.status != Status.ENDED }?.place ?: 0)
            start(Work.Summarising) { summarise() }
        } else {
            stopWork()
            // That the summary didn't come doesn't matter any more.
            _message.value = null
            open.value = r.copy(part = part)
            play()
        }
    }

    /** The round button. */
    fun playOrPause() {
        val now = player.now.value
        val r = open.value ?: return
        when {
            now?.isOn == true -> player.pause()
            now != null -> player.play()
            _work.value != null -> Unit
            // The text couldn't be read, or the summary didn't come: once more.
            r.wrong -> readAnew()
            !r.hasText -> start(Work.Opening) { begin(r) }
            r.part == Part.SUMMARY -> start(Work.Summarising) { summarise() }
            else -> play()
        }
    }

    fun speakIn(language: Locale) {
        open.value = open.value?.copy(chosen = language)
        player.language(language)
    }

    /** Stops getting text; what there is stays. */
    fun cancelWork() = stopWork()

    private fun play() {
        val r = open.value ?: return
        val script = (if (r.part == Part.SUMMARY) r.summary else r.script) ?: return
        val language = r.chosen ?: (if (r.part == Part.SUMMARY) Languages.of(script.text) else null) ?: r.language
        player.load(title(r), script, language, if (r.part == Part.TEXT) r.place else 0)
        player.play()
    }

    /** On the lock screen everybody can see it: nothing of a document with a PIN or a password. */
    private fun title(r: Reading): String = if (isPrivate(r)) "PrintJet" else r.name

    private fun isPrivate(r: Reading): Boolean = r.secret || Library.of(getApplication()).tree.let { tree -> r.from.any { tree.isPrivate(tree[it.id] ?: it) } }

    /** Has the text read so far summarised by the AI, or takes the summary kept with the document. */
    private suspend fun summarise() {
        val r = open.value ?: return
        if (r.summary == null) {
            player.close()
            _work.value = Work.Summarising
            val text = r.pages.joinToString("\n\n").trim()
            val library = Library.of(getApplication())
            val kept = r.doc?.takeIf { r.keeps }?.let { File(library.side(it), "summary.json") }
            val hash = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
            val asked = Claude.create()
            claude = asked
            val summary = try {
                withContext(Dispatchers.IO) {
                    kept?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }?.takeIf { it.optString("of") == hash }?.getString("text")
                        ?: asked.ask(listOf(Turn(true, "$SUMMARISE\n\n<document>\n$text\n</document>"))) {}.also { answer ->
                            // Stopped: it isn't complete. The document may be gone by now.
                            ensureActive()
                            if (kept != null && answer.isNotBlank() && library.tree[r.doc!!.id] != null) runCatching {
                                kept.parentFile?.mkdirs()
                                kept.writeText(JSONObject().put("of", hash).put("text", answer).toString())
                            }
                        }
                }
            } finally {
                // Answered or failed: nothing to stop any more.
                if (claude === asked) claude = null
            }
            // The voice would say "asterisk".
            val script = Script.of(listOf(summary.replace(Regex("(?m)^#+ |[*`]"), "")), Languages.of(summary) ?: r.language)
            check(script.sentences.isNotEmpty()) { "The AI gave no summary. Try again." }
            open.value = open.value?.copy(summary = script)
        }
        play()
    }

    /** One thing at a time; what is shown is set from the main thread, and only while the reader is open. */
    private fun start(what: Work, block: suspend CoroutineScope.() -> Unit) {
        stopWork()
        _work.value = what
        _message.value = null
        player.prepare(::stopWork)
        job = viewModelScope.launch(Dispatchers.Main.immediate) {
            try {
                block()
            } catch (e: Exception) {
                ensureActive()
                Log.w("PrintJet", "not read aloud", e)
                // Our own reasons are sentences; a library's message would mean nothing to the user.
                _message.value = e.message?.takeIf { (e is AiException || e is IllegalStateException) && it.endsWith(".") }
                    ?: if (_work.value is Work.Recognising) DocText.NOT_READ
                    else "This file can't be read. It may be damaged."
            } catch (e: OutOfMemoryError) {
                ensureActive()
                _message.value = "This document is too big for this phone."
            }
            _work.value = null
            player.prepared()
        }
    }

    private fun stopWork() {
        job?.cancel()
        job = null
        _work.value = null
        player.prepared()
        // Closing a connection can block, and Android forbids network work on the main thread.
        claude?.let { c -> Thread { c.stop() }.start() }
        claude = null
    }

    override fun close() {
        val before = job
        stopWork()
        player.close()
        _message.value = null
        _locked.value = null
        waiting = null
        _empty.value = false
        open.value = null
        next = Part.TEXT
        val old = dir.listFiles().orEmpty().toList() + listOfNotNull(folder)
        folder = null
        tidy.launch {
            // It can be in the middle of copying a file that another app takes its time to give.
            before?.join()
            drawing.withLock { closePages() }
            old.forEach { it.deleteRecursively() }
        }
    }

    private fun copyIn(uri: Uri, folder: File): File {
        val app = getApplication<Application>()
        val name = (runCatching {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')).orEmpty().replace(Regex("[/\\\\\\u0000]"), " ").trim()
        val extension = name.substringAfterLast('.', "").lowercase().takeIf { Kind.of(it) != Kind.OTHER }
        val type = extension ?: app.contentResolver.getType(uri)?.let { if (it == "text/plain") "txt" else MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
        val title = Library.clean(if (extension == null) name else name.dropLast(extension.length + 1)).ifEmpty { "Document" }
        folder.mkdirs()
        val to = File(folder, if (type == null) title else "$title.$type")
        try {
            val input = app.contentResolver.openInputStream(uri) ?: error("This file can't be opened.")
            input.use { i -> FileOutputStream(to).use { o -> i.copyTo(o) } }
        } catch (e: Exception) {
            folder.deleteRecursively()
            throw if (e is IllegalStateException) e else IllegalStateException("This file can't be opened. It may have been moved or deleted.", e)
        }
        return to
    }

    private val drawing = Mutex()
    private var drawn: Pair<File, PdfPages>? = null

    /** A picture of a page, to look at while listening; [large] once it is enlarged. Null if it can't be drawn. */
    suspend fun picture(page: Int, large: Boolean = false): Bitmap? = drawing.withLock {
        val r = open.value ?: return null
        withContext(Dispatchers.IO) {
            try {
                if (r.kind == Kind.PICTURE) ScanImaging.decodeUpright(r.file, PAGE_EDGE * 2)
                else (drawn?.takeIf { it.first == r.file }?.second ?: run {
                    closePages()
                    PdfPictures.open(r.file).also { drawn = r.file to it }
                }).fit(page, if (large) PAGE_EDGE * 2 else PAGE_EDGE)
            } catch (e: Exception) {
                Log.w("PrintJet", "page not drawn", e)
                null
            } catch (e: OutOfMemoryError) {
                null
            }
        }
    }

    private fun closePages() {
        runCatching { drawn?.second?.close() }
        drawn = null
    }

    /** Not the player and the document: Android may have closed only the screen. */
    override fun onCleared() {
        stopWork()
        // Paused for good, a private document isn't to be found by whoever comes next.
        if (!ListenService.running && open.value?.let(::isPrivate) == true) forget(getApplication())
        // Not under a page that is being drawn.
        if (drawing.tryLock()) closePages()
    }

    companion object {
        internal const val MOST_PAGES = 10
        internal const val MOST_CHARACTERS = 12_000
        private const val PAGE_EDGE = 1400

        private val open = MutableStateFlow<Reading?>(null)

        /** Clearing up goes on without a screen. */
        private val tidy = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        private fun dir(context: Context) = File(context.cacheDir, "listen")

        /** PrintJet was swiped away: nothing of the document stays, neither in memory nor its copy. */
        internal fun forget(context: Context) {
            val player = Player.of(context)
            player.preparing.value?.invoke()
            player.close()
            open.value = null
            // Only what is there now: the next document may be opened before it is gone.
            val old = dir(context).listFiles().orEmpty()
            tidy.launch { old.forEach { it.deleteRecursively() } }
        }

        /** For tests: each has an application of its own. */
        internal fun reset() {
            Player.reset()
            open.value = null
        }

        internal const val SUMMARISE =
            "Summarise the document below so that it can be read aloud. Write in the document's own language. " +
                "Begin with what it is and what matters most in it, such as amounts, dates and what somebody has to do; then the rest, shortly. " +
                "Whole sentences in short paragraphs, at most 250 words, fewer for a short document. " +
                "No headings, lists, tables, symbols, Markdown or remarks of your own: the voice would read them out."
    }
}
