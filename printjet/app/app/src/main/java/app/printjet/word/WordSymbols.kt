package app.printjet.word

/**
 * Symbol-font characters to Unicode. Word stores w:sym and Symbol/Wingdings text as the font's
 * own codes (often in the private-use range U+F0xx); Android has neither font, so they are
 * printed as the Unicode characters they show.
 */
internal object WordSymbols {

    /** Adobe Symbol encoding, 0x20-0xFE. */
    private val symbol: Map<Int, Char> = run {
        val m = HashMap<Int, Char>()
        val greekUpper = "ΑΒΧΔΕΦΓΗΙϑΚΛΜΝΟΠΘΡΣΤΥςΩΞΨΖ" // A..Z positions 0x41..0x5A
        for (i in greekUpper.indices) m[0x41 + i] = greekUpper[i]
        val greekLower = "αβχδεφγηιϕκλμνοπθρστυϖωξψζ" // a..z positions 0x61..0x7A
        for (i in greekLower.indices) m[0x61 + i] = greekLower[i]
        val misc = mapOf(
            0x20 to ' ', 0x21 to '!', 0x22 to '∀', 0x23 to '#', 0x24 to '∃', 0x25 to '%', 0x26 to '&', 0x27 to '∋',
            0x28 to '(', 0x29 to ')', 0x2A to '∗', 0x2B to '+', 0x2C to ',', 0x2D to '−', 0x2E to '.', 0x2F to '/',
            0x3A to ':', 0x3B to ';', 0x3C to '<', 0x3D to '=', 0x3E to '>', 0x3F to '?', 0x40 to '≅',
            0x5B to '[', 0x5C to '∴', 0x5D to ']', 0x5E to '⊥', 0x5F to '_', 0x60 to '‾',
            0x7B to '{', 0x7C to '|', 0x7D to '}', 0x7E to '∼',
            0xA0 to '€', 0xA1 to 'ϒ', 0xA2 to '′', 0xA3 to '≤', 0xA4 to '⁄', 0xA5 to '∞', 0xA6 to 'ƒ', 0xA7 to '♣',
            0xA8 to '♦', 0xA9 to '♥', 0xAA to '♠', 0xAB to '↔', 0xAC to '←', 0xAD to '↑', 0xAE to '→', 0xAF to '↓',
            0xB0 to '°', 0xB1 to '±', 0xB2 to '″', 0xB3 to '≥', 0xB4 to '×', 0xB5 to '∝', 0xB6 to '∂', 0xB7 to '•',
            0xB8 to '÷', 0xB9 to '≠', 0xBA to '≡', 0xBB to '≈', 0xBC to '…', 0xBD to '⏐', 0xBE to '⎯', 0xBF to '↵',
            0xC0 to 'ℵ', 0xC1 to 'ℑ', 0xC2 to 'ℜ', 0xC3 to '℘', 0xC4 to '⊗', 0xC5 to '⊕', 0xC6 to '∅', 0xC7 to '∩',
            0xC8 to '∪', 0xC9 to '⊃', 0xCA to '⊇', 0xCB to '⊄', 0xCC to '⊂', 0xCD to '⊆', 0xCE to '∈', 0xCF to '∉',
            0xD0 to '∠', 0xD1 to '∇', 0xD2 to '®', 0xD3 to '©', 0xD4 to '™', 0xD5 to '∏', 0xD6 to '√', 0xD7 to '⋅',
            0xD8 to '¬', 0xD9 to '∧', 0xDA to '∨', 0xDB to '⇔', 0xDC to '⇐', 0xDD to '⇑', 0xDE to '⇒', 0xDF to '⇓',
            0xE0 to '◊', 0xE1 to '〈', 0xE2 to '®', 0xE3 to '©', 0xE4 to '™', 0xE5 to '∑', 0xE6 to '⎛', 0xE7 to '⎜',
            0xE8 to '⎝', 0xE9 to '⎡', 0xEA to '⎢', 0xEB to '⎣', 0xEC to '⎧', 0xED to '⎨', 0xEE to '⎩', 0xEF to '⎪',
            0xF1 to '〉', 0xF2 to '∫', 0xF3 to '⌠', 0xF4 to '⎮', 0xF5 to '⌡', 0xF6 to '⎞', 0xF7 to '⎟', 0xF8 to '⎠',
            0xF9 to '⎤', 0xFA to '⎥', 0xFB to '⎦', 0xFC to '⎫', 0xFD to '⎬', 0xFE to '⎭'
        )
        m.putAll(misc)
        for (d in 0x30..0x39) m[d] = ('0' + (d - 0x30))
        m
    }

    /** The Wingdings characters Word's bullets, check boxes and arrows use. */
    private val wingdings: Map<Int, Char> = mapOf(
        0x21 to '✏', 0x22 to '✂', 0x23 to '✁', 0x28 to '☎', 0x2A to '✉', 0x36 to '⌛', 0x37 to '⌨',
        0x3E to '✇', 0x3F to '✍', 0x41 to '✌', 0x45 to '☜', 0x46 to '☞',
        0x47 to '☝', 0x48 to '☟', 0x4A to '☺', 0x4C to '☹', 0x4E to '☠', 0x4F to '⚐',
        0x51 to '✈', 0x52 to '☼', 0x54 to '❄', 0x56 to '✞', 0x58 to '✠', 0x59 to '✡', 0x5A to '☪',
        0x5B to '☯', 0x5E to '♈', 0x6C to '●', 0x6D to '❍', 0x6E to '■', 0x6F to '□', 0x70 to '◻',
        0x71 to '❑', 0x72 to '❒', 0x73 to '⬧', 0x74 to '⧫', 0x75 to '◆', 0x76 to '❖', 0x77 to '⬥',
        0x78 to '⌧', 0x79 to '⍓', 0x7A to '⌘', 0x7B to '❀', 0x7C to '✿', 0x7D to '❝', 0x7E to '❞',
        0x9E to '·', 0x9F to '•', 0xA0 to '▪', 0xA1 to '○', 0xA2 to '⭕', 0xA4 to '◉', 0xA5 to '◎',
        0xA7 to '▪', 0xA8 to '◻', 0xAA to '✦', 0xAB to '★', 0xAC to '✶', 0xAD to '✴', 0xAE to '✹',
        0xB1 to '⌖', 0xD5 to '⌫', 0xD6 to '⌦', 0xD8 to '➢', 0xDF to '←', 0xE0 to '→', 0xE1 to '↑',
        0xE2 to '↓', 0xE8 to '➔', 0xEF to '⇦', 0xF0 to '⇨', 0xF1 to '⇧', 0xF2 to '⇩', 0xFB to '✗',
        0xFC to '✓', 0xFD to '☒', 0xFE to '☑'
    )

    /** Characters in [text] shown in symbol font [font], as Unicode; other fonts unchanged. */
    fun map(font: String?, text: String): String {
        val f = font?.lowercase()?.trim() ?: return text
        val table = when {
            f == "symbol" -> symbol
            f.startsWith("wingdings") -> wingdings
            else -> return text
        }
        val b = StringBuilder(text.length)
        for (ch in text) {
            val code = ch.code.let { if (it in 0xF020..0xF0FF) it - 0xF000 else it }
            b.append(table[code] ?: if (ch.code in 0xF000..0xF0FF) '•' else ch)
        }
        return b.toString()
    }

    /** Whether text in [font] needs [map] (a symbol font). */
    fun isSymbolFont(font: String?): Boolean {
        val f = font?.lowercase()?.trim() ?: return false
        return f == "symbol" || f.startsWith("wingdings") || f == "webdings"
    }

    /** A bullet character from a list level, readable whatever the font. */
    fun bullet(font: String?, text: String): String {
        if (isSymbolFont(font)) return map(font, text)
        // Private-use characters without a symbol font name: Word's usual bullet.
        return text.map { if (it.code in 0xE000..0xF8FF) '•' else it }.joinToString("")
    }
}
