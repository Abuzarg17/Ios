package app.printjet.count

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.ui.geometry.Rect
import app.printjet.Paper
import app.printjet.scan.ScanImaging
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import org.json.JSONArray
import org.json.JSONObject

/** The open count on the disk, in [dir]: its photo and what was done with it. */
internal class CountStore(private val dir: File, private val write: (File) -> OutputStream = ::FileOutputStream) {

    private val index = File(dir, "count.json")

    /** Makes [picture] the tool's own: upright, and no larger than is of use. [picture] is deleted. */
    fun take(picture: File): Photo {
        dir.mkdirs()
        val file = File.createTempFile("photo", ".jpg", dir)
        try {
            val b = checkNotNull(ScanImaging.decodeUpright(picture, EDGE)) { "This picture can't be read." }
            // On a full phone it doesn't throw, it only says so.
            check(write(file).use { b.compress(Bitmap.CompressFormat.JPEG, 95, it) }) { "The photo couldn't be kept. The phone may be full." }
            return Photo(file, b.width, b.height).also { b.recycle() }
        } catch (e: Throwable) {
            file.delete()
            throw e
        } finally {
            picture.delete()
        }
    }

    /** Without a photo only the kind: the camera may be open, and Android closes PrintJet meanwhile. */
    fun save(s: CountState) {
        if (s.photo == null) {
            if (s.kind == CountKind.OTHER) index.delete() else keep(JSONObject().put("kind", s.kind.name))
            return
        }
        keep(JSONObject().put("kind", s.kind.name).put("step", s.step.name).put("photo", s.photo.file.name)
            .put("width", s.photo.width).put("height", s.photo.height).put("from", s.from?.toString()).put("given", s.given)
            .put("frame", s.frame?.let(::json)).put("marks", json(s.marks)).put("before", JSONArray(s.before.map(::json))).put("kept", s.kept)
            .put("paper", s.page.paper?.name).put("landscape", s.page.landscape).put("showMarks", s.page.showMarks))
    }

    private fun keep(o: JSONObject) {
        dir.mkdirs()
        val new = File(dir, "count.json.new")
        new.writeText(o.toString())
        check(new.renameTo(index)) { "not renamed" }
    }

    /** Nothing of the photo and its count stays, whether a state knows of it or not. */
    fun clear() {
        dir.listFiles()?.forEach { it.delete() }
    }

    /**
     * What there was when PrintJet was closed by Android: only the kind if there was no photo yet.
     * [private] tells of a photo's source whether it needs a PIN by now: then nothing of it comes back.
     */
    fun load(private: (Uri) -> Boolean = { false }): CountState {
        val s = runCatching {
            val o = JSONObject(index.readText())
            fun text(key: String) = if (o.isNull(key)) null else o.getString(key)
            val kind = CountKind.valueOf(o.getString("kind"))
            if (!o.has("photo") || text("from")?.let(Uri::parse)?.let(private) == true) return@runCatching CountState(kind)
            CountState(
                kind, CountStep.valueOf(o.getString("step")),
                Photo(File(dir, o.getString("photo")).also { check(it.isFile) }, o.getInt("width"), o.getInt("height")),
                text("from")?.let(Uri::parse), o.getBoolean("given"), o.optJSONArray("frame")?.let(::rect), rects(o.getJSONArray("marks")),
                o.getJSONArray("before").let { a -> (0 until a.length()).map { rects(a.getJSONArray(it)) } },
                page = CountPage(o.getBoolean("showMarks"), text("paper")?.let(Paper::valueOf), o.getBoolean("landscape")), kept = o.getBoolean("kept")
            )
        }.getOrDefault(CountState())
        dir.listFiles()?.filter { it != s.photo?.file && (it != index || s.photo == null) }?.forEach { it.delete() }
        return s
    }

    private fun json(r: Rect) = JSONArray(listOf(r.left, r.top, r.right, r.bottom).map { it.toDouble() })

    private fun json(all: List<Rect>) = JSONArray(all.map(::json))

    private fun rect(a: JSONArray) = Rect(a.getDouble(0).toFloat(), a.getDouble(1).toFloat(), a.getDouble(2).toFloat(), a.getDouble(3).toFloat())

    private fun rects(a: JSONArray) = (0 until a.length()).map { rect(a.getJSONArray(it)) }

    private companion object {
        /** Long edge of the photo: small things are looked at in pieces of it. */
        const val EDGE = 4000
    }
}
