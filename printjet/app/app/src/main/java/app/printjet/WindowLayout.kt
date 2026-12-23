package app.printjet

/**
 * A fold of the screen (Galaxy Z Fold and other foldables), in dp, in the coordinates of the area
 * being laid out. [vertical]: the fold runs top to bottom (book posture when half open);
 * otherwise side to side (tabletop). [separating]: Android says it splits the screen in two
 * (half open, or a physical gap); a flat fold doesn't.
 */
data class Fold(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val vertical: Boolean,
    val separating: Boolean
)

/** Material's window width classes. */
enum class WidthClass { COMPACT, MEDIUM, EXPANDED }

/** How the print screen arranges the sheet preview and the controls. */
enum class Panes {
    /** One column: the preview above the controls (phones, the Fold's cover screen). */
    SINGLE,

    /** The preview on the left, the controls on the right (unfolded, book posture, landscape). */
    SIDE_BY_SIDE,

    /** The preview on the top half, the controls on the bottom half (tabletop posture). */
    TOP_AND_BOTTOM
}

/**
 * The one layout decision PrintJet makes from the window: how wide it is (bottom bar or
 * navigation rail) and whether the print screen uses two panes, and where they meet. Made by
 * [decide] from the size of the area and the folds that cross it; pure, so it is unit-tested
 * with the Fold8's sizes.
 */
data class WindowLayout(
    val width: Float,
    val height: Float,
    val widthClass: WidthClass,
    val panes: Panes = Panes.SINGLE,
    /** Two panes: where the first (left, or top) pane ends, in dp from the left, or the top. */
    val firstEnd: Float = 0f,
    /** Two panes: where the second pane starts; past [firstEnd] by the hinge's own width. */
    val secondStart: Float = firstEnd,
    /** The panes meet at a separating fold (book or tabletop posture). */
    val atFold: Boolean = false
) {
    /** A navigation rail at the side instead of the bottom bar. */
    val rail: Boolean get() = widthClass != WidthClass.COMPACT

    companion object {
        /** Medium from 600 dp wide, expanded from 840 dp (Material's breakpoints). */
        const val MEDIUM_WIDTH = 600f
        const val EXPANDED_WIDTH = 840f

        /** A fold splits the print screen only when each side gets at least this much (dp). */
        const val MIN_SIDE_PANE = 280f
        const val MIN_TOP_PANE = 220f
        const val MIN_BOTTOM_PANE = 200f

        /** The controls pane beside the preview on a flat wide window: this share of the width, within these bounds (dp). */
        const val CONTROLS_SHARE = 0.42f
        const val CONTROLS_MIN = 340f
        const val CONTROLS_MAX = 440f

        /** What a phone (and every place without a window to measure) gets. */
        val PHONE = WindowLayout(411f, 891f, WidthClass.COMPACT)

        fun widthClass(width: Float): WidthClass = when {
            width >= EXPANDED_WIDTH -> WidthClass.EXPANDED
            width >= MEDIUM_WIDTH -> WidthClass.MEDIUM
            else -> WidthClass.COMPACT
        }

        /**
         * The layout for an area [width] × [height] dp crossed by [folds] (in the area's own
         * coordinates). A half-open fold that leaves room on both sides splits the print screen
         * exactly there: side by side at a vertical fold (book), top and bottom at a horizontal
         * one (tabletop). Otherwise two panes side by side when the window is expanded, or medium
         * and wider than tall; one column on anything narrower or portrait.
         */
        fun decide(width: Float, height: Float, folds: List<Fold> = emptyList()): WindowLayout {
            val cls = widthClass(width)
            val fold = folds.firstOrNull { it.separating && crosses(it, width, height) }
            if (fold != null) {
                if (fold.vertical) {
                    val start = fold.left.coerceIn(0f, width)
                    val end = fold.right.coerceIn(start, width)
                    if (start >= MIN_SIDE_PANE && width - end >= MIN_SIDE_PANE) {
                        return WindowLayout(width, height, cls, Panes.SIDE_BY_SIDE, start, end, atFold = true)
                    }
                } else {
                    val start = fold.top.coerceIn(0f, height)
                    val end = fold.bottom.coerceIn(start, height)
                    if (start >= MIN_TOP_PANE && height - end >= MIN_BOTTOM_PANE) {
                        return WindowLayout(width, height, cls, Panes.TOP_AND_BOTTOM, start, end, atFold = true)
                    }
                }
            }
            if (cls == WidthClass.EXPANDED || (cls == WidthClass.MEDIUM && width > height)) {
                val controls = (width * CONTROLS_SHARE).coerceIn(CONTROLS_MIN, CONTROLS_MAX)
                val split = width - controls
                return WindowLayout(width, height, cls, Panes.SIDE_BY_SIDE, split, split)
            }
            return WindowLayout(width, height, cls)
        }

        /** Whether [fold] runs across the inside of the area, rather than along or outside its edge. */
        private fun crosses(fold: Fold, width: Float, height: Float): Boolean =
            if (fold.vertical) fold.left > 0f && fold.right < width && fold.top < height && fold.bottom > 0f
            else fold.top > 0f && fold.bottom < height && fold.left < width && fold.right > 0f
    }
}
