package app.printjet

/**
 * What a printer said it supports in Get-Printer-Attributes, for the print options. Empty lists
 * mean the printer didn't say; then PrintJet sends only what 0.8.0 already sent.
 */
data class PrinterCaps(
    val media: List<String> = emptyList(),
    val mediaTypes: List<String> = emptyList(),
    /** print-quality-supported: 3 draft, 4 normal, 5 high. */
    val qualities: List<Int> = emptyList(),
    val sides: List<String> = emptyList(),
    val colorModes: List<String> = emptyList(),
    /** Upper end of copies-supported; null when not said. */
    val copiesMax: Int? = null,
    val documentHandling: List<String> = emptyList(),
    val mediaColMembers: List<String> = emptyList(),
    /** pwg-raster-document-sheet-back: how a PWG raster back side must be drawn. */
    val pwgSheetBack: String? = null,
    /** urf-supported, whose DM1 to DM4 say the same for Apple raster. */
    val urf: List<String> = emptyList()
) {
    /** True or false when sides-supported was given, null otherwise. */
    val duplex: Boolean? get() = if (sides.isEmpty()) null else sides.any { it.startsWith("two-sided") }

    /** The paper sizes to offer: those the printer lists, or all of them when it didn't say. */
    fun papers(all: List<Paper>): List<Paper> {
        if (media.isEmpty()) return all
        val listed = all.filter { supportsPaper(it) }
        return listed.ifEmpty { all }
    }

    fun supportsPaper(p: Paper): Boolean {
        if (media.isEmpty()) return true
        if (p.keyword in media) return true
        // Same size under another name, such as "na_index-4x6_4x6in" vs "na_4x6_4x6in".
        val size = p.hundredthsMm
        return media.any { k -> mediaSize(k)?.let { close(it, size) } == true }
    }

    /** The printer's own name for [p]'s size, for the media attribute. */
    fun mediaKeyword(p: Paper): String? {
        if (media.isEmpty() || p.keyword in media) return p.keyword
        val size = p.hundredthsMm
        return media.firstOrNull { k -> mediaSize(k)?.let { close(it, size) } == true }
    }

    /** Qualities to offer: the ones the printer lists, or all when it didn't say. */
    fun qualityChoices(): List<Quality> =
        if (qualities.isEmpty()) Quality.entries else Quality.entries.filter { it.ipp in qualities }.ifEmpty { listOf(Quality.NORMAL) }

    /** The media-type keyword for [type], or null when the printer didn't list a fitting one. */
    fun mediaTypeFor(type: PaperType): String? = when (type) {
        PaperType.PLAIN -> mediaTypes.firstOrNull { it == "stationery" }
        PaperType.PHOTO -> PHOTO_TYPES.firstOrNull { it in mediaTypes } ?: mediaTypes.firstOrNull { it.startsWith("photographic") }
    }

    /**
     * How the printer wants the back of a two-sided sheet in [format]: from
     * pwg-raster-document-sheet-back for PWG raster, from urf-supported (or the Bonjour [txtUrf])
     * DM1 to DM4 for Apple raster. Normal when it doesn't say, and always for PDF and JPEG.
     */
    fun sheetBack(format: OutputFormat, txtUrf: String? = null): SheetBack = when (format) {
        OutputFormat.PWG -> SheetBack.fromPwg(pwgSheetBack)
        OutputFormat.URF -> SheetBack.fromUrf(urf.ifEmpty { txtUrf?.split(',')?.map { it.trim().uppercase() }.orEmpty() })
        else -> SheetBack.NORMAL
    }

    /** Whether the printer can be trusted with the copies, rather than PrintJet repeating the pages. */
    fun printerMakesCopies(copies: Int, collate: Boolean, multiSheet: Boolean, jpegJobs: Boolean): Boolean {
        if (copies <= 1) return true
        copiesMax?.let { if (it < copies) return false }
        // One JPEG job per page: the printer would repeat each page before the next.
        if (jpegJobs && multiSheet && collate) return false
        if (!multiSheet || documentHandling.isEmpty()) return true
        val wanted = if (collate) "separate-documents-collated-copies" else "separate-documents-uncollated-copies"
        return wanted in documentHandling
    }

    companion object {
        private val PHOTO_TYPES = listOf("photographic-glossy", "photographic", "photographic-high-gloss", "photographic-semi-gloss", "photographic-matte")

        /** Reads the attributes from [IppQuery.parse]. */
        fun from(attrs: Map<String, List<String>>): PrinterCaps = PrinterCaps(
            media = attrs["media-supported"].orEmpty().map { it.lowercase() },
            mediaTypes = attrs["media-type-supported"].orEmpty().map { it.lowercase() },
            qualities = attrs["print-quality-supported"].orEmpty().mapNotNull { it.toIntOrNull() },
            sides = attrs["sides-supported"].orEmpty(),
            colorModes = attrs["print-color-mode-supported"].orEmpty(),
            copiesMax = attrs["copies-supported"]?.firstOrNull()?.let { v ->
                (if ('-' in v) v.substringAfter('-') else v).toIntOrNull()
            },
            documentHandling = attrs["multiple-document-handling-supported"].orEmpty(),
            mediaColMembers = attrs["media-col-supported"].orEmpty(),
            pwgSheetBack = attrs["pwg-raster-document-sheet-back"]?.firstOrNull()?.lowercase(),
            urf = attrs["urf-supported"].orEmpty().map { it.uppercase() }
        )

        /**
         * Size in hundredths of a millimetre from a PWG 5101.1 self-describing name, such as
         * "iso_a4_210x297mm" or "na_letter_8.5x11in"; null when it isn't one.
         */
        fun mediaSize(keyword: String): Pair<Int, Int>? {
            val dims = keyword.substringAfterLast('_')
            val unit = when {
                dims.endsWith("mm") -> 100.0
                dims.endsWith("in") -> 2540.0
                else -> return null
            }
            val parts = dims.dropLast(2).split('x')
            if (parts.size != 2) return null
            val w = parts[0].toDoubleOrNull() ?: return null
            val h = parts[1].toDoubleOrNull() ?: return null
            return Math.round(w * unit).toInt() to Math.round(h * unit).toInt()
        }

        /** Within 1 mm, either way round. */
        private fun close(a: Pair<Int, Int>, b: Pair<Int, Int>): Boolean {
            fun near(x: Int, y: Int) = kotlin.math.abs(x - y) <= 100
            return (near(a.first, b.first) && near(a.second, b.second)) || (near(a.first, b.second) && near(a.second, b.first))
        }
    }
}

/**
 * The IPP job attributes for [settings], from what the printer supports. Scaling, n-up,
 * orientation and margins are not here: they are drawn into the pages, which are always the
 * size of the sheet.
 */
object JobAttributes {

    /**
     * [actualSize]: the pages hold a picture drawn at its real size (the passport sheet), so the
     * printer is asked for print-scaling "none" rather than its default "auto", which may shrink a
     * full-page job into its printable area.
     */
    fun options(
        settings: PrintSettings,
        plan: JobPlan,
        caps: PrinterCaps?,
        printerDuplex: Boolean,
        manualPass: Boolean = false,
        actualSize: Boolean = false
    ): JobOptions {
        val c = caps ?: PrinterCaps()
        val sides = when {
            plan.printerDuplex == FlipEdge.LONG -> Sides.LONG_EDGE
            plan.printerDuplex == FlipEdge.SHORT -> Sides.SHORT_EDGE
            // Said outright, so a printer that duplexes by default doesn't put two pages on one sheet.
            printerDuplex -> if (c.sides.isEmpty() || "one-sided" in c.sides) Sides.ONE_SIDED else null
            else -> null
        }
        val color = when {
            settings.color && c.colorModes.isNotEmpty() && "color" !in c.colorModes -> null
            settings.color -> true
            else -> false
        }
        val monochrome = if (color == false && c.colorModes.isNotEmpty() && "monochrome" !in c.colorModes) {
            c.colorModes.firstOrNull { it.endsWith("monochrome") }
        } else null
        val media = c.mediaKeyword(settings.paper)
        val mediaType = c.mediaTypeFor(settings.paperType)
        // media-type only travels inside media-col (PWG 5100.7), which then carries the size too.
        val useCol = mediaType != null && (c.mediaColMembers.isEmpty() || "media-type" in c.mediaColMembers)
        val quality = settings.quality.ipp.takeIf { it in c.qualities }
        val copies = plan.printerCopies
        val handling = if (copies > 1 && c.documentHandling.isNotEmpty()) {
            if (settings.collate) "separate-documents-collated-copies" else "separate-documents-uncollated-copies"
        } else null
        return JobOptions(
            copies = if (manualPass) 1 else copies,
            color = color,
            sides = sides,
            // Kept with media-col too, for a printer that refuses media-col (IppPrinter sends again).
            media = media,
            mediaType = if (useCol) mediaType else null,
            // The size of the printer's own entry, so it matches its list exactly.
            mediaSize = if (useCol) media?.let { PrinterCaps.mediaSize(it) } ?: settings.paper.hundredthsMm else null,
            quality = quality,
            documentHandling = handling,
            colorModeKeyword = monochrome,
            scaling = if (actualSize) "none" else null
        )
    }
}

/**
 * How a duplex printer that takes raster wants each back side drawn (PWG 5102.4
 * pwg-raster-document-sheet-back; urf-supported DM1 to DM4). It is about the paper path: some
 * printers turn the sheet so that an upright back would come out upside down or mirrored.
 */
enum class SheetBack {
    NORMAL, FLIPPED, ROTATED, MANUAL_TUMBLE;

    /**
     * Whether to mirror a back side left-right and top-bottom (both: turn it 180°), for binding
     * on the long or the short edge ([tumble]). The same rules as CUPS's raster filters.
     */
    fun mirror(tumble: Boolean): Pair<Boolean, Boolean> = when (this) {
        NORMAL -> false to false
        FLIPPED -> if (tumble) true to false else false to true
        ROTATED -> if (tumble) false to false else true to true
        MANUAL_TUMBLE -> if (tumble) true to true else false to false
    }

    companion object {
        fun fromPwg(value: String?): SheetBack = when (value?.lowercase()) {
            "flipped" -> FLIPPED
            "rotated" -> ROTATED
            "manual-tumble" -> MANUAL_TUMBLE
            else -> NORMAL
        }

        fun fromUrf(keywords: List<String>): SheetBack = when {
            "DM1" in keywords -> NORMAL
            "DM2" in keywords -> FLIPPED
            "DM3" in keywords -> ROTATED
            "DM4" in keywords -> MANUAL_TUMBLE
            else -> NORMAL
        }
    }
}
