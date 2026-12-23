package app.printjet.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.printjet.AppModel
import app.printjet.DiscoveredPrinter
import app.printjet.IppPrinter
import app.printjet.PrinterAlerts
import app.printjet.InkTanks
import app.printjet.PrinterFacts
import app.printjet.PrinterNames

/** The Printers tab: everything found on the network, with details and add by IP. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrintersScreen(model: AppModel) {
    val printers by model.printers.collectAsState()
    val selected by model.selected.collectAsState()
    val scanning by model.discovery.scanning.collectAsState()
    val offline by model.discovery.offline.collectAsState()
    val demo by model.demo.collectAsState()
    var details by remember { mutableStateOf<DiscoveredPrinter?>(null) }
    var adding by remember { mutableStateOf(false) }
    val context = LocalContext.current

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("Printers") },
            actions = {
                IconButton(onClick = { adding = true }) { Icon(Icons.Outlined.Add, contentDescription = "Add printer by IP address") }
                IconButton(onClick = { model.setDemo(false); model.discovery.start(force = true) }, enabled = !scanning) {
                    Icon(Icons.Outlined.Refresh, contentDescription = "Scan again")
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
        )
        Box(Modifier.fillMaxWidth().height(3.dp)) {
            if (scanning && !demo) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        when {
            printers.isEmpty() && offline && !demo -> EmptyState(
                Icons.Outlined.WifiOff,
                "Not connected to Wi-Fi",
                "PrintJet finds printers on your local network. Connect to the same Wi-Fi as your printer.",
                Modifier.fillMaxWidth()
            ) {
                Button(onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) } }) { Text("Open Wi-Fi settings") }
            }
            printers.isEmpty() -> EmptyState(
                Icons.Outlined.Print,
                if (scanning) "Searching for printers" else "No printers found",
                if (scanning) "This takes about ten seconds."
                else "Make sure the printer is on and connected to this Wi-Fi. Guest networks usually hide printers.",
                Modifier.fillMaxWidth()
            ) {
                if (!scanning) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { adding = true }) { Text("Add by IP") }
                        Button(onClick = { model.discovery.start(force = true) }) { Text("Scan again") }
                    }
                }
            }
            else -> WithSidePadding { side -> LazyColumn(contentPadding = PaddingValues(horizontal = side, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    SectionHeader(
                        if (demo) "Demo printers · nothing is sent"
                        else "${printers.size} on this network"
                    )
                }
                item {
                    Panel {
                        printers.forEachIndexed { i, p ->
                            if (i > 0) RowDivider()
                            Row2(
                                headline = p.displayName,
                                supporting = if (p.host == null) "Resolving address…" else p.subtitle,
                                leading = { IconBadge(Icons.Outlined.Print, size = 40.dp) },
                                onClick = { details = p }
                            ) {
                                if (p.key == selected?.key) {
                                    Icon(Icons.Filled.CheckCircle, contentDescription = "Selected", tint = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                }
                item {
                    Text(
                        "Tap a printer for details. Printers that don't appear can be added by IP address with +.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                }
            } }
        }
    }

    // The printer as it is now: its name can change while the details are open.
    details?.let { d -> printers.firstOrNull { it.key == d.key } ?: d }?.let { p -> PrinterDetailsSheet(model, p, isSelected = p.key == selected?.key) { details = null } }
    if (adding) AddPrinterDialog(model) { adding = false }
}

/** Picks the printer for the current job. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrinterPickerSheet(model: AppModel, onDismiss: () -> Unit) {
    val printers by model.printers.collectAsState()
    val selected by model.selected.collectAsState()
    val scanning by model.discovery.scanning.collectAsState()
    var adding by remember { mutableStateOf(false) }
    PrintJetSheet(onDismissRequest = onDismiss) {
        // Scrolls: many printers, a short window (the Fold's cover screen) or large text.
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Row(Modifier.padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Choose printer", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = { adding = true }) { Text("Add by IP") }
            }
            Box(Modifier.fillMaxWidth().height(3.dp).padding(horizontal = 24.dp)) {
                if (scanning) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            if (printers.isEmpty()) {
                Text(
                    if (scanning) "Searching your Wi-Fi…" else "No printers found on this Wi-Fi.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(24.dp)
                )
            }
            printers.forEach { p ->
                Row2(
                    headline = p.displayName,
                    supporting = p.subtitle,
                    leading = { RadioButton(selected = p.key == selected?.key, onClick = null) },
                    onClick = { model.choose(p); onDismiss() },
                    modifier = Modifier.padding(horizontal = 8.dp)
                )
            }
        }
    }
    if (adding) AddPrinterDialog(model) { adding = false }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PrinterDetailsSheet(model: AppModel, p: DiscoveredPrinter, isSelected: Boolean, onDismiss: () -> Unit) {
    val facts by model.facts.collectAsState()
    val f: PrinterFacts? = facts[p.key]
    val context = LocalContext.current
    var naming by remember { mutableStateOf(false) }
    if (naming) NamePrinterDialog(p, onSave = { model.rename(p, it); naming = false }) { naming = false }
    LaunchedEffect(p.key) { if (!facts.containsKey(p.key)) model.refreshStatus(p) }

    PrintJetSheet(onDismissRequest = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 28.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(Icons.Outlined.Print, size = 48.dp)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(p.nickname ?: f?.name ?: p.title, style = MaterialTheme.typography.titleLarge)
                    Text(
                        listOfNotNull(p.displayHost, p.location).joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (!p.isDemo) {
                    IconButton(onClick = { naming = true }) { Icon(Icons.Outlined.Edit, contentDescription = "Edit name") }
                }
            }
            Spacer(Modifier.height(16.dp))
            Panel {
                Fact("Status", when {
                    p.isDemo -> "Demo printer"
                    !facts.containsKey(p.key) -> "Checking…"
                    f == null -> "Didn't answer the status request"
                    else -> listOfNotNull(f.state, PrinterAlerts.detail(f)).joinToString(" · ").ifBlank { "Ready" }
                })
                RowDivider()
                Fact("Model", f?.model ?: p.title)
                RowDivider()
                Fact("Colour", yesNo(f?.color ?: p.color))
                RowDivider()
                Fact("Two-sided", yesNo(f?.duplex ?: p.duplex))
                val formats = f?.formats?.takeIf { it.isNotEmpty() } ?: p.formats
                if (formats.isNotEmpty()) {
                    RowDivider()
                    Fact("Accepts", formats.joinToString(", ") { IppPrinter.shortFormat(it) })
                }
                RowDivider()
                Fact("Connection", p.transports.joinToString(", ") { it.label } + (p.primary.port.takeIf { it > 0 }?.let { " · port $it" } ?: ""))
            }
            f?.markers?.takeIf { it.isNotEmpty() }?.let { InkLevelsPanel(it, InkTanks.note(it, listOf(p.title, f.model, f.name))) }
            Spacer(Modifier.height(20.dp))
            Button(
                onClick = { model.choose(p); onDismiss() },
                enabled = !isSelected,
                modifier = Modifier.fillMaxWidth()
            ) { Text(if (isSelected) "Selected printer" else "Use this printer") }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { model.choose(p); model.openTestPage(); onDismiss() }, modifier = Modifier.weight(1f)) {
                    Text("Print test page")
                }
                p.adminUrl?.let { url ->
                    OutlinedButton(
                        onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } },
                        modifier = Modifier.weight(1f)
                    ) { Text("Printer web page") }
                }
            }
        }
    }
}

@Composable
private fun Fact(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(104.dp))
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

/** Names the printer, to tell two of the same model apart. */
@Composable
fun NamePrinterDialog(p: DiscoveredPrinter, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(p.nickname.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.Edit, contentDescription = null) },
        title = { Text("Name this printer") },
        text = {
            Column {
                Text(
                    "Give each printer its own name, such as Home or Office. Only PrintJet shows it; the printer isn't changed.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(PrinterNames.MAX_LENGTH) },
                    singleLine = true,
                    label = { Text("Name") },
                    placeholder = { Text(p.title, maxLines = 1) },
                    supportingText = { Text("Leave it empty to use the printer's own name.") },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { onSave(name) }),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = { TextButton(onClick = { onSave(name) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
fun AddPrinterDialog(model: AppModel, onDismiss: () -> Unit) {
    var address by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.Add, contentDescription = null) },
        title = { Text("Add printer by IP") },
        text = {
            Column {
                Text(
                    "Find the address on the printer's network settings page or its network report.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it; error = null },
                    singleLine = true,
                    label = { Text("IP address") },
                    placeholder = { Text("192.168.1.20") },
                    isError = error != null,
                    supportingText = error?.let { { Text(it) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    model.setDemo(false)
                    error = model.discovery.addByAddress(address)
                    if (error == null) onDismiss()
                },
                enabled = address.isNotBlank()
            ) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

private fun yesNo(v: Boolean?) = when (v) {
    true -> "Yes"
    false -> "No"
    null -> "Not reported"
}
