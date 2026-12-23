package app.printjet.ui

import android.app.Application
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsEnabled
import app.printjet.files.BinReminder
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.printjet.AppModel
import app.printjet.StartScreen
import app.printjet.ai.Claude
import app.printjet.ai.DocDates
import app.printjet.ai.FakeClaude
import app.printjet.ai.SmartNames
import app.printjet.files.DocNames
import app.printjet.files.FilePrefs
import app.printjet.files.Library
import app.printjet.files.NamePart
import app.printjet.scan.PictureQuality
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.until
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Settings → Documents: the start screen, names, the bin, AI and picture quality. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class FileSettingsTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    @get:Rule
    val ai = FakeClaude.Rule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val library = Library.of(app)
    private var dark by mutableStateOf(false)

    private fun show() = rule.setContent {
        PrintJetTheme(darkTheme = dark) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                    SectionHeader("Documents")
                    FileSettings()
                    QualitySettings()
                }
            }
        }
    }

    private fun press(text: String) = rule.onNode(hasText(text) and hasClickAction()).performClick()
    private fun values() = DocNames.format(app).map { it.value }

    @Test
    fun theStartScreenAndTheQualityAreChosen() {
        show()
        rule.shot("settings-documents")
        press("Start with")
        rule.onNodeWithText("Camera").performClick()
        assertEquals(StartScreen.CAMERA, StartScreen.chosen(app))
        press("Picture quality")
        rule.shot("settings-quality")
        assertEquals(listOf(100, 100, 90, 70), PictureQuality.entries.map { it.jpeg })
        assertEquals(PictureQuality.HIGH, PictureQuality.chosen(app))
        press("Low")
        assertEquals(PictureQuality.LOW, PictureQuality.chosen(app))
    }

    @Test
    fun largeTextAndDark() {
        RuntimeEnvironment.setFontScale(2f)
        dark = true
        show()
        rule.shot("settings-documents-large-dark")
        rule.onNodeWithText("Picture quality").performScrollTo().performClick()
        rule.shot("settings-quality-large-dark")
        press("High")
        rule.onNodeWithText("Document names").performScrollTo().performClick()
        rule.shot("names-large-dark")
        press("In your own format")
        rule.onNodeWithText("Parts of the name").performScrollTo()
        rule.shot("names-parts-large-dark")
    }

    @Test
    @Config(qualifiers = "w704dp-h932dp-xhdpi")
    fun theFoldOpen() = onAFold("tall")

    @Test
    @Config(qualifiers = "w932dp-h704dp-xhdpi")
    fun theFoldTurned() = onAFold("wide")

    private fun onAFold(name: String) {
        show()
        press("Picture quality")
        rule.shot("settings-quality-$name")
        press("High")
        press("Document names")
        press("In your own format")
        rule.shot("names-$name")
    }

    @Test
    fun onlyTheIconStartsTheCamera() {
        val icon = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val model = AppModel(app)
        model.startedWith(icon)
        assertFalse("not chosen", model.startCamera.value)
        StartScreen.choose(app, StartScreen.CAMERA)
        model.startedWith(Intent(Intent.ACTION_MAIN))
        assertFalse("a shortcut", model.startCamera.value)
        model.startedWith(icon)
        assertTrue(model.startCamera.value)
        rule.waitForIdle()
    }

    @Test
    fun turningTheBinOffAsksWhenSomethingIsInIt() {
        val doc = runBlocking { library.add(File(app.filesDir, "a.txt").apply { writeText("a") }).also { library.bin(listOf(it.id)) } }
        show()
        press("Bin")
        rule.shot("settings-bin")
        press("Cancel")
        assertTrue(FilePrefs.bin(app))
        press("Bin")
        press("Turn off")
        rule.until { !FilePrefs.bin(app) }
        assertEquals(null, library.tree[doc.id])
        press("Bin")
        assertTrue(FilePrefs.bin(app))
        press("Bin")
        assertFalse("empty: no question", FilePrefs.bin(app))
    }

    @Test
    fun aiIsOffUntilSwitchedOn() {
        show()
        press("Date reminders")
        assertTrue(DocDates.isOn(app))
        press("Document names")
        rule.shot("names-ai")
        rule.onNodeWithText("In your own format").assertIsSelected()
        press("By AI")
        assertTrue(SmartNames.isOn(app))
        rule.onNodeWithText("Date").assertDoesNotExist()
    }

    @Test
    fun aNameIsBuiltFromParts() {
        Claude.available = false
        show()
        rule.onNodeWithText("Date reminders").assertDoesNotExist()
        press("Document names")
        rule.onNodeWithText("By AI").assertDoesNotExist()
        rule.shot("names")
        press("22-03")
        assertEquals(listOf("dd-MM", NamePart.NUMBERED), values())
        press("22-03")
        assertEquals(listOf(NamePart.NUMBERED), values())
        press("22-03")
        press("Add words")
        rule.onNodeWithText("Add words").assertIsNotEnabled()
        rule.onNode(hasSetTextAction() and isFocused()).performTextInput("Office")
        assertEquals(listOf(NamePart.NUMBERED, "dd-MM", "Office"), values())
        rule.onNodeWithText("16.33").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithContentDescription("Move Office").performScrollTo()
        rule.shot("names-three")

        // Two rows up, in small steps like a finger's.
        rule.onNodeWithContentDescription("Move Office").performTouchInput {
            down(center)
            repeat(30) { moveBy(Offset(0f, -10f)) }
            up()
        }
        rule.waitForIdle()
        assertEquals("Office", values().first())
        rule.onNodeWithContentDescription("Remove Office").performClick()
        press("Add words")
        rule.onNodeWithText("16.33").performScrollTo().performClick()
        assertEquals("empty words make room", listOf(NamePart.NUMBERED, "dd-MM", "H.mm"), values())
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("Document names").assertIsEnabled()
    }

    @Test
    fun aTapOnAFormatClosesTheKeyboard() {
        SmartNames.setOn(app, false)
        show()
        press("Document names")
        val words = rule.onNode(hasSetTextAction())
        words.performClick()
        words.assertIsFocused()
        press("22-03")
        words.assertIsNotFocused()
    }

    @Test
    fun aBinThatFillsUpIsMentioned() {
        val doc = runBlocking { library.add(File(app.filesDir, "a.txt").apply { writeText("a") }) }
        runBlocking { library.update(doc.id) { it.copy(binned = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(31)) } }
        rule.setContent { PrintJetTheme(darkTheme = false) { BinQuestion() } }
        rule.shot("bin-question")
        assertTrue("not counted before it is answered", BinReminder.isDue(app, library.tree.bin))
        press("Empty bin")
        rule.until { library.docs.value.isEmpty() }
    }
}
