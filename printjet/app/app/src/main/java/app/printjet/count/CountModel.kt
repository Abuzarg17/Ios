package app.printjet.count

import android.app.Application
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Uri
import android.util.Log
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.printjet.ToolModel
import app.printjet.ai.AiException
import app.printjet.files.Library
import app.printjet.scan.PictureQuality
import app.printjet.scan.ScanImaging
import app.printjet.ui.Shortcut
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where the user is. PHOTO: the example is to be tapped, or counting a named kind can start. */
enum class CountStep { START, PHOTO, FRAME, RESULT, PAGE }

/** What a tap on the result does. */
enum class Editing { NONE, ADD, REMOVE }

/** What is asked before something is lost. */
enum class CountQuestion { CLOSE, BACK, NEW_PHOTO, DELETE, ANOTHER }

data class CountState(
    val kind: CountKind = CountKind.OTHER,
    val step: CountStep = CountStep.START,
    val photo: Photo? = null,
    /** Where the photo was picked, for keeping the result beside it. */
    val from: Uri? = null,
    /** The tool was opened with this photo: Back leaves it. */
    val given: Boolean = false,
    /** The example, for OTHER. */
    val frame: Rect? = null,
    /** One for each object; the number shown is always how many there are. */
    val marks: List<Rect> = emptyList(),
    /** The marks before each change, for Undo. */
    val before: List<List<Rect>> = emptyList(),
    val editing: Editing = Editing.NONE,
    val page: CountPage = CountPage(),
    /** The page as it is was saved, in My files or on the phone. */
    val kept: Boolean = false
)

/** Counting things of one kind in a photo, with the AI. Android may close PrintJet meanwhile: the count goes on where it was. */
class CountModel(app: Application) : AndroidViewModel(app), ToolModel {

    private val store = CountStore(File(app.noBackupFilesDir, "count"))

    /** For what is made on the way: copies, and pictures for the AI and the page. */
    private val temporary = File(app.cacheDir, "count")
    internal val counter = Counter(temporary)

    /** One after the other: emptying the folder doesn't take the next photo with it. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val disk = Dispatchers.IO.limitedParallelism(1)

    private val _state = MutableStateFlow(CountState())
    val state: StateFlow<CountState> = _state

    /** What the tool is busy with, as the user reads it. */
    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = _busy
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message
    private val _question = MutableStateFlow<CountQuestion?>(null)
    val question: StateFlow<CountQuestion?> = _question

    /** The AI found nothing. */
    private val _nothing = MutableStateFlow(false)
    val nothing: StateFlow<Boolean> = _nothing

    private var job: Job? = null
    private var worker: Any? = null

    /** A picture that was opened while a count wasn't saved: the user is asked about it. */
    private var waiting: Uri? = null

    /** What was there when Android closed PrintJet is there again. */
    private val restored = viewModelScope.launch {
        val old = withContext(disk) {
            // Android may have closed PrintJet while the AI counted.
            temporary.deleteRecursively()
            store.load(::isPrivate)
        }
        _state.update { if (old.photo != null || it.kind == CountKind.OTHER) old else it }
    }

    init {
        viewModelScope.launch {
            restored.join()
            // A frame being dragged changes many times a second.
            _state.collectLatest {
                delay(200)
                withContext(disk) {
                    // Of a private picture nothing may be left for whoever opens Count next.
                    val s = if (it.from?.let(::isPrivate) == true) CountState(it.kind) else it
                    runCatching { store.save(s) }.onFailure { e -> Log.w("PrintJet", "count not written down", e) }
                }
            }
        }
    }

    private fun isPrivate(from: Uri) = Library.of(getApplication()).isPrivate(listOf(from))

    fun say(text: String?) {
        _message.value = text
    }

    fun ask(question: CountQuestion?) {
        _question.value = question
    }

    fun nothingSeen() {
        _nothing.value = false
    }

    /** One thing at a time: what was going on before is stopped. */
    private fun work(what: String, block: suspend () -> Unit) {
        stopWork()
        _message.value = null
        val me = Any()
        worker = me
        _busy.value = what
        job = viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: AiException) {
                say(e.message)
            } catch (e: Exception) {
                Log.w("PrintJet", "counting failed", e)
                // Our own reasons are sentences.
                say(e.message?.takeIf { it.endsWith(".") } ?: "That didn't work. Try again.")
            } catch (e: OutOfMemoryError) {
                say("This photo is too big for this phone.")
            } finally {
                if (worker === me) _busy.value = null
            }
        }
    }

    private fun stopWork() {
        job?.cancel()
        job = null
        worker = null
        _busy.value = null
        val asked = counter.running()
        // Closing a connection can block, and Android forbids network work on the main thread.
        if (asked.isNotEmpty()) viewModelScope.launch(Dispatchers.IO) { asked.forEach { it.stop() } }
    }

    fun cancel() = stopWork()

    private fun online(): Boolean {
        val there = getApplication<Application>().getSystemService(ConnectivityManager::class.java)?.activeNetwork != null
        if (!there) say("There is no internet connection. Check it and try again; the photo stays here.")
        return there
    }

    /** A photo from elsewhere in PrintJet: it isn't sent anywhere before the user taps something. */
    override fun open(files: List<Uri>, shortcut: Shortcut?) {
        val uri = files.firstOrNull() ?: return
        work("Opening") {
            restored.join()
            if (_state.value.unsaved) {
                waiting = uri
                ask(CountQuestion.ANOTHER)
            } else load(given = true, from = uri) { copyOf(uri) }
        }
    }

    /** The picture that waited takes the place of the count that isn't saved. */
    fun openWaiting() {
        val uri = waiting ?: return
        waiting = null
        work("Opening") { load(given = true, from = uri) { copyOf(uri) } }
    }

    /** A photo picked here. With a named kind, counting starts at once. */
    fun choose(uri: Uri) = work("Opening") { load(given = false, from = uri) { copyOf(uri) } }

    /** The camera's photo, a file of PrintJet's own. */
    fun taken(photo: File) = work("Opening") { load(given = false, from = null) { photo } }

    private fun copyOf(uri: Uri): File {
        temporary.mkdirs()
        val f = File.createTempFile("photo", ".jpg", temporary)
        try {
            val input = getApplication<Application>().contentResolver.openInputStream(uri) ?: error("unreadable")
            input.use { i -> FileOutputStream(f).use { o -> i.copyTo(o) } }
        } catch (e: Exception) {
            f.delete()
            throw IllegalStateException(if (temporary.usableSpace < FULL) "The photo couldn't be kept. The phone may be full." else "This picture can't be read.", e)
        }
        return f
    }

    private suspend fun load(given: Boolean, from: Uri?, source: () -> File) {
        restored.join()
        var made: Photo? = null
        val photo = try {
            withContext(disk) { store.take(source()).also { made = it } }
        } catch (e: CancellationException) {
            // Nobody waits for it any more.
            made?.file?.delete()
            throw e
        }
        val old = _state.value
        _question.value = null
        waiting = null
        _state.value = CountState(old.kind, CountStep.PHOTO, photo, from, given)
        withContext(disk) { old.photo?.file?.delete() }
        if (!given && old.kind != CountKind.OTHER && online()) countNow(null)
    }

    fun setKind(kind: CountKind) = _state.update { it.copy(kind = kind) }

    /** The example was tapped: the AI finds its borders. */
    fun tap(at: Offset) {
        val s = _state.value
        val photo = s.photo ?: return
        if (_busy.value != null || s.step != CountStep.PHOTO || s.kind != CountKind.OTHER || !online()) return
        work("Finding its borders") {
            val box = counter.borders(photo, at)
            if (box == null) say("Nothing was found there. Tap the middle of one thing.")
            else _state.update { it.copy(step = CountStep.FRAME, frame = box) }
        }
    }

    fun setFrame(frame: Rect) = _state.update { it.copy(frame = frame) }

    /** Counts what is like the example, or of the named kind; [words] narrow it down. */
    fun count(words: String? = null) {
        if (_busy.value == null && online()) work("Counting") { countNow(words?.trim()) }
    }

    private suspend fun countNow(words: String?) {
        _busy.value = "Counting"
        val s = _state.value
        val photo = s.photo ?: return
        val me = worker
        val found = counter.count(photo, s.kind, s.frame, words) { done, of -> if (worker === me) _busy.value = "Counting, part ${minOf(done + 1, of)} of $of" }
        if (found.isEmpty()) _nothing.value = true
        // The marks there were stay. At first there are none, but they can be set by hand.
        if (found.isNotEmpty() || s.step != CountStep.RESULT) _state.update {
            it.copy(
                step = CountStep.RESULT, marks = found, editing = Editing.NONE, kept = false,
                before = if (s.step == CountStep.RESULT) it.earlier() else emptyList()
            )
        }
    }

    /** The same button again: back to only looking. */
    fun edit(how: Editing) = _state.update { it.copy(editing = if (it.editing == how) Editing.NONE else how) }

    private fun CountState.earlier() = (before + listOf(marks)).takeLast(STEPS)

    private fun change(marks: (CountState) -> List<Rect>) = _state.update { it.copy(marks = marks(it), before = it.earlier(), kept = false) }

    /** A mark around [at], a little smaller than the others are on average. */
    fun add(at: Offset) = change { s ->
        val size = when {
            s.marks.isNotEmpty() -> s.marks.map { it.width }.average().toFloat() * 0.8f to s.marks.map { it.height }.average().toFloat()
            s.frame != null -> s.frame.width to s.frame.height
            else -> (maxOf(s.photo?.width ?: 0, s.photo?.height ?: 0) / 20f).let { it to it }
        }
        s.marks + Rect(at - Offset(size.first / 2, size.second / 2), androidx.compose.ui.geometry.Size(size.first, size.second))
    }

    /** The first mark at [at] goes. */
    fun removeAt(at: Offset) {
        val i = _state.value.marks.indexOfFirst { it.contains(at) }
        if (i >= 0) remove(setOf(i))
    }

    /** Several at once are one step for Undo. */
    fun remove(places: Set<Int>) = change { s -> s.marks.filterIndexed { i, _ -> i !in places } }

    fun undo() = _state.update { s -> if (s.before.isEmpty()) s else s.copy(marks = s.before.last(), before = s.before.dropLast(1), kept = false) }

    /** To another step; what was said about this one goes. */
    private fun go(to: (CountState) -> CountState) {
        _message.value = null
        _state.update(to)
    }

    fun toPage() = go { it.copy(step = CountStep.PAGE, editing = Editing.NONE) }

    fun setPage(page: CountPage) = _state.update { it.copy(page = page, kept = false) }

    override val losesWork: Boolean get() = _state.value.unsaved
    private val CountState.unsaved get() = (step == CountStep.RESULT || step == CountStep.PAGE) && !kept && (marks.isNotEmpty() || before.any { it.isNotEmpty() })

    /** The phone's Back: true if it went a step back or asks first; false leaves the tool. */
    fun back(): Boolean {
        val s = _state.value
        when {
            _busy.value != null -> cancel()
            s.step == CountStep.PAGE -> go { it.copy(step = CountStep.RESULT) }
            s.step == CountStep.RESULT -> if (s.unsaved) ask(CountQuestion.BACK) else leaveResult()
            s.step == CountStep.FRAME -> go { it.copy(step = CountStep.PHOTO, frame = null) }
            s.step == CountStep.PHOTO && !s.given -> ask(CountQuestion.NEW_PHOTO)
            else -> return false
        }
        return true
    }

    /** The arrow at the top: from the page to the marks, otherwise out of the tool. True if it may close now. */
    fun arrow(): Boolean {
        val s = _state.value
        when {
            s.step == CountStep.PAGE -> go { it.copy(step = CountStep.RESULT) }
            s.unsaved -> ask(CountQuestion.CLOSE)
            else -> return true
        }
        return false
    }

    /** From the marks back to the example's frame, or to the photo of a named kind. */
    fun leaveResult() = go {
        it.copy(step = if (it.frame != null) CountStep.FRAME else CountStep.PHOTO, marks = emptyList(), before = emptyList(), editing = Editing.NONE)
    }

    /** Without the photo and its count; the kind stays for the next photo. */
    fun startAgain() {
        stopWork()
        restored.cancel()
        waiting = null
        _question.value = null
        _nothing.value = false
        _message.value = null
        _state.update { CountState(it.kind) }
        viewModelScope.launch(disk) { store.clear() }
    }

    /** The tool starts with Other each time: with a named kind the next photo would go to the AI at once. */
    override fun close() {
        startAgain()
        _state.value = CountState()
    }

    /** What the last PDF shows. */
    private var made: Pair<List<Rect>, CountPage>? = null

    /** The page as a PDF named [name]. */
    suspend fun pdf(name: String): File {
        val s = _state.value
        val photo = checkNotNull(s.photo) { "There is no photo." }
        return withContext(Dispatchers.IO) { writePdf(s, photo, name) }.also { made = s.marks to s.page }
    }

    /** That PDF is safely in My files or on the phone; sharing and printing keep nothing. */
    fun saved() = _state.update { if (made == it.marks to it.page) it.copy(kept = true) else it }

    private fun writePdf(s: CountState, photo: Photo, name: String): File {
        val app = getApplication<Application>()
        val picture = checkNotNull(ScanImaging.decodeSampled(photo.file, CountPage.EDGE)) { "The photo can't be read." }
        try {
            return File(ScanImaging.sharedDir(app), name).also { s.page.writePdf(picture, photo, s.marks, it, PictureQuality.chosen(app).jpeg, temporary.apply { mkdirs() }) }
        } finally {
            picture.recycle()
        }
    }

    private companion object {
        /** So many steps can be undone: all of them are written down after each change. */
        const val STEPS = 100

        /** With less room than this a copy most likely failed because the phone is full. */
        const val FULL = 10_000_000L
    }
}

/** The page's picture for the screen. */
fun CountPage.preview(photo: Photo, marks: List<Rect>): Bitmap? {
    val picture = ScanImaging.decodeSampled(photo.file, CountPage.PREVIEW_EDGE) ?: return null
    try {
        return draw(picture, photo, marks, CountPage.PREVIEW_EDGE)
    } finally {
        picture.recycle()
    }
}
