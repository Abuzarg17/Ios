package app.printjet.share

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.printjet.compress.Compressor
import app.printjet.compress.Level
import app.printjet.compress.NotSmallerException
import app.printjet.convert.Converters
import app.printjet.convert.Format
import app.printjet.convert.NoTextException
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.pdftools.PdfTools
import app.printjet.scan.PictureQuality
import app.printjet.scan.ScanImaging
import app.printjet.text.DocText
import app.printjet.word.WordFile
import app.printjet.zip.Packed
import app.printjet.zip.Zipper
import java.io.File
import java.io.FileOutputStream
import kotlin.math.sqrt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** The other tools that sharing works with; tests put their own here. */
internal interface ShareTools {
    /** What a file with this [extension] can become. */
    fun formats(extension: String): List<Format> = Converters.formats(extension)

    /** [onNotes] hears, in sentences, what the new files lack. */
    suspend fun convert(context: Context, file: File, to: Format, dir: File, name: String, onNotes: (List<String>) -> Unit, onProgress: (Float) -> Unit): List<File> =
        Converters.convert(context, listOf(file), to, dir, name, onNotes = onNotes, onProgress = onProgress)

    suspend fun estimate(context: Context, file: File, level: Level, scan: Boolean): Long = Compressor.estimate(context, file, level, scan)

    suspend fun compress(context: Context, file: File, level: Level, out: File, scan: Boolean, onPage: (Int, Int) -> Unit) =
        Compressor.compress(context, file, level, out, scan, onPage)

    suspend fun pack(files: List<Packed>, out: File, password: String?, onProgress: (Float) -> Unit) = Zipper.pack(files, out, password, onProgress)

    companion object {
        var current: ShareTools = object : ShareTools {}
    }
}

/** What a PDF is opened for: its owner can forbid each on its own. */
internal enum class Need { CHANGE, READ, PRINT }

/**
 * Makes the files that leave PrintJet, all in [dir], which is emptied first. [content] gives an
 * item's file to work on: a PDF without its password, asked for if need be. Call off the main thread.
 */
internal class ShareMaker(
    private val context: Context,
    private val rules: ShareRules,
    private val dir: File,
    private val content: suspend (item: ShareItem, need: Need) -> File,
    private val onProgress: (Float) -> Unit
) {
    private val tools = ShareTools.current
    private val library = Library.of(context)

    /** The documents that Compress couldn't make smaller: they go as they are. */
    val kept = mutableListOf<String>()

    /** What the converted files lack, in sentences. */
    val lost = mutableListOf<String>()

    private fun lacks(item: ShareItem): (List<String>) -> Unit = { notes -> lost += if (rules.items.size == 1) notes else notes.map { "“${item.title}”: $it" } }

    /** Where the file of [item] is now: the AI can name a scan while it is shared. */
    private fun fileOf(item: ShareItem) = library.fileNow(item.file)

    /** The files as [o] says: each under its document's name, or all in one ZIP. */
    suspend fun make(o: ShareOptions): List<File> {
        dir.deleteRecursively()
        val made = mutableListOf<Packed>()
        val part = (if (o.zip) 0.9f else 1f) / rules.items.size
        rules.items.forEachIndexed { i, item ->
            currentCoroutineContext().ensureActive()
            for ((name, file) in one(item, o, folder("work-$i")) { onProgress((i + it) * part) }) {
                made += Packed(ShareRules.free(name) { n -> made.any { it.path.equals(n, ignoreCase = true) } }, file)
            }
        }
        if (o.zip) {
            val zip = File(folder("made"), rules.zipName)
            // One that goes as it is may have got another name while the others were made.
            tools.pack(made.map { Packed(it.path, library.fileNow(it.file)) }, zip, o.password) { onProgress(0.9f + it * 0.1f) }
            return listOf(zip)
        }
        val to = folder("made")
        return made.map { p ->
            currentCoroutineContext().ensureActive()
            File(to, p.path).also { if (!(p.file.startsWith(dir) && p.file.renameTo(it))) library.fileNow(p.file).copyTo(it) }
        }
    }

    private fun folder(name: String) = File(dir, name).apply { mkdirs() }

    /** What comes of one item, with the names it should have. */
    private suspend fun one(item: ShareItem, o: ShareOptions, work: File, progress: (Float) -> Unit): List<Pair<String, File>> {
        if (rules.untouched(item, o)) return listOf("${item.title}${item.extension.let { if (it.isEmpty()) "" else ".$it" }}" to fileOf(item))
        val to = checkNotNull(o.format)
        val from = content(item, if (to == Format.PDF) Need.CHANGE else Need.READ)
        // Making it smaller, if wanted, is the second half of the work.
        val half = if (o.compress) 0.5f else 1f
        val converted = when {
            // A picture that gets smaller is written once, below.
            to == item.format || to == Format.JPG && item.kind == Kind.PICTURE && o.compress -> listOf(from)
            to == Format.JPG && item.kind == Kind.PICTURE -> listOf(File(work, "${item.title}.jpg").also { jpeg(item, from, it, 1.0, PictureQuality.chosen(context).jpeg) })
            else -> try {
                tools.convert(context, from, to, work, item.title, lacks(item)) { progress(it * half) }
            } catch (e: NoTextException) {
                // Among several the user has to know which one it is.
                if (rules.items.size == 1) throw e
                error("No text was found in “${item.title}”. PDF, JPG and PowerPoint keep its pages as pictures.")
            }
        }
        var smaller = false
        return converted.mapIndexed { i, file ->
            currentCoroutineContext().ensureActive()
            val name = if (file == from) "${item.title}.${to.extension}" else file.name
            var now = file
            if (o.compress) {
                val small = File(work, "small-$i.${to.extension}")
                if (to == Format.PDF) try {
                    tools.compress(context, now, o.level, small, item.scanned || item.kind == Kind.PICTURE) { done, of -> progress(half + half * done / of.coerceAtLeast(1)) }
                } catch (e: NotSmallerException) {
                    // One that has nothing to lose doesn't stop the others.
                    small.delete()
                } else {
                    // The same picture with fewer pixels, as Compress makes the pages of scans smaller.
                    jpeg(item, now, small, o.level.scale.toDouble(), o.level.jpeg)
                    progress(half + half * (i + 1) / converted.size)
                }
                if (small.exists() && (small.length() < now.length() || now == from && to != item.format)) {
                    now = small
                    smaller = true
                }
            }
            if (to == Format.PDF && o.password != null && !o.zip) {
                PdfTools.init(context)
                now = File(work, "locked-$i.pdf").also { PdfTools.protect(now, it, o.password) }
            }
            name to now
        }.also { if (o.compress && !smaller) kept += item.title }
    }

    /**
     * The long edge for a picture that gets [scale] of its size. More than [MADE] pixels don't fit
     * into the memory of every phone, and nor does a photo of 48 megapixels while it is made
     * smaller: one of more than [READ] is halved while it is read, and isn't more than that half.
     * By the pixels and not by the edge: a long screenshot is narrow, and has to stay readable.
     */
    private fun edge(from: File, scale: Double): Int {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(from.path, size)
        val long = maxOf(size.outWidth, size.outHeight)
        val pixels = size.outWidth.toDouble() * size.outHeight
        var part = 1
        while (pixels / part / part > READ) part *= 2
        return minOf((long * minOf(scale, sqrt(MADE / pixels))).toInt(), long / part).coerceAtLeast(1)
    }

    /** Writes a picture as an upright JPEG on white, with [scale] of each side. */
    private fun jpeg(item: ShareItem, from: File, to: File, scale: Double, quality: Int) {
        val edge = edge(from, scale)
        val picture = ScanImaging.decodeUpright(from, edge) ?: error("${item.title} can't be read. It may be damaged.")
        try {
            FileOutputStream(to).use { check(picture.compress(Bitmap.CompressFormat.JPEG, quality, it)) { "${item.title} can't be turned into a JPG." } }
        } finally {
            picture.recycle()
        }
    }

    /**
     * One file for the print screen: the documents as they are, or the text taken out of them when
     * a text format is chosen. No ZIP and no password: paper has neither.
     */
    suspend fun printable(o: ShareOptions): File {
        dir.deleteRecursively()
        val one = rules.items.size == 1
        val parts = rules.items.mapIndexed { i, item ->
            currentCoroutineContext().ensureActive()
            val work = folder("work-$i")
            fun progress(p: Float) = onProgress((i + p) / rules.items.size)
            val from = when {
                rules.converts(item) && o.format in ShareRules.WORDS && o.format != item.format -> tools.convert(context, content(item, Need.READ), o.format!!, work, item.title, lacks(item)) { progress(it / 2) }.single()
                item.locked -> content(item, Need.PRINT)
                else -> fileOf(item)
            }
            val kind = Kind.of(from.extension)
            // The print screen opens these itself; several go into one PDF.
            if (kind == Kind.PDF || one && (kind == Kind.PICTURE || kind == Kind.WORD && (WordFile.claims(null, from.name) || Format.PDF !in tools.formats(from.extension)))) from
            else tools.convert(context, from, Format.PDF, folder("pdf-$i"), item.title, lacks(item)) { progress(0.5f + it / 2) }.single()
        }
        parts.singleOrNull()?.let { return library.fileNow(it) }
        PdfTools.init(context)
        return File(folder("made"), "${parts.size} documents.pdf").also { PdfTools.merge(parts.map(library::fileNow), it) }
    }

    /** The words of the text files that [make] makes, with an empty line between files. */
    suspend fun text(o: ShareOptions): String = make(o).map { DocText.read(context, it).joinToString("\n\n") }.joinToString("\n\n")

    private companion object {
        /** The most pixels of a picture that becomes a JPG, and of one that is read for it; each takes 4 bytes. */
        const val MADE = 4096.0 * 4096
        const val READ = 28_000_000
    }
}
