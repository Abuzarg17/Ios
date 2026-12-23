package app.printjet.office

/**
 * The records of an old PowerPoint file ([MS-PPT]) and of the drawings in it ([MS-ODRAW]). Every
 * length and number in the file may be wrong: all are read through [Record], which never leaves
 * its own bytes, and all records that are walked over count against one budget, so that no file
 * can keep the reader busy for ever.
 */
internal class Records(val bytes: Bytes, private var budget: Int = BUDGET) {

    /** The record that begins at [at] and ends by [end]; null when there is no room for one. */
    fun at(at: Int, end: Int = bytes.size): Record? {
        if (at < 0 || end > bytes.size || at > end - HEAD) return null
        if (--budget < 0) OleFile.damaged()
        val length = bytes.i32(at + 4)
        val room = end - at - HEAD
        return Record(this, at, bytes.u16(at) and 15, bytes.u16(at) ushr 4, bytes.u16(at + 2), if (length < 0 || length > room) room else length)
    }

    /** The records one after the other from [from] to [end]. */
    fun between(from: Int, end: Int): Sequence<Record> = generateSequence(at(from, end)) { at(it.end, end) }

    companion object {
        const val HEAD = 8
        private const val BUDGET = 2_000_000
    }
}

/** One record: [length] bytes after a head of eight. Places are counted from the first of them; outside them everything is 0. */
internal class Record(private val all: Records, val at: Int, private val version: Int, /** recInstance */ val instance: Int, val type: Int, val length: Int) {

    val start get() = at + Records.HEAD
    val end get() = start + length
    val isContainer get() = version == 15

    /** The same record read as one that holds records. */
    fun asContainer() = Record(all, at, 15, instance, type, length)

    private fun has(i: Int, size: Int) = i >= 0 && i <= length - size

    fun u8(i: Int): Int = if (has(i, 1)) all.bytes.u8(start + i) else 0
    fun u16(i: Int): Int = if (has(i, 2)) all.bytes.u16(start + i) else 0
    fun s16(i: Int): Int = u16(i).toShort().toInt()
    fun i32(i: Int): Int = if (has(i, 4)) all.bytes.i32(start + i) else 0

    /** At most [count] letters of two bytes from [i] on. */
    fun utf16(i: Int = 0, count: Int = length / 2): String = if (i < 0 || i >= length) "" else all.bytes.utf16(start + i, count.coerceIn(0, (length - i) / 2))

    /** At most [count] letters of one byte each (those of two bytes without their high one). */
    fun latin(i: Int = 0, count: Int = length): String = if (i < 0 || i >= length) "" else String(all.bytes.data, start + i, count.coerceIn(0, length - i), Charsets.ISO_8859_1)

    /** A string record of the kind "CString". */
    val text: String get() = utf16().substringBefore('\u0000')

    val children: Sequence<Record> get() = if (isContainer) all.between(start, end) else emptySequence()

    fun child(type: Int, instance: Int? = null): Record? = children.firstOrNull { it.type == type && (instance == null || it.instance == instance) }

    fun children(type: Int): Sequence<Record> = children.filter { it.type == type }
}

/** Numbers one after the other from a record; past its end they are 0 and [isOver] says so. */
internal class Cursor(private val record: Record, var at: Int = 0) {
    val isOver get() = at >= record.length
    fun u16(): Int = record.u16(at).also { at += 2 }
    fun s16(): Int = u16().toShort().toInt()
    fun i32(): Int = record.i32(at).also { at += 4 }
    fun skip(n: Int) {
        at = (at.toLong() + n.coerceAtLeast(0)).coerceAtMost(record.length.toLong()).toInt()
    }
}

/** The numbers of the kinds of records that are read. */
internal object Ppt {
    const val DOCUMENT = 0x03E8
    const val DOCUMENT_ATOM = 0x03E9
    const val SLIDE = 0x03EE
    const val SLIDE_ATOM = 0x03EF
    const val ENVIRONMENT = 0x03F2
    const val SLIDE_PERSIST = 0x03F3
    const val MAIN_MASTER = 0x03F8
    const val EX_OBJ_LIST = 0x0409
    const val DRAWING_GROUP = 0x040B
    const val DRAWING = 0x040C
    const val FONTS = 0x07D5
    const val COLOR_SCHEME = 0x07F0
    const val EX_OBJ_REF = 0x0BC1
    const val PLACEHOLDER = 0x0BC3
    const val OUTLINE_REF = 0x0F9E
    const val TEXT_HEADER = 0x0F9F
    const val TEXT_CHARS = 0x0FA0
    const val STYLE_TEXT = 0x0FA1
    const val MASTER_STYLE = 0x0FA3
    const val DEFAULT_LETTERS = 0x0FA4
    const val DEFAULT_PARAGRAPH = 0x0FA5
    const val RULER = 0x0FA6
    const val TEXT_BYTES = 0x0FA8
    const val STYLE_TEXT_9 = 0x0FAC
    const val FONT = 0x0FB7
    const val STRING = 0x0FBA
    const val EMBEDDED_OBJECT = 0x0FCC
    const val HYPERLINK_ATOM = 0x0FD3
    const val HYPERLINK = 0x0FD7
    const val SLIDE_NUMBER = 0x0FD8
    const val HEADERS = 0x0FD9
    const val HEADERS_ATOM = 0x0FDA
    const val TEXT_LINK = 0x0FDF
    const val SLIDE_LIST = 0x0FF0
    const val INTERACTIVE = 0x0FF2
    const val INTERACTIVE_ATOM = 0x0FF3
    const val USER_EDIT = 0x0FF5
    const val CURRENT_USER = 0x0FF6
    const val DATE = 0x0FF7
    const val TODAY = 0x0FF8
    const val HEADER_TEXT = 0x0FF9
    const val FOOTER_TEXT = 0x0FFA
    const val PROG_TAGS = 0x1388
    const val PROG_BINARY_TAG = 0x138A
    const val BINARY_DATA = 0x138B
    const val PERSIST_DIRECTORY = 0x1772

    // The drawings
    const val DGG = 0xF000
    const val BSTORE = 0xF001
    const val DG = 0xF002
    const val GROUP = 0xF003
    const val SHAPE = 0xF004
    const val BSE = 0xF007
    const val GROUP_BOUNDS = 0xF009
    const val FSP = 0xF00A
    const val OPTIONS = 0xF00B
    const val TEXTBOX = 0xF00D
    const val CHILD_ANCHOR = 0xF00F
    const val CLIENT_ANCHOR = 0xF010
    const val CLIENT_DATA = 0xF011
    const val MORE_OPTIONS = 0xF121
    const val LAST_OPTIONS = 0xF122
}
