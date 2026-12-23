package app.printjet.pages

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.icu.text.Bidi
import app.printjet.pdftools.DrawingState
import app.printjet.pdftools.PdfStamp
import app.printjet.pdftools.PdfTools
import app.printjet.pdftools.PdfTools.leaveForm
import app.printjet.pdftools.Watermark
import app.printjet.pdftools.dropSignatures
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.util.Matrix
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.util.Collections
import java.util.IdentityHashMap
import org.json.JSONObject

/**
 * Reads and writes the PDFs of the Pages tool. A page stays the page it was, with its text, links
 * and pictures: it is turned, cut and put in its place, not drawn again.
 *
 * Page numbers, the footer and a page's background go in as drawings of their own between
 * comments ([BEGIN], [END]), with their settings in the page's dictionary ([KEY]). When the file
 * is opened again they are taken out, so they can be changed and are right after pages moved.
 * Blocking: call off the main thread, after PdfTools.init.
 */
object PageFile {

    /** What a PDF has; its page numbers, footer and backgrounds are no longer in the file. */
    class Found(val parts: List<Part>, val numbering: Numbering?, val footer: Footer?, val backs: Map<Int, Background>, val mark: Watermark?, val mixed: Boolean)

    private val KEY = COSName.getPDFName("PrintJetPages")
    private val STAMP = COSName.getPDFName("PJStamp")
    private val BACK = COSName.getPDFName("PJBack")
    private const val BEGIN = "%PrintJet begin\n"
    private const val END = "\n%PrintJet end\n"

    private fun memory() = MemoryUsageSetting.setupTempFileOnly()

    /** All pages, also those that don't say that they are one: PdfBox's own list leaves these out, and Android shows them. */
    private fun pagesOf(doc: PDDocument): List<PDPage> = (0 until doc.numberOfPages).map(doc::getPage)

    /** What shows of a page; an empty crop box doesn't count, as on Android. */
    private fun boxOf(page: PDPage): PDRectangle = listOf(page.cropBox, page.mediaBox).firstOrNull { it.width > 0 && it.height > 0 } ?: PDRectangle.LETTER

    /** Whether [file] opens without a password, but its owner has limited what may be done with it. */
    fun isRestricted(file: File): Boolean = runCatching { PDDocument.load(file, memory()).use { it.isEncrypted } }.getOrDefault(false)

    /** Whether pages of [file] have something on them that [read] knows: PrintJet's own numbers, footer, backgrounds or watermarks. */
    fun isDressed(file: File): Boolean = runCatching {
        PDDocument.load(file, memory()).use { doc -> pagesOf(doc).any { it.cosObject.containsKey(KEY) || PdfStamp.marksOn(it).isNotEmpty() } }
    }.getOrDefault(false)

    /** Opens PrintJet's own copy of a PDF, and takes out of it what [write] put on its pages; with [unmark] also PrintJet's watermarks. */
    fun read(file: File, unmark: Boolean = false): Found {
        var numbering: Numbering? = null
        var footer: Footer? = null
        val backs = HashMap<Int, Background>()
        return PDDocument.load(file, memory()).use { doc ->
            val pages = pagesOf(doc)
            val marks = pages.flatMap(PdfStamp::marksOn).distinct()
            val mark = marks.singleOrNull()?.takeIf { it.pages == null }
            val ours = pages.filter { it.cosObject.containsKey(KEY) }
            // Another app may have written some pages anew, with their numbers in them. Then all pages keep theirs.
            val changed = ours.isNotEmpty() && ours.all(::isAsWritten)
            val parts = pages.mapIndexed { i, page ->
                val said = page.cosObject.getString(KEY)?.takeIf { changed }?.let { runCatching { JSONObject(it) }.getOrNull() }
                if (said != null) {
                    strip(doc, page)
                    if (numbering == null) numbering = said.optJSONObject("numbering")?.let(Numbering::of)
                    if (footer == null) footer = said.optJSONObject("footer")?.let(Footer::of)
                    Background.read(said.optString("back").ifEmpty { null })?.let { backs[i] = it }
                }
                val box = boxOf(page)
                if (page.rotation % 180 == 0) Part(file, i, box.width, box.height) else Part(file, i, box.height, box.width)
            }
            val bare = unmark && marks.isNotEmpty()
            if (bare) pages.forEach { PdfStamp.unmark(doc, it) }
            if (changed || bare) {
                val clean = File(file.path + ".part")
                doc.save(clean)
                check(clean.renameTo(file)) { "The phone may be full." }
            }
            Found(parts, numbering, footer, backs, mark, mixed = marks.isNotEmpty() && mark == null)
        }
    }

    /** Whether PrintJet's own drawings are on the page as [write] put them there: before and after what the page draws. */
    private fun isAsWritten(page: PDPage): Boolean =
        streams(page).sumOf { s -> s.createInputStream().use { it.readBytes() }.toString(Charsets.ISO_8859_1).let { it.split(BEGIN).size - 1 } } >= 2

    /** Takes PrintJet's own drawings off a page. */
    private fun strip(doc: PDDocument, page: PDPage) {
        val left = COSArray()
        for (stream in streams(page)) {
            var text = stream.createInputStream().use { it.readBytes() }.toString(Charsets.ISO_8859_1)
            val before = text
            while (true) {
                val from = text.indexOf(BEGIN)
                val to = text.indexOf(END, from.coerceAtLeast(0))
                if (from < 0 || to < 0) break
                text = text.removeRange(from, to + END.length)
            }
            if (text === before) left.add(stream)
            else if (text.isNotBlank()) left.add(stream(doc) { it.write(text.toByteArray(Charsets.ISO_8859_1)) })
        }
        page.cosObject.setItem(COSName.CONTENTS, left)
        page.cosObject.removeItem(KEY)
        page.resources = PDResources(resourcesOf(page).also { r -> (r.getDictionaryObject(COSName.XOBJECT) as? COSDictionary)?.run { removeItem(STAMP); removeItem(BACK) } })
    }

    private fun streams(page: PDPage): List<COSStream> = when (val c = page.cosObject.getDictionaryObject(COSName.CONTENTS)) {
        is COSStream -> listOf(c)
        is COSArray -> (0 until c.size()).mapNotNull { c.getObject(it) as? COSStream }
        else -> emptyList()
    }

    private fun stream(doc: PDDocument, write: (OutputStream) -> Unit): COSStream =
        doc.document.createCOSStream().also { s -> s.createOutputStream(COSName.FLATE_DECODE).use(write) }

    /** A copy of a page's resources and of its list of drawings: pages often share theirs. */
    private fun resourcesOf(page: PDPage): COSDictionary {
        val own = COSDictionary(page.resources?.cosObject ?: COSDictionary())
        (own.getDictionaryObject(COSName.XOBJECT) as? COSDictionary)?.let { own.setItem(COSName.XOBJECT, COSDictionary(it)) }
        return own
    }

    /**
     * Writes [edit] as a PDF: the document it started from, with its form, attachments and
     * description. A page that isn't in it any more can't be dug out of the new file, and
     * bookmarks to it are gone. For a new document of some pages use [parts].
     */
    fun write(context: Context, edit: PagesEdit, out: File) {
        require(edit.pages.isNotEmpty()) { "Choose at least 1 page." }
        val open = LinkedHashMap<File, Source>()
        try {
            for (file in edit.pages.map { it.source.file } + edit.base) if (file !in open) open[file] = Source(PDDocument.load(file, memory()))
            val base = open.getValue(edit.base)
            val doc = base.doc
            val used: MutableSet<COSDictionary> = Collections.newSetFromMap(IdentityHashMap())
            val pages = edit.pages.map { p ->
                val source = open.getValue(p.source.file)
                val page = source.pages[p.source.index]
                settle(page)
                if (p.part.file != edit.base && !edit.mixed) PdfStamp.unmark(doc, page)
                // A page's own dictionary, so that links between pages still lead there; a second one of it is a copy.
                if (!used.add(page.cosObject)) copyOf(page) else page.also { if (source !== base) loosen(it) }
            }
            for (source in open.values) if (source !== base && source.used(used)) addLayers(doc, source.doc)
            arrange(doc, base, pages, used)

            val setter = Setter(context, doc, edit.pages.size, edit.numbering, edit.footer)
            val marker by lazy { edit.mark?.let { PdfStamp.Marker(context, doc, it) } }
            val moved = IdentityHashMap<COSDictionary, Matrix>()
            pages.forEachIndexed { i, page ->
                val p = edit.pages[i]
                if (p.crop != null && p.crop.flat == null) crop(page, p.crop)
                page.rotation = (page.rotation + p.turn) % 360
                p.size?.let { moved[page.cosObject] = resize(doc, page, it, p.fit) }
                if (p.part.file != edit.base) marker?.mark(page)
                setter.dress(page, i, p.back)
            }
            if (moved.isNotEmpty()) moveTargets(doc, moved)
            doc.dropSignatures()
            doc.save(out)
        } catch (e: Throwable) {
            out.delete()
            throw e
        } finally {
            open.values.forEach { runCatching { it.doc.close() } }
        }
    }

    /**
     * New documents of some pages of [edit] each, into [out]. They hold what belongs to their
     * pages and nothing else of the document: no bookmarks, attachments, scripts or description.
     * [next] is called before each file; what it throws stops the work.
     */
    fun parts(context: Context, edit: PagesEdit, groups: List<Set<Long>>, out: List<File>, next: () -> Unit = {}) {
        // All pages once, so the document is only read once; numbers and the like count anew in each file.
        val all = edit.only(groups.flatten().toSet())
        val plain = File(out.first().path + ".all")
        try {
            write(context, all.copy(numbering = null, footer = null, pages = all.pages.map { it.copy(back = null) }), plain)
            PdfTools.extract(plain, groups.map { g -> all.pages.indices.filter { all.pages[it].id in g } }, out, next)
            groups.forEachIndexed { i, g ->
                val file = out[i]
                val pages = all.pages.filter { it.id in g }.mapIndexed { n, p -> p.shown.let { (w, h) -> EditPage(p.id, Part(file, n, w, h), back = p.back) } }
                if (edit.numbering == null && edit.footer == null && pages.all { it.back == null }) return@forEachIndexed
                next()
                val dressed = File(file.path + ".part")
                write(context, PagesEdit(file, pages, edit.numbering, edit.footer), dressed)
                check(dressed.renameTo(file)) { "The phone may be full." }
            }
        } catch (e: Throwable) {
            out.forEach { it.delete() }
            throw e
        } finally {
            plain.delete()
        }
    }

    /** An open PDF, and its pages as they were. */
    private class Source(val doc: PDDocument) {
        val pages = pagesOf(doc)
        fun used(by: Set<COSDictionary>) = pages.any { it.cosObject in by }
    }

    /** What a page takes from the tree of its file is written into the page itself: it leaves the tree. */
    private fun settle(page: PDPage) = page.cosObject.run {
        setItem(COSName.TYPE, COSName.PAGE)
        if (!containsKey(COSName.RESOURCES)) setItem(COSName.RESOURCES, page.resources?.cosObject ?: COSDictionary())
        if (!containsKey(COSName.MEDIA_BOX)) setItem(COSName.MEDIA_BOX, page.mediaBox)
        if (page.mediaBox.run { width <= 0 || height <= 0 }) page.mediaBox = PDRectangle.LETTER
        page.cropBox = boxOf(page)
        if (!containsKey(COSName.ROTATE)) setInt(COSName.ROTATE, page.rotation)
    }

    private fun notes(page: PDPage): List<COSDictionary> =
        (page.cosObject.getDictionaryObject(COSName.ANNOTS) as? COSArray)?.let { a -> (0 until a.size()).mapNotNull { a.getObject(it) as? COSDictionary } }.orEmpty()

    /** The same page once more: its text and pictures are shared, its notes and form fields its own. */
    private fun copyOf(page: PDPage): PDPage {
        val copy = PDPage(COSDictionary(page.cosObject))
        copy.cosObject.removeItem(COSName.B)
        copy.cosObject.removeItem(COSName.STRUCT_PARENTS)
        val notes = COSArray()
        for (n in notes(page)) {
            if (n.getCOSName(COSName.SUBTYPE)?.name == "Popup") continue
            notes.add(COSDictionary(n).also {
                it.setItem(COSName.P, copy)
                it.removeItem(COSName.getPDFName("Popup"))
                it.removeItem(COSName.STRUCT_PARENT)
                if (it.getCOSName(COSName.SUBTYPE)?.name == "Widget") it.leaveForm()
            })
        }
        copy.cosObject.setItem(COSName.ANNOTS, notes)
        return copy
    }

    /** A page from another PDF: its form fields stand alone, and links by a name that only its own file knows go. */
    private fun loosen(page: PDPage) {
        fun named(b: COSBase?) = b is COSString || b is COSName
        page.cosObject.removeItem(COSName.B)
        page.cosObject.removeItem(COSName.STRUCT_PARENTS)
        for (n in notes(page)) {
            n.removeItem(COSName.STRUCT_PARENT)
            if (n.getCOSName(COSName.SUBTYPE)?.name == "Widget") n.leaveForm()
            if (named(n.getDictionaryObject(COSName.DEST))) n.removeItem(COSName.DEST)
            val action = n.getDictionaryObject(COSName.A) as? COSDictionary
            if (action?.getCOSName(COSName.S)?.name == "GoTo" && named(action.getDictionaryObject(COSName.D))) n.removeItem(COSName.A)
        }
    }

    /** The layers of another PDF, with those that are switched off there; without this they would show. */
    private fun addLayers(doc: PDDocument, from: PDDocument) {
        val theirs = from.documentCatalog.cosObject.getDictionaryObject(COSName.OCPROPERTIES) as? COSDictionary ?: return
        val ours = doc.documentCatalog.cosObject.getDictionaryObject(COSName.OCPROPERTIES) as? COSDictionary
        if (ours == null) {
            doc.documentCatalog.cosObject.setItem(COSName.OCPROPERTIES, theirs)
            return
        }
        fun join(to: COSDictionary?, more: COSDictionary?, key: COSName) {
            val extra = more?.getDictionaryObject(key) as? COSArray ?: return
            val list = to?.getDictionaryObject(key) as? COSArray ?: COSArray().also { to?.setItem(key, it) }
            list.addAll(extra)
        }
        join(ours, theirs, COSName.OCGS)
        join(ours.getDictionaryObject(COSName.D) as? COSDictionary, theirs.getDictionaryObject(COSName.D) as? COSDictionary, COSName.OFF)
    }

    /** Makes [pages] the pages of [doc], and cuts whatever leads to those that are left out. */
    private fun arrange(doc: PDDocument, base: Source, pages: List<PDPage>, used: Set<COSDictionary>) {
        val root = doc.pages.cosObject
        val catalog = doc.documentCatalog.cosObject
        val gone = base.pages.filter { it.cosObject !in used }
        if (gone.isNotEmpty()) cutBookmarks(doc, gone.map { it.cosObject })
        val same = pages.size == base.pages.size && pages.indices.all { pages[it].cosObject === base.pages[it].cosObject }
        if (same) return
        for (key in listOf(COSName.RESOURCES, COSName.MEDIA_BOX, COSName.CROP_BOX, COSName.ROTATE)) root.removeItem(key)
        root.setItem(COSName.KIDS, COSArray().also { kids -> pages.forEach { kids.add(it); it.cosObject.setItem(COSName.PARENT, root) } })
        root.setInt(COSName.COUNT, pages.size)
        // Numbers such as "iv" that the file has for its pages in their old order; threads run over pages.
        catalog.removeItem(COSName.PAGE_LABELS)
        catalog.removeItem(COSName.THREADS)
        pages.forEach { it.cosObject.removeItem(COSName.B) }
        if (gone.isNotEmpty()) {
            // Both hold what was written on those pages.
            catalog.removeItem(COSName.STRUCT_TREE_ROOT)
            catalog.removeItem(COSName.MARK_INFO)
            val boxes: MutableSet<COSDictionary> = Collections.newSetFromMap(IdentityHashMap())
            gone.forEach { boxes += notes(it) }
            (catalog.getDictionaryObject(COSName.ACRO_FORM) as? COSDictionary)?.let { form ->
                form.removeItem(COSName.XFA)
                form.removeItem(COSName.CO)
                (form.getDictionaryObject(COSName.FIELDS) as? COSArray)?.let { forget(it, boxes, 0) }
            }
        }
        PdfTools.cutOtherPages(doc)
    }

    /** Takes away the bookmarks that lead to the pages [gone]; one with others below it stays as their heading. */
    private fun cutBookmarks(doc: PDDocument, gone: List<COSDictionary>) {
        val left: MutableSet<COSDictionary> = Collections.newSetFromMap(IdentityHashMap<COSDictionary, Boolean>()).also { it += gone }
        val seen: MutableSet<COSDictionary> = Collections.newSetFromMap(IdentityHashMap())
        /** How many bookmarks show below [parent]. */
        fun cut(parent: COSDictionary, depth: Int): Int {
            var showing = 0
            val kept = generateSequence(parent.getDictionaryObject(COSName.FIRST) as? COSDictionary) { it.getDictionaryObject(COSName.NEXT) as? COSDictionary }
                .takeWhile(seen::add).toList().filter { mark ->
                    val below = if (depth < 32) cut(mark, depth + 1) else 0
                    val page = runCatching { PDOutlineItem(mark).findDestinationPage(doc) }.getOrNull()?.cosObject
                    val leads = page != null && page in left
                    // It leads into the outline for screen readers, which holds what was on the pages.
                    mark.removeItem(COSName.getPDFName("SE"))
                    if (leads) { mark.removeItem(COSName.DEST); mark.removeItem(COSName.A) }
                    (!leads || mark.containsKey(COSName.FIRST)).also { if (it) showing += 1 + below }
                }
            fun link(at: COSDictionary, key: COSName, to: COSDictionary?) = if (to == null) at.removeItem(key) else at.setItem(key, to)
            link(parent, COSName.FIRST, kept.firstOrNull())
            link(parent, COSName.LAST, kept.lastOrNull())
            kept.forEachIndexed { i, mark ->
                link(mark, COSName.PREV, kept.getOrNull(i - 1))
                link(mark, COSName.NEXT, kept.getOrNull(i + 1))
            }
            // Less than 0: they are folded up.
            val open = parent.getInt(COSName.COUNT, 0) >= 0
            if (kept.isEmpty()) parent.removeItem(COSName.COUNT) else parent.setInt(COSName.COUNT, if (open) showing else -showing)
            return if (open) showing else 0
        }
        (doc.documentCatalog.cosObject.getDictionaryObject(COSName.OUTLINES) as? COSDictionary)?.let { cut(it, 0) }
    }

    /** Takes the fields that were only on pages left out ([boxes]) from a form. */
    private fun forget(fields: COSArray, boxes: Set<COSDictionary>, depth: Int) {
        for (i in fields.size() - 1 downTo 0) {
            val field = fields.getObject(i) as? COSDictionary ?: continue
            val kids = field.getDictionaryObject(COSName.KIDS) as? COSArray
            if (kids != null && depth < 32) {
                forget(kids, boxes, depth + 1)
                if (kids.size() == 0) fields.remove(i)
            } else if (field in boxes) fields.remove(i)
        }
    }

    private fun width(page: PDPage) = page.cropBox.let { if (page.rotation % 180 == 0) it.width else it.height }
    private fun height(page: PDPage) = page.cropBox.let { if (page.rotation % 180 == 0) it.height else it.width }

    /** From points of the page as shown, its left lower corner at 0, to the page's own. */
    private fun asShown(page: PDPage): Matrix = page.cropBox.let { b ->
        when (page.rotation) {
            90 -> Matrix(0f, 1f, -1f, 0f, b.upperRightX, b.lowerLeftY)
            180 -> Matrix(-1f, 0f, 0f, -1f, b.upperRightX, b.upperRightY)
            270 -> Matrix(0f, -1f, 1f, 0f, b.lowerLeftX, b.upperRightY)
            else -> Matrix(1f, 0f, 0f, 1f, b.lowerLeftX, b.lowerLeftY)
        }
    }

    private fun setBoxes(page: PDPage, box: PDRectangle) {
        page.cropBox = box
        // For print shops; they would lie outside of it.
        for (key in listOf(COSName.TRIM_BOX, COSName.BLEED_BOX, COSName.ART_BOX)) page.cosObject.removeItem(key)
    }

    private fun crop(page: PDPage, crop: Crop) {
        val m = asShown(page)
        val h = height(page)
        val a = m.transformPoint(crop.left, h - crop.top)
        val b = m.transformPoint(crop.right, h - crop.bottom)
        setBoxes(page, PDRectangle(minOf(a.x, b.x), minOf(a.y, b.y), maxOf(a.x, b.x) - minOf(a.x, b.x), maxOf(a.y, b.y) - minOf(a.y, b.y)))
    }

    /** Puts the page on another paper: what it draws becomes one drawing, stretched to fill it, or centred with its own shape. Gives back where its points went. */
    private fun resize(doc: PDDocument, page: PDPage, size: PageSize, fit: Boolean): Matrix {
        val box = page.cropBox
        val (w, h) = size.like(width(page), height(page)).let { (w, h) -> if (page.rotation % 180 == 0) w to h else h to w }
        var x = w / box.width
        var y = h / box.height
        if (fit) minOf(x, y).let { x = it; y = it }
        val m = Matrix(x, 0f, 0f, y, (w - box.width * x) / 2 - box.lowerLeftX * x, (h - box.height * y) / 2 - box.lowerLeftY * y)
        val drawing = PDFormXObject(doc)
        page.contents?.use { from -> drawing.stream.createOutputStream(COSName.FLATE_DECODE).use { from.copyTo(it) } }
        drawing.resources = page.resources
        drawing.bBox = box
        drawing.cosObject.setItem(COSName.MATRIX, m.toCOSArray())
        page.cosObject.getItem(COSName.GROUP)?.let { drawing.cosObject.setItem(COSName.GROUP, it) }
        page.resources = PDResources().also { it.put(COSName.getPDFName("PJPage"), drawing) }
        page.cosObject.setItem(COSName.CONTENTS, stream(doc) { it.write("/PJPage Do".toByteArray()) })
        page.mediaBox = PDRectangle(w, h)
        setBoxes(page, PDRectangle(w, h))
        // It would make the new paper larger again.
        page.cosObject.removeItem(COSName.getPDFName("UserUnit"))
        for (note in notes(page)) {
            for (key in listOf(COSName.RECT, COSName.QUADPOINTS, COSName.VERTICES, COSName.L, COSName.CL)) moved(note.getDictionaryObject(key), m)?.let { note.setItem(key, it) }
            (note.getDictionaryObject(COSName.INKLIST) as? COSArray)?.let { lines ->
                note.setItem(COSName.INKLIST, COSArray().also { new -> for (i in 0 until lines.size()) new.add(moved(lines.getObject(i), m) ?: lines.getObject(i)) })
            }
        }
        return m
    }

    /** The places on the pages [by] that links, bookmarks and names in [doc] lead to go along with what stands there. */
    private fun moveTargets(doc: PDDocument, by: Map<COSDictionary, Matrix>) {
        val seen: MutableSet<COSBase> = Collections.newSetFromMap(IdentityHashMap())
        val todo = ArrayDeque<COSBase>()
        todo += doc.documentCatalog.cosObject
        while (todo.isNotEmpty()) {
            val at = todo.removeLast()
            if (!seen.add(at)) continue
            when (at) {
                is COSDictionary -> at.keySet().forEach { key -> at.getDictionaryObject(key)?.let(todo::add) }
                is COSArray -> {
                    val m = (at.takeIf { it.size() > 1 }?.getObject(0) as? COSDictionary)?.let(by::get)
                    if (m != null) moveTarget(at, m)
                    for (i in 0 until at.size()) at.getObject(i)?.let(todo::add)
                }
                else -> {}
            }
        }
    }

    /** [target]: a page, how to show it, and for some ways where: null there means as it was. */
    private fun moveTarget(target: COSArray, m: Matrix) {
        fun move(vararg places: Pair<Int, Boolean>) = places.forEach { (i, across) ->
            val v = (if (i < target.size()) target.getObject(i) as? COSNumber else null)?.floatValue() ?: return@forEach
            target.set(i, COSFloat(m.transformPoint(v, v).let { if (across) it.x else it.y }))
        }
        when ((target.getObject(1) as? COSName)?.name) {
            "XYZ" -> move(2 to true, 3 to false)
            "FitH", "FitBH" -> move(2 to false)
            "FitV", "FitBV" -> move(2 to true)
            "FitR" -> move(2 to true, 3 to false, 4 to true, 5 to false)
        }
    }

    /** A list of points (x, y, x, y…) moved along; null if it isn't one. */
    private fun moved(points: COSBase?, m: Matrix): COSArray? {
        val from = points as? COSArray ?: return null
        val n = (0 until from.size()).map { (from.getObject(it) as? COSNumber)?.floatValue() ?: return null }
        if (n.size < 4 || n.size % 2 != 0) return null
        return COSArray().also { to -> n.chunked(2).forEach { (x, y) -> m.transformPoint(x, y).let { p -> to.add(COSFloat(p.x)); to.add(COSFloat(p.y)) } } }
    }

    /** Puts the background, the number and the footer on the pages of one PDF. */
    private class Setter(context: Context, val doc: PDDocument, val count: Int, val numbering: Numbering?, val footer: Footer?) {
        private val stamps = StampSetter(context)
        private val assets = context.applicationContext.assets
        private val fonts = HashMap<String, PDType0Font>()
        private val papers = HashMap<Background.Paper, PDImageXObject>()

        fun dress(page: PDPage, index: Int, back: Background?) {
            val lines = stamps.on(index, count, width(page), height(page), numbering, footer).lines
            if (back == null && numbering == null && footer == null) return
            DrawingState.even(doc, page)
            val before = streams(page)
            val resources = PDResources(resourcesOf(page))
            val added = StringBuilder("Q\n")
            if (back != null) {
                resources.put(BACK, behind(page, back))
                added.append("q /${BACK.name} Do Q\n")
            }
            if (lines.isNotEmpty()) {
                resources.put(STAMP, words(page, lines))
                added.append("q /${STAMP.name} Do Q\n")
            }
            page.resources = resources
            // What a page draws may leave a changed state behind, so it stands between q and Q.
            page.cosObject.setItem(COSName.CONTENTS, COSArray().also { all ->
                all.add(own("q\n"))
                before.forEach(all::add)
                all.add(own(added.toString()))
            })
            page.cosObject.setString(KEY, JSONObject().apply {
                numbering?.let { put("numbering", it.toJson()) }
                footer?.let { put("footer", it.toJson()) }
                back?.let { put("back", Background.write(it)) }
            }.toString())
        }

        private fun own(what: String) = stream(doc) { it.write((BEGIN + what + END).toByteArray()) }

        private fun drawing(box: PDRectangle, draw: (PDPageContentStream) -> Unit) = PDFormXObject(doc).also { form ->
            form.bBox = box
            form.resources = PDResources()
            PDPageContentStream(doc, form, form.stream.createOutputStream(COSName.FLATE_DECODE)).use(draw)
        }

        private fun words(page: PDPage, lines: List<StampLine>) = drawing(page.cropBox) { c ->
            val h = height(page)
            c.transform(asShown(page))
            for (l in lines) {
                val font = fonts.getOrPut(l.asset) { assets.open(l.asset).use { PDType0Font.load(doc, it, true) } }
                // PdfBox sets one letter after the other; what needs more than that, or another font, is drawn by Android.
                val plain = !Bidi.requiresBidi(l.text.toCharArray(), 0, l.text.length) && runCatching { font.encode(l.text) }.isSuccess
                if (plain) {
                    c.beginText()
                    c.setFont(font, l.size)
                    c.setNonStrokingColor((l.color shr 16 and 0xFF) / 255f, (l.color shr 8 and 0xFF) / 255f, (l.color and 0xFF) / 255f)
                    c.newLineAtOffset(l.x, h - l.baseline)
                    c.showText(l.text)
                    c.endText()
                } else {
                    val k = minOf(6f, 3000f / l.width)
                    val above = l.size * 1.3f
                    val high = l.size * 2
                    val picture = Bitmap.createBitmap((l.width * k).toInt().coerceAtLeast(1), (high * k).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                    stamps.draw(Canvas(picture), listOf(StampLine(l.text, 0f, above, l.width, l.size, l.color, l.asset)), k)
                    c.drawImage(LosslessFactory.createFromImage(doc, picture), l.x, h - l.baseline + above - high, l.width, high)
                    picture.recycle()
                }
            }
        }

        /**
         * Paper in the place of white. It lies over the page, but shows only where the page is
         * brighter than [PagePapers.BRIGHT]: the page itself, drawn as a mask, says where. So
         * the text under it stays text.
         */
        private fun behind(page: PDPage, back: Background): PDFormXObject {
            val box = page.cropBox
            val mask = PDFormXObject(doc)
            mask.bBox = box
            mask.resources = page.resources
            mask.cosObject.setItem(COSName.GROUP, COSDictionary().also {
                it.setItem(COSName.S, COSName.TRANSPARENCY)
                it.setItem(COSName.CS, COSName.DEVICERGB)
                it.setBoolean(COSName.I, true)
            })
            mask.stream.createOutputStream(COSName.FLATE_DECODE).use { o ->
                o.write("q 1 1 1 rg ${box.lowerLeftX} ${box.lowerLeftY} ${box.width} ${box.height} re f Q\nq\n".toByteArray())
                page.contents?.use { it.copyTo(o) }
                o.write("\nQ".toByteArray())
            }
            fun flat(v: Int) = COSDictionary().also {
                it.setInt(COSName.FUNCTION_TYPE, 2)
                it.setItem(COSName.DOMAIN, numbers(0f, 1f))
                it.setItem(COSName.N, COSInteger.ONE)
                it.setItem(COSName.C0, numbers(v.toFloat()))
                it.setItem(COSName.C1, numbers(v.toFloat()))
            }
            val state = COSDictionary().also { s ->
                s.setItem(COSName.SMASK, COSDictionary().also {
                    it.setItem(COSName.S, COSName.LUMINOSITY)
                    it.setItem(COSName.G, mask)
                    it.setItem(COSName.TR, COSDictionary().also { f ->
                        f.setInt(COSName.FUNCTION_TYPE, 3)
                        f.setItem(COSName.DOMAIN, numbers(0f, 1f))
                        f.setItem(COSName.BOUNDS, numbers(PagePapers.BRIGHT))
                        f.setItem(COSName.ENCODE, numbers(0f, 1f, 0f, 1f))
                        f.setItem(COSName.FUNCTIONS, COSArray().also { a -> a.add(flat(0)); a.add(flat(1)) })
                    })
                })
            }
            return drawing(box) { c ->
                c.setGraphicsStateParameters(PDExtendedGraphicsState(state))
                when (back) {
                    is Background.Plain -> {
                        c.setNonStrokingColor((back.color shr 16 and 0xFF) / 255f, (back.color shr 8 and 0xFF) / 255f, (back.color and 0xFF) / 255f)
                        c.addRect(box.lowerLeftX, box.lowerLeftY, box.width, box.height)
                        c.fill()
                    }
                    is Background.Paper -> {
                        val image = papers.getOrPut(back) {
                            // From a JPEG: PdfBox gives a bitmap a mask of its own, which would switch this one off.
                            val jpeg = ByteArrayOutputStream().also { PagePapers.sheet(back).compress(Bitmap.CompressFormat.JPEG, 90, it) }
                            JPEGFactory.createFromByteArray(doc, jpeg.toByteArray())
                        }
                        val (k, left, top) = PagePapers.cover(width(page), height(page))
                        c.transform(asShown(page))
                        c.drawImage(image, -left, -top, PagePapers.WIDTH * k, PagePapers.HEIGHT * k)
                    }
                }
            }
        }

        private fun numbers(vararg n: Float) = COSArray().also { a -> n.forEach { a.add(COSFloat(it)) } }
    }
}
