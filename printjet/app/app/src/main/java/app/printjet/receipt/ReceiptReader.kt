package app.printjet.receipt

import app.printjet.ai.Attachment
import app.printjet.ai.Claude
import java.math.BigDecimal
import org.json.JSONArray
import org.json.JSONObject

/** What the AI said about one page. */
sealed interface Answer {
    data class Read(val receipt: Receipt) : Answer
    object NoReceipt : Answer
}

/** One receipt read by the AI from the picture of its page. */
object ReceiptReader {

    private val PROMPT = """
        The picture is one page. If it shows a receipt, a bill or an invoice, set is_receipt to true and give its data. Otherwise set is_receipt to false and leave everything else empty. If it shows several receipts, take the one in front.

        What isn't there or can't be read is an empty text, an empty list, or null for a number. Never guess an amount, and work one out only where it says so below. Leave out amounts that are only suggested, such as a table of possible tips.

        Texts:
        - category: in English, one of Groceries, Restaurant, Transport, Fuel, Travel, Accommodation, Health, Clothing, Electronics, Household, Office, Entertainment, Services, Other. subcategory: one or two English words that say it more exactly.
        - merchant, address, phone, email, website: as printed, in the script of the receipt; the address in one line. country and city: only if they are printed or the address makes them clear.
        - date: as YYYY-MM-DD; if day and month could be mixed up, go by the country. time: as HH:MM, 24 hours. If a part is missing, as printed.
        - payment_method: such as Cash or Card. card_type: such as Visa. card_last_digits: only the last 4 digits of the card's number.

        Amounts: "text" is the amount as printed or written by hand, without the currency. "number" is the same as a plain number. currency: the three-letter code if it is clear, otherwise the sign as printed.
        - items: each thing bought or service, in order. quantity: as printed, with its unit if it has one; empty if none is printed. price: the price of one, as printed; if only the price of the whole line is printed, divide it by the quantity. price_number: the same as a plain number. line_total: what the line adds to the bill, negative for something given back or taken off. A discount in a line of its own for the whole bill is no item. Neither are subtotals, taxes, tips and payments.
        - discount: what is taken off the whole bill, and discount_type: "%" if the text is a percentage, otherwise what kind it is, if printed. Its number is the money taken off, without a minus, and null if only a percentage is printed.
        - tax: all taxes of the bill together; if several are printed without their sum, add only these up.
        - tip: also one written by hand. total: what was to pay in the end, with a tip written by hand if a new total was written with it.
        - amount_tendered: what was given in cash. change_due: what came back.
    """.trimIndent()

    /** An object with all its keys required, as the API wants it. */
    private fun form(vararg keys: Pair<String, JSONObject>) = JSONObject().put("type", "object").put("additionalProperties", false)
        .put("properties", JSONObject().apply { keys.forEach { (k, v) -> put(k, v) } }).put("required", JSONArray(keys.map { it.first }))

    /**
     * What is missing is an empty text, not null: the API allows few values that can be one or
     * the other (16 in models that may stand in), and only the numbers need it.
     */
    internal val SCHEMA: JSONObject by lazy {
        val text = { JSONObject().put("type", "string") }
        val number = { JSONObject().put("type", JSONArray(listOf("number", "null"))) }
        val amount = { form("text" to text(), "number" to number()) }
        form(
            "is_receipt" to JSONObject().put("type", "boolean"),
            *listOf("category", "subcategory", "merchant", "address", "phone", "email", "website", "country", "city", "date", "time", "currency").map { it to text() }.toTypedArray(),
            "items" to JSONObject().put("type", "array").put("items", form("name" to text(), "quantity" to text(), "price" to text(), "price_number" to number(), "line_total" to number())),
            "subtotal" to amount(), "discount" to amount(), "discount_type" to text(), "tax" to amount(), "tip" to amount(), "total" to amount(),
            *listOf("payment_method", "card_type", "card_last_digits", "amount_tendered", "change_due").map { it to text() }.toTypedArray()
        )
    }

    /** Blocking; null if [claude] was stopped. */
    fun read(claude: Claude, page: Attachment): Answer? = claude.extract(PROMPT, listOf(page), SCHEMA)?.let(::answer)

    internal fun answer(o: JSONObject): Answer {
        if (!o.optBoolean("is_receipt")) return Answer.NoReceipt
        fun text(o: JSONObject?, key: String) = if (o == null || o.isNull(key)) "" else o.optString(key).trim()
        fun number(o: JSONObject?, key: String) = if (o == null || o.isNull(key)) null else o.optDouble(key).takeIf { it.isFinite() }?.let(BigDecimal::valueOf)
        val currency = text(o, "currency")
        fun money(text: String) = Amounts.withCurrency(text, currency)
        val texts = Field.entries.associateWith { f ->
            when (f) {
                Field.DISCOUNT -> listOf(text(o.optJSONObject(f.key), "text"), text(o, "discount_type")).filter { it.isNotEmpty() }.joinToString(" ")
                in Receipt.AMOUNTS -> money(text(o.optJSONObject(f.key), "text"))
                Field.TENDERED, Field.CHANGE -> money(text(o, f.key))
                Field.CARD_NUMBER -> text(o, "card_last_digits").filter { it.isDigit() }.takeLast(4).let { if (it.isEmpty()) "" else "•••• $it" }
                else -> text(o, f.key)
            }
        }.filterValues { it.isNotEmpty() }
        val items = o.optJSONArray("items") ?: JSONArray()
        val receipt = Receipt(
            texts = texts,
            numbers = Receipt.AMOUNTS.filter { it in texts }.mapNotNull { f ->
                number(o.optJSONObject(f.key), "number")?.let { f to if (f == Field.DISCOUNT) it.abs() else it }
            }.toMap(),
            items = (0 until items.length()).mapNotNull { items.optJSONObject(it) }.map {
                Item(text(it, "name"), text(it, "quantity"), money(text(it, "price")), number(it, "line_total"), number(it, "price_number"))
            }.filterNot { it.isEmpty },
            currency = currency
        )
        return if (receipt.isFilled) Answer.Read(receipt) else Answer.NoReceipt
    }
}
