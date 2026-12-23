package app.printjet.share

import app.printjet.compress.Level
import app.printjet.convert.Format
import app.printjet.files.Doc
import app.printjet.files.Kind
import java.io.File
import java.util.Locale
import kotlin.math.roundToLong

/** A file on the share screen. [title] is its name without the extension. */
data class ShareItem(
    val title: String,
    val file: File,
    val size: Long,
    /** Its id in My files, if it is from there. */
    val doc: String? = null,
    /** Made of camera pages by PrintJet: it gets smaller in its own way. */
    val scanned: Boolean = false,
    /** Of a PDF; 0 if it isn't known. */
    val pages: Int = 0,
    /** A PDF that opens only with a password. */
    val locked: Boolean = false
) {
    /** The same whatever name the document gets meanwhile. */
    val key: String get() = doc ?: file.path
    val extension: String get() = file.extension.lowercase()
    val kind: Kind get() = Kind.of(extension)

    /** What it is already, if that is one of the formats. */
    val format: Format? get() = if (extension == "jpeg") Format.JPG else Format.entries.firstOrNull { it.extension == extension }
}

/** What is set on the share screen; no [format]: the files stay as they are. Never log it, for the [password]. */
data class ShareOptions(
    val format: Format? = null,
    val zip: Boolean = false,
    val compress: Boolean = false,
    val level: Level = Level.OPTIMAL,
    val password: String? = null
)

/**
 * What can be done with [items], and what the choices mean for each other. [formats] is
 * Converters.formats; [folder] is the name of the one folder of My files that they are all from.
 */
class ShareRules(val items: List<ShareItem>, private val folder: String? = null, private val formats: (extension: String) -> List<Format>) {

    /** The PDFs and pictures: any number of them can change their format. */
    private val pages = items.filter { it.kind == Kind.PDF || it.kind == Kind.PICTURE }

    /** Nothing but those: then they can also get smaller or have a password. */
    val documents: Boolean = items.isNotEmpty() && pages.size == items.size

    /** Some are PDFs or pictures, and choose among the formats; the others go as they are. */
    val mixed: Boolean = pages.isNotEmpty() && !documents

    /** Whether the chosen format is for [item] too: one other file alone can be converted, but not one among others. */
    fun converts(item: ShareItem): Boolean = items.size == 1 || item.kind == Kind.PDF || item.kind == Kind.PICTURE

    private val pictures = items.isNotEmpty() && items.all { it.kind == Kind.PICTURE }

    /** The format that all PDFs and pictures have already. */
    private val own: Format? = pages.map { it.format }.distinct().singleOrNull()

    /** What is offered, in order. Null is "as they are", for files that aren't all PDFs or all JPGs. */
    val all: List<Format?> = when {
        pages.isNotEmpty() -> (if (own == null) listOf(null) else emptyList()) +
            Format.entries.filter { f -> pages.all { f in formats(it.extension) || f == it.format || f == Format.JPG && it.kind == Kind.PICTURE } }
        items.size == 1 -> listOf(null) + Format.entries.filter { it in formats(items[0].extension) && it != items[0].format }
        else -> listOf(null)
    }

    val first: ShareOptions = ShareOptions(format = own)

    fun label(format: Format?): String = format?.label
        ?: items.map { it.extension }.distinct().singleOrNull()?.uppercase(Locale.ROOT)?.ifEmpty { "File" }
        ?: "As they are"

    /** Those of [all] that go with the switches: small ones are PDFs or JPGs, and only a PDF or a ZIP can have a password. */
    fun allowed(o: ShareOptions): List<Format?> = all.filter {
        (!o.compress || it == Format.PDF && !tooBig || it == Format.JPG) && (o.password == null || o.zip || it == Format.PDF)
    }

    /** Whether a PDF is too big to become a smaller PDF. Pictures of its pages can still be small. */
    val tooBig: Boolean = items.any { it.kind == Kind.PDF && !it.scanned && it.size > MOST }

    fun canCompress(o: ShareOptions): Boolean = documents && all.any { it == Format.PDF || it == Format.JPG } && (!tooBig || o.format == Format.JPG)

    /** Of mixed files only the PDFs would have the password, and the others would go without: there it takes a ZIP. */
    fun canLock(o: ShareOptions): Boolean = o.zip || !mixed && (o.format == Format.PDF || documents && Format.PDF in all)

    val canPrint: Boolean = items.isNotEmpty() && items.all { it.kind == Kind.PDF || it.kind == Kind.PICTURE || Format.PDF in formats(it.extension) }

    /** Copy takes text only. */
    fun canCopy(o: ShareOptions): Boolean = !o.zip && items.all { o.format == Format.TEXT && converts(it) || (o.format == null || !converts(it)) && it.kind == Kind.TEXT }

    fun canGoToGallery(o: ShareOptions): Boolean = !o.zip && !mixed && (o.format == Format.JPG || o.format == null && pictures)

    /** [o] with what doesn't fit together put right: the switch just used wins, and the format follows. */
    fun settle(o: ShareOptions): ShareOptions {
        var now = o.copy(compress = o.compress && canCompress(o))
        if (now.password != null && !canLock(now)) now = now.copy(password = null)
        // A PDF too big to get smaller can have a password only as it is.
        if (allowed(now).isEmpty()) now = now.copy(compress = false)
        val allowed = allowed(now)
        if (now.format in allowed) return now
        return now.copy(format = if (pictures && Format.JPG in allowed) Format.JPG else allowed.first())
    }

    /** Whether [item] is handed over as it is. */
    fun untouched(item: ShareItem, o: ShareOptions): Boolean =
        !converts(item) || (o.format == null || o.format == item.format) && !o.compress && (o.password == null || o.zip)

    /** Whether a PDF loses its password on the way. */
    fun opened(o: ShareOptions): Boolean = o.password == null && items.any { it.locked && !untouched(it, o) }

    /** The type to ask other apps for. */
    fun type(o: ShareOptions): String = when {
        o.zip -> Kind.mime("zip")
        else -> commonType(items.map { if (o.format != null && converts(it)) o.format.extension else it.extension })
    }

    /** Whether more than one file can come of it: a JPG is one page, and how many a Word file has isn't known before. */
    fun several(o: ShareOptions): Boolean =
        !o.zip && (items.size > 1 || o.format == Format.JPG && items.any { it.kind != Kind.PICTURE && !(it.kind == Kind.PDF && it.pages == 1) })

    /** Says what is shared, for the list of recent targets: "PDF", "ZIP with PDF". */
    fun what(o: ShareOptions): String = (if (o.zip) ZIP_WITH else "") + if (o.format == null && items.map { it.extension }.distinct().size > 1) "files" else label(o.format)

    /** The same for the screen, which says that other files come along. */
    fun whatAll(o: ShareOptions): String = what(o) + if (mixed && o.format != null) " and other files" else ""

    /** The same for what goes to [target]: paper has no ZIP, and shows the document unless its text was asked for. */
    fun what(o: ShareOptions, target: ShareTarget): String =
        what(if (target != ShareTarget.PRINT) o else o.copy(zip = false, format = o.format.takeIf { it in WORDS } ?: first.format))

    /**
     * [o] with the ZIP and the format of [recent], everything else as it is set now. Files that
     * can't have that format keep the one they have now, and what went as it was says nothing
     * about others: PDFs then go as PDFs. Null if the target doesn't take them, or if what is
     * set, such as the password, would get lost.
     */
    fun again(recent: Recent, o: ShareOptions): ShareOptions? {
        val with = o.copy(zip = recent.what.startsWith(ZIP_WITH))
        val form = recent.what.removePrefix(ZIP_WITH)
        val allowed = allowed(with).map { with.copy(format = it) }
        val same = allowed.firstOrNull { what(it) == recent.what }
        val first = allowed.firstOrNull { it.format == first.format }.takeIf { Format.entries.none { it.label == form } }
        return (same ?: first ?: settle(with)).takeIf { it.password == o.password && it.compress == o.compress && takes(recent.target, it) }
    }

    private fun takes(target: ShareTarget, o: ShareOptions) = when (target) {
        ShareTarget.SAVE, ShareTarget.APP -> true
        ShareTarget.GALLERY -> canGoToGallery(o)
        ShareTarget.PRINT -> canPrint && !o.zip
        ShareTarget.COPY -> canCopy(o)
        ShareTarget.MORE -> false
    }

    /** With the names and files that the documents of My files have now; the same if nothing changed. */
    fun renamed(docs: List<Doc>, file: (Doc) -> File): ShareRules {
        val now = docs.associateBy { it.id }
        var changed = false
        val items = items.map { i -> now[i.doc]?.takeIf { it.name != i.title }?.let { changed = true; i.copy(title = it.name, file = file(it)) } ?: i }
        return if (changed) ShareRules(items, folder, formats) else this
    }

    /** The same with another name for the one document. */
    fun named(name: String) = ShareRules(items.map { it.copy(title = name) }, folder, formats)

    val zipName: String get() = "${folder ?: items.singleOrNull()?.title ?: "PrintJet Archive"}.zip"

    /**
     * About how big the pictures of [items] will be once they are smaller, or null if that can't be told
     * from the files: a picture of a page of letters has nothing to do with the size of its PDF.
     */
    fun picturesSize(o: ShareOptions): Long? {
        if (o.format != Format.JPG || items.any { it.kind == Kind.PDF && !it.scanned }) return null
        return items.sumOf { pictureSize(it.size, o.level, AS_JPG) }
    }

    /** The subject of an email: which app, and which files, or the ZIP they are in. */
    fun subject(o: ShareOptions): String = subject(if (o.zip) listOf(zipName.removeSuffix(".zip")) else items.map { it.title })

    companion object {
        private const val ZIP_WITH = "ZIP with "

        /** 200 MiB. */
        const val MOST = 209_715_200L

        /** The formats that hold the text of a document. */
        internal val WORDS = setOf(Format.WORD, Format.EXCEL, Format.TEXT)

        const val AS_PDF = 1.2
        const val AS_JPG = 0.6

        fun pictureSize(size: Long, level: Level, part: Double): Long =
            minOf(size, (size * part * level.scale * level.scale * level.jpeg / 100).roundToLong())

        fun commonType(extensions: List<String>): String {
            val types = extensions.map(Kind::mime).distinct()
            val group = types.map { it.substringBefore('/') }.distinct().singleOrNull()
            return types.singleOrNull() ?: if (group == "application" || group == null) "*/*" else "$group/*"
        }

        internal fun subject(titles: List<String>): String = "PrintJet: ${titles.joinToString(", ")}".let { if (it.length > 200) it.take(199) + "…" else it }

        /** "a, b, c and 4 more": as many as a message has room for. */
        fun few(names: List<String>): String = names.take(3).joinToString(", ") + if (names.size > 3) " and ${names.size - 3} more" else ""

        /** The text of an email: which files come with it. */
        fun mailText(files: List<File>): String {
            val names = files.take(10).joinToString(", ") { it.name }
            return "Attached: $names${if (files.size > 10) " and ${files.size - 10} more" else ""}."
        }

        /** [name], or with "_1", "_2"… before its extension if [taken] has it already. */
        fun free(name: String, taken: (String) -> Boolean): String {
            if (!taken(name)) return name
            val ending = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
            return generateSequence(1) { it + 1 }.map { "${name.removeSuffix(ending)}_$it$ending" }.first { !taken(it) }
        }

        /** "1.2 MB", "700 KB": steps of 1000, one decimal, none if it is whole. */
        fun size(bytes: Long): String {
            var n = bytes.toDouble()
            var unit = 0
            while (n >= 999.95 && unit < 3) { n /= 1000; unit++ }
            val number = String.format(Locale.getDefault(), if (Math.round(n * 10) % 10 == 0L || unit == 0) "%.0f" else "%.1f", n)
            return "$number ${listOf("bytes", "KB", "MB", "GB")[unit]}"
        }
    }
}
