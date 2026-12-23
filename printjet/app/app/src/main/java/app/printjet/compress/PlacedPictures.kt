package app.printjet.compress

import android.util.Log
import com.tom_roush.pdfbox.contentstream.PDFStreamEngine
import com.tom_roush.pdfbox.contentstream.operator.DrawObject
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.contentstream.operator.state.Concatenate
import com.tom_roush.pdfbox.contentstream.operator.state.Restore
import com.tom_roush.pdfbox.contentstream.operator.state.Save
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import java.util.IdentityHashMap
import kotlin.math.hypot

/** A picture in a PDF, the [page] it is first on, and its largest size on paper, in inches. */
class PlacedPicture(val stream: COSStream, val page: Int) {
    var width = 0f
        private set
    var height = 0f
        private set

    fun seen(width: Float, height: Float) {
        this.width = maxOf(this.width, width)
        this.height = maxOf(this.height, height)
    }

    /** What part of its pixels, each way, is enough for [dpi] wherever it is drawn. */
    fun scaleFor(dpi: Int): Float =
        maxOf(dpi * width / stream.getInt(COSName.WIDTH, 1), dpi * height / stream.getInt(COSName.HEIGHT, 1)).coerceAtMost(1f)
}

/**
 * The pictures that the pages of a PDF draw, also those within forms and notes, each once however
 * often it is used. Pictures on a page that can't be followed to its end aren't among them: one
 * could be drawn larger there than was seen.
 */
class PlacedPictures private constructor() : PDFStreamEngine() {

    private val pictures = IdentityHashMap<COSStream, PlacedPicture>()
    private var page = 0
    private var unit = 1f

    init {
        addOperator(Concatenate())
        addOperator(Save())
        addOperator(Restore())
        addOperator(DrawObject())
    }

    fun firstOn(page: Int): List<PlacedPicture> = pictures.values.filter { it.page == page }

    private fun read(n: Int, p: PDPage) {
        page = n
        unit = p.userUnit / 72
        try {
            processPage(p)
            p.annotations.forEach(::showAnnotation)
        } catch (e: Exception) {
            Log.w("PrintJet", "page ${n + 1} not followed", e)
            val objects = p.resources?.cosObject?.getDictionaryObject(COSName.XOBJECT) as? COSDictionary ?: return
            objects.keySet().forEach { pictures.remove(objects.getDictionaryObject(it)) }
        }
    }

    override fun processOperator(operator: Operator, operands: List<COSBase>) {
        val name = operands.firstOrNull() as? COSName
        if (operator.name == "Do" && name != null) {
            val drawn = (resources?.cosObject?.getDictionaryObject(COSName.XOBJECT) as? COSDictionary)?.getDictionaryObject(name)
            if (drawn is COSStream && drawn.getCOSName(COSName.SUBTYPE) == COSName.IMAGE) {
                val m = graphicsState.currentTransformationMatrix
                pictures.getOrPut(drawn) { PlacedPicture(drawn, page) }
                    .seen(hypot(m.scaleX, m.shearY) * unit, hypot(m.shearX, m.scaleY) * unit)
                return
            }
        }
        super.processOperator(operator, operands)
    }

    companion object {
        fun of(doc: PDDocument, onPage: () -> Unit): PlacedPictures = PlacedPictures().apply {
            doc.pages.forEachIndexed { n, p -> onPage(); read(n, p) }
        }
    }
}
