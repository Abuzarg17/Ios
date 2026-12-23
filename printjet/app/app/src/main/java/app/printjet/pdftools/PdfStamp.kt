package app.printjet.pdftools

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Typeface
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.util.Matrix
import java.io.File
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import org.json.JSONObject

/** Fonts for typed signatures and watermarks; all under the SIL Open Font License, in assets. */
enum class Face(val label: String, private val asset: String, val handwriting: Boolean = false) {
    GREAT_VIBES("Great Vibes", "sign-fonts/GreatVibes.ttf", true),
    DANCING("Dancing Script", "sign-fonts/DancingScript.ttf", true),
    SACRAMENTO("Sacramento", "sign-fonts/Sacramento.ttf", true),
    CAVEAT("Caveat", "sign-fonts/Caveat.ttf", true),
    SANS("Sans", "word-fonts/PJClassicSans-Bold.ttf"),
    SERIF("Serif", "word-fonts/PJClassicSerif-Bold.ttf"),
    MONO("Typewriter", "word-fonts/PJClassicMono-Bold.ttf");

    fun load(context: Context): Typeface = loaded.getOrPut(this) { Typeface.createFromAsset(context.applicationContext.assets, asset) }

    private companion object { val loaded = java.util.concurrent.ConcurrentHashMap<Face, Typeface>() }
}

/** A saved signature: black ink on nothing, in a PNG; [color] is what it is shown in. */
data class Signature(val file: File, val color: Int, val width: Int, val height: Int)

/**
 * A signature on a page. The place ([x], [y], its middle) and [width] are parts of the page as it
 * is shown, whatever way the page is stored; [angle] is in degrees, clockwise.
 */
data class Stamp(
    val id: Long,
    val signature: Signature,
    val page: Int,
    val x: Float,
    val y: Float,
    val width: Float = 0.35f,
    val angle: Float = 0f,
    val color: Int = signature.color,
    /** The same for all copies made with All pages. */
    val origin: Long = id
) {
    /** Its height as a part of the height of a page of [w] by [h]. */
    fun height(w: Float, h: Float) = width * w * signature.height / signature.width / h

    /** Whether the two lie over each other on a page of [w] by [h], by their frames. */
    fun overlaps(other: Stamp, w: Float, h: Float): Boolean {
        val a = corners(w, h)
        val b = other.corners(w, h)
        // Apart if a line along one of their sides separates them.
        return listOf(a, b).all { r ->
            listOf(r[0] to r[1], r[1] to r[2]).all { (p, q) ->
                val nx = p.second - q.second
                val ny = q.first - p.first
                fun far(c: List<Pair<Float, Float>>) = c.map { it.first * nx + it.second * ny }
                far(a).max() > far(b).min() && far(b).max() > far(a).min()
            }
        }
    }

    private fun corners(w: Float, h: Float): List<Pair<Float, Float>> {
        val a = Math.toRadians(angle.toDouble())
        val dx = width * w / 2
        val dy = height(w, h) * h / 2
        return listOf(-dx to -dy, dx to -dy, dx to dy, -dx to dy).map { (px, py) ->
            x * w + (px * cos(a) - py * sin(a)).toFloat() to y * h + (px * sin(a) + py * cos(a)).toFloat()
        }
    }
}

/** Text repeated over the page, slanted. Sizes are in points; [pages] null means every page. */
data class Watermark(
    val text: String = "",
    val face: Face = Face.SANS,
    val color: Int = 0xFF5F6368.toInt(),
    val size: Float = 48f,
    val opacity: Float = 0.25f,
    val spacing: Float = 40f,
    val pages: Set<Int>? = null
) {
    fun on(page: Int) = text.isNotBlank() && (pages == null || page in pages)

    /** The text as a picture, and its size in points; null when there is nothing to draw. */
    fun tile(context: Context): Tile? {
        if (text.isBlank()) return null
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).also { it.typeface = face.load(context); it.color = color or (0xFF shl 24); it.textSize = size }
        val metrics = paint.fontMetrics
        val w = paint.measureText(text.trim())
        val h = metrics.descent - metrics.ascent
        val k = minOf(3f, 2400f / w)
        paint.textSize = size * k
        val bmp = Bitmap.createBitmap((w * k).toInt().coerceAtLeast(1), (h * k).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawText(text.trim(), 0f, -paint.fontMetrics.ascent, paint)
        return Tile(bmp, w, h)
    }

    /**
     * The middles of the repeated text on a page of [w] by [h], for text turned by [ANGLE]: rows
     * over a square as wide as the page's diagonal, every other row half a step to the side.
     */
    fun places(w: Float, h: Float, tile: Tile): List<Pair<Float, Float>> {
        val side = hypot(w, h)
        val stepX = tile.width + 2 * spacing
        val stepY = tile.height + spacing
        val turn = Math.toRadians(ANGLE.toDouble())
        val reach = hypot(tile.width, tile.height) / 2
        val out = ArrayList<Pair<Float, Float>>()
        var row = 0
        while (row * stepY < side) {
            var left = if (row % 2 == 0) 0f else -stepX / 2
            while (left < side) {
                val dx = left + tile.width / 2 - side / 2
                val dy = row * stepY + tile.height / 2 - side / 2
                val x = w / 2 + (dx * cos(turn) - dy * sin(turn)).toFloat()
                val y = h / 2 + (dx * sin(turn) + dy * cos(turn)).toFloat()
                if (x > -reach && x < w + reach && y > -reach && y < h + reach) out += x to y
                left += stepX
            }
            row++
        }
        return out
    }

    class Tile(val bitmap: Bitmap, val width: Float, val height: Float)

    fun toJson(): JSONObject = JSONObject().put("text", text).put("face", face.name).put("color", color).put("size", size.toDouble())
        .put("opacity", opacity.toDouble()).put("spacing", spacing.toDouble()).put("all", pages == null)

    companion object {
        const val ANGLE = 45f

        /** What the tool offers. */
        val SIZES = 12f..144f
        val OPACITIES = 0.05f..1f
        val SPACINGS = 5f..200f

        /** [o] comes from a PDF, which may hold anything: within what the tool itself offers. With a spacing below 0, [places] would never end. */
        fun of(o: JSONObject) = Watermark(
            o.getString("text"), Face.valueOf(o.getString("face")), o.getInt("color"), o.getDouble("size").toFloat().coerceIn(SIZES),
            o.getDouble("opacity").toFloat().coerceIn(OPACITIES), o.getDouble("spacing").toFloat().coerceIn(SPACINGS), if (o.getBoolean("all")) null else emptySet()
        )
    }
}

/** Puts signatures and watermarks on PDF pages. Blocking: call off the main thread. */
object PdfStamp {

    /** The signature's picture in [color]. */
    fun tinted(signature: Signature, color: Int): Bitmap {
        val ink = BitmapFactory.decodeFile(signature.file.path) ?: error("The signature can't be read.")
        val out = Bitmap.createBitmap(ink.width, ink.height, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(ink, 0f, 0f, Paint().also { it.colorFilter = PorterDuffColorFilter(color or (0xFF shl 24), PorterDuff.Mode.SRC_IN) })
        ink.recycle()
        return out
    }

    fun sign(from: File, out: File, stamps: List<Stamp>) = change(from, out) { doc ->
        val pictures = HashMap<Pair<File, Int>, PDImageXObject>()
        for ((index, onPage) in stamps.groupBy { it.page }) {
            val page = doc.getPage(index)
            val (w, h) = shownSize(page)
            append(doc, page) { content ->
                for (s in onPage) {
                    val image = pictures.getOrPut(s.signature.file to s.color) {
                        val b = tinted(s.signature, s.color)
                        LosslessFactory.createFromImage(doc, b).also { b.recycle() }
                    }
                    val width = s.width * w
                    content.drawImage(image, place(page, s.x * w, s.y * h, width, width * s.signature.height / s.signature.width, s.angle))
                }
            }
        }
    }

    fun watermark(context: Context, from: File, out: File, mark: Watermark) = change(from, out) { doc ->
        val marker = Marker(context, doc, mark)
        for (index in 0 until doc.numberOfPages) if (mark.on(index)) marker.mark(doc.getPage(index))
    }

    /** Puts one watermark on pages of [doc]. */
    internal class Marker(context: Context, private val doc: PDDocument, private val mark: Watermark) {
        private val tile = mark.tile(context) ?: error("Type the text first.")
        private val image = LosslessFactory.createFromImage(doc, tile.bitmap)
        private val faint = PDExtendedGraphicsState().also { it.nonStrokingAlphaConstant = mark.opacity }

        /** Pages of the same shape share one drawing. */
        private val drawings = HashMap<List<Float>, PDFormXObject>()

        fun mark(page: PDPage) {
            val box = page.cropBox
            val drawing = drawings.getOrPut(listOf(box.lowerLeftX, box.lowerLeftY, box.width, box.height, page.rotation.toFloat())) {
                PDFormXObject(doc).also { form ->
                    form.bBox = box
                    form.resources = PDResources()
                    form.cosObject.setString(MARK, mark.toJson().toString())
                    val (w, h) = shownSize(page)
                    PDPageContentStream(doc, form, form.stream.createOutputStream(COSName.FLATE_DECODE)).use { c ->
                        c.setGraphicsStateParameters(faint)
                        for ((x, y) in mark.places(w, h, tile)) c.drawImage(image, place(page, x, y, tile.width, tile.height, Watermark.ANGLE))
                    }
                }
            }
            append(doc, page) { it.drawForm(drawing) }
        }
    }

    /** The watermarks that [watermark] put on [page], as they were set up. One for some pages only has an empty set of them. */
    internal fun marksOn(page: PDPage): List<Watermark> = buildList {
        drawings(page.resources?.cosObject) { all, name ->
            (all.getDictionaryObject(name) as? COSDictionary)?.getString(MARK)?.let { said -> runCatching { Watermark.of(JSONObject(said)) }.getOrNull()?.let(::add) }
        }
    }

    /** Takes the watermarks of [watermark] off [page], and off others that share its resources: their drawings are empty then. */
    internal fun unmark(doc: PDDocument, page: PDPage) = drawings(page.resources?.cosObject) { all, name ->
        if ((all.getDictionaryObject(name) as? COSDictionary)?.containsKey(MARK) == true) all.setItem(name, PDFormXObject(doc).also { it.bBox = PDRectangle(1f, 1f) })
    }

    /** Every drawing that [resources] hold, also inside another one: a page on another paper is one drawing. */
    private fun drawings(resources: COSDictionary?, depth: Int = 0, each: (all: COSDictionary, name: COSName) -> Unit) {
        val all = resources?.getDictionaryObject(COSName.XOBJECT) as? COSDictionary ?: return
        for (name in all.keySet().toList()) {
            each(all, name)
            val inner = (all.getDictionaryObject(name) as? COSDictionary)?.getDictionaryObject(COSName.RESOURCES) as? COSDictionary
            if (inner != null && depth < 4) drawings(inner, depth + 1, each)
        }
    }

    /** In the watermark's drawing: how it was set up, so that pages added later can get it too. */
    private val MARK = COSName.getPDFName("PrintJetWatermark")

    /** The size of a page as shown, in points. */
    fun sizeOf(file: File, page: Int): Pair<Float, Float> =
        PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly()).use { shownSize(it.getPage(page)) }

    private fun change(from: File, out: File, work: (PDDocument) -> Unit) {
        try {
            PDDocument.load(from, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                work(doc)
                doc.dropSignatures()
                doc.save(out)
            }
        } catch (e: Throwable) {
            out.delete()
            throw e
        }
    }

    /** Draws over what the page has, whatever drawing state its own content leaves behind. */
    private fun append(doc: PDDocument, page: PDPage, draw: (PDPageContentStream) -> Unit) =
        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use(draw)

    private fun turn(page: PDPage) = ((page.rotation % 360) + 360) % 360

    /** The page's size as shown, in points. */
    internal fun shownSize(page: PDPage): Pair<Float, Float> =
        page.cropBox.let { if (turn(page) % 180 == 0) it.width to it.height else it.height to it.width }

    /**
     * Where a picture goes in the page's own coordinates, for a middle ([x], [y]) measured from the
     * top left of the page as shown, a size and a clockwise [angle].
     */
    internal fun place(page: PDPage, x: Float, y: Float, w: Float, h: Float, angle: Float): Matrix {
        val box = page.cropBox
        val a = Math.toRadians(angle.toDouble())
        fun corner(right: Float, up: Float): Pair<Float, Float> {
            val dx = (right - 0.5f) * w
            val dy = (0.5f - up) * h
            val sx = x + (dx * cos(a) - dy * sin(a)).toFloat()
            val sy = y + (dx * sin(a) + dy * cos(a)).toFloat()
            val (ux, uy) = when (turn(page)) {
                90 -> sy to sx
                180 -> box.width - sx to sy
                270 -> box.width - sy to box.height - sx
                else -> sx to box.height - sy
            }
            return box.lowerLeftX + ux to box.lowerLeftY + uy
        }
        val o = corner(0f, 0f)
        val r = corner(1f, 0f)
        val u = corner(0f, 1f)
        return Matrix(r.first - o.first, r.second - o.second, u.first - o.first, u.second - o.second, o.first, o.second)
    }
}
