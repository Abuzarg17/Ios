package app.printjet.ui

import app.printjet.TestApp
import app.printjet.ai.Claude
import app.printjet.ai.FakeClaude
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Settings say truthfully what leaves the phone, in builds with the AI and without. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApp::class)
class PrivacyNoteTest {
    @get:Rule
    val ai = FakeClaude.Rule()

    @Test
    fun withAiEveryToolThatSendsSomethingIsNamed() {
        val note = privacyNote()
        val tools = Tool.entries.filter { it.ai }
        assertTrue(tools.isNotEmpty())
        tools.forEach { assertTrue("${it.title} is missing: $note", note.contains(it.title)) }
        assertTrue(note.contains("Anthropic"))
        assertTrue(note.contains("30 days"))
        assertFalse("AI builds don't ask the website for updates", note.contains("updates"))
    }

    @Test
    fun withoutAiNothingIsSaidAboutIt() {
        Claude.available = false
        val note = privacyNote()
        assertFalse(note.contains("Anthropic"))
        assertTrue(note.contains("website for updates"))
    }
}
