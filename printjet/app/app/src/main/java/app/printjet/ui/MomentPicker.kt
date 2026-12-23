package app.printjet.ui

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDefaults
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import app.printjet.remind.ReminderForm
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.TimeUnit

/** The picker counts in days of UTC; the day the user sees is the one meant, wherever they are. */
private fun day(utc: Long): LocalDate = LocalDate.ofEpochDay(TimeUnit.MILLISECONDS.toDays(utc))
private fun utc(day: LocalDate): Long = TimeUnit.DAYS.toMillis(day.toEpochDay())

/**
 * Asks for a day from today on, then for a time if the user wants to set one: without, it is 9:00,
 * or the next full hour today. Starts at [chosen], or tomorrow.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MomentPicker(chosen: LocalDateTime?, onDismiss: () -> Unit, onPick: (LocalDateTime) -> Unit) {
    val opened = remember { LocalDateTime.now() }
    var timeFor by rememberSaveable { mutableStateOf<LocalDate?>(null) }

    /** The time already chosen for this day stays. */
    fun start(day: LocalDate) = chosen?.takeIf { it.toLocalDate() == day && it > opened } ?: ReminderForm.usualTime(day, LocalDateTime.now())

    when (val picked = timeFor) {
        null -> {
            val dates = rememberDatePickerState(
                initialSelectedDateMillis = utc(chosen?.toLocalDate()?.coerceAtLeast(opened.toLocalDate()) ?: opened.toLocalDate().plusDays(1)),
                yearRange = opened.year..DatePickerDefaults.YearRange.last,
                selectableDates = remember {
                    object : SelectableDates {
                        override fun isSelectableDate(utcTimeMillis: Long) = day(utcTimeMillis) >= opened.toLocalDate()
                        override fun isSelectableYear(year: Int) = year >= opened.year
                    }
                }
            )
            val day = dates.selectedDateMillis?.let(::day)
            DatePickerDialog(
                onDismissRequest = onDismiss,
                confirmButton = { TextButton(onClick = { timeFor = day }, enabled = day != null) { Text("Set time") } },
                dismissButton = { TextButton(onClick = { day?.let { onPick(start(it)) } }, enabled = day != null) { Text("Save") } }
            ) {
                DatePicker(dates, Modifier.verticalScroll(rememberScrollState()))
            }
        }
        else -> {
            val from = remember(picked) { start(picked) }
            val time = rememberTimePickerState(from.hour, from.minute, DateFormat.is24HourFormat(LocalContext.current))
            // "Today" with the next full hour can be midnight: the start of tomorrow.
            val at = if (time.hour == from.hour && time.minute == from.minute) from else picked.atTime(time.hour, time.minute)
            val passed = at <= LocalDateTime.now()
            AlertDialog(
                onDismissRequest = { onPick(from) },
                title = { Text("Time") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        // Material's own colour for AM and PM isn't one of PrintJet's.
                        TimePicker(
                            time,
                            colors = TimePickerDefaults.colors(
                                periodSelectorSelectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                periodSelectorSelectedContentColor = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        )
                        if (passed) Text("This time has already passed. Choose a later one.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                    }
                },
                confirmButton = { TextButton(onClick = { onPick(at) }, enabled = !passed) { Text("OK") } },
                dismissButton = { TextButton(onClick = { onPick(from) }) { Text("Cancel") } }
            )
        }
    }
}
