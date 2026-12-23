package app.printjet.office

import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.util.AndroidRuntimeException
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.ui.OfficeView
import app.printjet.ui.OfficeWeb
import app.printjet.ui.PrintJetTheme
import app.printjet.until
import app.printjet.word.WordHtml
import java.io.File
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The viewer around the page. Its WebView is only looked at where the test says so. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class OfficeViewTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    @get:Rule
    val folder = TemporaryFolder()

    private val real = OfficeWeb.show
    private var shown: WordHtml? = null
    private var whole = false
    private var gone: (String) -> Unit = {}

    @Before
    fun setUp() {
        OfficeWeb.show = { page, whole, _, onGone, modifier ->
            shown = page
            this.whole = whole
            gone = onGone
            Box(modifier.background(Color.White)) { Text("The page is here", color = Color.Black) }
        }
    }

    @After
    fun tearDown() {
        OfficeWeb.show = real
    }

    private fun file(name: String, bytes: ByteArray = javaClass.getResourceAsStream("/office/$name")!!.readBytes()): File = File(folder.root, name).apply { writeBytes(bytes) }

    private fun show(file: File, dark: Boolean = false, onPaper: Boolean? = null, big: Boolean = false) = rule.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, if (big) 2f else 1f)) {
            PrintJetTheme(darkTheme = dark) { Surface(color = MaterialTheme.colorScheme.background) { OfficeView(file, onPaper = onPaper) } }
        }
    }

    private fun sees(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun aWordFileStartsFittedAndSwitchesToPages() {
        show(file("report.docx"))
        rule.until { sees("The page is here") }
        assertTrue("width=device-width" in shown!!.html)
        assertFalse(whole)
        rule.shot("office-word")
        rule.onNodeWithText("View pages").performClick()
        rule.until { "width=840" in shown!!.html }
        assertTrue(whole)
        rule.shot("office-word-pages")
        rule.onNodeWithText("Fit to screen").performClick()
        rule.until { "width=device-width" in shown!!.html }
    }

    @Test
    fun aScreenWithItsOwnButtonLeavesThisOneOut() {
        show(file("report.doc"), onPaper = true)
        rule.until { sees("The page is here") }
        assertTrue(whole)
        assertFalse(sees("View pages") || sees("Fit to screen"))
    }

    @Test
    fun aTabForEverySheet() {
        show(file("sales.xlsx"), dark = true)
        rule.until { sees("The page is here") }
        assertTrue("Customer number 3" in shown!!.html)
        rule.shot("office-sheets-dark")
        rule.onNodeWithText("Empty").performClick()
        rule.until { "This sheet is empty." in shown!!.html }
        assertFalse("no pages to switch to", sees("View pages"))
    }

    @Test
    fun oneSheetHasNoTabs() {
        show(file("list.csv", "a;b\n1;2".toByteArray()))
        rule.until { sees("The page is here") }
        assertFalse(sees("list"))
    }

    @Test
    fun aSingleSheetSaysItsName() {
        show(file("hidden.xlsx"))
        rule.until { sees("The page is here") }
        assertTrue(sees("Sheet"))
        rule.shot("office-one-sheet")
    }

    @Test
    fun whatIsLeftOutIsSaid() {
        show(file("deck.pptx"), big = true)
        rule.until { sees("Charts are left out.") }
        assertTrue(whole)
        rule.shot("office-slides-large-text")
    }

    @Test
    fun aDamagedFileSaysSo() {
        show(file("report.docx", ByteArray(300) { it.toByte() }))
        rule.until { sees("This file can't be opened") }
        assertTrue(sees("damaged"))
        rule.shot("office-damaged")
    }

    @Test
    fun aDamagedFileSaysSoInTheDarkAndLarge() {
        show(file("report.docx", ByteArray(300) { it.toByte() }), dark = true, big = true)
        rule.until { sees("This file can't be opened") }
        rule.shot("office-damaged-dark-large")
    }

    @Test
    fun aPageTooBigForTheWebViewSaysSo() {
        show(file("sales.xls"))
        rule.until { sees("The page is here") }
        rule.runOnUiThread { gone(OfficeWeb.TOO_BIG) }
        rule.until { sees("It is too big to show on this phone.") }
    }

    @Test
    fun theRealWebViewRunsNoScriptsAndOpensNoFiles() {
        OfficeWeb.show = real
        show(file("page.html", "<p>Hello</p>".toByteArray()))
        rule.until { web() != null }
        val s = web()!!.settings
        assertFalse(s.javaScriptEnabled || s.allowFileAccess || s.allowContentAccess)
        assertTrue(s.builtInZoomControls && !s.displayZoomControls)
    }

    @Test
    fun aPhoneWhoseWebViewIsBeingUpdatedSaysSo() {
        OfficeWeb.show = real
        val page = file("page.html", "<p>Hello</p>".toByteArray())
        rule.setContent {
            val context = LocalContext.current
            // What making a WebView runs into then.
            val none = remember {
                object : ContextWrapper(context) {
                    override fun getApplicationInfo(): ApplicationInfo = throw AndroidRuntimeException("no WebView")
                }
            }
            PrintJetTheme(darkTheme = false) {
                Surface(color = MaterialTheme.colorScheme.background) { CompositionLocalProvider(LocalContext provides none) { OfficeView(page) { Text("Open in another app") } } }
            }
        }
        rule.until { sees("Android System WebView") }
        assertTrue(sees("This file can't be opened"))
        assertTrue("another app may show it", sees("Open in another app"))
        rule.shot("office-no-webview")
    }

    @Test
    fun onlyPrintJetsOwnScriptRunsInAWordFile() {
        OfficeWeb.show = real
        show(file("letter.doc"))
        rule.until { web() != null }
        val s = web()!!.settings
        // Its tabs are sized by a script; the page's policy names no source for scripts, so none in the document runs (OfficeDetailsTest).
        assertTrue(s.javaScriptEnabled)
        assertFalse(s.allowFileAccess || s.allowContentAccess)
    }

    @Test
    @Config(qualifiers = "w932dp-h704dp-xhdpi")
    fun onAnUnfoldedPhoneTurned() {
        show(file("sales.xlsx"))
        rule.until { sees("The page is here") }
        rule.shot("office-fold-turned")
    }

    @Test
    @Config(qualifiers = "w704dp-h932dp-xhdpi")
    fun onAnUnfoldedPhoneTextKeepsAReadableWidth() {
        show(file("report.docx"))
        rule.until { sees("The page is here") }
        assertTrue("max-width:640px" in shown!!.html)
        rule.shot("office-fold")
    }

    @Test
    fun foldingAndTurningKeepTheChosenSheetAndView() {
        show(file("sales.xlsx"))
        rule.until { sees("The page is here") }
        rule.onNodeWithText("Big").performClick()
        rule.until { "Row 5" in shown!!.html }
        val before = shown
        org.robolectric.RuntimeEnvironment.setQualifiers("w932dp-h704dp-xhdpi")
        rule.activity.onConfigurationChanged(rule.activity.resources.configuration)
        rule.waitForIdle()
        assertTrue("the same page, not loaded again", before === shown)
    }

    private fun web(): WebView? {
        fun find(v: android.view.View): WebView? = v as? WebView ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        return find(rule.activity.window.decorView)
    }
}
