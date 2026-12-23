package app.printjet.eco

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import app.printjet.files.Kind
import app.printjet.pdftools.PdfPictures
import java.io.File
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/** What the pages that weren't printed grow into; [from] is how many it takes. */
enum class Level(val from: Int, val title: String, val line: String) {
    SEED(1, "Seed", "Your first page without paper. This is how it starts."),
    FIRST_LEAVES(25, "First leaves", "A small stack of paper stayed in its packet."),
    SEEDLING(100, "Seedling", "That would have been a fifth of a pack of paper."),
    SAPLING(200, "Sapling", "Two hundred pages, and no drawer to keep them in."),
    YOUNG_TREE(500, "Young tree", "You have left a whole pack of paper unopened."),
    TRUNK(1000, "Trunk", "A thousand pages. This habit stands on its own now."),
    ROOTS(2000, "Deep roots", "Two thousand pages: half a small tree is still standing."),
    TREE(4000, "Full tree", "Four thousand pages are about one small tree. It is yours.");

    companion object {
        /** Null before the first page. */
        fun of(pages: Int): Level? = entries.lastOrNull { pages >= it.from }
    }
}

/** [told]: the highest level the user has been told about. */
data class EcoState(val on: Boolean, val pages: Int, val told: Level?) {
    val level: Level? get() = Level.of(pages)
    val next: Level? get() = Level.entries.firstOrNull { it.from > pages }

    /** A level that was reached and not told yet; the highest, if there are several. */
    val news: Level? get() = level?.takeIf { on && (told == null || it > told) }
}

/**
 * Pages that didn't need paper, counted on this phone each time they leave PrintJet as a file: to
 * another app, or to a place on the phone. What is scanned, printed or kept in My files doesn't count.
 */
object Eco {

    private const val PAGES = "pages"
    private const val TOLD = "told"
    private const val ON = "on"
    internal const val FILES = "files"

    private fun prefs(context: Context): SharedPreferences = context.applicationContext.getSharedPreferences("printjet-eco", Context.MODE_PRIVATE)

    fun state(context: Context): EcoState = prefs(context).run {
        EcoState(getBoolean(ON, true), getInt(PAGES, 0), Level.entries.firstOrNull { it.name == getString(TOLD, null) })
    }

    /** [state], as it changes. */
    @Composable
    fun current(): State<EcoState> {
        val context = LocalContext.current
        val now = remember { mutableStateOf(state(context)) }
        DisposableEffect(context) {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> now.value = state(context) }
            prefs(context).registerOnSharedPreferenceChangeListener(listener)
            now.value = state(context)
            onDispose { prefs(context).unregisterOnSharedPreferenceChangeListener(listener) }
        }
        return now
    }

    @Synchronized
    fun count(context: Context, pages: Int) {
        val now = state(context)
        if (now.on && pages > 0) prefs(context).edit().putInt(PAGES, minOf(now.pages.toLong() + pages, Int.MAX_VALUE.toLong()).toInt()).apply()
    }

    /** Counts the pages of files that went to another app. Opens PDFs: not on the main thread. */
    fun countFiles(context: Context, files: List<File>) = count(context, files.sumOf(::pagesIn))

    fun told(context: Context, level: Level) = prefs(context).edit().putString(TOLD, level.name).apply()

    fun turn(context: Context, on: Boolean) = prefs(context).edit().putBoolean(ON, on).apply()

    /** For the share sheet: hears that an app was chosen, so that a share the user gave up doesn't count. */
    fun whenShared(context: Context, files: List<File>): IntentSender? {
        if (!state(context).on) return null
        val heard = Intent(context, SharedReceiver::class.java).putExtra(FILES, files.map { it.path }.toTypedArray())
        return PendingIntent.getBroadcast(context, 0, heard, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE).intentSender
    }

    /** A file whose pages aren't known counts as one; an archive or a recording isn't paper. */
    internal fun pagesIn(file: File): Int = when (Kind.of(file.extension)) {
        Kind.PDF -> runCatching { PdfPictures.use(file) { it.count } }.getOrDefault(1).coerceAtLeast(1)
        Kind.PICTURE, Kind.WORD, Kind.EXCEL, Kind.SLIDES, Kind.TEXT -> 1
        Kind.ARCHIVE, Kind.MEDIA, Kind.OTHER -> 0
    }

    /** "2.7 kg": a sheet of A4 takes about 20 g (0.7 oz) of wood. */
    fun wood(pages: Int): String = (pages * GRAMS).let { g ->
        when {
            g < 1000 -> "${g.roundToInt()} g"
            g < 100_000 -> String.format(Locale.UK, "%.1f kg", g / 1000)
            else -> String.format(Locale.UK, "%,.0f kg", g / 1000)
        }
    }

    /** "0.25": 4,000 sheets are about one small tree. */
    fun trees(pages: Int): String = String.format(Locale.UK, if (pages < 400) "%.2f" else "%.1f", pages / PAGES_IN_A_TREE)

    private const val GRAMS = 19.8
    private const val PAGES_IN_A_TREE = 4000.0
}

/** Told by Android's share sheet that the user has chosen an app. */
class SharedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val files = intent.getStringArrayExtra(Eco.FILES).orEmpty().map(::File)
        val result: PendingResult? = goAsync()
        thread {
            try {
                Eco.countFiles(context, files)
            } finally {
                result?.finish()
            }
        }
    }
}
