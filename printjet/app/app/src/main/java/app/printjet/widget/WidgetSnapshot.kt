package app.printjet.widget

import android.content.Context
import app.printjet.DiscoveredPrinter
import app.printjet.Marker
import app.printjet.PrinterAlerts
import app.printjet.PrinterFacts
import app.printjet.PrinterNames
import app.printjet.PrinterWords
import app.printjet.Transport
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** The printer's state as the widgets and tiles show it. */
enum class GlanceState(val label: String) {
    READY("Ready"),
    PRINTING("Printing"),
    ATTENTION("Needs attention"),
    NOT_RESPONDING("Not responding"),
    NOT_ON_WIFI("Not on Wi-Fi"),
    NO_PRINTER("No printer")
}

/**
 * Everything the widgets and tiles draw, kept outside the app's screen state so they can be
 * drawn when PrintJet isn't running. Also holds where the printer is, so [WidgetWorker] can ask
 * it for its state and ink without a Wi-Fi scan.
 */
data class WidgetSnapshot(
    val printerKey: String? = null,
    /** The name to show: the owner's, or the printer's own. */
    val printerName: String? = null,
    /** The printer's own name, for [app.printjet.InkTanks]: a nickname doesn't tell the model. */
    val printerModel: String? = null,
    /** Which physical printer this is ([PrinterNames.uuid]), when it said. */
    val printerUuid: String? = null,
    val host: String? = null,
    val port: Int = 631,
    val pathHint: String? = null,
    val state: GlanceState = GlanceState.NO_PRINTER,
    /** "Out of paper", "Yellow ink low · 8% left" and the like. */
    val detail: String? = null,
    val markers: List<Marker> = emptyList(),
    /** "Printing Holiday.pdf · 2/5", "Printed Holiday.pdf", "Couldn't print Holiday.pdf". */
    val job: String? = null,
    /** The document [job] is about, and what of My files it was made from: the line goes when that becomes private. */
    val jobTitle: String? = null,
    val jobFrom: List<String> = emptyList(),
    val jobRunning: Boolean = false,
    val jobFailed: Boolean = false,
    /** When the printer last answered (ms), 0 if never. */
    val checkedAt: Long = 0
) {
    fun toJson(): String = JSONObject().apply {
        put("key", printerKey)
        put("name", printerName)
        put("model", printerModel)
        put("uuid", printerUuid)
        put("host", host)
        put("port", port)
        put("hint", pathHint)
        put("state", state.name)
        put("detail", detail)
        put("job", job)
        put("jobTitle", jobTitle)
        put("jobFrom", JSONArray(jobFrom))
        put("jobRunning", jobRunning)
        put("jobFailed", jobFailed)
        put("checkedAt", checkedAt)
        put("markers", JSONArray(markers.map { m ->
            JSONObject().apply {
                put("name", m.name)
                put("level", m.level ?: -1)
                put("colors", JSONArray(m.colors))
                put("type", m.type)
                put("low", m.lowMark ?: -1)
                put("someLeft", m.someLeft)
            }
        }))
    }.toString()

    /** The same printer and state, with the ink, reasons and state from a status answer. */
    fun withFacts(f: PrinterFacts?, now: Long = System.currentTimeMillis()): WidgetSnapshot =
        if (f == null) copy(state = if (jobRunning) GlanceState.PRINTING else GlanceState.NOT_RESPONDING)
        else copy(
            state = stateOf(f),
            detail = PrinterAlerts.detail(f),
            // A printer that stops reporting levels mid-session keeps the last ones it sent.
            markers = f.markers.ifEmpty { markers },
            checkedAt = now
        )

    /**
     * Another printer answered at this address: home and office networks often use the same ones.
     * It goes by its own name then, not the other one's.
     */
    fun nowAnsweredBy(f: PrinterFacts?, nameOf: (uuid: String) -> String?): WidgetSnapshot {
        val uuid = f?.uuid
        if (uuid == null || printerUuid == null || uuid == printerUuid) return this
        val model = f.model ?: f.name ?: printerModel
        return copy(printerUuid = uuid, printerModel = model, printerName = nameOf(uuid) ?: model, markers = emptyList())
    }

    /**
     * A job the snapshot still calls running while nothing prints in this process was cut off
     * when Android stopped PrintJet mid-job (the service is never restarted, so it won't finish).
     */
    fun withoutStaleJob(printing: Boolean): WidgetSnapshot =
        if (jobRunning && !printing) {
            copy(jobRunning = false, job = null, state = if (state == GlanceState.PRINTING) GlanceState.READY else state)
        } else this

    companion object {
        fun stateOf(f: PrinterFacts): GlanceState = when {
            f.state == "Stopped" || PrinterWords.needsAttention(f.reasons) -> GlanceState.ATTENTION
            f.state == "Printing" -> GlanceState.PRINTING
            else -> GlanceState.READY
        }

        /** Where to ask [p] for its state: the same endpoint [app.printjet.IppPrinter.lookup] uses. */
        fun forPrinter(p: DiscoveredPrinter, previous: WidgetSnapshot): WidgetSnapshot {
            val endpoint = p.ippEndpoint ?: p.ippsEndpoint
            val port = if (endpoint == null || endpoint.transport != Transport.IPP) 631 else endpoint.port
            val base = if (previous.printerKey == p.key) previous else WidgetSnapshot()
            return base.copy(
                printerKey = p.key,
                printerName = p.displayName,
                printerModel = p.title,
                printerUuid = PrinterNames.uuid(p.endpoints),
                host = p.host ?: base.host,
                port = port,
                pathHint = endpoint?.attributes?.get("rp")
            )
        }

        fun fromJson(json: String?): WidgetSnapshot = runCatching {
            if (json.isNullOrBlank()) return WidgetSnapshot()
            val o = JSONObject(json)
            val markers = o.optJSONArray("markers")?.let { a ->
                (0 until a.length()).map { i ->
                    val m = a.getJSONObject(i)
                    val colors = m.optJSONArray("colors")
                    Marker(
                        name = m.optString("name"),
                        level = m.optInt("level", -1).takeIf { it >= 0 },
                        colors = colors?.let { c -> (0 until c.length()).map { c.getString(it) } }.orEmpty(),
                        type = m.optStringOrNull("type"),
                        lowMark = m.optInt("low", -1).takeIf { it >= 0 },
                        someLeft = m.optBoolean("someLeft")
                    )
                }
            }.orEmpty()
            WidgetSnapshot(
                printerKey = o.optStringOrNull("key"),
                printerName = o.optStringOrNull("name"),
                // A snapshot from before nicknames: its name is the model.
                printerModel = o.optStringOrNull("model") ?: o.optStringOrNull("name"),
                printerUuid = o.optStringOrNull("uuid"),
                host = o.optStringOrNull("host"),
                port = o.optInt("port", 631),
                pathHint = o.optStringOrNull("hint"),
                state = runCatching { GlanceState.valueOf(o.optString("state")) }.getOrDefault(GlanceState.NO_PRINTER),
                detail = o.optStringOrNull("detail"),
                markers = markers,
                job = o.optStringOrNull("job"),
                jobTitle = o.optStringOrNull("jobTitle"),
                jobFrom = o.optJSONArray("jobFrom")?.let { a -> (0 until a.length()).map(a::getString) }.orEmpty(),
                jobRunning = o.optBoolean("jobRunning"),
                jobFailed = o.optBoolean("jobFailed"),
                checkedAt = o.optLong("checkedAt")
            )
        }.getOrDefault(WidgetSnapshot())

        private fun JSONObject.optStringOrNull(key: String): String? =
            if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }
    }
}

/**
 * The stored snapshot, in memory and in SharedPreferences. Writes go through [update], which is
 * synchronized, so the app, the print service and the worker can all change it.
 */
object WidgetStore {
    private const val PREFS = "printjet-widgets"
    private const val KEY = "snapshot"

    private val _state = MutableStateFlow<WidgetSnapshot?>(null)

    /** Null until first read in this process. */
    val state: StateFlow<WidgetSnapshot?> = _state.asStateFlow()

    @Synchronized
    fun read(context: Context): WidgetSnapshot {
        _state.value?.let { return it }
        val s = WidgetSnapshot.fromJson(
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
        )
        _state.value = s
        return s
    }

    /** Applies [change] and saves the result; returns it. */
    @Synchronized
    fun update(context: Context, change: (WidgetSnapshot) -> WidgetSnapshot): WidgetSnapshot {
        val before = read(context)
        val after = change(before)
        if (after != before) {
            _state.value = after
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY, after.toJson()).apply()
        }
        return after
    }

    /** Test hook. */
    @Synchronized
    internal fun reset(context: Context) {
        _state.value = null
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().commit()
    }
}
