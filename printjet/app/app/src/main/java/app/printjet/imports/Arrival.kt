package app.printjet.imports

import android.content.ContentResolver
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.pdftools.LockedPdfException
import app.printjet.pdftools.PdfTools
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import java.io.File
import java.util.zip.ZipFile

/** What the sending app says about a file; either can be missing, and neither can be trusted. */
internal data class Shown(val name: String?, val size: Long?, val type: String? = null)

/** A file on its way into My files: PrintJet's own copy, under the name it will have. */
internal class Arrival(val file: File) {
    val kind: Kind get() = Kind.of(file.extension)

    /**
     * Becomes a page of the document made of all pictures. Not a GIF: it may move, and stays as it is.
     * Not after [asIs]: it can't be read, and is kept only because the user wants it.
     */
    val isPage: Boolean get() = kind == Kind.PICTURE && !file.extension.equals("gif", true) && !asIs
    var asIs = false
}

/** Why a file can't simply be added. */
enum class Flaw {
    /** The sending app doesn't hand it over. */
    GONE,
    /** Damaged, not what its name says, or newer than what PrintJet knows. */
    UNREADABLE,
    /** An Office file with a password: PrintJet can keep it, not open it. */
    LOCKED
}

/** Blocking helpers for [Importer]: names, copies and a first look at each file. */
internal object Arrivals {

    fun shown(context: Context, uri: Uri): Shown {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return Shown(uri.lastPathSegment, uri.path?.let { File(it).length() })
        // Asked here with the rest: the answer comes from the other app, and may take a while.
        val type = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (!c.moveToFirst()) return@use null
                val name = c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 && !c.isNull(it) }?.let(c::getString)
                val size = c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !c.isNull(it) }?.let(c::getLong)
                Shown(name, size?.takeIf { it >= 0 }, type)
            }
        }.getOrNull() ?: Shown(uri.lastPathSegment, null, type)
    }

    /**
     * A safe file name for what the sender calls [shown]: no folders in it, and an ending that is
     * one. The ending in the name counts; where it says nothing to PrintJet, [mime] adds one.
     */
    fun fileName(shown: String?, mime: String?): String {
        val last = shown.orEmpty().substringAfterLast('/').substringAfterLast('\\').trim()
        val ending = last.substringAfterLast('.', "").takeIf { ENDING.matches(it) }
        val base = if (ending == null) last else last.substringBeforeLast('.')
        val known = ending != null && Kind.of(ending) != Kind.OTHER
        val added = if (known) null else mime?.let(Kind::extension)
        return when {
            added != null -> "${Library.clean(last)}.$added"
            ending != null -> "${Library.clean(base)}.${ending.lowercase()}"
            else -> Library.clean(last)
        }
    }

    private val ENDING = Regex("[A-Za-z0-9]{1,10}")

    /** The name of a text file for shared text: its first ten characters. An emoji counts as one, and isn't cut in two. */
    fun textName(text: String): String = text.trim().let { t -> Library.clean(t.take(t.offsetByCodePoints(0, minOf(10, t.codePointCount(0, t.length))))) }

    /** For a file whose name tells nothing: a picture or a PDF is recognized by what is in it. */
    fun ending(file: File): String? {
        val head = head(file, 5)
        if (String(head, Charsets.ISO_8859_1) == "%PDF-") return "pdf"
        return pictureType(file)?.let(Kind::extension)
    }

    private fun head(file: File, count: Int): ByteArray = file.inputStream().use { s ->
        val b = ByteArray(count)
        var n = 0
        while (n < count) s.read(b, n, count - n).let { if (it < 0) return b.copyOf(n) else n += it }
        b
    }

    /** The type of a picture that Android can draw; null for anything else. */
    private fun pictureType(file: File): String? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, o)
        return o.outMimeType?.takeIf { o.outWidth > 0 && o.outHeight > 0 }
    }

    /** Whether the file can be opened, as far as a quick look tells; a PDF with a password throws [LockedPdfException]. */
    fun flaw(context: Context, file: File): Flaw? = when (Kind.of(file.extension)) {
        Kind.PDF -> pdfFlaw(context, file)
        // Drawn small once: the header alone would let a picture through that breaks off after it.
        Kind.PICTURE -> if (draws(file)) null else Flaw.UNREADABLE
        Kind.WORD, Kind.EXCEL, Kind.SLIDES -> officeFlaw(file)
        Kind.ARCHIVE -> if (archiveOpens(file)) null else Flaw.UNREADABLE
        Kind.MEDIA -> if (file.length() == 0L) Flaw.UNREADABLE else null
        Kind.TEXT, Kind.OTHER -> null
    }

    private fun draws(file: File): Boolean {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return false
        val sample = generateSequence(1) { it * 2 }.first { maxOf(o.outWidth, o.outHeight) / it <= 512 }
        val small = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return false
        small.recycle()
        return true
    }

    private fun pdfFlaw(context: Context, file: File): Flaw? {
        PdfTools.init(context)
        val pages = try {
            PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly()).use { it.numberOfPages }
        } catch (e: InvalidPasswordException) {
            throw LockedPdfException(wrong = false)
        } catch (e: Exception) {
            0
        } catch (e: StackOverflowError) {
            // Lists in lists in lists: PdfBox reads them one inside the other.
            0
        } catch (e: OutOfMemoryError) {
            0
        }
        return if (pages > 0) null else Flaw.UNREADABLE
    }

    private fun officeFlaw(file: File): Flaw? {
        val head = head(file, 8)
        val zip = head.startsWith(ZIP)
        val old = head.startsWith(OLE)
        return when (file.extension.lowercase()) {
            "docx", "docm", "dotx" -> if (zip) missing(file, "word/") else if (old) Flaw.LOCKED else Flaw.UNREADABLE
            "xlsx" -> if (zip) missing(file, "xl/") else if (old) Flaw.LOCKED else Flaw.UNREADABLE
            "pptx" -> if (zip) missing(file, "ppt/") else if (old) Flaw.LOCKED else Flaw.UNREADABLE
            "odt", "ods", "odp" -> if (zip) missing(file, "content.xml") else Flaw.UNREADABLE
            // Files called .doc and .xls are often web pages or tables of text; only an empty one says nothing.
            else -> if (head.isEmpty()) Flaw.UNREADABLE else null
        }
    }

    private fun missing(file: File, part: String): Flaw? {
        val there = runCatching { ZipFile(file).use { z -> z.entries().asSequence().any { it.name.startsWith(part) } } }.getOrDefault(false)
        return if (there) null else Flaw.UNREADABLE
    }

    private fun archiveOpens(file: File): Boolean = when (file.extension.lowercase()) {
        // Also one with a password: that is asked when it is unpacked.
        "zip" -> runCatching { net.lingala.zip4j.ZipFile(file).use { it.isValidZipFile } }.getOrDefault(false)
        "rar" -> head(file, 4).startsWith("Rar!".toByteArray())
        "7z" -> head(file, 4).startsWith(byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte()))
        "gz" -> head(file, 2).startsWith(byteArrayOf(0x1F, 0x8B.toByte()))
        else -> file.length() > 0
    }

    private fun ByteArray.startsWith(other: ByteArray) = size >= other.size && other.indices.all { this[it] == other[it] }

    private val ZIP = byteArrayOf(0x50, 0x4B)
    private val OLE = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte())
}
