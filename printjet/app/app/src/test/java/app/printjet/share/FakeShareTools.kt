package app.printjet.share

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import app.printjet.compress.Level
import app.printjet.compress.NotSmallerException
import app.printjet.convert.Format
import app.printjet.files.Kind
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.PdfTools
import app.printjet.zip.Packed
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentInformation
import com.tom_roush.pdfbox.pdmodel.PDPage
import java.io.File
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.EncryptionMethod

/** Stands in for Convert, Compress and ZIP: simple files of the right types, and a list of what was asked for. */
internal class FakeShareTools : ShareTools {
    val asked = mutableListOf<String>()
    var before: suspend () -> Unit = {}

    /** The names of PDFs that don't get smaller. */
    var smallest = emptySet<String>()

    override fun formats(extension: String): List<Format> = when (Kind.of(extension)) {
        Kind.PDF -> listOf(Format.JPG, Format.WORD, Format.EXCEL, Format.TEXT, Format.SLIDES)
        Kind.PICTURE -> listOf(Format.PDF, Format.WORD, Format.EXCEL, Format.TEXT, Format.SLIDES)
        Kind.WORD, Kind.EXCEL, Kind.SLIDES -> listOf(Format.PDF, Format.JPG)
        Kind.TEXT -> listOf(Format.PDF)
        else -> emptyList()
    }

    /** What a converted file lacks. */
    var notes = emptyList<String>()

    override suspend fun convert(context: Context, file: File, to: Format, dir: File, name: String, onNotes: (List<String>) -> Unit, onProgress: (Float) -> Unit): List<File> {
        before()
        if (notes.isNotEmpty()) onNotes(notes)
        asked += "${file.extension} to $to"
        onProgress(1f)
        return when (to) {
            Format.PDF -> listOf(pdf(File(dir, "$name.pdf"), 1))
            Format.JPG -> PdfPictures.use(file) { it.count }.let { n -> (1..n).map { picture(File(dir, if (n == 1) "$name.jpg" else "${name}_$it.jpg")) } }
            else -> listOf(File(dir, "$name.${to.extension}").apply { writeText("Words of $name") })
        }
    }

    /** A fifth, a half, three quarters smaller. */
    override suspend fun estimate(context: Context, file: File, level: Level, scan: Boolean) = file.length() * listOf(80, 50, 25)[level.ordinal] / 100

    override suspend fun compress(context: Context, file: File, level: Level, out: File, scan: Boolean, onPage: (Int, Int) -> Unit) {
        asked += "compress $level${if (scan) " scan" else ""}"
        if (file.nameWithoutExtension in smallest) throw NotSmallerException()
        // Still a PDF, and smaller.
        PdfTools.init(context)
        PDDocument.load(file).use { d ->
            d.documentInformation = PDDocumentInformation()
            d.save(out)
        }
    }

    override suspend fun pack(files: List<Packed>, out: File, password: String?, onProgress: (Float) -> Unit) {
        asked += "pack"
        ZipFile(out, password?.toCharArray()).use { z ->
            for (f in files) z.addFile(f.file, ZipParameters().apply {
                fileNameInZip = f.path
                if (password != null) { isEncryptFiles = true; encryptionMethod = EncryptionMethod.AES }
            })
        }
    }

    companion object {
        fun pdf(to: File, pages: Int): File {
            PdfTools.init(ApplicationProvider.getApplicationContext<Application>())
            PDDocument().use { d ->
                repeat(pages) { d.addPage(PDPage()) }
                d.documentInformation.title = "Something that makes the file longer than it has to be. ".repeat(20)
                d.save(to)
            }
            return to
        }

        /** In one colour: quick, however big it is. */
        fun plain(to: File, width: Int, height: Int): File {
            val b = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565).apply { eraseColor(Color.LTGRAY) }
            to.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            b.recycle()
            return to
        }

        fun picture(to: File, width: Int = 200, height: Int = 100): File {
            val b = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.LTGRAY) }
            for (i in 0 until width * height) b.setPixel(i % width, i / width, (i * 7919) or 0xFF000000.toInt())
            to.outputStream().use { b.compress(if (to.extension == "png") Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 95, it) }
            return to
        }
    }
}

/** Android's gallery and Downloads, or another app's files: what is put in, by its name and folder. */
class FakeMedia : ContentProvider() {
    val entries = linkedMapOf<Uri, ContentValues>()
    val folder get() = File(context!!.filesDir, "media").apply { mkdirs() }
    fun fileOf(uri: Uri) = File(folder, uri.lastPathSegment!!)

    /** Fails when a file of this name is written. */
    var refuses: String? = null

    /** What it says its files are. */
    var type: String? = null

    override fun onCreate() = true
    override fun insert(uri: Uri, values: ContentValues?): Uri =
        uri.buildUpon().appendPath("${entries.size + 1}").build().also { entries[it] = ContentValues(values) }

    override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<String>?): Int = 1.also { entries[uri]!!.putAll(values) }
    override fun delete(uri: Uri, s: String?, a: Array<String>?): Int = if (entries.remove(uri) == null) 0 else 1.also { fileOf(uri).delete() }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (entries[uri]?.getAsString("_display_name").let { it != null && it == refuses }) throw java.io.FileNotFoundException("write failed: ENOSPC (No space left on device)")
        return ParcelFileDescriptor.open(fileOf(uri), ParcelFileDescriptor.parseMode(mode))
    }

    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor =
        MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { entries[uri]?.let { addRow(arrayOf(it.getAsString("_display_name"))) } }

    override fun getType(uri: Uri): String? = type

    /** DocumentsContract.deleteDocument. */
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method == "android:deleteDocument") extras!!.getParcelable<Uri>("uri")!!.let { delete(it, null, null) }
        return null
    }
}
