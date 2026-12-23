package app.printjet

import android.content.Context

/** What PrintJet opens with, chosen in Settings; a shared file or a widget button goes first. */
enum class StartScreen(val label: String) {
    HOME("Home"),
    FILES("My files"),
    CAMERA("Camera");

    companion object {
        private fun prefs(context: Context) = context.getSharedPreferences("printjet-start", Context.MODE_PRIVATE)

        fun chosen(context: Context): StartScreen = entries.firstOrNull { it.name == prefs(context).getString("screen", null) } ?: HOME

        fun choose(context: Context, screen: StartScreen) = prefs(context).edit().putString("screen", screen.name).apply()
    }
}
