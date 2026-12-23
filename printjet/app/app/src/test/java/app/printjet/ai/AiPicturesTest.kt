package app.printjet.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.printjet.scan.ScanPage
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** The size a picture is sent in: the largest the model takes as it is (its own worked examples, computed the same way). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AiPicturesTest {

    @get:Rule
    val folder = TemporaryFolder()

    /** The file's name was once too short for Android to make it, and no picture could be sent. */
    @Test
    fun aTurnedPhotoIsWrittenUprightInTheSizeItIsSentIn() {
        val photo = File(folder.root, "photo.jpg")
        FileOutputStream(photo).use { Bitmap.createBitmap(4000, 3000, Bitmap.Config.RGB_565).compress(Bitmap.CompressFormat.JPEG, 80, it) }
        val sent = AiPictures.of(ScanPage("1", photo, rotation = 90), File(folder.root, "ai"))
        val written = BitmapFactory.decodeFile(sent.attachment.file.path)
        assertEquals(1659 to 2212, sent.width to sent.height)
        assertEquals(sent.width to sent.height, written.width to written.height)
    }

    @Test
    fun picturesAreSentAsLargeAsTheModelLooksAtThem() {
        val sizes = mapOf(
            (1000 to 800) to (1000 to 800),
            (2576 to 1932) to (2212 to 1659),
            (1932 to 2576) to (1659 to 2212),
            (4000 to 3000) to (2212 to 1659),
            (3000 to 4000) to (1659 to 2212),
            (2480 to 3508) to (1623 to 2296),
            (5000 to 500) to (2576 to 258),
            (2576 to 100) to (2576 to 100),
            (1654 to 2339) to (1624 to 2296)
        )
        for ((from, to) in sizes) assertEquals("$from", to, AiPictures.size(from.first, from.second))
    }
}
