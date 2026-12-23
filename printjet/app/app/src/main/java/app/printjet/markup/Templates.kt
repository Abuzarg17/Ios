package app.printjet.markup

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import java.io.File
import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject

/** A text to put in with one tap. [general] ones are always there: only their value can be changed. */
data class Template(val name: String, val value: String, val general: Boolean = false)

/** The saved texts: name, address and so on. Only on this phone, and not in Android's backup, which would send them to Google. */
class Templates(context: Context) {
    private val file = AtomicFile(File(context.applicationContext.noBackupFilesDir, "saved-texts.json"))

    var all by mutableStateOf(load())
        private set

    private fun load(): List<Template> {
        val saved = runCatching { file.readFully().decodeToString() }.getOrNull()?.let { s ->
            runCatching { JSONArray(s).let { a -> (0 until a.length()).map { a.getJSONObject(it) }.map { Template(it.getString("name"), it.getString("value"), it.getBoolean("general")) } } }.getOrNull()
        }.orEmpty()
        return GENERAL.map { name -> saved.firstOrNull { it.general && it.name == name } ?: Template(name, "", true) } + saved.filter { !it.general }
    }

    private fun keep(list: List<Template>) {
        all = list
        val a = JSONArray().also { a -> list.forEach { a.put(JSONObject().put("name", it.name).put("value", it.value).put("general", it.general)) } }
        val to = file.startWrite()
        try {
            to.write(a.toString().toByteArray())
            file.finishWrite(to)
        } catch (e: IOException) {
            Log.w("PrintJet", "saved texts not kept", e)
            file.failWrite(to)
        }
    }

    /** Puts a text in the place of [old], or adds it. Its name must not be empty; that of a general one stays. */
    fun save(old: Template?, name: String, value: String) {
        val new = Template(if (old?.general == true) old.name else name.trim(), value, old?.general == true)
        if (new.name.isEmpty()) return
        val at = all.indexOf(old)
        keep(if (at < 0) all + new else all.toMutableList().also { it[at] = new })
    }

    fun delete(template: Template) {
        if (!template.general) keep(all - template)
    }

    private companion object { val GENERAL = listOf("Name", "Address", "Institution", "Position", "Email") }
}

/** [text] at the cursor, or in the place of what is selected; the cursor then stands behind it. */
fun TextFieldValue.with(text: String): TextFieldValue {
    val at = selection.min + text.length
    return TextFieldValue(this.text.replaceRange(selection.min, selection.max, text), TextRange(at))
}
