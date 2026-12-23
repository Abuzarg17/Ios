package app.printjet.passport

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The four files the editor makes, as SnapForge's download buttons. */
enum class PassportFile(val mime: String) { SHEET("image/jpeg"), SINGLE("image/jpeg"), CUT_MARKS("image/jpeg"), PDF("application/pdf") }

/**
 * The passport maker's state, as SnapForge keeps it in 01-block.js (and PassportEditor in the
 * iPhone app): the photo and its cut-out, the frame's fit, the size and background colour, the
 * found face, the lighting. Pixel work runs on Dispatchers.Default; state changes on the main thread.
 *
 * Survives Android ending the process (for example while the photo picker or the Save dialog is
 * open): the settings are kept in [saved], the photo and its cut-out as raw pixels in the cache.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PassportViewModel(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {

    var original by mutableStateOf<PassportImage?>(null)
        private set
    var cutout by mutableStateOf<PassportImage?>(null)
        private set
    var removed by mutableStateOf(saved.get<Boolean>("removed") ?: false)
        private set

    /** The cut-out came from the person model, not the flood fill (no Edge sensitivity then). */
    var aiUsed by mutableStateOf(saved.get<Boolean>("aiUsed") ?: false)
        private set

    /** What the frame shows: the original or the cut-out, with the lighting. */
    var shown by mutableStateOf<Bitmap?>(null)
        private set
    private val shownBitmap: Bitmap? get() = shown

    var preset by mutableStateOf(PassportPreset.byId(saved.get<String>("preset")))
        private set
    var color by mutableStateOf(PassportColor.byHex(saved.get<String>("color")))
        private set
    var fit by mutableStateOf(saved.get<DoubleArray>("fit")?.takeIf { it.size == 3 }?.let { PhotoFit(it[0], it[1], it[2]) } ?: PhotoFit(1.0, 0.0, 0.0))
        private set
    var face by mutableStateOf(saved.get<DoubleArray>("face")?.takeIf { it.size == 5 }?.let { FaceMarks(it[0], it[1], it[2], it[3], it[4]) })
        private set
    var lighting by mutableStateOf(saved.get<IntArray>("lighting")?.takeIf { it.size == 4 }?.let { Lighting(it[0], it[1], it[2], it[3]) } ?: Lighting())
        private set
    var tolerance by mutableStateOf(saved.get<Float>("tolerance") ?: FloodFill.DEFAULT_TOLERANCE.toFloat())
        private set
    var showGuides by mutableStateOf(saved.get<Boolean>("guides") ?: true)
    var busy by mutableStateOf<String?>(null)
        private set
    var fileName by mutableStateOf(saved.get<String>("fileName") ?: "photo")
        private set
    var checks by mutableStateOf<List<CheckRow>>(emptyList())
        private set
    var sheetPreview by mutableStateOf<ImageBitmap?>(null)
        private set

    /** A message for the snackbar, with a number so the same words can show twice. */
    var toast by mutableStateOf<Pair<Int, String>?>(null)
        private set
    private var toasts = 0

    /** Counts Auto-fit successes, for the haptic. */
    var autoFits by mutableIntStateOf(0)
        private set

    /** The file the Save dialog is open for. */
    var pendingFile: PassportFile?
        get() = saved.get<String>("pending")?.let { runCatching { PassportFile.valueOf(it) }.getOrNull() }
        set(value) { saved["pending"] = value?.name }

    val frame: SizeD get() = preset.frame
    val hasPhoto: Boolean get() = original != null
    val plan: SheetPlan get() = SheetPlan.best(preset.cell)
    val zoomRange: ClosedFloatingPointRange<Double>
        get() = original?.let { PhotoFit.zoomRange(it.size, frame) } ?: 0.1..1.0
    private val base: PassportImage? get() = if (removed) cutout else original

    /** Bumped whenever a new photo comes in or the editor is cleared; older results are dropped. */
    @Volatile private var generation = 0

    /** Writes and deletes the kept files one at a time, in order. */
    private val files = Dispatchers.IO.limitedParallelism(1)
    private var lightJob: Job? = null
    private var checkJob: Job? = null
    private var sheetJob: Job? = null
    private var toleranceJob: Job? = null
    private var restoreJob: Job? = null

    private val dir = File(app.cacheDir, "passport")
    private val originalFile = File(dir, "original.rgba")
    private val cutoutFile = File(dir, "cutout.rgba")

    init {
        if (saved.get<Boolean>("photo") == true) restore()
        PassportEngine.fetchModels(app)
    }

    // ---- Photo

    fun load(uri: Uri) {
        val gen = ++generation
        busy = "Loading…"
        viewModelScope.launch {
            val app = getApplication<Application>()
            val prepared = withContext(Dispatchers.Default) { PassportEngine.prepare(app, uri) }
            val (name, mime) = withContext(Dispatchers.IO) {
                displayName(uri) to runCatching { app.contentResolver.getType(uri) }.getOrNull()
            }
            if (gen != generation) return@launch
            busy = null
            if (prepared == null) {
                say(loadFailure(name, mime))
                return@launch
            }
            start(prepared, name)
        }
    }

    /** Android 8 has no HEIC decoder (it came in Android 9), so say so rather than list HEIC as fine. */
    internal fun loadFailure(name: String, mime: String?, sdk: Int = Build.VERSION.SDK_INT): String {
        val heic = mime?.lowercase()?.let { it == "image/heic" || it == "image/heif" } == true ||
            name.lowercase().let { it.endsWith(".heic") || it.endsWith(".heif") }
        return if (heic && sdk < 28) "Android 8 can’t open HEIC photos. Choose a JPG or PNG, or set the camera to “Most compatible”."
        else "Choose a photo (JPG, PNG, WebP or HEIC)"
    }

    private fun start(photo: PassportImage, name: String) {
        generation++
        cancelWork()
        original = photo
        cutout = null
        removed = false
        aiUsed = false
        face = null
        lighting = Lighting()
        shown = photo.bitmap
        fileName = name
        fit = PhotoFit.initial(photo.size, frame)
        saveSettings()
        saved["photo"] = true
        viewModelScope.launch(files + NonCancellable) { cutoutFile.delete() }
        persist(photo, originalFile)
        refresh()
    }

    /** Screenshot mode: a sample portrait, the face found and fitted. */
    fun loadDemo(image: Bitmap, marks: FaceMarks) {
        val k = 1.0 * minOf(1.0, Passport.MAX_SOURCE / maxOf(image.width, image.height))
        val photo = PassportEngine.prepare(image)
        start(photo, "portrait.jpg")
        face = marks.scaled(k)
        fit = PhotoFit.autoFit(face!!, preset, photo.size, frame)
        saveSettings()
        refresh()
    }

    /** Start over, or the ✕ on the file chip. */
    fun clear() {
        generation++
        cancelWork()
        restoreJob?.cancel()
        original = null
        cutout = null
        removed = false
        aiUsed = false
        face = null
        shown = null
        checks = emptyList()
        sheetPreview = null
        lighting = Lighting()
        busy = null
        saved["photo"] = false
        saveSettings()
        viewModelScope.launch(files + NonCancellable) { dir.deleteRecursively() }
    }

    // ---- Fit

    /** "Auto-fit face". */
    fun autoFit() {
        val photo = original ?: return
        val gen = generation
        busy = "Finding the face…"
        viewModelScope.launch {
            val found = withContext(Dispatchers.Default) { PassportEngine.findFace(photo) }
            if (gen != generation) return@launch
            busy = null
            if (found == null) {
                say("Couldn’t find a face — position it by hand")
                return@launch
            }
            face = found
            fit = PhotoFit.autoFit(found, preset, photo.size, frame)
            autoFits++
            saveSettings()
            refresh()
            say("Auto-fitted to the guides ✓")
        }
    }

    /** The zoom slider: zooms about the middle of the frame. */
    fun zoom(to: Double) {
        if (original == null) return
        updateFit(fit.zoomed(to, PointD(frame.width / 2, frame.height / 2)))
    }

    /** Drag and pinch: [pan] and [centroid] in frame pixels, [zoomBy] the pinch's change. */
    fun transform(centroid: PointD, pan: PointD, zoomBy: Double) {
        if (original == null) return
        val r = zoomRange
        val target = (fit.scale * zoomBy).coerceIn(r.start, r.endInclusive)
        updateFit(fit.zoomed(target, centroid).moved(pan.x, pan.y))
    }

    private fun updateFit(f: PhotoFit) {
        fit = f
        saved["fit"] = doubleArrayOf(f.scale, f.offX, f.offY)
        refresh()
    }

    fun choosePreset(p: PassportPreset) {
        preset = p
        original?.let { fit = PhotoFit.initial(it.size, frame) }
        saveSettings()
        refresh()
    }

    fun chooseColor(c: PassportColor) {
        color = c
        saveSettings()
        refresh()
    }

    fun setGuides(on: Boolean) {
        showGuides = on
        saved["guides"] = on
    }

    // ---- Background

    /** "Remove background", and "Restore original" once removed. */
    fun toggleBackground() {
        val photo = original ?: return
        toleranceJob?.cancel()
        if (removed || cutout != null) {
            removed = !removed
            saveSettings()
            relight()
            return
        }
        val gen = generation
        busy = "Removing background — AI…"
        viewModelScope.launch {
            val cut = withContext(Dispatchers.Default) { PassportEngine.removeBackgroundAI(photo) }
            if (gen != generation) return@launch
            busy = null
            if (cut != null) {
                aiUsed = true
                useCutout(cut)
            } else {
                floodFill(quiet = false)
            }
        }
    }

    private fun floodFill(quiet: Boolean) {
        val photo = original ?: return
        val gen = generation
        if (!quiet) busy = "Removing background…"
        val tol = tolerance.roundToInt()
        toleranceJob?.cancel()
        toleranceJob = viewModelScope.launch {
            val cut = withContext(Dispatchers.Default) { PassportEngine.removeBackgroundFlood(photo, tol) }
            if (gen != generation) return@launch
            if (!quiet) busy = null
            // An Edge sensitivity change that lands after Restore original: keep the original.
            if (quiet && !removed) return@launch
            aiUsed = false
            useCutout(cut)
        }
    }

    private fun useCutout(cut: PassportImage) {
        cutout = cut
        removed = true
        saveSettings()
        persist(cut, cutoutFile)
        relight()
    }

    /** The Edge sensitivity slider: runs the flood fill again once it stops moving. */
    fun changeTolerance(value: Float) {
        tolerance = value
        saved["tolerance"] = value
        if (!removed || aiUsed) return
        toleranceJob?.cancel()
        toleranceJob = viewModelScope.launch {
            delay(140)
            floodFill(quiet = true)
        }
    }

    // ---- Lighting

    fun changeLighting(l: Lighting) {
        if (l == lighting) return
        lighting = l
        saveSettings()
        relight(after = 120)
    }

    /** Shows the original or the cut-out with the current lighting. */
    private fun relight(after: Long = 0) {
        lightJob?.cancel()
        lightJob = viewModelScope.launch {
            if (after > 0) delay(after)
            val b = base ?: return@launch
            val l = lighting
            val out = withContext(Dispatchers.Default) { PassportEngine.lit(b, l) }
            shown = out.bitmap
            refresh()
        }
    }

    // ---- Check and sheet preview

    /**
     * Runs the photo check (after 160 ms) and redraws the sheet preview (after 150 ms) once the
     * photo stops changing.
     */
    private fun refresh() {
        val image = shownBitmap ?: return
        val fit = fit
        val frame = frame
        val color = color
        val preset = preset
        val face = face
        val removed = removed
        checkJob?.cancel()
        checkJob = viewModelScope.launch {
            delay(160)
            val stats = withContext(Dispatchers.Default) { PassportEngine.stats(image, fit, frame, color, face) }
            checks = PhotoCheck.rows(face, fit, preset, frame, removed, stats)
        }
        sheetJob?.cancel()
        sheetJob = viewModelScope.launch {
            delay(150)
            val sheet = withContext(Dispatchers.Default) {
                val cell = preset.cell
                val photo = PassportEngine.composite(image, fit, frame, color, cell.width.toInt(), cell.height.toInt())
                val (big, _) = PassportEngine.printSheet(photo, cell)
                photo.recycle()
                // The preview is shown at about 300 dp: a third of the sheet is plenty.
                Bitmap.createScaledBitmap(big, big.width / 3, big.height / 3, true).also { if (it !== big) big.recycle() }
            }
            sheetPreview = sheet.asImageBitmap()
        }
    }

    private fun cancelWork() {
        lightJob?.cancel()
        checkJob?.cancel()
        sheetJob?.cancel()
        toleranceJob?.cancel()
    }

    // ---- Output

    /** The frame at [w] × [h] pixels. Blocking. */
    private fun photo(image: Bitmap, w: Int, h: Int, fit: PhotoFit, frame: SizeD, color: PassportColor): Bitmap =
        PassportEngine.composite(image, fit, frame, color, w, h)

    /** The 4 × 6 in sheet "Print sheet" sends, at 300 DPI; null without a photo. */
    suspend fun sheetForPrint(): Pair<Bitmap, SheetPlan>? {
        restoreJob?.join()
        val image = shownBitmap ?: return null
        val fit = fit
        val frame = frame
        val color = color
        val cell = preset.cell
        busy = "Making the sheet…"
        try {
            return withContext(Dispatchers.Default) {
                val p = photo(image, cell.width.toInt(), cell.height.toInt(), fit, frame, color)
                PassportEngine.printSheet(p, cell).also { p.recycle() }
            }
        } finally {
            busy = null
        }
    }

    /** The name the Save dialog suggests. */
    fun suggestedName(file: PassportFile): String = when (file) {
        PassportFile.SHEET -> JpegFile.sheetName(preset, plan.count)
        PassportFile.SINGLE -> JpegFile.singleName(preset)
        PassportFile.CUT_MARKS -> JpegFile.cutMarksName(preset)
        PassportFile.PDF -> JpegFile.pdfName(preset)
    }

    /** Makes [file] and writes it to [uri] (from the Save dialog). */
    fun save(file: PassportFile, uri: Uri) {
        pendingFile = null
        viewModelScope.launch {
            restoreJob?.join()
            val image = shownBitmap ?: return@launch
            val p = preset
            val fit = fit
            val frame = frame
            val color = color
            val count = plan.count
            busy = "Saving…"
            val ok = withContext(Dispatchers.Default) {
                runCatching {
                    val bytes = when (file) {
                        PassportFile.SINGLE -> photo(image, p.w, p.h, fit, frame, color).let { PassportEngine.jpeg(it, p.dpi, p.minKb, p.maxKb).also { _ -> it.recycle() } }
                        PassportFile.PDF -> photo(image, p.w, p.h, fit, frame, color).let { PassportEngine.pdf(it, p).also { _ -> it.recycle() } }
                        PassportFile.SHEET -> {
                            val cell = photo(image, p.cell.width.toInt(), p.cell.height.toInt(), fit, frame, color)
                            val (sheet, _) = PassportEngine.printSheet(cell, p.cell)
                            cell.recycle()
                            PassportEngine.jpeg(sheet, 300).also { sheet.recycle() }
                        }
                        PassportFile.CUT_MARKS -> {
                            val cell = photo(image, p.cell.width.toInt(), p.cell.height.toInt(), fit, frame, color)
                            val sheet = PassportEngine.cutMarksSheet(cell, p.cell)
                            cell.recycle()
                            PassportEngine.jpeg(sheet, 300).also { sheet.recycle() }
                        }
                    }
                    withContext(Dispatchers.IO) {
                        val cr = getApplication<Application>().contentResolver
                        // "wt" empties a file being replaced; some providers only know "w".
                        val out = runCatching { cr.openOutputStream(uri, "wt") }.getOrNull() ?: cr.openOutputStream(uri, "w")
                        out?.use { it.write(bytes) } ?: error("Couldn't open the file")
                    }
                }.onFailure { Log.w("PrintJet", "passport: save failed", it) }.isSuccess
            }
            busy = null
            say(
                if (!ok) "Couldn't save the file"
                else when (file) {
                    PassportFile.SINGLE -> "Photo saved: ${p.w} × ${p.h} px. Upload this file to the online form."
                    PassportFile.SHEET -> "Print sheet saved: $count photos on a 6×4 in sheet. Print at 100% (actual size) with “fit to page” off."
                    PassportFile.CUT_MARKS -> "Print sheet saved. Print at 100% (actual size) with “fit to page” off."
                    PassportFile.PDF -> "PDF saved"
                }
            )
        }
    }

    fun say(message: String) {
        toast = ++toasts to message
    }

    fun toastShown(id: Int) {
        if (toast?.first == id) toast = null
    }

    // ---- Keeping the photo when Android ends the process

    private fun saveSettings() {
        saved["preset"] = preset.id
        saved["color"] = color.hex
        saved["fit"] = doubleArrayOf(fit.scale, fit.offX, fit.offY)
        saved["face"] = face?.let { doubleArrayOf(it.eyeX, it.eyeY, it.rY, it.lY, it.chinY) }
        saved["lighting"] = intArrayOf(lighting.bright, lighting.contrast, lighting.shadows, lighting.highlights)
        saved["removed"] = removed
        saved["aiUsed"] = aiUsed
        saved["fileName"] = fileName
    }

    private fun persist(photo: PassportImage, file: File) {
        val gen = generation
        viewModelScope.launch(files + NonCancellable) {
            if (gen != generation) return@launch
            runCatching {
                dir.mkdirs()
                val tmp = File(dir, file.name + ".tmp")
                DataOutputStream(tmp.outputStream().buffered()).use { out ->
                    out.writeInt(photo.width)
                    out.writeInt(photo.height)
                    out.write(photo.pixels)
                }
                if (gen == generation) tmp.renameTo(file) else tmp.delete()
            }.onFailure { Log.w("PrintJet", "passport: couldn't keep the photo", it) }
        }
    }

    private fun readImage(file: File): PassportImage? = runCatching {
        if (!file.exists()) return null
        DataInputStream(file.inputStream().buffered()).use { input ->
            val w = input.readInt()
            val h = input.readInt()
            require(w in 1..4096 && h in 1..4096)
            val px = ByteArray(w * h * 4)
            input.readFully(px)
            PassportImage.of(px, w, h)
        }
    }.getOrNull()

    private fun restore() {
        val gen = generation
        restoreJob = viewModelScope.launch {
            busy = "Loading…"
            val (o, c) = withContext(Dispatchers.IO) { readImage(originalFile) to readImage(cutoutFile) }
            if (gen != generation) return@launch
            busy = null
            if (o == null) {
                saved["photo"] = false
                return@launch
            }
            original = o
            cutout = c
            if (c == null) removed = false
            val b = (if (removed) c else o) ?: o
            val lit = withContext(Dispatchers.Default) { PassportEngine.lit(b, lighting) }
            shown = lit.bitmap
            refresh()
        }
    }

    private fun displayName(uri: Uri): String = runCatching {
        getApplication<Application>().contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "photo"
}
