package app.printjet.text

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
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
import app.printjet.ai.Claude
import app.printjet.convert.Format
import app.printjet.files.Doc
import app.printjet.files.DocNames
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.markup.MarkupModel
import app.printjet.pdftools.LockedPdf
import app.printjet.pdftools.LockedPdfException
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.PdfTools
import app.printjet.pdftools.PdfTraits
import app.printjet.pdftools.fit
import app.printjet.scan.DocFilter
import app.printjet.scan.JpegInfo
import app.printjet.scan.PageStore
import app.printjet.scan.ScanImaging
import app.printjet.ui.PageInView
import app.printjet.ui.Shortcut
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * The document that is open: always a PDF of PrintJet's own, whatever was chosen, without a
 * password. [files] are what it was made from. [long]: the longer side of the picture on each
 * page, in pixels, or 0 for a page of a PDF.
 */
data class TextWork(
    val name: String, val file: File, val pages: Int, val files: List<Uri>, val long: List<Int>,
    /** A password was typed for one of the files: nothing of it is kept, and what is saved has none. */
    val typed: Boolean = false,
    /** Whether the owner of each PDF allows changing it. */
    val mayChange: Boolean = true,
    /** Which version of the document of My files it is (Doc.changed); null if it isn't one. */
    val version: Long? = null,
    /** The page to begin with. */
    val first: Int = 0
) {
    /** The one file it was made from, if it was one. */
    val from: Uri? get() = files.singleOrNull()
}

/** Where the reading stands: [page] is the one being read, counted from 1; [done] of [of] pages are finished. */
data class Reading(val page: Int, val pages: Int, val done: Int, val of: Int, val ai: Boolean) {
    val percent get() = done * 100 / of.coerceAtLeast(1)

    /** Long enough to leave PrintJet meanwhile: the phone reads a page in a moment, Claude can take a minute. */
    val isLong get() = of > 1 || ai
}

/** What can be saved: the pages themselves with the text in them, or the text as a document of its own. */
enum class TextFormat(val label: String, val hint: String, val format: Format) {
    PAGES("Pages", "As they are, with text you can search.", Format.PDF),
    PDF("Text as PDF", "Only the text, on new pages.", Format.PDF),
    WORD("Word", "Only the text, to go on writing.", Format.WORD),
    TEXT("Text file", "Only the letters.", Format.TEXT)
}

/** The pages with their handwriting typed; [pages] is their text. */
data class Converted(val file: File, val pages: List<TextPage?>)

/** Get text: the text of a photo or a PDF, to correct, copy and save, and the details in it. */
class TextModel(app: Application) : AndroidViewModel(app), ToolModel {

    private val dir = File(app.noBackupFilesDir, "text")
    private val prefs = app.getSharedPreferences("printjet-text", 0)
    private val library = Library.of(app)

    /** What was opened, as long as a draft may be kept of it: not of private documents. Null if not. */
    private var draftOf: List<Uri>? = null

    private val _work = MutableStateFlow<TextWork?>(null)
    val work: StateFlow<TextWork?> = _work

    /** The text as it stands on the screen; null for a page that isn't read. */
    private val _pages = MutableStateFlow<List<TextPage?>>(emptyList())
    val pages: StateFlow<List<TextPage?>> = _pages

    /** The same for the fields: a flow reaches the screen a moment late, and letters typed meanwhile would be lost. */
    var shown: List<TextPage?> by mutableStateOf(emptyList())
        private set

    private fun set(pages: List<TextPage?>) {
        shown = pages
        _pages.value = pages
    }

    /** The same without corrections: this is what is kept with the document until they are saved. */
    private var read: List<TextPage?> = emptyList()

    private val _reading = MutableStateFlow<Reading?>(null)
    val reading: StateFlow<Reading?> = _reading

    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = _busy

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message

    private val _locked = MutableStateFlow<LockedPdf?>(null)
    val locked: StateFlow<LockedPdf?> = _locked

    /** One choice for all tools: it can also change while this one is open. */
    val languages: StateFlow<Languages> = Languages.now(app)

    private val _details = MutableStateFlow<List<Detail>>(emptyList())
    val details: StateFlow<List<Detail>> = _details

    /** Names and businesses, once the AI was asked for them. */
    private val _names = MutableStateFlow<List<Detail>?>(null)
    val names: StateFlow<List<Detail>?> = _names

    /** What was last saved outside PrintJet. */
    private var safe: List<TextPage?> = emptyList()

    /** What the last file from [make] holds of the pages' text. */
    private var written: List<TextPage?> = emptyList()

    /** What else than corrections is saved nowhere: a sentence for the user. */
    private var onlyHere: String? = null

    /** There are corrections that weren't saved. */
    private val _changed = MutableStateFlow(false)
    val changed: StateFlow<Boolean> = _changed

    private val _canUndo = MutableStateFlow(false)
    val canUndo: StateFlow<Boolean> = _canUndo
    private val _canRedo = MutableStateFlow(false)
    val canRedo: StateFlow<Boolean> = _canRedo

    /** The pages can only be read by the AI: these wait until the user agrees to send them. */
    private val _askAi = MutableStateFlow<List<Int>?>(null)
    val askAi: StateFlow<List<Int>?> = _askAi

    /** Handwriting was found: type it, or keep it? */
    private val _askTyped = MutableStateFlow(false)
    val askTyped: StateFlow<Boolean> = _askTyped

    private val _converted = MutableStateFlow<Converted?>(null)
    val converted: StateFlow<Converted?> = _converted

    /** After the first success: whether new documents may be read in the background. */
    private val _offer = MutableStateFlow(false)
    val offer: StateFlow<Boolean> = _offer

    private val _showPage = MutableStateFlow(true)
    val showPage: StateFlow<Boolean> = _showPage

    /** One opening or clearing up after the other: each ends before the next begins, also if it was cancelled. */
    private val turn = Mutex()
    private var opening: Job? = null
    private var job: Job? = null

    fun say(text: String?) {
        _message.value = text
    }

    // Opening

    override fun open(files: List<Uri>, shortcut: Shortcut?) {
        if (files.isNotEmpty()) start(files, emptyMap())
    }

    /** Photos that were just taken for this: they are nowhere else. */
    fun openPhotos(files: List<File>) = start(files.map(Uri::fromFile), emptyMap(), taken = true)

    private fun start(files: List<Uri>, passwords: Map<Uri, String>, taken: Boolean = false, first: Int = PageInView.take(files.singleOrNull())) {
        stop()
        opening?.cancel()
        _message.value = null
        _busy.value = OPENING
        opening = viewModelScope.launch {
            turn.withLock {
                _busy.value = OPENING
                try {
                    forget()
                    val version = library.docAt(files.singleOrNull())?.changed
                    val made = withContext(Dispatchers.IO) { copyIn(files, passwords) }.copy(version = version, first = first)
                    // Whoever opened the tool next would see it without the PIN or the password.
                    draftOf = files.takeUnless { made.typed || library.isPrivate(it) }
                    if (taken) onlyHere = "The photo is saved nowhere else."
                    begin(made)
                } catch (e: Locked) {
                    waiting = Triple(files, passwords, first)
                    _locked.value = LockedPdf(e.name, File(e.uri.toString()), e.wrong, e.uri)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Left meanwhile: nobody waits for this any more.
                    currentCoroutineContext().ensureActive()
                    Log.w("PrintJet", "not opened for its text", e)
                    _message.value = sentence(e, "This file can't be read. It may be damaged, or not a picture or PDF.")
                } catch (e: OutOfMemoryError) {
                    currentCoroutineContext().ensureActive()
                    _message.value = "This file is too big for this phone."
                } finally {
                    _busy.value = null
                    // Pictures that came for this were handed over (ui/Pictures.kt).
                    withContext(NonCancellable + Dispatchers.IO) { files.filter(::isHandedOver).forEach { File(it.path!!).delete() } }
                }
            }
        }
    }

    private fun isHandedOver(uri: Uri) = uri.scheme == "file" && File(uri.path!!).parentFile == File(getApplication<Application>().cacheDir, "pictures")

    private class Locked(val uri: Uri, val name: String, val wrong: Boolean) : Exception()

    /** The files, the passwords typed so far, and the page to begin with. */
    private var waiting: Triple<List<Uri>, Map<Uri, String>, Int>? = null

    /** The password typed for [locked]. */
    fun unlock(password: String) {
        val uri = _locked.value?.from ?: return
        val (files, passwords, first) = waiting ?: return
        _locked.value = null
        start(files, passwords + (uri to password), first = first)
    }

    fun skipLocked() {
        _locked.value = null
        waiting = null
    }

    private suspend fun copyIn(files: List<Uri>, passwords: Map<Uri, String>): TextWork {
        val app = getApplication<Application>()
        PdfTools.init(app)
        val place = File(dir, UUID.randomUUID().toString()).apply { mkdirs() }
        val long = ArrayList<Int>()
        var mayChange = true
        val parts = files.mapIndexed { i, uri ->
            currentCoroutineContext().ensureActive()
            val copy = File(place, "in$i")
            val part = File(place, "part$i.pdf")
            (app.contentResolver.openInputStream(uri) ?: error("This file can't be opened.")).use { from -> copy.outputStream().use { from.copyTo(it) } }
            if (isPdf(copy)) try {
                val password = passwords[uri].orEmpty()
                val pages = try {
                    PdfTools.unlock(copy, part, password)
                } catch (e: IllegalStateException) {
                    // Its owner forbids changing it. Taking the text out may still be allowed.
                    mayChange = false
                    PdfTools.unlock(copy, part, password, reading = true)
                }
                repeat(pages) { long += 0 }
            } catch (e: LockedPdfException) {
                throw Locked(uri, nameOf(uri), e.wrong)
            } else long += pictureAsPdf(copy, part)
            copy.delete()
            part
        }
        val all = File(place, "work.pdf")
        if (parts.size == 1) check(parts[0].renameTo(all)) else {
            PdfTools.merge(parts, all)
            parts.forEach { it.delete() }
        }
        val name = if (isHandedOver(files[0])) DocNames.next(app) else nameOf(files[0])
        return TextWork(name, all, long.size, files, long, passwords.isNotEmpty(), mayChange)
    }

    private fun isPdf(f: File) = f.inputStream().use { s -> ByteArray(1024).let { b -> String(b, 0, s.read(b).coerceAtLeast(0), Charsets.ISO_8859_1).contains("%PDF-") } }

    /** The picture [from] as a PDF of one page, as long as A4; returns its longer side in pixels. */
    private fun pictureAsPdf(from: File, to: File): Int {
        val store = PageStore(File(to.parentFile, "picture").apply { deleteRecursively(); mkdirs() })
        try {
            val copy = store.newFile().also { from.copyTo(it) }
            val page = runCatching { ScanImaging.addPicture(store, copy, 0) }.getOrElse { error("This picture can't be read.") }
            val long = JpegInfo.read(page.file)?.let { maxOf(it.width, it.height) } ?: error("This picture can't be read.")
            // The page takes the picture's shape: nothing white around it.
            ScanImaging.writePdf(listOf(page.copy(dpi = (long / LONG_INCHES).roundToInt().coerceAtLeast(1))), to, DocFilter.Mode.ORIGINAL, Paper.A4)
            return long
        } finally {
            store.dir.deleteRecursively()
        }
    }

    /** The file's name without its ending, as a file of ours can have it: other apps allow signs that can't be in one. */
    private fun nameOf(uri: Uri): String = (runCatching {
        getApplication<Application>().contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/').orEmpty()).let { Library.clean(it.replace(ENDING, "")) }

    /** The document of My files that is open, as long as it is still the same: another tool can have changed it. */
    fun doc(): Doc? = _work.value?.let { w -> library.docAt(w.from)?.takeIf { it.changed == w.version } }

    private suspend fun begin(made: TextWork) {
        val known = withContext(Dispatchers.IO) {
            val doc = library.docAt(made.from)
            // An older version kept the text of locked documents, too.
            if (doc != null && made.typed) DocText.forget(library.side(doc))
            val before = doc?.let { DocText.layout(library, it) }.orEmpty().takeIf { it.size == made.pages }
            val job = currentCoroutineContext()
            val own = if (before != null && before.none { it == null }) emptyList()
            else with(DocText) { OwnText.of(made.file) { job.ensureActive() }.map { p -> p?.takeIf { it.hasOwn() } } }
            List(made.pages) { before?.get(it) ?: own.getOrNull(it) }
        }
        signed = withContext(Dispatchers.IO) { library.docAt(made.from)?.takeIf { it.kind == Kind.PDF }?.let { PdfTools.isSigned(library.fileOf(it)) } == true }
        read = known
        _work.value = made
        set(known)
        keepRead()
        arrive()
    }

    /** The document is on the screen, newly opened or come back: what goes with it. */
    private suspend fun arrive() {
        _showPage.value = withContext(Dispatchers.IO) { doc()?.let { !File(library.side(it), HIDDEN).exists() } } ?: true
        readRest()
    }

    // Reading

    /** Reads the pages that have no text yet, and the pictures beside little text; not where that was corrected already. */
    fun readRest() {
        val missing = read.indices.filter { i -> read[i].let { it == null || it.pictureRead == false && it == _pages.value.getOrNull(i) } }
        if (missing.isEmpty()) return
        if (languages.value.needsAi) wantAi(missing) else recognize(missing)
    }

    /** The pages that are pictures of text, or have one. The others bring their text with them: nothing reads it better. */
    fun pictures(): List<Int> = read.indices.filter { i -> read[i].let { it?.source != TextSource.SEEN || it.pictureRead != null } }

    /** Reads them again; what is there stays until its page is done. */
    fun readAgain() {
        if (languages.value.needsAi) wantAi(pictures()) else recognize(pictures())
    }

    /** Whether one of these pages was corrected since it was read: reading it again loses that. */
    fun corrected(which: List<Int>): Boolean = which.any { _pages.value.getOrNull(it) != read.getOrNull(it) }

    fun choose(new: Languages) {
        if (new == languages.value) return
        Languages.choose(getApplication(), new)
        val again = if (_work.value == null) emptyList() else pictures()
        if (again.isEmpty()) return
        if (new.needsAi) return wantAi(again)
        // Read in the wrong language, it is of no use. What a page brings itself is right.
        clearHistory()
        val own = read.map { p -> p?.takeIf { it.source == TextSource.SEEN }?.copy(pictureRead = false) }
        read = read.mapIndexed { i, p -> if (i in again) own[i] else p }
        show(_pages.value.mapIndexed { i, p -> if (i in again) own[i] else p })
        recognize(again)
    }

    /** The AI is to read these pages: asks first, as they are sent. */
    fun wantAi(which: List<Int>) {
        if (which.isEmpty()) return
        // Still chosen from a version with AI. In this one the pages would be sent for nothing.
        if (!Claude.available) {
            val them = languages.value.chosen.filter { it.needsAi }.joinToString(" and ") { it.english }
            return say("$them can't be read in this version. Choose another language.")
        }
        _askAi.value = which
    }

    fun answerAi(yes: Boolean) {
        val which = _askAi.value ?: return
        _askAi.value = null
        if (yes) recognize(which, ai = true)
    }

    /** Counts the readings: one that was stopped still finishes its page, and by then the next may be under way. */
    private var readings = 0

    private fun recognize(which: List<Int>, ai: Boolean = false) {
        val work = _work.value ?: return
        if (which.isEmpty() || _reading.value != null) return
        _message.value = null
        val app = getApplication<Application>()
        val before = job
        val number = ++readings
        _reading.value = Reading(which[0] + 1, work.pages, 0, which.size, ai)
        ReadingService.show(app, _reading)
        job = viewModelScope.launch {
            val failed = ArrayList<Int>()
            try {
                // Even if this one is stopped meanwhile: who waits for it waits for all of them, so only one reads at a time.
                withContext(NonCancellable) { before?.join() }
                withContext(Dispatchers.IO) {
                    val reader = DocText.PageReader(languages.value.script)
                    PdfPictures.open(work.file).use { pictures ->
                        which.forEachIndexed { i, n ->
                            // On the main thread, as stopping is: afterwards nothing says any more that it goes on.
                            withContext(Dispatchers.Main.immediate) { _reading.value = Reading(n + 1, work.pages, i, which.size, ai) }
                            val edge = work.long[n].let { if (it == 0) DocText.EDGE else DocText.edgeFor(it) }
                            try {
                                val picture = try { pictures.fit(n, edge) } catch (e: OutOfMemoryError) { pictures.fit(n, DocText.EDGE / 2) }
                                val page = if (ai) AiReader.page(picture, languages.value, File(work.file.parentFile, "ai")) else reader.read(picture)
                                currentCoroutineContext().ensureActive()
                                withContext(Dispatchers.Main.immediate) { arrived(n, page, ai) }
                                keepRead()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: AiException) {
                                // The connection or the account: the next page would meet the same problem.
                                if (!e.thisOnly) throw e
                                failed += n
                            } catch (e: Exception) {
                                Log.w("PrintJet", "page ${n + 1} not read", e)
                                failed += n
                            } catch (e: OutOfMemoryError) {
                                failed += n
                            }
                        }
                    }
                }
                finished(which, failed, ai)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("PrintJet", "reading ended", e)
                _message.value = sentence(e, "The pages can't be shown, so they can't be read.")
            } finally {
                if (number == readings) _reading.value = null
            }
        }
    }

    /** Page [n] was read: it takes the place of what was there. Its corrections go; those of other pages can still be undone. */
    private fun arrived(n: Int, page: TextPage, ai: Boolean) {
        if (n !in read.indices) return
        val own = read[n]?.takeIf { it.source == TextSource.SEEN }
        val new = when {
            own == null -> page
            own.pictureRead != null && LittleText.isMore(LittleText.letters(page.text), LittleText.letters(own.text)) -> page
            // The AI looked at a page of a PDF: its own text is still what can be seen there.
            own.pictureRead == null || page.handwritten -> page.copy(source = TextSource.SEEN)
            else -> own.copy(pictureRead = true)
        }
        fun List<TextPage?>.withNew() = toMutableList().also { it[n] = new }
        read = read.withNew()
        set(_pages.value.withNew())
        _names.value = null
        if (ai && (doc() == null || _work.value?.typed == true) && onlyHere == null) onlyHere = "The text that Claude read is saved nowhere else."
        // Steps that only changed this page do nothing any more.
        val before = undo.map { it.copy(before = it.before.withNew()) }
        undo.clear()
        before.filterIndexedTo(undo) { i, s -> s.before != (before.getOrNull(i + 1)?.before ?: _pages.value) }
        redo.clear()
        mark()
    }

    private fun finished(which: List<Int>, failed: List<Int>, ai: Boolean) {
        val found = which.count { !read[it]?.text.isNullOrBlank() }
        when {
            failed.size == which.size -> _message.value = if (!ai) DocText.NOT_READ else if (which.size == 1) "Claude couldn't read page ${which[0] + 1}. Try again." else "Claude couldn't read these pages. Try again."
            failed.isNotEmpty() -> _message.value = (if (failed.size == 1) "Page ${failed[0] + 1} couldn't be read." else "Pages ${failed.joinToString { "${it + 1}" }} couldn't be read.") + " The others are here."
            found == 0 && read.all { it?.text.isNullOrBlank() } -> _message.value = "No text was found. If there is some, choose its language."
        }
        if (ai && canType() && which.any { read[it]?.handwritten == true }) _askTyped.value = true
        else if (found > 0 && !BackgroundReading.isOn(getApplication()) && !prefs.getBoolean("offered", false)) _offer.value = true
    }

    /** Stops the reading, the typing or the making of a file; what is done stays, and the other pages count as not read. */
    fun stop() {
        job?.cancel()
        making?.cancel()
        // The phone's reader can't be interrupted, but nobody has to wait for the end of its page.
        _reading.value = null
    }

    /** Beside a document that needs its password, its text would be open to everybody. */
    private suspend fun keepRead() = withContext(NonCancellable + Dispatchers.IO) { if (_work.value?.typed == false) doc()?.let { DocText.keepLayout(library, it, read) } }

    fun answerOffer(yes: Boolean) {
        _offer.value = false
        prefs.edit().putBoolean("offered", true).apply()
        if (yes) BackgroundReading.set(getApplication(), true)
    }

    // Handwriting

    /** Whether there is handwriting that can be typed on its page. */
    fun canType(): Boolean = _work.value?.mayChange == true && _pages.value.any { it?.handwritten == true }

    fun wantTyped() {
        _askTyped.value = true
    }

    fun answerTyped(yes: Boolean) {
        _askTyped.value = false
        if (yes) type()
    }

    private fun type() {
        val work = _work.value ?: return
        val pages = _pages.value
        job = viewModelScope.launch {
            val out = File(work.file.parentFile, "typed.pdf")
            _busy.value = "Converting"
            try {
                withContext(Dispatchers.IO) {
                    val job = currentCoroutineContext()
                    TypedPages.write(work.file, out, pages) { done, of ->
                        job.ensureActive()
                        _busy.value = "Converting page ${done + 1} of $of"
                    }
                    job.ensureActive()
                }
                _converted.value = Converted(out, pages)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("PrintJet", "handwriting not typed", e)
                _message.value = "The handwriting couldn't be converted. The text is still here."
            } catch (e: OutOfMemoryError) {
                _message.value = "These pages are too big for this phone. The text is still here."
            } finally {
                _busy.value = null
            }
        }
    }

    /** Leaves the converted pages; the text stays. */
    fun dropConverted() {
        val file = _converted.value?.file ?: return
        _converted.value = null
        viewModelScope.launch { drawing.withLock { closePages() }; withContext(Dispatchers.IO) { file.delete() } }
    }

    // Correcting

    private data class Step(val before: List<TextPage?>, val what: Any?, val at: Long)

    private val undo = ArrayDeque<Step>()
    private val redo = ArrayDeque<List<TextPage?>>()

    /**
     * Changes page [n]. Changes of the same thing ([what]) shortly after each other are undone
     * together, so that typing doesn't go back letter by letter.
     */
    fun edit(n: Int, what: Any? = null, by: (TextPage) -> TextPage) {
        val old = _pages.value.getOrNull(n) ?: return
        val new = by(old)
        if (new == old || _reading.value != null) return
        val now = SystemClock.uptimeMillis()
        val last = undo.lastOrNull()
        if (what != null && last != null && last.what == n to what && now - last.at < TYPING) undo[undo.lastIndex] = last.copy(at = now)
        else undo += Step(_pages.value, what?.let { n to it }, now)
        while (undo.size > MOST_STEPS) undo.removeFirst()
        redo.clear()
        show(_pages.value.toMutableList().also { it[n] = new })
    }

    /** Takes the last change back. Returns the page it was on: another one may be on the screen. */
    fun undo(): Int? {
        val step = undo.removeLastOrNull() ?: return null
        redo += _pages.value
        return goTo(step.before)
    }

    /** Makes the change again that was taken back last. Returns its page. */
    fun redo(): Int? {
        val next = redo.removeLastOrNull() ?: return null
        undo += Step(_pages.value, null, 0)
        return goTo(next)
    }

    private fun goTo(pages: List<TextPage?>): Int? {
        val before = _pages.value
        show(pages)
        return pages.indices.firstOrNull { pages[it] != before.getOrNull(it) }
    }

    private fun show(pages: List<TextPage?>) {
        set(pages)
        mark()
    }

    private fun mark() {
        val now = _pages.value
        _changed.value = now.indices.any { now[it] != read.getOrNull(it) && now[it] != safe.getOrNull(it) }
        _canUndo.value = undo.isNotEmpty()
        _canRedo.value = redo.isNotEmpty()
    }

    private fun clearHistory() {
        undo.clear()
        redo.clear()
        mark()
    }

    /** Whether the page's picture stands over its text; remembered with a document of My files. */
    fun setShowPage(on: Boolean) {
        _showPage.value = on
        val doc = doc() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val mark = File(library.side(doc), HIDDEN)
            if (on) mark.delete() else runCatching { mark.parentFile?.mkdirs(); mark.createNewFile() }
        }
    }

    fun findNames() {
        val text = _pages.value.joined()
        if (_busy.value != null || text.isBlank() || !Claude.available) return
        job = viewModelScope.launch {
            _busy.value = "Looking for names"
            try {
                _names.value = AiReader.names(text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _message.value = sentence(e, "The names couldn't be found. Try again.")
            } finally {
                _busy.value = null
            }
        }
    }

    // Saving

    /** Kept beside the document that is saved next, if any (Library.side). */
    var side: File? = null
        private set

    /** Pages whose text can be seen, and that were corrected or have handwriting: the page itself keeps saying what it said. */
    fun fixed(): List<Int> = _pages.value.indices.filter { i -> _pages.value[i].let { it?.source == TextSource.SEEN && (it.handwritten || it != read[i]) } }

    fun fileName(format: TextFormat): String = "${_work.value?.name ?: "Document"}.${format.format.extension}"

    /** Writes what is to be saved, shared or printed. */
    suspend fun make(format: TextFormat): List<File> = busy("Making the file") {
        val app = getApplication<Application>()
        val work = checkNotNull(_work.value)
        val pages = _pages.value
        val out = File(ScanImaging.sharedDir(app), fileName(format))
        side = null
        written = if (format == TextFormat.PAGES) pages.mapIndexed { i, p -> if (p?.source == TextSource.SEEN) read[i] else p } else pages
        try {
            when (format) {
                TextFormat.PAGES -> {
                    PdfTools.init(app)
                    val changed = toWrite(pages)
                    val job = currentCoroutineContext()
                    SearchText.write(work.file, out, changed) { job.ensureActive() }
                    side = sideWith(pages.mapIndexed { i, p -> if (p?.source == TextSource.SEEN) read[i] else p?.copy(source = TextSource.UNSEEN) }, doc()).also {
                        // Edit PDF would go on from the pages as they were before this text was on them.
                        if (changed.isNotEmpty()) File(it, MarkupModel.KEPT).deleteRecursively()
                    }
                }
                TextFormat.PDF -> TextFiles.writePdf(app, pages, out)
                TextFormat.WORD -> TextFiles.writeWord(pages, out)
                TextFormat.TEXT -> TextFiles.writeText(pages, out)
            }
            currentCoroutineContext().ensureActive()
        } catch (e: Throwable) {
            out.delete()
            throw e
        }
        listOf(out)
    }

    /** The pages whose text goes into the document. */
    private fun toWrite(pages: List<TextPage?>): Map<Int, TextPage> = pages.indices.filter { pages[it] != null && needsText(pages[it]!!, read[it]) }.associateWith { pages[it]!! }

    /** The document carries a digital signature. */
    private var signed = false

    /** What goes when the document is replaced now, [converted] by the pages with the handwriting typed; null if nothing does. */
    fun lost(converted: Boolean = false): String? = doc()?.let { d ->
        PdfTraits.lost(signed, scanned = converted && d.scanned, edited = (converted || toWrite(_pages.value).isNotEmpty()) && MarkupModel.isKept(library.side(d)))
    }

    /** The unseen text of a page is written if it has none, or another one now. */
    private fun needsText(now: TextPage, before: TextPage?) = when (now.source) {
        TextSource.SEEN -> false
        TextSource.UNSEEN -> now != before
        else -> true
    }

    /** The document with the handwriting typed. */
    suspend fun makeConverted(): List<File> = busy("Making the file") {
        val c = checkNotNull(_converted.value)
        val out = File(ScanImaging.sharedDir(getApplication()), fileName(TextFormat.PAGES))
        c.file.copyTo(out)
        // The pages look different now, so the scan's own ones don't go with them.
        side = sideWith(c.pages.map { if (it?.source == TextSource.SEEN && !it.handwritten) it else it?.copy(source = TextSource.UNSEEN) }, null)
        listOf(out)
    }

    /** In the cache, not with the open document: the library may still copy it when that is left. */
    private fun sideWith(pages: List<TextPage?>, doc: Doc?): File {
        sides.deleteRecursively()
        val to = File(sides, UUID.randomUUID().toString()).apply { mkdirs() }
        doc?.let { library.side(it) }?.takeIf { it.isDirectory }?.copyRecursively(to, overwrite = true)
        DocText.keepIn(to, pages)
        return to
    }

    private val sides = File(app.cacheDir, "text-side")
    private var making: Job? = null

    private suspend fun <T> busy(what: String, block: suspend () -> T): T = coroutineScope {
        _busy.value = what
        try {
            async(Dispatchers.IO) { block() }.also { making = it }.await()
        } finally {
            _busy.value = null
        }
    }

    /** The last file from [make] is safe outside PrintJet: leaving doesn't lose what is in it any more. */
    fun saved() {
        safe = written
        onlyHere = null
        mark()
    }

    /** The file from [make] has taken the document's place: that is the version this goes on from. */
    fun replaced(doc: Doc) {
        _work.value = _work.value?.copy(version = doc.changed)
        signed = false
    }

    /** What is lost when the tool is left now, as a sentence; null if nothing is. */
    fun loses(): String? = if (_changed.value) "Your corrections are lost." else onlyHere
    override val losesWork: Boolean get() = loses() != null

    // Pictures of the pages

    private val drawing = Mutex()
    private var opened: Pair<File, Bitmap>? = null
    private var openedPage = -1

    /** The picture of a page of [file], to fill the screen; the last one is kept. Null if it can't be drawn. */
    suspend fun picture(file: File, page: Int): Bitmap? = drawing.withLock {
        opened?.takeIf { it.first == file && openedPage == page }?.second ?: withContext(Dispatchers.IO) {
            runCatching { PdfPictures.use(file) { it.fit(page, SHOWN) } }.getOrNull()?.also { opened = file to it; openedPage = page }
        }
    }

    private fun closePages() {
        opened = null
        openedPage = -1
    }

    // Leaving

    private fun sentence(e: Throwable, otherwise: String) = if ((e is AiException || e is IllegalStateException) && e.message?.endsWith(".") == true) e.message else otherwise

    private suspend fun forget() {
        job?.join()
        drawing.withLock { closePages() }
        _work.value = null
        read = emptyList()
        safe = emptyList()
        onlyHere = null
        set(emptyList())
        _details.value = emptyList()
        _names.value = null
        _converted.value = null
        _askAi.value = null
        _askTyped.value = false
        _offer.value = false
        side = null
        draftOf = null
        clearHistory()
        withContext(NonCancellable + Dispatchers.IO) { dir.deleteRecursively() }
    }

    override fun close() {
        stop()
        opening?.cancel()
        // The phone's reader may still be at its page: who comes back meanwhile begins anew.
        _work.value = null
        _busy.value = null
        _message.value = null
        skipLocked()
        viewModelScope.launch { turn.withLock { forget() } }
    }

    // If Android closes PrintJet in the background

    private suspend fun saveDraft() {
        val w = _work.value ?: return
        val files = draftOf ?: return
        val (before, now, only) = Triple(read, _pages.value, onlyHere)
        withContext(Dispatchers.IO) {
            val text = JSONObject().put("files", JSONArray(files.map { it.toString() })).put("name", w.name).put("pages", w.pages).put("long", JSONArray(w.long))
                .put("mayChange", w.mayChange).put("version", w.version).put("only", only).put("read", TextPage.json(before)).put("text", TextPage.json(now))
            // Gone with its folder if the document was left meanwhile.
            runCatching {
                val part = File(w.file.parentFile, "draft.part")
                part.writeText(text.toString())
                part.renameTo(File(w.file.parentFile, DRAFT))
            }
        }
    }

    private class Draft(val work: TextWork, val read: List<TextPage?>, val text: List<TextPage?>, val only: String?)

    private fun draft(): Draft? = runCatching {
        val file = dir.listFiles().orEmpty().map { File(it, DRAFT) }.single { it.isFile }
        val o = JSONObject(file.readText())
        fun ints(a: JSONArray) = (0 until a.length()).map(a::getInt)
        val files = o.getJSONArray("files").let { a -> (0 until a.length()).map { Uri.parse(a.getString(it)) } }
        val work = TextWork(o.getString("name"), File(file.parentFile, "work.pdf"), o.getInt("pages"), files, ints(o.getJSONArray("long")), mayChange = o.getBoolean("mayChange"), version = if (o.has("version")) o.getLong("version") else null)
        Draft(work, TextPage.list(o.getJSONArray("read")), TextPage.list(o.getJSONArray("text")), if (o.has("only")) o.getString("only") else null).takeIf { d ->
            // It may have got a PIN since. And if it was changed since, only corrections are worth keeping.
            work.file.isFile && d.read.size == work.pages && d.text.size == work.pages && !library.isPrivate(files) &&
                (d.read != d.text || library.docAt(work.from)?.changed == work.version)
        }
    }.getOrNull()

    private suspend fun restore() {
        val d = withContext(Dispatchers.IO) { sides.deleteRecursively(); draft() } ?: return forget()
        draftOf = d.work.files
        onlyHere = d.only
        read = d.read
        _work.value = d.work
        show(d.text)
        arrive()
    }

    // Last: restoring starts at once, and needs all of the above.
    init {
        viewModelScope.launch {
            _pages.collectLatest { p ->
                delay(PAUSE)
                _details.value = withContext(Dispatchers.Default) { Details.find(p.joined()) }
                saveDraft()
            }
        }
        // Android closed PrintJet with a document open here: it goes on where it was.
        opening = viewModelScope.launch { turn.withLock { restore() } }
    }

    private companion object {
        /** The longer side of A4. */
        const val LONG_INCHES = 11.69f
        const val SHOWN = 1600
        const val TYPING = 2_000L
        const val MOST_STEPS = 200
        const val PAUSE = 300L
        const val HIDDEN = "text-only"
        const val DRAFT = "draft.json"
        const val OPENING = "Opening"

        /** Letters and digits after the last dot, as in ".pdf"; what else follows a dot belongs to the name. */
        val ENDING = Regex("\\.[A-Za-z][A-Za-z0-9]{1,4}$")
    }
}
