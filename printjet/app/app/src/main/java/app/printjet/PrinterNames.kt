package app.printjet

import android.content.Context
import android.content.SharedPreferences

/**
 * The names people give their printers ("Home", "Office").
 *
 * A name belongs to one physical printer. The IP address can't tell two apart (home and office
 * networks often hand out the same ones), nor can the model, so [ids] uses the printer's own
 * UUID, then its Bonjour service name. Only a printer known by nothing but its address (added by
 * IP, or found by SNMP or BJNP) goes by that.
 */
class PrinterNames(private val prefs: SharedPreferences) {

    constructor(context: Context) : this(context.applicationContext.getSharedPreferences("printjet-printer-names", Context.MODE_PRIVATE))

    fun of(p: DiscoveredPrinter): String? = ids(p.endpoints).firstNotNullOfOrNull { prefs.getString(it, null) }

    fun ofUuid(uuid: String): String? = prefs.getString("uuid:$uuid", null)

    /** Saves [name] for [p]; a blank one, or the printer's own name, goes back to that. */
    fun set(p: DiscoveredPrinter, name: String) {
        val ids = ids(p.endpoints)
        val clean = clean(name).takeIf { it.isNotEmpty() && it != p.title }
        prefs.edit().apply {
            ids.forEach { remove(it) }
            if (clean != null) ids.firstOrNull()?.let { putString(it, clean) }
        }.apply()
    }

    companion object {
        const val MAX_LENGTH = 40

        fun clean(name: String): String = name.replace(Regex("\\s+"), " ").trim().take(MAX_LENGTH).trim()

        /** The best id first. The UUID can arrive after the service name, as each service resolves. */
        fun ids(endpoints: List<Endpoint>): List<String> {
            val service = endpoints.filter { !it.byAddress }.minByOrNull { it.transport.rank }?.serviceName
            val found = listOfNotNull(uuid(endpoints)?.let { "uuid:$it" }, service?.let { "name:$it" })
            return found.ifEmpty { listOfNotNull(endpoints.firstNotNullOfOrNull { it.host }?.let { "host:$it" }) }
        }

        /** The UUID in the printer's Bonjour TXT record. */
        fun uuid(endpoints: List<Endpoint>): String? = endpoints.firstNotNullOfOrNull { e ->
            e.attributes.entries.firstOrNull { it.key.equals("UUID", ignoreCase = true) }?.value?.let { uuid(it) }
        }

        /** Lower case, without "urn:uuid:"; null for one that is no use, such as all zeros. */
        fun uuid(text: String): String? = text.trim().lowercase().removePrefix("urn:uuid:")
            .takeIf { id -> id.any { it.isLetterOrDigit() && it != '0' } }
    }
}
