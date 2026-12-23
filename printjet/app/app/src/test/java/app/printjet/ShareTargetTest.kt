package app.printjet

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What Android's share sheet sees: which shares list PrintJet. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ShareTargetTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun offered(intent: Intent): Boolean =
        app.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .any { it.activityInfo.name == MainActivity::class.java.name }

    private fun send(type: String) = Intent(Intent.ACTION_SEND).setType(type)
        .putExtra(Intent.EXTRA_STREAM, Uri.parse("content://media/external/images/1"))

    @Test
    fun photosAndPdfsArePrintable() {
        for (type in listOf("image/jpeg", "image/png", "image/heic", "image/webp", "application/pdf")) {
            assertTrue("share of $type should offer PrintJet", offered(send(type)))
        }
        assertTrue(offered(Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*")))
        assertTrue("text and links", offered(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "hi")))
        assertTrue(offered(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("content://x/doc.pdf"), "application/pdf")))
    }
}
