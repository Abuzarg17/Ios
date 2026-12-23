package app.printjet.passport

import android.app.Application
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The editor's buttons end to end on the demo sitter: Remove background (the flood fill here, as
 * ML Kit can't run under Robolectric), Edge sensitivity, Restore original, and each Save button
 * writing a real file through the content resolver.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PassportFlowTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun idleUntil(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (!done()) {
            assertTrue("timed out waiting for $what", System.currentTimeMillis() < end)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            Thread.sleep(20)
        }
    }

    private fun editor(): PassportViewModel {
        val vm = PassportViewModel(app, SavedStateHandle())
        vm.loadDemo(DemoPortrait.draw(), DemoPortrait.FACE)
        idleUntil("the first check") { vm.checks.isNotEmpty() && vm.sheetPreview != null }
        return vm
    }

    private fun transparent(img: PassportImage): Int {
        var n = 0
        for (i in 0 until img.width * img.height) if ((img.pixels[i * 4 + 3].toInt() and 255) == 0) n++
        return n
    }

    @Test
    fun removeBackgroundEdgeSensitivityAndRestore() {
        val vm = editor()
        val original = vm.original!!
        assertSame(original.bitmap, vm.shown)

        vm.toggleBackground()
        idleUntil("the cut-out") { vm.removed && vm.busy == null && vm.cutout != null }
        assertFalse("no person model here: the flood fill and its slider", vm.aiUsed)
        // The demo's suit reaches both bottom corners, so SnapForge's edge average misses the wall
        // at the default sensitivity (its own behaviour): next to nothing is cleared.
        assertTrue(transparent(vm.cutout!!) < 100)
        idleUntil("the cut-out shown") { vm.shown !== original.bitmap }

        // Edge sensitivity re-runs the fill once the slider stops.
        val first = vm.cutout
        vm.changeTolerance(160f)
        idleUntil("the second fill") { vm.cutout !== first }
        assertTrue(transparent(vm.cutout!!) > 300_000)
        assertTrue(vm.checks.any { it.label == "Background is plain" })

        // Restore original shows the photo again; Remove background brings back the same cut-out.
        val cut = vm.cutout
        vm.toggleBackground()
        assertFalse(vm.removed)
        idleUntil("the original shown") { vm.shown === original.bitmap }
        vm.changeTolerance(40f) // hidden while restored: must not re-run
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        assertSame(cut, vm.cutout)
        vm.toggleBackground()
        assertTrue(vm.removed)
        assertSame(cut, vm.cutout)
    }

    @Test
    fun everySaveButtonWritesItsFile() {
        val vm = editor()
        val india = vm.preset
        val dir = File(app.cacheDir, "saved").apply { mkdirs() }

        fun save(file: PassportFile, name: String): ByteArray {
            val out = File(dir, name).apply { delete() }
            vm.save(file, Uri.fromFile(out))
            idleUntil("$name to be written") { out.length() > 0 && vm.busy == null }
            return out.readBytes()
        }
        fun dpi(b: ByteArray) = ((b[14].toInt() and 255) shl 8) or (b[15].toInt() and 255)

        val single = save(PassportFile.SINGLE, "single.jpg")
        val decoded = BitmapFactory.decodeByteArray(single, 0, single.size)
        assertEquals(india.w, decoded.width)
        assertEquals(india.h, decoded.height)
        assertEquals(india.dpi, dpi(single))
        assertTrue(single.size in india.minKb!! * 1024..india.maxKb!! * 1024)
        assertTrue(vm.toast!!.second.startsWith("Photo saved: 630 × 810 px"))

        val sheet = save(PassportFile.SHEET, "sheet.jpg")
        val s = BitmapFactory.decodeByteArray(sheet, 0, sheet.size)
        assertEquals(1800 to 1200, s.width to s.height)
        assertEquals(300, dpi(sheet))

        val marks = save(PassportFile.CUT_MARKS, "marks.jpg")
        val m = BitmapFactory.decodeByteArray(marks, 0, marks.size)
        assertEquals(1200 to 1800, m.width to m.height)
        assertEquals(300, dpi(marks))

        assertEquals("passport-sheet-in-8up.jpg", vm.suggestedName(PassportFile.SHEET))
        assertNull(vm.pendingFile)
    }

    @Test
    fun photosLoadEvenWhenCutShort() {
        val full = File(app.cacheDir, "portrait.jpg")
        full.outputStream().use { DemoPortrait.draw().compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }
        val vm = PassportViewModel(app, SavedStateHandle())
        vm.load(Uri.fromFile(full))
        idleUntil("the photo") { vm.hasPhoto && vm.busy == null }
        assertEquals(900 to 1200, vm.original!!.width to vm.original!!.height)
        assertEquals("portrait.jpg", vm.fileName)

        // Half a file, as from a photo still downloading: ImageDecoder refuses it ("Input was
        // incomplete"), BitmapFactory opens what is there.
        val cut = File(app.cacheDir, "cut.jpg").apply { writeBytes(full.readBytes().let { it.copyOf(it.size / 2) }) }
        val other = PassportViewModel(app, SavedStateHandle())
        other.load(Uri.fromFile(cut))
        idleUntil("the cut photo") { other.busy == null && (other.hasPhoto || other.toast != null) }
        assertTrue("toast: ${other.toast}", other.hasPhoto)
        assertEquals(900, other.original!!.width)
    }

    @Test
    fun heicOnAndroid8SaysWhy() {
        val vm = PassportViewModel(app, SavedStateHandle())
        assertTrue(vm.loadFailure("IMG_0001.HEIC", null, sdk = 26).startsWith("Android 8 can’t open HEIC"))
        assertTrue(vm.loadFailure("photo", "image/heif", sdk = 27).startsWith("Android 8 can’t open HEIC"))
        assertEquals("Choose a photo (JPG, PNG, WebP or HEIC)", vm.loadFailure("IMG_0001.HEIC", "image/heic", sdk = 28))
        assertEquals("Choose a photo (JPG, PNG, WebP or HEIC)", vm.loadFailure("notes.txt", "text/plain", sdk = 26))
    }

    @Test
    fun theSheetForPrintIsTheSavedSheet() {
        val vm = editor()
        val sheet = kotlinx.coroutines.runBlocking { vm.sheetForPrint() }
        assertNotNull(sheet)
        assertEquals(1800 to 1200, sheet!!.first.width to sheet.first.height)
        assertEquals(8, sheet.second.count)
        assertNull(vm.busy)
    }
}
