package app.printjet.markup

import android.content.Context
import org.json.JSONObject

/** What Mark up and Hide draw with. [size] is in points on a page as wide as A4; [opacity] is 0 to 1. */
data class Brush(val color: Int, val size: Float = 20f, val opacity: Float = 1f)

/** The options each tool was last used with. */
class MarkupPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("markup", Context.MODE_PRIVATE)

    private fun look(key: String): Look? = prefs.getString(key, null)?.let { runCatching { lookOf(JSONObject(it)) }.getOrNull() }

    private fun keep(key: String, look: Look) = prefs.edit().putString(key, look.json().toString()).apply()

    /** Without its text and background, which are new each time. */
    var text: Words
        get() = look("text") as? Words ?: Words()
        set(v) = keep("text", v.copy(text = "", back = null, fixed = false, day = null, spans = emptyList()))

    /** Today's date, as the last one was written. */
    val date: Words get() = (look("date") as? Words ?: Words()).let { it.on(java.time.LocalDate.now().toEpochDay(), it.style) }

    /** Every new one keeps its proportions. */
    fun shape(kind: ShapeKind): Shape =
        (look(if (kind.filled) "shape" else "line") as? Shape)?.copy(kind = kind, ratio = true) ?: Shape(kind, GREY.takeIf { kind.filled }, BLACK.takeIf { !kind.filled })

    /** The colour of dots, checks and crosses. */
    val mark: Int get() = (look("mark") as? Mark)?.color ?: BLACK

    /** The next object of this kind starts with these options. */
    fun remember(look: Look) = when (look) {
        is Words -> if (look.day == null) text = look else keep("date", look.copy(text = "", back = null, fixed = false, day = null))
        is Shape -> keep(if (look.kind.filled) "shape" else "line", look)
        is Mark -> keep("mark", look)
        else -> Unit
    }

    var pen: Brush
        get() = brush("pen", Brush(YELLOW, 20f, 0.3f))
        set(v) = keep("pen", v)

    var cover: Brush
        get() = brush("cover", Brush(WHITE))
        set(v) = keep("cover", v)

    /** How large the rubber was last; [first] if there was none. */
    fun rubber(first: Float): Float = prefs.getFloat("rubber", first)

    fun keepRubber(size: Float) = prefs.edit().putFloat("rubber", size).apply()

    private fun brush(key: String, first: Brush) =
        Brush(prefs.getInt("$key-color", first.color), prefs.getFloat("$key-size", first.size), prefs.getFloat("$key-opacity", first.opacity))

    private fun keep(key: String, b: Brush) =
        prefs.edit().putInt("$key-color", b.color).putFloat("$key-size", b.size).putFloat("$key-opacity", b.opacity).apply()

    /** The colour that was last mixed for one of the lines of colours. */
    fun own(line: String): Int? = "own-$line".let { if (prefs.contains(it)) prefs.getInt(it, 0) else null }

    fun keepOwn(line: String, color: Int) = prefs.edit().putInt("own-$line", color).apply()

    /** The user has drawn once, and knows that two fingers move the page. */
    var drawn: Boolean
        get() = prefs.getBoolean("drawn", false)
        set(v) = prefs.edit().putBoolean("drawn", v).apply()

    companion object {
        const val WHITE = 0xFFFFFFFF.toInt()
        const val BLACK = 0xFF000000.toInt()
        const val GREY = 0xFFDFDFE4.toInt()
        const val YELLOW = 0xFFDDF145.toInt()
    }
}
