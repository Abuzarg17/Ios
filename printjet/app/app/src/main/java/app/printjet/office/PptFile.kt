package app.printjet.office

import app.printjet.word.Slice
import app.printjet.word.WordException

/** A shape of a slide or master, or a group with its [children]; places are in the units of where it stands. */
internal class PptShape(
    val id: Int, val type: Int, private val flags: Int,
    val values: Map<Int, Int>, val arrays: Map<Int, Pair<Int, Record>>,
    val anchor: PptRect?, /** For a group: the measure its children are placed by. */ val bounds: PptRect?,
    val placement: Int, val embedded: Int, val textbox: Record?, val numberings: List<PptNumbering?>
) {
    var children: List<PptShape>? = null
    val deleted get() = flags and 0x08 != 0
    val flipX get() = flags and 0x40 != 0
    val flipY get() = flags and 0x80 != 0
    val isBackground get() = flags and 0x400 != 0
}

internal class PptRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
}

/** Dates, numbers and footers: what is put where a text has a sign for them. [format]: how a date is written, if the sign says. */
internal class PptMark(val kind: Kind, val format: Int? = null) {
    enum class Kind { NUMBER, DATE, MASTER_DATE, HEADER, FOOTER }
}

/** A text with what the file says about it. [kind]: title, body and so on ([MS-PPT] TextTypeEnum). */
internal class PptText(
    val kind: Int, val chars: String, val style: Record?, val ruler: Record?,
    val marks: Map<Int, PptMark>, /** Links: first letter, the one after the last, the link's number. */ val links: List<Triple<Int, Int, Int>>,
    /** Whether there is anything to see. It and [edges] are worked out once, however many boxes show the text. */
    val visible: Boolean = chars.any { it != '\r' && it != '\u000B' },
    /** Where a mark or a link begins or ends, in order. */
    val edges: Lazy<IntArray> = lazy {
        val out = ArrayList<Int>()
        for (at in marks.keys) { out += at; out += at + 1 }
        for (link in links) { out += link.first; out += link.second }
        out.toIntArray().apply { sort() }
    }
)

/** What a slide or a master says about its headers and footers. */
internal class PptHeaders(/** How today's date is written. */ val format: Int, private val flags: Int, val date: String, val header: String, val footer: String) {
    val hasDate get() = flags and 0x01 != 0
    val hasToday get() = flags and 0x02 != 0
    val hasNumber get() = flags and 0x08 != 0
    val hasFooter get() = flags and 0x20 != 0
}

/** A slide or a master. */
internal class PptSheet(
    val geometry: Int, val masterId: Int, val followsObjects: Boolean, val followsScheme: Boolean, val followsBackground: Boolean,
    val colors: List<String>?, val background: PptShape?, val shapes: List<PptShape>, val styles: Map<Int, PptLevels>, val headers: PptHeaders?
) {
    private val all: List<PptShape> by lazy {
        val out = ArrayList<PptShape>()
        fun add(list: List<PptShape>) { for (s in list) { out += s; s.children?.let(::add) } }
        add(shapes)
        out
    }
    private val byId by lazy { all.associateBy { it.id } }

    fun shape(id: Int): PptShape? = byId[id]
    private val byPlacement by lazy { HashMap<Int, PptShape>().also { map -> for (s in all) map.getOrPut(s.placement) { s } } }
    fun placeholder(placement: Int): PptShape? = byPlacement[placement]
}

/** A slide in the order of the show, with the texts that are kept with the list of slides. */
internal class PptSlide(val persist: Int, val id: Int, val texts: List<PptText>)

/**
 * The contents of an old PowerPoint file, out of its container: the newest version of each of its
 * parts, the slides in their order, masters, fonts, pictures and links. Reads only.
 */
internal class PptFile(ole: OleFile) {

    private val records: Records
    private val persist = HashMap<Int, Int>()
    /** How many words of directories are still looked at: a made-up file can name the same long one over and over. */
    private var directoryWords = 4_000_000
    private val document: Record

    val width: Double
    val height: Double
    val firstNumber: Int
    val omitsOnTitle: Boolean

    val fonts = HashMap<Int, String>()
    val defaultParagraph: PptParagraph
    val defaultLetters: PptLetters
    /** The looks of text that belongs to no placeholder, from the document. */
    val otherStyle: PptLevels
    val slides: List<PptSlide>
    private val masterRefs = HashMap<Int, Int>()
    private val masters = HashMap<Int, PptSheet?>()
    /** The document's own headers and footers for slides. */
    val headers: PptHeaders?
    private val links = HashMap<Int, String>()
    /** The numbers of embedded objects that are charts. */
    val charts = HashSet<Int>()
    /** The automatic numbers of texts kept with the list of slides: by the slide's number and the kind of text. */
    val outlineNumberings = HashMap<Pair<Int, Int>, MutableList<List<PptNumbering?>>>()

    private val stored: List<Int>
    private val inside = HashMap<Int, Record>()
    private val pictureRecords: Records?

    init {
        // A file saved for PowerPoint 95 and 97 at once keeps what 97 reads in a folder of its own.
        val folder = if ("PP97_DUALSTORAGE/PowerPoint Document" in ole) "PP97_DUALSTORAGE/" else ""
        val main = ole.stream("${folder}PowerPoint Document")
        val user = ole.stream("${folder}Current User")
        if (main == null || "PP40" in ole) throw WordException(if ("PP40" in ole) TOO_OLD else DAMAGED)
        records = Records(main)
        var edit = -1
        if (user != null) {
            val atom = Records(user).at(0)?.takeIf { it.type == Ppt.CURRENT_USER }
            if (atom != null) {
                if (atom.i32(4) == ENCRYPTED) throw WordException(LOCKED)
                if (atom.u16(14) != 0x03F4) throw WordException(TOO_OLD)
                edit = atom.i32(8)
            } else if ("Text_Content" in ole || "PersistentStorage Directory" in ole) {
                // PowerPoint 95 keeps its texts under these names, and writes this stream another way.
                throw WordException(TOO_OLD)
            }
        }
        // Where the newest version isn't said, or wrongly: the last one that stands in the file.
        if (records.at(edit)?.type != Ppt.USER_EDIT) edit = records.between(0, main.size).lastOrNull { it.type == Ppt.USER_EDIT }?.at ?: -1
        var documentId = 0
        val seen = HashSet<Int>()
        while (seen.add(edit)) {
            val atom = records.at(edit)?.takeIf { it.type == Ppt.USER_EDIT } ?: break
            if (atom.length >= 32 && atom.i32(28) != 0) throw WordException(LOCKED)
            if (documentId == 0) documentId = atom.i32(16)
            records.at(atom.i32(12))?.takeIf { it.type == Ppt.PERSIST_DIRECTORY }?.let(::directory)
            val before = atom.i32(8)
            if (before <= 0) break
            edit = before
        }
        document = part(documentId, Ppt.DOCUMENT) ?: throw WordException(DAMAGED)

        val atom = document.child(Ppt.DOCUMENT_ATOM)
        width = atom?.i32(0)?.let { it / UNITS }?.takeIf { it > 0 }?.coerceIn(72.0, 4000.0) ?: 720.0
        height = atom?.i32(4)?.let { it / UNITS }?.takeIf { it > 0 }?.coerceIn(72.0, 4000.0) ?: 540.0
        firstNumber = atom?.u16(32)?.coerceIn(0, 10_000) ?: 1
        omitsOnTitle = atom?.u8(37) == 1

        val environment = document.child(Ppt.ENVIRONMENT)
        environment?.child(Ppt.FONTS)?.children(Ppt.FONT)?.take(500)?.forEach { fonts.putIfAbsent(it.instance, it.utf16(0, 32).substringBefore('\u0000')) }
        defaultParagraph = environment?.child(Ppt.DEFAULT_PARAGRAPH)?.let { PptStyles.paragraph(Cursor(it, 2)) } ?: PptParagraph()
        defaultLetters = environment?.child(Ppt.DEFAULT_LETTERS)?.let { PptStyles.letters(Cursor(it)) } ?: PptLetters()
        otherStyle = environment?.child(Ppt.MASTER_STYLE, 4)?.let(PptStyles::master) ?: PptLevels.NONE

        headers = document.child(Ppt.HEADERS, 3)?.let(::headers)
        slides = slideList(0)
        for (master in slideList(1)) masterRefs.putIfAbsent(master.id, master.persist)
        objects()
        outlineNumbers()

        val store = document.child(Ppt.DRAWING_GROUP)?.child(Ppt.DGG)?.child(Ppt.BSTORE)
        val entries = store?.children(Ppt.BSE)?.take(MAX_PICTURES)?.toList().orEmpty()
        stored = entries.map { it.i32(28) }
        entries.forEachIndexed { i, e -> records.at(e.start + 36 + e.u8(33), e.end)?.let { inside[i] = it } }
        pictureRecords = ole.stream("${folder}Pictures")?.let { Records(it) }
    }

    private fun directory(directory: Record) {
        var i = 0
        while (i + 4 <= directory.length && directoryWords-- > 0) {
            val entry = directory.i32(i)
            val first = entry and 0xFFFFF
            val count = entry ushr 20
            i += 4
            var k = 0
            // Newer versions are read first: an older one doesn't take a place that is taken.
            while (k < count && i + 4 <= directory.length && directoryWords-- > 0) {
                if (persist.size < MAX_PARTS) persist.putIfAbsent(first + k, directory.i32(i))
                i += 4
                k++
            }
        }
    }

    private fun part(id: Int, vararg types: Int): Record? = persist[id]?.let { records.at(it) }?.takeIf { it.type in types }

    private fun slideList(instance: Int): List<PptSlide> {
        val out = ArrayList<PptSlide>()
        var persistId = 0
        var id = 0
        var run = ArrayList<Record>()
        fun end() {
            if (persistId != 0 && out.size < MAX_SHEETS) out += PptSlide(persistId, id, texts(run))
            run = ArrayList()
        }
        for (r in document.child(Ppt.SLIDE_LIST, instance)?.children.orEmpty()) {
            if (r.type == Ppt.SLIDE_PERSIST) {
                end()
                persistId = r.i32(0)
                id = r.i32(12)
            } else if (run.size < MAX_RECORDS_OF_TEXT) run += r
        }
        end()
        return out
    }

    /** The texts in a list of records: each begins with its header. */
    private fun texts(run: List<Record>): List<PptText> {
        val out = ArrayList<PptText>()
        var from = -1
        for (i in 0..run.size) if (i == run.size || run[i].type == Ppt.TEXT_HEADER) {
            if (from >= 0 && out.size < 200) out += text(run.subList(from, i))
            from = i
        }
        return out
    }

    /** One text out of the records that make it. */
    fun text(run: List<Record>): PptText {
        var kind = 4
        var chars = ""
        var style: Record? = null
        var ruler: Record? = null
        val marks = HashMap<Int, PptMark>()
        val links = ArrayList<Triple<Int, Int, Int>>()
        var link = 0
        for (r in run) when (r.type) {
            Ppt.TEXT_HEADER -> kind = r.i32(0)
            Ppt.TEXT_CHARS -> chars = r.utf16(0, MAX_LETTERS)
            Ppt.TEXT_BYTES -> chars = r.latin(0, MAX_LETTERS)
            Ppt.STYLE_TEXT -> style = r
            Ppt.RULER -> ruler = r
            Ppt.SLIDE_NUMBER -> marks[r.i32(0)] = PptMark(PptMark.Kind.NUMBER)
            Ppt.DATE -> marks[r.i32(0)] = PptMark(PptMark.Kind.DATE, r.u8(4))
            Ppt.TODAY -> marks[r.i32(0)] = PptMark(PptMark.Kind.MASTER_DATE)
            Ppt.HEADER_TEXT -> marks[r.i32(0)] = PptMark(PptMark.Kind.HEADER)
            Ppt.FOOTER_TEXT -> marks[r.i32(0)] = PptMark(PptMark.Kind.FOOTER)
            Ppt.INTERACTIVE -> link = r.child(Ppt.INTERACTIVE_ATOM)?.i32(4) ?: 0
            Ppt.TEXT_LINK -> { if (link != 0 && links.size < 500) links += Triple(r.i32(0), r.i32(4), link); link = 0 }
        }
        return PptText(kind, chars, style, ruler, marks, links)
    }

    /** Where the link with this number goes. */
    fun link(number: Int): String? = links[number]

    private fun objects() {
        for (r in document.child(Ppt.EX_OBJ_LIST)?.children.orEmpty().take(5000)) when (r.type) {
            Ppt.HYPERLINK -> {
                val id = r.child(Ppt.HYPERLINK_ATOM)?.i32(0) ?: continue
                r.child(Ppt.STRING, 1)?.text?.let { links[id] = it.take(2000) }
            }
            Ppt.EMBEDDED_OBJECT -> {
                val id = r.child(EX_OLE_ATOM)?.i32(8) ?: continue
                val program = r.child(Ppt.STRING, 2)?.text.orEmpty()
                if ("Chart" in program || "Graph" in program) charts += id
            }
        }
    }

    /** PowerPoint 2000's numbers for the texts that stand in the list of slides. */
    private fun outlineNumbers() {
        for (list in document.children(DOC_INFO)) for (tags in list.children(Ppt.PROG_TAGS)) {
            val all = tagged(tags)?.child(OUTLINE_PROPS) ?: continue
            var at: Pair<Int, Int>? = null
            for (r in all.children.take(5000)) when (r.type) {
                OUTLINE_PROPS_HEADER -> at = r.i32(0) to r.i32(4)
                Ppt.STYLE_TEXT_9 -> at?.let { outlineNumberings.getOrPut(it) { ArrayList() } += PptStyles.numberings(r) }
            }
        }
    }

    /** What PowerPoint 2000 added, under its name. Its contents are records, although its head doesn't say so. */
    private fun tagged(tags: Record): Record? = tags.children(Ppt.PROG_BINARY_TAG).firstOrNull { it.child(Ppt.STRING)?.utf16(0, 16)?.substringBefore('\u0000') == "___PPT9" }
        ?.child(Ppt.BINARY_DATA)?.asContainer()

    private fun headers(container: Record): PptHeaders {
        fun string(n: Int) = container.child(Ppt.STRING, n)?.utf16(0, 300)?.substringBefore('\u0000').orEmpty()
        val atom = container.child(Ppt.HEADERS_ATOM)
        return PptHeaders(atom?.u16(0) ?: 0, atom?.u16(2) ?: 0, string(0), string(1), string(2))
    }

    /** The master with this number, or null. */
    fun master(id: Int): PptSheet? = masters.getOrPut(id) { masterRefs[id]?.let { sheet(it) } }

    /** The slide or master that is the part [persistId], or null when that isn't one. */
    fun sheet(persistId: Int): PptSheet? = if (persistId in sheets) sheets[persistId] else read(persistId).also { sheets[persistId] = it }

    /** Those read already: a made-up list of slides can name one slide a thousand times. */
    private val sheets = HashMap<Int, PptSheet?>()

    private fun read(persistId: Int): PptSheet? {
        val container = part(persistId, Ppt.SLIDE, Ppt.MAIN_MASTER) ?: return null
        val atom = container.child(Ppt.SLIDE_ATOM)
        val flags = atom?.u16(20) ?: 0
        val colors = container.child(Ppt.COLOR_SCHEME, 1)?.let { c -> List(8) { String.format("#%02X%02X%02X", c.u8(4 * it), c.u8(4 * it + 1), c.u8(4 * it + 2)) } }
        var background: PptShape? = null
        val shapes = ArrayList<PptShape>()
        for (r in container.child(Ppt.DRAWING)?.child(Ppt.DG)?.children.orEmpty()) when (r.type) {
            // The outermost group is the page itself: what is in it stands on its own.
            Ppt.GROUP -> group(r, 0)?.children?.let(shapes::addAll)
            Ppt.SHAPE -> shape(r).let { if (it.isBackground) background = it else shapes += it }
        }
        val styles = container.children(Ppt.MASTER_STYLE).take(20).associate { it.instance to PptStyles.master(it) }
        return PptSheet(
            atom?.i32(0) ?: 0, atom?.i32(12) ?: 0, flags and 1 != 0, flags and 2 != 0, flags and 4 != 0,
            colors, background, shapes, styles, container.child(Ppt.HEADERS, 0)?.let(::headers)
        )
    }

    private var shapeCount = 0

    private fun group(container: Record, depth: Int): PptShape? {
        var own: PptShape? = null
        val children = ArrayList<PptShape>()
        for (r in container.children) when (r.type) {
            Ppt.SHAPE -> shape(r).let { if (own == null) own = it else children += it }
            Ppt.GROUP -> if (depth < SlidePage.MAX_DEPTH) group(r, depth + 1)?.let(children::add)
        }
        return own?.also { it.children = children }
    }

    private fun shape(container: Record): PptShape {
        if (++shapeCount > MAX_SHAPES) throw WordException("This presentation has too much in it to show on this phone.")
        var id = 0
        var type = 0
        var flags = 0
        val values = HashMap<Int, Int>()
        val arrays = HashMap<Int, Pair<Int, Record>>()
        var anchor: PptRect? = null
        var bounds: PptRect? = null
        var placement = 0
        var embedded = 0
        var textbox: Record? = null
        var numberings: List<PptNumbering?> = emptyList()
        for (r in container.children) when (r.type) {
            Ppt.FSP -> { id = r.i32(0); flags = r.i32(4); type = r.instance }
            Ppt.OPTIONS, Ppt.MORE_OPTIONS, Ppt.LAST_OPTIONS -> options(r, values, arrays)
            Ppt.CHILD_ANCHOR -> anchor = PptRect(r.i32(0), r.i32(4), r.i32(8), r.i32(12))
            // Top, left, right, bottom; in two bytes each, or in four.
            Ppt.CLIENT_ANCHOR -> anchor = if (r.length >= 16) PptRect(r.i32(4), r.i32(0), r.i32(8), r.i32(12)) else PptRect(r.s16(2), r.s16(0), r.s16(4), r.s16(6))
            Ppt.GROUP_BOUNDS -> bounds = PptRect(r.i32(0), r.i32(4), r.i32(8), r.i32(12))
            Ppt.TEXTBOX -> textbox = r
            Ppt.CLIENT_DATA -> for (d in r.children) when (d.type) {
                Ppt.PLACEHOLDER -> placement = d.u8(4)
                Ppt.EX_OBJ_REF -> embedded = d.i32(0)
                Ppt.PROG_TAGS -> tagged(d)?.child(Ppt.STYLE_TEXT_9)?.let { numberings = PptStyles.numberings(it) }
            }
        }
        return PptShape(id, type, flags, values, arrays, anchor, bounds, placement, embedded, textbox, numberings)
    }

    /** A table of properties: the values, and after them the longer ones in the same order. */
    private fun options(r: Record, values: HashMap<Int, Int>, arrays: HashMap<Int, Pair<Int, Record>>) {
        val count = minOf(r.instance, r.length / 6)
        var data = 6 * count
        for (i in 0 until count) {
            val name = r.u16(6 * i)
            val value = r.i32(6 * i + 2)
            val id = name and 0x3FFF
            values[id] = value
            if (name and 0x8000 == 0 || value < 0 || value > r.length - data) continue
            var size = value
            // Some programs don't count the six bytes at the head of a list into its length.
            if (id in LISTS && value > 0 && value == r.u16(data) * r.u16(data + 4).let { if (it == 0xFFF0) 4 else it }) size = minOf(value + 6, r.length - data)
            arrays[id] = data to r
            data += size
        }
    }

    /** The [number]th stored picture (from 1) as PNG, JPEG or BMP; null when it is of another kind or missing. */
    fun picture(number: Int): Slice? {
        val i = number - 1
        val offset = stored.getOrNull(i) ?: return null
        val record = inside[i] ?: pictureRecords?.at(offset) ?: return null
        // One or two sums of 16 bytes, then one byte, then the picture.
        val from = record.start + 16 * (1 + (record.instance and 1)) + 1
        val size = record.end - from
        if (size <= 0) return null
        val bytes = (if (i in inside) records else pictureRecords!!).bytes.data
        val key = (if (i in inside) 1L shl 40 else 0L) + from
        return when (record.type) {
            0xF01D, 0xF02A, 0xF01E -> slices.getOrPut(key) { Slice(bytes, from, size) }
            // Many entries can point at one bitmap: its copy is made once, and only so much is copied in all.
            0xF01F -> slices.getOrPut(key) {
                if (size > bitmapRoom) throw WordException("This presentation has too much in it to show on this phone.")
                bitmap(bytes, from, size)?.also { bitmapRoom -= size }
            }
            else -> null
        }
    }

    private val slices = HashMap<Long, Slice?>()
    private var bitmapRoom = 64 * 1024 * 1024

    /** A device-independent bitmap with the head a .bmp file has before it. */
    private fun bitmap(data: ByteArray, from: Int, size: Int): Slice? {
        if (size < 40) return null
        val b = Bytes(data)
        val head = b.i32(from)
        val bits = b.u16(from + 14)
        val used = b.i32(from + 32)
        if (head < 40 || head > size || bits !in setOf(1, 4, 8, 16, 24, 32)) return null
        val colors = if (used in 1..256) used else if (bits <= 8) 1 shl bits else 0
        val masks = if (b.i32(from + 16) == 3 && head == 40) 12 else 0
        val out = ByteArray(14 + size)
        fun put(at: Int, value: Int) { for (k in 0..3) out[at + k] = (value ushr (8 * k)).toByte() }
        out[0] = 'B'.code.toByte()
        out[1] = 'M'.code.toByte()
        put(2, out.size)
        put(10, 14 + head + 4 * colors + masks)
        data.copyInto(out, 14, from, from + size)
        return Slice(out)
    }

    companion object {
        /** Master units in a point. */
        const val UNITS = 8.0

        const val TOO_OLD = "This presentation was saved in the form of PowerPoint 95 or earlier, which PrintJet can't read. Open it in PowerPoint and save it as .pptx."
        const val LOCKED = "This presentation is locked with a password. Open it in PowerPoint, remove the password and try again."
        private const val DAMAGED = "This PowerPoint file is damaged and can't be opened."

        private const val ENCRYPTED = 0xF3D1C4DF.toInt()
        private const val DOC_INFO = 0x07D0
        private const val EX_OLE_ATOM = 0x0FC3
        private const val OUTLINE_PROPS = 0x0FAE
        private const val OUTLINE_PROPS_HEADER = 0x0FAF

        /** The properties that are lists, with a head of their own. */
        private val LISTS = setOf(0x145, 0x146, 0x151, 0x152, 0x155, 0x156, 0x157, 0x197, 0x1CF, 0x3A0, 0x383)

        private const val MAX_PARTS = 50_000
        private const val MAX_SHEETS = SlidePage.MAX_SLIDES
        private const val MAX_SHAPES = 30_000
        private const val MAX_PICTURES = 5000
        private const val MAX_LETTERS = 100_000
        private const val MAX_RECORDS_OF_TEXT = 5000
    }
}
