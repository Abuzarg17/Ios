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
    fun identityPapersAreKnownByTheirTitles() {
        val titles = listOf(
            "PASSPORT\nUnited Kingdom", "PASSEPORT", "REISEPASS", "PASAPORTE", "PASSAPORTO", "PASSAPORTE", "PASPOORT",
            "DRIVER LICENSE\nCALIFORNIA\nDL I1234568", "DRIVERLICENSE", "Driver's License", "Driver\u2019s license", "DRIVERS LICENCE", "DRIVING LICENCE",
            "NATIONAL ID CARD", "NATIONAL IDENTITY\nCARD", "IDENTITY CARD", "IDENTIFICATION CARD", "Resident ID Card", "United Arab Emirates\nEmirates ID", "Government of India Aadhaar",
            "Bundesrepublik Deutschland\nPERSONALAUSWEIS", "IDENTIT\u00C4TSKARTE", "IDENTITAETSKARTE", "IDENTITEITSKAART", "Carte nationale d\u2019identit\u00E9", "CARTE D'IDENTIT\u00C9",
            "CARTA D'IDENTIT\u00C0", "CARTA DI IDENTIT\u00C0", "DOCUMENTO NACIONAL DE IDENTIDAD", "Carn\u00E9 de identidad", "CARTEIRA DE IDENTIDADE", "CART\u00C3O DE CIDAD\u00C3O",
            "F\u00FChrerschein", "F\u00DCHRERSCHEIN", "Fu\u0308hrerschein", "FUEHRERSCHEIN", "PERMIS DE CONDUIRE", "PATENTE DI GUIDA", "PERMISO DE CONDUCCI\u00D3N", "LICENCIA DE CONDUCIR", "RIJBEWIJS",
            "CARTA DE CONDU\u00C7\u00C3O", "CARTEIRA NACIONAL DE HABILITA\u00C7\u00C3O",
            "RESIDENCE PERMIT", "RESIDENT PERMIT", "PERMANENT RESIDENT", "AUFENTHALTSTITEL", "TITRE DE S\u00C9JOUR", "PERMESSO DI SOGGIORNO", "PERMISO DE RESIDENCIA", "VERBLIJFSTITEL",
            "\u4E2D\u534E\u4EBA\u6C11\u5171\u548C\u56FD\u62A4\u7167", "\u5C45\u6C11\u8EAB\u4EFD\u8BC1", "\u516C\u6C11\u8EAB\u4EFD\u53F7\u7801 110101", "\u65E5\u672C\u56FD\u65C5\u5238", "\u904B\u8EE2\u514D\u8A31\u8A3C",
            "\u5728\u7559\u30AB\u30FC\u30C9", "\uB300\uD55C\uBBFC\uAD6D \uC5EC\uAD8C", "\uC8FC\uBBFC\uB4F1\uB85D\uC99D", "\u092A\u093E\u0938\u092A\u094B\u0930\u094D\u091F",
            "C\u00C9DULA DE CIUDADAN\u00CDA", "C\u00C9DULA DE IDENTIDAD", "TARJETA DE IDENTIDAD", "TARJETA DE RESIDENCIA", "CARTE DE S\u00C9JOUR", "CARTE DE R\u00C9SIDENT", "VERBLIJFSVERGUNNING",
            "\u6E2F\u6FB3\u5C45\u6C11\u6765\u5F80\u5185\u5730\u901A\u884C\u8BC1", "\u53F0\u7063\u901A\u884C\u8B49", "\u500B\u4EBA\u756A\u53F7\u30AB\u30FC\u30C9", "\uC678\uAD6D\uC778\uB4F1\uB85D\uC99D",
            "\u092A\u0939\u091A\u093E\u0928 \u092A\u0924\u094D\u0930", "\u0921\u094D\u0930\u093E\u0907\u0935\u093F\u0902\u0917 \u0932\u093E\u0907\u0938\u0947\u0902\u0938"
        )
        for (title in titles) assertTrue(title, ScanInsights.isIdentity("$title\nName Anna Example"))
    }

    @Test
    fun identityPapersAreKnownByTheirLinesForMachines() {
        val lines = listOf(
            "P<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<", "L898902C36UTO7408122F1204159ZE184226B<<<<<10",
            "I<UTOD231458907<<<<<<<<<<<<<<<", "7408122F1204159UTO<<<<<<<<<<<6", "ERIKSSON<<ANNA<MARIA<<<<<<<<<<", "V<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<",
            "I D < U T O D 2 3 1 4 5 8 9 0 7 < < < < < < < < < < < < < < <", "IDD<<T220001293<<<<<<<<<<<<<<<",
            // Read in pieces, or not quite right.
            "P<UTOERIKSSON<<ANNA<MARIA", "I<UTOD23145890", "ID<UTOD23145890", "p<UT0ERlKSSON<<ANNA<MARlA<<<<<<<<<", "P<UTOERIKSSON\u00ABANNA<MARIA\u00AB\u00AB\u00AB\u00AB\u00AB\u00AB\u00AB\u00AB"
        )
        for (line in lines) assertTrue(line, ScanInsights.isIdentity("Utopia\n$line\nx"))
    }

    @Test
    fun ordinaryPapersAreStillAllowed() {
        val terms = "Terms of the insurance for the trip in June. ".repeat(6)
        val others = listOf(
            "Invoice 12\nPayable by 10 January", "Compass portfolio", "a << b", "See page 3 <<<<", "p < 0.05 and n < 20, P<0.01", "<ul><li>One</li><li>Two</li><li>Three</li></ul>",
            terms + "Take your passport with you.", terms + "Bring your driving licence or identity card.",
            "Taxi driver wanted", "Licence agreement for software", "Carta dei vini", "Resident parking, zone B", "Loyalty card", "Patent application",
            "\u8BF7\u5728\u51FA\u53D1\u524D\u68C0\u67E5\u60A8\u7684\u673A\u7968\u3001\u9152\u5E97\u548C\u62A4\u7167\u662F\u5426\u6709\u6548\u3002"
        )
        for (text in others) assertFalse(text, ScanInsights.isIdentity(text))
    }

    /** What is sent ends before them. */
    @Test
    fun theLinesForMachinesCountBeyondTheThousandLettersToo() = runBlocking {
        SmartNames.setOn(app, true)
        look(scan("Utopia\nAnna Eriksson\n" + "Notes on this page. ".repeat(60) + "\nP<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<"))
        assertEquals(0, ai.asked.size)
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
