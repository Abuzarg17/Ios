package app.printjet.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import app.printjet.files.Doc
import app.printjet.files.FilePrefs
import app.printjet.files.FilesModel
import app.printjet.pages.EditPage
import app.printjet.pages.PageFile
import app.printjet.pages.PagesEdit
import app.printjet.pdftools.LockedPdfException
import app.printjet.pdftools.PdfTools
import app.printjet.receipt.ReceiptData
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

// Move and Copy onto a PDF: the pages go to its end.

/** Asks before the pages of [docs] are added to [to], and says what that changes. */
@Composable
internal fun AddPagesDialog(docs: List<Doc>, to: Doc, copy: Boolean, onAdd: () -> Unit, onDismiss: () -> Unit) {
    val one = docs.size == 1
    val lock = docs.firstOrNull { it.lock != null }?.takeIf { to.lock == null }
    val text = listOfNotNull(
        if (copy) null else if (one) "“${docs[0].name}” is then deleted." else "The ${docs.size} documents are then deleted.",
        "“${to.name}” becomes an ordinary PDF: its pages can't be cropped or filtered as a scan any more.".takeIf { to.scanned },
        lock?.let { "It gets the PIN of “${it.name}”." }
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add the pages to the end of “${to.name}”?") },
        text = if (text.isEmpty()) null else { { Text(text.joinToString(" ")) } },
        confirmButton = { TextButton(onClick = onAdd) { Text("Add") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/**
 * Adds the pages of the PDFs [docs] to the end of [to], which keeps its bookmarks, page numbers
 * and watermark and puts them on the new pages too. The data of receipts comes along. With [move]
 * the documents go, into the bin if it is on, once the pages are safely there. Can be cancelled
 * until then.
 */
internal suspend fun FilesModel.addPages(docs: List<Doc>, to: Doc, move: Boolean) {
    // As they were when their pages were taken.
    val taken = mutableMapOf<String, Doc>()
    withContext(Dispatchers.IO) {
        PdfTools.init(getApplication())
        // What PrintJet was closed over goes too.
        val dir = File(getApplication<android.app.Application>().cacheDir, "add-pages").apply { deleteRecursively(); mkdirs() }
        try {
            var id = 0L
            fun read(doc: Doc, name: String): Pair<File, PageFile.Found> {
                ensureActive()
                val now = checkNotNull(library.tree[doc.id]) { "“${doc.name}” is gone." }
                taken[now.id] = now
                val file = File(dir, "$name.pdf")
                try {
                    PdfTools.unlock(library.fileOf(now), file)
                } catch (_: LockedPdfException) {
                    error("“${now.name}” has a password. Remove it first.")
                }
                return file to PageFile.read(file)
            }
            val (base, there) = read(to, "to")
            val more = docs.mapIndexed { i, d -> read(d, "$i").second }
            val pages = (listOf(there) + more).flatMap { f -> f.parts.mapIndexed { i, p -> EditPage(++id, p, back = f.backs[i]) } }
            ensureActive()
            val out = File(dir, "out.pdf")
            PageFile.write(getApplication(), PagesEdit(base, pages, there.numbering, there.footer, there.mark), out)
            ensureActive()
            val lock = docs.firstNotNullOfOrNull { library.tree[it.id]?.lock }
            val new = checkNotNull(library.replace(to.id, out, null, there.parts.indices.toList(), emptySet(), taken.getValue(to.id).changed) { it.copy(lock = it.lock ?: lock) }) { "“${to.name}” is gone." }
            var at = there.parts.size
            for ((doc, found) in docs.zip(more)) {
                ReceiptData.follow(library, taken.getValue(doc.id), new, List(at) { null } + found.parts.indices)
                at += found.parts.size
            }
        } finally {
            dir.deleteRecursively()
        }
    }
    if (!move) return
    val ids = docs.map { it.id }
    if (FilePrefs.bin(getApplication())) {
        leave(ids)
        library.bin(ids)
    } else erase(ids)
}
