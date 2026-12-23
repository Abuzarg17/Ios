package app.printjet

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker.Result
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UpdateNotificationsTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val nm = app.getSystemService(NotificationManager::class.java)
    private val next = UpdateInfo(BuildConfig.VERSION_CODE + 1, "9.9.9", "${UpdateChecker.SITE}/p.apk", "Faster scans.")
    private var installs = 0

    private fun work(found: UpdateCheck = UpdateCheck.Newer(next)) = UpdateWorker.handle(app, found) { installs++ }
    private fun shown(): Notification? = shadowOf(nm).getNotification(UpdateNotifications.ID)
    private fun title() = shown()?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
    private fun status(code: Int) = UpdateReceiver().onReceive(app, Intent(UpdateReceiver.ACTION).putExtra(PackageInstaller.EXTRA_STATUS, code))

    @Before
    fun setUp() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(app.packageManager).setCanRequestPackageInstalls(true)
        UpdateChecker.foreground = false
    }

    @After
    fun tearDown() {
        UpdateChecker.foreground = false
    }

    @Test
    fun aVersionItCantInstallIsAnnouncedOnce() {
        shadowOf(app.packageManager).setCanRequestPackageInstalls(false)
        assertEquals(Result.success(), work())
        assertEquals("PrintJet 9.9.9 is ready", title())
        assertEquals("Faster scans. Tap to update.", shown()!!.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals(0, installs)

        nm.cancelAll() // swiped away: not again for this version, but for the next one
        work()
        assertNull(shown())
        work(UpdateCheck.Newer(next.copy(versionCode = next.versionCode + 1, versionName = "10.0")))
        assertEquals("PrintJet 10.0 is ready", title())
    }

    @Test
    fun withAutomaticInstallsOffItOnlySaysSo() {
        app.getSharedPreferences("printjet-updates", 0).edit().putBoolean("auto", false).commit()
        work()
        assertEquals("PrintJet 9.9.9 is ready", title())
        assertEquals(0, installs)
    }

    @Test
    fun aQuietInstallIsReportedAfterwards() {
        work()
        assertEquals(1, installs)
        assertNull(shown())
        status(PackageInstaller.STATUS_SUCCESS)
        val n = shadowOf(nm).getNotification(UpdateNotifications.ID_UPDATED)
        assertEquals("PrintJet was updated to 9.9.9", n.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
    }

    @Test
    fun aVersionInstalledAnotherWayIsNoLongerReady() {
        shadowOf(app.packageManager).setCanRequestPackageInstalls(false)
        work()
        work(UpdateCheck.UpToDate)
        assertNull(shown())
    }

    @Test
    fun whenAndroidWantsAConfirmationTheUserIsAskedAndItIsNotDownloadedAgain() {
        work()
        status(PackageInstaller.STATUS_PENDING_USER_ACTION)
        assertEquals("PrintJet 9.9.9 is ready", title())
        work()
        assertEquals(1, installs)
    }

    @Test
    fun aFailedInstallIsAnnouncedOnlyInTheBackground() {
        work()
        UpdateChecker.foreground = true
        status(PackageInstaller.STATUS_FAILURE_ABORTED)
        assertNull(shown())
        UpdateChecker.foreground = false
        status(PackageInstaller.STATUS_FAILURE)
        assertEquals("PrintJet 9.9.9 is ready", title())
    }

    @Test
    fun nothingIsSaidWhenUpToDateOfflineOrOnScreen() {
        assertEquals(Result.success(), work(UpdateCheck.UpToDate))
        assertEquals(Result.success(), work(UpdateCheck.Failed))
        UpdateChecker.foreground = true
        assertEquals(Result.retry(), work())
        assertEquals(0, installs)
        assertNull(shown())
    }

    @Test
    fun aFailedDownloadIsTriedAgain() {
        assertEquals(Result.retry(), UpdateWorker.handle(app, UpdateCheck.Newer(next)) { throw IOException("no network") })
        assertNull(shown())
    }

    @Test
    fun withNotificationsOffItIsAnnouncedOnceTheyAreOn() {
        shadowOf(nm).setNotificationsEnabled(false)
        shadowOf(app.packageManager).setCanRequestPackageInstalls(false)
        work()
        assertFalse(UpdateNotifications.enabled(app))
        assertNull(shown())
        shadowOf(nm).setNotificationsEnabled(true)
        work()
        assertEquals("PrintJet 9.9.9 is ready", title())
    }

    @Test
    fun tappingItOpensTheUpdateOnHome() {
        shadowOf(app.packageManager).setCanRequestPackageInstalls(false)
        work()
        val intent = shadowOf(shown()!!.contentIntent).savedIntent
        assertEquals(MainActivity::class.java.name, intent.component!!.className)
        val model = AppModel(app, androidx.lifecycle.SavedStateHandle())
        assertTrue(model.openIntent(intent))
        assertTrue(model.showUpdate.value)
    }

    @Test
    fun offlineIsNotUpToDate() {
        val model = AppModel(app, androidx.lifecycle.SavedStateHandle())
        model.show(UpdateCheck.Newer(next), manual = true)
        model.show(UpdateCheck.Failed, manual = true)
        assertEquals("Couldn't check. Connect to the internet and try again.", model.updateNote.value)
        assertEquals(next, model.update.value) // still there
        model.show(UpdateCheck.UpToDate, manual = true)
        assertEquals("You're up to date", model.updateNote.value)
        assertNull(model.update.value)
    }

    @Test
    fun theSiteIsAskedForTheVersion() {
        val json = """{"versionCode":${next.versionCode},"versionName":"9.9.9","apk":"p.apk","notes":"Faster scans."}"""
        val site = FakeHttpServer { FakeHttpServer.Response(200, json.toByteArray()) }
        val url = "http://127.0.0.1:${site.port}"
        site.use {
            assertEquals(UpdateCheck.Newer(next), UpdateChecker.check(BuildConfig.VERSION_CODE, url))
            assertEquals(UpdateCheck.UpToDate, UpdateChecker.check(next.versionCode, url))
        }
    }

    @Test
    fun anErrorOrAWifiLoginPageIsNotAnAnswer() {
        for (r in listOf(FakeHttpServer.Response(503), FakeHttpServer.Response(200, "<html>Sign in to Wi-Fi</html>".toByteArray()))) {
            FakeHttpServer { r }.use {
                assertEquals(UpdateCheck.Failed, UpdateChecker.check(BuildConfig.VERSION_CODE, "http://127.0.0.1:${it.port}"))
            }
        }
    }
}
