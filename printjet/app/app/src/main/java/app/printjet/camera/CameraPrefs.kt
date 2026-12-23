package app.printjet.camera

import android.content.Context
import androidx.core.content.edit

/** Who takes PrintJet's photos; chosen in Settings and in Scan document's menu. */
enum class CameraChoice(val title: String, val hint: String) {
    GOOGLE("Google's scanner", "Finds and straightens pages. Other photos come from the phone's own camera app."),
    OWN("PrintJet's camera", "Counts down by itself, and has frames for cards, a grid and zoom.");

    companion object {
        fun chosen(context: Context): CameraChoice = prefs(context).getString("camera", null)?.let { s -> entries.firstOrNull { it.name == s } } ?: GOOGLE

        fun choose(context: Context, camera: CameraChoice) = prefs(context).edit { putString("camera", camera.name) }
    }
}

/** The light: a tap goes on to the next. */
enum class Flash(val title: String) {
    AUTO("Flash: automatic"), ON("Light on"), OFF("Flash off");

    val next: Flash get() = entries[(ordinal + 1) % entries.size]
}

/** What the camera remembers from one time to the next. */
class CameraHabits(context: Context) {
    private val prefs = prefs(context)

    var auto: Boolean
        get() = prefs.getBoolean("auto", true)
        set(on) = prefs.edit { putBoolean("auto", on) }
    var flash: Flash
        get() = prefs.getString("flash", null)?.let { s -> Flash.entries.firstOrNull { it.name == s } } ?: Flash.AUTO
        set(flash) = prefs.edit { putString("flash", flash.name) }
    var grid: Boolean
        get() = prefs.getBoolean("grid", false)
        set(on) = prefs.edit { putBoolean("grid", on) }
}

private fun prefs(context: Context) = context.getSharedPreferences("printjet-camera", Context.MODE_PRIVATE)
