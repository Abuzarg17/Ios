package app.printjet.count

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.test.core.app.ApplicationProvider
import app.printjet.ai.AiException
import app.printjet.ai.Attachment
import app.printjet.ai.Claude
import app.printjet.ai.FakeClaude
import java.io.File
import java.io.FileOutputStream
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Finding things in a photo: what is asked, how the answers are cleaned, and counting dense photos in pieces. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class CounterTest {

    @get:Rule
    val ai = FakeClaude.Rule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val work = File(app.cacheDir, "count")
    private val counter = Counter(work)
    private val area = Rect(0f, 0f, 1000f, 800f)

    /** Dots of [r] pixels, dark on white. */
    private fun dots(w: Int, h: Int, r: Float, at: List<Offset>): Photo {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(Color.WHITE)
        at.forEach { c.drawCircle(it.x, it.y, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }) }
        val f = File(app.filesDir, "dots.jpg")
        FileOutputStream(f).use { b.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        return Photo(f, w, h)
    }

    /** Sees dark things in the picture it is sent, as they really are there: what the real AI should do. */
    private inner class Seeing(private val most: Int = Int.MAX_VALUE) : Claude(key = "test") {
        override fun extract(prompt: String, files: List<Attachment>, schema: JSONObject): JSONObject {
            val b = BitmapFactory.decodeFile(files.first().file.path)
            sent += prompt to files.size
            assertTrue("says its real size", "${b.width} x ${b.height} pixels" in prompt)
            val found = blobs(b)
            if (found.size > Counter.MANY && "set many to true" in prompt) return JSONObject().put("many", true).put("boxes", JSONArray())
            if (found.size > most) throw AiException("Too long.", tooLong = true)
            return JSONObject().put("many", false).put("boxes", JSONArray(found.map { JSONArray(it) }))
        }
    }

    private val sent: MutableList<Pair<String, Int>> = Collections.synchronizedList(mutableListOf())

    private fun blobs(b: Bitmap): List<List<Int>> {
        val w = b.width
        val px = IntArray(w * b.height).also { b.getPixels(it, 0, w, 0, 0, w, b.height) }
        val dark = BooleanArray(px.size) { Color.green(px[it]) < 128 }
        val stack = IntArray(px.size)
        val out = ArrayList<List<Int>>()
        for (start in dark.indices) if (dark[start]) {
            var l = w; var t = b.height; var r = 0; var d = 0
            var todo = 0
            fun see(i: Int) {
                if (!dark[i]) return
                dark[i] = false
                stack[todo++] = i
            }
            see(start)
            while (todo > 0) {
                val i = stack[--todo]
                val x = i % w; val y = i / w
                l = minOf(l, x); r = maxOf(r, x + 1); t = minOf(t, y); d = maxOf(d, y + 1)
                if (x > 0) see(i - 1)
                if (x < w - 1) see(i + 1)
                if (y > 0) see(i - w)
                if (y < b.height - 1) see(i + w)
            }
            if (r - l > 2 && d - t > 2) out += listOf(l, t, r, d)
        }
        return out
    }

    /**
     * [n] bars side by side, [pitch] apart from middle to middle, turned by [degrees] around the
     * middle of a photo of 4000 x 3000, and the box around each.
     */
    private fun bars(n: Int, long: Float, thick: Float, pitch: Float, degrees: Int, also: List<Rect> = emptyList()): Pair<Photo, List<Rect>> {
        val b = Bitmap.createBitmap(4000, 3000, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val black = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
        c.drawColor(Color.WHITE)
        val turn = Math.toRadians(degrees.toDouble())
        val boxes = (0 until n).map { i ->
            val off = (i - (n - 1) / 2f) * pitch
            c.save()
            c.rotate(degrees.toFloat(), 2000f, 1500f)
            c.drawRect(2000 - long / 2, 1500 + off - thick / 2, 2000 + long / 2, 1500 + off + thick / 2, black)
            c.restore()
            val x = (2000 - sin(turn) * off).toFloat()
            val y = (1500 + cos(turn) * off).toFloat()
            val w = (abs(cos(turn)) * long + abs(sin(turn)) * thick).toFloat() / 2
            val h = (abs(sin(turn)) * long + abs(cos(turn)) * thick).toFloat() / 2
            Rect(x - w, y - h, x + w, y + h)
        } + also
        also.forEach { c.drawRect(it.left, it.top, it.right, it.bottom, black) }
        assertTrue("the test draws them on the photo", boxes.all { it.left > 5 && it.top > 5 && it.right < 3995 && it.bottom < 2995 })
        val f = File(app.filesDir, "bars.jpg")
        FileOutputStream(f).use { b.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        b.recycle()
        return Photo(f, 4000, 3000) to boxes
    }

    /** One mark for each, around all of it. */
    private fun assertBoxes(what: String, things: List<Rect>, found: List<Rect>) {
        assertEquals(what, things.size, found.size)
        val left = found.toMutableList()
        for (t in things) {
            val m = left.minBy { maxOf(abs(it.left - t.left), abs(it.top - t.top), abs(it.right - t.right), abs(it.bottom - t.bottom)) }
            left -= m
            assertTrue("$what: $m around $t", abs(m.left - t.left) < 8 && abs(m.top - t.top) < 8 && abs(m.right - t.right) < 8 && abs(m.bottom - t.bottom) < 8)
        }
    }

    private fun assertFound(things: List<Offset>, r: Float, found: List<Rect>) {
        assertEquals(things.size, found.size)
        for (t in things) assertEquals("one mark at $t", 1, found.count { (it.center - t).getDistance() < 5 && it.width in r * 2 - 8..r * 2 + 8 })
    }

    @Test
    fun answersAreCleaned() {
        val a = Rect(10f, 10f, 60f, 60f)
        val given = listOf(
            a, Rect(12f, 11f, 61f, 60f), // the same again
            Rect(40f, 10f, 90f, 60f), // the next one, behind it
            Rect(20f, 20f, 30f, 30f), // a small one on it
            Rect(-100f, 10f, -20f, 60f), Rect(500f, 800f, 550f, 900f), // beside the photo
            Rect(100f, 100f, 100f, 160f), // empty
            Rect(950f, 700f, 1100f, 900f) // half outside
        )
        assertEquals(listOf(a, given[2], given[3], Rect(950f, 700f, 1000f, 800f)), Counter.clean(given, area))
    }

    @Test
    fun numbersRunFromTopToBottom() {
        val top = Rect(500f, 5f, 520f, 25f)
        val left = Rect(10f, 50f, 30f, 70f)
        val right = Rect(90f, 50f, 110f, 70f)
        assertEquals(listOf(top, left, right), Counter.inOrder(listOf(right, left, top)))
        // A row that isn't level, and one below it.
        fun box(x: Int, y: Int, size: Int = 100) = Rect(x.toFloat(), y.toFloat(), (x + size).toFloat(), (y + size).toFloat())
        val rows = listOf(box(0, 30), box(150, 10), box(300, 45), box(450, 0), box(0, 160), box(150, 130))
        assertEquals(rows, Counter.inOrder(rows.shuffled()))
        val beside = listOf(box(0, 0, 180), box(200, 60, 60), box(300, 60, 60))
        assertEquals("small ones beside a large one", beside, Counter.inOrder(beside.reversed()))
    }

    @Test
    fun piecesCoverThePhotoAndOverlap() {
        for ((photo, across) in listOf(area to 2, Rect(0f, 0f, 3000f, 1000f) to 4, Rect(0f, 0f, 500f, 2000f) to 1)) {
            val t = Counter.tiles(photo, photo, Size.Zero)
            assertEquals(4, t.size)
            assertEquals(across, t.map { it.own.left }.distinct().size)
            assertEquals("each place belongs to one", photo.width * photo.height, t.map { it.own.width * it.own.height }.sum(), 1f)
            for (p in t) assertTrue("$p", p.seen.left >= 0 && p.seen.right <= photo.width && p.seen.top >= 0 && p.seen.bottom <= photo.height)
        }
        val (first, second) = Counter.tiles(area, area, Size.Zero)
        assertEquals("long things lie whole in four rows", 1, Counter.tiles(area, area, Size(450f, 30f)).map { it.own.left }.distinct().size)
        assertEquals("12 % of 500 on both sides of the seam", 120f, first.seen.right - second.seen.left, 1f)
        assertEquals("more for large things", 360f, Counter.tiles(area, area, Size(180f, 180f)).let { it[0].seen.right - it[1].seen.left }, 1f)
    }

    @Test
    fun aKindIsAskedForWithoutAnExample() = runBlocking {
        val photo = dots(3000, 2000, 40f, listOf(Offset(500f, 500f)))
        // What the AI gets is smaller: 2324 x 1549 or so.
        ai.answers += """{"many":false,"boxes":[[0,100,232,200],[300,50,350,90],[1,2,3],[5,5,5,5]]}"""
        val found = counter.count(photo, CountKind.COINS, null)
        val q = ai.asked.single()
        assertEquals(1, q.files.size)
        assertTrue(q.prompt, "coin" in q.prompt && "example" !in q.prompt)
        val width = Regex("(\\d+) x (\\d+) pixels").find(q.prompt)!!.groupValues[1].toInt()
        assertTrue("$width", width in 2000..2576)
        assertEquals("from top to bottom, broken ones left out", 2, found.size)
        val k = 3000f / width
        assertEquals("back on the photo", 300 * k, found[0].left, 0.5f)
        assertEquals(232 * k, found[1].right, 0.5f)
        assertEquals("the AI's pictures are gone", emptyList<File>(), work.listFiles().orEmpty().toList())
    }

    @Test
    fun theExampleGoesAlongAsAPlaceAndAPicture() = runBlocking {
        val photo = dots(3000, 2000, 40f, listOf(Offset(500f, 500f)))
        var example = 0 to 0
        ai.whileAsking = { ai.asked.last().files[1].file.let { f -> BitmapFactory.decodeFile(f.path).let { example = it.width to it.height; assertTrue("the dot fills it", blobs(it).single().let { (l, t) -> l < 5 && t < 5 }) } } }
        ai.answers += """{"many":false,"boxes":[[1,1,50,50]]}"""
        counter.count(photo, CountKind.OTHER, Rect(460f, 460f, 540f, 540f), "red with a hole")
        val q = ai.asked.single()
        assertEquals(400 to 400, example)
        val k = Regex("(\\d+) x (\\d+) pixels").find(q.prompt)!!.groupValues[1].toInt() / 3000f
        val at = Regex("at \\[(\\d+), (\\d+), (\\d+), (\\d+)]").find(q.prompt)!!.groupValues.drop(1).map { it.toInt() }
        assertEquals(460 * k, at[0].toFloat(), 1f)
        assertEquals(540 * k, at[3].toFloat(), 1f)
        assertTrue("“red with a hole”" in q.prompt)
    }

    @Test
    fun aTapGivesTheBordersOfTheThingThere() = runBlocking {
        val photo = dots(1000, 800, 40f, listOf(Offset(500f, 500f)))
        ai.answers += """{"box":[460,460,540,540]}"""
        ai.answers += """{"box":null}"""
        assertEquals(Rect(460f, 460f, 540f, 540f), counter.borders(photo, Offset(510f, 490f)))
        assertTrue("[510, 490]" in ai.asked.single().prompt)
        assertNull(counter.borders(photo, Offset(10f, 10f)))
    }

    @Test
    fun moreThanAHundredAreCountedInPieces() = runBlocking {
        // Every 100 pixels, so that some lie right on the seams at 1500 and 1000.
        val things = (0 until 28 * 19).map { Offset(100f + it % 28 * 100, 100f + it / 28 * 100) }
        val photo = dots(3000, 2000, 30f, things)
        Claude.create = { Seeing() }
        val parts = Collections.synchronizedList(mutableListOf<Pair<Int, Int>>())
        assertFound(things, 30f, counter.count(photo, CountKind.OTHER, Rect(70f, 70f, 130f, 130f)) { done, of -> parts += done to of })
        assertEquals("the whole, 4 quarters that are still too much, and 16", 21, sent.size)
        assertEquals(16 to 16, parts.last())
        assertEquals("each piece comes with the example", setOf(2), sent.map { it.second }.toSet())
        assertEquals("only in the whole photo it has a place", 1, sent.count { "it is at [" in it.first })
        assertEquals(emptyList<File>(), work.listFiles().orEmpty().toList())
    }

    @Test
    fun largeThingsOnTheSeamsCountOnce() = runBlocking {
        // As large as 110 things can be side by side, at places that don't fit the seams.
        val things = (0 until 110).map { Offset(150f + it % 11 * 268, 110f + it / 11 * 196) }
        val photo = dots(3000, 2000, 92f, things)
        Claude.create = { Seeing() }
        assertFound(things, 92f, counter.count(photo, CountKind.PIPES, null))
        assertEquals(5, sent.size)
    }

    @Test
    fun slantingThingsSideBySideAreNotTakenForOne() = runBlocking {
        Claude.create = { Seeing() }
        for (degrees in listOf(0, 30, 45, 135)) for ((what, n, long, thick, pitch) in listOf(Bars("boards", 20, 2000f, 80f, 100f), Bars("rods", 40, 2400f, 26f, 44f), Bars("pencils", 60, 900f, 18f, 32f))) {
            val (photo, things) = bars(n, long, thick, pitch, degrees)
            assertBoxes("$what at $degrees degrees", things, counter.count(photo, CountKind.RODS, null))
        }
        assertEquals("one question each", 12, sent.size)
    }

    @Test
    fun aThingLongerThanTheOverlapCountsOnceAndWhole() = runBlocking {
        Claude.create = { Seeing() }
        for (long in listOf(900f, 1100f, 2000f, 3600f)) {
            val (photo, things) = bars(110, long, 14f, 26f, 0)
            assertBoxes("$long long", things, counter.count(photo, CountKind.RODS, null))
        }
        assertTrue("${sent.size} questions", sent.size <= 4 * 9)
        val small = (0 until 120).map { i -> Rect(Offset(150f + i % 20 * 195, 200f + i / 20 * 195 + if (i / 20 > 2) 1700f else 0f), 40f) }
        val (photo, things) = bars(1, 1000f, 120f, 0f, 0, also = small)
        assertBoxes("a long one among small ones", things, counter.count(photo, CountKind.BOXES, null))
    }

    @Test
    fun longThingsThatSlantAcrossTheSeamsCountOnceAndWhole() = runBlocking {
        Claude.create = { Seeing() }
        for ((degrees, long, pitch) in listOf(Triple(45, 1200f, 24f), Triple(150, 1400f, 22f), Triple(30, 700f, 22f))) {
            val (photo, things) = bars(110, long, 12f, pitch, degrees)
            assertBoxes("$long long at $degrees degrees", things, counter.count(photo, CountKind.RODS, null))
        }
    }

    @Test
    fun longThingsInTheSmallestPiecesToo() = runBlocking {
        Claude.create = { Seeing() }
        // More than 100 in each quarter, so that all are divided again; 10 long ones lie between them.
        val dots = (0 until 38 * 30).map { i -> Rect(Offset(110f + i % 38 * 102, 60f + i / 38 * 46 + if (i / 38 > 14) 1500f else 0f), 11f) }
        val (photo, things) = bars(10, 1500f, 30f, 60f, 0, also = dots)
        assertBoxes("", things, counter.count(photo, CountKind.RODS, null))
    }

    @Test
    fun aPieceThatIsStillTooMuchIsNotTakenForEmpty() = runBlocking {
        val photo = dots(1000, 800, 25f, listOf(Offset(100f, 100f)))
        ai.answers += """{"many":true,"boxes":[]}"""
        try {
            counter.count(photo, CountKind.PILLS, null)
            fail()
        } catch (e: AiException) {
            assertTrue(e.message!!, "in parts" in e.message!!)
        }
    }

    @Test
    fun whatTwoPiecesBothSawIsPairedOneToOne() {
        fun rod(at: Float) = Rect(at, at, at + 1000, at + 1000)
        val margin = Size(200f, 200f)
        val first = Found(listOf(rod(-120f), rod(20f), rod(40f)), margin, 8f)
        val second = Found(listOf(rod(22f), rod(43f), rod(61f)), margin, 8f)
        assertEquals("each is paired once, with the nearest", listOf(rod(-120f), rod(20f), rod(40f), rod(61f)), Counter.join(listOf(first, second)))
    }

    private data class Bars(val what: String, val n: Int, val long: Float, val thick: Float, val pitch: Float)

    @Test
    fun anAnswerThatIsCutOffIsAskedForInPieces() = runBlocking {
        val things = (0 until 80).map { Offset(100f + it % 10 * 90, 100f + it / 10 * 80) }
        val photo = dots(1000, 800, 25f, things)
        Claude.create = { Seeing(most = 40) }
        assertFound(things, 25f, counter.count(photo, CountKind.PILLS, null))
        Claude.create = { Seeing(most = 2) }
        try {
            counter.count(photo, CountKind.PILLS, null)
            fail()
        } catch (e: AiException) {
            assertTrue(e.message!!, "in parts" in e.message!!)
        }
    }

    @Test
    fun ifOnePieceFailsThereIsNoTotal() = runBlocking {
        val photo = dots(1000, 800, 25f, listOf(Offset(100f, 100f)))
        counter.together = 1
        ai.answers += """{"many":true,"boxes":[]}"""
        ai.answers += """{"many":false,"boxes":[[10,10,60,60]]}"""
        ai.whileAsking = { if (ai.asked.size == 3) ai.problem = AiException("The AI is busy.") }
        try {
            counter.count(photo, CountKind.PILLS, null)
            fail()
        } catch (e: AiException) {
            assertEquals("The AI is busy.", e.message)
        }
        assertEquals(3, ai.asked.size)
        assertFalse(work.listFiles().orEmpty().isNotEmpty())
    }

    @Test
    fun ifOnePieceIsTooMuchNobodyWaitsForTheOthers() = runBlocking {
        val photo = dots(1000, 800, 25f, listOf(Offset(100f, 100f)))
        val first = AtomicBoolean(true)
        val others = CountDownLatch(1)
        Claude.create = {
            object : Claude(key = "test") {
                private val stopped = CountDownLatch(1)

                override fun stop() = stopped.countDown()

                override fun extract(prompt: String, files: List<Attachment>, schema: JSONObject): JSONObject? {
                    val tooMuch = JSONObject().put("many", true).put("boxes", JSONArray())
                    if ("set many to true" in prompt) return tooMuch
                    // The first of the smallest pieces, while the AI looks at others.
                    if (first.getAndSet(false)) return tooMuch.also { others.await(20, TimeUnit.SECONDS) }
                    others.countDown()
                    stopped.await(20, TimeUnit.SECONDS)
                    return null
                }
            }
        }
        val began = System.nanoTime()
        try {
            counter.count(photo, CountKind.PILLS, null)
            fail()
        } catch (e: AiException) {
            assertTrue(e.message!!, "in parts" in e.message!!)
        }
        assertTrue("told at once", System.nanoTime() - began < 10_000_000_000)
    }

    @Test
    fun theMadePhotosHoldWhatTheyShould() {
        val all = CountPhotos.all
        assertEquals(listOf(23, 68, 17, 154, 41), all.map { it.things.size })
        for (p in all) {
            assertEquals("${p.name}: nothing twice, all on the photo", p.things, Counter.clean(p.things, Rect(0f, 0f, p.picture.width.toFloat(), p.picture.height.toFloat())))
            System.getenv("PRINTJET_COUNT_PHOTOS")?.let { p.write(File(it)) }
        }
    }
}
