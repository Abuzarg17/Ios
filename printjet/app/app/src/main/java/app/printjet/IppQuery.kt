package app.printjet

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

/** What Get-Printer-Attributes (RFC 8011) said about one queue. */
data class PrinterFacts(
    val httpUrl: String,
    val printerUri: String,
    val name: String?,
    val model: String?,
    val state: String?,
    val reasons: String?,
    val formats: List<String>,
    val color: Boolean?,
    val duplex: Boolean?,
    /** Paper, quality, copies and the like, for the print options. */
    val caps: PrinterCaps? = null,
    /** Ink and toner levels (marker-*), empty when the printer doesn't report them. */
    val markers: List<Marker> = emptyList(),
    /** operations-supported, as operation codes; empty when the printer didn't say. */
    val operations: List<Int> = emptyList(),
    /** printer-uuid as [PrinterNames] writes it: which physical printer answered. */
    val uuid: String? = null
)

/**
 * IPP Get-Printer-Attributes, the question a driverless client asks before it sends a job.
 * Paths follow IPP/2.0: try the advertised one, then the usual ones, including "/".
 */
object IppQuery {
    val STANDARD_PATHS = listOf("ipp/print", "ipp/printer", "ipp", "")

    fun paths(hint: String?): List<String> {
        val hinted = hint?.trim()?.trim('/')?.takeIf { it.isNotEmpty() }
        return if (hinted == null) STANDARD_PATHS else listOf(hinted) + STANDARD_PATHS.filter { it != hinted }
    }

    fun request(printerUri: String): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { w ->
            w.writeShort(0x0101)
            w.writeShort(OP_GET_PRINTER_ATTRIBUTES)
            w.writeInt(1)
            w.writeByte(TAG_OPERATION)
            attr(w, TAG_CHARSET, "attributes-charset", "utf-8")
            attr(w, TAG_LANGUAGE, "attributes-natural-language", "en")
            attr(w, TAG_URI, "printer-uri", printerUri)
            attr(w, TAG_NAME, "requesting-user-name", "PrintJet")
            REQUESTED.forEachIndexed { i, name ->
                attr(w, TAG_KEYWORD, if (i == 0) "requested-attributes" else "", name)
            }
            w.writeByte(TAG_END)
        }
        return out.toByteArray()
    }

    /** One attribute group of an answer: its delimiter tag (1 operation, 2 job, 4 printer) and attributes. */
    class Group(val tag: Int, val attributes: Map<String, List<String>>)

    /**
     * The answer's attribute groups in order, each on its own (Get-Jobs sends one job group per
     * job). Collection values (media-col and the like) are skipped, members and all.
     */
    fun groups(body: ByteArray): List<Group> {
        if (body.size < 8) return emptyList()
        val out = mutableListOf<Group>()
        var attrs: LinkedHashMap<String, MutableList<String>>? = null
        var current = ""
        var depth = 0
        var i = 8
        while (i < body.size) {
            val tag = body[i].toInt() and 0xff
            i++
            if (tag == TAG_END) break
            if (tag < 0x10) {
                attrs = LinkedHashMap<String, MutableList<String>>().also { out += Group(tag, it) }
                current = ""
                depth = 0
                continue
            }
            if (i + 2 > body.size) break
            val nameLen = u16(body, i)
            i += 2
            if (i + nameLen + 2 > body.size) break
            val name = String(body, i, nameLen, Charsets.US_ASCII)
            i += nameLen
            val valueLen = u16(body, i)
            i += 2
            if (i + valueLen > body.size) break
            val raw = body.copyOfRange(i, i + valueLen)
            i += valueLen
            when {
                tag == TAG_BEGIN_COLLECTION -> { if (name.isNotEmpty()) current = name; depth++; continue }
                tag == TAG_END_COLLECTION -> { depth = (depth - 1).coerceAtLeast(0); continue }
                depth > 0 -> continue
            }
            if (name.isNotEmpty()) current = name
            if (current.isEmpty()) continue
            attrs?.getOrPut(current) { mutableListOf() }?.add(decode(tag, raw))
        }
        return out
    }

    /** Attribute name to values. Enums and integers come back as decimal strings. */
    fun parse(body: ByteArray): Map<String, List<String>> {
        if (body.size < 8) return emptyMap()
        var i = 8
        val out = LinkedHashMap<String, MutableList<String>>()
        var current = ""
        while (i < body.size) {
            val tag = body[i].toInt() and 0xff
            i++
            if (tag == TAG_END) break
            if (tag < 0x10) continue
            if (i + 2 > body.size) break
            val nameLen = u16(body, i)
            i += 2
            if (i + nameLen + 2 > body.size) break
            val name = if (nameLen == 0) current else String(body, i, nameLen, Charsets.US_ASCII)
            i += nameLen
            val valueLen = u16(body, i)
            i += 2
            if (i + valueLen > body.size) break
            val raw = body.copyOfRange(i, i + valueLen)
            i += valueLen
            if (name.isEmpty()) continue
            current = name
            out.getOrPut(name) { mutableListOf() }.add(decode(tag, raw))
        }
        return out
    }

    fun facts(httpUrl: String, printerUri: String, body: ByteArray): PrinterFacts? {
        val attrs = parse(body)
        val formats = attrs["document-format-supported"].orEmpty().map { it.lowercase() }
        val name = attrs["printer-name"]?.firstOrNull()?.takeIf { it.isNotBlank() }
        if (formats.isEmpty() && name == null) return null
        val state = when (attrs["printer-state"]?.firstOrNull()) {
            "3" -> "Idle"
            "4" -> "Printing"
            "5" -> "Stopped"
            else -> null
        }
        val reasons = attrs["printer-state-reasons"].orEmpty()
            .filter { it.isNotBlank() && !it.equals("none", ignoreCase = true) }
            .takeIf { it.isNotEmpty() }
            ?.joinToString(", ")
        val sides = attrs["sides-supported"].orEmpty()
        return PrinterFacts(
            httpUrl = httpUrl,
            printerUri = printerUri,
            name = name,
            model = attrs["printer-make-and-model"]?.firstOrNull()?.takeIf { it.isNotBlank() },
            state = state,
            reasons = reasons,
            formats = formats,
            color = attrs["color-supported"]?.firstOrNull()?.let { it == "1" || it.equals("true", true) },
            duplex = if (sides.isEmpty()) null else sides.any { it.startsWith("two-sided") },
            caps = PrinterCaps.from(attrs),
            uuid = attrs["printer-uuid"]?.firstOrNull()?.let { PrinterNames.uuid(it) },
            markers = InkTanks.withoutFalseFull(Markers.from(attrs), listOf(name, attrs["printer-make-and-model"]?.firstOrNull())),
            operations = attrs["operations-supported"].orEmpty().mapNotNull { it.toIntOrNull() }
        )
    }

    private fun decode(tag: Int, raw: ByteArray): String = when (tag) {
        TAG_INTEGER, TAG_ENUM -> {
            var v = 0
            for (b in raw) v = (v shl 8) or (b.toInt() and 0xff)
            v.toString()
        }
        TAG_BOOLEAN -> if (raw.isNotEmpty() && raw[0] != 0.toByte()) "1" else "0"
        // rangeOfInteger: "lower-upper".
        TAG_RANGE -> if (raw.size == 8) {
            var lo = 0
            var hi = 0
            for (k in 0 until 4) lo = (lo shl 8) or (raw[k].toInt() and 0xff)
            for (k in 4 until 8) hi = (hi shl 8) or (raw[k].toInt() and 0xff)
            "$lo-$hi"
        } else ""
        else -> raw.toString(Charsets.UTF_8)
    }

    private fun attr(w: DataOutputStream, tag: Int, name: String, value: String) {
        val n = name.toByteArray(Charsets.US_ASCII)
        val v = value.toByteArray(Charsets.UTF_8)
        w.writeByte(tag)
        w.writeShort(n.size)
        w.write(n)
        w.writeShort(v.size)
        w.write(v)
    }

    private fun u16(b: ByteArray, i: Int) = ((b[i].toInt() and 0xff) shl 8) or (b[i + 1].toInt() and 0xff)

    private val REQUESTED = listOf(
        "document-format-supported",
        "printer-name",
        "printer-make-and-model",
        "printer-uuid",
        "printer-state",
        "printer-state-reasons",
        "printer-uri-supported",
        "color-supported",
        "sides-supported",
        "media-supported",
        "media-type-supported",
        "media-col-supported",
        "print-quality-supported",
        "print-color-mode-supported",
        "copies-supported",
        "multiple-document-handling-supported",
        "pwg-raster-document-sheet-back",
        "urf-supported",
        "marker-names",
        "marker-levels",
        "marker-colors",
        "marker-types",
        "marker-low-levels",
        // Create-Job and Send-Document: the job-id is known before the pages go out (Cancel print).
        "operations-supported"
    )

    private const val OP_GET_PRINTER_ATTRIBUTES = 0x000B
    private const val TAG_OPERATION = 0x01
    private const val TAG_END = 0x03
    private const val TAG_INTEGER = 0x21
    private const val TAG_BOOLEAN = 0x22
    private const val TAG_ENUM = 0x23
    private const val TAG_RANGE = 0x33
    private const val TAG_BEGIN_COLLECTION = 0x34
    private const val TAG_END_COLLECTION = 0x37
    private const val TAG_NAME = 0x42
    private const val TAG_KEYWORD = 0x44
    private const val TAG_URI = 0x45
    private const val TAG_CHARSET = 0x47
    private const val TAG_LANGUAGE = 0x48
}