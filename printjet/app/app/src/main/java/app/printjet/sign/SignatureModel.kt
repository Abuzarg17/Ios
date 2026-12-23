package app.printjet.sign

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Rect
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.printjet.ai.AiException
import app.printjet.files.clearFolder
import app.printjet.pages.turned
import app.printjet.pdftools.Face
import app.printjet.pdftools.LockedPdf
import app.printjet.pdftools.LockedPdfException
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.PdfTools
import app.printjet.pdftools.Signature
import app.printjet.pdftools.fit
import app.printjet.scan.Corners
import app.printjet.scan.ScanImaging
import app.printjet.scan.straightened
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What was drawn on a pad, in the coordinates of its [size]: that of the [paper] it is drawn on.
 * Without one it is the pad's own when the first line is drawn, so turning or unfolding the phone
 * afterwards only shows the drawing larger or smaller.
 */
class Pad(paper: Size? = null) {
    var size by mutableStateOf(paper ?: Size.Zero)
        private set
    private val free = paper == null

    fun fit(pad: Size) {
        if (free && lines.isEmpty() && undone.isEmpty()) size = pad
    }

    val lines = mutableStateListOf<InkLine>()
    val undone = mutableStateListOf<InkLine>()

    fun add(line: InkLine) {
        lines += line
        undone.clear()
    }

    fun undo() {
        if (lines.isNotEmpty()) undone += lines.removeAt(lines.lastIndex)
    }

    fun redo() {
        if (undone.isNotEmpty()) lines += undone.removeAt(undone.lastIndex)
    }

    fun clear() {
        lines.clear()
        undone.clear()
    }
}

/** What the page that makes a signature shows. */
sealed interface Making {
    class Draw : Making { val pad = Pad() }

    data object Type : Making

    /** A [photo], or a page of a document, with the frame around what is cut out. */
    class Crop(val photo: Bitmap, corners: Corners, val document: Document? = null, val page: Int = 0, steps: List<Corners?> = emptyList()) : Making {
        /** Moves along with the finger; [step] follows when that is lifted. */
        var corners by mutableStateOf(corners)

        /** The frames before this one, for Undo; null stands for a quarter turn. */
        var steps by mutableStateOf(steps)
            private set
        private var last = corners

        /** The frame around the whole picture. */
        val whole = Corners.all(photo.width.toFloat(), photo.height.toFloat())

        /** A signature was found on it: leaving loses that. */
        var found by mutableStateOf(false)

        fun step() {
            if (corners == last) return
            steps = steps + last
            last = corners
        }

        fun put(frame: Corners) {
            corners = frame
            step()
        }

        /** The frame before; a turn is taken back by the model. */
        fun undo() {
            last = steps.lastOrNull() ?: return
            steps = steps.dropLast(1)
            corners = last
        }
    }

    /** Several signatures found in [from]: one is chosen. */
    class Found(val from: Crop, val cuts: List<Cut>) : Making

    /** Touching up what was cut out: [paper] is that part of the photo. [before] is where Back goes. */
    class Touch(val paper: Bitmap, val before: Making) : Making {
        val pad = Pad(Size(paper.width.toFloat(), paper.height.toFloat()))
        var strength by mutableFloatStateOf(STRENGTH)
        val changed get() = pad.lines.isNotEmpty() || strength != STRENGTH

        fun reset() {
            pad.clear()
            strength = STRENGTH
        }
    }

    /** PrintJet's own copy of a PDF, without its password. */
    class Document(val file: File, val pages: Int)

    /** One of the signatures found: where, and its ink, small, for the list. */
    class Cut(val box: Rect, val ink: Bitmap)

    companion object { const val STRENGTH = 0.6f }
}

/**
 * The saved signatures, the one in use, and making new ones: drawn, typed, or cut out of a photo
 * or a document, where they are found by themselves. One for the Sign tool and Settings.
 */
class SignatureModel(app: Application) : AndroidViewModel(app) {

    private val store = SignatureStore(app)
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val dir = File(app.cacheDir, WORK)

    /** Null until they are read. */
    var saved by mutableStateOf<List<Signature>?>(null)
        private set
    var chosen by mutableStateOf<Signature?>(null)

    /** Tapped in the list or just made, for a tool that waits for one. Unlike [chosen] it never becomes another one by itself. */
    var picked by mutableStateOf<Signature?>(null)

    /** Deleted since the list was opened, the last one last: Undo brings them back. */
    var deleted by mutableStateOf<List<Signature>>(emptyList())
        private set

    var making by mutableStateOf<Making?>(null)
        private set

    /** What is going on; [cancel] ends it. */
    var busy by mutableStateOf<String?>(null)
        private set
    var message by mutableStateOf<String?>(null)
    var locked by mutableStateOf<LockedPdf?>(null)
        private set

    /** Signatures in photos from the camera are looked for at once; otherwise the user puts the frame around. */
    var auto by mutableStateOf(prefs.getBoolean(AUTO, true))
        private set

    /** The list of signatures is open over a tool; one step back from making a new one leads there. */
    var listed by mutableStateOf(false)

    /** Colour, pen and font: a new signature begins with those of the last one. */
    val habits = Habits(prefs)

    private var job: Job? = null

    init {
        run("The signatures can't be read.") { load() }
    }

    fun findAtOnce(on: Boolean) {
        auto = on
        prefs.edit().putBoolean(AUTO, on).apply()
    }

    private suspend fun load() {
        val list = withContext(Dispatchers.IO) { store.list() }
        saved = list
        if (chosen == null || chosen !in list) chosen = list.firstOrNull()
    }

    /** Runs [act]; [problem] is what the user is told if it fails without a sentence of its own. */
    private fun run(problem: String, act: suspend () -> Unit) = viewModelScope.launch(Dispatchers.Main.immediate) {
        try {
            act()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Our own reasons are sentences; of others only the kind is noted: a signature is private.
            Log.w("PrintJet", "$problem ${e.javaClass.simpleName}")
            message = e.message?.takeIf { (e is IllegalStateException || e is AiException) && it.endsWith(".") } ?: problem
        } catch (e: OutOfMemoryError) {
            message = "This picture is too big for this phone. Choose a smaller one."
        }
    }

    /** The same for work that shows as [what] and that the user can cancel; one at a time. */
    private fun work(what: String, problem: String, act: suspend () -> Unit) {
        if (busy != null) return
        message = null
        busy = what
        val me = run(problem, act)
        job = me
        // What was cancelled may end after the next work has begun.
        me.invokeOnCompletion { if (job === me) busy = null }
    }

    fun cancel() {
        job?.cancel()
        job = null
        busy = null
    }

    // The list

    /** The list is opened or closed: what was deleted before can't be brought back there any more. */
    fun listOpened() {
        deleted = emptyList()
        message = null
    }

    fun delete(s: Signature) {
        run("The signature couldn't be deleted.") {
            withContext(Dispatchers.IO) { store.delete(s) }
            deleted = deleted + s
            load()
        }
    }

    fun undoDelete() {
        val s = deleted.lastOrNull() ?: return
        deleted = deleted - s
        run("The signature couldn't be brought back.") {
            withContext(Dispatchers.IO) { store.back(s) }
            load()
        }
    }

    /** Saves the new signature and uses it: what [ink] makes, black on nothing, shown in [color]. */
    fun save(color: Int, ink: () -> Bitmap?) {
        work("Saving", "The signature couldn't be saved. The phone may be full.") {
            chosen = withContext(Dispatchers.IO) { store.save(ink() ?: error("There is no ink to save. Draw the signature, or bring out faint ink."), color) }
            // The list first, so it is right when it shows again.
            load()
            picked = chosen
            habits.keep()
            listed = false
            leave()
        }
    }

    // Making one

    fun draw() {
        if (free()) making = Making.Draw()
    }

    fun type() {
        if (free()) making = Making.Type
    }

    /** Nothing is being opened or made that a new one would take the place of. */
    private fun free() = busy == null && making == null

    /** A picture taken or picked, to be deleted here; with [search], what is on it is looked for at once. */
    fun picture(file: File, search: Boolean) {
        if (free()) return work("Opening the picture", UNREADABLE) { open(file, search) }
        // It took so long to arrive that something else was begun.
        file.delete()
        message = "The picture wasn't used: another signature was being made."
    }

    private suspend fun open(file: File, search: Boolean) {
        val photo = try {
            withContext(Dispatchers.IO) {
                SignatureStore.cleanUp(getApplication())
                SignatureSearch.problem(file)?.let { error(it) }
                ScanImaging.decodeUpright(file, EDGE) ?: error(UNREADABLE)
            }
        } finally {
            file.delete()
        }
        val crop = Making.Crop(photo, middle(photo))
        making = crop
        if (search) {
            busy = SEARCHING
            show(crop, SignatureSearch.onPhone(photo))
        }
    }

    /** A picture or a PDF, from My files or anywhere on the phone. */
    fun document(uri: Uri) = work("Opening the document", "This document can't be opened. It may be damaged.") {
        val name = withContext(Dispatchers.IO) { nameOf(uri) }
        val copy = withContext(Dispatchers.IO) {
            SignatureStore.cleanUp(getApplication())
            dir.mkdirs()
            File.createTempFile("document", null, dir).also { f ->
                val input = getApplication<Application>().contentResolver.openInputStream(uri) ?: error("This document can't be opened.")
                input.use { i -> FileOutputStream(f).use { o -> i.copyTo(o) } }
            }
        }
        if (isPdf(copy)) unlock(LockedPdf(name, copy, from = uri), "") else open(copy, search = false)
    }

    fun unlock(password: String) {
        val l = locked ?: return
        work("Opening the document", "This document can't be opened. It may be damaged.") { unlock(l, password) }
    }

    fun skipLocked() {
        locked?.file?.delete()
        locked = null
    }

    private suspend fun unlock(from: LockedPdf, password: String) {
        val open = File(dir, from.file.name + ".pdf")
        try {
            val pages = withContext(Dispatchers.IO) {
                PdfTools.init(getApplication())
                // Nothing of the document is changed, so its owner's rules for changes don't matter.
                PdfTools.unlock(from.file, open, password, reading = true)
            }
            from.file.delete()
            locked = null
            page(Making.Document(open, pages), 0)
        } catch (e: LockedPdfException) {
            open.delete()
            locked = from.copy(wrong = e.wrong)
        } catch (e: Exception) {
            open.delete()
            from.file.delete()
            locked = null
            throw e
        }
    }

    fun turnTo(page: Int) {
        val d = (making as? Making.Crop)?.document ?: return
        work("Opening the page", "This page can't be drawn.") { page(d, page) }
    }

    private suspend fun page(document: Making.Document, page: Int) {
        val picture = withContext(Dispatchers.IO) { PdfPictures.use(document.file) { it.fit(page, EDGE) } }
        making = Making.Crop(picture, middle(picture), document, page)
    }

    /** A quarter turn to the right: pages photographed from above often lie on their side. */
    fun turn() {
        val c = making as? Making.Crop ?: return
        turn(c, 90, c.steps + null)
    }

    /** Takes back the last change to the frame, or the last turn. */
    fun undoCrop() {
        val c = making as? Making.Crop ?: return
        if (busy != null || c.steps.isEmpty()) return
        if (c.steps.last() == null) turn(c, 270, c.steps.dropLast(1)) else c.undo()
    }

    private fun turn(c: Making.Crop, by: Int, steps: List<Corners?>) = work("Turning", "The picture can't be turned.") {
        val turned = withContext(Dispatchers.Default) { Bitmap.createBitmap(c.photo, 0, 0, c.photo.width, c.photo.height, Matrix().also { it.postRotate(by.toFloat()) }, true) }
        making = Making.Crop(turned, c.corners.turned(by, c.photo.width.toFloat(), c.photo.height.toFloat()), c.document, c.page, steps).also { it.found = c.found }
    }

    /** Looks for signatures on the picture in the frame, on the phone or [withAi]. */
    fun search(withAi: Boolean = false) {
        val c = (making as? Making.Crop) ?: (making as? Making.Found)?.from ?: return
        work(if (withAi) "Asking the AI" else SEARCHING, "The search didn't work. Put the frame around the signature yourself.") {
            show(c, if (withAi) SignatureSearch.withAi(c.photo, File(dir, "ai")) else SignatureSearch.onPhone(c.photo))
        }
    }

    /** None: the frame stays, with a message. One: straight to touching it up. Several: the list. */
    private suspend fun show(crop: Making.Crop, boxes: List<Rect>) {
        val cuts = withContext(Dispatchers.Default) {
            boxes.mapNotNull { b -> Ink.fromPhoto(cut(crop.photo, corners(b), PREVIEW), Making.STRENGTH)?.let { Making.Cut(b, it) } }
        }
        if (cuts.isNotEmpty()) crop.found = true
        when (cuts.size) {
            0 -> {
                making = crop
                message = "No signature found. Put the frame around it yourself."
            }
            1 -> {
                // Back from there shows the frame around what was found, to correct it.
                crop.put(corners(cuts[0].box))
                touch(crop, crop)
            }
            else -> making = Making.Found(crop, cuts)
        }
    }

    fun pick(cut: Making.Cut) {
        val found = making as? Making.Found ?: return
        work("Cutting it out", "The signature can't be cut out.") {
            found.from.put(corners(cut.box))
            touch(found.from, found)
        }
    }

    /** None of those found is right. */
    fun byHand() {
        (making as? Making.Found)?.let { making = it.from }
    }

    /** What is in the frame. */
    fun cutOut() {
        val c = making as? Making.Crop ?: return
        work("Cutting it out", "The signature can't be cut out.") { touch(c, c) }
    }

    private suspend fun touch(crop: Making.Crop, before: Making) {
        making = Making.Touch(withContext(Dispatchers.Default) { cut(crop.photo, crop.corners, CUT) }, before)
    }

    /** One step back; the first one leaves. */
    fun back() {
        val now = making
        if (now is Making.Touch) {
            cancel()
            message = null
            making = now.before
        } else {
            val list = listed
            close()
            listed = list
        }
    }

    /** Stops what is going on; what isn't saved is gone. */
    fun close() {
        cancel()
        message = null
        listed = false
        leave()
    }

    /** Back to where the signature was asked for. */
    private fun leave() {
        making = null
        locked = null
        val left = dir.listFiles().orEmpty()
        viewModelScope.launch(Dispatchers.IO) { left.forEach(::clearFolder) }
    }

    private fun nameOf(uri: Uri): String = runCatching {
        getApplication<Application>().contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Document"

    private fun isPdf(file: File): Boolean = file.inputStream().use { i ->
        val head = ByteArray(1024)
        val n = max(0, i.read(head))
        String(head, 0, n, Charsets.ISO_8859_1).contains("%PDF-")
    }

    /** What the last signature was made with. */
    class Habits(private val prefs: SharedPreferences) {
        var color by mutableIntStateOf(prefs.getInt("last colour", INK))
        var pen by mutableFloatStateOf(prefs.getFloat("last pen", 1f))
        var thickness by mutableFloatStateOf(prefs.getFloat("last thickness", 20f))
        var face by mutableStateOf(Face.entries.firstOrNull { it.handwriting && it.name == prefs.getString("last font", null) } ?: Face.GREAT_VIBES)
        var bold by mutableFloatStateOf(prefs.getFloat("last bold", 0f))

        fun keep() = prefs.edit().putInt("last colour", color).putFloat("last pen", pen).putFloat("last thickness", thickness).putString("last font", face.name).putFloat("last bold", bold).apply()
    }

    override fun onCleared() {
        clearFolder(dir)
    }

    companion object {
        /** The settings of this part. */
        internal const val PREFS = "printjet-sign"
        private const val AUTO = "auto"

        /** In the cache: photos and documents being worked with. */
        internal const val WORK = "signature-photo"

        /** Black, as in the row of colours. */
        private const val INK = 0xFF111111.toInt()
        private const val UNREADABLE = "This picture can't be read. Choose another one."
        private const val SEARCHING = "Looking for signatures"

        /** Long edge of the photo worked with: a signature a sixth of a page wide still has some 500 pixels. */
        private const val EDGE = 3200

        /** Long edge of what is cut out, and of what the list shows. */
        private const val CUT = 1400
        private const val PREVIEW = 500

        internal fun corners(b: Rect) = Corners(
            Offset(b.left.toFloat(), b.top.toFloat()), Offset(b.right.toFloat(), b.top.toFloat()), Offset(b.right.toFloat(), b.bottom.toFloat()), Offset(b.left.toFloat(), b.bottom.toFloat())
        )

        /** The frame to begin with: most of the picture, easy to take hold of. */
        internal fun middle(photo: Bitmap): Corners {
            val x = photo.width * 0.1f
            val y = photo.height * 0.1f
            return Corners(Offset(x, y), Offset(photo.width - x, y), Offset(photo.width - x, photo.height - y), Offset(x, photo.height - y))
        }

        /** What is in the frame, straight, at most [edge] pixels long. */
        internal fun cut(photo: Bitmap, corners: Corners, edge: Int): Bitmap {
            val k = min(1f, edge / max(corners.width, corners.height))
            return photo.straightened(corners, (corners.width * k).roundToInt(), (corners.height * k).roundToInt())
        }
    }
}
