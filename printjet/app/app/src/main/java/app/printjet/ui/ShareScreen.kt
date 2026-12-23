package app.printjet.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.RemoteException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FolderCopy
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.printjet.compress.Level
import app.printjet.convert.Format
import app.printjet.files.Kind
import app.printjet.share.MadeFiles
import app.printjet.share.Recent
import app.printjet.share.Recents
import app.printjet.share.ShareApp
import app.printjet.share.ShareApps
import app.printjet.share.ShareItem
import app.printjet.share.ShareModel
import app.printjet.share.ShareOptions
import app.printjet.share.ShareRules
import app.printjet.share.ShareTarget
import app.printjet.share.SizeGuess
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One or several documents, in the form they should have, and then where they go. Once they are there it closes. */
@Composable
fun ShareScreen(model: ShareModel, host: ToolHost) {
    val context = LocalContext.current
    val rules by model.rules.collectAsState()
    val options by model.options.collectAsState()
    val work by model.work.collectAsState()
    val message by model.message.collectAsState()
    val made by model.made.collectAsState()
    val locked by model.locked.collectAsState()
    val guess by model.guess.collectAsState()
    var askPassword by rememberSaveable { mutableStateOf(false) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }

    val saver = rememberLauncherForActivityResult(CreateFile, model::saveTo)
    // Only on Android 9 and older.
    var afterLeave by rememberSaveable { mutableStateOf<ShareTarget?>(null) }
    var named by remember { mutableStateOf<String?>(null) }
    val leave = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        val target = afterLeave
        afterLeave = null
        if (ok && target != null) model.start(target, name = named) else if (!ok) model.say("PrintJet needs the storage permission to save there. Allow it, or choose an app.")
    }

    /** [name] is what the user called the pictures of one document. */
    fun start(target: ShareTarget, app: ComponentName? = null, name: String? = null) {
        val several = rules.several(model.options.value)
        val shelf = target == ShareTarget.GALLERY || target == ShareTarget.SAVE && several
        if (target == ShareTarget.SAVE && several && rules.items.size == 1 && name == null) naming = true
        else if (shelf && Build.VERSION.SDK_INT < 29 && ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            afterLeave = target
            named = name
            leave.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else model.start(target, app, name)
    }

    LaunchedEffect(made) {
        val files = made ?: return@LaunchedEffect
        model.taken()
        try {
            when (files.target) {
                ShareTarget.SAVE -> saver.launch(files.files.single())
                ShareTarget.PRINT -> {
                    host.printCopy(files.files.single()) { model.done(files) }
                    model.sent(files)
                }
                else -> {
                    context.startActivity(intentFor(context, files, model))
                    model.sent(files)
                }
            }
        } catch (e: ActivityNotFoundException) {
            model.say("That app can't take these files. Choose another one.")
        } catch (e: SecurityException) {
            model.say("That app can't take these files. Choose another one.")
        } catch (e: RuntimeException) {
            // The addresses of very many files are more than Android hands over at once.
            if (e.cause !is RemoteException) throw e
            model.say("These are too many files for Android to hand over. Turn on Create ZIP archive to send them as one.")
        }
    }

    LaunchedEffect(model, host) { model.finished.collect { if (it) host.back() } }

    // Nothing to ask about any more, such as a private document after Android closed PrintJet: not over the next files either.
    val gone = rules.items.isEmpty() && work == null
    LaunchedEffect(gone) { if (gone) { askPassword = false; choosing = false } }

    val choose = rememberFilePicker(Kind.entries.toSet(), several = true) { model.open(it, null) }

    ToolScaffold("Share", host.back, work != null) {
        val ready = rules.items.isNotEmpty() && work == null
        ToolBody(Modifier.weight(1f)) {
            if (rules.items.isNotEmpty()) {
                What(rules.items)
                Formats(rules, options, ready) { model.set(options.copy(format = it)) }
                Panel {
                    SwitchLine(Icons.Outlined.FolderZip, "Create ZIP archive", if (rules.items.size > 1) "All in one file" else null, options.zip, ready) { model.set(options.copy(zip = it)) }
                    RowDivider()
                    SwitchLine(
                        Icons.Outlined.Compress, "Compress",
                        when {
                            !rules.canCompress(options) -> if (rules.tooBig) "As a PDF only up to 200 MB" else "PDFs and pictures only"
                            else -> sizes(guess, options.level)
                        },
                        options.compress, ready && rules.canCompress(options)
                    ) { model.set(options.copy(compress = it)) }
                    if (options.compress) Levels(options, guess, ready) { model.set(options.copy(level = it)) }
                    RowDivider()
                    SwitchLine(
                        Icons.Outlined.Lock, "Set password",
                        when {
                            options.password != null -> if (options.zip) "The ZIP opens only with it" else "The PDF opens only with it"
                            rules.opened(options) -> "New file has no password"
                            !rules.canLock(options) -> if (rules.mixed) "With other files only for a ZIP" else "For a PDF or a ZIP"
                            else -> null
                        },
                        options.password != null, ready && rules.canLock(options)
                    ) { if (it) askPassword = true else model.set(options.copy(password = null)) }
                }
                RecentTargets(rules, options, ready) { if (model.repeat(it)) start(it.target, it.app) }
            } else if (work == null) {
                EmptyState(Icons.Outlined.Share, "Share", "Send files to other apps, save them or print them, in the format you need.", Modifier.fillMaxWidth()) {
                    Button(onClick = choose) { Text("Choose files") }
                }
            }
        }
        // Not in the part that scrolls: it has to be seen from the recent targets at its end too.
        message?.let {
            Box(Modifier.centredColumn().padding(horizontal = 16.dp, vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
                MessageCard(it) { model.say(null) }
            }
        }
        val now = work
        if (now != null) ToolFooter("${now.label}…", now.progress?.let { "${(it * 100).toInt()} %" }) {
            TextButton(onClick = { if (rules.items.isEmpty()) host.back() else model.cancel() }) { Text("Cancel") }
        } else if (rules.items.isNotEmpty()) ToolFooter(rules.what(options), if (rules.items.size > 1) "${rules.items.size} documents" else null) {
            OutlinedButton(onClick = { start(ShareTarget.PRINT) }, enabled = rules.canPrint) {
                Icon(Icons.Outlined.Print, contentDescription = "Print", modifier = Modifier.size(18.dp))
            }
            Button(onClick = { choosing = true }) { Text(if (rules.several(options)) "Send files" else "Send file") }
        }
    }

    if (askPassword && rules.items.isNotEmpty()) SetPasswordDialog(
        isSet = false,
        onSet = { askPassword = false; model.set(options.copy(password = it)) },
        onDismiss = { askPassword = false },
        hint = if (options.zip) "The ZIP opens only with it. Keep it somewhere safe." else "The PDF opens only with it. Keep it somewhere safe."
    )
    if (naming && rules.items.isNotEmpty()) NameDialog(rules.items[0].title, onDismiss = { naming = false }) { naming = false; start(ShareTarget.SAVE, name = it) }
    if (choosing && rules.items.isNotEmpty()) Targets(
        rules, options, onDismiss = { choosing = false },
        onTarget = { choosing = false; start(it) },
        onApp = { choosing = false; start(ShareTarget.APP, it.component) }
    )
    locked?.let { UnlockDialog(it, true, "Cancel", model::unlock) { model.unlock(null) } }
}

/** Android's file picker, for a file of any type; it lets the user change the name. */
private object CreateFile : ActivityResultContract<File, Uri?>() {
    override fun createIntent(context: Context, input: File): Intent =
        ActivityResultContracts.CreateDocument(Kind.mime(input.extension)).createIntent(context, input.name)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? = ActivityResultContracts.CreateDocument("*/*").parseResult(resultCode, intent)
}

private fun intentFor(context: Context, made: MadeFiles, model: ShareModel): Intent {
    val send = ShareApps.intent(context, made.files, made.subject, made.app)
    return if (made.app != null) send else ShareApps.chooser(context, send, made.files, made.pages, made.what, model.docs)
}

/** "1.2 MB → about 600 KB", with [level]. */
private fun sizes(guess: SizeGuess?, level: Level): String {
    if (guess == null) return "Working out the size…"
    val now = ShareRules.size(guess.now)
    return guess.then?.get(level)?.let { "$now → about ${ShareRules.size(it)}" } ?: "$now now"
}

@Composable
private fun What(items: List<ShareItem>) = Panel {
    val one = items.singleOrNull()
    val size = ShareRules.size(items.sumOf { it.size })
    Row2(
        one?.title ?: "${items.size} documents",
        if (one != null) listOfNotNull(one.extension.uppercase().ifEmpty { null }, if (one.pages == 1) "1 page" else "${one.pages} pages".takeIf { one.pages > 1 }, size).joinToString(" · ")
        else "$size · ${items.joinToString(", ") { it.title }}",
        leading = {
            IconBadge(
                when {
                    one == null -> Icons.Outlined.FolderCopy
                    one.kind == Kind.PDF -> Icons.Outlined.PictureAsPdf
                    one.kind == Kind.PICTURE -> Icons.Outlined.Image
                    else -> Icons.AutoMirrored.Outlined.InsertDriveFile
                }
            )
        }
    )
}

/** Documents choose among all formats; another single file has its own, and what it can be converted to. */
@Composable
private fun Formats(rules: ShareRules, o: ShareOptions, enabled: Boolean, onFormat: (Format?) -> Unit) {
    val allowed = rules.allowed(o)
    val (own, others) = if (rules.documents || rules.mixed) rules.all to emptyList() else rules.all.partition { it == null }
    for ((title, some) in listOf("Format" to own, "Convert to" to others)) if (some.isNotEmpty()) Column {
        SectionHeader(title)
        Chips(some, o.format, rules::label, { enabled && it in allowed }, onFormat)
        if (rules.mixed) Hint("For PDFs and pictures. The other files are sent as they are.")
    }
}

/** One choice among chips, as many in a row as fit. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Chips(all: List<T>, chosen: T, label: (T) -> String, enabled: (T) -> Boolean, onChoose: (T) -> Unit) =
    FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (one in all) FilterChip(one == chosen, { onChoose(one) }, { Text(label(one)) }, Modifier.semantics { role = Role.RadioButton }, enabled = enabled(one))
    }

/** A switch with its icon and name; the whole line can be tapped. */
@Composable
private fun SwitchLine(icon: ImageVector, title: String, note: String?, on: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier
        .fillMaxWidth()
        .toggleable(on, enabled, Role.Switch, onChange)
        .heightIn(min = 60.dp)
        .padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp)
        .alpha(if (enabled) 1f else 0.6f),
    verticalAlignment = Alignment.CenterVertically
) {
    Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
    Spacer(Modifier.width(16.dp))
    Column(Modifier.weight(1f)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
    Spacer(Modifier.width(12.dp))
    Switch(checked = on, onCheckedChange = null, enabled = enabled)
}

@Composable
private fun Levels(o: ShareOptions, guess: SizeGuess?, enabled: Boolean, onLevel: (Level) -> Unit) =
    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        fun saved(level: Level) = guess?.saved(level)?.let { if (it > 0) "$it % smaller" else "Not smaller" }
        // Large letters don't fit into three equal parts.
        if (LocalDensity.current.fontScale > 1.3f) Chips(Level.entries, o.level, { listOfNotNull(it.title, saved(it)).joinToString(" · ") }, { enabled }, onLevel)
        else {
            Segments(Level.entries.map { it to it.title }, o.level, Modifier.fillMaxWidth(), width = null, enabled = enabled, onSelect = onLevel)
            if (guess?.then != null) Row(Modifier.fillMaxWidth()) {
                for (level in Level.entries) Text(
                    saved(level).orEmpty(), Modifier.weight(1f).semantics { contentDescription = "${level.title}: ${saved(level)}" },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center
                )
            }
        }
        Text(
            "The more it is compressed, the lower the quality.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

/**
 * What [load] gives, off the main thread, again for new [keys]. It is set on the main thread: in
 * the middle of measuring a list a new value from another one can get lost (the tests resume there).
 */
@Composable
private fun <T> loaded(first: T, vararg keys: Any?, load: () -> T): State<T> = produceState(first, *keys) {
    withContext(Dispatchers.Main.immediate) { value = withContext(Dispatchers.IO) { load() } }
}

/** Something shared before as it would be now: [what] is the form that these files would have. */
private data class Again(val recent: Recent, val what: String, val app: ShareApp?)

/** Where files went before, and in what form: once more with these files, with one tap. */
@Composable
private fun RecentTargets(rules: ShareRules, o: ShareOptions, enabled: Boolean, onRecent: (Recent) -> Unit) {
    val context = LocalContext.current
    var shown by remember { mutableStateOf(Recents.shown(context)) }
    var back by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { back++ }
    // Those that go with what is set; the list comes a moment after a change, so a tap checks again.
    val recent by loaded(emptyList<Again>(), rules, o, enabled, back) {
        Recents.all(context).mapNotNull { r ->
            val with = rules.again(r, o) ?: return@mapNotNull null
            val what = rules.what(with, r.target)
            if (r.app == null) Again(r, what, null)
            else ShareApps.find(context, rules.type(with), rules.several(with)).firstOrNull { it.component == r.app }?.let { Again(r, what, it) }
        }.distinctBy { Triple(it.what, it.recent.target, it.recent.app) }
    }
    if (recent.isEmpty()) return
    Column {
        SectionHeader("Recently shared") {
            TextButton(onClick = { shown = !shown; Recents.show(context, shown) }) { Text(if (shown) "Hide" else "Show") }
        }
        if (shown) Panel {
            recent.forEachIndexed { i, (r, what, app) ->
                if (i > 0) RowDivider()
                val (icon, name) = placeOf(r.target)
                // The place first: with large letters the end of a line is cut.
                Row2(app?.label ?: name, what, leading = { if (app != null) AppIcon(app) else IconBadge(icon) }, onClick = if (enabled) ({ onRecent(r) }) else null)
            }
        }
    }
}

private fun placeOf(target: ShareTarget): Pair<ImageVector, String> = when (target) {
    ShareTarget.SAVE -> Icons.Outlined.FileDownload to "Save to…"
    ShareTarget.GALLERY -> Icons.Outlined.Image to "Save to Gallery"
    ShareTarget.PRINT -> Icons.Outlined.Print to "Print"
    ShareTarget.COPY -> Icons.Outlined.ContentCopy to "Copy"
    ShareTarget.APP -> Icons.Outlined.Android to "App"
    ShareTarget.MORE -> Icons.Outlined.MoreHoriz to "More"
}

@Composable
private fun AppIcon(app: ShareApp) {
    if (app.icon == null) IconBadge(Icons.Outlined.Android)
    else Image(remember(app) { app.icon.asImageBitmap() }, contentDescription = null, modifier = Modifier.size(40.dp))
}

/** Where the files go: places on the phone and the printer first, then the apps that take them. */
@Composable
private fun Targets(rules: ShareRules, o: ShareOptions, onDismiss: () -> Unit, onTarget: (ShareTarget) -> Unit, onApp: (ShareApp) -> Unit) = PrintJetSheet(onDismiss) {
    val context = LocalContext.current
    val several = rules.several(o)
    val apps by loaded<List<ShareApp>?>(null, rules, o) { ShareApps.find(context, rules.type(o), several) }
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Text("Send ${rules.whatAll(o)} to", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp).semantics { heading() })
            Place(ShareTarget.SAVE, if (several) "Downloads" else "Phone or Drive", onTarget)
            if (rules.canGoToGallery(o)) Place(ShareTarget.GALLERY, null, onTarget)
            if (rules.canPrint) Place(ShareTarget.PRINT, null, onTarget)
            if (rules.canCopy(o)) Place(ShareTarget.COPY, null, onTarget)
        }
        val all = apps
        if (all == null) item { Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.Center) { CircularProgressIndicator() } }
        else items(all, key = { it.component.flattenToString() }) { Row2(it.label, leading = { AppIcon(it) }, onClick = { onApp(it) }) }
        item { Place(ShareTarget.MORE, "Android's share menu", onTarget) }
    }
}

@Composable
private fun Place(target: ShareTarget, note: String?, onTarget: (ShareTarget) -> Unit) {
    val (icon, name) = placeOf(target)
    Row2(name, note, leading = { IconBadge(icon) }, onClick = { onTarget(target) })
}

/** One document that becomes several pictures: Android's file picker can name only one file. */
@Composable
private fun NameDialog(title: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember { mutableStateOf(title) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Name the pictures") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
                Hint("Each page is a picture with its number after the name. They go to Downloads.")
            }
        },
        confirmButton = { TextButton(onClick = { onSave(name) }, enabled = name.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
