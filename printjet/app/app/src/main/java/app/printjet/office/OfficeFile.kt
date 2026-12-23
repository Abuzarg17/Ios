package app.printjet.office

import android.content.Context
import android.telephony.TelephonyManager
import app.printjet.office.OfficePages.with
import app.printjet.pdftools.PdfTools
import app.printjet.word.DocxHtml
import app.printjet.word.DocxPackage
import app.printjet.word.HtmlPdf
import app.printjet.word.PageSetup
import app.printjet.word.WordException
import app.printjet.word.WordHtml
import app.printjet.word.WordOptions
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** One sheet or document of an Office file, or all slides of a presentation: a web page of its own, without anything from the internet. */
class OfficePart internal constructor(val title: String, internal val page: WordHtml, internal val shape: Shape, /** [title] is written in the file, not made from its name. */ internal val hasTitle: Boolean = false) {

    /** How a page is fitted to the screen. */
    internal enum class Shape {
        /** Text that runs over the screen's width, and can also be looked at on its paper. */
        WORD,
        /** Text or a web page: as wide as the screen. */
        TEXT,
        /** A table: at its own size, to scroll over. */
        SHEET,
        /** Slides: all of their width on the screen. */
        SLIDES
    }

    val html: String get() = page.html
}

/** Word, Excel, PowerPoint, CSV and text files as web pages: to look at (ui/OfficeView.kt) and to turn into PDFs. */
object OfficeFile {

    private val WORD = setOf("docx", "docm", "dotx", "dotm", "doc", "dot", "rtf")
    private val EXCEL = setOf("xlsx", "xlsm", "xltx", "xltm", "xls", "xlt", "csv", "tsv")
    private val SLIDES = setOf("pptx", "pptm", "ppsx", "ppsm", "potx", "potm", "ppt", "pps", "pot")
    private val TEXT = setOf("txt", "text", "md", "log", "html", "htm", "xhtml", "xml")
    /** Office files too, which [read] refuses with what to do instead. */
    private val OTHERS = setOf("odt", "ods", "odp", "xlsb")

    /** How many rows of a sheet are shown; its PDF has all of them. */
    internal const val ROWS = 2000

    /** The same for its columns. */
    internal const val COLUMNS = 500

    /** Whether [read] knows files with this ending. */
    fun canRead(extension: String): Boolean = extension.lowercase().let { it in WORD || it in EXCEL || it in SLIDES || it in TEXT }

    /** What to do with an Office file of a kind that [canRead] doesn't know; null if there is nothing to say about [file]. */
    internal fun wayOut(file: File): String? = if (file.extension.lowercase() !in OTHERS) null else try {
        reading { typeOf(file) }
        null
    } catch (e: WordException) {
        e.message
    }

    /** Throws a sentence for the user when the file is damaged, locked or of another kind. */
    suspend fun read(context: Context, file: File): List<OfficePart> = withContext(Dispatchers.IO) {
        val paper = paper(context)
        val going = going()
        reading {
            when (val type = typeOf(file)) {
                Type.XLSX, Type.XLS, Type.CSV -> sheets(file, type, ROWS, going).map { OfficePart(it.name, sheetPage(it, going), OfficePart.Shape.SHEET, hasTitle = type != Type.CSV) }
                    .ifEmpty { listOf(OfficePart(file.nameWithoutExtension, message("There are no sheets in this file."), OfficePart.Shape.TEXT)) }
                Type.PPTX, Type.PPT -> listOf(OfficePart(file.nameWithoutExtension, OfficePages.stacked(slides(file, type, going)), OfficePart.Shape.SLIDES))
                Type.HTML -> listOf(OfficePart(file.nameWithoutExtension, TextPages.webPage(TextPages.web(file), paper), OfficePart.Shape.TEXT))
                Type.TEXT -> listOf(OfficePart(file.nameWithoutExtension, OfficePages.flowing(TextPages.screen(text(file), paper), onPaper = false), OfficePart.Shape.TEXT))
                else -> listOf(OfficePart(file.nameWithoutExtension, OfficePages.flowing(word(file, type, paper, going).let { if (it.hasMarginText) it.with(it.notes + ON_PAPER) else it }, onPaper = false), OfficePart.Shape.WORD))
            }
        }
    }

    /** A part as the viewer shows it: a Word file fitted to the screen, or [onPaper]. */
    internal suspend fun page(part: OfficePart, onPaper: Boolean): WordHtml =
        if (part.shape != OfficePart.Shape.WORD || !onPaper) part.page else withContext(Dispatchers.IO) { reading { OfficePages.flowing(part.page, true) } }

    private var tidied = false

    private fun work(context: Context) = File(context.cacheDir, "office")

    /** Deletes what is left of PDFs that were being made when Android ended PrintJet: when it starts, before any other is made. */
    @Synchronized
    fun tidy(context: Context) {
        if (!tidied) work(context).deleteRecursively()
        tidied = true
    }

    /** For tests: as after a new start. */
    internal fun forgetTidied() {
        tidied = false
    }

    /** Throws when the job this is called in was cancelled: reading a file doesn't stop by itself. */
    private suspend fun going(): () -> Unit = currentCoroutineContext()[Job].let { job -> { job?.ensureActive() } }

    /**
     * Writes the file as a PDF to [out]: the sheets or slides one after the other, on the file's
     * own paper, or else on Letter in the USA and Canada and A4 elsewhere. If it fails, [out] is
     * left as it was. While PrintJet is open (see [HtmlPdf]). Gives back what was left out, in
     * sentences for the user.
     */
    suspend fun toPdf(context: Context, file: File, out: File): List<String> = withContext(Dispatchers.IO) {
        val paper = paper(context)
        tidy(context)
        val going = going()
        val dir = File(work(context), "${UUID.randomUUID()}").apply { mkdirs() }
        val notes = LinkedHashSet<String>()
        try {
            val pages = reading {
                when (val type = typeOf(file)) {
                    Type.XLSX, Type.XLS, Type.CSV -> sheets(file, type, Int.MAX_VALUE, going).map { SheetHtml(it, going = going) }.onEach { notes += it.notes }.filter { !it.isEmpty }.let { all ->
                        if (all.isEmpty()) throw WordException(if (notes.isEmpty()) "There is nothing in this spreadsheet to make a PDF of." else "There are no filled cells in this spreadsheet. ${notes.joinToString(" ")}")
                        all.asSequence().flatMap { it.papers(paper, named = all.size > 1) }
                    }
                    Type.PPTX, Type.PPT -> sequenceOf(slides(file, type, going))
                    Type.HTML -> sequenceOf(TextPages.webPage(TextPages.web(file), paper))
                    Type.TEXT -> TextPages.papers(text(file), paper)
                    else -> sequenceOf(word(file, type, paper, going))
                }.iterator()
            }
            val parts = ArrayList<File>()
            while (reading { pages.hasNext() }) {
                currentCoroutineContext().ensureActive()
                val part = File(dir, "${parts.size}.pdf")
                HtmlPdf.write(context, reading { pages.next() }.also { notes += it.notes }, part)
                parts += part
            }
            val whole = if (parts.size == 1) parts[0] else File(dir, "all.pdf").also { all ->
                PdfTools.init(context)
                try {
                    PdfTools.merge(parts, all)
                } catch (e: OutOfMemoryError) {
                    throw WordException(TOO_BIG)
                }
            }
            currentCoroutineContext().ensureActive()
            // Moved in one step where it can be, so that no half of it is ever left beside the other files.
            if (whole.renameTo(out)) return@withContext notes.toList()
            val ready = File(out.path + ".part")
            try {
                whole.copyTo(ready, overwrite = true)
                if (!ready.renameTo(out)) throw WordException("The PDF couldn't be saved. Check that there is free space on the phone.")
            } catch (e: java.io.IOException) {
                throw WordException("The PDF couldn't be saved. Check that there is free space on the phone.")
            } finally {
                ready.delete()
            }
            notes.toList()
        } finally {
            withContext(NonCancellable) { dir.deleteRecursively() }
        }
    }

    // ---- what a file is ----

    private enum class Type { DOCX, DOC, RTF, XLSX, XLS, CSV, PPTX, PPT, HTML, TEXT }

    /** By its contents first: many a .doc is a web page and many an .xls a text table. */
    private fun typeOf(file: File): Type {
        val ending = file.extension.lowercase()
        if (!file.isFile || file.length() == 0L) throw WordException("This file is empty.")
        val head = file.inputStream().use { s -> ByteArray(1024).let { b -> b.copyOf(s.read(b).coerceAtLeast(0)) } }
        if (head.size > 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() && head[2] == 3.toByte()) return zipped(file)
        if (head.size > 8 && head[0] == 0xD0.toByte() && head[1] == 0xCF.toByte() && head[2] == 0x11.toByte() && head[3] == 0xE0.toByte()) return old(file)
        val wide = when { head.size < 2 -> null; head[0] == 0xFF.toByte() && head[1] == 0xFE.toByte() -> Charsets.UTF_16LE; head[0] == 0xFE.toByte() && head[1] == 0xFF.toByte() -> Charsets.UTF_16BE; else -> null }
        val start = String(head, wide ?: Charsets.ISO_8859_1).trimStart('\uFEFF', '\u00EF', '\u00BB', '\u00BF', ' ', '\r', '\n', '\t').lowercase()
        return when {
            start.startsWith("{\\rtf") -> Type.RTF
            start.startsWith("%pdf") -> throw WordException("This is a PDF, although its name says otherwise. Rename it to end in .pdf.")
            ending == "html" || ending == "htm" || ending == "xhtml" -> Type.HTML
            ending in WORD && TextPages.isArchive(start) || ending in EXCEL && TextPages.isArchive(start) -> Type.HTML
            ending in WORD || ending in EXCEL && ending != "csv" && ending != "tsv" -> when {
                start.startsWith("<!doctype html") || start.startsWith("<html") || "<html" in start || "<table" in start -> Type.HTML
                ending == "xls" && !start.startsWith("<") -> Type.CSV
                "excel.sheet" in start || "office:spreadsheet" in start -> throw WordException("This spreadsheet is saved as XML, a format of Excel 2003, which PrintJet can't read. Open it in Excel and save it as .xlsx.")
                "word.document" in start || "/wordml" in start || "xmlpackage" in start -> throw WordException("This document is saved as XML, a format of Word 2003, which PrintJet can't read. Open it in Word and save it as .docx.")
                else -> throw WordException("This file is damaged, or of another kind than its name says.")
            }
            ending == "csv" || ending == "tsv" -> Type.CSV
            ending in SLIDES -> throw WordException("This PowerPoint file is damaged and can't be opened.")
            ending in TEXT -> Type.TEXT
            else -> throw WordException("PrintJet can't read this kind of file.")
        }
    }

    private fun zipped(file: File): Type {
        val names = try {
            ZipFile(file).use { z -> z.entries().asSequence().take(20_000).map { it.name.trimStart('/').lowercase() }.toSet() }
        } catch (e: java.util.zip.ZipException) {
            throw WordException("This file is damaged and can't be opened. If it was downloaded, download it again.")
        }
        val main = DocxPackage(file).use { it.documentPath.lowercase() }
        return when {
            main.startsWith("word/") && main in names || "word/document.xml" in names -> Type.DOCX
            "xl/workbook.bin" in names -> throw WordException("This is a binary Excel file (.xlsb), which PrintJet can't read. Open it in Excel and save it as .xlsx.")
            main.startsWith("xl/") && main in names -> Type.XLSX
            main.startsWith("ppt/") && main in names -> Type.PPTX
            "mimetype" in names && "content.xml" in names -> throw WordException("This is an OpenDocument file, which PrintJet can't read. Open it in LibreOffice and save it as .docx, .xlsx or .pptx.")
            else -> throw WordException("This file is damaged, or of another kind than its name says.")
        }
    }

    private fun old(file: File): Type {
        val ole = OleFile(file)
        return when {
            "EncryptedPackage" in ole && file.extension.lowercase() in EXCEL -> throw WordException("This file is locked with a password. Open it in Excel, remove the password and try again. If Excel doesn't ask for one, the workbook's own protection locks it: switch that off and save the file again.")
            "EncryptedPackage" in ole -> throw WordException("This file is locked with a password. Open it in the app it was made with, remove the password and try again.")
            "Workbook" in ole || "Book" in ole -> Type.XLS
            "WordDocument" in ole -> Type.DOC
            "PowerPoint Document" in ole -> Type.PPT
            // PowerPoint 4 and 95 kept a presentation under this name.
            "PP40" in ole -> throw WordException(PptFile.TOO_OLD)
            else -> throw WordException("PrintJet can't read this kind of file.")
        }
    }

    // ---- reading ----

    private fun word(file: File, type: Type, paper: PageSetup, going: () -> Unit): WordHtml = when (type) {
        Type.DOC -> DocReader(OleFile(file), paper, going = going).read()
        Type.RTF -> RtfReader(file, paper, going = going).read()
        else -> DocxPackage(file).use { DocxHtml(it, WordOptions(fallbackPage = paper), going).convert() }
    }

    private fun sheets(file: File, type: Type, rows: Int, going: () -> Unit): List<Sheet> = when (type) {
        Type.XLSX -> DocxPackage(file).use { XlsxReader(it, rows, Locale.getDefault(), going).read() }
        Type.XLS -> XlsReader(OleFile(file), rows, Locale.getDefault(), going).read()
        else -> listOf(TextPages.sheet(file.nameWithoutExtension, TextPages.decode(file), rows, tabs = file.extension.equals("tsv", ignoreCase = true), going))
    }

    private fun sheetPage(sheet: Sheet, going: () -> Unit): WordHtml = SheetHtml(sheet, COLUMNS, going).let { if (it.isEmpty) message(if (it.notes.isEmpty()) "This sheet is empty." else "There are no filled cells in this sheet.").with(it.notes) else OfficePages.forScreen(it.page()) }

    private fun slides(file: File, type: Type, going: () -> Unit): WordHtml = if (type == Type.PPT) PptReader(OleFile(file), going).read() else DocxPackage(file).use { PptxReader(it, going).read() }

    private fun text(file: File): String = TextPages.decode(file).let { if (file.extension.equals("xml", ignoreCase = true)) TextPages.tidyXml(it) else it }

    private fun message(text: String): WordHtml = OfficePages.forScreen(OfficePages.document("<p>$text</p>", "html body{width:auto;padding:16px;color:#444}"))

    /** Letter in the USA and Canada, by the SIM card or the network, otherwise A4. */
    private fun paper(context: Context): PageSetup {
        // A device that can't phone may throw instead of saying that it doesn't know.
        fun ask(what: TelephonyManager.() -> String?) = runCatching { context.getSystemService(TelephonyManager::class.java)?.what() }.getOrNull()
        val country = listOf(ask { simCountryIso }, ask { networkCountryIso }, Locale.getDefault().country).firstOrNull { !it.isNullOrBlank() }.orEmpty()
        return if (country.uppercase() in setOf("US", "CA")) PageSetup.LETTER else PageSetup.A4
    }

    private const val ON_PAPER = "Headers and footers stand only on paper and in a PDF."

    private const val TOO_BIG = "This file is too big for this phone's memory."

    /** Whatever goes wrong in a file from somewhere becomes a sentence. */
    private inline fun <T> reading(block: () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: WordException) {
        throw e
    } catch (e: OutOfMemoryError) {
        throw WordException(TOO_BIG)
    } catch (e: StackOverflowError) {
        throw WordException("This file is damaged and can't be opened.")
    } catch (e: Exception) {
        android.util.Log.w("PrintJet", "office file", e)
        throw WordException("This file is damaged and can't be opened.")
    }
}
