package app.printjet.camera

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import app.printjet.scan.Corners
import kotlin.math.abs

/** How the paper in the live picture lies. */
enum class Fit { NONE, FAR, GOOD }

/** What the camera tells the user while it looks for edges. */
enum class Hint(val text: String) {
    LOOKING("Looking for the edges…"),
    CLOSER("Go closer."),
    STILL("Hold still."),
    NOT_FOUND("No edges found. Manual takes the photo without them."),
    TAKEN("Taken. Ready for the next one.")
}

/** The rules of the camera, without a camera. */
object CameraRules {

    /** A sheet is big enough when it takes this part of the picture's width or height. */
    private const val BIG = 0.65f

    /** In a frame: smaller than this in both directions is too far away; outside of the frame made this much larger is beside it. */
    private const val SMALL = 0.8f
    private const val AROUND = 1.15f

    /** A bank card's height to its width, and an open passport's. */
    private const val CARD = 0.631f
    private const val PASSPORT = 1.42f

    /** The most a pinch enlarges. */
    const val MOST_ZOOM = 2.5f

    private const val SPARE = 50L * 1024 * 1024

    private val Corners.box: Rect get() = Rect(all.minOf { it.x }, all.minOf { it.y }, all.maxOf { it.x }, all.maxOf { it.y })

    /** Whether paper at [seen] fills enough of a picture of [size]. */
    fun fit(seen: Corners?, size: Size): Fit = when {
        seen == null -> Fit.NONE
        seen.box.let { it.width >= size.width * BIG || it.height >= size.height * BIG } -> Fit.GOOD
        else -> Fit.FAR
    }

    /** Whether what was [seen] is what the [frame] is for. */
    fun fit(seen: Corners?, frame: Rect): Fit {
        val box = seen?.box ?: return Fit.NONE
        if (box.width < frame.width * SMALL && box.height < frame.height * SMALL) return Fit.FAR
        val around = Rect(frame.center - Offset(frame.width, frame.height) * (AROUND / 2), Size(frame.width, frame.height) * AROUND)
        return if (box.left >= around.left && box.top >= around.top && box.right <= around.right && box.bottom <= around.bottom) Fit.GOOD else Fit.NONE
    }

    /** The frame of [outline] in a picture of [area], where a dp is [dp] pixels; null for a mode without one. */
    fun frame(outline: Outline, area: Size, dp: Float): Rect? {
        val size = when (outline) {
            // 40 dp to the left and right, and above and below where the picture is wide.
            Outline.CARD -> minOf(area.width - 80 * dp, (area.height - 80 * dp) / CARD).let { Size(it, it * CARD) }
            Outline.PASSPORT -> minOf((area.height - 120 * dp) / PASSPORT, area.width - 80 * dp).let { Size(it, it * PASSPORT) }
            else -> return null
        }
        if (size.width <= 0) return null
        return Rect(Offset((area.width - size.width) / 2, (area.height - size.height) / 2), size)
    }

    /** What must be free before another photo, with [taken] bytes of photos already: they are copied, and a document is made of them. */
    fun needed(taken: Long): Long = taken * 3 + SPARE

    /** The next zoom of the button: 2x from 1x, and from anything else back to 1x. */
    fun nextZoom(now: Float): Float = if (abs(now - 1f) < 0.05f) 2f else 1f

    fun zoom(wanted: Float, least: Float, most: Float): Float = wanted.coerceIn(least, minOf(most, MOST_ZOOM).coerceAtLeast(least))

    /**
     * The corners of a photo: those [found] in it, if they agree with the ones the user saw [live]
     * or there were none; otherwise what was seen is what is meant. All from 0 to 1.
     */
    fun meant(live: Corners?, found: Corners?): Corners? = when {
        live == null -> found
        found == null -> live
        live.all.zip(found.all).all { (a, b) -> (a - b).getDistance() < 0.06f } -> found
        else -> live
    }
}

/**
 * Whether the paper lies still: for a second within 12 of where it was. From then on it counts as
 * still until it is more than 36 from there, so that a hand's shaking doesn't stop the count.
 * Places are measured in a picture 640 long; times in milliseconds.
 */
class Steady {
    enum class State { LOST, MOVING, STEADY }

    private var first = 0L
    private var last = 0L
    private var sum = Offset.Zero
    private var count = 0
    /** Where it was when it had been still long enough. */
    private var held: Offset? = null

    /** Its middle is [at], or it isn't seen, at [now]. */
    fun see(at: Offset?, now: Long): State {
        if (count > 0 && now - last > GAP) count = 0
        if (at == null) return state(now)
        if (count == 0) held = null
        val from = held ?: if (count == 0) at else sum / count.toFloat()
        val off = (at - from).getDistance()
        if (count == 0 || off > if (held == null) STILL else GONE) {
            held = null
            first = now
            sum = Offset.Zero
            count = 0
        }
        sum += at
        count++
        last = now
        if (held == null && now - first >= LONG) held = at
        return if (off > GONE) State.LOST else state(now)
    }

    /** What is so at [now] if nothing new was seen. */
    fun state(now: Long): State = when {
        count == 0 || now - last > GAP -> State.LOST
        last - first >= LONG -> State.STEADY
        else -> State.MOVING
    }

    companion object {
        private const val STILL = 12f
        /** Paper that moved this far is another one, or in another place. */
        const val GONE = 36f
        private const val LONG = 1000L
        private const val GAP = 300L
    }
}

/**
 * Takes the photo by itself: once the paper lies well and still it counts 3-2-1, unless something
 * changes meanwhile. After a photo it waits until that paper has gone, so none is taken twice;
 * with [waits] it does so from the start. The camera tells it what it sees ([see]), and asks it
 * often what to show ([at]). Times are in milliseconds.
 */
class AutoShutter(now: Long, waits: Boolean = false) {

    /** What shows; [take]: now. */
    data class Step(val hint: Hint, val count: Int? = null, val take: Boolean = false)

    private val steady = Steady()
    private var fit = Fit.NONE
    private var waiting = waits
    private var counting: Long? = null

    /** Where the paper was last, where it was when its photo was taken, and when it was last there. */
    private var last: Offset? = null
    private var taken: Offset? = null
    private var near = now

    /** Since when the pictures show no paper; null while they do, or none came. */
    private var bare: Long? = null
    /** When it last lay as it should, or was only too small. */
    private var useful = now

    private var hint = if (waits) Hint.TAKEN else Hint.LOOKING
    private var next = hint
    private var since = now

    fun see(middle: Offset?, fit: Fit, now: Long) {
        val state = steady.see(middle, now)
        if (middle == null) {
            // Only pictures show that it has gone: not the time in which none came.
            if (now - (bare ?: now.also { bare = it }) >= AWAY) waiting = false
            return
        }
        bare = null
        if (state == Steady.State.LOST) counting = null
        if (waiting) {
            // One wrong look isn't another page: it has to stay elsewhere.
            val from = taken ?: middle.also { taken = it }
            if ((middle - from).getDistance() <= Steady.GONE) near = now else if (now - near >= AWAY) waiting = false
        }
        last = middle
        this.fit = fit
        if (fit != Fit.NONE) useful = now
        if (fit != Fit.GOOD) counting = null
    }

    fun at(now: Long): Step {
        val state = steady.state(now)
        if (state == Steady.State.LOST) {
            fit = Fit.NONE
            counting = null
        }
        if (!waiting && fit == Fit.GOOD && state == Steady.State.STEADY && counting == null) counting = now
        if (state != Steady.State.STEADY) counting = null
        val from = counting
        if (from != null && now - from >= 3 * STEP) return Step(Hint.STILL, take = true)
        say(
            when {
                waiting -> Hint.TAKEN
                fit == Fit.GOOD -> Hint.STILL
                fit == Fit.FAR -> Hint.CLOSER
                now - useful >= PATIENCE -> Hint.NOT_FOUND
                else -> Hint.LOOKING
            }, now
        )
        return Step(hint, from?.let { 3 - ((now - it) / STEP).toInt() })
    }

    /** The words change only when what they say has been so for a moment: they are read, and read out. */
    private fun say(new: Hint, now: Long) {
        if (new != next) {
            next = new
            since = now
        }
        if (next != hint && (now - since >= CALM || next == Hint.TAKEN || next == Hint.NOT_FOUND)) hint = next
    }

    /** It looks again after a question or another screen: what it didn't see meanwhile hasn't gone. */
    fun resumed(now: Long) {
        bare = null
        near = now
        useful = now
    }

    /** A photo was taken, by hand too. */
    fun taken(now: Long) {
        counting = null
        waiting = true
        taken = last
        near = now
        bare = null
        useful = now
    }

    companion object {
        const val STEP = 950L
        private const val PATIENCE = 5000L
        private const val AWAY = 600L
        private const val CALM = 400L
    }
}
