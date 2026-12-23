package app.printjet

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import app.printjet.ai.DateKind
import app.printjet.ai.DocDates
import app.printjet.ai.FakeClaude
import app.printjet.ai.ScanInsights
import app.printjet.ai.SmartNames
import app.printjet.files.AutoFolder
import app.printjet.files.BinReminder
import app.printjet.files.Library
import app.printjet.files.Reminder
import app.printjet.ui.DocOpened
import app.printjet.ui.PrintJetTheme
import app.printjet.ui.ToolHost
import app.printjet.ui.rememberOutput
import java.io.File
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowToast

/** What the app does with a reminder, the start screen and a new scan. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class StartTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    @get:Rule
    val ai = FakeClaude.Rule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val library = Library.of(app)

    private fun shows(text: String) = rule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun aReminderOpensItsDocumentAndIsForgotten() {
        val doc = runBlocking { library.add(File(app.filesDir, "Lease.txt").apply { writeText("x") }) { it.copy(reminder = Reminder(System.currentTimeMillis() - 1000)) } }
        val model = AppModel(app)
        model.setDemo(true)
        rule.setContent { PrintJetRoot(model, checkUpdates = false) }
        rule.runOnIdle { model.openDoc.value = doc.id }
        // As the first test of its process it also waits for all of PrintJet to load.
        rule.until(30) { shows("Lease") }
        rule.until { library.tree[doc.id]?.reminder == null }
    }

    @Test
    fun aFolderAndWhatIsOpenAlreadyForgetTheirRemindersToo() {
        val doc = runBlocking { library.add(File(app.filesDir, "Lease.txt").apply { writeText("x") }) }
        val folder = runBlocking { library.addFolder("Flat") { it.copy(reminder = Reminder(1)) } }
        fun forgotten(id: String) = rule.until { library.tree[id]?.reminder == null }
        StartScreen.choose(app, StartScreen.FILES)
        val model = AppModel(app)
        model.setDemo(true)
        rule.setContent { PrintJetRoot(model, checkUpdates = false) }
        rule.until(30) { shows("Flat") }
        rule.onNodeWithText("Flat").performClick()
        forgotten(folder.id)
        // The folder is open now, and so is the document the second time.
        for (id in listOf(folder.id, doc.id, doc.id)) {
            runBlocking { library.update(id) { it.copy(reminder = Reminder(1)) } }
            rule.runOnIdle { model.openDoc.value = id }
            forgotten(id)
        }
    }

    @Test
    fun theCameraStartsOnce() {
        val model = AppModel(app)
        model.setDemo(true)
        model.startCamera.value = true
        rule.setContent { PrintJetRoot(model, checkUpdates = false) }
        rule.until { shows("Scan pages") }
        assertFalse(model.startCamera.value)
    }

    @Test
    fun onlyAScanThatIsKeptIsNamedByAi() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        SmartNames.setOn(app, true)
        val manager = app.getSystemService(ConnectivityManager::class.java)
        val online = ShadowNetworkCapabilities.newInstance().also { shadowOf(it).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) }
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, online)
        rule.setContent {
            Row { for (kind in listOf(AutoFolder.SCANS, AutoFolder.ID_CARDS)) {
                val output = rememberOutput(ToolHost({}, {}), {}, { listOf("a.pdf") }, auto = kind) { listOf(File(app.filesDir, "a.pdf").apply { writeText("x") }) }
                TextButton(onClick = output.keep) { Text(kind.name) }
            } }
        }
        fun begun() = library.docs.value.filter { WorkManager.getInstance(app).getWorkInfosForUniqueWork("printjet-insights-${it.id}").get().isNotEmpty() }
        rule.onNodeWithText("ID_CARDS").performClick()
        rule.until { library.docs.value.count { !it.isFolder } == 1 }
        rule.onNodeWithText("SCANS").performClick()
        rule.until { begun().isNotEmpty() }
        assertEquals("Documents", library.tree[begun().single().folder]?.name)
    }

    private fun back() = rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }

    @Test
    fun aReminderWaitsForTheOpenTool() {
        val doc = runBlocking { library.add(File(app.filesDir, "Lease.txt").apply { writeText("x") }) { it.copy(reminder = Reminder(System.currentTimeMillis() - 1000)) } }
        // It is forgotten when the document opens.
        fun opened() = library.tree[doc.id]?.reminder == null
        val model = AppModel(app)
        model.setDemo(true)
        model.startCamera.value = true
        rule.setContent { PrintJetRoot(model, checkUpdates = false) }
        rule.until(30) { shows("Scan pages") }
        rule.runOnIdle { model.openDoc.value = doc.id }
        rule.until { ShadowToast.getTextOfLatestToast().orEmpty().contains("when you leave") }
        assertTrue("the tool is still there", shows("Scan pages"))
        assertFalse(opened())
        back()
        rule.until { opened() }
    }

    @Test
    fun theBinIsAskedAboutAfterTheCamera() {
        runBlocking { library.add(File(app.filesDir, "a.txt").apply { writeText("a") }) { it.copy(binned = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(31)) } }
        val model = AppModel(app)
        model.setDemo(true)
        model.startCamera.value = true
        rule.setContent { PrintJetRoot(model, checkUpdates = false) }
        rule.until(30) { shows("Scan pages") }
        assertFalse(shows("Empty the bin?"))
        back()
        rule.until { shows("Empty the bin?") }
        rule.onNodeWithText("Keep").performClick()
        rule.waitForIdle()
        assertFalse(shows("Empty the bin?"))
        assertFalse(BinReminder.isDue(app, library.tree.bin))
    }

    @Test
    fun theDateOfANewScanIsOfferedOnceItIsFoundAndNothingLiesOverIt() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        DocDates.setOn(app, true)
        val doc = runBlocking { library.add(File(app.filesDir, "Lease.txt").apply { writeText("x") }) }
        // It waits for a connection, as in the first seconds of a real one.
        val waits = OneTimeWorkRequestBuilder<ScanInsights>().setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        WorkManager.getInstance(app).enqueueUniqueWork("printjet-insights-${doc.id}", ExistingWorkPolicy.REPLACE, waits).result.get()
        var front by mutableStateOf(true)
        rule.setContent { PrintJetTheme(darkTheme = false) { DocOpened(doc.id, front) } }
        rule.waitForIdle()
        ai.answers += """{"dates":[{"kind":"contract_end","date":"${LocalDate.now().plusYears(1)}"}]}"""
        DocDates.find(library, doc, "Lease")
        Thread.sleep(200)
        rule.waitForIdle()
        assertFalse(shows(DateKind.CONTRACT.title))
        front = false
        rule.waitForIdle()
        WorkManagerTestInitHelper.getTestDriver(app)!!.setAllConstraintsMet(waits.id)
        rule.until { WorkManager.getInstance(app).getWorkInfoById(waits.id).get().state.isFinished }
        Thread.sleep(200)
        rule.waitForIdle()
        assertFalse("a tool lies over it", shows(DateKind.CONTRACT.title))
        front = true
        rule.until { shows(DateKind.CONTRACT.title) }
    }
}
