package app.printjet.remind

import app.printjet.files.Reminder
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** When a reminder comes, and when it comes a second time. */
class ReminderFormTest {

    private val zone = ZoneId.of("America/New_York")
    private val now = LocalDateTime.parse("2026-12-22T14:20:30")
    private fun millis(s: String) = LocalDateTime.parse(s).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun aDayWithoutATimeMeansNineOrTheNextFullHourToday() {
        assertEquals(LocalDateTime.parse("2026-12-23T09:00"), ReminderForm.usualTime(LocalDate.parse("2026-12-23"), now))
        assertEquals(LocalDateTime.parse("2026-12-22T15:00"), ReminderForm.usualTime(LocalDate.parse("2026-12-22"), now))
        assertEquals(LocalDateTime.parse("2026-12-23T00:00"), ReminderForm.usualTime(LocalDate.parse("2026-12-22"), LocalDateTime.parse("2026-12-22T23:10")))
    }

    @Test
    fun repeatingAddsOneSecondTime() {
        val form = ReminderForm(LocalDateTime.parse("2027-01-31T09:00"), " Pay it ")
        assertEquals(Reminder(millis("2027-01-31T09:00"), "Pay it"), form.reminder(zone))
        fun second(again: Again) = form.copy(again = again).reminder(zone)?.again
        assertEquals(millis("2027-02-01T09:00"), second(Again.DAY))
        assertEquals(millis("2027-02-07T09:00"), second(Again.WEEK))
        assertEquals("February is shorter", millis("2027-02-28T09:00"), second(Again.MONTH))
        // The clock is put forward on 14 March: still nine in the morning.
        assertEquals(millis("2027-03-14T09:00"), ReminderForm(LocalDateTime.parse("2027-03-13T09:00"), again = Again.DAY).reminder(zone)?.again)
        assertNull("no date, no reminder", ReminderForm(again = Again.DAY).reminder(zone))
    }

    @Test
    fun theEarlierTimeIsTheFirst() {
        val form = ReminderForm(LocalDateTime.parse("2027-02-10T09:00"), again = Again.OTHER, other = LocalDateTime.parse("2027-02-01T18:30"))
        assertEquals(Reminder(millis("2027-02-01T18:30"), "", millis("2027-02-10T09:00")), form.reminder(zone))
    }

    @Test
    fun aSavedReminderIsShownAsItWasChosen() {
        for (again in Again.entries - Again.OTHER) {
            val form = ReminderForm(LocalDateTime.parse("2027-01-31T09:00"), "Pay", again)
            assertEquals(form, ReminderForm.of(form.reminder(zone), zone))
        }
        val other = ReminderForm(LocalDateTime.parse("2027-01-31T09:00"), "Pay", Again.OTHER, LocalDateTime.parse("2027-03-05T07:45"))
        assertEquals(other, ReminderForm.of(other.reminder(zone), zone))
        assertEquals(ReminderForm(), ReminderForm.of(null, zone))
    }

    @Test
    fun timesThatHavePassedOrAreTheSameAreRefused() {
        val later = LocalDateTime.parse("2026-12-24T09:00")
        assertNull(ReminderForm(later).problem(now))
        assertNotNull(ReminderForm(LocalDateTime.parse("2026-12-22T14:00")).problem(now))
        assertNotNull(ReminderForm(later, again = Again.OTHER, other = LocalDateTime.parse("2026-12-22T14:20")).problem(now))
        assertNotNull(ReminderForm(later, again = Again.OTHER, other = later).problem(now))
    }

    @Test
    fun theDescriptionStopsAtSixtyLetters() {
        val sixty = "a".repeat(60)
        assertEquals(sixty, ReminderForm.typed("a".repeat(59), sixty))
        assertEquals("in the middle too", sixty, ReminderForm.typed(sixty, "b$sixty"))
        assertEquals("pasted", sixty, ReminderForm.typed("", "a".repeat(100)))
        assertEquals("one line", ReminderForm.typed("one", "one\nline"))
    }

    @Test
    fun whatIsLeftOfAReminder() {
        val both = Reminder(1000, "x", 2000)
        assertEquals(both, both.left(999))
        assertEquals(Reminder(2000, "x"), both.left(1000))
        assertNull(both.left(2000))
        assertEquals("the second was the earlier one", Reminder(20, "x"), Reminder(20, "x", 10).left(15))
    }
}
