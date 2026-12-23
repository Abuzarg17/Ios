package app.printjet.ui

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import app.printjet.ai.DateKind
import app.printjet.ai.DocDates
import app.printjet.ai.FakeClaude
import app.printjet.files.Doc
import app.printjet.files.Library
import app.printjet.files.Reminder
import app.printjet.screenRule
import app.printjet.shot
import androidx.work.testing.WorkManagerTestInitHelper
import app.printjet.until
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlarmManager

/** Setting, changing and deleting the reminder of a document, as the user does it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class ReminderScreenTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    @get:Rule
    val ai = FakeClaude.Rule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val library = Library.of(app)
    private var dark by mutableStateOf(false)
    private var open by mutableStateOf(true)
    private lateinit var doc: Doc

    @Before
    fun allowed() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        doc = runBlocking { library.add(File(app.filesDir, "Rental contract.txt").apply { writeText("x") }) }
    }

    private fun show(content: @Composable () -> Unit) = rule.setContent {
        PrintJetTheme(darkTheme = dark) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Box { content() } } }
    }

    private fun showReminder() = show { if (open) ReminderScreen(library.tree[doc.id]!!) { open = false } }

    private val saved get() = library.tree[doc.id]!!.reminder
    private fun local(time: Long?) = time?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDateTime() }
    private fun press(text: String) = rule.onNodeWithText(text).performClick()
    private val tomorrow = LocalDate.now().plusDays(1)

    @Test
    fun aReminderIsSetWithWordsAndASecondTime() {
        showReminder()
        rule.shot("reminder-empty")
        rule.onNodeWithText("Save").assertIsNotEnabled()
        rule.onNodeWithText("Set a date first").assertExists()
        rule.onNodeWithText("Description").performTextInput("Give notice")
        rule.onNodeWithText("Save").assertIsNotEnabled()

        press("Date and time")
        rule.shot("reminder-date")
        // The day that is chosen at first, without a time.
        rule.onNode(hasText("Save") and hasAnyAncestor(isDialog()) and
            hasAnySibling(hasText("Set time"))).performClick()
        press("Repeat once")
        rule.shot("reminder-again")
        press("A week later")
        rule.shot("reminder-filled")
        rule.onNodeWithText("Save").assertIsEnabled()
        press("Save")
        rule.until { !open }
        assertEquals(tomorrow.atTime(9, 0), local(saved?.at))
        assertEquals(tomorrow.atTime(9, 0).plusDays(7), local(saved?.again))
        assertEquals("Give notice", saved?.text)
    }

    @Test
    fun aTimeIsSetOrKeptWhenThatIsCancelled() {
        showReminder()
        press("Date and time")
        press("Set time")
        rule.shot("reminder-time")
        press("Cancel")
        val at = tomorrow.atTime(9, 0)
        rule.onNodeWithText(moment(app, at)).assertExists()
        press("Date and time")
        press("Set time")
        rule.onNodeWithContentDescription("10 o'clock").performClick()
        press("OK")
        rule.onNodeWithText(moment(app, at.withHour(10))).assertExists()
    }

    @Test
    fun deletingAsksAndLeavesAnEmptyScreen() {
        val at = tomorrow.atTime(14, 30).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        runBlocking { library.update(doc.id) { it.copy(reminder = Reminder(at, "Call")) } }
        showReminder()
        rule.onNodeWithText("Save").assertIsNotEnabled()
        rule.onNodeWithContentDescription("Delete reminder").performClick()
        rule.shot("reminder-delete")
        press("Cancel")
        assertEquals(at, saved?.at)
        rule.onNodeWithContentDescription("Delete reminder").performClick()
        press("Delete")
        // The screen hears of the save a moment after the library has it.
        rule.until { rule.onAllNodes(hasText("Not set")).fetchSemanticsNodes().isNotEmpty() }
        assertNull(saved)
        rule.onNodeWithContentDescription("Delete reminder").assertDoesNotExist()
        assertTrue(open)
        rule.onNodeWithContentDescription("Back").performClick()
        assertFalse(open)
    }

    @Test
    fun aReminderThatHasPassedShowsAsItWasAndCanBeSetAgain() {
        fun nine(day: LocalDate) = day.atTime(9, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val first = LocalDate.now().minusDays(3)
        val second = LocalDate.now().minusDays(1)
        runBlocking { library.update(doc.id) { it.copy(reminder = Reminder(nine(first), "Call", nine(second))) } }
        showReminder()
        rule.shot("reminder-passed")
        rule.onNodeWithText(moment(app, first.atTime(9, 0))).assertExists()
        rule.onNode(hasSetTextAction()).assertTextContains("Call")
        rule.onNodeWithContentDescription("Delete reminder").assertExists()
        press("Repeat once")
        rule.shot("reminder-again-other")
        // Beside "At another time".
        rule.onNodeWithText(moment(app, second.atTime(9, 0))).assertExists()
        press("Never")
        press("Save")
        rule.onNodeWithText("The time has already passed. Choose a later one.").assertExists()
        assertEquals(nine(first), saved?.at)
        press("Date and time")
        rule.onNode(hasText("Save") and hasAnySibling(hasText("Set time"))).performClick()
        press("Save")
        rule.until { !open }
        assertTrue(saved!!.at > System.currentTimeMillis())
        assertEquals("Call", saved?.text)
    }

    @Test
    fun leavingWithChangesAsks() {
        showReminder()
        rule.onNode(hasSetTextAction()).performTextInput("Something")
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("Leave without saving?").assertExists()
        press("Cancel")
        assertTrue(open)
        rule.onNodeWithContentDescription("Clear description").performClick()
        rule.onNodeWithContentDescription("Back").performClick()
        assertFalse(open)
    }

    @Test
    fun withoutPermissionNothingIsSavedAndTheSettingsOpen() {
        val at = tomorrow.atTime(14, 30).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        runBlocking { library.update(doc.id) { it.copy(reminder = Reminder(at, "Call")) } }
        showReminder()
        rule.onNode(hasSetTextAction()).performTextReplacement("Call them")
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false)
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        press("Save")
        // The system's own question comes first; the test's Android refuses it.
        rule.until { shadowOf(rule.activity).lastRequestedPermission != null }
        shadowOf(rule.activity).lastRequestedPermission.let {
            rule.runOnUiThread { rule.activity.onRequestPermissionsResult(it.requestCode, it.requestedPermissions, intArrayOf(-1)) }
        }
        rule.waitForIdle()
        rule.shot("reminder-no-notifications")
        press("Open settings")
        rule.waitForIdle()
        val started = generateSequence { shadowOf(app).nextStartedActivity }.toList() + generateSequence { shadowOf(rule.activity).nextStartedActivity }
        assertTrue("$started", started.any { it.action == Settings.ACTION_APP_NOTIFICATION_SETTINGS })
        assertEquals("Call", saved?.text)
        shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(true)
        press("Save")
        rule.onNodeWithText("PrintJet can't ring on time").assertExists()
        assertEquals("Call", saved?.text)
        press("Cancel")
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        press("Save")
        rule.until { saved?.text == "Call them" }
    }

    @Test
    fun largeTextAndDark() {
        dark = true
        RuntimeEnvironment.setFontScale(2f)
        showReminder()
        rule.shot("reminder-large-dark")
        press("Date and time")
        rule.shot("reminder-date-large-dark")
        press("Set time")
        rule.shot("reminder-time-large-dark")
        press("OK")
        press("Repeat once")
        rule.shot("reminder-again-large-dark")
    }

    @Test
    @Config(qualifiers = "w704dp-h932dp-xhdpi")
    fun theFoldOpen() = onAFold("tall")

    @Test
    @Config(qualifiers = "w932dp-h704dp-xhdpi")
    fun theFoldTurned() = onAFold("wide")

    private fun onAFold(name: String) {
        showReminder()
        press("Date and time")
        rule.shot("reminder-date-$name")
        press("Set time")
        rule.shot("reminder-time-$name")
        press("OK")
        rule.shot("reminder-$name")
    }

    @Test
    fun aDateFoundInADocumentIsOfferedOnceWhenItOpens() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        DocDates.setOn(app, true)
        val end = LocalDate.now().plusMonths(3)
        ai.answers += """{"dates":[{"kind":"contract_end","date":"$end"}]}"""
        DocDates.find(library, doc, "Rental contract")
        var shown by mutableStateOf(true)
        show { if (shown) DocOpened(doc.id) }
        rule.until { rule.onAllNodes(hasText(DateKind.CONTRACT.title)).fetchSemanticsNodes().isNotEmpty() }
        rule.shot("date-found")
        press("Set reminder")
        rule.onNode(hasSetTextAction()).assertTextContains("Contract ends")
        rule.onNodeWithText(moment(app, end.atTime(9, 0))).assertExists()
        assertNull("the user confirms", saved)
        press("Save")
        // Not only until it is saved: the library's lock is given back on this thread, which runBlocking holds.
        rule.until { saved != null && rule.onAllNodes(hasText("Description")).fetchSemanticsNodes().isEmpty() }
        assertEquals(end.atTime(9, 0), local(saved?.at))
        runBlocking { library.update(doc.id) { it.copy(reminder = null) } }
        shown = false
        rule.waitForIdle()
        shown = true
        rule.waitForIdle()
        Thread.sleep(300)
        rule.waitForIdle()
        rule.onNodeWithText(DateKind.CONTRACT.title).assertDoesNotExist()
    }
}
