package app.printjet.pdftools

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNull
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget
import java.io.File
import java.io.RandomAccessFile
import java.util.Collections
import java.util.IdentityHashMap

/** The PDF needs a password, or the one given is wrong ([wrong]). */
class LockedPdfException(val wrong: Boolean) : Exception(if (wrong) "Wrong password." else "This PDF has a password.")

/**
 * Merging, splitting and locking PDFs on the phone, with PdfBox (Apache licence). Big files work
 * from a temporary file, not memory. Blocking: call off the main thread, after [init].
 */
object PdfTools {

    private val memory get() = MemoryUsageSetting.setupTempFileOnly()

    fun init(context: Context) = PDFBoxResourceLoader.init(context.applicationContext)

    /**
     * Copies the PDF [from] to [to] without its password, so the other tools can work on it, and
     * returns its page count. A file whose owner forbids changing its pages is refused, unless
     * [password] is the owner's. For [reading] it is enough that its text may be taken out, and for
     * [printing] that it may be printed. To be read [aloud] it needs no permission: nothing of it is taken out.
     * [look] sees it before anything is changed.
     */
    fun unlock(from: File, to: File, password: String = "", reading: Boolean = false, printing: Boolean = false, aloud: Boolean = false, look: (PDDocument) -> Unit = {}): Int = try {
        PDDocument.load(from, password, memory).use { doc ->
            check(doc.numberOfPages > 0) { "This PDF has no pages." }
            look(doc)
            if (doc.isEncrypted) {
                val may = doc.currentAccessPermission
                val allowed = when {
                    aloud -> true
                    printing -> may.canPrint()
                    reading -> may.canExtractContent()
                    else -> may.canAssembleDocument() && may.canModify()
                }
                check(may.isOwnerPermission || allowed) {
                    "The owner of this PDF doesn't allow ${if (printing) "printing" else if (reading) "copying from" else "changing"} it."
                }
                doc.isAllSecurityToBeRemoved = true
                doc.dropSignatures()
                doc.save(to)
            } else {
                from.copyTo(to, overwrite = true)
            }
            doc.numberOfPages
        }
    } catch (e: InvalidPasswordException) {
        throw LockedPdfException(wrong = password.isNotEmpty())
    }

    /** Whether [file] has a digital signature. False if it can't be opened. */
    fun isSigned(file: File, password: String = ""): Boolean = runCatching { PDDocument.load(file, password, memory).use { isSigned(it, file) } }.getOrDefault(false)

    /** One that is in the place it names itself. In a file that was written anew since it was signed it isn't, and holds no more. */
    private fun isSigned(doc: PDDocument, file: File): Boolean = runCatching {
        doc.signatureDictionaries.any { s ->
            val range = s.byteRange
            range.size == 4 && RandomAccessFile(file, "r").use { f ->
                fun at(n: Int) = f.run { seek(n.toLong()); read().toChar() }
                at(range[0] + range[1]) == '<' && at(range[2] - 1) == '>'
            }
        }
    }.getOrDefault(false)

    /** As [unlock], for a file that only prints: the owner must allow that. */
    fun unlockToPrint(context: Context, from: File, to: File, password: String) {
        init(context)
        try {
            PDDocument.load(from, password, memory).use { doc ->
                check(doc.currentAccessPermission.canPrint()) { "The owner of this PDF doesn't allow printing it." }
                doc.isAllSecurityToBeRemoved = true
                doc.save(to)
            }
        } catch (e: InvalidPasswordException) {
            throw LockedPdfException(wrong = password.isNotEmpty())
        }
    }

    /** All the pages of [files], in order, as one PDF. [next] is called before each file; what it throws stops the work. */
    fun merge(files: List<File>, out: File, next: () -> Unit = {}) {
        require(files.size >= 2) { "Choose at least 2 files." }
        val merger = PDFMergerUtility()
        // They stay open until the new file is written, which may still read from them.
        val open = ArrayList<PDDocument>()
        try {
            PDDocument(memory).use { all ->
                for (file in files) {
                    next()
                    val doc = PDDocument.load(file, memory)
                    open.add(doc)
                    // The merger leaves out a page that doesn't say that it is one; once it was asked for, it does.
                    repeat(doc.numberOfPages) { n -> runCatching { doc.getPage(n) } }
                    merger.appendDocument(all, doc)
                }
                all.save(out)
            }
        } finally {
            open.forEach { runCatching { it.close() } }
        }
    }

    /**
     * Writes one PDF per group of pages (0-based), into [out] (one file for each group). Only the
     * chosen pages go in: whatever leads to the others (links, notes, form fields) is cut, so a
     * page left out can't be dug out of the new file. [next] is called before each file; what it
     * throws stops the work.
     */
    fun extract(from: File, groups: List<List<Int>>, out: List<File>, next: () -> Unit = {}) {
        require(groups.isNotEmpty() && groups.none { it.isEmpty() }) { "Choose at least 1 page." }
        require(groups.size == out.size)
        PDDocument.load(from, memory).use { source ->
            // Which layers show; without it hidden ones would appear.
            val layers = source.documentCatalog.cosObject.getDictionaryObject(COSName.OCPROPERTIES)
            groups.forEachIndexed { i, pages ->
                next()
                PDDocument(memory).use { target ->
                    layers?.let { target.documentCatalog.cosObject.setItem(COSName.OCPROPERTIES, it) }
                    for (n in pages) {
                        val page = target.importPage(source.getPage(n))
                        page.resources = source.getPage(n).resources
                        page.cosObject.removeItem(COSName.B) // article threads run over pages
                        for (a in page.annotations) {
                            if (a is PDAnnotationLink) {
                                a.destination = null
                                if (a.action is PDActionGoTo) a.action = null
                            }
                            if (a is PDAnnotationWidget) a.cosObject.leaveForm()
                            a.setPage(page)
                        }
                    }
                    cutOtherPages(target)
                    target.save(out[i])
                }
            }
        }
    }

    /**
     * A form field's box on its own: it takes along what it inherits from its field, whose other
     * boxes and fields (and what was filled in there) belong to pages that may be left out.
     */
    internal fun COSDictionary.leaveForm() {
        var up = getDictionaryObject(COSName.PARENT) as? COSDictionary
        var steps = 0
        while (up != null && steps++ < 32) {
            for (key in listOf(COSName.FT, COSName.V, COSName.DA, COSName.FF)) {
                if (!containsKey(key)) up.getDictionaryObject(key)?.let { setItem(key, it) }
            }
            up = up.getDictionaryObject(COSName.PARENT) as? COSDictionary
        }
        removeItem(COSName.PARENT)
    }

    /** Drops every reference in [doc] to a page that isn't one of its own. */
    internal fun cutOtherPages(doc: PDDocument) {
        val seen: MutableSet<COSBase> = Collections.newSetFromMap(IdentityHashMap())
        val todo = ArrayDeque<COSBase>()
        val own: MutableSet<COSBase> = Collections.newSetFromMap(IdentityHashMap())
        doc.pages.forEach { own += it.cosObject }
        doc.pages.cosObject.let { own += it }
        todo += own
        todo += doc.documentCatalog.cosObject

        fun resolved(b: COSBase?): COSBase? = if (b is COSObject) b.`object` else b
        fun foreign(b: COSBase?): Boolean {
            val type = (b as? COSDictionary)?.getCOSName(COSName.TYPE)
            return (type == COSName.PAGE || type == COSName.PAGES) && b !in own
        }
        while (todo.isNotEmpty()) {
            val at = todo.removeLast()
            if (!seen.add(at)) continue
            when (at) {
                is COSDictionary -> for (key in at.keySet().toList()) {
                    if (at in own && key == COSName.PARENT) continue // the new file's page tree
                    val v = resolved(at.getItem(key)) ?: continue
                    if (foreign(v)) at.removeItem(key) else todo += v
                }
                is COSArray -> for (i in 0 until at.size()) {
                    val v = resolved(at.get(i)) ?: continue
                    if (foreign(v)) at.set(i, COSNull.NULL) else todo += v
                }
                else -> {}
            }
        }
    }

    /** [from] locked with [password] (AES, 256 bit): it can't be opened without it. */
    fun protect(from: File, out: File, password: String) {
        passwordProblem(password, password)?.let { throw IllegalArgumentException(it) }
        PDDocument.load(from, memory).use { doc ->
            doc.dropSignatures()
            doc.protect(StandardProtectionPolicy(password, password, AccessPermission()).apply { encryptionKeyLength = 256 })
            doc.save(out)
        }
    }

    /**
     * Why [password] can't be used, or null. Letters, digits and signs on an English keyboard
     * only: other readers turn anything else into bytes in their own ways, and the file would
     * not open there.
     */
    fun passwordProblem(password: String, again: String): String? = when {
        password.isEmpty() -> "Enter a password."
        password.any { it !in ' '..'~' } -> "Use English letters, numbers and signs."
        password != again -> "The passwords don't match."
        else -> null
    }

    /**
     * The page groups when a file of [count] pages is cut before each page in [cuts] (0-based):
     * cuts at 2 and 5 of 7 pages give 0-1, 2-4 and 5-6.
     */
    fun ranges(count: Int, cuts: Set<Int>): List<List<Int>> {
        val starts = (cuts.filter { it in 1 until count } + 0).distinct().sorted()
        return starts.mapIndexed { i, s -> (s until (starts.getOrNull(i + 1) ?: count)).toList() }
    }
}
