package app.printjet

/**
 * One ink or toner supply, from the IPP marker attributes of Get-Printer-Attributes
 * (marker-names, marker-levels, marker-colors, marker-types, marker-low-levels; PWG 5100.13
 * and CUPS). The lists line up by index: marker 0 is names[0], levels[0], colors[0] and so on.
 */
data class Marker(
    /** The printer's own name, e.g. "black ink", "Cyan Cartridge HP 962", "black cartridge". */
    val name: String,
    /** 0-100, or null when the printer doesn't know (IPP sends -1, -2 or -3). */
    val level: Int?,
    /** "#RRGGBB" values: one for most supplies, three for a tri-colour cartridge, none if unknown. */
    val colors: List<String>,
    /** "ink-cartridge", "toner-cartridge", "waste-toner", "opc"…, or null. */
    val type: String?,
    /** The printer's own "low" mark, when it sends marker-low-levels. */
    val lowMark: Int? = null,
    /** True when the level is -3: the printer can't measure it, but some is left. */
    val someLeft: Boolean = false
) {
    /** Ink or toner that runs out, as opposed to a waste bin, drum or fuser. */
    val isColorant: Boolean
        get() {
            val t = type?.lowercase().orEmpty()
            if (t.startsWith("waste") || name.contains("waste", ignoreCase = true) ||
                name.contains("maintenance", ignoreCase = true)
            ) return false
            return t.isEmpty() || t.contains("ink") || t.contains("toner") || t.contains("ribbon") || t.contains("solid-wax")
        }

    val isToner: Boolean
        get() = type?.contains("toner", ignoreCase = true) == true || name.contains("toner", ignoreCase = true)

    val isEmpty: Boolean get() = isColorant && level != null && level <= 0

    /** At or under the printer's low mark (10% when it doesn't send one). */
    val isLow: Boolean
        get() = isColorant && level != null && level <= (lowMark?.takeIf { it in 1..50 } ?: DEFAULT_LOW_MARK)

    /** "Black", "Cyan", "Tri-colour", "Photo black": the colour in plain words, or the printer's name. */
    val shortLabel: String
        get() {
            val n = name.lowercase()
            return when {
                n.contains("photo") && n.contains("black") -> "Photo black"
                n.contains("matte") && n.contains("black") -> "Matte black"
                // Not just "tri": "cartridge" contains it.
                TRI.containsMatchIn(n) || colors.size > 1 ||
                    (n.contains("color") || n.contains("colour")) && !n.contains("black") -> "Tri-colour"
                n.contains("black") || n.contains("schwarz") -> "Black"
                // Epson's six-ink photo models: two cyans and two magentas.
                n.contains("light") && n.contains("cyan") -> "Light cyan"
                n.contains("light") && n.contains("magenta") -> "Light magenta"
                n.contains("cyan") -> "Cyan"
                n.contains("magenta") -> "Magenta"
                n.contains("yellow") -> "Yellow"
                n.contains("grey") || n.contains("gray") -> "Grey"
                RED.containsMatchIn(n) -> "Red"
                n.contains("drum") || type == "opc" -> "Drum"
                else -> colorWord(colors.firstOrNull()) ?: name.trim().replaceFirstChar { it.uppercase() }.ifEmpty { "Supply" }
            }
        }

    /** "Black ink", "Tri-colour ink", "Black toner", "Drum". */
    val label: String
        get() {
            val s = shortLabel
            if (!isColorant || s == "Drum") return s
            if (s.length > 12) return s
            return "$s ${if (isToner) "toner" else "ink"}"
        }

    /** The bar's colours as ARGB ints; grey when the printer gave none. */
    val argb: List<Int> get() = colors.mapNotNull { parseColor(it) }.ifEmpty { listOf(0xFF8A8F9B.toInt()) }

    companion object {
        const val DEFAULT_LOW_MARK = 10

        private val TRI = Regex("\\btri[- ]?colou?r")

        /** The word, not "shared" or "registered". */
        private val RED = Regex("\\bred\\b")

        /** "#00FFFF" -> 0xFF00FFFF; null for "none" and anything else. */
        fun parseColor(hex: String): Int? {
            val h = hex.trim().removePrefix("#")
            if (h.length != 6) return null
            val v = h.toLongOrNull(16) ?: return null
            return (0xFF000000 or v).toInt()
        }

        /** "#00FFFF#FF00FF#FFFF00" -> three colours. */
        fun splitColors(value: String): List<String> =
            Regex("#[0-9A-Fa-f]{6}").findAll(value).map { it.value.uppercase() }.toList()

        private fun colorWord(hex: String?): String? = when (hex?.uppercase()) {
            "#000000" -> "Black"
            "#00FFFF" -> "Cyan"
            "#FF00FF" -> "Magenta"
            "#FFFF00" -> "Yellow"
            else -> null
        }
    }
}

object Markers {

    /** The supplies in a Get-Printer-Attributes answer, in the printer's order. */
    fun from(attrs: Map<String, List<String>>): List<Marker> {
        val names = attrs["marker-names"].orEmpty()
        val levels = attrs["marker-levels"].orEmpty()
        val colors = attrs["marker-colors"].orEmpty()
        val types = attrs["marker-types"].orEmpty()
        val lows = attrs["marker-low-levels"].orEmpty()
        // Some printers send levels without names; count whichever list is longest.
        val count = maxOf(names.size, levels.size)
        if (count == 0 || count > MAX_MARKERS) return emptyList()
        return (0 until count).map { i ->
            val raw = levels.getOrNull(i)?.toIntOrNull()
            Marker(
                name = names.getOrNull(i)?.trim().orEmpty(),
                level = raw?.takeIf { it >= 0 }?.coerceAtMost(100),
                colors = colors.getOrNull(i)?.let { Marker.splitColors(it) }.orEmpty(),
                type = types.getOrNull(i)?.trim()?.lowercase()?.takeIf { it.isNotEmpty() },
                lowMark = lows.getOrNull(i)?.toIntOrNull()?.takeIf { it in 0..100 },
                someLeft = raw == -3
            )
        }
    }

    /** "Black ink low · 8% left", "Ink low: Cyan 8%, Yellow 5%", "Out of Black toner", or null. */
    fun warning(markers: List<Marker>): String? {
        val empty = markers.filter { it.isEmpty }
        if (empty.isNotEmpty()) return "Out of " + empty.joinToString(", ") { it.label }
        val low = markers.filter { it.isLow }
        return when {
            low.isEmpty() -> null
            low.size == 1 -> "${low[0].label} low · ${low[0].level}% left"
            else -> (if (low.all { it.isToner }) "Toner low: " else "Ink low: ") +
                low.joinToString(", ") { "${it.shortLabel} ${it.level}%" }
        }
    }

    /** Whether the printer reports any supply this app can draw a bar for. */
    fun hasLevels(markers: List<Marker>) = markers.any { it.level != null || it.someLeft }

    /**
     * The ink and toner worth a small cartridge on the Home card and the widgets. A level the
     * printer can't tell (-1, -2) is left out: drawn, it would look like an empty cartridge. The
     * details sheet still lists those, as "Unknown".
     */
    fun glance(markers: List<Marker>): List<Marker> = markers.filter { it.isColorant && (it.level != null || it.someLeft) }

    private const val MAX_MARKERS = 16
}

/** The one line under the printer's name: what needs doing, in plain words. */
object PrinterAlerts {

    private val lowReasons = listOf("marker-supply-low", "toner-low")
    private val emptyReasons = listOf("marker-supply-empty", "toner-empty")

    /**
     * printer-state-reasons in plain words plus the ink warning. A reason that only repeats the
     * ink warning is left out when the levels say which colour: "Ink low" when any level is low,
     * "Out of ink" only when a level is 0 (else the printer's own "Out of" stays, since it's what
     * stops printing). "-report" reasons are for information only (RFC 8011 §5.4.12).
     */
    fun detail(f: PrinterFacts?): String? {
        if (f == null) return null
        val ink = Markers.warning(f.markers)
        val anyEmpty = f.markers.any { it.isEmpty }
        val reasons = f.reasons?.split(',')?.map { it.trim() }
            ?.filter { it.isNotEmpty() && !it.lowercase().endsWith("-report") }
            ?.filter { r ->
                val k = r.lowercase()
                when {
                    ink != null && lowReasons.any { k.startsWith(it) } -> false
                    anyEmpty && emptyReasons.any { k.startsWith(it) } -> false
                    else -> true
                }
            }
            ?.joinToString(",")
        val words = PrinterWords.describe(reasons)
        return listOfNotNull(words, ink).joinToString(" · ").ifEmpty { null }
    }
}
