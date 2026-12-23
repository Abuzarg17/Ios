package app.printjet.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Flip
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.printjet.ManualDuplex
import app.printjet.PendingBacks
import app.printjet.PrintJobs
import app.printjet.files.Library
import app.printjet.lock.privateOnes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Two-sided by hand: the waiting side 2, or null. */
@Composable
fun pendingBacks(): PendingBacks? {
    val context = LocalContext.current
    val flow = remember(context) { ManualDuplex.pending(context.applicationContext) }
    return flow.collectAsState().value
}

/**
 * "Print side 2" and "Skip", for the job screen, the Home card and the notification of a private
 * document. Skip writes to disk, so it runs off the main thread.
 */
class BacksActions(private val context: Context, private val scope: kotlinx.coroutines.CoroutineScope, private val unlock: Unlock) {
    /** Its question is on the screen. */
    val isAsking: Boolean get() = unlock.isAsking

    /** Asks for the PIN first if the document has one; [onStarted] once side 2 is on its way. After Cancel it goes on waiting. */
    fun print(onStarted: () -> Unit = {}) {
        val p = ManualDuplex.current(context) ?: return
        unlock.open(Library.of(context).tree.privateOnes(p)) {
            // Another one may wait by now, whose PIN nobody has entered.
            if (ManualDuplex.current(context)?.jobId == p.jobId && ManualDuplex.printSide2(context)) onStarted()
        }
    }

    fun skip() {
        scope.launch(Dispatchers.IO) { ManualDuplex.skip(context) }
    }
}

@Composable
fun rememberBacksActions(): BacksActions {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val unlock = rememberUnlock()
    return remember(context, scope, unlock) { BacksActions(context, scope, unlock) }
}

/** The steps for turning the stack over, as a numbered card. */
@Composable
fun TurnOverGuide(p: PendingBacks) {
    Panel {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ManualDuplex.steps(p).forEachIndexed { i, step ->
                Row(verticalAlignment = Alignment.Top) {
                    Box(
                        Modifier
                            .size(26.dp)
                            .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("${i + 1}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(step, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(top = 3.dp))
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(verticalAlignment = Alignment.Top) {
                Icon(Icons.Outlined.Lightbulb, contentDescription = null, tint = LocalStatusColors.current.warn, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(12.dp))
                Text(
                    "Backs in the wrong order or upside down? Change \u201cPrint backs in reverse order\u201d or " +
                        "\u201cTurn backs upside down\u201d in Two-sided printing. Try 2 pages first.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/**
 * Home: side 2 of a two-sided-by-hand job is waiting, for example after PrintJet was closed.
 * Hidden while a job is being sent.
 */
@Composable
fun showPendingBacksCard(): Boolean {
    val p = pendingBacks()
    val job by PrintJobs.state.collectAsState()
    return p != null && !PrintJobs.blocks(job)
}

/** Home's reminder that side 2 is waiting. Only shown when [showPendingBacksCard]. */
@Composable
fun PendingBacksCard(onShowJob: () -> Unit) {
    val p = pendingBacks() ?: return
    val actions = rememberBacksActions()
    val s = LocalStatusColors.current
    Panel {
        Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBadge(Icons.Outlined.Flip, size = 40.dp, container = s.warnContainer, content = s.warn)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "Side 2 of ${p.title} is waiting",
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    "Turn the ${p.sheets} ${if (p.sheets == 1) "sheet" else "sheets"} over, put ${if (p.sheets == 1) "it" else "them"} back in the tray, then print side 2.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedButton(onClick = { actions.skip() }, modifier = Modifier.weight(1f)) { Text("Skip") }
            Button(onClick = { actions.print(onShowJob) }, modifier = Modifier.weight(1f)) { Text("Print side 2") }
        }
    }
}

/** The job screen's middle while side 1 waits to be turned over. */
@Composable
fun TurnOverContent(p: PendingBacks?, sheets: Int) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        val s = LocalStatusColors.current
        Spacer(Modifier.height(24.dp))
        IconBadge(Icons.Outlined.Flip, size = 80.dp, container = s.warnContainer, content = s.warn, circle = true)
        Spacer(Modifier.height(20.dp))
        Text("Turn the stack over", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(
            "Side 1 is printed on $sheets ${if (sheets == 1) "sheet" else "sheets"}. Put ${if (sheets == 1) "it" else "them"} back in the tray, then print side 2.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(20.dp))
        if (p != null) TurnOverGuide(p)
    }
}
