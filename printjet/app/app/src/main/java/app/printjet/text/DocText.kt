package app.printjet.text

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.text.Html
import android.util.Log
import app.printjet.docscan.OcrScript
import app.printjet.docscan.TextReader
import app.printjet.files.Doc
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.office.OfficeFile
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.PdfTools
import app.printjet.pdftools.fit
import app.printjet.scan.PageText
import app.printjet.scan.ScanImaging
import app.printjet.text.LittleText.FEW
import app.printjet.word.WordException
import java.io.File
import java.util.zip.ZipFile
import javax.xml.parsers.SAXParserFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler

/**
 * The text of a document, page by page, for every tool that needs it: search in My files, Get
 * text, Read aloud, Convert, Translate. A PDF gives its own text; pages without any, and
 * pictures, are read by Google's reader on the phone.
 */
object DocText {

    /** Replaced in tests. */
    internal var reader: TextReader = TextReader.MlKit

    /** Long edge of a page picture to read, about 220 dpi on A4: more doesn't read better. */
    const val EDGE = 2500

    /** The long edge to read a picture at that has one of [long] pixels: very large ones keep more, for small print. */
    fun edgeFor(long: Int): Int = if (long <= EDGE * 2) minOf(long, EDGE) else long / 2

    /** Whether there is a way to get text from a file of this kind. */
    fun has(kind: Kind): Boolean = kind == Kind.PDF || kind == Kind.PICTURE || kind == Kind.WORD || kind == Kind.SLIDES || kind == Kind.TEXT

    /** The same for one document: OpenDocument texts and presentations count as Word and PowerPoint files, but can't be read. */
    fun has(doc: Doc): Boolean = has(doc.kind) && (doc.kind != Kind.WORD && doc.kind != Kind.SLIDES || OfficeFile.canRead(doc.extension))

    /**
     * The text of the first [most] pages of [file]; a file without pages counts as one. [script]
     * null finds the writing out. [onPage] hears how many are done, and of how many. A page that
     * can't be read is empty. Throws LockedPdfException for a PDF with a password, and a sentence
     * for the user when nothing can be read.
     */
    suspend fun read(
        context: Context, file: File, script: OcrScript? = OcrScript.wanted(context), most: Int = Int.MAX_VALUE, onPage: (done: Int, of: Int) -> Unit = { _, _ -> }
    ): List<String> = pages(context, file, script, most, onPage = onPage).map { it?.text.orEmpty() }

    /**
     * The same with the places of the text. Pages that [before] has are taken from there; a page
     * that couldn't be read is null. [onRead] gets each page as soon as it is recognized.
     */
    internal suspend fun pages(
        context: Context, file: File, script: OcrScript?, most: Int = Int.MAX_VALUE, before: List<TextPage?> = emptyList(),
        onPage: (done: Int, of: Int) -> Unit = { _, _ -> }, onRead: (page: Int, TextPage) -> Unit = { _, _ -> }
    ): List<TextPage?> = withContext(Dispatchers.IO) {
        when (Kind.of(file.extension)) {
            Kind.TEXT -> listOf(unplaced(plain(file)))
            Kind.WORD -> listOf(unplaced(word(context, file)))
            Kind.SLIDES -> slides(context, file).take(most).map(::unplaced)
            Kind.PICTURE -> before.takeIf { it.singleOrNull() != null } ?: run {
                onPage(0, 1)
                val page = picture(file, script)
                onRead(0, page)
                onPage(1, 1)
                listOf(page)
            }
            Kind.PDF -> pdf(context, file, script, most, before, onPage, onRead)
            else -> error("There is no text to read in this kind of file.")
        }
    }

    private fun unplaced(text: String) = TextPage(listOf(TextPiece(0, Box(0f, 0f, 1f, 1f), text)), TextSource.SEEN)

    private fun picture(file: File, script: OcrScript?): TextPage {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(file.path, it) }
        val picture = scaled(edgeFor(maxOf(size.outWidth, size.outHeight, 1))) { ScanImaging.decodeUpright(file, it) } ?: error("This picture can't be read.")
        return try {
            PageReader(script).read(picture)
        } catch (e: Exception) {
            Log.w("PrintJet", "picture not read", e)
            error(NOT_READ)
        }
    }

    /** A picture [draw] makes with this long edge, or half of it if the phone hasn't got the memory. */
    private fun <T> scaled(edge: Int, draw: (Int) -> T): T = try {
        draw(edge)
    } catch (e: OutOfMemoryError) {
        draw(minOf(edge, EDGE) / 2)
    }

    /** Whether a page of a PDF brings text of its own worth keeping, and has none in a picture that wasn't read. */
    internal fun TextPage.isEnough() = hasOwn() && pictureRead != false

    internal fun TextPage.hasOwn() = LittleText.letters(text) >= FEW

    /** What counts for a page with this text of its own, now that its picture was [read]. */
    internal fun TextPage?.orRead(read: TextPage): TextPage = when {
        this == null -> read
        // Nothing found on the picture: the little that the page brings is better.
        !hasOwn() -> if (read.text.isBlank()) this else read
        LittleText.isMore(LittleText.letters(read.text), LittleText.letters(text)) -> read
        else -> copy(pictureRead = true)
    }

    private suspend fun pdf(
        context: Context, file: File, script: OcrScript?, most: Int, before: List<TextPage?>, onPage: (Int, Int) -> Unit, onRead: (Int, TextPage) -> Unit
    ): List<TextPage?> {
        PdfTools.init(context)
        val job = currentCoroutineContext()
        val own = OwnText.of(file, most) { job.ensureActive() }
        val all = own.mapIndexed { i, p -> before.getOrNull(i)?.takeIf { it.pictureRead != false } ?: p?.takeIf { it.isEnough() } }.toMutableList()
        val without = all.indices.filter { all[it] == null }
        if (without.isEmpty()) return all.also { onPage(it.size, it.size) }
        val reader = PageReader(script)
        var problem: Exception? = null
        PdfPictures.open(file).use { pages ->
            without.forEachIndexed { i, page ->
                job.ensureActive()
                onPage(i, without.size)
                try {
                    all[page] = own[page].orRead(reader.read(scaled(EDGE) { pages.fit(page, it) })).also { onRead(page, it) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("PrintJet", "page ${page + 1} not read", e)
                    problem = e
                }
            }
        }
        if (problem != null && all.all { it == null }) error(NOT_READ)
        onPage(without.size, without.size)
        // Its picture couldn't be read, but its own words are there; it counts as not read.
        return all.mapIndexed { i, p -> p ?: own[i]?.takeIf { it.pictureRead == false } }
    }

    const val NOT_READ = "The text couldn't be read. The first time, Google Play services has to download the reader. Try again in a minute, with internet."

    /** A text file as text, whatever its encoding; web pages and XML without their tags. */
    fun plain(file: File): String {
        val bytes = file.readBytes()
        val text = when {
            bytes.size > 1 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            bytes.size > 1 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
            else -> runCatching { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString() }.getOrElse { String(bytes, charset("windows-1252")) }
        }.removePrefix("\uFEFF").replace("\r\n", "\n")
        return if (file.extension.lowercase() in setOf("html", "htm", "xml")) text.replace(Regex("(?is)<(script|style).*?</\\1>"), "").replace(Regex("<[^>]*>"), " ") else text
    }

    /** The paragraphs of a Word file, one line each; its tables cell by cell. */
    private suspend fun word(context: Context, file: File): String {
        val text = StringBuilder()
        runCatching {
            ZipFile(file).use { zip ->
                val xml = checkNotNull(zip.getEntry("word/document.xml"))
                SAXParserFactory.newInstance().apply { isNamespaceAware = false }.newSAXParser().parse(zip.getInputStream(xml), object : DefaultHandler() {
                    var inText = false
                    override fun startElement(uri: String?, local: String?, name: String, a: Attributes?) {
                        when (name) {
                            "w:t" -> inText = true
                            "w:tab" -> text.append('\t')
                            "w:br", "w:cr" -> text.append('\n')
                        }
                    }
                    override fun endElement(uri: String?, local: String?, name: String) {
                        when (name) {
                            "w:t" -> inText = false
                            "w:p" -> text.append('\n')
                        }
                    }
                    override fun characters(c: CharArray, start: Int, length: Int) {
                        if (inText) text.append(c, start, length)
                    }
                })
            }
        }.onFailure { return shown(context, file) }
        return text.toString().trim()
    }

    /** The same for a Word file that is no .docx inside (.doc, .rtf, a web page under Word's name), from the page the viewer shows. */
    private suspend fun shown(context: Context, file: File): String = try {
        OfficeFile.read(context, file).joinToString("\n") { words(it.html) }
    } catch (e: WordException) {
        error(e.message.orEmpty())
    } catch (e: OutOfMemoryError) {
        error("This file is too big for this phone's memory.")
    }

    /** The text of a presentation, one page for each slide; titles come first, as in the page the viewer shows. */
    private suspend fun slides(context: Context, file: File): List<String> = try {
        OfficeFile.read(context, file).flatMap { part ->
            // What comes before the first slide is the page's head; what follows a slide's end are the notes on the whole file.
            // A bullet or a number is a box of its own in the page: a space keeps it apart from the first word.
            part.html.split("<section class=\"slide\"").drop(1).map { words("<section" + it.substringBefore("</section>").replace(BULLET, "$0 ")) }
        }
    } catch (e: WordException) {
        error(e.message.orEmpty())
    } catch (e: OutOfMemoryError) {
        error("This file is too big for this phone's memory.")
    }

    private val BULLET = Regex("<span class=\"b\"[^>]*>[^<]*</span>")

    private fun words(page: String): String = Html.fromHtml(
        page.replace(Regex("(?is)<(script|style|title)\\b.*?</\\1>|<img\\b[^>]*>"), "").replace("<span class=\"t\"></span>", "\t")
            // Each cell gets a line. Without their looks, which would only take time here.
            .replace(Regex("(?i)<(/?)t[dh]\\b[^>]*>"), "<$1p>").replace(Regex("<(/?\\w+)[^>]*>"), "<$1>"),
        Html.FROM_HTML_MODE_COMPACT
    ).toString().trim()

    private const val KEPT = "text.json"

    private fun kept(library: Library, doc: Doc) = File(library.side(doc), KEPT)

    /**
     * The text of a document in My files as it was read before, or null if it wasn't. Quick: no
     * reading. With [all] false also if a picture on one of its pages may say more than is known.
     */
    fun known(library: Library, doc: Doc, all: Boolean = true): List<String>? = runCatching {
        val o = JSONObject(kept(library, doc).readText())
        if (all && o.optJSONArray("layout")?.let(TextPage::list).orEmpty().any { it?.pictureRead == false }) return@runCatching null
        val a = o.getJSONArray("pages")
        (0 until a.length()).map { a.getString(it) }
    }.getOrNull()

    /** The pages read so far, with places; null for those that weren't, and empty if none was. */
    internal fun layout(library: Library, doc: Doc): List<TextPage?> = runCatching {
        TextPage.list(JSONObject(kept(library, doc).readText()).getJSONArray("layout")).map { p -> p?.takeIf { it.pictureRead != false } }
    }.getOrDefault(emptyList())

    /** Keeps the text of a document in My files with it, for the next time and for search. */
    fun keep(library: Library, doc: Doc, pages: List<String>) = keep(library, doc, JSONObject().put("pages", JSONArray(pages)))

    /** The same with places. While pages are missing, [known] still says that the document isn't read. */
    internal fun keepLayout(library: Library, doc: Doc, pages: List<TextPage?>) = keep(library, doc, json(pages))

    private fun keep(library: Library, doc: Doc, what: JSONObject) {
        // The file was deleted or changed while it was read: this isn't its text.
        if (library.tree[doc.id]?.changed != doc.changed) return
        runCatching { write(kept(library, doc), what) }
    }

    /** Writes [pages] into a side folder that is still to become a document's. */
    internal fun keepIn(side: File, pages: List<TextPage?>) = write(File(side, KEPT), json(pages))

    /** The same without places. */
    fun keep(side: File, pages: List<String>) {
        runCatching { write(File(side, KEPT), JSONObject().put("pages", JSONArray(pages))) }
    }

    /**
     * Takes what was read along from one side folder to another, for a new file of [count] pages. [pages]
     * says which of the old ones each is, null for one from elsewhere; if it isn't said they are the same.
     * Those in [anew] say something else now, or stand another way: they are read again. Blocking.
     */
    internal fun follow(from: File, to: File, count: Int, pages: List<Int?>?, anew: Set<Int>) {
        val old = runCatching { JSONObject(File(from, KEPT).readText()) }.getOrNull() ?: return
        val which = List(count) { i -> (if (pages == null) i else pages.getOrNull(i))?.takeIf { i !in anew } }
        val layout = old.optJSONArray("layout")?.let { a -> runCatching { TextPage.list(a) }.getOrNull() }
        if (layout != null) {
            val new = which.map { it?.let(layout::getOrNull) }
            if (new.any { it != null }) keepIn(to, new)
            return
        }
        // Without places there is no telling that a page is missing: all or nothing.
        val texts = old.optJSONArray("pages") ?: return
        if (count > 0 && which.all { it != null && it < texts.length() }) keep(to, which.map { texts.getString(it!!) })
    }

    /** The same for a new document [to] made of [from]; nothing if there is a newer version of that by now. */
    internal suspend fun follow(library: Library, from: Doc, to: Doc, pages: List<Int?>?, anew: Set<Int>) {
        if (library.tree[from.id]?.changed == from.changed && (pages != null || from.pages == to.pages)) library.beside(to) { follow(library.side(from), it, to.pages, pages, anew) }
    }

    private fun json(pages: List<TextPage?>) = JSONObject().put("layout", TextPage.json(pages)).apply {
        if (pages.none { it == null }) put("pages", JSONArray(pages.map { it!!.text }))
    }

    private fun write(to: File, what: JSONObject) {
        to.parentFile?.mkdirs()
        val part = File(to.path + ".part")
        part.writeText(what.toString())
        check(part.renameTo(to))
    }

    /** Another picture or text is there now. */
    fun forget(side: File) {
        File(side, KEPT).delete()
    }

    /** The text of a document in My files: as read before, or read now and kept. */
    suspend fun of(context: Context, library: Library, doc: Doc, onPage: (done: Int, of: Int) -> Unit = { _, _ -> }): List<String> = withContext(Dispatchers.IO) {
        known(library, doc) ?: pages(context, library.fileOf(doc), OcrScript.wanted(context), before = layout(library, doc), onPage = onPage)
            .also { keepLayout(library, doc, it) }.map { it?.text.orEmpty() }
    }

    /**
     * Reads page after page of one document. When the writing isn't known, the one that suits the
     * page best is taken, and tried first on the next page.
     */
    internal class PageReader(private val script: OcrScript?) {
        private var last = OcrScript.LATIN

        /** [picture] is recycled. */
        fun read(picture: Bitmap): TextPage = try {
            // The reader refuses such small ones; there is no text on them anyway.
            val found = if (picture.width < 32 || picture.height < 32) PageText(picture.width, picture.height, emptyList())
            else if (script != null) reader.read(picture, script) else detect(picture)
            PageLayout.of(found.lines.map { listOf(it) }, picture.width.toFloat(), picture.height.toFloat(), TextSource.PHONE)
        } finally {
            picture.recycle()
        }

        private fun detect(picture: Bitmap): PageText {
            val tries = LinkedHashMap<OcrScript, PageText>()
            var problem: Exception? = null
            fun attempt(s: OcrScript) = try {
                reader.read(picture, s).also { tries[s] = it }
            } catch (e: Exception) {
                if (problem == null) problem = e
                null
            }
            attempt(last)?.takeIf { fits(it, last) && letters(it) >= FEW && points(it) >= letters(it) * SURE }?.let { return it }
            for (s in ORDER) if (s != last) attempt(s)
            var best: Map.Entry<OcrScript, PageText>? = null
            for (one in tries.entries.sortedBy { ORDER.indexOf(it.key) }) {
                if (fits(one.value, one.key) && points(one.value) > (best?.let { points(it.value) * 1.1f } ?: 0f)) best = one
            }
            best?.let { last = it.key; return it.value }
            return tries.values.firstOrNull() ?: throw problem!!
        }

        /** Every script also reads Latin letters: it is only the right one if its own signs are there. */
        private fun fits(p: PageText, s: OcrScript) = s == OcrScript.LATIN || p.lines.sumOf { l -> l.text.count(s::owns) } * 10 >= letters(p).coerceAtLeast(1)

        private fun letters(p: PageText) = p.lines.sumOf { l -> l.text.count(Char::isLetterOrDigit) }

        private fun points(p: PageText) = p.lines.sumOf { l -> l.text.count(Char::isLetterOrDigit) * l.sure.toDouble() }.toFloat()

        private companion object {
            /** From here on the first try is good enough. */
            const val SURE = 0.7f
            // Japanese before Chinese: both read its Chinese characters, only one the rest.
            val ORDER = listOf(OcrScript.LATIN, OcrScript.JAPANESE, OcrScript.CHINESE, OcrScript.KOREAN, OcrScript.DEVANAGARI)
        }
    }
}
