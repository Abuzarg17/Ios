package app.printjet.share

import android.app.Application
import android.os.Environment
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Saving to the gallery and Downloads on Android 9 and older, where PrintJet writes the files itself. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ShelfTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Suppress("DEPRECATION")
    private val album = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "PrintJet")

    private fun file(name: String) = File(app.filesDir, name).apply { writeText(name) }

    @Test
    fun takenNamesGetANumberAndAFailureLeavesNothing() = runBlocking {
        Shelf.GALLERY.keep(app, listOf(file("a.jpg"), file("b.jpg")))
        Shelf.GALLERY.keep(app, listOf(file("a.jpg")))
        assertEquals(setOf("a.jpg", "b.jpg", "a_1.jpg"), album.list()!!.toSet())
        assertTrue(runCatching { Shelf.GALLERY.keep(app, listOf(file("c.jpg"), File(app.filesDir, "gone.jpg"))) }.isFailure)
        assertEquals("what was there stays", setOf("a.jpg", "b.jpg", "a_1.jpg"), album.list()!!.toSet())
    }
}
