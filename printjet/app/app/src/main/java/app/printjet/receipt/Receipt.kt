package app.printjet.receipt

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import org.json.JSONArray
import org.json.JSONObject

/** What a receipt says, besides its items; [key] is its name in the kept file and in the AI's answer. */
enum class Field(val title: String, val key: String) {
    CATEGORY("Category", "category"),
    SUBCATEGORY("Subcategory", "subcategory"),

    MERCHANT("Name", "merchant"),
    ADDRESS("Address", "address"),
    PHONE("Phone", "phone"),
    EMAIL("Email", "email"),
    WEBSITE("Website", "website"),
    COUNTRY("Country", "country"),
    CITY("City", "city"),

    SUBTOTAL("Subtotal", "subtotal"),

    DISCOUNT("Discount", "discount"),
    TAX("Tax", "tax"),
    TIP("Tip", "tip"),
    TOTAL("Total", "total"),

    METHOD("Payment method", "payment_method"),
    CARD("Card type", "card_type"),
    CARD_NUMBER("Masked card number", "card_number"),
    TENDERED("Amount tendered", "amount_tendered"),
    CHANGE("Change due", "change_due"),
    DATE("Payment date", "date"),
    TIME("Payment time", "time")
}

/** The groups of a receipt's data, in the order they are shown and printed. The items are the first thing in [UNITS]. */
enum class Section(val title: String?, val fields: List<Field>) {
    KIND(null, listOf(Field.CATEGORY, Field.SUBCATEGORY)),
    MERCHANT("Merchant", listOf(Field.MERCHANT, Field.ADDRESS, Field.PHONE, Field.EMAIL, Field.WEBSITE, Field.COUNTRY, Field.CITY)),
    UNITS("Units", listOf(Field.SUBTOTAL)),
    SUMMARY("Summary", listOf(Field.DISCOUNT, Field.TAX, Field.TIP, Field.TOTAL)),
    PAYMENT("Payment", listOf(Field.METHOD, Field.CARD, Field.CARD_NUMBER, Field.TENDERED, Field.CHANGE, Field.DATE, Field.TIME))
}

/** A line of a receipt: [price] is that of one and [each] its number, [sum] what the line adds to the bill, if that is known. */
data class Item(val name: String = "", val quantity: String = "", val price: String = "", val sum: BigDecimal? = null, val each: BigDecimal? = null) {
    val isEmpty: Boolean get() = name.isBlank() && quantity.isBlank() && price.isBlank()

    fun hasTextOf(other: Item?): Boolean = other != null && name == other.name && quantity == other.quantity && price == other.price

    private val many: BigDecimal? get() = if (quantity.isBlank()) BigDecimal.ONE else Amounts.parse(quantity, quantity = true)

    /** "kg", or nothing if things are counted. */
    private val unit: String get() = quantity.filter { it.isLetter() }.lowercase()

    /**
     * The numbers that the texts give, once they were changed by hand. The line's sum is quantity
     * times price only where it was before ([old]): 250 g at a price for a kilogram aren't. There
     * it changes as much as they do. Unknown is better than wrong.
     */
    internal fun counted(old: Item?, mark: Char?, decimals: Int): Item {
        val now = old?.each?.takeIf { price == old.price } ?: Amounts.parse(price, mark = mark)
        val made = many?.let { m -> now?.times(m) }
        val before = old?.each?.let { e -> old.many?.times(e) }
        val sum = when {
            made == null -> null
            old?.sum == null || before == null -> made.takeIf { unit.isEmpty() }
            unit != old.unit -> null
            (before - old.sum).abs() <= CENT -> made
            before.signum() == 0 -> null
            else -> old.sum * made.divide(before, MathContext.DECIMAL64)
        }
        return copy(each = now, sum = sum?.setScale(decimals, RoundingMode.HALF_UP))
    }

    private companion object {
        /** A line's sum is rounded. */
        val CENT = BigDecimal("0.01")
    }
}

/**
 * The data of one receipt: every value is text as it is shown, free to edit; one that is missing
 * has no entry in [texts]. [numbers] are the same amounts to add up, without a sign for the
 * discount.
 */
data class Receipt(
    val texts: Map<Field, String> = emptyMap(),
    val numbers: Map<Field, BigDecimal> = emptyMap(),
    val items: List<Item> = emptyList(),
    val currency: String = ""
) {
    operator fun get(field: Field): String = texts[field].orEmpty()

    fun with(field: Field, text: String) = copy(texts = texts + (field to text))

    fun with(index: Int, item: Item) = copy(items = items.mapIndexed { i, it -> if (i == index) item else it })

    /** What this receipt puts before its decimals, see [Amounts.markOf]. */
    internal val mark: Char? get() = Amounts.markOf((AMOUNTS + Field.TENDERED + Field.CHANGE).map { this[it] } + items.map { it.price }, currency)

    /** At least one value is there. */
    val isFilled: Boolean get() = texts.values.any { it.isNotBlank() } || items.any { !it.isEmpty }

    /** This one after editing [before] by hand: tidied, empty values gone, and the numbers of what was changed read from its text. */
    fun edited(before: Receipt): Receipt {
        // As it was printed: what was typed can be anything.
        val mark = before.mark ?: mark
        val kept = texts.mapValues { it.value.trim() }.filterValues { it.isNotEmpty() }
        return Receipt(
            texts = kept,
            numbers = AMOUNTS.mapNotNull { f ->
                val text = kept[f] ?: return@mapNotNull null
                val n = if (text == before.texts[f]) before.numbers[f] else Amounts.parse(text, mark = mark)?.let { if (f == Field.DISCOUNT) it.abs() else it }
                n?.let { f to it }
            }.toMap(),
            items = items.mapIndexed { i, it ->
                val now = Item(it.name.trim(), it.quantity.trim(), it.price.trim())
                val old = before.items.getOrNull(i)
                if (old != null && now.quantity == old.quantity && now.price == old.price) now.copy(sum = old.sum, each = old.each) else now.counted(old, mark, Amounts.decimals(currency))
            }.filterNot { it.isEmpty },
            currency = currency
        )
    }

    fun hasTextOf(other: Receipt): Boolean = texts == other.texts && items.size == other.items.size && items.indices.all { items[it].hasTextOf(other.items[it]) }

    /** What all items cost, if each says so. */
    val itemsSum: BigDecimal? get() = items.mapNotNull { it.sum }.takeIf { it.isNotEmpty() && it.size == items.size }?.reduce(BigDecimal::add)

    /**
     * The sentence for beside the subtotal or the total when it isn't what the other numbers
     * make; null if it is, or if that can't be told. Receipts differ: tax can be in the prices or
     * come on top, and a discount can be taken off the prices already. A tip written by hand may
     * be in the total or not.
     */
    fun doubt(field: Field): String? {
        val said = numbers[field] ?: return null
        val sum = itemsSum
        val discount = Part("discount", numbers[Field.DISCOUNT]?.negate(), this[Field.DISCOUNT].isNotEmpty())
        val tax = Part("tax", numbers[Field.TAX], this[Field.TAX].isNotEmpty())
        return when (field) {
            Field.SUBTOTAL -> doubt(said, "items", sum ?: return null, discount, tax.copy(number = tax.number?.negate()))
            Field.TOTAL -> {
                val tip = numbers[Field.TIP]
                if (tip == null && this[Field.TIP].isNotEmpty()) return null
                val subtotal = numbers[Field.SUBTOTAL]
                val from = if (subtotal != null) "subtotal" else "items"
                val base = subtotal ?: sum ?: return null
                if (tip != null && doubt(said, from, base, discount, tax) == null) return null
                doubt(said - (tip ?: BigDecimal.ZERO), from, base, discount, tax, tip)
            }
            else -> null
        }
    }

    private data class Part(val name: String, val number: BigDecimal?, val isThere: Boolean)

    private fun doubt(said: BigDecimal, from: String, base: BigDecimal, a: Part, b: Part, tip: BigDecimal? = null): String? {
        val ways = listOf(emptyList(), listOf(a), listOf(b), listOf(a, b)).filter { w -> w.all { it.number != null } }.map { w -> w to w.fold(base) { s, p -> s + p.number!! } }
        val (parts, nearest) = ways.minBy { (it.second - said).abs() }
        if ((nearest - said).abs() <= tolerance()) return null
        // Something is written that has no number, such as "10 %": it may be the difference.
        if ((a.isThere && a.number == null) || (b.isThere && b.number == null)) return null
        val names = listOf(from) + parts.map { it.name } + listOfNotNull(tip?.let { "tip" })
        val made = nearest + (tip ?: BigDecimal.ZERO)
        val list = if (names.size == 1) names[0] else names.dropLast(1).joinToString(", ") + " and " + names.last()
        val number = made.setScale(maxOf(Amounts.decimals(currency), made.stripTrailingZeros().scale())).toPlainString().let { if (mark == ',') it.replace('.', ',') else it }
        return "Doesn't add up: the $list ${if (names == listOf("subtotal")) "makes" else "make"} ${Amounts.withCurrency(number, currency)}."
    }

    /** Cash is rounded to 5 cents in some countries, and to whole crowns, rupees or 5 forints in others. */
    private fun tolerance() = BigDecimal(
        when (currency.uppercase()) {
            "SEK", "NOK", "DKK", "CZK", "ISK", "INR", "PKR", "₹" -> "0.50"
            "HUF" -> "2.50"
            else -> "0.05"
        }
    )

    internal fun toJson(): JSONObject = JSONObject()
        .put("texts", JSONObject().apply { texts.forEach { (f, t) -> put(f.key, t) } })
        .put("numbers", JSONObject().apply { numbers.forEach { (f, n) -> put(f.key, n.toPlainString()) } })
        .put("items", JSONArray(items.map { JSONObject().put("name", it.name).put("quantity", it.quantity).put("price", it.price).put("sum", it.sum?.toPlainString()).put("each", it.each?.toPlainString()) }))
        .put("currency", currency)

    companion object {
        /** The amounts that are added up. */
        internal val AMOUNTS = listOf(Field.SUBTOTAL, Field.DISCOUNT, Field.TAX, Field.TIP, Field.TOTAL)

        internal fun of(o: JSONObject): Receipt {
            val texts = o.getJSONObject("texts")
            val numbers = o.getJSONObject("numbers")
            val items = o.getJSONArray("items")
            return Receipt(
                texts = Field.entries.filter { texts.has(it.key) }.associateWith { texts.getString(it.key) },
                numbers = AMOUNTS.filter { numbers.has(it.key) }.associateWith { BigDecimal(numbers.getString(it.key)) },
                items = (0 until items.length()).map { items.getJSONObject(it) }.map {
                    fun number(key: String) = if (it.isNull(key)) null else BigDecimal(it.getString(key))
                    Item(it.getString("name"), it.getString("quantity"), it.getString("price"), number("sum"), number("each"))
                },
                currency = o.optString("currency")
            )
        }
    }
}
