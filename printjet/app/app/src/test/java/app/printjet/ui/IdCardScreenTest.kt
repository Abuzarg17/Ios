package app.printjet.ui

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import app.printjet.docscan.TextReader
import app.printjet.files.Library
import app.printjet.idcard.IdCardModel
import app.printjet.idcard.IdPaper
import app.printjet.idcard.IdType
import app.printjet.idcard.MadeUpCards
import app.printjet.idcard.SideAt
import app.printjet.scan.PageStore
import app.printjet.scan.PageText
import app.printjet.scan.ScanImaging
import app.printjet.scan.TextLine
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.until
import java.io.File
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import app.printjet.idcard.SeenPapers
import app.printjet.scan.PageSize
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The screens of ID card, from the first photo to the saved page. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class IdCardScreenTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val model by lazy { IdCardModel(app, SavedStateHandle()).also { it.reader = TextReader { p, _ -> PageText(p.width, p.height, emptyList()) } } }
    private var left = 0
    private var printing by mutableStateOf(false)
    private val shown = mutableListOf<String>()
    private val opened = mutableListOf<Pair<Tool, List<Uri>>>()
    private val host = ToolHost({ left++ }, {}, open = { t, f -> opened += t to f }, show = { shown += it })

    private fun show(dark: Boolean = false, scale: Float = 1f) = rule.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
            PrintJetTheme(darkTheme = dark) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { AdaptiveBox { ProvideWindowLayout(it) { BackLayer(printing) { IdCardScreen(model, host) } } } }
                if (printing) BackHandler { printing = false }
            }
        }
    }

    private fun take(picture: Bitmap, chosen: Boolean = false) {
        rule.runOnIdle { model.add(MadeUpCards.file(File(app.cacheDir, "pictures"), picture), chosen) }
        rule.until { model.busy.value == null }
    }

    /** The pictures on the screen are made on other threads. */
    private fun untilShown(what: String) = rule.until { rule.onAllNodesWithContentDescription(what).fetchSemanticsNodes().isNotEmpty() }

    private fun tap(text: String) = rule.onNodeWithText(text).performClick()
    /** In the open menu of page sizes; the colours are "Original" too. */
    private fun original() = rule.onAllNodesWithText("Original")[1].performClick()
    private fun back() = rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }

    /** The whole way with both sides, with pictures of every step. */
    private fun bothSides(name: String) {
        rule.shot("$name-1-start")
        tap("Both sides")
        rule.onNodeWithText("First the front").assertIsDisplayed()
        rule.shot("$name-2-front")
        take(MadeUpCards.photo(), chosen = true)
        rule.runOnIdle { model.frame(MadeUpCards.leaning) }
        rule.onNodeWithText("First side: front").assertIsDisplayed()
        untilShown("Photo of the front with a frame")
        rule.shot("$name-3-crop")
        tap("Next")
        untilShown("Front of the card")
        rule.onNodeWithText("Now the back").assertExists()
        rule.onNodeWithText("One side").assertDoesNotExist()
        rule.shot("$name-4-back")
        take(MadeUpCards.card(back = true))
        rule.onNodeWithText("Second side: back").assertIsDisplayed()
        tap("Continue")
        untilShown("Front of the card")
        untilShown("Back of the card")
        rule.shot("$name-5-page")
    }

    @Test
    fun bothSidesInTheLight() {
        show()
        bothSides("idcard-light")
        rule.onNodeWithText("Round corners").performScrollTo()
        rule.onNodeWithText("Date and time").performScrollTo()
        rule.shot("idcard-light-6-options")

        // Original asks first; Cancel leaves it, the other makes two pages.
        tap("A4")
        original()
        rule.shot("idcard-light-7-original")
        tap("Cancel")
        assertEquals(IdPaper.A4, model.state.value.paper)
        tap("A4")
        original()
        tap("Two pages")
        assertEquals(listOf(1, 1), model.state.value.pages.map { it.size })
        rule.onNodeWithText("2 pages").assertIsDisplayed()
        rule.onNodeWithContentDescription("Undo").performClick()
        rule.onNodeWithText("1 page").assertIsDisplayed()

        // Leaving asks, until it is saved.
        back()
        rule.onNodeWithText("Leave without saving?").assertIsDisplayed()
        tap("Stay")
        assertEquals(0, left)
        // Asked before: the next one gets the next number.
        val name = model.name()
        tap("Save")
        tap("In My files")
        rule.until { shown.size == 1 }
        val library = Library.of(app)
        val doc = library.docs.value.single { !it.isFolder }
        assertEquals(name, doc.name)
        assertEquals("ID cards", library.tree[doc.folder]!!.name)
        back()
        rule.waitForIdle()
        assertEquals("nothing to lose any more", 1, left)
    }

    /**
     * On a very small screen, and not only for its own sake: under Robolectric a text field in any
     * AlertDialog never comes to rest on the 360 x 800 dp screen of the other tests.
     */
    @Test
    @Config(qualifiers = "w320dp-h470dp")
    fun theNameIsTheFilesName() {
        show()
        take(MadeUpCards.card())
        rule.onNodeWithText("Date and time").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Name").performTextReplacement("Sara's card")
        rule.shot("idcard-light-8-name")
        tap("OK")
        rule.onNodeWithText("Sara's card").assertExists()
        tap("Save")
        tap("In My files")
        rule.until { shown.size == 1 }
        assertEquals("Sara's card", Library.of(app).docs.value.single { !it.isFolder }.name)
    }

    @Test
    fun bothSidesInTheDark() {
        show(dark = true)
        bothSides("idcard-dark")
    }

    @Test
    fun bothSidesWithLargeWriting() {
        show(scale = 2f)
        bothSides("idcard-large")
        rule.onNodeWithText("Round corners").performScrollTo()
        rule.shot("idcard-large-6-options")
    }

    @Test
    fun aPassportGoesInItsOwnFolder() {
        show()
        tap("Passport")
        rule.shot("idcard-passport-1")
        take(MadeUpCards.passport())
        untilShown("Passport")
        rule.shot("idcard-passport-2")
        rule.onNodeWithText("Add the back").assertDoesNotExist()
        tap("Save")
        tap("In My files")
        rule.until { shown.size == 1 }
        val library = Library.of(app)
        assertEquals("Passports", library.tree[library.docs.value.single { !it.isFolder }.folder]!!.name)
    }

    /** The Fold's cover screen, unfolded, and turned: the next step is in view on all of them. */
    @Test
    @Config(qualifiers = "w411dp-h659dp-xhdpi")
    fun bothSidesOnTheCoverScreen() = onAFold("idcard-411x659")

    @Test
    @Config(qualifiers = "w704dp-h932dp-xhdpi")
    fun bothSidesUnfolded() = onAFold("idcard-704x932")

    @Test
    @Config(qualifiers = "w932dp-h704dp-xhdpi")
    fun bothSidesUnfoldedAndTurned() {
        onAFold("idcard-932x704")
        val page = rule.onNodeWithContentDescription("Back of the card").getUnclippedBoundsInRoot()
        assertTrue("the options are beside the page", rule.onNodeWithText("Page size").getUnclippedBoundsInRoot().left > page.right)
        assertTrue("and the page is large", page.right - page.left > 120.dp)
    }

    private fun onAFold(name: String) {
        show()
        tap("Both sides")
        rule.onNodeWithText("Scan the front").assertIsDisplayed()
        rule.onNodeWithText("Choose a photo").assertIsDisplayed()
        tap("One side")
        bothSides(name)
    }

    @Test
    fun aNewPhotoIsNotLostWithoutAQuestion() {
        show()
        take(MadeUpCards.photo(), chosen = true)
        back()
        rule.onNodeWithText("Discard this photo?").assertIsDisplayed()
        tap("Stay")
        tap("Continue")
        val found = model.state.value.pages[0][0].corners
        rule.onNodeWithContentDescription("Crop the card").performScrollTo().performClick()
        rule.onNodeWithText("Done").assertIsDisplayed()
        back()
        rule.onNodeWithText("Discard the new frame?").assertDoesNotExist()
        rule.onNodeWithContentDescription("Crop the card").performClick()
        tap("Whole picture")
        rule.runOnIdle { model.frame(MadeUpCards.leaning) }
        back()
        tap("Discard")
        assertEquals("the frame is as it was", found, model.state.value.pages[0][0].corners)
        rule.onNodeWithContentDescription("Delete the card").performScrollTo().performClick()
        rule.onNodeWithText("Scan the card").assertExists()
        rule.onNodeWithContentDescription("Undo").performClick()
        assertEquals(1, model.state.value.pages.size)
    }

    /** At 200 % the words that were cut off before: beside each other they had no room. */
    @Test
    fun aPassportFromTheGalleryWithLargeWriting() {
        show(scale = 2f)
        tap("Passport")
        take(MadeUpCards.passport(), chosen = true)
        val other = rule.onNodeWithText("Other photo").getUnclippedBoundsInRoot()
        assertTrue("below each other", rule.onNodeWithText("Continue").getUnclippedBoundsInRoot().top >= other.bottom)
        rule.shot("idcard-large-passport-crop")
        tap("Continue")
        untilShown("Passport")
        rule.onNodeWithContentDescription("Crop the passport").performScrollTo()
        rule.shot("idcard-large-passport")
        assertTrue(rule.onNodeWithContentDescription("Crop the passport").getUnclippedBoundsInRoot().left < 40.dp)
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-xhdpi")
    fun aPhoneOnItsSideLeavesRoomForThePhoto() {
        show()
        take(MadeUpCards.photo(), chosen = true)
        untilShown("Photo of the card with a frame")
        rule.shot("idcard-side-crop")
        val photo = rule.onNodeWithContentDescription("Photo of the card with a frame").getUnclippedBoundsInRoot()
        assertTrue("${photo.bottom - photo.top}", photo.bottom - photo.top > 180.dp)
    }

    @Test
    fun aFailedSaveIsNoSave() {
        show()
        take(MadeUpCards.card())
        untilShown("Card")
        // No room: My files can't take anything.
        val home = File(app.noBackupFilesDir, "library")
        home.deleteRecursively()
        home.writeText("in the way")
        tap("Save")
        tap("In My files")
        rule.until { model.message.value != null }
        back()
        rule.onNodeWithText("Leave without saving?").assertIsDisplayed()
        assertEquals(0, left)
    }

    @Test
    fun backFromThePrintScreenDoesNotAskAboutTheCard() {
        show()
        take(MadeUpCards.card())
        rule.runOnIdle { printing = true }
        back()
        rule.runOnIdle { assertFalse(printing) }
        rule.onNodeWithText("Leave without saving?").assertDoesNotExist()
        assertEquals(1, model.state.value.pages.size)
        back()
        rule.onNodeWithText("Leave without saving?").assertIsDisplayed()
    }

    @Test
    fun deletingTheLastCardInOriginalSizeStartsAgain() {
        show()
        tap("Both sides")
        take(MadeUpCards.card())
        tap("Next")
        tap("Finish with the front only")
        rule.runOnIdle { model.setPaper(IdPaper.ORIGINAL) }
        rule.onNodeWithContentDescription("Delete the card").performScrollTo().performClick()
        rule.onNodeWithText("Scan the front").assertExists()
    }

    @Test
    fun aCardCanBecomeADocument() {
        show()
        take(MadeUpCards.card())
        rule.onNodeWithText("ID card", useUnmergedTree = true)
        rule.onNodeWithText("Type").performScrollTo()
        rule.onAllNodesWithText("ID card")[1].performClick()
        rule.shot("idcard-type")
        tap("Document")
        rule.until { opened.size == 1 }
        assertEquals(Tool.DOC_SCAN, opened.single().first)
        assertTrue(File(opened.single().second.single().path!!).isFile)
        rule.onAllNodesWithText("ID card")[1].performClick()
        tap("Passport")
        assertEquals(IdType.PASSPORT, model.state.value.type)
        rule.runOnIdle { model.turn(SideAt(0, 0)) }
        assertFalse(model.state.value.pages[0][0].isWide)
    }

    @Test
    fun scanDocumentSaysWhenAPageIsACard() {
        val store = PageStore(File(app.filesDir, "hint"))
        for (picture in listOf(Bitmap.createBitmap(1000, 1414, Bitmap.Config.ARGB_8888), MadeUpCards.card())) {
            MadeUpCards.file(store.dir, picture).let { f -> store.newFile().also { f.renameTo(it) } }.let { ScanImaging.addPicture(store, it, 0) }
        }
        // Set to a paper size it would be stretched to, as in the scan's own PDF.
        rule.runOnIdle { store.change { it.copy(size = PageSize.A4) } }
        val seen = SeenPapers()
        var there by mutableStateOf(true)
        var read = 0
        val reader = TextReader { p, _ -> read++; PageText(p.width, p.height, listOf("SAMPLE", "SARA").map { TextLine(it, 0f, 0f, 9f, 9f) }) }
        rule.setContent {
            PrintJetTheme(darkTheme = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    val pages by store.pages.collectAsState()
                    val scope = rememberCoroutineScope()
                    if (there) ToolBody { IdPaperHint(pages, seen, reader) { of -> scope.launch { openAsIdCard(app, of, host) } } }
                }
            }
        }
        rule.until { rule.onAllNodesWithText("Page 2 looks like", substring = true).fetchSemanticsNodes().isNotEmpty() }
        rule.shot("idcard-hint")
        rule.runOnIdle { store.rotate(store.pages.value[1].id, 90) }
        tap("Real size")
        rule.until { opened.size == 1 }
        assertEquals("each page is looked at once", 2, read)
        assertEquals(Tool.ID_CARD, opened.single().first)
        rule.runOnIdle { model.open(opened.single().second) }
        rule.until { model.busy.value == null }
        assertEquals(IdType.CARD, model.state.value.type)
        assertFalse("turned as it was there", model.state.value.pages[0][0].isWide)
        tap("No")
        rule.onNodeWithText("Real size").assertDoesNotExist()
        // Another tool in between: neither read again nor asked again.
        rule.runOnIdle { there = false }
        rule.waitForIdle()
        rule.runOnIdle { there = true }
        rule.waitForIdle()
        rule.onNodeWithText("Real size").assertDoesNotExist()
        assertEquals(2, read)
    }
}
