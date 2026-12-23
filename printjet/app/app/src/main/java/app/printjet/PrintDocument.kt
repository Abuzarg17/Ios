package app.printjet

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.graphics.Typeface
import android.text.StaticLayout
import android.text.TextPaint
import app.printjet.files.Doc
import app.printjet.files.Library
import app.printjet.files.clearFolder
import app.printjet.pdftools.PdfTools
import app.printjet.scan.PdfWriter
import app.printjet.text.DocText
import app.printjet.word.WordFile
import app.printjet.word.WordResult
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile

/**
 * A document converted from a Word file: the file it came from (kept in the document's folder,
 * to convert again with other options), and what the conversion has to say.
 */
data class WordInfo(
    val source: File,
    val kind: WordFile.Kind,
    val notes: List<String>,
    /** The document numbers its own pages. */
    val hasPageNumbers: Boolean,
    /** PrintJet added "Page 1 of 3" at the foot of each page. */
    val pageNumbers: Boolean
)

/**
 * What is being printed: a PDF, one or more pictures, or the built-in test page (a PDF).
 * Inputs are copied into the app's cache first, because a shared content:// grant can end
 * while the print screen is still open.
 *
 * Every output (preview, PDF, raster, JPEG) is drawn by [renderFace], so what the preview
 * shows is what the printer gets.
 */
class PrintDocument private constructor(
    val title: String,
    val kind: Kind,
    val pdfFile: File?,
    private val images: List<File>,
    /** This document's own copy of its files, deleted when the last user lets go. */
    private val dir: File? = null,
    /** Pictures made at this many pixels per inch print at that actual size (the passport sheet). */
    private val actualDpi: Int? = null,
    /** Set when the PDF was converted from a Word file. */
    val word: WordInfo? = null
) : Closeable {

    /** The name outside the print screen: in notifications, widgets, the list of jobs and on the printer. */
    @Volatile
    var jobTitle: String = title

    /** Made from a private document (Library.isPrivate), or opened with a password: after a restart nothing of it is there. */
    @Volatile
    var isPrivate = false

    /** The documents of My files it was made from: what is kept of it is as private as they are. */
    @Volatile
    var from: List<Doc> = emptyList()

    /** The folder of My files that the tool it comes from was opened for: kept from the print screen, it goes there. */
    @Volatile
    var into: String? = null

    enum class Kind { PDF, IMAGES, TEST_PAGE }

    /** A file brought in, before it opens: ready to print, or a Word file to convert first. */
    sealed class Staged {
        class Ready(val doc: PrintDocument) : Staged()
        class Word(val file: File, val kind: WordFile.Kind, val title: String, val dir: File) : Staged()

        /** A PDF that opens only with its password: see [unlock]. */
        class Locked(val file: File, val title: String, val dir: File) : Staged()
    }

    private val lock = Any()
    private var renderer: PdfRenderer? = pdfFile?.let {
        PdfRenderer(ParcelFileDescriptor.open(it, ParcelFileDescriptor.MODE_READ_ONLY))
    }

    val pageCount: Int = renderer?.pageCount ?: images.size

    /** The pictures as they came, or null for a PDF: to keep the document in My files. */
    val pictures: List<File>? get() = images.takeIf { pdfFile == null }

    /** For pictures: see [actualSize]; 0 for ordinary ones. */
    val pictureDpi: Int get() = actualDpi ?: 0

    /** Names this document, also after Android closed PrintJet in the background and it was reopened. */
    val id: String = dir?.name ?: "doc-${System.identityHashCode(this)}"

    val isPdf get() = kind != Kind.IMAGES

    /** The PDF asks for it: an ID card's page (see scan/PdfWriter.kt). */
    private val asksForRealSize = pdfFile?.let(::asksForRealSize) == true

    /** Prints at its real size whatever the paper (the passport sheet, a page with an ID card); Fit and Fill don't apply. */
    val actualSize get() = actualDpi != null || asksForRealSize

    /** Size of a source page in points (PDF) or pixels (image), before any rotation. */
    fun sourceSize(index: Int): Pair<Int, Int> = synchronized(lock) {
        val r = renderer
        if (r != null) {
            r.openPage(index).use { it.width to it.height }
        } else {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(images[index].path, o)
            if (exifRotation(images[index]) % 180 != 0) o.outHeight to o.outWidth else o.outWidth to o.outHeight
        }
    }

    private var sizes: List<Pair<Double, Double>>? = null

    /**
     * Every page's size ([sourceSize]), worked out once. Opens each PDF page or reads each
     * picture's header, so call it off the main thread the first time. An actual-size picture's
     * size is in points at its own DPI, so [Fit.ACTUAL] draws it at its real size, as for a PDF.
     */
    fun pageSizes(): List<Pair<Double, Double>> = synchronized(lock) {
        sizes ?: (0 until pageCount).map { i ->
            val (w, h) = sourceSize(i)
            val k = actualDpi?.let { 72.0 / it } ?: 1.0
            (w * k).coerceAtLeast(1.0) to (h * k).coerceAtLeast(1.0)
        }.also { sizes = it }
    }

    /**
     * The options as they apply to this document. An actual-size picture (the passport sheet)
     * prints one to a sheet, on one side, at 100 %, centred, turned to suit the paper and with no
     * margin to clip it, whatever was saved for the printer; any other document keeps [settings].
     * One side: the sheet has no back, and a printer set to print both sides would otherwise get
     * a blank back page and turn the (often 4 × 6 photo) paper over for it.
     */
    fun settingsFor(settings: PrintSettings): PrintSettings =
        if (!actualSize) settings
        else settings.copy(
            layout = Layout.SINGLE, borderLines = false, docFit = Fit.ACTUAL, scalePercent = 100,
            orientation = Orientation.AUTO, margins = Margins.NONE, position = Position.CENTER,
            sides = TwoSided.ONE
        )

    /** The source page alone, with its long edge about [maxEdge] pixels, for page pickers. */
    fun thumbnail(index: Int, maxEdge: Int): Bitmap {
        val (w, h) = pageSizes()[index]
        val s = maxEdge / maxOf(w, h)
        return sourceBitmap(index, (w * s).toInt().coerceAtLeast(1), (h * s).toInt().coerceAtLeast(1))
    }

    /**
     * Draws one side of a sheet laid out by [Imposition] onto white portrait paper of
     * [widthPx] x [heightPx]: every page in its cell, scaled, turned and clipped as the settings
     * say, with border or cut lines. The preview and every output format use this.
     */
    fun renderFace(face: Face, requested: PrintSettings, widthPx: Int, heightPx: Int, grey: Boolean = false): Bitmap {
        val settings = settingsFor(requested)
        val sheet = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        sheet.eraseColor(Color.WHITE)
        val pw = settings.paper.widthPt.toFloat()
        val ph = settings.paper.heightPt.toFloat()
        val px = widthPx / pw
        val canvas = Canvas(sheet)
        canvas.scale(px, heightPx / ph)
        if (face.rotated180) {
            canvas.translate(pw, ph)
            canvas.rotate(180f)
        }
        if (face.landscape) {
            // Logical landscape coordinates onto the portrait sheet.
            canvas.translate(pw, 0f)
            canvas.rotate(90f)
        }
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        if (grey) paint.colorFilter = GREY
        // An actual-size picture takes the document scaling (actual size) that settingsFor chose.
        val scaling = settings.scaling(photos = kind == Kind.IMAGES && !actualSize)
        // Bitmaps for one page never exceed the sheet's own size, so posters and big crops stay
        // within the memory a single page already needs.
        val maxPixels = widthPx.toLong() * heightPx
        for (p in face.placements) {
            val area = Imposition.area(p)
            val (rect, rotate) = Imposition.placeIn(area, pageSizes()[p.item], scaling, settings.scalePercent, settings.orientation, settings.position)
            val w = (if (rotate) rect.h else rect.w).toFloat()
            val h = (if (rotate) rect.w else rect.h).toFloat()
            var bw = w * px
            var bh = h * px
            val pixels = bw.toDouble() * bh
            if (pixels > maxPixels) {
                val k = Math.sqrt(maxPixels / pixels).toFloat()
                bw *= k
                bh *= k
            }
            val content = sourceBitmap(p.item, bw.toInt().coerceAtLeast(1), bh.toInt().coerceAtLeast(1))
            canvas.save()
            canvas.clipRect(p.cell.x.toFloat(), p.cell.y.toFloat(), p.cell.right.toFloat(), p.cell.bottom.toFloat())
            canvas.translate(rect.centerX.toFloat(), rect.centerY.toFloat())
            if (rotate) canvas.rotate(90f)
            canvas.drawBitmap(content, null, RectF(-w / 2, -h / 2, w / 2, h / 2), paint)
            canvas.restore()
            content.recycle()
        }
        val lines = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 0.5f
            color = Color.rgb(140, 140, 140)
        }
        if (settings.borderLines || settings.layout.isPoster) {
            for (c in face.cells) canvas.drawRect(c.x.toFloat(), c.y.toFloat(), c.right.toFloat(), c.bottom.toFloat(), lines)
        }
        return sheet
    }

    /** The source page alone, at about [w] x [h] pixels (unrotated orientation). */
    private fun sourceBitmap(index: Int, w: Int, h: Int): Bitmap = synchronized(lock) {
        val r = renderer
        if (r != null) {
            r.openPage(index).use { page ->
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                bmp
            }
        } else {
            decodeImage(images[index], maxOf(w, h))
        }
    }

    /**
     * A PDF with one page per face, on the chosen paper, drawn at [dpi]. Used for pictures, and
     * for a PDF whose pages are rearranged or only partly printed.
     */
    fun writeFacesPdf(out: File, faces: List<Face>, settings: PrintSettings, dpi: Int, onPage: (Int) -> Unit) {
        val doc = PdfDocument()
        try {
            val (pw, ph) = settings.paper.widthPt to settings.paper.heightPt
            faces.forEachIndexed { n, face ->
                onPage(n)
                val page = doc.startPage(PdfDocument.PageInfo.Builder(pw, ph, n + 1).create())
                if (face.placements.isNotEmpty() || face.cells.isNotEmpty()) {
                    val bmp = renderFace(face, settings, pw * dpi / 72, ph * dpi / 72, grey = !settings.color)
                    page.canvas.drawBitmap(bmp, null, RectF(0f, 0f, pw.toFloat(), ph.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
                    bmp.recycle()
                }
                doc.finishPage(page)
            }
            FileOutputStream(out).use { doc.writeTo(it) }
        } finally {
            doc.close()
        }
    }

    /**
     * What [reopen] needs to open this document again after Android closed PrintJet in the
     * background (its files stay in the cache); null for one with no folder of its own, and for
     * a private one, which whoever opens PrintJet next would see without its PIN.
     */
    fun savedState(): Bundle? {
        val d = dir?.takeUnless { isPrivate } ?: return null
        // Files by their names in the folder, so thousands of photos still fit in the saved state.
        fun name(f: File) = if (f.parentFile == d) f.name else f.path
        return Bundle().apply {
            putString(SAVED_TITLE, title)
            putString(SAVED_KIND, kind.name)
            putString(SAVED_DIR, d.path)
            putString(SAVED_PDF, pdfFile?.let(::name))
            putStringArray(SAVED_IMAGES, images.map(::name).toTypedArray())
            putInt(SAVED_DPI, actualDpi ?: 0)
            putString(SAVED_INTO, into)
            putStringArray(SAVED_FROM, from.map { it.id }.toTypedArray())
            word?.let { w ->
                putString(SAVED_WORD, name(w.source))
                putString(SAVED_WORD_KIND, w.kind.name)
                putStringArray(SAVED_WORD_NOTES, w.notes.toTypedArray())
                putBoolean(SAVED_WORD_OWN_NUMBERS, w.hasPageNumbers)
                putBoolean(SAVED_WORD_NUMBERS, w.pageNumbers)
            }
        }
    }

    // The print screen and a running job can hold the same document; it closes when both let go.
    private var holders = 1

    /** Another user of this document, such as a job still printing after the screen closed. */
    fun retain() = synchronized(lock) { holders++ }

    /** Lets go of the document; the last one to let go closes it and deletes its files. */
    override fun close() {
        synchronized(lock) {
            if (--holders > 0) return
            renderer?.close()
            renderer = null
            dir?.let(::clearFolder)
        }
    }

    companion object {
        private val GREY = android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix().apply { setSaturation(0f) })

        /** Copies [uris] into the cache and opens them; a Word file is refused (see [stage]). Blocking. */
        fun open(context: Context, uris: List<Uri>, mimeHint: String?): PrintDocument =
            when (val s = stage(context, uris, mimeHint)) {
                is Staged.Ready -> s.doc
                is Staged.Word -> {
                    s.dir.deleteRecursively()
                    error("Word files open from the share menu or Home.")
                }
                is Staged.Locked -> {
                    s.dir.deleteRecursively()
                    error("This PDF has a password.")
                }
            }

        /**
         * Copies [uris] into the cache: a PDF or pictures open at once; a Word file (by its
         * contents, its name or how it was shared) comes back to be converted. Blocking: call off
         * the main thread.
         */
        fun stage(context: Context, uris: List<Uri>, mimeHint: String?): Staged {
            require(uris.isNotEmpty()) { "Nothing to print." }
            val cr = context.contentResolver
            val dir = inputDir(context)
            val first = uris.first()
            val mime = (cr.getType(first) ?: mimeHint ?: "").lowercase()
            val name = displayName(context, first)
            val isPdf = mime == "application/pdf" || name.lowercase().endsWith(".pdf")
            if (isPdf) {
                val f = File(dir, "doc.pdf")
                copy(context, first, f)
                val title = name.removeSuffix(".pdf")
                return try {
                    Staged.Ready(PrintDocument(title, Kind.PDF, f, emptyList(), dir))
                } catch (e: SecurityException) {
                    Staged.Locked(f, title, dir)
                }
            }
            val copied = uris.mapIndexed { i, uri -> File(dir, "img$i").also { copy(context, uri, it) } }
            fun picture(f: File): Boolean {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(f.path, o)
                return o.outWidth > 0
            }
            // One file that isn't a picture: perhaps a Word document.
            if (copied.size == 1 && (WordFile.claims(mime, name) || !picture(copied[0]))) {
                val kind = WordFile.sniff(copied[0])
                if (kind != WordFile.Kind.OTHER || WordFile.claims(mime, name)) {
                    val src = File(dir, "source")
                    if (!copied[0].renameTo(src)) copied[0].copyTo(src, overwrite = true)
                    return Staged.Word(src, kind, wordTitle(name), dir)
                }
            }
            // Or plain text, which prints like shared text.
            if (copied.size == 1 && (mime.startsWith("text/") || app.printjet.files.Kind.of(name.substringAfterLast('.', "")) == app.printjet.files.Kind.TEXT) && !picture(copied[0])) {
                val words = plainText(copied[0])
                dir.deleteRecursively()
                return Staged.Ready(text(context, words, name.substringBeforeLast('.')))
            }
            val files = copied.filter(::picture)
            require(files.isNotEmpty()) { "That file isn't a picture, a PDF or a Word document PrintJet can open." }
            val title = if (files.size == 1) name.substringBeforeLast('.') else "${files.size} photos"
            return Staged.Ready(PrintDocument(title, Kind.IMAGES, null, files, dir))
        }

        /** Longer text would take minutes to lay out, and hundreds of sheets to print. */
        private const val MOST_TEXT = 2 shl 20

        private fun plainText(f: File): String {
            require(f.length() <= MOST_TEXT) { "This text is too long to print." }
            return DocText.plain(f).ifBlank { error("There is nothing in this file.") }
        }

        /** The PDF behind [locked], opened with [password]. Blocking; throws LockedPdfException when it is wrong. */
        fun unlock(context: Context, locked: Staged.Locked, password: String): PrintDocument {
            val open = File(locked.dir, "open.pdf")
            PdfTools.unlockToPrint(context, locked.file, open, password)
            check(open.renameTo(locked.file)) { "The file couldn't be opened." }
            return PrintDocument(locked.title, Kind.PDF, locked.file, emptyList(), locked.dir).apply { isPrivate = true }
        }

        /** "Report.docx" -> "Report". */
        fun wordTitle(name: String): String =
            name.substringBeforeLast('.').takeIf { name.substringAfterLast('.', "").lowercase() in setOf("doc", "docx", "docm", "dotx", "dotm", "dot", "rtf", "htm", "html") }
                ?: name.ifBlank { "Document" }

        /** The Word file behind [word] in a folder of its own, to convert it again. Blocking. */
        fun stageWordAgain(context: Context, word: WordInfo, title: String): Staged.Word {
            val dir = inputDir(context)
            val src = File(dir, "source")
            word.source.copyTo(src, overwrite = true)
            return Staged.Word(src, word.kind, title, dir)
        }

        /** The PDF [WordToPdf] made from [staged], in the same folder as the Word file. */
        fun fromWord(staged: Staged.Word, pdf: File, result: WordResult, pageNumbers: Boolean): PrintDocument =
            PrintDocument(staged.title, Kind.PDF, pdf, emptyList(), staged.dir,
                word = WordInfo(staged.file, staged.kind, result.notes, result.hasPageNumbers, pageNumbers && !result.hasPageNumbers))

        /**
         * A picture made in the app (the passport maker's sheet) that prints at its actual size:
         * [dpi] pixels per inch, centred on whatever paper is chosen.
         */
        fun actualSizeImage(context: Context, image: Bitmap, dpi: Int, title: String): PrintDocument {
            val dir = inputDir(context)
            val f = File(dir, "img0")
            FileOutputStream(f).use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            return PrintDocument(title, Kind.IMAGES, null, listOf(f), dir, actualDpi = dpi)
        }

        /**
         * Whether PrintJet made the PDF to be printed at its real size. Not for others that ask not to
         * be scaled: Fit and Fill would be missing for them. The catalog is near the end, or near
         * the start once the PDF was signed or changed in another way (PdfBox writes it first).
         */
        private fun asksForRealSize(pdf: File): Boolean = runCatching {
            RandomAccessFile(pdf, "r").use { f ->
                val part = ByteArray(minOf(f.length(), CATALOG_WITHIN).toInt())
                listOf(f.length() - part.size, 0).any { at ->
                    f.seek(at)
                    f.readFully(part)
                    PdfWriter.REAL_SIZE in String(part, Charsets.ISO_8859_1)
                }
            }
        }.getOrDefault(false)

        private const val CATALOG_WITHIN = 65_536L

        /** A PDF already on disk, such as the one Android's print framework hands the print service. */
        fun fromPdf(file: File, title: String): PrintDocument = PrintDocument(title, Kind.PDF, file, emptyList())

        private const val SAVED_TITLE = "title"
        private const val SAVED_KIND = "kind"
        private const val SAVED_DIR = "dir"
        private const val SAVED_PDF = "pdf"
        private const val SAVED_IMAGES = "images"
        private const val SAVED_DPI = "dpi"
        private const val SAVED_INTO = "into"
        private const val SAVED_FROM = "from"
        private const val SAVED_WORD = "word"
        private const val SAVED_WORD_KIND = "word_kind"
        private const val SAVED_WORD_NOTES = "word_notes"
        private const val SAVED_WORD_OWN_NUMBERS = "word_own_numbers"
        private const val SAVED_WORD_NUMBERS = "word_numbers"

        /** The folder of a document [savedState] describes, to keep it when old inputs are cleared. */
        fun savedDir(state: Bundle): File? = state.getString(SAVED_DIR)?.let(::File)

        /**
         * Opens a document again from its [savedState], after Android closed PrintJet in the
         * background. Blocking: call off the main thread. Throws when its files are gone (the
         * cache was cleared) or lie outside PrintJet's own input folder.
         */
        fun reopen(context: Context, state: Bundle): PrintDocument {
            val root = inputRoot(context).canonicalFile
            fun inside(f: File): File? = f.takeIf { it.canonicalFile.path.startsWith(root.path + File.separator) }
            val dir = state.getString(SAVED_DIR)?.let { inside(File(it)) } ?: error("That document is no longer there.")
            // A name is in the document's folder; anything else must still be in PrintJet's own.
            fun ours(name: String): File? = inside(if (File(name).isAbsolute) File(name) else File(dir, name))
            val kind = Kind.valueOf(state.getString(SAVED_KIND) ?: error("That document is no longer there."))
            val pdf = state.getString(SAVED_PDF)?.let { ours(it) ?: error("That document is no longer there.") }
            val images = state.getStringArray(SAVED_IMAGES).orEmpty().map { ours(it) ?: error("That document is no longer there.") }
            require(if (pdf != null) pdf.isFile else images.isNotEmpty() && images.all { it.isFile }) { "That document is no longer there." }
            // The Word file behind a converted PDF; without it the PDF still prints.
            val word = state.getString(SAVED_WORD)?.let { ours(it) }?.takeIf { it.isFile }?.let { src ->
                WordInfo(
                    src,
                    runCatching { WordFile.Kind.valueOf(state.getString(SAVED_WORD_KIND).orEmpty()) }.getOrDefault(WordFile.Kind.DOCX),
                    state.getStringArray(SAVED_WORD_NOTES).orEmpty().toList(),
                    state.getBoolean(SAVED_WORD_OWN_NUMBERS),
                    state.getBoolean(SAVED_WORD_NUMBERS)
                )
            }
            val tree = Library.of(context).tree
            val from = state.getStringArray(SAVED_FROM).orEmpty().mapNotNull { tree[it] }
            // It got a PIN or went into the Safe after it was opened: nobody has entered that.
            check(from.none(tree::isPrivate)) { "That document is locked." }
            return PrintDocument(
                state.getString(SAVED_TITLE) ?: "Document", kind, pdf, images, dir,
                actualDpi = state.getInt(SAVED_DPI).takeIf { it > 0 },
                word = word
            ).also { it.into = state.getString(SAVED_INTO); it.from = from }
        }

        private const val TEXT_PAGE_W = 595
        private const val TEXT_PAGE_H = 842
        private const val TEXT_MARGIN = 56f

        /** Shared text wrapped to the A4 text column, 11 pt, with the subject as a bold heading. */
        fun textLayout(text: String, subject: String?): StaticLayout {
            val body = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f; color = Color.BLACK }
            val content = android.text.SpannableStringBuilder()
            if (!subject.isNullOrBlank()) {
                content.append(subject.trim())
                content.setSpan(android.text.style.StyleSpan(Typeface.BOLD), 0, content.length, 0)
                content.setSpan(android.text.style.RelativeSizeSpan(1.45f), 0, content.length, 0)
                content.append("\n\n")
            }
            content.append(text.trim())
            val width = (TEXT_PAGE_W - 2 * TEXT_MARGIN).toInt()
            return StaticLayout.Builder.obtain(content, 0, content.length, body, width)
                .setLineSpacing(0f, 1.3f)
                .build()
        }

        /** Which lines of [layout] go on each page, never splitting a line. */
        fun textPages(layout: StaticLayout): List<IntRange> {
            val usable = TEXT_PAGE_H - 2 * TEXT_MARGIN
            val pages = mutableListOf<IntRange>()
            var line = 0
            while (line < layout.lineCount) {
                val top = layout.getLineTop(line)
                var last = line
                while (last + 1 < layout.lineCount && layout.getLineBottom(last + 1) - top <= usable) last++
                pages += line..last
                line = last + 1
            }
            return pages.ifEmpty { listOf(0..0) }
        }

        fun textTitle(text: String, subject: String?): String =
            subject?.trim()?.takeIf { it.isNotEmpty() }
                ?: text.trim().lineSequence().first().take(40).ifBlank { "Text" }

        /** Shared text (a note, a message, a link) as A4 pages. */
        fun text(context: Context, text: String, subject: String?): PrintDocument {
            val dir = inputDir(context)
            val f = File(dir, "text.pdf")
            val layout = textLayout(text, subject)
            val doc = PdfDocument()
            textPages(layout).forEachIndexed { i, lines ->
                val page = doc.startPage(PdfDocument.PageInfo.Builder(TEXT_PAGE_W, TEXT_PAGE_H, i + 1).create())
                val top = layout.getLineTop(lines.first).toFloat()
                page.canvas.apply {
                    save()
                    translate(TEXT_MARGIN, TEXT_MARGIN - top)
                    clipRect(0f, top, layout.width.toFloat(), layout.getLineBottom(lines.last).toFloat())
                    layout.draw(this)
                    restore()
                }
                doc.finishPage(page)
            }
            FileOutputStream(f).use { doc.writeTo(it) }
            doc.close()
            return PrintDocument(textTitle(text, subject), Kind.PDF, f, emptyList(), dir)
        }

        /** The test page, as a one-page PDF naming the printer. */
        fun testPage(context: Context, printerName: String): PrintDocument {
            val dir = inputDir(context)
            val f = File(dir, "test-page.pdf")
            val doc = PdfDocument()
            val page = doc.startPage(PdfDocument.PageInfo.Builder(595, 842, 1).create())
            IppPrinter.drawTestPage(page.canvas, 595f, 842f, printerName)
            doc.finishPage(page)
            FileOutputStream(f).use { doc.writeTo(it) }
            doc.close()
            return PrintDocument("Test page", Kind.TEST_PAGE, f, emptyList(), dir)
        }

        private fun inputRoot(context: Context) = File(context.cacheDir, "print-input")

        /** A new folder per document, so opening another file never touches one still printing. */
        private fun inputDir(context: Context): File =
            File(inputRoot(context), System.nanoTime().toString()).apply { mkdirs() }

        /** Clears files left by documents from an earlier run. Only call when no job is running. */
        fun clearOldInputs(context: Context, keep: Set<File> = emptySet()) {
            inputRoot(context).listFiles()?.filter { it !in keep }?.forEach(::clearFolder)
        }

        private fun copy(context: Context, uri: Uri, to: File) {
            val input = context.contentResolver.openInputStream(uri) ?: error("Couldn't open the file.")
            input.use { i -> FileOutputStream(to).use { o -> i.copyTo(o) } }
        }

        private fun displayName(context: Context, uri: Uri): String {
            runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0)?.let { return it }
                }
            }
            return uri.lastPathSegment?.substringAfterLast('/') ?: "Document"
        }

        private fun exifRotation(f: File): Int = runCatching {
            when (ExifInterface(f.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90
                ExifInterface.ORIENTATION_ROTATE_180 -> 180
                ExifInterface.ORIENTATION_ROTATE_270 -> 270
                else -> 0
            }
        }.getOrDefault(0)

        /** Decodes with a sample size so the long edge is near [maxEdge], upright per EXIF. */
        private fun decodeImage(f: File, maxEdge: Int): Bitmap {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.path, bounds)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxEdge) sample *= 2
            val bmp = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: error("Couldn't read the picture.")
            val rot = exifRotation(f)
            if (rot == 0) return bmp
            val turned = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rot.toFloat()) }, true)
            if (turned !== bmp) bmp.recycle()
            return turned
        }
    }
}
