package app.printjet.files

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.Calendar
import java.util.Date
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone
import app.printjet.scan.ScanFiles
import app.printjet.scan.ScanImaging
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Names of new documents, and what building their format does. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DocNamesTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val locale = Locale.getDefault()
    private val zone = TimeZone.getDefault()
    private val then: Date by lazy { GregorianCalendar(2026, Calendar.MARCH, 5, 16, 33).time }

    @Before
    fun english() {
        Locale.setDefault(Locale.UK)
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"))
    }

    @After
    fun back() {
        Locale.setDefault(locale)
        TimeZone.setDefault(zone)
    }

    private fun date(p: String) = NamePart(NamePart.Type.DATE, p)
    private fun time(p: String) = NamePart(NamePart.Type.TIME, p)
    private fun text(s: String) = NamePart(NamePart.Type.TEXT, s)
    private fun name(vararg parts: NamePart) = DocNames.name(parts.toList(), then, 4)

    @Test
    fun theUsualNameCountsTheDocumentsOfTheDay() = runBlocking {
        val library = Library.of(app)
        assertEquals("Mar 05, Doc 4", DocNames.name(DocNames.usual, then, 4))
        val file = File(app.filesDir, "a.jpg").apply { writeText("a") }
        // What isn't a scan or a PDF doesn't count.
        library.add(File(app.filesDir, "a.docx").apply { writeText("a") })
        val first = DocNames.next(app)
        assertEquals("Doc 1", first.substringAfter(", "))
        library.add(file, first)
        library.addFolder("Not a document")
        library.add(file) { it.copy(created = it.created - 2 * 86_400_000L) }
        assertEquals("Doc 2", DocNames.next(app).substringAfter(", "))
    }

    @Test
    fun aNameThatWentOutIsNotUsedAgainToday() = runBlocking {
        fun number() = DocNames.next(app).substringAfter(", ")
        fun file(extra: String = "", ending: String = "pdf") = File(ScanImaging.sharedDir(app), "${DocNames.next(app)}$extra.$ending").apply { writeText("a") }
        val shared = file()
        val address = ScanFiles.uriFor(app, shared)
        assertEquals("Doc 2", number())
        // Shared once more, or something else: that is no new document.
        ScanFiles.uriFor(app, shared)
        ScanFiles.uriFor(app, File(shared.parentFile, "Dec 22, Doc 25.pdf"))
        assertEquals("Doc 2", number())
        // Pages as pictures are one document.
        ScanFiles.uriFor(app, file(" (1)", "jpg"))
        assertEquals("Doc 3", number())
        // Kept in My files under the number it has: the next one is free again.
        Library.of(app).add(file())
        assertEquals("Doc 4", number())
        assertTrue("the first app can still read it", shared.exists())
        assertNotEquals(address, ScanFiles.uriFor(app, file()))
        // Copies don't pile up.
        repeat(10) { ScanImaging.sharedDir(app) }
        assertEquals(5, File(app.cacheDir, "shared").list()!!.size)
    }

    @Test
    fun theDayIsThePhonesNotThatOfUtc() {
        fun at(day: Int, hour: Int, minute: Int) = GregorianCalendar(2026, Calendar.MARCH, day, hour, minute).timeInMillis
        fun doc(created: Long) = Doc("$created", "a", "pdf", 1, 1, created)
        // 2:00 in India is still the day before in UTC.
        val docs = listOf(doc(at(4, 23, 59)), doc(at(5, 0, 0)), doc(at(5, 1, 30)))
        assertEquals(2, DocNames.madeToday(docs, at(5, 2, 0)))
        assertEquals(3 - 1, DocNames.madeToday(docs, at(5, 23, 0)))
        assertEquals(0, DocNames.madeToday(docs, at(6, 0, 1)))
    }

    @Test
    fun allFormats() {
        assertEquals(listOf("Mar 05", "05 March 2026", "05-03", "03-05", "05-03-26", "03-05-26", "26-03-05"), DocNames.dates.map { name(date(it)) })
        assertEquals(listOf("04.33", "16.33"), DocNames.times.map { name(time(it)) })
    }

    @Test
    fun otherPartsAreJoinedWithADash() {
        assertEquals("Doc 4 - Mar 05", name(text("Doc N"), date("MMM dd")))
        assertEquals("Mar 05 - 16.33 - Doc 4", name(date("MMM dd"), time("H.mm"), text("Doc N")))
        assertEquals("Mar 05, Doc 4 - 16.33 would lose the rule", "Mar 05 - Doc 4 - 16.33", name(date("MMM dd"), text("Doc N"), time("H.mm")))
        assertEquals("a third part isn't dropped", "Mar 05, Doc 4 - Office", name(date("MMM dd"), text("Doc N"), text("Office")))
        assertEquals("Mar 05 - Office", name(date("MMM dd"), text("Office")))
        assertEquals("a capital first", "Office", name(text("office")))
        assertEquals("safe as a file's name", "A b", name(text("a/b")))
    }

    @Test
    fun theFormatIsKeptWithoutEmptyParts() {
        val mine = listOf(text("Office"), date("dd-MM"), text(" "))
        DocNames.setFormat(app, mine)
        assertEquals(mine.take(2), DocNames.format(app))
        DocNames.setFormat(app, emptyList())
        assertEquals("never without a name", DocNames.usual, DocNames.format(app))
    }

    @Test
    fun tappingAFormatAddsSwapsOrRemovesIt() {
        val d = NamePart.Type.DATE
        val t = NamePart.Type.TIME
        val start = DocNames.usual
        val swapped = NameBuilder.tap(start, d, "dd-MM")
        assertEquals("in its place", listOf(date("dd-MM"), start[1]), swapped)
        assertEquals(listOf(start[1]), NameBuilder.tap(swapped, d, "dd-MM"))
        val three = NameBuilder.tap(start, t, "H.mm")
        assertEquals(start + time("H.mm"), three)
        assertEquals("swapped, not added", start + time("hh.mm"), NameBuilder.tap(three, t, "hh.mm"))
        val words = listOf(text("a"), text("b"), text("c"))
        assertEquals("no room", words, NameBuilder.tap(words, d, "dd-MM"))
    }

    @Test
    fun ownWordsStopAtTwentyLetters() {
        val twenty = "a".repeat(20)
        assertEquals(twenty, NameBuilder.typed(twenty, twenty + "b"))
        assertEquals(twenty, NameBuilder.typed("", "a".repeat(30)))
        assertEquals("no signs a file's name can't have", "ab", NameBuilder.typed("a", "a/:b"))
    }

    @Test
    fun theBinIsMentionedAfter30DaysThenEvery90AndThreeTimes() {
        val day = 86_400_000L
        val now = 1_800_000_000_000L
        fun bin(days: Int) = listOf(Doc("a", "a", "pdf", 1, 1, 0, binned = now - days * day), Doc("b", "b", "pdf", 1, 1, 0, binned = now))
        assertEquals(false, BinReminder.isDue(app, bin(29), now))
        assertEquals(false, BinReminder.isDue(app, emptyList(), now))
        assertEquals(true, BinReminder.isDue(app, bin(30), now))
        FilePrefs.setBin(app, false)
        assertEquals("the bin is off", false, BinReminder.isDue(app, bin(30), now))
        FilePrefs.setBin(app, true)
        BinReminder.asked(app, now)
        assertEquals(false, BinReminder.isDue(app, bin(30), now + 89 * day))
        assertEquals(true, BinReminder.isDue(app, bin(30), now + 90 * day))
        BinReminder.asked(app, now + 90 * day)
        BinReminder.asked(app, now + 180 * day)
        assertEquals("three times at most", false, BinReminder.isDue(app, bin(30), now + 1000 * day))
    }
}
