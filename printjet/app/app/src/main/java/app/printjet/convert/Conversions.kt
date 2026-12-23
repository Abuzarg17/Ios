package app.printjet.convert

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import app.printjet.UpdateChecker
import app.printjet.files.AutoFolder
import app.printjet.files.Doc
import app.printjet.files.Library
import app.printjet.files.NewDoc
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What to convert. [folder] holds [files], PrintJet's own copies; [from] are the documents of My files they come from; [secret]: a password was typed for one of them; [into]: the folder for the result, if it isn't to stand beside them (ToolHost.into). */
class ConvertOrder(val name: String, val extension: String, val files: List<File>, val folder: File, val to: Format, val ai: Boolean = false, val from: List<Doc> = emptyList(), val known: List<List<String>?> = files.map { null }, val secret: Boolean = false, val into: String? = null)

/** How the conversion of [name] stands. [private]: behind a PIN, so notifications don't name it. */
data class Conversion(val id: Int, val name: String, val from: String, val to: Format, val stage: Stage, val private: Boolean = false) {
    sealed interface Stage {
        /** [progress] from 0 to 1. */
        data class Running(val progress: Float) : Stage

        /** The new document in My files, and the name of its folder. */
        data class Done(val doc: Doc, val folder: String?, /** What the new document lacks, in sentences. */ val notes: List<String> = emptyList()) : Stage
        data class Failed(val message: String) : Stage
    }

    /** "PDF to DOCX". A PDF of several pages becomes a ZIP of JPGs. */
    val change: String get() = "${from.uppercase()} to ${to.extension.uppercase()}"
}

/**
 * The one conversion that runs at a time. It goes on when its screen is left and while other
 * apps are used ([ConvertService] keeps Android from stopping it), and puts what it makes into
 * My files. [state] is that of the running one, or the outcome until the user has seen it.
 */
object Conversions {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var order: ConvertOrder? = null
    private var last = 0

    /** Folders of orders whose screen was left while they ran. */
    private val left = mutableSetOf<File>()

    private val _state = MutableStateFlow<Conversion?>(null)
    val state: StateFlow<Conversion?> = _state

    /** Nothing works any more, not even one that was stopped: for tests, which share this object. */
    internal val atRest: Boolean get() = job?.isCompleted != false

    val running: Boolean get() = _state.value?.stage is Conversion.Stage.Running

    fun folder(context: Context) = File(context.cacheDir, "convert")

    private var tidied = false

    /** Deletes the copies that an earlier run left when Android ended it in the middle: some were made without their password. */
    fun tidy(context: Context) {
        if (tidied) return
        tidied = true
        val old = folder(context).listFiles() ?: return
        scope.launch(Dispatchers.IO) { old.forEach { it.deleteRecursively() } }
    }

    /** Starts [what]; one that still runs is cancelled. From the main thread. */
    fun start(context: Context, what: ConvertOrder) {
        val app = context.applicationContext
        val before = job
        val id = ++last
        order = what
        ConvertNotes.clear(app)
        _state.value = Conversion(id, what.name, what.extension, what.to, Conversion.Stage.Running(0f), what.secret || what.from.any(Library.of(app).tree::isPrivate))
        job = scope.launch {
            val end = try {
                // Also when this one is stopped meanwhile: the next waits for this one only.
                withContext(NonCancellable) { before?.cancelAndJoin() }
                run(app, what) { p -> _state.update { if (it?.id == id) it.copy(stage = Conversion.Stage.Running(p)) else it } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w("PrintJet", "not converted", e)
                Conversion.Stage.Failed(Converters.reason(e, "The file wasn't converted. Try again."))
            } finally {
                if (order === what) order = null
                if (order?.folder != what.folder && left.remove(what.folder)) withContext(NonCancellable + Dispatchers.IO) { what.folder.deleteRecursively() }
            }
            val state = _state.value?.takeIf { it.id == id }?.copy(stage = end) ?: return@launch
            _state.value = state
            if (!UpdateChecker.foreground) ConvertNotes.result(app, state)
        }
        runCatching { ContextCompat.startForegroundService(app, Intent(app, ConvertService::class.java)) }
            .onFailure { Log.w("PrintJet", "converting without a service: ${it.javaClass.simpleName}") }
    }

    private suspend fun run(app: Context, what: ConvertOrder, onProgress: (Float) -> Unit): Conversion.Stage.Done {
        val out = File(folder(app), "out-${System.nanoTime()}")
        val library = Library.of(app)
        val notes = LinkedHashSet<String>()
        var kept: Doc? = null
        try {
            return withContext(Dispatchers.IO) {
                val made = Converters.convert(app, what.files, what.to, out.apply { mkdirs() }, what.name, what.ai, what.known, { notes += it }, onProgress)
                val one = made.singleOrNull() ?: File(out, "pages.zip").also { zip ->
                    // Each goes as soon as it is packed: the phone may not have room for all of them twice.
                    OfficeZip(zip).use { z -> made.forEach { f -> ensureActive(); z.packed(f.name) { o -> f.inputStream().use { it.copyTo(o) } }; f.delete() } }
                }
                ensureActive()
                // From here on it is quick: the file is moved.
                withContext(NonCancellable) {
                    // The source can have been moved, or put in the bin, meanwhile.
                    val source = what.from.firstNotNullOfOrNull { d -> library.tree[d.id]?.takeIf { !library.tree.isBinned(it) } }
                    val folder = what.into?.takeIf(library.tree::hasFolder) ?: source?.folder ?: library.folderFor(AutoFolder.CONVERTED)
                    val doc = library.addAll(listOf(NewDoc(one, what.name, take = true)), folder, what.from).single()
                    kept = doc
                    Conversion.Stage.Done(doc, library.tree[doc.folder]?.name, notes.toList())
                }
            }
        } catch (e: CancellationException) {
            // Stopped at the last moment, when it was in My files already.
            kept?.let { withContext(NonCancellable) { library.delete(listOf(it.id)) } }
            throw e
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { out.deleteRecursively() }
        }
    }

    /** Stops the running one, without a word: nothing of it stays. */
    fun cancel() {
        if (!running) return
        _state.value = null
        job?.cancel()
    }

    /** The user has seen the outcome. */
    fun seen(context: Context) {
        if (running) return
        _state.value = null
        ConvertNotes.clear(context)
    }

    /** The files of an order aren't needed any more by its screen; they go, once a running conversion has finished with them. */
    fun release(folder: File) {
        if (order?.folder == folder) left += folder
        else scope.launch(Dispatchers.IO) { folder.deleteRecursively() }
    }
}
