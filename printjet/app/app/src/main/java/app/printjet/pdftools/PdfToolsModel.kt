package app.printjet.pdftools

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.util.SizeF
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.viewModelScope
import app.printjet.files.Doc
import app.printjet.files.Library
import app.printjet.receipt.ReceiptData
import app.printjet.scan.ScanImaging
import app.printjet.sign.SignatureModel
import app.printjet.ui.PageInView
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

enum class PdfTask { MERGE, SPLIT, PROTECT, SIGN, WATERMARK }

enum class SplitBy { PAGES, RANGES, EACH }

/** How a file of [count] pages is being split. */
data class SplitChoice(
    val by: SplitBy = SplitBy.PAGES,
    val picked: Set<Int> = emptySet(),
    val cuts: Set<Int> = emptySet(),
    val separate: Boolean = false
) {
    /** The pages (0-based) of each new file. */
    fun groups(count: Int): List<List<Int>> = when (by) {
        SplitBy.PAGES -> picked.filter { it < count }.sorted().let { p ->
            if (p.isEmpty()) emptyList() else if (separate) p.map { listOf(it) } else listOf(p)
        }
        // One range is the whole file: nothing to split yet.
        SplitBy.RANGES -> PdfTools.ranges(count, cuts).takeIf { it.size > 1 }.orEmpty()
        SplitBy.EACH -> (0 until count).map { listOf(it) }
    }

    /** A page tapped: picked or not; or the line before it: the start of a new file, or not. */
    fun tap(page: Int): SplitChoice = when (by) {
        SplitBy.PAGES -> copy(picked = if (page in picked) picked - page else picked + page)
        SplitBy.RANGES -> if (page == 0) this else copy(cuts = if (page in cuts) cuts - page else cuts + page)
        SplitBy.EACH -> this
    }

    /** Every page a file is the same as all of them picked, each on its own: what a tap goes on from. */
    fun picking(count: Int): SplitChoice = if (by == SplitBy.EACH) copy(by = SplitBy.PAGES, picked = (0 until count).toSet(), separate = true) else this

    /** The new files together hold every page: then the original isn't needed any more. */
    fun holdsAll(count: Int) = by != SplitBy.PAGES || (0 until count).all(picked::contains)

    /** "Take out pages" with none picked: every page becomes a file, once the user has said so. */
    fun isEveryPage(count: Int) = by == SplitBy.PAGES && picked.isEmpty() && count > 1
}

/** Merge, Split, Protect, Sign and Watermark: how each is set up, and the new files. */
class PdfToolsModel(app: Application) : PdfModel(app, "pdftools") {

    val split = MutableStateFlow(SplitChoice())

    private val prefs = app.getSharedPreferences(SignatureModel.PREFS, Context.MODE_PRIVATE)

    /**
     * It begins with the look, not the text, of the last one made. What is typed lives in Compose's
     * state: a flow comes back a moment late, and letters typed meanwhile would be lost.
     */
    val watermark = mutableStateOf(prefs.getString(LOOK, null)?.let { runCatching { Watermark.of(JSONObject(it)) }.getOrNull() } ?: Watermark())

    /** The new password, typed twice. In memory only: it outlives turning the phone, not the file. */
    val password = mutableStateOf("")
    val again = mutableStateOf("")

    /** The file had a password, and the new one shall have none. */
    val unprotect = MutableStateFlow(false)

    /**
     * The originals leave My files once the new file is kept there; null: they stay. Otherwise
     * the ids of the originals whose PINs were asked for this.
     */
    val leaving = MutableStateFlow<Set<String>?>(null)

    /** What was set up when new files were last really saved, in My files or on the phone; see [unsaved]. */
    private val saved = MutableStateFlow<Any?>(null)
    private var making: Any? = null

    /** The new files made last hold every page of what they were made from. */
    var heldAll = false
        private set

    /** What the user has set up for [task], if there is anything that leaving would lose. */
    private fun setUp(task: PdfTask): Any? = when (task) {
        PdfTask.MERGE -> files.value.map { it.file }.takeIf { it.size > 1 }
        PdfTask.SPLIT -> split.value.picking(files.value.firstOrNull()?.pages ?: 0).let { it.picked to it.cuts }.takeIf { (picked, cuts) -> picked.isNotEmpty() || cuts.isNotEmpty() }
        else -> null
    }

    /** Pages are picked, cuts made or files gathered that no saved file was made with: leaving would lose that. */
    fun unsaved(task: PdfTask): Boolean = setUp(task).let { it != null && it != saved.value }

    /** The files made last are where they belong: in My files, or on the phone. */
    fun saved() {
        saved.value = making
        kept = made
    }

    private val _stamps = MutableStateFlow<List<Stamp>>(emptyList())
    val stamps: StateFlow<List<Stamp>> = _stamps
    private var stampId = 0L

    /** The pages' sizes as shown, read when they are first needed; empty if they can't be. */
    private var sizes: List<SizeF>? = null

    /** The page that shows while signing, or setting up a watermark; Split begins there. */
    val signPage = MutableStateFlow(0)

    private val before = ArrayDeque<List<Stamp>>()
    private val _canUndo = MutableStateFlow(false)
    val canUndo: StateFlow<Boolean> = _canUndo

    /** The signatures in the file made last, and those in one that was really saved. */
    private var made: List<Stamp> = emptyList()
    private var kept: List<Stamp> = emptyList()
    val unsaved: Boolean get() = _stamps.value.let { it.isNotEmpty() && it != kept }
    override val losesWork: Boolean get() = unsaved || PdfTask.entries.any { unsaved(it) }

    /** A document comes with the page at which it was being read. */
    override suspend fun opened(file: PdfFile) {
        signPage.value = PageInView.take(file.from).coerceIn(0, maxOf(0, file.pages - 1))
    }

    override fun forgot() {
        split.value = SplitChoice()
        watermark.value = watermark.value.copy(pages = null)
        _stamps.value = emptyList()
        sizes = null
        signPage.value = 0
        before.clear()
        _canUndo.value = false
        made = emptyList()
        kept = emptyList()
        password.value = ""
        again.value = ""
        unprotect.value = false
        leaving.value = null
        saved.value = null
        making = null
    }

    /** Changes the choice as it is now: what is on the screen may be a tap behind. */
    fun choose(by: (SplitChoice) -> SplitChoice) = split.update(by)

    private val coverLock = Mutex()

    /** A small picture of a file's first page, for the list of files to merge; null if it can't be drawn. */
    suspend fun cover(file: PdfFile): Bitmap? = coverLock.withLock {
        withContext(Dispatchers.IO) { runCatching { PdfPictures.use(file.file) { it.fit(0, COVER_EDGE) } }.getOrNull() }
    }

    /** The signatures are about to change: one step for [undo]. */
    fun step() {
        before.addLast(_stamps.value)
        if (before.size > 50) before.removeFirst()
        _canUndo.value = true
    }

    fun undo() {
        _stamps.value = before.removeLastOrNull() ?: return
        _canUndo.value = before.isNotEmpty()
    }

    /**
     * Puts [signature] on a page of [w] by [h], its middle at a part of the page's width and
     * height, or so near to that that all of it is on the page; returns its id.
     */
    fun place(signature: Signature, page: Int, x: Float, y: Float, w: Float, h: Float): Long {
        step()
        fun inside(at: Float, half: Float) = if (half >= 0.5f) 0.5f else at.coerceIn(half, 1f - half)
        val stamp = Stamp(++stampId, signature, page, x, y).let { it.copy(x = inside(x, it.width / 2), y = inside(y, it.height(w, h) / 2)) }
        _stamps.value += stamp
        return stamp.id
    }

    /** Another one like it on the same page of [w] by [h], on top, a little to the right and down; returns its id. */
    fun duplicate(stamp: Stamp, w: Float, h: Float): Long {
        step()
        val by = stamp.height(w, h) * 0.15f
        val id = ++stampId
        _stamps.value += stamp.copy(id = id, origin = id, x = (stamp.x + by * h / w).coerceAtMost(1f), y = (stamp.y + by).coerceAtMost(1f))
        return id
    }

    /** The next one over ([up]) or under [stamp] that touches it, on a page of [w] by [h]: what it can change places with. */
    fun neighbour(stamp: Stamp, up: Boolean, w: Float, h: Float): Stamp? {
        val all = _stamps.value
        val at = all.indexOfFirst { it.id == stamp.id }
        if (at < 0) return null
        val side = if (up) all.drop(at + 1) else all.take(at).asReversed()
        return side.firstOrNull { it.page == stamp.page && it.overlaps(stamp, w, h) }
    }

    /** Just over or under [other], whichever side of it [stamp] wasn't. */
    fun swap(stamp: Stamp, other: Stamp) {
        step()
        val all = _stamps.value
        val up = all.indexOfFirst { it.id == other.id } > all.indexOfFirst { it.id == stamp.id }
        _stamps.value = all.filterNot { it.id == stamp.id }.flatMap { if (it.id != other.id) listOf(it) else if (up) listOf(it, stamp) else listOf(stamp, it) }
    }

    /** While a finger moves it, [step] comes first and once. */
    fun change(id: Long, by: (Stamp) -> Stamp) {
        _stamps.value = _stamps.value.map { if (it.id == id) by(it) else it }
    }

    /**
     * The same place, size and colour on every page; copies made before are replaced. On a page of
     * another size it is scaled as its own page would be to fit into that one.
     */
    fun onAllPages(stamp: Stamp) {
        val file = files.value.firstOrNull() ?: return
        viewModelScope.launch(Dispatchers.Main.immediate) {
            val sizes = sizes ?: working("Copying to all pages") {
                runCatching { PdfPictures.use(file.file) { p -> (0 until p.count).map(p::size) } }.getOrDefault(emptyList())
            }
            // As it is by now; gone if the document was left meanwhile.
            val first = _stamps.value.firstOrNull { it.id == stamp.id } ?: return@launch
            this@PdfToolsModel.sizes = sizes
            step()
            val from = sizes.getOrNull(first.page)
            _stamps.value = _stamps.value.filter { it.id == first.id || it.origin != first.origin } + (0 until file.pages).filter { it != first.page }.map { page ->
                val to = sizes.getOrNull(page)
                val by = if (from == null || to == null) 1f else minOf(1f, to.height / from.height * from.width / to.width)
                first.copy(id = ++stampId, page = page, width = first.width * by)
            }
        }
    }

    fun copies(stamp: Stamp) = _stamps.value.count { it.origin == stamp.origin }

    fun delete(stamp: Stamp, everywhere: Boolean) {
        step()
        _stamps.value = _stamps.value.filterNot { if (everywhere) it.origin == stamp.origin else it.id == stamp.id }
    }

    /** Makes the new files for [task], in the shared folder, ready to save, share or print. */
    suspend fun make(task: PdfTask, password: String = this.password.value): List<File> {
        val files = files.value
        val choice = split.value
        val signed = _stamps.value
        val mark = watermark.value
        val open = unprotect.value
        making = setUp(task)
        heldAll = task != PdfTask.SPLIT || choice.holdsAll(files.first().pages)
        val doing = when (task) {
            PdfTask.MERGE -> "Merging files"
            PdfTask.SPLIT -> "Splitting the file"
            PdfTask.PROTECT -> if (open) "Removing the password" else "Adding the password"
            PdfTask.SIGN -> "Signing"
            PdfTask.WATERMARK -> "Adding the watermark"
        }
        return working(doing) {
            PdfTools.init(getApplication())
            val out = ScanImaging.sharedDir(getApplication())
            val names = names(task, files, choice, open)
            val made = names.map { File(out, "$it.pdf") }
            // Once the tool is left, merging and splitting stop before the next file.
            val work = currentCoroutineContext()
            when (task) {
                PdfTask.MERGE -> MergeSplit.merge(getApplication(), files.map { it.file }, made.single()) { work.ensureActive() }
                PdfTask.SPLIT -> MergeSplit.split(getApplication(), files.single().file, choice.groups(files.single().pages), made) { work.ensureActive() }
                // PrintJet's own copy has no password.
                PdfTask.PROTECT -> if (open) files.single().file.copyTo(made.single(), overwrite = true)
                else PdfTools.protect(files.single().file, made.single(), password)
                PdfTask.SIGN -> PdfStamp.sign(files.single().file, made.single(), signed)
                PdfTask.WATERMARK -> PdfStamp.watermark(getApplication(), files.single().file, made.single(), mark)
            }
            made
        }.also {
            if (task == PdfTask.SIGN) this.made = signed
            if (task == PdfTask.WATERMARK) prefs.edit().putString(LOOK, mark.copy(text = "", pages = null).toJson().toString()).apply()
        }
    }

    /** The data of receipts goes along with their pages into [made], the new documents in My files. */
    suspend fun follow(task: PdfTask, made: List<Doc>) {
        val library = Library.of(getApplication())
        var at = 0
        for (f in files.value) {
            // Which of this file's pages each new document has.
            val pages = when (task) {
                PdfTask.MERGE -> listOf(List(at) { null } + List(f.pages) { it })
                PdfTask.SPLIT -> split.value.groups(f.pages)
                else -> return
            }
            library.docAt(f.from)?.takeIf { it.changed == f.version }?.let { doc -> pages.forEachIndexed { i, p -> ReceiptData.follow(library, doc, made[i], p) } }
            at += f.pages
        }
    }

    companion object {
        private const val COVER_EDGE = 160

        /** The last watermark's, in the settings. */
        private const val LOOK = "watermark"

        /** Names (without .pdf) for the new files. */
        fun names(task: PdfTask, files: List<PdfFile>, choice: SplitChoice, unprotect: Boolean = false): List<String> {
            val first = files.firstOrNull() ?: error("Choose a PDF first.")
            // Another app may give a name that is too long for a file here, or has a slash in it. The ending stays whole: it tells the files apart.
            fun named(ending: String) = Library.clean(first.name, " $ending")
            return when (task) {
                PdfTask.MERGE -> listOf(named("(merged)"))
                PdfTask.PROTECT -> listOf(named(if (unprotect) "(unlocked)" else "(locked)"))
                PdfTask.SIGN -> listOf(named("(signed)"))
                PdfTask.WATERMARK -> listOf(named("(watermark)"))
                PdfTask.SPLIT -> choice.groups(first.pages).also { check(it.isNotEmpty()) { "Choose the pages first." } }.map { g ->
                    val run = g.size > 1 && g.last() - g.first() == g.size - 1
                    when {
                        g.size == 1 -> named("page ${g[0] + 1}")
                        run -> named("pages ${g.first() + 1}-${g.last() + 1}")
                        else -> named("${g.size} pages")
                    }
                }
            }
        }
    }
}
