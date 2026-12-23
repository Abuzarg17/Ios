package app.printjet.web

import android.app.Application
import android.content.pm.ApplicationInfo
import android.os.Looper
import android.util.AndroidRuntimeException
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import app.printjet.word.WordToPdf
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WebPageModelTest {

    @Test
    fun withoutAWebViewASentenceAndNotAndroidsOwnReason() {
        // What making one runs into while Android updates it.
        val none = object : Application() {
            init { attachBaseContext(ApplicationProvider.getApplicationContext()) }
            override fun getApplicationInfo(): ApplicationInfo = throw AndroidRuntimeException("no WebView")
        }
        val model = WebPageModel(none, SavedStateHandle())
        model.address = "example.com"
        model.render { error("It was made") }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(WebState.Failed(WordToPdf.NO_WEB), model.state.value)
    }
}
