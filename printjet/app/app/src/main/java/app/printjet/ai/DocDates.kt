package app.printjet.ai

import android.content.Context
import app.printjet.files.Doc
import app.printjet.files.Library
import java.io.File
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

/** What a date in a document means; [title] is asked about, [words] go into the reminder. */
enum class DateKind(val key: String, val title: String, val words: String) {
    CONTRACT("contract_end", "This contract has an end date", "Contract ends"),
    WARRANTY("warranty_end", "This warranty has an end date", "Warranty ends"),
    RECEIPT("return_deadline", "This can be returned until", "Last day to return it"),
    INSURANCE("policy_end", "This insurance has an end date", "Insurance ends"),
    INVOICE("invoice_due", "This invoice has a due date", "Invoice is due"),
    SUBSCRIPTION("subscription_renewal", "This subscription renews", "Subscription renews")
}

data class FoundDate(val kind: DateKind, val date: LocalDate)

/**
 * Dates in new scans that are worth a reminder, found by Claude. Off until the user switches it
 * on in Settings, as it sends text without a tap each time. ScanInsights runs it after a scan is
 * kept; what it finds stays beside the document until the document is opened.
 */
object DocDates {

    private fun prefs(context: Context) = context.getSharedPreferences("printjet-insights", Context.MODE_PRIVATE)

    fun isOn(context: Context): Boolean = Claude.available && prefs(context).getBoolean("dates", false)

    fun setOn(context: Context, on: Boolean) = prefs(context).edit().putBoolean("dates", on).apply()

    private fun kept(library: Library, doc: Doc) = File(library.side(doc), "dates.json")

    /** Takes those not offered yet along from one side folder to another, for a new file with the same pages. Blocking. */
    internal fun follow(from: File, to: File) {
        val old = File(from, "dates.json").takeIf { it.isFile } ?: return
        to.mkdirs()
        old.copyTo(File(to, "dates.json"), overwrite = true)
    }

    internal fun isDone(library: Library, doc: Doc): Boolean = kept(library, doc).exists()

    /** Looks for dates in [text] and keeps them with [doc]. Blocking. */
    internal fun find(library: Library, doc: Doc, text: String) {
        val answer = Claude.create().extract("$PROMPT\n\n<document>\n$text\n</document>", emptyList(), SCHEMA) ?: return
        val a = answer.getJSONArray("dates")
        // A kind or a day that doesn't exist is left out.
        val found = (0 until a.length()).mapNotNull { runCatching { read(a.getJSONObject(it)) }.getOrNull() }.distinct()
        // Not beside a document that was deleted meanwhile.
        if (library.fileOf(library.tree[doc.id] ?: return).exists()) write(library, doc, found)
    }

    private fun read(o: JSONObject) = FoundDate(DateKind.entries.first { it.key == o.getString("kind") }, LocalDate.parse(o.getString("date")))

    private fun write(library: Library, doc: Doc, dates: List<FoundDate>) {
        val to = kept(library, doc)
        to.parentFile?.mkdirs()
        to.writeText(JSONObject().put("dates", JSONArray(dates.map { JSONObject().put("kind", it.kind.key).put("date", it.date.toString()) })).toString())
    }

    /** The first date from [today] on that wasn't offered before; it won't be again. Disk work. */
    internal fun take(library: Library, doc: Doc, today: LocalDate = LocalDate.now()): FoundDate? = runCatching {
        val a = JSONObject(kept(library, doc).readText()).getJSONArray("dates")
        val dates = (0 until a.length()).map { read(a.getJSONObject(it)) }
        dates.firstOrNull { it.date >= today && it.date.year <= LAST_YEAR }?.also { write(library, doc, dates - it) }
    }.getOrNull()

    /** The last one that Material's calendar has. "31/12/9999" stands for "without an end". */
    private const val LAST_YEAR = 2100

    private const val PROMPT =
        "Below is the beginning of the text of a scanned document. If it is a contract, a warranty, a shop's receipt, an insurance policy, " +
            "an invoice or a subscription, give the days its owner has to know: when the contract, warranty or insurance ends, until when a purchase " +
            "can be returned, when the invoice is due, when the subscription renews. Work a day out only if the text gives both the start and the length. " +
            "Dates as YYYY-MM-DD, the most important first. An empty list for any other document, above all for identity documents, and when there is no such day."

    private val SCHEMA = JSONObject(
        """{"type":"object","additionalProperties":false,"required":["dates"],"properties":{"dates":{"type":"array","items":
        {"type":"object","additionalProperties":false,"required":["kind","date"],"properties":{
        "kind":{"type":"string","enum":${JSONArray(DateKind.entries.map { it.key })}},"date":{"type":"string","format":"date"}}}}}}"""
    )
}
