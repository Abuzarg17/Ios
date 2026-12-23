package app.printjet.markup

import androidx.compose.ui.geometry.Size
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.util.Matrix

// Objects are placed on a page as it is shown, from its left upper corner. A PDF stores pages
// from the left lower corner, often turned, and cut out of a larger sheet.

private val PDPage.turn: Int get() = rotation.mod(360)

/** The size of a page as shown, in points. */
internal fun PDPage.shownSize(): Size = cropBox.let { if (turn % 180 == 0) Size(it.width, it.height) else Size(it.height, it.width) }

/** From the page as shown to the page's own coordinates. */
internal fun PDPage.fromShown(): Matrix {
    val b = cropBox
    return when (turn) {
        90 -> Matrix(0f, 1f, 1f, 0f, b.lowerLeftX, b.lowerLeftY)
        180 -> Matrix(-1f, 0f, 0f, 1f, b.upperRightX, b.lowerLeftY)
        270 -> Matrix(0f, -1f, -1f, 0f, b.upperRightX, b.upperRightY)
        else -> Matrix(1f, 0f, 0f, -1f, b.lowerLeftX, b.upperRightY)
    }
}

/** The other way. */
internal fun PDPage.toShown(): Matrix {
    val b = cropBox
    return when (turn) {
        90 -> Matrix(0f, 1f, 1f, 0f, -b.lowerLeftY, -b.lowerLeftX)
        180 -> Matrix(-1f, 0f, 0f, 1f, b.upperRightX, -b.lowerLeftY)
        270 -> Matrix(0f, -1f, -1f, 0f, b.upperRightY, b.upperRightX)
        else -> Matrix(1f, 0f, 0f, -1f, -b.lowerLeftX, b.upperRightY)
    }
}
