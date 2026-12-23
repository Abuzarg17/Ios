package app.printjet.measure

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

/** What lengths and areas are given in; [perMetre] and [perSquareMetre] of them make a metre and a square metre. */
enum class LengthUnit(val sign: String, val title: String, val perMetre: Double, val perSquareMetre: Double) {
    MM("mm", "Millimetres", 1000.0, 1_000_000.0),
    CM("cm", "Centimetres", 100.0, 10_000.0),
    M("m", "Metres", 1.0, 1.0),
    FT("ft", "Feet", 3.2808, 10.764),
    YD("yd", "Yards", 1.0936133, 1.196);

    /** "1.23 m": what follows the last decimal is cut off, not rounded. */
    fun length(metres: Double, decimals: Int = 2) = "${cut(metres * perMetre, decimals)} $sign"

    /** "1.20 m"; the raised 2 is for whoever draws it. */
    fun area(squareMetres: Double) = "${cut(squareMetres * perSquareMetre, 2)} $sign"

    companion object {
        /** For someone who hasn't chosen yet. */
        fun first(locale: Locale): LengthUnit = if (locale.language == "en" && locale.country in setOf("US", "GB")) FT else CM

        /** A computer's 28.999999999999996 is 29. */
        private fun cut(value: Double, decimals: Int): String =
            String.format(Locale.getDefault(), "%.${decimals}f", BigDecimal(value + 1e-7).setScale(decimals, RoundingMode.DOWN))
    }
}
