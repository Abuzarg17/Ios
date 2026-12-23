package app.printjet.ai

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker.Result
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import app.printjet.files.Doc
import app.printjet.files.ItemLock
import app.printjet.files.Library
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Names and dates of new scans by AI: what is sent, and what becomes of the answers. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScanInsightsTest {

    @get:Rule
    val ai = FakeClaude.Rule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val library = Library.of(app)

    /** The notes about names live as long as the process. */
    @After
    fun noNotesLeft() = SmartNames.setOn(app, false)

    private suspend fun scan(text: String): Doc = library.add(File(app.filesDir, "Dec 22, Doc 1.txt").apply { writeText(text) })

    private suspend fun look(doc: Doc, attempt: Int = 0, name: String = doc.name): Result = TestListenableWorkerBuilder<ScanInsights>(app)
        .setInputData(workDataOf("doc" to doc.id, "name" to name)).setRunAttemptCount(attempt).build().doWork()

    private fun now(doc: Doc) = library.tree[doc.id]!!

    @Test
    fun bothAreOffAtFirstAndNothingIsSent() = runBlocking {
        assertFalse(SmartNames.isOn(app))
        assertFalse(DocDates.isOn(app))
        look(scan("Phone bill"))
        assertEquals(0, ai.asked.size)
    }

    @Test
    fun aScanIsNamedAfterItsTextOfWhichAThousandLettersAreSent() = runBlocking {
        SmartNames.setOn(app, true)
        ai.answers += """{"name":"Phone bill: Nordtel"}"""
        val doc = scan("Phone bill " + "x".repeat(2000))
        val before = library.fileOf(doc)
        ai.whileAsking = { assertEquals(mapOf(doc.id to doc.name), SmartNames.naming.value) }
        look(doc)
        assertEquals("Phone bill Nordtel", now(doc).name)
        // A tool that took the file under its first name still finds it.
        assertEquals(now(doc), library.docAt(Uri.fromFile(before)))
        assertTrue(library.fileNow(before).isFile)
        assertEquals(emptyMap<String, String>(), SmartNames.naming.value)
        val sent = ai.asked.single()
        assertEquals(0, sent.files.size)
        assertEquals(1000, sent.prompt.substringAfter("<document>\n").substringBefore("\n</document>").length)
        // Another one with the same name gets a number.
        val second = scan("Phone bill")
        ai.whileAsking = {}
        look(second)
        assertEquals("Phone bill Nordtel (1)", now(second).name)
    }

    @Test
    fun theUsersOwnNameWins() = runBlocking {
        SmartNames.setOn(app, true)
        ai.answers += """{"name":"Phone bill"}"""
        val doc = scan("Phone bill")
        ai.whileAsking = { runBlocking { library.update(doc.id) { it.copy(name = "Mine") } } }
        look(doc)
        assertEquals("Mine", now(doc).name)
        // Renamed before it began: not even asked.
        look(now(doc), name = doc.name)
        assertEquals(1, ai.asked.size)
    }

    @Test
    fun withoutAnAnswerTheOrdinaryNameStays() = runBlocking {
        SmartNames.setOn(app, true)
        val doc = scan("Phone bill")
        ai.answers += """{"name":null}"""
        assertEquals(Result.success(), look(doc))
        ai.problem = AiException("No.")
        assertEquals("another problem ends it", Result.success(), look(doc))
        ai.problem = AiException("Busy.", retry = true)
        assertEquals(Result.retry(), look(doc))
        ai.problem = AiException("Busy.", retry = true)
        assertEquals("five tries at most", Result.success(), look(doc, attempt = 4))
        assertEquals(doc.name, now(doc).name)
        assertEquals("no text, nothing sent", 4, ai.asked.size.also { look(scan(" - ")) })
        assertEquals(4, ai.asked.size)
    }

    @Test
    fun identityAndLockedDocumentsAreNeverSent() = runBlocking {
        SmartNames.setOn(app, true)
        DocDates.setOn(app, true)
        look(scan("PASSPORT\nUtopia"))
        look(scan("Utopia\nP<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<"))
        val locked = scan("Warranty")
        library.update(locked.id) { it.copy(lock = ItemLock("1", false)) }
        look(locked)
        assertEquals(0, ai.asked.size)
        assertFalse(ScanInsights.isIdentity("Rental contract between A and B"))
    }

    @Test
    fun datesAreKeptAndEachIsOfferedOnce() = runBlocking {
        DocDates.setOn(app, true)
        val doc = scan("Warranty card")
        ai.answers += """{"dates":[{"kind":"warranty_end","date":"2026-01-01"},{"kind":"warranty_end","date":"2027-03-03"},
            {"kind":"no_such_kind","date":"2027-03-04"},{"kind":"invoice_due","date":"soon"},{"kind":"return_deadline","date":"2027-04-05"}]}"""
        look(doc)
        look(doc)
        assertEquals("looked at once", 1, ai.asked.size)
        val today = LocalDate.parse("2027-03-03")
        assertEquals("today counts, the past doesn't", FoundDate(DateKind.WARRANTY, today), DocDates.take(library, doc, today))
        assertEquals(FoundDate(DateKind.RECEIPT, LocalDate.parse("2027-04-05")), DocDates.take(library, doc, today))
        assertNull(DocDates.take(library, doc, today))
    }

    @Test
    fun aDateBeyondTheCalendarIsNotOffered() = runBlocking {
        DocDates.setOn(app, true)
        val doc = scan("Lease")
        ai.answers += """{"dates":[{"kind":"contract_end","date":"9999-12-31"},{"kind":"contract_end","date":"2100-12-31"}]}"""
        look(doc)
        assertEquals(LocalDate.parse("2100-12-31"), DocDates.take(library, doc)?.date)
        assertNull(DocDates.take(library, doc))
    }

    @Test
    fun aDocumentLockedMeanwhileIsNotSentAgain() = runBlocking {
        SmartNames.setOn(app, true)
        DocDates.setOn(app, true)
        val doc = scan("Warranty")
        ai.answers += """{"name":"Warranty"}"""
        ai.whileAsking = { runBlocking { library.update(doc.id) { it.copy(lock = ItemLock("1", false)) } } }
        look(doc)
        assertEquals(1, ai.asked.size)
        assertFalse(DocDates.isDone(library, now(doc)))
    }

    @Test
    fun theNoteStaysUntilTheLastTry() = runBlocking {
        SmartNames.setOn(app, true)
        val doc = scan("Phone bill")
        ai.problem = AiException("Busy.", retry = true)
        look(doc)
        assertEquals("another try is to come", mapOf(doc.id to doc.name), SmartNames.naming.value)
        ai.answers += """{"name":null}"""
        look(doc, attempt = 1)
        assertEquals(emptyMap<String, String>(), SmartNames.naming.value)
        SmartNames.begin(doc.id, doc.name)
        SmartNames.setOn(app, false)
        assertEquals("switched off", emptyMap<String, String>(), SmartNames.naming.value)
    }

    @Test
    fun withoutAnAnswerFromTheServerItIsTriedAgain() = runBlocking {
        SmartNames.setOn(app, true)
        // The real one, with nobody at that address.
        Claude.create = { Claude(key = "test", base = "http://127.0.0.1:9", pause = {}) }
        assertEquals(Result.retry(), look(scan("Phone bill")))
    }

    @Test
    fun ifOnlyTheDatesFailTheNameIsNotAskedForAgain() = runBlocking {
        SmartNames.setOn(app, true)
        DocDates.setOn(app, true)
        val doc = scan("Phone bill")
        ai.answers += listOf("""{"name":"Bill"}""", """{"dates":[]}""")
        ai.whileAsking = { if (ai.asked.size == 2) ai.problem = AiException("Busy.", retry = true) }
        assertEquals(Result.retry(), look(doc))
        ai.whileAsking = {}
        assertEquals(Result.success(), look(doc, attempt = 1))
        assertEquals("Bill", now(doc).name)
        assertEquals(3, ai.asked.size)
        assertTrue(DocDates.isDone(library, now(doc)))
    }

    @Test
    fun inOtherBuildsTheSwitchesDoNothing() {
        SmartNames.setOn(app, true)
        DocDates.setOn(app, true)
        Claude.available = false
        assertFalse(SmartNames.isOn(app))
        assertFalse(DocDates.isOn(app))
    }
}
