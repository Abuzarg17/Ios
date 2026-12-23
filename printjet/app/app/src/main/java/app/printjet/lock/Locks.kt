package app.printjet.lock

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import app.printjet.files.Doc
import app.printjet.files.DocTree
import app.printjet.files.FilesModel
import app.printjet.files.Library
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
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
    val nextFingerprint: Boolean = true
)

/** Which of the Safe's PINs was typed. */
enum class SafePin(val folder: String) { REAL(Library.SAFE), FALSE(Library.DECOY), SPARE(Library.DECOY_OF_DECOY) }

/**
 * Everything PrintJet knows about PINs: those of the app and the Safe, kept in one file that
 * Android's backup leaves out, and what is open at the moment, which is forgotten when PrintJet
 * closes. The PIN of a document or folder is kept with it ([Doc.lock]).
 */
class Locks internal constructor(internal val file: File) {

    private val disk = AtomicFile(file)
    private val writing = Mutex()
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

    // ---- The app PIN ----

    /** Nothing of PrintJet may show until the app PIN is entered. */
    var isAppLocked by mutableStateOf(_state.value.app != null)
        private set

    /** PrintJet has opened a screen of the phone (camera, files, share), which will cover it in a moment. */
    private var ownScreen = false
    private var behindOwnScreen = false
    private var leftAt: Long? = null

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
        ownScreen = true
    }

    // The activity's life; [now] in milliseconds since the phone started.

    internal fun onPause() {
        behindOwnScreen = ownScreen
        ownScreen = false
    }

    internal fun onStop(now: Long) {
        if (behindOwnScreen && !isAppLocked) leftAt = now else lockApp()
    }

    internal fun onStart(now: Long) {
        if (leftAt?.let { now - it > OWN_SCREEN_MS } == true) lockApp()
        leftAt = null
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
        change { it.copy(safe = null, decoy = null, spare = null) }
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
        LockState(
            pin("app"), o.optBoolean("appFingerprint"), pin("safe"), pin("decoy"), pin("spare"),
            o.optBoolean("safeVisible", true), o.optBoolean("nextFingerprint", true)
        )
    }.onFailure { Log.w("PrintJet", "PINs not read", it) }.getOrDefault(LockState())

    private fun save(s: LockState) {
        val o = JSONObject().put("app", s.app).put("appFingerprint", s.appFingerprint).put("safe", s.safe).put("decoy", s.decoy)
            .put("spare", s.spare).put("safeVisible", s.safeVisible).put("nextFingerprint", s.nextFingerprint)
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
