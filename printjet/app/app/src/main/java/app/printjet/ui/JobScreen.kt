package app.printjet.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PriorityHigh
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.foundation.BorderStroke
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.printjet.JobNotifications
import app.printjet.JobStage
import app.printjet.PrintJobs
import app.printjet.PrintResult

/**
 * Full-screen job status: a checklist of steps, then the result and what to do next. While the
 * job runs (preparing, sending, printing, waiting for the stack to be turned over) Cancel print
 * is at the bottom; it asks first, and the job ends as "Print cancelled", saying what happened.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JobScreen(
    stage: JobStage,
    printerName: String,
    onDone: () -> Unit,
    onAgain: () -> Unit,
    onChangePrinter: () -> Unit,
    onHide: () -> Unit = {},
    /** False once the document has gone (PrintJet was reopened from the notification). */
    canRetry: Boolean = true,
    /** Cancel print, once confirmed. Null: the job on screen ([PrintJobs.state]) is cancelled. */
    onCancel: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val job = PrintJobs.state.collectAsState().value
    val done = stage as? JobStage.Done
    val ok = done?.result is PrintResult.Success
    val cancelled = done?.result as? PrintResult.Cancelled
    // The printer said it had finished, not only that it took the job.
    val printed = (done?.result as? PrintResult.Success)?.printed == true
    val printing = stage as? JobStage.Printing
    // The printer reported on the job after it was sent: the checklist has a fourth step.
    val watched = printing != null || (done != null && done.reached >= 3)
    val step = when (stage) {
        JobStage.Connecting -> 0
        is JobStage.Preparing -> 1
        is JobStage.Sending -> 2
        is JobStage.Printing -> 3
        is JobStage.TurnOver -> 3
        is JobStage.Done -> if (stage.result is PrintResult.Success) (if (watched) 4 else 3) else stage.reached
    }
    val s = LocalStatusColors.current
    // Two-sided by hand: waiting for the stack, or sending side 2.
    val turnOver = stage as? JobStage.TurnOver
    val side2 = job?.side == 2
    val cancelling = job?.cancelling == true
    val pending = pendingBacks()
    val backs = rememberBacksActions()
    // Cancel print asks first. The question is for the job it was asked about only.
    var askedFor by rememberSaveable { mutableStateOf<Long?>(null) }
    var asking by rememberSaveable { mutableStateOf(false) }
    val askNow = asking && done == null && !cancelling && job?.id == askedFor
    LaunchedEffect(askNow) { if (!askNow) asking = false }
    val ask = {
        askedFor = job?.id
        asking = true
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            // Nothing underneath reacts while the job runs.
            .clickable(remember { MutableInteractionSource() }, indication = null) {}
    ) {
        TopAppBar(
            title = {
                Text(
                    when {
                        cancelled != null -> "Print cancelled"
                        cancelling -> "Cancelling"
                        turnOver != null -> "Side 1 printed"
                        done == null -> if (side2) "Printing side 2" else "Printing"
                        printed -> "Printed"
                        ok -> "Sent to printer"
                        else -> "Print failed"
                    }
                )
            },
            navigationIcon = {
                if (done != null) IconButton(onClick = onDone) { Icon(Icons.Filled.Close, contentDescription = "Close") }
            },
            actions = {
                // The job runs in the background: the screen can go, the printing carries on.
                if (done == null) TextButton(onClick = onHide) { Text("Hide") }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
        )
        if (turnOver != null) {
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .wrapContentWidth()
                    .widthIn(max = MAX_CONTENT_WIDTH)
                    .padding(horizontal = 24.dp)
            ) { TurnOverContent(pending, turnOver.sheets) }
        } else if (cancelled != null) {
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .wrapContentWidth()
                    .widthIn(max = MAX_CONTENT_WIDTH)
                    .padding(horizontal = 24.dp)
            ) { CancelledContent(cancelled.message) }
        } else Column(
            // Scrolls on a short window (the Fold's cover screen, large text); centred and no
            // wider than a phone's on a wide one.
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .wrapContentWidth()
                .widthIn(max = MAX_CONTENT_WIDTH)
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(32.dp))
            when {
                ok -> IconBadge(Icons.Filled.Check, size = 80.dp, container = s.okContainer, content = s.ok, circle = true)
                done != null -> IconBadge(
                    Icons.Filled.PriorityHigh, size = 80.dp,
                    container = MaterialTheme.colorScheme.errorContainer, content = MaterialTheme.colorScheme.error, circle = true
                )
                else -> IconBadge(Icons.Outlined.Print, size = 80.dp, circle = true)
            }
            Spacer(Modifier.height(20.dp))
            Text(
                when {
                    printed -> "Your document is printed"
                    ok -> "Your document is on its way"
                    done != null -> if (done.reached >= 3) "The printer stopped the job" else "The printer didn't take the job"
                    cancelling -> "Cancelling\u2026"
                    printing != null -> if (side2) "Printing side 2 on $printerName" else "Printing on $printerName"
                    side2 -> "Sending side 2 to $printerName"
                    else -> "Sending to $printerName"
                },
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(6.dp))
            Text(
                when {
                    done != null -> done.result.message
                    cancelling -> "Stopping the job, and asking the printer to drop what it already has."
                    else -> "You can leave PrintJet now. The notification shows how it's going."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            if (done == null && !JobNotifications.enabled(context)) {
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Notifications are off, so you won't see progress outside PrintJet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { openNotificationSettings(context) }) { Text("Turn on") }
                }
            }
            Spacer(Modifier.height(28.dp))

            Panel {
                StepRow("Connect to printer", printerName, state = stepState(0, step, done != null && !ok))
                HorizontalDivider(Modifier.padding(start = 56.dp), color = MaterialTheme.colorScheme.outlineVariant)
                StepRow(
                    "Prepare pages",
                    (stage as? JobStage.Preparing)?.let { "Page ${it.page} of ${it.of}" },
                    state = stepState(1, step, done != null && !ok)
                )
                HorizontalDivider(Modifier.padding(start = 56.dp), color = MaterialTheme.colorScheme.outlineVariant)
                val sending = stage as? JobStage.Sending
                StepRow(
                    "Send to printer",
                    sending?.let { if (it.parts > 1) "Part ${it.part} of ${it.parts} · ${it.percent}%" else "${it.percent}%" },
                    state = stepState(2, step, done != null && !ok)
                ) {
                    if (sending != null) {
                        LinearProgressIndicator(
                            progress = { sending.percent / 100f },
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                        )
                    }
                }
                if (watched) {
                    HorizontalDivider(Modifier.padding(start = 56.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    StepRow("Print", printing?.let(::printingDetail), state = stepState(3, step, done != null && !ok))
                }
            }
        }

        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.navigationBars)
            ) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(Modifier.align(Alignment.CenterHorizontally).widthIn(max = MAX_CONTENT_WIDTH + 32.dp).fillMaxWidth()) {
                if (done == null) {
                    if (turnOver != null) {
                        // Side 1 is out: send the backs, keep side 1 only, or cancel the whole job.
                        Row(
                            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            OutlinedButton(onClick = { backs.skip() }, enabled = pending != null && !cancelling, modifier = Modifier.weight(1f).height(48.dp)) {
                                Text("Skip side 2")
                            }
                            Button(onClick = { backs.print() }, enabled = pending != null && !cancelling, modifier = Modifier.weight(1f).height(48.dp)) {
                                Text("Print side 2")
                            }
                        }
                    }
                    CancelPrintButton(cancelling, onClick = ask, modifier = Modifier.padding(16.dp))
                } else Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (cancelled != null) {
                        if (canRetry) OutlinedButton(onClick = onAgain, modifier = Modifier.weight(1f).height(48.dp)) { Text("Print again") }
                        Button(onClick = onDone, modifier = Modifier.weight(1f).height(48.dp)) { Text("Done") }
                    } else if (side2 && !ok && pending != null) {
                        // Side 2 failed and is kept: send it again, or stop at side 1.
                        OutlinedButton(onClick = { backs.skip() }, modifier = Modifier.weight(1f).height(48.dp)) {
                            Text("Skip side 2")
                        }
                        Button(onClick = { backs.print() }, modifier = Modifier.weight(1f).height(48.dp)) {
                            Text("Try side 2 again")
                        }
                    } else if (!canRetry || side2) {
                        Button(onClick = onDone, modifier = Modifier.weight(1f).height(48.dp)) { Text("Done") }
                    } else if (ok) {
                        OutlinedButton(onClick = onAgain, modifier = Modifier.weight(1f).height(48.dp)) { Text("Print again") }
                        Button(onClick = onDone, modifier = Modifier.weight(1f).height(48.dp)) { Text("Done") }
                    } else {
                        OutlinedButton(onClick = onChangePrinter, modifier = Modifier.weight(1f).height(48.dp)) { Text("Change printer") }
                        Button(onClick = onAgain, modifier = Modifier.weight(1f).height(48.dp)) { Text("Try again") }
                    }
                }
                }
            }
        }
    }

    if (askNow) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text("Cancel this print?") },
            text = { Text(cancelNote(stage, side2)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        asking = false
                        if (onCancel != null) onCancel()
                        else askedFor?.let { PrintJobs.cancel(context.applicationContext, it) }
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) { Text("Cancel print") }
            },
            dismissButton = { TextButton(onClick = { asking = false }) { Text("Keep printing") } }
        )
    }
}

/** What Cancel print will do now, for the question before it. */
internal fun cancelNote(stage: JobStage, side2: Boolean): String = when (stage) {
    JobStage.Connecting, is JobStage.Preparing ->
        if (side2) "Nothing of side 2 has gone to the printer yet. Side 1 stays as it is." else "Nothing has gone to the printer yet."
    is JobStage.Sending -> "PrintJet stops sending and asks the printer to cancel. Pages already sent may still come out."
    is JobStage.Printing -> "The printer is asked to cancel the job. A page already printing may still come out."
    is JobStage.TurnOver -> "Side 2 won't print, and the printer is asked to stop side 1 if it's still printing."
    is JobStage.Done -> "The job has ended."
}

/** The printing step's detail: sheets out, or why the printer has stopped. */
private fun printingDetail(p: JobStage.Printing): String = when {
    p.stopped -> "The printer has stopped. Check it for paper or a message."
    p.sheetsDone != null && p.sheets != null -> "${p.sheetsDone} of ${p.sheets} ${if (p.sheets == 1) "sheet" else "sheets"}"
    else -> "At the printer"
}

/** Red, full width, always in the same place while the job runs; "Cancelling…" once pressed. */
@Composable
private fun CancelPrintButton(cancelling: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val red = MaterialTheme.colorScheme.error
    OutlinedButton(
        onClick = onClick,
        enabled = !cancelling,
        border = BorderStroke(1.dp, if (cancelling) MaterialTheme.colorScheme.outlineVariant else red),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = red),
        modifier = modifier.fillMaxWidth().height(48.dp)
    ) {
        if (cancelling) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(10.dp))
            Text("Cancelling\u2026")
        } else {
            Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Cancel print")
        }
    }
}

/** After Cancel print: calm, and what happened at the printer. */
@Composable
private fun CancelledContent(message: String) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(32.dp))
        IconBadge(
            Icons.Filled.Close, size = 80.dp,
            container = MaterialTheme.colorScheme.surfaceContainerHighest, content = MaterialTheme.colorScheme.onSurfaceVariant, circle = true
        )
        Spacer(Modifier.height(20.dp))
        Text("Print cancelled", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

/** Android's notification settings for PrintJet. */
fun openNotificationSettings(context: Context) {
    val intent = if (Build.VERSION.SDK_INT >= 26) {
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    } else {
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    }
    runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

private enum class StepState { WAITING, ACTIVE, DONE, FAILED }

/** Steps before [current] are done; [current] is active, or failed if the job failed there. */
private fun stepState(index: Int, current: Int, failed: Boolean): StepState = when {
    failed && index == current -> StepState.FAILED
    index < current -> StepState.DONE
    index == current -> StepState.ACTIVE
    else -> StepState.WAITING
}

@Composable
private fun StepRow(title: String, detail: String?, state: StepState, extra: @Composable () -> Unit = {}) {
    val s = LocalStatusColors.current
    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.Top) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            when (state) {
                StepState.DONE -> Box(
                    Modifier.size(22.dp).background(s.ok, CircleShape),
                    contentAlignment = Alignment.Center
                ) { Icon(Icons.Filled.Check, contentDescription = "Done", tint = MaterialTheme.colorScheme.surface, modifier = Modifier.size(16.dp)) }
                StepState.ACTIVE -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                StepState.FAILED -> Icon(Icons.Filled.ErrorOutline, contentDescription = "Failed", tint = MaterialTheme.colorScheme.error)
                StepState.WAITING -> Box(
                    Modifier
                        .size(20.dp)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape)
                )
            }
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (state == StepState.WAITING) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface
            )
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            extra()
        }
    }
}
