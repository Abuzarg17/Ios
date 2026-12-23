package app.printjet.imports

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.util.Log
import app.printjet.Paper
import app.printjet.PrintDocument
import app.printjet.docscan.DocScanModel
import app.printjet.files.AutoFolder
import app.printjet.files.Doc
import app.printjet.files.DocNames
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.files.NewDoc
import app.printjet.pdftools.LockedPdfException
import app.printjet.pdftools.PdfTools
import app.printjet.scan.PageStore
import app.printjet.scan.ScanImaging
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where an import is: at work, or waiting for the user. */
sealed interface ImportStep {
    /** Another app sent these: keep them? [long]: it may take a while, so there will be a notification. */
    data class Question(val names: List<String>, val long: Boolean) : ImportStep

    /** [file] of [of], [percent] of the whole. [long] as in [Question]. */
    data class Working(val file: Int, val of: Int, val percent: Int, val long: Boolean = false) : ImportStep

    /** A PDF needs its password; [canSkip]: the others go on without it. */
    data class Password(val name: String, val wrong: Boolean, val canSkip: Boolean) : ImportStep

    /** These can't be opened, or not even read; [canAdd] them anyway, [canSkip]: there are others. */
    data class Doubt(val problems: List<Pair<String, Flaw>>, val canAdd: Boolean, val canSkip: Boolean) : ImportStep

    /** The phone is too full. */
    data object NoRoom : ImportStep

    data class Failed(val reason: String) : ImportStep
}

/** What an import brought: the first of [docs] opens. [notes] are for the user. */
class Imported(val docs: List<Doc>, val from: Incoming, val notes: List<String>)

/**
 * Brings files into My files, one import at a time: asks, copies, looks at each file, asks for
 * passwords, and only then keeps them, all or none. It belongs to the app, not to a screen: it
 * goes on when the screen is left (ImportService shows how far it is), and ui/ImportScreen.kt
 * shows its questions wherever PrintJet is open.
 */
class Importer internal constructor(
    context: Context,
    private val library: Library = Library.of(context),
    private val free: () -> Long = { context.applicationContext.noBackupFilesDir.usableSpace }
) {
    private val app = context.applicationContext
    private val dir = File(app.cacheDir, "imports")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _step = MutableStateFlow<ImportStep?>(null)
    val step: StateFlow<ImportStep?> = _step

    private val _done = MutableStateFlow<Imported?>(null)

    /** The last import, until a screen has [taken] it to open the document. */
    val done: StateFlow<Imported?> = _done

    /** The user is asked whether to cancel: no file is added until they have answered. */
    private val _held = MutableStateFlow(false)
    val held: StateFlow<Boolean> = _held

    private var runner: Job? = null

    @Volatile
    private var current: Turn? = null
    private var answer: CompletableDeferred<String?>? = null
    private val waiting = ArrayDeque<Incoming>()

    init {
        // What an earlier run left when Android closed PrintJet. Every import has a folder of its own.
        val old = dir.listFiles().orEmpty().toList()
        scope.launch(Dispatchers.IO) {
            old.forEach { it.deleteRecursively() }
            PickActivity.clearOld(app)
        }
    }

    /** One import at work; [over] once it has ended, or was cancelled and may still hang on a file of the other app. */
    private class Turn(val run: Run, val job: Job) {
        val over = CompletableDeferred<Unit>()
    }

    /** Whether an import is under way or waits for its turn. */
    val isBusy: Boolean get() = current != null || waiting.isNotEmpty()

    /** Starts an import. If one is at work, this one comes after it; one that only waits for an answer is given up. */
    fun start(incoming: Incoming) {
        waiting += incoming
        if (runner?.isActive == true) {
            if (_step.value.let { it != null && it !is ImportStep.Working }) cancel()
            return
        }
        runner = scope.launch {
            while (true) {
                val run = Run(waiting.removeFirstOrNull() ?: break)
                val turn = Turn(run, scope.launch(start = CoroutineStart.LAZY) { run(run) })
                current = turn
                turn.job.invokeOnCompletion { turn.over.complete(Unit) }
                turn.job.start()
                turn.over.await()
                if (current === turn) current = null
            }
        }
    }

    /** Goes on from a question: yes, or the password that was typed. */
    fun yes(password: String = "") {
        answer?.complete(password)
    }

    /** "Leave out": this file, or the ones that can't be opened, but not the others. */
    fun skip() {
        answer?.complete(null)
    }

    /** Asks whether to cancel, with the work held meanwhile; or goes on with it. */
    fun hold(on: Boolean) {
        _held.value = on
    }

    /** Ends the import; nothing of it stays. */
    fun cancel() {
        val turn = current
        // First these: the next import may start, and ask, before this returns. The turn before the step, see progress().
        current = null
        _step.value = null
        _held.value = false
        if (turn == null) return
        turn.job.cancel()
        // Another app may take minutes over a file; the next import doesn't wait for that.
        scope.launch(Dispatchers.IO) { turn.run.letGo() }
        turn.over.complete(Unit)
    }

    /** PrintJet is left for good: what only waits for an answer is given up, work goes on. */
    fun leave() {
        if (_step.value !is ImportStep.Working) cancel()
    }

    /** Only the first screen that asks gets to open it. */
    fun taken(imported: Imported): Boolean = _done.compareAndSet(imported, null)

    /** Shows [question] and waits; null means [skip]. */
    private suspend fun ask(question: ImportStep): String? {
        val mine = CompletableDeferred<String?>()
        answer = mine
        _step.value = question
        return mine.await()
    }

    private suspend fun run(run: Run) {
        val job = currentCoroutineContext().job
        /** Not once it was cancelled: then the screen belongs to the next import. */
        fun isShown() = current?.job === job
        var brought: Imported? = null
        try {
            brought = run.go()
        } catch (e: CancellationException) {
            run.undo()
            throw e
        } catch (e: Throwable) {
            Log.w("PrintJet", "import failed", e)
            run.undo()
            job.ensureActive()
            // Our own reasons are sentences; others would mean nothing to the user.
            val why = when {
                e is OutOfMemoryError -> "A picture is too big for this phone."
                e.message?.endsWith(".") == true -> e.message!!
                else -> "Something went wrong while reading or saving the files. Try again."
            }
            ask(ImportStep.Failed(why))
        } finally {
            // Two steps: with a change of thread, a cancelled job would leave here and skip the rest.
            withContext(NonCancellable) { withContext(Dispatchers.IO) { run.work.deleteRecursively() } }
            if (isShown()) {
                _step.value = null
                _held.value = false
            }
        }
        if (isShown()) brought?.let { _done.value = it } else run.undo()
    }

    private class NoRoom : Exception()

    /** One import, from the question to the finished documents. */
    private inner class Run(private val from: Incoming) {

        val work = File(dir, UUID.randomUUID().toString())
        private lateinit var job: Job
        private val count = from.files.size + from.texts.size
        private var isLong = count >= LONG_COUNT

        /** To end the wait for a file of another app. */
        private val signal = CancellationSignal()

        @Volatile
        private var reading: Closeable? = null
        private var added = emptyList<Doc>()
        private val notes = mutableListOf<String>()

        /** By the place of the file, so that trying again for want of space doesn't ask again. */
        private val passwords = HashMap<Int, String>()
        private var skipped = emptySet<Int>()
        private var asIs = emptySet<Int>()

        /** Lets go of the file that is being read. Blocking. */
        fun letGo() {
            signal.cancel()
            runCatching { reading?.close() }
        }

        /** What was added; null if every file was left out. */
        suspend fun go(): Imported? {
            job = currentCoroutineContext().job
            // The user chose these in PrintJet and sees at once that something happens; others are asked about first.
            if (!from.foreign) progress(1, 0f)
            val shown = withContext(Dispatchers.IO) { from.files.map { Arrivals.shown(app, it) } }
            val sizes = shown.map { it.size } + from.texts.map { it.length.toLong() }
            isLong = isLong || sizes.sumOf { it ?: 0 } >= LONG_BYTES
            if (from.foreign) {
                val names = shown.map { Arrivals.fileName(it.name, typeOf(it)) } + from.texts.map { "${Arrivals.textName(it)}.txt" }
                ask(ImportStep.Question(names, isLong))
            }
            while (true) {
                try {
                    val docs = bring(shown, sizes)
                    return if (docs.isEmpty()) null else Imported(docs, from, notes.toList())
                } catch (e: NoRoom) {
                    undo()
                    ask(ImportStep.NoRoom)
                }
            }
        }

        suspend fun undo() = withContext(NonCancellable) {
            if (added.isNotEmpty()) library.delete(added.map { it.id })
            added = emptyList()
            notes.clear()
            withContext(Dispatchers.IO) { work.deleteRecursively() }
        }

        private suspend fun bring(shown: List<Shown>, sizes: List<Long?>): List<Doc> {
            need(sizes.filterIndexed { i, _ -> i !in skipped }.sumOf { it ?: 0 })
            progress(1, 0f)

            // PrintJet's own copies first: the sender may take its files back at any time.
            val arrivals = sortedMapOf<Int, Arrival>()
            val problems = sortedMapOf<Int, Pair<String, Flaw>>()
            val locked = mutableListOf<Int>()
            for (i in 0 until count) {
                if (i in skipped) continue
                val name = if (i < shown.size) Arrivals.fileName(shown[i].name, typeOf(shown[i])) else "${Arrivals.textName(from.texts[i - shown.size])}.txt"
                withContext(Dispatchers.IO) {
                    val file = try {
                        if (i < shown.size) copy(from.files[i], File(folder(i), name), i, sizes[i]) else File(folder(i), name).apply { writeText(from.texts[i - shown.size]) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: NoRoom) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("PrintJet", "file not brought in", e)
                        problems[i] = name to Flaw.GONE
                        return@withContext
                    }
                    arrivals[i] = Arrival(file).also { it.asIs = i in asIs }
                    if (i in asIs) return@withContext
                    try {
                        Arrivals.flaw(app, file)?.let { problems[i] = file.name to it }
                    } catch (e: LockedPdfException) {
                        locked += i
                    }
                }
            }

            if (problems.isNotEmpty()) {
                val gone = problems.filterValues { it.second == Flaw.GONE }.keys
                val yes = ask(ImportStep.Doubt(problems.values.toList(), canAdd = gone.isEmpty(), canSkip = problems.size < count - skipped.size))
                if (yes == null) {
                    skipped = skipped + problems.keys
                    problems.keys.forEach { arrivals.remove(it)?.file?.delete() }
                } else {
                    asIs = asIs + problems.keys
                    problems.keys.forEach { arrivals[it]?.asIs = true }
                }
            }

            for (i in locked) if (!unlock(i, arrivals.getValue(i))) {
                skipped = skipped + i
                arrivals.remove(i)?.file?.delete()
            }

            return keep(arrivals.values.toList())
        }

        /** A folder for each file: two may have the same name. */
        private fun folder(i: Int) = File(work, "$i").apply { mkdirs() }

        private suspend fun copy(uri: Uri, to: File, i: Int, size: Long?): File {
            val input = open(uri) ?: throw IOException("nothing there")
            reading = input
            input.use { s ->
                to.outputStream().use { o ->
                    val buffer = ByteArray(1 shl 16)
                    var sum = 0L
                    while (true) {
                        val n = s.read(buffer)
                        if (n < 0) break
                        // The size the sender named may be wrong, or none.
                        if (sum / CHECK != (sum + n) / CHECK) need(0)
                        try {
                            o.write(buffer, 0, n)
                        } catch (e: IOException) {
                            need(0)
                            throw e
                        }
                        sum += n
                        progress(i + 1, COPYING * (i + if (size != null && size > 0) (sum.toFloat() / size).coerceAtMost(1f) else 0f) / count)
                        settled()
                    }
                }
            }
            if (Kind.of(to.extension) != Kind.OTHER) return to
            val ending = Arrivals.ending(to) ?: return to
            return File(to.parentFile, "${to.name}.$ending").also { check(to.renameTo(it)) }
        }

        private fun open(uri: Uri): InputStream? =
            if (uri.scheme == ContentResolver.SCHEME_CONTENT) app.contentResolver.openAssetFileDescriptor(uri, "r", signal)?.createInputStream()
            else app.contentResolver.openInputStream(uri)

        /** Asks for the password until it opens the PDF, or false when it is left out. */
        private suspend fun unlock(i: Int, a: Arrival): Boolean {
            var wrong = false
            while (true) {
                val password = passwords[i] ?: ask(ImportStep.Password(a.file.name, wrong, canSkip = !from.foreign)) ?: return false
                passwords[i] = password
                progress(i + 1, COPYING)
                val open = File(work, "open.part")
                try {
                    withContext(Dispatchers.IO) {
                        need(a.file.length())
                        PdfTools.unlock(a.file, open, password)
                        check(open.renameTo(a.file))
                    }
                } catch (e: LockedPdfException) {
                    passwords.remove(i)
                    wrong = true
                    continue
                } catch (e: IllegalStateException) {
                    if (e is CancellationException) throw e
                    // The right password, but the owner doesn't allow changing the file: it stays as it is.
                    open.delete()
                    a.asIs = true
                    notes += "“${a.file.nameWithoutExtension}” keeps its password: its owner doesn't allow changing it."
                }
                return true
            }
        }

        /** The files that aren't pictures one by one, then all pictures as one document. */
        private suspend fun keep(all: List<Arrival>): List<Doc> {
            val (pages, others) = all.partition { it.isPage }
            val folder = from.folder?.takeIf(library.tree::hasFolder)
            val made = mutableListOf<NewDoc>()
            var n = 0
            fun next() = progress((n + 1).coerceAtMost(all.size), COPYING + (1 - COPYING) * n / all.size)
            for (a in others) {
                next()
                settled()
                val side = if (a.kind == Kind.PDF && !a.asIs) withContext(Dispatchers.IO) {
                    // The pages of a scan are kept a second time, as pictures.
                    need(a.file.length() * 2)
                    PdfTools.init(app)
                    File(work, "side$n").takeIf { ScannedPdf.pages(a.file, PageStore(File(it, Library.SCAN))) }
                } else null
                made += NewDoc(a.file, side = side, take = true)
                n++
            }
            if (pages.isNotEmpty()) {
                val name = pages.singleOrNull()?.file?.nameWithoutExtension ?: DocNames.next(app)
                val side = File(work, "side")
                val pdf = withContext(Dispatchers.IO) {
                    val store = PageStore(File(side, Library.SCAN))
                    for (a in pages) {
                        next()
                        settled()
                        need(a.file.length() * 2)
                        val page = store.newFile()
                        check(a.file.renameTo(page))
                        val added = ScanImaging.addPicture(store, page, 0)
                        // Unlike its look, the picture itself is never changed: the crop can be undone.
                        Sheet.find(added)?.let { c -> store.change(added.id) { it.copy(corners = c).let { p -> p.copy(look = DocScanModel.lastLook(app, p)) } } }
                        n++
                    }
                    n--
                    Pictures.pdf(store, File(work, "pages.pdf"))
                }
                made += NewDoc(pdf, name, side, take = true)
            }
            settled()
            // The files move, what is beside them is copied.
            withContext(Dispatchers.IO) { need(made.sumOf { m -> m.side?.walk()?.sumOf { it.length() } ?: 0 }) }
            // Not to be interrupted before it is written down what was kept, so that it can be taken back.
            withContext(NonCancellable) { added = library.addAll(made, folder) }
            settled()
            return added
        }

        /** Stops here if the import was cancelled, and waits while the user is asked about it. */
        private suspend fun settled() {
            currentCoroutineContext().ensureActive()
            if (_held.value) _held.first { !it }
            currentCoroutineContext().ensureActive()
        }

        private fun progress(file: Int, part: Float) {
            val before = _step.value
            if (current?.job !== job || !job.isActive) return
            if (before !is ImportStep.Working) ImportService.start(app, from.files)
            val now = ImportStep.Working(file, count, (part * 100).toInt().coerceIn(0, 100), isLong)
            // Cancelled on the main thread since the first line: then this must not lie over the next import's question, nor stay for ever.
            if (_step.compareAndSet(before, now) && current?.job !== job) _step.compareAndSet(now, null)
        }

        private fun need(bytes: Long) {
            if (free() < bytes + SPARE) throw NoRoom()
        }

        private fun typeOf(shown: Shown): String? = shown.type?.takeIf { '*' !in it && it != "application/octet-stream" }
            ?: from.type?.takeIf { '*' !in it && count == 1 }
    }

    companion object {
        /** What must stay free on the phone. */
        const val SPARE = 50L shl 20

        /** How often the space is looked at while a file comes in. */
        private const val CHECK = 8L shl 20

        /** The part of the progress for copying; the rest is for keeping. */
        private const val COPYING = 0.6f

        /** From here on an import may take so long that the user leaves PrintJet meanwhile. */
        private const val LONG_COUNT = 10
        private const val LONG_BYTES = 50L shl 20

        @Volatile
        private var one: Importer? = null

        fun of(context: Context): Importer = synchronized(this) {
            one?.takeIf { it.app === context.applicationContext } ?: Importer(context).also { one = it }
        }
    }
}

/** Pictures as a document that can be edited like a scan. Blocking. */
internal object Pictures {

    /** The PDF of [store]'s pages, each on a sheet of the paper usual here, unless it has a size of its own. */
    fun pdf(store: PageStore, out: File): File {
        ScanImaging.writePdf(store.pages.value, out, paper = paper())
        return out
    }

    fun paper(): Paper = if (Paper.defaultFor(Locale.getDefault().country) == Paper.LETTER) Paper.LETTER else Paper.A4
}

/** The open document of the print screen as a new one in My files (AppModel.keep). */
internal suspend fun keepPrinted(context: Context, doc: PrintDocument): Doc {
    val library = Library.of(context)
    // Otherwise only what PrintJet made itself has a folder of its own.
    val folder = doc.into?.takeIf(library.tree::hasFolder) ?: if (doc.word != null) library.folderFor(AutoFolder.CONVERTED) else null
    val pictures = doc.pictures ?: return library.add(checkNotNull(doc.pdfFile), doc.title, folder, from = doc.from)
    val work = File(context.cacheDir, "imports/${UUID.randomUUID()}")
    try {
        val pdf = withContext(Dispatchers.IO) {
            val store = PageStore(File(work, "side/${Library.SCAN}"))
            for (p in pictures) ScanImaging.addPicture(store, p.copyTo(store.newFile()), doc.pictureDpi)
            Pictures.pdf(store, File(work, "pages.pdf"))
        }
        return library.add(pdf, if (pictures.size == 1) doc.title else DocNames.next(context), folder, File(work, "side"), from = doc.from)
    } finally {
        withContext(NonCancellable + Dispatchers.IO) { work.deleteRecursively() }
    }
}
