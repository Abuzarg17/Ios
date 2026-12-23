package app.printjet.markup

import android.graphics.Path

/** What an outline is drawn with: a path on the screen, or the page of a PDF. */
interface Tracer {
    fun move(x: Float, y: Float)
    fun line(x: Float, y: Float)
    fun curve(x1: Float, y1: Float, x2: Float, y2: Float, x: Float, y: Float)
    fun close()
}

class PathTracer(private val path: Path) : Tracer {
    override fun move(x: Float, y: Float) = path.moveTo(x, y)
    override fun line(x: Float, y: Float) = path.lineTo(x, y)
    override fun curve(x1: Float, y1: Float, x2: Float, y2: Float, x: Float, y: Float) = path.cubicTo(x1, y1, x2, y2, x, y)
    override fun close() = path.close()
}

/** The shapes in the order they are offered; [filled] ones have an inside. [ratio] is width by height at first. */
enum class ShapeKind(val label: String, val filled: Boolean, val ratio: Float) {
    RECTANGLE("Rectangle", true, 1f),
    OVAL("Oval", true, 1f),
    PENTAGON("Pentagon", true, 1.05f),
    TRIANGLE("Triangle", true, 1.15f),
    HEXAGON("Hexagon", true, 1.15f),
    STAR("Star", true, 1.05f),
    ROUNDED("Rounded rectangle", true, 1f),
    BUBBLE("Speech bubble", true, 1.3f),
    ARROW("Arrow", true, 1.6f),
    THIN_ARROW("Thin arrow", false, 2.5f),
    CHECK("Check", false, 1.2f),
    LINE("Line", false, 8f),
    CROSS("Cross", false, 1f),
    WAVE("Wave", false, 3f);

    /** Its outline in a box of [w] x [h], [inset] from the edges so that the border stays inside. */
    fun trace(to: Tracer, w: Float, h: Float, inset: Float) {
        val i = inset.coerceAtMost(minOf(w, h) * 0.45f)
        fun x(part: Float) = i + (w - 2 * i) * part
        fun y(part: Float) = i + (h - 2 * i) * part
        fun lines(closed: Boolean, vararg p: Float) {
            to.move(x(p[0]), y(p[1]))
            for (k in 2 until p.size step 2) to.line(x(p[k]), y(p[k + 1]))
            if (closed) to.close()
        }
        when (this) {
            RECTANGLE -> lines(true, 0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f)
            OVAL -> to.oval(x(0f), y(0f), x(1f), y(1f))
            PENTAGON -> lines(true, 0.5f, 0f, 1f, 0.382f, 0.809f, 1f, 0.191f, 1f, 0f, 0.382f)
            TRIANGLE -> lines(true, 0.5f, 0f, 1f, 1f, 0f, 1f)
            HEXAGON -> lines(true, 0.25f, 0f, 0.75f, 0f, 1f, 0.5f, 0.75f, 1f, 0.25f, 1f, 0f, 0.5f)
            STAR -> lines(
                true, 0.5f, 0f, 0.618f, 0.382f, 1f, 0.382f, 0.691f, 0.618f, 0.809f, 1f, 0.5f, 0.764f, 0.191f, 1f, 0.309f, 0.618f, 0f, 0.382f, 0.382f, 0.382f
            )
            ROUNDED -> to.rounded(x(0f), y(0f), x(1f), y(1f), minOf(w, h) * 0.2f, null)
            BUBBLE -> to.rounded(x(0f), y(0f), x(1f), y(0.78f), minOf(w, h) * 0.16f, y(1f))
            ARROW -> lines(true, 0f, 0.28f, 0.55f, 0.28f, 0.55f, 0f, 1f, 0.5f, 0.55f, 1f, 0.55f, 0.72f, 0f, 0.72f)
            THIN_ARROW -> {
                lines(false, 0f, 0.5f, 1f, 0.5f)
                // As long as it is high, so the head doesn't get flat in a long arrow.
                val back = x(1f) - minOf((h - 2 * i) * 0.6f, (w - 2 * i) * 0.5f)
                to.move(back, y(0f))
                to.line(x(1f), y(0.5f))
                to.line(back, y(1f))
            }
            CHECK -> lines(false, 0f, 0.55f, 0.35f, 1f, 1f, 0f)
            LINE -> lines(false, 0f, 0.5f, 1f, 0.5f)
            CROSS -> {
                lines(false, 0f, 0f, 1f, 1f)
                lines(false, 1f, 0f, 0f, 1f)
            }
            WAVE -> {
                to.move(x(0f), y(0.5f))
                for (n in 0 until 4) {
                    // Half a swing each, up and down in turn; a curve reaches three quarters of the way to its handles.
                    val peak = if (n % 2 == 0) 0.5f - 0.6667f else 0.5f + 0.6667f
                    val a = n / 4f
                    to.curve(x(a + 0.0911f), y(peak), x(a + 0.1589f), y(peak), x(a + 0.25f), y(0.5f))
                }
            }
        }
    }
}

/** The marks of a form. */
enum class MarkKind(val label: String) {
    DOT("Dot"), CHECK("Check"), CROSS("Cross");

    /** How thick its lines are, as a part of its size; the dot is filled instead. */
    val line: Float get() = 0.14f

    fun trace(to: Tracer, w: Float, h: Float) = when (this) {
        DOT -> to.oval(w * 0.1f, h * 0.1f, w * 0.9f, h * 0.9f)
        CHECK -> ShapeKind.CHECK.trace(to, w, h, minOf(w, h) * (line / 2 + 0.03f))
        CROSS -> ShapeKind.CROSS.trace(to, w, h, minOf(w, h) * (line / 2 + 0.05f))
    }
}

/** How far a curve's handles are from its ends to look like a quarter of a circle. */
private const val ROUND = 0.5523f

private fun Tracer.oval(l: Float, t: Float, r: Float, b: Float) = rounded(l, t, r, b, null, null)

/** A box with corners of [radius] (null: all round), with a speech bubble's tail down to [tail]. */
private fun Tracer.rounded(l: Float, t: Float, r: Float, b: Float, radius: Float?, tail: Float?) {
    val rx = minOf(radius ?: Float.MAX_VALUE, (r - l) / 2)
    val ry = minOf(radius ?: Float.MAX_VALUE, (b - t) / 2)
    val cx = rx * (1 - ROUND)
    val cy = ry * (1 - ROUND)
    move(l + rx, t)
    line(r - rx, t)
    curve(r - cx, t, r, t + cy, r, t + ry)
    line(r, b - ry)
    curve(r, b - cy, r - cx, b, r - rx, b)
    if (tail != null) {
        line(l + (r - l) * 0.45f, b)
        line(l + (r - l) * 0.2f, tail)
        line(l + (r - l) * 0.25f, b)
    }
    line(l + rx, b)
    curve(l + cx, b, l, b - cy, l, b - ry)
    line(l, t + ry)
    curve(l, t + cy, l + cx, t, l + rx, t)
    close()
}

/** A finger's movement as curves through the middles between its points, so it has no corners. */
fun Stroke.trace(to: Tracer) {
    val p = points
    to.move(p[0].x, p[0].y)
    if (p.size == 1) return to.line(p[0].x, p[0].y)
    var at = (p[0] + p[1]) / 2f
    to.line(at.x, at.y)
    for (i in 1 until p.size - 1) {
        val end = (p[i] + p[i + 1]) / 2f
        val a = at + (p[i] - at) * (2f / 3)
        val b = end + (p[i] - end) * (2f / 3)
        to.curve(a.x, a.y, b.x, b.y, end.x, end.y)
        at = end
    }
    to.line(p.last().x, p.last().y)
}
