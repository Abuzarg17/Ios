package app.printjet.idcard

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import app.printjet.scan.PageText
import app.printjet.scan.ScanPage

/**
 * Tells an identity card or a passport from other paper, on the phone, by the lines for machines
 * at its foot (ICAO 9303), or a card by its shape and how little is written on it.
 */
object IdPapers {

    /** The first and the second line of a passport, and of a card with three short lines or two long ones. */
    private val PASSPORT = Regex("P[A-Z<][A-Z<]{3}[A-Z<]+<<.*")
    private val PASSPORT_2 = Regex("[A-Z0-9<]{9}[0-9O][A-Z<]{3}[0-9O]{7}[MFX<][0-9O]{7}.*")
    private val CARD = Regex("[ACI][A-Z0-9<][A-Z<]{3}[A-Z0-9<]*<[A-Z0-9<]*")
    private val CARD_2 = Regex("[0-9O]{7}[MFX<][0-9O]{7}[A-Z<]{3}.*")

    /** Width to height: a card (ISO 7810), and an open passport lying. */
    private const val CARD_SHAPE = 1.586f
    private const val PASSPORT_SHAPE = 1.408f

    /** What a scan of a card may be off by if only its shape speaks for it (Legal paper is 3.8 % off), and with its lines. */
    private const val OFF = 0.035f
    private const val OFF_LINES = 0.1f
    private const val OFF_PASSPORT = 0.15f

    /** The most lines on a card, and how much of the width the lines for machines fill: on the copy of a card in a letter it is less. */
    private val LINES = 2..20
    private const val FILLS = 0.7f

    /** What a cut-out page with this [text] is, all of it; null if it is something else, or it isn't clear. */
    fun typeOf(text: PageText): IdType? {
        val ratio = maxOf(text.width, text.height) / minOf(text.width, text.height).coerceAtLeast(1).toFloat()
        val lines = typeIn(PageText(text.width, text.height, text.lines.filter { it.right - it.left >= text.width * FILLS }))
        return when {
            // Upright only: a passport's page with the photo alone lies on its side, and isn't as large as two.
            lines == IdType.PASSPORT -> lines.takeIf { text.height > text.width && isNear(ratio, PASSPORT_SHAPE, OFF_PASSPORT) }
            lines == IdType.CARD && isNear(ratio, CARD_SHAPE, OFF_LINES) -> lines
            isNear(ratio, CARD_SHAPE, OFF) && text.lines.count { it.text.isNotBlank() } in LINES -> IdType.CARD
            else -> null
        }
    }

    /** What is to be seen in a picture that may show more than the card, by its lines for machines alone. */
    fun typeIn(text: PageText): IdType? {
        val lines = text.lines.map { l -> l.text.uppercase().replace("«", "<<").filterNot { it.isWhitespace() } }
        return when {
            lines.any { it.length >= 30 && PASSPORT.matches(it) || it.length >= 40 && PASSPORT_2.matches(it) } -> IdType.PASSPORT
            lines.any { it.length in 26..38 && (CARD.matches(it) || CARD_2.matches(it)) } -> IdType.CARD
            else -> null
        }
    }

    internal fun isNear(ratio: Float, wanted: Float, off: Float) = ratio in wanted / (1 + off)..wanted * (1 + off)
}

/** What the pages of a scan were found to be, and which of them the user wants to leave as they are. */
class SeenPapers {
    private val types = mutableStateMapOf<String, IdType?>()
    private val left = mutableStateListOf<String>()

    /** Cut out in another way a page may show something else. */
    private fun key(page: ScanPage) = "${page.id} ${page.corners?.all}"

    fun isNew(page: ScanPage) = key(page) !in types
    fun found(page: ScanPage, type: IdType?) { types[key(page)] = type }
    fun leave(pages: List<ScanPage>) { left += pages.map { it.id } }

    /** The type to offer for [page]. */
    fun offered(page: ScanPage): IdType? = types[key(page)].takeIf { page.id !in left }

    /** What a scan of these [pages] is, if all of them are the same. */
    fun typeOf(pages: List<ScanPage>): IdType? = pages.map(::offered).distinct().singleOrNull()

    /** [page] looks like a card or a passport, also if the user wants it left as it is. */
    fun isIdentity(page: ScanPage): Boolean = types[key(page)] != null
}
