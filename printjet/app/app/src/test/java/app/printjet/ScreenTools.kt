package app.printjet

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.WindowManager.LayoutParams
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.robolectric.Shadows.shadowOf

// What the tests of the tools' screens share.

/** Compose's rule for a screen, with its effects on the main thread as on a phone: see [MainTestDispatcher]. */
@OptIn(ExperimentalTestApi::class)
inline fun <reified A : ComponentActivity> screenRule() = createAndroidComposeRule<A>(MainTestDispatcher())

/** Runs the app until [done]; fails after [seconds] and says what is on the screen then. Work on other threads gets time to finish. */
fun AndroidComposeTestRule<*, out ComponentActivity>.until(seconds: Int = 15, done: () -> Boolean) = try {
    waitUntil(seconds * 1000L) { shadowOf(Looper.getMainLooper()).idle(); done() }
} catch (e: ComposeTimeoutException) {
    throw AssertionError("Still not so after $seconds seconds. On the screen: ${words()}", e)
}

private fun AndroidComposeTestRule<*, out ComponentActivity>.words() = runCatching {
    onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text) or SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription))
        .fetchSemanticsNodes()
        .joinToString(" · ") { n -> listOf(SemanticsProperties.Text, SemanticsProperties.ContentDescription).mapNotNull { n.config.getOrNull(it)?.joinToString() }.joinToString("/") }
}.getOrElse { "can't be read (${it.message})" }

/** Runs [block] on the main thread and waits for it, with the looper going: what it runs may need that thread too. */
fun <T> onMain(seconds: Int = 15, block: suspend () -> T): T {
    val work = CoroutineScope(Dispatchers.Main.immediate).async { block() }
    val end = System.currentTimeMillis() + seconds * 1000L
    while (!work.isCompleted) {
        shadowOf(Looper.getMainLooper()).idle()
        check(System.currentTimeMillis() < end) { "Not done after $seconds seconds." }
        Thread.sleep(2)
    }
    return runBlocking { work.await() }
}

/**
 * Saves the screen as [name].png in the folder $PRINTJET_SHOTS, for somebody to look at, with
 * the menus, dialogs and sheets over it. Does nothing when that isn't set, so tests can keep it.
 */
fun AndroidComposeTestRule<*, out ComponentActivity>.shot(name: String) {
    val folder = System.getenv("PRINTJET_SHOTS") ?: return
    waitForIdle()
    mainClock.advanceTimeBy(1000)
    waitForIdle()
    val host = activity.window.decorView
    val picture = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(picture)
    for ((view, p) in windows()) {
        if (view.visibility != View.VISIBLE) continue
        if (view.width == 0 || view.height == 0) {
            fun spec(size: Int, wanted: Int) = View.MeasureSpec.makeMeasureSpec(size, if (wanted == LayoutParams.MATCH_PARENT) View.MeasureSpec.EXACTLY else View.MeasureSpec.AT_MOST)
            view.measure(spec(host.width, p.width), spec(host.height, p.height))
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        }
        if (p.flags and LayoutParams.FLAG_DIM_BEHIND != 0) canvas.drawColor((p.dimAmount * 255).toInt() shl 24)
        canvas.save()
        when {
            view === host -> Unit
            p.type == LayoutParams.TYPE_APPLICATION -> canvas.translate((host.width - view.width) / 2f, (host.height - view.height) / 2f)
            else -> canvas.translate(p.x.toFloat(), p.y.toFloat())
        }
        view.draw(canvas)
        canvas.restore()
    }
    File(folder).mkdirs()
    FileOutputStream(File(folder, "$name.png")).use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    picture.recycle()
}

/** Every window there is, the lowest first: the screen, then dialogs and menus. */
@Suppress("UNCHECKED_CAST")
private fun windows(): List<Pair<View, LayoutParams>> {
    val global = Class.forName("android.view.WindowManagerGlobal")
    val one = global.getMethod("getInstance").invoke(null)
    fun list(field: String) = (global.getDeclaredField(field).apply { isAccessible = true }.get(one) as List<*>).toList()
    return (list("mViews") as List<View>).zip(list("mParams") as List<LayoutParams>)
}
