package app.printjet.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Autorenew
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.printjet.AppModel
import app.printjet.BuildConfig
import app.printjet.UpdateChecker
import app.printjet.UpdateNotifications
import app.printjet.ai.Claude
import app.printjet.eco.EcoScreen
import app.printjet.eco.EcoSettings
import app.printjet.eco.PaperTipModel
import app.printjet.eco.PaperTipScreen

/** The Activity tab: every job sent from the app, newest first, grouped by day. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivityScreen(model: AppModel) {
    val history by model.history.collectAsState()
    var confirmClear by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("Activity") },
            actions = {
                if (history.isNotEmpty()) {
                    IconButton(onClick = { confirmClear = true }) { Icon(Icons.Outlined.DeleteOutline, contentDescription = "Clear activity") }
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
        )
        if (history.isEmpty()) {
            EmptyState(
                Icons.Outlined.History,
                "No print jobs yet",
                "Jobs you print from PrintJet are listed here, with whether the printer accepted them.",
                Modifier.fillMaxWidth()
            )
        } else {
            val groups = history.groupBy { e ->
                when {
                    DateUtils.isToday(e.time) -> "Today"
                    DateUtils.isToday(e.time + DateUtils.DAY_IN_MILLIS) -> "Yesterday"
                    else -> "Earlier"
                }
            }
            WithSidePadding { side -> LazyColumn(contentPadding = PaddingValues(horizontal = side, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                groups.forEach { (label, entries) ->
                    item { SectionHeader(label) }
                    item {
                        Panel {
                            entries.forEachIndexed { i, e ->
                                if (i > 0) RowDivider()
                                HistoryRow(e)
                            }
                        }
                    }
                }
            } }
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear activity?") },
            text = { Text("This removes the list of past jobs from this phone. It doesn't affect the printer.") },
            confirmButton = { TextButton(onClick = { model.clearHistory(); confirmClear = false }) { Text("Clear") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } }
        )
    }
}

/** Paper saved over Settings, and the paper tip over that. */
@Composable
private fun EcoPages(page: HomePage, onPage: (HomePage?) -> Unit) {
    val context = LocalContext.current
    val back = { onPage(if (page == HomePage.PAPER) HomePage.ECO else null) }
    BackHandler(onBack = back)
    if (page == HomePage.PAPER) PaperTipScreen(viewModel(), back)
    else EcoScreen(back, onPaper = if (PaperTipModel.on(context)) ({ onPage(HomePage.PAPER) }) else null)
}

/** Whether a new version is announced with a notification; tapping turns that on, or opens Android's switch for it. */
@Composable
private fun UpdateNotificationsRow(model: AppModel) {
    val context = LocalContext.current
    var on by remember { mutableStateOf(UpdateNotifications.enabled(context)) }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { on = UpdateNotifications.enabled(context) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { on = UpdateNotifications.enabled(context) }
    Row2(
        "Notify me about new versions",
        if (on) "On. PrintJet tells you when a new version is ready or installed." else "Off. Tap to turn on.",
        leading = { SettingIcon(Icons.Outlined.Notifications) },
        onClick = {
            if (Build.VERSION.SDK_INT >= 33 && !on && !model.notificationsAsked) {
                model.notificationsAsked = true
                permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                runCatching { settings.launch(UpdateNotifications.settings(context)) }
            }
        }
    )
}

/** The Settings tab: print service, demo printers, appearance, updates and about. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    model: AppModel,
    /** Paper saved, which opens from here as well as from Home, or the paper tip. */
    page: HomePage? = null,
    onPage: (HomePage?) -> Unit = {}
) {
    val list = rememberLazyListState()
    if (page != null) return EcoPages(page, onPage)
    var signing by rememberSaveable { mutableStateOf(false) }
    if (signing) return SignaturesPage { signing = false }

    val context = LocalContext.current
    val demo by model.demo.collectAsState()
    val appearance by model.appearance.collectAsState()
    val updateNote by model.updateNote.collectAsState()
    val serviceOn = remember { printServiceEnabled(context) }
    var autoUpdate by remember { mutableStateOf(UpdateChecker.autoUpdate(context)) }
    val lastUpdate = remember { UpdateChecker.lastResult(context) }
    fun open(intent: Intent) = runCatching { context.startActivity(intent) }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("Settings") },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
        )
        WithSidePadding { side -> LazyColumn(state = list, contentPadding = PaddingValues(horizontal = side, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { SectionHeader("Printing") }
            item {
                Panel {
                    Row2(
                        "Print from other apps",
                        when (serviceOn) {
                            true -> "On. PrintJet appears in the Print menu of Chrome, Gmail and Drive."
                            false -> "Off. Tap to turn PrintJet on in Android's print settings."
                            null -> "Manage PrintJet in Android's print settings."
                        },
                        leading = { SettingIcon(Icons.Outlined.Print) },
                        onClick = { open(Intent(Settings.ACTION_PRINT_SETTINGS)) }
                    ) { Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                    RowDivider()
                    Row2(
                        "Demo printers",
                        "Show sample printers to try the app without one. Nothing is sent.",
                        leading = { SettingIcon(Icons.Outlined.Science) },
                        onClick = { model.setDemo(!demo) }
                    ) { Switch(checked = demo, onCheckedChange = { model.setDemo(it) }) }
                }
            }
            item { SectionHeader("Appearance") }
            item { AppearancePanel(appearance, onChange = model::setAppearance) }
            item { SectionHeader("Documents") }
            item { FileSettings() }
            item { PdfAppSetting() }
            item { QualitySettings() }
            item { TextSettings() }
            item { SignSettings(onOpen = { signing = true }) }
            item { EcoSettings(onOpen = { onPage(HomePage.ECO) }) }
            item { SectionHeader("PIN") }
            item { LockSettings() }
            item { SectionHeader("App") }
            item {
                Panel {
                    if (Claude.available) Row2(
                        "Updates",
                        "This version has AI in it. Newer ones are sent to you, not installed from the website.",
                        leading = { SettingIcon(Icons.Outlined.SystemUpdate) }
                    ) else {
                        Row2(
                            "Check for updates",
                            updateNote ?: "PrintJet updates itself from its website.",
                            leading = { SettingIcon(Icons.Outlined.SystemUpdate) },
                            onClick = { model.checkForUpdates(manual = true) }
                        )
                        RowDivider()
                        Row2(
                            "Install updates automatically",
                            if (autoUpdate) lastUpdate ?: "Checks every few hours and installs when PrintJet isn't open."
                            else "Off. New versions wait until you tap Update on Home.",
                            leading = { SettingIcon(Icons.Outlined.Autorenew) },
                            onClick = { autoUpdate = !autoUpdate; UpdateChecker.setAutoUpdate(context, autoUpdate) }
                        ) {
                            Switch(checked = autoUpdate, onCheckedChange = { autoUpdate = it; UpdateChecker.setAutoUpdate(context, it) })
                        }
                        RowDivider()
                        UpdateNotificationsRow(model)
                    }
                    RowDivider()
                    Row2(
                        "Website",
                        UpdateChecker.SITE.removePrefix("https://"),
                        leading = { SettingIcon(Icons.Outlined.Language) },
                        onClick = { open(Intent(Intent.ACTION_VIEW, Uri.parse(UpdateChecker.SITE))) }
                    ) { Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                    RowDivider()
                    Row2(
                        "Version",
                        "${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})",
                        leading = { SettingIcon(Icons.Outlined.Info) }
                    )
                }
            }
            item {
                Text(
                    privacyNote(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp)
                )
            }
        } }
    }
}

/** What leaves the phone, in this build. The tools with AI are named from the list of tools, so none can be forgotten. */
internal fun privacyNote(): String {
    val ai = Tool.entries.filter { it.ai }.map { it.title }
    return (
        if (Claude.available) "PrintJet talks only to printers on your network, to web pages you open in it and, for its AI, to Anthropic. " +
            "The AI is in ${ai.dropLast(1).joinToString()} and ${ai.last()}, and wherever a button or switch says AI. " +
            "What you use it on is sent to Anthropic, which may keep it for 30 days."
        else "PrintJet talks only to printers on your network, to web pages you open in it and to its website for updates."
        ) + " No accounts, ads or tracking."
}

@Composable
private fun SettingIcon(icon: androidx.compose.ui.graphics.vector.ImageVector) =
    Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)

/**
 * True or false when Android says whether the PrintJet print service is on; null when this
 * Android version won't say. Since Android 7, print services start enabled unless turned off.
 */
fun printServiceEnabled(context: android.content.Context): Boolean? = runCatching {
    val disabled = Settings.Secure.getString(context.contentResolver, "disabled_print_services") ?: return@runCatching true
    !disabled.contains(context.packageName)
}.getOrNull()
