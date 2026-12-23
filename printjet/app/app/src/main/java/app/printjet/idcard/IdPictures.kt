package app.printjet.idcard

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import app.printjet.camera.inPixels
import app.printjet.scan.Corners
import app.printjet.scan.DocFilter
import app.printjet.scan.JpegInfo
import app.printjet.scan.Look
import app.printjet.scan.PageText
import app.printjet.scan.PdfWriter
import app.printjet.scan.ScanImaging
import app.printjet.scan.TextLine
import app.printjet.scan.straightened
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

/**
 * One side of a card, or an open passport: its photo as taken ([width] x [height] pixels,
 * upright), what of it is the card, and how the cut-out card is turned, clockwise.
 */
data class IdSide(
    val file: File,
    val width: Int,
    val height: Int,
    val corners: Corners,
    val turn: Int = 0,
    /** From the gallery or a file, not from the scanner. */
    val chosen: Boolean = false,
    /** A page of Scan document, which still has it. */
    val scanned: Boolean = false
) {
    /** The cut-out card's size in the photo's pixels, turned. */
    val cut: Pair<Int, Int>
        get() = (corners.width.roundToInt().coerceAtLeast(1) to corners.height.roundToInt().coerceAtLeast(1)).let { (w, h) -> if (turn % 180 == 0) w to h else h to w }

    val isWide: Boolean get() = cut.let { (w, h) -> w > h }

    /** The cut-out card's width to its height. */
    val shape: Float get() = cut.let { (w, h) -> w / h.toFloat() }
}

/** What the pages look like. */
data class IdLook(val type: IdType, val paper: IdPaper, val filter: DocFilter.Mode, val rounded: Boolean)

/** Photos of cards, and the PDF made of them. Blocking: call off the main thread. */
internal object IdPictures {

    /** The long edge a photo is kept at: at 300 dpi a passport needs 2070 pixels, and it may fill only a part of the photo. */
    private const val KEPT_EDGE = 3500

    /** Text is read from a picture of about this size. */
    private const val READ_EDGE = 2000

    /** How far a card's shape in the photo may be off: cut out already, or seen from the side. */
    private const val SAME = 0.04f
    private const val LEANING = 0.25f

    /**
     * Keeps [photo] as [to], upright and without what the camera wrote into it, such as the place.
     * If it doesn't have the card's shape already, the card is where it was [seen], from 0 to 1 of
     * the photo's sides; without that [find] looks for it.
     */
    fun take(photo: File, to: File, type: IdType, chosen: Boolean, seen: Corners? = null, find: (Bitmap) -> Corners?): IdSide {
        val picture = ScanImaging.decodeUpright(photo, KEPT_EDGE) ?: error("This picture can't be read.")
        try {
            FileOutputStream(to).use { check(picture.compress(Bitmap.CompressFormat.JPEG, 95, it)) { "The photo couldn't be kept. The phone may be full." } }
            val whole = Corners.all(picture.width.toFloat(), picture.height.toFloat())
            val corners = if (hasShape(whole, type, SAME)) whole else (seen?.inPixels(whole.width, whole.height) ?: found(picture, find))?.takeIf { hasShape(it, type, LEANING) } ?: whole
            return IdSide(to, picture.width, picture.height, corners, chosen = chosen)
        } catch (e: Throwable) {
            to.delete()
            throw e
        } finally {
            picture.recycle()
        }
    }

    /** The card in a photo that was taken in before; null if it isn't clear where it is. */
    fun find(side: IdSide, find: (Bitmap) -> Corners?): Corners? {
        val picture = ScanImaging.decodeSampled(side.file, FIND_EDGE) ?: return null
        try {
            return find(picture)?.scaled(side.width.toFloat() / picture.width)?.inside(side)
        } finally {
            picture.recycle()
        }
    }

    private const val FIND_EDGE = 1000

    private fun found(picture: Bitmap, find: (Bitmap) -> Corners?): Corners? {
        val scale = FIND_EDGE.toFloat() / maxOf(picture.width, picture.height)
        if (scale >= 1f) return find(picture)
        val small = Bitmap.createScaledBitmap(picture, (picture.width * scale).roundToInt().coerceAtLeast(1), (picture.height * scale).roundToInt().coerceAtLeast(1), true)
        try {
            return find(small)?.scaled(picture.width.toFloat() / small.width)
        } finally {
            small.recycle()
        }
    }

    private fun Corners.inside(side: IdSide) = Corners.of(all.map { it.copy(it.x.coerceIn(0f, side.width.toFloat()), it.y.coerceIn(0f, side.height.toFloat())) })

    private fun hasShape(corners: Corners, type: IdType, off: Float): Boolean {
        val ratio = maxOf(corners.width, corners.height) / minOf(corners.width, corners.height).coerceAtLeast(1f)
        return IdPapers.isNear(ratio, maxOf(type.width, type.height) / minOf(type.width, type.height), off)
    }

    /**
     * The card cut out of its photo and stretched to [width] x [height] pixels, filtered. Corners
     * with a [radius], in pixels, are white outside.
     */
    fun card(side: IdSide, width: Int, height: Int, filter: DocFilter.Mode = DocFilter.Mode.ORIGINAL, radius: Float = 0f): Bitmap {
        val (cutW, cutH) = side.cut
        // Twice the size and then halved, where the photo has enough: small print stays readable.
        val twice = if (minOf(cutW.toFloat() / width, cutH.toFloat() / height) >= 1.5f) 2 else 1
        val need = minOf(1f, maxOf(width * twice / cutW.toFloat(), height * twice / cutH.toFloat()))
        val photo = ScanImaging.decodeSampled(side.file, (maxOf(side.width, side.height) * need).roundToInt().coerceAtLeast(1)) ?: error("A photo is gone. Take it again.")
        val turned = side.turn % 180 != 0
        val (w, h) = if (turned) height to width else width to height
        var picture = photo.straightened(side.corners.scaled(photo.width / side.width.toFloat()), w * twice, h * twice).also { photo.recycle() }
        fun next(make: (Bitmap) -> Bitmap) {
            val old = picture
            picture = make(old)
            if (picture !== old) old.recycle()
        }
        if (twice > 1) next { Bitmap.createScaledBitmap(it, w, h, true) }
        if (side.turn != 0) next { Bitmap.createBitmap(it, 0, 0, w, h, Matrix().apply { postRotate(side.turn.toFloat()) }, true) }
        if (filter != DocFilter.Mode.ORIGINAL) next { ScanImaging.filtered(it, Look(filter)) }
        if (radius > 0) next { rounded(it, radius) }
        return picture
    }

    private fun rounded(picture: Bitmap, radius: Float): Bitmap {
        val out = Bitmap.createBitmap(picture.width, picture.height, Bitmap.Config.ARGB_8888)
        out.eraseColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = BitmapShader(picture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
        Canvas(out).drawRoundRect(0f, 0f, picture.width.toFloat(), picture.height.toFloat(), radius, radius, paint)
        return out
    }

    /** One side as it looks on the page, at [dpi]. As a page of its own (Original) it keeps its corners. */
    fun onPage(side: IdSide, place: Place, look: IdLook, dpi: Int): Bitmap =
        card(side, (place.width * dpi).roundToInt(), (place.height * dpi).roundToInt(), look.filter, if (look.rounded && look.paper != IdPaper.ORIGINAL) look.type.radius * dpi else 0f)

    /** The text on a side, for [PdfWriter]; read from its colours, whatever the filter. */
    fun read(side: IdSide, read: (Bitmap) -> PageText): PageText {
        val (w, h) = side.cut
        val scale = minOf(1f, READ_EDGE / maxOf(w, h).toFloat())
        val picture = card(side, (w * scale).roundToInt().coerceAtLeast(1), (h * scale).roundToInt().coerceAtLeast(1))
        try {
            return read(picture)
        } finally {
            picture.recycle()
        }
    }

    /**
     * Writes a page for each of [pages], which are one side or two. [textOf] gives a side's text,
     * measured on its own picture. [quality] is for the pictures' JPEG, [work] a folder for them.
     */
    fun writePdf(pages: List<List<IdSide>>, look: IdLook, quality: Int, out: File, work: File, textOf: (IdSide) -> PageText?) {
        val parts = mutableListOf<File>()
        try {
            FileOutputStream(out).use { stream ->
                PdfWriter(stream, realSize = true).use { pdf ->
                    for (sides in pages) {
                        val layout = idLayout(look.type, look.paper, sides.map { it.isWide }, sides.first().shape)
                        val words = mutableListOf<TextLine>()
                        val placed = sides.zip(layout.places) { side, place ->
                            val picture = if (look.paper == IdPaper.ORIGINAL) side.cut.let { (w, h) -> card(side, w, h, look.filter) } else onPage(side, place, look, ID_DPI)
                            val jpeg = File.createTempFile("part", ".jpg", work).also { parts += it }
                            try {
                                FileOutputStream(jpeg).use { check(picture.compress(Bitmap.CompressFormat.JPEG, quality, it)) { "The page couldn't be made. The phone may be full." } }
                            } finally {
                                picture.recycle()
                            }
                            textOf(side)?.takeIf { it.width > 0 && it.height > 0 }?.let { text ->
                                val x = place.width * POINTS / text.width
                                val y = place.height * POINTS / text.height
                                words += text.lines.map { it.copy(left = place.left * POINTS + it.left * x, top = place.top * POINTS + it.top * y, right = place.left * POINTS + it.right * x, bottom = place.top * POINTS + it.bottom * y) }
                            }
                            val info = JpegInfo.read(jpeg) ?: error("The page couldn't be made. The phone may be full.")
                            PdfWriter.Placed(PdfWriter.Image.Jpeg(jpeg, info), place.left * POINTS, place.top * POINTS, place.width * POINTS, place.height * POINTS)
                        }
                        pdf.addPage(layout.width * POINTS, layout.height * POINTS, placed, words)
                        parts.forEach { it.delete() }
                        parts.clear()
                    }
                    pdf.finish()
                }
            }
        } catch (e: Throwable) {
            out.delete()
            throw e
        } finally {
            parts.forEach { it.delete() }
        }
    }

    private const val POINTS = 72f
}
