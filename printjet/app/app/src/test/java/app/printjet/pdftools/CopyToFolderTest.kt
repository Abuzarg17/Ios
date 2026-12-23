package app.printjet.pdftools

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import androidx.test.core.app.ApplicationProvider
import app.printjet.scan.ScanFiles
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Several new files saved into a folder of the phone: none is left half made, and the reason says how many are there. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CopyToFolderTest {

    /** A folder of the phone with room for [room] files. */
    class PhoneFolder : ContentProvider() {
        val names = linkedMapOf<String, File>()
        var room = Int.MAX_VALUE
        private var made = 0

        override fun onCreate() = true

        @Suppress("DEPRECATION")
        override fun call(authority: String, method: String, arg: String?, extras: Bundle?): Bundle? = call(method, arg, extras)

        @Suppress("DEPRECATION")
        override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
            val uri = extras!!.getParcelable<Uri>("uri")!!
            when (method) {
                "android:createDocument" -> {
                    val name = extras.getString(DocumentsContract.Document.COLUMN_DISPLAY_NAME)!!
                    names[name] = if (made++ < room) File(context!!.filesDir, "there-$name") else File("/dev/full")
                    return Bundle().apply { putParcelable("uri", DocumentsContract.buildDocumentUriUsingTree(uri, name)) }
                }
                "android:deleteDocument" -> names.remove(DocumentsContract.getDocumentId(uri))
            }
            return Bundle()
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
            ParcelFileDescriptor.open(names[DocumentsContract.getDocumentId(uri)]!!, ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE)

        override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = null
        override fun getType(uri: Uri) = "application/pdf"
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
    }

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val folder = Robolectric.setupContentProvider(PhoneFolder::class.java, "org.example.phone")
    private val tree = DocumentsContract.buildTreeDocumentUri("org.example.phone", "root")
    private val files = (1..5).map { n -> File(app.filesDir, "$n.pdf").apply { writeText("file $n") } }

    private fun copy(next: () -> Unit = {}) = ScanFiles.copyToFolder(app, files, tree, "application/pdf", next)

    @Test
    fun allOfThemAreWritten() {
        copy()
        assertEquals(files.map { it.name }, folder.names.keys.toList())
        assertArrayEquals(files[4].readBytes(), folder.names["5.pdf"]!!.readBytes())
    }

    @Test
    fun whenTheFolderIsFullNoHalfFileStaysAndTheReasonSaysHowManyAreThere() {
        folder.room = 3
        val e = assertThrows(IllegalStateException::class.java) { copy() }
        assertEquals(listOf("1.pdf", "2.pdf", "3.pdf"), folder.names.keys.toList())
        assertEquals("Only the first 3 of 5 files were saved. There may be no room left in that folder, or PrintJet may not write there.", e.message)
        folder.room = 0
        assertEquals("None of the 5 files was saved.", assertThrows(IllegalStateException::class.java) { copy() }.message!!.substringBefore(" There"))
    }

    @Test
    fun leavingStopsItBetweenTwoFiles() {
        var n = 0
        assertThrows(InterruptedException::class.java) { copy { if (n++ == 2) throw InterruptedException() } }
        assertEquals(2, folder.names.size)
    }
}
