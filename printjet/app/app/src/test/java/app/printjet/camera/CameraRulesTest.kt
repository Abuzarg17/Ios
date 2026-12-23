package app.printjet.camera

import android.app.Application
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.test.core.app.ApplicationProvider
import app.printjet.scan.Corners
import app.printjet.ui.Shortcut
import app.printjet.ui.Tool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The camera's rules, with their numbers. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CameraRulesTest {

    private fun box(left: Float, top: Float, right: Float, bottom: Float) = Corners(Offset(left, top), Offset(right, top), Offset(right, bottom), Offset(left, bottom))
    private fun Rect.sized(by: Float) = Rect(center - Offset(width, height) * (by / 2), Size(width, height) * by).let { box(it.left, it.top, it.right, it.bottom) }

    @Test
    fun aSheetIsBigEnoughFrom65PercentOfTheWidthOrTheHeight() {
        val size = Size(300f, 400f)
        assertEquals(Fit.GOOD, CameraRules.fit(box(50f, 100f, 245f, 200f), size))
        assertEquals("64 % wide", Fit.FAR, CameraRules.fit(box(50f, 100f, 242f, 200f), size))
        assertEquals("65 % high", Fit.GOOD, CameraRules.fit(box(100f, 50f, 200f, 310f), size))
        assertEquals("64 % high", Fit.FAR, CameraRules.fit(box(100f, 50f, 200f, 306f), size))
        assertEquals(Fit.NONE, CameraRules.fit(null, size))
    }

    @Test
    fun aCardFitsItsFrameFrom80To115Percent() {
        val frame = Rect(40f, 100f, 340f, 290f)
        assertEquals(Fit.GOOD, CameraRules.fit(frame.sized(1f), frame))
        assertEquals(Fit.GOOD, CameraRules.fit(frame.sized(0.81f), frame))
        assertEquals("too small in both", Fit.FAR, CameraRules.fit(frame.sized(0.79f), frame))
        assertEquals("small in one direction only", Fit.GOOD, CameraRules.fit(box(40f, 150f, 340f, 240f), frame))
        assertEquals(Fit.GOOD, CameraRules.fit(frame.sized(1.14f), frame))
        assertEquals("larger than the frame allows", Fit.NONE, CameraRules.fit(frame.sized(1.16f), frame))
        assertEquals("beside it", Fit.NONE, CameraRules.fit(box(100f, 100f, 400f, 290f), frame))
    }

    @Test
    fun theFramesHaveTheShapeOfACardAndOfAnOpenPassport() {
        val card = CameraRules.frame(Outline.CARD, Size(822f, 1096f), 2f)!!
        assertEquals("40 dp to each side", 80f, card.left, 0.01f)
        assertEquals(662f, card.width, 0.01f)
        assertEquals(662f * 0.631f, card.height, 0.01f)
        assertEquals("in the middle", 548f, card.center.y, 0.01f)
        val passport = CameraRules.frame(Outline.PASSPORT, Size(411f, 548f), 1f)!!
        assertEquals("120 dp less than the picture", 428f, passport.height, 0.01f)
        assertEquals(428f / 1.42f, passport.width, 0.01f)
        val narrow = CameraRules.frame(Outline.PASSPORT, Size(300f, 900f), 1f)!!
        assertEquals("never wider than 80 dp less", 220f, narrow.width, 0.01f)
        assertEquals(220f * 1.42f, narrow.height, 0.01f)
        val wide = CameraRules.frame(Outline.CARD, Size(480f, 360f), 1f)!!
        assertTrue("it stays in a wide picture", wide.top >= 39.9f && wide.left >= 39.9f)
        assertNull(CameraRules.frame(Outline.PAGE, Size(411f, 548f), 1f))
        assertNull("no room", CameraRules.frame(Outline.CARD, Size(60f, 60f), 1f))
    }

    @Test
    fun paperIsSteadyAfterASecondWithin12Pixels() {
        val s = Steady()
        for (t in 0L..900 step 100) assertEquals(Steady.State.MOVING, s.see(Offset(320f + t % 3 * 5, 240f), t))
        assertEquals(Steady.State.STEADY, s.see(Offset(325f, 240f), 1000))
        assertEquals("up to 0.3 s without it change nothing", Steady.State.STEADY, s.see(null, 1300))
        assertEquals(Steady.State.LOST, s.see(null, 1301))
        assertEquals("then it begins again", Steady.State.MOVING, s.see(Offset(325f, 240f), 1400))
    }

    @Test
    fun paperThatMovesBeginsAgainAndIsLostAbove36Pixels() {
        val s = Steady()
        for (t in 0L..1000 step 100) s.see(Offset(100f, 100f), t)
        assertEquals("once still, 36 pixels are a hand's shaking", Steady.State.STEADY, s.see(Offset(136f, 100f), 1100))
        assertEquals("37 is lost", Steady.State.LOST, s.see(Offset(137.5f, 100f), 1200))
        for (t in 1300L..2100 step 100) assertEquals(Steady.State.MOVING, s.see(Offset(137.5f, 100f), t))
        assertEquals(Steady.State.STEADY, s.see(Offset(137.5f, 100f), 2200))
    }

    @Test
    fun beforeItIsStill13PixelsBeginTheSecondAgain() {
        val s = Steady()
        for (t in 0L..900 step 100) s.see(Offset(100f, 100f), t)
        assertEquals(Steady.State.MOVING, s.see(Offset(113f, 100f), 1000))
        for (t in 1100L..1900 step 100) assertEquals(Steady.State.MOVING, s.see(Offset(113f, 100f), t))
        assertEquals(Steady.State.STEADY, s.see(Offset(113f, 100f), 2000))
        // After it was gone, it is still nowhere.
        assertEquals(Steady.State.MOVING, s.see(Offset(300f, 100f), 3000))
    }

    @Test
    fun aShakingHandDoesntStopTheCount() {
        val t = Try().show(here, Fit.GOOD, 2000).show(here + Offset(20f, 0f), Fit.GOOD, 300).show(here, Fit.GOOD, 1700)
        assertEquals(listOf(3850L), t.taken)
    }

    /** Shows the shutter paper at [at] every 100 ms, and asks it what to do. */
    private class Try(waits: Boolean = false) {
        var now = 0L
        val auto = AutoShutter(0, waits)
        val steps = mutableListOf<Pair<Long, AutoShutter.Step>>()
        fun show(at: Offset?, fit: Fit, ms: Long): Try {
            val end = now + ms
            while (now < end) {
                auto.see(at, fit, now)
                val step = auto.at(now)
                steps += now to step
                if (step.take) auto.taken(now)
                now += 50
            }
            return this
        }
        val taken get() = steps.filter { it.second.take }.map { it.first }
        val counts get() = steps.mapNotNull { it.second.count }.distinct()
    }

    private val here = Offset(320f, 240f)

    @Test
    fun itCountsThreeTwoOneFor950MillisecondsEachAndTakesOnePhoto() {
        val t = Try().show(here, Fit.GOOD, 20_000)
        assertEquals(listOf(3, 2, 1), t.counts)
        assertEquals("a second of stillness, then three steps", listOf(1000L + 3 * 950), t.taken)
        assertEquals(1000L, t.steps.first { it.second.count == 3 }.first)
        assertEquals(1950L, t.steps.first { it.second.count == 2 }.first)
        assertEquals(2900L, t.steps.first { it.second.count == 1 }.first)
        assertEquals("the same page isn't taken twice", Hint.TAKEN, t.steps.last().second.hint)
    }

    @Test
    fun theNextPageIsTakenOnceTheFirstHasGone() {
        val t = Try().show(here, Fit.GOOD, 5000).show(null, Fit.NONE, 700).show(here, Fit.GOOD, 5000)
        assertEquals(2, t.taken.size)
        val pushed = Try().show(here, Fit.GOOD, 5000).show(here + Offset(40f, 0f), Fit.GOOD, 5000)
        assertEquals("pushed away counts too", 2, pushed.taken.size)
        val hidden = Try().show(here, Fit.GOOD, 5000).show(null, Fit.NONE, 400).show(here, Fit.GOOD, 5000)
        assertEquals("a hand before it for a moment doesn't", 1, hidden.taken.size)
    }

    @Test
    fun theCountStopsWhenThePaperIsLostOrFitsNoMore() {
        val gap = Try().show(here, Fit.GOOD, 2000).show(null, Fit.NONE, 250).show(here, Fit.GOOD, 1650)
        assertEquals("0.25 s without it are ignored", listOf(3850L), gap.taken)
        val lost = Try().show(here, Fit.GOOD, 2000).show(null, Fit.NONE, 400)
        assertNull(lost.steps.last().second.count)
        assertTrue(lost.taken.isEmpty())
        val far = Try().show(here, Fit.GOOD, 2000).show(here, Fit.FAR, 1000)
        assertNull("at once when it is too far", far.steps.first { it.first == 2000L }.second.count)
        assertEquals(Hint.CLOSER, far.steps.last().second.hint)
        assertTrue(far.taken.isEmpty())
    }

    @Test
    fun afterFiveSecondsWithoutEdgesItSaysSo() {
        val t = Try().show(null, Fit.NONE, 6000)
        assertEquals(5000L, t.steps.first { it.second.hint == Hint.NOT_FOUND }.first)
        t.show(here, Fit.GOOD, 1000)
        assertEquals("and stops when they are there", Hint.STILL, t.steps.last().second.hint)
        assertEquals("something beside the frame isn't it", Hint.NOT_FOUND, Try().show(here, Fit.NONE, 6000).steps.last().second.hint)
    }

    @Test
    fun theWordsDontFlicker() {
        val t = Try()
        repeat(20) { t.show(here, if (it % 2 == 0) Fit.GOOD else Fit.FAR, 100) }
        assertEquals("never the same for 0.4 s", setOf(Hint.LOOKING), t.steps.map { it.second.hint }.toSet())
    }

    @Test
    fun forTheBackItWaitsUntilTheCardWasTurned() {
        val t = Try(waits = true).show(here, Fit.GOOD, 6000)
        assertTrue(t.taken.isEmpty())
        t.show(null, Fit.NONE, 700).show(here, Fit.GOOD, 5000)
        assertEquals(1, t.taken.size)
    }

    @Test
    fun oneWrongLookIsntAnotherPage() {
        val t = Try().show(here, Fit.GOOD, 5000)
        assertEquals(1, t.taken.size)
        repeat(3) { t.show(here + Offset(80f, 0f), Fit.GOOD, 300).show(here, Fit.GOOD, 5000) }
        assertEquals("the same page", 1, t.taken.size)
        t.show(here + Offset(80f, 0f), Fit.GOOD, 5000)
        assertEquals("now it is another", 2, t.taken.size)
    }

    @Test
    fun aPageThatWasTakenIsntTakenAgainAfterAQuestion() {
        val t = Try().show(here, Fit.GOOD, 5000)
        t.now += 10_000
        t.auto.resumed(t.now)
        t.show(here, Fit.GOOD, 6000)
        assertEquals(1, t.taken.size)
    }

    @Test
    fun aPageThatWasTakenIsntTakenAgainWhenNoPicturesCameForAWhile() {
        val t = Try().show(here, Fit.GOOD, 5000)
        // PrintJet was in the background, or another app had the camera.
        repeat(100) { t.auto.at(t.now); t.now += 50 }
        t.show(here, Fit.GOOD, 6000)
        assertEquals(1, t.taken.size)
    }

    @Test
    fun zoomRoomAndTheFlashsOrder() {
        assertEquals(2f, CameraRules.nextZoom(1f))
        assertEquals(1f, CameraRules.nextZoom(2f))
        assertEquals(1f, CameraRules.nextZoom(2.5f))
        assertEquals("from a pinched zoom back to 1x", 1f, CameraRules.nextZoom(1.3f))
        assertEquals(1f, CameraRules.nextZoom(0.6f))
        assertEquals(2.5f, CameraRules.zoom(7f, 0.6f, 10f))
        assertEquals("the camera can't do more", 2f, CameraRules.zoom(7f, 1f, 2f))
        assertEquals(0.6f, CameraRules.zoom(0.1f, 0.6f, 10f))
        assertEquals(1f, CameraRules.zoom(2f, 1f, 1f))
        assertEquals(50L * 1024 * 1024, CameraRules.needed(0))
        assertEquals(3000 + 50L * 1024 * 1024, CameraRules.needed(1000))
        assertEquals(listOf(Flash.ON, Flash.OFF, Flash.AUTO), Flash.entries.map { it.next })
    }

    @Test
    fun thePhotosOwnEdgesCountUnlessTheUserSawOthers() {
        val live = box(0.1f, 0.1f, 0.9f, 0.9f)
        val near = box(0.12f, 0.1f, 0.91f, 0.92f)
        val other = box(0.3f, 0.3f, 0.6f, 0.6f)
        assertEquals(near, CameraRules.meant(live, near))
        assertEquals(live, CameraRules.meant(live, other))
        assertEquals(live, CameraRules.meant(live, null))
        assertEquals(other, CameraRules.meant(null, other))
        assertNull(CameraRules.meant(null, null))
    }

    @Test
    fun whatIsRemembered() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertEquals("nobody's camera changes by itself", CameraChoice.GOOGLE, CameraChoice.chosen(app))
        val at = CameraHabits(app)
        assertTrue(at.auto)
        assertEquals(Flash.AUTO, at.flash)
        assertFalse(at.grid)
        at.auto = false
        at.flash = Flash.OFF
        at.grid = true
        CameraChoice.choose(app, CameraChoice.OWN)
        val again = CameraHabits(app)
        assertEquals(Triple(false, Flash.OFF, true), Triple(again.auto, again.flash, again.grid))
        assertEquals(CameraChoice.OWN, CameraChoice.chosen(app))
    }

    @Test
    fun theModesStandInTheirOrderAndKnowTheirTools() {
        // The public version has no AI: Receipt, Count and Math aren't there.
        assertEquals(listOf("QR code", "Documents", "ID card", "Passport", "Signature", "Area"), CameraMode.strip.map { it.label })
        assertEquals(
            listOf("QR code", "Documents", "ID card", "Passport", "Signature", "Receipt", "Area", "Count", "Math"),
            CameraMode.entries.filter { it.tool != null }.map { it.label }
        )
        assertEquals(CameraMode.PASSPORT, CameraMode.of(Tool.ID_CARD, Shortcut.PASSPORT))
        assertEquals(CameraMode.ID_CARD, CameraMode.of(Tool.ID_CARD, null))
        assertNull(CameraMode.of(Tool.PAGES, null))
        assertNull(CameraMode.of(Tool.PAGES, Shortcut.ADD_PAGE))
        assertEquals(setOf(CameraMode.DOCUMENTS, CameraMode.SIGNATURE), CameraMode.entries.filter { it.gallery }.toSet())
        assertFalse("not offered for a card", CameraMode.ID_CARD.quality)
    }
}
