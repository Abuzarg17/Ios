package app.printjet.measure

import androidx.compose.ui.geometry.Offset
import kotlin.math.abs

/** A point set in the photo, in its pixels; [n] counts them in the order they were set. */
data class Spot(val at: Offset, val n: Int)

/**
 * The line that is being measured, from point to point. While [drawing], a live line runs from
 * the last point to the pointer. Nothing here knows the screen or the size of things: distances
 * come from a [Plane].
 */
data class Outline(val spots: List<Spot> = emptyList(), val drawing: Boolean = false, val closed: Boolean = false) {

    /** What + would do with the pointer where it is. */
    enum class Next { START, ADD, CLOSE, STOP, CARRY_ON, NOTHING }

    /** The first or the last point, whichever the pointer is within [reach] of; the first one goes first. */
    fun near(pointer: Offset, reach: Float): Offset? =
        if (closed) null else listOfNotNull(spots.firstOrNull(), spots.lastOrNull()).firstOrNull { (it.at - pointer).getDistance() <= reach }?.at

    /** [pointer] as [near] gave it, if it was near a point. */
    fun next(pointer: Offset, plane: Plane): Next = when {
        plane.at(pointer) == null || closed -> Next.NOTHING
        spots.isEmpty() -> Next.START
        !drawing -> if (pointer == spots.first().at || pointer == spots.last().at) Next.CARRY_ON else Next.NOTHING
        pointer == spots.last().at -> Next.STOP
        // Two points don't enclose anything.
        pointer == spots.first().at -> if (spots.size > 2 && fits(pointer, plane)) Next.CLOSE else Next.NOTHING
        fits(pointer, plane) -> Next.ADD
        else -> Next.NOTHING
    }

    /** After a tap on +. */
    fun plus(pointer: Offset, plane: Plane): Outline = when (next(pointer, plane)) {
        Next.NOTHING -> this
        Next.START, Next.ADD -> copy(spots = spots + Spot(pointer, (spots.maxOfOrNull { it.n } ?: 0) + 1), drawing = true)
        Next.CLOSE -> copy(drawing = false, closed = true)
        Next.STOP -> copy(drawing = false)
        // From the first point: the line is taken from its other end.
        Next.CARRY_ON -> copy(spots = if (pointer == spots.last().at) spots else spots.reversed(), drawing = true)
    }

    /**
     * One step back. While drawing, that is only to stop; a closed shape opens again. Then the
     * newest point goes, which is always at one of the two ends.
     */
    fun undo(): Outline =
        if (drawing || closed) copy(drawing = false, closed = false) else copy(spots = spots.filter { s -> s.n != spots.maxOf { it.n } })

    /** The length of every line in metres, with the one that closes the shape; null for a line with an end off the surface. */
    fun lengths(plane: Plane): List<Double?> {
        val places = spots.map { plane.at(it.at) }
        return (places + if (closed) listOf(places.first()) else emptyList()).zipWithNext { a, b -> if (a == null || b == null) null else a.to(b) }
    }

    /** Where the points are on the surface; null when it doesn't reach one of them, as its corners were moved since. */
    fun places(plane: Plane): List<Place>? = spots.mapNotNull { plane.at(it.at) }.takeIf { it.size == spots.size }

    private fun total(plane: Plane) = lengths(plane).sumOf { it ?: 0.0 }

    /**
     * The end of the live line on the surface: where the pointer is, or as far towards it as is
     * left of [MOST]. Null when there is no live line.
     */
    fun live(pointer: Offset, plane: Plane): Place? {
        val from = plane.at(spots.lastOrNull()?.at ?: return null) ?: return null
        val to = plane.at(pointer) ?: return null
        if (!drawing) return null
        val far = from.to(to)
        val left = (MOST - total(plane)).coerceAtLeast(0.0)
        if (far <= left) return to
        return Place(from.x + (to.x - from.x) * left / far, from.y + (to.y - from.y) * left / far)
    }

    private fun fits(pointer: Offset, plane: Plane): Boolean {
        val from = plane.at(spots.last().at) ?: return false
        return total(plane) + from.to(plane.at(pointer) ?: return false) <= MOST
    }

    companion object {
        /** All lines together, in metres. */
        const val MOST = 100.0

        /** What [places] enclose, in square metres. */
        fun area(places: List<Place>): Double =
            abs(places.indices.sumOf { i -> val (a, b) = places[i] to places[(i + 1) % places.size]; a.x * b.y - b.x * a.y }) / 2
    }
}

/** A finished measurement, in metres: what the drawing shows. */
data class Measured(val places: List<Place>, val closed: Boolean) {
    val lines: List<Pair<Place, Place>> = places.zipWithNext() + if (closed && places.size > 2) listOf(places.last() to places.first()) else emptyList()
    val total: Double = lines.sumOf { (a, b) -> a.to(b) }

    /** Null for an open line, and where nothing is enclosed. */
    val area: Double? = if (closed && places.size > 2) Outline.area(places).takeIf { it > 0 } else null
}
