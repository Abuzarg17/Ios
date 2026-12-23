package app.printjet.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.HighQuality
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.InvertColors
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Scanner
import androidx.compose.material.icons.outlined.ScreenRotationAlt
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.printjet.AppModel
import app.printjet.Readiness
import app.printjet.files.AutoFolder
import app.printjet.files.DocNames
import app.printjet.scan.DocFilter
import app.printjet.scan.Escl
import app.printjet.scan.ScanImaging
import app.printjet.scan.ScanModel
import app.printjet.scan.ScanOptions
import app.printjet.scan.ScannerState
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Scan from the printer's glass or feeder over Wi-Fi (eSCL), or Copy (scan, then print).
 * Pages appear as they arrive; tap one to turn, move or delete it. Save, Share and Print use
 * the pages in their order.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScanScreen(
    model: AppModel,
    scan: ScanModel,
    startInCopy: Boolean,
    onBack: () -> Unit,
    onPrinters: () -> Unit,
    onPrintFile: (File) -> Unit,
    host: ToolHost = remember { ToolHost(onBack, onPrintFile) }
) {
    var copyMode by rememberSaveable { mutableStateOf(startInCopy) }
    val state by scan.state.collectAsState()
    val options by scan.options.collectAsState()
    val pages by scan.pages.pages.collectAsState()
    val work by scan.work.collectAsState()
    val message by scan.message.collectAsState()
    val printers by model.printers.collectAsState()
    val printer by model.selected.collectAsState()
    val printSettings by model.settings.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    var printing by remember { mutableStateOf(false) }

    // Keyed on the addresses only, so a printer's status changing doesn't restart the search.
    val printerHosts = printers.filter { !it.isDemo }.mapNotNull { it.displayHost }
    val chosenHost = printer?.takeIf { !it.isDemo }?.displayHost
    // Look for scanners only while PrintJet is on screen: Bonjour browsing and the Wi-Fi
    // multicast lock cost battery, and Home's printer search stops in the background too.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val visible by lifecycle.currentStateFlow.collectAsState()
    val onScreen = visible.isAtLeast(Lifecycle.State.STARTED)
    LaunchedEffect(printerHosts, chosenHost, onScreen) {
        if (onScreen) scan.start(printerHosts, chosenHost) else scan.stop()
    }
    // Stop looking for scanners when the screen closes (a scan in progress carries on).
    DisposableEffect(Unit) { onDispose { scan.stop() } }

    val isPdf = options.format == Escl.Format.PDF
    // Once the pages are in My files they aren't needed here any more.
    val output = rememberOutput(
        remember(host) { host.with(left = scan::clear) }, { it?.let(scan::say) },
        names = { ScanImaging.names(DocNames.next(context), if (isPdf) 1 else pages.size, if (isPdf) "pdf" else "jpg") },
        auto = AutoFolder.SCANS,
        side = { scan.pages.dir.parentFile.takeIf { isPdf } },
        make = { if (isPdf) listOf(scan.buildPdf()) else scan.buildJpegs() }
    )
    // While a file is made and put away no page may come or change: it wouldn't be in it, but would go with the others afterwards.
    val busy = printing || output.working

    // Android 13+: Copy asks to post notifications the first time, as Print does (PrintJetApp),
    // so the copy's job shows its progress once PrintJet is closed. The copy starts either way.
    fun startCopy() = scan.copy(printer, printSettings, colorPrinter = printer?.color != false) { model.showJob() }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { startCopy() }
    fun copy() {
        if (Build.VERSION.SDK_INT >= 33 && !model.notificationsAsked &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            model.notificationsAsked = true
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            startCopy()
        }
    }

    fun print() = scope.launch {
        printing = true
        runCatching { onPrintFile(scan.buildPdf()) }.onFailure { e ->
            // Whoever has left the screen hears nothing more about its work.
            if (e !is CancellationException) scan.say("Couldn't make the file: ${e.message ?: e.javaClass.simpleName}")
        }
        printing = false
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        TopAppBar(
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
            title = { Text(if (copyMode) "Copy" else "Scan", style = MaterialTheme.typography.titleLarge) },
            actions = {
                if (!copyMode && pages.isNotEmpty()) {
                    IconButton(onClick = output.share, enabled = !busy && work == null) { Icon(Icons.Outlined.Share, contentDescription = "Share") }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = "More") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("Save in My files") }, onClick = { menu = false; output.keep() }, enabled = work == null && !busy)
                            DropdownMenuItem(text = { Text("Save to device") }, onClick = { menu = false; output.saveTo() }, enabled = work == null && !busy)
                            DropdownMenuItem(text = { Text("Remove all pages") }, onClick = { menu = false; clearing = true }, enabled = work == null && !busy)
                        }
                    }
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
        )
        Box(Modifier.fillMaxWidth().height(3.dp)) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        ToolBody(Modifier.weight(1f)) {
            Segments(listOf(false to "Scan", true to "Copy"), copyMode, Modifier.fillMaxWidth(), width = null, enabled = work == null) { copyMode = it }
            message?.let { MessageCard(it, scan::consumeMessage) }
            ScannerCard(state, onChange = { picking = true }, onRetry = {
                scan.refresh(printerHosts, chosenHost)
            }, onForget = scan::forgetCertificate)

            val caps = (state as? ScannerState.Ready)?.caps
            Panel {
                ScanOptionsList(scan, options, caps, copyMode, colorPrinter = printer?.color != false)
            }

            if (copyMode) {
                Panel(onClick = onPrinters) {
                    Row2(
                        headline = printer?.displayName ?: "Choose a printer",
                        supporting = printer?.let { "Prints the copy here" } ?: "None selected",
                        leading = { IconBadge(Icons.Outlined.Print, size = 40.dp) }
                    ) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Change printer", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Text(
                    "Put the original face down on the glass, or face up in the feeder. Copy scans it and prints it straight away.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            } else {
                SectionHeader(if (pages.isEmpty()) "Pages" else "Pages · ${pages.size}")
                val w = work
                if (pages.isEmpty() && (w == null || w.copy)) {
                    Text(
                        if (options.source == Escl.Source.FEEDER) "Put the pages face up in the feeder, then tap Scan."
                        else "Put the page face down on the glass, then tap Scan. Scan again to add more pages.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                } else {
                    PageGrid(
                        pages, columns = 3, mode = DocFilter.Mode.ORIGINAL,
                        onOpen = { if (!busy) open = it.id },
                        extra = if (w != null && !w.copy) { m -> PendingThumb(pages.size + 1, m) } else null
                    )
                }
            }
        }

        val w = work
        val ready = state is ScannerState.Ready
        ToolFooter(
            title = when {
                w != null -> w.stage + "…"
                copyMode -> "${options.copies} ${if (options.copies == 1) "copy" else "copies"}"
                pages.isEmpty() -> "No pages yet"
                else -> "${pages.size} ${if (pages.size == 1) "page" else "pages"}"
            },
            subtitle = if (copyMode) listOf(options.size.label, if (options.copyColor && printer?.color != false) "Colour" else "Black & white").joinToString(" · ")
            else listOf(options.format.label, options.color.label, "${options.resolution} dpi").joinToString(" · "),
            lines = 2
        ) {
            when {
                w != null -> OutlinedButton(onClick = scan::cancel) { Text("Cancel") }
                copyMode -> Button(
                    onClick = { copy() },
                    enabled = ready && printer != null
                ) {
                    Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Copy")
                }
                else -> {
                    if (pages.isNotEmpty()) OutlinedButton(onClick = { print() }, enabled = !busy) { Text("Print") }
                    Button(onClick = scan::scan, enabled = ready && !busy) {
                        Icon(if (pages.isEmpty()) Icons.Outlined.Scanner else Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (pages.isEmpty()) "Scan" else "Scan more")
                    }
                }
            }
        }
    }

    open?.let { id ->
        val index = pages.indexOfFirst { it.id == id }
        if (index < 0) {
            open = null
        } else {
            val page = pages[index]
            var deleting by remember(id) { mutableStateOf(false) }
            PageSheet(
                page, index, pages.size, DocFilter.Mode.ORIGINAL,
                onRotate = { scan.rotate(page, it) },
                onMove = { scan.move(page, it) },
                onDelete = { deleting = true },
                onDismiss = { open = null }
            )
            if (deleting) Question("Delete page?", "This page and its picture are removed from the scan.", "Delete", onDismiss = { deleting = false }) { open = null; scan.remove(page) }
        }
    }
    if (clearing) Question("Remove all pages?", "The pages of this scan are deleted.", "Remove", onDismiss = { clearing = false }) { scan.clear() }
    if (picking) ScannerPickerSheet(scan) { picking = false }
}

/** The scanner in use and how it is, laid out like Home's printer card. */
@Composable
private fun ScannerCard(state: ScannerState, onChange: () -> Unit, onRetry: () -> Unit, onForget: () -> Unit) {
    Panel {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBadge(Icons.Outlined.Scanner, size = 48.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    when (state) {
                        ScannerState.Looking -> "Looking for a scanner"
                        is ScannerState.Connecting -> state.scanner.name
                        is ScannerState.Ready -> state.scanner.name
                        is ScannerState.Unreachable -> state.scanner.name
                    },
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    when (state) {
                        ScannerState.Looking -> "Searching your Wi-Fi network"
                        is ScannerState.Connecting -> state.scanner.host
                        is ScannerState.Ready -> state.caps.sources.joinToString(" · ") {
                            if (it == Escl.Source.FEEDER && state.caps.feederDuplex) "Two-sided feeder" else it.label
                        }
                        is ScannerState.Unreachable -> state.scanner.host
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(8.dp))
            when (state) {
                ScannerState.Looking -> StatusPill(Readiness.SEARCHING)
                is ScannerState.Connecting -> StatusPill(Readiness.CHECKING)
                is ScannerState.Ready -> StatusPill(Readiness.READY)
                is ScannerState.Unreachable -> {}
            }
        }
        if (state is ScannerState.Unreachable) {
            Text(
                state.message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(start = 78.dp, end = 16.dp, bottom = 10.dp)
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (state is ScannerState.Unreachable) {
                TextButton(onClick = onRetry) { Text("Try again") }
                if (state.message.contains("certificate")) TextButton(onClick = onForget) { Text("Forget certificate") }
            } else {
                Text(
                    "AirScan over Wi-Fi",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 8.dp)
                )
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onChange) { Text("Change scanner") }
        }
    }
}

/** Source, colour, resolution, paper and format; or for Copy, copies, colour and paper. */
@Composable
private fun ScanOptionsList(scan: ScanModel, o: ScanOptions, caps: Escl.Capabilities?, copy: Boolean, colorPrinter: Boolean) {
    val sources = caps?.sources?.takeIf { it.isNotEmpty() } ?: Escl.Source.entries
    var first = true
    @Composable
    fun line(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, control: @Composable () -> Unit) {
        if (!first) RowDivider()
        first = false
        OptionLine(icon, label, control)
    }
    if (copy) {
        line(Icons.Outlined.ContentCopy, "Copies") { Stepper(o.copies, { scan.update(o.copy(copies = it)) }) }
        line(Icons.Outlined.InvertColors, "Colour") {
            if (colorPrinter) {
                Segments(listOf(true to "Colour", false to "B&W"), o.copyColor) { scan.update(o.copy(copyColor = it)) }
            } else {
                Text(
                    "Black & white printer",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 8.dp)
                )
            }
        }
    }
    if (sources.size > 1) {
        line(Icons.Outlined.Layers, "Source") {
            Segments(sources.map { it to it.label }, o.source) { scan.update(o.copy(source = it)) }
        }
    }
    if (o.source == Escl.Source.FEEDER && caps?.feederDuplex == true) {
        line(Icons.Outlined.ScreenRotationAlt, "Both sides") { Switch(checked = o.duplex, onCheckedChange = { scan.update(o.copy(duplex = it)) }) }
    }
    if (!copy) {
        val modes = caps?.colorModes(o.source) ?: Escl.ColorMode.entries
        line(Icons.Outlined.InvertColors, "Colour") { MenuChoice(modes.map { it to it.label }, o.color) { scan.update(o.copy(color = it)) } }
        val res = caps?.resolutions(o.source) ?: Escl.resolutions
        line(Icons.Outlined.HighQuality, "Resolution") {
            MenuChoice(res.map { it to "$it dpi" }, o.resolution) { scan.update(o.copy(resolution = it)) }
        }
    }
    line(Icons.Outlined.Description, "Paper size") {
        Segments(Escl.Size.entries.map { it to it.label }, o.size) { scan.update(o.copy(size = it)) }
    }
    if (!copy) {
        line(Icons.AutoMirrored.Outlined.InsertDriveFile, "Save as") {
            Segments(Escl.Format.entries.map { it to it.label }, o.format) { scan.update(o.copy(format = it)) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScannerPickerSheet(scan: ScanModel, onDismiss: () -> Unit) {
    val scanners by scan.scanners.collectAsState()
    val state by scan.state.collectAsState()
    val current = when (val s = state) {
        is ScannerState.Ready -> s.scanner.id
        is ScannerState.Connecting -> s.scanner.id
        is ScannerState.Unreachable -> s.scanner.id
        ScannerState.Looking -> null
    }
    PrintJetSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(bottom = 24.dp)) {
            Text("Choose scanner", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp))
            Spacer(Modifier.height(8.dp))
            if (scanners.isEmpty()) {
                Text(
                    "No scanners found yet. PrintJet looks for printers that scan over Wi-Fi (AirScan or eSCL), and tries the printer chosen on Home.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(24.dp)
                )
            }
            scanners.forEach { s ->
                Row2(
                    headline = s.name,
                    supporting = s.host,
                    leading = { RadioButton(selected = s.id == current, onClick = null) },
                    onClick = { scan.choose(s); onDismiss() },
                    modifier = Modifier.padding(horizontal = 8.dp)
                )
            }
        }
    }
}
