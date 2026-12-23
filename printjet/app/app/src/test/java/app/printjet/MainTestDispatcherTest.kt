package app.printjet

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MainTestDispatcherTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val onMain = ConcurrentHashMap<String, Boolean>()

    private fun note(what: String) {
        onMain[what] = Looper.myLooper() == Looper.getMainLooper()
    }

    private suspend fun work(name: String) {
        note("$name begins")
        withContext(Dispatchers.IO) { note("$name reads") }
        note("$name goes on")
        withContext(Dispatchers.Default) { withContext(Dispatchers.IO) { note("$name writes") } }
        note("$name ends")
    }

    /** Everything as on a phone: the screen's work on the main thread, reading and writing beside it. */
    @Test
    fun effectsStayOnTheMainThreadAndTheirWorkInTheBackground() {
        lateinit var scope: CoroutineScope
        rule.setContent {
            scope = rememberCoroutineScope()
            LaunchedEffect(Unit) { work("effect") }
        }
        rule.runOnUiThread {
            scope.launch { work("scope") }
            scope.launch(Dispatchers.Main.immediate) { work("main") }
        }
        val names = listOf("effect", "scope", "main")
        rule.until { names.all { onMain.containsKey("$it ends") } }
        assertEquals(names.flatMap { listOf("$it begins", "$it goes on", "$it ends") }.toSet(), onMain.filterValues { it }.keys)
        assertEquals(names.flatMap { listOf("$it reads", "$it writes") }.toSet(), onMain.filterValues { !it }.keys)
    }
}
