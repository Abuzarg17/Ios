package app.printjet.files

import android.content.Context

/** What the user chose about My files as a whole. */
object FilePrefs {

    private fun prefs(context: Context) = context.getSharedPreferences("printjet-files", 0)

    /** Deleted documents go into the bin first. */
    fun bin(context: Context): Boolean = prefs(context).getBoolean("bin", true)

    fun setBin(context: Context, on: Boolean) = prefs(context).edit().putBoolean("bin", on).apply()
}
