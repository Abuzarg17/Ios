package app.printjet.files

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.util.Calendar
import java.util.Date
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** One part of the names of new documents; [value] is a pattern for a date or time, and the words themselves for text. */
data class NamePart(val type: Type, val value: String) {
    enum class Type { DATE, TIME, TEXT }

    fun written(now: Date, number: Int): String = when {
        type != Type.TEXT -> SimpleDateFormat(value, Locale.getDefault()).format(now)
        isNumbered -> "Doc $number"
        else -> value.trim()
    }

    /** "Doc N", where N is the number of the document today. */
    val isNumbered: Boolean get() = type == Type.TEXT && value.trim() == NUMBERED

    companion object {
        const val NUMBERED = "Doc N"
    }
}

/** Names for new documents, in the format chosen in Settings, and for folders and archives. */
object DocNames {

    const val MOST_PARTS = 3
    const val MOST_TEXT = 20

    val dates = listOf("MMM dd", "dd MMMM yyyy", "dd-MM", "MM-dd", "dd-MM-yy", "MM-dd-yy", "yy-MM-dd")

    /** With a dot: a colon can't be in a file's name. */
    val times = listOf("hh.mm", "H.mm")

    val usual = listOf(NamePart(NamePart.Type.DATE, dates.first()), NamePart(NamePart.Type.TEXT, NamePart.NUMBERED))

    private fun prefs(context: Context) = context.getSharedPreferences("printjet-names", Context.MODE_PRIVATE)

    /** The parts of a new name, in their order. */
    fun format(context: Context): List<NamePart> = runCatching {
        val a = JSONArray(prefs(context).getString("format", null))
        (0 until a.length()).map { a.getJSONObject(it) }.map { NamePart(NamePart.Type.valueOf(it.getString("type")), it.getString("value")) }
    }.getOrDefault(emptyList()).ifEmpty { usual }

    /** Parts without words are left out; without any part it is the usual format again. */
    fun setFormat(context: Context, parts: List<NamePart>) {
        val a = JSONArray(parts.filter { it.value.isNotBlank() }.map { JSONObject().put("type", it.type.name).put("value", it.value) })
        prefs(context).edit().putString("format", a.toString()).apply()
    }

    /** The name for a document made now, without its extension. */
    fun next(context: Context): String = format(context).let { name(it, Date(), number(context, it)) }

    /**
     * The number of the document made now: how many scans and PDFs came today, and one more. A
     * name that a document of today has, or that went out today ([wentOut]), isn't used again.
     */
    internal fun number(context: Context, parts: List<NamePart>, now: Date = Date()): Int {
        val docs = today(Library.of(context).docs.value, now.time)
        val first = madeToday(docs, now.time) + 1
        if (parts.none { it.isNumbered }) return first
        val taken = docs.map { it.name } + out(context)
        return generateSequence(first) { it + 1 }.first { name(parts, now, it) !in taken }
    }

    /** Names that were shared or saved on the phone today; the documents needn't be in My files. */
    private fun out(context: Context): Set<String> =
        prefs(context).run { if (getLong("out-day", 0) == LocalDate.now().toEpochDay()) getStringSet("out", null).orEmpty() else emptySet() }

    /** [file] was given to another app or saved on the phone. If it has the [next] name, that one is used up. */
    fun wentOut(context: Context, file: File) {
        val name = next(context)
        // "Dec 22, Doc 1 2" is the second page of several pictures.
        val rest = file.nameWithoutExtension.takeIf { it.startsWith(name) }?.removePrefix(name) ?: return
        if (rest.isNotEmpty() && !rest.startsWith(" ")) return
        prefs(context).edit().putStringSet("out", out(context) + name).putLong("out-day", LocalDate.now().toEpochDay()).apply()
    }

    internal fun name(parts: List<NamePart>, now: Date, number: Int): String {
        // "Dec 22, Doc 1" reads better than with a dash.
        val comma = parts.size > 1 && parts[0].type == NamePart.Type.DATE && parts[1].isNumbered && parts.none { it.type == NamePart.Type.TIME }
        val name = parts.foldIndexed("") { i, all, part -> all + (if (i == 0) "" else if (i == 1 && comma) ", " else " - ") + part.written(now, number) }
        return Library.clean(name.replaceFirstChar { it.titlecase(Locale.getDefault()) })
    }

    /** How many of [docs] are scans or PDFs of today. */
    internal fun madeToday(docs: List<Doc>, now: Long = System.currentTimeMillis()): Int = today(docs, now).count { it.kind == Kind.PDF || it.kind == Kind.PICTURE }

    /** By the phone's own day, from midnight on. */
    private fun today(docs: List<Doc>, now: Long): List<Doc> {
        val midnight = Calendar.getInstance().apply {
            timeInMillis = now
            for (field in listOf(Calendar.HOUR_OF_DAY, Calendar.MINUTE, Calendar.SECOND, Calendar.MILLISECOND)) set(field, 0)
        }.timeInMillis
        return docs.filter { !it.isFolder && it.created in midnight..now }
    }

    /** "Dec 22, Folder 1": the first number that is free among [taken]. */
    fun numbered(label: String, now: Date = Date(), taken: (String) -> Boolean): String {
        val day = SimpleDateFormat("MMM d", Locale.getDefault()).format(now)
        return generateSequence(1) { it + 1 }.map { "$day, $label $it" }.first { !taken(it) }
    }
}
