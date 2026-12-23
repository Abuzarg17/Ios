package app.printjet

import android.Manifest
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import app.printjet.imports.Entry
import app.printjet.ui.AdaptiveBox
import app.printjet.ui.FileDropArea
import app.printjet.ui.KeyShortcuts
import app.printjet.ui.ProvideWindowLayout
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.TextUnit
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import androidx.compose.ui.unit.dp
import app.printjet.camera.CameraModel
import app.printjet.convert.Conversions
import app.printjet.files.FilesModel
import app.printjet.files.Kind
import app.printjet.lock.Locks
import app.printjet.lock.hidePrivateNames
import app.printjet.measure.MeasureModel
import app.printjet.office.OfficeFile
import app.printjet.passport.PassportScreen
import app.printjet.remind.Reminders
import app.printjet.ui.ActivityScreen
import app.printjet.ui.AppLock
import app.printjet.ui.BackLayer
import app.printjet.ui.BinNotes
import app.printjet.ui.BinQuestion
import app.printjet.ui.ConvertNotice
import app.printjet.ui.DocOpened
import app.printjet.ui.FilesScreen
import app.printjet.ui.ForgetPins
import app.printjet.ui.HomePage
import app.printjet.ui.HomeScreen
import app.printjet.ui.ImportScreen
import app.printjet.ui.JobScreen
import app.printjet.ui.OffScreen
import app.printjet.ui.PrintJetTheme
import app.printjet.ui.PrintLock
import app.printjet.ui.PrintScreen
import app.printjet.ui.PrinterPickerSheet
import app.printjet.ui.PrintersScreen
import app.printjet.ui.RecentDocs
import app.printjet.ui.SettingsScreen
import app.printjet.ui.StraysNote
import app.printjet.ui.Tool
import app.printjet.ui.ToolScreens
import app.printjet.ui.findActivity
import app.printjet.ui.rememberBacksActions
import app.printjet.ui.rememberFilePicker
import app.printjet.ui.rememberHost
import app.printjet.ui.rememberTools
import app.printjet.ui.rememberUnlock
import app.printjet.word.HtmlPdf
import app.printjet.sign.SignatureStore
import app.printjet.text.BackgroundReading
import app.printjet.word.WordFile
import app.printjet.zip.ZipModel

/** This run of PrintJet has cleared up after the last one. */
private var cleaned = false

class MainActivity : ComponentActivity() {

    private val model: AppModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Settings → Appearance, read from disk with the model: the first frame is already in
        // the chosen theme. Android 12+ keeps the light/dark choice for the launch screen; it's
        // set again in case it was lost (no change, no configuration change).
        val appearance = model.appearance.value
        AppearanceStore.applyNightMode(this, appearance.mode)
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val dark = appearance.isDark(night)
        systemBars(dark, getColor(if (dark) R.color.window_dark else R.color.window_light))
        // Share → PrintJet, or "Open with" on a PDF. Only on first launch, not after rotation.
        if (savedInstanceState == null) {
            MeasureModel.clearOld(this, taskId)
            if (!cleaned) ZipModel.clearOld(this)
            cleaned = true
            if (!model.openIntent(intent)) model.startedWith(intent) else model.isOnlyForImport = Entry.of(intent) != Entry.PRINT
        }
        UpdateWorker.schedule(this)
        lifecycleScope.launch(Dispatchers.IO) { OfficeFile.tidy(applicationContext) }
        lifecycleScope.launch(Dispatchers.IO) { SignatureStore.cleanUp(applicationContext) }
        setContent {
            PrintJetRoot(model, onTheme = { d, background -> systemBars(d, background) })
        }
    }

    // Ctrl+P on a keyboard (a Fold in a keyboard case, DeX): Print on the print screen, when it
    // is on top and Print would do something; otherwise the key is left to Android.
    override fun onKeyShortcut(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_P && event.isCtrlPressed && model.document.value is DocState.Ready &&
            KeyShortcuts.print?.invoke() == true
        ) return true
        return super.onKeyShortcut(keyCode, event)
    }

    // The volume keys take a photo while PrintJet's camera is open, and don't change the volume.
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val photo = KeyShortcuts.photo.takeIf { isVolume(keyCode) } ?: return super.onKeyDown(keyCode, event)
        if (event.repeatCount == 0) photo()
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean = KeyShortcuts.photo != null && isVolume(keyCode) || super.onKeyUp(keyCode, event)

    private fun isVolume(key: Int) = key == KeyEvent.KEYCODE_VOLUME_UP || key == KeyEvent.KEYCODE_VOLUME_DOWN

    // Coming back from the camera, the file picker or the share sheet asks for no app PIN.
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        super.startActivityForResult(intent, requestCode, options)
        if (requestCode >= 0 || intent.action == Intent.ACTION_CHOOSER) Locks.of(this).onOwnScreen()
    }

    override fun startIntentSenderForResult(intent: IntentSender, requestCode: Int, fillInIntent: Intent?, flagsMask: Int, flagsValues: Int, extraFlags: Int, options: Bundle?) {
        super.startIntentSenderForResult(intent, requestCode, fillInIntent, flagsMask, flagsValues, extraFlags, options)
        Locks.of(this).onOwnScreen()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        model.isOnlyForImport = false
        model.openIntent(intent)
    }

    // Scan whenever the app comes to the foreground, e.g. after joining Wi-Fi in Settings.
    override fun onStart() {
        super.onStart()
        UpdateChecker.foreground = true
        if (!model.demo.value) model.discovery.start()
        model.refreshStatus()
    }

    override fun onStop() {
        super.onStop()
        UpdateChecker.foreground = false
        model.discovery.stop()
        BackgroundReading.wake(this)
    }
}

// enableEdgeToEdge()'s own scrims behind three-button navigation (Android 8-9, and 10+ when the
// system asks for contrast).
private val LIGHT_SCRIM = android.graphics.Color.argb(0xe6, 0xFF, 0xFF, 0xFF)
private val DARK_SCRIM = android.graphics.Color.argb(0x80, 0x1b, 0x1b, 0x1b)

/**
 * Edge to edge, with dark or light status and navigation bar icons for the app's own theme
 * (not the phone's), and the window behind the content in its background colour.
 */
internal fun ComponentActivity.systemBars(dark: Boolean, background: Int) {
    enableEdgeToEdge(
        statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { dark },
        navigationBarStyle = SystemBarStyle.auto(LIGHT_SCRIM, DARK_SCRIM) { dark }
    )
    window.setBackgroundDrawable(ColorDrawable(background))
}

/**
 * PrintJet in the theme chosen under Settings → Appearance: MainActivity's content. A change
 * there redraws everything at once. [onTheme] hears whether it's dark and the background
 * colour, for the system bar icons and the window behind the content.
 */
@Composable
fun PrintJetRoot(model: AppModel, checkUpdates: Boolean = true, onTheme: (dark: Boolean, background: Int) -> Unit = { _, _ -> }) {
    val appearance by model.appearance.collectAsState()
    val dark = appearance.isDark(isSystemInDarkTheme())
    PrintJetTheme(darkTheme = dark, accent = appearance.accent, wallpaper = appearance.wallpaper) {
        val background = MaterialTheme.colorScheme.background
        val latest by rememberUpdatedState(onTheme)
        DisposableEffect(dark, background) {
            latest(dark, background.toArgb())
            onDispose {}
        }
        Surface(Modifier.fillMaxSize(), color = background) {
            AppLock { PrintJetApp(model, checkUpdates) }
        }
    }
}

enum class Tab(val label: String) { HOME("Home"), FILES("Files"), PRINTERS("Printers"), ACTIVITY("Activity"), SETTINGS("Settings") }

/**
 * Five tabs with a bottom bar, or a navigation rail on a wide window (an unfolded Fold); a
 * document opens the print screen over them, and a job the job screen.
 */
@Composable
fun PrintJetApp(model: AppModel, checkUpdates: Boolean = true) {
    val doc by model.document.collectAsState()
    val job by model.job.collectAsState()
    val jobShown by model.jobShown.collectAsState()
    val start = remember { StartScreen.chosen(model.getApplication()) }
    val firstTab = if (start == StartScreen.FILES) Tab.FILES else Tab.HOME
    var tab by rememberSaveable { mutableStateOf(firstTab) }
    var homePages by rememberSaveable { mutableStateOf(emptyList<HomePage>()) }
    var settingsPage by rememberSaveable { mutableStateOf<HomePage?>(null) }
    var picking by remember { mutableStateOf(false) }
    var passport by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val tools = rememberTools()
    val own: CameraModel = viewModel()
    val library: FilesModel = viewModel()
    var searchedFromHome by remember { mutableStateOf(false) }
    val unlock = rememberUnlock()
    val scope = rememberCoroutineScope()
    val locks = remember { Locks.of(context) }
    ForgetPins(library) { tools.current != null }
    LaunchedEffect(library) { hidePrivateNames(context, library.library) }
    StraysNote(library.library)
    // A document or folder of My files, from a reminder, Home or a tool that has just made it; or the place [around] it.
    val show: (String, Boolean) -> Unit = { id, around ->
        library.library.tree[id]?.let { d ->
            Conversions.seen(context)
            unlock.open(listOf(d)) {
                passport = false
                tools.closeAll()
                model.closeDocument()
                tab = Tab.FILES
                if (around || d.isFolder) {
                    // The place shows, not what was searched for before.
                    searchedFromHome = false
                    library.search(null)
                }
                library.show(id.takeUnless { around || d.isFolder })
                if (around) library.openFolder(d.folder) else if (d.isFolder) library.openFolder(id)
                // Its reminder has been seen, also when it was open already.
                if (!around) scope.launch { Reminders.clearPassed(context, id) }
            }
        }
    }
    val host = rememberHost(tools, model, show)
    LaunchedEffect(model) {
        model.openDoc.filterNotNull().collect {
            locks.awaitUnlocked()
            // What was placed or drawn in a tool isn't thrown away for a reminder: that waits.
            if (tools.current != null) {
                Toast.makeText(context, "The document of the reminder opens when you leave this tool.", Toast.LENGTH_LONG).show()
                snapshotFlow { tools.current }.first { it == null }
            }
            // Another one may have been asked for while PrintJet was locked.
            val id = model.openDoc.value ?: return@collect
            model.openDoc.value = null
            show(id, false)
        }
    }

    // "Print side 2" on the notification of a private document: its PIN first.
    val backs = rememberBacksActions()
    LaunchedEffect(model) {
        model.side2.filterNotNull().collect {
            locks.awaitUnlocked()
            val id = model.side2.value ?: return@collect
            model.side2.value = null
            // Printed or skipped meanwhile: an old notification asks for nothing.
            if (ManualDuplex.current(context)?.jobId != id) return@collect
            // Over the print screen, which would ask for the same PIN.
            model.showJob()
            backs.print { model.showJob() }
        }
    }

    LaunchedEffect(model) {
        model.startCamera.filter { it }.collect {
            model.startCamera.value = false
            tools.open(Tool.DOC_SCAN)
        }
    }
    val shown by library.shown.collectAsState()
    // Nothing over the tabs: a question comes only then.
    val free = doc == null && tools.current == null && !passport && !(job != null && jobShown) && !locks.isAppLocked
    shown?.let { DocOpened(it, inFront = free && tab == Tab.FILES) }
    // The reminder of a folder has been seen when that opens, as with a document.
    val folder by library.folder.collectAsState()
    LaunchedEffect(folder) { folder?.let { Reminders.clearPassed(context, it) } }
    if (free && shown == null) BinQuestion()

    // Android 13+: ask to post notifications the first time Print is tapped, the moment they
    // start to matter (the job's progress once PrintJet is closed). The job starts either way.
    var waiting by remember { mutableStateOf<List<Int>?>(null) }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        waiting?.let { model.print(it) }
        waiting = null
    }
    val print: (List<Int>) -> Unit = { pages ->
        if (Build.VERSION.SDK_INT >= 33 && !model.notificationsAsked &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            model.notificationsAsked = true
            waiting = pages
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            model.print(pages)
        }
    }
    val running = job?.let { it.stage !is JobStage.Done } == true

    LaunchedEffect(checkUpdates) { if (checkUpdates) model.checkForUpdates() }

    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        model.open(uris)
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { model.open(listOf(it)) }
    }

    // A Home Screen widget button or Quick Settings tile (QuickAction.kt). Collected rather
    // than keyed on the value, so clearing it can't cancel what it started.
    LaunchedEffect(model) {
        model.quickAction.filterNotNull().collect {
            // Not over the lock screen; what was asked for last counts.
            locks.awaitUnlocked()
            val action = model.quickAction.value ?: return@collect
            model.quickAction.value = null
            // A widget or tile asks for something else: leave the passport maker and the tools (a
            // scan or copy carries on), so Back from the print screen doesn't land in them. One
            // with work that isn't saved stays, and Back comes to that.
            passport = false
            tools.makeRoom()
            when (action) {
                QuickAction.PHOTOS -> photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                QuickAction.DOCUMENTS -> files.launch(arrayOf("application/pdf", "image/*", *WordFile.pickerTypes))
                QuickAction.TEST_PAGE -> model.openTestPage()
                // PrintJet's own Scan screen. It sits under the print screen, so a document that
                // was open is closed first, as for a link shared to PrintJet.
                QuickAction.SCAN -> {
                    model.closeDocument()
                    tools.open(Tool.SCAN)
                }
            }
        }
    }

    // The search that began on Home ends there: when it is over and nothing found is open.
    val search by library.search.collectAsState()
    LaunchedEffect(search) {
        if (search == null && searchedFromHome) {
            searchedFromHome = false
            if (tab == Tab.FILES && library.shown.value == null && library.folder.value == null) tab = Tab.HOME
        }
    }

    // Whether something lies over the print screen, the tools, the passport maker and the tabs:
    // only the screen on top hears Back (BackLayer), first what it shows, then the screen itself.
    val overPrint = job != null && jobShown || backs.isAsking
    val overTools = doc != null || overPrint
    // PrintJet's camera can also be opened from Settings, with no tool.
    val overPassport = tools.current != null || own.isOver(null) || overTools
    val overTabs = passport || overPassport
    BackHandler(enabled = tab != Tab.HOME) { tab = Tab.HOME }

    // An open document has the whole window, with its own tools at the bottom.
    val shownDoc by library.shown.collectAsState()
    val docs by library.library.docs.collectAsState()
    val reading = tab == Tab.FILES && docs.any { it.id == shownDoc }

    // A tab opens at its own screen: what lay over Home or Settings is closed.
    val choose = { t: Tab ->
        tab = t
        homePages = emptyList()
        settingsPage = null
        searchedFromHome = false
    }

    // The "PrintJet … is ready" notification: Home, where the update card is. A document, a job or
    // a tool that is open stays on top; the card is there after Back.
    LaunchedEffect(model) {
        model.showUpdate.filter { it }.collect {
            locks.awaitUnlocked()
            // Something else may have been asked for while PrintJet was locked.
            if (!model.showUpdate.value) return@collect
            model.showUpdate.value = false
            if (tools.current != null) Toast.makeText(context, "The new version is on Home when you leave this tool.", Toast.LENGTH_LONG).show()
            passport = false
            choose(Tab.HOME)
            if (checkUpdates) model.checkForUpdates()
        }
    }

    // The window's size and folds decide the layout (WindowLayout): a navigation rail from
    // 600 dp wide (the Fold's inner screen), the bottom bar below it (phones, the cover screen).
    AdaptiveBox(Modifier.fillMaxSize()) { layout ->
      ProvideWindowLayout(layout) {
        // Movable: folding or unfolding swaps the bottom bar for the rail, and the tab keeps its
        // scroll position and state across that.
        val tabContent = remember {
          movableContentOf {
            when (tab) {
                // Files dragged from another app (split screen, pop-up window) open from Home.
                Tab.HOME -> FileDropArea(model, Modifier.fillMaxSize(), enabled = doc == null && !passport && tools.current == null) {
                    HomeScreen(
                        model,
                        onPhotos = { photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                        onDocument = { files.launch(arrayOf("application/pdf", "image/*", *WordFile.pickerTypes)) },
                        onPrinters = { tab = Tab.PRINTERS },
                        onActivity = { tab = Tab.ACTIVITY },
                        onJob = { model.showJob() },
                        onPassport = { passport = true },
                        onWord = rememberFilePicker(setOf(Kind.WORD)) { model.open(it) },
                        onSearch = { library.show(null); library.openFolder(null); library.search(""); searchedFromHome = true; tab = Tab.FILES },
                        onFiles = { tab = Tab.FILES },
                        host = host,
                        recent = { RecentDocs(library, host, onAll = { tab = Tab.FILES }) },
                        pages = homePages,
                        onPages = { homePages = it }
                    )
                }
                Tab.FILES -> FilesScreen(library, host)
                Tab.PRINTERS -> PrintersScreen(model)
                Tab.ACTIVITY -> ActivityScreen(model)
                Tab.SETTINGS -> SettingsScreen(model, settingsPage, { settingsPage = it })
            }
          }
        }
        if (layout.rail) {
            Row(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                if (!reading) NavigationRail(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Spacer(Modifier.weight(1f))
                    Tab.entries.forEach { t ->
                        NavigationRailItem(
                            selected = tab == t,
                            onClick = { choose(t) },
                            icon = { Icon(if (tab == t) t.filledIcon() else t.outlinedIcon(), contentDescription = null) },
                            label = { Text(t.label, maxLines = 1, softWrap = false) }
                        )
                    }
                    Spacer(Modifier.weight(1f))
                }
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom + if (reading) WindowInsetsSides.Horizontal else WindowInsetsSides.End))
                ) { BackLayer(overTabs) { tabContent() } }
            }
        } else Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.statusBars,
            bottomBar = {
                if (!reading) NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow, tonalElevation = 0.dp) {
                    Tab.entries.forEach { t ->
                        NavigationBarItem(
                            selected = tab == t,
                            onClick = { choose(t) },
                            icon = { Icon(if (tab == t) t.filledIcon() else t.outlinedIcon(), contentDescription = null) },
                            label = { TabLabel(t) }
                        )
                    }
                }
            }
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(bottom = padding.calculateBottomPadding())) {
                BackLayer(overTabs) { tabContent() }
            }
        }

        // Pages PrintJet writes itself, on their way into a PDF.
        val pages by HtmlPdf.view.collectAsState()
        OffScreen(pages)

        // The passport photo maker, over the tabs; its Print sheet opens the print screen over it.
        BackHandler(enabled = passport && !overPassport) { passport = false }
        AnimatedVisibility(
            visible = passport,
            enter = slideInHorizontally { it } + fadeIn(),
            exit = slideOutHorizontally { it } + fadeOut()
        ) {
            BackLayer(overPassport) { PassportScreen(model, onBack = { passport = false }) }
        }

        // Scan, Copy, Scan document and Web page, under the print screen. Above the passport
        // maker: a link shared while it is open shows its Web page screen.
        BackLayer(overTools) { ToolScreens(tools, model, host, onPrinters = { picking = true }) }

        BackHandler(enabled = doc != null && !overPrint) { model.closeDocument() }
        AnimatedVisibility(
            visible = doc != null,
            enter = slideInHorizontally { it } + fadeIn(),
            exit = slideOutHorizontally { it } + fadeOut()
        ) {
            // Keep showing the last document while the screen slides away.
            val last = remember { mutableStateOf<DocState?>(null) }
            doc?.let { last.value = it }
            last.value?.let { state ->
                BackLayer(overPrint) {
                    PrintLock(model, onBack = { model.closeDocument() }) {
                        PrintScreen(model, state, onBack = { model.closeDocument() }, onPrinters = { picking = true }, onPrint = print)
                    }
                }
            }
        }
        // What was just deleted can be brought back, wherever that was.
        BinNotes(library, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 80.dp))

        job?.takeIf { jobShown }?.let { j ->
            JobScreen(
                stage = j.stage,
                printerName = j.printer,
                onDone = { model.dismissJob(); model.closeDocument() },
                onAgain = { model.dismissJob() },
                onChangePrinter = { model.dismissJob(); picking = true },
                onHide = { model.hideJob() },
                canRetry = doc is DocState.Ready
            )
            // Over everything: Back hides a running job's screen, or closes a finished one.
            BackHandler { if (running) model.hideJob() else { model.dismissJob(); model.closeDocument() } }
        }
      }
    }

    if (picking) PrinterPickerSheet(model, onDismiss = { picking = false })
    ConvertNotice(host)
    // Files on their way into My files, from other apps or the round +.
    ImportScreen(model, host, open = tools.current) {
        // Back to the app that shared something, if PrintJet was opened only for that.
        if (tab == firstTab && homePages.isEmpty() && !passport && tools.current == null && doc == null && job == null) context.findActivity()?.finish()
    }
}

/**
 * A tab's name, on one line. Large text can make a name wider than its tab ("Printers" at
 * 200 % on most phones), and Material would break it mid-word: then all of them shrink together,
 * just enough for the widest to fit, and stay as large as they can.
 */
@Composable
private fun TabLabel(tab: Tab) {
    val style = LocalTextStyle.current
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    BoxWithConstraints {
        val widest = remember(measurer, style) {
            Tab.entries.maxOf { measurer.measure(it.label, style, softWrap = false, maxLines = 1).size.width }
        }
        val room = constraints.maxWidth
        val fitted = if (!constraints.hasBoundedWidth || widest <= room) style else with(density) {
            // A little under the exact fit, so rounding can't push the widest over.
            val scale = room * 0.98f / widest
            fun TextUnit.shrunk() = if (isSp) (toPx() * scale).toSp() else this
            style.copy(fontSize = style.fontSize.shrunk(), letterSpacing = style.letterSpacing.shrunk(), lineHeight = style.lineHeight.shrunk())
        }
        Text(tab.label, style = fitted, maxLines = 1, softWrap = false)
    }
}

private fun Tab.outlinedIcon() = when (this) {
    Tab.HOME -> Icons.Outlined.Home
    Tab.FILES -> Icons.Outlined.Folder
    Tab.PRINTERS -> Icons.Outlined.Print
    Tab.ACTIVITY -> Icons.Outlined.History
    Tab.SETTINGS -> Icons.Outlined.Settings
}

private fun Tab.filledIcon() = when (this) {
    Tab.HOME -> Icons.Filled.Home
    Tab.FILES -> Icons.Filled.Folder
    Tab.PRINTERS -> Icons.Filled.Print
    Tab.ACTIVITY -> Icons.Filled.History
    Tab.SETTINGS -> Icons.Filled.Settings
}
