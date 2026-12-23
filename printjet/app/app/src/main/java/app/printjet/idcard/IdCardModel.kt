package app.printjet.idcard

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import app.printjet.ToolModel
import app.printjet.docscan.OcrScript
import app.printjet.docscan.TextReader
import app.printjet.files.DocNames
import app.printjet.files.Library
import app.printjet.scan.Corners
import app.printjet.scan.DocFilter
import app.printjet.scan.PageText
import app.printjet.scan.PaperFinder
import app.printjet.scan.PictureQuality
import app.printjet.scan.ScanImaging
import app.printjet.ui.Shortcut
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What a PDF is made for. */
enum class IdUse { SAVE, SHARE, PRINT }

/** Which side of which page. */
data class SideAt(val page: Int, val side: Int)

/** The frame being set around one side; [fresh] until its photo is accepted. */
data class IdCrop(val at: SideAt, val corners: Corners, val fresh: Boolean)

/** Everything the user has done so far. */
data class IdState(
    val type: IdType = IdType.CARD,
    /** Both sides are wanted: with one there, the back is still to come. */
    val both: Boolean = false,
    val paper: IdPaper = IdPaper.A4,
    val filter: DocFilter.Mode = DocFilter.Mode.ORIGINAL,
    val rounded: Boolean = true,
    /** As typed by the user; null for the usual name. */
    val name: String? = null,
    /** Each page holds one side, or the front and the back. */
    val pages: List<List<IdSide>> = emptyList(),
    val crop: IdCrop? = null,
    /** What the tool was started with, for keeping the result beside it. */
    val from: List<Uri> = emptyList()
) {
    val look get() = IdLook(type, paper, filter, rounded)
    val needsBack: Boolean get() = both && pages.singleOrNull()?.size == 1
    fun at(at: SideAt): IdSide? = pages.getOrNull(at.page)?.getOrNull(at.side)
}

/**
 * ID card: photos of cards and passports, put on a page at their real size, one side or both.
 *
 * The photos are private papers. They are kept in a folder of their own that Android doesn't
 * back up, only while the tool is open, and survive Android closing PrintJet while the camera is
 * in front; [close] deletes them and the PDF made of them.
 */
class IdCardModel(app: Application, saved: SavedStateHandle) : AndroidViewModel(app), ToolModel {

    private val prefs = prefs(app)
    private val root = File(app.noBackupFilesDir, FOLDER)

    /** This visit's folder; another one for each, so clearing up can't hit the next. */
    private var dir = File(root, UUID.randomUUID().toString())

    private val _state = MutableStateFlow(start())
    val state: StateFlow<IdState> = _state

    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = _busy

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message

    /** The states before the last changes. */
    private val history = MutableStateFlow<List<IdState>>(emptyList())
    val undoable: StateFlow<List<IdState>> = history

    /** Where the next photo goes, if it takes the place of another. */
    private var target: SideAt? = null
    private var job: Job? = null

    /** The side that is being taken again, for the words over PrintJet's camera. */
    val expected: SideAt? get() = target

    /** The last PDF handed out, in the folder other apps can read from; noted with this visit's folder for after a restart. */
    private var made: File? = null
        set(file) {
            field = file
            prefs.edit().putString(MADE, file?.let { "${dir.name}:${it.path}" }).apply()
        }

    /** What the last PDF for saving shows, and what is really saved. */
    private var saving: IdState? = null
    private var kept: IdState? = null

    /** Stand-ins for tests. */
    internal var finder: (android.graphics.Bitmap) -> Corners? = PaperFinder::find
    internal var reader: TextReader = TextReader.MlKit

    init {
        saved.get<Bundle>(SAVED)?.takeIf { it.containsKey("dir") }?.let { b ->
            runCatching {
                val folder = File(root, checkNotNull(b.getString("dir")))
                _state.value = IdCodec.read(checkNotNull(b.getString("state")), folder)
                target = b.getString("target")?.split(',')?.let { (p, s) -> SideAt(p.toInt(), s.toInt()) }
                dir = folder
                prefs.getString(MADE, null)?.takeIf { it.substringBefore(':') == folder.name }?.let { made = File(it.substringAfter(':')) }
                b.getString("before")?.let { history.value = listOf(IdCodec.read(it, folder)) }
            }.onFailure { Log.w("PrintJet", "cards not restored", it) }
        }
        saved.setSavedStateProvider(SAVED) {
            // Whoever opens PrintJet next would see a private document without its PIN: nothing is kept, and the next start clears up.
            val library = Library.of(app)
            if (library.isPrivate(_state.value.from)) Bundle() else Bundle().apply {
                putString("dir", dir.name)
                putString("state", IdCodec.write(_state.value))
                // One step of Undo: a new photo whose frame is open can still be given up for the one it replaced.
                history.value.lastOrNull()?.takeUnless { library.isPrivate(it.from) }?.let { putString("before", IdCodec.write(it)) }
                target?.let { putString("target", "${it.page},${it.side}") }
            }
        }
        alive += dir.name
        viewModelScope.launch { clearUp(app) }
    }

    /** Nothing photographed yet: on A4 and in its own colours, whatever the last card had. */
    private fun start(type: IdType = IdType.CARD) = IdState(
        type = type,
        both = type == IdType.CARD && prefs.getBoolean(BOTH, false),
        paper = paperFor(type),
        rounded = prefs.getBoolean(ROUNDED, true)
    )

    /** A passport starts on A4 too, until the user has chosen a size here; then on the one used last. */
    private fun paperFor(type: IdType): IdPaper =
        if (type == IdType.CARD || !prefs.getBoolean(OWN_PAPER, false)) IdPaper.A4
        else IdPaper.entries.firstOrNull { it.name == prefs.getString(PAPER, null) } ?: IdPaper.A4

    /** There is something that leaving would lose. */
    val unsaved: Boolean get() = _state.value.let { it.pages.isNotEmpty() && it.copy(crop = null) != kept }
    override val losesWork: Boolean get() = unsaved

    fun say(text: String?) {
        _message.value = text
    }

    /** A step that Undo takes back. */
    private fun change(by: (IdState) -> IdState) {
        val old = _state.value
        val new = by(old)
        if (new == old) return
        history.value = (history.value + old.copy(crop = null)).takeLast(STEPS)
        _state.value = new
    }

    fun undo() {
        val last = history.value.lastOrNull() ?: return
        if (_busy.value != null) return
        history.value = history.value.dropLast(1)
        _message.value = null
        _state.value = last
    }

    // Before the first photo.

    /** One side, both sides or a passport; which of the first two is remembered. */
    fun choose(type: IdType, both: Boolean) {
        if (_state.value.pages.isNotEmpty() || _busy.value != null) return
        if (type == IdType.CARD) prefs.edit().putBoolean(BOTH, both).apply()
        history.value = emptyList()
        _state.value = start(type)
    }

    // Photos.

    /** The next photo is a new one, or takes the place of [at]; the old one stays until it is there. */
    fun expect(at: SideAt? = null) {
        target = at
        _message.value = null
    }

    /**
     * A photo from the scanner, or [chosen] from the gallery. The file is deleted. [seen] is where
     * PrintJet's camera saw the card, from 0 to 1 of the upright photo.
     */
    fun add(photo: File, chosen: Boolean, seen: Corners? = null) {
        val at = target?.takeIf { _state.value.at(it) != null }
        target = null
        val visit = dir
        // Something else is going on: the photo waits for it.
        if (_busy.value != null) {
            viewModelScope.launch {
                try {
                    _busy.first { it == null }
                } catch (e: CancellationException) {
                    photo.delete()
                    throw e
                }
                if (dir == visit) { target = at; add(photo, chosen, seen) } else photo.delete()
            }
            return
        }
        working("Adding the photo", after = { photo.delete() }) {
            val side = take(photo, _state.value.type, chosen, seen)
            // Taken again before it was accepted: one step for Undo and Back, not two.
            if (at != null && _state.value.crop?.let { it.fresh && it.at == at } == true) _state.value = place(_state.value.copy(crop = null), side, at)
            else change { place(it.copy(crop = null), side, at) }
            val now = _state.value
            // A card with two sides, and a photo that nobody has cut out yet: its frame first.
            if (now.both || chosen) _state.value = now.copy(crop = IdCrop(at ?: SideAt(now.pages.lastIndex, now.pages.last().lastIndex), side.corners, fresh = true))
            else settled()
        }
    }

    private fun place(s: IdState, side: IdSide, at: SideAt?): IdState = when {
        at != null -> s.copy(pages = s.pages.replacing(at, side))
        s.needsBack -> s.copy(pages = listOf(s.pages.single() + side))
        else -> s.copy(pages = s.pages + listOf(listOf(side)), both = s.both && s.pages.isEmpty())
    }

    private suspend fun take(photo: File, type: IdType, chosen: Boolean, seen: Corners? = null): IdSide = withContext(Dispatchers.IO) {
        dir.mkdirs()
        IdPictures.take(photo, File(dir, "${UUID.randomUUID()}.jpg"), type, chosen, seen, finder)
    }

    /**
     * Pictures from My files, Scan document or another app: what they show decides how they are put
     * on the page, unless the tile Passport asked for one. Without pictures that waits for a photo.
     */
    override fun open(files: List<Uri>, shortcut: Shortcut?) {
        val asked = IdType.PASSPORT.takeIf { shortcut == Shortcut.PASSPORT }
        if (files.isEmpty() && asked == null) return
        // What was open before goes, and the work on it.
        if (_busy.value != null || _state.value.pages.isNotEmpty()) close()
        if (files.isEmpty()) return choose(IdType.PASSPORT, both = false)
        val app = getApplication<Application>()
        history.value = emptyList()
        target = null
        _state.value = start()
        // Copies that others made for this tool; also those it doesn't get to.
        val copies = files.filter { it.scheme == "file" }.mapNotNull { it.path?.let(::File) }.filter { isCopy(it) }
        working("Opening", after = { copies.forEach(::drop) }) {
            var type = asked
            val sides = mutableListOf<IdSide>()
            var failed = 0
            var others = 0
            for (uri in files) {
                currentCoroutineContext().ensureActive()
                val copy = withContext(Dispatchers.IO) { dir.mkdirs(); File.createTempFile("open", null, dir) }
                try {
                    withContext(Dispatchers.IO) {
                        checkNotNull(app.contentResolver.openInputStream(uri)).use { i -> FileOutputStream(copy).use { o -> i.copyTo(o) } }
                    }
                    val seen = asked ?: withContext(Dispatchers.IO) { recognised(copy) }
                    val of = type ?: (seen ?: IdType.CARD).also { type = it }
                    // One page size and one real size for all.
                    if (seen != null && seen != of) others++
                    else sides += take(copy, of, chosen = true).copy(scanned = uri.path?.let { File(it).parentFile?.name?.startsWith(HANDED) } == true)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("PrintJet", "card not opened", e)
                    failed++
                } finally {
                    copy.delete()
                }
            }
            say(listOfNotNull(
                if (failed == 0) null else if (files.size == 1) "This picture can't be read." else "$failed of ${files.size} pictures can't be read.",
                if (others == 0) null else if (type == IdType.CARD) "Only the cards are here. Open passports by themselves, since they have another size."
                else "Only the passports are here. Open cards by themselves, since they have another size."
            ).joinToString(" ").ifEmpty { null })
            if (sides.isEmpty()) return@working
            val of = type ?: IdType.CARD
            // Two pictures of a card are its two sides.
            val both = of == IdType.CARD && sides.size == 2
            _state.value = start(of).copy(both = both, pages = if (both) listOf(sides) else sides.map(::listOf), from = files)
        }
    }

    private fun isCopy(file: File) = file.canonicalFile.let { f ->
        f.startsWith(getApplication<Application>().cacheDir.canonicalFile) || f.parentFile?.name?.startsWith(HANDED) == true
    }

    private fun drop(copy: File) {
        copy.delete()
        copy.parentFile?.takeIf { it.name.startsWith(HANDED) && it.list().isNullOrEmpty() }?.let {
            it.delete()
            alive -= it.name
        }
    }

    private fun recognised(photo: File): IdType? = runCatching {
        val picture = checkNotNull(ScanImaging.decodeUpright(photo, READ_EDGE))
        try {
            reader.read(picture, OcrScript.LATIN).let { IdPapers.typeOf(it) ?: IdPapers.typeIn(it) }
        } finally {
            picture.recycle()
        }
    }.onFailure { Log.w("PrintJet", "card not recognised: ${it.message}") }.getOrNull()

    // The frame around a side.

    fun crop(at: SideAt) {
        if (_busy.value != null) return
        _message.value = null
        _state.value = _state.value.let { s -> s.copy(crop = s.at(at)?.let { IdCrop(at, it.corners, fresh = false) }) }
    }

    fun frame(corners: Corners) {
        _state.value = _state.value.let { it.copy(crop = it.crop?.copy(corners = corners)) }
    }

    fun whole() {
        _message.value = null
        cropped()?.let { frame(Corners.all(it.width.toFloat(), it.height.toFloat())) }
    }

    fun auto() {
        val side = cropped() ?: return
        working("Looking for the edges") {
            val found = withContext(Dispatchers.IO) { IdPictures.find(side, finder) }
            if (found == null) say("No clear edges were found. Drag the corners to the edges.")
            else if (cropped()?.file == side.file) frame(found)
        }
    }

    private fun cropped(): IdSide? = _state.value.let { s -> s.crop?.let { s.at(it.at) } }

    /** The frame is right: on to the next side, or to the page. */
    fun cropDone() {
        val crop = _state.value.crop ?: return
        if (_busy.value != null) return
        _message.value = null
        fun set(s: IdState) = s.copy(crop = null, pages = s.at(crop.at)?.let { s.pages.replacing(crop.at, it.copy(corners = crop.corners)) } ?: s.pages)
        if (crop.fresh) {
            _state.value = set(_state.value)
            settled()
        } else change(::set)
    }

    /** Leaving the frame would lose something: a photo just taken, or a frame that was moved. */
    val cropUnsaved: Boolean get() = _state.value.crop?.let { it.fresh || cropped()?.corners != it.corners } == true

    /** Back from the frame: a new photo goes, and the one it replaced comes back; an old one keeps its frame. */
    fun cropCancel() {
        val s = _state.value
        val crop = s.crop ?: return
        _message.value = null
        if (!crop.fresh) _state.value = s.copy(crop = null)
        else if (history.value.isNotEmpty()) undo()
        else _state.value = without(s.copy(crop = null), crop.at)
    }

    /** A new photo is accepted. Undo takes back changes and photos replaced, not photos added: Delete is for those. */
    private fun settled() {
        fun IdState.sides() = pages.sumOf { it.size }
        if (history.value.lastOrNull()?.sides() != _state.value.sides()) history.value = emptyList()
    }

    // The finished pages.

    /** Enough with the front. */
    fun frontOnly() {
        _state.value = _state.value.copy(both = false)
    }

    fun addBack() = change { if (it.pages.singleOrNull()?.size == 1) it.copy(both = true, paper = if (it.paper == IdPaper.ORIGINAL) IdPaper.A4 else it.paper) else it }

    fun turn(at: SideAt) = change { s -> s.at(at)?.let { s.copy(pages = s.pages.replacing(at, it.copy(turn = (it.turn + 90) % 360))) } ?: s }

    fun remove(at: SideAt) = change { without(it, at) }

    private fun without(s: IdState, at: SideAt): IdState {
        val pages = s.pages.mapIndexed { p, sides -> if (p == at.page) sides.filterIndexed { i, _ -> i != at.side } else sides }.filter { it.isNotEmpty() }
        // Without its last side the tool starts again, on A4: Original has no page for two. Without its back it is a page with one side.
        return if (pages.isEmpty()) start(s.type) else s.copy(pages = pages, both = pages.first().size == 2)
    }

    /** A passport is one picture: a page with two sides stays a card. */
    fun setType(type: IdType) = change { s -> if (type == IdType.PASSPORT && s.pages.any { it.size > 1 }) s else s.copy(type = type) }

    /** Original has no page for two sides: each becomes a page of its own. The screen asks first. */
    fun setPaper(paper: IdPaper) {
        change { if (paper == IdPaper.ORIGINAL) it.copy(paper = paper, both = false, pages = it.pages.flatMap { sides -> sides.map(::listOf) }) else it.copy(paper = paper) }
        prefs.edit().putBoolean(OWN_PAPER, true).putString(PAPER, paper.name).apply()
    }

    fun setFilter(filter: DocFilter.Mode) = change { it.copy(filter = filter) }

    fun setRounded(rounded: Boolean) {
        change { it.copy(rounded = rounded) }
        prefs.edit().putBoolean(ROUNDED, rounded).apply()
    }

    fun setName(name: String) = change { it.copy(name = name.trim().takeIf { n -> n.isNotEmpty() }?.let(Library::clean)) }

    fun name(): String = _state.value.name ?: DocNames.next(getApplication())

    /**
     * The pages as a PDF in the shared folder. The text goes in, unseen, but for printing. Once it
     * is safely where it was to go, [saved] is told, and the tool can be left without a question.
     */
    suspend fun makePdf(use: IdUse): File = busyWith("Making the PDF") {
        val app = getApplication<Application>()
        val state = _state.value.copy(crop = null)
        check(state.pages.isNotEmpty()) { "There is no photo yet." }
        if (use == IdUse.SAVE) {
            saving = state
            kept = null
        }
        val folder = dir
        val file = File(withContext(Dispatchers.IO) { ScanImaging.sharedDir(app) }, "${name()}.pdf")
        made = file
        var unread = false
        withContext(Dispatchers.IO) {
            val script = OcrScript.chosen(app)
            val text: (IdSide) -> PageText? = { side ->
                runCatching { IdPictures.read(side) { reader.read(it, script) } }
                    .onFailure { Log.w("PrintJet", "text not read: ${it.message}"); unread = true }.getOrNull()
            }
            IdPictures.writePdf(state.pages, state.look, PictureQuality.chosen(app).jpeg, file, folder) { if (use == IdUse.PRINT) null else text(it) }
            // Left while it was made.
            if (dir != folder) file.delete()
        }
        currentCoroutineContext().ensureActive()
        if (unread) say("The text couldn't be read, so this PDF can't be searched. Google Play services may still be downloading the reader.")
        file
    }

    /** The PDF made last is in My files or on the phone now. */
    fun saved() {
        kept = saving
    }

    /**
     * The cut-out cards as pictures for Scan document, where each becomes an ordinary page, as
     * private as what it comes from. Not those that are pages there already.
     */
    suspend fun asPhotos(): List<File> = busyWith("Opening") {
        val folder = dir
        val state = _state.value
        withContext(Dispatchers.IO) {
            val library = Library.of(getApplication())
            state.pages.flatten().filterNot { it.scanned }.map { side ->
                val (w, h) = side.cut
                val picture = IdPictures.card(side, w, h)
                try {
                    File.createTempFile("page", ".jpg", folder).also { f -> FileOutputStream(f).use { check(picture.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, it)) } }
                        .also { library.madeFrom(it, library.sourcesOf(state.from), secret = library.isPrivate(state.from)) }
                } finally {
                    picture.recycle()
                }
            }
        }
    }

    private suspend fun <T> busyWith(what: String, block: suspend () -> T): T {
        val folder = dir
        _busy.value = what
        try {
            return block()
        } finally {
            // Left and opened again meanwhile: that is another visit's work.
            if (dir == folder) _busy.value = null
        }
    }

    /** One thing at a time, and a sentence if it fails. [after] always runs. */
    private fun working(what: String, after: () -> Unit = {}, block: suspend () -> Unit) {
        if (_busy.value != null) {
            after()
            return
        }
        _message.value = null
        job = viewModelScope.launch {
            try {
                busyWith(what, block)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("PrintJet", "$what failed", e)
                say(e.message?.takeIf { it.endsWith(".") } ?: "This picture can't be read.")
            } catch (e: OutOfMemoryError) {
                say("This photo is too big for this phone.")
            } finally {
                after()
            }
        }
    }

    override fun close() {
        val old = dir
        val work = job
        val pdf = made
        work?.cancel()
        job = null
        if (pdf != null) made = null
        saving = null
        kept = null
        target = null
        dir = File(root, UUID.randomUUID().toString())
        alive += dir.name
        history.value = emptyList()
        _busy.value = null
        _message.value = null
        _state.value = start()
        viewModelScope.launch {
            work?.join()
            withContext(Dispatchers.IO) {
                old.deleteRecursively()
                pdf?.delete()
                alive -= old.name
            }
        }
    }

    /** The photos stay: Android may bring the screen back. If it doesn't, [clearUp] deletes them. */
    override fun onCleared() {
        made?.delete()
        alive -= dir.name
    }

    companion object {
        private fun prefs(context: Context) = context.getSharedPreferences("printjet-idcard", Context.MODE_PRIVATE)

        /** The folders in use, by every window of PrintJet: not to be cleared up. */
        private val alive: MutableSet<String> = ConcurrentHashMap.newKeySet()

        /**
         * Deletes the photos and the PDF left by a run that was ended with the tool open, and
         * pictures that never reached their tool. Called when PrintJet starts, and by a new model.
         */
        suspend fun clearUp(context: Context) = withContext(Dispatchers.IO) {
            File(context.noBackupFilesDir, FOLDER).listFiles()?.filter { it.name !in alive }?.forEach { it.deleteRecursively() }
            val prefs = prefs(context)
            prefs.getString(MADE, null)?.takeIf { it.substringBefore(':') !in alive }?.let {
                File(it.substringAfter(':')).delete()
                prefs.edit().remove(MADE).apply()
            }
            // Not the new ones: a photo for another tool may be on its way.
            val old = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
            File(context.cacheDir, "pictures").listFiles()?.filter { it.lastModified() < old }?.forEach { it.delete() }
        }

        /** A folder for pictures that another tool hands to this one; [make] puts them there. Nothing stays if that fails. */
        suspend fun handOver(context: Context, make: (File) -> List<File>): List<File> {
            val folder = File(File(context.noBackupFilesDir, FOLDER), HANDED + UUID.randomUUID())
            alive += folder.name
            try {
                return withContext(Dispatchers.IO) {
                    check(folder.mkdirs()) { "no folder" }
                    make(folder)
                }
            } catch (e: Throwable) {
                withContext(NonCancellable + Dispatchers.IO) { folder.deleteRecursively() }
                alive -= folder.name
                throw e
            }
        }

        private const val HANDED = "handed-"
        private const val FOLDER = "idcard"
        private const val SAVED = "idcard"
        private const val STEPS = 20
        private const val READ_EDGE = 2000
        private const val BOTH = "both"
        private const val PAPER = "paper"
        private const val OWN_PAPER = "ownPaper"
        private const val ROUNDED = "rounded"
        private const val MADE = "made"
    }
}

private fun List<List<IdSide>>.replacing(at: SideAt, side: IdSide) =
    mapIndexed { p, sides -> if (p == at.page) sides.mapIndexed { i, s -> if (i == at.side) side else s } else sides }
