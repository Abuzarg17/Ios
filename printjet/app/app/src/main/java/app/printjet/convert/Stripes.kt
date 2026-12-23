package app.printjet.convert

/**
 * Where the columns of a table part, while it grows line by line: at the stripes that (nearly) no
 * line crosses. A page can have thousands of lines, so what is known of those before is kept.
 */
internal class Stripes {
    private val split = ArrayList<Row>()
    private val single = ArrayList<Row>()

    /** Where pieces begin (1) and end (-1), from left to right. */
    private var places = FloatArray(64)
    private var changes = IntArray(64)
    private var count = 0
    private val sizes = ArrayList<Float>()

    private var cuts = emptyList<Float>()
    private var filled = 0
    private var crossed = false

    fun add(rows: List<Row>) {
        for (r in rows) {
            if (r.pieces.size == 1) {
                single += r
                crossed = crossed || crosses(r, cuts)
                continue
            }
            split += r
            filled += cells(r)
            for (p in r.pieces) {
                put(p.left, 1)
                put(p.right, -1)
            }
            sizes.add(sizes.binarySearch(r.size).let { if (it < 0) -it - 1 else it }, r.size)
        }
    }

    private fun put(x: Float, change: Int) {
        if (count == places.size) {
            places = places.copyOf(2 * count)
            changes = changes.copyOf(2 * count)
        }
        var low = 0
        var high = count
        while (low < high) {
            val mid = (low + high) / 2
            if (places[mid] < x || places[mid] == x && changes[mid] >= change) low = mid + 1 else high = mid
        }
        places.copyInto(places, low + 1, low, count)
        changes.copyInto(changes, low + 1, low, count)
        places[low] = x
        changes[low] = change
        count++
    }

    /** The middles of the stripes between the columns, or null if the lines so far don't stand in any. */
    fun cuts(): List<Float>? {
        val now = stripes()
        if (now != cuts) {
            cuts = now
            filled = split.sumOf(::cells)
            crossed = single.any { crosses(it, cuts) }
        }
        val columns = cuts.size + 1
        if (columns < 2 || split.size < (if (columns == 2) 3 else 2)) return null
        // Every column in use, and most cells filled: otherwise it is only text with gaps. And a line across the columns isn't in a cell.
        return cuts.takeIf { filled >= 0.6f * columns * split.size && !crossed }
    }

    private fun stripes(): List<Float> {
        if (split.isEmpty()) return emptyList()
        val size = sizes[sizes.size / 2]
        val left = places[0]
        val right = places[count - 1]
        // A long title in the head of a table may cross a stripe.
        val allowed = split.size / 8
        val out = ArrayList<Float>()
        var open = 0
        var free = Float.NaN
        for (i in 0 until count) {
            val before = open
            open += changes[i]
            if (before > allowed && open <= allowed) free = places[i]
            else if (before <= allowed && open > allowed && !free.isNaN()) {
                if (places[i] - free >= 0.6f * size && free > left && places[i] < right) out += (free + places[i]) / 2
                free = Float.NaN
            }
        }
        return out
    }

    private fun cells(row: Row) = row.pieces.map { columnOf(it, cuts) }.distinct().size

    companion object {
        fun crosses(row: Row, cuts: List<Float>) = cuts.any { row.left < it && row.right > it }

        fun columnOf(p: Piece, cuts: List<Float>): Int = cuts.count { it < (p.left + minOf(p.right, p.left + 1f)) / 2 }
    }
}
