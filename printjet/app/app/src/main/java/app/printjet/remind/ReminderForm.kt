package app.printjet.remind

import app.printjet.files.Reminder
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** The second time a reminder comes, counted from the first. It comes once more, not again and again. */
enum class Again(val label: String) {
    NEVER("Never"),
    DAY("A day later"),
    WEEK("A week later"),
    MONTH("A month later"),
    OTHER("At another time");

    /** Null for [NEVER], and for [OTHER], which has a time of its own. */
    fun after(at: LocalDateTime): LocalDateTime? = when (this) {
        DAY -> at.plusDays(1)
        WEEK -> at.plusWeeks(1)
        MONTH -> at.plusMonths(1)
        NEVER, OTHER -> null
    }
}

/** What the reminder screen shows, in the time of the phone: see ui/ReminderScreen.kt. */
data class ReminderForm(
    val at: LocalDateTime? = null,
    val text: String = "",
    val again: Again = Again.NEVER,
    /** The moment chosen for [Again.OTHER]. */
    val other: LocalDateTime? = null
) {
    val second: LocalDateTime? get() = if (again == Again.OTHER) other else at?.let(again::after)

    /** The earlier of the two times is the first one, whichever was typed in first. Null without a date. */
    fun reminder(zone: ZoneId = ZoneId.systemDefault()): Reminder? {
        val times = listOfNotNull(at ?: return null, second).map { it.atZone(zone).toInstant().toEpochMilli() }.sorted()
        return Reminder(times[0], text.trim(), times.getOrNull(1))
    }

    /** Why this can't be saved, for the user; null if it can. */
    fun problem(now: LocalDateTime): String? = when {
        at != null && at <= now -> "The time has already passed. Choose a later one."
        second.let { it != null && it <= now } -> "The second time has already passed. Choose a later one."
        at != null && second == at -> "Both times are the same. Choose another second time."
        else -> null
    }

    companion object {
        const val MOST_TEXT = 60

        fun of(reminder: Reminder?, zone: ZoneId = ZoneId.systemDefault()): ReminderForm {
            if (reminder == null) return ReminderForm()
            fun local(time: Long) = Instant.ofEpochMilli(time).atZone(zone).toLocalDateTime()
            val at = local(reminder.at)
            val second = reminder.again?.let(::local) ?: return ReminderForm(at, reminder.text)
            val again = Again.entries.firstOrNull { it.after(at) == second } ?: Again.OTHER
            return ReminderForm(at, reminder.text, again, second.takeIf { again == Again.OTHER })
        }

        /** The time for a day without one: 9:00, or the next full hour if the day is today. */
        fun usualTime(day: LocalDate, now: LocalDateTime): LocalDateTime =
            if (day == now.toLocalDate()) now.truncatedTo(ChronoUnit.HOURS).plusHours(1) else day.atTime(LocalTime.of(9, 0))

        /** [new] typed over [old]: what goes beyond the 60 letters isn't taken. */
        fun typed(old: String, new: String): String {
            val line = new.replace('\n', ' ')
            return if (line.length <= MOST_TEXT) line else if (old.length < MOST_TEXT) line.take(MOST_TEXT) else old
        }
    }
}

/** What is still to come of a reminder at [now]; null if both times have passed. */
fun Reminder.left(now: Long = System.currentTimeMillis()): Reminder? {
    val times = listOfNotNull(at, again).filter { it > now }.sorted()
    return if (times.isEmpty()) null else Reminder(times[0], text, times.getOrNull(1))
}
