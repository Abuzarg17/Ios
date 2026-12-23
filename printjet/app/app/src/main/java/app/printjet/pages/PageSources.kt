package app.printjet.pages

import android.content.Context
import android.graphics.Bitmap
import app.printjet.pdftools.PdfPictures
import app.printjet.scan.Corners
import app.printjet.scan.JpegInfo
import app.printjet.scan.PdfWriter
import app.printjet.scan.PictureQuality
import app.printjet.scan.ScanImaging
import app.printjet.scan.straightened
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import java.io.File
import java.io.FileOutputStream

/** New pages, each a PDF of its own until the document is written. Blocking: call off the main thread. */
object PageSources {

    /** The long edge of a page made of a picture: 300 dots an inch on A4. */
    private const val EDGE = 3508

    /** An upright white page. */
    fun blank(size: PageSize, out: File): Part {
        PDDocument(MemoryUsageSetting.setupMainMemoryOnly()).use { doc ->
            doc.addPage(PDPage(PDRectangle(size.width, size.height)))
            doc.save(out)
        }
        return Part(out, 0, size.width, size.height)
    }

    /** A page of a picture, in the picture's own shape and as large as fits on A4. */
    fun picture(context: Context, file: File, out: File): Part {
        val turn = ScanImaging.exifRotation(file)
        val info = JpegInfo.read(file)
        // A picture that is small enough goes in as it is.
        if (info != null && maxOf(info.width, info.height) <= EDGE * 1.2f) return write(file, info, turn, out)
        val picture = ScanImaging.decodeSampled(file, EDGE) ?: error("This picture can't be read.")
        return write(context, picture, turn, null, out)
    }

    /** What lies between [corners] on [part], straightened, as a picture on a page of the same size as there. */
    fun straightened(context: Context, part: Part, corners: Corners, out: File): Part {
        val dots = minOf(300f / 72, EDGE / maxOf(part.width, part.height))
        val page = PdfPictures.use(part.file) { it.draw(part.index, dots) }
        val picture = try {
            page.straightened(corners.scaled(dots))
        } finally {
            page.recycle()
        }
        return write(context, picture, 0, corners.width to corners.height, out)
    }

    private fun write(context: Context, picture: Bitmap, turn: Int, size: Pair<Float, Float>?, out: File): Part {
        val jpeg = File(out.path + ".jpg")
        try {
            FileOutputStream(jpeg).use { picture.compress(Bitmap.CompressFormat.JPEG, PictureQuality.chosen(context).jpeg, it) }
            return write(jpeg, checkNotNull(JpegInfo.read(jpeg)) { "This picture can't be used." }, turn, out, size)
        } finally {
            picture.recycle()
            jpeg.delete()
        }
    }

    private fun write(jpeg: File, info: JpegInfo, turn: Int, out: File, size: Pair<Float, Float>? = null): Part {
        val (w, h) = if (turn % 180 == 0) info.width.toFloat() to info.height.toFloat() else info.height.toFloat() to info.width.toFloat()
        val (pw, ph) = size ?: PageSize.A4.like(w, h).let { (a, b) -> minOf(a / w, b / h) }.let { w * it to h * it }
        FileOutputStream(out).use { o ->
            PdfWriter(o).use { pdf ->
                pdf.addPage(pw, ph, PdfWriter.Image.Jpeg(jpeg, info), turn)
                pdf.finish()
            }
        }
        return Part(out, 0, pw, ph)
    }
}
