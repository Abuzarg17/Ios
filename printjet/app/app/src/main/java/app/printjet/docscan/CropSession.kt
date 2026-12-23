package app.printjet.docscan

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import app.printjet.scan.Corners
import app.printjet.scan.Flat
import app.printjet.scan.ScanPage

/** How a step in the crop came about: Expand and Auto can't be repeated right after themselves. */
enum class CropBy { START, DRAG, EXPAND, AUTO }

/** A page while its crop is set: its whole picture is [width] x [height] pixels once upright, as the frame's corners are here. */
class CropPage(val page: ScanPage, val width: Float, val height: Float) {
    val whole = Corners.all(width, height)
    internal val start: Corners = page.corners?.turned(page.rotation, width, height) ?: whole
}

/**
 * Cropping: a copy of all pages, each with its own steps for Undo, until all are saved together.
 * [notFound]: opened by itself, at a page whose edges weren't found.
 */
@Stable
class CropSession(val pages: List<CropPage>, val start: Int, val notFound: Set<String> = emptySet()) {

    private val steps = mutableStateMapOf<String, List<Pair<CropBy, Corners>>>()

    /** Where the finger has it, before the drag ends and becomes a step. */
    private val dragged = mutableStateMapOf<String, Corners>()

    /** The page that shows. */
    var at by mutableIntStateOf(start)

    /** The result instead of the frame. */
    var preview by mutableStateOf(false)

    /** Expand or Auto was just used and could be used on the other pages too. */
    var offer by mutableStateOf<CropBy?>(null)

    /** The page on which it was used. */
    var offeredBy: CropPage? = null
        private set

    fun offer(by: CropBy, page: CropPage) {
        offer = by.takeIf { pages.size > 1 }
        offeredBy = page
    }

    private fun of(p: CropPage) = steps[p.page.id] ?: listOf(CropBy.START to p.start)

    fun corners(p: CropPage): Corners = dragged[p.page.id] ?: of(p).last().second

    fun last(p: CropPage): CropBy = of(p).last().first

    fun canUndo(p: CropPage): Boolean = of(p).size > 1

    fun drag(p: CropPage, to: Corners) {
        dragged[p.page.id] = to
    }

    /** The finger let go: one step. */
    fun dragged(p: CropPage) {
        val to = dragged.remove(p.page.id) ?: return
        if (to != of(p).last().second) step(p, CropBy.DRAG, to)
        offer = null
    }

    fun step(p: CropPage, by: CropBy, to: Corners) {
        steps[p.page.id] = of(p) + (by to to)
    }

    /** The pages where the switch for curves was used, and how it is now. */
    private val flatten = mutableStateMapOf<String, Boolean>()

    /** How pages are bent, each with the corners it was found for; no shape: it couldn't be found. */
    private val shapes = mutableStateMapOf<String, Pair<Corners, Flat?>>()

    /** Whether the page is to be made flat. */
    fun flattens(p: CropPage): Boolean = flatten[p.page.id] ?: (p.page.unrolled != null)

    fun flatten(p: CropPage, on: Boolean) {
        flatten[p.page.id] = on
    }

    private fun known(p: CropPage): Pair<Corners, Flat?>? = (shapes[p.page.id] ?: p.page.flat?.let { p.start to it })?.takeIf { it.first == corners(p) }

    /** The crop is another than the page's shape was found for, or it wasn't looked for yet. */
    fun isShapeOpen(p: CropPage): Boolean = known(p) == null

    fun shape(p: CropPage): Flat? = known(p)?.second

    fun found(p: CropPage, at: Corners, shape: Flat?) {
        shapes[p.page.id] = at to shape
    }

    /** The page as it will be. */
    fun cropped(p: CropPage): ScanPage {
        val to = corners(p)
        val page = if (to == p.start) p.page else p.page.copy(corners = to.takeIf { it != p.whole }?.stored(p.page.rotation, p.width, p.height))
        return page.flattened(if (flattens(p)) shape(p) else null)
    }

    fun undo(p: CropPage) {
        if (canUndo(p)) steps[p.page.id] = of(p).dropLast(1)
        offer = null
    }

    val changed: Boolean get() = pages.any { corners(it) != it.start || flattens(it) != (it.page.unrolled != null) }

    /** The pages that changed, as they are to be kept. */
    fun result(): Map<String, ScanPage> = pages.map { cropped(it) }.filterIndexed { i, p -> p != pages[i].page }.associateBy { it.id }
}

/** The corners in the picture turned clockwise by [degrees], which makes it [width] x [height]; the first is again the left upper one. */
internal fun Corners.turned(degrees: Int, width: Float, height: Float): Corners {
    val points = all.map { (x, y) ->
        when (degrees) {
            90 -> Offset(width - y, x)
            180 -> Offset(width - x, height - y)
            270 -> Offset(y, height - x)
            else -> Offset(x, y)
        }
    }
    return Corners.of(List(4) { points[(it - degrees / 90).mod(4)] })
}

/** Back from [turned]: [width] and [height] are still those of the turned picture. */
internal fun Corners.stored(degrees: Int, width: Float, height: Float): Corners =
    if (degrees % 180 == 0) turned((360 - degrees) % 360, width, height) else turned(360 - degrees, height, width)
