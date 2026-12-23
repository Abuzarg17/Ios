package app.printjet.receipt

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import app.printjet.ai.AiException
import app.printjet.ai.FakeClaude
import app.printjet.ai.SmartNames
import app.printjet.files.Doc
import app.printjet.files.ItemLock
import app.printjet.files.Library
import app.printjet.pdftools.PdfPages
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.PdfTools
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.ui.PageInView
import app.printjet.ui.PrintJetTheme
import app.printjet.ui.ReceiptScreen
import app.printjet.ui.Tool
import app.printjet.ui.ToolHost
import app.printjet.until
import app.printjet.word.HtmlPdf
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.annotation.GraphicsMode

/** The Receipts tool from the photo to the shared data; the AI is a stand-in. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class ReceiptScreenTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    @get:Rule
    val ai = FakeClaude.Rule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val library by lazy { Library.of(app) }

    // Not from the activity's provider: its factory keeps the application of the first test.
    private val model by lazy { ReceiptModel(app) }
    private val opened = mutableListOf<Pair<Tool, List<Uri>>>()
    private val shown = mutableListOf<String>()
    private var left = 0

    @Before
    fun setUp() = PdfTools.init(app)

    private fun screen(dark: Boolean = false, text: Float = 1f) = rule.setContent {
        PrintJetTheme(darkTheme = dark) {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, text)) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    ReceiptScreen(model, ToolHost({ left++ }, {}, open = { t, f -> opened += t to f }, show = { shown += it }))
                }
            }
        }
    }

    private fun demo(name: String) = DemoReceipts.write(DemoReceipts.all.first { it.name == name }, File(app.cacheDir, "camera"))

    private fun pdf(name: String, pages: Int) = File(app.filesDir, "$name.pdf").also { f -> PDDocument().use { d -> repeat(pages) { d.addPage(PDPage()) }; d.save(f) } }

    private fun keep(file: File, set: (Doc) -> Doc = { it }) = runBlocking { library.add(file, set = set) }

    private fun open(doc: Doc) {
        rule.runOnIdle { model.open(listOf(library.uriOf(doc))) }
        idle()
        assertNotNull(model.opened.value)
    }

    private fun idle() = rule.until { model.busy.value == null }

    /** The pages' pictures are there: nothing turns any more. */
    private fun drawn() = rule.until { rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).fetchSemanticsNodes().isEmpty() }

    private fun tap(text: String) = rule.onNodeWithText(text).performClick()

    private fun scrollTo(text: String) = rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text))

    private fun box(label: String) = hasText(label) and hasSetTextAction()

    @Test
    fun demoReceiptsToTryTheAiOn() {
        val to = System.getenv("PRINTJET_SHOTS")?.let(::File) ?: File(app.cacheDir, "demo")
        for (d in DemoReceipts.all) assertTrue(DemoReceipts.write(d, to).length() > 10_000)
    }

    @Test
    fun aNewReceiptIsKeptThenReadWhenAskedAndSharedAsAPdf() {
        ai.answers += Answers.ENGLISH
        screen()
        rule.shot("receipt-start")
        rule.runOnIdle { model.add(listOf(demo("english"))) }
        idle()
        val doc = library.docs.value.single { !it.isFolder }
        assertEquals("Receipts", library.tree[doc.folder]?.name)
        assertTrue("its pages can be edited", doc.scanned)
        PDDocument.load(library.fileOf(doc)).use { p ->
            val box = p.getPage(0).mediaBox
            assertEquals("the page has the receipt's shape", 1180f / 620, box.height / box.width, 0.02f)
            assertTrue("and fits on A4", box.height <= 842.5f && box.height > 800)
        }
        assertTrue("nothing is sent before the user asks", ai.asked.isEmpty())
        rule.waitForIdle()
        drawn()
        rule.shot("receipt-pages")
        tap("Read receipt")
        idle()
        assertEquals(listOf("image/jpeg"), ai.asked.single().files.map { it.mime })
        assertEquals(ReadPage(0, model.opened.value!!.receipts[0].receipt), ReceiptData.known(library, doc).single())
        rule.waitForIdle()
        rule.shot("receipt-data")
        for (t in listOf("CORNER PANTRY", "Oat milk", "3.25 USD", "24.47 USD", "26.49 USD", "•••• 4821")) { scrollTo(t); rule.onAllNodesWithText(t)[0].assertIsDisplayed() }
        rule.shot("receipt-data-end")
        rule.onNodeWithContentDescription("More").performClick()
        rule.shot("receipt-menu")
        tap("Show in My files")
        assertEquals(listOf(doc.id), shown)
        tap("Share as PDF")
        rule.until { opened.isNotEmpty() }
        val (tool, files) = opened.single()
        assertEquals(Tool.SHARE, tool)
        assertEquals("${doc.name} data.pdf", File(files.single().path!!).name)
        assertTrue(File(files.single().path!!).length() > 0)
    }

    @Test
    fun missingValuesShowADashAndTheGroupsStandInTheirOrder() {
        ai.answers += Answers.page("merchant" to "Kiosk", "total" to ("3.00" to 3))
        screen()
        open(keep(demo("faded")))
        rule.runOnIdle { model.read() }
        idle()
        val order = listOf("Category", "Subcategory", "Name", "Address", "Phone", "Email", "Website", "Country", "City", "Unit name", "Subtotal", "Discount", "Tax", "Tip", "Total",
            "Payment method", "Card type", "Masked card number", "Amount tendered", "Change due", "Payment date", "Payment time")
        assertEquals(order, Section.entries.flatMap { s -> (if (s == Section.UNITS) listOf("Unit name") else emptyList()) + s.fields.map { it.title } })
        for (t in order) { scrollTo(t); rule.onNodeWithText(t).assertExists() }
        assertTrue(rule.onAllNodesWithText("—").fetchSemanticsNodes().isNotEmpty())
        assertNull("a picture from My files stays where it is", library.docs.value.single().folder)
    }

    @Test
    fun valuesAreEditedAsFreeTextAndKept() {
        ai.answers += Answers.GERMAN
        screen()
        val doc = keep(demo("german"))
        open(doc)
        rule.runOnIdle { model.read() }
        idle()
        tap("Edit")
        rule.onNodeWithText("Save").assertIsNotEnabled()
        rule.shot("receipt-edit")
        // Back without a change asks nothing.
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.onNodeWithText("Receipt data").assertExists()
        assertEquals(0, left)

        tap("Edit")
        scrollTo("Total")
        rule.onNode(box("Total")).performTextReplacement("99 bottles")
        rule.onNodeWithText("Save").assertIsEnabled()
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.shot("receipt-discard")
        tap("Discard")
        scrollTo("21,05 EUR")
        assertEquals("the old value is back", 1, rule.onAllNodesWithText("21,05 EUR").fetchSemanticsNodes().size)

        tap("Edit")
        scrollTo("Total")
        rule.onNode(box("Total")).performTextReplacement("30,00 EUR")
        rule.onNode(box("Discount")).performTextReplacement("")
        tap("Save")
        idle()
        val kept = ReceiptData.known(library, doc).single().receipt!!
        assertEquals("30,00 EUR", kept[Field.TOTAL])
        assertFalse(Field.DISCOUNT in kept.texts)
        scrollTo("Doesn't add up: the subtotal and tax make 24,78 EUR.")
        rule.shot("receipt-doubt")

        val copyOnDisk = library.side(doc).list()!!.toList()
        assertEquals("no half-written file stays", listOf("receipt.json"), copyOnDisk)

        // Everything emptied: nothing to save.
        rule.runOnIdle { model.edit(); model.change { Receipt(items = listOf(Item())) } }
        rule.onNodeWithText("Save").assertIsNotEnabled()
    }

    /** On a busy phone every step is done before anybody waits for it. A new receipt was kept then, but not shown. */
    @Test
    fun workThatNeverHasToWaitIsKnownToo() {
        var known = false
        rule.runOnIdle { model.start("Saving", surely = true) { known = model.isAt(this) } }
        assertTrue(known)
        assertNull(model.busy.value)
    }

    @Test
    fun severalReceiptsArePagesWithArrowsAndFailedOnesCanBeTriedAgain() {
        ai.answers += listOf(Answers.ENGLISH, Answers.GERMAN, Answers.NONE, Answers.page("merchant" to "Fourth"))
        var n = 0
        // The second page fails.
        ai.whileAsking = { if (n++ == 1) ai.problem = AiException("The AI is busy. Try again in a minute.") }
        screen()
        val doc = keep(pdf("Trip", 4))
        open(doc)
        rule.onNodeWithText("4 pages").assertExists()
        tap("Read receipts")
        idle()
        assertEquals("what stands under it isn't said twice", "Pages read: 3 of 4. The AI is busy. Try again in a minute.", model.message.value)
        rule.onNodeWithText("1 / 2").assertExists()
        rule.onNodeWithText("1 page isn't read yet").assertExists()
        rule.onNodeWithText("No receipt found on page 4").assertExists()
        rule.shot("receipt-several")
        rule.onNodeWithContentDescription("Next receipt").performClick()
        rule.onNodeWithText("2 / 2").assertExists()
        rule.onNodeWithText("Bäckerei Musterkorn").assertExists()
        rule.onNodeWithContentDescription("Next receipt").assertIsNotEnabled()

        // Only the page that failed is sent again.
        tap("Read")
        idle()
        assertEquals(5, ai.asked.size)
        assertEquals(listOf("CORNER PANTRY", "Fourth", "Bäckerei Musterkorn"), model.opened.value!!.receipts.map { it.receipt!![Field.MERCHANT] })
        assertNull(model.message.value)

        // Opened again, everything is there without asking; a copy has it too.
        val copy = runBlocking { library.copy(listOf(doc.id), null) }.single()
        for (d in listOf(doc, copy)) {
            rule.runOnIdle { model.close() }
            rule.until { model.opened.value == null }
            open(d)
            assertEquals(3, model.opened.value!!.receipts.size)
        }
        assertEquals(5, ai.asked.size)
    }

    /** However long a receipt is; while one is edited there is no other. */
    @Test
    fun theArrowsStayAboveTheButtons() {
        ai.answers += listOf(Answers.ENGLISH, Answers.GERMAN)
        screen()
        open(keep(pdf("Trip", 2)))
        rule.runOnIdle { model.read() }
        idle()
        scrollTo("Payment time")
        val arrow = rule.onNodeWithContentDescription("Next receipt").assertIsDisplayed()
        assertTrue(arrow.getUnclippedBoundsInRoot().bottom <= rule.onNodeWithText("Edit").getUnclippedBoundsInRoot().top)
        rule.shot("receipt-several-end")
        arrow.performClick()
        rule.onNodeWithText("Bäckerei Musterkorn").assertIsDisplayed()
        tap("Edit")
        rule.onNodeWithText("2 / 2").assertDoesNotExist()
        rule.onNodeWithContentDescription("Previous receipt").assertDoesNotExist()
        tap("Cancel")
        rule.onNodeWithText("2 / 2").assertIsDisplayed()
    }

    private fun right(text: String) = rule.onNodeWithText(text, useUnmergedTree = true).getUnclippedBoundsInRoot().right.value

    @Test
    fun theSubtotalStandsUnderTheUnitPrices() {
        ai.answers += Answers.ENGLISH
        screen()
        open(keep(demo("english")))
        rule.runOnIdle { model.read() }
        idle()
        scrollTo("Subtotal")
        assertEquals(right("3.25 USD"), right("24.47 USD"), 1f)
        rule.shot("receipt-units")
    }

    @Test
    fun withoutAConnectionNothingOpensAndTheReceiptIsStillKept() {
        val problem = "No connection to the AI. Check the internet and try again."
        ai.answers += Answers.ENGLISH
        ai.whileAsking = { ai.problem = AiException(problem) }
        screen()
        rule.runOnIdle { model.open(listOf(Uri.fromFile(pdf("Bills", 5)))) }
        idle()
        assertTrue("not kept before it is read", library.docs.value.isEmpty())
        rule.runOnIdle { model.read() }
        idle()
        rule.onNodeWithText(problem).assertIsDisplayed()
        assertEquals("the same problem twice isn't about the pages", 2, ai.asked.size)
        assertEquals(listOf("Receipts", "Bills"), library.docs.value.map { it.name })
        assertTrue("a document with receipts, though not read yet", ReceiptData.has(library, library.docs.value.last()))

        ai.whileAsking = {}
        ai.answers.clear()
        ai.answers += Answers.NONE
        rule.runOnIdle { model.read() }
        idle()
        assertEquals("The AI found no receipt on pages 1, 2, 3, 4, 5.", model.message.value)
        rule.onNodeWithText("Try again").assertIsEnabled()
        assertEquals("not kept twice", 2, library.docs.value.size)
    }

    @Test
    fun readingCanBeCancelledAndWhatWasReadStays() {
        ai.answers += Answers.ENGLISH
        var n = 0
        ai.whileAsking = { if (n++ == 1) { Handler(Looper.getMainLooper()).post { model.stop() }; Thread.sleep(500) } }
        screen()
        val doc = keep(pdf("Trip", 3))
        open(doc)
        rule.runOnIdle { model.read() }
        rule.until { n == 2 && !model.reading.value }
        rule.waitForIdle()
        assertEquals(1, ReceiptData.known(library, doc).size)
        assertNull(model.message.value)
        rule.onNodeWithText("2 pages aren't read yet").assertExists()
        ai.whileAsking = {}
        tap("Read")
        idle()
        assertEquals(3, model.opened.value!!.receipts.size)
    }

    @Test
    fun readingAgainReplacesTheShownReceiptOnly() {
        ai.answers += listOf(Answers.ENGLISH, Answers.GERMAN, Answers.NONE, Answers.page("merchant" to "New"))
        screen()
        open(keep(pdf("Trip", 2)))
        rule.runOnIdle { model.read() }
        idle()
        fun shops() = model.opened.value!!.receipts.map { it.receipt!![Field.MERCHANT] }
        rule.runOnIdle { model.turn(1) }
        for (shop in listOf("Bäckerei Musterkorn", "New")) {
            rule.onNodeWithContentDescription("More").performClick()
            tap("Read this receipt again")
            tap("Read again")
            idle()
            assertEquals("nothing found: the old one stays", listOf("CORNER PANTRY", shop), shops())
        }
    }

    /** Read as one document: it is kept behind their PIN. */
    @Test
    fun twoLockedPicturesBecomeALockedDocument() {
        ai.answers += listOf(Answers.ENGLISH, Answers.GERMAN)
        val pin = ItemLock("x", false)
        val pictures = DemoReceipts.all.take(2).map { d -> keep(demo(d.name)) { it.copy(lock = pin) } }
        screen()
        rule.runOnIdle { model.open(pictures.map(library::uriOf), null) }
        idle()
        rule.runOnIdle { model.read() }
        idle()
        val made = rule.runOnIdle { model.opened.value!!.doc!! }
        assertEquals(pin, library.tree[made.id]?.lock)
        val data = runBlocking { model.pdfToShare() }
        assertTrue(library.isPrivate(listOf(Uri.fromFile(data))))
    }

    @Test
    fun readReceiptsAreListedAndLockedOnesAreNot() {
        ai.answers += listOf(Answers.ENGLISH, Answers.GERMAN)
        val a = keep(pdf("Groceries", 2))
        val b = keep(pdf("Secret", 1)) { it.copy(lock = ItemLock("x", false)) }
        ReceiptData.keep(library, b, listOf(ReadPage(0, Receipt(mapOf(Field.MERCHANT to "Hidden shop")))))
        screen()
        open(a)
        rule.runOnIdle { model.read() }
        idle()
        rule.runOnIdle { model.close() }
        rule.until { model.saved.value.isNotEmpty() }
        rule.onNodeWithText("2026-03-14 · 26.49 USD · 1 more").assertExists()
        rule.onNodeWithText("Hidden shop").assertDoesNotExist()
        rule.shot("receipt-list")
        val table = runBlocking { model.table() }
        assertTrue(table.name, table.name.matches(Regex("Receipts \\d{4}-\\d\\d-\\d\\d\\.xlsx")))
        tap("CORNER PANTRY")
        rule.until { model.opened.value != null }
        idle()
        rule.waitForIdle()
        // Back goes to the list it was chosen from, and only then out of the tool.
        rule.onNodeWithContentDescription("Back").performClick()
        rule.waitForIdle()
        assertNull(model.opened.value)
        assertEquals(0, left)
        rule.onNodeWithContentDescription("Back").performClick()
        assertEquals(1, left)
    }

    @Test
    fun aPdfWithAPasswordAsksForItAndStaysProtected() {
        ai.answers += Answers.ENGLISH
        val locked = File(app.filesDir, "Bill.pdf").also { PdfTools.protect(pdf("plain", 1), it, "abcd") }
        rule.runOnIdle { model.open(listOf(Uri.fromFile(locked))) }
        idle()
        rule.runOnIdle { model.unlock("wrong") }
        idle()
        assertTrue(model.locked.value!!.wrong)
        rule.runOnIdle { model.unlock("abcd") }
        idle()
        assertNull(model.locked.value)
        rule.runOnIdle { model.read() }
        idle()
        val doc = library.docs.value.last()
        assertEquals("Bill", doc.name)
        assertEquals("kept as it came", locked.length(), library.fileOf(doc).length())
        assertEquals(1, model.opened.value!!.receipts.size)
    }

    @Test
    fun aFileThatIsNoPictureSaysSo() {
        screen()
        val bad = File(app.filesDir, "bad.jpg").apply { writeText("no picture") }
        rule.runOnIdle { model.open(listOf(Uri.fromFile(bad))) }
        idle()
        assertEquals("This picture can't be read.", model.message.value)
        assertNull(model.opened.value)
        assertTrue("no copies stay", File(app.cacheDir, "receipt").walk().none { it.isFile })
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp-xhdpi")
    fun darkWithLargeTextOnASmallPhone() {
        ai.answers += Answers.GERMAN
        screen(dark = true, text = 2f)
        rule.shot("receipt-large-start")
        open(keep(demo("tip")))
        rule.waitForIdle()
        drawn()
        rule.shot("receipt-large-pages")
        rule.runOnIdle { model.read() }
        idle()
        rule.shot("receipt-large-data")
        scrollTo("Subcategory")
        rule.shot("receipt-large-values")
        scrollTo("Subtotal")
        assertEquals(right("Unit price"), right("23,40 EUR"), 1f)
        rule.shot("receipt-large-units")
        tap("Edit")
        scrollTo("Units")
        rule.shot("receipt-large-edit")
    }

    @Test
    @Config(qualifiers = "w932dp-h704dp-xhdpi")
    fun unfoldedAndTurned() = wide("932x704", left = 146f)

    @Test
    @Config(qualifiers = "w704dp-h932dp-xhdpi")
    fun unfolded() = wide("704x932", left = 32f)

    /** On an unfolded phone the data is a column in the middle, with the buttons below in line with it. */
    private fun wide(name: String, left: Float) {
        ai.answers += Answers.GERMAN
        screen()
        rule.shot("receipt-start-$name")
        open(keep(demo("german")))
        rule.waitForIdle()
        drawn()
        rule.shot("receipt-page-$name")
        val page = rule.onNodeWithContentDescription("Page 1").getUnclippedBoundsInRoot()
        assertTrue("the page is seen whole", page.bottom + 12.dp < rule.onNodeWithText("Read receipt").getUnclippedBoundsInRoot().top)
        rule.runOnIdle { model.read() }
        idle()
        rule.waitForIdle()
        rule.shot("receipt-data-$name")
        assertEquals(left, rule.onNodeWithText("Merchant").getUnclippedBoundsInRoot().left.value, 1f)
        assertEquals(left, rule.onNodeWithText("Edit").getUnclippedBoundsInRoot().left.value, 1f)
        tap("Edit")
        rule.waitForIdle()
        rule.shot("receipt-edit-$name")
        tap("Cancel")
        open(keep(pdf("Trip", 7)))
        rule.waitForIdle()
        drawn()
        rule.shot("receipt-pages-$name")
    }

    // What the comparison of the features and the review of the code found.

    private fun menu(entry: String) {
        rule.onNodeWithContentDescription("More").performClick()
        tap(entry)
    }

    private fun failing(vararg calls: Int, thisOnly: Boolean = false) {
        var n = 0
        ai.whileAsking = { if (n++ in calls) ai.problem = AiException("It didn't work.", thisOnly = thisOnly) }
    }

    @Test
    fun aProblemWithSomePagesKeepsNoOtherFromBeingRead() {
        ai.answers += Answers.ENGLISH
        screen()
        open(keep(pdf("Trip", 6)))
        failing(0, 2)
        rule.runOnIdle { model.read() }
        idle()
        assertEquals("a page was read in between", 6, ai.asked.size)
        assertEquals("Pages read: 4 of 6. It didn't work.", model.message.value)
        // The number is that of the whole document, not of this run.
        failing(0)
        rule.runOnIdle { model.read() }
        idle()
        assertEquals("Pages read: 5 of 6. It didn't work.", model.message.value)

        open(keep(pdf("Others", 4)))
        failing(0, 1, thisOnly = true)
        ai.asked.clear()
        rule.runOnIdle { model.read() }
        idle()
        assertEquals("about the pages: the others are still tried", 4, ai.asked.size)
        assertEquals(2, model.opened.value!!.receipts.size)
    }

    /** 200 % letters on a small phone, with everything to say at once: the receipt keeps its place. */
    @Test
    fun manyNotesLeaveRoomForTheReceipt() {
        ai.answers += listOf(Answers.GERMAN, Answers.NONE)
        screen(dark = true, text = 2f)
        open(keep(pdf("Trip", 4)))
        failing(1, 2, thisOnly = true)
        rule.runOnIdle { model.read() }
        idle()
        rule.onNodeWithText("Edit").assertIsDisplayed()
        rule.onNodeWithText("Trip").assertIsDisplayed()
        rule.shot("receipt-large-notes")
    }

    @Test
    fun aPageWithoutAReceiptCanBeReadOnceMore() {
        ai.answers += listOf(Answers.ENGLISH, Answers.NONE, Answers.GERMAN)
        screen()
        val doc = keep(pdf("Trip", 2))
        open(doc)
        rule.runOnIdle { model.read() }
        idle()
        rule.runOnIdle { model.close() }
        open(doc)
        rule.onNodeWithText("No receipt found on page 2").assertIsDisplayed()
        tap("Try again")
        idle()
        assertEquals(3, ai.asked.size)
        assertEquals(2, model.opened.value!!.receipts.size)
        rule.onNodeWithText("Try again").assertDoesNotExist()
    }

    @Test
    fun aReceiptThatIsNotReadYetIsKnownAndListedAndALetterIsNot() {
        ai.answers += Answers.NONE
        screen()
        rule.runOnIdle { model.add(listOf(demo("english"))) }
        idle()
        val doc = library.docs.value.single { !it.isFolder }
        assertTrue(ReceiptData.has(library, doc))
        rule.runOnIdle { model.close() }
        rule.until { model.saved.value.size == 1 }
        rule.onNodeWithText("Not read yet").assertExists()
        rule.onNodeWithText("Excel table").assertDoesNotExist()
        tap(doc.name)
        idle()
        rule.until { model.opened.value != null }
        rule.onNodeWithText("Read receipt").assertExists()

        val letter = keep(pdf("Letter", 1))
        open(letter)
        rule.runOnIdle { model.read() }
        idle()
        assertFalse(ReceiptData.has(library, letter))
    }

    @Test
    fun everyLetterTypedIsKept() {
        ai.answers += Answers.GERMAN
        screen()
        open(keep(demo("german")))
        rule.runOnIdle { model.read() }
        idle()
        tap("Edit")
        scrollTo("Tip")
        for (letter in "26.49") rule.onNode(box("Tip")).performTextInput("$letter")
        assertEquals("26.49", model.draft!![Field.TIP])
        // Compose sees the change itself. From a flow it would hear of it later, and a slow phone draws the old text meanwhile.
        var seen = false
        Snapshot.observe({ seen = true }) { model.draft }
        assertTrue(seen)
    }

    @Test
    fun aProblemIsSeenWhereverTheListStands() {
        ai.answers += Answers.GERMAN
        screen()
        val doc = keep(demo("german"))
        open(doc)
        rule.runOnIdle { model.read() }
        idle()
        scrollTo("Payment time")
        ai.whileAsking = {
            ai.problem = AiException("No connection.")
        }
        rule.runOnIdle { model.readAgain() }
        idle()
        rule.onNodeWithText("No connection.").assertIsDisplayed()
        rule.shot("receipt-problem")

        // Saving fails while editing: said, and the text stays.
        tap("Edit")
        scrollTo("Total")
        rule.onNode(box("Total")).performTextReplacement("1,00")
        rule.runOnIdle { runBlocking { library.delete(listOf(doc.id)) } }
        tap("Save")
        idle()
        rule.onNodeWithText("This document is gone from My files, so its data can't be kept.").assertIsDisplayed()
        assertEquals("1,00", model.draft!![Field.TOTAL])
    }

    private fun bad() = File(app.cacheDir, "bad${System.nanoTime()}.jpg").apply { writeText("no picture") }

    @Test
    fun onlyThePictureThatCannotBeReadIsLeftOut() {
        screen()
        // As ui/Pictures.kt does when some couldn't be copied.
        rule.runOnIdle { model.say("2 pictures can't be read."); model.add(listOf(demo("english"), bad(), demo("german"))) }
        idle()
        assertEquals(2, model.opened.value!!.pages)
        assertNotNull(model.opened.value!!.doc)
        rule.onNodeWithText("2 pictures can't be read. 1 picture can't be read.").assertIsDisplayed()
        rule.runOnIdle { model.close(); model.add(listOf(bad())) }
        idle()
        assertEquals("This picture can't be read.", model.message.value)
        assertNull(model.opened.value)
    }

    @Test
    fun leavingWhileANewReceiptIsSavedLosesNothing() {
        screen()
        rule.runOnIdle { model.add(listOf(demo("english"), demo("german"))); model.close() }
        rule.until { library.docs.value.any { !it.isFolder } }
        rule.waitForIdle()
        assertEquals(2, library.docs.value.single { !it.isFolder }.pages)
        assertNull("left is left", model.opened.value)
    }

    @Test
    fun pagesThatCannotBeKeptStayAndLeavingAsks() {
        screen()
        library.docs.value
        // As if the phone were full: there is no room for the folder of My files.
        library.dir.deleteRecursively()
        library.dir.writeText("")
        rule.runOnIdle { model.add(listOf(demo("english"), demo("german"))) }
        idle()
        assertEquals("The pages couldn't be put into My files. The phone may be full.", model.message.value)
        assertEquals(2, model.opened.value!!.pages)
        rule.shot("receipt-unsaved")
        rule.onNodeWithContentDescription("Back").performClick()
        tap("Stay")
        assertNotNull(model.opened.value)

        library.dir.delete()
        library.dir.mkdirs()
        tap("Save")
        idle()
        assertEquals(2, library.docs.value.single { !it.isFolder }.pages)
        rule.onNodeWithText("Not in My files yet").assertDoesNotExist()
        rule.onNodeWithContentDescription("Back").performClick()
        rule.waitForIdle()
        assertNull(model.opened.value)
    }

    @Test
    fun aPdfWithAPasswordIsNotListedAndItsCopiesGoWithTheApp() {
        ai.answers += Answers.ENGLISH
        val locked = keep(File(app.filesDir, "Bill.pdf").also { PdfTools.protect(pdf("plain", 1), it, "abcd") })
        rule.runOnIdle { model.open(listOf(library.uriOf(locked))) }
        idle()
        rule.runOnIdle { model.unlock("abcd") }
        idle()
        rule.runOnIdle { model.read() }
        idle()
        assertEquals(1, ReceiptData.known(library, locked).size)
        assertTrue("its data is as private", library.isPrivate(listOf(Uri.fromFile(runBlocking { model.pdfToShare() }))))
        rule.runOnIdle { model.close() }
        runBlocking { model.findSaved() }
        assertEquals(0, model.saved.value.size)

        // Left by a PrintJet that Android closed.
        val old = File(app.cacheDir, "receipt/1/2/plain.pdf").apply { parentFile!!.mkdirs(); writeText("open") }
        ReceiptModel.clearOld(app)
        assertFalse(old.exists())
    }

    /** Draws as before, after [first]. */
    private fun drawing(first: () -> Unit) {
        val opener = PdfPictures.opener
        PdfPictures.opener = { f -> opener(f).let { pages -> object : PdfPages by pages { override fun draw(page: Int, scale: Float) = run { first(); pages.draw(page, scale) } } } }
    }

    @Test
    fun nothingIsSentAfterCancel() {
        ai.answers += Answers.ENGLISH
        rule.runOnIdle { model.open(listOf(library.uriOf(keep(pdf("Trip", 1))))) }
        idle()
        drawing {
            val stopped = CountDownLatch(1)
            Handler(Looper.getMainLooper()).post { model.stop(); stopped.countDown() }
            stopped.await(5, TimeUnit.SECONDS)
        }
        rule.runOnIdle { model.read() }
        idle()
        Thread.sleep(300)
        rule.waitForIdle()
        assertEquals(0, ai.asked.size)
    }

    @Test
    fun aPageThatCannotBeDrawnSaysSo() {
        drawing { error("damaged") }
        screen()
        open(keep(pdf("Trip", 1)))
        rule.until { rule.onAllNodesWithText("This page can't be shown.").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun theDataOfALockedDocumentGetsItsPin() {
        ai.answers += Answers.ENGLISH
        val pin = ItemLock("x", false)
        val secret = keep(demo("english")) { it.copy(lock = pin) }
        screen()
        open(secret)
        rule.runOnIdle { model.read() }
        idle()
        menu("Save as PDF in My files")
        rule.until { shown.isNotEmpty() }
        assertEquals(pin, library.tree[shown.single()]!!.lock)
    }

    @Test
    fun makingAFileShowsAndNothingElseStarts() {
        ai.answers += Answers.ENGLISH
        screen()
        open(keep(demo("english")))
        rule.runOnIdle { model.read() }
        idle()
        val writer = HtmlPdf.writer
        var during: String? = null
        HtmlPdf.writer = { c, page, out -> during = model.busy.value; writer(c, page, out) }
        tap("Share as PDF")
        rule.until { opened.isNotEmpty() }
        assertEquals("Making the PDF", during)
        rule.until { model.busy.value == null }
    }

    @Test
    fun aFileKeptWhileTheUserCancelsIsNotKeptTwice() {
        ai.answers += Answers.ENGLISH
        rule.runOnIdle { model.open(listOf(Uri.fromFile(pdf("Invoice", 1)))) }
        idle()
        val main = Handler(Looper.getMainLooper())
        val watching = CoroutineScope(Dispatchers.Unconfined).launch { library.docs.first { docs -> docs.any { !it.isFolder } }; main.post { model.stop() } }
        rule.runOnIdle { model.read() }
        rule.until { watching.isCompleted && model.busy.value == null }
        rule.until { model.opened.value!!.doc != null }
        rule.runOnIdle { model.read() }
        idle()
        assertEquals(listOf("Invoice"), library.docs.value.filter { !it.isFolder }.map { it.name })
        assertEquals(1, model.opened.value!!.receipts.size)
    }

    @Test
    fun itOpensAtTheReceiptThatWasInView() {
        ai.answers += listOf(Answers.ENGLISH, Answers.GERMAN)
        screen()
        val doc = keep(pdf("Trip", 2))
        open(doc)
        rule.runOnIdle { model.read() }
        idle()
        rule.runOnIdle { model.close(); PageInView.leave(library.uriOf(doc), 1) }
        open(doc)
        rule.onNodeWithText("2 / 2").assertExists()
    }

    @Test
    fun aNewScanIsLookedAtLikeAnyOther() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        val manager = app.getSystemService(ConnectivityManager::class.java)
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, ShadowNetworkCapabilities.newInstance().also { shadowOf(it).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) })
        SmartNames.setOn(app, true)
        rule.runOnIdle { model.add(listOf(demo("english"))) }
        idle()
        val doc = library.docs.value.single { !it.isFolder }
        assertEquals(1, WorkManager.getInstance(app).getWorkInfosForUniqueWork("printjet-insights-${doc.id}").get().size)
    }
}
