package app.printjet.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Phone
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.printjet.text.Detail
import app.printjet.text.DetailKind
import app.printjet.text.Details
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * What of use is in the text, by kinds. [onNames] has the AI look for names and businesses; null
 * if there is no AI, or it did that already. [busy] while it looks.
 */
@Composable
fun TextDetails(details: List<Detail>, busy: String?, message: String?, onNames: (() -> Unit)?, onDismiss: () -> Unit) {
    val kinds = details.map { it.kind }.distinct()
    var only by remember { mutableStateOf<DetailKind?>(null) }
    val shown = only?.takeIf { it in kinds }
    PrintJetSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.75f).navigationBarsPadding()) {
            Text("Details", Modifier.padding(horizontal = 16.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            if (kinds.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(shown == null, onClick = { only = null }, label = { Text("All") })
                for (k in kinds) FilterChip(shown == k, onClick = { only = k }, label = { Text(k.many) })
            }
            LazyColumn(Modifier.weight(1f)) {
                for (k in kinds) if (shown == null || shown == k) {
                    if (shown == null) item(key = k.name) {
                        Text(k.many, Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp).semantics { heading() }, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    }
                    items(details.filter { it.kind == k }, key = { "${k.name} ${it.value}" }) { DetailRow(it) }
                }
                if (onNames != null || busy != null || message != null) item(key = "names") {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (onNames != null) OutlinedButton(onClick = onNames, enabled = busy == null) { Text(busy?.let { "$it…" } ?: "Find names and businesses") }
                        for (t in listOfNotNull(if (onNames != null) "The text is sent to Anthropic for this." else null, message)) Text(t, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailRow(d: Detail) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(d.value, Modifier.weight(1f).padding(vertical = 6.dp), style = MaterialTheme.typography.bodyLarge.asWritten)
        when (d.kind) {
            DetailKind.PHONE -> Do(Icons.Outlined.Phone, "Call ${d.value}") { context.go(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", d.value, null))) }
            DetailKind.EMAIL -> Do(Icons.Outlined.MailOutline, "New mail to ${d.value}") { context.go(Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", d.value, null))) }
            DetailKind.LINK -> Do(Icons.Outlined.OpenInNew, "Open ${d.value}") { context.go(Intent(Intent.ACTION_VIEW, Uri.parse(Details.url(d.value)))) }
            DetailKind.ADDRESS -> Do(Icons.Outlined.Place, "Show ${d.value} on a map") { context.go(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(d.value.replace('\n', ' '))))) }
            DetailKind.DATE -> if (d.day != null) Do(Icons.Outlined.Event, "Add ${d.value} to the calendar") { context.go(event(d)) }
            else -> Unit
        }
        Do(Icons.Outlined.ContentCopy, "Copy ${d.value}") { copyText(context, d.value) }
    }
}

@Composable
private fun Do(icon: ImageVector, what: String, act: () -> Unit) = IconButton(onClick = act) { Icon(icon, contentDescription = what) }

/** A new entry in the calendar app; a day without a time lasts the whole day, which calendars count in UTC. */
internal fun event(d: Detail): Intent {
    val time = d.time
    val begin = if (time == null) d.day!!.atStartOfDay(ZoneOffset.UTC) else d.day!!.atTime(time).atZone(ZoneId.systemDefault())
    return Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
        .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin.toInstant().toEpochMilli())
        .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, time == null)
}

private fun Context.go(intent: Intent) = try {
    startActivity(intent)
} catch (e: ActivityNotFoundException) {
    Toast.makeText(this, "No app for this was found.", Toast.LENGTH_SHORT).show()
}
