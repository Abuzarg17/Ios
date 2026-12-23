package app.printjet.compress

import android.content.Context
import android.util.Log
import app.printjet.files.Library
import app.printjet.markup.MarkupModel
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.PdfTools
import app.printjet.scan.PageStore
import app.printjet.zip.Space
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDSignatureField
import java.io.File
import java.io.IOException
import java.text.DecimalFormat
import kotlin.math.roundToLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * How small a PDF should get, and with it how much its pictures lose. Camera pages keep [scale] of
 * their pixels each way and are packed with the JPEG quality [jpeg]; pictures in other PDFs keep
 * [dpi] dots for each inch of paper, with [pdfJpeg]. [saves]: what part of a PDF this normally
 * saves, for one with hardly any pictures and for one full of them.
 */
enum class Level(val title: String, val scale: Float, val jpeg: Int, val dpi: Int, val pdfJpeg: Int, internal val saves: Pair<Double, Double>) {
    LIGHT("Light", 0.8f, 90, 150, 80, 0.13 to 0.38),
    OPTIMAL("Optimal", 0.6f, 85, 100, 60, 0.14 to 0.55),
    HIGH("High", 0.4f, 85, 72, 40, 0.15 to 0.68)
}

/** The smaller PDF would not have been smaller. */
class NotSmallerException : IllegalStateException("This PDF is already as small as it gets.")

/** "12.4 MB": thousands, not 1024s, with one decimal. */
fun sizeText(bytes: Long): String {
    val units = listOf("B", "kB", "MB", "GB")
    var size = bytes.toDouble()
    var unit = 0
    while (size >= 999.95 && unit < units.lastIndex) {
        size /= 1000
        unit++
    }
    return "${DecimalFormat(if (unit == 0) "0" else "0.#").format(size)} ${units[unit]}"
}

/**
 * Makes PDFs smaller, all on the phone: their pictures get fewer pixels and are packed harder;
 * text and lines stay as they are. [scan]: made of camera pages by PrintJet, which has its own steps.
 */
object Compressor {

    /** Bigger PDFs than this, if they aren't scans, are refused. */
    const val LIMIT = 200L * 1024 * 1024

    internal const val TOO_BIG = "This file is too big to compress. Choose one of up to 200 MB."

    fun isTooBig(file: File, scan: Boolean) = !scan && file.length() > LIMIT

    /** About how many bytes [file] would have when it is shared; quick. */
    suspend fun estimate(context: Context, file: File, level: Level, scan: Boolean = false): Long = withContext(Dispatchers.IO) {
        val pages = if (scan) 1 else runCatching { PdfPictures.use(file) { it.count } }.getOrDefault(1)
        estimate(file.length(), pages, level, scan)
    }

    /** For scans by the pixels and the quality they keep, times [part]; for others by how heavy a page is. */
    internal fun estimate(size: Long, pages: Int, level: Level, scan: Boolean, part: Double = 1.2): Long {
        if (scan) return (size * level.scale * level.scale * level.jpeg / 100 * part).roundToLong().coerceAtMost(size)
        val heavy = ((size.toDouble() / pages.coerceAtLeast(1) - 40_000) / 460_000).coerceIn(0.0, 1.0)
        val (least, most) = level.saves
        return (size * (1 - least - (most - least) * heavy)).roundToLong()
    }

    /** Whether it carries a digital signature, which can't hold for a smaller copy: [compress] takes it out. Blocking. */
    fun isSigned(context: Context, file: File): Boolean {
        PdfTools.init(context)
        return runCatching { PDDocument.load(file, memory).use { it.signatureDictionaries.isNotEmpty() } }.getOrDefault(false)
    }

    /**
     * Writes the smaller PDF to [out]. Can be cancelled. Throws a sentence for the user (a
     * [NotSmallerException] when there was nothing to gain); then nothing is left.
     */
    suspend fun compress(context: Context, file: File, level: Level, out: File, scan: Boolean = false, onPage: (done: Int, of: Int) -> Unit = { _, _ -> }): Unit =
        withContext(Dispatchers.IO) {
            check(!isTooBig(file, scan)) { TOO_BIG }
            PdfTools.init(context)
            // For PdfBox's own copy, and for the new file.
            Space.check(out, file.length() * 2)
            var done = false
            val packed = File("${out.path}.part")
            try {
                PDDocument.load(file, memory).use { doc ->
                    if (doc.isEncrypted) {
                        check(doc.currentAccessPermission.run { isOwnerPermission || canModify() }) { "The owner of this PDF doesn't allow changing it." }
                        doc.isAllSecurityToBeRemoved = true
                    }
                    val pictures = PlacedPictures.of(doc) { ensureActive() }
                    for (n in 0 until doc.numberOfPages) {
                        for (p in pictures.firstOn(n)) {
                            ensureActive()
                            PictureShrinker.shrink(p.stream, if (scan) level.scale else p.scaleFor(level.dpi), if (scan) level.jpeg else level.pdfJpeg)
                        }
                        onPage(n + 1, doc.numberOfPages)
                    }
                    packStreams(doc)
                    dropSignatures(doc)
                    if (doc.version < 1.5f) doc.version = 1.5f
                    ensureActive()
                    doc.save(out)
                }
                runCatching { ObjectPacker.pack(out, packed) { ensureActive() } }.onFailure {
                    ensureActive()
                    Log.w("PrintJet", "objects not packed", it)
                }.onSuccess { if (packed.length() < out.length()) packed.renameTo(out) }
                ensureActive()
                if (out.length() >= file.length()) throw NotSmallerException()
                done = true
            } catch (e: InvalidPasswordException) {
                error("This PDF has a password. Save it without one first.")
            } catch (e: IOException) {
                Log.w("PrintJet", "PDF not compressed", e)
                error(if (Space.isShort(out) || generateSequence<Throwable>(e) { it.cause }.any { "ENOSPC" in it.message.orEmpty() || "No space left" in it.message.orEmpty() }) Space.MESSAGE else "This PDF can't be compressed. It may be damaged.")
            } catch (e: OutOfMemoryError) {
                error("This PDF is too big for this phone.")
            } finally {
                packed.delete()
                if (!done) out.delete()
            }
        }

    /**
     * What is kept beside a document (Library.side), copied to [out]: the pages look as before, so
     * all of it still fits. A scan's page pictures and the PDF that Edit PDF keeps without its
     * objects get smaller too. The pictures keep their size in pixels, because corners and drawings
     * are placed by it. Each page of the scan notes the [level], so that the PDF doesn't get big
     * again when the scan is edited.
     */
    suspend fun compressSide(context: Context, side: File, level: Level, out: File, scan: Boolean, onPicture: () -> Unit = {}): Unit = withContext(Dispatchers.IO) {
        Space.check(out, side.walk().sumOf { it.length() })
        side.copyRecursively(out, overwrite = true)
        for (f in sidePictures(out)) {
            ensureActive()
            PictureShrinker.shrinkPage(f, level)
            onPicture()
        }
        val scanned = PageStore(File(out, Library.SCAN))
        if (scanned.pages.value.isNotEmpty()) scanned.change { it.copy(level = maxOf(level, it.level ?: level)) }
        val base = File(out, "${MarkupModel.KEPT}/${MarkupModel.BASE}")
        if (base.isFile) {
            val small = File(base.path + ".small")
            try {
                compress(context, base, level, small, scan)
                check(small.renameTo(base))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("PrintJet", "page without objects left as it is", e)
                small.delete()
            }
        }
    }

    /** The page pictures of a scan, in what is kept [side] by side with it. */
    fun sidePictures(side: File): List<File> = File(side, Library.SCAN).walk().filter { it.isFile && it.extension.lowercase() in setOf("jpg", "jpeg") }.toList()

    private val memory get() = MemoryUsageSetting.setupTempFileOnly()

    /** Packs what the program that made the PDF left unpacked, such as the text of its pages; nothing is lost by it. */
    private fun packStreams(doc: PDDocument) {
        for (o in doc.document.objects) {
            val s = o.`object` as? COSStream ?: continue
            if (s.filters != null || s.length !in 200..MAX_PACKED || s.getCOSName(COSName.TYPE) == COSName.METADATA) continue
            val plain = s.createRawInputStream().use { it.readBytes() }
            s.createOutputStream(COSName.FLATE_DECODE).use { it.write(plain) }
        }
    }

    /** What a signature looks like stays on the page; that it is one goes, or readers would warn that the file was tampered with. */
    private fun dropSignatures(doc: PDDocument) {
        if (doc.signatureDictionaries.isEmpty()) return
        val form = doc.documentCatalog.acroForm ?: return
        form.fieldTree.filterIsInstance<PDSignatureField>().forEach { it.cosObject.removeItem(COSName.V) }
        form.isSignaturesExist = false
        form.isAppendOnly = false
        doc.documentCatalog.cosObject.removeItem(COSName.getPDFName("Perms"))
    }

    private const val MAX_PACKED = 32_000_000L
}
