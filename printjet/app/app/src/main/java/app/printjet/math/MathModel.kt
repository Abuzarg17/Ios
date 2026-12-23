package app.printjet.math

import android.app.Application
import android.content.res.Resources
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Uri
import android.util.Log
import android.webkit.WebView
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.printjet.ToolModel
import app.printjet.ai.AiException
import app.printjet.ai.AiPictures
import app.printjet.ai.Attachment
import app.printjet.ai.Claude
import app.printjet.camera.inPixels
import app.printjet.files.DocNames
import app.printjet.files.Library
import app.printjet.scan.Corners
import app.printjet.scan.DocFilter
import app.printjet.scan.PageStore
import app.printjet.scan.ScanImaging
import app.printjet.scan.ScanPage
import app.printjet.scan.straightened
import app.printjet.ui.Shortcut
import app.printjet.word.HtmlPdf
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Solving a photographed exercise, with the AI: a photo, a frame around the exercise, the
 * solution. All of it is kept on disk until the tool is left, so Android can close PrintJet in
 * the background, for example while the camera is open.
 */
class MathModel(app: Application) : AndroidViewModel(app), ToolModel {

    /** The photo as it shows, and the frame on it, in this [picture]'s pixels. */
    internal data class Photo(val page: ScanPage, val picture: ImageBitmap, val frame: Corners)

    enum class Busy { OPENING, SOLVING, WRITING }

    private val store = PageStore(File(app.noBackupFilesDir, "math"))
    private val notes = File(store.dir, "math.json")

    /** What was in the frame, as it is sent. */
    private val cut = File(store.dir, "exercise.jpg")

    /** One after the other: a new photo waits until the last one is gone. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val disk = Dispatchers.IO.limitedParallelism(1)

    private val _photo = MutableStateFlow<Photo?>(null)
    internal val photo: StateFlow<Photo?> = _photo
    private val _solution = MutableStateFlow<Solution?>(null)
    internal val solution: StateFlow<Solution?> = _solution
    private val _busy = MutableStateFlow<Busy?>(null)
    val busy: StateFlow<Busy?> = _busy
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message

    /** What the photo came from: the solution is kept in the same folder. */
    var from: Uri? = null
        private set

    /** The solution's name as a document. */
    var name = ""
        private set

    /** The AI's answer as it came, for [notes]. */
    private var answer: String? = null
    private var job: Job? = null
    private var claude: Claude? = null

    init {
        if (store.pages.value.isNotEmpty()) work(Busy.OPENING, UNREADABLE) {
            // Without notes it was a private document; it may also have become one since.
            val old = withContext(disk) {
                runCatching { JSONObject(notes.readText()) }.getOrNull()?.takeIf { !isPrivate(it.optString("from")) } ?: null.also { clear() }
            } ?: return@work
            // Before the photo shows, which writes it all down again.
            from = old.optString("from").ifEmpty { null }?.let(Uri::parse)
            name = old.optString("name")
            answer = old.optString("answer").ifEmpty { null }
            _solution.value = answer?.let { Solution.of(JSONObject(it), old.optString("language")) }
            show(store.pages.value.last(), old.optJSONArray("frame")?.let(::corners))
        }
    }

    fun say(text: String?) {
        _message.value = text
    }

    override fun open(files: List<Uri>, shortcut: Shortcut?) = open(files, null as Corners?)

    private fun open(files: List<Uri>, seen: Corners?) {
        val uri = files.firstOrNull() ?: return
        stop()
        forget()
        work(Busy.OPENING, UNREADABLE) {
            val page = withContext(disk) {
                // With the notes: they would bring the last solution back beside the new photo.
                clear()
                val file = store.newFile()
                val input = getApplication<Application>().contentResolver.openInputStream(uri) ?: error("unreadable")
                input.use { i -> FileOutputStream(file).use { o -> i.copyTo(o) } }
                ScanImaging.addPicture(store, file, 0)
            }
            from = uri
            show(page, null, seen)
        }
    }

    /**
     * A photo from the camera or the gallery, which is PrintJet's own copy; [seen] is the frame
     * around the exercise in the camera, from 0 to 1 of the photo.
     */
    fun take(file: File, seen: Corners? = null) {
        open(listOf(Uri.fromFile(file)), seen)
        // After the copy was made: the disk does one thing after the other.
        viewModelScope.launch { job?.join(); withContext(disk) { file.delete() } }
    }

    private suspend fun show(page: ScanPage, frame: Corners?, seen: Corners? = null) {
        val b = withContext(Dispatchers.IO) { ScanImaging.render(page, SHOWN, DocFilter.Mode.ORIGINAL) } ?: error("unreadable")
        _photo.value = Photo(page, b.asImageBitmap(), frame ?: seen?.inPixels(b.width.toFloat(), b.height.toFloat()) ?: firstFrame(b.width.toFloat(), b.height.toFloat()))
        keep()
    }

    fun move(frame: Corners) {
        _photo.value = _photo.value?.copy(frame = frame)
    }

    /** A quarter turn to the right, with a new frame. */
    fun turn() {
        val p = _photo.value ?: return
        if (_busy.value != null) return
        work(Busy.OPENING, UNREADABLE) {
            withContext(disk) { store.rotate(p.page.id, 90) }
            show(store.pages.value.last(), null)
        }
    }

    /** Sends what is in the frame, and only that. */
    fun solve() {
        val p = _photo.value ?: return
        if (_busy.value != null) return
        if (getApplication<Application>().getSystemService(ConnectivityManager::class.java)?.activeNetwork == null) {
            _message.value = "There is no internet connection. Connect the phone and try again."
            return
        }
        keep()
        val asked = Claude.create()
        claude = asked
        // The phone's own: Android gives PrintJet, which is in English, the English one of several.
        val locale = Resources.getSystem().configuration.locales[0] ?: Locale.getDefault()
        work(Busy.SOLVING, "Something went wrong. Try again.") {
            // Cancelled meanwhile, it ends here and nothing is sent.
            withContext(disk) { cutOut(p) }
            val json = withContext(Dispatchers.IO) {
                try {
                    asked.extract(Solution.prompt(locale), listOf(Attachment(cut, "image/jpeg")), Solution.schema)
                } catch (e: AiException) {
                    // Its own message is about pages.
                    throw if (e.tooLong) AiException("This is too much for the AI at once. Fit the frame around fewer exercises.") else e
                }
            } ?: return@work
            val solved = Solution.of(json, locale.toLanguageTag())
            if (solved == null) {
                _message.value = "No exercise could be read there. Fit the frame around it and try again, or take a sharper photo."
                return@work
            }
            answer = json.toString()
            name = DocNames.next(getApplication())
            _solution.value = solved
            keep()
        }
    }

    /** What is in the frame, seen straight from above, at the size the AI looks at. */
    private fun cutOut(p: Photo) {
        fun at(edge: Int) {
            val full = ScanImaging.render(p.page, edge, DocFilter.Mode.ORIGINAL) ?: throw AiException(UNREADABLE)
            try {
                val frame = p.frame.scaled(full.width / p.picture.width.toFloat())
                val (w, h) = AiPictures.size(frame.width.toInt().coerceAtLeast(1), frame.height.toInt().coerceAtLeast(1))
                val b = full.straightened(frame, w, h)
                FileOutputStream(cut).use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                b.recycle()
            } finally {
                full.recycle()
            }
        }
        try {
            at(SENT)
        } catch (e: OutOfMemoryError) {
            at(SHOWN)
        }
    }

    /** Ends solving, back to the photo. */
    fun cancel() {
        if (_busy.value == Busy.SOLVING) stop()
    }

    private fun stop() {
        job?.cancel()
        _busy.value = null
        // Closing a connection can block, and Android forbids network work on the main thread.
        claude?.let { c -> CoroutineScope(Dispatchers.IO).launch { c.stop() } }
        claude = null
    }

    /** Back from the solution to the photo and its frame. */
    fun discard() {
        _solution.value = null
        answer = null
        keep()
    }

    private fun forget() {
        _photo.value = null
        _solution.value = null
        _message.value = null
        answer = null
        from = null
    }

    override fun close() {
        stop()
        forget()
        // Not in the model's scope: Android may be ending it.
        CoroutineScope(disk).launch { clear() }
    }

    private fun clear() {
        store.clear()
        notes.delete()
        cut.delete()
    }

    private fun isPrivate(from: String) = from.isNotEmpty() && Library.of(getApplication()).isPrivate(listOf(Uri.parse(from)))

    /** The page for the screen; null on a phone whose WebView can't show formulas. */
    internal suspend fun page(solution: Solution, colours: SolutionPage.Colours): String? = if (!mathMl()) null else withContext(Dispatchers.IO) {
        SolutionPage.screen(SolutionPage.body(solution, figure(solution), true), SolutionPage.style(getApplication()), colours)
    }

    /** The picture of an exercise that needs it, small enough for a page. */
    internal fun figure(solution: Solution): ByteArray? {
        if (!solution.figure) return null
        val b = ScanImaging.decodeSampled(cut, FIGURE) ?: return null
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 85, it); b.recycle() }.toByteArray()
    }

    /** The solution as an A4 PDF in the shared folder. */
    suspend fun pdf(): List<File> {
        val s = checkNotNull(_solution.value) { "There is no solution yet." }
        _busy.value = Busy.WRITING
        try {
            val app = getApplication<Application>()
            val (body, style, file) = withContext(Dispatchers.IO) {
                Triple(SolutionPage.body(s, figure(s), mathMl()), SolutionPage.style(app), File(ScanImaging.sharedDir(app), "$name.pdf"))
            }
            // The paper of a country that has A4.
            HtmlPdf.write(app, body, file, HtmlPdf.paper(Locale.UK), style)
            return listOf(file)
        } finally {
            if (_busy.value == Busy.WRITING) _busy.value = null
        }
    }

    /** [block] on the main thread with a busy sign; what goes wrong is told, in the end with [otherwise]. */
    private fun work(what: Busy, otherwise: String, block: suspend () -> Unit) {
        _busy.value = what
        _message.value = null
        job = viewModelScope.launch {
            val problem = try {
                block()
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: AiException) {
                e.message
            } catch (e: Exception) {
                Log.w("PrintJet", "math", e)
                otherwise
            } catch (e: OutOfMemoryError) {
                "This picture is too big for this phone."
            }
            if (problem != null) _message.value = problem
            _busy.value = null
        }
    }

    /**
     * Writes down where things stand, but nothing of a private document: whoever opens Math next
     * would see it without the PIN. Without notes the folder is emptied at the next start.
     */
    fun keep() {
        val p = _photo.value ?: return
        val text = JSONObject()
            .put("frame", JSONArray(p.frame.all.flatMap { listOf(it.x.toDouble(), it.y.toDouble()) }))
            .put("from", from?.toString().orEmpty()).put("name", name)
            .put("answer", answer.orEmpty()).put("language", _solution.value?.language.orEmpty()).toString()
        val source = from?.toString().orEmpty()
        viewModelScope.launch(disk) {
            if (isPrivate(source)) {
                notes.delete()
                return@launch
            }
            runCatching {
                val new = File(store.dir, "math.json.tmp")
                new.writeText(text)
                check(new.renameTo(notes))
            }.onFailure { Log.w("PrintJet", "math not written down", it) }
        }
    }

    private fun corners(a: JSONArray): Corners? =
        runCatching { Corners.of((0 until 4).map { Offset(a.getDouble(it * 2).toFloat(), a.getDouble(it * 2 + 1).toFloat()) }) }.getOrNull()

    override fun onCleared() = stop()

    companion object {
        private const val UNREADABLE = "This picture can't be read. Choose another one."

        /** Longest edges: of the photo on the screen, of the photo what is sent is cut from, of a figure on the page. */
        private const val SHOWN = 2000
        private const val SENT = 4000
        private const val FIGURE = 1400

        /** Free at each side of the first frame: 40 dp on a usual phone. */
        private const val FREE = 0.1f

        /** Twice as wide as high, in the middle, as large as fits with some space around it. */
        internal fun firstFrame(width: Float, height: Float): Corners {
            val w = minOf(width * (1 - 2 * FREE), height * (1 - 2 * FREE) * 2)
            val corner = Offset((width - w) / 2, (height - w / 2) / 2)
            return Corners.of(Corners.all(w, w / 2).all.map { it + corner })
        }

        /** MathML came to Chromium with version 109. */
        private fun mathMl(): Boolean = knowsMathMl(runCatching { WebView.getCurrentWebViewPackage()?.versionName }.getOrNull())

        internal fun knowsMathMl(version: String?): Boolean = (version?.substringBefore('.')?.toIntOrNull() ?: 0) >= 109
    }
}
