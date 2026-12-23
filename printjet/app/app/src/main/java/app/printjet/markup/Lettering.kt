package app.printjet.markup

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.LeadingMarginSpan
import android.text.style.MetricAffectingSpan
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil

/** The fonts for text on a page; all of them are in the assets, under the SIL Open Font License. [styles]: it has a bold and an italic of its own. */
enum class Font(val label: String, private val asset: String, val styles: Boolean = true) {
    SANS("Sans", "word-fonts/PJClassicSans"),
    SERIF("Serif", "word-fonts/PJClassicSerif"),
    MONO("Typewriter", "word-fonts/PJClassicMono"),
    SOFT_SANS("Soft sans", "word-fonts/PJOfficeSans"),
    BOOK("Book", "word-fonts/PJOfficeSerif"),
    CAVEAT("Caveat", "sign-fonts/Caveat", false),
    DANCING("Dancing Script", "sign-fonts/DancingScript", false),
    GREAT_VIBES("Great Vibes", "sign-fonts/GreatVibes", false),
    SACRAMENTO("Sacramento", "sign-fonts/Sacramento", false);

    fun file(bold: Boolean, italic: Boolean): String = when {
        !styles -> "$asset.ttf"
        bold && italic -> "$asset-BoldItalic.ttf"
        bold -> "$asset-Bold.ttf"
        italic -> "$asset-Italic.ttf"
        else -> "$asset-Regular.ttf"
    }

    /** What the font lacks, Android takes from its own fonts. */
    fun load(context: Context, bold: Boolean = false, italic: Boolean = false): Typeface = file(bold, italic).let { f ->
        loaded.getOrPut(f) { Typeface.createFromAsset(context.applicationContext.assets, f) }
    }

    companion object {
        private val loaded = ConcurrentHashMap<String, Typeface>()

        /**
         * The one that comes closest to a PDF's own font, by its name; [serif] is what the font says
         * about itself. "Roman" and "Book" only mean the normal weight in many families without serifs.
         */
        fun like(name: String, serif: Boolean = false): Font {
            val n = name.lowercase()
            fun any(vararg parts: String) = parts.any { it in n }
            return when {
                any("courier", "mono", "consol", "typewriter", "cmtt") -> MONO
                any("calibri", "carlito", "lato") -> SOFT_SANS
                any("cambria", "caladea") -> BOOK
                any("sans", "helvetica", "arial", "frutiger", "univers", "avenir", "gotham", "gothic", "futura", "cmss", "verdana", "roboto", "grotesk") -> SANS
                any("times", "serif", "georgia", "garamond", "newroman", "palatino", "bookman", "bookantiqua", "minion", "nimbusrom", "cmr", "cmb", "cmti", "cmsl", "sfrm", "century", "tinos") -> SERIF
                else -> if (serif) SERIF else SANS
            }
        }

        /** By its name: "Arial-BoldMT", "Lato-Heavy", "HelveticaNeue-Bd", "NimbusRomNo9L-Medi", "CMBX12". */
        fun isBold(name: String): Boolean = name.lowercase().let { n -> listOf("bold", "black", "heavy").any { it in n } || short.containsMatchIn(n) }

        /** "Academy" isn't demi, and "Medium" is hardly bold. */
        private val short = Regex("(?<!aca)demi|[-_ ](smbd|bd|blk|hv|medi)(cn|ex|ital|it|obl|mt)*([^a-z]|$)|(^|\\+)(cm|sf|ec|la|t5)(ss)?bx")
    }
}

/** Text laid out in points, on the screen and in the PDF from the same lines. */
object Lettering {

    /** Free on every side of the text. */
    const val PAD = 2f

    fun paint(context: Context, words: Words) = paint(context, words.letters)

    fun paint(context: Context, words: Letters) = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).also {
        it.typeface = words.font.load(context, words.bold, words.italic)
        it.textSize = words.size
        it.color = words.color
        // PDF text has none of these, and its lines must be as long as those on the screen.
        it.fontFeatureSettings = "'kern' 0, 'liga' 0, 'clig' 0, 'calt' 0"
    }

    /** The text for Android's layout: parts that look different, and lines of a list that go on behind their dot. */
    private fun styled(context: Context, words: Words): CharSequence {
        if (words.spans.isEmpty() && DOT !in words.text) return words.text
        val out = SpannableString(words.text)
        for (s in words.spans) out.setSpan(LetterSpan(s.letters, s.letters.font.load(context, s.letters.bold, s.letters.italic)), s.from, s.to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        var at = 0
        for (line in words.text.split('\n')) {
            val end = minOf(at + line.length + 1, out.length)
            if (line.startsWith(DOT)) out.setSpan(LeadingMarginSpan.Standard(0, ceil(paint(context, words.looks(at, at + 1).single()).measureText(DOT)).toInt()), at, end, Spanned.SPAN_INCLUSIVE_EXCLUSIVE)
            at = end
        }
        return out
    }

    private class LetterSpan(private val letters: Letters, private val face: Typeface) : MetricAffectingSpan() {
        override fun updateMeasureState(paint: TextPaint) {
            paint.typeface = face
            paint.textSize = letters.size
        }

        override fun updateDrawState(paint: TextPaint) {
            updateMeasureState(paint)
            paint.color = letters.color
        }
    }

    /** How long the lines of [words] are if none is broken. */
    fun wide(context: Context, words: Words): Float = Layout.getDesiredWidth(styled(context, words), paint(context, words))

    /** The lines in a box [width] wide; null: as wide as the text, at most [most]. */
    fun layout(context: Context, words: Words, width: Float?, most: Float): StaticLayout {
        val paint = paint(context, words)
        val text = styled(context, words)
        // A line's end can be measured a little too long, and then it would break: one point more.
        val wide = width ?: minOf(Layout.getDesiredWidth(text, paint) + 1 + 2 * PAD, most)
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, ceil(wide - 2 * PAD).toInt().coerceAtLeast(1))
            .setAlignment(when (words.align) { Align.START -> Layout.Alignment.ALIGN_NORMAL; Align.CENTRE -> Layout.Alignment.ALIGN_CENTER; Align.END -> Layout.Alignment.ALIGN_OPPOSITE })
            .setIncludePad(false)
            .apply { if (Build.VERSION.SDK_INT >= 28) setUseLineSpacingFromFallbacks(true) }
            .build()
    }

    /** Stands in the box, faintly, until something is typed. */
    const val HINT = "Add text"

    /** The size of the box for [words]. */
    fun measure(context: Context, words: Words, width: Float?, most: Float): Size =
        layout(context, if (words.text.isEmpty()) words.copy(text = HINT, spans = emptyList()) else words, width, most).let { Size(it.width + 2 * PAD, it.height + 2 * PAD) }

    /**
     * [item] with [words] in it: the box gets the size they need, and the upper corner where they
     * begin stays where it was (its middle, if it is [new]), but it isn't pushed off the page.
     */
    fun fit(context: Context, item: Item, words: Words, page: Size, new: Boolean = false): Item {
        val size = measure(context, words, item.w.takeIf { words.fixed }, page.width)
        val grown = item.copy(w = size.width, h = size.height, look = words)
        if (new) return grown.movedIn(page)
        val way = if (words.text.firstOrNull { Character.isLetter(it) }?.toString()?.runsLeft() == true) -1 else 1
        val to = item.outside(Offset((size.width - item.w) / 2 * way, (size.height - item.h) / 2))
        return grown.copy(x = to.x, y = to.y).let { if (item.angle == 0f && item.bounds.right <= page.width) it.movedIn(page) else it }
            .moved(Offset.Zero, page)
    }

    /** Draws on [canvas], in points from the box's left upper corner. */
    fun draw(context: Context, canvas: Canvas, words: Words, w: Float, h: Float) {
        words.back?.let { canvas.drawRect(0f, 0f, w, h, Paint().also { p -> p.color = it }) }
        canvas.save()
        canvas.translate(PAD, PAD)
        layout(context, words, w, w).draw(canvas)
        canvas.restore()
    }
}
