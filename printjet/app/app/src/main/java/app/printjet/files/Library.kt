package app.printjet.files

import android.content.Context
import android.net.Uri
import app.printjet.pdftools.PdfPictures
import app.printjet.receipt.ReceiptData
import app.printjet.remind.Reminders
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * A file to be kept in My files: under [name] (without extension), with a copy of the folder [side]
 * beside it, in [folder] if not where the others go. [take]: it is needed nowhere else, so it is
 * moved, which is quick and needs no room for a second one.
 */
class NewDoc(val file: File, val name: String = file.nameWithoutExtension, val side: File? = null, val folder: String? = null, val take: Boolean = false)

/**
 * My files: the documents kept inside PrintJet, on this phone only (they are left out of
 * Android's backup, which would send them to Google). Each has a folder of its own with its file
 * and a [side] folder; an index holds the rest. Every change is made under one lock, off the main
 * thread, and [docs] is what the screens show: everything, the bin and the Safe included.
 * [changed] hears of every change once it is on disk.
 */
class Library internal constructor(internal val dir: File, private val changed: (before: List<Doc>, after: List<Doc>) -> Unit = { _, _ -> }) {

    private val lock = Mutex()
    private val index = File(dir, "index.json")

    /** The ids of the folders made by [folderFor]; they stay known after the user deletes them. */
    private val autos = mutableMapOf<String, String>()
    private val _docs = MutableStateFlow(load())
    val docs: StateFlow<List<Doc>> = _docs

    val tree: DocTree get() = DocTree(_docs.value)

    /** The file itself, under the document's own name: tools and other apps see that name. */
    fun fileOf(doc: Doc): File = File(File(dir, doc.id), doc.fileName)

    fun uriOf(doc: Doc): Uri = Uri.fromFile(fileOf(doc))

    /**
     * What PrintJet keeps beside a document's file: a scan's pages ([SCAN]), the text read
     * (text/DocText.kt), a receipt's data. Copied with the document; it goes when something else
     * replaces the file, as it wouldn't fit any more. Only the data of receipts stays with its
     * pages ([replace]). It may not exist yet.
     */
    fun side(doc: Doc): File = File(File(dir, doc.id), SIDE)

    /**
     * Keeps a copy of [file], under its own name or [name] (without extension). A name that is
     * taken gets a number. [side] is copied too, as the document's side folder.
     *
     * [from] are the documents and folders it was made from. It is as private as they are: it gets
     * the first PIN among them, and leaves neither the Safe nor a locked folder ([DocTree.placeFor]).
     */
    suspend fun add(
        file: File, name: String = file.nameWithoutExtension, folder: String? = null, side: File? = null, from: List<Doc> = emptyList(), set: (Doc) -> Doc = { it }
    ): Doc = addAll(listOf(NewDoc(file, name, side)), folder, from, set).single()

    /** Several at once, in one change: all of them, or none if one fails or the caller is cancelled between two. */
    suspend fun addAll(
        files: List<NewDoc>, folder: String? = null, from: List<Doc> = emptyList(), set: (Doc) -> Doc = { it }
    ): List<Doc> = addAll(files, folder, from, set, currentCoroutineContext())

    private suspend fun addAll(files: List<NewDoc>, folder: String?, from: List<Doc>, set: (Doc) -> Doc, caller: CoroutineContext): List<Doc> = change { before ->
        val tree = DocTree(before)
        val sources = from.map { tree[it.id] ?: it }.flatMap { if (it.isFolder) listOf(it) + tree.under(it.id) else listOf(it) }
        val lock = sources.firstNotNullOfOrNull { it.lock }
        var docs = before
        val made = mutableListOf<Doc>()
        for (f in files) {
            caller.ensureActive()
            val at = tree.placeFor(sources, f.folder ?: folder)
            val doc = set(
                Doc(
                    id = UUID.randomUUID().toString(), name = free(clean(f.name), f.file.extension, false, at, docs), extension = f.file.extension.lowercase(),
                    size = f.file.length(), pages = pagesIn(f.file), created = System.currentTimeMillis(), folder = at, place = nextPlace(at, docs),
                    scanned = f.side.hasScan(), lock = lock
                )
            )
            keepNew(doc) { to ->
                f.side?.takeIf { it.isDirectory }?.copyRecursively(File(to, SIDE))
                val file = File(to, doc.fileName)
                // Last: from here on nothing of this one can fail.
                if (f.take && f.file.renameTo(file)) orElse { (file.takeIf { it.exists() } ?: fileOf(doc)).renameTo(f.file) } else f.file.copyTo(file)
            }
            made += doc
            docs = docs + doc
        }
        made.forEach { ready(it) }
        docs to made
    }

    suspend fun addFolder(name: String, folder: String? = null, set: (Doc) -> Doc = { it }): Doc = change { docs ->
        val doc = set(newFolder(name, folder, docs))
        (docs + doc) to doc
    }

    private fun newFolder(name: String, folder: String?, docs: List<Doc>) = Doc(
        id = UUID.randomUUID().toString(), name = free(clean(name), "", true, folder, docs), extension = "", size = 0, pages = 0,
        created = System.currentTimeMillis(), folder = folder, isFolder = true, place = nextPlace(folder, docs)
    )

    /**
     * The folder for new documents of one kind, made when the first one comes; the user may rename
     * or move it. Once they have deleted it, it isn't made again: null, the top.
     */
    suspend fun folderFor(kind: AutoFolder): String? = change { docs ->
        val made = autos[kind.name]
        if (made != null) {
            val tree = DocTree(docs)
            docs to made.takeIf { id -> tree[id]?.let { !tree.isBinned(it) } == true }
        } else {
            val folder = newFolder(kind.title, null, docs)
            autos[kind.name] = folder.id
            orElse { autos.remove(kind.name) }
            (docs + folder) to folder.id
        }
    }

    /** What [folder] is the automatic folder for; deleting it means that such documents go to the top from then on. */
    fun autoOf(folder: Doc): AutoFolder? = AutoFolder.entries.firstOrNull { autos[it.name] == folder.id }

    /**
     * The document whose file this is, if it is one of ours: a tool that started with it can replace
     * it. Also under a name it had before: it can get a new one while a tool has it open.
     */
    fun docAt(uri: Uri?): Doc? {
        val id = fileAt(uri)?.takeIf { it.parentFile?.parentFile == home }?.parentFile?.name ?: return null
        return docs.value.firstOrNull { it.id == id && !it.isFolder }
    }

    /** Where [file] is now: the file of a document gets another name with it ([docAt]). Any other file is where it was. */
    fun fileNow(file: File): File = docAt(Uri.fromFile(file))?.let(::fileOf) ?: file

    private val home by lazy { dir.canonicalFile }

    private fun fileAt(uri: Uri?): File? = uri?.takeIf { it.scheme == "file" }?.path?.let { File(it).canonicalFile }

    /** What loose files were made from, by their paths; see [madeFrom]. */
    private val origins = ConcurrentHashMap<String, Origin>()

    private class Origin(val docs: List<Doc>, val secret: Boolean)

    private fun originOf(uri: Uri): Origin? = fileAt(uri)?.let { origins[it.path] }

    /**
     * Notes that [file], which isn't in My files, was made from [docs]: some of their pages for
     * another tool, or an unlocked copy. It is as private as they are, and so is what is made from
     * it ([sourcesOf]). To be called for every such file, also when it comes from elsewhere: the
     * names of files in the cache are used again. [secret]: a password was typed to open what it
     * was made from, or it was scanned for the Safe or a locked folder. Known as long as PrintJet
     * runs: whoever keeps something for later asks before that.
     */
    fun madeFrom(file: File, docs: List<Doc>, secret: Boolean = false) {
        if (docs.isEmpty() && !secret) origins.remove(file.canonicalPath) else origins[file.canonicalPath] = Origin(docs, secret)
    }

    /** The documents of My files behind [files]: the files themselves, or what they were made from. */
    fun sourcesOf(files: List<Uri>): List<Doc> = files.flatMap { uri ->
        docAt(uri)?.let(::listOf) ?: originOf(uri)?.docs.orEmpty().map { tree[it.id] ?: it }
    }.distinctBy { it.id }

    /**
     * Whether one of [files] is a private document ([DocTree.isPrivate]), or was made from one or
     * opened with a password ([madeFrom]). What a tool keeps in case Android closes PrintJet must hold nothing of it:
     * whoever opens the tool next would see it without the PIN.
     */
    fun isPrivate(files: List<Uri>): Boolean = sourcesOf(files).any(tree::isPrivate) || files.any { originOf(it)?.secret == true }

    /**
     * Puts [file] in the place of a document's file; its name, folder and everything else stay,
     * but for what [set] changes. [side] becomes its side folder; without it the old one goes.
     * Null if the document is gone.
     */
    suspend fun replace(id: String, file: File, side: File? = null, set: (Doc) -> Doc = { it }): Doc? = replace(id, file, side, null, set)

    /**
     * The same after pages came, went or moved: [pages] says for each of the new ones which of the
     * old ones it is, null for one from elsewhere. The data of receipts goes with them. If it isn't
     * said they are taken for the same, as long as there are as many.
     */
    suspend fun replace(id: String, file: File, side: File?, pages: List<Int?>?, set: (Doc) -> Doc = { it }): Doc? = change { docs ->
        val old = docs.firstOrNull { it.id == id && !it.isFolder } ?: return@change docs to null
        check(file.extension.equals(old.extension, ignoreCase = true)) { "This is another type of file." }
        val part = part(id)
        val count = pagesIn(file)
        part.deleteRecursively()
        orElse { part.deleteRecursively() }
        keep(part) {
            file.copyTo(File(part, "file"))
            side?.takeIf { it.isDirectory }?.copyRecursively(File(part, SIDE))
            if (pages != null || ReceiptData.isSame(old.pages, count)) ReceiptData.follow(side(old), File(part, SIDE), pages)
        }
        val new = set(old.copy(size = file.length(), pages = count, changed = System.currentTimeMillis(), scanned = side.hasScan()))
        check(File(part, "file").renameTo(fileOf(old))) { "The file couldn't be replaced." }
        side(old).deleteRecursively()
        File(part, SIDE).renameTo(side(old))
        part.deleteRecursively()
        docs.map { if (it.id == id) new else it } to new
    }

    /** Changes one document's or folder's entry, its name and folder included; null if it is gone. */
    suspend fun update(id: String, by: (Doc) -> Doc): Doc? = change { docs ->
        val old = docs.firstOrNull { it.id == id } ?: return@change docs to null
        var new = by(old)
        if (new.name != old.name || new.folder != old.folder) new = new.copy(name = free(clean(new.name), new.extension, new.isFolder, new.folder, docs - old))
        rename(old, new, "The file couldn't be renamed.")
        docs.map { if (it.id == id) new else it } to new
    }

    /** Moves documents and folders to the end of [folder] (null: the top). A folder can't go into itself. */
    suspend fun move(ids: Collection<String>, folder: String?) = change { all ->
        var docs = all
        for (id in ids) {
            val old = docs.firstOrNull { it.id == id } ?: continue
            if (old.isFolder && (id == folder || DocTree(docs)[folder]?.let { f -> DocTree(docs).around(f).any { it.id == id } } == true)) continue
            if (old.folder == folder) continue
            val new = old.copy(folder = folder, place = nextPlace(folder, docs), name = free(old.name, old.extension, old.isFolder, folder, docs - old))
            rename(old, new, "The file couldn't be moved.")
            docs = docs.map { if (it.id == id) new else it }
        }
        docs to Unit
    }

    /** Copies documents, and folders with all they hold, to the end of [folder]; returns the copies. PINs come along, reminders and stars don't. Can be cancelled at any time: then nothing of it stays. */
    suspend fun copy(ids: Collection<String>, folder: String?): List<Doc> = copy(ids, folder, currentCoroutineContext())

    private suspend fun copy(ids: Collection<String>, folder: String?, caller: CoroutineContext): List<Doc> = change { all ->
        val before = DocTree(all)
        var docs = all
        val made = mutableListOf<Doc>()
        fun copy(old: Doc, to: String?): Doc {
            caller.ensureActive()
            val now = System.currentTimeMillis()
            val new = old.copy(
                id = UUID.randomUUID().toString(), folder = to, created = now, changed = now, place = nextPlace(to, docs), binned = null, reminder = null, starred = false,
                name = free(old.name, old.extension, old.isFolder, to, docs)
            )
            if (!old.isFolder) keepNew(new) { to ->
                copyFile(fileOf(old), File(to, new.fileName), caller)
                val side = side(old)
                side.walk().filter { it.isFile }.forEach { copyFile(it, File(File(to, SIDE), it.relativeTo(side).path), caller) }
            }
            docs = docs + new
            made += new
            // The children as they were: a folder copied into itself holds what it held before.
            if (old.isFolder) before.children(old.id).forEach { copy(it, new.id) }
            return new
        }
        val tops = ids.mapNotNull { before[it] }.map { copy(it, folder) }
        caller.ensureActive()
        made.forEach { if (!it.isFolder) ready(it) }
        docs to tops
    }

    /** The user's own order for what is in one folder. */
    suspend fun arrange(ids: List<String>) = change { docs ->
        val places = ids.withIndex().associate { (i, id) -> id to i }
        docs.map { d -> places[d.id]?.let { d.copy(place = it) } ?: d } to Unit
    }

    /**
     * Puts documents into a new folder with one of them, [onto], in the place where that one is;
     * returns the folder. Null if [onto] is gone.
     */
    suspend fun gather(ids: Collection<String>, onto: String, name: String): Doc? = change { all ->
        val there = all.firstOrNull { it.id == onto && !it.isFolder } ?: return@change all to null
        val folder = newFolder(name, there.folder, all).copy(place = there.place)
        var docs = all + folder
        for (id in listOf(onto) + (ids - onto)) {
            val old = docs.firstOrNull { it.id == id && !it.isFolder } ?: continue
            val new = old.copy(folder = folder.id, place = nextPlace(folder.id, docs), name = free(old.name, old.extension, false, folder.id, docs - old))
            rename(old, new, "The file couldn't be moved.")
            docs = docs.map { if (it.id == id) new else it }
        }
        docs to folder
    }

    /**
     * Writes something into a document's [side] folder that was made from its file. Not if the
     * file has changed since, or the document is gone: then it wouldn't fit any more.
     */
    suspend fun beside(doc: Doc, write: (side: File) -> Unit) = change { docs ->
        if (docs.any { it.id == doc.id && it.changed == doc.changed }) write(side(doc).apply { mkdirs() })
        docs to Unit
    }

    /** Into the bin: they can be brought back until they are deleted. */
    suspend fun bin(ids: Collection<String>) = change { docs ->
        val now = System.currentTimeMillis()
        docs.map { if (it.id in ids) it.copy(binned = now) else it } to Unit
    }

    /**
     * Out of the bin, back to where they were; to the top if that folder is gone or in the bin
     * itself, as it is for something out of a binned folder. What was in the Safe stays in it.
     */
    suspend fun restore(ids: Collection<String>) = change { all ->
        var docs = all
        for (id in ids) {
            val tree = DocTree(docs)
            val old = tree[id]?.takeIf(tree::isBinned) ?: continue
            val there = old.folder == null || isSafe(old.folder) || tree[old.folder]?.let { !tree.isBinned(it) } == true
            val folder = if (there) old.folder else tree.root(old)
            val new = old.copy(binned = null, folder = folder, place = nextPlace(folder, docs), name = free(old.name, old.extension, old.isFolder, folder, docs - old))
            rename(old, new, "The file couldn't be restored.")
            docs = docs.map { if (it.id == id) new else it }
        }
        docs to Unit
    }

    /** Deletes documents, and folders with all they hold, for good. */
    suspend fun delete(ids: Collection<String>) = change { docs ->
        val gone = ids.toMutableSet()
        while (gone.addAll(docs.filter { it.folder in gone }.map { it.id })) { /* the folders within */ }
        gone.forEach { File(dir, it).deleteRecursively() }
        docs.filterNot { it.id in gone } to Unit
    }

    /**
     * A change that was asked for is carried through, also when the screen that asked goes away
     * meanwhile. If it fails, or its list can't be written, what it did to files is taken back.
     */
    private suspend fun <T> change(by: Steps.(List<Doc>) -> Pair<List<Doc>, T>): T = withContext(NonCancellable + Dispatchers.IO) {
        lock.withLock {
            dir.mkdirs()
            val before = _docs.value
            val steps = Steps()
            val (docs, result) = try {
                steps.by(before).also { (docs, _) -> if (docs != before) save(docs) }
            } catch (e: Throwable) {
                steps.takeBack()
                throw e
            }
            _docs.value = docs
            changed(before, docs)
            result
        }
    }

    /** What one change does to files, and the way back: the last step first. */
    private inner class Steps {
        private val back = ArrayDeque<() -> Unit>()

        fun orElse(by: () -> Unit) = back.addFirst(by)

        fun takeBack() = back.forEach { runCatching(it) }

        /** The file goes by the document's name. */
        fun rename(old: Doc, new: Doc, problem: String) {
            if (old.isFolder || new.fileName == old.fileName) return
            check(fileOf(old).renameTo(fileOf(new))) { problem }
            orElse { fileOf(new).renameTo(fileOf(old)) }
        }

        /** Writes the folder of a new document. It isn't one before it is [ready]: PrintJet may be closed halfway. */
        fun keepNew(doc: Doc, write: (folder: File) -> Unit) {
            orElse { part(doc.id).deleteRecursively(); File(dir, doc.id).deleteRecursively() }
            keep(part(doc.id), write)
        }

        fun ready(doc: Doc) = check(part(doc.id).renameTo(File(dir, doc.id))) { "The file couldn't be kept." }
    }

    /** A document's folder while it is written. */
    private fun part(id: String) = File(dir, "$id.part")

    /** Writes files into [folder]; if that fails, nothing of them stays. */
    private fun keep(folder: File, write: (folder: File) -> Unit) = runCatching { folder.mkdirs(); write(folder) }.getOrElse {
        folder.deleteRecursively()
        if (it is CancellationException) throw it
        error("The file couldn't be kept. The phone may be full.")
    }

    /** In blocks: a long video can be cancelled too. */
    private fun copyFile(from: File, to: File, caller: CoroutineContext) {
        to.parentFile?.mkdirs()
        from.inputStream().use { source ->
            to.outputStream().use { target ->
                val block = ByteArray(1 shl 18)
                while (true) {
                    caller.ensureActive()
                    val n = source.read(block)
                    if (n < 0) break
                    target.write(block, 0, n)
                }
            }
        }
    }

    private fun free(name: String, extension: String, isFolder: Boolean, folder: String?, docs: List<Doc>): String {
        val tree = DocTree(docs)
        if (!tree.isTaken(name, extension, isFolder, folder)) return name
        return generateSequence(1) { it + 1 }.map { "$name ($it)" }.first { !tree.isTaken(it, extension, isFolder, folder) }
    }

    private fun nextPlace(folder: String?, docs: List<Doc>): Int = (docs.filter { it.folder == folder }.maxOfOrNull { it.place } ?: -1) + 1

    /** The index, without files that are gone, and with files that it doesn't know (it was damaged, or never written). */
    private fun load(): List<Doc> {
        // PrintJet was closed while these were written.
        dir.listFiles { f -> f.isDirectory && f.extension == "part" }?.forEach { it.deleteRecursively() }
        val known = runCatching {
            val saved = JSONObject(index.readText())
            saved.optJSONObject("autos")?.let { o -> o.keys().forEach { autos[it] = o.getString(it) } }
            val a = saved.getJSONArray("docs")
            (0 until a.length()).map { Doc.of(a.getJSONObject(it)) }
        }.getOrDefault(emptyList()).filter { it.isFolder || fileOf(it).isFile }
        val ids = known.map { it.id }.toSet()
        val found = dir.listFiles { f -> f.isDirectory && f.name !in ids }.orEmpty().sortedBy { it.lastModified() }.mapNotNull { folder ->
            folder.listFiles()?.singleOrNull { it.isFile }?.let { f ->
                Doc(folder.name, f.nameWithoutExtension, f.extension, f.length(), pagesIn(f), f.lastModified(), scanned = File(folder, SIDE).hasScan())
            }
        }
        return (known + found).map { if (it.folder == null || isSafe(it.folder) || it.folder in ids) it else it.copy(folder = null) }
    }

    private fun save(docs: List<Doc>) {
        val part = File(dir, "index.json.part")
        val text = JSONObject().put("docs", JSONArray(docs.map { it.toJson() })).put("autos", JSONObject(autos.toMap())).toString()
        check(runCatching { part.writeText(text) }.isSuccess && part.renameTo(index)) { "The list of files couldn't be saved. The phone may be full." }
    }

    companion object {
        /** A document's [side] folder. */
        private const val SIDE = "side"

        /** In the side folder: the pages of a scan, as a PageStore. */
        const val SCAN = "scan"

        /**
         * The Safe is a folder without an entry of its own: its documents have this as their
         * [Doc.folder]. The one that the false PIN opens is another. See lock/Safe.kt.
         */
        const val SAFE = "safe"
        const val DECOY = "safe-2"

        /** The one behind a false PIN that was made with the false PIN itself. */
        const val DECOY_OF_DECOY = "safe-3"

        /** Whether [folder] is the id of a Safe, whichever PIN opens it. */
        fun isSafe(folder: String?): Boolean = folder == SAFE || folder == DECOY || folder == DECOY_OF_DECOY

        private fun File?.hasScan() = this != null && File(this, SCAN).isDirectory

        /**
         * [name] without what a file's name can't have, and not longer than Android allows (255 bytes with the rest).
         * [ending] says what a new file is, such as " page 3": it stays when a long name is cut.
         */
        fun clean(name: String, ending: String = ""): String {
            // Through bytes: half an emoji, which is what a cut can leave, becomes a "?". Kept, its file wouldn't be found again.
            fun plain(text: String) = String(text.toByteArray()).map { if (it < ' ' || it in "/\\:*?\"<>|") ' ' else it }.joinToString("")
            var n = plain(name).trimStart(' ', '.').take(LONGEST)
            val end = plain(ending)
            while (n.isNotEmpty() && (n + end).toByteArray().size > LONGEST) n = n.dropLast(1)
            return (plain(n).trimEnd().ifEmpty { "Document" } + end).trimEnd()
        }

        /** Bytes of a name; a number in brackets, the extension and ".part" come after it. */
        private const val LONGEST = 200

        @Volatile
        private var one: Library? = null

        fun of(context: Context): Library {
            val app = context.applicationContext
            val dir = File(app.noBackupFilesDir, "library")
            return one?.takeIf { it.dir == dir } ?: synchronized(this) {
                one?.takeIf { it.dir == dir } ?: Library(dir) { before, after -> Reminders.changed(app, before, after) }.also {
                    one = it
                    // Android forgets alarms when PrintJet is stopped in the phone's settings.
                    Reminders.changed(app, emptyList(), it.docs.value)
                }
            }
        }

        /** 0 for a file without pages, or locked with a password. */
        private fun pagesIn(file: File): Int =
            if (!file.extension.equals("pdf", ignoreCase = true)) 0 else runCatching { PdfPictures.use(file) { it.count } }.getOrDefault(0)
    }
}
