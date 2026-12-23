package app.printjet.office

/** How a paragraph is set; null: as the styles above it say. Distances are in master units (1/576 inch). */
internal data class PptParagraph(
    val bullet: Boolean? = null, val mark: Char? = null, val markFont: Int? = null, val markSize: Int? = null, val markColor: Int? = null,
    val align: Int? = null, val line: Int? = null, val before: Int? = null, val after: Int? = null,
    val left: Int? = null, val indent: Int? = null, val rtl: Boolean? = null,
    /** Which of the mark's font, colour and size count; else they are the text's. */
    val ownFont: Boolean? = null, val ownColor: Boolean? = null, val ownSize: Boolean? = null
) {
    /** These, and those of [under] where nothing is said. */
    fun over(under: PptParagraph) = PptParagraph(
        bullet ?: under.bullet, mark ?: under.mark, markFont ?: under.markFont, markSize ?: under.markSize, markColor ?: under.markColor,
        align ?: under.align, line ?: under.line, before ?: under.before, after ?: under.after, left ?: under.left, indent ?: under.indent,
        rtl ?: under.rtl, ownFont ?: under.ownFont, ownColor ?: under.ownColor, ownSize ?: under.ownSize
    )
}

/** How letters look; null: as the styles above say. */
internal data class PptLetters(
    val bold: Boolean? = null, val italic: Boolean? = null, val underline: Boolean? = null, val shadow: Boolean? = null,
    val font: Int? = null, val size: Int? = null, val color: Int? = null, val raised: Int? = null,
    /** Which of the automatic numberings these letters' paragraph has. */
    val numbering: Int = 0
) {
    fun over(under: PptLetters) = PptLetters(
        bold ?: under.bold, italic ?: under.italic, underline ?: under.underline, shadow ?: under.shadow,
        font ?: under.font, size ?: under.size, color ?: under.color, raised ?: under.raised, numbering
    )
}

/** An automatic number: how it is written (PowerPoint's number for it) and what the first one is. */
internal class PptNumbering(val scheme: Int, val from: Int)

/** The paragraphs and letters of each of the levels of one kind of text. */
internal class PptLevels(val paragraphs: List<PptParagraph>, val letters: List<PptLetters>) {
    fun paragraph(level: Int) = paragraphs.getOrElse(level) { PptParagraph() }
    fun letters(level: Int) = letters.getOrElse(level) { PptLetters() }

    /** These over those of [under], level by level. */
    fun over(under: PptLevels) = PptLevels(
        List(LEVELS) { paragraph(it).over(under.paragraph(it)) }, List(LEVELS) { letters(it).over(under.letters(it)) }
    )

    companion object {
        const val LEVELS = 5
        val NONE = PptLevels(emptyList(), emptyList())
    }
}

/** The records that say how text looks. */
internal object PptStyles {

    /** TextPFException: a mask, and then only what the mask names. */
    fun paragraph(c: Cursor): PptParagraph {
        val mask = c.i32()
        fun has(bit: Int) = mask ushr bit and 1 != 0
        val flags = if (mask and 0xF != 0) c.u16() else 0
        fun flag(bit: Int): Boolean? = if (has(bit)) flags ushr bit and 1 != 0 else null
        val mark = if (has(7)) c.u16().toChar() else null
        val markFont = if (has(4)) c.u16() else null
        val markSize = if (has(6)) c.s16() else null
        val markColor = if (has(5)) c.i32() else null
        val align = if (has(11)) c.u16() else null
        val line = if (has(12)) c.s16() else null
        val before = if (has(13)) c.s16() else null
        val after = if (has(14)) c.s16() else null
        val left = if (has(8)) c.s16() else null
        val indent = if (has(10)) c.s16() else null
        if (has(15)) c.skip(2)
        if (has(20)) c.skip(4 * c.u16())
        if (has(16)) c.skip(2)
        if (mask and 0xE0000 != 0) c.skip(2)
        val rtl = if (has(21)) c.u16() == 1 else null
        return PptParagraph(flag(0), mark, markFont, markSize, markColor, align, line, before, after, left, indent, rtl, flag(1), flag(2), flag(3))
    }

    /** TextCFException. */
    fun letters(c: Cursor): PptLetters {
        val mask = c.i32()
        fun has(bit: Int) = mask ushr bit and 1 != 0
        val style = if (mask and 0x3EB7 != 0) c.u16() else 0
        fun flag(bit: Int): Boolean? = if (has(bit)) style ushr bit and 1 != 0 else null
        val font = if (has(16)) c.u16() else null
        if (has(21)) c.skip(2)
        // The font for letters of the European kind, when it has one of its own.
        val ansi = if (has(22)) c.u16() else null
        if (has(23)) c.skip(2)
        val size = if (has(17)) c.u16() else null
        val color = if (has(18)) c.i32() else null
        val raised = if (has(19)) c.s16() else null
        return PptLetters(flag(0), flag(1), flag(2), flag(4), font ?: ansi, size, color, raised, style ushr 10 and 15)
    }

    /** TextMasterStyleAtom of the kind of text in its instance: what each level changes about the one before it. */
    fun master(record: Record): PptLevels {
        val c = Cursor(record)
        val count = c.u16().coerceAtMost(PptLevels.LEVELS)
        val paragraphs = ArrayList<PptParagraph>()
        val letters = ArrayList<PptLetters>()
        repeat(count) {
            if (record.instance >= 5) c.skip(2)
            val p = paragraph(c)
            val l = letters(c)
            paragraphs += paragraphs.lastOrNull()?.let(p::over) ?: p
            letters += letters.lastOrNull()?.let(l::over) ?: l
        }
        while (paragraphs.isNotEmpty() && paragraphs.size < PptLevels.LEVELS) {
            paragraphs += paragraphs.last()
            letters += letters.last()
        }
        return PptLevels(paragraphs, letters)
    }

    /** A ruler: the places of each level's text and first line, which count before those of the styles. */
    fun ruler(record: Record): List<PptParagraph> {
        val c = Cursor(record)
        val mask = c.i32()
        fun has(bit: Int) = mask ushr bit and 1 != 0
        if (has(1)) c.skip(2)
        if (has(0)) c.skip(2)
        if (has(2)) c.skip(4 * c.u16())
        return List(PptLevels.LEVELS) { level ->
            val left = if (has(3 + level)) c.s16() else null
            val indent = if (has(8 + level)) c.s16() else null
            PptParagraph(left = left, indent = indent)
        }
    }

    /** StyleTextProp9Atom: the automatic numbers of the paragraphs, in PowerPoint 2000's part of the file. */
    fun numberings(record: Record): List<PptNumbering?> {
        val c = Cursor(record)
        val out = ArrayList<PptNumbering?>()
        while (!c.isOver && out.size < 1000) {
            val mask = c.i32()
            fun has(bit: Int) = mask ushr bit and 1 != 0
            if (has(23)) c.skip(2)
            val numbered = if (has(25)) c.u16() != 0 else null
            var numbering = if (has(24)) PptNumbering(c.u16(), c.s16()) else null
            if (numbered == true && numbering == null) numbering = PptNumbering(3, 1)
            if (numbered == false) numbering = null
            // What it says about the letters, and about their language.
            if (c.i32() ushr 20 and 1 != 0) c.skip(4)
            val language = c.i32()
            for (bit in listOf(0, 1, 2, 6)) if (language ushr bit and 1 != 0) c.skip(2)
            if (language ushr 5 and 1 != 0) c.skip(4)
            if (language ushr 9 and 1 != 0) c.skip(4 * c.i32().coerceIn(0, record.length))
            out += numbering
        }
        return out
    }

    /** The name PowerPoint's newer files give a way of numbering. */
    fun schemeName(scheme: Int): String = SCHEMES.getOrElse(scheme) { "arabicPeriod" }

    private val SCHEMES = listOf(
        "alphaLcPeriod", "alphaUcPeriod", "arabicParenR", "arabicPeriod", "romanLcParenBoth", "romanLcParenR", "romanLcPeriod", "romanUcPeriod",
        "alphaLcParenBoth", "alphaLcParenR", "alphaUcParenBoth", "alphaUcParenR", "arabicParenBoth", "arabicPlain", "romanUcParenBoth", "romanUcParenR"
    )
}
