package app.printjet.idcard

import android.net.Uri
import androidx.compose.ui.geometry.Offset
import app.printjet.scan.Corners
import app.printjet.scan.DocFilter
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** An [IdState] as text, for Android to keep while PrintJet is closed in the background. */
internal object IdCodec {

    fun write(s: IdState): String = JSONObject()
        .put("type", s.type.name).put("both", s.both).put("paper", s.paper.name).put("filter", s.filter.name).put("rounded", s.rounded).put("name", s.name)
        .put("from", JSONArray(s.from.map { it.toString() }))
        .put("pages", JSONArray(s.pages.map { sides -> JSONArray(sides.map(::side)) }))
        .put("crop", s.crop?.let { JSONObject().put("page", it.at.page).put("side", it.at.side).put("fresh", it.fresh).put("corners", corners(it.corners)) })
        .toString()

    /** [dir] holds the photos; it fails if one is gone. */
    fun read(text: String, dir: File): IdState {
        val o = JSONObject(text)
        return IdState(
            type = IdType.valueOf(o.getString("type")), both = o.getBoolean("both"), paper = IdPaper.valueOf(o.getString("paper")),
            filter = DocFilter.Mode.valueOf(o.getString("filter")), rounded = o.getBoolean("rounded"), name = if (o.isNull("name")) null else o.getString("name"),
            pages = o.getJSONArray("pages").let { a -> (0 until a.length()).map { p -> a.getJSONArray(p).let { b -> (0 until b.length()).map { side(b.getJSONObject(it), dir) } } } },
            crop = o.optJSONObject("crop")?.let { IdCrop(SideAt(it.getInt("page"), it.getInt("side")), corners(it.getJSONArray("corners")), it.getBoolean("fresh")) },
            from = o.getJSONArray("from").let { a -> (0 until a.length()).map { Uri.parse(a.getString(it)) } }
        )
    }

    private fun side(s: IdSide) = JSONObject().put("file", s.file.name).put("width", s.width).put("height", s.height)
        .put("turn", s.turn).put("chosen", s.chosen).put("scanned", s.scanned).put("corners", corners(s.corners))

    private fun side(o: JSONObject, dir: File) = IdSide(
        File(dir, o.getString("file")).also { check(it.isFile) { "photo gone" } }, o.getInt("width"), o.getInt("height"),
        corners(o.getJSONArray("corners")), o.getInt("turn"), o.getBoolean("chosen"), o.optBoolean("scanned")
    )

    private fun corners(c: Corners) = JSONArray(c.all.flatMap { listOf(it.x.toDouble(), it.y.toDouble()) })

    private fun corners(a: JSONArray) = Corners.of((0 until 4).map { Offset(a.getDouble(it * 2).toFloat(), a.getDouble(it * 2 + 1).toFloat()) })
}
