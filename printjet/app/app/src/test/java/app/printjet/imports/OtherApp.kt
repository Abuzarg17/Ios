package app.printjet.imports

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.CountDownLatch
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.robolectric.Robolectric

/** Another app that hands out files: what it calls them, their type and size are up to it, as on a phone. */
class OtherApp : ContentProvider() {

    private class Given(val name: String?, val type: String?, val size: Long?, val file: File?)

    private val given = mutableListOf<Given>()

    /** Until this is counted down, files that are asked for don't come: a slow cloud drive. */
    @Volatile
    var slow = CountDownLatch(0)

    /** Hands out [bytes]; null: the app says there is a file, but doesn't give it. */
    fun give(name: String?, bytes: ByteArray?, type: String? = null, size: Long? = bytes?.size?.toLong()): Uri {
        val file = bytes?.let { File.createTempFile("given", null, context!!.filesDir).apply { writeBytes(it) } }
        given += Given(name, type, size, file)
        return Uri.parse("content://$AUTHORITY/${given.size - 1}")
    }

    private fun of(uri: Uri) = given[uri.lastPathSegment!!.toInt()]

    override fun onCreate() = true
    override fun getType(uri: Uri) = of(uri).type
    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor =
        MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply { of(uri).let { addRow(arrayOf(it.name, it.size)) } }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        slow.await()
        return ParcelFileDescriptor.open(of(uri).file ?: throw FileNotFoundException(), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0

    companion object {
        const val AUTHORITY = "org.example.files"
        fun start(): OtherApp = Robolectric.setupContentProvider(OtherApp::class.java, AUTHORITY)
    }
}

// Made-up files.

/** A photo of a sheet held a little askew on a table, 900 x 1200, and a photo of a rug. */
fun photoOf(table: Int, sheet: Int, corners: List<Pair<Float, Float>>): ByteArray {
    val b = Bitmap.createBitmap(900, 1200, Bitmap.Config.ARGB_8888).apply { eraseColor(table) }
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = sheet }
    Canvas(b).drawPath(Path().apply { corners.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(x, y) else lineTo(x, y) }; close() }, paint)
    return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray()
}

fun picture(color: Int = Color.RED, width: Int = 60, height: Int = 80, format: Bitmap.CompressFormat = Bitmap.CompressFormat.JPEG): ByteArray {
    val b = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
    return ByteArrayOutputStream().also { b.compress(format, 95, it) }.toByteArray()
}

fun zip(vararg entries: Pair<String, String>): ByteArray = ByteArrayOutputStream().also { out ->
    ZipOutputStream(out).use { z -> for ((name, text) in entries) { z.putNextEntry(ZipEntry(name)); z.write(text.toByteArray()); z.closeEntry() } }
}.toByteArray()
