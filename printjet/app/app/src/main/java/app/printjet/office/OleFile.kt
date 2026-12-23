package app.printjet.office

import app.printjet.word.WordException
import java.io.File

/** Numbers in old Office files: little-endian, at a place in the bytes. Outside of them everything is 0. */
internal class Bytes(val data: ByteArray) {
    val size get() = data.size
    fun u8(i: Int): Int = if (i in data.indices) data[i].toInt() and 0xFF else 0
    fun u16(i: Int): Int = u8(i) or (u8(i + 1) shl 8)
    fun s16(i: Int): Int = u16(i).toShort().toInt()
    fun i32(i: Int): Int = u16(i) or (u16(i + 2) shl 16)
    fun f64(i: Int): Double = Double.fromBits((i32(i).toLong() and 0xFFFFFFFFL) or (i32(i + 4).toLong() shl 32))
    fun utf16(at: Int, count: Int): String = buildString { for (k in 0 until count.coerceIn(0, (size - at).coerceAtLeast(0) / 2)) append(u16(at + 2 * k).toChar()) }
}

/** An OLE compound file (.doc and .xls until 2003, newer files with a password): a small file system in a file. */
internal class OleFile(file: File) {

    private val bytes: Bytes
    private val sector: Int
    private val fat: IntArray
    private val miniFat: IntArray
    private val mini: Bytes
    private val cutoff: Int
    private class Entry(val start: Int, val size: Int)
    private val entries = HashMap<String, Entry>()

    init {
        if (file.length() > MAX) throw WordException("This file is too big to open here (over ${MAX / 1024 / 1024} MB).")
        bytes = Bytes(file.readBytes())
        val shift = bytes.u16(0x1E)
        if (shift != 9 && shift != 12) damaged()
        sector = 1 shl shift
        cutoff = bytes.i32(0x38)
        val fatSectors = ArrayList<Int>()
        for (i in 0 until 109) bytes.i32(0x4C + 4 * i).let { if (it >= 0) fatSectors += it }
        var next = bytes.i32(0x44)
        var steps = 0
        while (next >= 0 && steps++ < bytes.size / sector) {
            for (i in 0 until sector / 4 - 1) bytes.i32(at(next) + 4 * i).let { if (it >= 0) fatSectors += it }
            next = bytes.i32(at(next) + sector - 4)
        }
        val per = sector / 4
        if (fatSectors.size > bytes.size / sector + 1) damaged()
        fat = IntArray(fatSectors.size * per) { bytes.i32(at(fatSectors[it / per]) + 4 * (it % per)) }
        val directory = Bytes(chain(bytes.i32(0x30), fat, bytes, sector, Int.MAX_VALUE) { at(it) })
        miniFat = Bytes(chain(bytes.i32(0x3C), fat, bytes, sector, Int.MAX_VALUE) { at(it) }).let { m -> IntArray(m.size / 4) { m.i32(4 * it) } }
        var root = Entry(-2, 0)
        // Only what stands at the top: a file put into another one has a folder with streams of its own.
        // One folder is looked into as well: where PowerPoint keeps a second form of a presentation.
        val open = ArrayDeque<Int>()
        val seen = HashSet<Int>()
        var second = -1
        for (i in 0 until directory.size / 128) if (directory.u8(128 * i + 66) == 5) {
            root = Entry(directory.i32(128 * i + 116), directory.i32(128 * i + 120))
            open += directory.i32(128 * i + 76)
            break
        }
        var folder = ""
        while (open.isNotEmpty()) {
            val i = open.removeLast()
            if (i >= 0 && i < directory.size / 128 && seen.add(i)) {
                val e = 128 * i
                val name = directory.utf16(e, (directory.u16(e + 64) / 2 - 1).coerceIn(0, 31))
                if (directory.u8(e + 66) == 2) entries.putIfAbsent(folder + name.lowercase(), Entry(directory.i32(e + 116), directory.i32(e + 120)))
                if (folder.isEmpty() && directory.u8(e + 66) == 1 && name.equals(SECOND, ignoreCase = true)) second = directory.i32(e + 76)
                open += directory.i32(e + 68)
                open += directory.i32(e + 72)
            }
            if (open.isEmpty() && second >= 0) {
                folder = SECOND.lowercase() + "/"
                open += second
                second = -1
            }
        }
        mini = Bytes(chain(root.start, fat, bytes, sector, root.size) { at(it) })
    }

    private fun at(n: Int): Int = if (n < 0 || n >= bytes.size / sector) damaged() else (n + 1) * sector

    /** The sectors from [start] on, joined. A chain that runs in a circle ends when it is longer than the file. */
    private fun chain(start: Int, table: IntArray, from: Bytes, step: Int, size: Int, place: (Int) -> Int): ByteArray {
        // Counted first, so that a big stream is held once and not twice while it grows.
        var length = 0
        var n = start
        while (n >= 0 && n < table.size && length < size) {
            if (length > from.size) damaged()
            val p = place(n)
            if (p >= from.size) break
            length += minOf(step, from.size - p)
            n = table[n]
        }
        val out = ByteArray(length.coerceIn(0, maxOf(size, 0)))
        var at = 0
        n = start
        while (at < out.size) {
            val p = place(n)
            val count = minOf(step, from.size - p, out.size - at)
            from.data.copyInto(out, at, p, p + count)
            at += count
            n = table[n]
        }
        return out
    }

    /** Streams are found whichever way their names are written: some programs use capitals only. */
    operator fun contains(name: String) = name.lowercase() in entries

    fun stream(name: String): Bytes? {
        val e = entries[name.lowercase()] ?: return null
        return Bytes(
            if (e.size < cutoff) chain(e.start, miniFat, mini, 64, e.size) { it * 64 }
            else chain(e.start, fat, bytes, sector, e.size) { at(it) }
        )
    }

    companion object {
        private const val MAX = 64L * 1024 * 1024
        private const val SECOND = "PP97_DUALSTORAGE"
        fun damaged(): Nothing = throw WordException("This file is damaged and can't be opened.")
    }
}
