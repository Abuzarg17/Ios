package app.printjet.word

/**
 * Word's common fonts and the bundled fonts with the same character widths (assets/word-fonts,
 * SIL Open Font License): PrintJet Office Sans for Calibri, PrintJet Office Serif for Cambria,
 * PrintJet Classic Sans for Arial, PrintJet Classic Serif for Times New Roman and PrintJet Classic
 * Mono for Courier New. They are subsets of Carlito, Caladea and Liberation 2.1.5, renamed as the
 * licence asks of changed fonts (the licence files there say so). With equal widths a line ends
 * at the same word as in Word, so pages break in the same places. Other fonts fall back to
 * Android's own sans-serif, serif or monospace, chosen from the name.
 */
internal object WordFonts {

    private val aliases = mapOf(
        "calibri" to "PJOfficeSans", "calibri light" to "PJOfficeSans", "carlito" to "PJOfficeSans",
        "cambria" to "PJOfficeSerif", "cambria math" to "PJOfficeSerif", "caladea" to "PJOfficeSerif",
        "arial" to "PJClassicSans", "arial mt" to "PJClassicSans", "helvetica" to "PJClassicSans",
        "helvetica neue" to "PJClassicSans", "arimo" to "PJClassicSans", "liberation sans" to "PJClassicSans",
        "times new roman" to "PJClassicSerif", "times" to "PJClassicSerif", "times new roman ps" to "PJClassicSerif",
        "tinos" to "PJClassicSerif", "liberation serif" to "PJClassicSerif",
        "courier new" to "PJClassicMono", "courier" to "PJClassicMono", "cousine" to "PJClassicMono",
        "liberation mono" to "PJClassicMono"
    )

    /** The name to declare with @font-face when [name] has a bundled stand-in, else null. */
    fun alias(name: String): String? = name.trim().takeIf { aliases.containsKey(it.lowercase()) }

    /** The four files (regular, bold, italic, bold italic) standing in for [alias]. */
    fun files(alias: String): List<String> {
        val base = aliases[alias.lowercase()] ?: return emptyList()
        return listOf("Regular", "Bold", "Italic", "BoldItalic").map { "$base-$it.ttf" }
    }

    /** A CSS font-family list for Word font [name], safe inside a style="…" attribute. */
    fun css(name: String): String {
        val n = name.trim().filterNot { it == '"' || it == '\'' || it == ';' || it == '\\' || it == '<' || it == '>' || it == '&' || it < ' ' }
        return "'$n',${generic(n)}"
    }

    fun generic(name: String): String {
        val l = name.lowercase()
        return when {
            listOf("courier", "mono", "consolas", "console", "typewriter", "fixedsys").any { it in l } -> "monospace"
            listOf("times", "georgia", "garamond", "book", "serif", "cambria", "palatino", "century", "bodoni",
                "baskerville", "minion", "constantia", "antiqua", "roman", "mincho", "ming", "song", "caslon").any { it in l } &&
                "sans" !in l && "gothic" !in l -> "serif"
            else -> "sans-serif"
        }
    }

    /**
     * Word's single line height as a multiple of the font size, from each font's metrics
     * (ascent + descent + line gap). Line spacing "1.15" in Word is 1.15 times this.
     */
    fun lineFactor(name: String?): Double {
        val l = name?.lowercase()?.trim() ?: return 1.17
        return when (aliases[l]) {
            "PJOfficeSans" -> 1.2207
            "PJOfficeSerif" -> 1.1719
            "PJClassicSans" -> 1.1499
            "PJClassicSerif" -> 1.1499
            "PJClassicMono" -> 1.1328
            else -> when {
                l.startsWith("aptos") -> 1.2
                l == "segoe ui" -> 1.33
                l == "verdana" || l == "tahoma" -> 1.215
                l == "georgia" -> 1.136
                else -> 1.17
            }
        }
    }

    /** @font-face rules for the fonts [used], served from https://printjet.local/f/. */
    fun faces(used: Set<String>): String {
        val b = StringBuilder()
        for (name in used) {
            val base = aliases[name.lowercase()] ?: continue
            val family = name.replace("\"", "")
            for ((file, weight, style) in listOf(
                Triple("Regular", 400, "normal"), Triple("Bold", 700, "normal"),
                Triple("Italic", 400, "italic"), Triple("BoldItalic", 700, "italic")
            )) {
                b.append("@font-face{font-family:\"").append(family).append("\";src:url(https://printjet.local/f/")
                    .append(base).append('-').append(file).append(".ttf) format(\"truetype\");font-weight:")
                    .append(weight).append(";font-style:").append(style).append(";font-display:block}")
            }
        }
        return b.toString()
    }
}
