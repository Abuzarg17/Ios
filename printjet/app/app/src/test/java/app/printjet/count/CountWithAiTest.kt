package app.printjet.count

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.ui.geometry.Rect
import androidx.test.core.app.ApplicationProvider
import app.printjet.ai.Claude
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The five made photos with the real AI, which costs money and needs its key: only when
 * PRINTJET_COUNT_AI names a folder for the marked pictures and the build has the key
 * (see the agent notes on counting). What was found and what is really there is printed.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class CountWithAiTest {

    @Test
    fun theFivePhotosAreCounted() {
        val out = System.getenv("PRINTJET_COUNT_AI")
        assumeTrue("needs PRINTJET_COUNT_AI and the AI's key", out != null && Claude.available)
        val app = ApplicationProvider.getApplicationContext<Application>()
        val counter = Counter(File(app.cacheDir, "count"))
        val wrong = mutableListOf<String>()
        fun check(p: MadePhoto, name: String, things: List<Rect>, count: suspend (Photo) -> List<Rect>) {
            val photo = Photo(p.write(File(out!!)), p.picture.width, p.picture.height)
            val found = runBlocking { count(photo) }
            // A mark is right if its middle is in a thing that has no other mark.
            val hit = things.count { t -> found.count { t.contains(it.center) } == 1 }
            println("$name: ${found.size} marks, ${things.size} there, $hit of them marked once")
            if (found.size != things.size || hit != things.size) wrong += name
            val page = CountPage().draw(p.picture, photo, found, 2400)
            FileOutputStream(File(out, "$name-marked.png")).use { page.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        for (p in CountPhotos.all) {
            if (p.kind != CountKind.OTHER) check(p, p.name, p.things) { counter.count(it, p.kind, null) }
            else {
                val one = p.things.first()
                check(p, "${p.name}-all", p.things) { photo ->
                    val frame = checkNotNull(counter.borders(photo, one.center)) { "nothing found at the tap" }
                    println("borders of the example: $frame, really $one")
                    counter.count(photo, p.kind, frame)
                }
                check(p, "${p.name}-${p.words}", p.things.take(CountPhotos.RED)) { counter.count(it, p.kind, one, p.words) }
            }
        }
        assertEquals("photos that aren't counted right", emptyList<String>(), wrong)
    }
}
