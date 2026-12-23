package app.printjet.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.core.app.ActivityOptionsCompat
import app.printjet.screenRule
import app.printjet.until
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PicturesTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    @get:Rule
    val tmp = TemporaryFolder()

    /** Tools clear their message when pictures arrive, so what is missing is said afterwards. */
    @Test
    fun whatIsMissingIsSaidAfterThePicturesArrived() {
        val good = tmp.newFile("a.jpg").apply { outputStream().use { Bitmap.createBitmap(9, 9, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 80, it) } }
        val gallery = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                dispatchResult(requestCode, listOf(Uri.fromFile(good), Uri.fromFile(File(tmp.root, "gone.jpg"))))
            }
        }
        val heard = mutableListOf<String>()
        lateinit var pictures: Pictures
        rule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides object : ActivityResultRegistryOwner { override val activityResultRegistry = gallery }) {
                pictures = rememberPictures({ heard += it }, limit = 5) { heard += "${it.size} here" }
            }
        }
        rule.runOnUiThread { pictures.gallery() }
        rule.until { heard.size == 2 }
        assertEquals(listOf("1 here", "1 picture can't be read."), heard)
    }
}
