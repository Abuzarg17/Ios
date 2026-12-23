package app.printjet.docscan

import android.content.SharedPreferences
import app.printjet.files.Doc
import app.printjet.files.DocTree
import org.json.JSONArray
import org.json.JSONObject

/**
 * Which documents of My files the pages of a scan were taken from, by page id: photos of an ID card
 * that another tool hands over. A scan with such a page is as private as they are (Library.madeFrom).
 * Written down so that private pages are known, and removed, after Android closed PrintJet.
 */
internal class PageOrigins(private val prefs: SharedPreferences, tree: DocTree) {

    /** [secret]: private in itself or through one of [docs]. */
    private class Origin(val docs: List<Doc>, val secret: Boolean)

    @Volatile
    private var all: Map<String, Origin> = runCatching {
        val o = JSONObject(prefs.getString(KEY, null) ?: "{}")
        o.keys().asSequence().associateWith { page ->
            val from = o.getJSONObject(page)
            val ids = from.getJSONArray("docs")
            Origin((0 until ids.length()).mapNotNull { tree[ids.getString(it)] }, from.getBoolean("private"))
        }
    }.getOrDefault(emptyMap())

    @Synchronized
    fun note(page: String, docs: List<Doc>, secret: Boolean) {
        if (docs.isNotEmpty() || secret) save(all + (page to Origin(docs, secret)))
    }

    @Synchronized
    fun forget(pages: Collection<String>) {
        if (pages.any { it in all }) save(all - pages.toSet())
    }

    fun docs(pages: List<String>): List<Doc> = pages.flatMap { all[it]?.docs.orEmpty() }.distinctBy { it.id }

    fun isPrivate(page: String, tree: DocTree): Boolean = all[page]?.let { o -> o.secret || o.docs.any { tree.isPrivate(tree[it.id] ?: it) } } == true

    private fun save(to: Map<String, Origin>) {
        all = to
        val o = JSONObject()
        for ((page, from) in to) o.put(page, JSONObject().put("docs", JSONArray(from.docs.map { it.id })).put("private", from.secret))
        prefs.edit().putString(KEY, o.toString()).commit()
    }

    private companion object {
        const val KEY = "origins"
    }
}
