package app.printjet.convert

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import app.printjet.Paper
import app.printjet.ai.AiException
import app.printjet.files.Doc
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.office.OfficeFile
import app.printjet.pdftools.LockedPdfException
import app.printjet.pdftools.PdfTools
import app.printjet.scan.DocFilter
import app.printjet.scan.PageStore
import app.printjet.scan.PictureQuality
import app.printjet.scan.ScanImaging
import app.printjet.text.DocText
import app.printjet.word.WordException
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** What a file can be turned into, in the order of Share and ZIP; [Converters.formats] has that of Convert. */
enum class Format(val label: String, val extension: String) {
    PDF("PDF", "pdf"),
    JPG("JPG", "jpg"),
    WORD("Word", "docx"),
    EXCEL("Excel", "xlsx"),
    TEXT("Text", "txt"),
    SLIDES("PowerPoint", "pptx")
}

/** Word, Excel and Text are made of words, and there are none in the file. */
class NoTextException : IllegalStateException("No text was found in this file. PDF, JPG and PowerPoint keep its pages as pictures.")

/**
 * Turns files into other types, all on the phone. The one place for it: Convert, Share, ZIP and
 * Open with use it.
 */
object Converters {

    /** Writes an Office or text file as a PDF and gives back sentences about what was left out (a list of them, or nothing); replaced in tests. */
    internal var office: suspend (Context, File, File) -> Any? = OfficeFile::toPdf

    /**
     * What a file of [kind] can become, itself left out. With its [extension]: some of a kind can
     * become less than the others, or nothing (CSV, web pages).
     */
    fun formats(kind: Kind, extension: String? = null): List<Format> = when (extension?.lowercase()) {
        "csv", "html", "htm", "xml", "odt", "ods", "odp" -> emptyList()
        "rtf" -> listOf(Format.PDF)
        else -> ofKind(kind)
    }

    /** In the order in which Convert offers them. */
    private fun ofKind(kind: Kind): List<Format> = when (kind) {
        Kind.PDF -> listOf(Format.TEXT, Format.WORD, Format.EXCEL, Format.SLIDES, Format.JPG)
        Kind.PICTURE -> listOf(Format.WORD, Format.EXCEL, Format.TEXT, Format.SLIDES, Format.PDF)
        Kind.WORD, Kind.EXCEL, Kind.SLIDES -> listOf(Format.PDF, Format.JPG)
        Kind.TEXT -> listOf(Format.PDF)
        Kind.ARCHIVE, Kind.MEDIA, Kind.OTHER -> emptyList()
    }

    /** The same for a file with this [extension]. */
    fun formats(extension: String): List<Format> = formats(Kind.of(extension), extension)

    /** What [docs] can become: several only if all are scans or pictures, which then make one file together. */
    fun formats(docs: List<Doc>): List<Format> = when {
        docs.isEmpty() || docs.any { it.isFolder } -> emptyList()
        docs.size == 1 -> formats(docs[0].extension)
        else -> together(docs.map { it.extension to it.scanned })
    }

    /** For several files: each one's ending, and whether it was made by scanning. */
    internal fun together(files: List<Pair<String, Boolean>>): List<Format> =
        if (files.all { (extension, scanned) -> Kind.of(extension) == Kind.PICTURE || scanned }) formats(Kind.PICTURE) else emptyList()

    /** The kinds of files that can become [to]. */
    fun sources(to: Format): Set<Kind> = Kind.entries.filter { to in formats(it) }.toSet()

    /**
     * Turns [file] into [to]: files named after [name] in [dir], one, or one for each page (JPG:
     * "name_1.jpg", "name_2.jpg"…). [onProgress] hears 0 to 1. Can be cancelled. Throws a sentence
     * for the user when it can't be done; then nothing is left in [dir].
     */
    suspend fun convert(context: Context, file: File, to: Format, dir: File, name: String = file.nameWithoutExtension, onProgress: (Float) -> Unit = {}): List<File> =
        convert(context, listOf(file), to, dir, name, onProgress = onProgress)

    /**
     * Several scans or pictures ([files]) become one document. [ai]: Claude finds out the layout,
     * for Word and Excel; the pages are sent. [onNotes] hears, in sentences, what an Office file
     * loses on the way, and which pages couldn't be read. [known] is the text of each file's pages, if it was
     * read before; for a document in My files it is found by itself.
     */
    suspend fun convert(
        context: Context, files: List<File>, to: Format, dir: File, name: String, ai: Boolean = false,
        known: List<List<String>?> = files.map { knownText(context, it) }, onNotes: (List<String>) -> Unit = {}, onProgress: (Float) -> Unit = {}
    ): List<File> {
        val placed = ArrayList<File>()
        try {
            return withContext(Dispatchers.IO) { make(context, files, to, dir, name, ai, known, onNotes, onProgress, placed) }
        } catch (e: CancellationException) {
            // Cancelled at the last moment, when files were already in place.
            placed.forEach { it.delete() }
            throw e
        }
    }

    private suspend fun make(
        context: Context, files: List<File>, to: Format, dir: File, name: String, ai: Boolean,
        known: List<List<String>?>, onNotes: (List<String>) -> Unit, onProgress: (Float) -> Unit, placed: MutableList<File>
    ): List<File> {
        val work = File(dir, "convert-${System.nanoTime()}")
        try {
            check(files.isNotEmpty() && files.all { f -> to in formats(f.extension) || (files.size > 1 && to == Format.PDF && Kind.of(f.extension) == Kind.PDF) }) {
                "This kind of file can't become ${to.label}."
            }
            check(work.mkdirs()) { "There isn't enough room on the phone." }
            val clean = Library.clean(name)
            val made = Work(context, files, work, File(work, "out").apply { mkdirs() }, clean, known, onNotes, onProgress).run {
                when (to) {
                    Format.PDF -> pdf()
                    Format.JPG -> jpg()
                    Format.WORD -> word(ai)
                    Format.EXCEL -> excel(ai)
                    Format.TEXT -> text()
                    Format.SLIDES -> slides()
                }
            }
            onProgress(1f)
            currentCoroutineContext().ensureActive()
            return made.map { f ->
                File(dir, f.name).also { to ->
                    to.delete()
                    check(f.renameTo(to)) { "There isn't enough room on the phone." }
                    placed += to
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val why = reason(e)
            throw if (e is Exception && e.message == why) e else IllegalStateException(why, e)
        } finally {
            work.deleteRecursively()
        }
    }

    /** Why it failed, as a sentence for the user: our own reasons are such already, those of the system and the libraries aren't. */
    internal fun reason(e: Throwable, otherwise: String = "This file can't be converted. It may be damaged."): String {
        val ours = e is IllegalStateException || e is LockedPdfException || e is AiException || e is WordException
        return when {
            e is OutOfMemoryError -> "This file is too big for this phone."
            ours && e.message?.endsWith(".") == true -> e.message!!
            generateSequence(e) { it.cause }.take(5).any { it.message?.contains("ENOSPC") == true } -> "There isn't enough room on the phone."
            else -> otherwise
        }
    }

    internal fun knownText(context: Context, file: File): List<String>? = Library.of(context).let { l -> l.docAt(Uri.fromFile(file))?.let { DocText.known(l, it) } }

    /** One conversion: [work] is for what it needs on the way, [out] for what it makes. */
    private class Work(
        val context: Context, val files: List<File>, val work: File, val out: File, val name: String, val known: List<List<String>?>, val onNotes: (List<String>) -> Unit, val onProgress: (Float) -> Unit
    ) {
        private suspend fun officePdf(from: File, to: File) {
            (office(context, from, to) as? List<*>)?.filterIsInstance<String>()?.takeIf { it.isNotEmpty() }?.let(onNotes)
        }

        private fun file(extension: String) = File(out, "$name.$extension")

        suspend fun pdf(): List<File> {
            val to = file("pdf")
            val parts = files.mapIndexed { i, f ->
                onProgress(i.toFloat() / files.size)
                val part = if (files.size == 1) to else File(work, "$i.pdf")
                when (Kind.of(f.extension)) {
                    Kind.PDF -> f
                    Kind.PICTURE -> part.also { picturePdf(f, it) }
                    else -> part.also { officePdf(f, it) }
                }
            }
            if (parts.size > 1) {
                PdfTools.init(context)
                PdfTools.merge(parts, to)
            }
            return listOf(to)
        }

        private fun picturePdf(picture: File, to: File) {
            val store = PageStore(File(work, "page-${picture.name.hashCode()}-${System.nanoTime()}"))
            val copy = store.newFile(picture.extension.lowercase())
            picture.copyTo(copy)
            val page = runCatching { ScanImaging.addPicture(store, copy, 0) }.getOrElse { error("This picture can't be read.") }
            ScanImaging.writePdf(listOf(page), to, DocFilter.Mode.ORIGINAL, Paper.defaultFor(Locale.getDefault().country))
        }

        suspend fun jpg(): List<File> {
            val source = files.single()
            val pdf = if (Kind.of(source.extension) == Kind.PDF) source else File(work, "pages.pdf").also { officePdf(source, it) }
            val made = ArrayList<File>()
            var of = 1
            PageReader(context, listOf(pdf)).eachView({ of = it }) { i, page ->
                onProgress(i.toFloat() / of)
                val to = if (of == 1) file("jpg") else File(out, "${name}_${i + 1}.jpg")
                to.writeBytes(jpeg(page, scale(page.widthPt, page.heightPt)))
                made += to
            }
            return made
        }

        /** [scale]: pixels to a point. */
        private fun jpeg(page: PageView, scale: Float): ByteArray {
            val picture = page.draw(scale)
            try {
                return ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.JPEG, PictureQuality.chosen(context).jpeg, it) }.toByteArray()
            } finally {
                picture.recycle()
            }
        }

        suspend fun slides(): List<File> {
            val to = file("pptx")
            val reader = PageReader(context, files)
            var of = 0
            // PowerPoint's writer asks for the pages, the reader gives them: the pictures wait on disk in between.
            val pages = ArrayList<PageView>()
            reader.eachView({ of = it }) { i, page ->
                onProgress(i.toFloat() / of)
                val whole = SLIDE_LONGEST / maxOf(page.widthPt, page.heightPt)
                File(work, "$i.jpg").writeBytes(jpeg(page, if (page.isPicture) minOf(whole, SLIDE_DOTS / 72f) else whole))
                pages += page
            }
            PptxWriter.write(to, pages.size) { i ->
                val f = File(work, "$i.jpg")
                // A page of a PDF can be as large as the slide; a picture has only its pixels.
                SlidePicture(f.readBytes(), pages[i].widthPt, pages[i].heightPt, fills = !pages[i].isPicture).also { f.delete() }
            }
            return listOf(to)
        }

        suspend fun word(ai: Boolean): List<File> {
            val pages = if (ai) AiLayout.word(context, files, work, onProgress) else words().let { w -> PageLayout.sizes(w).let { s -> w.map { PageLayout.blocks(it, s) } } }
            if (pages.all { it.isEmpty() }) throw NoTextException()
            return listOf(file("docx").also { DocxWriter.write(pages, it, PageReader.paper(files[0])) })
        }

        suspend fun excel(ai: Boolean): List<File> {
            val sheets = if (ai) Sheets.ofTexts(AiLayout.sheets(context, files, work, onProgress)) else Sheets.of(words())
            if (sheets.all { rows -> rows.all { r -> r.all { it.text.isEmpty() } } }) throw NoTextException()
            return listOf(file("xlsx").also { XlsxWriter.write(sheets, it) })
        }

        /** The pages parted by an empty line. */
        suspend fun text(): List<File> {
            val reader = PageReader(context, files)
            val pages = reader.texts(known, ::pageDone).map { it.trim() }.filter { it.isNotEmpty() }
            if (pages.isEmpty()) throw NoTextException()
            missing(reader)
            return listOf(file("txt").apply { writeText(pages.joinToString("\n\n", postfix = "\n")) })
        }

        private suspend fun words() = PageReader(context, files).let { reader -> reader.words(known, ::pageDone).also { missing(reader) } }

        private fun missing(reader: PageReader) = reader.missing.takeIf { it.isNotEmpty() }?.let(onNotes)

        private fun pageDone(done: Int, of: Int) = onProgress(done.toFloat() / of.coerceAtLeast(1))
    }

    /**
     * Pixels to a point for a page as a JPG: [DOTS] an inch, more for a card or a label, which would
     * be too small to read, and less for a poster, which wouldn't fit in the memory.
     */
    internal fun scale(widthPt: Float, heightPt: Float): Float =
        maxOf(DOTS / 72f, minOf(SHORTEST / minOf(widthPt, heightPt), FINEST)).coerceAtMost(sqrt(MOST / (widthPt * heightPt)))

    private const val DOTS = 200f

    /** Pixels along the shorter edge: at least so many, unless that takes more than [FINEST] to a point. */
    private const val SHORTEST = 1080f
    private const val FINEST = 60f

    /** Pixels in all: a page in the shape of A4 may have a long edge of 5000. */
    private const val MOST = 5000f * 3536f

    /** Dots an inch of a picture on a slide, and the long edge that a picture or page may have there. */
    private const val SLIDE_DOTS = 144f
    private const val SLIDE_LONGEST = 2560f
}
