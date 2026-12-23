package app.printjet.idcard

import app.printjet.files.AutoFolder

/**
 * What is scanned, with its real size in inches as it lies there: a card on its long side, a
 * passport open and upright. New ones are kept in [folder].
 */
enum class IdType(val label: String, val width: Float, val height: Float, /** Of its rounded corners. */ val radius: Float, val folder: AutoFolder) {
    CARD("ID card", 3.34f, 2.08f, 0.09f, AutoFolder.ID_CARDS),
    PASSPORT("Passport", 4.9f, 6.9f, 0.079f, AutoFolder.PASSPORTS)
}

/** The page it goes on, in inches; [ORIGINAL] is the card itself, without a white page around it. */
enum class IdPaper(val label: String, val width: Float, val height: Float) {
    ORIGINAL("Original", 0f, 0f),
    A4("A4", 8.27f, 11.69f),
    LETTER("Letter", 8.5f, 11f),
    LEGAL("Legal", 8.5f, 14.02f)
}

/** A place on a page, in inches from its left upper corner. */
data class Place(val left: Float, val top: Float, val width: Float, val height: Float)

/** A page and where each side of the card is on it. */
data class IdLayout(val width: Float, val height: Float, val places: List<Place>)

/** The dots for each inch of what is put on a page. */
const val ID_DPI = 300

/** Between two sides, as a part of the page's height. */
private const val GAP = 0.08f

/**
 * Where the sides go: at real size, or smaller if they wouldn't fit, never larger. One is in the
 * middle of the page; of two, the first is above the middle and the second below it. [wide] tells
 * for each side whether its photo is wider than high: it lies on the page as it was photographed.
 *
 * [IdPaper.ORIGINAL] is the cut-out picture itself, as long as the card: its other edge follows
 * from the picture's [shape], width to height, so that nothing is stretched. Without one it is the card's.
 */
fun idLayout(type: IdType, paper: IdPaper, wide: List<Boolean>, shape: Float? = null): IdLayout {
    val long = maxOf(type.width, type.height)
    val short = minOf(type.width, type.height)
    fun size(wide: Boolean) = if (wide) long to short else short to long
    if (paper == IdPaper.ORIGINAL) {
        val (w, h) = if (shape == null) size(wide.single()) else if (shape > 1) long to long / shape else long * shape to long
        return IdLayout(w, h, listOf(Place(0f, 0f, w, h)))
    }
    val gap = if (wide.size > 1) paper.height * GAP else 0f
    val room = (paper.height - gap) / wide.size
    return IdLayout(paper.width, paper.height, wide.mapIndexed { i, side ->
        val (w, h) = size(side)
        val scale = minOf(1f, paper.width / w, room / h)
        val top = when {
            wide.size == 1 -> (paper.height - h * scale) / 2
            i == 0 -> (paper.height - gap) / 2 - h * scale
            else -> (paper.height + gap) / 2
        }
        Place((paper.width - w * scale) / 2, top, w * scale, h * scale)
    })
}
