package app.printjet.measure

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.media.ExifInterface
import android.net.Uri
import android.util.Log
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import app.printjet.Paper
import app.printjet.ToolModel
import app.printjet.files.DocNames
import app.printjet.files.Library
import app.printjet.scan.Corners
import app.printjet.scan.PaperFinder
import app.printjet.scan.PictureQuality
import app.printjet.scan.ScanImaging
import app.printjet.ui.Shortcut
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import kotlin.math.max
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where the user is: no photo yet, showing the known thing, setting points, looking at the drawing. */
enum class Step { PHOTO, KNOWN, POINTS, RESULT }

/** One photo being measured. */
data class Measuring(
    val step: Step = Step.PHOTO,
    /** The photo came from another screen, and leaving it goes back there. */
    val given: Boolean = false,
    /** Where the photo came from: the drawing of one in My files is kept beside it. */
    val from: Uri? = null,
    /** See [Plane.lens]. */
    val lens: Float = Plane.lens(null, Size(4f, 3f)),
    /** The known thing in the photo. */
    val corners: Corners? = null,
    /** They were found or set, and don't just stand where they are put at first. */
    val set: Boolean = false,
    /** The known thing's long side is its upper edge; null: as it looks. */
    val across: Boolean? = null,
    val outline: Outline = Outline(),
    /** What Delete all took, for Undo, until a new point is set. */
    val deleted: Outline? = null,
    val lengths: Boolean = true,
    val lying: Boolean = false
)

/**
 * Lengths and areas in a photo. Something of known size lies on the same flat surface as what is
 * measured; its corners tell the surface's perspective (see [Plane]).
 */
class MeasureModel(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app), ToolModel {

    private val prefs = app.getSharedPreferences("printjet-measure", 0)
    private val dir = File(app.cacheDir, FOLDER)

    /**
     * The photo, for the time after Android closed PrintJet; none of a private document. Each has
     * a name of its own: another window of PrintJet may be measuring too.
     */
    private var file: File? = saved.get<String>(PHOTO)?.let { File(dir, it) }
        set(new) {
            field?.takeIf { it != new }?.delete()
            field = new
            saved[PHOTO] = new?.name
        }

    private val _now = MutableStateFlow(Measuring())
    val now: StateFlow<Measuring> = _now

    private val _photo = MutableStateFlow<Bitmap?>(null)
    val photo: StateFlow<Bitmap?> = _photo

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message

    private val _known = MutableStateFlow(rememberedKnown())
    val known: StateFlow<Known> = _known

    private val _unit = MutableStateFlow(remembered("unit") ?: LengthUnit.first(Locale.getDefault()))
    val unit: StateFlow<LengthUnit> = _unit

    private val _size = MutableStateFlow(remembered("size") ?: SheetSize.ORIGINAL)
    val size: StateFlow<SheetSize> = _size

    /** The drawing is saved as a picture; otherwise as a PDF. */
    private val _asPicture = MutableStateFlow(prefs.getBoolean("picture", false))
    val asPicture: StateFlow<Boolean> = _asPicture

    /** The photo is a document with a PIN: nothing of it may be found again after Android closed PrintJet. */
    private var secret = false

    /** One photo after the other: files of the old one are never touched while a new one is read. */
    private var loading: Job? = null

    init {
        val before = saved.get<FloatArray>(STATE)?.let(::restored)
        val photo = file
        if (before != null) {
            // Android had closed PrintJet.
            if (photo?.exists() == true) {
                _now.value = before
                load(GONE) { decode(photo) }
            } else {
                reset()
                _message.value = GONE
            }
        }
    }

    fun say(text: String?) {
        _message.value = text
    }

    override fun open(files: List<Uri>, shortcut: Shortcut?) {
        files.firstOrNull()?.let { open(it, given = true) }
    }

    /** [given] by another screen, or chosen in this one. */
    fun open(uri: Uri, given: Boolean) {
        take(given, uri) { to ->
            val input = getApplication<Application>().contentResolver.openInputStream(uri) ?: error("unreadable")
            input.use { i -> FileOutputStream(to).use { o -> i.copyTo(o) } }
        }
    }

    /** A photo of PrintJet's own, from the camera or the gallery; it is moved. */
    fun take(photo: File) = take(given = false, from = null) { to ->
        try {
            photo.copyTo(to, overwrite = true)
        } finally {
            photo.delete()
        }
    }

    private fun take(given: Boolean, from: Uri?, copy: (File) -> Unit) = load("This picture can't be read.") {
        dir.mkdirs()
        val new = File(dir, "${UUID.randomUUID()}.jpg")
        var kept = false
        try {
            copy(new)
            val picture = decode(new)
            val film = runCatching { ExifInterface(new.path).getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0) }.getOrNull()
            val found = runCatching { find(picture) }.getOrNull()
            val private = from != null && Library.of(getApplication()).isPrivate(listOf(from))
            withContext(Dispatchers.Main.immediate) {
                secret = private
                kept = !private
                file = new.takeIf { kept }
                change { Measuring(Step.KNOWN, given, from, Plane.lens(film, picture.size), found ?: placed(picture, _known.value), set = found != null) }
            }
            picture
        } finally {
            if (!kept) new.delete()
        }
    }

    private fun load(problem: String, read: suspend () -> Bitmap) {
        val before = loading
        before?.cancel()
        _busy.value = true
        _message.value = null
        loading = viewModelScope.launch {
            before?.join()
            try {
                _photo.value = withContext(Dispatchers.IO) { read() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(problem, e)
            } catch (e: OutOfMemoryError) {
                failed("This picture is too big for this phone.", e)
            }
            _busy.value = false
        }
    }

    private fun failed(problem: String, e: Throwable) {
        Log.w("PrintJet", "photo to measure in not read", e)
        _message.value = problem
        if (_photo.value == null) {
            file = null
            change { Measuring() }
        }
    }

    override fun close() {
        loading?.cancel()
        reset()
    }

    private fun reset() {
        _busy.value = false
        _message.value = null
        _photo.value = null
        file = null
        change { Measuring() }
    }

    private fun change(to: (Measuring) -> Measuring) {
        val new = to(_now.value)
        // The tool was closed a moment before this tap.
        if (new.step != Step.PHOTO && new.corners == null) return
        _now.value = new
        saved[STATE] = if (new.step == Step.PHOTO || secret) null else packed(new)
        saved[FROM] = if (secret) null else new.from
    }

    // The known thing.

    fun setCorners(c: Corners) = change { it.copy(corners = c, set = true) }

    fun choose(k: Known) {
        _known.value = k
        prefs.edit().putString("known", k.kind.name).apply()
        if (k.kind == Known.Kind.OWN) prefs.edit().putFloat("own-short", k.short.toFloat()).putFloat("own-long", k.long.toFloat()).apply()
        val picture = _photo.value
        change {
            it.copy(across = null, corners = if (it.set || picture == null) it.corners else placed(picture, k))
        }
    }

    /** The size typed before, for the next time. */
    fun ownSize(): Known? {
        val (a, b) = prefs.getFloat("own-short", 0f).toDouble() to prefs.getFloat("own-long", 0f).toDouble()
        return if (a > 0 && b > 0) Known.own(a, b) else null
    }

    /** Whether the long side is the upper edge, as chosen or as it looks. */
    fun liesAcross(m: Measuring, photo: Bitmap): Boolean = m.across ?: (Plane.shape(m.corners!!, photo.size, m.lens) >= 1)

    fun swapSides() {
        val picture = _photo.value ?: return
        change { it.copy(across = !liesAcross(it, picture)) }
    }

    /** The surface in the photo. */
    fun plane(m: Measuring, known: Known, photo: Bitmap): Plane =
        if (liesAcross(m, photo)) Plane(m.corners!!, known.long, known.short) else Plane(m.corners!!, known.short, known.long)

    // The points.

    fun go(step: Step) = if (step == Step.PHOTO) close() else change { it.copy(step = step) }

    /** The first point starts a new drawing, and that is upright. */
    fun plus(pointer: Offset, plane: Plane) = change {
        it.copy(outline = it.outline.plus(pointer, plane), deleted = null, lying = it.lying && it.outline.spots.isNotEmpty())
    }

    /** One step back; right after [deleteAll], all points come back. */
    fun undo() = change { m -> m.with(m.deleted ?: m.outline.undo()) }

    fun deleteAll() = change { it.with(Outline()).copy(deleted = it.outline) }

    /** The drawing goes, and its points with it; the photo stays for the next one. */
    fun deleteDrawing() = change { it.with(Outline()).copy(step = Step.POINTS) }

    /** With one point or none there are no lengths to hide: they show again. */
    private fun Measuring.with(new: Outline) = copy(outline = new, deleted = null, lengths = lengths || new.spots.size < 2)

    fun showLengths(on: Boolean) = change { it.copy(lengths = on) }

    // The drawing.

    fun setUnit(u: LengthUnit) {
        _unit.value = u
        prefs.edit().putString("unit", u.name).apply()
    }

    fun setSize(s: SheetSize) {
        _size.value = s
        prefs.edit().putString("size", s.name).apply()
    }

    fun setAsPicture(on: Boolean) {
        _asPicture.value = on
        prefs.edit().putBoolean("picture", on).apply()
    }

    fun turn() = change { it.copy(lying = !it.lying) }

    /** Null when there is no line, or the frame was moved so that a point isn't on the surface any more. */
    private fun measured(): Measured? {
        val picture = _photo.value ?: return null
        val m = _now.value
        val places = m.outline.places(plane(m, _known.value, picture)) ?: return null
        return if (places.size < 2) null else Measured(places, m.outline.closed)
    }

    /** Null when there is nothing [measured]. */
    fun drawing(): Drawing? = measured()?.let { Drawing(it, _unit.value, _size.value, _now.value.lying) }

    /** What the last file shows, and what is really saved. */
    private var made: Measured? = null
    private var kept: Measured? = null

    /** The last file is in My files or on the phone now; sharing and printing keep nothing. */
    fun wasSaved() {
        kept = made
    }

    /** Leaving the photo would lose a line: it isn't saved, or not as it is now. */
    val unsaved: Boolean get() = _now.value.outline.spots.size > 1 && (kept == null || measured() != kept)
    override val losesWork: Boolean get() = unsaved

    fun fileName(): String = DocNames.next(getApplication()) + if (_asPicture.value) ".jpg" else ".pdf"

    suspend fun make(): List<File> {
        val drawing = checkNotNull(drawing()) { "There is nothing to save yet." }
        made = measured()
        val picture = _asPicture.value
        val name = fileName()
        return withContext(Dispatchers.IO) {
            val app = getApplication<Application>()
            val f = File(ScanImaging.sharedDir(app), name)
            val quality = PictureQuality.chosen(app).jpeg
            if (picture) drawing.writeJpeg(f, quality) else drawing.writePdf(f, quality)
            listOf(f)
        }
    }

    // Remembering.

    private inline fun <reified T : Enum<T>> remembered(key: String): T? = prefs.getString(key, null)?.let { s -> enumValues<T>().firstOrNull { it.name == s } }

    private fun rememberedKnown(): Known = when (remembered<Known.Kind>("known")) {
        Known.Kind.A4 -> Known.A4
        Known.Kind.LETTER -> Known.LETTER
        Known.Kind.CARD -> Known.CARD
        Known.Kind.OWN -> ownSize()
        null -> null
    } ?: if (Paper.defaultFor(Locale.getDefault().country) == Paper.LETTER) Known.LETTER else Known.A4

    /** All of [m] as numbers, for Android to keep while PrintJet is closed. */
    private fun packed(m: Measuring): FloatArray = floatArrayOf(
        m.step.ordinal.toFloat(), m.given.toFloat(), m.set.toFloat(), m.across?.toFloat() ?: -1f,
        m.lengths.toFloat(), m.lying.toFloat(), m.outline.drawing.toFloat(), m.outline.closed.toFloat(), m.lens
    ) + m.corners!!.all.flatMap { listOf(it.x, it.y) } + m.outline.spots.flatMap { listOf(it.at.x, it.at.y, it.n.toFloat()) }

    private fun restored(f: FloatArray) = Measuring(
        Step.entries[f[0].toInt()], f[1] == 1f, saved[FROM], f[8], Corners.of(f.slice(9..16).chunked(2) { (x, y) -> Offset(x, y) }), f[2] == 1f, f[3].takeIf { it >= 0 }?.let { it == 1f },
        Outline(f.drop(17).chunked(3) { (x, y, n) -> Spot(Offset(x, y), n.toInt()) }, f[6] == 1f, f[7] == 1f), null, f[4] == 1f, f[5] == 1f
    )

    private fun Boolean.toFloat() = if (this) 1f else 0f

    companion object {
        /**
         * The photos of measurements that were open when PrintJet was swiped away. For a start
         * without a saved state; [here] is the window that starts.
         */
        fun clearOld(context: Context, here: Int) {
            val windows = runCatching {
                context.getSystemService(ActivityManager::class.java).appTasks.map { it.taskInfo.run { Window(@Suppress("DEPRECATION") id, numActivities) } }
            }.getOrNull() ?: return
            if (nobodyWaits(windows, here)) File(context.cacheDir, FOLDER).deleteRecursively()
        }

        /** One of PrintJet's windows in Recents, and how many screens Android keeps for it. */
        internal data class Window(val id: Int, val screens: Int)

        /** Whether no other window can come back and want its photo: also one that Android has closed for now. */
        internal fun nobodyWaits(windows: List<Window>, here: Int): Boolean = windows.all { it.id == here && it.screens <= 1 }

        private const val GONE = "This photo is gone. Take it again."

        private const val FOLDER = "measure"
        private const val STATE = "measuring"
        private const val FROM = "from"
        private const val PHOTO = "photo"

        /** Long edge of the photo as it is worked with: a pixel is less than a finger can aim at. */
        private const val EDGE = 2560

        private fun decode(f: File): Bitmap = ScanImaging.decodeUpright(f, EDGE) ?: error("unreadable")

        /** Only with all four corners in the photo: how long a sheet is that goes on beyond the photo's edge can't be known. */
        private fun find(photo: Bitmap): Corners? {
            val long = max(photo.width, photo.height)
            val by = 1000f / long
            val found = if (by >= 1) PaperFinder.find(photo) else {
                val small = Bitmap.createScaledBitmap(photo, (photo.width * by).toInt().coerceAtLeast(1), (photo.height * by).toInt().coerceAtLeast(1), true)
                PaperFinder.find(small)?.scaled(1 / by).also { small.recycle() }
            }
            val edge = long * 0.01f
            return found?.takeIf { c -> c.all.all { (x, y) -> x in edge..photo.width - edge && y in edge..photo.height - edge } }
        }

        /** In the middle of the photo, for the user to put where it belongs. */
        private fun placed(photo: Bitmap, known: Known): Corners {
            val short = minOf(photo.width, photo.height) * 0.4f
            val (w, h) = short / 2 to short / 2 * (known.long / known.short).toFloat().coerceAtMost(2f)
            val c = Offset(photo.width / 2f, photo.height / 2f)
            return Corners(c + Offset(-w, -h), c + Offset(w, -h), c + Offset(w, h), c + Offset(-w, h))
        }
    }
}

internal val Bitmap.size: Size get() = Size(width.toFloat(), height.toFloat())
