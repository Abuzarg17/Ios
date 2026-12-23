package app.printjet.ui

import android.content.Intent
import android.provider.Settings
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Eco
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import app.printjet.AppModel
import app.printjet.DiscoveredPrinter
import app.printjet.HistoryEntry
import app.printjet.JobNotifications
import app.printjet.JobStage
import app.printjet.JobState
import app.printjet.Marker
import app.printjet.PrintResult
import app.printjet.PrinterAlerts
import app.printjet.Readiness
import app.printjet.UpdateChecker
import app.printjet.UpdateInfo
import app.printjet.UpdateInstall
import app.printjet.UpdateStep
import app.printjet.eco.Eco
import app.printjet.eco.EcoScreen
import app.printjet.eco.LevelNews
import app.printjet.eco.PaperTipModel
import app.printjet.eco.PaperTipScreen
import app.printjet.eco.number
import app.printjet.eco.shortNumber
import app.printjet.files.Kind

/** The pages that open over Home, inside its tab. */
enum class HomePage { TOOLS, ECO, PAPER }

/** Home shows two columns of cards from this content width (an unfolded Fold in landscape)… */
private val TWO_COLUMNS = 720.dp

/** …and they are at most this wide together. */
private val TWO_COLUMNS_MAX = 1040.dp

@Composable
fun HomeScreen(
    model: AppModel,
    onPhotos: () -> Unit,
    onDocument: () -> Unit,
    onPrinters: () -> Unit,
    onActivity: () -> Unit,
    /** Opens tools and their parts (Shortcut), and documents. */
    host: ToolHost,
    onJob: () -> Unit = {},
    onPassport: () -> Unit = {},
    onWord: () -> Unit = {},
    /** Opens the search of My files. */
    onSearch: () -> Unit = {},
    onFiles: () -> Unit = {},
    /** The documents used last (RecentDocs). */
    recent: @Composable () -> Unit = {},
    /** The pages that are open, one over the other. */
    pages: List<HomePage> = emptyList(),
    onPages: (List<HomePage>) -> Unit = {}
) {
    val context = LocalContext.current
    var section by remember { mutableStateOf(LastSection.get(context)) }
    val list = rememberLazyListState()
    val scroll = rememberScrollState()
    val paper: PaperTipModel = viewModel()
    val eco by Eco.current()
    val setPin = rememberPinSetter(onNone = onFiles)
    val share = rememberFilePicker(remember { Kind.entries.toSet() }, several = true) { host.open(Tool.SHARE, it) }
    val print = rememberFilePicker(PRINTS) { model.open(it) }

    fun open(page: HomePage) = onPages(pages + page)
    fun back() = onPages(pages.dropLast(1))
    fun show(s: Section) {
        section = s
        LastSection.set(context, s)
    }
    fun start(action: Action) {
        when (action) {
            is Action.Whole -> if (action.tool == Tool.SHARE) share() else host.open(action.tool, emptyList())
            is Action.Part -> host.start(action.shortcut, emptyList())
            Action.Other.PRINT -> print()
            Action.Other.PASSPORT_PHOTO -> onPassport()
            Action.Other.WORD -> onWord()
            Action.Other.PAPER -> open(HomePage.PAPER)
            Action.Other.PIN -> setPin()
        }
    }

    BackHandler(enabled = pages.isNotEmpty(), onBack = ::back)
    LevelNews()
    when (pages.lastOrNull()) {
        HomePage.TOOLS -> AllToolsScreen(section, ::show, ::start, ::back)
        HomePage.ECO -> EcoScreen(::back, onPaper = if (PaperTipModel.on(context)) ({ open(HomePage.PAPER) }) else null)
        HomePage.PAPER -> PaperTipScreen(paper, ::back)
        null -> Home(
            model, list, scroll, eco.pages.takeIf { eco.on }, onPhotos, onDocument, onPrinters, onActivity, onJob, onSearch, recent,
            onEco = { open(HomePage.ECO) }, onTools = { it?.let(::show); open(HomePage.TOOLS) }, onStart = ::start, add = { AddButton(host, it) }
        )
    }
}

/** What Home shows of a group: as many as fill two rows. */
private const val FEW = 8

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Home(
    model: AppModel,
    list: LazyListState,
    /** Of the two columns. */
    scroll: ScrollState,
    /** Pages that saved paper; null when they aren't counted. */
    saved: Int?,
    onPhotos: () -> Unit,
    onDocument: () -> Unit,
    onPrinters: () -> Unit,
    onActivity: () -> Unit,
    onJob: () -> Unit,
    onSearch: () -> Unit,
    recent: @Composable () -> Unit,
    onEco: () -> Unit,
    /** With a group: opens at its tab. */
    onTools: (Section?) -> Unit,
    onStart: (Action) -> Unit,
    add: @Composable (Modifier) -> Unit
) {
    val context = LocalContext.current
    val printer by model.selected.collectAsState()
    val readiness by model.readiness.collectAsState()
    val facts by model.facts.collectAsState()
    val history by model.history.collectAsState()
    val update by model.update.collectAsState()
    val job by model.job.collectAsState()
    val jobShown by model.jobShown.collectAsState()
    val showBacks = showPendingBacksCard()
    var showHelp by remember { mutableStateOf(false) }
    val groups = remember { Section.here(context).associateWith { it.actions(context) - Action.Other.PASSPORT_PHOTO } }

    Column(Modifier.fillMaxSize()) {
        CenterAlignedTopAppBar(
            navigationIcon = {
                if (saved != null) Leaf(saved, onEco)
            },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AppLogo(28.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("PrintJet", style = MaterialTheme.typography.titleLarge)
                }
            },
            actions = { IconButton(onClick = { onTools(null) }) { Icon(Icons.Outlined.GridView, contentDescription = "All tools") } },
            colors = TopAppBarDefaults.centerAlignedTopAppBarColors(containerColor = MaterialTheme.colorScheme.background)
        )
        // The cards as building blocks: one column on a phone (and the Fold's cover screen), two
        // side by side on a wide window (the unfolded Fold in landscape), centred either way.
        // A job whose screen was hidden: how it's going, and a way back to it.
        val hiddenJob = job?.takeIf { !jobShown && it.stage !is JobStage.TurnOver }
        val print: List<@Composable () -> Unit> = buildList {
            if (hiddenJob != null) add { JobCard(hiddenJob, onJob) }
            if (showBacks) add { PendingBacksCard(onShowJob = onJob) }
            update?.let { info -> add { UpdateCard(info) } }
            add {
                PrinterCard(
                    printer = printer,
                    readiness = readiness,
                    detail = printer?.let { PrinterAlerts.detail(facts[it.key]) },
                    markers = printer?.let { facts[it.key]?.markers }.orEmpty(),
                    rememberedName = model.rememberedName,
                    onChange = onPrinters
                )
            }
            add { SectionHeader("Print") }
            add {
                ToolCards(
                    listOf(
                        ToolCard(Icons.Outlined.Image, "Photos", "JPG, PNG, HEIC", onPhotos),
                        ToolCard(Icons.AutoMirrored.Outlined.InsertDriveFile, "Documents", "PDF, Word", onDocument),
                        ToolCard(Icons.Outlined.Tune, "Test page", "Check print quality") { model.openTestPage() },
                        ToolCard(Icons.Outlined.Apps, "Other apps", "Share or Print menu") { showHelp = true }
                    )
                )
            }
            add { Panel { ToolRow(Action.Other.PASSPORT_PHOTO, onStart) } }
            // Together: a closed hint or no recent documents leave no gap between the others.
            add {
                Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SearchField(onSearch)
                    Hint("home-files", "The + button adds scans and files to My files. The search also finds words inside them.")
                    recent()
                }
            }
        }
        val tools: List<@Composable () -> Unit> = buildList {
            for ((section, actions) in groups) {
                add { SectionHeader(section.title) { TextButton(onClick = { onTools(section) }, modifier = Modifier.semantics { contentDescription = "See all, ${section.tab}" }) { Text("See all") } } }
                // Scanning is what most start with: large cards for the first four.
                val cards = if (section == Section.SCAN) actions.take(FEW / 2) else emptyList()
                if (cards.isNotEmpty()) add { ToolCards(cards.map { a -> ToolCard(a.icon, a.title, a.hint) { onStart(a) } }) }
                add { ToolGrid(actions.take(FEW).drop(cards.size), onStart) }
            }
        }
        val activity: List<@Composable () -> Unit> = listOf(
            {
                SectionHeader("Recent activity") {
                    if (history.isNotEmpty()) TextButton(onClick = onActivity) { Text("See all") }
                }
            },
            {
                Panel {
                    if (history.isEmpty()) {
                        Text(
                            "Your print jobs will appear here.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp)
                        )
                    } else {
                        history.take(3).forEachIndexed { i, e ->
                            if (i > 0) RowDivider()
                            HistoryRow(e)
                        }
                    }
                }
            }
        )
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // The round + doesn't cover the last row.
            val bottom = 88.dp
            if (maxWidth >= TWO_COLUMNS) {
                val side = sidePadding(maxWidth, max = TWO_COLUMNS_MAX)
                Row(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(scroll)
                        .padding(start = side, end = side, top = 4.dp, bottom = bottom),
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    listOf(print + activity, tools).forEach { column ->
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) { column.forEach { it() } }
                    }
                }
            } else {
                val side = sidePadding(maxWidth)
                LazyColumn(
                    Modifier.fillMaxSize(),
                    state = list,
                    contentPadding = PaddingValues(start = side, end = side, top = 4.dp, bottom = bottom),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    (print + tools + activity).forEach { part -> item { part() } }
                }
            }
            add(Modifier.align(Alignment.BottomEnd).padding(16.dp))
        }
    }

    if (showHelp) OtherAppsSheet { showHelp = false }
}

/** The way to Paper saved, with the number of pages from the first one on. */
@Composable
private fun Leaf(pages: Int, onClick: () -> Unit) = Row(
    Modifier
        .padding(start = 4.dp)
        .clip(CircleShape)
        .clickable(role = Role.Button, onClick = onClick)
        .semantics { contentDescription = if (pages == 0) "Paper saved" else "${number(pages)} ${if (pages == 1) "page" else "pages"} saved" }
        .heightIn(min = 48.dp)
        .widthIn(min = 48.dp)
        .padding(horizontal = 12.dp),
    verticalAlignment = Alignment.CenterVertically
) {
    val green = LocalStatusColors.current.ok
    Icon(Icons.Outlined.Eco, contentDescription = null, tint = green)
    if (pages > 0) Text(shortNumber(pages), style = MaterialTheme.typography.labelLarge, color = green, maxLines = 1, modifier = Modifier.padding(start = 4.dp).clearAndSetSemantics {})
}

/** Looks like the field it leads to: the search of My files. */
@Composable
private fun SearchField(onClick: () -> Unit) = Row(
    Modifier
        .fillMaxWidth()
        .clip(CircleShape)
        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
        .clickable(role = Role.Button, onClick = onClick)
        .heightIn(min = 52.dp)
        .padding(horizontal = 16.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically
) {
    Icon(Icons.Outlined.Search, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.width(12.dp))
    Text("Search your documents", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PrinterCard(
    printer: DiscoveredPrinter?,
    readiness: Readiness,
    detail: String?,
    rememberedName: String?,
    onChange: () -> Unit,
    markers: List<Marker> = emptyList()
) {
    val context = LocalContext.current
    val scale = LocalDensity.current.fontScale
    Panel { BoxWithConstraints {
        // Large text, and slightly larger text on a narrow card, leave no room for the status beside the name.
        val large = scale > 1.3f || (scale > 1f && maxWidth < 400.dp)
        Column {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                IconBadge(Icons.Outlined.Print, size = 48.dp)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        printer?.displayName ?: when (readiness) {
                            Readiness.SEARCHING -> rememberedName ?: "Looking for printers"
                            Readiness.OFFLINE -> "Not connected to Wi-Fi"
                            else -> "No printer selected"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = if (large) 3 else 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        printer?.subtitle
                            ?: when (readiness) {
                                Readiness.OFFLINE -> "Join the same Wi-Fi as your printer"
                                Readiness.SEARCHING -> "Searching your Wi-Fi network"
                                else -> "Choose a printer to get started"
                            },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = if (large) 3 else 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (printer != null) InkGlance(markers, Modifier.padding(top = 8.dp))
                    if (large && printer != null) StatusPill(readiness, Modifier.padding(top = 8.dp))
                }
                // Without a printer the words beside it already say it all.
                if (!large && printer != null) {
                    Spacer(Modifier.width(8.dp))
                    StatusPill(readiness)
                }
            }
            detail?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalStatusColors.current.warn,
                    modifier = Modifier.padding(start = 78.dp, end = 16.dp, bottom = 8.dp)
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            FlowRow(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                if (readiness == Readiness.OFFLINE) {
                    TextButton(onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) } }) {
                        Text("Wi-Fi settings")
                    }
                    Spacer(Modifier.weight(1f))
                } else {
                    // At large text sizes on a narrow screen the button goes below.
                    Text(
                        printer?.let { capabilities(it) } ?: "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.CenterVertically).padding(vertical = 8.dp)
                    )
                }
                TextButton(onClick = onChange) { Text(if (printer == null) "Find printers" else "Change printer", maxLines = 1) }
            }
        }
    } }
}

/** "Colour · Two-sided · PDF" from what the printer advertised. */
private fun capabilities(p: DiscoveredPrinter): String = buildList {
    when (p.color) {
        true -> add("Colour")
        false -> add("Black & white")
        null -> {}
    }
    if (p.duplex == true) add("Two-sided")
    val f = p.formats.map { it.lowercase() }
    when {
        "application/pdf" in f -> add("PDF")
        f.any { it == "image/pwg-raster" || it == "image/urf" } -> add("AirPrint")
    }
}.joinToString(" · ")

/** The running job on Home, after its screen was hidden. */
@Composable
fun JobCard(job: JobState, onOpen: () -> Unit) {
    val stage = job.stage
    val done = stage as? JobStage.Done
    val ok = done?.result is PrintResult.Success
    val s = LocalStatusColors.current
    Panel(onClick = onOpen) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            when {
                done == null -> IconBadge(Icons.Outlined.Print, size = 40.dp)
                ok -> IconBadge(Icons.Filled.CheckCircle, size = 40.dp, container = s.okContainer, content = s.ok)
                else -> IconBadge(Icons.Filled.Error, size = 40.dp, container = MaterialTheme.colorScheme.errorContainer, content = MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    when {
                        done == null -> "Printing ${job.title}"
                        ok -> "Printed on ${job.printer}"
                        else -> "Couldn't print ${job.title}"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    if (done == null) JobNotifications.stageText(stage) else job.title,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                when (stage) {
                    is JobStage.Sending -> LinearProgressIndicator(
                        progress = { stage.percent / 100f },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                    )
                    is JobStage.Preparing -> LinearProgressIndicator(
                        progress = { (stage.page - 1f) / stage.of },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                    )
                    JobStage.Connecting -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                    else -> {}
                }
            }
        }
    }
}

@Composable
fun HistoryRow(e: HistoryEntry) {
    val s = LocalStatusColors.current
    Row2(
        headline = e.title,
        supporting = "${e.pages} ${if (e.pages == 1) "page" else "pages"} · ${e.printer} · " +
            if (System.currentTimeMillis() - e.time < DateUtils.MINUTE_IN_MILLIS) "Just now"
            else DateUtils.getRelativeTimeSpanString(e.time, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS),
        leading = {
            Icon(
                if (e.ok) Icons.Filled.CheckCircle else Icons.Filled.Error,
                contentDescription = if (e.ok) "Sent" else "Failed",
                tint = if (e.ok) s.ok else MaterialTheme.colorScheme.error,
                modifier = Modifier.size(22.dp)
            )
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OtherAppsSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    PrintJetSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp)) {
            Text("Print from other apps", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(16.dp))
            HelpStep("1", "Share", "In Photos, Files, Drive or WhatsApp, tap Share and choose Print with PrintJet.")
            HelpStep("2", "Print menu", "In Chrome, Gmail or Docs, open the menu and choose Print, then pick your printer.")
            Spacer(Modifier.height(16.dp))
            OutlinedButton(
                onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_PRINT_SETTINGS)) } },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Open Android print settings") }
        }
    }
}

@Composable
internal fun HelpStep(n: String, title: String, body: String) {
    Row(Modifier.padding(vertical = 8.dp)) {
        IconBadgeText(n)
        Spacer(Modifier.width(14.dp))
        Column {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun IconBadgeText(text: String) {
    Box(
        Modifier
            .size(28.dp)
            .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
    }
}

@Composable
private fun UpdateCard(info: UpdateInfo) {
    val context = LocalContext.current
    val step by UpdateInstall.step.collectAsState()
    /** Android's switch for installs was opened: go on when the user comes back with it on. */
    var allowing by rememberSaveable { mutableStateOf(false) }
    LifecycleResumeEffect(allowing) {
        if (allowing && UpdateChecker.canInstall(context)) {
            allowing = false
            UpdateInstall.start(context, info)
        }
        onPauseOrDispose {}
    }
    Panel {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.Top) {
            IconBadge(Icons.Outlined.SystemUpdate, size = 40.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("Update available · ${info.versionName}", style = MaterialTheme.typography.titleSmall)
                Text(
                    "PrintJet installs updates by itself when you're not using it. Tap Update to install now. PrintJet closes for that; open it again afterwards.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 4.dp)
                )
                Text(
                    info.notes.ifBlank { "A newer version of PrintJet is ready." },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                when (val now = step) {
                    UpdateStep.Installing -> "Downloaded. Android is installing it now, which can take a minute. PrintJet closes when it's done; then open it again."
                    UpdateStep.Asking -> "Android asks whether to install the update. If you don't see its question, tap Update."
                    is UpdateStep.Failed -> now.why
                    else -> if (allowing) "Allow PrintJet to install apps on the screen that opened. The update starts when you come back." else null
                }?.let {
                    Text(
                        it, style = MaterialTheme.typography.bodySmall,
                        color = if (step is UpdateStep.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(top = 6.dp).semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }
                Spacer(Modifier.height(10.dp))
                FilledTonalButton(
                    onClick = {
                        allowing = !UpdateChecker.canInstall(context)
                        if (allowing) runCatching { UpdateChecker.openInstallPermission(context) } else UpdateInstall.start(context, info)
                    },
                    enabled = step !is UpdateStep.Downloading && step != UpdateStep.Installing
                ) {
                    when (val now = step) {
                        is UpdateStep.Downloading -> Text("Downloading ${now.percent}%")
                        UpdateStep.Installing -> {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("Installing…")
                        }
                        else -> Text("Update")
                    }
                }
            }
        }
    }
}
