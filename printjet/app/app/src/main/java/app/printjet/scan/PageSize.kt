package app.printjet.scan

import android.content.Context
import app.printjet.Paper
import java.util.Locale

/** The size of a scanned page in the document, in points, upright; a page wider than high lies on its side. */
enum class PageSize(val label: String, val detail: String, val widthPt: Int, val heightPt: Int) {
    /** The picture's own shape. */
    ORIGINAL("Original size", "The shape of the picture", 0, 0),
    A4("A4", "210 × 297 mm", 595, 842),
    A5("A5", "148 × 210 mm", 420, 595),
    CARD("Business card", "57 × 95 mm", 162, 270),
    LETTER("Letter", "8.5 × 11 in", 612, 792),
    LEGAL("Legal", "8.5 × 14 in", 612, 1008);

    /** Dots along the longer side for print, at 300 an inch; 0 for [ORIGINAL]. */
    val dots: Int get() = heightPt * 300 / 72

    companion object {
        /** The one chosen last, at first the paper of the phone's country. ("paper": also from before there were more than two.) */
        fun last(context: Context): PageSize = context.getSharedPreferences("printjet-docscan", 0).getString("paper", null)?.let { s -> entries.firstOrNull { it.name == s } }
            ?: if (Paper.defaultFor(Locale.getDefault().country) == Paper.LETTER) LETTER else A4

        fun remember(context: Context, size: PageSize) = context.getSharedPreferences("printjet-docscan", 0).edit().putString("paper", size.name).apply()
    }
}
