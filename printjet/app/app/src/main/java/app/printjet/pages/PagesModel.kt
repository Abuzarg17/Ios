package app.printjet.pages

import android.app.Application
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.lifecycle.viewModelScope
import app.printjet.files.Doc
import app.printjet.files.FilePrefs
import app.printjet.files.Library
import app.printjet.files.Losses
import app.printjet.files.NewDoc
import app.printjet.pdftools.LockedPdfException
import app.printjet.pdftools.PdfFile
import app.printjet.pdftools.PdfModel
import app.printjet.pdftools.PdfTools
import app.printjet.receipt.ReceiptData
import app.printjet.scan.Corners
import app.printjet.scan.PageStore
import app.printjet.scan.ScanImaging
import app.printjet.ui.PageInView
import app.printjet.ui.Shortcut
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Which part of the Pages tool is open. */
sealed interface Place {
    /** All pages, to choose and to order. */
    data object Grid : Place

    /** One page after the other, the page [id] first. */
    data class One(val id: Long) : Place

    data class Cropping(val id: Long) : Place
    data object Numbers : Place
    data object Foot : Place
}

/** What was just done, with a way back or a way to do more of it. It goes by itself, unless it [stays] until something else is done. */
class Notice(val text: String, val action: String = "Undo", val stays: Boolean = false, val run: () -> Unit)

/** The document [name] (null: none) would lose its password or its owner's limits, and there is what else is [lost], a sentence for each; [goOn] does it all the same. */
class Unprotects(val name: String?, val lost: List<String>, val goOn: () -> Unit)

/** Where chosen pages go: to the end of a document of My files, or into a new one in a folder (null: the top). */
sealed interface PageTarget {
    data class Document(val doc: Doc) : PageTarget
    data class Folder(val id: String?, val name: String) : PageTarget
}

/**
 * Pages: their order, new ones, cropping, numbers, footers and backgrounds. Everything is a
 * change of [edit], so each step can be undone; files are only written when the document is
 * saved, or when pages go to another one.
 */
class PagesModel(app: Application) : PdfModel(app, "pages") {

    private val library = Library.of(app)
    private val prefs = app.getSharedPreferences("printjet-pages", Context.MODE_PRIVATE)
    val pictures = PagePictures()
    val setter = StampSetter(app)

    private val _edit = MutableStateFlow<PagesEdit?>(null)
    val edit: StateFlow<PagesEdit?> = _edit

    /** The document as its file has it; null if there is none that could be gone back to: new pages that came without a document. */
    private val _saved = MutableStateFlow<PagesEdit?>(null)
    val saved: StateFlow<PagesEdit?> = _saved

    private val past = ArrayDeque<PagesEdit>()
    private val future = ArrayDeque<PagesEdit>()
    private val _history = MutableStateFlow(false to false)

    /** Whether there is something to undo, and to do again. */
    val history: StateFlow<Pair<Boolean, Boolean>> = _history

    /** Steps with the same mark that follow each other are one for Undo: a slider being moved, a text being typed. */
    private var step: Any? = null

    private val _chosen = MutableStateFlow<Set<Long>>(emptySet())
    val chosen: StateFlow<Set<Long>> = _chosen

    private val _place = MutableStateFlow<Place>(Place.Grid)
    val place: StateFlow<Place> = _place

    private val _notice = MutableStateFlow<Notice?>(null)
    val notice: StateFlow<Notice?> = _notice

    /** The page turned last, how far, and what was said about it. */
    private var turned: Triple<Long, Int, Notice>? = null

    /** The frames drawn on the crop screen, by page: each step, the last one counts. In points of the page as its file has it. */
    val frames = MutableStateFlow<Map<Long, List<Corners>>>(emptyMap())

    /** The choice of what to add is open. */
    val adding = MutableStateFlow(false)

    /** A page to scroll to, just added. */
    val look = MutableStateFlow<Long?>(null)

    /** What to go to once there is a file. */
    private val _asked = MutableStateFlow<Shortcut?>(null)
    val asked: StateFlow<Shortcut?> = _asked

    /** The page that was read where the document was open before, from 0. */
    var first = 0
        private set

    /** Asked before a document loses its protection, or something else for good. */
    private val _unprotects = MutableStateFlow<Unprotects?>(null)
    val unprotects: StateFlow<Unprotects?> = _unprotects

    val hintSeen = MutableStateFlow(prefs.getBoolean("hint", false))

    private var lastId = 0L

    /** What [work] is doing: it ends with the document, whose screen it would otherwise report to. */
    private var job: Job? = null

    /** Pictures that wait until something else is done. */
    private val waiting = mutableListOf<Job>()

    /** How many lots of pictures are on their way into the document. What the camera took may exist nowhere else, so leaving asks. */
    private val _coming = MutableStateFlow(0)
    val coming: StateFlow<Int> = _coming

    /** The document that was made of pictures because none was open. */
    private var fresh: Uri? = null

    /** The document in My files that is open here, if it is one, and still as it was opened: another tool may have changed it since. */
    fun own(): Doc? = place()?.takeIf { it.changed == version }

    /** The same, whatever has become of it: new documents go beside it. */
    private fun place(): Doc? = library.docAt(files.value.firstOrNull()?.from)?.takeUnless(library.tree::isBinned)

    /** Another tool has changed the document since it was opened here: nothing may be taken out of that one, nor may it go. */
    private fun isNewer() = place() != null && own() == null

    private fun newer() = "“${place()?.name}” was changed after you opened it here. Open it again first."

    /** Which state of the document is open here (Doc.changed); moving pages out of it makes it another. */
    val version: Long? get() = files.value.firstOrNull()?.version

    /** What [make] made last is the document in My files now: that is what later changes are compared with. */
    override fun replaced(doc: Doc) {
        _saved.value = editMade
        super.replaced(doc)
    }

    /** All documents that pages come from; what is made of them is as private as the most private one. */
    private fun sources() = library.sourcesOf(files.value.mapNotNull { it.from })

    override fun open(files: List<Uri>, shortcut: Shortcut?) {
        _asked.value = shortcut
        super.open(files, shortcut)
    }

    override suspend fun opened(file: PdfFile) {
        val open = _edit.value
        val found = withContext(Dispatchers.IO) {
            // They get the document's watermark when it is written; until then they show none.
            PageFile.read(file.file, unmark = open != null && !open.mixed)
        }
        first = if (_edit.value != null) first else PageInView.take(file.from).coerceIn(found.parts.indices)
        val new = found.parts.mapIndexed { i, p -> EditPage(++lastId, p, back = found.backs[i]) }
        if (_edit.value != null) {
            added(new)
            return
        }
        PagesEdit(file.file, new, found.numbering, found.footer, found.mark, found.mixed).let {
            _saved.value = it.takeIf { file.from != fresh }
            _edit.value = it
        }
        if (first > 0) look.value = new[first].id
        when (_asked.value) {
            Shortcut.ADD_PAGE -> adding.value = true
            Shortcut.NUMBERING -> openNumbers()
            Shortcut.FOOTER -> go(Place.Foot)
            else -> {}
        }
        _asked.value = null
    }

    override fun forgot() {
        job?.cancel()
        _edit.value = null
        _saved.value = null
        past.clear()
        future.clear()
        _history.value = false to false
        _chosen.value = emptySet()
        _place.value = Place.Grid
        _notice.value = null
        adding.value = false
        look.value = null
        editMade = null
        _unprotects.value = null
        scanWas = null
        frames.value = emptyMap()
        viewModelScope.launch { pictures.forget() }
    }

    override val losesWork: Boolean get() = _edit.value.let { it != null && it != _saved.value } || _coming.value > 0

    override fun close() {
        _asked.value = null
        waiting.forEach { it.cancel() }
        waiting.clear()
        super.close()
    }

    override fun onCleared() {
        pictures.drop()
        super.onCleared()
    }

    fun go(place: Place) {
        if (place !is Place.Cropping) frames.value = emptyMap()
        _place.value = place
        _notice.value = null
        step = null
    }

    /** Another page of the same screen. */
    fun see(id: Long) {
        val new = when (val at = _place.value) {
            is Place.One -> at.copy(id = id)
            is Place.Cropping -> at.copy(id = id)
            else -> return
        }
        if (new == _place.value) return
        _place.value = new
        if (_notice.value?.stays != true) _notice.value = null
    }

    fun note(notice: Notice?) {
        _notice.value = notice
    }

    fun gotHint() {
        hintSeen.value = true
        prefs.edit().putBoolean("hint", true).apply()
    }

    /** A step that can be undone; see [step] for [mark]. False if there is nothing to change. */
    fun change(mark: Any? = null, by: (PagesEdit) -> PagesEdit): Boolean {
        val old = _edit.value ?: return false
        val new = by(old)
        if (new == old) return false
        if (mark == null || mark != step) past.addLast(old)
        step = mark
        future.clear()
        _notice.value = null
        show(new)
        return true
    }

    fun undo() = back(past, future)

    fun redo() = back(future, past)

    private fun back(from: ArrayDeque<PagesEdit>, to: ArrayDeque<PagesEdit>) {
        val now = _edit.value ?: return
        val then = from.removeLastOrNull() ?: return
        to.addLast(now)
        step = null
        _notice.value = null
        show(then)
    }

    private fun show(new: PagesEdit) {
        _edit.value = new
        _history.value = past.isNotEmpty() to future.isNotEmpty()
        val ids = new.pages.map { it.id }.toSet()
        _chosen.value = _chosen.value.filter { it in ids }.toSet()
        val at = (_place.value as? Place.One)?.id ?: return
        if (at !in ids) _place.value = Place.One(new.pages.first().id)
    }

    fun tap(id: Long) {
        _chosen.value = _chosen.value.let { if (id in it) it - id else it + id }
    }

    /**
     * A finger holds this page. If others are chosen it joins them, and they all go along; back come
     * the pages it holds. None, and nothing is chosen, if these would be all there are: they have nowhere to go.
     */
    fun hold(id: Long): Set<Long> {
        val held = _chosen.value + id
        if (held.size == _edit.value?.pages?.size) return emptySet()
        if (_chosen.value.isNotEmpty()) _chosen.value = held
        return held
    }

    fun chooseAll(all: Boolean) {
        _chosen.value = if (all) _edit.value?.pages.orEmpty().map { it.id }.toSet() else emptySet()
    }

    fun turn(ids: Set<Long>) = change { it.turned(ids, 90) }

    /** Taps on Turn for one page in a row, for All pages: the others get the same angle on top of their own. */
    fun turnOne(id: Long) {
        val by = (turned?.takeIf { it.first == id && it.third === _notice.value }?.second ?: 0) + 90
        turn(setOf(id))
        val others = _edit.value?.pages.orEmpty().map { it.id }.filter { it != id }.toSet()
        if (others.isEmpty()) return
        val notice = Notice("Page turned", "Turn all pages", stays = true) { change { it.turned(others, by) } }
        turned = Triple(id, by, notice)
        _notice.value = notice
    }

    /** Removes pages; there must be others. */
    fun delete(ids: Set<Long>) {
        val pages = _edit.value?.pages ?: return
        if (pages.all { it.id in ids }) return
        // On the page screen the next one shows, or the one before the last.
        val at = (_place.value as? Place.One)?.id
        if (at != null && at in ids) {
            val i = pages.indexOfFirst { it.id == at }
            val next = pages.drop(i).firstOrNull { it.id !in ids } ?: pages.take(i).last { it.id !in ids }
            _place.value = Place.One(next.id)
        }
        change { it.without(ids) }
        _notice.value = Notice("${pages(ids.size)} deleted") { undo() }
    }

    /** Each page once more, right after itself. */
    fun duplicate(ids: Set<Long>) {
        change { e -> e.copy(pages = e.pages.flatMap { if (it.id in ids) listOf(it, it.copy(id = ++lastId)) else listOf(it) }) }
        _notice.value = Notice("${pages(ids.size)} duplicated") { undo() }
    }

    fun move(ids: Set<Long>, to: Int) = change { it.moved(ids, to) }

    /** Adds pages at the end. */
    private fun added(new: List<EditPage>) {
        if (new.isEmpty()) return
        change { it.copy(pages = it.pages + new) }
        look.value = new.first().id
        _notice.value = Notice("${pages(new.size)} added at the end") { undo() }
    }

    private fun newFile(): File {
        dir.mkdirs()
        return File.createTempFile("page", ".pdf", dir)
    }

    /** The files that one piece of work makes: if it fails or is left, they go. */
    private inner class Work {
        val made = mutableListOf<File>()
        fun newFile(): File = this@PagesModel.newFile().also { made += it }
    }

    /** Work that ends with a sentence for the user if it fails. */
    private fun work(what: String, block: suspend Work.() -> Unit) {
        if (busy.value != null) return
        say(null)
        val work = Work()
        job = viewModelScope.launch {
            try {
                working(what) {
                    PdfTools.init(getApplication())
                    work.block()
                }
            } catch (e: Throwable) {
                work.made.forEach { it.delete() }
                // Whoever has left the tool wants to hear nothing more about its work.
                ensureActive()
                Log.w("PrintJet", "pages: $what", e)
                say(
                    when {
                        e is OutOfMemoryError -> "These pages are too big for this phone."
                        e.message?.endsWith(".") == true -> e.message
                        else -> "That didn't work. The document is as it was. The phone may be full."
                    }
                )
            }
        }
    }

    /**
     * Pages of pictures; [files] are gone afterwards. Without a document, because Android closed
     * PrintJet while the camera was open, they become a new one: they may exist nowhere else.
     */
    fun addPictures(files: List<File>) {
        say(null)
        waiting.removeAll { it.isCompleted }
        waiting += viewModelScope.launch {
            _coming.value += 1
            try {
                while (busy.value != null) busy.first { it == null }
                // Said since they came: of others that couldn't even be copied, or by what they waited for.
                val told = message.value
                var made: File? = null
                work("Adding pages") {
                    val parts = files.mapNotNull { f ->
                        currentCoroutineContext().ensureActive()
                        val to = newFile()
                        runCatching { PageSources.picture(getApplication(), f, to) }.onFailure { Log.w("PrintJet", "picture not added", it); to.delete() }.getOrNull().also { f.delete() }
                    }
                    val not = files.size - parts.size
                    val problem = if (not == 0) null else if (files.size == 1) "This picture can't be read." else "$not of ${files.size} pictures can't be read."
                    val new = parts.map { EditPage(++lastId, it) }
                    if (_edit.value == null && new.isNotEmpty()) {
                        val out = File(ScanImaging.sharedDir(getApplication()), "New pages.pdf")
                        PageFile.write(getApplication(), PagesEdit(new[0].part.file, new), out)
                        made = out
                    }
                    withContext(Dispatchers.Main) {
                        if (made == null) added(new)
                        if (problem != null) say(problem)
                    }
                }
                say(told)
                job?.join()
                made?.let {
                    val problem = message.value
                    library.madeFrom(it, emptyList())
                    fresh = Uri.fromFile(it)
                    add(listOf(Uri.fromFile(it)), single = true)
                    say(problem)
                    // Until it is open they are only in a loose file.
                    // The job and not [busy]: it can be open and done with before busy is looked at.
                    opening?.join()
                }
            } finally {
                files.forEach { it.delete() }
                _coming.value -= 1
            }
        }
    }

    fun addBlank(size: PageSize) = work("Adding a page") {
        val part = PageSources.blank(size, newFile())
        withContext(Dispatchers.Main) { added(listOf(EditPage(++lastId, part))) }
    }

    /** Applies the frames drawn on the crop screen; one that takes in the whole page takes the crop off. */
    fun crop(frames: Map<Long, Corners>, done: () -> Unit) = work("Cropping") {
        val now = checkNotNull(_edit.value)
        val crops = frames.mapNotNull { (id, c) ->
            val page = now.pages.firstOrNull { it.id == id } ?: return@mapNotNull null
            id to when {
                Crop.isStraight(c) -> Crop.straight(c).let { s -> Crop(s).takeUnless { it.left < 1 && it.top < 1 && it.right > page.part.width - 1 && it.bottom > page.part.height - 1 } }
                else -> Crop(c, PageSources.straightened(getApplication(), page.part, c, newFile()))
            }
        }.toMap()
        withContext(Dispatchers.Main) {
            change { e -> e.edited(crops.keys) { it.copy(crop = crops[it.id]) } }
            done()
        }
    }

    /** Leaves the crop screen without what was drawn there, also while that is being applied. */
    fun leaveCrop(id: Long) {
        job?.cancel()
        go(Place.One(id))
    }

    /** A step on the crop screen: the frame of page [id] is now this one. */
    fun framed(id: Long, frame: Corners) {
        frames.value += id to frames.value[id].orEmpty() + frame
    }

    /** Numbering: all pages get numbers at once, as the last time, and then its settings show. */
    fun openNumbers() {
        go(Place.Numbers)
        if (_edit.value?.numbering == null) change { it.copy(numbering = Numbering.of(remembered("numbering")).copy(first = true)) }
    }

    fun number(n: Numbering?) {
        // Taking them off is a step of its own, so that Undo brings back what was there just before.
        change(NUMBERS.takeIf { n != null }) { it.copy(numbering = n) }
        if (n != null) prefs.edit().putString("numbering", n.toJson().toString()).apply()
    }

    /** The document's footer, or an empty one that looks like the last. */
    fun footer(): Footer = _edit.value?.footer ?: Footer.of(remembered("footer")).copy(text = "", first = true)

    /** A footer without text is none. */
    fun foot(f: Footer) {
        change(FOOTER) { it.copy(footer = f.takeIf { f.text.isNotBlank() }) }
        prefs.edit().putString("footer", f.copy(text = "").toJson().toString()).apply()
    }

    /** A step of its own, as for [number]. */
    fun removeFooter() = change { it.copy(footer = null) }

    private fun remembered(key: String): JSONObject? = prefs.getString(key, null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    /** What a new file of these pages is called, without ".pdf". */
    fun nameFor(ids: Collection<Long>): String {
        val name = files.value.firstOrNull()?.name ?: "Document"
        val at = _edit.value?.pages.orEmpty().mapIndexedNotNull { i, p -> if (p.id in ids) i + 1 else null }
        return when {
            at.size == _edit.value?.pages?.size -> Library.clean(name)
            at.size == 1 -> Library.clean(name, " page ${at[0]}")
            at.last() - at.first() == at.size - 1 -> Library.clean(name, " pages ${at.first()}-${at.last()}")
            else -> Library.clean(name, " ${at.size} pages")
        }
    }

    /** What is kept beside what [make] made last, in My files; for the pages of a scan see [keepsScan]. */
    suspend fun side(): File? = withContext(Dispatchers.IO) {
        own()?.let(::holdScan)
        editMade?.let(::sideFor)
    }

    private var editMade: PagesEdit? = null

    /** The scan's pages as they were when it was opened, once the document was written without some of them. */
    private var scanWas: File? = null

    /**
     * Whether a scan's own pages, which can be filtered and cropped again, can follow [edit]:
     * only order, turning and leaving out.
     */
    fun keepsScan(edit: PagesEdit): Boolean = edit.numbering == null && edit.footer == null &&
        edit.pages.all { it.part.file == edit.base && it.crop == null && it.size == null && it.back == null } &&
        edit.pages.distinctBy { it.part.index }.size == edit.pages.size

    /** The side folder for [edit] in place of the scan [doc]: its own pages in the new order; null if they can't follow. */
    private fun scanFor(doc: Doc, edit: PagesEdit): File? {
        val from = scanWas ?: File(library.side(doc), Library.SCAN)
        if (!doc.scanned || !keepsScan(edit) || !from.isDirectory) return null
        val side = File(dir, "side").also { it.deleteRecursively() }
        val to = File(side, Library.SCAN)
        from.copyRecursively(to)
        val store = PageStore(to)
        val ids = store.pages.value.map { it.id }
        // Its PDF was made of other pages than these.
        if (ids.size != files.value.first().pages) return null
        val wanted = edit.pages.map { ids.getOrNull(it.part.index) ?: return null }
        (ids - wanted.toSet()).forEach(store::remove)
        edit.pages.forEachIndexed { i, p ->
            if (p.turn != 0) store.rotate(wanted[i], p.turn)
            store.move(wanted[i], i - store.pages.value.indexOfFirst { it.id == wanted[i] })
        }
        return side
    }

    /** Before the document is written anew: later changes begin with the scan's pages as they were, too. */
    private fun holdScan(doc: Doc) {
        if (doc.scanned && scanWas == null) scanWas = File(dir, "scan").also { File(library.side(doc), Library.SCAN).copyRecursively(it, overwrite = true) }
    }

    /** The pages of [edit] that are turned, cut or on another paper than in the document's file now: nothing on them is where it was. */
    fun anew(edit: PagesEdit): Set<Int> {
        val old = _saved.value?.pages.orEmpty()
        return order(edit).withIndex().filter { (i, was) -> was != null && edit.pages[i].let { p -> old[was].let { p.turn != it.turn || p.crop != it.crop || p.size != it.size } } }.map { it.index }.toSet()
    }

    /** Which page of the document, as its file is now, each page of [edit] is; null for one from elsewhere. */
    fun order(edit: PagesEdit): List<Int?> {
        val old = _saved.value?.pages.orEmpty().map { it.part }
        return edit.pages.map { p -> old.indexOf(p.part).takeIf { it >= 0 } }
    }

    /** The documents of My files that pages of [edit] come from, each with which of its pages they are. */
    private fun origins(edit: PagesEdit): List<Pair<Doc, List<Int?>>> = files.value.mapIndexedNotNull { i, f ->
        // One that got a new file since it was opened may have its pages at other places now.
        library.docAt(f.from)?.takeIf { it.changed == if (i == 0) version else f.version }
            ?.let { it to if (i == 0) order(edit) else edit.pages.map { p -> p.part.index.takeIf { p.part.file == f.file } } }
    }

    /** The side folder for a document of [edit]: a scan's pages, if they can follow, and the data of receipts; null if there is nothing. */
    private fun sideFor(edit: PagesEdit): File? {
        val side = own()?.let { scanFor(it, edit) } ?: File(dir, "read").also { it.deleteRecursively() }
        for ((from, pages) in origins(edit)) ReceiptData.follow(library.side(from), side, pages)
        return side.takeIf { it.isDirectory }
    }

    /** The data of receipts goes along to [doc], where the pages of [edit] begin at page [at]. */
    private suspend fun follow(edit: PagesEdit, doc: Doc, at: Int = 0) {
        for ((from, pages) in origins(edit)) ReceiptData.follow(library, from, doc, List(at) { null } + pages)
    }

    /** The document as it is now, in the shared folder. */
    suspend fun make(): List<File> {
        val edit = checkNotNull(_edit.value) { "Choose a PDF first." }
        val name = names().single()
        return working("Making the PDF") {
            PdfTools.init(getApplication())
            val out = File(ScanImaging.sharedDir(getApplication()), name)
            PageFile.write(getApplication(), edit, out)
            editMade = edit
            listOf(out)
        }
    }

    fun names(): List<String> = listOf(Library.clean(files.value.firstOrNull()?.name ?: error("Choose a PDF first."), " (pages)") + ".pdf")

    /** A new document of the pages [ids]; the whole one if these are all. */
    private fun part(edit: PagesEdit, ids: Set<Long>, out: File) =
        if (edit.pages.all { it.id in ids }) PageFile.write(getApplication(), edit, out) else PageFile.parts(getApplication(), edit, listOf(ids), listOf(out))

    /** A PDF of some pages, or of all, for another tool. */
    fun extract(ids: Set<Long>, then: (File) -> Unit) = work("Making the PDF") {
        val edit = checkNotNull(_edit.value)
        val out = File(ScanImaging.sharedDir(getApplication()), "${nameFor(ids)}.pdf")
        part(edit, ids, out)
        library.madeFrom(out, sources(), secret = files.value.any { it.hadPassword })
        withContext(Dispatchers.Main) { then(out) }
    }

    /**
     * Copies or moves pages. They get the numbers, footer and watermark of the document they come
     * to. Moving is finished at once: a document of My files that they leave is written without
     * them, but for other changes that aren't saved yet; without pages it goes, and [left] is
     * called. [sure]: the documents may lose what was asked about.
     */
    fun send(ids: Set<Long>, to: PageTarget, move: Boolean, sure: Boolean = false, left: () -> Unit) {
        val own = own()
        if (move && isNewer()) return say(newer())
        if (to is PageTarget.Document && to.doc.id == own?.id) {
            if (move) return say("The pages are in this document already.")
            _edit.value?.pages?.filter { it.id in ids }?.let { p -> added(p.map { it.copy(id = ++lastId) }) }
            chooseAll(false)
            return
        }
        work(if (move) "Moving pages" else "Copying pages") {
            val edit = checkNotNull(_edit.value)
            val sent = edit.only(ids)
            val rest = _saved.value?.without(ids)
            if (!sure) {
                val leaves = own?.takeIf { move && rest != _saved.value && rest?.pages?.isNotEmpty() == true }
                val name = unprotected(to, leaves)
                val target = (to as? PageTarget.Document)?.doc
                val lost = target?.let { Losses.of(library, it, PdfTools.isSigned(library.fileOf(it))) }.orEmpty() + leaves?.let { losses(it) }.orEmpty()
                if (name != null || lost.isNotEmpty()) {
                    withContext(Dispatchers.Main) { _unprotects.value = Unprotects(name, lost) { send(ids, to, move, sure = true, left) } }
                    return@work
                }
            }
            val out = File(File(dir, "out").also { it.mkdirs() }, "${nameFor(ids)}.pdf")
            made += out
            when (to) {
                is PageTarget.Folder -> {
                    part(edit, ids, out)
                    follow(sent, library.add(out, folder = to.id) { d -> d.copy(lock = place()?.lock ?: sources().firstNotNullOfOrNull { it.lock }) })
                }
                is PageTarget.Document -> {
                    // As it is now, not as it was in the list.
                    val target = checkNotNull(library.tree[to.doc.id]) { "“${to.doc.name}” is gone." }
                    val copy = newFile()
                    try {
                        PdfTools.unlock(library.fileOf(target), copy)
                    } catch (_: LockedPdfException) {
                        error("“${to.doc.name}” has a password. Pages can't be added to it.")
                    }
                    val found = PageFile.read(copy)
                    var id = 0L
                    val there = found.parts.mapIndexed { i, p -> EditPage(--id, p, back = found.backs[i]) }
                    PageFile.write(getApplication(), PagesEdit(copy, there + sent.pages, found.numbering, found.footer, found.mark, found.mixed), out)
                    follow(sent, checkNotNull(library.replace(target.id, out, null, there.indices.toList(), emptySet(), target.changed)) { "“${to.doc.name}” is gone." }, there.size)
                    copy.delete()
                }
            }
            out.delete()
            val name = when (to) {
                is PageTarget.Document -> to.doc.name
                is PageTarget.Folder -> to.name
            }
            if (!move) {
                withContext(Dispatchers.Main) {
                    chooseAll(false)
                    _notice.value = Notice("${pages(ids.size)} copied to “$name”", "") {}
                }
                return@work
            }
            if (own != null && rest != null) after("${pages(ids.size)} copied to “$name”, but ${if (ids.size == 1) "it" else "they"} couldn't be removed here. The phone may be full.") {
                if (rest.pages.isEmpty()) remove(own)
                else if (rest != _saved.value) save(own, rest)
            }
            withContext(Dispatchers.Main) {
                // A file from elsewhere keeps the pages until it is saved: that is a change like others.
                if (own != null) _saved.value = rest
                val now = edit.without(ids).let { if (it.pages.isEmpty() && own != null && rest != null) rest else it }
                if (now.pages.isEmpty()) return@withContext left()
                past.addLast(edit)
                future.clear()
                step = null
                show(now)
                chooseAll(false)
                _notice.value = Notice("${pages(ids.size)} moved to “$name”", "") {}
            }
        }
    }

    /** The second half of moving pages. If it fails they are in both places: then [said] tells so, and no tick invites to do it all again. */
    private suspend fun after(said: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            currentCoroutineContext().ensureActive()
            withContext(Dispatchers.Main) { chooseAll(false) }
            throw IllegalStateException(said, e)
        }
    }

    /** The document whose password or limits writing it anew takes away: the one that gets the pages, or [from], which loses some. */
    private fun unprotected(to: PageTarget, from: Doc?): String? = when {
        to is PageTarget.Document && PageFile.isRestricted(library.fileOf(to.doc)) -> to.doc.name
        from != null && lock().let { if (it == null) PageFile.isRestricted(library.fileOf(from)) else PdfTools.passwordProblem(it, it) != null } -> from.name
        else -> null
    }

    /** What the document open here, [doc] in My files, loses when it is written anew. */
    fun losses(doc: Doc): List<String> = Losses.of(library, doc, files.value.firstOrNull()?.traits?.signed == true)

    /** The password that was typed for the document. */
    private fun lock(): String? = files.value.firstOrNull()?.password

    fun asked() {
        _unprotects.value = null
    }

    /** Writes [edit] in the place of the document in My files, with the password it had. */
    private suspend fun save(doc: Doc, edit: PagesEdit) {
        val plain = newFile()
        val locked = newFile()
        try {
            PageFile.write(getApplication(), edit, plain)
            val password = lock()?.takeIf { PdfTools.passwordProblem(it, it) == null }
            if (password != null) PdfTools.protect(plain, locked, password)
            val out = if (password != null) locked else plain
            holdScan(doc)
            super.replaced(checkNotNull(library.replace(doc.id, out, sideFor(edit), order(edit), anew(edit), doc.changed)) { "This document is gone." })
        } finally {
            plain.delete()
            locked.delete()
        }
    }

    /** Into the bin, or away for good if there is none; not if there is a newer version by now. */
    private suspend fun remove(doc: Doc) = check(library.removeUnchanged(listOf(doc), FilePrefs.bin(getApplication())).isEmpty()) { newer() }

    fun deleteDocument(then: () -> Unit) {
        if (isNewer()) return say(newer())
        val doc = own() ?: return
        work("Deleting") {
            remove(doc)
            withContext(Dispatchers.Main) { then() }
        }
    }

    /**
     * New documents in My files, beside this one: [groups] of pages, one for each. With [remove]
     * the document itself goes once they are there. [then] gets their number.
     */
    fun split(groups: List<Set<Long>>, remove: Boolean, then: (Int) -> Unit) {
        val own = own()
        if (remove && isNewer()) return say(newer())
        work("Splitting the document") {
            val edit = checkNotNull(_edit.value)
            val here = currentCoroutineContext()
            val out = groups.map { newFile() }
            if (groups.size == 1) part(edit, groups[0], out[0]) else PageFile.parts(getApplication(), edit, groups, out) { here.ensureActive() }
            library.addAll(out.mapIndexed { i, f -> NewDoc(f, nameFor(groups[i]), take = true) }, place()?.folder, sources())
                .forEachIndexed { i, d -> follow(edit.only(groups[i]), d) }
            if (remove && own != null) after("${if (out.size == 1) "The new document is" else "The new documents are"} in My files, but “${own.name}” couldn't be deleted. The phone may be full.") { remove(own) }
            withContext(Dispatchers.Main) {
                chooseAll(false)
                then(groups.size)
            }
        }
    }

    private companion object {
        const val NUMBERS = "numbers"
        const val FOOTER = "footer"
    }
}

/** "1 page", "12 pages". */
internal fun pages(n: Int) = if (n == 1) "1 page" else "$n pages"
