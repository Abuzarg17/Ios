package app.printjet.ai

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import app.printjet.Paper
import app.printjet.ToolModel
import app.printjet.convert.Converters
import app.printjet.files.AutoFolder
import app.printjet.files.Doc
import app.printjet.files.DocTree
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.pdftools.LockedPdf
import app.printjet.pdftools.LockedPdfException
import app.printjet.pdftools.PdfTools
import app.printjet.scan.DocFilter
import app.printjet.scan.PageStore
import app.printjet.scan.ScanImaging
import app.printjet.scan.ScanPage
import app.printjet.text.DocText
import app.printjet.ui.Shortcut
import app.printjet.ui.Tool
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the button on a message about a problem does. */
enum class Fix { RETRY, OTHER_DOCUMENT, NEW_CHAT }

/** Something doesn't fit into what the AI reads at once; [reason] is for the user. */
data class TooBig(
    val reason: String,
    /** What a part can be taken from. */
    val doc: Attached,
    val where: Where,
    /** Whether the document fits into a chat of its own. */
    val fitsAlone: Boolean = false,
    /** How much of the document the AI itself takes, if it refused it; null if it only passes the limits counted here. */
    val share: Double? = null
) {
    enum class Where {
        /** The document alone, in a chat without an answer. */
        FIRST,
        /** A document added to a chat that goes on. */
        ADDED,
        /** The chat has become too long. */
        CHAT
    }
}

/** The text of a document as it is read, page by page. */
data class ReadText(val done: Int = 0, val of: Int = 0, val text: String? = null, val problem: String? = null)

/**
 * Ask AI: chats with or without documents. A chat is kept on the phone, with copies of its
 * documents, once it has an answer; the user deletes it from the history. What was typed or
 * photographed and not sent is kept with it as a draft, but for private documents. Chats about
 * documents from the Safe, or opened with a password, aren't kept.
 */
class AskModel(app: Application, private val state: SavedStateHandle = SavedStateHandle()) : AndroidViewModel(app), ToolModel {

    internal var newClaude: () -> Claude = { Claude.create() }
    private val store = ChatStore(File(app.noBackupFilesDir, "ask"))
    private val library by lazy { Library.of(app) }

    /** Everything about the chats' folders is done here, one thing after the other, also after the tool was left. */
    private val disk = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    /** The folder of the open chat; null while the start screen shows. */
    private val _chat = MutableStateFlow<File?>(null)
    val chat: StateFlow<File?> = _chat
    private val _title = MutableStateFlow<String?>(null)
    val title: StateFlow<String?> = _title
    private val _turns = MutableStateFlow<List<Turn>>(emptyList())
    val turns: StateFlow<List<Turn>> = _turns

    /** The document that goes with the next question. */
    private val _attached = MutableStateFlow<Attached?>(null)
    val attached: StateFlow<Attached?> = _attached
    private val _locked = MutableStateFlow<LockedPdf?>(null)
    val locked: StateFlow<LockedPdf?> = _locked

    /** False while a document from the Safe, or one opened with a password, is in the chat: it goes when the chat is left. */
    private val _kept = MutableStateFlow(true)
    val kept: StateFlow<Boolean> = _kept

    /** The answer being written; "" while the AI is still reading. Null when idle. */
    private val _writing = MutableStateFlow<String?>(null)
    val writing: StateFlow<String?> = _writing
    private val _opening = MutableStateFlow(false)
    val opening: StateFlow<Boolean> = _opening
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message
    private val _fix = MutableStateFlow<Fix?>(null)
    val fix: StateFlow<Fix?> = _fix

    /** All chats, and those that show: nothing hints at one whose document is in the Safe. */
    private var saved = emptyList<SavedChat>()
        set(value) {
            field = value
            _history.value = value.filter { it.safe.isEmpty() }
        }
    private val _history = MutableStateFlow<List<SavedChat>>(emptyList())
    val history: StateFlow<List<SavedChat>> = _history

    /** A task chosen before there was a document: it runs as soon as there is one. */
    private val _waiting = MutableStateFlow<Request?>(null)
    val waiting: StateFlow<Request?> = _waiting

    /** Whether the user is being asked where the document comes from. */
    private val _choosing = MutableStateFlow(false)
    val choosing: StateFlow<Boolean> = _choosing

    /** A task without a document: its question stands in the chat, and what is typed next answers it. */
    private val _asking = MutableStateFlow<Request?>(null)
    val asking: StateFlow<Request?> = _asking

    private val _tooBig = MutableStateFlow<TooBig?>(null)
    val tooBig: StateFlow<TooBig?> = _tooBig

    /** A document that would take the place of the one that waits for a question. */
    private val _replacing = MutableStateFlow<Attached?>(null)
    val replacing: StateFlow<Attached?> = _replacing

    /** The document a part is being chosen from. */
    private val _cutting = MutableStateFlow<TooBig?>(null)
    val cutting: StateFlow<TooBig?> = _cutting

    private val _suggestions = MutableStateFlow<List<String>>(emptyList())
    val suggestions: StateFlow<List<String>> = _suggestions

    /** Suggestions for a new document were asked for and are on their way. */
    private val _suggesting = MutableStateFlow(false)
    val suggesting: StateFlow<Boolean> = _suggesting

    private val _text = MutableStateFlow(ReadText())
    val text: StateFlow<ReadText> = _text

    /** The question being typed. */
    val input = mutableStateOf("")

    /** The chat was opened from outside, with a document or a task: Back leaves the tool too. */
    var direct = false
        private set

    private var job: Job? = null
    private var claude: Claude? = null

    /** The question that is being answered, or the last one that got no answer. */
    private var sent: Sent? = null
    private var failed: Sent? = null

    /** The one that was told to stop. */
    private var stopped: Claude? = null
    private var suggestJob: Job? = null
    private var suggester: Claude? = null
    private var textJob: Job? = null

    /** The chat that was open when Android closed PrintJet comes back first. */
    private val restores = state.get<String>(CHAT) != null
    private val restoring: Job

    init {
        val now = System.currentTimeMillis()
        val open = state.get<String>(CHAT)
        val outside = state.get<Boolean>(DIRECT) == true
        _waiting.value = state.get<ArrayList<String>>(WAITING)?.let { (title, text, question) -> Request(title, text, question) }
        restoring = viewModelScope.launch {
            val before = onDisk {
                store.clearUp(now, open)
                if (open == null) handedOn.deleteRecursively()
                list()
            }
            saved = before
            val chat = before.firstOrNull { it.dir.name == open } ?: return@launch
            // Nobody asks for a PIN here.
            if (_chat.value == null && chat.safe.isEmpty() && chat.pinned.isEmpty()) {
                show(chat)
                direct = outside
            }
        }
        viewModelScope.launch {
            restoring.join()
            launch { _chat.collect { state[CHAT] = it?.name; state[DIRECT] = direct } }
            launch { _waiting.collect { w -> state[WAITING] = w?.let { arrayListOf(it.title, it.text, it.question) } } }
            library.docs.drop(1).collect { saved = onDisk(::list) }
        }
    }

    private suspend fun <T> onDisk(by: () -> T): T = disk.async { by() }.await()

    private fun list(): List<SavedChat> = note(store.list())

    /**
     * Notes which documents of [chats] are private now: once such a document is gone, nothing else
     * says that it was. What is about one that was deleted in the Safe goes too, as nobody could find it.
     */
    private fun note(chats: List<SavedChat>): List<SavedChat> {
        val tree = library.tree
        return chats.mapNotNull { c ->
            fun which(before: Set<String>, now: (Doc) -> Boolean) = c.from.filter { id -> tree[id]?.let(now) ?: (id in before) }.toSet()
            val pinned = which(c.pinned) { hasPin(tree, it) }
            val safe = which(c.safe, tree::isInSafe)
            if (safe.any { tree[it] == null } && tree.docs.isNotEmpty() && c.dir != _chat.value) {
                c.dir.deleteRecursively()
                null
            } else if (pinned == c.pinned && safe == c.safe) c else {
                runCatching { store.writePrivate(c.dir, pinned, safe) }.onFailure { Log.w("PrintJet", "chat not marked", it) }
                c.copy(pinned = pinned, safe = safe)
            }
        }
    }

    private fun hasPin(tree: DocTree, doc: Doc) = doc.lock != null || tree.around(doc).any { it.lock != null }

    fun say(text: String?, fix: Fix? = null) {
        _message.value = text
        _fix.value = fix
    }

    /** The button of the message. */
    fun fix() {
        val fix = _fix.value
        say(null)
        when (fix) {
            // What was typed is back in the field, and may have been changed there.
            Fix.RETRY -> failed?.let { if (it.typed.isNotEmpty() && input.value.isNotBlank()) send() else submit(it) }
            Fix.NEW_CHAT -> {
                val typed = input.value
                leave(keepDraft = false)
                begin()
                input.value = typed
            }
            Fix.OTHER_DOCUMENT -> _choosing.value = true
            null -> Unit
        }
    }

    // Choosing a document, before or after what to do with it.

    fun chooseDocument() {
        _waiting.value = null
        _choosing.value = true
    }

    /** Runs a task on the chat; one without anything to work on asks for a document first. */
    fun start(task: Request) {
        if (_writing.value != null || _opening.value) return
        if (_attached.value != null || _turns.value.isNotEmpty()) ask(task.text, task.title)
        else {
            _asking.value = null
            _waiting.value = task
            _choosing.value = true
        }
    }

    /** An idea needs no document: it asks what it has to know, or begins. */
    fun start(idea: Idea) {
        if (_chat.value != null) return
        begin()
        val request = idea.request()
        if (idea.question == null) ask(request.text, request.title) else _asking.value = request
    }

    /** The choice of a document is over; [picked] when a way to get one was tapped, so the task goes on waiting. */
    fun endChoosing(picked: Boolean) {
        _choosing.value = false
        if (!picked) _waiting.value = null
    }

    /** The task that asks for its document right now gets a text instead; one from earlier is forgotten. */
    fun startWithoutDocument() {
        begin()
        _asking.value = _waiting.value.takeIf { _choosing.value }
        _choosing.value = false
        _waiting.value = null
    }

    private fun begin(): File = _chat.value ?: store.newChat().also { _chat.value = it }

    // The history.

    /** The documents of a chat that need a PIN now. */
    fun pinned(saved: SavedChat): List<Doc> = library.tree.let { t -> saved.from.mapNotNull { t[it] }.filter { hasPin(t, it) } }

    /** The name of a chat in the history. The names in a locked folder show nowhere else either. */
    fun titleOf(saved: SavedChat): String = library.tree.let { t ->
        if (saved.pinned.any { id -> t[id]?.let { d -> t.around(d).any { it.lock != null } } != false }) "Locked document" else saved.title
    }

    fun openSaved(saved: SavedChat) {
        if (saved.dir == _chat.value) return
        if (saved.pinned.any { library.tree[it] == null }) {
            say("This chat can't be opened: its document had a PIN and is gone.")
            return
        }
        closeChat()
        viewModelScope.launch { show(saved) }
    }

    private suspend fun show(chat: SavedChat) {
        val read = onDisk { runCatching { store.read(chat.dir) to store.draft(chat.dir) }.getOrNull() }
        if (_chat.value != null) return
        if (read == null) {
            say("This chat can't be opened.")
            return
        }
        val (turns, draft) = read
        _chat.value = chat.dir
        if (turns.isNotEmpty()) _title.value = chat.title
        _turns.value = turns
        _attached.value = draft?.attached
        _asking.value = draft?.task
        input.value = draft?.typed.orEmpty()
        weigh()
    }

    fun delete(saved: SavedChat) = delete(listOf(saved))

    /** Deletes [chats], but for the one that is open. */
    fun delete(chats: List<SavedChat>) {
        val gone = chats.filter { it.dir != _chat.value }.toSet()
        saved = saved - gone
        viewModelScope.launch { saved = onDisk { gone.forEach { it.dir.deleteRecursively() }; list() } }
    }

    /** The chats about the same document as the open one. */
    fun aboutThis(chats: List<SavedChat>): List<SavedChat> {
        val ids = documents().flatMap { it.from }.toSet()
        val marks = documents().mapNotNull { it.mark }.toSet()
        return chats.filter { c -> c.from.any { it in ids } || c.marks.any { it in marks } }
    }

    // What isn't sent yet.

    /** All documents of the open chat. */
    private fun documents(): List<Attached> = _turns.value.mapNotNull { it.attached } + listOfNotNull(_attached.value)

    /** Works out whether the chat may be kept, from what is in it now. */
    private fun weigh() {
        val tree = library.tree
        _kept.value = documents().none { d -> d.secret || d.from.any { id -> tree[id]?.let(tree::isInSafe) == true } }
    }

    /** What would be lost if the chat were left now; a question without its answer counts too. */
    private fun unsent(): Draft {
        val s = sent.takeIf { _writing.value != null } ?: return Draft(input.value, _attached.value, _asking.value)
        return Draft(both(s.typed, input.value), _turns.value.last().attached, s.task)
    }

    private fun both(first: String, then: String) = listOf(first, then).filter { it.isNotBlank() }.joinToString("\n")

    /** Whoever opens the tool next would see a private document without its PIN. */
    private fun mayDraft(): Boolean = _kept.value && library.tree.let { t -> documents().none { d -> d.from.any { id -> t[id]?.let(t::isPrivate) == true } } }

    /** Whether something goes for good when the chat is left: the user is asked first. */
    fun loses(): Boolean = (!_kept.value && _turns.value.any { !it.fromUser }) || (!mayDraft() && unsent().isWork)
    override val losesWork: Boolean get() = loses()

    /** Android may close PrintJet from here on: what isn't sent yet stays. */
    fun keepDraft() {
        val dir = _chat.value ?: return
        val draft = if (mayDraft()) unsent() else null
        disk.launch { runCatching { if (dir.isDirectory) store.writeDraft(dir, draft) }.onFailure { Log.w("PrintJet", "draft not kept", it) } }
    }

    // Documents.

    /** From My files, from another tool or from Home: [shortcut] runs as soon as there is a document. */
    override fun open(files: List<Uri>, shortcut: Shortcut?) {
        if (_opening.value || _writing.value != null) return
        direct = _chat.value == null
        val task = AskTask.of(shortcut)?.request()
        if (files.isEmpty()) {
            task?.let(::start)
        } else {
            _waiting.value = task
            attach(files)
        }
    }

    /** Adds a document, or one or more pictures as the pages of one, to the next question. */
    fun attach(files: List<Uri>) = load { dir -> read(dir, files, null) }

    /** Photos from the camera or the gallery, in files of our own that aren't needed afterwards. */
    fun attachPhotos(files: List<File>) = load { dir ->
        try {
            read(dir, files.map(Uri::fromFile), if (files.size == 1) "Photo" else "Photos").copy(own = true)
        } finally {
            files.forEach { it.delete() }
        }
    }

    /** Starts a chat about the pages of Scan document, which are those of [from] as they are now. [secret]: nothing of it is kept. */
    fun openScan(pages: List<ScanPage>, from: Doc? = null, secret: Boolean = false) {
        direct = _chat.value == null
        load { readPages(it, pages, from?.name ?: "Scanned document").copy(from = listOfNotNull(from?.id), whole = false, secret = secret) }
    }

    fun unlock(password: String) {
        val l = _locked.value ?: return
        load { readPdf(it, l, password) }
    }

    fun skipLocked() {
        _locked.value?.file?.delete()
        _locked.value = null
        _waiting.value = null
        if (nothingYet()) closeChat()
    }

    private fun nothingYet() = _turns.value.isEmpty() && _attached.value == null && _asking.value == null && input.value.isBlank()

    fun removeAttached() {
        stopSuggesting()
        _attached.value?.let(::drop)
        _attached.value = null
        weigh()
        keepDraft()
    }

    private fun drop(doc: Attached) = doc.files.forEach { it.file.delete() }

    /** Everything on the screen is set from the main thread, and only while the chat is open. */
    private fun load(read: suspend (File) -> Attached) {
        if (_opening.value || _writing.value != null) return
        if (restores && !restoring.isCompleted) {
            // The camera's photo arrives before the chat it was taken for is back.
            viewModelScope.launch { restoring.join(); load(read) }
            return
        }
        val dir = begin()
        _opening.value = true
        failed = null
        say(null)
        job = viewModelScope.launch {
            var problem: String? = null
            var made: Attached? = null
            try {
                val doc = withContext(Dispatchers.IO) { read(dir).also { made = it } }
                _locked.value = null
                val before = _turns.value.mapNotNull { it.attached }
                val reason = withContext(Dispatchers.IO) { problemOf(doc, before) }
                if (reason == null) add(doc, before)
                else {
                    val alone = withContext(Dispatchers.IO) { problemOf(doc, emptyList()) } == null
                    _tooBig.value = TooBig(reason, doc, if (_turns.value.isEmpty()) TooBig.Where.FIRST else TooBig.Where.ADDED, alone)
                }
            } catch (e: NeedsPassword) {
                ensureActive()
                _locked.value = e.pdf
            } catch (e: Exception) {
                ensureActive()
                Log.w("PrintJet", "not opened for the AI", e)
                problem = sentence(e)
            } catch (e: OutOfMemoryError) {
                ensureActive()
                problem = "This document is too big for this phone."
            } finally {
                // The chat was left meanwhile.
                if (!isActive) made?.let(::drop)
            }
            _opening.value = false
            if (problem != null) {
                _locked.value = null
                val task = _waiting.value
                // Nothing to talk about yet: back to the start screen, which shows the reason.
                if (nothingYet()) closeChat()
                _waiting.value = task
                say(problem, Fix.OTHER_DOCUMENT)
            } else if (_locked.value == null && _tooBig.value == null && _replacing.value == null) goAhead()
        }
    }

    /**
     * Puts [doc] beside the next question. Pictures join those that wait there already; anything
     * else would take their place, which the user is asked about.
     */
    private suspend fun add(doc: Attached, before: List<Attached>) {
        val old = _attached.value
        if (old != null && !(old.isPictures && doc.isPictures && old.part == null)) {
            _replacing.value = doc
            return
        }
        val all = if (old == null) doc else old.copy(
            name = if (old.own && doc.own) "Photos" else old.name, files = old.files + doc.files, pages = old.pages + doc.pages, from = (old.from + doc.from).distinct(),
            whole = false, own = old.own || doc.own, secret = old.secret || doc.secret, mark = null
        )
        withContext(Dispatchers.IO) { if (old == null) null else problemOf(all, before) }?.let { drop(doc); error(it) }
        stopSuggesting()
        _attached.value = all
        weigh()
        keepDraft()
    }

    /** A document is there: what waited for it runs. */
    private fun goAhead() {
        val task = _waiting.value ?: _asking.value ?: return
        _waiting.value = null
        _asking.value = null
        // Such as pictures that couldn't be read.
        val note = _message.value
        ask(task.text, task.title)
        note?.let(::say)
    }

    /** Whether [replacing] takes the place of the document that waits for a question. */
    fun replace(yes: Boolean) {
        val doc = _replacing.value ?: return
        _replacing.value = null
        if (!yes) {
            drop(doc)
            _waiting.value = null
            return
        }
        removeAttached()
        _attached.value = doc
        weigh()
        keepDraft()
        goAhead()
    }

    /** Our own reasons are sentences; a library's message would mean nothing to the user. */
    private fun sentence(e: Exception) = e.message?.takeIf { e is IllegalStateException && it.endsWith(".") }
        ?: if (isFull(e)) "The phone is full. Make some room, then try again." else "This file can't be read. It may be damaged."

    private fun isFull(e: Throwable) = generateSequence(e) { it.cause }.any { "ENOSPC" in it.message.orEmpty() || "No space left" in it.message.orEmpty() }

    private suspend fun read(dir: File, uris: List<Uri>, name: String?): Attached {
        val kinds = uris.map(::kindOf)
        val sum = MessageDigest.getInstance("SHA-256")
        val doc = if (kinds.all { it == Kind.PICTURE }) {
            val work = File(dir, "work")
            try {
                val pages = PageStore(work)
                readPages(dir, uris.map { uri ->
                    currentCoroutineContext().ensureActive()
                    val f = pages.newFile()
                    copyIn(uri, f, sum)
                    ScanImaging.addPicture(pages, f, 0)
                }, name ?: nameOf(uris[0]))
            } finally {
                work.deleteRecursively()
            }
        } else {
            check(uris.size == 1) { "Choose one document, or pictures only." }
            val uri = uris[0]
            if (kinds[0] == Kind.PDF) {
                val copy = LockedPdf(nameOf(uri), File.createTempFile("locked", ".pdf", dir), from = uri)
                try {
                    copyIn(uri, copy.file)
                } catch (e: Exception) {
                    copy.file.delete()
                    throw e
                }
                return readPdf(dir, copy, "")
            } else {
                // DocText goes by the name's ending, which may say something else or nothing: "Letter v1.2".
                val extension = fileName(uri).substringAfterLast('.', "").takeIf { Kind.of(it) == kinds[0] } ?: when (kinds[0]) { Kind.WORD -> "docx"; Kind.SLIDES -> "pptx"; else -> "txt" }
                val copy = File.createTempFile("office", ".$extension", dir)
                try {
                    copyIn(uri, copy, sum)
                    val text = DocText.read(getApplication(), copy).joinToString("\n\n").trim()
                    check(text.isNotEmpty()) { "There is no text in this document." }
                    writeText(dir, nameOf(uri), text)
                } finally {
                    copy.delete()
                }
            }
        }
        return known(doc, uris, sum)
    }

    /** [doc] with where it came from: the documents of My files, or the checksum of what isn't from there. */
    private fun known(doc: Attached, uris: List<Uri>, sum: MessageDigest): Attached {
        val sources = library.sourcesOf(uris)
        return doc.copy(
            from = sources.map { it.id }, whole = library.docAt(uris.singleOrNull()) != null, mark = if (sources.isEmpty()) hex(sum) else null,
            secret = doc.secret || library.isPrivate(uris) && sources.none(library.tree::isPrivate)
        )
    }

    private fun hex(sum: MessageDigest) = sum.digest().joinToString("") { "%02x".format(it) }

    private fun kindOf(uri: Uri): Kind {
        val mime = getApplication<Application>().contentResolver.getType(uri).orEmpty()
        val byName = Kind.of(fileName(uri).substringAfterLast('.', ""))
        return when {
            mime == Attached.PDF -> Kind.PDF
            mime.startsWith("image/") -> Kind.PICTURE
            byName == Kind.PDF || byName == Kind.WORD || byName == Kind.SLIDES || byName == Kind.TEXT -> byName
            mime == Kind.mime("docx") || mime == Kind.mime("doc") -> Kind.WORD
            mime == Kind.mime("pptx") || mime == Kind.mime("ppt") -> Kind.SLIDES
            mime.startsWith("text/") -> Kind.TEXT
            byName == Kind.PICTURE || byName == Kind.OTHER -> Kind.PICTURE
            else -> error("The AI can't read this kind of file. Make a PDF of it first.")
        }
    }

    private fun writeText(dir: File, name: String, text: String): Attached {
        val f = File.createTempFile("text", ".txt", dir)
        f.writeText(text)
        return Attached(name, listOf(Attachment(f, Attached.TEXT)), 0)
    }

    private fun readPdf(dir: File, from: LockedPdf, password: String): Attached {
        val to = File.createTempFile("doc", ".pdf", dir)
        try {
            PdfTools.init(getApplication())
            val pages = PdfTools.unlock(from.file, to, password, reading = true)
            val sum = MessageDigest.getInstance("SHA-256").also { d -> DigestInputStream(from.file.inputStream(), d).use { it.copyTo(NOWHERE) } }
            from.file.delete()
            return known(Attached(from.name, listOf(Attachment(to, Attached.PDF)), pages, secret = password.isNotEmpty()), listOfNotNull(from.from), sum)
        } catch (e: LockedPdfException) {
            to.delete()
            throw NeedsPassword(from.copy(wrong = e.wrong))
        } catch (e: Exception) {
            to.delete()
            from.file.delete()
            throw e
        }
    }

    private suspend fun readPages(dir: File, pages: List<ScanPage>, name: String): Attached {
        check(pages.isNotEmpty()) { "There are no pages." }
        val files = ArrayList<Attachment>()
        try {
            for (page in pages) {
                currentCoroutineContext().ensureActive()
                val bmp = fit(ScanImaging.render(page, EDGE, DocFilter.Mode.ORIGINAL) ?: error("A picture can't be read."))
                val f = File.createTempFile("page", ".jpg", dir)
                files += Attachment(f, "image/jpeg")
                FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.JPEG, 88, it) }
                bmp.recycle()
            }
        } catch (e: Throwable) {
            files.forEach { it.file.delete() }
            throw e
        }
        return Attached(name, files, files.size)
    }

    /** Why [doc] doesn't fit beside [before], or null. The API's limits are for a whole chat, as each question sends all of it. */
    private fun problemOf(doc: Attached, before: List<Attached>): String? {
        val all = before + doc
        val files = all.flatMap { it.files }
        val which = if (before.isEmpty()) "This document is" else "The documents of this chat are together"
        return when {
            all.filter { it.isPdf }.sumOf { it.pages } > Claude.MAX_PAGES -> "$which too long for the AI, which reads up to ${Claude.MAX_PAGES} pages."
            files.count { it.mime == "image/jpeg" } > Claude.MAX_PICTURES -> "The AI reads up to ${Claude.MAX_PICTURES} pictures in a chat."
            all.filter { it.isText }.sumOf { d -> d.files.sumOf { it.file.readText().length } } > Claude.MAX_TEXT -> "$which too long for the AI."
            files.sumOf { it.file.length() } > Claude.MAX_BYTES -> "$which too big for the AI, which takes up to ${Claude.MAX_BYTES / MB} MB."
            else -> null
        }
    }

    private fun fit(b: Bitmap): Bitmap {
        val k = EDGE.toFloat() / maxOf(b.width, b.height)
        if (k >= 1f) return b
        return Bitmap.createScaledBitmap(b, (b.width * k).toInt().coerceAtLeast(1), (b.height * k).toInt().coerceAtLeast(1), true).also { b.recycle() }
    }

    // A document or a chat that is too big.

    /** Cancel, or [another] document instead. */
    fun leaveTooBig(another: Boolean = false) {
        val t = _tooBig.value ?: _cutting.value ?: return
        val task = _waiting.value ?: failed?.takeIf { it.typed.isEmpty() }?.let { Request(it.label.orEmpty(), it.question) }
        // The part may be on its way already.
        if (_cutting.value != null && _opening.value) {
            job?.cancel()
            _opening.value = false
        }
        _tooBig.value = null
        _cutting.value = null
        stopReading()
        // In a chat that became too long the document is part of the chat.
        if (t.where != TooBig.Where.CHAT && t.doc != _attached.value) drop(t.doc)
        if (another) removeAttached()
        _waiting.value = null
        if (nothingYet()) closeChat()
        if (another) {
            _waiting.value = task
            _choosing.value = true
        }
    }

    fun choosePart() {
        _cutting.value = _tooBig.value
        _tooBig.value = null
        say(null)
    }

    /** Pages [from] to [to], as they are numbered in the whole document. */
    fun usePages(from: Int, to: Int) {
        val doc = _cutting.value?.doc ?: return
        inNewChat(partOnly = true) { dir ->
            val files = if (doc.isPdf) {
                val f = File.createTempFile("doc", ".pdf", dir)
                PdfTools.init(getApplication())
                PdfTools.extract(doc.files.single().file, listOf((from - doc.first..to - doc.first).toList()), listOf(f))
                listOf(Attachment(f, Attached.PDF))
            } else doc.files.subList(from - doc.first, to - doc.first + 1).map { copy(it, dir) }
            doc.copy(files = files, pages = to - from + 1, part = if (from == to) "page $from" else "pages $from to $to", first = from)
        }
    }

    fun useText(text: String) {
        val doc = _cutting.value?.doc ?: return
        inNewChat(partOnly = true) { dir -> doc.copy(files = writeText(dir, doc.name, text).files, pages = 0, part = "part of the text") }
    }

    /** The whole document in a chat of its own. */
    fun startNewChat() {
        val t = _tooBig.value ?: return
        if (t.where == TooBig.Where.CHAT && !t.fitsAlone) return choosePart()
        inNewChat(partOnly = false) { dir -> t.doc.copy(files = t.doc.files.map { copy(it, dir) }) }
    }

    private fun copy(a: Attachment, dir: File) = a.copy(file = a.file.copyTo(File(dir, a.file.name)))

    /**
     * Leaves this chat for a new one with the document from [make]; the task or question that was
     * waiting goes along. A part of a document that was added to this chat stays here if it fits.
     */
    private fun inNewChat(partOnly: Boolean, make: suspend (File) -> Attached) {
        if (_opening.value) return
        val from = _cutting.value ?: _tooBig.value ?: return
        val before = _turns.value.mapNotNull { it.attached }
        _opening.value = true
        say(null)
        job = viewModelScope.launch {
            val dir = store.newChat()
            var problem: String?
            try {
                val doc = withContext(Dispatchers.IO) { make(dir) }
                if (partOnly && from.where == TooBig.Where.ADDED && withContext(Dispatchers.IO) { problemOf(doc, before) } == null) {
                    val here = checkNotNull(_chat.value)
                    val moved = withContext(Dispatchers.IO) { doc.copy(files = doc.files.map { copy(it, here) }).also { dir.deleteRecursively() } }
                    _cutting.value = null
                    drop(from.doc)
                    add(moved, before)
                    _opening.value = false
                    if (_replacing.value == null) goAhead()
                    return@launch
                }
                problem = withContext(Dispatchers.IO) { problemOf(doc, emptyList()) }
                if (problem == null) {
                    val task = failed ?: (_waiting.value ?: _asking.value)?.let { Sent(it.text, it.title) }
                    val typed = input.value
                    val outside = direct
                    leave(keepDraft = false)
                    // From here on nothing may suspend: closing the chat ended this job.
                    direct = outside
                    _chat.value = dir
                    _attached.value = doc
                    weigh()
                    // The next question may be there already; the one that goes along leaves the field.
                    input.value = typed
                    if (task != null) submit(task) else keepDraft()
                    return@launch
                }
            } catch (e: Exception) {
                withContext(NonCancellable + Dispatchers.IO) { dir.deleteRecursively() }
                ensureActive()
                Log.w("PrintJet", "part not made", e)
                problem = sentence(e)
            } catch (e: OutOfMemoryError) {
                problem = "This document is too big for this phone."
            }
            withContext(NonCancellable + Dispatchers.IO) { dir.deleteRecursively() }
            ensureActive()
            _opening.value = false
            say(if (partOnly) problem?.replace("This document is", "This part is still") else problem)
        }
    }

    /** Reads the text of [doc] on the phone, to choose a part of it or to look at it. */
    fun readText(doc: Attached) {
        stopReading()
        textJob = viewModelScope.launch {
            _text.value = try {
                val pages = if (doc.isText) withContext(Dispatchers.IO) { doc.files.map { it.file.readText() } }
                else if (doc.isPdf) DocText.read(getApplication(), doc.files.single().file) { done, of -> if (isActive) _text.value = ReadText(done, of) }
                else doc.files.flatMapIndexed { i, a ->
                    _text.value = ReadText(i, doc.files.size)
                    DocText.read(getApplication(), a.file)
                }
                val text = pages.filter { it.isNotBlank() }.joinToString("\n\n")
                if (text.isEmpty()) ReadText(problem = "No text was found in this document.") else ReadText(text = text)
            } catch (e: Exception) {
                ensureActive()
                Log.w("PrintJet", "text not read", e)
                ReadText(problem = e.message?.takeIf { it.endsWith(".") } ?: "The text of this document can't be read.")
            } catch (e: OutOfMemoryError) {
                ReadText(problem = "This document is too big for this phone.")
            }
        }
    }

    fun stopReading() {
        textJob?.cancel()
        textJob = null
        _text.value = ReadText()
    }

    // Questions and answers.

    /** [question] is what the AI gets; the chat shows [label] for it. [typed] is the user's own part of it, and [task] what that was for. */
    private class Sent(val question: String, val label: String?, val typed: String = "", val task: Request? = null)

    /** Sends what was typed: a question, or the answer to what a task has to know. */
    fun send() {
        val typed = input.value.trim()
        val task = _asking.value ?: return ask(typed)
        if (typed.isNotEmpty()) submit(Sent(task.with(typed), "${task.title}: $typed", typed, task))
    }

    /** Sends [question], shown as [label] if there is one, with the added document. */
    fun ask(question: String, label: String? = null) = question.trim().let { q -> submit(Sent(q, label, if (label == null) q else "")) }

    /** On a problem everything goes back to where it was: the text into its field, the task and the document beside it. */
    private fun submit(s: Sent) {
        val dir = _chat.value ?: return
        if (s.question.isEmpty() || _writing.value != null || _opening.value) return
        stopSuggesting()
        val before = _turns.value
        val doc = _attached.value
        val turns = before + Turn(true, s.question, doc, s.label)
        val title = turns.firstNotNullOfOrNull { it.attached?.name } ?: _title.value ?: turns.first().shown.take(60)
        val asked = newClaude()
        claude = asked
        sent = s
        failed = null
        _asking.value = null
        _turns.value = turns
        _attached.value = null
        _writing.value = ""
        weigh()
        say(null)
        if (input.value.trim() == s.typed) input.value = ""
        keepDraft()
        job = viewModelScope.launch {
            val scope: CoroutineScope = this
            var problem: String? = null
            var tooBig = false
            var share: Double? = null
            var full = false
            try {
                val text = withContext(Dispatchers.IO) { asked.ask(turns) { synchronized(asked) { if (scope.isActive) _writing.value = it.removeSuffix(Claude.CUT_OFF) } } }
                val answer = Turn(false, text.removeSuffix(Claude.CUT_OFF), cutOff = text.endsWith(Claude.CUT_OFF))
                if (answer.text.isNotBlank()) {
                    _turns.value += answer
                    sent = null
                    _title.value = title
                    // The answer is there, whatever becomes of its copy.
                    full = !keep(dir, title)
                } else if (answer.cutOff) {
                    tooBig = true
                    problem = "This leaves the AI no room for an answer."
                } else problem = ""
            } catch (e: AiException) {
                ensureActive()
                problem = e.message
                tooBig = e.tooBig
                share = e.share
            } catch (e: Exception) {
                ensureActive()
                Log.w("PrintJet", "AI", e)
                problem = "Something went wrong. Try again."
            } catch (e: OutOfMemoryError) {
                ensureActive()
                problem = "This document is too big for this phone."
            }
            _writing.value = null
            if (problem == null) {
                keepDraft()
                if (full) say("This chat couldn't be kept in the history. The phone may be full.")
                if (stopped !== asked) suggestNext()
                return@launch
            }
            _turns.value = _turns.value.dropLast(1)
            if (_attached.value == null) _attached.value = doc
            if (_asking.value == null) _asking.value = s.task
            input.value = both(s.typed, input.value)
            failed = s
            weigh()
            keepDraft()
            val part = doc ?: before.lastOrNull { it.attached != null }?.attached
            if (tooBig && part != null) {
                val alone = before.isNotEmpty() && withContext(Dispatchers.IO) { problemOf(part, emptyList()) } == null
                _tooBig.value = TooBig(problem, part, if (before.isEmpty()) TooBig.Where.FIRST else TooBig.Where.CHAT, alone, share ?: 0.5)
            } else if (tooBig && before.isEmpty()) say("This text is too long for the AI. Shorten it, then send it again.")
            else if (tooBig) say("This chat has become too long for the AI.", Fix.NEW_CHAT)
            else if (problem.isNotEmpty()) say(problem, Fix.RETRY)
        }
    }

    /** A cut-off answer goes on in a new one. */
    fun goOn() = ask("Go on exactly where your last answer stopped. Repeat nothing, and say nothing about it.", GO_ON)

    /** Writes the open chat into the history, as it is now, even if it is left in this moment; false if that failed. */
    private suspend fun keep(dir: File, title: String, asked: Boolean = true): Boolean {
        if (!_kept.value) return true
        val turns = _turns.value
        return onDisk { runCatching { store.write(dir, title, turns, asked) }.onFailure { Log.w("PrintJet", "chat not kept", it) }.isSuccess }
    }

    /** Stops the answer; what was written stays. */
    fun stop() {
        // Closing a connection can block, and Android forbids network work on the main thread.
        val c = claude ?: return
        stopped = c
        viewModelScope.launch(Dispatchers.IO) { c.stop() }
    }

    /** The last question in the user's own words. */
    private fun typed() = _turns.value.lastOrNull { it.fromUser && it.label == null }?.text

    private fun done() = _turns.value.filter { it.fromUser }.map { it.shown }

    /** After an answer; the answer doesn't wait for them. */
    private fun suggestNext() {
        val question = _turns.value.lastOrNull { it.fromUser }?.shown ?: return
        val answer = _turns.value.last().text
        suggest(Suggestions.AFTER_ANSWER, emptyList(), Suggestions.afterAnswer(question, answer, done().dropLast(1), typed()))
    }

    /** What could be asked about the added document; it is sent for that. */
    fun suggestForDocument() {
        val doc = _attached.value ?: return
        if (_writing.value != null || _opening.value || _suggesting.value) return
        say(null)
        _suggesting.value = true
        suggest(Suggestions.FOR_DOCUMENT, doc.files, Suggestions.forDocument(done(), typed())) {
            _suggesting.value = false
            if (_suggestions.value.isEmpty()) say("There are no suggestions now. Type a question of your own.")
        }
    }

    private fun suggest(count: Int, files: List<Attachment>, prompt: String, end: () -> Unit = {}) {
        val asked = newClaude()
        suggester = asked
        suggestJob = viewModelScope.launch {
            val reply = withContext(Dispatchers.IO) {
                try {
                    asked.extract(prompt, files, Suggestions.schema)
                } catch (e: Exception) {
                    Log.i("PrintJet", "no suggestions: ${e.javaClass.simpleName}")
                    null
                } catch (e: OutOfMemoryError) {
                    null
                }
            }
            ensureActive()
            suggester = null
            _suggestions.value = Suggestions.usable(reply, count, done())
            end()
        }
    }

    private fun stopSuggesting() {
        suggestJob?.cancel()
        suggestJob = null
        suggester?.let { c -> viewModelScope.launch(Dispatchers.IO) { c.stop() } }
        suggester = null
        _suggestions.value = emptyList()
        _suggesting.value = false
    }

    override fun close() = closeChat()

    /** Back to the start screen. An answer being written stops; what isn't sent yet stays as a draft, if it is worth that ([loses]). */
    fun closeChat() = leave(keepDraft = true)

    private fun leave(keepDraft: Boolean) {
        stopSuggesting()
        stopReading()
        _waiting.value = null
        _choosing.value = false
        direct = false
        val dir = _chat.value
        val draft = if (dir != null && keepDraft && mayDraft()) unsent().takeIf { it.isWork } else null
        failed = null
        say(null)
        if (dir == null) return
        val c = claude
        val running = job
        synchronized(c ?: this) {
            running?.cancel()
            _writing.value = null
        }
        claude = null
        sent = null
        _chat.value = null
        _title.value = null
        _turns.value = emptyList()
        _attached.value = null
        _locked.value = null
        _opening.value = false
        _asking.value = null
        _tooBig.value = null
        _cutting.value = null
        _replacing.value = null
        _kept.value = true
        input.value = ""
        viewModelScope.launch {
            saved = onDisk {
                runCatching { store.writeDraft(dir, draft) }.onFailure { Log.w("PrintJet", "draft not kept", it) }
                handedOn.deleteRecursively()
                list()
            }
            withContext(Dispatchers.IO) { c?.stop() }
            // It may still be writing into the chat's folder, for long if a file comes from the internet.
            running?.join()
            // Somebody may have opened the chat again meanwhile.
            if (_chat.value != dir) onDisk { store.tidy(dir) }
        }
    }

    // What to do with an answer or the document afterwards.

    /** The document of the chat that was added last. */
    fun document(): Attached? = _attached.value ?: _turns.value.lastOrNull { it.attached != null }?.attached

    /** It as it is in My files, if it is one whole document from there. */
    private fun inLibrary(doc: Attached): Doc? = documents(doc).singleOrNull()?.takeIf { doc.whole && !library.tree.isBinned(it) }

    /** The Word or text file in My files that [doc] is, to be shown as it is laid out; null if only its text is there. */
    fun original(doc: Attached): File? = if (doc.isText && doc.part == null) inLibrary(doc)?.let(library::fileOf) else null

    /** Whether there is more to see of [doc] than its text. */
    fun canShow(doc: Attached): Boolean = !doc.isText || original(doc) != null

    /** Those of My files it was made from. */
    private fun documents(doc: Attached): List<Doc> = library.tree.let { t -> doc.from.mapNotNull { t[it] } }

    /** Which of the tools offered after the first answer can work on [doc]. */
    fun tools(doc: Attached): List<Tool> = listOf(Tool.SIGN, Tool.EDIT, Tool.TEXT, Tool.CONVERT).filter { tool ->
        // Convert has nothing for some files of the kinds it takes, such as web pages.
        !doc.isText || inLibrary(doc)?.let { it.kind in tool.takes && (tool != Tool.CONVERT || Converters.formats(it.extension).isNotEmpty()) } == true
    }

    /** Where the copies for other tools are; they go with the chat. */
    private val handedOn get() = File(getApplication<Application>().cacheDir, "ask")

    /** The document for [tool]: the one in My files, so that it can be replaced there, or a copy under its own name. */
    suspend fun fileFor(doc: Attached, tool: Tool): Uri? {
        inLibrary(doc)?.takeIf { it.kind in tool.takes }?.let { return library.uriOf(it) }
        return try {
            withContext(Dispatchers.IO) {
                val dir = handedOn.apply { deleteRecursively(); mkdirs() }
                val file = if (doc.isPdf) doc.files.single().file.copyTo(File(dir, "${Library.clean(doc.name)}.pdf"))
                else File(dir, "${Library.clean(doc.name)}.pdf").also { out ->
                    ScanImaging.writePdf(doc.files.map { ScanPage(it.file.name, it.file, 0, 0) }, out, DocFilter.Mode.ORIGINAL, Paper.A4)
                }
                library.madeFrom(file, documents(doc), doc.secret)
                Uri.fromFile(file)
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            Log.w("PrintJet", "document not handed on", e)
            say("The document couldn't be opened there. The phone may be full.")
            null
        }
    }

    /** Answer [i] with those before it that it goes on from, which were cut off: the turn of the first, and all their text. */
    private fun inFull(i: Int): Pair<Int, String> {
        val turns = _turns.value
        var first = i
        while (turns.getOrNull(first - 1)?.label == GO_ON && first >= 2) first -= 2
        return first to (first..i step 2).map { turns[it].text }.reduce { a, b ->
            // The AI is told to go on in the middle of a line, but it leaves out the space.
            a + (if (a.last().isWhitespace() || b.first().isWhitespace()) "" else if (Regex("[#|*-]|\\d+\\.").matchesAt(b, 0)) "\n" else " ") + b
        }
    }

    /** Whether answer [i] is worth a Word file: a longer one, or a translation. One that goes on below is kept from there. */
    fun suitsWord(i: Int): Boolean {
        val turns = _turns.value
        if (i !in turns.indices || turns.getOrNull(i + 1)?.label == GO_ON && turns.getOrNull(i + 2) != null) return false
        val (first, text) = inFull(i)
        return text.length >= 250 || text.lines().size > 5 || turns.getOrNull(first - 1)?.label?.startsWith(AskTask.TRANSLATE.title) == true
    }

    /** Keeps answer [i] as a Word file in My files, in [into] (ToolHost.into) or beside the document; false if it didn't work, which the user is told. */
    suspend fun saveWord(i: Int, into: String? = null): Boolean {
        val dir = _chat.value ?: return false
        if (i !in _turns.value.indices) return false
        val answer = inFull(i).second
        // Of all that was asked about: the answer can hold something of each.
        val sources = _turns.value.take(i).mapNotNull { it.attached }.asReversed().flatMap(::documents).distinctBy { it.id }
        val beside = sources.firstOrNull { !library.tree.isBinned(it) }
        try {
            val word = withContext(Dispatchers.IO) {
                val name = Library.clean(Markdown.plain(answer).lineSequence().map { it.trim(' ', '•', '☐', '☑', '\t') }.firstOrNull { it.isNotEmpty() }.orEmpty().take(15))
                val file = File.createTempFile("answer", ".docx", getApplication<Application>().cacheDir)
                try {
                    Markdown.writeDocx(answer, file)
                    val folder = into?.takeIf(library.tree::hasFolder) ?: if (beside != null) beside.folder else library.folderFor(AutoFolder.CONVERTED)
                    library.add(file, name, folder, from = sources)
                } finally {
                    file.delete()
                }
            }
            if (_chat.value != dir) return true
            _turns.value = _turns.value.mapIndexed { n, t -> if (n == i) t.copy(word = word.id) else t }
            // While a new answer is being written, that one saves the chat.
            if (_writing.value == null) _title.value?.let { keep(dir, it, asked = false) }
            return true
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            Log.w("PrintJet", "answer not kept", e)
            say("The Word file couldn't be saved. The phone may be full.")
            return false
        }
    }

    private fun copyIn(uri: Uri, to: File, sum: MessageDigest? = null) {
        val input = getApplication<Application>().contentResolver.openInputStream(uri) ?: error("This file can't be opened.")
        (if (sum == null) input else DigestInputStream(input, sum)).use { i -> FileOutputStream(to).use { o -> i.copyTo(o) } }
    }

    private fun fileName(uri: Uri): String = runCatching {
        getApplication<Application>().contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/').orEmpty()

    private fun nameOf(uri: Uri): String = fileName(uri).substringBeforeLast('.').takeIf { it.isNotBlank() } ?: "Document"

    private class NeedsPassword(val pdf: LockedPdf) : Exception()

    private companion object {
        /** The API takes no larger pictures than 2000 once a chat has more than 20. */
        const val EDGE = 1990
        const val MB = 1024L * 1024
        const val GO_ON = "Go on"

        // What Android keeps when it closes PrintJet: the open chat and the task that waits for its document.
        const val CHAT = "chat"
        const val DIRECT = "direct"
        const val WAITING = "waiting"

        val NOWHERE = object : OutputStream() {
            override fun write(b: Int) = Unit
            override fun write(b: ByteArray, from: Int, count: Int) = Unit
        }
    }
}
