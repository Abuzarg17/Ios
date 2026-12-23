package app.printjet.text

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.printjet.docscan.OcrScript
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Which languages go together, and which script they come to. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LanguagesTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun after(vararg taps: Language): Pair<Set<Language>, String?> {
        var now = Languages()
        var note: String? = null
        for (t in taps) now.tick(t).let { now = it.first; note = it.second }
        return now.chosen to note
    }

    @Test
    fun theListAndItsDefault() {
        assertEquals(25, Language.entries.size)
        assertEquals(setOf(Language.DETECT), Languages.of(app).chosen)
        assertEquals("only these need the AI", setOf(Language.ARABIC, Language.THAI, Language.HEBREW, Language.UKRAINIAN, Language.RUSSIAN), Language.entries.filter { it.needsAi }.toSet())
    }

    @Test
    fun languagesOfOneGroupGoTogetherAndEnglishWithAll() {
        assertEquals(setOf(Language.GERMAN, Language.FRENCH, Language.ENGLISH) to null, after(Language.GERMAN, Language.FRENCH, Language.ENGLISH))
        assertEquals(setOf(Language.RUSSIAN, Language.UKRAINIAN) to null, after(Language.RUSSIAN, Language.UKRAINIAN))
        val (left, note) = after(Language.ENGLISH, Language.GERMAN, Language.JAPANESE)
        assertEquals(setOf(Language.ENGLISH, Language.JAPANESE), left)
        assertNotNull("German was taken off", note)
        assertEquals(setOf(Language.JAPANESE, Language.AMERICAN) to null, after(Language.JAPANESE, Language.AMERICAN))
        assertEquals(setOf(Language.DETECT), after(Language.GERMAN, Language.DETECT).first)
        assertEquals("“Detect language” was taken off.", after(Language.GERMAN).second)
    }

    @Test
    fun theLastOneStays() {
        val (left, note) = after(Language.GERMAN, Language.GERMAN)
        assertEquals(setOf(Language.GERMAN), left)
        assertEquals("Choose at least one language.", note)
        assertEquals(setOf(Language.FRENCH) to null, after(Language.GERMAN, Language.FRENCH, Language.GERMAN))
    }

    @Test
    fun theScriptAndTheLabel() {
        assertNull(Languages().script)
        assertEquals(OcrScript.LATIN, Languages(setOf(Language.ENGLISH)).script)
        assertEquals("Japanese also reads English", OcrScript.JAPANESE, Languages(setOf(Language.ENGLISH, Language.JAPANESE)).script)
        assertTrue(Languages(setOf(Language.ENGLISH, Language.ARABIC)).run { needsAi && script == null })
        assertEquals("Français +2", Languages(setOf(Language.ENGLISH, Language.GERMAN, Language.FRENCH)).label(Locale.FRANCE))
    }

    @Test
    fun theChoiceIsForTheWholeApp() {
        Languages.choose(app, Languages(setOf(Language.KOREAN, Language.ENGLISH)))
        assertEquals(setOf(Language.KOREAN, Language.ENGLISH), Languages.of(app).chosen)
        assertEquals(OcrScript.KOREAN, OcrScript.chosen(app))
        OcrScript.choose(app, OcrScript.KOREAN)
        assertEquals("the same script leaves the languages", 2, Languages.of(app).chosen.size)
        OcrScript.choose(app, OcrScript.DEVANAGARI)
        assertEquals(setOf(Language.HINDI), Languages.of(app).chosen)
    }

    @Test
    fun aScriptChosenInAnOlderVersionStillCounts() {
        app.getSharedPreferences("printjet-docscan", 0).edit().putString("script", "JAPANESE").commit()
        assertEquals(setOf(Language.JAPANESE), Languages.of(app).chosen)
    }
}
