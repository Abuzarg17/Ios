package app.printjet.scan

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.core.content.FileProvider
import app.printjet.eco.Eco
import app.printjet.files.DocNames
import app.printjet.imports.Entry
import java.io.File
import java.io.FileInputStream
import java.io.IOException

/**
 * Hands files to other apps (Share) and to the place the user picked (Save). Their pages count as
 * paper saved (eco/Eco.kt); `paper` is false for a picture that stands for no page.
 */
object ScanFiles {

    /** The address under which another app reads [f]. */
    fun uriFor(context: Context, f: File): Uri {
        DocNames.wentOut(context, f)
        return FileProvider.getUriForFile(context, "${context.packageName}.updates", f)
    }

    /** Opens the share sheet for [files] (all of one [mime] type). */
    fun share(context: Context, files: List<File>, mime: String, paper: Boolean = true) {
        if (files.isEmpty()) return
        val uris = files.map { uriFor(context, it) }
        val send = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        }
        send.type = mime
        send.putExtra(Intent.EXTRA_SUBJECT, files[0].nameWithoutExtension)
        val clip = ClipData.newUri(context.contentResolver, files[0].name, uris[0])
        uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
        send.clipData = clip
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val chooser = Intent.createChooser(send, null, if (paper) Eco.whenShared(context, files) else null)
        // To print there is Print; and what is printed saves no paper.
        chooser.putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, Entry.components(context))
        context.startActivity(chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }

    /** Copies [file] to a document the user created with the system file picker; no half one stays there. Blocking. */
    fun copyTo(context: Context, file: File, target: Uri, paper: Boolean = true) {
        val out = context.contentResolver.openOutputStream(target, "wt") ?: error("Couldn't write the file.")
        try {
            out.use { o -> FileInputStream(file).use { it.copyTo(o) } }
        } catch (e: Exception) {
            delete(context, target)
            throw e
        }
        DocNames.wentOut(context, file)
        if (paper) Eco.countFiles(context, listOf(file))
    }

    /** Takes away a document that the system file picker made for a file that never came. One with something in it was there before, and stays. Blocking. */
    fun discard(context: Context, target: Uri) {
        val size = runCatching { context.contentResolver.openFileDescriptor(target, "r")?.use { it.statSize } }.getOrNull()
        if (size == 0L) delete(context, target)
    }

    private fun delete(context: Context, target: Uri) {
        runCatching { DocumentsContract.deleteDocument(context.contentResolver, target) }.onFailure { Log.w("PrintJet", "unfinished file not deleted: ${it.javaClass.simpleName}") }
    }

    /**
     * Writes [files] into a folder the user picked. [next] is called before each and may throw to stop. Those
     * written before one that fails stay, no half one does, and the reason says how many there are. Blocking.
     */
    fun copyToFolder(context: Context, files: List<File>, tree: Uri, mime: String, next: () -> Unit = {}) {
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        files.forEachIndexed { n, f ->
            next()
            try {
                val doc = DocumentsContract.createDocument(context.contentResolver, parent, mime, f.name) ?: throw IOException("not created")
                copyTo(context, f, doc)
            } catch (e: Exception) {
                Log.w("PrintJet", "file ${n + 1} of ${files.size} not saved: ${e.javaClass.simpleName}")
                val there = if (n == 0) "None of the ${files.size} files was saved." else "Only the first $n of ${files.size} files were saved."
                throw IllegalStateException("$there There may be no room left in that folder, or PrintJet may not write there.", e)
            }
        }
    }
}
