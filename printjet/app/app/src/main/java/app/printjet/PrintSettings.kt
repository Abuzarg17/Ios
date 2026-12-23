package app.printjet

import org.json.JSONArray
import org.json.JSONObject

/** Sheet sizes offered in the print screen. Points are 1/72 inch, portrait. */
enum class Paper(val label: String, val widthPt: Int, val heightPt: Int, val keyword: String, val detail: String) {
    A4("A4", 595, 842, "iso_a4_210x297mm", "210 × 297 mm"),
    LETTER("Letter", 612, 792, "na_letter_8.5x11in", "8.5 × 11 in"),
    LEGAL("Legal", 612, 1008, "na_legal_8.5x14in", "8.5 × 14 in"),
    A5("A5", 420, 595, "iso_a5_148x210mm", "148 × 210 mm"),
    A6("A6", 298, 420, "iso_a6_105x148mm", "105 × 148 mm"),
    B5("B5", 516, 729, "jis_b5_182x257mm", "182 × 257 mm"),
    PHOTO_4X6("4×6", 288, 432, "na_index-4x6_4x6in", "10 × 15 cm photo"),
    PHOTO_5X7("5×7", 360, 504, "na_5x7_5x7in", "13 × 18 cm photo"),
    PHOTO_3_5X5("3.5×5", 252, 360, "oe_photo-l_3.5x5in", "9 × 13 cm photo"),
    PHOTO_8X10("8×10", 576, 720, "na_govt-letter_8x10in", "20 × 25 cm");

    val isPhoto get() = this == PHOTO_4X6 || this == PHOTO_5X7 || this == PHOTO_3_5X5 || this == PHOTO_8X10

    /** Size in hundredths of a millimetre, from the PWG self-describing name, for media-col. */
    val hundredthsMm: Pair<Int, Int> get() = PrinterCaps.mediaSize(keyword) ?: (widthPt * 2540 / 72 to heightPt * 2540 / 72)

    companion object {
        /** Letter in the countries that use it, A4 everywhere else. */
        fun defaultFor(country: String): Paper =
            if (country.uppercase() in setOf("US", "CA", "MX", "PH", "CL", "CO", "VE", "GT", "PR")) LETTER else A4
    }
}

/**
 * How a page meets its space on the sheet. Photos use FIT, FILL or STRETCH; documents FIT or
 * ACTUAL (true size, times [PrintSettings.scalePercent]).
 */
enum class Fit(val label: String) {
    FIT("Fit"), FILL("Fill"), STRETCH("Stretch"), ACTUAL("Actual size")
}

/** How pages are arranged on sheets (the iPhone app's Layout). */
enum class Layout(val perSheet: Int, val poster: Int, val label: String, val short: String) {
    SINGLE(1, 0, "One page per sheet", "1 per sheet"),
    UP2(2, 0, "2 pages per sheet", "2 in 1"),
    UP4(4, 0, "4 pages per sheet", "4 in 1"),
    UP6(6, 0, "6 pages per sheet", "6 in 1"),
    UP9(9, 0, "9 pages per sheet", "9 in 1"),
    POSTER2(1, 2, "Poster on 2×2 sheets", "Poster 2×2"),
    POSTER3(1, 3, "Poster on 3×3 sheets", "Poster 3×3"),
    POSTER4(1, 4, "Poster on 4×4 sheets", "Poster 4×4"),
    BOOKLET(2, 0, "Booklet", "Booklet");

    val isNUp get() = perSheet > 1 && this != BOOKLET
    val isPoster get() = poster > 0
}

/** Two-sided printing: not at all, by the printer, or by turning the stack over by hand. */
enum class TwoSided(val label: String, val short: String) {
    ONE("One side only", "One side"),
    PRINTER("Both sides (printer)", "Two-sided"),
    MANUAL("Both sides (turn over by hand)", "Two-sided by hand")
}

enum class FlipEdge(val label: String) {
    LONG("Flip on long edge (like a book)"),
    SHORT("Flip on short edge (like a notepad)")
}

enum class Orientation(val label: String) { AUTO("Auto"), PORTRAIT("Portrait"), LANDSCAPE("Landscape") }

enum class Margins(val label: String, val short: String, val points: Double) {
    NONE("No margins", "No margins", 0.0),
    NARROW("Narrow (5 mm)", "Narrow", 14.0),
    NORMAL("Normal (12 mm)", "Normal", 34.0)
}

enum class Position(val label: String) { CENTER("Centre"), TOP("Top") }

enum class PaperType(val label: String) { PLAIN("Plain paper"), PHOTO("Photo paper") }

/** IPP print-quality: 3 draft, 4 normal, 5 high. */
enum class Quality(val label: String, val ipp: Int) { DRAFT("Draft", 3), NORMAL("Normal", 4), BEST("Best", 5) }

/**
 * The print options of the open document. The lasting ones are remembered per printer and a new
 * document starts from them ([forNewDocument]). Which pages print is chosen per document
 * ([PageChoice]) and is not part of this.
 */
data class PrintSettings(
    val copies: Int = 1,
    val color: Boolean = true,
    val paper: Paper = Paper.A4,
    val sides: TwoSided = TwoSided.ONE,
    /** Scaling for photos: FIT, FILL or STRETCH. */
    val fit: Fit = Fit.FIT,
    val collate: Boolean = true,
    val layout: Layout = Layout.SINGLE,
    val borderLines: Boolean = false,
    val flip: FlipEdge = FlipEdge.LONG,
    /** Two-sided by hand: print the backs last-to-first, which most printers need. */
    val reverseBacks: Boolean = true,
    /** Two-sided by hand: turn the backs 180° when they come out upside down. */
    val rotateBacks: Boolean = false,
    /** Scaling for documents: FIT or ACTUAL. */
    val docFit: Fit = Fit.FIT,
    /** With ACTUAL: 100 is true size. */
    val scalePercent: Int = 100,
    val orientation: Orientation = Orientation.AUTO,
    val margins: Margins = Margins.NARROW,
    val position: Position = Position.CENTER,
    val paperType: PaperType = PaperType.PLAIN,
    val quality: Quality = Quality.NORMAL
) {
    /** Two-sided in any way; booklets always are. */
    val twoSided: Boolean get() = sides != TwoSided.ONE || layout == Layout.BOOKLET

    /**
     * What a newly opened document starts with: the choices a person sets once and expects to
     * stay (paper size, quality, colour, everything under Size and position, collate and how
     * their printer needs the backs turned) are kept; the ones made for one document (copies,
     * pages per sheet, booklet and poster, border lines, two-sided, photo paper) go back to their
     * defaults. Which pages print starts again at all pages ([PageChoice]).
     */
    fun forNewDocument(): PrintSettings {
        val d = PrintSettings()
        return copy(
            copies = d.copies,
            layout = d.layout,
            borderLines = d.borderLines,
            sides = d.sides,
            paperType = d.paperType
        )
    }

    /** The scaling that applies to this kind of document. */
    fun scaling(photos: Boolean): Fit =
        if (photos) fit.takeIf { it != Fit.ACTUAL } ?: Fit.FIT
        else docFit.takeIf { it == Fit.ACTUAL } ?: Fit.FIT

    fun toJson(): String = JSONObject()
        .put("copies", copies)
        .put("color", color)
        .put("paper", paper.name)
        .put("sides", sides.name)
        .put("fit", fit.name)
        .put("collate", collate)
        .put("layout", layout.name)
        .put("borderLines", borderLines)
        .put("flip", flip.name)
        .put("reverseBacks", reverseBacks)
        .put("rotateBacks", rotateBacks)
        .put("docFit", docFit.name)
        .put("scalePercent", scalePercent)
        .put("orientation", orientation.name)
        .put("margins", margins.name)
        .put("position", position.name)
        .put("paperType", paperType.name)
        .put("quality", quality.name)
        .toString()

    companion object {
        const val MIN_SCALE = 25
        const val MAX_SCALE = 400

        private inline fun <reified E : Enum<E>> JSONObject.enum(key: String, fallback: E): E =
            optString(key).takeIf { it.isNotEmpty() }?.let { name -> enumValues<E>().firstOrNull { it.name == name } } ?: fallback

        fun fromJson(text: String?, fallback: PrintSettings): PrintSettings {
            if (text.isNullOrBlank()) return fallback
            return runCatching {
                val o = JSONObject(text)
                val d = PrintSettings()
                val fit = o.enum("fit", Fit.FIT)
                PrintSettings(
                    copies = o.optInt("copies", 1).coerceIn(1, 99),
                    color = o.optBoolean("color", true),
                    paper = o.enum("paper", fallback.paper),
                    // 0.8.0 stored only "twoSided", which meant the printer's own duplex.
                    sides = if (o.has("sides")) o.enum("sides", TwoSided.ONE)
                    else if (o.optBoolean("twoSided", false)) TwoSided.PRINTER else TwoSided.ONE,
                    fit = fit,
                    collate = o.optBoolean("collate", true),
                    layout = o.enum("layout", Layout.SINGLE),
                    borderLines = o.optBoolean("borderLines", false),
                    flip = o.enum("flip", FlipEdge.LONG),
                    reverseBacks = o.optBoolean("reverseBacks", true),
                    rotateBacks = o.optBoolean("rotateBacks", false),
                    docFit = o.enum("docFit", Fit.FIT),
                    scalePercent = o.optInt("scalePercent", 100).coerceIn(MIN_SCALE, MAX_SCALE),
                    orientation = o.enum("orientation", Orientation.AUTO),
                    // 0.8.0's Fill printed photos edge to edge.
                    margins = if (o.has("margins")) o.enum("margins", d.margins) else if (fit == Fit.FILL) Margins.NONE else d.margins,
                    position = o.enum("position", Position.CENTER),
                    paperType = o.enum("paperType", PaperType.PLAIN),
                    quality = o.enum("quality", Quality.NORMAL)
                )
            }.getOrDefault(fallback)
        }
    }
}

/** The form a job is sent in. One JPEG job is sent per page. */
enum class OutputFormat(val mime: String, val label: String) {
    PDF("application/pdf", "PDF"),
    PWG(Raster.PWG, "PWG raster"),
    URF(Raster.URF, "Apple raster"),
    JPEG("image/jpeg", "JPEG");

    companion object {
        /**
         * Picks what to send. [formats] is document-format-supported (or the TXT `pdl`); empty
         * means unknown, and PDF is assumed as before. Raster comes before JPEG because it keeps
         * a multi-page document in one job.
         */
        fun choose(formats: List<String>): OutputFormat? {
            val f = formats.map { it.lowercase().trim() }
            if (f.isEmpty() || "application/pdf" in f) return PDF
            if (Raster.PWG in f) return PWG
            if (Raster.URF in f) return URF
            if ("image/jpeg" in f) return JPEG
            return null
        }
    }
}

/** One finished print, for the history list on the home screen. */
data class HistoryEntry(
    val title: String,
    val pages: Int,
    val printer: String,
    val time: Long,
    val ok: Boolean,
    val message: String,
    /** What of My files it was made from: one of them may become private later. */
    val from: List<String> = emptyList()
) {
    fun toJson(): JSONObject = JSONObject()
        .put("title", title).put("pages", pages).put("printer", printer)
        .put("time", time).put("ok", ok).put("message", message).put("from", JSONArray(from))

    companion object {
        fun fromJson(o: JSONObject) = HistoryEntry(
            title = o.optString("title"),
            pages = o.optInt("pages"),
            printer = o.optString("printer"),
            time = o.optLong("time"),
            ok = o.optBoolean("ok"),
            message = o.optString("message"),
            from = o.optJSONArray("from")?.let { a -> (0 until a.length()).map(a::getString) }.orEmpty()
        )
    }
}
