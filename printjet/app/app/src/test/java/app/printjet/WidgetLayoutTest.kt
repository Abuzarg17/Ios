package app.printjet

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.ExperimentalGlanceRemoteViewsApi
import androidx.glance.appwidget.GlanceRemoteViews
import androidx.test.core.app.ApplicationProvider
import app.printjet.widget.ActionsWidgetContent
import app.printjet.widget.StatusWidgetContent
import app.printjet.widget.WidgetSnapshot
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The widgets drawn by Glance into RemoteViews and laid out like a launcher would, at the sizes
 * launchers really give: nothing may hang off the card, and every ink must be drawn.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WidgetLayoutTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun printer(name: String) =
        DiscoveredPrinter(name, listOf(Endpoint(Transport.IPP, name, "192.168.1.30", 631, mapOf("ty" to name))))

    private fun snapshot(name: String, markers: List<Marker>, reasons: String? = null) =
        WidgetSnapshot.forPrinter(printer(name), WidgetSnapshot())
            .withFacts(PrinterFacts("", "", null, null, "Idle", reasons, emptyList(), true, true, markers = markers))

    /** Six inks, each its own colour so the drawing can be checked for every one of them. */
    private val sixInks = snapshot(
        "EPSON ET-8550 Series", listOf(
            Marker("Black(BK)", 55, listOf("#000000"), "ink"),
            Marker("Cyan(C)", 62, listOf("#00FFFF"), "ink"),
            Marker("Magenta(M)", 40, listOf("#FF00FF"), "ink"),
            Marker("Yellow(Y)", 71, listOf("#FFFF00"), "ink"),
            Marker("Gray(GY)", 80, listOf("#808080"), "ink"),
            Marker("Red(R)", 90, listOf("#FF0000"), "ink")
        ), reasons = "media-empty-error"
    )

    private val unknownLevels = snapshot(
        "Brother DCP-J1050DW", listOf("black", "cyan", "magenta", "yellow").map { Marker("$it ink", null, emptyList(), "ink-cartridge") }
    )

    private val sizes = mapOf(
        "status" to listOf(DpSize(110.dp, 110.dp), DpSize(130.dp, 140.dp), DpSize(150.dp, 150.dp), DpSize(180.dp, 200.dp)),
        "actions" to listOf(DpSize(250.dp, 110.dp), DpSize(250.dp, 130.dp), DpSize(300.dp, 165.dp), DpSize(380.dp, 220.dp))
    )

    @OptIn(ExperimentalGlanceRemoteViewsApi::class)
    private fun render(size: DpSize, content: @Composable () -> Unit): View {
        val result = runBlocking { GlanceRemoteViews().compose(app, size) { content() } }
        val view = result.remoteViews.apply(app, FrameLayout(app))
        val d = app.resources.displayMetrics.density
        view.measure(
            View.MeasureSpec.makeMeasureSpec((size.width.value * d).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((size.height.value * d).toInt(), View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view
    }

    private fun bitmap(view: View): Bitmap =
        Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }

    /** Visible views whose box ends outside the widget, i.e. clipped by the card. */
    private fun overflowing(root: View): List<String> {
        val out = mutableListOf<String>()
        fun walk(v: View, x: Int, y: Int) {
            if (v.visibility != View.VISIBLE || v.width == 0 || v.height == 0) return
            val right = x + v.width
            val bottom = y + v.height
            if (right > root.width + 1 || bottom > root.height + 1) out += "${v.javaClass.simpleName} ends at $right,$bottom of ${root.width}x${root.height}"
            if (v is ViewGroup) for (i in 0 until v.childCount) {
                val c = v.getChildAt(i)
                walk(c, x + c.left, y + c.top)
            }
        }
        walk(root, 0, 0)
        return out
    }

    private fun count(b: Bitmap, argb: Int): Int {
        var n = 0
        for (y in 0 until b.height) for (x in 0 until b.width) if (b.getPixel(x, y) == argb) n++
        return n
    }

    @Test
    fun nothingHangsOffTheCardAtAnySize() {
        for (s in listOf(sixInks, unknownLevels, WidgetSnapshot(), sixInks.copy(job = "Printing a document with a very long name.pdf", jobRunning = true))) {
            for (size in sizes.getValue("status")) {
                val v = render(size) { StatusWidgetContent(s, app) }
                assertEquals("status ${size}: ${overflowing(v)}", emptyList<String>(), overflowing(v))
            }
            for (size in sizes.getValue("actions")) {
                val v = render(size) { ActionsWidgetContent(s, app) }
                assertEquals("actions ${size}: ${overflowing(v)}", emptyList<String>(), overflowing(v))
            }
        }
    }

    @Test
    fun everyOneOfSixInksIsDrawn() {
        // Glance keeps at most 10 children in a row; spacers between six bars made 11 and
        // dropped the last ink.
        val colours = mapOf("cyan" to 0xFF00FFFF, "magenta" to 0xFFFF00FF, "yellow" to 0xFFFFFF00, "grey" to 0xFF808080, "red" to 0xFFFF0000)
        for ((label, size, content) in listOf(
            Triple("status", DpSize(180.dp, 200.dp), @Composable { StatusWidgetContent(sixInks, app) }),
            Triple("status small", DpSize(110.dp, 110.dp), @Composable { StatusWidgetContent(sixInks, app) }),
            Triple("actions", DpSize(300.dp, 180.dp), @Composable { ActionsWidgetContent(sixInks, app) })
        )) {
            val b = bitmap(render(size, content))
            for ((name, argb) in colours) {
                assertTrue("$label: $name ink is drawn", count(b, argb.toInt()) >= 20)
            }
        }
    }

    @Test
    fun levelsThePrinterCantTellDrawNoEmptyCartridges() {
        val track = 0xFFE9EBF0.toInt() // an ink bar's empty part (light theme)
        assertTrue("a printer with levels draws tracks", count(bitmap(render(DpSize(180.dp, 200.dp)) { StatusWidgetContent(sixInks, app) }), track) > 0)
        assertEquals(0, count(bitmap(render(DpSize(180.dp, 200.dp)) { StatusWidgetContent(unknownLevels, app) }), track))
        assertEquals(0, count(bitmap(render(DpSize(300.dp, 180.dp)) { ActionsWidgetContent(unknownLevels, app) }), track))
    }
}
