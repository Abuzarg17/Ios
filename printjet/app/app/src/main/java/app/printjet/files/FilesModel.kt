package app.printjet.files

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.printjet.lock.Locks
import app.printjet.text.DocText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray

/** What the Files tab lists: one folder, all recent documents, the bin, or what the filters let through. */
class FilesList(
    /** As FilesModel.folder. */
    val folder: String?,
    val tree: DocTree,
    val sort: DocSort,
    /** Null while the row of filters is closed; empty is "All": every document, without the folders. */
    val filters: List<DocFilter>?,
    /** In the bin some may be veiled, see [isVeiled]. */
    val items: List<Doc>
) {
    /** The open folder; null at the top, in the Safe, the bin and the recent documents. */
    val open: Doc? get() = tree[folder]

    /** The bin, or a folder that is in it: nothing can be opened, only brought back or deleted. */
    val inBin: Boolean get() = FilesModel.isBin(folder) || open?.let(tree::isBinned) == true

    /** Documents of several folders in one list: nothing can be moved or arranged here. */
    val isMixed: Boolean get() = filters != null || folder == FilesModel.RECENT || (folder == null && sort == DocSort.RECENT)

    /** Where a new document or folder goes. */
    val into: String? get() = folder.takeIf { it != FilesModel.RECENT && !inBin }

    /** What belongs to this place's bin; it stands in the list while there is something. */
    val bin: List<Doc> get() = if (filters != null || folder == FilesModel.RECENT || inBin || open != null) emptyList() else tree.binOf(folder)

    /** It came into the bin out of a locked folder, whose PIN wasn't entered: it stands here without its name. */
    fun isVeiled(doc: Doc): Boolean = tree[doc.id]?.name != doc.name
}

/**
 * What was found, for [text]. [unread]: those whose text isn't known yet, so the content search
 * passes them over. [locked]: the folders nothing was searched in, as they have a PIN.
 */
class Found(
    val text: String, val byName: List<Doc>, val byContent: List<ContentHit>, val unread: List<Doc>, val locked: List<Doc>,
    val searching: Boolean, val tree: DocTree
)

/** Reading documents for the content search: [done] of [of], now [name]. */
data class Reading(val name: String, val done: Int, val of: Int)

/** The Files tab: the documents kept in PrintJet, which folder is open, and which document. */
@OptIn(ExperimentalCoroutinesApi::class)
class FilesModel(app: Application) : AndroidViewModel(app) {

    val library = Library.of(app)

    private val prefs = app.getSharedPreferences("printjet-files-list", 0)

    private val _folder = MutableStateFlow<String?>(null)

    /**
     * The id of the open folder; null at the top. The Safes (Library.isSafe) are folders
     * too, and so are [RECENT] and the bins ([binOf]).
     */
    val folder: StateFlow<String?> = _folder

    private val _shown = MutableStateFlow<String?>(null)

    /** The id of the document that is open over the list. */
    val shown: StateFlow<String?> = _shown

    private val _search = MutableStateFlow<String?>(null)

    /** What is searched for in all documents; null while nobody searches, empty before the first letter. */
    val search: StateFlow<String?> = _search

    private val _searchIn = MutableStateFlow(SearchIn.ALL)
    val searchIn: StateFlow<SearchIn> = _searchIn

    private val _searchFilters = MutableStateFlow(emptyList<DocFilter>())

    /** The search has filters of its own; they go when it ends. */
    val searchFilters: StateFlow<List<DocFilter>> = _searchFilters

    private val _hit = MutableStateFlow<String?>(null)

    /** The id of the document whose places with the words are being looked at. */
    val hit: StateFlow<String?> = _hit

    private val _earlier = MutableStateFlow(runCatching { JSONArray(prefs.getString("earlier", null)).let { a -> (0 until a.length()).map(a::getString) } }.getOrDefault(emptyList()))

    /** What was searched for before, the last first. */
    val earlier: StateFlow<List<String>> = _earlier

    private val _sort = MutableStateFlow(DocSort.entries.firstOrNull { it.name == prefs.getString("sort", null) } ?: DocSort.CUSTOM)

    /** One choice for all folders. [DocSort.RECENT] counts at the top only; elsewhere it is as Custom. */
    val sort: StateFlow<DocSort> = _sort

    private val _grid = MutableStateFlow(prefs.getBoolean("grid", true))
    val grid: StateFlow<Boolean> = _grid

    /** The chosen filters of the list, in the order they were chosen; null while their row is closed. */
    private val _filters = MutableStateFlow<List<DocFilter>?>(null)

    private val _selected = MutableStateFlow<Set<String>?>(null)

    /** The ids of what is marked; null while nothing is being selected. */
    val selected: StateFlow<Set<String>?> = _selected

    /** Locked folders whose PIN was entered in the bin, to see what came from them. */
    private val unveiled = MutableStateFlow(emptySet<String>())

    private fun <T> Flow<T>.kept(start: T): StateFlow<T> = flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), start)

    private val tree = library.docs.map(::DocTree)

    /** Null for a moment at the start. */
    val list: StateFlow<FilesList?> = combine(tree, _folder, _sort, _filters, unveiled, ::listed).kept(null)

    /** The ten documents used last, for Home, with the tree they are in; null for a moment at the start. */
    val recent: StateFlow<Pair<DocTree, List<Doc>>?> = tree.map { t -> t to t.recent().take(RECENT_ON_HOME) }.kept(null)

    private val content = ContentSearch(library)

    /** Documents that can't be read, by [Doc.changed]: with a password, or damaged. They aren't offered again. */
    private val unreadable = mutableMapOf<String, Long>()

    /** Counts up when documents have been read: the search looks again. */
    private val reads = MutableStateFlow(0)

    private data class Query(val text: String?, val where: SearchIn, val folder: String?, val filters: List<DocFilter>, val sort: DocSort)

    private val query = combine(_search, _searchIn, _folder, _searchFilters, _sort) { text, where, folder, filters, sort -> Query(text?.trim(), where, folder, filters, sort) }.distinctUntilChanged()

    private var lastHits = emptyList<ContentHit>()
    private var lastUnread = emptyList<Doc>()

    /** Null while nobody searches. */
    val found: StateFlow<Found?> = combine(tree, query, unveiled, reads) { tree, q, seen, _ -> Triple(tree, q, seen) }.transformLatest { (tree, q, seen) ->
        val text = q.text
        if (text == null) {
            content.forget()
            lastHits = emptyList()
            lastUnread = emptyList()
            emit(null)
            return@transformLatest
        }
        val bin = inBin(tree, q.folder)
        val all = (if (isBin(q.folder)) tree.binOf(rootOfBin(q.folder)).flatMap { if (it.isFolder && it.lock == null) listOf(it) + tree.open(it.id) else listOf(it) }
        else tree.open(q.folder.takeIf { it != RECENT })).filterNot { bin && tree.veil(it, seen) != it }
        val locked = if (bin) emptyList() else all.filter { it.isFolder && it.lock != null }
        val fitting = if (bin || q.filters.isEmpty()) all else all.filter(q.filters::fit)
        val byName = when {
            q.where == SearchIn.CONTENT && !bin -> emptyList()
            // What the filters let through goes by name, whatever the order of the list is.
            text.isNotEmpty() -> (if (!bin && q.filters.isNotEmpty()) DocSort.NAME_UP else q.sort).of(fitting.named(text), tree::items)
            // Before the first letter: what there is to choose from.
            bin || q.where == SearchIn.NAME -> listed(tree, q.folder, q.sort, q.filters.ifEmpty { null }, seen).items
            else -> emptyList()
        }
        if (bin || q.where == SearchIn.NAME) {
            emit(Found(text, byName, emptyList(), emptyList(), locked, false, tree))
            return@transformLatest
        }
        if (text.isNotEmpty()) {
            // The last ones stay until there are new ones, so the list doesn't jump at every letter.
            emit(Found(text, byName, lastHits, lastUnread, locked, true, tree))
            // Not for every letter while somebody is typing.
            delay(TYPING)
        }
        val words = searched(text)
        val hits = mutableListOf<ContentHit>()
        val unread = mutableListOf<Doc>()
        for (doc in q.sort.of(fitting.filter { !it.isFolder })) {
            currentCoroutineContext().ensureActive()
            if (content.isUnread(doc)) {
                if (synchronized(unreadable) { unreadable[doc.id] } != doc.changed) unread += doc
            }
            content.find(doc, words)?.let { hits += it }
        }
        lastHits = hits
        lastUnread = unread
        emit(Found(text, byName, hits, unread, locked, false, tree))
    }.kept(null)

    private val _reading = MutableStateFlow<Reading?>(null)
    val reading: StateFlow<Reading?> = _reading
    private var job: Job? = null

    /** The folder that was open when the reading began. */
    private var readFrom: String? = null

    /** When PrintJet was left for a screen that it opened itself. */
    private var leftAt: Long? = null

    /** The sentence to show once, such as what couldn't be read. */
    private val _message = MutableStateFlow<Notice?>(null)
    val message: StateFlow<Notice?> = _message

    private fun listed(tree: DocTree, folder: String?, sort: DocSort, filters: List<DocFilter>?, seen: Set<String>): FilesList {
        val order = if (sort == DocSort.RECENT && folder != null && folder != RECENT) DocSort.CUSTOM else if (folder == RECENT) DocSort.RECENT else sort
        return when {
            isBin(folder) -> FilesList(folder, tree, order, null, tree.binOf(rootOfBin(folder)).map { tree.veil(it, seen) })
            inBin(tree, folder) -> FilesList(folder, tree, order, null, tree.children(folder).map { tree.veil(it, seen) })
            order == DocSort.RECENT -> FilesList(folder, tree, order, filters, tree.recent().filter(filters.orEmpty()::fit))
            filters != null -> FilesList(folder, tree, order, filters, order.of(tree.open(folder).filter(filters::fit)))
            else -> FilesList(folder, tree, order, filters, order.of(tree.children(folder), tree::items))
        }
    }

    private fun inBin(tree: DocTree, folder: String?) = isBin(folder) || tree[folder]?.let(tree::isBinned) == true

    /** The PINs one has to pass to get to a folder or document: the Safe it is in, locked folders around it, its own. */
    private fun gates(id: String?): Set<String> {
        val tree = library.tree
        val doc = tree[id] ?: return setOfNotNull(rootOfBin(id) ?: id.takeIf(Library::isSafe))
        return setOfNotNull(tree.root(doc)) + (tree.around(doc) + doc).filter { it.lock != null }.map { it.id }
    }

    /** Opens a folder; its PIN is asked before this. */
    fun openFolder(id: String?) {
        select(null)
        val open = gates(id)
        // The message and the reading may name something that is locked away now.
        if (!open.containsAll(gates(_folder.value))) _message.value = null
        if (_reading.value != null && !open.containsAll(gates(readFrom))) stopReading()
        if (!inBin(library.tree, id)) unveiled.value = emptySet()
        _folder.value = id
    }

    /** One step up from the open folder: to the folder around it, or out of the bin or the Safe. False at the top. */
    fun up(): Boolean {
        val id = _folder.value ?: return false
        val tree = library.tree
        val doc = tree[id]
        openFolder(
            when {
                isBin(id) -> rootOfBin(id)
                doc == null -> null
                // The top of what was binned stands in the bin, wherever its folder was.
                doc.binned != null -> binOf(tree.root(doc))
                else -> doc.folder
            }
        )
        return true
    }

    /**
     * Closes the Safe and a locked folder: when the Files tab or the app is left, the PIN is
     * asked again next time. An open document outside the Safe stays when only the app was left.
     * A message goes too: it may name something locked, and its Undo needs no PIN.
     */
    fun closeLocked(leftApp: Boolean) {
        _message.value = null
        unveiled.value = emptySet()
        val shown = gates(_shown.value)
        if (shown.any(Library::isSafe) || !leftApp && shown.isNotEmpty()) _shown.value = null
        if (gates(_hit.value).isNotEmpty()) _hit.value = null
        if (gates(_folder.value).isNotEmpty()) {
            search(null)
            openFolder(null)
        }
    }

    /** The app was left at [now], in milliseconds since the phone started; [forOwn]: for a camera or a file picker that PrintJet opened. */
    fun leftApp(now: Long, forOwn: Boolean) {
        if (forOwn) leftAt = now else closeLocked(leftApp = true)
    }

    /** Back in PrintJet: the Safe stays open behind its own picker, but not for long. */
    fun cameBack(now: Long) {
        if (leftAt?.let { now - it > Locks.OWN_SCREEN_MS } == true) closeLocked(leftApp = true)
        leftAt = null
    }

    /** Searches from the open folder on, through the folders in it; null ends the search. */
    fun search(text: String?) {
        if (_search.value == null || text == null) {
            _searchIn.value = SearchIn.ALL
            _searchFilters.value = emptyList()
            _hit.value = null
            select(null)
        }
        _search.value = text
    }

    fun searchIn(where: SearchIn) {
        _searchIn.value = where
    }

    /** Shows where the words stand in a document, or closes that (null). Its PIN is asked before this. */
    fun openHit(id: String?) {
        _hit.value = id
    }

    /** Remembers what is searched for now; not in the Safe or a locked folder, where the words may tell what is in there. */
    fun keepSearch() {
        val text = searched(_search.value.orEmpty())
        if (text.isNotEmpty() && gates(_folder.value).isEmpty()) setEarlier((listOf(text) + _earlier.value.filterNot { it.equals(text, ignoreCase = true) }).take(EARLIER))
    }

    /** Forgets one earlier search, or all of them (null). */
    fun forgetSearch(text: String?) = setEarlier(if (text == null) emptyList() else _earlier.value - text)

    private fun setEarlier(all: List<String>) {
        _earlier.value = all
        prefs.edit().putString("earlier", JSONArray(all).toString()).apply()
    }

    /** Opens a document, or closes the open one (null). Its PIN is asked before this. */
    fun show(id: String?) {
        _shown.value = id
        // From now on it is the first of the recent ones. If that can't be kept, nobody has to hear of it.
        if (id != null) viewModelScope.launch { runCatching { library.update(id) { it.copy(used = System.currentTimeMillis()) } } }
    }

    fun sortBy(sort: DocSort) {
        _sort.value = sort
        prefs.edit().putString("sort", sort.name).apply()
    }

    fun setGrid(on: Boolean) {
        _grid.value = on
        prefs.edit().putBoolean("grid", on).apply()
    }

    /** Opens the row of filters, with "All" chosen, or closes it: the folders come back. */
    fun showFilters(on: Boolean) {
        select(null)
        _filters.value = if (on) emptyList() else null
    }

    /** A tap on a chip over the list; null is "All". */
    fun filter(by: DocFilter?) {
        select(null)
        _filters.update { if (by == null) emptyList() else it.orEmpty().toggled(by) }
    }

    /** The same for the search. */
    fun filterSearch(by: DocFilter?) = _searchFilters.update { if (by == null) emptyList() else it.toggled(by) }

    /** The PINs around [doc] were entered in the bin: what came from there shows its name until the bin is left. */
    fun unveil(doc: Doc) = library.tree.let { t -> unveiled.update { old -> old + (t.around(doc) + doc).filter { it.lock != null }.map { it.id } } }

    /** True the first time only: something is explained once. */
    fun firstTime(what: String): Boolean = !prefs.getBoolean(what, false).also { prefs.edit().putBoolean(what, true).apply() }

    /** What is marked; an empty set starts selecting, null ends it. */
    fun select(ids: Set<String>?) {
        _selected.value = ids
    }

    fun mark(id: String, on: Boolean = id !in _selected.value.orEmpty()) = _selected.update { old -> old.orEmpty().let { if (on) it + id else it - id } }

    fun star(doc: Doc) = change { library.update(doc.id) { it.copy(starred = !doc.starred) } }

    /** Moves them to the end of [folder]. Undo puts each back where it was. */
    fun move(docs: List<Doc>, folder: String?) = change {
        val before = docs.mapNotNull { library.tree[it.id] }
        val back = wayBack(before)
        library.move(before.map { it.id }, folder)
        select(null)
        val moved = before.filter { old -> library.tree[old.id]?.let { it.folder != old.folder } == true }
        if (moved.isEmpty()) return@change
        val to = when {
            folder == null -> "My files"
            Library.isSafe(folder) -> "the Safe"
            else -> "“${library.tree[folder]?.name}”"
        }
        say("${things(moved)} moved to $to") { back(moved) }
    }

    /** One document dropped on another: a new folder there holds them all. */
    fun gather(docs: List<Doc>, onto: Doc) = change {
        val before = (docs + onto).mapNotNull { library.tree[it.id] }
        val back = wayBack(before)
        val name = DocNames.numbered("Folder") { library.tree.isTaken(it, "", true, onto.folder) }
        val folder = library.gather(docs.map { it.id }, onto.id, name) ?: return@change
        select(null)
        say("New folder “${folder.name}”") {
            back(before)
            if (library.tree.children(folder.id).isEmpty()) library.delete(listOf(folder.id))
        }
    }

    /** Puts them where they are now, once they are somewhere else. If the folder has gone by then: to the top of where it was. */
    private fun wayBack(docs: List<Doc>): suspend (List<Doc>) -> Unit {
        val roots = library.tree.let { t -> docs.associate { it.id to t.root(it) } }
        return { some ->
            for (old in some) {
                val folder = old.folder.takeIf { f -> f == null || Library.isSafe(f) || library.tree[f]?.let { !library.tree.isBinned(it) } == true } ?: roots[old.id]
                library.update(old.id) { it.copy(folder = folder, place = old.place, name = old.name) }
            }
        }
    }

    /** The user's own order for the open folder. */
    fun arrange(ids: List<String>) = change { library.arrange(ids) }

    /** Deletes what is in this place's bin for good. */
    fun emptyBin(bin: String, turnOff: Boolean = false) = change {
        library.delete(library.tree.binOf(rootOfBin(bin)).map { it.id })
        if (turnOff) FilePrefs.setBin(getApplication(), false)
        select(null)
        // It isn't listed any more when it is empty; it stays open to say so, unless it is off.
        openFolder(if (turnOff) rootOfBin(bin) else bin)
    }

    /** Reads the text of [docs] on the phone, so that their content can be searched. It goes on until it is done or cancelled. */
    fun read(docs: List<Doc>) {
        if (_reading.value != null) return
        readFrom = _folder.value
        // Not started before it is known as the job: it can be through before `start` returns.
        val new = viewModelScope.launch(start = CoroutineStart.LAZY) {
            var bad = 0
            try {
                docs.forEachIndexed { i, asked ->
                    currentCoroutineContext().ensureActive()
                    // As it is now: one can go on working meanwhile.
                    val doc = library.tree.run { this[asked.id]?.takeUnless(::isBinned) } ?: return@forEachIndexed
                    _reading.value = Reading(doc.name, i, docs.size)
                    val read = try {
                        DocText.of(getApplication(), library, doc)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    } catch (e: OutOfMemoryError) {
                        null
                    }
                    // One that was renamed or changed under the reader isn't damaged: it is offered again.
                    if (read == null && library.tree[doc.id]?.let { it.fileName == doc.fileName && it.changed == doc.changed } == true) {
                        bad++
                        synchronized(unreadable) { unreadable[doc.id] = doc.changed }
                    }
                }
                if (bad > 0) say(if (bad == 1) "One document couldn't be read. It may have a password." else "$bad documents couldn't be read. They may have a password.")
            } finally {
                if (job == currentCoroutineContext()[Job]) stopReading()
            }
        }
        job = new
        new.start()
    }

    /** Its card goes at once, even if the page that is being read takes longer. */
    fun stopReading() {
        job?.cancel()
        job = null
        _reading.value = null
        reads.value++
    }

    private fun say(text: String, undo: (suspend () -> Unit)? = null) {
        _message.value = Notice(text, undo?.let { { change(it); Unit } })
    }

    /** The message was shown. */
    fun said(notice: Notice) {
        _message.compareAndSet(notice, null)
    }

    /** Changes the library; a problem is told to the user. */
    private fun change(by: suspend () -> Unit) = viewModelScope.launch {
        try {
            by()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            say(e.message?.takeIf { it.endsWith(".") } ?: "That didn't work. The phone may be full.")
        }
    }

    private fun things(docs: List<Doc>) = docs.singleOrNull()?.let { "“${it.name}”" } ?: "${docs.size} items"

    companion object {
        /** The documents used last, as a folder: "See all" on Home. */
        const val RECENT = "recent"
        private const val BIN = "bin"
        private const val RECENT_ON_HOME = 10
        private const val TYPING = 250L

        /** So many earlier searches are remembered. */
        private const val EARLIER = 10

        /** The bin as a folder: of My files (null), or of the Safe, which has one of its own behind its PIN. */
        fun binOf(root: String?): String = if (root == null) BIN else "$BIN-$root"

        fun isBin(folder: String?): Boolean = folder == BIN || rootOfBin(folder) != null

        /** The Safe that [folder] is, or whose bin it is: both are behind its PIN. */
        fun safeOf(folder: String?): String? = (rootOfBin(folder) ?: folder)?.takeIf(Library::isSafe)

        private fun rootOfBin(folder: String?): String? = folder?.takeIf { it.startsWith("$BIN-") }?.removePrefix("$BIN-")
    }
}

/** A short message at the bottom of the screen, perhaps with Undo. */
class Notice(val text: String, val undo: (() -> Unit)?)
