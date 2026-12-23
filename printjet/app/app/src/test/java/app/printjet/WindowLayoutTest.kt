package app.printjet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The layout decision at the Galaxy Z Fold8's and Fold8 Ultra's window sizes, with and without a half-open hinge. */
class WindowLayoutTest {

    private fun decide(w: Float, h: Float, vararg folds: Fold) = WindowLayout.decide(w, h, folds.toList())

    /** A fold with no width (one flexible screen, as on the Fold), [separating] when half open. */
    private fun verticalFold(x: Float, h: Float, separating: Boolean = true) = Fold(x, 0f, x, h, vertical = true, separating = separating)
    private fun horizontalFold(y: Float, w: Float, separating: Boolean = true) = Fold(0f, y, w, y, vertical = false, separating = separating)

    @Test
    fun fold8CoverScreenIsAPhone() {
        val l = decide(411f, 659f)
        assertEquals(WidthClass.COMPACT, l.widthClass)
        assertFalse(l.rail)
        assertEquals(Panes.SINGLE, l.panes)
    }

    @Test
    fun ultraCoverScreenIsAPhone() {
        val l = decide(410f, 900f)
        assertFalse(l.rail)
        assertEquals(Panes.SINGLE, l.panes)
    }

    @Test
    fun fold8InnerLandscapeHasTheRailAndTwoPanes() {
        val l = decide(932f, 704f)
        assertEquals(WidthClass.EXPANDED, l.widthClass)
        assertTrue(l.rail)
        assertEquals(Panes.SIDE_BY_SIDE, l.panes)
        assertFalse(l.atFold)
        // The preview is the larger pane; the controls get a phone's width.
        val controls = 932f - l.secondStart
        assertTrue("controls $controls", controls in WindowLayout.CONTROLS_MIN..WindowLayout.CONTROLS_MAX)
        assertTrue(l.firstEnd > controls)
    }

    @Test
    fun fold8InnerPortraitHasTheRailAndOneColumn() {
        val l = decide(704f, 932f)
        assertEquals(WidthClass.MEDIUM, l.widthClass)
        assertTrue(l.rail)
        assertEquals(Panes.SINGLE, l.panes)
    }

    @Test
    fun ultraInnerIsExpandedWithTwoPanes() {
        val l = decide(841f, 757f)
        assertEquals(WidthClass.EXPANDED, l.widthClass)
        assertEquals(Panes.SIDE_BY_SIDE, l.panes)
        val controls = 841f - l.secondStart
        assertTrue(controls >= WindowLayout.CONTROLS_MIN && l.firstEnd > controls)
    }

    @Test
    fun ultraInnerTurnedIsStillTwoPanes() {
        // 757 wide and less tall: medium, wider than tall.
        val l = decide(757f, 720f)
        assertEquals(WidthClass.MEDIUM, l.widthClass)
        assertEquals(Panes.SIDE_BY_SIDE, l.panes)
    }

    @Test
    fun splitScreenHalvesOfTheInnerScreen() {
        // Side by side with WhatsApp in landscape: each about 464 dp wide. A phone layout.
        val half = decide(464f, 704f)
        assertFalse(half.rail)
        assertEquals(Panes.SINGLE, half.panes)
        // One above the other in portrait: 704 × 464, wide and short: rail and two panes.
        val top = decide(704f, 464f)
        assertTrue(top.rail)
        assertEquals(Panes.SIDE_BY_SIDE, top.panes)
        // A third of the landscape screen (a pop-up or 1/3 split): compact.
        assertEquals(Panes.SINGLE, decide(310f, 704f).panes)
    }

    @Test
    fun breakpointsAreMaterials() {
        assertEquals(WidthClass.COMPACT, WindowLayout.widthClass(599.9f))
        assertEquals(WidthClass.MEDIUM, WindowLayout.widthClass(600f))
        assertEquals(WidthClass.MEDIUM, WindowLayout.widthClass(839f))
        assertEquals(WidthClass.EXPANDED, WindowLayout.widthClass(840f))
    }

    @Test
    fun bookPostureSplitsExactlyAtTheHinge() {
        // Inner screen in portrait, half open like a book: the hinge runs down the middle.
        val l = decide(704f, 932f, verticalFold(352f, 932f))
        assertEquals(Panes.SIDE_BY_SIDE, l.panes)
        assertTrue(l.atFold)
        assertEquals(352f, l.firstEnd)
        assertEquals(352f, l.secondStart)
    }

    @Test
    fun bookPostureOnLandscapeOverridesTheUsualSplit() {
        val l = decide(932f, 704f, verticalFold(466f, 704f))
        assertEquals(Panes.SIDE_BY_SIDE, l.panes)
        assertTrue(l.atFold)
        assertEquals(466f, l.firstEnd)
    }

    @Test
    fun aHingeWithWidthLeavesItsWidthBetweenThePanes() {
        val l = decide(841f, 757f, Fold(415f, 0f, 426f, 757f, vertical = true, separating = true))
        assertEquals(Panes.SIDE_BY_SIDE, l.panes)
        assertEquals(415f, l.firstEnd)
        assertEquals(426f, l.secondStart)
    }

    @Test
    fun tabletopPostureSplitsTopAndBottomAtTheHinge() {
        val l = decide(932f, 704f, horizontalFold(352f, 932f))
        assertEquals(Panes.TOP_AND_BOTTOM, l.panes)
        assertTrue(l.atFold)
        assertEquals(352f, l.firstEnd)
        assertEquals(352f, l.secondStart)
        // The rail still follows the width.
        assertTrue(l.rail)
    }

    @Test
    fun tabletopOnThePortraitInnerScreen() {
        val l = decide(704f, 932f, horizontalFold(466f, 704f))
        assertEquals(Panes.TOP_AND_BOTTOM, l.panes)
        assertEquals(466f, l.firstEnd)
    }

    @Test
    fun aFlatFoldDoesNotSplit() {
        // Fully open: Android reports the fold but it doesn't separate anything.
        val book = decide(704f, 932f, verticalFold(352f, 932f, separating = false))
        assertEquals(Panes.SINGLE, book.panes)
        assertFalse(book.atFold)
        val table = decide(932f, 704f, horizontalFold(352f, 932f, separating = false))
        assertEquals(Panes.SIDE_BY_SIDE, table.panes)
        assertFalse(table.atFold)
    }

    @Test
    fun aHingeTooNearTheEdgeIsIgnored() {
        // Split screen where the hinge leaves only a sliver on one side: the usual layout.
        val l = decide(704f, 932f, verticalFold(120f, 932f))
        assertEquals(Panes.SINGLE, l.panes)
        assertFalse(l.atFold)
        val t = decide(932f, 704f, horizontalFold(150f, 932f))
        assertEquals(Panes.SIDE_BY_SIDE, t.panes)
        assertFalse(t.atFold)
    }

    @Test
    fun aHingeOutsideTheAreaIsIgnored() {
        // The other app's half of a split screen has the hinge; this one doesn't.
        val l = decide(464f, 704f, verticalFold(470f, 704f))
        assertEquals(Panes.SINGLE, l.panes)
        val edge = decide(464f, 704f, verticalFold(464f, 704f))
        assertEquals(Panes.SINGLE, edge.panes)
    }

    @Test
    fun aPhoneIsUnchanged() {
        val l = decide(411f, 891f)
        assertEquals(WindowLayout.PHONE.copy(), l)
    }
}
