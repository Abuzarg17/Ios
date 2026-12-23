package app.printjet

/**
 * Refillable ink-tank printers mostly can't measure their ink: they report every tank full
 * (100%) whatever is in it, so that 100% is not a level. Only the well-known families are
 * recognised, by the names they give over Bonjour and IPP. The same list as the iPhone app's
 * InkSupply.inkTankPatterns.
 */
object InkTanks {

    const val NOTE = "Ink-tank printers like this one usually can't measure their ink, so no percentage is shown. " +
        "Check the ink windows on the printer."

    private val PATTERNS = listOf(
        // HP Smart Tank, HP Ink Tank, HP DeskJet GT.
        "\\bsmart ?tank\\b", "\\bhp ink ?tank\\b", "\\bdeskjet gt\\b",
        // Epson EcoTank: the name, or ET-2850, ET-M1170, ST-C2100, L3250, M2140.
        "\\beco ?tank\\b", "\\bepson\\b.*\\b(et|st)-[cm]?\\d{3,5}\\b", "\\bepson [lm]\\d{3,5}\\b",
        // Canon MegaTank: the name, or G3010, PIXMA G3270, GM2050, MAXIFY GX6050.
        "\\bmega ?tank\\b", "\\bcanon (pixma |maxify )?g[mx]?\\d{3,4}\\b",
        // Brother InkBenefit Tank: the name, or DCP-T720DW, MFC-T930DW, HL-T4000DW.
        "\\bink ?benefit\\b", "\\b(dcp|mfc|hl)-t\\d{3,4}"
    ).map { Regex(it) }

    /** Whether any of [names] (the printer's name and model) is a known ink-tank family. */
    fun isTankPrinter(names: List<String?>): Boolean =
        // Queue names write spaces as underscores: "HP_Smart_Tank_580".
        names.filterNotNull().map { it.lowercase().replace('_', ' ') }.any { n -> PATTERNS.any { it.containsMatchIn(n) } }

    /**
     * [markers] with a tank printer's "every tank is full" turned into "unknown". Levels that
     * differ from full are kept, all of them: that printer does measure or estimate its ink.
     */
    fun withoutFalseFull(markers: List<Marker>, names: List<String?>): List<Marker> {
        val inks = markers.filter { it.isColorant }
        if (inks.any { it.isToner || (it.level != null && it.level < 100) } || !isTankPrinter(names)) return markers
        return markers.map { if (it.isColorant && it.level != null) it.copy(level = null) else it }
    }

    /** The line under a tank printer's levels when it gave none that can be shown as a percentage. */
    fun note(markers: List<Marker>, names: List<String?>): String? {
        val inks = markers.filter { it.isColorant }
        return NOTE.takeIf { inks.isNotEmpty() && inks.none { it.isToner || it.level != null } && isTankPrinter(names) }
    }
}
