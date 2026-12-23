package app.printjet.eco

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Recycling
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.printjet.files.Kind
import app.printjet.text.DocText
import app.printjet.ui.EmptyState
import app.printjet.ui.MessageCard
import app.printjet.ui.Panel
import app.printjet.ui.ToolBody
import app.printjet.ui.ToolScaffold
import app.printjet.ui.rememberFilePicker

/** Choose a document, and the AI guesses whether its paper is still needed. */
@Composable
fun PaperTipScreen(model: PaperTipModel, onBack: () -> Unit) {
    val busy by model.busy.collectAsState()
    val tip by model.tip.collectAsState()
    val problem by model.problem.collectAsState()
    val kinds = remember { Kind.entries.filter(DocText::has).toSet() }
    val choose = rememberFilePicker(kinds) { model.ask(it.single()) }
    // However the page is left: nothing is asked any more, and the next visit begins anew.
    DisposableEffect(model) {
        onDispose {
            model.stop()
            model.clear()
        }
    }
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    ToolScaffold("Keep the paper?", onBack, busy = busy) {
        ToolBody(Modifier.weight(1f)) {
            problem?.let { MessageCard(it, model::clear) }
            val t = tip
            if (t == null) EmptyState(
                Icons.Outlined.Recycling, if (busy) "Reading the document" else "Is the original still needed?",
                "Choose a scanned document. The beginning of its text goes to Anthropic's AI, with the country set on this phone. It guesses whether to keep the paper.", Modifier.fillMaxWidth()
            ) {
                if (busy) OutlinedButton(onClick = model::stop) { Text("Cancel") }
                else Button(onClick = choose) { Text("Choose a document") }
            } else {
                Panel {
                    Column(Modifier.fillMaxWidth().padding(20.dp)) {
                        Text(t.name, style = MaterialTheme.typography.bodyMedium, color = quiet)
                        Text(t.advice.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 4.dp, bottom = 8.dp))
                        Text(t.advice.line, style = MaterialTheme.typography.bodyLarge)
                        if (t.why.isNotEmpty()) Text(t.why, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 8.dp))
                    }
                }
                Text(
                    "This is a guess by the AI, not legal or tax advice. If the paper could matter, ask somebody who knows before you throw it away.",
                    style = MaterialTheme.typography.bodyMedium, color = quiet, modifier = Modifier.padding(horizontal = 4.dp)
                )
                OutlinedButton(onClick = choose, modifier = Modifier.fillMaxWidth()) { Text("Another document") }
            }
        }
    }
}
