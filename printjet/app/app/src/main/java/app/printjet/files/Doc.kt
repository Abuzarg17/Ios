package app.printjet.files

import android.webkit.MimeTypeMap
import org.json.JSONObject

/** What a file is, by its extension. */
enum class Kind(val label: String, private vararg val extensions: String) {
    PDF("PDF", "pdf"),
    PICTURE("Picture", "jpg", "jpeg", "png", "webp", "heic", "heif", "gif", "bmp"),
    WORD("Word", "docx", "doc", "docm", "dotx", "rtf", "odt"),
    EXCEL("Excel", "xlsx", "xls", "csv", "ods"),
    SLIDES("PowerPoint", "pptx", "ppt", "pps", "pot", "odp"),
    TEXT("Text", "txt", "md", "log", "html", "htm", "xml"),
    ARCHIVE("Archive", "zip", "rar", "7z", "tar", "gz", "tgz"),
    MEDIA("Sound or video", "mp3", "oga", "ogg", "opus", "m4a", "wav", "mp4", "webm", "3gp", "3gpp"),
    OTHER("File");

    /** For Android's file picker; [OTHER] stands for anything. */
    val mimes: List<String>
        get() = when (this) {
            PICTURE -> listOf("image/*")
            MEDIA -> listOf("audio/*", "video/*")
            TEXT -> listOf("text/*", "application/xml")
            OTHER -> listOf("*/*")
            else -> extensions.map(::mime).filter { it != "application/octet-stream" }.distinct()
        }

    /** The same for only those of its endings that are [fit]. */
    fun mimes(fit: (String) -> Boolean): List<String> = if (extensions.all(fit)) mimes else
        extensions.filter(fit).flatMap {
            when (it) {
                "rtf" -> listOf(mime(it), "text/rtf")
                // As WordFile.pickerTypes: Android compares types letter by letter, and some apps write this one in small letters.
                "docm" -> listOf("application/vnd.ms-word.document.macroEnabled.12", "application/vnd.ms-word.document.macroenabled.12")
                else -> listOf(mime(it))
            }
        }.filter { it != "application/octet-stream" }.distinct()

    companion object {
        fun of(extension: String): Kind = extension.lowercase().let { e -> entries.firstOrNull { e in it.extensions } ?: OTHER }

        fun mime(extension: String): String = when (val e = extension.lowercase()) {
            "pdf" -> "application/pdf"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "txt" -> "text/plain"
            "csv" -> "text/csv"
            "zip" -> "application/zip"
            "doc" -> "application/msword"
            "rtf" -> "application/rtf"
            "xls" -> "application/vnd.ms-excel"
            "ppt", "pps", "pot" -> "application/vnd.ms-powerpoint"
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            else -> MimeTypeMap.getSingleton()?.getMimeTypeFromExtension(e) ?: "application/octet-stream"
        }

        /** The other way round: the usual extension for a type PrintJet knows; null for any other. */
        fun extension(mime: String): String? {
            val m = mime.lowercase().substringBefore(';').trim()
            return entries.firstNotNullOfOrNull { k -> k.extensions.firstOrNull { mime(it) == m } }
                ?: MimeTypeMap.getSingleton()?.getExtensionFromMimeType(m)?.takeIf { of(it) != OTHER }
        }
    }
}

/** The PIN of one document or folder: [pin] is what lock/Pins.kt keeps of it, never the PIN itself. */
data class ItemLock(val pin: String, val fingerprint: Boolean)

/** A reminder on a document: when, the words to show, and at most one second time. */
data class Reminder(val at: Long, val text: String = "", val again: Long? = null)

/** A document or a folder in My files; [name] is without the extension, and safe as a file's name. */
data class Doc(
    val id: String,
    val name: String,
    /** Empty for a folder. */
    val extension: String,
    val size: Long,
    /** 0 if it has none, or it isn't known. */
    val pages: Int,
    val created: Long,
    /** When its content last changed. */
    val changed: Long = created,
    /** The id of the folder it is in; null at the top. */
    val folder: String? = null,
    val isFolder: Boolean = false,
    /** A folder's picture, by the name the folder dialog gave it. */
    val icon: String? = null,
    /** Its place in the user's own order. */
    val place: Int = 0,
    val starred: Boolean = false,
    /** It carries a signature, or was shared from here: My files can be filtered by these. */
    val signed: Boolean = false,
    val shared: Boolean = false,
    /** Made by scanning, and its pages can still be edited (see Library.side). */
    val scanned: Boolean = false,
    /** When it was put in the bin. What is in a binned folder has no time of its own. */
    val binned: Long? = null,
    val lock: ItemLock? = null,
    val reminder: Reminder? = null,
    /** When it was last opened, renamed, locked or shared; 0 before the first time. */
    val used: Long = 0
) {
    val kind: Kind get() = Kind.of(extension)
    val mime: String get() = Kind.mime(extension)
    val fileName: String get() = if (extension.isEmpty()) name else "$name.$extension"

    internal fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("extension", extension).put("size", size).put("pages", pages)
        .put("created", created).put("changed", changed).put("folder", folder).put("isFolder", isFolder).put("icon", icon).put("place", place)
        .put("starred", starred).put("signed", signed).put("shared", shared).put("scanned", scanned).put("binned", binned)
        .put("lock", lock?.let { JSONObject().put("pin", it.pin).put("fingerprint", it.fingerprint) })
        .put("reminder", reminder?.let { JSONObject().put("at", it.at).put("text", it.text).put("again", it.again) }).put("used", used)

    internal companion object {
        fun of(o: JSONObject): Doc {
            fun text(key: String) = if (o.isNull(key)) null else o.getString(key)
            fun time(o: JSONObject, key: String) = if (o.isNull(key)) null else o.getLong(key)
            return Doc(
                id = o.getString("id"), name = o.getString("name"), extension = o.getString("extension"), size = o.getLong("size"), pages = o.getInt("pages"),
                created = o.getLong("created"), changed = o.optLong("changed", o.getLong("created")), folder = text("folder"), isFolder = o.optBoolean("isFolder"),
                icon = text("icon"), place = o.optInt("place"), starred = o.optBoolean("starred"), signed = o.optBoolean("signed"),
                shared = o.optBoolean("shared"), scanned = o.optBoolean("scanned"), binned = time(o, "binned"),
                lock = o.optJSONObject("lock")?.let { ItemLock(it.getString("pin"), it.optBoolean("fingerprint")) },
                reminder = o.optJSONObject("reminder")?.let { Reminder(it.getLong("at"), it.optString("text"), time(it, "again")) }, used = o.optLong("used")
            )
        }
    }
}

/** My files as a tree, for the questions the screens ask about it. */
class DocTree(val docs: List<Doc>) {

    private val byId = docs.associateBy { it.id }
    private val inside = docs.groupBy { it.folder }

    operator fun get(id: String?): Doc? = byId[id]

    /** What is in a folder (null: at the top) and not in the bin, in the user's own order. */
    fun children(folder: String?): List<Doc> = inside[folder].orEmpty().filter { it.binned == null }.sortedBy { it.place }

    /** Everything in a folder, also in the folders within it, without what was binned from there. */
    fun under(folder: String?): List<Doc> = children(folder).flatMap { if (it.isFolder) listOf(it) + under(it.id) else listOf(it) }

    /** [docs] with everything that goes when they are deleted for good: what was binned out of a folder earlier is still in it. */
    fun allOf(docs: List<Doc>): List<Doc> {
        val all = LinkedHashMap<String, Doc>()
        fun add(some: List<Doc>) { for (d in some) if (all.put(d.id, d) == null && d.isFolder) add(inside[d.id].orEmpty()) }
        add(docs)
        return all.values.toList()
    }

    /**
     * What a list of everything from [folder] on shows (filters, search, recent documents): also
     * what is in the folders within it, but nothing out of a locked one. The locked one itself is there.
     */
    fun open(folder: String?): List<Doc> = children(folder).flatMap { if (it.isFolder && it.lock == null) listOf(it) + open(it.id) else listOf(it) }

    /** How many things a folder holds. */
    fun items(folder: Doc): Int = children(folder.id).size

    /** The documents of all folders that aren't locked, the last used first. */
    fun recent(): List<Doc> = DocSort.RECENT.of(open(null).filter { !it.isFolder })

    /** Where [doc] is, whatever folders are around it: null for My files, or one of the Safes. */
    fun root(doc: Doc): String? = (around(doc).firstOrNull() ?: doc).folder.takeIf(Library::isSafe)

    /**
     * What was put in the bin from My files (null), or from the Safe: that stays behind the PIN of
     * the Safe. The last binned first.
     */
    fun binOf(root: String?): List<Doc> = docs.filter { it.binned != null && root(it) == root }.sortedByDescending { it.binned }

    /**
     * [doc] as the bin may show it: without its name, and locked, while a locked folder around it
     * isn't among the [open] ones. What was behind a folder's PIN stays so in the bin.
     */
    fun veil(doc: Doc, open: Set<String>): Doc =
        around(doc).lastOrNull { it.lock != null && it.id !in open }?.let { doc.copy(name = "From a locked folder", lock = it.lock) } ?: doc

    /** The folders around [doc], the outermost first. */
    fun around(doc: Doc): List<Doc> = generateSequence(byId[doc.folder]) { byId[it.folder] }.take(MAX_DEPTH).toList().asReversed()

    /** In the bin, itself or with a folder around it. */
    fun isBinned(doc: Doc): Boolean = doc.binned != null || around(doc).any { it.binned != null }

    /** Whether something can go into this folder: one of the Safes, or one that is there and not in the bin. */
    fun hasFolder(id: String): Boolean = Library.isSafe(id) || byId[id]?.let { !isBinned(it) } == true

    /** What stands in the bin that everybody sees, the last binned first: nothing from the Safe, see [binOf]. */
    val bin: List<Doc> get() = binOf(null)

    /** In the Safe, or in one that a false PIN opens. */
    fun isInSafe(doc: Doc): Boolean = (around(doc) + doc).any { Library.isSafe(it.folder) }

    /** Has a PIN, stands in a folder that has one, or in the Safe. */
    fun isPrivate(doc: Doc): Boolean = doc.lock != null || isInSafe(doc) || around(doc).any { it.lock != null }

    /** Whether what goes into this folder is private there: the Safe, or a folder that has a PIN or stands in one. */
    fun isShut(folder: String?): Boolean = Library.isSafe(folder) || byId[folder]?.let(::isPrivate) == true

    /**
     * The folder for a document made from [from]: [folder], or that of the first of them that is
     * behind a folder's PIN or in the Safe, if [folder] isn't. What was private stays so.
     */
    fun placeFor(from: List<Doc>, folder: String?): String? =
        if (isShut(folder)) folder else from.firstOrNull { isInSafe(it) || around(it).any { f -> f.lock != null } }?.folder ?: folder

    /** Not to be shown in lists of everything (recent documents, search, filters): in the bin, in the Safe or in a locked folder. */
    fun isHidden(doc: Doc): Boolean = isBinned(doc) || isInSafe(doc) || around(doc).any { it.lock != null }

    /** Whether another document or folder there already has this name. */
    fun isTaken(name: String, extension: String, isFolder: Boolean, folder: String?, except: String? = null): Boolean = inside[folder].orEmpty().any {
        it.binned == null && it.id != except && it.isFolder == isFolder && it.name.equals(name, ignoreCase = true) && it.extension.equals(extension, ignoreCase = true)
    }

    private companion object {
        /** Folders in folders; only a damaged index could go deeper, in a circle. */
        const val MAX_DEPTH = 100
    }
}
