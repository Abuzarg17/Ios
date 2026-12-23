package app.printjet

import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import app.printjet.ui.PrintJetTheme
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The new-version notification in the app itself: its row in Settings, and where a tap leads. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class UpdateScreensTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun open(): AppModel {
        val model = AppModel(app).also { it.setDemo(true) }
        rule.setContent { PrintJetTheme(darkTheme = false) { PrintJetApp(model, checkUpdates = false) } }
        rule.onNodeWithText("Settings").performClick()
        rule.waitForIdle()
        return model
    }

    @Before
    fun clean() {
        app.getSharedPreferences("printjet-store", 0).edit().clear().commit()
        AppearanceStore.clear(app)
        PrintJobs.reset()
        UpdateInstall.reset()
        shadowOf(app.packageManager).setCanRequestPackageInstalls(true)
    }

    @After
    fun stop() = UpdateInstall.reset()

    private fun card(apk: String = "https://example.org/p.apk"): AppModel {
        val model = open()
        model.show(UpdateCheck.Newer(UpdateInfo(BuildConfig.VERSION_CODE + 1, "9.9.9", apk, "Faster scans.")), manual = false)
        model.openIntent(Intent(UpdateNotifications.ACTION_SHOW))
        rule.waitForIdle()
        return model
    }

    /** It said "Update" again here until 0.11.4, and everybody tapped it again. */
    @Test
    fun theCardSaysThatAndroidIsInstalling() {
        card()
        UpdateInstall.answered(UpdateStep.Downloading(45))
        rule.onNodeWithText("Downloading 45%").assertIsNotEnabled()
        UpdateInstall.answered(UpdateStep.Installing)
        rule.onNodeWithText("Installing…").assertIsNotEnabled()
        rule.onNodeWithText("Android is installing it now", substring = true).assertExists()
        save("99-update-installing")
        UpdateInstall.answered(UpdateStep.Failed("There isn't enough space on this phone for the update."))
        rule.onNodeWithText("There isn't enough space on this phone for the update.").assertExists()
        rule.onNodeWithText("Update").assertIsEnabled()
    }

    @Test
    fun onceInstallsAreAllowedItGoesOnByItself() {
        shadowOf(app.packageManager).setCanRequestPackageInstalls(false)
        FakeHttpServer { FakeHttpServer.Response(404) }.use { site ->
            card("http://127.0.0.1:${site.port}/p.apk")
            rule.onNodeWithText("Update").performClick()
            rule.waitForIdle()
            assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, shadowOf(rule.activity).nextStartedActivity.action)
            rule.onNodeWithText("The update starts when you come back.", substring = true).assertExists()
            assertEquals(UpdateStep.Idle, UpdateInstall.step.value)

            rule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
            shadowOf(app.packageManager).setCanRequestPackageInstalls(true)
            rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            rule.waitUntil(20_000) { UpdateInstall.step.value is UpdateStep.Failed } // it began: this site has no file
        }
    }

    @Test
    fun aTapOnTheNotificationShowsTheUpdateOnHome() {
        val model = open()
        model.show(UpdateCheck.Newer(UpdateInfo(BuildConfig.VERSION_CODE + 1, "9.9.9", "https://example.org/p.apk", "Faster scans.")), manual = false)
        model.openIntent(Intent(UpdateNotifications.ACTION_SHOW))
        rule.waitForIdle()
        rule.onNodeWithText("Update available · 9.9.9").assertExists()
        assertEquals(false, model.showUpdate.value)
        save("97-update-on-home")
    }

    @Test
    fun settingsSaysWhetherItNotifies() {
        shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false)
        val model = open()
        model.notificationsAsked = true // Android won't ask again: its settings open instead
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Version"))
        rule.onNodeWithText("Off. Tap to turn on.").assertExists()
        save("98-update-settings")
        rule.onNodeWithText("Notify me about new versions").performClick()
        rule.waitForIdle()
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, shadowOf(rule.activity).nextStartedActivityForResult.intent.action)
    }

    private fun save(name: String) {
        val view = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val dir = File(System.getenv("PRINTJET_SHOTS") ?: "/tmp/printjet-shots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
