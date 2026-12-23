package app.printjet.camera

import app.printjet.ui.Shortcut
import app.printjet.ui.Tool

/** What must be right about the paper before the camera takes the photo by itself. */
enum class Outline {
    /** Edges aren't looked for. */
    NONE,
    /** Paper that fills most of the picture. */
    PAGE,
    /** What lies in the frame on the screen. */
    CARD, PASSPORT
}

/**
 * What the camera is used for. Those with a [tool] are the strip under the picture, in this order;
 * the last two are for tools that only want paper, or a photo as it is.
 */
enum class CameraMode(
    val label: String,
    val tool: Tool? = null,
    val shortcut: Shortcut? = null,
    val outline: Outline = Outline.NONE,
    /** What to do, when the camera doesn't look for edges. */
    val hint: String = "",
    /** Zoom and the grid. */
    val zooms: Boolean = false,
    val quality: Boolean = false,
    val gallery: Boolean = false,
    /** Home's tile for the tool opens the camera at once. Receipts and Sign have more to show first. */
    val first: Boolean = true
) {
    QR("QR code", Tool.QR),
    DOCUMENTS("Documents", Tool.DOC_SCAN, outline = Outline.PAGE, hint = "Show the whole page.", zooms = true, quality = true, gallery = true),
    ID_CARD("ID card", Tool.ID_CARD, outline = Outline.CARD, hint = "Lay the card in the frame.", zooms = true),
    PASSPORT("Passport", Tool.ID_CARD, Shortcut.PASSPORT, Outline.PASSPORT, "Lay the open passport in the frame, its fold on the line.", zooms = true, quality = true),
    SIGNATURE("Signature", Tool.SIGN, outline = Outline.PAGE, hint = "Show the paper with the signature.", zooms = true, quality = true, gallery = true, first = false),
    RECEIPT("Receipt", Tool.RECEIPT, outline = Outline.PAGE, hint = "Show the whole receipt.", zooms = true, quality = true, first = false),
    AREA("Area", Tool.MEASURE, hint = "Show all of it, with a sheet or a card of known size beside it."),
    COUNT("Count", Tool.COUNT, hint = "Show all the things to count."),
    MATH("Math", Tool.MATH, hint = "Put the frame around one exercise."),

    PAPER("Paper", outline = Outline.PAGE, hint = "Show the whole page.", zooms = true, quality = true),
    PHOTO("Photo", zooms = true);

    /** Auto and Manual, and the edges in the live picture. */
    val looks: Boolean get() = outline != Outline.NONE

    /** Its photos are cut to the paper before the tool gets them; the others' tools do that themselves, or don't want it. */
    val straightens: Boolean get() = this == PAPER || this == RECEIPT

    companion object {
        /** The strip: the modes whose tools this build has. */
        val strip: List<CameraMode> get() = entries.filter { it.tool != null && it.tool in Tool.all }

        fun of(tool: Tool, shortcut: Shortcut?): CameraMode? = entries.firstOrNull { it.tool == tool && it.shortcut == shortcut }
    }
}
