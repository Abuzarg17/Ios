package app.printjet.ai

import android.util.Log
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** What was begun in a chat and isn't sent yet: the text in the field, a document, and the task that text is for. */
data class Draft(val typed: String = "", val attached: Attached? = null, val task: Request? = null) {
    val isEmpty: Boolean get() = typed.isBlank() && attached == null && task == null

    /** Whether something would be lost without it: a text, or pictures that are nowhere else. */
    val isWork: Boolean get() = typed.isNotBlank() || attached?.own == true
}

/** A chat in the history. */
data class SavedChat(
    val dir: File,
    val title: String,
    val time: Long,
    /** The first question, or the name of the task it began with; empty if nothing was asked yet. */
    val question: String = "",
    /** The names of its documents, their ids in My files where they came from there, and their checksums where not. */
    val documents: List<String> = emptyList(),
    val from: List<String> = emptyList(),
    val marks: List<String> = emptyList(),
    /** Those of [from] that have a PIN, and those in a Safe, or had when they were last there. */
    val pinned: Set<String> = emptySet(),
    val safe: Set<String> = emptySet()
)

/**
 * The chats, each in a folder of [root] with its documents and a chat.json; a draft.json holds
 * what isn't sent yet, and a private.json which documents are private. Blocking.
 */
class ChatStore(private val root: File) {

    fun newChat(): File = File(root, "${System.currentTimeMillis()}-${System.nanoTime()}").apply { mkdirs() }

    /** The chats, newest first. */
    fun list(): List<SavedChat> = folders().mapNotNull(::saved).sortedByDescending { it.time }

    /**
     * What an earlier run, before [startedAt], left behind goes: files that nothing shows, and
     * chats without an answer or work of the user's, but for [open], which was on the screen.
     */
    fun clearUp(startedAt: Long, open: String?) = folders().filter { (it.name.substringBefore('-').toLongOrNull() ?: 0) < startedAt }.forEach { dir ->
        if (!File(dir, CHAT).exists() && dir.name != open && draft(dir)?.isWork != true) dir.deleteRecursively() else tidy(dir)
    }

    private fun folders(): List<File> = root.listFiles().orEmpty().toList()

    private fun saved(dir: File): SavedChat? = runCatching {
        val chat = json(dir, CHAT)
        val draft = draft(dir)
        if (chat == null && draft == null) return null
        val turns = chat?.let { turns(dir, it) }.orEmpty()
        val documents = turns.mapNotNull { it.attached } + listOfNotNull(draft?.attached)
        val from = documents.flatMap { it.from }.distinct()
        val private = json(dir, PRIVATE)
        SavedChat(
            dir, chat?.getString("title") ?: draft?.run { attached?.name ?: typed.trim().take(60).ifEmpty { task?.title } } ?: "New chat",
            chat?.getLong("time") ?: File(dir, DRAFT).lastModified(), turns.firstOrNull { it.fromUser }?.shown.orEmpty(),
            documents.map { it.name }.distinct(), from, documents.mapNotNull { it.mark }.distinct(),
            // An older chat only says that one of them had a PIN.
            private?.texts("pinned")?.toSet() ?: if (chat?.optBoolean("locked") == true) from.toSet() else emptySet(), private?.texts("safe").orEmpty().toSet()
        )
    }.onFailure { Log.w("PrintJet", "chat not readable", it) }.getOrNull()

    private fun json(dir: File, name: String): JSONObject? = File(dir, name).takeIf { it.exists() }?.let { JSONObject(it.readText()) }

    fun read(chat: File): List<Turn> = json(chat, CHAT)?.let { turns(chat, it) }.orEmpty()

    /** Null if there is none, or it can't be read. */
    fun draft(chat: File): Draft? = runCatching {
        json(chat, DRAFT)?.let { o ->
            val task = o.optJSONObject("task")?.let { Request(it.getString("title"), it.getString("text"), it.getString("question")) }
            Draft(o.getString("typed"), o.optJSONObject("document")?.let { document(chat, it) }, task)
        }
    }.getOrNull()

    private fun turns(dir: File, chat: JSONObject): List<Turn> = chat.getJSONArray("turns").objects().map { t ->
        Turn(t.getBoolean("user"), t.getString("text"), t.optJSONObject("document")?.let { document(dir, it) }, t.text("label"), t.optBoolean("cutOff"), t.text("word"))
    }

    private fun document(dir: File, d: JSONObject) = Attached(
        d.getString("name"), d.getJSONArray("files").objects().map { Attachment(File(dir, it.getString("file")), it.getString("mime")) }, d.getInt("pages"),
        d.text("part"), d.texts("from"), d.optBoolean("whole", true), d.optBoolean("own"), first = d.optInt("first", 1), mark = d.text("mark")
    )

    private fun json(d: Attached): JSONObject {
        val files = JSONArray()
        d.files.forEach { files.put(JSONObject().put("file", it.file.name).put("mime", it.mime)) }
        return JSONObject().put("name", d.name).put("pages", d.pages).put("files", files).put("part", d.part).put("from", JSONArray(d.from))
            .put("whole", d.whole).put("own", d.own).put("first", d.first).put("mark", d.mark)
    }

    private fun JSONArray.objects() = (0 until length()).map(::getJSONObject)

    private fun JSONObject.text(key: String) = if (isNull(key)) null else getString(key)

    private fun JSONObject.texts(key: String) = optJSONArray(key)?.let { a -> (0 until a.length()).map(a::getString) }.orEmpty()

    /** [asked]: a question was; otherwise the chat keeps its place in the history. */
    fun write(chat: File, title: String, turns: List<Turn>, asked: Boolean = true) {
        val list = JSONArray()
        for (t in turns) {
            val o = JSONObject().put("user", t.fromUser).put("text", t.text).put("label", t.label).put("word", t.word)
            if (t.cutOff) o.put("cutOff", true)
            t.attached?.let { o.put("document", json(it)) }
            list.put(o)
        }
        val time = (if (asked) null else runCatching { json(chat, CHAT)?.getLong("time") }.getOrNull()) ?: System.currentTimeMillis()
        write(chat, CHAT, JSONObject().put("title", title).put("time", time).put("turns", list))
    }

    /** Null or an empty one takes the old one away. */
    fun writeDraft(chat: File, draft: Draft?) {
        if (draft == null || draft.isEmpty) File(chat, DRAFT).delete()
        else write(
            chat, DRAFT, JSONObject().put("typed", draft.typed).put("document", draft.attached?.let(::json))
                .put("task", draft.task?.let { JSONObject().put("title", it.title).put("text", it.text).put("question", it.question) })
        )
    }

    fun writePrivate(chat: File, pinned: Set<String>, safe: Set<String>) =
        write(chat, PRIVATE, JSONObject().put("pinned", JSONArray(pinned)).put("safe", JSONArray(safe)))

    private fun write(chat: File, name: String, text: JSONObject) {
        val part = File(chat, "$name.part")
        part.writeText(text.toString())
        check(part.renameTo(File(chat, name))) { "The chat couldn't be saved." }
    }

    /** What isn't part of a chat's questions or its draft goes, and all of it if there are neither. */
    fun tidy(chat: File) {
        if (!File(chat, CHAT).exists() && !File(chat, DRAFT).exists()) {
            chat.deleteRecursively()
            return
        }
        // A chat that can't be read keeps everything.
        val turns = runCatching { read(chat) }.getOrNull() ?: return
        val used = (turns.map { it.attached } + draft(chat)?.attached).flatMap { it?.files.orEmpty() }.map { it.file.name }.toSet() + setOf(CHAT, DRAFT, PRIVATE)
        chat.listFiles().orEmpty().filter { it.name !in used }.forEach { it.deleteRecursively() }
    }

    private companion object {
        const val CHAT = "chat.json"
        const val DRAFT = "draft.json"
        const val PRIVATE = "private.json"
    }
}
