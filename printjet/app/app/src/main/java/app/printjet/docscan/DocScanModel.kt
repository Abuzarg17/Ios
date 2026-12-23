package app.printjet.docscan

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.util.Log
import androidx.activity.result.IntentSenderRequest
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import app.printjet.ToolModel
import app.printjet.camera.Shot
import app.printjet.camera.inFile
import app.printjet.files.Doc
import app.printjet.files.DocNames
import app.printjet.files.FilePrefs
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.idcard.SeenPapers
import app.printjet.pdftools.PdfTools
import app.printjet.scan.Corners
import app.printjet.scan.DocFilter
import app.printjet.scan.Fix
import app.printjet.scan.Flat
import app.printjet.scan.Look
import app.printjet.scan.PageSize
import app.printjet.scan.PageStore
import app.printjet.scan.PageText
import app.printjet.scan.PaperFinder
import app.printjet.scan.PictureQuality
import app.printjet.scan.ScanImaging
import app.printjet.scan.ScanPage
import app.printjet.scan.Texture
import app.printjet.scan.turned
import app.printjet.text.DocText
import app.printjet.ui.PageInView
import app.printjet.ui.Shortcut
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A change of one page that can be made on all the others too. */
sealed interface Offer {
    val page: String

    data class OfLook(override val page: String) : Offer
    data class OfSize(override val page: String) : Offer
    /** What was just [added], not what the page had before. */
    data class OfFixes(override val page: String, val added: Set<Fix>) : Offer
    /** The turns made in a row, together. */
    data class OfTurn(override val page: String, val degrees: Int) : Offer
}

/** What the scan tool shows over its pages. */
enum class ScanPanel { COLOUR, CLEAN_UP, ORDER }

/** What is asked before going back. */
enum class Leaving { CROP, DOCUMENT, SAVING }

/**
 * Scan document: pages from Google's ML Kit document scanner (it finds the edges and
 * straightens the page; Play services shows the camera, so PrintJet needs no camera
 * permission) or from photos, then PrintJet's own editing: filters, crop, turn, order, size and
 * clean-up, each page for itself. Pages are kept on disk, so they survive Android closing
 * PrintJet while the camera is open.
 *
 * There are the pages of a new scan, which stay until they are saved or removed, and those of a
 * document from My files that is being edited, in a folder of their own. A folder holds "scan",
 * the pages, and is what goes beside the document in My files (Library.side).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DocScanModel(app: Application, private val saved: SavedStateHandle = SavedStateHandle()) : AndroidViewModel(app), ToolModel {

    private val prefs = app.getSharedPreferences("printjet-docscan", Context.MODE_PRIVATE)
    private val library get() = Library.of(getApplication())
    private val scans = File(app.noBackupFilesDir, "scans")

    /** One change after the other, off the main thread. */
    private val disk = Dispatchers.IO.limitedParallelism(1)

    /** What was begun since the tool was opened; closing it stops that. Pages being added still arrive. */
    private var visit = SupervisorJob(viewModelScope.coroutineContext[Job])

    private fun onVisit(work: suspend CoroutineScope.() -> Unit) = viewModelScope.launch(visit, block = work)

    private val new: PageStore = run {
        val dir = File(scans, "new/${Library.SCAN}")
        // Where versions before the filters of each page kept them.
        val before = File(scans, "camera")
        if (before.isDirectory && !dir.exists()) {
            dir.parentFile?.mkdirs()
            before.renameTo(dir)
        }
        PageStore(dir) { p ->
            val mode = prefs.getString("filter", null) ?: DocFilter.Mode.BLACK_WHITE.name
            val look = DocFilter.Mode.entries.firstOrNull { it.name == mode }?.takeIf { it != DocFilter.Mode.ORIGINAL }?.let { Look(it) } ?: Look.PLAIN
            p.copy(look = look, size = PageSize.last(app))
        }
    }

    /** The pages that show: of the new scan, or of the document being edited. */
    private val _store = MutableStateFlow(new)
    val store: StateFlow<PageStore> = _store
    val pages: PageStore get() = _store.value

    /** The document in My files whose pages these are, and how they were in it. */
    private val _editing = MutableStateFlow<Doc?>(null)
    val editing: StateFlow<Doc?> = _editing
    private var before: List<ScanPage> = emptyList()

    private val origins = PageOrigins(prefs, library.tree)

    /** The folder of My files that the tool is open for (Tools.into). Pages for the Safe or a locked folder are private from the start. */
    var into: String?
        get() = saved["into"]
        set(folder) {
            saved["into"] = folder
        }

    init {
        // Whoever opens the tool next would see private pages without their PIN. But if it was open for a
        // private folder when Android closed PrintJet, e.g. behind the camera, its scan has no other copy.
        if (!library.tree.isShut(into)) dropPrivate()
        // Android closed PrintJet while a document was being edited, e.g. behind the camera.
        val open = saved.get<String>("editing")?.let { library.tree[it] }?.takeIf { File(folderOf(it), Library.SCAN).isDirectory && !hasPrivate(it) }
        open?.let(::show)
        viewModelScope.launch(disk) {
            for (folder in scans.listFiles { f -> f.name.startsWith("doc-") }.orEmpty()) {
                val doc = library.tree[folder.name.removePrefix("doc-")]
                if (doc == null || doc.id != open?.id && hasPrivate(doc)) folder.deleteRecursively()
            }
        }
    }

    /** Whether the working pages of [doc] must not be found again. */
    private fun hasPrivate(doc: Doc) = library.tree.isPrivate(doc) || PageStore(File(folderOf(doc), Library.SCAN)).pages.value.any { origins.isPrivate(it.id, library.tree) }

    private fun dropPrivate() = takeOut(new, new.pages.value.filter { origins.isPrivate(it.id, library.tree) })

    /** Pages go, with the text read on them. */
    private fun takeOut(store: PageStore, gone: List<ScanPage>) {
        if (gone.isEmpty()) return
        gone.forEach { store.remove(it.id) }
        origins.forget(gone.map { it.id })
        PageTexts(store.dir).keepOnly(store.pages.value)
        store.dir.parentFile?.let { DocText.forget(it) }
    }

    /** The documents of My files that these pages belong to or were taken from: what is made of them is as private. */
    val sources: List<Doc> get() = (listOfNotNull(_editing.value) + origins.docs(pages.pages.value.map { it.id })).map { library.tree[it.id] ?: it }.distinctBy { it.id }

    /** The one to name where only one can be: a private one, if there is any. */
    val source: Doc? get() = sources.let { s -> s.firstOrNull(library.tree::isPrivate) ?: s.firstOrNull() }

    /** Nothing of these pages may be kept for later unless it is saved. */
    val isPrivate: Boolean get() = _editing.value?.let { library.tree.isPrivate(library.tree[it.id] ?: it) } == true || pages.pages.value.any { origins.isPrivate(it.id, library.tree) }

    /** Private with no document to say so: made for the Safe or a locked folder, or from what a password opened. */
    val isSecret: Boolean get() = isPrivate && source?.let(library.tree::isPrivate) != true

    /** The document made of these pages, as private as [sources]: also when it takes the place of one that wasn't. */
    fun asPrivate(doc: Doc): Doc = sources.let { s -> doc.copy(lock = doc.lock ?: s.firstNotNullOfOrNull { it.lock }, folder = library.tree.placeFor(s, doc.folder)) }

    /**
     * The password for saved and shared PDFs of the new scan; a document being edited has none.
     * Kept in memory only, never written down: it goes with the pages (Remove all pages) and when
     * PrintJet closes.
     */
    private val _password = MutableStateFlow<String?>(null)
    val password: StateFlow<String?> = _password

    /** Which pages are ID cards or passports (IdPaperHint): looked at once, and "No" is no. */
    val papers = SeenPapers()

    fun setPassword(p: String?) {
        _password.value = p
    }

    /** "Adding pages", "Making the PDF"…; null when idle. */
    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = _busy

    /** Looking for the shape of bent pages: it takes a while, and can be ended. */
    private var looking by mutableStateOf<Job?>(null)
    val canStop: Boolean get() = looking != null

    fun stop() {
        looking?.cancel()
    }

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message

    fun say(text: String?) {
        _message.value = text
    }

    /** What was just done to a page, while it can be done to all. */
    private val _offer = MutableStateFlow<Offer?>(null)
    val offer: StateFlow<Offer?> = _offer

    var panel by mutableStateOf<ScanPanel?>(null)
    var crop by mutableStateOf<CropSession?>(null)
        private set
    var leaving by mutableStateOf<Leaving?>(null)

    /** The phone is too full for more pages. */
    var noRoom by mutableStateOf(false)

    /** A page to go to: the first of those just added. */
    private val _goTo = MutableStateFlow<String?>(null)
    val goTo: StateFlow<String?> = _goTo

    fun went() {
        _goTo.value = null
    }

    /** The page of a photo just added that has a finger at its edge, until that is answered. */
    private val _finger = MutableStateFlow<String?>(null)
    val finger: StateFlow<String?> = _finger

    fun fingerAnswered() {
        _finger.value = null
    }

    // ---- which pages ----

    /** Pictures become pages; a scan from My files opens with its pages to be edited. */
    override fun open(files: List<Uri>, shortcut: Shortcut?) {
        val doc = library.docAt(files.singleOrNull())
        when {
            doc?.scanned == true -> edit(doc, PageInView.take(files.single()))
            files.any { Kind.of(it.path.orEmpty().substringAfterLast('.', "")) == Kind.PDF } ->
                say("Only scans have pages that can be edited here. Use Edit PDF or Pages for this file.")
            else -> addPages(files, findPaper = true)
        }
    }

    private fun folderOf(doc: Doc) = File(scans, "doc-${doc.id}")

    /** Where it is noted which state of the document its working pages were taken from. */
    private fun stamp(doc: Doc) = "from-${doc.id}"

    /** A private document whose pages are being copied to be edited. */
    private var opening: Doc? = null

    private fun edit(doc: Doc, at: Int) {
        if (doc.id == _editing.value?.id) return goTo(at)
        close()
        opening = doc.takeIf(library.tree::isPrivate)
        _busy.value = "Opening the pages"
        onVisit {
            val again = withContext(disk) {
                runCatching {
                    val folder = folderOf(doc)
                    // Changes from last time that were neither saved nor given up, if the document is still as it was.
                    if (File(folder, Library.SCAN).isDirectory && prefs.getLong(stamp(doc), 0) == doc.changed) return@runCatching true
                    folder.deleteRecursively()
                    try {
                        check(File(library.side(doc), Library.SCAN).copyRecursively(File(folder, Library.SCAN)))
                        prefs.edit().putLong(stamp(doc), doc.changed).apply()
                    } catch (e: Exception) {
                        folder.deleteRecursively()
                        throw e
                    }
                    false
                }.onFailure { Log.w("PrintJet", "pages not opened", it) }
            }
            _busy.value = null
            opening = null
            if (again.isFailure) return@onVisit say("The pages of this scan can't be opened. The phone may be full.")
            show(doc)
            goTo(at)
            if (again.getOrThrow() && isChanged) say("These pages have changes from last time that aren't saved yet.")
        }
    }

    private fun goTo(at: Int) {
        _goTo.value = pages.pages.value.getOrNull(at)?.id
    }

    private fun show(doc: Doc) {
        val store = PageStore(File(folderOf(doc), Library.SCAN))
        before = PageStore(File(library.side(doc), Library.SCAN)).pages.value.map { it.copy(file = File(store.dir, it.file.name)) }
        saved["editing"] = doc.id.takeUnless { library.tree.isPrivate(doc) }
        _editing.value = doc
        _store.value = store
    }

    /** The document being edited isn't what is in My files any more. */
    val isChanged: Boolean get() = _editing.value != null && pages.pages.value != before

    /** Back to the new scan's pages. */
    private fun endEditing() {
        _editing.value = null
        saved["editing"] = null
        before = emptyList()
        _store.value = new
    }

    /** Leaves the document's changes unsaved, for good. */
    fun discard() {
        val doc = _editing.value ?: return
        val folder = folderOf(doc)
        // Still being copied into My files: the folder goes at the next start.
        val copied = saving && keeping === pages
        val gone = pages.pages.value.map { it.id }
        endEditing()
        prefs.edit().remove(stamp(doc)).apply()
        viewModelScope.launch(disk) {
            origins.forget(gone)
            if (!copied) folder.deleteRecursively()
        }
    }

    /** Something is being made or kept (Output.working). */
    var saving = false

    /** The pages that go into My files with the document made last. */
    private var keeping: PageStore? = null

    /** The visit in which it was made. */
    private var madeIn: Job? = null

    /** The document is saved. If its pages are in My files with it, they aren't needed here any more. */
    fun kept() {
        val store = keeping ?: return
        keeping = null
        if (store === new) { if (_password.value == null) clear(new) } else if (store === pages) discard()
    }

    /** The document goes, as its only page was deleted: into the bin, or for good if there is none. */
    fun deleteDocument(then: () -> Unit) {
        val doc = _editing.value ?: return
        if (library.tree[doc.id].let { it != null && it.changed != doc.changed }) return say("“${doc.name}” was changed after you opened it here. Open it again first.")
        _busy.value = "Deleting"
        viewModelScope.launch {
            if (FilePrefs.bin(getApplication())) library.bin(listOf(doc.id)) else library.delete(listOf(doc.id))
            _busy.value = null
            discard()
            then()
        }
    }

    /**
     * Goes back within the tool: out of the crop or a panel, or asks before changes are lost.
     * False if there is nothing in between: the tool itself is left.
     */
    fun back(): Boolean {
        val c = crop
        when {
            canStop -> stop()
            c?.preview == true -> c.preview = false
            c != null -> if (c.changed) leaving = Leaving.CROP else dropCrop()
            panel != null -> panel = null
            saving -> if (keeping != null) say("Almost saved. One moment.") else leaving = Leaving.SAVING
            isChanged || _editing.value == null && isPrivate -> leaving = Leaving.DOCUMENT
            else -> return false
        }
        return true
    }

    override val losesWork: Boolean get() = isChanged || _editing.value == null && isPrivate || crop?.changed == true

    /**
     * The pages of a new scan stay for the next time, until they are saved or removed; so do
     * changes to a document when something else closes the tools without asking. Private ones don't.
     */
    override fun close() {
        stop()
        looking = null
        crop = null
        panel = null
        leaving = null
        _offer.value = null
        _message.value = null
        _finger.value = null
        unsearched = emptyList()
        visit.cancel()
        visit = SupervisorJob(viewModelScope.coroutineContext[Job])
        asked = false
        _request.value = null
        _busy.value = "Adding pages".takeIf { adding > 0 }
        opening?.let { doc -> viewModelScope.launch(disk) { folderOf(doc).deleteRecursively() } }
        opening = null
        into = null
        if (_editing.value != null) if (isChanged && !isPrivate) endEditing() else discard()
        else viewModelScope.launch(disk) { dropPrivate() }
    }

    // ---- the camera ----

    /**
     * The scanner screen Play services handed back, waiting to be launched. It is kept here,
     * not in the composable that asked, because Play services may answer after the activity
     * was recreated (the phone turned while it prepared the scanner): launching through the
     * old screen's launcher would crash, so the current screen launches it (see Tools.kt).
     */
    private val _request = MutableStateFlow<IntentSenderRequest?>(null)
    val request: StateFlow<IntentSenderRequest?> = _request

    /** Room on the phone for more pages; replaced in tests. */
    internal var room: (File) -> Long = { dir -> generateSequence(dir) { it.parentFile }.first { it.exists() }.usableSpace }

    /** Asks Play services; replaced in tests. */
    internal var scanner: (Activity, (IntentSenderRequest) -> Unit, (String) -> Unit) -> Unit = { a, onReady, onError -> startScanner(a, onReady, onError) }

    /** The scanner was asked for, which may take a second or two, or is open: another tap doesn't bring a second one. */
    private var asked = false

    /** Asks Play services for the scanner; the request arrives in [request]. */
    fun openScanner(activity: Activity) {
        if (asked) return
        // Three times what the pages take so far: the next ones, and the document made of them all.
        if (room(pages.dir) < pages.pages.value.sumOf { it.file.length() } * 3 + SPARE_ROOM) {
            noRoom = true
            retake(null)
            return
        }
        asked = true
        // Whoever has left the tool meanwhile doesn't want the camera any more.
        val now = visit
        scanner(activity, { if (now === visit) offer(it) }, { if (now === visit) { say(it); scannerClosed() } })
    }

    /** Play services' answer arriving (also the test hook for it). */
    internal fun offer(request: IntentSenderRequest) {
        _request.value = request
    }

    /** The current screen took [request] to launch it. */
    fun takeRequest(): IntentSenderRequest? = _request.value.also { _request.value = null }

    /** The scanner's next pages take the place of [page]; null: they go to the end. Also when it comes back with none. */
    fun retake(page: ScanPage?) {
        saved["retake"] = page?.id
    }

    /** The next page takes the place of another. */
    val isRetaking: Boolean get() = saved.get<String>("retake") != null

    /** The scanner came back without pages, or didn't open. */
    fun scannerClosed() {
        asked = false
        retake(null)
    }

    /** The scanner came back with pages, which it has cut out already. */
    fun addPages(uris: List<Uri>) {
        asked = false
        addPages(uris, findPaper = false)
    }

    /** PrintJet's own camera came back with photos, in which it has looked for the paper. */
    fun addShots(shots: List<Shot>) {
        asked = false
        val seen = shots.associate { Uri.fromFile(it.file) to it.seen }
        addPages(shots.map { Uri.fromFile(it.file) }, findPaper = true, replaces = true) { page, uri ->
            ScanImaging.sizeOf(page.file)?.let { (w, h) -> seen[uri]?.inFile(w, h, page.rotation) }
        }
    }

    /**
     * Copies pictures into the page list, off the main thread, with the filter and size chosen
     * last. With [findPaper] the paper in them is looked for; where it isn't found, the crop opens.
     */
    fun addPages(uris: List<Uri>, findPaper: Boolean) = addPages(uris, findPaper, replaces = !findPaper) { page, _ -> findPaper(page) }

    /** With [replaces] the first takes the place of the page that is taken again ([retake]). */
    private fun addPages(uris: List<Uri>, findPaper: Boolean, replaces: Boolean, paperIn: (ScanPage, Uri) -> Corners?) {
        if (uris.isEmpty()) return
        val app = getApplication<Application>()
        val store = pages
        val now = visit
        val instead = saved.remove<String>("retake")?.takeIf { replaces }?.let { id -> store.pages.value.firstOrNull { it.id == id } }
        val from = library.sourcesOf(uris)
        val secret = library.isPrivate(uris) || library.tree.isShut(into)
        adding++
        _busy.value = "Adding pages"
        viewModelScope.launch {
            val added = ArrayList<ScanPage>()
            val without = LinkedHashSet<String>()
            withContext(disk) {
                val place = instead?.let { p -> store.pages.value.indexOfFirst { it.id == p.id } }?.takeIf { it >= 0 }
                for (uri in uris) runCatching {
                    val f = store.newFile()
                    val page = try {
                        val input = app.contentResolver.openInputStream(uri) ?: error("unreadable")
                        input.use { i -> FileOutputStream(f).use { o -> i.copyTo(o) } }
                        ScanImaging.addPicture(store, f, 0, place?.let { it + added.size } ?: Int.MAX_VALUE) {
                            origins.note(it.id, from, secret)
                            it.copy(look = lastLook(it), size = PageSize.last(app))
                        }
                    } catch (e: Throwable) {
                        f.delete()
                        throw e
                    } finally {
                        // A copy made for this: the scanner's, or that of a photo (ui/Pictures.kt).
                        if (uri.scheme == "file") uri.path?.let { File(it) }
                            ?.takeIf { it.canonicalPath.startsWith(app.cacheDir.canonicalPath + File.separator) }
                            ?.delete()
                    }
                    added += page
                    if (findPaper) paperIn(page, uri)?.let { c -> store.change(page.id) { p -> p.copy(corners = c).let { if (it.look.mode == DocFilter.Mode.AUTO) it.copy(look = lastLook(it)) else it } } } ?: without.add(page.id)
                }.onFailure { Log.w("PrintJet", "page not added: ${it.message}") }
                if (added.isNotEmpty()) instead?.let { takeOut(store, listOf(it)) }
            }
            adding--
            // Meanwhile the tool may have been closed; what goes on there now is another matter.
            if (now === visit || adding == 0 && _busy.value == "Adding pages") _busy.value = null
            if (now !== visit) return@launch
            val failed = uris.size - added.size
            if (failed > 0) _message.value = "$failed ${if (failed == 1) "page" else "pages"} couldn't be added."
            _goTo.value = added.firstOrNull()?.id
            if (findPaper) unsearched = added.map { it.id }
            if (without.isNotEmpty()) openCrop(without.first(), without) else lookForFingers()
        }
    }

    /** How many times pictures are being added at the moment. */
    private var adding = 0

    /** Photos just added in which no fingers were looked for yet: that waits for the crop. */
    private var unsearched = emptyList<String>()

    private fun lookForFingers() {
        val ids = unsearched
        unsearched = emptyList()
        if (ids.isEmpty()) return
        val store = pages
        onVisit {
            // After the crop is stored.
            withContext(disk) {}
            val found = withContext(Dispatchers.Default) {
                ids.firstOrNull { id ->
                    ensureActive()
                    val page = store.pages.value.firstOrNull { it.id == id } ?: return@firstOrNull false
                    Fix.FINGERS !in page.fixes && try { Fix.FINGERS in ScanImaging.needed(page, 1000) } catch (e: OutOfMemoryError) { false }
                }
            } ?: return@onVisit
            _finger.value = found
            if (crop == null && panel == null) _goTo.value = found
        }
    }

    private fun findPaper(page: ScanPage) = ScanImaging.decodeSampled(page.file, 1000)?.let { b ->
        val file = ScanImaging.sizeOf(page.file)
        try { file?.let { PaperFinder.find(b)?.scaled(it.first.toFloat() / b.width) } } finally { b.recycle() }
    }

    // ---- changing pages ----

    private fun change(id: String, by: (ScanPage) -> ScanPage) {
        val store = pages
        viewModelScope.launch(disk) { store.change(id, by) }
    }

    private fun lastLook(page: ScanPage) = lastLook(getApplication(), page)

    /**
     * A filter as it was used last: each remembers its own strength, and Auto colour one for pages
     * with colours and one for those it makes black and white. That takes a look at the picture: off the main thread.
     */
    fun look(page: ScanPage, mode: DocFilter.Mode) = look(prefs, page, mode)


    fun setMode(page: ScanPage, mode: DocFilter.Mode) {
        prefs.edit().putString("filter", mode.name).apply()
        setLook(page) { newLook(prefs, it, mode) }
    }

    fun setStrength(page: ScanPage, strength: Int) = setLook(page) {
        prefs.edit().putInt(strengthOf(it, it.look.mode), strength).apply()
        it.look.copy(strength = strength)
    }

    private fun setLook(page: ScanPage, look: (ScanPage) -> Look) {
        change(page.id) { it.copy(look = look(it)) }
        offer(Offer.OfLook(page.id))
    }

    fun setSize(page: ScanPage, size: PageSize) {
        PageSize.remember(getApplication(), size)
        change(page.id) { it.copy(size = size) }
        offer(Offer.OfSize(page.id))
        if (size == PageSize.ORIGINAL && PictureQuality.chosen(getApplication()) == PictureQuality.HD) say("HD quality works with every page size but Original size.")
    }

    fun setQuality(quality: PictureQuality) = PictureQuality.choose(getApplication(), quality)

    fun rotate(page: ScanPage, degrees: Int) {
        change(page.id) { it.turned(degrees) }
        val so = (_offer.value as? Offer.OfTurn)?.takeIf { it.page == page.id }?.degrees ?: 0
        val now = (so + degrees).mod(360)
        if (now == 0) _offer.value = null else offer(Offer.OfTurn(page.id, now))
    }

    private fun offer(o: Offer) {
        _offer.value = o.takeIf { pages.pages.value.size > 1 }
    }

    /** Does to all pages what was just done to one. The offer stays while the others are looked at. */
    fun applyToAll() {
        val o = _offer.value ?: return
        _offer.value = null
        val store = pages
        if (o is Offer.OfFixes && Fix.CURVES in o.added) return flattenAll(store, o)
        viewModelScope.launch(disk) {
            val from = store.pages.value.firstOrNull { it.id == o.page } ?: return@launch
            store.change { p ->
                when (o) {
                    is Offer.OfLook -> p.copy(look = from.look)
                    is Offer.OfSize -> p.copy(size = from.size)
                    is Offer.OfFixes -> p.copy(fixes = p.fixes + o.added)
                    is Offer.OfTurn -> if (p.id == from.id) p else p.turned(o.degrees)
                }
            }
        }
    }

    fun move(page: ScanPage, by: Int) {
        val store = pages
        viewModelScope.launch(disk) { store.move(page.id, by) }
    }

    fun remove(page: ScanPage) {
        _offer.value = null
        val store = pages
        viewModelScope.launch(disk) { takeOut(store, listOf(page)) }
    }

    fun clear() = clear(pages)

    private fun clear(store: PageStore) {
        _password.value = null
        _offer.value = null
        viewModelScope.launch(disk) {
            takeOut(store, store.pages.value)
            store.clear()
        }
    }

    // ---- clean-up ----

    /** Puts one thing right on the page, or everything that needs it ([fix] null); says so if there is nothing. */
    fun cleanUp(page: ScanPage, fix: Fix?) {
        if (fix != null && fix in page.fixes) {
            change(page.id) { if (fix == Fix.CURVES) it.flattened(null) else it.copy(fixes = it.fixes - fix) }
            _offer.value = null
            return
        }
        val store = pages
        look("Looking at the page") {
            val flat = if (fix == null && page.unrolled == null || fix == Fix.CURVES) shape(page) else null
            val add = withContext(Dispatchers.Default) {
                when (fix) {
                    Fix.CURVES -> emptySet()
                    null -> ScanImaging.needed(if (flat != null) page.flattened(flat) else page) - page.fixes
                    else -> ScanImaging.needed(page).intersect(setOf(fix))
                }
            }
            if (add.isEmpty() && flat == null) return@look say(fix?.none ?: "Nothing on this page needs cleaning up.")
            withContext(disk) { store.change(page.id) { p -> (if (flat != null) p.flattened(flat) else p).let { it.copy(fixes = it.fixes + add) } } }
            offer(Offer.OfFixes(page.id, if (flat != null) add + Fix.CURVES else add))
        }
    }

    /** Work that can be ended with [stop]; what it changes, it changes at its end. */
    private fun look(label: String, work: suspend () -> Unit) {
        if (_busy.value != null) return
        _busy.value = label
        _message.value = null
        val job = viewModelScope.launch(visit, start = CoroutineStart.LAZY) {
            try {
                work()
            } catch (e: OutOfMemoryError) {
                say("This page is too big for this phone.")
            } finally {
                // It may have been closed, and something else begun since.
                if (looking === coroutineContext[Job]) {
                    looking = null
                    _busy.value = "Adding pages".takeIf { adding > 0 }
                }
            }
        }
        looking = job
        job.start()
    }

    /** Finds how a page is bent; replaced in tests. */
    internal var bent: (ScanPage, () -> Unit) -> Flat? = ScanImaging::bentShape

    /**
     * How the page is bent; null if it isn't, or if that can't be told. One of [several] that is
     * too big for this phone stays as it is as well: what was found for the others isn't lost.
     */
    private suspend fun shape(page: ScanPage, several: Boolean = false): Flat? = withContext(Dispatchers.Default) {
        try {
            bent(page) { ensureActive() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: OutOfMemoryError) {
            if (several) null else throw e
        } catch (e: Exception) {
            null.also { Log.w("PrintJet", "shape not found", e) }
        }
    }

    /** What was just added to one page on all pages, where curves are made flat: each page is bent in its own way. */
    private fun flattenAll(store: PageStore, o: Offer.OfFixes) = look("Looking at the pages") {
        val others = store.pages.value.filter { it.id != o.page && it.unrolled == null }
        val shapes = others.withIndex().associate { (n, p) ->
            if (others.size > 1) _busy.value = "Looking at page ${n + 1} of ${others.size}"
            p.id to shape(p, others.size > 1)
        }
        withContext(disk) {
            store.change { p -> p.copy(fixes = p.fixes + (o.added - Fix.CURVES)).let { new -> shapes[p.id]?.let(new::flattened) ?: new } }
        }
        val missed = shapes.count { it.value == null }
        if (missed > 0) say("No curved lines of text were found on $missed ${if (missed == 1) "page. Its shape stays" else "pages. Their shape stays"} as it is.")
    }

    /** Takes back the clean-up of all pages; filters, crops, turns and sizes stay. */
    fun revertCleanUp() {
        _offer.value = null
        val store = pages
        viewModelScope.launch(disk) { store.change { it.copy(fixes = emptySet(), flat = null) } }
    }

    // ---- crop ----

    /** Opens the crop of all pages at [page]. */
    fun openCrop(page: String, notFound: Set<String> = emptySet()) {
        val list = pages.pages.value
        onVisit {
            val all = withContext(Dispatchers.IO) {
                list.mapNotNull { p -> ScanImaging.sizeOf(p.file)?.let { (w, h) -> if (p.rotation % 180 == 0) CropPage(p, w.toFloat(), h.toFloat()) else CropPage(p, h.toFloat(), w.toFloat()) } }
            }
            if (all.isEmpty()) return@onVisit say("The picture of this page can't be read.")
            _offer.value = null
            crop = CropSession(all, all.indexOfFirst { it.page.id == page }.coerceAtLeast(0), notFound)
        }
    }

    /** The frame on the page's paper. */
    fun autoCrop(session: CropSession, page: CropPage) = autoCrop(session, listOf(page)) { session.offer(CropBy.AUTO, page) }

    private fun autoCrop(session: CropSession, on: List<CropPage>, then: () -> Unit = {}) {
        if (_busy.value != null) return
        _busy.value = "Looking for the paper"
        _message.value = null
        onVisit {
            var missed = 0
            for (p in on) {
                val found = withContext(Dispatchers.Default) { runCatching { findPaper(p.page) }.getOrNull() }
                if (crop !== session) break
                if (found == null) missed++ else session.step(p, CropBy.AUTO, found.turned(p.page.rotation, p.width, p.height))
            }
            _busy.value = null
            if (crop !== session) return@onVisit
            if (missed == 0 || missed < on.size) then()
            if (missed > 0) say(if (on.size == 1) "The edges of the paper weren't found. Drag the corners to them." else "The edges of the paper weren't found on $missed ${if (missed == 1) "page" else "pages"}.")
        }
    }

    fun expandCrop(session: CropSession, page: CropPage) {
        session.step(page, CropBy.EXPAND, page.whole)
        session.offer(CropBy.EXPAND, page)
    }

    /** Expand or Auto on the other pages too. */
    fun cropAll(session: CropSession) {
        val by = session.offer ?: return
        session.offer = null
        val others = session.pages.filter { it !== session.offeredBy }
        if (by == CropBy.EXPAND) others.forEach { session.step(it, CropBy.EXPAND, it.whole) } else autoCrop(session, others)
    }

    /** The switch for curves on [page]. It stays off if there is nothing to make flat. */
    fun flatten(session: CropSession, page: CropPage, on: Boolean) {
        if (_busy.value != null) return
        session.offer = null
        if (!on) {
            session.flatten(page, false)
            return say("The page stays as curved as it is in the picture.")
        }
        look("Looking for curved lines") {
            if (findShapes(session, listOf(page)) > 0) say(Fix.CURVES.none)
        }
    }

    /** Shows [page] as it will be, or the frame again. */
    fun previewCrop(session: CropSession, page: CropPage, on: Boolean) {
        fun open() = session.flattens(page) && session.isShapeOpen(page)
        fun show() {
            // A finger that still holds the frame loses it now.
            session.dragged(page)
            session.preview = on
        }
        if (!on || !open()) return show()
        look("Looking for curved lines") {
            var missed = 0
            // The frame can still be moved meanwhile: then once more.
            while (crop === session && open()) missed += findShapes(session, listOf(page))
            if (missed > 0) say(Fix.CURVES.none)
            // Another page may have been turned to: that one's frame stays.
            if (session.pages.getOrNull(session.at) === page) show()
        }
    }

    /** Looks for the shape of the pages as they are cropped now; those without one are no longer to be made flat. How many that are. */
    private suspend fun findShapes(session: CropSession, on: List<CropPage>): Int = on.withIndex().count { (n, p) ->
        if (on.size > 1) _busy.value = "Looking at page ${n + 1} of ${on.size}"
        val at = session.corners(p)
        val flat = if (session.isShapeOpen(p)) shape(session.cropped(p), on.size > 1) else session.shape(p)
        session.found(p, at, flat)
        session.flatten(p, flat != null)
        flat == null
    }

    fun saveCrop() {
        val session = crop ?: return
        fun open() = session.pages.filter { session.flattens(it) && session.isShapeOpen(it) }
        if (open().isEmpty()) return keepCrop(session)
        // Another crop shows another part of the bent page. A frame can still be moved meanwhile: then once more.
        look("Looking for curved lines") {
            var missed = 0
            while (crop === session && open().isNotEmpty()) missed += findShapes(session, open())
            if (crop !== session) return@look
            keepCrop(session)
            if (missed > 0) say("No curved lines of text were found on $missed ${if (missed == 1) "page, so it is" else "pages, so they are"} only cropped.")
        }
    }

    private fun keepCrop(session: CropSession) {
        crop = null
        _message.value = null
        session.pages.getOrNull(session.at)?.let { _goTo.value = it.page.id }
        val result = session.result()
        val store = pages
        viewModelScope.launch(disk) { store.change { p -> result[p.id]?.let { p.copy(corners = it.corners).flattened(it.unrolled) } ?: p } }
        lookForFingers()
    }

    fun dropCrop() {
        crop = null
        _message.value = null
        lookForFingers()
    }

    // ---- the text ----

    /** Reads the text on a page; replaced in tests. */
    internal var reader: TextReader = TextReader.MlKit

    /**
     * The text of each page, by page id: as read before, or read now and kept. It is read from the
     * picture as scanned (upright, unfiltered): the recogniser does better with it than with the
     * black-and-white version.
     */
    private suspend fun readPages(store: PageStore, list: List<ScanPage>): Map<String, PageText> {
        val script = OcrScript.chosen(getApplication())
        val kept = PageTexts(store.dir)
        val job = currentCoroutineContext()
        return list.associate { page ->
            job.ensureActive()
            page.id to (kept.get(page, script) ?: run {
                val picture = ScanImaging.render(page, ScanImaging.READ_EDGE, DocFilter.Mode.ORIGINAL) ?: error("a page can't be read")
                try { reader.read(picture, script) } finally { picture.recycle() }
            }.also { kept.put(page, script, it) })
        }
    }

    private val PageText.words get() = lines.joinToString("\n") { it.text }

    // ---- the document ----

    /** The name of the document made now: a new one, or that of the one being edited. */
    val name: String get() = _editing.value?.name ?: DocNames.next(getApplication())

    /**
     * What goes beside the document in My files: the pages, to be edited again. Not with a
     * password: they would be there for everyone to see.
     */
    fun side(): File? {
        // The tool was left while the PDF was being made: these pages may be others.
        if (madeIn?.isCancelled == true) throw CancellationException("left")
        keeping = pages
        return pages.dir.parentFile.takeIf { lock == null }
    }

    private val lock: String? get() = _password.value.takeIf { _editing.value == null }

    /** Which page of the document being edited each page is, null for one that came since; null altogether for a new scan. */
    fun order(): List<Int?>? = _editing.value?.let { pages.pages.value.map { p -> before.indexOfFirst { it.id == p.id }.takeIf { it >= 0 } } }

    /**
     * The pages, as they were set, as one PDF in the shared folder. [searchable] adds the
     * recognised text unseen and the [password], if one is set (for saving and sharing; printing
     * needs neither, and a printer couldn't open a locked file). If the text can't be read, the
     * PDF is still made and a message says it can't be searched.
     */
    suspend fun buildPdf(searchable: Boolean = false): File {
        _busy.value = "Making the PDF"
        keeping = null
        madeIn = visit
        try {
            return withContext(Dispatchers.IO) {
                val store = pages
                store.tidy()
                val list = store.pages.value
                val text = if (searchable) {
                    _busy.value = "Reading the text"
                    try {
                        readPages(store, list).also { keepText(store, list, it) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("PrintJet", "text not read: ${e.message}")
                        _message.value = "The text couldn't be read, so this PDF can't be searched. " +
                            "If this is the first time, Google Play services may still be downloading the reader."
                        store.dir.parentFile?.let { DocText.forget(it) }
                        emptyMap()
                    }
                } else emptyMap()
                val f = File(ScanImaging.sharedDir(getApplication()), "$name.pdf")
                val job = currentCoroutineContext()
                fun write(to: File) = ScanImaging.writePdf(
                    list, to, textFor = { text[it.id] }, quality = PictureQuality.chosen(getApplication()),
                    onPage = { n ->
                        job.ensureActive()
                        _busy.value = if (list.size == 1) "Making the PDF" else "Making page ${n + 1} of ${list.size}"
                    }
                )
                val lock = if (searchable) lock else null
                if (lock == null) {
                    write(f)
                } else {
                    // The open version never goes in the shared folder.
                    val open = File.createTempFile("open", ".pdf", getApplication<Application>().noBackupFilesDir)
                    try {
                        write(open)
                        PdfTools.init(getApplication())
                        PdfTools.protect(open, f, lock)
                    } finally {
                        open.delete()
                    }
                }
                f
            }
        } finally {
            _busy.value = null
        }
    }

    /**
     * Puts the pages' text beside them, where every tool looks for a document's text. Pages that
     * still show the same keep the text the document had, which the user may have corrected.
     */
    private fun keepText(store: PageStore, list: List<ScanPage>, text: Map<String, PageText>) {
        PageTexts(store.dir).keepOnly(list)
        val folder = store.dir.parentFile ?: return
        val known = _editing.value?.let { DocText.known(library, it) }?.takeIf { it.size == before.size }
        val had = known?.let { k -> before.mapIndexed { i, p -> p.id to (p to k[i]) }.toMap() }.orEmpty()
        DocText.keep(folder, list.map { p ->
            had[p.id]?.takeIf { (old, _) -> old.corners == p.corners && old.rotation == p.rotation && old.unrolled == p.unrolled }?.second ?: text[p.id]?.words.orEmpty()
        })
    }

    companion object {
        /** Room for the pages and the PDF of a first scan. */
        private const val SPARE_ROOM = 50L * 1024 * 1024

        /** The filter chosen last, for a new [page], also for photos of paper that come in another way. */
        fun lastLook(context: Context, page: ScanPage): Look = context.getSharedPreferences("printjet-docscan", Context.MODE_PRIVATE).let { p ->
            newLook(p, page, DocFilter.Mode.entries.firstOrNull { it.name == p.getString("filter", null) } ?: DocFilter.Mode.ORIGINAL)
        }

        /** Office gets one of its papers, whichever comes. */
        private fun newLook(prefs: SharedPreferences, page: ScanPage, mode: DocFilter.Mode) =
            look(prefs, page, mode).let { if (mode == DocFilter.Mode.OFFICE) it.copy(texture = (0 until Texture.COUNT).random()) else it }

        private fun look(prefs: SharedPreferences, page: ScanPage, mode: DocFilter.Mode) = Look(mode, prefs.getInt(strengthOf(page, mode), Look.START))

        private fun strengthOf(page: ScanPage, mode: DocFilter.Mode) =
            if (mode == DocFilter.Mode.AUTO && !ScanImaging.isColourful(page)) "strength-AUTO-grey" else "strength-${mode.name}"

        /**
         * Asks Play services for the scanner's screen. [onReady] gets the request to launch;
         * [onError] a message when the scanner isn't available (no Play services, old phone,
         * or its module still downloading). [limit] is the most pages it takes.
         */
        fun startScanner(activity: Activity, onReady: (IntentSenderRequest) -> Unit, onError: (String) -> Unit, limit: Int = 50) {
            val options = GmsDocumentScannerOptions.Builder()
                .setGalleryImportAllowed(true)
                .setPageLimit(limit)
                .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
                .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
                .build()
            try {
                GmsDocumentScanning.getClient(options).getStartScanIntent(activity)
                    .addOnSuccessListener { onReady(IntentSenderRequest.Builder(it).build()) }
                    .addOnFailureListener { e ->
                        Log.w("PrintJet", "document scanner unavailable", e)
                        onError("The document scanner isn't available on this phone right now (${e.message ?: "Google Play services"}). Make sure Google Play services is up to date and try again.")
                    }
            } catch (e: Exception) {
                onError("The document scanner couldn't start: ${e.message ?: e.javaClass.simpleName}")
            }
        }

        /** The page pictures from the scanner's result, in order. */
        fun resultPages(data: Intent?): List<Uri> = runCatching {
            GmsDocumentScanningResult.fromActivityResultIntent(data)?.pages?.map { it.imageUri }.orEmpty()
        }.getOrDefault(emptyList())
    }
}
