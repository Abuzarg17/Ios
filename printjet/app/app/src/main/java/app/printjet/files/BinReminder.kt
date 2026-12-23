package app.printjet.files

import android.content.Context
import java.util.concurrent.TimeUnit

/**
 * The bin never empties itself. PrintJet asks about it when something has been in it for 30 days,
 * then every 90 days, three times at most.
 */
object BinReminder {

    private const val MOST = 3
    private val FIRST = TimeUnit.DAYS.toMillis(30)
    private val THEN = TimeUnit.DAYS.toMillis(90)

    private fun prefs(context: Context) = context.getSharedPreferences("printjet-files", 0)

    fun isDue(context: Context, bin: List<Doc>, now: Long = System.currentTimeMillis()): Boolean {
        val oldest = bin.mapNotNull { it.binned }.minOrNull() ?: return false
        val asked = prefs(context).getInt("bin-asked", 0)
        return FilePrefs.bin(context) && now - oldest >= FIRST && asked < MOST && (asked == 0 || now - prefs(context).getLong("bin-asked-at", 0) >= THEN)
    }

    fun asked(context: Context, now: Long = System.currentTimeMillis()) =
        prefs(context).edit().putInt("bin-asked", prefs(context).getInt("bin-asked", 0) + 1).putLong("bin-asked-at", now).apply()
}
