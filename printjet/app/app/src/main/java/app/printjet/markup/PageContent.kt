package app.printjet.markup

import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.PointF
import androidx.compose.ui.geometry.Offset
import app.printjet.docscan.OcrScript
import app.printjet.docscan.TextReader
import com.tom_roush.pdfbox.contentstream.PDContentStream
import com.tom_roush.pdfbox.contentstream.PDFGraphicsStreamEngine
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdfwriter.ContentStreamWriter
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.documentinterchange.markedcontent.PDPropertyList
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType3Font
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDTransparencyGroup
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImage
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import com.tom_roush.pdfbox.util.Matrix
import com.tom_roush.pdfbox.util.Vector
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * A line of text or a picture that a page already has, in the page's points as it is shown.
 * [places] are the drawing commands it is made of (see PageContent), none if it was read from a
 * picture of the page. [base] is how far its baseline is below its top.
 */
data class Piece(
    val page: Int, val x: Float, val y: Float, val w: Float, val h: Float, val angle: Float,
    val places: Set<List<Int>> = emptySet(),
    val text: String? = null, val size: Float = 0f, val base: Float = 0f, val color: Int = Art.OPAQUE,
    val font: Font = Font.SANS, val bold: Boolean = false, val italic: Boolean = false,
    val flipX: Boolean = false
) {
    /** The same place as an object's, for the geometry. */
    val box: Item get() = Item(0, page, x, y, w, h, Blur, angle)
}

/**
 * Finds the text and pictures in a page's own content, and takes them out of it. A drawing
 * command is known by its number in its stream; one in a form (a drawing within the page) by the
 * number of the command that draws the form, then its own. Blocking: call off the main thread.
 */
object PageContent {

    /** What can be changed on [page]; a picture that fills the page is its paper, and left out. */
    fun find(doc: PDDocument, page: Int): List<Piece> {
        val p = doc.getPage(page)
        val finder = Finder(p, page)
        finder.processPage(p)
        return finder.pictures + lines(finder.runs, page, finder.gaps)
    }

    /** The picture of [piece], as it is stored in the PDF. */
    fun picture(doc: PDDocument, piece: Piece): Bitmap? {
        val p = doc.getPage(piece.page)
        return Finder(p, piece.page, wanted = piece.places.single()).also { it.processPage(p) }.found
    }

    /** Lines of text on a picture of the page that is [width] points wide, with the colours they and their paper have there. */
    fun read(picture: Bitmap, page: Int, width: Float, reader: TextReader, script: OcrScript): List<Piece> {
        val text = reader.read(picture, script)
        val k = width / text.width
        return text.lines.filter { it.text.isNotBlank() && it.right > it.left && it.bottom > it.top }.map { l ->
            val x = l.left.toInt().coerceIn(0, picture.width - 1)
            val y = l.top.toInt().coerceIn(0, picture.height - 1)
            val ink = picture.inkIn(x, y, (l.right - l.left).toInt().coerceIn(1, picture.width - x), (l.bottom - l.top).toInt().coerceIn(1, picture.height - y))
            val h = (l.bottom - l.top) * k
            Piece(page, (l.left + l.right) / 2 * k, (l.top + l.bottom) / 2 * k, (l.right - l.left) * k, h, 0f, text = l.text, size = h * 0.85f, base = h * 0.8f, color = ink)
        }
    }

    /** The colour of the writing: the pixels that differ most from what is around them. */
    private fun Bitmap.inkIn(x: Int, y: Int, w: Int, h: Int): Int {
        val paper = colorOf(x, y, w, h)
        val px = IntArray(w * h).also { getPixels(it, 0, w, x, y, w, h) }
        fun far(c: Int) = listOf(16, 8, 0).sumOf { abs((c shr it and 255) - (paper shr it and 255)) }
        val most = px.maxOf(::far)
        if (most < 60) return Art.OPAQUE
        val ink = px.filter { far(it) >= most * 0.8 }
        fun mean(shift: Int) = ink.sumOf { it shr shift and 255 } / ink.size
        return Art.OPAQUE or (mean(16) shl 16) or (mean(8) shl 8) or mean(0)
    }

    /** What one command writes. [seen] is false for the unseen text of a scan. */
    internal class Run(
        val place: List<Int>, val text: String, val at: Offset, val end: Offset, val angle: Float, val size: Float, val color: Int, val font: Font, val bold: Boolean, val italic: Boolean, val seen: Boolean
    )

    /** Joins what stands on one line, side by side, in the same size. A line with one of the [gaps] in it is left alone: what can't be read would stay on the page, and be missing in what is written instead. */
    private fun lines(runs: List<Run>, page: Int, gaps: List<Pair<Offset, Offset>>): List<Piece> {
        val lines = mutableListOf<MutableList<Run>>()
        for (r in runs.filter { it.seen }) {
            val line = lines.lastOrNull { l ->
                val last = l.last()
                val gap = (r.at - last.end).turned(-last.angle)
                val same = abs(r.angle - last.angle) < 1f && r.size in last.size * 0.8f..last.size * 1.25f && abs(gap.y) < last.size * 0.2f
                // Beside the last one, or the same text again to make it bold.
                same && (gap.x in -last.size * 0.5f..last.size * 0.9f || r.text == last.text && (r.at - last.at).getDistance() < last.size * 0.15f)
            }
            if (line != null) line += r else lines += mutableListOf(r)
        }
        return lines.mapNotNull { l ->
            val first = l.first()
            val text = StringBuilder(first.text)
            var last = first
            for (r in l.drop(1)) {
                if (r.text == last.text && (r.at - last.at).getDistance() < last.size * 0.15f) continue
                val gap = (r.at - last.end).turned(-last.angle).x
                if (gap > last.size * 0.15f && !text.endsWith(" ") && !r.text.startsWith(" ")) text.append(' ')
                text.append(r.text)
                last = r
            }
            if (text.isBlank()) return@mapNotNull null
            val size = first.size
            val w = (last.end - first.at).turned(-first.angle).x
            val hasGap = gaps.any { (from, to) ->
                val a = (from - first.at).turned(-first.angle)
                val b = (to - first.at).turned(-first.angle)
                abs(a.y) < size * 0.2f && maxOf(a.x, b.x) > -size * 0.1f && minOf(a.x, b.x) < w + size * 0.1f
            }
            if (hasGap) return@mapNotNull null
            // From a little above the capitals to below the tails.
            val top = first.at + Offset(0f, -size * ABOVE).turned(first.angle)
            val middle = top + Offset(w / 2, size * (ABOVE + BELOW) / 2).turned(first.angle)
            Piece(
                page, middle.x, middle.y, w, size * (ABOVE + BELOW), first.angle, l.map { it.place }.toSet(),
                text.toString().trimEnd().asRead().trimEnd(), size, size * ABOVE, first.color, first.font, first.bold, first.italic
            )
        }
    }

    private const val ABOVE = 0.92f
    private const val BELOW = 0.24f

    /** A marked part of the content that says itself what is written in it. Browsers do so for what a font puts another shape in for. */
    private class Told(val text: String?) {
        /** It stands for letters that can't be read, once for all of them. */
        var used = false

        /** Its letters can be read: they count. */
        var read = false
    }

    private class Finder(page: PDPage, private val number: Int, private val wanted: List<Int>? = null) : Numbered(page) {

        val runs = mutableListOf<Run>()
        val pictures = mutableListOf<Piece>()

        /** From where to where something is written that nothing explains. */
        val gaps = mutableListOf<Pair<Offset, Offset>>()
        var found: Bitmap? = null

        private val toShown = page.toShown()
        private val area = page.shownSize().let { it.width * it.height }

        private var text = StringBuilder()

        /** Hebrew and Arabic only: each letter with its place, since some programs write them from right to left. */
        private val letters = mutableListOf<Triple<Offset, Offset, String>>()
        private var start: Matrix? = null
        private var end: Offset = Offset.Zero
        private var writes: PDFont? = null

        /** Whether a letter of this command can't be read. */
        private var blind = false

        /** The marked parts that are open, in this stream. */
        private var told = ArrayDeque<Told>()

        override fun ends(operator: Operator) = wrote()

        override fun starts(operator: Operator, operands: List<COSBase>) {
            when (operator.name) {
                "BMC" -> told += Told(null)
                "BDC" -> told += Told(operands.lastOrNull().properties(resources)?.getString(ACTUAL_TEXT))
                "EMC" -> told.removeLastOrNull()
            }
            blind = false
            text = StringBuilder()
            letters.clear()
            start = null
        }

        override fun enter(show: () -> Unit) {
            val outer = told
            told = ArrayDeque()
            try { show() } finally { told = outer }
        }

        private fun wrote() {
            val from = start ?: return
            val font = writes ?: return
            start = null
            val state = graphicsState
            var origin = shown(from.translateX, from.translateY)
            val along = shown(from.translateX + from.scaleX, from.translateY + from.shearY) - origin
            val up = shown(from.translateX + from.shearX, from.translateY + from.scaleY) - origin
            val angle = Math.toDegrees(atan2(along.y, along.x).toDouble()).toFloat()
            // Mirrored text can't be written again.
            if (along.x * up.y - along.y * up.x >= 0) return
            val mode = state.textState.renderingMode
            val seen = mode != RenderingMode.NEITHER && mode != RenderingMode.NEITHER_CLIP
            val said = if (seen) told.lastOrNull { it.text != null && !it.read } else null
            if (said != null && (said.used || blind)) {
                // In the order of the page, as letters are found on it.
                text = StringBuilder(if (said.used) "" else said.text.orEmpty().let { if (it.runsLeft()) it.asRead() else it })
                said.used = true
            } else if (seen && blind) {
                gaps += origin to end
                return
            } else {
                said?.read = true
            }
            if (said?.used != true && text.toString().runsLeft()) {
                val placed = letters.sortedBy { (it.first - origin).turned(-angle).x }
                text = StringBuilder()
                placed.forEachIndexed { i, (at, _, letter) -> if (i > 0 && isGap(placed[i - 1].second, at, angle, hypot(up.x, up.y), 0f)) text.append(' '); text.append(if (letter.runsLeft()) letter.reversed() else letter) }
                origin = placed.first().first
                end = placed.last().second
            }
            val name = font.name.orEmpty()
            val bold = listOf("bold", "black", "heavy").any { it in name.lowercase() } || font.fontDescriptor?.isForceBold == true || (font.fontDescriptor?.fontWeight ?: 0f) >= 600f
            val italic = listOf("italic", "oblique").any { it in name.lowercase() } || font.fontDescriptor?.isItalic == true
            val color = runCatching { (if (mode == RenderingMode.STROKE) state.strokingColor else state.nonStrokingColor).toRGB() }.getOrDefault(0)
            runs += Run(
                place, text.toString(), origin, end, angle, hypot(up.x, up.y), Art.OPAQUE or color,
                Font.like(name, serif = font.fontDescriptor?.isSerif == true), bold, italic, seen
            )
        }

        override fun showGlyph(textRenderingMatrix: Matrix, font: PDFont, code: Int, unicode: String?, displacement: Vector) {
            val at = shown(textRenderingMatrix.translateX, textRenderingMatrix.translateY)
            val letter = (unicode ?: runCatching { font.toUnicode(code) }.getOrNull()).orEmpty().takeIf(::isReadable).orEmpty()
            if (letter.isEmpty() && code != 32) blind = true
            if (start == null) { start = textRenderingMatrix.clone(); writes = font } else {
                // Some programs only move on between two words.
                val along = shown(textRenderingMatrix.translateX + textRenderingMatrix.scaleX, textRenderingMatrix.translateY + textRenderingMatrix.shearY) - at
                val size = hypot(textRenderingMatrix.shearX, textRenderingMatrix.scaleY)
                val spaced = graphicsState.textState.let { if (it.fontSize == 0f) 0f else it.characterSpacing / it.fontSize * along.getDistance() }
                if (isGap(end, at, Math.toDegrees(atan2(along.y, along.x).toDouble()).toFloat(), size, spaced) && !text.endsWith(' ') && letter != " ") text.append(' ')
            }
            text.append(letter)
            val after = Matrix.concatenate(textRenderingMatrix, Matrix.getTranslateInstance(displacement.x, displacement.y))
            end = shown(after.translateX, after.translateY)
            letters += Triple(at, end, letter)
        }

        /** Fonts give some shapes a number that means nothing outside them. */
        private fun isReadable(letter: String) = letter.isNotEmpty() && letter.none { it == '\u0000' || it == '\uFFFD' || Character.getType(it) == Character.PRIVATE_USE.toInt() }

        /** Whether there is room for a space between two letters of [size], more than the [spaced] that is between all of them. */
        private fun isGap(from: Offset, to: Offset, angle: Float, size: Float, spaced: Float) = (to - from).turned(-angle).x - spaced > size * 0.2f

        override fun drawImage(image: PDImage) {
            if (wanted != null) {
                if (place == wanted) found = image.image
                return
            }
            val m = graphicsState.currentTransformationMatrix
            val o = shown(m.translateX, m.translateY)
            val right = shown(m.translateX + m.scaleX, m.translateY + m.shearY) - o
            val up = shown(m.translateX + m.shearX, m.translateY + m.scaleY) - o
            val w = right.getDistance()
            val h = up.getDistance()
            if (image.isStencil || w < 4f || h < 4f || w * h > area * PAPER) return
            val middle = o + (right + up) / 2f
            // Right and up in a PDF: right and up here, too, unless the picture is mirrored.
            val mirrored = right.x * up.y - right.y * up.x > 0
            val across = if (mirrored) right * -1f else right
            pictures += Piece(number, middle.x, middle.y, w, h, Math.toDegrees(atan2(across.y, across.x).toDouble()).toFloat(), setOf(place), flipX = mirrored)
        }

        private fun shown(x: Float, y: Float): Offset = toShown.transformPoint(x, y).let { Offset(it.x, it.y) }
    }

    /** A picture that covers this much of the page is a scan. */
    private const val PAPER = 0.9f

    /** Takes the commands at [places] out of [page]; what follows them stays where it is. */
    fun remove(doc: PDDocument, page: Int, places: Set<List<Int>>) {
        if (places.isEmpty()) return
        val p = doc.getPage(page)
        val advances = Advances(p, places).also { it.processPage(p) }.found
        // Pages can share their resources: this page gets its own.
        val resources = PDResources(COSDictionary(p.resources?.cosObject ?: COSDictionary()))
        val before = drawn(p, resources)
        val said = drawn(p, resources, by = MARKS)
        val parts = mutableSetOf<Int>()
        p.setContents(PDStream(doc).also { it.write(rewritten(doc, p, resources, places, advances, emptyList(), parts)) })
        resources.forget(before - drawn(p, resources))
        resources.forget(said - drawn(p, resources, by = MARKS), COSName.PROPERTIES)
        p.resources = resources
        hush(doc, p.cosObject, parts)
    }

    private val ACTUAL_TEXT = COSName.getPDFName("ActualText")
    private val MCID = COSName.getPDFName("MCID")

    /** What readers are told in the place of what is drawn, or as its heading. */
    private val SAID = listOf(ACTUAL_TEXT, COSName.getPDFName("Alt"), COSName.getPDFName("E"), COSName.getPDFName("T"))

    /** What a marked part says of itself: here, or in the list of the page. */
    private fun COSBase?.properties(resources: PDResources?): COSDictionary? = when (this) {
        is COSDictionary -> this
        is COSName -> (resources?.cosObject?.getDictionaryObject(COSName.PROPERTIES) as? COSDictionary)?.getDictionaryObject(this) as? COSDictionary
        else -> null
    }

    /**
     * What readers are told of a page lies apart from it: there it would still say what was taken
     * out. [parts] are the numbers of the marked parts of [page] that something was taken from.
     */
    private fun hush(doc: PDDocument, page: COSDictionary, parts: Set<Int>) {
        if (parts.isEmpty()) return
        val tree = doc.documentCatalog.cosObject.getDictionaryObject(COSName.STRUCT_TREE_ROOT) as? COSDictionary ?: return
        val seen = Collections.newSetFromMap(IdentityHashMap<COSBase, Boolean>())
        /** Whether this is about one of the parts. [on]: the page it is about. */
        fun quiet(node: COSBase?, on: COSBase?, depth: Int): Boolean = when (node) {
            is COSInteger -> on === page && node.intValue() in parts
            is COSArray -> (0 until node.size()).map { quiet(node.getObject(it), on, depth) }.any { it }
            is COSDictionary -> if (depth > 200 || !seen.add(node)) false else {
                val own = node.getDictionaryObject(COSName.getPDFName("Pg")) ?: on
                val part = node.getDictionaryObject(MCID)
                if (part != null) own === page && (part as? COSInteger)?.intValue() in parts
                else quiet(node.getDictionaryObject(COSName.K), own, depth + 1).also { if (it) SAID.forEach(node::removeItem) }
            }
            else -> false
        }
        quiet(tree.getDictionaryObject(COSName.K), null, 0)
    }

    private fun PDStream.write(bytes: ByteArray) = createOutputStream(COSName.FLATE_DECODE).use { it.write(bytes) }

    /** How far each command to be taken out moves on, in the units of TJ. */
    private class Advances(page: PDPage, private val places: Set<List<Int>>) : Numbered(page) {
        val found = HashMap<List<Int>, Float>()
        private var before: Matrix? = null

        override fun starts(operator: Operator, operands: List<COSBase>) {
            before = if (operator.name in WRITES && place in places) textMatrix?.clone() else null
        }

        override fun ends(operator: Operator) {
            // ' and " begin a new line first.
            val from = before?.let { if (operator.name == "'" || operator.name == "\"") textLineMatrix else it } ?: return
            val to = textMatrix ?: return
            val det = from.scaleX * from.scaleY - from.shearY * from.shearX
            val dx = to.translateX - from.translateX
            val dy = to.translateY - from.translateY
            val unit = graphicsState.textState.let { it.fontSize * it.horizontalScaling / 100 }
            if (det != 0f && unit != 0f) found[place] = -(dx * from.scaleY - dy * from.shearX) / det * 1000 / unit
        }
    }

    /** Runs through a page and numbers its drawing commands. */
    private abstract class Numbered(page: PDPage) : PDFGraphicsStreamEngine(page) {

        /** The number of the command being run, in each of the streams that are open. */
        private val at = ArrayDeque(listOf(-1))
        private var depth = 0

        val place: List<Int> get() = at.toList()

        /** Before and after a command of the page or of a form. */
        abstract fun starts(operator: Operator, operands: List<COSBase>)
        abstract fun ends(operator: Operator)

        /** Around the commands of a form. */
        open fun enter(show: () -> Unit) = show()

        /** Some commands run others: only what is written in the stream is counted. */
        override fun processOperator(operator: Operator, operands: MutableList<COSBase>) {
            val written = depth == 0
            if (written) {
                at[at.lastIndex]++
                starts(operator, operands)
            }
            depth++
            try {
                super.processOperator(operator, operands)
            } finally {
                depth--
            }
            if (written) ends(operator)
        }

        /** Its letters are drawings of their own; their commands are not the page's. */
        override fun showType3Glyph(textRenderingMatrix: Matrix, font: PDType3Font, code: Int, unicode: String?, displacement: Vector) = Unit

        override fun showForm(form: PDFormXObject) = within { super.showForm(form) }

        override fun showTransparencyGroup(form: PDTransparencyGroup) = within { super.showTransparencyGroup(form) }

        private fun within(show: () -> Unit) {
            val outer = depth
            at += -1
            depth = 0
            try {
                enter(show)
            } finally {
                depth = outer
                at.removeLast()
            }
        }

        // Lines and areas are of no interest, but the engine asks where a path has come to.
        private var current = PointF()
        override fun getCurrentPoint(): PointF = current
        override fun moveTo(x: Float, y: Float) { current = PointF(x, y) }
        override fun lineTo(x: Float, y: Float) { current = PointF(x, y) }
        override fun curveTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) { current = PointF(x3, y3) }
        override fun appendRectangle(p0: PointF, p1: PointF, p2: PointF, p3: PointF) { current = p0 }
        override fun drawImage(image: PDImage) = Unit
        override fun clip(windingRule: Path.FillType) = Unit
        override fun closePath() = Unit
        override fun endPath() = Unit
        override fun strokePath() = Unit
        override fun fillPath(windingRule: Path.FillType) = Unit
        override fun fillAndStrokePath(windingRule: Path.FillType) = Unit
        override fun shadingFill(shadingName: COSName) = Unit
    }

    internal val WRITES = setOf("Tj", "TJ", "'", "\"")

    /** A marked part around what is taken out: [at] is where in the new commands it says what it is. */
    private class Around(val at: Int, val says: COSBase?, var hit: Boolean = false)

    /**
     * The commands of [stream] without those at [places], which start with [prefix]; changed forms
     * are added to [resources]. What the marked parts around them say goes, too, and their numbers
     * are added to [parts].
     */
    private fun rewritten(doc: PDDocument, stream: PDContentStream, resources: PDResources, places: Set<List<Int>>, advances: Map<List<Int>, Float>, prefix: List<Int>, parts: MutableSet<Int>): ByteArray {
        val tokens = PDFStreamParser(stream).also { it.parse() }.tokens
        val out = ArrayList<Any>(tokens.size)
        var operands = ArrayList<COSBase>()
        var n = -1
        val open = ArrayDeque<Around>()
        fun close() {
            val last = open.removeLastOrNull()?.takeIf { it.hit } ?: return
            val says = last.says.properties(resources) ?: return
            (says.getDictionaryObject(MCID) as? COSInteger)?.let { parts += it.intValue() }
            if (SAID.none(says::containsKey)) return
            val kept = COSDictionary(says).also { SAID.forEach(it::removeItem) }
            // Others can use the one in the list.
            out[last.at] = if (last.says is COSName) { resources.ownList(COSName.PROPERTIES); resources.add(PDPropertyList.create(kept)) } else kept
        }
        for (t in tokens) {
            if (t !is Operator) { operands += t as COSBase; continue }
            n++
            val here = prefix + n
            when (t.name) {
                "BMC", "BDC" -> open += Around(out.size + operands.size - 1, operands.lastOrNull())
                "EMC" -> close()
            }
            if (places.any { it.size >= here.size && it.subList(0, here.size) == here }) open.forEach { it.hit = true }
            val inner = places.filter { it.size > here.size && it.subList(0, here.size) == here }.toSet()
            when {
                inner.isNotEmpty() && t.name == "Do" -> {
                    val old = resources.getXObject(operands[0] as COSName) as PDFormXObject
                    val copy = PDFormXObject(PDStream(doc))
                    for ((key, value) in old.cosObject.entrySet()) if (key !in STREAM) copy.cosObject.setItem(key, value)
                    // A form without resources of its own uses the page's.
                    val own = old.resources?.let { PDResources(COSDictionary(it.cosObject)) }
                    val before = own?.let { drawn(old, it) }
                    copy.contentStream.write(rewritten(doc, old, own ?: resources, places, advances, here, parts))
                    own?.let {
                        it.forget(before.orEmpty() - drawn(copy, it))
                        it.forget(drawn(old, old.resources, by = MARKS) - drawn(copy, it, by = MARKS), COSName.PROPERTIES)
                        copy.resources = it
                    }
                    resources.ownList(COSName.XOBJECT)
                    out.add(resources.add(copy, "PJ"))
                    out.add(t)
                }
                here !in places -> { out.addAll(operands); out.add(t) }
                t.name in WRITES -> {
                    if (t.name == "\"") {
                        out.add(operands[0]); out.add(Operator.getOperator("Tw"))
                        out.add(operands[1]); out.add(Operator.getOperator("Tc"))
                    }
                    if (t.name == "'" || t.name == "\"") out.add(Operator.getOperator("T*"))
                    advances[here]?.let { by ->
                        out.add(COSArray().also { it.add(COSFloat(by)) })
                        out.add(Operator.getOperator("TJ"))
                    }
                }
                // A picture: nothing comes in its place.
            }
            operands = ArrayList()
        }
        out.addAll(operands)
        while (open.isNotEmpty()) close()
        return java.io.ByteArrayOutputStream().also { ContentStreamWriter(it).writeTokens(out) }.toByteArray()
    }

    private val STREAM = setOf(COSName.LENGTH, COSName.FILTER, COSName.DECODE_PARMS, COSName.F)

    /** The list of drawings, or another [kind], in shared resources is shared as well. */
    private fun PDResources.ownList(kind: COSName) {
        val shared = cosObject.getDictionaryObject(kind) as? COSDictionary ?: return
        cosObject.setItem(kind, COSDictionary(shared))
    }

    /** Drawings, or others of this [kind], that are not used any more: listed, they would stay in the file. */
    private fun PDResources.forget(names: Set<COSName>, kind: COSName = COSName.XOBJECT) {
        if (names.isEmpty()) return
        ownList(kind)
        (cosObject.getDictionaryObject(kind) as? COSDictionary)?.let { list -> names.forEach(list::removeItem) }
    }

    private val DRAWS = setOf("Do")

    /** The commands that can name what a marked part says. */
    private val MARKS = setOf("BDC", "DP")

    // Used by Redaction too: which drawings a stream and the forms in it use.

    /** The names of the drawings that [stream] uses by its page's resources: its own, and those of forms without resources. Or of what else is named last before the commands in [by]. */
    internal fun drawn(stream: PDContentStream, resources: PDResources, seen: MutableSet<COSBase> = mutableSetOf(), by: Set<String> = DRAWS): Set<COSName> {
        val names = mutableSetOf<COSName>()
        val forms = mutableSetOf<COSName>()
        var last: Any? = null
        for (t in PDFStreamParser(stream).also { it.parse() }.tokens) {
            if (t is Operator) (last as? COSName)?.let {
                if (t.name in by) names += it
                if (t.name in DRAWS) forms += it
            }
            last = t
        }
        for (name in forms) {
            val form = runCatching { resources.getXObject(name) }.getOrNull() as? PDFormXObject ?: continue
            if (seen.add(form.cosObject) && form.resources == null) names += drawn(form, resources, seen, by)
        }
        return names
    }
}
