package app.printjet.pdftools

import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDSignatureField

/** What a PDF has besides its pages, and a tool can't take along: it is told before that goes. */
data class PdfTraits(
    /** It carries a digital signature, which holds only for the file as it was signed. */
    val signed: Boolean = false,
    /** Other files are in it, or hang on its pages. */
    val files: Boolean = false,
    /** The pages (from 0) with fields to fill in, and those with comments. */
    val fields: Set<Int> = emptySet(),
    val comments: Set<Int> = emptySet()
) {
    companion object {
        const val SIGNED = "This PDF is digitally signed. That can't hold for a changed copy, so the copy has no digital signature."

        /** What goes when a changed file takes the place of its document: its signature, its attached [files], what makes it a scan, and that what was added in Edit PDF can be changed. Null if nothing does. */
        fun lost(signed: Boolean, files: Boolean = false, scanned: Boolean = false, edited: Boolean = false): String? = listOfNotNull(
            "Its digital signature is lost.".takeIf { signed },
            "The files attached to it are left out.".takeIf { files },
            "The pages of this scan can't be cropped, turned or filtered again after that.".takeIf { scanned },
            "What was added with Edit PDF can't be changed any more.".takeIf { edited }
        ).takeIf { it.isNotEmpty() }?.joinToString(" ", postfix = " Save as a new file to keep both.")

        /** Blocking. What can't be read isn't told. */
        internal fun of(doc: PDDocument): PdfTraits = runCatching {
            var files = doc.documentCatalog.cosObject.let { it.containsKey(AF) || (it.getDictionaryObject(COSName.NAMES) as? COSDictionary)?.getDictionaryObject(COSName.EMBEDDED_FILES) != null }
            val fields = mutableSetOf<Int>()
            val comments = mutableSetOf<Int>()
            doc.pages.forEachIndexed { n, page ->
                if (page.cosObject.containsKey(AF)) files = true
                for (note in page.cosObject.notes()) when (note.getNameAsString(COSName.SUBTYPE)) {
                    null, "Link", "Popup" -> Unit
                    "Widget" -> fields += n
                    else -> {
                        comments += n
                        if (note.isFile()) files = true
                    }
                }
            }
            PdfTraits(doc.isSigned(), files, fields, comments)
        }.getOrDefault(PdfTraits())
    }
}

/** Files that belong to a page or to the whole document. */
internal val AF: COSName = COSName.getPDFName("AF")

/** What hangs on this page: fields, links, comments. */
internal fun COSDictionary.notes(): List<COSDictionary> = (getDictionaryObject(COSName.ANNOTS) as? COSArray)?.let { all -> (0 until all.size()).mapNotNull { all.getObject(it) as? COSDictionary } }.orEmpty()

/** A file that hangs on a page, to be opened with a tap. */
internal fun COSDictionary.isFile() = getNameAsString(COSName.SUBTYPE) == "FileAttachment"

/** Its form as it is: asked for in the usual way, PdfBox writes the text of every field anew if the form leaves that to the reader. */
internal val PDDocument.form: PDAcroForm? get() = documentCatalog.getAcroForm(null)

private fun PDDocument.signatures(): List<PDSignatureField> = form?.fieldTree?.filterIsInstance<PDSignatureField>().orEmpty().filter { it.cosObject.value() != null }

private fun COSDictionary.value(): COSBase? = getDictionaryObject(COSName.V)

/** Whether it carries a digital signature. */
internal fun PDDocument.isSigned(): Boolean = signatures().isNotEmpty()

/** For a changed file. What a signature looks like stays on the page; that it is one goes, or readers would warn that the file was tampered with. */
internal fun PDDocument.dropSignatures() {
    val all = signatures()
    if (all.isEmpty()) return
    all.forEach { it.cosObject.removeItem(COSName.V) }
    form?.let {
        it.isSignaturesExist = false
        it.isAppendOnly = false
    }
    documentCatalog.cosObject.removeItem(COSName.getPDFName("Perms"))
}
