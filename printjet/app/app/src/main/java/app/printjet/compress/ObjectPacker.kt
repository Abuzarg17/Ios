package app.printjet.compress

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.zip.DeflaterOutputStream

/**
 * Packs a PDF's small objects together, as Word and LaTeX do (object streams, PDF 1.5). PdfBox
 * writes each of them out plainly, which in a long text takes more than its pictures save.
 * It reads only what PdfBox wrote: a table of all objects at the end, with nothing before it.
 */
internal object ObjectPacker {

    /** Writes [from] to [to], packed. Throws if it isn't as PdfBox writes it. [onStep] may stop it. */
    fun pack(from: File, to: File, onStep: () -> Unit = {}) = RandomAccessFile(from, "r").use { f ->
        val tail = f.text(maxOf(0, f.length() - 1024), f.length())
        val tableAt = checkNotNull(Regex("startxref\\s+(\\d+)").findAll(tail).lastOrNull()) { "no table" }.groupValues[1].toLong()
        val table = f.text(tableAt, f.length())
        check(table.startsWith("xref")) { "another kind of table" }
        val trailer = table.substringAfter("trailer")
        val places = placesOf(table.substringBefore("trailer"))
        val size = places.keys.max() + 1

        to.outputStream().buffered().use { out ->
            var at = 0L
            fun write(b: ByteArray, n: Int = b.size) { out.write(b, 0, n); at += n }
            // Each object's line in the new table: its kind, and where it is.
            val lines = HashMap<Int, Triple<Int, Long, Int>>()
            var next = size
            val small = mutableListOf<Pair<Int, ByteArray>>()

            fun stream(entries: String, data: ByteArray) {
                val packed = ByteArrayOutputStream().also { o -> DeflaterOutputStream(o).use { it.write(data) } }.toByteArray()
                lines[next] = Triple(1, at, 0)
                write("$next 0 obj\n<< $entries /Filter /FlateDecode /Length ${packed.size} >>\nstream\n".toByteArray())
                write(packed)
                write("\nendstream\nendobj\n".toByteArray())
                next++
            }

            fun together() {
                if (small.isEmpty()) return
                val head = StringBuilder()
                val bodies = ByteArrayOutputStream()
                small.forEachIndexed { i, (number, body) ->
                    lines[number] = Triple(2, next.toLong(), i)
                    head.append(number).append(' ').append(bodies.size()).append(' ')
                    bodies.write(body)
                    bodies.write('\n'.code)
                }
                stream("/Type /ObjStm /N ${small.size} /First ${head.length}", head.toString().toByteArray() + bodies.toByteArray())
                small.clear()
            }

            val order = places.entries.sortedBy { it.value.first }
            val buffer = ByteArray(64 * 1024)
            // The first lines, which say that it is a PDF.
            f.seek(0)
            write(ByteArray(order.first().value.first.toInt()).also(f::readFully))
            order.forEachIndexed { i, (number, place) ->
                onStep()
                val (start, generation) = place
                val end = order.getOrNull(i + 1)?.value?.first ?: tableAt
                val body = if (generation == 0 && end - start <= MAX_SMALL) bodyOf(f.text(start, end), number) else null
                if (body != null) {
                    small += number to body
                    if (small.size == TOGETHER) together()
                } else {
                    lines[number] = Triple(1, at, generation)
                    f.seek(start)
                    var left = end - start
                    while (left > 0) {
                        val n = minOf(left, buffer.size.toLong()).toInt()
                        f.readFully(buffer, 0, n)
                        write(buffer, n)
                        left -= n
                    }
                }
            }
            together()

            val start = at
            lines[next] = Triple(1, at, 0)
            val rows = ByteBuffer.allocate((next + 1) * ROW)
            for (n in 0..next) {
                val (kind, where, more) = lines[n] ?: Triple(0, 0L, if (n == 0) 65535 else 0)
                rows.put(kind.toByte()).putLong(where).putShort(more.toShort())
            }
            val kept = listOf("/Root\\s+\\d+\\s+\\d+\\s+R", "/Info\\s+\\d+\\s+\\d+\\s+R", "/ID\\s*\\[[^\\]]*\\]").mapNotNull { Regex(it).find(trailer)?.value }
            check(kept.firstOrNull()?.startsWith("/Root") == true) { "no root" }
            stream("/Type /XRef /Size ${next + 1} /W [1 8 2] ${kept.joinToString(" ")}", rows.array())
            write("startxref\n$start\n%%EOF\n".toByteArray())
        }
    }

    /** Where each object starts, and its generation. */
    private fun placesOf(table: String): Map<Int, Pair<Long, Int>> = buildMap {
        var number = 0
        for (line in table.lineSequence().drop(1)) {
            val p = line.trim().split(' ')
            if (p.size == 2) number = p[0].toInt()
            else if (p.size == 3) {
                if (p[2] == "n") put(number, p[0].toLong() to p[1].toInt())
                number++
            }
        }
    }

    /**
     * What stands between "7 0 obj" and "endobj", or null if it has to stay an object of its own:
     * a stream, and a number, which may be the length of one.
     */
    private fun bodyOf(text: String, number: Int): ByteArray? {
        val start = "$number 0 obj"
        check(text.startsWith(start)) { "object $number isn't where it should be" }
        val body = text.drop(start.length).trimEnd().also { check(it.endsWith("endobj")) { "object $number doesn't end" } }.dropLast(6).trim()
        return if (body.isEmpty() || body.endsWith("endstream") || body.all(Char::isDigit)) null else body.toByteArray(Charsets.ISO_8859_1)
    }

    private fun RandomAccessFile.text(from: Long, to: Long): String {
        seek(from)
        return String(ByteArray((to - from).toInt()).also(::readFully), Charsets.ISO_8859_1)
    }

    /** Objects in one stream: a reader unpacks all of them to get at one. */
    private const val TOGETHER = 100
    private const val MAX_SMALL = 1_000_000
    private const val ROW = 11
}
