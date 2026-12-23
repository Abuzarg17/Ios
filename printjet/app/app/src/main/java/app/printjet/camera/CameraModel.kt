package app.printjet.camera

import android.app.Application
import android.graphics.Bitmap
import android.os.Bundle
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import app.printjet.scan.Corners
import app.printjet.scan.PaperFinder
import app.printjet.scan.ScanImaging
import app.printjet.scan.straightened
import app.printjet.ui.Tool
import java.io.File
import java.io.FileOutputStream
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * A photo, upright by what its EXIF says, and what of it is meant: the paper, from 0 to 1 of the
 * upright photo's width and height, or null if no edges were found. [chosen]: from the gallery.
 */
class Shot(val file: File, val seen: Corners? = null, val chosen: Boolean = false)

/** Who wants photos ([to] is their door, see ui/Pictures.kt), of what, and how many at most. */
data class Ask(
    val to: String,
    val mode: CameraMode,
    val limit: Int = 1,
    /** The camera shows only while this tool is the one on top; null outside of the tools. */
    val tool: Tool? = null,
    /** Opened from Home, not from within a tool: all modes are offered. */
    val strip: Boolean = false,
    /** For the Safe or a locked folder: nothing is kept for after Android closed PrintJet. */
    val secret: Boolean = false
)

/**
 * PrintJet's own camera: who opened it, and the photos taken since. They lie in a folder for
 * each visit, in the cache, until whoever asked gets them ([handed], [pickUp]) or they are given up.
 *
 * If Android closes PrintJet meanwhile, the camera is open again afterwards with its photos,
 * but for private ones; what isn't open any more is deleted at the next start.
 */
class CameraModel(app: Application, saved: SavedStateHandle = SavedStateHandle()) : AndroidViewModel(app) {

    private val habits = CameraHabits(app)
    private val root = File(app.cacheDir, "camera")
    private var dir = File(root, UUID.randomUUID().toString())

    /** Null while the camera is closed. */
    var ask by mutableStateOf<Ask?>(null)
        private set
    var shots by mutableStateOf(emptyList<Shot>())
        private set

    /** The last photo, small. */
    var last by mutableStateOf<ImageBitmap?>(null)
        private set

    /** Photos for doors that haven't taken them yet; an empty list: the camera was closed without any. */
    private val handed = mutableStateMapOf<String, List<Shot>>()

    /** Each photo, at the moment it is taken: for the flash on the screen. */
    var flashes by mutableIntStateOf(0)
        private set

    /** A photo is being taken or looked at. */
    var taking by mutableStateOf(false)
        private set

    /** The photos are being made ready for whoever asked. */
    var finishing by mutableStateOf(false)
        private set
    var noRoom by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)

    var auto by mutableStateOf(habits.auto)
        private set
    var flash by mutableStateOf(habits.flash)
        private set
    var grid by mutableStateOf(habits.grid)
        private set
    var zoom by mutableStateOf(1f)

    private var job: Job? = null

    /** Room on the phone for more photos; replaced in tests. */
    internal var room: (File) -> Long = { dir -> generateSequence(dir) { it.parentFile }.first { it.exists() }.usableSpace }

    /** Reads a photo, upright and scaled down; replaced in tests. */
    internal var decode: (File, Int) -> Bitmap? = { file, edge -> ScanImaging.decodeUpright(file, edge) }

    init {
        saved.get<Bundle>(SAVED)?.getString("visit")?.let { visit ->
            runCatching { restore(JSONObject(visit)) }.onFailure { Log.w("PrintJet", "camera not restored: ${it.javaClass.simpleName}") }
        }
        saved.setSavedStateProvider(SAVED) { Bundle().apply { ask?.takeUnless { it.secret }?.let { putString("visit", written(it)) } } }
        alive += dir.name
        viewModelScope.launch(Dispatchers.IO) { root.listFiles().orEmpty().filter { it.name !in alive }.forEach { it.deleteRecursively() } }
    }

    fun chooseAuto(on: Boolean) {
        auto = on
        habits.auto = on
    }

    fun nextFlash() {
        flash = flash.next
        habits.flash = flash
    }

    fun toggleGrid() {
        grid = !grid
        habits.grid = grid
    }

    /** Opens the camera. If it is open for somebody else with photos, they get them first. */
    fun open(wanted: Ask) {
        val open = ask
        if (open?.to == wanted.to && shots.isNotEmpty()) return
        if (open != null && open.to != wanted.to && shots.isNotEmpty()) {
            job?.cancel()
            handOver(open)
        } else drop()
        begin()
        ask = wanted.copy(secret = wanted.secret || isSecret())
    }

    /** Whether what is going on now is for the Safe or a locked folder: set by the tools, which know. */
    internal var isSecret: () -> Boolean = { false }

    /** Whether the camera shows, when [tool] is the one on top. */
    fun isOver(tool: Tool?): Boolean = ask.let { it != null && it.tool == tool }

    private fun begin() {
        alive -= dir.name
        dir = File(root, UUID.randomUUID().toString())
        alive += dir.name
        shots = emptyList()
        last = null
        message = null
        noRoom = false
        taking = false
        finishing = false
        zoom = 1f
        job = null
    }

    /** Closes the camera; photos that were taken are deleted. Who asked hears that there are none. */
    fun close() {
        val open = ask ?: return
        drop()
        begin()
        ask = null
        handed[open.to] = emptyList()
    }

    /** The tool goes: its photos and the camera for it, too. */
    fun forget(tool: Tool) {
        if (ask?.tool == tool) {
            drop()
            begin()
            ask = null
        }
        for (to in handed.keys.filter { it.endsWith("/$tool") }) handed.remove(to)?.forEach { it.file.delete() }
    }

    /** What the camera was doing stops, and its photos go. */
    private fun drop() {
        val (old, work) = dir to job
        work?.cancel()
        if (work == null && shots.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO + NonCancellable) {
            // A photo being written would bring the folder back.
            work?.join()
            old.deleteRecursively()
        }
    }

    /** The photos for the door [to], once; null if there is nothing for it. */
    fun pickUp(to: String): List<Shot>? = handed[to]?.also { handed -= to }

    /** Whether something waits for the door [to]. */
    fun hasFor(to: String): Boolean = to in handed

    /** At most so many photos now: one or both sides of a card were chosen. */
    fun limit(most: Int) {
        ask = ask?.copy(limit = most)
    }

    val isFull: Boolean get() = shots.size >= (ask?.limit ?: 0)

    /**
     * Takes a photo. [live] is where the paper was seen in the live picture just before, [frame]
     * the frame that was on the screen; both from 0 to 1. With the last photo that is wanted the camera closes.
     */
    fun take(camera: OpenCamera, live: Corners?, frame: Corners?) {
        val open = ask ?: return
        if (taking || finishing || isFull) return
        message = null
        if (room(root) < CameraRules.needed(shots.sumOf { it.file.length() })) {
            noRoom = true
            message = "There isn't enough space for another photo."
            return
        }
        taking = true
        val folder = dir
        job = viewModelScope.launch(Dispatchers.Main.immediate) {
            val file = File(folder, "${UUID.randomUUID()}.jpg")
            try {
                withContext(Dispatchers.IO) { folder.mkdirs() }
                camera.take(file) { flashes++ }
                add(looked(file, open.mode, live, frame))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("PrintJet", "photo not taken", e)
                file.delete()
                message = "The photo couldn't be taken. Try again."
            } catch (e: OutOfMemoryError) {
                file.delete()
                message = "This photo is too big for the phone's memory."
            } finally {
                if (dir == folder) taking = false
            }
            if (dir == folder && isFull) finish()
        }
    }

    /** Pictures from the gallery, copies of their own, go with the photos taken before; then it is done. */
    fun choose(files: List<File>) {
        val open = ask ?: return files.forEach { it.delete() }
        if (finishing) return
        val folder = dir
        val before = job
        finishing = true
        job = viewModelScope.launch(Dispatchers.Main.immediate) {
            before?.join()
            for (f in files) {
                val file = File(folder, "${UUID.randomUUID()}.jpg")
                try {
                    withContext(Dispatchers.IO) {
                        folder.mkdirs()
                        move(f, file)
                    }
                    add(looked(file, open.mode, null, null, chosen = true))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("PrintJet", "picture not read", e)
                    file.delete()
                    message = "A picture can't be read."
                } catch (e: OutOfMemoryError) {
                    file.delete()
                    message = "A picture is too big for the phone's memory."
                }
            }
            finishing = false
            if (message == null) finish()
        }
    }

    private fun add(shot: Pair<Shot, ImageBitmap?>) {
        shots = shots + shot.first
        last = shot.second
    }

    /** Looks for the paper in the photo itself, which shows more than the live picture, and makes the small one. */
    private suspend fun looked(file: File, mode: CameraMode, live: Corners?, frame: Corners?, chosen: Boolean = false): Pair<Shot, ImageBitmap?> = withContext(Dispatchers.Default) {
        val picture = decode(file, LOOKED) ?: error("This picture can't be read.")
        try {
            val looks = mode.looks && !(chosen && mode == CameraMode.SIGNATURE)
            val found = if (!looks) null else try {
                PaperFinder.find(picture)?.let { c -> Corners.of(c.all.map { Offset(it.x / picture.width, it.y / picture.height) }) }
            } catch (e: OutOfMemoryError) {
                null
            }
            val meant = if (looks) CameraRules.meant(live, found) else null
            val seen = when (mode.outline) {
                // The card is where the frame was, if its edges can't be told or something else was found.
                Outline.CARD, Outline.PASSPORT -> meant?.takeIf { isInFrame(it, frame) } ?: frame
                else -> meant ?: frame
            }
            val k = SMALL / maxOf(picture.width, picture.height).toFloat()
            val small = Bitmap.createScaledBitmap(picture, (picture.width * k).toInt().coerceAtLeast(1), (picture.height * k).toInt().coerceAtLeast(1), true)
            Shot(file, seen, chosen) to small.copy(Bitmap.Config.ARGB_8888, false).asImageBitmap()
        } finally {
            picture.recycle()
        }
    }

    private fun isInFrame(seen: Corners, frame: Corners?): Boolean = frame == null ||
        CameraRules.fit(seen, androidx.compose.ui.geometry.Rect(frame.topLeft, frame.bottomRight)) == Fit.GOOD

    /** Done: whoever asked gets the photos, and the camera closes. */
    fun finish() {
        val open = ask ?: return
        if (finishing || taking) return
        if (shots.isEmpty()) return close()
        // Only straightening takes long enough to be seen.
        if (!open.mode.straightens) {
            handOver(open)
            begin()
            ask = null
            return
        }
        finishing = true
        val folder = dir
        job = viewModelScope.launch(Dispatchers.Main.immediate) {
            val ready = shots.map { shot -> withContext(Dispatchers.Default) { straight(shot) } }
            if (dir != folder) return@launch
            shots = ready
            handOver(open)
            begin()
            ask = null
        }
    }

    /** Moves the photos to where copies of pictures lie for the tools, which delete them; after a day PrintJet does. */
    private fun handOver(open: Ask) {
        val pictures = File(getApplication<Application>().cacheDir, "pictures").apply { mkdirs() }
        // A name of its own, and no new file that a full phone could refuse.
        val moved = shots.map { s -> Shot(File(pictures, "picture-${UUID.randomUUID()}.jpg").also { move(s.file, it) }, s.seen, s.chosen) }
        handed[open.to] = handed[open.to].orEmpty() + moved
        shots = emptyList()
        dir.deleteRecursively()
    }

    private fun move(from: File, to: File) {
        if (from.renameTo(to)) return
        from.copyTo(to, overwrite = true)
        from.delete()
    }

    /** The paper alone, seen straight from above; the photo as it is, if no edges were found or it is too big for the phone. */
    private fun straight(shot: Shot): Shot {
        val seen = shot.seen ?: return shot
        val out = File(shot.file.parentFile, "${UUID.randomUUID()}.jpg")
        return try {
            val photo = ScanImaging.decodeUpright(shot.file, KEPT) ?: return shot
            val page = try { photo.straightened(seen.inPixels(photo.width.toFloat(), photo.height.toFloat())) } finally { photo.recycle() }
            try {
                FileOutputStream(out).use { check(page.compress(Bitmap.CompressFormat.JPEG, 95, it)) { "not written" } }
            } finally {
                page.recycle()
            }
            shot.file.delete()
            Shot(out, null, shot.chosen)
        } catch (e: Exception) {
            Log.w("PrintJet", "photo not straightened", e)
            out.delete()
            shot
        } catch (e: OutOfMemoryError) {
            out.delete()
            shot
        }
    }

    override fun onCleared() {
        alive -= dir.name
        handed.values.flatten().forEach { it.file.delete() }
        // Android may close only the screen and open it again: the camera then comes back with its photos.
        if (ask?.secret != false) dir.deleteRecursively()
    }

    // ---- after Android closed PrintJet ----

    private fun written(a: Ask): String = JSONObject()
        .put("dir", dir.name).put("to", a.to).put("mode", a.mode.name).put("limit", a.limit).put("tool", a.tool?.name).put("strip", a.strip)
        .put("shots", JSONArray(shots.map { s ->
            JSONObject().put("file", s.file.name).put("chosen", s.chosen).put("seen", s.seen?.let { c -> JSONArray(c.all.flatMap { listOf(it.x.toDouble(), it.y.toDouble()) }) })
        })).toString()

    private fun restore(o: JSONObject) {
        val folder = File(root, o.getString("dir"))
        val list = o.getJSONArray("shots")
        shots = List(list.length()) { list.getJSONObject(it) }.mapNotNull { s ->
            val file = File(folder, s.getString("file")).takeIf { it.isFile } ?: return@mapNotNull null
            val seen = s.optJSONArray("seen")?.let { a -> Corners.of(List(4) { Offset(a.getDouble(it * 2).toFloat(), a.getDouble(it * 2 + 1).toFloat()) }) }
            Shot(file, seen, s.getBoolean("chosen"))
        }
        dir = folder
        ask = Ask(o.getString("to"), CameraMode.valueOf(o.getString("mode")), o.getInt("limit"), o.optString("tool").ifEmpty { null }?.let(Tool::valueOf), o.getBoolean("strip"))
        shots.lastOrNull()?.let { s ->
            viewModelScope.launch {
                // Without the small picture the count still shows.
                val small = withContext(Dispatchers.IO) { runCatching { decode(s.file, SMALL)?.asImageBitmap() }.getOrNull() }
                if (last == null) last = small
            }
        }
    }

    companion object {
        private const val SAVED = "camera"

        /** Long edge of the copy that is searched for paper, of the small picture, and of a straightened page's photo. */
        private const val LOOKED = 1000
        private const val SMALL = 200
        private const val KEPT = 4000

        /** The visits of this run of PrintJet, whose photos stay. */
        private val alive: MutableSet<String> = Collections.synchronizedSet(HashSet())
    }
}
