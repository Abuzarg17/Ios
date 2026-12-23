package app.printjet.ui

import android.app.Application
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.printjet.files.Doc
import app.printjet.files.FilePrefs
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.files.Losses
import app.printjet.files.NewDoc
import app.printjet.files.clearFolder
import app.printjet.office.OfficeFile
import app.printjet.pages.EditPage
import app.printjet.pages.PageFile
import app.printjet.pages.PagesEdit
import app.printjet.pdftools.LockedPdf
import app.printjet.pdftools.LockedPdfException
import app.printjet.pdftools.MergeSplit
import app.printjet.pdftools.PdfPages
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.PdfTools
import app.printjet.receipt.ReceiptData
import app.printjet.scan.PageStore
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import java.io.Closeable
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What is on the screen of an open document. */
sealed interface DocView {
    data object Opening : DocView

    /** A PDF or a picture. */
    class Pages(val pages: DocPages) : DocView
    class Media(val player: DocPlayer) : DocView
    class Archive(val list: ArchiveList) : DocView

    /** OfficeView shows it. */
    data object Office : DocView

    /** Nothing here can show it; [why] is a sentence. [gone]: there is no file any more. */
    class Not(val why: String, val gone: Boolean = false) : DocView
}

/** Something to tell the user, with one thing they can do about it. */
class DocNote(val text: String, val action: String? = null, val run: () -> Unit = {}) {
    /** Others wait until this one has gone: it is the only way to bring pages back. */
    internal var waits = false
}

/** Where pages go: to the end of a document, or into a new one in a folder (null: the top of My files). */
sealed interface PageTarget {
    data class Into(val doc: Doc) : PageTarget
    data class New(val folder: String?) : PageTarget
}

/**
 * The open document of My files: its pages, sound or contents, how far the user is in it, and
 * what is done with some of its pages. It stays while the phone is turned.
 */
class DocModel(app: Application) : AndroidViewModel(app) {

    private val library = Library.of(app)
    private val root = File(app.cacheDir, "viewer")

    /**
     * Files for the document that is open: a copy without its password, new PDFs for other tools,
     * the one before for Undo. They go with it. What is still being worked on has a folder of its own.
     */
    private var dir = File(root, "none")

    private val _view = MutableStateFlow<DocView>(DocView.Opening)
    val view: StateFlow<DocView> = _view

    private val _locked = MutableStateFlow<LockedPdf?>(null)

    /** The document is a PDF with a password, which has to be typed. */
    val locked: StateFlow<LockedPdf?> = _locked

    private val _trying = MutableStateFlow(false)

    /** A password was typed and is being tried. */
    val trying: StateFlow<Boolean> = _trying

    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = _busy

    private val _note = MutableStateFlow<DocNote?>(null)
    val note: StateFlow<DocNote?> = _note
    private val waiting = ArrayDeque<DocNote>()

    /** The id of the document [view] belongs to. */
    var id by mutableStateOf<String?>(null)
        private set

    /** The page that is being looked at. */
    var page by mutableIntStateOf(0)

    /** Reading full screen. */
    var reading by mutableStateOf(false)

    /** The pages that are ticked, in the document's order; null while none can be. */
    var picked by mutableStateOf<Set<Int>?>(null)

    var marks by mutableStateOf<PageMarks?>(null)

    /** The page whose words are being looked for after a long press; a scan takes seconds. */
    var looking by mutableStateOf<Int?>(null)
        private set

    /** The page to go back to after "Go to page". */
    var before by mutableStateOf<Int?>(null)

    /** The page the screen has to scroll to; it sets this to null when it is there. */
    var target by mutableStateOf<Int?>(null)

    /** Goes to a page and offers the way back; [back] is that way. */
    fun go(to: Int, back: Boolean = false) {
        before = page.takeIf { !back && it != to }
        target = to
    }

    private var opened: Any? = null
    private var password: String? = null
    private var plain: File? = null
    private var mayPrint = true
    private var mayCopy = true
    private var opening: Job? = null
    private var finding: Job? = null

    /** Makes a PDF for the print screen: the only work that ends when the document is left. */
    private var printing: Job? = null

    /** Where on the page [looking] the finger was last, and how far beside a word it still counts. */
    private var meant = Offset.Zero to 0f

    /** Work with pages goes on when the document, or even PrintJet's window, is left: half of it would be worse than none. */
    private val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** The pages that are left after a deletion are ticked on: the selection stays open. */
    private var staying = false
    private val words = mutableMapOf<Int, List<PageWord>>()

    /** The document needed a password: files made from it won't. */
    val hadPassword: Boolean get() = plain != null

    /** How many pages there are; the list of files doesn't know it of a PDF with a password. */
    private val total: Int get() = (_view.value as? DocView.Pages)?.pages?.count ?: 0

    init {
        // Left by an earlier run; some of it may have been locked.
        if (running == 0) clearFolder(root)
    }

    fun say(text: String, action: String? = null, run: () -> Unit = {}) = say(DocNote(text, action, run))

    private fun say(new: DocNote) {
        if (_note.value?.waits == true && !new.waits) waiting += new else _note.value = new
    }

    fun said(note: DocNote) {
        if (_note.compareAndSet(note, null)) _note.value = waiting.removeFirstOrNull()
    }

    /** Tells how it went with [doc]. If that was left meanwhile, over whatever is on the screen, and with its name unless it is private. */
    private fun tell(doc: Doc, text: String, action: String? = null, run: () -> Unit = {}) {
        if (id == doc.id) say(text, action, run) else toast(if (library.tree.isPrivate(now(doc))) text else "“${doc.name}”: $text")
    }

    /** [other] in what is told about [doc]: a private one isn't named over another screen either. */
    private fun named(other: Doc, doc: Doc): String = if (id != doc.id && library.tree.isPrivate(now(other))) "a private document" else "“${other.name}”"

    private fun toast(text: String) = Toast.makeText(getApplication(), text, Toast.LENGTH_LONG).show()

    /** The document as My files has it now: it can get another name while it is open. */
    private fun now(doc: Doc): Doc = library.tree[doc.id] ?: doc

    /** Shows [doc]; again if its file is another one than before, on the same page. */
    fun show(doc: Doc) {
        val now = listOf(doc.id, doc.changed, doc.size)
        if (now == opened) return
        if (doc.id != id) {
            close()
            dir = File(root, "${System.nanoTime()}")
            // Where a search found something, for example.
            page = PageInView.take(library.uriOf(doc))
        }
        id = doc.id
        opened = now
        plain = null
        password = null
        mayPrint = true
        mayCopy = true
        open(doc, null)
    }

    fun unlock(doc: Doc, typed: String) = open(doc, typed)

    /** What was found out by opening a document. */
    private class Loaded(val view: DocView, val password: String? = null, val plain: File? = null, val mayPrint: Boolean = true, val mayCopy: Boolean = true)

    private fun open(doc: Doc, typed: String?) {
        opening?.cancel()
        // Its own: PdfBox can't be stopped, and would write on into the next attempt.
        val attempt = File(dir, "${System.nanoTime()}")
        _trying.value = typed != null
        opening = viewModelScope.launch {
            var made: Loaded? = null
            var problem: Throwable? = null
            try {
                withContext(Dispatchers.IO) { made = load(doc, typed, attempt) }
            } catch (e: Exception) {
                problem = e
            } catch (e: OutOfMemoryError) {
                problem = e
            }
            // Given up: whatever came of it is nothing to the document that is open now.
            if (!isActive) {
                made?.let { end(it.view) }
                withContext(NonCancellable + Dispatchers.IO) { clearFolder(attempt) }
                return@launch
            }
            _trying.value = false
            when (val e = problem) {
                null -> checkNotNull(made).let {
                    password = it.password
                    plain = it.plain
                    mayPrint = it.mayPrint
                    mayCopy = it.mayCopy
                    _locked.value = null
                    put(it.view)
                }
                is LockedPdfException -> _locked.value = LockedPdf(doc.name, library.fileOf(doc), e.wrong)
                else -> failed(e)
            }
        }
    }

    private fun failed(e: Throwable) {
        Log.w("PrintJet", "document not shown", e)
        _locked.value = null
        put(DocView.Not(reason(e, "This file is damaged and can't be shown.")))
    }

    private fun put(new: DocView) {
        end(_view.value)
        finding?.cancel()
        words.clear()
        marks = null
        looking = null
        picked = if (staying && picked != null) emptySet() else null
        if (new is DocView.Pages) page = page.coerceIn(0, new.pages.count - 1) else reading = false
        before = null
        target = null
        _view.value = new
    }

    private fun end(view: DocView) {
        when (view) {
            is DocView.Pages -> view.pages.close()
            is DocView.Media -> view.player.close()
            else -> {}
        }
    }

    private suspend fun load(doc: Doc, typed: String?, folder: File): Loaded {
        val file = library.fileOf(doc)
        if (!file.isFile) return Loaded(DocView.Not("The file of this document is gone from the phone.", gone = true))
        val job = currentCoroutineContext()
        fun shown(pages: PdfPages) = closing(pages) { check(pages.count > 0) { "This PDF has no pages." }; DocView.Pages(DocPages(pages) { job.ensureActive() }) }
        if (doc.kind == Kind.PDF && typed != null) return withoutPassword(file, typed, File(folder.apply { mkdirs() }, doc.fileName), ::shown)
        return Loaded(when {
            doc.kind == Kind.PDF -> {
                shown(try {
                    PdfPictures.open(file)
                } catch (e: SecurityException) {
                    throw LockedPdfException(wrong = false)
                })
            }
            doc.kind == Kind.PICTURE -> DocView.Pages(DocPages(PicturePage { library.fileOf(now(doc)) }, most = 1f))
            doc.kind == Kind.MEDIA -> DocView.Media(DocPlayer.open(getApplication(), file))
            doc.kind == Kind.ARCHIVE -> DocView.Archive(Archives.list(file) { job.ensureActive() })
            OfficeFile.canRead(doc.extension) -> DocView.Office
            else -> DocView.Not(OfficeFile.wayOut(file) ?: "This file can't be shown here.")
        })
    }

    private fun <T> closing(what: Closeable, block: () -> T): T = try {
        block()
    } catch (e: Throwable) {
        what.close()
        throw e
    }

    /** Android's renderer can't open a PDF with a password: it gets a copy, which goes when the document is closed. */
    private fun withoutPassword(file: File, typed: String, to: File, show: (PdfPages) -> DocView): Loaded {
        PdfTools.init(getApplication())
        val (mayPrint, mayCopy) = try {
            PDDocument.load(file, typed, MemoryUsageSetting.setupTempFileOnly()).use { pdf ->
                val may = pdf.currentAccessPermission
                ((may.isOwnerPermission || may.canPrint()) to (may.isOwnerPermission || may.canExtractContent())).also {
                    pdf.isAllSecurityToBeRemoved = true
                    pdf.save(to)
                }
            }
        } catch (e: InvalidPasswordException) {
            throw LockedPdfException(wrong = true)
        }
        return Loaded(show(PdfPictures.open(to)), typed, to, mayPrint, mayCopy)
    }

    /** The document was left. Work with its pages goes on. */
    fun close() {
        opening?.cancel()
        // Nobody waits for its print screen any more.
        printing?.cancel()
        put(DocView.Opening)
        picked = null
        _trying.value = false
        _locked.value = null
        waiting.clear()
        _note.value = null
        id = null
        opened = null
        page = 0
        reading = false
        password = null
        plain = null
        val old = dir
        dir = File(root, "none")
        jobs.launch(Dispatchers.IO) { clearFolder(old) }
    }

    override fun onCleared() {
        close()
    }

    /**
     * A long press at [at] on a page: marks the word there. [near] is how far beside it still
     * counts. While the page is still being read, another press on it only moves the place.
     */
    fun mark(doc: Doc, on: Int, at: Offset, near: Float) {
        val pages = (_view.value as? DocView.Pages)?.pages ?: return
        meant = at to near
        if (looking == on) return
        marks = null
        finding?.cancel()
        looking = on
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val found = words[on] ?: run {
                    if (!mayCopy) error(DocWords.NO_COPY)
                    DocWords.of(getApplication(), if (doc.kind == Kind.PDF) plain ?: library.fileOf(now(doc)) else null, pages, on)
                }.also { words[on] = it }
                marks = PageMarks.at(on, found, meant.first, meant.second)
                if (found.isEmpty()) say("No text was found on this page.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say(reason(e, "The text on this page can't be read."))
            } catch (e: OutOfMemoryError) {
                say(reason(e, ""))
            } finally {
                if (finding === coroutineContext[Job]) looking = null
            }
        }
        finding = job
        job.start()
    }

    /**
     * What a piece of work goes by: the document as it was when it was started. Leaving it or
     * opening another one changes nothing here. [folder] is for this work alone, and goes after it.
     */
    private class Start(val doc: Doc, val total: Int, val password: String, val hadPassword: Boolean, val folder: File) {
        /** For what is said about a file made from it. */
        val open get() = if (hadPassword) " without a password" else ""

        /** A new name in [folder]. */
        fun file(name: String) = File(File(folder, "${System.nanoTime()}").apply { mkdirs() }, name)
    }

    /**
     * Runs [block] with [what] shown as what is going on; one thing at a time: it is left out if
     * there is another one, or with [queue] comes after it. A problem is told.
     */
    private fun work(what: String, doc: Doc, queue: Boolean = false, block: suspend (Start) -> Unit) {
        if (_busy.value != null && !queue) return
        jobs.launch {
            while (_busy.value != null) _busy.first { it == null }
            _busy.value = what
            running++
            val start = Start(now(doc), total, password.orEmpty(), hadPassword, File(root, "${System.nanoTime()}").apply { mkdirs() })
            try {
                block(start)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("PrintJet", "$what failed", e)
                tell(doc, reason(e, "That didn't work. The document is as it was."))
            } catch (e: OutOfMemoryError) {
                tell(doc, reason(e, ""))
            } finally {
                staying = false
                _busy.value = null
                withContext(NonCancellable + Dispatchers.IO) { clearFolder(start.folder) }
                running--
            }
        }
    }

    /** Keeps a file or folder made by some work as long as the document is open; null if it was left. */
    private fun hold(made: File, doc: Doc): File? {
        if (id != doc.id) return null
        val to = File(File(dir, "${System.nanoTime()}").apply { mkdirs() }, made.name)
        check(made.renameTo(to)) { "The phone may be full." }
        return to
    }

    /** Shows the document's new file, if it is still open: until then its pages can't be ticked. */
    private suspend fun showAgain(doc: Doc) {
        if (id != doc.id) return
        show(now(doc))
        opening?.join()
    }

    private fun reason(e: Throwable, otherwise: String) = when {
        e is OutOfMemoryError -> "This file is too big for this phone."
        // Our own reasons are sentences.
        e is IllegalStateException && e.message?.endsWith(".") == true -> e.message!!
        else -> otherwise
    }

    /** What the print screen can open: the file, without its password; a table, slides or text as a PDF. */
    fun print(doc: Doc, print: (File) -> Unit) {
        if (!mayPrint) return say("The owner of this PDF doesn't allow printing it.")
        val file = plain?.also { library.madeFrom(it, listOf(doc), secret = true) } ?: library.fileOf(now(doc))
        if (doc.kind == Kind.PDF || doc.kind == Kind.PICTURE || doc.kind == Kind.WORD) return print(file)
        work("Preparing", doc) { s ->
            printing = currentCoroutineContext()[Job]
            val pdf = s.file("${doc.name}.pdf")
            withContext(Dispatchers.IO) { OfficeFile.toPdf(getApplication(), file, pdf) }
            hold(pdf, doc)?.let {
                library.madeFrom(it, listOf(doc))
                print(it)
            }
        }
    }

    /** A copy that pages can be taken from; not if the PDF's owner forbids that. */
    private fun editable(doc: Doc, to: File, typed: String = ""): File {
        PdfTools.init(getApplication())
        try {
            PdfTools.unlock(library.fileOf(doc), to, typed)
        } catch (e: LockedPdfException) {
            error("“${doc.name}” has a password. Remove it first, or choose another document.")
        }
        return to
    }

    /** A PDF of [which] pages, for another place. PrintJet's own numbers begin anew on them. */
    private fun cut(s: Start, which: List<Int>, name: String): File {
        val from = editable(s.doc, s.file("whole.pdf"), s.password)
        val out = s.file("$name.pdf")
        MergeSplit.split(getApplication(), from, listOf(which), listOf(out))
        from.delete()
        return out
    }

    /** What is kept beside [which] pages: those of a scan, so that they can still be adjusted, and the data of receipts; null if there is nothing. */
    private fun beside(s: Start, which: List<Int>): File? {
        val side = s.file("side")
        if (s.doc.scanned) {
            File(library.side(s.doc), Library.SCAN).copyRecursively(File(side, Library.SCAN), overwrite = true)
            val store = PageStore(File(side, Library.SCAN))
            val all = store.pages.value
            val keep = which.toSet()
            if (all.size == s.total) all.forEachIndexed { i, p -> if (i !in keep) store.remove(p.id) } else side.deleteRecursively()
        }
        ReceiptData.follow(library.side(s.doc), side, which)
        return side.takeIf { it.isDirectory }
    }

    /** What [doc], the document open here or another one, loses when its pages change; see Losses. */
    internal suspend fun losses(doc: Doc): List<String> = withContext(Dispatchers.IO) {
        PdfTools.init(getApplication())
        Losses.of(library, doc, PdfTools.isSigned(library.fileOf(now(doc)), if (id == doc.id) password.orEmpty() else ""))
    }

    /** Whether the pages of a scan can still be adjusted after some of them are taken out: its pictures are those of the PDF. */
    internal fun keepsScan(doc: Doc): Boolean = PageStore(File(library.side(doc), Library.SCAN)).pages.value.size == total

    /** "Report, page 3", "Report, pages 2-4", "Report, 3 pages". */
    private fun nameOf(s: Start, which: List<Int>): String {
        val (first, last) = which.first() + 1 to which.last() + 1
        return Library.clean(s.doc.name, when {
            which.size == s.total -> ""
            which.size == 1 -> ", page $first"
            last - first + 1 == which.size -> ", pages $first-$last"
            else -> ", ${which.size} pages"
        })
    }

    /** The ticked pages as a file of their own, for Share. */
    fun file(doc: Doc, which: List<Int>, then: (File) -> Unit) = work("Preparing", doc) { s ->
        val made = withContext(Dispatchers.IO) { cut(s, which, nameOf(s, which)) }
        hold(made, doc)?.let {
            library.madeFrom(it, listOf(s.doc), secret = s.hadPassword)
            then(it)
        }
    }

    /**
     * New documents beside this one: one of all [which] pages, or one of each. With [away] this
     * one goes once they are safely there, and [onGone] is called.
     */
    fun splitOff(doc: Doc, which: List<Int>, separately: Boolean, away: Boolean = false, onGone: () -> Unit = {}, onOne: (Doc) -> Unit) = work("Splitting", doc) { s ->
        val groups = if (separately) which.map(::listOf) else listOf(which)
        val made = withContext(Dispatchers.IO) {
            val from = editable(s.doc, s.file("whole.pdf"), s.password)
            val files = groups.map { s.file("part.pdf") }
            MergeSplit.split(getApplication(), from, groups, files)
            library.addAll(groups.mapIndexed { i, g -> NewDoc(files[i], nameOf(s, g), beside(s, g), take = true) }, s.doc.folder, from = listOf(s.doc))
        }
        if (id == doc.id) picked = null
        val done = if (made.size == 1) "Saved as ${named(made[0], doc)}${s.open}." else "${made.size} new documents${s.open}."
        if (away) {
            val gone = attempt("the original") { remove(s.doc) }
            if (!gone) return@work tell(doc, "$done This document couldn't be removed.")
            left(doc, onGone)
            toast(done)
        } else if (made.size == 1) tell(doc, done, "Open") { onOne(made[0]) } else tell(doc, done)
    }

    private fun left(doc: Doc, onGone: () -> Unit) {
        if (id == doc.id) onGone()
    }

    /** False if it didn't work: what was done before stays done, and has to be told. */
    private suspend fun attempt(what: String, block: suspend () -> Unit): Boolean = try {
        block()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("PrintJet", "$what not removed", e)
        false
    } catch (e: OutOfMemoryError) {
        false
    }

    /** Pages change once more: what an Undo from before would bring back is no longer the document before. */
    private fun forgetUndo() {
        if (_note.value?.waits == true) _note.value?.let(::said)
    }

    /** Deletes some of the pages, not all. They can be brought back. */
    fun delete(doc: Doc, which: Set<Int>) = work("Deleting", doc) { s ->
        forgetUndo()
        staying = id == doc.id
        val old = s.file("before").apply { mkdirs() }
        withContext(Dispatchers.IO) {
            library.fileOf(s.doc).copyTo(File(old, "old.pdf"))
            library.side(s.doc).takeIf { it.isDirectory }?.copyRecursively(File(old, "side"))
            without(s, which)
        }
        showAgain(doc)
        val text = if (which.size == 1) "1 page deleted." else "${which.size} pages deleted."
        val before = hold(old, doc) ?: return@work tell(doc, text)
        val stamp = now(doc).changed
        say(DocNote(text, "Undo") { undo(doc, before, stamp) }.also { it.waits = true })
    }

    private fun undo(doc: Doc, before: File, stamp: Long) {
        // Out of the document's own folder at once: that goes when it is left.
        val old = File(root, "${System.nanoTime()}")
        val there = before.renameTo(old)
        work("Bringing back", doc, queue = true) {
            staying = id == doc.id
            try {
                check(there && now(doc).changed == stamp) { "This document has been changed since, so the pages can't be brought back." }
                val side = File(old, "side").takeIf { it.isDirectory }
                checkNotNull(library.replace(doc.id, File(old, "old.pdf"), side, null, version = stamp)) { "This document is gone." }
                showAgain(doc)
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { clearFolder(old) }
            }
        }
    }

    /** Takes pages out of the document itself, so that its bookmarks, links and form fields stay. */
    private suspend fun without(s: Start, gone: Set<Int>) {
        val left = (0 until s.total).filter { it !in gone }
        val from = editable(s.doc, s.file("whole.pdf"), s.password)
        val out = s.file("left.pdf")
        val found = PageFile.read(from)
        check(found.parts.size == s.total) { "This document has been changed meanwhile. Try again." }
        PageFile.write(getApplication(), PagesEdit(from, left.map { EditPage(it.toLong(), found.parts[it], back = found.backs[it]) }, found.numbering, found.footer, found.mark), out)
        checkNotNull(library.replace(s.doc.id, out, beside(s, left), left, emptySet(), s.doc.changed)) { "This document is gone." }
    }

    /**
     * Puts pages at the end of another document or into a new one, and with [move] takes them
     * out here; [onEmpty] when that was all of them, and the document is gone.
     */
    fun send(doc: Doc, which: List<Int>, to: PageTarget, move: Boolean, onEmpty: () -> Unit) = work(if (move) "Moving" else "Copying", doc) { s ->
        // Decided now: the screen shows another number of pages as soon as some are gone.
        val all = which.size == s.total
        val self = (to as? PageTarget.Into)?.doc?.id == doc.id
        if (move || self) forgetUndo()
        val target = withContext(Dispatchers.IO) {
            val part = cut(s, which, "part")
            when (to) {
                // The place is the user's own choice; the PIN comes along, as with a copy.
                is PageTarget.New -> library.add(part, nameOf(s, which), to.folder, beside(s, which)) { it.copy(lock = s.doc.lock) }
                is PageTarget.Into -> {
                    val now = checkNotNull(library.tree[to.doc.id]) { "“${to.doc.name}” is gone." }
                    val whole = s.file("all.pdf")
                    // Its numbers, footer and watermark go on the pages that come.
                    MergeSplit.merge(getApplication(), listOf(editable(now, s.file("target.pdf"), if (self) s.password else ""), part), whole)
                    // Receipts on the pages that come, behind the document's own.
                    val own = List(if (self) s.total else now.pages) { it }
                    val side = s.file("read").also { ReceiptData.follow(library.side(s.doc), it, own.map { null } + which) }
                    checkNotNull(library.replace(now.id, whole, side, own, emptySet(), now.changed)) { "“${to.doc.name}” is gone." }
                }
            }
        }
        val n = if (which.size == 1) "1 page" else "${which.size} pages"
        // Only now that they are safely there.
        val gone = !move || attempt("pages") { if (all) remove(s.doc) else withContext(Dispatchers.IO) { without(s, which.toSet()) } }
        if (id == doc.id) picked = null
        val open = if (to is PageTarget.New || self) s.open else ""
        when {
            !gone -> tell(doc, "$n copied to ${named(target, doc)}$open, but ${if (which.size == 1) "it" else "they"} couldn't be removed here. The phone may be full.")
            move && all -> {
                left(doc, onEmpty)
                toast("$n moved to ${named(target, doc)}$open.")
            }
            else -> {
                if (move || self) showAgain(doc)
                tell(doc, "$n ${if (move) "moved" else "copied"} to ${named(target, doc)}$open.")
            }
        }
    }

    /** Into the bin, or for good if there is none. */
    fun remove(doc: Doc, then: () -> Unit) = work("Deleting", doc) { s ->
        remove(s.doc)
        left(doc, then)
    }

    private suspend fun remove(doc: Doc) {
        // Without its file there is nothing that the bin could give back.
        val bin = FilePrefs.bin(getApplication()) && withContext(Dispatchers.IO) { library.fileOf(now(doc)).isFile }
        check(library.removeUnchanged(listOf(doc), bin).isEmpty()) { "This document has been changed meanwhile. Try again." }
    }

    private companion object {
        /** Work going on in this process, of every window: its files aren't leftovers. For the main thread. */
        var running = 0
    }
}

/** The page meant by what was typed, counted from 0; null if there is none like it among [count]. */
internal fun pageOf(typed: String, count: Int): Int? = typed.toIntOrNull()?.takeIf { it in 1..count }?.minus(1)
