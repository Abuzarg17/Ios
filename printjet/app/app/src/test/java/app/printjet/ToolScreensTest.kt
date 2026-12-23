package app.printjet

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import app.printjet.docscan.DocScanModel
import app.printjet.scan.ScanModel
import app.printjet.scan.Scanner
import app.printjet.scan.ScannerState
import app.printjet.ui.PrintJetTheme
import app.printjet.ui.ScanScreen
import app.printjet.ui.Tool
import app.printjet.ui.Tools
import app.printjet.ui.WebPageScreen
import app.printjet.ui.rememberTools
import app.printjet.web.WebPageModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The tool screens' behaviour around the activity: background, rotation, process death. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ToolScreensTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()

    /** Stands for Google's scanner. */
    private val camera by lazy { PendingIntent.getActivity(app, 0, Intent(app, ComponentActivity::class.java), PendingIntent.FLAG_IMMUTABLE).intentSender }

    @Before
    fun setUp() {
        PrintJobs.reset()
        for (p in listOf("printjet-store", "printjet-scan", "printjet-web")) app.getSharedPreferences(p, 0).edit().clear().commit()
    }

    @Test
    fun scannerSearchStopsWhilePrintJetIsInTheBackground() {
        val model = AppModel(app)
        val scan = ViewModelProvider(rule.activity)[ScanModel::class.java]
        rule.setContent {
            PrintJetTheme(darkTheme = false) {
                ScanScreen(model, scan, startInCopy = false, onBack = {}, onPrinters = {}, onPrintFile = {})
            }
        }
        rule.waitForIdle()
        assertTrue("looking while on screen", scan.isLooking)

        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        rule.waitForIdle()
        assertFalse("stopped in the background", scan.isLooking)

        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitForIdle()
        assertTrue("looking again when back", scan.isLooking)
    }

    @Test
    fun theCameraScannerOpensFromTheScreenThatIsThereWhenPlayServicesAnswers() {
        val doc = ViewModelProvider(rule.activity)[DocScanModel::class.java]
        var shown by mutableStateOf(true)
        rule.setContent { if (shown) rememberTools() }
        rule.waitForIdle()
        // The screen that asked goes away before Play services answers (as when the phone turns).
        shown = false
        rule.waitForIdle()
        doc.offer(IntentSenderRequest.Builder(camera).build())
        rule.waitForIdle()
        assertNull("nothing launched while no screen is there", shadowOf(rule.activity).lastIntentSenderRequest)

        shown = true
        rule.waitForIdle()
        assertEquals(camera, shadowOf(rule.activity).lastIntentSenderRequest?.intentSender)
        assertNull("launched once", doc.request.value)
    }

    @Test
    fun theCameraOpensOnceAndAgainAfterItWasClosed() {
        val doc = ViewModelProvider(rule.activity)[DocScanModel::class.java]
        var asked = 0
        doc.room = { Long.MAX_VALUE }
        doc.scanner = { _, onReady, _ -> asked++; onReady(IntentSenderRequest.Builder(camera).build()) }
        lateinit var tools: Tools
        rule.setContent { tools = rememberTools() }
        for (n in 1..2) {
            rule.runOnIdle { tools.open(Tool.DOC_SCAN) }
            // An impatient tap, before it covers PrintJet.
            rule.runOnIdle { tools.scanWithCamera() }
            rule.runOnIdle { assertEquals("asked for once each time", n, asked) }
            // It is closed without a page, and the empty tool with it.
            val opened = shadowOf(rule.activity).lastIntentSenderRequest
            rule.runOnIdle { rule.activity.activityResultRegistry.dispatchResult(opened.requestCode, Activity.RESULT_CANCELED, null) }
            rule.runOnIdle { assertNull(tools.current) }
        }
    }

    @Test
    fun theWebAddressFollowsTypingAndSurvivesProcessDeath() {
        val handle = SavedStateHandle()
        val web = WebPageModel(app, handle)
        rule.setContent { PrintJetTheme(darkTheme = false) { WebPageScreen(web, onBack = {}, onPrintFile = {}) } }
        rule.onNode(hasSetTextAction()).performTextInput("example.com/story")
        rule.waitForIdle()
        assertEquals("example.com/story", web.address)
        rule.onNodeWithText("example.com").assertExists()

        // Android closed PrintJet in the background: the new model starts from the saved state.
        val restored = WebPageModel(app, SavedStateHandle(mapOf("address" to handle.get<String>("address"))))
        assertEquals("example.com/story", restored.address)
    }

    @Test
    fun aSharedLinkOpensTheWebPageScreenWithIt() {
        val model = AppModel(app)
        model.setDemo(true)
        rule.setContent { PrintJetTheme(darkTheme = false) { PrintJetApp(model, checkUpdates = false) } }
        rule.waitForIdle()
        val link = "https://example.com/story"
        assertTrue(model.openIntent(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link)))
        rule.waitForIdle()
        assertEquals(link, ViewModelProvider(rule.activity)[WebPageModel::class.java].address)
        rule.onNodeWithText(link).assertExists()
        assertNull("not printed as text", model.document.value)

        // A note with a link in it is still text to print.
        assertTrue(model.openIntent(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Read this: $link")))
        assertNull("not a link to open", model.webLink.value)
        assertNotNull("opened as a text document", model.document.value)
    }

    @Test
    fun theFirstCopyAsksToPostNotificationsAsTheFirstPrintDoes() {
        val caps = javaClass.classLoader!!.getResourceAsStream("escl/hp-officejet-adf-capabilities.xml")!!.use { it.readBytes() }
        val server = FakeHttpServer { r ->
            if (r.path == "/eSCL/ScannerCapabilities") FakeHttpServer.Response(200, caps, mapOf("Content-Type" to "text/xml"))
            else FakeHttpServer.Response(404)
        }
        try {
            val model = AppModel(app)
            model.setDemo(true) // a printer to copy to
            assertFalse(model.notificationsAsked)
            val scan = ViewModelProvider(rule.activity)[ScanModel::class.java]
            scan.found(Scanner("fake", "Fake OfficeJet", listOf("http://127.0.0.1:${server.port}/eSCL")))
            rule.setContent {
                PrintJetTheme(darkTheme = false) {
                    ScanScreen(model, scan, startInCopy = true, onBack = {}, onPrinters = {}, onPrintFile = {})
                }
            }
            rule.waitUntil(5_000) { scan.state.value is ScannerState.Ready }
            val copyButton = hasText("Copy") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
            rule.onNode(copyButton).performClick()
            rule.waitForIdle()
            val asked = shadowOf(rule.activity).lastRequestedPermission
            assertNotNull("asked for notifications", asked)
            assertTrue(Manifest.permission.POST_NOTIFICATIONS in asked.requestedPermissions)
            assertTrue(model.notificationsAsked)
            assertNull("the copy waits for the answer", scan.work.value)
        } finally {
            server.close()
        }
    }
}
