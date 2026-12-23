package app.printjet.ui

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderSpecial
import androidx.compose.material.icons.outlined.LockReset
import androidx.compose.material.icons.outlined.NoEncryption
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material.icons.outlined.TheaterComedy
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.withResumed
import app.printjet.files.Doc
import app.printjet.files.DocTree
import app.printjet.files.FilesModel
import app.printjet.files.ItemLock
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.lock.Biometrics
import app.printjet.lock.LockState
import app.printjet.lock.Locks
import app.printjet.lock.Pins
import app.printjet.lock.Safe
import app.printjet.lock.SafePin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

private const val WRONG = "Wrong PIN. Try again."
private const val TAKEN = "This PIN can't be used here. Choose another one."

/** Changes PINs, even if the screen that asked for it is gone; tells the user if they can't be saved. */
private fun Locks.save(context: Context, by: suspend () -> Unit) {
    scope.launch {
        try {
            by()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("PrintJet", "PINs not saved", e)
            Toast.makeText(context, "That couldn't be saved. The phone may be full.", Toast.LENGTH_LONG).show()
        }
    }
}

// ---- The app ----

/**
 * Everything in PrintJet, behind the app PIN when there is one. What is open stays as it is
 * under the lock screen, unseen; while PrintJet starts locked, it isn't even made yet.
 */
@Composable
fun AppLock(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val locks = remember { Locks.of(context) }
    val state by locks.state.collectAsState()
    val activity = remember(context) { context.findActivity() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    DisposableEffect(lifecycle, locks) {
        val window = Any()
        val watch = LifecycleEventObserver { _, event ->
            // Turning the phone isn't leaving.
            if (activity?.isChangingConfigurations != true) when (event) {
                Lifecycle.Event.ON_START -> locks.onStart(SystemClock.elapsedRealtime(), window)
                Lifecycle.Event.ON_RESUME -> locks.onResume()
                Lifecycle.Event.ON_PAUSE -> locks.onPause()
                Lifecycle.Event.ON_STOP -> locks.onStop(SystemClock.elapsedRealtime(), window)
                else -> {}
            }
        }
        lifecycle.addObserver(watch)
        onDispose { lifecycle.removeObserver(watch); locks.onGone(window) }
    }

    // No screenshots, and nothing to read among the recent apps.
    val secret = state.app != null || locks.isSecret
    DisposableEffect(activity, secret) {
        activity?.window?.run { if (secret) addFlags(WindowManager.LayoutParams.FLAG_SECURE) else clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
        onDispose {}
    }

    var made by remember { mutableStateOf(!locks.isAppLocked) }
    LaunchedEffect(locks) { locks.awaitUnlocked(); made = true }
    Box(
        Modifier.fillMaxSize()
            .drawWithContent { if (!locks.isAppLocked) drawContent() }
            .then(if (locks.isAppLocked) Modifier.clearAndSetSemantics {} else Modifier),
        propagateMinConstraints = true
    ) {
        // A tool that has the camera or speaks waits meanwhile.
        if (made) CompositionLocalProvider(LocalCovered provides locks.isAppLocked, content)
    }
    if (locks.isAppLocked) AppLockScreen(locks, activity)
}

/** A window of its own, as menus and dialogs that are open have one too. */
@Composable
private fun AppLockScreen(locks: Locks, activity: Activity?) {
    val state by locks.state.collectAsState()
    val entry = remember { PinEntry() }
    val fingerprint = rememberFingerprint("Open PrintJet", state.appFingerprint, forApp = true) {
        locks.unlockApp()
        locks.scope.launch { locks.tried(LockState.APP, right = true) }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var raised by remember { mutableIntStateOf(0) }

    key(raised) {
        Dialog(
            // In the task of another app, which opened a file with PrintJet, only PrintJet goes.
            onDismissRequest = { activity?.run { if (isTaskRoot) moveTaskToBack(true) else finish() } },
            properties = DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
        ) {
            val window = LocalView.current.dialogWindow()
            val dark = LocalDarkTheme.current
            SideEffect {
                window?.run {
                    setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
                    setDimAmount(0f)
                    setWindowAnimations(0)
                    WindowCompat.getInsetsController(this, decorView).run {
                        isAppearanceLightStatusBars = !dark
                        isAppearanceLightNavigationBars = !dark
                    }
                }
            }
            // A message that PrintJet shows meanwhile would lie over this window: come back over it.
            val focus = LocalWindowInfo.current
            LaunchedEffect(focus) {
                var had = false
                var asked = false
                snapshotFlow { focus.isWindowFocused to fingerprint.asking }.collectLatest { (has, asking) ->
                    if (asking) asked = true
                    else if (has) { had = true; asked = false }
                    else if (had || asked) {
                        // The phone's prompt takes a moment to go and give the focus back.
                        delay(if (asked) 500 else 50)
                        if (lifecycle.currentState == Lifecycle.State.RESUMED) raised++
                    }
                }
            }
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                PinPad(
                    "Enter your PIN", "PrintJet is locked.", entry,
                    check = { pin -> WRONG.takeUnless { Pins.matches(pin, state.app) } },
                    onRight = { locks.unlockApp() },
                    modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
                    key = LockState.APP,
                    onFingerprint = fingerprint.ask,
                    keySize = 72.dp
                )
            }
        }
    }
}

// ---- Fingerprint and face ----

@Stable
private class Fingerprint {
    var asking by mutableStateOf(false)

    /** Null if it isn't allowed here, or the phone can't. */
    var ask by mutableStateOf<(() -> Unit)?>(null)
}

/**
 * The phone's own prompt, which comes by itself, each time PrintJet is returned to as well; for
 * anything but the app itself ([forApp]) only once PrintJet isn't locked.
 */
@Composable
private fun rememberFingerprint(title: String, allowed: Boolean, forApp: Boolean = false, onRight: () -> Unit): Fingerprint {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val latest by rememberUpdatedState(onRight)
    val f = remember { Fingerprint() }
    val locks = remember { Locks.of(context) }

    suspend fun prompt() {
        if (activity == null || f.asking) return
        f.asking = true
        val right = try {
            Biometrics.phone.ask(activity, title)
        } finally {
            f.asking = false
        }
        if (right && (forApp || !locks.isAppLocked)) latest()
    }

    LaunchedEffect(title, allowed, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val can = allowed && Biometrics.phone.support(context) == Biometrics.Support.READY
            f.ask = if (can) ({ scope.launch(Dispatchers.Main.immediate) { prompt() } }) else null
            if (can) {
                if (!forApp) locks.awaitUnlocked()
                // Android refuses the prompt before PrintJet is in front.
                lifecycle.withResumed {}
                prompt()
            }
        }
    }
    return f
}

/** Whether the phone's fingerprint or face opens it too; nothing on a phone that has neither. */
@Composable
private fun FingerprintSwitch(on: Boolean, onChange: (Boolean) -> Unit) {
    val context = LocalContext.current
    val support = remember { Biometrics.phone.support(context) }
    if (support == Biometrics.Support.NONE) return
    var missing by remember { mutableStateOf(false) }
    // The user went to set one up: the switch goes on by itself once there is one.
    var wanted by rememberSaveable { mutableStateOf(false) }
    LifecycleResumeEffect(wanted) {
        if (wanted && Biometrics.phone.support(context) == Biometrics.Support.READY) {
            wanted = false
            onChange(true)
        }
        onPauseOrDispose {}
    }
    Row(
        Modifier.widthIn(max = 320.dp).fillMaxWidth()
            .toggleable(on, role = Role.Switch) { want ->
                // Asked again: it may have been set up just now, in the phone's settings.
                if (want && Biometrics.phone.support(context) != Biometrics.Support.READY) missing = true else onChange(want)
            }
            .heightIn(min = 56.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("Fingerprint or face", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = null)
    }
    if (missing) AlertDialog(
        onDismissRequest = { missing = false },
        title = { Text("Nothing set up yet") },
        text = { Text("Add a fingerprint or your face in the phone's settings first.") },
        confirmButton = { TextButton(onClick = { missing = false; wanted = true; openSecuritySettings(context) }) { Text("Open settings") } },
        dismissButton = { TextButton(onClick = { missing = false }) { Text("Cancel") } }
    )
}

/** The page of the phone's settings for its lock and fingerprints, or all of them on a phone that has no such page. */
private fun openSecuritySettings(context: Context) {
    runCatching { context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }
        .recoverCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
        .onFailure { Log.w("PrintJet", "no settings", it) }
}

// ---- Dialogs that ask for a PIN, or make one ----

@Composable
private fun PinDialog(onCancel: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onCancel, properties = DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.padding(16.dp).widthIn(max = 560.dp),
            shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerLow
        ) { Box(Modifier.padding(horizontal = 20.dp, vertical = 24.dp)) { content() } }
    }
}

/**
 * Asks for a PIN until it is right or the user cancels. With [forgot], there is the way out for
 * a forgotten one: all PINs go, once the phone's own lock is passed. Tries are counted under [key].
 */
@Composable
private fun AskPin(
    title: String,
    note: String,
    key: String,
    onCancel: () -> Unit,
    isRight: suspend (String) -> Boolean,
    fingerprint: Boolean = false,
    forgot: Boolean = true,
    onRight: (byFingerprint: Boolean) -> Unit
) {
    val entry = remember { PinEntry() }
    val locks = Locks.of(LocalContext.current)
    var removing by rememberSaveable { mutableStateOf(false) }
    if (removing) return RemovePins { removed -> removing = false; if (removed) onCancel() }
    val finger = rememberFingerprint(title, fingerprint) {
        locks.scope.launch { locks.tried(key, right = true) }
        onRight(true)
    }
    PinDialog(onCancel) {
        PinPad(title, note, entry, check = { if (isRight(it)) null else WRONG }, onRight = { onRight(false) }, key = key, onFingerprint = finger.ask) {
            Spacer(Modifier.height(8.dp))
            if (forgot) TextButton(onClick = { removing = true }) { Text("Forgot it? Remove all PINs", color = MaterialTheme.colorScheme.error) }
            TextButton(onClick = onCancel) { Text("Cancel") }
        }
    }
}

/**
 * Has a new PIN typed twice. [problem] can refuse one. [fingerprint] is what its switch starts
 * with; without it there is no switch. [key]: what the first one is counted under, if a refused one tells something.
 */
@Composable
private fun NewPin(
    title: String,
    note: String,
    onCancel: () -> Unit,
    fingerprint: Boolean? = null,
    key: String? = null,
    problem: suspend (String) -> String? = { null },
    onMade: (pin: String, fingerprint: Boolean) -> Unit
) {
    val entry = remember { PinEntry() }
    var first by remember { mutableStateOf<String?>(null) }
    var finger by rememberSaveable { mutableStateOf(fingerprint == true) }
    PinDialog(onCancel) {
        PinPad(
            title = if (first == null) title else "Enter it again",
            note = null,
            entry = entry,
            check = { pin -> if (first == null) problem(pin) else if (pin == first) null else "Not the same PIN. Try again." },
            onRight = { pin -> if (first == null) first = pin else onMade(pin, finger) },
            key = key.takeIf { first == null }
        ) {
            if (fingerprint != null) FingerprintSwitch(finger) { finger = it }
            // Under the keys: in large text it would push them off the screen.
            Text(
                note, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 320.dp).padding(top = 12.dp, bottom = 8.dp)
            )
            // In one row, so the keys don't move for the second PIN.
            Row {
                TextButton(onClick = onCancel) { Text("Cancel") }
                if (first != null) TextButton(onClick = { first = null; entry.typed = ""; entry.problem = null }) { Text("Start again") }
            }
        }
    }
}

/** Asks, has the phone's own lock passed, and takes all PINs away but that of the app. */
@Composable
private fun RemovePins(onDone: (removed: Boolean) -> Unit) {
    val context = LocalContext.current
    val locks = remember { Locks.of(context) }
    val phone = remember { context.getSystemService(KeyguardManager::class.java) }
    var step by rememberSaveable { mutableStateOf("ask") }
    val passed = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) {
            step = "working"
            locks.scope.launch {
                step = try {
                    locks.removeAll(Library.of(context))
                    "done"
                } catch (e: Exception) {
                    Log.w("PrintJet", "PINs not removed", e)
                    "failed"
                }
            }
        }
    }
    @Suppress("DEPRECATION")
    fun askPhone() {
        val intent = phone?.takeIf { it.isDeviceSecure }?.createConfirmDeviceCredentialIntent("Remove all PINs", "Confirm that this is your phone.")
        if (intent == null) step = "no lock"
        else runCatching {
            passed.launch(intent)
            // Coming back from it asks for no app PIN: MainActivity sees to that itself, PickActivity doesn't.
            locks.onOwnScreen()
        }.onFailure { step = "failed" }
    }

    @Composable
    fun message(title: String, text: String, button: String, cancel: Boolean, onClick: () -> Unit) = AlertDialog(
        onDismissRequest = { onDone(step == "done") },
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = onClick) { Text(button) } },
        dismissButton = if (cancel) ({ TextButton(onClick = { onDone(false) }) { Text("Cancel") } }) else null
    )
    when (step) {
        "ask" -> message(
            "Remove all PINs?",
            "Every document and folder opens without a PIN, and what is in the Safe moves to an ordinary folder. The PIN of the app stays. Your phone's own lock is asked first.",
            "Continue", true, ::askPhone
        )
        "no lock" -> message(
            "Your phone has no lock", "PINs can only be removed after the phone's own lock is passed. Set up a screen lock in the phone's settings first.",
            "Open settings", true
        ) { onDone(false); openSecuritySettings(context) }
        "done" -> message("All PINs are removed", "Your documents open without a PIN now.", "OK", false) { onDone(true) }
        "failed" -> message("That didn't work", "Some PINs may still be there. Try again.", "Try again", true, ::askPhone)
        // A moment; nothing to press.
        else -> {}
    }
}

// ---- Documents and folders ----

/** Asks for the PINs of documents and folders before something is done with them. */
@Stable
class Unlock internal constructor(
    open: ((docs: List<Doc>, then: () -> Unit) -> Unit)? = null,
    private val asking: () -> Boolean = { false },
    /**
     * Runs the action once the PINs of the locked ones among [docs] are entered, those locked
     * inside a folder too; at once if there are none. Not at all if the user cancels. For all
     * that also reaches what is in a folder: deleting, sharing, packing, moving.
     */
    val ask: (docs: List<Doc>, then: () -> Unit) -> Unit
) {
    /** A PIN is being asked for now. */
    val isAsking: Boolean get() = asking()

    /** The same for opening or renaming: what is locked inside a folder doesn't count. */
    val open: (docs: List<Doc>, then: () -> Unit) -> Unit = open ?: ask
}

/** One PIN to be entered: that of a document or folder, or that of the Safe it is in. */
private class Need(val name: String, val lock: ItemLock?, val safe: String? = null)

/**
 * What has to be entered before something is done with [docs]: the Safe and locked folders
 * around them, their own PINs and, with [inside], those of what they hold, but nothing that is
 * open already.
 */
private fun needs(tree: DocTree, docs: List<Doc>, locks: Locks, inside: Boolean): List<Need> = buildList {
    for (d in docs.map { tree[it.id] ?: it }) {
        val around = tree.around(d) + d
        around.map { it.folder }.firstOrNull(Library::isSafe)?.takeIf { locks.state.value.safe != null }?.let { add(Need("Safe", null, it)) }
        for (locked in around + if (inside && d.isFolder) tree.under(d.id) else emptyList()) locked.lock?.let { add(Need(locked.name, it)) }
    }
}.distinctBy { it.safe ?: it.lock?.pin }.filterNot { if (it.lock != null) it.lock.pin in locks.open.value.pins else it.safe == locks.open.value.safe }

/** What is asked for: [needs], for [docs], to go on with [then]. [leaves]: how often PrintJet had been left when it began. */
private class Asked(val docs: List<Doc>, val inside: Boolean, val needs: List<Need>, val leaves: Int, val then: () -> Unit)

/** [Unlock], with its dialogs. */
@Composable
fun rememberUnlock(): Unlock {
    val context = LocalContext.current
    val locks = remember { Locks.of(context) }
    var job by remember { mutableStateOf<Asked?>(null) }
    var at by remember { mutableIntStateOf(0) }
    fun ask(docs: List<Doc>, inside: Boolean, then: () -> Unit) {
        val needs = needs(Library.of(context).tree, docs, locks, inside)
        if (needs.isEmpty()) then() else {
            at = 0
            job = Asked(docs, inside, needs, locks.leaves, then)
        }
    }
    val unlock = remember(locks) {
        Unlock(open = { docs, then -> ask(docs, false, then) }, asking = { job != null }, ask = { docs, then -> ask(docs, true, then) })
    }
    job?.let { asked ->
        val needs = asked.needs
        var finger by remember(needs) { mutableStateOf(false) }
        val need = needs[at]
        fun next(byFingerprint: Boolean) {
            if (locks.leaves != asked.leaves) {
                // PrintJet was left meanwhile: what was entered or open before that has to be entered again.
                job = null
                locks.opened(listOfNotNull(need.lock?.pin), need.safe)
                return ask(asked.docs, asked.inside, asked.then)
            }
            finger = finger || byFingerprint
            // One look or touch opens all that allow it.
            val left = (at + 1..needs.lastIndex).firstOrNull { !(finger && needs[it].lock?.fingerprint == true) }
            if (left != null) at = left else {
                job = null
                locks.opened(needs.mapNotNull { it.lock?.pin }, needs.firstNotNullOfOrNull { it.safe })
                asked.then()
            }
        }
        key(asked, at) {
            AskPin(
                need.name,
                (if (need.lock != null) "Enter its PIN." else "Enter the PIN of the Safe.") + if (needs.size > 1) " ${at + 1} of ${needs.size}" else "",
                key = need.lock?.pin ?: LockState.SAFE,
                onCancel = { job = null },
                isRight = { pin -> if (need.lock != null) Pins.matches(pin, need.lock.pin) else locks.askedSafe(pin)?.folder == need.safe },
                fingerprint = need.lock?.fingerprint == true,
                onRight = ::next
            )
        }
    }
    return unlock
}

/**
 * Forgets the PINs that were entered as soon as nothing uses them any more: they are asked each
 * time a document is opened, but not again while it is open, or while a tool works on it. And
 * closes what a new start of PrintJet brought back without its PIN.
 */
@Composable
fun ForgetPins(files: FilesModel, isWorking: () -> Boolean) {
    val context = LocalContext.current
    val locks = remember { Locks.of(context) }
    val working by rememberUpdatedState(isWorking)
    remember(files) {
        val tree = files.library.tree
        val folder = files.folder.value
        fun locked(id: String?) = tree[id]?.let { needs(tree, listOf(it), locks, inside = false).isNotEmpty() } == true
        if (locked(files.shown.value)) files.show(null)
        if (locked(folder) || FilesModel.safeOf(folder).let { it != null && it != locks.open.value.safe }) files.openFolder(null)
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val window = remember { Any() }
    DisposableEffect(window) { onDispose { locks.close(window) } }
    fun use(shown: String?, folder: String?) = files.library.tree.let { t -> locks.use(window, t, listOfNotNull(t[shown], t[folder]), folder) }
    // Only while it is in front: behind another window it goes on using what it used.
    LaunchedEffect(files, lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
        combine(snapshotFlow { working() }, files.shown, files.folder, locks.open) { w, shown, folder, _ -> Triple(w, shown, folder) }.collectLatest { (busy, shown, folder) ->
            if (busy) locks.useAll(window) else use(shown, folder)
            // What was just unlocked may still be on its way to the screen.
            delay(1000)
            locks.forgetUnused()
        }
    } }
    // But what My files closes as PrintJet is left, a locked folder or the Safe, goes at once: the list for other apps would open it without its PIN.
    LaunchedEffect(files, lifecycle) {
        combine(files.shown, files.folder) { shown, folder -> shown to folder }.collect { (shown, folder) ->
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && !working()) {
                use(shown, folder)
                locks.forgetUnused()
            }
        }
    }
}

/** Says once that documents are in the Safe because the list of My files was damaged ([Library.strays]). */
@Composable
fun StraysNote(library: Library) {
    val locks = Locks.of(LocalContext.current)
    var count by remember(library) { mutableIntStateOf(library.strays) }
    if (count == 0) return
    fun close() {
        library.toldOfStrays()
        count = 0
    }
    AlertDialog(
        onDismissRequest = ::close,
        title = { Text("Look in the Safe") },
        text = {
            Text(
                "PrintJet's list of your files was damaged. No file is lost, but ${if (count == 1) "one has" else "$count have"} lost " +
                    "${if (count == 1) "its" else "their"} folder and PIN. So that nothing private shows, ${if (count == 1) "it is" else "they are"} in the Safe now." +
                    if (locks.state.value.safe == LockState.SEALED) " To get there, go to Settings, PIN, and tap “Remove all PINs”. Your phone's own lock is asked first." else ""
            )
        },
        confirmButton = { TextButton(onClick = ::close) { Text("OK") } }
    )
}

/**
 * For a list to choose from. What is unlocked while it is on the screen stays so: the user goes
 * into locked folders and the Safe there, and would be asked for that PIN again at each document.
 * [onLeft] is called when PrintJet is left; the list has to go out of such a folder then, as My
 * files does.
 */
@Composable
internal fun KeepUnlocked(onLeft: () -> Unit) {
    val context = LocalContext.current
    val locks = remember { Locks.of(context) }
    val latest by rememberUpdatedState(onLeft)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(locks, lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
        val window = Any()
        try {
            locks.open.collect { locks.useAll(window) }
        } finally {
            locks.close(window)
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) latest()
        }
    } }
}

/** Whether [folder] is the Safe, or stands behind a PIN: its own, or that of a folder around it. */
internal fun DocTree.isLocked(folder: String?): Boolean = Library.isSafe(folder) || this[folder]?.let { isPrivate(it) } == true

/** Gives [doc] a PIN, or takes it away after asking for it; [onDone] when the dialog is finished, whatever came of it. */
@Composable
fun LockDialog(doc: Doc, onDone: () -> Unit) {
    val context = LocalContext.current
    val locks = remember { Locks.of(context) }
    val library = remember { Library.of(context) }
    // As it was when the dialog opened: it changes before the dialog has gone.
    val lock = remember(doc.id) { (library.tree[doc.id] ?: doc).lock }
    fun set(new: suspend () -> ItemLock?) {
        locks.save(context) {
            val made = new()
            // It stays open if it is: nobody has to enter what they have just made.
            if (made != null) {
                locks.opened(listOf(made.pin))
                locks.change { it.copy(nextFingerprint = made.fingerprint) }
            }
            library.update(doc.id) { it.copy(lock = made, used = System.currentTimeMillis()) }
        }
        onDone()
    }
    if (lock != null) AskPin(
        doc.name, "Enter its PIN to remove it.", lock.pin, onDone, { Pins.matches(it, lock.pin) }, lock.fingerprint
    ) { set { null } }
    else NewPin(
        "Create a PIN",
        "For this ${if (doc.isFolder) "folder" else "document"}, inside PrintJet only. It doesn't encrypt the file, and a copy you share has no PIN: give that a password when you share it.",
        onDone,
        fingerprint = remember { locks.state.value.nextFingerprint && Biometrics.phone.support(context) == Biometrics.Support.READY }
    ) { pin, finger -> set { ItemLock(Pins.keep(pin), finger) } }
}

/**
 * Has the user choose a document of My files and gives it a PIN; one that has a PIN can't be
 * chosen. [onNone] runs instead when there is no document yet.
 */
@Composable
fun rememberPinSetter(onNone: () -> Unit): () -> Unit {
    val library = Library.of(LocalContext.current)
    val kinds = remember { Kind.entries.toSet() }
    // Neither is kept when Android closes PrintJet: the document may be behind a PIN.
    var choosing by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<Doc?>(null) }
    if (choosing && !LocalCovered.current) FileChooser(
        library, kinds, several = false, ticked = emptyList(), problem = { if (it.lock == null) null else "Has a PIN already" },
        onTick = {}, onFile = { choosing = false; chosen = it }, onTicked = {}, onPhone = null, onPhotos = null, onDismiss = { choosing = false }
    )
    chosen?.let { LockDialog(it) { chosen = null } }
    return { if (library.tree.offers(kinds)) choosing = true else onNone() }
}

// ---- The Safe ----

/** Where the user is in the dialogs of the Safe. */
private sealed interface SafeStep {
    class Open(val then: (String) -> Unit) : SafeStep
    class Offer(val then: () -> Unit) : SafeStep
    data object Hide : SafeStep
    data object Show : SafeStep
    data object Hidden : SafeStep
    data object Change : SafeStep
    class ChangeTo(val pin: SafePin) : SafeStep
    data object False : SafeStep
    /** [from] is the PIN that was given as the Safe's own. */
    class FalseOn(val from: SafePin) : SafeStep
    class NewFalse(val from: SafePin, val then: () -> Unit = {}) : SafeStep
    class FalseMade(val then: () -> Unit) : SafeStep
}

/**
 * The dialogs of the Safe. Nobody who knows only the false PIN may find out that it is one:
 * wherever the Safe's PIN is asked, the false one does the same as the real one, for its own Safe.
 */
@Composable
private fun SafeDialogs(step: SafeStep?, go: (SafeStep?) -> Unit) {
    val context = LocalContext.current
    val locks = remember { Locks.of(context) }
    val state by locks.state.collectAsState()
    val close = { go(null) }
    // As it was when the step began: "Remove all PINs" in one of these dialogs still has to say that it worked.
    val hasPin = remember(step) { state.safe != null }
    // These come after the PIN of the Safe. If PrintJet was left meanwhile, somebody else may hold the phone now.
    val leaves = remember(step) { locks.leaves }
    if (locks.leaves != leaves && (step is SafeStep.Offer || step is SafeStep.NewFalse || step is SafeStep.FalseMade || step is SafeStep.FalseOn || step is SafeStep.ChangeTo)) {
        LaunchedEffect(step) { close() }
        return
    }
    fun save(by: suspend () -> Unit) = locks.save(context, by)

    /** The PIN of the Safe, for whatever comes [next]. */
    @Composable
    fun ask(title: String, note: String, next: (SafePin) -> Unit) {
        var which by remember { mutableStateOf<SafePin?>(null) }
        AskPin(title, note, LockState.SAFE, close, isRight = { pin -> locks.askedSafe(pin).also { which = it } != null }) { which?.let(next) }
    }
    when (step) {
        null -> {}
        is SafeStep.Open ->
            if (!hasPin) NewPin(
                "Create a PIN for the Safe",
                "It keeps people out of the Safe in PrintJet; the files aren't encrypted. Forgotten, it can only be removed with your phone's own lock.",
                close
            ) { pin, _ ->
                close()
                save {
                    val kept = Pins.keep(pin)
                    locks.change { it.copy(safe = kept) }
                    go(SafeStep.Offer { locks.opened(safe = Library.SAFE); step.then(Library.SAFE) })
                }
            } else ask("Safe", "Enter its PIN.") { pin ->
                close()
                locks.opened(safe = pin.folder)
                step.then(pin.folder)
            }
        is SafeStep.Offer -> AlertDialog(
            onDismissRequest = { close(); step.then() },
            title = { Text("Add a false PIN?") },
            text = { Text("It opens another Safe, for when someone makes you show yours. You can also do this later, in Settings.") },
            confirmButton = { TextButton(onClick = { go(SafeStep.NewFalse(SafePin.REAL, step.then)) }) { Text("Set a false PIN") } },
            dismissButton = { TextButton(onClick = { close(); step.then() }) { Text("Not now") } }
        )
        is SafeStep.NewFalse -> NewPin(
            "Create a false PIN", "It must be different from the PIN of your Safe.", { close(); step.then() }, key = LockState.NEW_SAFE, problem = { pin -> TAKEN.takeIf { locks.safePin(pin) != null } }
        ) { pin, _ ->
            close()
            save {
                val kept = Pins.keep(pin)
                locks.change { if (step.from == SafePin.REAL) it.copy(decoy = kept, spare = null) else it.copy(spare = kept) }
                go(SafeStep.FalseMade(step.then))
            }
        }
        is SafeStep.FalseMade -> AlertDialog(
            onDismissRequest = { close(); step.then() },
            title = { Text("The false PIN is set") },
            text = { Text("Open the Safe with it and put a few files there that anyone may see. Those in your own Safe don't show.") },
            confirmButton = { TextButton(onClick = { close(); step.then() }) { Text("OK") } }
        )
        SafeStep.False -> ask("False PIN", "Enter the PIN of the Safe.") { pin ->
            val on = if (pin == SafePin.REAL) state.decoy != null else pin == SafePin.FALSE && state.spare != null
            go(if (on) SafeStep.FalseOn(pin) else SafeStep.NewFalse(pin))
        }
        is SafeStep.FalseOn -> AlertDialog(
            onDismissRequest = close,
            title = { Text("The false PIN is on") },
            text = { Text("If you turn it off, what is in its Safe moves to an ordinary folder in My files.") },
            confirmButton = {
                TextButton(onClick = {
                    close()
                    save { locks.removeFalsePin(Library.of(context), step.from) }
                }) { Text("Turn off") }
            },
            dismissButton = { TextButton(onClick = close) { Text("Keep it") } }
        )
        SafeStep.Change -> ask("Change the Safe's PIN", "Enter the PIN you have now.") { go(SafeStep.ChangeTo(it)) }
        is SafeStep.ChangeTo -> NewPin("Create a new PIN", "For the Safe.", close, key = LockState.NEW_SAFE, problem = { pin -> TAKEN.takeIf { locks.safePin(pin) != null } }) { pin, _ ->
            close()
            save {
                val kept = Pins.keep(pin)
                locks.change {
                    when (step.pin) {
                        SafePin.REAL -> it.copy(safe = kept)
                        SafePin.FALSE -> it.copy(decoy = kept)
                        SafePin.SPARE -> it.copy(spare = kept)
                    }
                }
            }
        }
        SafeStep.Hide, SafeStep.Show -> {
            val show = step == SafeStep.Show
            fun flip() {
                go(if (show) null else SafeStep.Hidden)
                save { locks.change { it.copy(safeVisible = show) } }
            }
            if (!hasPin) LaunchedEffect(step) { flip() } else ask(if (show) "Show the Safe" else "Hide the Safe", "Enter its PIN.") { flip() }
        }
        SafeStep.Hidden -> AlertDialog(
            onDismissRequest = close,
            title = { Text("The Safe is hidden") },
            text = { Text("Its files are still there. To show it again, go to Settings, PIN.") },
            confirmButton = { TextButton(onClick = close) { Text("OK") } }
        )
    }
}

/** The Safe, with its dialogs. */
@Composable
fun rememberSafe(): Safe {
    val context = LocalContext.current
    val locks = remember { Locks.of(context) }
    val state by locks.state.collectAsState()
    var step by remember { mutableStateOf<SafeStep?>(null) }
    SafeDialogs(step) { step = it }
    return remember(state.safeVisible) {
        Safe(visible = state.safeVisible, open = { then -> step = SafeStep.Open(then) }, hide = { step = SafeStep.Hide })
    }
}

// ---- Settings ----

/** Settings: the app PIN, the Safe and the PINs of files. */
@Composable
fun LockSettings() {
    val context = LocalContext.current
    val locks = remember { Locks.of(context) }
    val state by locks.state.collectAsState()
    val docs by remember { Library.of(context) }.docs.collectAsState()
    var appPin by remember { mutableStateOf(false) }
    var removing by rememberSaveable { mutableStateOf(false) }
    var step by remember { mutableStateOf<SafeStep?>(null) }
    val hasSafe = state.safe != null

    fun flipSafe() {
        step = if (state.safeVisible) SafeStep.Hide else SafeStep.Show
    }

    Column {
        Panel {
            LockRow("App PIN", "Locks PrintJet when you leave", Icons.Outlined.Password, { appPin = true }, on = state.app != null)
            RowDivider()
            LockRow("Safe", "A folder with a PIN of its own", Icons.Outlined.FolderSpecial, ::flipSafe, on = state.safeVisible)
            RowDivider()
            // It doesn't say whether there is one: that is told only to who knows the PIN.
            LockRow("False PIN", if (hasSafe) "Opens another Safe to show" else "Set up the Safe first", Icons.Outlined.TheaterComedy, { step = SafeStep.False }, hasSafe)
            RowDivider()
            LockRow("Change PIN", if (hasSafe) "The one of the Safe" else "The Safe has none yet", Icons.Outlined.LockReset, { step = SafeStep.Change }, hasSafe)
            RowDivider()
            val any = hasSafe || docs.any { it.lock != null }
            LockRow("Remove all PINs", if (any) "For when you forgot one" else "No file or folder has one", Icons.Outlined.NoEncryption, { removing = true }, any, warn = true)
        }
        Text(
            "A PIN keeps people out of PrintJet's screens. It doesn't encrypt the files. With an app PIN, screenshots of PrintJet are blocked too.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp)
        )
    }

    SafeDialogs(step) { step = it }
    if (removing) RemovePins { removing = false }
    if (appPin) {
        val kept = remember { state.app }
        val close = { appPin = false }
        if (kept != null) AskPin("Turn off the app PIN", "Enter it once more.", LockState.APP, close, { Pins.matches(it, kept) }, state.appFingerprint, forgot = false) {
            close()
            locks.save(context) { locks.change { it.copy(app = null, appFingerprint = false, tries = it.tries - LockState.APP) } }
        } else NewPin(
            "Create a PIN",
            "Remember it well. If you forget it, PrintJet has to be installed again, and My files are lost.",
            close,
            fingerprint = remember { state.nextFingerprint && Biometrics.phone.support(context) == Biometrics.Support.READY }
        ) { pin, finger ->
            close()
            locks.save(context) {
                val new = Pins.keep(pin)
                locks.change { it.copy(app = new, appFingerprint = finger, nextFingerprint = finger) }
            }
        }
    }
}

@Composable
private fun LockRow(title: String, text: String?, icon: ImageVector, onClick: () -> Unit, enabled: Boolean = true, warn: Boolean = false, on: Boolean? = null) {
    val colors = MaterialTheme.colorScheme
    Row2(
        title, text,
        if (on != null) Modifier.toggleable(on, role = Role.Switch) { onClick() } else if (enabled) Modifier else Modifier.alpha(0.5f).semantics { disabled() },
        leading = { Icon(icon, contentDescription = null, tint = if (warn && enabled) colors.error else colors.onSurfaceVariant) },
        onClick = onClick.takeIf { enabled && on == null },
        trailing = on?.let { { Switch(checked = it, onCheckedChange = null) } }
    )
}
