package app.printjet.lock

import android.content.Context
import android.os.SystemClock
import android.util.AtomicFile
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import app.printjet.files.Doc
import app.printjet.files.DocTree
import app.printjet.files.FilesModel
import app.printjet.files.Library
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** The PINs that aren't a document's own, as [Pins] keeps them, and what was chosen with them. */
data class LockState(
    val app: String? = null,
    val appFingerprint: Boolean = false,
    val safe: String? = null,
    /** The false PIN of the Safe; it opens [Library.DECOY]. */
    val decoy: String? = null,
    /**
     * A false PIN made by somebody who had given the false PIN as the Safe's own. For them all
     * has to look as if theirs were the real one; this opens [Library.DECOY_OF_DECOY].
     */
    val spare: String? = null,
    val safeVisible: Boolean = true,
    /** Whether the last new PIN, of the app, a document or a folder, allowed the fingerprint: the switch of the next one starts with it. */
    val nextFingerprint: Boolean = true,
    /** Wrong PINs, by what they were for: a kept PIN, or one of the keys below. */
    val tries: Map<String, PinTries> = emptyMap()
) {
    /**
     * Notes a try. A right one ends the counting, but not for a Safe: with the false PIN in between
     * one could look for the real one without ever waiting ([Locks.askedSafe]).
     */
    fun tried(key: String, right: Boolean, now: Long): LockState {
        val still = tries.filterValues { !it.isOver(now) }
        return copy(tries = when {
            !right || key == NEW_SAFE -> still + (key to (still[key] ?: PinTries(0, now)).failed(now))
            key != SAFE -> still - key
            else -> still
        })
    }

    companion object {
        const val APP = "app"

        /** Those of the Safe, and each new one for a Safe: there "already in use" tells that it is somebody's. */
        const val SAFE = "safe"
        const val NEW_SAFE = "safe-new"

        /** In place of the Safe's PIN when nobody knows any more what it was: none is right, and only "Remove all PINs" opens it, with the phone's own lock. */
        const val SEALED = "?"
    }
}

/** Which of the Safe's PINs was typed. */
enum class SafePin(val folder: String) { REAL(Library.SAFE), FALSE(Library.DECOY), SPARE(Library.DECOY_OF_DECOY) }

/**
 * Everything PrintJet knows about PINs: those of the app and the Safe, kept in one file that
 * Android's backup leaves out, and what is open at the moment, which is forgotten when PrintJet
 * closes. The PIN of a document or folder is kept with it ([Doc.lock]).
 */
class Locks internal constructor(internal val file: File, private val clock: () -> Long = SystemClock::elapsedRealtime) {

    private val disk = AtomicFile(file)
    private val writing = Mutex()
    private var begunAgain = false
    private val _state = MutableStateFlow(load())
    val state: StateFlow<LockState> = _state

    /** For changes that have to be finished even if the screen that asked for them is gone. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    suspend fun change(by: (LockState) -> LockState) = writing.withLock {
        val new = by(_state.value)
        withContext(Dispatchers.IO) { save(new) }
        _state.value = new
        if (new.app == null) isAppLocked = false
    }

    // ---- Wrong PINs ----

    /** Milliseconds until the next try for [key]. */
    fun waits(key: String): Long = _state.value.tries[key]?.left(clock()) ?: 0

    /** Counted in any case, if only until PrintJet is closed: a full phone would allow guessing without a wait. */
    suspend fun tried(key: String, right: Boolean) {
        if (right && key != LockState.NEW_SAFE && key !in _state.value.tries) return
        val now = clock()
        try {
            change { it.tried(key, right, now) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("PrintJet", "wrong PINs not saved", e)
            _state.update { it.tried(key, right, now) }
        }
    }

    // ---- The app PIN ----

    /** Nothing of PrintJet may show until the app PIN is entered. */
    var isAppLocked by mutableStateOf(_state.value.app != null)
        private set

    init {
        // Waits that began again because the phone was restarted: kept, or closing PrintJet would begin them once more.
        if (begunAgain) scope.launch { runCatching { change { it } }.onFailure { Log.w("PrintJet", "PINs not saved", it) } }
    }

    /** PrintJet has opened a screen of the phone (camera, files, share), which will cover it in a moment. */
    private var ownScreenAt: Long? = null
    private var behindOwnScreen = false
    private var leftAt: Long? = null

    /** The PrintJet windows that aren't behind anything. */
    private val inFront = mutableSetOf<Any>()

    /** How often PrintJet was left: what was asked for before that has to be asked for again. */
    var leaves by mutableIntStateOf(0)
        private set

    /** The screens that show something of the Safe now: no picture of them among the recent apps. */
    private val secret = mutableStateMapOf<Any, Unit>()
    val isSecret: Boolean get() = secret.isNotEmpty()

    fun setSecret(screen: Any, on: Boolean) {
        if (on) secret[screen] = Unit else secret.remove(screen)
    }

    fun unlockApp() {
        isAppLocked = false
    }

    suspend fun awaitUnlocked() {
        snapshotFlow { isAppLocked }.first { !it }
    }

    /**
     * Call this after PrintJet has started a camera, a file picker or a share sheet: coming back
     * from it asks for no PIN, unless it took longer than [OWN_SCREEN_MS].
     */
    fun onOwnScreen() {
        ownScreenAt = clock()
    }

    // The activity's life; [now] in milliseconds since the phone started.

    internal fun onPause() {
        // It comes at once. One that never came, as Android refused it, says nothing about why PrintJet is left later.
        behindOwnScreen = ownScreenAt?.let { clock() - it < OWN_SCREEN_COMES_MS } == true
        ownScreenAt = null
    }

    internal fun onStop(now: Long, window: Any = this) {
        inFront -= window
        ownScreenAt = null
        if (behindOwnScreen && !isAppLocked) leftAt = now else left()
    }

    internal fun onStart(now: Long, window: Any = this) {
        if (leftAt?.let { now - it > OWN_SCREEN_MS } == true) left()
        leftAt = null
        inFront += window
    }

    /** [window] is made anew, which isn't leaving, or it was left before. */
    internal fun onGone(window: Any) {
        inFront -= window
    }

    /**
     * No PIN counts any more. What is open stays, but what a document or tool that stays would keep
     * open, its folder and all else in there, would open without a PIN.
     */
    private fun left() {
        lockApp()
        if (inFront.isNotEmpty()) return
        leaves++
        _open.value = Open()
    }

    internal fun onResume() {
        behindOwnScreen = false
    }

    private fun lockApp() {
        if (_state.value.app != null) isAppLocked = true
    }

    // ---- What is open ----

    /** The kept PINs that were entered, and the folder of the Safe that is open, while something of them is in use. */
    data class Open(val pins: Set<String> = emptySet(), val safe: String? = null)

    private val _open = MutableStateFlow(Open())
    val open: StateFlow<Open> = _open

    fun opened(pins: Collection<String> = emptyList(), safe: String? = null) {
        _open.value = Open(_open.value.pins + pins, safe ?: _open.value.safe)
    }

    /** What each PrintJet window uses: it can be open twice. */
    private val used = LinkedHashMap<Any, Open>()

    /** [window] uses the PINs of [docs] and of the folders around them. [folder] is the open folder. */
    fun use(window: Any, tree: DocTree, docs: List<Doc>, folder: String?) {
        val all = docs.flatMap { tree.around(it) + it }
        val safe = FilesModel.safeOf(folder) ?: all.firstNotNullOfOrNull { d -> d.folder.takeIf(Library::isSafe) }
        used[window] = Open(all.mapNotNull { it.lock?.pin }.toSet(), safe)
    }

    /** Something in [window] may use anything that is open now: a tool at work, or a list to choose from. */
    fun useAll(window: Any) {
        used[window] = _open.value
    }

    /** [window] has gone. What only it used is forgotten in a moment: a tool that gets a document from there may be about to start. */
    fun close(window: Any) {
        used -= window
        scope.launch {
            delay(1000)
            forgetUnused()
        }
    }

    /** Forgets what no window uses. */
    fun forgetUnused() {
        val open = _open.value
        _open.value = Open(open.pins intersect used.values.flatMap { it.pins }.toSet(), open.safe?.takeIf { s -> used.values.any { it.safe == s } })
    }

    // ---- The Safe ----

    /** Which of the Safe's PINs this is; null if none. */
    suspend fun safePin(pin: String): SafePin? = _state.value.let { s ->
        when {
            Pins.matches(pin, s.safe) -> SafePin.REAL
            Pins.matches(pin, s.decoy) -> SafePin.FALSE
            Pins.matches(pin, s.spare) -> SafePin.SPARE
            else -> null
        }
    }

    /** The same for somebody who was asked for it. Only the real one ends the counting of wrong ones. */
    suspend fun askedSafe(pin: String): SafePin? = safePin(pin).also { if (it == SafePin.REAL) forgetTries(LockState.SAFE) }

    private suspend fun forgetTries(key: String) {
        if (key in _state.value.tries) runCatching { change { it.copy(tries = it.tries - key) } }.onFailure { if (it is CancellationException) throw it }
    }

    /** What is in the Safe may be private, but nobody knows its PIN: see [LockState.SEALED]. */
    internal fun seal() {
        if (_state.value.safe != null) return
        fun sealed(s: LockState) = if (s.safe == null) s.copy(safe = LockState.SEALED) else s
        _state.update(::sealed)
        // Another change may be on its way with the state from before.
        scope.launch { runCatching { change(::sealed) }.onFailure { Log.w("PrintJet", "PINs not saved", it) } }
    }

    /**
     * Takes the false PIN of the Safe that [from] opens away; what was behind it moves to an
     * ordinary folder.
     */
    suspend fun removeFalsePin(library: Library, from: SafePin) {
        if (from == SafePin.REAL) empty(library, Library.DECOY)
        empty(library, Library.DECOY_OF_DECOY)
        change { if (from == SafePin.REAL) it.copy(decoy = null, spare = null) else it.copy(spare = null) }
    }

    /**
     * Takes the PINs of all documents and folders away, and those of the Safe, whose files move
     * to ordinary folders. The app PIN stays.
     */
    suspend fun removeAll(library: Library) {
        empty(library, Library.SAFE)
        empty(library, Library.DECOY)
        empty(library, Library.DECOY_OF_DECOY)
        library.docs.value.filter { it.lock != null }.forEach { d -> library.update(d.id) { it.copy(lock = null) } }
        change { it.copy(safe = null, decoy = null, spare = null, tries = it.tries.filterKeys { key -> key == LockState.APP }) }
    }

    /** What was binned from there comes along, still in the bin. */
    private suspend fun empty(library: Library, safe: String) {
        val inside = library.docs.value.filter { it.folder == safe }
        if (inside.isEmpty()) return
        val folder = if (inside.any { it.binned == null }) library.addFolder("Safe").id else null
        library.move(inside.sortedBy { it.place }.map { it.id }, folder)
    }

    // ---- The file ----

    private fun load(): LockState = runCatching {
        if (!file.exists() && !File(file.path + ".bak").exists()) return@runCatching LockState()
        val o = JSONObject(String(disk.readFully()))
        fun pin(key: String) = if (o.isNull(key)) null else o.getString(key)
        val now = clock()
        val kept = o.optJSONObject("tries")?.let { t -> t.keys().asSequence().associateWith { k -> t.getJSONObject(k).let { PinTries(it.getInt("count"), it.getLong("since")) } } }.orEmpty()
        val tries = kept.mapValues { it.value.begunAgain(now) }
        begunAgain = tries != kept
        LockState(
            pin("app"), o.optBoolean("appFingerprint"), pin("safe"), pin("decoy"), pin("spare"),
            o.optBoolean("safeVisible", true), o.optBoolean("nextFingerprint", true), tries
        )
    }.onFailure { Log.w("PrintJet", "PINs not read", it) }.getOrDefault(LockState(safe = LockState.SEALED))

    private fun save(s: LockState) {
        val o = JSONObject().put("app", s.app).put("appFingerprint", s.appFingerprint).put("safe", s.safe).put("decoy", s.decoy)
            .put("spare", s.spare).put("safeVisible", s.safeVisible).put("nextFingerprint", s.nextFingerprint)
            .put("tries", JSONObject(s.tries.mapValues { (_, t) -> JSONObject().put("count", t.count).put("since", t.since) }))
        file.parentFile?.mkdirs()
        val out = disk.startWrite()
        try {
            out.write(o.toString().toByteArray())
            disk.finishWrite(out)
        } catch (e: Exception) {
            disk.failWrite(out)
            throw e
        }
    }

    companion object {
        /** Long enough to photograph a stack of paper or to choose a file. */
        const val OWN_SCREEN_MS = 10 * 60_000L

        /** More than a slow phone needs to show one. */
        private const val OWN_SCREEN_COMES_MS = 10_000L

        @Volatile
        private var one: Locks? = null

        fun of(context: Context): Locks {
            val file = File(context.applicationContext.noBackupFilesDir, "locks.json")
            return one?.takeIf { it.file == file } ?: synchronized(this) {
                one?.takeIf { it.file == file } ?: Locks(file).also { one = it }
            }
        }
    }
}
