package app.printjet.passport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A real head in the photo: eyes to chin is [Passport.EYES_TO_CHIN] of the head (top of the hair to
 * chin), so Auto-fit puts the crown, eyes and chin on the three guides and the whole head stays in
 * the frame, on the same lines as the iPhone app.
 */
class PassportHeadTest {

    private fun preset(id: String) = PassportPreset.all.first { it.id == id }

    /**
     * The iPhone app's crown, eye and chin lines (fractions of the height from the top), worked out
     * from PassportPreset.crownLine, eyeLine and chinLine in PassportModel.swift (iOS 0.6.1).
     */
    private val iphone = linkedMapOf(
        "in" to doubleArrayOf(0.07875, 0.50775, 0.90375),
        "us" to doubleArrayOf(0.0576, 0.38, 0.6776),
        "uk" to doubleArrayOf(0.135, 0.499, 0.835),
        "eu" to doubleArrayOf(0.108, 0.5032, 0.868),
        "au" to doubleArrayOf(0.108, 0.5032, 0.868),
        "ca" to doubleArrayOf(0.234, 0.4836, 0.714),
        "cn" to doubleArrayOf(0.1665, 0.4941, 0.7965),
        "jp" to doubleArrayOf(0.108, 0.5032, 0.868),
        "sq" to doubleArrayOf(0.135, 0.499, 0.835)
    )

    @Test
    fun theGuidesAreTheIphones() {
        assertEquals(iphone.keys.toList(), PassportPreset.all.map { it.id })
        for (p in PassportPreset.all) {
            val (crown, eye, chin) = iphone.getValue(p.id).toList()
            assertEquals("${p.id} crown", crown, p.crownLine, 1e-12)
            assertEquals("${p.id} eye line", eye, p.eyeLine, 1e-12)
            assertEquals("${p.id} chin", chin, p.chinLine, 1e-12)
        }
    }

    @Test
    fun everyPresetsHeadFitsBetweenItsGuidesInsideThePhoto() {
        for (p in PassportPreset.all) {
            assertTrue("${p.id}: crown ${p.crownLine} below the top", p.crownLine >= 0)
            assertTrue("${p.id}: chin ${p.chinLine} above the bottom", p.chinLine <= 1)
            // A little wall above the hair and below the chin, as on the iPhone.
            assertTrue("${p.id}: crown ${p.crownLine}, chin ${p.chinLine}", p.crownLine > 0.04 && p.chinLine < 0.96)
            // A real head between the guides has its eyes on the eye line.
            assertEquals("${p.id}: head between the guides", p.headFraction, p.chinLine - p.crownLine, 1e-12)
            assertEquals("${p.id}: eyes on the guides", p.crownLine + 0.52 * p.headFraction, p.eyeLine, 1e-9)
            assertEquals("${p.id}: chin below the eyes", p.eyeLine + 0.48 * p.headFraction, p.chinLine, 1e-9)
        }
        // The USA keeps its own eye rule: 1 1/8 to 1 3/8 in from the bottom of the 2 in photo.
        val us = preset("us")
        assertEquals(0.38, us.eyeLine, 0.0)
        assertTrue((1 - us.eyeLine) * 2 in 1.125..1.375)
        // Every other office sets the head size only; the eye line comes from the guides.
        assertEquals(listOf("us"), PassportPreset.all.filter { it.eye != null }.map { it.id })
    }

    @Test
    fun indiasAutoFitPutsTheWholeHeadOnTheGuides() {
        val india = preset("in")
        val frame = india.frame
        // Eyes to chin 192 px: a head of 400 px from the top of the hair to the chin.
        val face = FaceMarks(eyeX = 510.0, eyeY = 400.0, rY = 400.0, lY = 400.0, chinY = 592.0)
        assertEquals(400.0, face.headPx, 1e-9)
        val fit = PhotoFit.autoFit(face, india, SizeD(1000.0, 1300.0), frame)
        assertEquals("head fills 82.5% of the photo", 0.825, face.headPx * fit.scale / frame.height, 1e-9)
        val crownAt = (face.chinY - face.headPx) * fit.scale + fit.offY
        val eyesAt = face.eyeY * fit.scale + fit.offY
        val chinAt = face.chinY * fit.scale + fit.offY
        assertEquals("top of the hair on the crown line", india.crownLine * frame.height, crownAt, 1e-9)
        assertEquals("eyes on the green line", india.eyeLine * frame.height, eyesAt, 1e-9)
        assertEquals("chin on the chin line", india.chinLine * frame.height, chinAt, 1e-9)
        assertTrue("hair inside the frame: $crownAt", crownAt > 0.05 * frame.height)
        assertTrue("chin inside the frame: $chinAt", chinAt < 0.95 * frame.height)
        assertEquals("face centred", frame.width / 2, face.eyeX * fit.scale + fit.offX, 1e-9)
        // The check agrees with the fit.
        val rows = PhotoCheck.rows(face, fit, india, frame, removed = true, stats = null)
        assertEquals(listOf("Head size looks right", "Eyes are level", "Face is centred"), rows.map { it.label })
    }

    /** A plain light wall, [w] × [h] pixels, RGBA. */
    private fun wall(w: Int, h: Int) = ByteArray(w * h * 4).also { px ->
        for (i in 0 until w * h) {
            px[i * 4] = 234.toByte(); px[i * 4 + 1] = 237.toByte(); px[i * 4 + 2] = 241.toByte(); px[i * 4 + 3] = 255.toByte()
        }
    }

    /** Fills x0 until x1, y0 until y1 (clipped to the picture) with one colour. */
    private fun ByteArray.paint(w: Int, h: Int, x0: Int, y0: Int, x1: Int, y1: Int, rgb: IntArray) {
        for (y in maxOf(0, y0) until minOf(h, y1)) for (x in maxOf(0, x0) until minOf(w, x1)) {
            val i = (y * w + x) * 4
            this[i] = rgb[0].toByte(); this[i + 1] = rgb[1].toByte(); this[i + 2] = rgb[2].toByte()
        }
    }

    @Test
    fun hairBesideTheFaceAndShouldersAreNotABusyWall() {
        val india = preset("in")
        val frame = india.frame
        val w = frame.width.toInt()
        val h = frame.height.toInt()
        val face = FaceMarks(eyeX = 510.0, eyeY = 400.0, rY = 400.0, lY = 400.0, chinY = 592.0)
        val fit = PhotoFit.autoFit(face, india, SizeD(1000.0, 1300.0), frame)
        val head = PhotoStats.headArea(face, fit)
        // From above the top of the photo to the chin, clear of the 18 px side strips.
        assertTrue("head area $head", head.y <= 0 && head.x > 18 && head.maxX < w - 18)
        assertEquals(face.chinY * fit.scale + fit.offY, head.maxY, 1e-9)

        // A plain wall; dark hair over the head, up into the top strip and down beside the face to
        // the chin; a dark jacket from below the chin across both side strips.
        val hair = intArrayOf(44, 32, 27)
        val eyes = (face.eyeY * fit.scale + fit.offY).toInt()
        val chin = head.maxY.toInt()
        val left = head.x.toInt() + 1
        val right = head.maxX.toInt()
        val px = wall(w, h)
        px.paint(w, h, left, 0, right, eyes, hair)
        px.paint(w, h, left, eyes, left + 40, chin, hair)
        px.paint(w, h, right - 40, eyes, right, chin, hair)
        px.paint(w, h, left + 40, eyes, right - 40, chin, intArrayOf(226, 183, 152))
        px.paint(w, h, 0, chin + 12, w, h, intArrayOf(42, 55, 80))

        // SnapForge's sample counts the hair and the jacket as wall...
        val snapForge = PhotoStats.measure(px, w, h)!!
        assertTrue("SnapForge's spread ${snapForge.bgStd}", snapForge.bgStd!! > 42)
        assertEquals(
            CheckRow(CheckRow.State.BAD, "Background not plain", "use Remove background"),
            PhotoCheck.rows(face, fit, india, frame, removed = false, stats = snapForge)[3]
        )
        // ...without the head and below the chin it is the plain wall it is.
        val judged = PhotoStats.measure(px, w, h, head)!!
        assertTrue("spread ${judged.bgStd}", judged.bgStd!! < 1)
        assertEquals(snapForge.faceLum, judged.faceLum, 0.0)
        assertEquals(
            listOf("Head size looks right", "Eyes are level", "Face is centred", "Background looks plain", "Lighting looks good"),
            PhotoCheck.rows(face, fit, india, frame, removed = false, stats = judged).map { it.label }
        )
    }

    @Test
    fun withTooLittleWallThereIsNoBackgroundVerdict() {
        val india = preset("in")
        val frame = india.frame
        val w = frame.width.toInt()
        val h = frame.height.toInt()
        val px = wall(w, h)
        // The head everywhere: nothing left to judge the wall by.
        val stats = PhotoStats.measure(px, w, h, RectD(-10.0, -10.0, w + 20.0, h + 20.0))!!
        assertEquals(null, stats.bgStd)
        val face = FaceMarks(eyeX = 510.0, eyeY = 400.0, rY = 400.0, lY = 400.0, chinY = 592.0)
        val fit = PhotoFit.autoFit(face, india, SizeD(1000.0, 1300.0), frame)
        assertEquals(
            listOf("Head size looks right", "Eyes are level", "Face is centred", "Lighting looks good"),
            PhotoCheck.rows(face, fit, india, frame, removed = false, stats = PhotoStats(null, 150.0)).map { it.label }
        )
        // A removed background is plain whatever the sample says.
        assertEquals("Background is plain", PhotoCheck.rows(face, fit, india, frame, removed = true, stats = stats)[3].label)
        // A head area that leaves only the first column of the frame: 28 samples of the top strip,
        // and one more for every third row of the left strip down to the bottom of the area.
        // 49 samples are too few for a verdict; 50 are enough.
        val few = PhotoStats.measure(px, w, h, RectD(1.0, -10.0, w + 20.0, 100.0))!!
        assertEquals(null, few.bgStd)
        val enough = PhotoStats.measure(px, w, h, RectD(1.0, -10.0, w + 20.0, 103.0))!!
        assertEquals(0.0, enough.bgStd!!, 0.0)
    }

    @Test
    fun theHeadAreaIsHalfOpenLikeCGRect() {
        val r = RectD(10.0, 20.0, 5.0, 4.0)
        assertTrue(r.contains(10.0, 20.0))
        assertTrue(r.contains(14.99, 23.99))
        assertTrue(!r.contains(15.0, 21.0) && !r.contains(12.0, 24.0) && !r.contains(9.99, 21.0))
        assertTrue("empty holds nothing", !RectD(10.0, 20.0, 5.0, 0.0).contains(10.0, 20.0))
    }
}
