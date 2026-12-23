package app.printjet.markup

import android.graphics.PointF
import android.util.Log
import androidx.compose.ui.geometry.Rect
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationPopup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDNonTerminalField
import com.tom_roush.pdfbox.util.Matrix
import java.io.File
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Puts a picture in the place of a page's content, so that what Hide and Blur cover is really
 * gone, and removes every other trace of that page's words from the file: its form fields and
 * comments, the text for screen readers, bookmarks, and drawings that other pages list but don't
 * use. Blocking: call off the main thread.
 */
internal object Redaction {

    /**
     * Filled-in fields, stamps and comments become part of the page's content: all of them, so that
     * they are in its picture, or those that touch one of [under] (on the page as shown), so that
     * what is written there next stands over them. Programs draw them over everything else.
     */
    fun drawAnnotations(doc: PDDocument, page: PDPage, under: List<Rect>? = null) {
        val toShown = page.toShown()
        val touched = page.annotations.filter { a -> a !is PDAnnotationLink && (under == null || !a.isHidden && under.any { it.overlaps(a.shown(toShown)) }) }
        // A comment's window goes with it.
        val drawn = page.annotations.filter { a -> a in touched || a is PDAnnotationPopup && touched.any { it.cosObject === a.cosObject.getDictionaryObject(COSName.PARENT) } }
        if (drawn.isEmpty()) return
        draftFields(doc, drawn.filterIsInstance<PDAnnotationWidget>())
        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { c ->
            for (a in drawn) {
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
            }
        }
        forgetFields(doc, page, drawn.filterIsInstance<PDAnnotationWidget>())
        page.annotations = page.annotations.filter { it !in drawn }
    }

    /** Some programs leave it to the reader to draw what was typed in a field. */
    private fun draftFields(doc: PDDocument, widgets: List<PDAnnotationWidget>) {
        val bare = identities(widgets.filter { it.normalAppearanceStream == null }.map { it.cosObject })
        val form = doc.documentCatalog.acroForm ?: return
        for (field in form.fieldTree.filter { f -> f !is PDNonTerminalField && f.widgets.any { it.cosObject in bare } })
            runCatching { form.refreshAppearances(listOf(field)) }.onFailure { Log.w("PrintJet", "field not drawn", it) }
    }

    private object PathBounds {
        fun of(p: List<PointF>) = Rect(p.minOf { it.x }, p.minOf { it.y }, p.maxOf { it.x }, p.maxOf { it.y })
    }

    /** Fields that were only on this page leave the form with what was typed in them. */
    private fun forgetFields(doc: PDDocument, page: PDPage, widgets: List<PDAnnotationWidget>) {
        val form = doc.documentCatalog.acroForm ?: return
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
        // The same values a second time, and the order in which fields are worked out.
        form.cosObject.removeItem(COSName.getPDFName("XFA"))
        form.cosObject.removeItem(COSName.getPDFName("CO"))
    }

    /**
     * Replaces the content of the pages: [pictures] has a JPEG for each, and [covers] what must
     * not be reached any more, on the page as shown. Links elsewhere on the page stay.
     */
    fun replace(doc: PDDocument, pictures: Map<Int, File>, covers: Map<Int, List<Rect>>) {
        ownResources(doc)
        dropUnused(doc, pictures.keys)
        renameBookmarks(doc, pictures.keys)
        doc.documentCatalog.cosObject.apply {
            removeItem(COSName.STRUCT_TREE_ROOT)
            removeItem(COSName.MARK_INFO)
        }
        for ((n, file) in pictures) {
            val page = doc.getPage(n)
            val size = page.shownSize()
            val rects = covers[n].orEmpty()
            val toShown = page.toShown()
            page.annotations = page.annotations.filter { a -> a is PDAnnotationLink && rects.none { it.overlaps(a.shown(toShown)) } }
            for (key in listOf("Thumb", "PieceInfo", "Metadata", "B", "StructParents", "AA")) page.cosObject.removeItem(COSName.getPDFName(key))
            page.cosObject.removeItem(COSName.CONTENTS)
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

    /** Some programs list the drawings of all pages on every page: those of the replaced pages go from the others' lists. */
    private fun dropUnused(doc: PDDocument, replaced: Set<Int>) {
        fun list(page: PDPage) = page.resources?.cosObject?.getDictionaryObject(COSName.XOBJECT) as? COSDictionary
        fun COSDictionary.drawings() = keySet().mapNotNull { getDictionaryObject(it) }
        val theirs = identities(replaced.flatMap { list(doc.getPage(it))?.drawings().orEmpty() })
        if (theirs.isEmpty()) return
        for (n in 0 until doc.numberOfPages) {
            if (n in replaced) continue
            val page = doc.getPage(n)
            val listed = list(page) ?: continue
            if (listed.drawings().none { it in theirs }) continue
            val used = PageContent.drawn(page, page.resources)
            val kept = COSDictionary(listed)
            for (name in listed.keySet()) if (name !in used && listed.getDictionaryObject(name) in theirs) kept.removeItem(name)
            page.resources = PDResources(COSDictionary(page.resources.cosObject).also { it.setItem(COSName.XOBJECT, kept) })
        }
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

    private fun identities(of: List<COSBase>): Set<COSBase> = Collections.newSetFromMap(IdentityHashMap<COSBase, Boolean>()).also { it += of }
}
