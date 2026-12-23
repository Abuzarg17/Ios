package app.printjet.count

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import app.printjet.ai.AiException
import app.printjet.ai.AiPicture
import app.printjet.ai.AiPictures
import app.printjet.ai.Attachment
import app.printjet.ai.Claude
import app.printjet.scan.ScanPage
import java.io.File
import java.io.FileOutputStream
import java.util.Collections
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** The photo, upright, as PrintJet's own JPEG. Every position in this part of PrintJet is in its pixels. */
data class Photo(val file: File, val width: Int, val height: Int) {
    val area get() = Rect(0f, 0f, width.toFloat(), height.toFloat())
}

/** A piece of the photo looked at alone: what is centred in [own] counts; [seen] is sent, [margin] more all round. */
internal data class Tile(val own: Rect, val seen: Rect, val margin: Size)

/** What was found in a piece. [near]: boxes whose edges differ by no more than this are the same thing. */
internal class Found(val boxes: List<Rect>, val margin: Size, val near: Float)

/**
 * Finds things in a photo with the AI. More than [MANY] at once, or an answer that was cut off,
 * are counted in overlapping pieces of the photo, each of which the AI sees larger.
 * Pictures made for the AI go into [dir] and are deleted when it has answered.
 */
class Counter(private val dir: File) {

    /** How many pieces are asked about at the same time. */
    internal var together = 4

    private val running = Collections.synchronizedSet(HashSet<Claude>())

    /** Counting one piece of the photo failed, so there is no total. */
    @Volatile
    private var failed = false

    /** What is being asked now, to be stopped off the main thread. */
    fun running(): List<Claude> = synchronized(running) { running.toList() }

    /** The borders of the object at [at], or null if there is none. */
    suspend fun borders(photo: Photo, at: Offset): Rect? = withPictures { folder ->
        failed = false
        val sent = AiPictures.of(ScanPage("photo", photo.file), folder)
        val x = (at.x * sent.width / photo.width).roundToInt()
        val y = (at.y * sent.height / photo.height).roundToInt()
        val answer = ask(
            "The picture is ${sent.width} x ${sent.height} pixels. The user tapped it at [$x, $y] to point out one thing, as an example of what they want to count. " +
                "Give the box around that one thing as [left, top, right, bottom], in whole pixels of the picture, close around all of it. " +
                "In a pile, a stack or a pack, take the single piece at that point, not the whole pile. " +
                "Null if there is only background at that point.",
            listOf(sent.attachment),
            objectSchema(JSONObject().put("box", JSONObject().put("anyOf", JSONArray().put(BOX).put(JSONObject().put("type", "null")))))
        )
        answer.optJSONArray("box")?.let(::box)?.let { onPhoto(it, sent, photo.area) }?.let { clean(listOf(it), photo.area).firstOrNull() }
    }

    /**
     * Every thing in the photo of this [kind] or, for OTHER, like the one in [example]; [words]
     * narrow it down, for example to a colour. From top to bottom. [onPart] tells how many pieces
     * are done, once there are any.
     */
    suspend fun count(photo: Photo, kind: CountKind, example: Rect?, words: String? = null, onPart: (done: Int, of: Int) -> Unit = { _, _ -> }): List<Rect> = withPictures { folder ->
        val full = Full(photo)
        val sample = example?.let { sampleOf(full.cut(it.intersect(photo.area)), folder) }
        // Most photos don't need it again.
        full.close()
        val gate = Semaphore(together)
        val progress = Progress(onPart)
        failed = false
        // The example tells how large the things are; others may turn out to be larger.
        val overlap = Overlap(example?.let { Size(it.width * 0.6f, it.height * 0.6f) } ?: Size.Zero)

        suspend fun look(tile: Tile, last: Boolean): Look {
            val whole = tile.seen == photo.area
            val sent = if (whole) AiPictures.of(ScanPage("photo", photo.file), folder) else pieceOf(full.cut(tile.seen), folder)
            val prompt = prompt(sent, kind, example.takeIf { whole }?.let { inPicture(it, sent, photo.area) }, words, whole, offerMany = !last)
            val answer = try {
                ask(prompt, listOfNotNull(sent.attachment, sample), COUNT)
            } catch (e: AiException) {
                if (e.tooLong) return Look.TooMany
                throw e
            }
            val given = answer.optJSONArray("boxes")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONArray(it)?.let(::box) } }.orEmpty()
            // With no boxes it isn't an empty piece, even if there is no smaller one to ask about.
            if (answer.optBoolean("many") && (!last || given.isEmpty()) || given.size > MANY && !last) return Look.TooMany
            val pixel = max(tile.seen.width / sent.width, tile.seen.height / sent.height)
            val boxes = clean(given.map { onPhoto(it, sent, tile.seen) }, tile.seen, SAME * pixel)
            val (cut, complete) = boxes.partition { tile.cuts(it, photo.area, CUT * pixel) }
            cut.mapNotNull { tile.wider(it, photo.area, CUT * pixel) }.ifEmpty { null }?.let {
                overlap.atLeast(it)
                return Look.TooNarrow
            }
            return Look.Seen(Found(complete.filter { tile.owns(it) }, tile.margin, SAME_AT_SEAM * pixel))
        }

        /** What is in [tile], or null if something in it is so long that it has to be seen with more around it. */
        suspend fun all(tile: Tile, depth: Int): List<Found>? {
            val last = depth == DEPTH
            // Told before the gate opens: the next piece would still ask.
            when (val l = gate.withPermit { orStopTheOthers { look(tile, last) } }) {
                is Look.Seen -> return listOf(l.found).also { progress.done() }
                Look.TooNarrow -> return null.also { progress.done() }
                Look.TooMany -> if (last) throw AiException("There are too many things in this photo to count at once. Photograph them in parts.")
            }
            var before = 1
            while (true) {
                val pieces = tiles(tile.own, photo.area, overlap.size)
                progress.split(pieces.size - before)
                before = 0
                val found = coroutineScope { pieces.map { async { orStopTheOthers { all(it, depth + 1) } } }.awaitAll() }
                if (null !in found) return found.filterNotNull().flatten()
            }
        }
        try {
            inOrder(join(checkNotNull(all(Tile(photo.area, photo.area, Size.Zero), 0))))
        } finally {
            full.close()
        }
    }

    /** If counting a piece fails, for whatever reason, the answers about the others are of no use any more: nobody waits for them. */
    private suspend fun <T> orStopTheOthers(piece: suspend () -> T): T = try {
        piece()
    } catch (e: Throwable) {
        if (e !is CancellationException) {
            failed = true
            running().forEach(Claude::stop)
        }
        throw e
    }

    private suspend fun ask(prompt: String, files: List<Attachment>, schema: JSONObject): JSONObject {
        val claude = Claude.create()
        running += claude
        try {
            if (failed) throw CancellationException("another piece failed")
            return withContext(Dispatchers.IO) { claude.extract(prompt, files, schema) } ?: throw CancellationException("stopped")
        } finally {
            running -= claude
        }
    }

    private suspend fun <T> withPictures(block: suspend (File) -> T): T = withContext(Dispatchers.IO) {
        dir.mkdirs()
        val folder = File.createTempFile("count", "", dir).apply { delete(); mkdirs() }
        try {
            block(folder)
        } finally {
            folder.deleteRecursively()
        }
    }

    /** The whole photo, read when a piece of it is needed and kept until [close]. */
    private class Full(private val photo: Photo) {
        private var bitmap: Bitmap? = null

        /** A copy of what is in [area]. */
        @Synchronized
        fun cut(area: Rect): Bitmap {
            val b = bitmap ?: checkNotNull(BitmapFactory.decodeFile(photo.file.path)) { "The photo can't be read." }.also { bitmap = it }
            val x = area.left.toInt().coerceIn(0, b.width - 1)
            val y = area.top.toInt().coerceIn(0, b.height - 1)
            val piece = Bitmap.createBitmap(b, x, y, (area.right.roundToInt() - x).coerceIn(1, b.width - x), (area.bottom.roundToInt() - y).coerceIn(1, b.height - y))
            // All of it comes back as itself.
            return if (piece === b) b.copy(Bitmap.Config.ARGB_8888, false) else piece
        }

        @Synchronized
        fun close() {
            bitmap?.recycle()
            bitmap = null
        }
    }

    private sealed interface Look {
        class Seen(val found: Found) : Look
        data object TooMany : Look
        data object TooNarrow : Look
    }

    /** How far the pieces reach over their borders at least, so that nothing is too long for all of them. */
    private class Overlap(size: Size) {
        var size = size
            @Synchronized get
            private set

        @Synchronized
        fun atLeast(sizes: List<Size>) {
            size = Size(max(size.width, sizes.maxOf { it.width }), max(size.height, sizes.maxOf { it.height }))
        }
    }

    private class Progress(private val tell: (Int, Int) -> Unit) {
        private var done = 0
        private var of = 1

        @Synchronized
        fun split(more: Int) {
            of += more
            tell(done, of)
        }

        @Synchronized
        fun done() {
            done++
            if (of > 1) tell(done, of)
        }
    }

    companion object {
        /** More than this is counted in pieces: the AI gets less exact with long lists. */
        internal const val MANY = 100

        /** The photo can be divided twice, into up to 16 pieces. */
        private const val DEPTH = 2

        /**
         * Two boxes in one answer are one thing named twice if none of their edges differ by more
         * than this many pixels of the picture that was sent. What they share says nothing: the
         * boxes of slanting pencils side by side are nearly all the same.
         */
        private const val SAME = 4f

        /** The same for boxes from two pieces of the photo, which never agree to the pixel. */
        private const val SAME_AT_SEAM = 8f

        /** A box that ends so near to a piece's inner edge, in the same pixels, is cut off by it. */
        private const val CUT = 8f

        private const val SAMPLE_EDGE = 400

        private val BOX = JSONObject().put("type", "array").put("items", JSONObject().put("type", "integer"))

        private fun objectSchema(properties: JSONObject) = JSONObject().put("type", "object").put("properties", properties)
            .put("required", JSONArray(properties.keys().asSequence().toList())).put("additionalProperties", false)

        internal val COUNT = objectSchema(
            JSONObject().put("many", JSONObject().put("type", "boolean")).put("boxes", JSONObject().put("type", "array").put("items", BOX))
        )

        internal fun prompt(sent: AiPicture, kind: CountKind, example: List<Int>?, words: String?, whole: Boolean, offerMany: Boolean): String = buildString {
            append(if (whole) "The first picture is a photo" else "The first picture is a part of a larger photo")
            append(", ${sent.width} x ${sent.height} pixels. ")
            if (kind == CountKind.OTHER) {
                append("The second picture shows one example, enlarged. ")
                if (example != null) append("In the photo it is at $example. ")
                append("Find every object of the same kind as the example in the first picture${if (whole) ", the example included" else ""}. ")
                append("What the object is and its shape make the kind, never its colour: the same object in another colour, size, turn or light counts too, an object of another shape doesn't. ")
            } else append("Find every ${kind.things}. ")
            if (words != null) append("Of these, count only those that fit the user's words: “$words”. The words only narrow it down: something of another kind doesn't count, even if they fit it. ")
            append("Give a box for each as [left, top, right, bottom], in whole pixels of the first picture, close around what can be seen of it. ")
            append("Go through the picture from top to bottom, row by row. One object gets one box: leave none out and give none twice. ")
            append("Objects partly hidden, or cut off by the picture's edge, count too when it is clear what they are. ")
            append("Reflections, shadows and printed pictures of them don't count. No boxes if there are none. ")
            append(if (offerMany) "If there are more than $MANY, set many to true and give no boxes: they are then counted in smaller parts. Otherwise many is false." else "Set many to false and give every box, however many there are.")
        }

        /** Two numbers for each corner, in any order; null for anything else. */
        private fun box(a: JSONArray): Rect? {
            if (a.length() != 4) return null
            val n = (0..3).map { a.optDouble(it).toFloat() }
            if (n.any { it.isNaN() }) return null
            return Rect(min(n[0], n[2]), min(n[1], n[3]), max(n[0], n[2]), max(n[1], n[3]))
        }

        private fun onPhoto(box: Rect, sent: AiPicture, seen: Rect): Rect {
            val x = seen.width / sent.width
            val y = seen.height / sent.height
            return Rect(seen.left + box.left * x, seen.top + box.top * y, seen.left + box.right * x, seen.top + box.bottom * y)
        }

        private fun inPicture(box: Rect, sent: AiPicture, seen: Rect): List<Int> {
            val x = sent.width / seen.width
            val y = sent.height / seen.height
            return listOf(box.left * x, box.top * y, box.right * x, box.bottom * y).map { it.roundToInt() }
        }

        /** What of [boxes] lies in [area], without empty ones and those given twice. */
        internal fun clean(boxes: List<Rect>, area: Rect, same: Float = SAME): List<Rect> {
            val kept = ArrayList<Rect>()
            for (b in boxes) {
                if (!b.overlaps(area)) continue
                val on = b.intersect(area)
                if (on.width >= 1f && on.height >= 1f && kept.none { apart(it, on) <= same }) kept += on
            }
            return kept
        }

        /**
         * The boxes of all pieces together; what two pieces both found stands once. The most
         * alike are paired first, and each only once: beside a seam two pieces see the same row
         * of things, and one may lie nearly where the next one does.
         */
        internal fun join(pieces: List<Found>): List<Rect> {
            class Mark(val box: Rect, val margin: Size, val near: Float)
            val all = ArrayList<Mark>()
            for (piece in pieces) {
                val pairs = ArrayList<Triple<Float, Mark, Rect>>()
                for (b in piece.boxes) for (m in all) {
                    val apart = apart(m.box, b)
                    // Two pieces' own things, not seen by the other, are farther apart than half the overlap's margin.
                    val most = min(min(m.margin.width, m.margin.height), min(piece.margin.width, piece.margin.height)) / 2
                    if (apart <= max(m.near, piece.near) || apart < most && shared(m.box, b) > 0.5f) pairs += Triple(apart, m, b)
                }
                val paired = HashSet<Any>()
                val known = HashSet<Rect>()
                for ((_, m, b) in pairs.sortedBy { it.first }) if (m !in paired && b !in known) {
                    paired += m
                    known += b
                }
                all += piece.boxes.filter { it !in known }.map { Mark(it, piece.margin, piece.near) }
            }
            return all.map { it.box }
        }

        /** The most that an edge of one box is away from the other's. */
        private fun apart(a: Rect, b: Rect) = maxOf(abs(a.left - b.left), abs(a.top - b.top), abs(a.right - b.right), abs(a.bottom - b.bottom))

        /** What two boxes have in common, as a part of what they cover together. */
        private fun shared(a: Rect, b: Rect): Float {
            if (!a.overlaps(b)) return 0f
            val both = a.intersect(b).let { it.width * it.height }
            return both / (a.width * a.height + b.width * b.height - both)
        }

        /**
         * Numbers run row by row from the top, and in a row from left to right. Two boxes are in one row if their
         * middles are at most half the height of the smaller one apart.
         */
        internal fun inOrder(boxes: List<Rect>): List<Rect> {
            var left = boxes.sortedWith(compareBy({ it.center.y }, { it.left }))
            return buildList {
                while (left.isNotEmpty()) {
                    val first = left.first()
                    val (row, below) = left.partition { it.center.y - first.center.y <= minOf(it.height, first.height) / 2 }
                    addAll(row.sortedWith(compareBy({ it.left }, { it.center.y })))
                    left = below
                }
            }
        }

        /**
         * [area] in four pieces: two by two or four in a row, whatever makes them smallest. Each
         * is seen with enough around it that whatever is centred in it can be seen whole:
         * [least], or more.
         */
        internal fun tiles(area: Rect, photo: Rect, least: Size): List<Tile> = listOf(2, 4, 1).map { across ->
            val down = 4 / across
            val w = area.width / across
            val h = area.height / down
            val some = min(max(w, h), 2 * min(w, h)) * 0.12f
            val margin = Size(max(some, least.width), max(some, least.height))
            (0 until down).flatMap { y ->
                (0 until across).map { x ->
                    val own = Rect(area.left + x * w, area.top + y * h, area.left + (x + 1) * w, area.top + (y + 1) * h)
                    // Whole pixels: that is what can be cut out.
                    val seen = Rect(own.left - margin.width, own.top - margin.height, own.right + margin.width, own.bottom + margin.height).intersect(photo)
                        .let { Rect(it.left.toInt().toFloat(), it.top.toInt().toFloat(), it.right.roundToInt().toFloat(), it.bottom.roundToInt().toFloat()) }
                    Tile(own, seen, margin)
                }
            }
        }.minBy { t -> t.sumOf { (it.seen.width * it.seen.height).toDouble() } }

        /** A little over the seam too: two pieces don't see the middle of one thing at the same pixel, and join takes the doubles out. */
        private fun Tile.owns(box: Rect) = box.center.let {
            it.x >= own.left - margin.width / 4 && it.x <= own.right + margin.width / 4 && it.y >= own.top - margin.height / 4 && it.y <= own.bottom + margin.height / 4
        }

        /** Whether [box] goes on beyond what is seen; not at the photo's own edge. */
        private fun Tile.cuts(box: Rect, photo: Rect, near: Float) =
            seen.left > photo.left && box.left - seen.left <= near || seen.top > photo.top && box.top - seen.top <= near ||
                seen.right < photo.right && seen.right - box.right <= near || seen.bottom < photo.bottom && seen.bottom - box.bottom <= near

        /**
         * How far this piece has to reach over its borders to see the thing in [box], which is cut
         * off, as a whole; null if its middle belongs to another piece, which sees it whole or says this itself.
         */
        private fun Tile.wider(box: Rect, photo: Rect, near: Float): Size? {
            /** One direction: what is seen of the thing, of the piece, what is the piece's own, and the photo. */
            fun more(from: Float, to: Float, start: Float, end: Float, first: Float, last: Float, begins: Float, ends: Float, margin: Float): Float {
                val before = start > begins && from - start <= near
                val after = end < ends && end - to <= near
                return when {
                    before && after -> to - from
                    after && from <= last - margin + near -> to - from - margin
                    before && to >= first + margin - near -> to - from - margin
                    else -> 0f
                    // At least a good deal more than now, so that a careless answer doesn't make this go on for long.
                }.let { if (it > 0f) max(it * 1.05f + 2 * near, margin * 1.4f) else 0f }
            }
            if (!box.overlaps(own)) return null
            val x = more(box.left, box.right, seen.left, seen.right, own.left, own.right, photo.left, photo.right, margin.width)
            val y = more(box.top, box.bottom, seen.top, seen.bottom, own.top, own.bottom, photo.top, photo.bottom, margin.height)
            return if (x > 0f || y > 0f) Size(x, y) else null
        }

        private fun pieceOf(piece: Bitmap, folder: File): AiPicture {
            val f = File.createTempFile("piece", ".jpg", folder)
            write(piece, f)
            return AiPictures.of(ScanPage("piece", f), folder)
        }

        /** The example by itself, large enough to look at. */
        private fun sampleOf(example: Bitmap, folder: File): Attachment {
            val k = SAMPLE_EDGE / max(example.width, example.height).toFloat()
            val b = Bitmap.createScaledBitmap(example, max(1, (example.width * k).roundToInt()), max(1, (example.height * k).roundToInt()), true)
            if (b !== example) example.recycle()
            return Attachment(File.createTempFile("example", ".jpg", folder).also { write(b, it) }, "image/jpeg")
        }

        private fun write(b: Bitmap, to: File) {
            // On a full phone it doesn't throw, it only says so: what is missing in the picture would be missing in the total.
            check(FileOutputStream(to).use { b.compress(Bitmap.CompressFormat.JPEG, 92, it) }) { "The photo couldn't be prepared. The phone may be full." }
            b.recycle()
        }
    }
}
