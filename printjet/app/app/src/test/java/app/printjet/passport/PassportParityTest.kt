package app.printjet.passport

import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Kotlin port against SnapForge's own code, on the random inputs the iPhone port's parity check
 * uses (printjet/ios/Tests/SnapForgeParity/parity.js): the same mulberry32 generator, seed and call
 * order, so the same lighting, flood-fill, matte, stats, fit, check and JPEG cases.
 *
 * Expected outputs: src/test/resources/passport-parity-expected.json, made by
 * `node printjet/app/tools/passport-parity-expected.js <snapforge checkout> <file>` from SnapForge's
 * functions as written. The Swift port gives the same outputs (768/768), so Kotlin = Swift = SnapForge.
 *
 * Both ports measure a real head (eyes to chin [Passport.EYES_TO_CHIN] of it, not SnapForge's 0.55)
 * and put the eyes where such a head between the guides has them. So, as in the iPhone's check,
 * SnapForge's autoFit() is run with the port's eye line and the port is given the head SnapForge's
 * face model sees; the scale, centring and zoom limits are still SnapForge's own.
 */
class PassportParityTest {

    private val expected = JSONObject(
        javaClass.classLoader!!.getResourceAsStream("passport-parity-expected.json")!!.bufferedReader().readText()
    )

    // ---- the cases, generated as parity.js does

    private var seed = 20261218

    /** mulberry32, as in parity.js. */
    private fun rnd(): Double {
        seed += 0x6D2B79F5
        var t = (seed xor (seed ushr 15)) * (1 or seed)
        t = (t + (t xor (t ushr 7)) * (61 or t)) xor t
        return ((t xor (t ushr 14)).toLong() and 0xFFFFFFFFL).toDouble() / 4294967296.0
    }

    private fun ri(a: Int, b: Int): Int = a + floor(rnd() * (b - a + 1)).toInt()

    private class Lit(val l: IntArray, val px: ByteArray)
    private class Pic(val w: Int, val h: Int, val px: ByteArray, val tol: Int = 0, val mask: ByteArray = ByteArray(0), val maskInts: IntArray = IntArray(0))
    private class Fit(val preset: PassportPreset, val iw: Int, val ih: Int, val ex: Int, val ey: Int, var cy: Int)
    private class Chk(val preset: PassportPreset, val face: DoubleArray?, val scale: Double, val offX: Int, val offY: Int, val removed: Boolean, val stats: DoubleArray)
    private class Jpg(val buf: ByteArray, val dpi: Int, val min: Int)

    private val lighting = ArrayList<Lit>()
    private val flood = ArrayList<Pic>()
    private val matte = ArrayList<Pic>()
    private val stats = ArrayList<Pic>()
    private val fits = ArrayList<Fit>()
    private val checks = ArrayList<Chk>()
    private val jpegs = ArrayList<Jpg>()

    private fun picture(w: Int, h: Int): ByteArray {
        val wall = intArrayOf(ri(150, 255), ri(150, 255), ri(150, 255))
        val bx = intArrayOf(ri(1, w / 3), ri(1, h / 3), ri(w / 2, w - 2), ri(h / 2, h - 1))
        val px = ByteArray(w * h * 4)
        var o = 0
        for (y in 0 until h) for (x in 0 until w) {
            val inBody = x >= bx[0] && y >= bx[1] && x <= bx[2] && y <= bx[3]
            val base = if (inBody) intArrayOf(ri(20, 120), ri(10, 90), ri(10, 90))
            else IntArray(3) { max(0, min(255, wall[it] + ri(-40, 40))) }
            px[o++] = base[0].toByte(); px[o++] = base[1].toByte(); px[o++] = base[2].toByte(); px[o++] = 255.toByte()
        }
        return px
    }

    init {
        for (n in 0 until 60) {
            var l = intArrayOf(ri(-50, 50), ri(-50, 50), ri(0, 50), ri(0, 30))
            if (n == 0) l = intArrayOf(12, 8, 10, 5)
            val px = ByteArray(1600) { ri(0, 255).toByte() }
            lighting += Lit(l, px)
        }
        for (n in 0 until 30) {
            val w = ri(6, 48)
            val h = ri(6, 40)
            val tol = ri(15, 160)
            flood += Pic(w, h, picture(w, h), tol)
        }
        for (n in 0 until 24) {
            val w = ri(8, 90)
            val h = ri(8, 90)
            val px = picture(w, h)
            val cx = ri(0, w)
            val cy = ri(0, h)
            val r = ri(3, max(4, min(w, h)))
            val mask = IntArray(w * h)
            var i = 0
            for (y in 0 until h) for (x in 0 until w) {
                val d = hypot((x - cx).toDouble(), (y - cy).toDouble()) - r
                val k = ri(10, 60)
                mask[i++] = max(0, min(255, jsRound(128 - d * k + ri(-20, 20))))
            }
            matte += Pic(w, h, px, mask = ByteArray(mask.size) { mask[it].toByte() }, maskInts = mask)
        }
        for (n in 0 until 12) {
            val w = if (n == 0) 358 else ri(20, 120)
            val h = if (n == 0) 460 else ri(20, 150)
            val px = ByteArray(w * h * 4)
            for (i in 0 until w * h) {
                px[i * 4] = ri(0, 255).toByte(); px[i * 4 + 1] = ri(0, 255).toByte(); px[i * 4 + 2] = ri(0, 255).toByte(); px[i * 4 + 3] = 255.toByte()
            }
            stats += Pic(w, h, px)
        }
        for (n in 0 until 60) {
            val p = PassportPreset.all[n % PassportPreset.all.size]
            val iw = ri(200, 1600)
            val ih = ri(200, 1600)
            val ex = ri(0, iw)
            val ey = ri(0, (ih * 0.7).toInt())
            val c = Fit(p, iw, ih, ex, ey, 0)
            c.cy = c.ey + ri(5, ih / 2)
            fits += c
        }
        for (n in 0 until 400) {
            val p = PassportPreset.all[n % PassportPreset.all.size]
            val face = if (rnd() < 0.15) null else {
                val a = ri(0, 1600).toDouble()
                val b = ri(0, 1600).toDouble()
                val c = ri(0, 1600) + rnd() * 30
                val d = ri(0, 1600) + rnd() * 30
                val e = ri(60, 900).toDouble()
                doubleArrayOf(a, b, c, d, e)
            }
            val scale = 0.05 + rnd() * 1.2
            val offX = ri(-900, 300)
            val offY = ri(-900, 300)
            val removed = rnd() < 0.3
            val st = doubleArrayOf(rnd() * 70, rnd() * 260)
            if (face != null) face[3] = face[2] + (if (rnd() < 0.5) rnd() * 0.12 * face[4] else 0.0)
            checks += Chk(p, face, scale, offX, offY, removed, st)
        }
        for (n in 0 until 40) {
            val jfif = rnd() < 0.5
            val len = ri(30, 300)
            val buf = ArrayList<Int>()
            buf += listOf(0xFF, 0xD8)
            if (jfif) buf += listOf(0xFF, 0xE0, 0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01, 0x01, 0x00, 0x00, 0x48, 0x00, 0x48, 0x00, 0x00)
            else buf += listOf(0xFF, 0xE1, 0x00, 0x08, 1, 2, 3, 4, 5, 6)
            while (buf.size < len) buf += ri(0, 255)
            val dpi = ri(72, 600)
            val m = if (rnd() < 0.3) ri(10, len) else ri(len + 1, 60000)
            jpegs += Jpg(ByteArray(buf.size) { buf[it].toByte() }, dpi, m)
        }
    }

    private fun sha(b: ByteArray): String = MessageDigest.getInstance("sha-256").digest(b).joinToString("") { "%02x".format(it) }

    private fun near(what: String, want: JSONArray, got: DoubleArray, eps: Double) {
        assertEquals("$what length", want.length(), got.size)
        for (i in got.indices) {
            val v = want.getDouble(i)
            assertTrue("$what[$i]: SnapForge $v, Kotlin ${got[i]}", abs(v - got[i]) <= eps * max(1.0, abs(v)))
        }
    }

    // ---- the checks

    @Test
    fun casesAreTheSameAsTheSwiftParityCheck() {
        assertEquals("random numbers used", expected.getInt("seed"), seed)
        val inputs = expected.getJSONArray("matteInputs")
        matte.forEachIndexed { n, c ->
            val all = c.maskInts.toList() + c.px.map { it.toInt() and 255 }
            assertEquals("matte $n inputs", inputs.getString(n), sha(ByteArray(all.size) { all[it].toByte() }))
        }
    }

    @Test
    fun lighting() {
        val want = expected.getJSONArray("lighting")
        lighting.forEachIndexed { n, c ->
            val d = c.px.copyOf()
            Lighting(c.l[0], c.l[1], c.l[2], c.l[3]).apply(d)
            assertEquals("lighting $n ${c.l.toList()}", want.getString(n), sha(d))
        }
    }

    @Test
    fun floodFill() {
        val want = expected.getJSONArray("flood")
        flood.forEachIndexed { n, c ->
            val d = c.px.copyOf()
            FloodFill.remove(d, c.w, c.h, c.tol)
            assertEquals("flood $n", want.getString(n), sha(d))
        }
    }

    @Test
    fun matteEdge() {
        val want = expected.getJSONArray("matte")
        matte.forEachIndexed { n, c ->
            val d = c.px.copyOf()
            Matte.apply(d, c.mask, c.w, c.h)
            assertEquals("matte $n ${c.w}x${c.h}", want.getString(n), sha(d))
        }
    }

    @Test
    fun photoStats() {
        val want = expected.getJSONArray("stats")
        stats.forEachIndexed { n, c ->
            // Before the face is found (no head area to leave out) the sample is SnapForge's.
            val s = PhotoStats.measure(c.px, c.w, c.h)!!
            near("stats $n", want.getJSONArray(n), doubleArrayOf(s.bgStd!!, s.faceLum), 1e-9)
        }
    }

    @Test
    fun sheetsFramesAndNames() {
        val want = expected.getJSONArray("sheets")
        assertEquals(want.length(), PassportPreset.all.size)
        PassportPreset.all.forEachIndexed { n, p ->
            val s = want.getJSONObject(n)
            assertEquals("preset order", s.getString("id"), p.id)
            val (layout, plan) = SheetLayout.printSheet(p.cell)
            val marks = SheetLayout.cutMarksSheet(p.cell)
            fun ints(a: JSONArray) = (0 until a.length()).map { a.getInt(it) }
            fun flat(l: SheetLayout) = l.origins.flatMap { listOf(it.x.toInt(), it.y.toInt()) }
            assertEquals("${p.id} plan", ints(s.getJSONArray("plan")), listOf(plan.w, plan.h, plan.cols, plan.rows, plan.count))
            assertEquals("${p.id} print sheet", ints(s.getJSONArray("sheet")), flat(layout))
            assertEquals("${p.id} cut-marks sheet", ints(s.getJSONArray("marks")), flat(marks))
            assertEquals("${p.id} mark length", s.getInt("tlen"), marks.markLength.toInt())
            assertEquals("${p.id} dims", s.getString("dims"), p.dims)
            assertEquals("${p.id} sheet info", s.getString("sheetinfo"), "Fits ${plan.count} photos · ${plan.sizeText} @ 300 DPI")
            assertEquals("${p.id} frame", ints(s.getJSONArray("frame")), listOf(p.frame.width.toInt(), p.frame.height.toInt()))
            assertEquals("${p.id} single name", s.getString("single"), JpegFile.singleName(p))
            assertEquals("${p.id} cut-marks name", s.getString("cutname"), JpegFile.cutMarksName(p))
            assertEquals("${p.id} pdf name", s.getString("pdfname"), JpegFile.pdfName(p))
            val sf = s.getJSONArray("head") // SnapForge's head and eye line
            assertEquals("${p.id} head", sf.getDouble(0), p.headFraction, 0.0)
            // The eye line SnapForge's autoFit() was handed in the fit cases is the port's.
            assertEquals("${p.id} eye line given to SnapForge's fit", s.getDouble("eye"), p.eyeLine, 0.0)
            // drawGuides(): where the office leaves the eye height open, the crown and chin guides
            // are SnapForge's and only the eye line moves; the USA keeps its eye line (0.38) and its
            // crown and chin guides follow from it.
            val guides = s.getJSONArray("guides") // crown, chin, eye line, frame pixels
            val ph = p.frame.height
            if (p.eye == null) {
                assertEquals("${p.id} crown guide", guides.getDouble(0), p.crownLine * ph, 1e-9)
                assertEquals("${p.id} chin guide", guides.getDouble(1), p.chinLine * ph, 1e-9)
            } else {
                assertEquals("${p.id} the office's eye line, as in SnapForge", sf.getDouble(1), p.eyeLine, 0.0)
                assertEquals("${p.id} eye line guide", guides.getDouble(2), p.eyeLine * ph, 1e-9)
            }
        }
    }

    @Test
    fun frameFitZoomAndAutoFit() {
        val want = expected.getJSONArray("fit")
        fits.forEachIndexed { n, c ->
            val img = SizeD(c.iw.toDouble(), c.ih.toDouble())
            val frame = c.preset.frame
            val f = PhotoFit.initial(img, frame)
            val r = PhotoFit.zoomRange(img, frame)
            // The head SnapForge's model sees ((cy - ey) / 0.55), as the port measures it; SnapForge
            // was given the port's eye line (passport-parity-expected.js).
            val ey = c.ey.toDouble()
            val chin = ey + (c.cy - ey) / 0.55 * Passport.EYES_TO_CHIN
            val face = FaceMarks(c.ex.toDouble(), ey, ey, ey, chin)
            val a = PhotoFit.autoFit(face, c.preset, img, frame)
            near("fit $n ${c.preset.id}", want.getJSONArray(n),
                doubleArrayOf(f.scale, f.offX, f.offY, r.start, r.endInclusive, a.scale, a.offX, a.offY), 1e-12)
        }
    }

    /** syncZoom()'s toFixed(3) takes exact halves up (node: (460/320*3).toFixed(3) is "4.313"). */
    @Test
    fun zoomRangeRoundsHalvesUpLikeSnapForge() {
        val sq = PassportPreset.all.first { it.id == "sq" }
        val r = PhotoFit.zoomRange(SizeD(320.0, 320.0), sq.frame) // cover 1.4375: 0.575, 4.3125
        assertEquals(0.575, r.start, 0.0)
        assertEquals(4.313, r.endInclusive, 0.0)
        val s = PhotoFit.zoomRange(SizeD(288.0, 10_000.0), SizeD(390.0, 460.0)) // cover × 3 = 4.0625
        assertEquals(0.542, s.start, 0.0)
        assertEquals(4.063, s.endInclusive, 0.0)
    }

    @Test
    fun photoCheckRows() {
        val want = expected.getJSONArray("checks")
        checks.forEachIndexed { n, c ->
            // v[4] is the head; passport-parity-expected.js builds SnapForge's lastFace the same way.
            val face = c.face?.let { v -> FaceMarks(v[0], v[1], v[2], v[3], v[1] + v[4] * Passport.EYES_TO_CHIN) }
            val fit = PhotoFit(c.scale, c.offX.toDouble(), c.offY.toDouble())
            val rows = PhotoCheck.rows(face, fit, c.preset, c.preset.frame, c.removed, PhotoStats(c.stats[0], c.stats[1]))
            val w = want.getJSONArray(n)
            assertEquals("checks $n", (0 until w.length()).map { w.getString(it) }, rows.map { "${it.state}|${it.label}|${it.tip ?: ""}" })
        }
    }

    @Test
    fun jpegHeaderAndPadding() {
        val want = expected.getJSONArray("jpeg")
        jpegs.forEachIndexed { n, c ->
            val w = want.getJSONArray(n)
            val a = JpegFile.settingDpi(c.buf, c.dpi)
            val b = JpegFile.padded(c.buf, c.min)
            assertEquals("jpeg dpi $n", w.getString(0), sha(a))
            assertEquals("jpeg dpi $n length", w.getInt(1), a.size)
            assertEquals("jpeg pad $n", w.getString(2), sha(b))
            assertEquals("jpeg pad $n length", w.getInt(3), b.size)
        }
    }
}
