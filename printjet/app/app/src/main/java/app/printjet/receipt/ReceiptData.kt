package app.printjet.receipt

import app.printjet.files.Doc
import app.printjet.files.Library
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** A page (from 0) that was read: its data, or null if there is no receipt on it. */
data class ReadPage(val page: Int, val receipt: Receipt?)

/**
 * The data of the receipts in a document of My files, kept in its side folder. It belongs to the
 * pages: it is copied with the document, stays when that gets a new file, and goes along when
 * pages go elsewhere ([follow]).
 */
object ReceiptData {

    private fun fileIn(side: File) = File(side, "receipt.json")

    /**
     * Whether this is a document with receipts: the Receipts tool made it, read or not, or found
     * one in it. Quick enough for a menu.
     */
    fun has(library: Library, doc: Doc): Boolean = fileIn(library.side(doc)).isFile

    /** What was read from [doc] before, in page order; empty if nothing was. Blocking. */
    fun known(library: Library, doc: Doc): List<ReadPage> = read(library.side(doc))

    private fun read(side: File): List<ReadPage> = runCatching {
        val a = JSONObject(fileIn(side).readText()).getJSONArray("pages")
        (0 until a.length()).map { a.getJSONObject(it) }.map { ReadPage(it.getInt("page"), it.optJSONObject("receipt")?.let(Receipt::of)) }.sortedBy { it.page }
    }.getOrDefault(emptyList())

    /** Marks a document that is about to be made as one with receipts, none of them read yet. Blocking. */
    internal fun begin(side: File) = write(side, emptyList())

    /** Keeps [pages] with [doc], unless no receipt was found and it isn't known as one with receipts. Blocking; throws a sentence for the user. */
    fun keep(library: Library, doc: Doc, pages: List<ReadPage>) {
        check(library.tree[doc.id] != null) { "This document is gone from My files, so its data can't be kept." }
        check(library.tree[doc.id]?.changed == doc.changed) { "“${doc.name}” was changed after you opened it here, so its data can't be kept. Open it again." }
        if (has(library, doc) || pages.any { it.receipt != null }) write(library.side(doc), pages)
    }

    /**
     * Takes the data along from one side folder to another. [pages] says for each page beside [to]
     * which one beside [from] it is, null for one from elsewhere; if it isn't said they are the
     * same ones, unless [to] has data of its own. What is there already stays. A document that no
     * receipt goes along to doesn't become one with receipts by this. Blocking.
     */
    internal fun follow(from: File, to: File, pages: List<Int?>?) {
        if (!fileIn(from).isFile) return
        val own = fileIn(to).isFile
        val old = read(from)
        if (pages == null) {
            if (!own) write(to, old)
            return
        }
        val receipts = old.filter { it.receipt != null }.map { it.page }
        // None at all: it is from the Receipts tool, so any page may be one that isn't read yet.
        if (!own && pages.none { it != null && (receipts.isEmpty() || it in receipts) }) return
        val new = pages.mapIndexedNotNull { i, was -> old.firstOrNull { it.page == was }?.copy(page = i) }
        write(to, (read(to) + new).distinctBy { it.page }.sortedBy { it.page })
    }

    /** The same for pages of the document [from] that are in [to] now. If there is a newer version of [from] by now, its data belongs to other pages. */
    suspend fun follow(library: Library, from: Doc, to: Doc, pages: List<Int?>?) {
        if (library.tree[from.id]?.changed == from.changed && has(library, from) && (pages != null || isSame(from.pages, to.pages))) library.beside(to) { follow(library.side(from), it, pages) }
    }

    /** Whether a file with [new] pages has those of one with [old], if nobody says anything else. 0: a password hides how many there are. */
    internal fun isSame(old: Int, new: Int) = old == new || old == 0 || new == 0

    /** What was there stays until the new one is whole. Throws a sentence for the user. */
    private fun write(side: File, pages: List<ReadPage>) {
        val part = File(side, "receipt.json.part")
        val kept = runCatching {
            side.mkdirs()
            part.writeText(json(pages))
            part.renameTo(fileIn(side))
        }.getOrDefault(false)
        if (!kept) part.delete()
        check(kept) { "The data couldn't be kept. The phone may be full." }
    }

    private fun json(pages: List<ReadPage>) = JSONObject()
        .put("pages", JSONArray(pages.map { JSONObject().put("page", it.page).put("receipt", it.receipt?.toJson()) })).toString()
}
