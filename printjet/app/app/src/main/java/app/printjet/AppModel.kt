package app.printjet

import android.app.Application
import app.printjet.lock.LOCKED_DOCUMENT
import app.printjet.lock.Locks
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.webkit.WebView
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import app.printjet.files.Library
import app.printjet.imports.Entry
import app.printjet.imports.Importer
import app.printjet.imports.Incoming
import app.printjet.imports.PdfApp
import app.printjet.imports.keepPrinted
import app.printjet.pdftools.LockedPdfException
import app.printjet.receipt.ReceiptModel
import app.printjet.widget.PrinterWidgets
import app.printjet.word.PageSetup
import app.printjet.word.WordOptions
import app.printjet.word.WordToPdf
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray

/** The document screen's state: loading, converting (a Word file), open, or failed to open. */
sealed class DocState {
    data object Loading : DocState()
    /** A Word file being turned into a PDF; [title] is the file's name. */
    data class Converting(val title: String) : DocState()
    /** A PDF that needs its password ([AppModel.unlock]); [wrong] after one that didn't open it. */
    data class Locked(val title: String, val wrong: Boolean) : DocState()
    data class Ready(val doc: PrintDocument) : DocState()
    data class Failed(val message: String) : DocState()
}

/** What the home screen's printer card says. */
enum class Readiness { READY, BUSY, ATTENTION, CHECKING, SEARCHING, NONE, OFFLINE }

/** Remembers the chosen printer, its settings and recent jobs. */
class PrintStore(context: Context) {
    private val prefs = context.getSharedPreferences("printjet-store", Context.MODE_PRIVATE)

    var lastPrinterKey: String?
        get() = prefs.getString("printer", null)
        set(value) = prefs.edit().putString("printer", value).apply()

    var lastPrinterName: String?
        get() = prefs.getString("printer_name", null)
        set(value) = prefs.edit().putString("printer_name", value).apply()

    val defaultSettings: PrintSettings
        get() = PrintSettings(paper = Paper.defaultFor(Locale.getDefault().country))

    /**
     * The settings last used with this printer, as saved. A new document takes only their lasting
     * part ([PrintSettings.forNewDocument]).
     */
    fun settingsFor(printerKey: String?): PrintSettings =
        PrintSettings.fromJson(prefs.getString("settings:$printerKey", null), defaultSettings)

    fun saveSettings(printerKey: String?, settings: PrintSettings) {
        prefs.edit().putString("settings:$printerKey", settings.toJson()).apply()
    }

    fun history(): List<HistoryEntry> = runCatching {
        val a = JSONArray(prefs.getString("history", "[]"))
        (0 until a.length()).map { HistoryEntry.fromJson(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    fun clearHistory() {
        prefs.edit().remove("history").apply()
    }

    /** Whether PrintJet has asked for the notification permission (Android 13+). */
    var notificationsAsked: Boolean
        get() = prefs.getBoolean("notifications_asked", false)
        set(value) = prefs.edit().putBoolean("notifications_asked", value).apply()

    fun addHistory(entry: HistoryEntry): List<HistoryEntry> = synchronized(changed) {
        (listOf(entry) + history()).take(20).also(::keep)
    }

    /** Takes the names away that [isPrivate] says may not be told any more. */
    fun hideNames(isPrivate: (HistoryEntry) -> Boolean) = synchronized(changed) {
        val old = history()
        val new = old.map { if (isPrivate(it)) it.copy(title = LOCKED_DOCUMENT) else it }
        if (new != old) {
            keep(new)
            changed.value++
        }
    }

    private fun keep(list: List<HistoryEntry>) = prefs.edit().putString("history", JSONArray(list.map { it.toJson() }).toString()).apply()

    companion object {
        /** Counts how often [hideNames] changed something, for the lists on the screen. */
        val changed = MutableStateFlow(0)
    }
}

/**
 * The app's state. [saved] is the activity's saved state: the open document and its page choice
 * are kept there, so the print screen comes back as it was after Android closed PrintJet in the
 * background.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AppModel(app: Application, private val saved: SavedStateHandle = SavedStateHandle()) : AndroidViewModel(app) {

    val discovery = PrinterDiscovery(app)
    private val store = PrintStore(app)

    /** Renders previews one at a time: PdfRenderer allows one open page. */
    val renderDispatcher = Dispatchers.IO.limitedParallelism(1)

    /** Pictures of the open document's pages for the page picker, drawn on [renderDispatcher]. */
    val thumbnails = PageThumbnails(renderDispatcher)

    val demo = MutableStateFlow(false)
    private val selectedKey = MutableStateFlow(store.lastPrinterKey)

    val printers: StateFlow<List<DiscoveredPrinter>> =
        combine(discovery.printers, demo) { live, d -> if (d) DemoPrinters.list else live }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The chosen printer, or the only one found, once it is on the network. */
    val selected: StateFlow<DiscoveredPrinter?> =
        combine(printers, selectedKey) { list, key ->
            list.firstOrNull { it.key == key } ?: if (key == null || demo.value) list.firstOrNull() else null
        }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    var notificationsAsked: Boolean
        get() = store.notificationsAsked
        set(value) { store.notificationsAsked = value }

    /** Name of the remembered printer, shown while the scan is still looking for it. */
    val rememberedName: String? get() = store.lastPrinterName

    private val _facts = MutableStateFlow<Map<String, PrinterFacts?>>(emptyMap())
    val facts: StateFlow<Map<String, PrinterFacts?>> = _facts

    val readiness: StateFlow<Readiness> =
        combine(selected, _facts, discovery.scanning, discovery.offline, demo) { p, facts, scanning, offline, d ->
            when {
                p == null && offline && !d -> Readiness.OFFLINE
                p == null && scanning -> Readiness.SEARCHING
                p == null -> Readiness.NONE
                p.isDemo -> Readiness.READY
                !facts.containsKey(p.key) -> Readiness.CHECKING
                else -> {
                    val f = facts[p.key]
                    when {
                        f == null -> Readiness.READY // answered discovery but not the status query
                        f.state == "Stopped" || PrinterWords.needsAttention(f.reasons) -> Readiness.ATTENTION
                        f.state == "Printing" -> Readiness.BUSY
                        else -> Readiness.READY
                    }
                }
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, Readiness.SEARCHING)

    private val _doc = MutableStateFlow<DocState?>(null)
    val document: StateFlow<DocState?> = _doc

    private val locks = Locks.of(app)

    /** How often PrintJet had been left when the open document was asked for, or its PIN was last entered ([Locks.leaves]). */
    private var seen by mutableIntStateOf(locks.leaves)

    /** PrintJet was left since: if the open document is in the Safe, the PIN comes first. */
    val wasLeft: Boolean get() = locks.leaves != seen

    /** The documents of My files behind the open one, by their ids; known before it has opened. */
    var behind by mutableStateOf(emptyList<String>())
        private set

    /** The PIN of the open document was entered again. */
    fun reveal() {
        seen = locks.leaves
    }

    // Compose state, not a StateFlow: the Pages sheet's range is a text field, whose value must
    // change in the same frame as the typing (see WebPageModel).
    private val _pages = mutableStateOf(PageChoice())

    /** Which pages of the open document print. Every page again when another document opens. */
    val pageChoice: PageChoice get() = _pages.value

    /** Counts documents asked for, so only the latest one is shown. Before init, which uses it. */
    private var request = 0

    /** The document being opened now, so closing the screen can stop it. */
    private var loading: Job? = null

    /** The WebView laying out a Word file, for the print screen to hold off screen while it works. */
    private val _wordView = MutableStateFlow<WebView?>(null)
    val wordView: StateFlow<WebView?> = _wordView

    /** What the conversion is doing now, for the screen; empty when none runs. */
    private val _wordStep = MutableStateFlow("")
    val wordStep: StateFlow<String> = _wordStep

    private val wordPrefs = app.getSharedPreferences("printjet-word", Context.MODE_PRIVATE)

    /** A link shared to PrintJet, for the Web page screen to open (see ui/Tools.kt). */
    val webLink = MutableStateFlow<String?>(null)

    /**
     * The open document's print settings. A new document starts from the lasting choices saved
     * for the printer ([newDocumentSettings]); changes stay with the document until another opens.
     */
    private val _settings = MutableStateFlow(store.settingsFor(store.lastPrinterKey).forNewDocument())
    val settings: StateFlow<PrintSettings> = _settings

    /** The job printing now or just finished, from [PrintJobService]; it runs on when the app closes. */
    val job: StateFlow<JobState?> = PrintJobs.state

    /** Whether the job screen is up; it can be hidden while the job carries on. */
    private val _jobShown = MutableStateFlow(true)
    val jobShown: StateFlow<Boolean> = _jobShown

    private val _history = MutableStateFlow(store.history())
    val history: StateFlow<List<HistoryEntry>> = _history

    private var statusJob: Job? = null

    private val _update = MutableStateFlow<UpdateInfo?>(null)
    val update: StateFlow<UpdateInfo?> = _update

    /** "Checking…", "You're up to date", or null before the first manual check. */
    private val _updateNote = MutableStateFlow<String?>(null)
    val updateNote: StateFlow<String?> = _updateNote

    fun checkForUpdates(manual: Boolean = false) {
        if (manual) _updateNote.value = "Checking…"
        viewModelScope.launch {
            show(withContext(Dispatchers.IO) { UpdateChecker.check(BuildConfig.VERSION_CODE) }, manual)
        }
    }

    internal fun show(found: UpdateCheck, manual: Boolean) {
        when (found) {
            is UpdateCheck.Newer -> _update.value = found.info
            UpdateCheck.UpToDate -> {
                _update.value = null
                UpdateNotifications.cancelReady(getApplication())
            }
            // Nothing learned: a version found earlier is still there.
            UpdateCheck.Failed -> {}
        }
        if (manual) _updateNote.value = when (found) {
            is UpdateCheck.Newer -> "Version ${found.info.versionName} is available. Tap Update on Home."
            UpdateCheck.UpToDate -> "You're up to date"
            UpdateCheck.Failed -> "Couldn't check. Connect to the internet and try again."
        }
    }

    /** Set when the "is ready" notification was tapped: the screens go to Home, where the update card is. */
    val showUpdate = MutableStateFlow(false)

    fun clearHistory() {
        store.clearHistory()
        _history.value = emptyList()
    }

    /**
     * Puts "Print to <printer>" in the share menu's top row (Android 10+ direct share), so a
     * photo or PDF goes to that printer in one tap. Declared in res/xml/shortcuts.xml.
     */
    private fun publishShareTarget(key: String, title: String) {
        val app = getApplication<Application>()
        runCatching {
            val shortcut = ShortcutInfoCompat.Builder(app, SHORTCUT_PREFIX + key)
                .setShortLabel(title.take(24))
                .setLongLabel("Print to $title")
                .setIcon(IconCompat.createWithResource(app, R.mipmap.ic_launcher))
                .setIntent(Intent(app, MainActivity::class.java).setAction(Intent.ACTION_MAIN))
                .setCategories(setOf(SHARE_CATEGORY))
                .setLongLived(true)
                .build()
            ShortcutManagerCompat.removeAllDynamicShortcuts(app)
            ShortcutManagerCompat.pushDynamicShortcut(app, shortcut)
        }.onFailure { Log.w("PrintJet", "share target not published: ${it.message}") }
    }

    init {
        // The document that was open when Android closed PrintJet in the background, if any.
        val reopen = saved.get<Bundle>(KEY_DOCUMENT)
        // Documents from an earlier run are no longer open; a job in this process may still use one.
        val idle = PrintJobs.state.value == null
        ReceiptModel.clearOld(app)
        if (idle) PrintDocument.clearOldInputs(app, setOfNotNull(reopen?.let { PrintDocument.savedDir(it) }))
        if (reopen != null && idle) {
            val pages = saved.get<Bundle>(KEY_PAGES)?.let { pageChoiceOf(it) } ?: PageChoice()
            // Its own settings, as they were, not those a new document would get.
            val settings = saved.get<Bundle>(KEY_SETTINGS)?.getString(SETTINGS_JSON)
                ?.let { PrintSettings.fromJson(it, newDocumentSettings()) } ?: newDocumentSettings()
            load("", pages, settings, quiet = true) { PrintDocument.reopen(it, reopen) }
        } else {
            // A job in this process holds the document's files (PrintJet itself wasn't closed,
            // only its screen): a second copy of the document would lose them when the job ends.
            saved.remove<Bundle>(KEY_DOCUMENT)
            saved.remove<Bundle>(KEY_PAGES)
            saved.remove<Bundle>(KEY_SETTINGS)
        }
        // A finished job has written its history entry; show it and ask the printer how it is.
        viewModelScope.launch {
            var last: Long? = null
            PrintJobs.state.collect { j ->
                if (j != null && j.stage is JobStage.Done && last != j.id) {
                    last = j.id
                    _history.value = store.history()
                    refreshStatus()
                }
            }
        }
        viewModelScope.launch { PrintStore.changed.collect { _history.value = store.history() } }
        store.lastPrinterKey?.let { key -> publishShareTarget(key, store.lastPrinterName ?: "printer") }
        // Ask the chosen printer how it is whenever the choice changes.
        viewModelScope.launch {
            selected.collect { p -> if (p != null) refreshStatus(p) }
        }
    }

    fun refreshStatus(p: DiscoveredPrinter? = selected.value) {
        if (p == null) return
        if (p.isDemo) {
            DemoInk.facts(p)?.let { _facts.value = _facts.value + (p.key to it) }
            return
        }
        statusJob?.cancel()
        statusJob = viewModelScope.launch {
            val f = withContext(Dispatchers.IO) { runCatching { IppPrinter.lookup(p) }.getOrNull() }
            _facts.value = _facts.value + (p.key to f)
            if (p.key == selected.value?.key) withContext(Dispatchers.IO) { PrinterWidgets.onStatus(getApplication(), p, f) }
        }
    }

    /** Names [p] ("Home", "Office"), or gives it its own name back when [name] is blank. */
    fun rename(p: DiscoveredPrinter, name: String) {
        if (p.isDemo) return
        // With none chosen yet the first in the list is used, and a new name moves the list
        // around: keep the printer in use.
        if (selectedKey.value == null) selected.value?.let { choose(it) }
        discovery.rename(p, name)
        val named = discovery.printers.value.firstOrNull { it.key == p.key } ?: return
        if (p.key == store.lastPrinterKey) {
            store.lastPrinterName = named.displayName
            publishShareTarget(named.key, named.displayName)
        }
        PrinterWidgets.onRenamed(getApplication(), named)
    }

    fun choose(p: DiscoveredPrinter) {
        selectedKey.value = p.key
        if (!p.isDemo) {
            store.lastPrinterKey = p.key
            store.lastPrinterName = p.displayName
            publishShareTarget(p.key, p.displayName)
        }
        // The open document keeps what was chosen for it; with none open, the next one starts
        // from this printer's lasting choices.
        if (_doc.value == null) _settings.value = newDocumentSettings()
        refreshStatus(p)
    }

    /** The printer the settings are saved for: the chosen one, or the only one found. */
    private fun settingsKey(): String? = selected.value?.key ?: selectedKey.value

    /** What a new document starts with: the printer's lasting choices, the rest as new. */
    private fun newDocumentSettings(): PrintSettings = store.settingsFor(settingsKey()).forNewDocument()

    fun setDemo(on: Boolean) {
        demo.value = on
        if (on) selectedKey.value = DemoPrinters.list.first().key
        else selectedKey.value = store.lastPrinterKey
    }

    /**
     * Changes the open document's settings. They are saved for the printer, whose next document
     * starts from their lasting part, and kept with the document for when Android closes PrintJet.
     */
    fun update(settings: PrintSettings) {
        _settings.value = settings
        store.saveSettings(settingsKey(), settings)
        if (_doc.value is DocState.Ready) saved[KEY_SETTINGS] = settings.toBundle()
    }

    /** A widget button or Quick Settings tile asked for this; [PrintJetApp] acts on it once. */
    val quickAction = MutableStateFlow<QuickAction?>(null)

    /** The notification asked for side 2 of this job, of a private document; [PrintJetApp] asks for the PIN and prints it. */
    val side2 = MutableStateFlow<Long?>(null)

    /** A reminder asked for this document of My files, by its id; [PrintJetApp] opens it once. */
    val openDoc = MutableStateFlow<String?>(null)

    /** This window was opened by "Save in PrintJet" and the like in another app, and has shown nothing else yet. */
    var isOnlyForImport = false

    /** PrintJet was started from its icon and is to open with the scanner; [PrintJetApp] does it once. */
    val startCamera = MutableStateFlow(false)

    // ---- appearance ----

    /** Settings → Appearance, read before the first frame so PrintJet opens in its theme. */
    private val _appearance = MutableStateFlow(AppearanceStore.read(app))
    val appearance: StateFlow<Appearance> = _appearance

    /** Applies at once everywhere, is kept for the next start, and redraws the widgets' accent. */
    fun setAppearance(next: Appearance) {
        val before = _appearance.value
        if (next == before) return
        val app = getApplication<Application>()
        _appearance.value = next
        AppearanceStore.write(app, next)
        if (next.mode != before.mode) AppearanceStore.applyNightMode(app, next.mode)
        if (next.accent != before.accent || next.wallpaper != before.wallpaper) PrinterWidgets.render(app)
    }

    // ---- documents ----

    /** PrintJet's screen was made anew, and the icon was tapped for it: the start screen may be the camera. */
    fun startedWith(intent: Intent?) {
        startCamera.value = intent?.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER) &&
            StartScreen.chosen(getApplication()) == StartScreen.CAMERA
    }

    fun openIntent(intent: Intent?): Boolean {
        if (intent == null) return false
        QuickAction.from(intent)?.let { onlyThis(); quickAction.value = it; return true }
        // Opened again from the recent apps: the tap on the notification was carried out long ago.
        if (intent.action == JobNotifications.ACTION_SIDE_2 && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return false
        if (intent.action == JobNotifications.ACTION_SIDE_2) { onlyThis(); side2.value = intent.getLongExtra(JobNotifications.EXTRA_SIDE_2_OF, 0); return true }
        intent.getStringExtra(EXTRA_DOC)?.let { onlyThis(); openDoc.value = it; return true }
        if (intent.action == UpdateNotifications.ACTION_SHOW) { onlyThis(); showUpdate.value = true; return true }
        // A "Print to <printer>" target in the share menu names the printer to use.
        intent.getStringExtra(ShortcutManagerCompat.EXTRA_SHORTCUT_ID)?.removePrefix(SHORTCUT_PREFIX)?.let { key ->
            selectedKey.value = key
            store.lastPrinterKey = key
            if (_doc.value == null) _settings.value = newDocumentSettings()
        }
        val uris = Incoming.filesOf(intent)
        if (uris.any { PdfApp.isQuestion(getApplication(), it) }) return false
        // "Save in PrintJet", "Sign", "Get text"…: kept in My files first, once the user agrees.
        if (Entry.of(intent) != Entry.PRINT) {
            val incoming = Incoming.of(intent)
            if (incoming == null) Toast.makeText(getApplication(), "There is no file in this.", Toast.LENGTH_SHORT).show()
            else { onlyThis(); Importer.of(getApplication()).start(incoming) }
            return incoming != null
        }
        if (intent.action == Intent.ACTION_SEND && uris.isEmpty()) {
            val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
            // Just a link (what Chrome shares): print the web page, not the address.
            app.printjet.web.WebLink.sharedLink(text.orEmpty())?.let {
                onlyThis()
                webLink.value = it
                return true
            }
            if (!text.isNullOrBlank()) {
                onlyThis()
                openText(text, intent.getStringExtra(Intent.EXTRA_SUBJECT))
                return true
            }
        }
        if (uris.isEmpty()) return false
        onlyThis()
        open(uris, intent.type)
        return true
    }

    /** While PrintJet is locked, requests wait for the PIN: only the last one is carried out. */
    private fun onlyThis() {
        quickAction.value = null
        side2.value = null
        openDoc.value = null
        startCamera.value = false
        webLink.value = null
        showUpdate.value = false
    }

    /**
     * Opens [uris] as a new document. [afterCopy] runs once they have been copied into the cache
     * (or couldn't be), when the URIs themselves are no longer needed: a drop from another app
     * releases its read access then. [into]: see [PrintDocument.into].
     */
    fun open(uris: List<Uri>, mimeHint: String? = null, afterCopy: () -> Unit = {}, into: String? = null) {
        if (uris.isEmpty()) return afterCopy()
        val once = java.util.concurrent.atomic.AtomicBoolean(false)
        val copied = { if (once.compareAndSet(false, true)) afterCopy() }
        loadWith("Couldn't open that file.") { app, converting ->
            val library = Library.of(app)
            val (from, private) = withContext(Dispatchers.IO) { library.sourcesOf(uris) to library.isPrivate(uris) }
            behind = from.map { it.id }
            val inMyFiles = withContext(Dispatchers.IO) { library.docAt(uris.singleOrNull()) } != null
            val staged = try {
                finishing(renderDispatcher, ::discard) { PrintDocument.stage(app, uris, mimeHint) }
            } finally {
                copied()
            }
            when (staged) {
                is PrintDocument.Staged.Ready -> staged.doc
                is PrintDocument.Staged.Word -> convertWord(app, staged, wordPrefs.getBoolean(PREF_PAGE_NUMBERS, false), converting)
                is PrintDocument.Staged.Locked -> openLocked(app, staged)
            }.also {
                it.from = from
                it.into = into
                if (private) it.isPrivate = true
                // It comes from there: no second one, but for the PDF made from a Word file.
                if (inMyFiles && it.word == null) markKept(it)
            }
        }
        // Also when the loading is cancelled before it started (another document asked for).
        loading?.invokeOnCompletion { copied() }
    }

    /** The password being waited for, for the PDF in [DocState.Locked]. */
    private var password: CompletableDeferred<String>? = null

    /** The password typed for the locked PDF. */
    fun unlock(typed: String) {
        password?.complete(typed)
    }

    /** Asks for the password until it opens the PDF. Its folder goes when the user gives up. */
    private suspend fun openLocked(app: Context, staged: PrintDocument.Staged.Locked): PrintDocument {
        var wrong = false
        try {
            while (true) {
                val typed = CompletableDeferred<String>().also { password = it }
                currentCoroutineContext().ensureActive()
                _doc.value = DocState.Locked(staged.title, wrong)
                val given = typed.await()
                _doc.value = DocState.Loading
                try {
                    return finishing(renderDispatcher, PrintDocument::close) { PrintDocument.unlock(app, staged, given) }
                } catch (e: LockedPdfException) {
                    wrong = true
                }
            }
        } catch (t: Throwable) {
            withContext(Dispatchers.IO + NonCancellable) { staged.dir.deleteRecursively() }
            throw t
        }
    }

    /**
     * Turns a Word file into the PDF that prints, on the document's own paper (or the usual paper
     * here, when the file names none). Its folder goes when it fails.
     */
    private suspend fun convertWord(app: Context, staged: PrintDocument.Staged.Word, pageNumbers: Boolean, converting: (String) -> Unit): PrintDocument {
        converting(staged.title)
        try {
            val fallback = if (Paper.defaultFor(Locale.getDefault().country) == Paper.LETTER) PageSetup.LETTER else PageSetup.A4
            val pdf = File(staged.dir, "doc.pdf")
            val result = WordToPdf.convert(app, staged.file, staged.kind, pdf, WordOptions(fallbackPage = fallback, pageNumbers = pageNumbers), onStep = { _wordStep.value = it }) { _wordView.value = it }
            return finishing(renderDispatcher, PrintDocument::close) { PrintDocument.fromWord(staged, pdf, result, pageNumbers) }
        } catch (t: Throwable) {
            withContext(Dispatchers.IO + NonCancellable) { staged.dir.deleteRecursively() }
            throw t
        }
    }

    /** What a cancelled job made and no one will show: closed, or its folder deleted. */
    private fun discard(staged: PrintDocument.Staged) {
        when (staged) {
            is PrintDocument.Staged.Ready -> staged.doc.close()
            is PrintDocument.Staged.Word -> staged.dir.deleteRecursively()
            is PrintDocument.Staged.Locked -> staged.dir.deleteRecursively()
        }
    }

    /**
     * Converts the open Word document again with page numbers added or taken off, and remembers
     * the choice for the next Word file. When that fails the document stays as it was.
     */
    fun setWordPageNumbers(on: Boolean) {
        val doc = (_doc.value as? DocState.Ready)?.doc ?: return
        val word = doc.word ?: return
        if (word.pageNumbers == on) return
        // Kept until the new PDF is made: opening this lets go of the document and its folder,
        // which holds the Word file, and a failed conversion shows the document again.
        doc.retain()
        // The same document made again, not a new one: it keeps the settings and pages chosen for it.
        loadWith("Couldn't convert that Word file.", pages = _pages.value, settings = _settings.value) { app, converting ->
            behind = doc.from.map { it.id }
            val made = try {
                val staged = finishing(Dispatchers.IO, { s: PrintDocument.Staged.Word -> s.dir.deleteRecursively() }) {
                    PrintDocument.stageWordAgain(app, word, doc.title)
                }
                convertWord(app, staged, on, converting).also { it.from = doc.from; it.into = doc.into; it.isPrivate = doc.isPrivate }
            } catch (e: CancellationException) {
                withContext(renderDispatcher + NonCancellable) { doc.close() }
                throw e
            } catch (t: Throwable) {
                Log.w("PrintJet", "page numbers not changed", t)
                Toast.makeText(app, if (on) "Couldn't add page numbers." else "Couldn't take the page numbers off.", Toast.LENGTH_SHORT).show()
                // The hold taken above becomes the screen's.
                return@loadWith doc
            }
            wordPrefs.edit().putBoolean(PREF_PAGE_NUMBERS, on).apply()
            withContext(renderDispatcher + NonCancellable) { doc.close() }
            made
        }
    }

    /**
     * Keeps the open document in My files: pictures as a document whose pages can be edited, a
     * Word file as the PDF made from it. Says itself how that went.
     */
    fun keep(doc: PrintDocument) {
        if (doc.id in _keeping.value || doc.id in kept.value) return
        _keeping.value += doc.id
        doc.retain()
        // The document may be closed, and PrintJet left, before it is done.
        viewModelScope.launch(NonCancellable) {
            val said = try {
                keepPrinted(getApplication(), doc)
                markKept(doc)
                "Saved in My files"
            } catch (e: Exception) {
                e.message?.takeIf { it.endsWith(".") } ?: "This couldn't be saved. The phone may be full."
            } catch (e: OutOfMemoryError) {
                "A picture is too big for this phone."
            } finally {
                _keeping.value -= doc.id
                withContext(renderDispatcher) { doc.close() }
            }
            Toast.makeText(getApplication(), said, Toast.LENGTH_SHORT).show()
        }
    }

    private val _keeping = MutableStateFlow(emptySet<String>())

    /** The open documents that are on their way into My files, by their ids. */
    val keeping: StateFlow<Set<String>> = _keeping

    private val _kept = MutableStateFlow(saved.get<Bundle>(KEY_KEPT)?.getStringArray(KEY_KEPT).orEmpty().toSet())

    /** The open documents that are in My files, by their ids. */
    val kept: StateFlow<Set<String>> = _kept

    private fun markKept(doc: PrintDocument) {
        _kept.value += doc.id
        saved[KEY_KEPT] = Bundle().apply { putStringArray(KEY_KEPT, _kept.value.toTypedArray()) }
    }

    fun openText(text: String, subject: String?) {
        load("Couldn't lay out that text.") { PrintDocument.text(it, text, subject) }
    }

    fun openTestPage() {
        // From a widget or tile on a cold start the scan hasn't found the printer yet; the one
        // it will pick is the remembered one.
        val name = selected.value?.displayName ?: store.lastPrinterName ?: "your printer"
        load("Couldn't draw the test page.") { PrintDocument.testPage(it, name) }
    }

    /** Opens a document made in the app, such as the passport maker's photo sheet. */
    fun openMade(failure: String, make: (Context) -> PrintDocument) {
        load(failure, make = make)
    }

    /**
     * Shows "Opening…", makes the document off the main thread, then shows it with [pages]. A
     * document that comes too late (the screen was closed, or another document was asked for
     * meanwhile) is closed instead. [quiet]: when it can't be opened, show nothing rather than
     * an error (reopening after Android closed PrintJet, when the cache was cleared meanwhile).
     */
    private fun load(
        failure: String,
        pages: PageChoice = PageChoice(),
        settings: PrintSettings? = null,
        quiet: Boolean = false,
        make: (Context) -> PrintDocument
    ) = loadWith(failure, pages, settings, quiet) { app, _ -> finishing(renderDispatcher, PrintDocument::close) { make(app) } }

    /**
     * [load] for a document that takes more than one step to make (a Word file is converted on
     * the main thread, with a WebView). [make] can say it is converting, which the screen shows.
     * [settings]: the document's own (reopened, or made again); null for a new document, which
     * starts from the printer's lasting choices ([PrintSettings.forNewDocument]).
     */
    private fun loadWith(
        failure: String,
        pages: PageChoice = PageChoice(),
        settings: PrintSettings? = null,
        quiet: Boolean = false,
        make: suspend (Context, converting: (String) -> Unit) -> PrintDocument
    ) {
        replaceDocument(DocState.Loading, settings ?: newDocumentSettings())
        val mine = ++request
        loading?.cancel()
        loading = viewModelScope.launch {
            val app = getApplication<Application>()
            fun current() = mine == request && _doc.value.let { it == DocState.Loading || it is DocState.Converting }
            val state = try {
                DocState.Ready(make(app) { title -> if (current()) _doc.value = DocState.Converting(title) })
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.w("PrintJet", "document didn't open", t)
                DocState.Failed(t.message ?: failure)
            }
            if (!current()) {
                (state as? DocState.Ready)?.doc?.let { d -> withContext(renderDispatcher + NonCancellable) { d.close() } }
                return@launch
            }
            if (state is DocState.Ready) {
                val doc = state.doc
                behind = doc.from.map { it.id }
                thumbnails.show(doc)
                _doc.value = state
                saved[KEY_DOCUMENT] = doc.savedState()
                saved[KEY_SETTINGS] = _settings.value.toBundle()
                if (pages != PageChoice()) choosePages(doc) { pages }
            } else {
                _doc.value = if (quiet) null else state
            }
        }
    }

    /**
     * Changes which pages of [doc] print, as [change] says from the current choice. Ignored once
     * [doc] is no longer the open document, so a late tap can't carry over to the next one. Kept
     * in the saved state with the document.
     */
    fun choosePages(doc: PrintDocument, change: (PageChoice) -> PageChoice) {
        if ((_doc.value as? DocState.Ready)?.doc !== doc) return
        val next = PagePicker.clamp(change(_pages.value), doc.pageCount)
        _pages.value = next
        saved[KEY_PAGES] = next.toBundle()
    }

    /** Closes the print screen. A job still printing keeps its own hold on the document. */
    fun closeDocument() {
        PrintJobs.dismiss()
        loading?.cancel()
        // The settings stay as they were: the closing screen still shows them while it slides
        // out, and the next document sets its own.
        replaceDocument(null, _settings.value)
    }

    private fun replaceDocument(next: DocState?, settings: PrintSettings = newDocumentSettings()) {
        behind = emptyList()
        reveal()
        val old = (_doc.value as? DocState.Ready)?.doc
        _doc.value = next
        // Another document or none: all pages again, its own settings (a new one's when none are
        // given), and none of the old pictures kept.
        _pages.value = PageChoice()
        _settings.value = settings
        thumbnails.show(null)
        saved.remove<Bundle>(KEY_DOCUMENT)
        saved.remove<Bundle>(KEY_PAGES)
        saved.remove<Bundle>(KEY_SETTINGS)
        if (old != null) viewModelScope.launch(renderDispatcher) { old.close() }
    }

    // ---- printing ----

    /**
     * Starts the job in [PrintJobService] and returns at once; the job carries on when PrintJet is
     * closed, with its progress in a notification.
     */
    fun print(pages: List<Int>) {
        val doc = (_doc.value as? DocState.Ready)?.doc ?: return
        val printer = selected.value ?: return
        if (PrintJobs.start(getApplication(), printer, doc, pages, _settings.value)) _jobShown.value = true
    }

    /** The job screen's Done, Print again and Try again: forget the finished job. */
    fun dismissJob() {
        PrintJobs.dismiss()
        _jobShown.value = true
    }

    /** Hides the job screen; the job carries on and Home shows how it's going. */
    fun hideJob() {
        _jobShown.value = false
    }

    fun showJob() {
        _jobShown.value = true
    }

    override fun onCleared() {
        Importer.of(getApplication()).leave()
        discovery.stop()
        thumbnails.show(null)
        (_doc.value as? DocState.Ready)?.doc?.close()
    }

    companion object {
        /** On an intent to [MainActivity]: the id of the document of My files to open. */
        const val EXTRA_DOC = "app.printjet.extra.DOC"

        private const val KEY_DOCUMENT = "document"
        private const val KEY_PAGES = "pages"
        private const val KEY_KEPT = "kept"
        /** The open document's settings, as [PrintSettings.toJson] under [SETTINGS_JSON]. */
        private const val KEY_SETTINGS = "settings"
        private const val SETTINGS_JSON = "json"

        fun PrintSettings.toBundle() = Bundle().apply { putString(SETTINGS_JSON, toJson()) }
        const val PREF_PAGE_NUMBERS = "page_numbers"

        fun PageChoice.toBundle() = Bundle().apply {
            putString("set", set.name)
            putString("range", range)
            putBoolean("reverse", reverse)
            putIntArray("selected", selected.sorted().toIntArray())
        }

        fun pageChoiceOf(b: Bundle): PageChoice? = runCatching {
            PageChoice(
                PageSet.valueOf(b.getString("set") ?: return null),
                b.getString("range").orEmpty(),
                b.getBoolean("reverse"),
                b.getIntArray("selected")?.toSet().orEmpty()
            )
        }.getOrNull()
    }
}

const val SHORTCUT_PREFIX = "printer:"
const val SHARE_CATEGORY = "app.printjet.category.PRINTER"

/** Sample printers so the app can be tried, and screenshotted, without a printer. */
object DemoPrinters {
    private fun demo(name: String, transport: Transport, host: String, port: Int, attrs: Map<String, String>) =
        DiscoveredPrinter(
            key = "demo-$name",
            endpoints = listOf(Endpoint(transport, name, host, port, attrs)),
            isDemo = true
        )

    val list = listOf(
        demo(
            "HP LaserJet Pro M404n", Transport.IPP, "192.168.1.42", 631,
            mapOf("ty" to "HP LaserJet Pro M404n", "note" to "2nd floor", "pdl" to "application/pdf,image/urf", "Color" to "F", "Duplex" to "T")
        ),
        demo(
            "EPSON XP-4100", Transport.IPPS, "192.168.1.58", 631,
            mapOf("ty" to "EPSON XP-4100 Series", "note" to "Living room", "pdl" to "image/jpeg,image/urf,image/pwg-raster", "Color" to "T", "Duplex" to "T")
        ),
        demo(
            "Canon PIXMA G3010", Transport.IPP, "192.168.1.77", 631,
            mapOf("ty" to "Canon G3010 series", "note" to "Office", "pdl" to "image/urf,image/jpeg", "Color" to "T", "Duplex" to "F")
        )
    )
}

/** Plain words for IPP printer-state-reasons (RFC 8011 §5.4.12, PWG 5100.9). */
object PrinterWords {
    private val words = linkedMapOf(
        "media-empty" to "Out of paper",
        "media-needed" to "Load paper",
        "media-jam" to "Paper jam",
        "toner-empty" to "Out of toner",
        "toner-low" to "Toner low",
        "marker-supply-empty" to "Out of ink",
        "marker-supply-low" to "Ink low",
        "door-open" to "A door is open",
        "cover-open" to "A cover is open",
        "input-tray-missing" to "Paper tray missing",
        "output-area-full" to "Output tray full",
        "offline" to "Offline",
        "paused" to "Paused",
        "shutdown" to "Shutting down",
        "sleep" to "Asleep"
    )

    /** "media-empty-error, toner-low-warning" -> "Out of paper · Toner low". */
    fun describe(reasons: String?): String? {
        if (reasons.isNullOrBlank()) return null
        val out = reasons.split(',').map { it.trim().lowercase() }.mapNotNull { r ->
            words.entries.firstOrNull { r.startsWith(it.key) }?.value
        }.distinct()
        return out.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    /** "-report" reasons are for information only (RFC 8011 §5.4.12), so they never count. */
    fun needsAttention(reasons: String?): Boolean =
        reasons?.split(',')?.any { r ->
            val k = r.trim().lowercase()
            if (k.endsWith("-report")) return@any false
            k.endsWith("-error") || k.startsWith("media-empty") || k.startsWith("media-jam") ||
                k.startsWith("door-open") || k.startsWith("cover-open") || k.startsWith("offline")
        } == true
}
