package app.printjet.docscan

import app.printjet.scan.PageText
import app.printjet.scan.ScanPage
import app.printjet.scan.TextLine
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * The text read on each page of a scan, kept beside the pages in [dir]. A page is read again only
 * when what stands on it changed: another crop, curves made flat, a turn, another writing. A new filter, size or
 * place in the document keeps it.
 */
class PageTexts(private val dir: File) {

    private fun file(page: ScanPage) = File(dir, "${page.id}.text.json")

    private fun key(page: ScanPage, script: OcrScript) = "${page.file.name} ${page.corners}${page.unrolled?.let { " ${it.hashCode()}" }.orEmpty()} ${page.rotation} $script"

    fun get(page: ScanPage, script: OcrScript): PageText? = runCatching {
        val o = JSONObject(file(page).readText())
        if (o.getString("key") != key(page, script)) return null
        val a = o.getJSONArray("lines")
        PageText(o.getInt("width"), o.getInt("height"), (0 until a.length()).map { a.getJSONArray(it) }.map { l ->
            TextLine(l.getString(0), l.getDouble(1).toFloat(), l.getDouble(2).toFloat(), l.getDouble(3).toFloat(), l.getDouble(4).toFloat())
        })
    }.getOrNull()

    fun put(page: ScanPage, script: OcrScript, text: PageText) {
        runCatching {
            val lines = text.lines.map { JSONArray().put(it.text).put(it.left.toDouble()).put(it.top.toDouble()).put(it.right.toDouble()).put(it.bottom.toDouble()) }
            file(page).writeText(JSONObject().put("key", key(page, script)).put("width", text.width).put("height", text.height).put("lines", JSONArray(lines)).toString())
        }
    }

    /** Deletes the text of pages that are gone. */
    fun keepOnly(pages: List<ScanPage>) {
        val known = pages.map { file(it).name }.toSet()
        dir.listFiles()?.filter { it.name.endsWith(".text.json") && it.name !in known }?.forEach { it.delete() }
    }
}
