package app.printjet.files

import app.printjet.markup.MarkupModel
import java.io.File

/** What a document of My files loses, beside its password, when its file is written anew: a sentence for each. Asked about before that is done. */
internal object Losses {

    /** [signed]: see PdfTools.isSigned. */
    fun of(library: Library, doc: Doc, signed: Boolean): List<String> = listOfNotNull(signature(doc).takeIf { signed }, objects(doc).takeIf { MarkupModel.isKept(library.side(doc)) })

    private fun signature(doc: Doc) = "“${doc.name}” is digitally signed. The signature won't be valid any more."

    private fun objects(doc: Doc) = "What was added to “${doc.name}” with Edit PDF stays, but can't be changed any more."
}
