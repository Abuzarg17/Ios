package app.printjet.scan

import androidx.compose.ui.geometry.Offset
import app.printjet.compress.Level
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * One scanned page: a picture file in the store's folder, as it was taken, and what is done to it.
 * The picture itself is never changed, so all of this can be changed again without loss.
 */
data class ScanPage(
    val id: String,
    val file: File,
    /** Clockwise, 0, 90, 180 or 270. */
    val rotation: Int = 0,
    /** Scan resolution, so the PDF page has the paper's size; 0 for camera pages. */
    val dpi: Int = 0,
    val look: Look = Look.PLAIN,
    /** What of the picture is the page, in the file's pixels (before [rotation]); null for all of it. */
    val corners: Corners? = null,
    /** The page is stretched to this shape; null: as [dpi] says, or for a camera page as whoever makes the PDF does. */
    val size: PageSize? = null,
    val fixes: Set<Fix> = emptySet(),
    /** How the page is bent between these [corners]; made flat while [Fix.CURVES] is on. */
    val flat: Flat? = null,
    /** Compress made the picture smaller: a PDF gets no more of it than this leaves. Null for the full quality. */
    val level: Level? = null
) {
    /** [flat], if the page is to be drawn that way. */
    val unrolled: Flat? get() = flat?.takeIf { Fix.CURVES in fixes }

    /** Bent as [flat] says, and made flat; null: left as it is in the picture. */
    fun flattened(flat: Flat?) = copy(flat = flat, fixes = if (flat != null) fixes + Fix.CURVES else fixes - Fix.CURVES)
}

/**
 * The pages of one scan, kept on disk (with a small index) so they survive leaving the screen
 * and Android closing PrintJet in the background, e.g. while the camera is open. Changes are
 * made under the store's lock, off the main thread; [pages] is what the screen shows.
 *
 * [old] completes pages written before a page had a look of its own.
 */
class PageStore(val dir: File, private val old: (ScanPage) -> ScanPage = { it }) {

    private val index = File(dir, "pages.json")
    private val _pages = MutableStateFlow(load())
    val pages: StateFlow<List<ScanPage>> = _pages

    private fun load(): List<ScanPage> = runCatching {
        val a = JSONArray(index.readText())
        (0 until a.length()).map { read(a.getJSONObject(it)) }.filter { it.file.isFile }
    }.getOrDefault(emptyList())

    private fun read(o: JSONObject): ScanPage {
        val page = ScanPage(o.getString("id"), File(dir, o.getString("file")), o.optInt("rotation"), o.optInt("dpi"))
        if (!o.has("filter")) return old(page)
        val corners = o.optJSONArray("corners")?.let { c -> Corners.of((0..3).map { Offset(c.getDouble(it * 2).toFloat(), c.getDouble(it * 2 + 1).toFloat()) }) }
        val fixes = o.optJSONArray("fixes")?.let { f -> (0 until f.length()).map { f.getString(it) } }.orEmpty()
        val flat = o.optJSONObject("flat")?.let { f -> f.optJSONArray("points")?.let { a -> Flat(f.optInt("width"), f.optInt("height"), List(a.length()) { a.optInt(it) }) } }?.takeIf { it.isSound }
        return page.copy(
            look = DocFilter.Mode.entries.firstOrNull { it.name == o.getString("filter") }?.let { Look(it, o.optInt("strength"), o.optInt("texture")) } ?: Look.PLAIN,
            corners = corners,
            size = PageSize.entries.firstOrNull { it.name == o.optString("size") },
            fixes = Fix.entries.filter { it.name in fixes && (it != Fix.CURVES || flat != null) }.toSet(),
            flat = flat,
            level = Level.entries.firstOrNull { it.name == o.optString("level") }
        )
    }

    private fun write(p: ScanPage): JSONObject {
        val o = JSONObject().put("id", p.id).put("file", p.file.name).put("rotation", p.rotation).put("dpi", p.dpi)
            .put("filter", p.look.mode.name).put("strength", p.look.strength).put("texture", p.look.texture)
        p.corners?.let { c -> o.put("corners", JSONArray(c.all.flatMap { listOf(it.x.toDouble(), it.y.toDouble()) })) }
        p.size?.let { o.put("size", it.name) }
        if (p.fixes.isNotEmpty()) o.put("fixes", JSONArray(p.fixes.map { it.name }))
        p.flat?.let { o.put("flat", JSONObject().put("width", it.width).put("height", it.height).put("points", JSONArray(it.points))) }
        p.level?.let { o.put("level", it.name) }
        return o
    }

    private fun save(list: List<ScanPage>) {
        _pages.value = list
        runCatching {
            dir.mkdirs()
            val tmp = File(dir, "pages.json.tmp")
            tmp.writeText(JSONArray(list.map(::write)).toString())
            tmp.renameTo(index)
        }
    }

    /** A new file name in the folder for a page about to be written. */
    fun newFile(extension: String = "jpg"): File {
        dir.mkdirs()
        return File(dir, "p${System.nanoTime()}.$extension")
    }

    /** Adds [file] (already in [dir]) as the last page, or at [place]. */
    @Synchronized
    fun add(file: File, rotation: Int = 0, dpi: Int = 0, place: Int = Int.MAX_VALUE, set: (ScanPage) -> ScanPage = { it }): ScanPage {
        val page = set(ScanPage(file.nameWithoutExtension, file, norm(rotation), dpi))
        save(_pages.value.toMutableList().apply { add(place.coerceIn(0, size), page) })
        return page
    }

    /** Changes pages in place, all of them in one step. */
    @Synchronized
    fun change(by: (ScanPage) -> ScanPage) = save(_pages.value.map(by))

    fun change(id: String, by: (ScanPage) -> ScanPage) = change { if (it.id == id) by(it) else it }

    fun rotate(id: String, degrees: Int) = change(id) { it.turned(degrees) }

    /** Moves a page [by] places (negative: earlier). */
    @Synchronized
    fun move(id: String, by: Int) {
        val list = _pages.value.toMutableList()
        val from = list.indexOfFirst { it.id == id }
        if (from < 0) return
        val to = (from + by).coerceIn(0, list.lastIndex)
        if (to == from) return
        list.add(to, list.removeAt(from))
        save(list)
    }

    @Synchronized
    fun remove(id: String) {
        val page = _pages.value.firstOrNull { it.id == id } ?: return
        save(_pages.value - page)
        page.file.delete()
    }

    @Synchronized
    fun clear() {
        _pages.value.forEach { it.file.delete() }
        save(emptyList())
        tidy()
    }

    /** Deletes what a run that ended mid-scan left (page pictures and downloads, not the index). */
    @Synchronized
    fun tidy() {
        val known = _pages.value.map { it.file.name }.toSet()
        dir.listFiles()?.filter { LEFTOVER.matches(it.name) && it.name !in known }?.forEach { it.delete() }
    }

    private companion object {
        /** Names from [newFile] ("p<n>.jpg") and the scanner client ("scan-<n>.jpg" / ".pdf"). */
        val LEFTOVER = Regex("(p|scan-)\\d+\\.[a-z]+")
    }
}

private fun norm(d: Int) = ((d % 360) + 360) % 360

fun ScanPage.turned(degrees: Int) = copy(rotation = norm(rotation + degrees))
