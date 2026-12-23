package app.printjet.pdftools

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.SizeF
import java.io.Closeable
import java.io.File

/** An open PDF, to draw its pages from. Blocking, and one thread at a time. Pages count from 0. */
interface PdfPages : Closeable {
    val count: Int

    /** A page's size as it is shown (turned pages turned), in points. */
    fun size(page: Int): SizeF

    /** A page on white, [scale] pixels per point: 300f / 72 is 300 dpi. */
    fun draw(page: Int, scale: Float): Bitmap

    /**
     * A part of a page, for looking at it closely: [width] x [height] pixels from [left], [top]
     * of what [draw] gives at this [scale], which would be too big as a whole.
     */
    fun part(page: Int, scale: Float, left: Int, top: Int, width: Int, height: Int): Bitmap =
        Bitmap.createBitmap(draw(page, scale), left, top, width, height)
}

/** A page on white, with a long edge of [edge] pixels. */
fun PdfPages.fit(page: Int, edge: Int): Bitmap = size(page).let { draw(page, edge / maxOf(it.width, it.height)) }

/**
 * Pictures of a PDF's pages, by Android's own renderer. It doesn't open a PDF with a password
 * (SecurityException) or a damaged one (IOException).
 */
object PdfPictures {

    /** Replaced in tests: Android's renderer isn't there. */
    internal var opener: (File) -> PdfPages = ::AndroidPages

    fun open(file: File): PdfPages = opener(file)

    fun <T> use(file: File, block: (PdfPages) -> T): T = open(file).use(block)
}

private class AndroidPages(file: File) : PdfPages {

    private val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer = runCatching { PdfRenderer(fd) }.getOrElse {
        fd.close()
        throw it
    }

    override val count: Int get() = renderer.pageCount

    override fun size(page: Int): SizeF = renderer.openPage(page).use { SizeF(it.width.toFloat(), it.height.toFloat()) }

    override fun draw(page: Int, scale: Float): Bitmap = renderer.openPage(page).use { p ->
        val picture = Bitmap.createBitmap((p.width * scale).toInt().coerceAtLeast(1), (p.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        picture.eraseColor(Color.WHITE)
        p.render(picture, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        picture
    }

    override fun part(page: Int, scale: Float, left: Int, top: Int, width: Int, height: Int): Bitmap = renderer.openPage(page).use { p ->
        val picture = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        picture.eraseColor(Color.WHITE)
        val place = Matrix().apply { setScale(scale, scale); postTranslate(-left.toFloat(), -top.toFloat()) }
        p.render(picture, null, place, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        picture
    }

    override fun close() = renderer.close()
}
