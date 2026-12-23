package app.printjet.markup

import android.graphics.PointF
import android.util.Log
import androidx.compose.ui.geometry.Rect
import app.printjet.pdftools.AF
import app.printjet.pdftools.DrawingState
import app.printjet.pdftools.form
import app.printjet.pdftools.isFile
import app.printjet.scan.PdfWriter
import com.tom_roush.pdfbox.contentstream.PDContentStream
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentInformation
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.fixup.processor.AcroFormDefaultsProcessor
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationPopup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDNonTerminalField
import com.tom_roush.pdfbox.util.Matrix
import java.io.File
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Puts a picture in the place of a page's content, so that what Hide and Blur cover is really
 * gone, and removes every other trace of that page's words from the file: its form fields and
 * comments, the text for screen readers, bookmarks, the names of places, what the file says about
 * itself, the form's second copy, attached files, and drawings that other pages list but don't use.
 * Blocking: call off the main thread.
 */
internal object Redaction {

    /**
     * Filled-in fields, stamps and comments become part of the page's content: all of them, so that
     * they are in its picture, or those that touch one of [under] (on the page as shown), so that
     * what is written there next stands over them. Programs draw them over everything else. In the
     * second case what isn't drawn stays as it is, such as a note that opens with a tap.
     */
    fun drawAnnotations(doc: PDDocument, page: PDPage, under: List<Rect>? = null) {
        val toShown = page.toShown()
        val touched = page.annotations.filter { a -> a !is PDAnnotationLink && (under == null || a !is PDAnnotationPopup && !a.isHidden && !a.opens() && under.any { it.overlaps(a.shown(toShown)) }) }
        if (touched.isEmpty()) return
        draftFields(doc, touched.filterIsInstance<PDAnnotationWidget>())
        val drawn = identities(emptyList())
        DrawingState.append(doc, page) { c ->
            for (a in touched) {
                if (a is PDAnnotationPopup || a.isHidden || a.isNoView) continue
                val look = runCatching { a.normalAppearanceStream }.getOrNull() ?: continue
                val box = look.bBox ?: continue
                val rect = a.rectangle ?: continue
                // Its own box, by its own matrix, is stretched to the annotation's place.
                val from = PathBounds.of(listOf(box.lowerLeftX to box.lowerLeftY, box.upperRightX to box.lowerLeftY, box.upperRightX to box.upperRightY, box.lowerLeftX to box.upperRightY).map { (x, y) -> look.matrix.transformPoint(x, y) })
                if (from.width == 0f || from.height == 0f) continue
                val kx = rect.width / from.width
                val ky = rect.height / from.height
                c.saveGraphicsState()
                c.transform(Matrix(kx, 0f, 0f, ky, rect.lowerLeftX - from.left * kx, rect.lowerLeftY - from.top * ky))
                c.drawForm(PDFormXObject(look.cosObject))
                c.restoreGraphicsState()
                drawn += a.cosObject
            }
        }
        // A field with nothing to see in it makes room.
        drop(doc, page, touched.filter { under == null || it.cosObject in drawn || !it.isNoView && it is PDAnnotationWidget && it.isEmpty() })
    }

    /** Takes them off a page and out of the form, with what was typed in them and with their windows for comments. */
    private fun drop(doc: PDDocument, page: PDPage, notes: List<PDAnnotation>) {
        if (notes.isEmpty()) return
        val gone = identities(notes.map { it.cosObject })
        forgetFields(doc, notes.filterIsInstance<PDAnnotationWidget>())
        page.annotations = page.annotations.filter { it.cosObject !in gone && !(it is PDAnnotationPopup && it.cosObject.getDictionaryObject(COSName.PARENT) in gone) }
    }

    /** Says or holds something that a drawing of it doesn't show: a note, a file, a sound, a mark with a remark. */
    private fun PDAnnotation.opens() = when (subtype) {
        "Text", "FileAttachment", "Sound", "Movie", "Screen", "RichMedia", "3D" -> true
        "Highlight", "Underline", "StrikeOut", "Squiggly" -> !contents.isNullOrEmpty()
        else -> false
    }

    /** What a box of a field says, or the field it belongs to. */
    private fun PDAnnotationWidget.says(key: COSName): COSBase? {
        var at: COSDictionary? = cosObject
        var steps = 0
        while (at != null && steps++ < 32) {
            at.getDictionaryObject(key)?.let { return it }
            at = at.getDictionaryObject(COSName.PARENT) as? COSDictionary
        }
        return null
    }

    private fun PDAnnotationWidget.has(flag: Int) = ((says(COSName.FF) as? COSNumber)?.intValue() ?: 0) and flag != 0

    /** What was typed or chosen in it, if that is to be read. */
    private fun PDAnnotationWidget.isTyped(): Boolean {
        val kind = says(COSName.FT)
        if (kind != COSName.TX && kind != COSName.CH || kind == COSName.TX && has(PASSWORD)) return false
        return when (val v = says(COSName.V)) {
            is COSString -> v.string.isNotEmpty()
            is COSStream -> v.length > 0
            is COSArray -> v.size() > 0
            else -> false
        }
    }

    /** A box that isn't ticked, or a field without text. */
    private fun PDAnnotationWidget.isEmpty(): Boolean {
        if (says(COSName.FT) != COSName.BTN || has(PUSH)) return !isTyped()
        val state = cosObject.getDictionaryObject(COSName.AS) ?: says(COSName.V)
        return state == null || state == COSName.OFF
    }

    private const val PASSWORD = 1 shl 13
    private const val PUSH = 1 shl 16

    /** Some programs leave it to the reader to draw what was typed in a field: then it has no look, or one without text. */
    private fun draftFields(doc: PDDocument, widgets: List<PDAnnotationWidget>) {
        val form = doc.form ?: return
        val leaves = form.needAppearances
        val bare = identities(widgets.filter { w -> w.isTyped() && w.normalAppearanceStream.let { it == null || leaves && !writes(it) } }.map { it.cosObject })
        if (bare.isEmpty()) return
        // Which font to take, if the form doesn't say it.
        runCatching { AcroFormDefaultsProcessor(doc).process() }
        for (field in form.fieldTree.filter { f -> f !is PDNonTerminalField && f.widgets.any { it.cosObject in bare } })
            runCatching { form.refreshAppearances(listOf(field)) }.onFailure { Log.w("PrintJet", "field not drawn", it) }
    }

    /** Whether this drawing has text in it, also in another one that it uses. What can't be read may have. */
    private fun writes(form: PDFormXObject, depth: Int = 0): Boolean = depth > 8 || runCatching {
        var last: Any? = null
        PDFStreamParser(form).also { it.parse() }.tokens.any { t ->
            val inner = if (t is Operator && t.name == "Do") (last as? COSName)?.let { form.resources?.getXObject(it) } as? PDFormXObject else null
            last = t
            t is Operator && t.name in PageContent.WRITES || inner != null && writes(inner, depth + 1)
        }
    }.getOrDefault(true)

    private object PathBounds {
        fun of(p: List<PointF>) = Rect(p.minOf { it.x }, p.minOf { it.y }, p.maxOf { it.x }, p.maxOf { it.y })
    }

    /** Fields that were only on this page leave the form with what was typed in them. */
    private fun forgetFields(doc: PDDocument, widgets: List<PDAnnotationWidget>) {
        val form = doc.form ?: return
        if (widgets.isEmpty()) return
        val gone = identities(widgets.map { it.cosObject })
        for (field in form.fieldTree.toList()) {
            if (field is PDNonTerminalField) continue
            val own = field.widgets
            if (own.none { it.cosObject in gone }) continue
            val left = own.filter { it.cosObject !in gone }
            if (left.isNotEmpty() && own.size > 1) field.cosObject.setItem(COSName.KIDS, COSArray().also { a -> left.forEach { a.add(it.cosObject) } })
            else {
                val list = (field.parent?.cosObject?.getDictionaryObject(COSName.KIDS) ?: form.cosObject.getDictionaryObject(COSName.FIELDS)) as? COSArray ?: continue
                for (i in list.size() - 1 downTo 0) if (list.getObject(i) === field.cosObject) list.remove(i)
            }
        }
        forgetCopy(form)
    }

    /** The same values a second time, with the text around the fields, and the order in which fields are worked out. */
    private fun forgetCopy(form: PDAcroForm) = listOf("XFA", "CO").forEach { form.cosObject.removeItem(COSName.getPDFName(it)) }

    /** What of a covered page and of the whole document stays: only what can't tell of it. */
    private val OF_PAGE = names("Type", "Parent", "MediaBox", "CropBox", "Rotate", "UserUnit", "Annots")
    private val OF_ALL = names("Type", "Pages", "Outlines", "AcroForm", "OCProperties", "PageLabels", "Lang", "ViewerPreferences", "PageLayout", "PageMode", "OpenAction", "OutputIntents", "Version", PdfWriter.REAL_SIZE.drop(1).substringBefore(' '))

    private fun names(vararg of: String) = of.map(COSName::getPDFName).toSet()

    private fun COSDictionary.keepOnly(keys: Set<COSName>) = keySet().filter { it !in keys }.forEach(::removeItem)

    /**
     * Replaces the content of the pages: [pictures] has a JPEG for each, and [covers] what must
     * not be reached any more, on the page as shown. Links elsewhere on the page stay.
     */
    fun replace(doc: PDDocument, pictures: Map<Int, File>, covers: Map<Int, List<Rect>>) {
        ownResources(doc)
        dropUnused(doc, pictures.keys)
        nameless(doc)
        renameBookmarks(doc, pictures.keys)
        doc.documentCatalog.cosObject.apply {
            keepOnly(OF_ALL)
            // A place on a page; anything else could be a program.
            if (getDictionaryObject(COSName.OPEN_ACTION) !is COSArray) removeItem(COSName.OPEN_ACTION)
        }
        // Its title is often the first heading.
        doc.documentInformation = PDDocumentInformation()
        doc.form?.let(::forgetCopy)
        // A file could have the same in it as the pages.
        for (page in doc.pages) {
            page.cosObject.removeItem(AF)
            drop(doc, page, page.annotations.filter { it.cosObject.isFile() })
            for (a in page.annotations) a.cosObject.removeItem(AF)
        }
        for ((n, file) in pictures) {
            val page = doc.getPage(n)
            val size = page.shownSize()
            val rects = covers[n].orEmpty()
            val toShown = page.toShown()
            page.annotations = page.annotations.filter { a -> a is PDAnnotationLink && rects.none { it.overlaps(a.shown(toShown)) } }
            page.cosObject.keepOnly(OF_PAGE)
            page.resources = PDResources()
            PDPageContentStream(doc, page, PDPageContentStream.AppendMode.OVERWRITE, true).use { c ->
                val image = file.inputStream().use { JPEGFactory.createFromStream(doc, it) }
                c.transform(page.fromShown())
                c.drawImage(image, Matrix(size.width, 0f, 0f, -size.height, 0f, size.height))
            }
        }
    }

    private fun PDAnnotation.shown(toShown: Matrix): Rect = rectangle?.let { r ->
        PathBounds.of(listOf(r.lowerLeftX to r.lowerLeftY, r.upperRightX to r.upperRightY).map { (x, y) -> toShown.transformPoint(x, y) })
    } ?: Rect.Zero

    /** Pages can have their resources from the folder of pages they are in, and would keep them there. */
    private fun ownResources(doc: PDDocument) {
        val pages = doc.pages.toList()
        for (p in pages) if (!p.cosObject.containsKey(COSName.RESOURCES)) p.resources?.let { p.resources = it }
        for (p in pages) {
            var up = p.cosObject.getDictionaryObject(COSName.PARENT) as? COSDictionary
            var steps = 0
            while (up != null && steps++ < 64) {
                up.removeItem(COSName.RESOURCES)
                up = up.getDictionaryObject(COSName.PARENT) as? COSDictionary
            }
        }
    }

    /** Some programs list the drawings of all pages on every page: those of the replaced pages go from the others' lists, also from those inside their drawings, unless they are drawn there, too. */
    private fun dropUnused(doc: PDDocument, replaced: Set<Int>) {
        fun list(of: PDResources?) = of?.cosObject?.getDictionaryObject(COSName.XOBJECT) as? COSDictionary
        fun COSDictionary.drawings() = keySet().mapNotNull { getDictionaryObject(it) }
        val theirs = identities(emptyList())
        fun add(of: PDResources?) {
            for (d in list(of)?.drawings().orEmpty()) if (theirs.add(d)) add(((d as? COSDictionary)?.getDictionaryObject(COSName.RESOURCES) as? COSDictionary)?.let(::PDResources))
        }
        replaced.forEach { add(doc.getPage(it).resources) }
        if (theirs.isEmpty()) return
        val seen = identities(emptyList())
        /** What [of] lists without what only the replaced pages draw; null if it stays as it is. */
        fun pruned(of: PDContentStream, resources: PDResources?): PDResources? {
            val listed = list(resources) ?: return null
            for (d in listed.drawings()) if (d is COSStream && d.getCOSName(COSName.SUBTYPE) == COSName.FORM && seen.add(d)) PDFormXObject(d).let { form -> pruned(form, form.resources)?.let { form.resources = it } }
            if (listed.drawings().none { it in theirs }) return null
            val used = PageContent.drawn(of, resources!!)
            val kept = COSDictionary(listed)
            for (name in listed.keySet()) if (name !in used && listed.getDictionaryObject(name) in theirs) kept.removeItem(name)
            return PDResources(COSDictionary(resources.cosObject).also { it.setItem(COSName.XOBJECT, kept) })
        }
        doc.pages.forEachIndexed { n, page -> if (n !in replaced) pruned(page, page.resources)?.let { page.resources = it } }
    }

    /** Links and bookmarks can lead to a place by its name, which is often made of its heading: they get the place itself, and the names go. */
    private fun nameless(doc: PDDocument) {
        fun place(of: PDDestination?): PDDestination? = if (of !is PDNamedDestination) of else runCatching { doc.documentCatalog.findNamedDestinationPage(of) }.getOrNull()
        for (page in doc.pages) for (link in page.annotations.filterIsInstance<PDAnnotationLink>()) runCatching {
            val action = link.action
            if (action is PDActionGoTo) action.destination = place(action.destination) else if (action == null) link.destination = place(link.destination)
        }
        fun walk(node: PDOutlineNode, depth: Int) {
            if (depth > 32) return
            for (item in node.children()) {
                runCatching {
                    val action = item.action
                    if (action is PDActionGoTo) action.destination = place(action.destination) else if (action == null) item.setDestination(place(item.destination))
                }
                walk(item, depth + 1)
            }
        }
        doc.documentCatalog.documentOutline?.let { walk(it, 0) }
    }

    /** A bookmark is often the page's own heading. */
    private fun renameBookmarks(doc: PDDocument, replaced: Set<Int>) {
        fun walk(node: PDOutlineNode, depth: Int) {
            if (depth > 32) return
            for (item in node.children()) {
                val at = runCatching { item.findDestinationPage(doc)?.let { doc.pages.indexOf(it) } }.getOrNull()
                if (at != null && at in replaced) item.title = "Page ${at + 1}"
                walk(item, depth + 1)
            }
        }
        doc.documentCatalog.documentOutline?.let { walk(it, 0) }
    }

    private fun identities(of: List<COSBase>): MutableSet<COSBase> = Collections.newSetFromMap(IdentityHashMap<COSBase, Boolean>()).also { it += of }
}
