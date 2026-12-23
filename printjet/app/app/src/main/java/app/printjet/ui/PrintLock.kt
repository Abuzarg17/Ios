package app.printjet.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalContext
import app.printjet.AppModel
import app.printjet.files.Doc
import app.printjet.files.DocTree
import app.printjet.files.Library
import app.printjet.lock.Locks
import app.printjet.lock.privateOnes

/**
 * The print screen ([content]) of a document in the Safe: once PrintJet was left, it shows only
 * after the PIN. What was chosen there stays. Coming back from a screen that PrintJet opened
 * itself isn't leaving ([Locks.onOwnScreen]). A document with a PIN of its own or from a locked
 * folder stays open, as on its own screen.
 */
@Composable
fun PrintLock(model: AppModel, onBack: () -> Unit, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val locks = remember { Locks.of(context) }
    val library = remember { Library.of(context) }
    val docs by library.docs.collectAsState()
    val open = model.document.collectAsState().value != null
    val inSafe = remember(docs, model.behind) { DocTree(docs).run { privateOnes(model.behind).filter(::isInSafe) } }

    // While the screen slides away there is no document any more: it stays as it was.
    val was = remember { booleanArrayOf(false, false) }
    val secret = if (open) inSafe.isNotEmpty() else was[0]
    val shut = if (open) secret && model.wasLeft else was[1]
    was[0] = secret
    was[1] = shut
    val screen = remember { Any() }
    DisposableEffect(secret) {
        locks.setSecret(screen, secret)
        onDispose { locks.setSecret(screen, false) }
    }

    val kept = rememberSaveableStateHolder()
    // Asked again as it is drawn: the first picture after coming back is older than what is above.
    Box(Modifier.fillMaxSize().drawWithContent { if (shut || inSafe.isEmpty() || !model.wasLeft) drawContent() }) {
        if (!shut) kept.SaveableStateProvider("print") { content() }
        // Under the job screen or another question nothing is asked, or two dialogs would lie over each other.
        else if (LocalCovered.current || !open) Locked(onBack) {}
        else AskForIt(inSafe, model::reveal, onBack)
    }
}

@Composable
private fun AskForIt(docs: List<Doc>, onOpen: () -> Unit, onBack: () -> Unit) {
    val unlock = rememberUnlock()
    val ask = { unlock.open(docs, onOpen) }
    LaunchedEffect(Unit) { ask() }
    Locked(onBack, ask)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Locked(onBack: () -> Unit, onAsk: () -> Unit) = Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("Print") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
        )
        Box(Modifier.weight(1f).verticalScroll(rememberScrollState()), Alignment.TopCenter) {
            EmptyState(Icons.Outlined.Lock, "This document is locked", "Enter its PIN to go on. What you chose for printing is kept.") {
                Button(onClick = onAsk) { Text("Enter PIN") }
            }
        }
    }
}
