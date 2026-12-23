package app.printjet.text

import com.tom_roush.pdfbox.contentstream.PDContentStream
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition

/**
 * Whether the text that a page of a PDF brings is all it says. A scan can have a line printed on
 * it: the name of the app that made it, a web address, a court's filing line. Such a page is read
 * from its picture too, and what says clearly more counts. So a title page or a slide with a photo
 * keeps its own exact words. The one rule for every tool that needs the text of a page.
 */
internal object LittleText {

    /** A page with fewer letters than this has no text of its own: a page number or a stamp on a scan. */
    const val FEW = 12

    /** So many are more than a line or two printed on a scan. */
    const val LITTLE = 200

    fun letters(text: String): Int = text.count(Char::isLetterOrDigit)

    /** Whether the picture of [page] may say more than its own text, which has so many [letters]. */
    fun mayBeMore(letters: Int, page: PDPage): Boolean = letters in FEW until LITTLE && runCatching { showsLargePicture(page) }.getOrDefault(false)

    /** Whether so many letters [read] on the page's picture count, and not the page's [own]. */
    fun isMore(read: Int, own: Int): Boolean = read >= 2 * own

    /** By the pixels of what the page draws, without decoding any of it. A scan can also be cut into strips. */
    private fun showsLargePicture(page: PDPage): Boolean {
        // About 50 dots an inch, if it filled the page: with fewer nothing could be read.
        val enough = page.cropBox.run { width.toLong() * height.toLong() } / 2
        val pictures = drawings(page.resources) ?: return false
        // The list first, as that is quick. But some programs give all pages the same one.
        return pixels(pictures) >= enough && pixels(page, page.resources, 0) >= enough
    }

    private fun drawings(resources: PDResources?) = resources?.cosObject?.getDictionaryObject(COSName.XOBJECT) as? COSDictionary

    private fun COSStream.pixels() = maxOf(getInt(COSName.WIDTH), 0).toLong() * maxOf(getInt(COSName.HEIGHT), 0)

    /** Of all pictures in the list [all], and in those of its forms. */
    private fun pixels(all: COSDictionary, seen: MutableSet<COSBase> = mutableSetOf()): Long = all.keySet().sumOf { name ->
        val one = all.getDictionaryObject(name) as? COSStream
        if (one == null || !seen.add(one)) 0L
        else if (one.getCOSName(COSName.SUBTYPE) == COSName.IMAGE) one.pixels()
        else ((one.getDictionaryObject(COSName.RESOURCES) as? COSDictionary)?.getDictionaryObject(COSName.XOBJECT) as? COSDictionary)?.let { pixels(it, seen) } ?: 0L
    }

    /** Of those that [content] draws. */
    private fun pixels(content: PDContentStream, resources: PDResources?, depth: Int): Long {
        val all = drawings(resources) ?: return 0
        var sum = 0L
        var last: Any? = null
        for (token in PDFStreamParser(content).also { it.parse() }.tokens) {
            if (token is Operator && token.name == "Do") {
                val one = (last as? COSName)?.let(all::getDictionaryObject) as? COSStream
                if (one?.getCOSName(COSName.SUBTYPE) == COSName.IMAGE) sum += one.pixels()
                else if (one != null && depth < DEEPEST) sum += PDFormXObject(one).let { pixels(it, it.resources ?: resources, depth + 1) }
            }
            last = token
        }
        return sum
    }

    /** Forms in forms: no more than this, in case one draws itself. */
    private const val DEEPEST = 8
}

/** Collects the text that a page brings itself. */
internal abstract class OwnFinder : PDFTextStripper() {

    /** Letters and signs that can be seen, and those that can't. */
    protected var seen = 0
    protected var unseen = 0

    init {
        sortByPosition = true
    }

    override fun processTextPosition(text: TextPosition) {
        if (graphicsState.textState.renderingMode == RenderingMode.NEITHER) unseen++ else seen++
        super.processTextPosition(text)
    }

    /** [LittleText.mayBeMore], after the page. Unseen text is what was read on its picture before. */
    protected fun mayBeMore(letters: Int, page: PDPage) = unseen < LittleText.FEW && LittleText.mayBeMore(letters, page)
}
