package app.printjet.receipt

import app.printjet.ai.FakeClaude
import java.math.BigDecimal
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the AI gives in tests: the receipts of DemoReceipts and others, as it should read them. */
object Answers {
    private fun amount(text: String, number: Any?) = JSONObject().put("text", text).put("number", number ?: JSONObject.NULL)

    /** Everything empty, as the schema demands it, with [values] put in. */
    fun page(vararg values: Pair<String, Any?>): String {
        val o = JSONObject().put("is_receipt", true).put("items", JSONArray())
        for (key in listOf("category", "subcategory", "merchant", "address", "phone", "email", "website", "country", "city", "date", "time", "currency",
            "discount_type", "payment_method", "card_type", "card_last_digits", "amount_tendered", "change_due")) o.put(key, "")
        for (key in listOf("subtotal", "discount", "tax", "tip", "total")) o.put(key, amount("", null))
        for ((k, v) in values) o.put(k, if (v is Pair<*, *>) amount(v.first as String, v.second) else v)
        return o.toString()
    }

    /** Each a name, a quantity, a price and the line's total; the price's number if it isn't clear from the text. */
    fun items(vararg lines: List<Any?>) = JSONArray(lines.map {
        JSONObject().put("name", it[0]).put("quantity", it[1]).put("price", it[2]).put("price_number", it.getOrNull(4) ?: Amounts.parse(it[2] as String) ?: JSONObject.NULL).put("line_total", it[3] ?: JSONObject.NULL)
    })

    val ENGLISH = page(
        "category" to "Groceries", "subcategory" to "Supermarket", "merchant" to "CORNER PANTRY", "address" to "12 Example Street, Springfield, IL", "phone" to "555-0142",
        "website" to "cornerpantry.example", "country" to "USA", "city" to "Springfield", "date" to "2026-03-14", "time" to "18:42", "currency" to "USD",
        "items" to items(listOf("Sourdough bread", "", "5.49", 5.49), listOf("Oat milk", "2", "3.25", 6.5), listOf("Olive oil 500 ml", "", "9.99", 9.99), listOf("Bananas", "1.25 lb", "1.99", 2.49)),
        "subtotal" to ("24.47" to 24.47), "tax" to ("2.02" to 2.02), "total" to ("26.49" to 26.49),
        "payment_method" to "Card", "card_type" to "Visa", "card_last_digits" to "4821", "change_due" to "0.00"
    )
    val GERMAN = page(
        "category" to "Groceries", "subcategory" to "Bakery", "merchant" to "Bäckerei Musterkorn", "city" to "Berlin", "country" to "Deutschland", "date" to "2026-11-05", "time" to "08:17", "currency" to "EUR",
        "items" to items(listOf("Roggenbrot", "", "4,80", 4.8), listOf("Brötchen", "6", "0,45", 2.7), listOf("Käsekuchen", "", "15,90", 15.9)),
        "subtotal" to ("23,40" to 23.4), "discount" to ("2,35" to 2.35), "discount_type" to "Kundenkarte", "tax" to ("1,38" to 1.38), "total" to ("21,05" to 21.05),
        "payment_method" to "Cash", "amount_tendered" to "50,00", "change_due" to "28,95"
    )
    val NONE = page("is_receipt" to false)
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReceiptTest {

    @get:Rule
    val ai = FakeClaude.Rule()

    private fun read(answer: String) = (ReceiptReader.answer(JSONObject(answer)) as Answer.Read).receipt

    private fun parsed(text: String) = Amounts.parse(text)?.toPlainString()

    @Test
    fun amountsAreReadAsTheyAreWritten() {
        val amounts = mapOf(
            "12.50" to "12.50", "12,50" to "12.50", "1.234,56 €" to "1234.56", "$1,234.56" to "1234.56", "1 234,56" to "1234.56", "1'234.50 CHF" to "1234.50", "1,234" to "1234", "12.345.678" to "12345678",
            "1,23,456.00" to "123456.00", "0,456" to "0.456", "1234,567" to "1234.567", "1200 JPY" to "1200", "Rs. 120" to "120", "12.-" to "12",
            "-2,00" to "-2.00", "2,00-" to "-2.00", "(2.00)" to "-2.00", "−3" to "-3", ".59" to "0.59", "-.50" to "-0.50", "$.99" to "0.99", ",5" to "0.5", ".500" to "0.500", "Rs.120" to "120", "१८०.५०" to "180.50", "١٢٫٥٠" to "12.50", "١٬٢٣٤٫٥" to "1234.5"
        )
        assertEquals(amounts, amounts.mapValues { parsed(it.key) })
        for (text in listOf("", "—", "free", "10 %", "2 x 1.50")) assertNull(text, parsed(text))
        assertEquals("a weight, not a thousand", "1.250", Amounts.parse("1,250 kg", quantity = true)?.toPlainString())
    }

    @Test
    fun threeDigitsAreDecimalsWhereTheReceiptWritesThemSo() {
        fun mark(currency: String, vararg amounts: String) = Amounts.markOf(amounts.toList(), currency)
        assertEquals(',', mark("EUR", "61,92 EUR", "1,759"))
        assertEquals('.', mark("USD", "$1,234.56"))
        assertEquals('.', mark("KWD", "3.500 KWD"))
        assertNull(mark("JPY", "3,000 JPY"))
        assertNull(mark("INR", "1,23,456"))
        assertNull("one of each", mark("EUR", "1,50", "2.50"))
        assertEquals("1.759", Amounts.parse("1,759 EUR", mark = ',')?.toPlainString())
        assertEquals("1759", Amounts.parse("1.759 EUR", mark = ',')?.toPlainString())
        assertEquals("3.500", Amounts.parse("3.500 KWD", mark = '.')?.toPlainString())
    }

    @Test
    fun aChangedLineIsCountedAsItWasPrinted() {
        fun changed(receipt: String, by: (Item) -> Item): Receipt = read(receipt).let { r -> r.with(0, by(r.items[0])).edited(r) }
        val fuel = Answers.page("currency" to "EUR", "items" to Answers.items(listOf("Super E10", "35,20 l", "1,759", 61.92, 1.759)), "total" to ("61,92" to 61.92))
        assertEquals("a litre has three decimals", BigDecimal("61.93"), changed(fuel) { it.copy(quantity = "35,21 l") }.items[0].sum)
        assertEquals(BigDecimal("62.27"), changed(fuel) { it.copy(price = "1,769 EUR") }.items[0].sum)
        val cheese = Answers.page("currency" to "EUR", "items" to Answers.items(listOf("Käse", "250 g", "15,90", 3.98)), "total" to ("3,98" to 3.98))
        val after = changed(cheese) { it.copy(price = "15,99 EUR") }
        assertEquals("250 g at a price for a kilogram", BigDecimal("4.00"), after.items[0].sum)
        assertEquals(BigDecimal("15.99"), after.items[0].each)
        assertNull("within 5 cents of the total", after.doubt(Field.TOTAL))
        assertNull("another unit: not known", changed(cheese) { it.copy(quantity = "0,25 kg") }.items[0].sum)
        assertEquals("given back", BigDecimal("-10.00"), changed(Answers.page("items" to Answers.items(listOf("Deposit", "2", "2.50", -5)))) { it.copy(quantity = "4") }.items[0].sum)
        val dinars = Answers.page("currency" to "KWD", "items" to Answers.items(listOf("Rice", "2", "3.500", 7, 3.5)), "total" to ("7.000" to 7))
        val more = changed(dinars) { it.copy(price = "3.750 KWD") }
        assertEquals(BigDecimal("7.500"), more.items[0].sum)
        assertEquals("Doesn't add up: the items make 7.500 KWD.", more.doubt(Field.TOTAL))
        assertEquals("a total typed by hand", BigDecimal("7.500"), read(dinars).let { r -> r.with(Field.TOTAL, "7.500 KWD").edited(r) }.numbers[Field.TOTAL])
        assertNull("new goods by weight: nobody knows for how much the price is", read(cheese).let { r -> r.copy(items = r.items + Item("Ham", "100 g", "2,00")).edited(r) }.items[1].sum)
    }

    @Test
    fun aTipWrittenByHandMayBeInTheTotalOrNot() {
        fun total(n: Double) = read(Answers.page("subtotal" to ("30.00" to 30), "tax" to ("3.00" to 3), "tip" to ("6.00" to 6), "total" to ("$n" to n))).doubt(Field.TOTAL)
        assertNull("only the printed total", total(33.0))
        assertNull("with the tip", total(39.0))
        assertEquals("Doesn't add up: the subtotal, tax and tip make 39.00.", total(45.0))
    }

    @Test
    fun theCurrencyStandsBehindEveryAmountThatHasNone() {
        assertEquals("12,50 EUR", Amounts.withCurrency("12,50", "EUR"))
        assertEquals("12,50 €", Amounts.withCurrency("12,50", "€"))
        assertEquals("CHF 12.50", Amounts.withCurrency("CHF 12.50", "CHF"))
        assertEquals("$12.50", Amounts.withCurrency("$12.50", "USD"))
        assertEquals("", Amounts.withCurrency("", "EUR"))
        assertEquals("12,50", Amounts.withCurrency("12,50", ""))
        val r = read(Answers.GERMAN)
        assertEquals(listOf("23,40 EUR", "1,38 EUR", "21,05 EUR", "50,00 EUR", "28,95 EUR"), listOf(Field.SUBTOTAL, Field.TAX, Field.TOTAL, Field.TENDERED, Field.CHANGE).map { r[it] })
        assertEquals("0,45 EUR", r.items[1].price)
        assertEquals("the discount goes without, but with its kind", "2,35 Kundenkarte", r[Field.DISCOUNT])
    }

    @Test
    fun theAnswerBecomesTextWithoutWhatIsMissing() {
        val r = read(Answers.ENGLISH)
        assertEquals("•••• 4821", r[Field.CARD_NUMBER])
        assertEquals("CORNER PANTRY", r[Field.MERCHANT])
        assertFalse(Field.EMAIL in r.texts || Field.TIP in r.texts || Field.DISCOUNT in r.texts)
        assertEquals(4, r.items.size)
        assertEquals("a receipt with only a total", setOf(Field.TOTAL), read(Answers.page("total" to (" 5.00 " to 5))).texts.keys)
        assertEquals(Answer.NoReceipt, ReceiptReader.answer(JSONObject(Answers.NONE)))
        assertEquals("nothing on it can be read", Answer.NoReceipt, ReceiptReader.answer(JSONObject(Answers.page())))
        assertEquals("kept and read again", r, Receipt.of(JSONObject(r.toJson().toString())))
    }

    /** See the comment there: a stand-in model refuses a schema with more than 16 of them. */
    @Test
    fun theSchemaIsOneTheApiTakes() {
        var either = 0
        fun check(o: JSONObject) {
            when (o.get("type")) {
                "object" -> {
                    assertFalse(o.getBoolean("additionalProperties"))
                    val p = o.getJSONObject("properties")
                    assertEquals(p.keys().asSequence().toSet(), o.getJSONArray("required").let { a -> (0 until a.length()).map(a::getString).toSet() })
                    p.keys().forEach { check(p.getJSONObject(it)) }
                }
                "array" -> check(o.getJSONObject("items"))
                is JSONArray -> either++
            }
        }
        check(ReceiptReader.SCHEMA)
        assertEquals(7, either)
        assertEquals("the stand-in's answers have its shape", ReceiptReader.SCHEMA.getJSONObject("properties").keys().asSequence().toSet(), JSONObject(Answers.page()).keys().asSequence().toSet())
    }

    @Test
    fun whatDoesNotAddUpIsSaidAndNotChanged() {
        fun doubts(vararg values: Pair<String, Any?>) = read(Answers.page("currency" to "EUR", *values)).let { r -> listOf(Field.SUBTOTAL, Field.TOTAL).map(r::doubt) }
        val ok = listOf(null, null)
        val bread = Answers.items(listOf("Bread", "2", "5.00", 10))
        assertEquals("tax on top", ok, read(Answers.ENGLISH).let { r -> listOf(r.doubt(Field.SUBTOTAL), r.doubt(Field.TOTAL)) })
        assertEquals("tax inside, discount", ok, read(Answers.GERMAN).let { r -> listOf(r.doubt(Field.SUBTOTAL), r.doubt(Field.TOTAL)) })
        assertEquals("no subtotal", ok, doubts("items" to bread, "tax" to ("1.00" to 1), "tip" to ("2.00" to 2), "total" to ("13.00" to 13)))
        assertEquals("subtotal without the tax of the prices", ok, doubts("items" to bread, "subtotal" to ("8.40" to 8.4), "tax" to ("1.60" to 1.6), "total" to ("10.00" to 10)))
        assertEquals("rounded to 5 cents", ok, doubts("items" to Answers.items(listOf("Bread", "", "4.98", 4.98)), "total" to ("5.00" to 5)))
        assertEquals("only a total", ok, doubts("total" to ("13.00" to 13)))
        assertEquals("an item without a price", ok, doubts("items" to Answers.items(listOf("Bread", "", "5.00", 5), listOf("Bag", "", "", null)), "total" to ("9.00" to 9)))
        assertEquals("a discount in percent only", ok, doubts("items" to bread, "discount" to ("10" to null), "discount_type" to "%", "total" to ("9.00" to 9)))

        assertEquals(listOf(null, "Doesn't add up: the items and tip make 12.00 EUR."), doubts("items" to bread, "tip" to ("2.00" to 2), "total" to ("15.00" to 15)))
        assertEquals(listOf("Doesn't add up: the items make 10.00 EUR.", null), doubts("items" to bread, "subtotal" to ("11.00" to 11), "total" to ("11.00" to 11)))
        assertEquals(listOf(null, "Doesn't add up: the subtotal, discount, tax and tip make 10.00 EUR."),
            doubts("subtotal" to ("10.00" to 10), "discount" to ("3.00" to 3), "tax" to ("1.00" to 1), "tip" to ("2.00" to 2), "total" to ("10.50" to 10.5)))
        fun total(text: String) = doubts("subtotal" to (text to 100000), "total" to (text to 123456))[1]
        assertEquals("with the receipt's own decimal comma", "Doesn't add up: the subtotal makes 100000,00 EUR.", total("123.456,00"))
        assertEquals("groups of two digits are none", "Doesn't add up: the subtotal makes 100000.00 EUR.", total("1,23,456"))
        assertEquals("rupees are rounded to whole ones", null, read(Answers.page("currency" to "INR", "subtotal" to ("470.00" to 470), "tax" to ("23.50" to 23.5), "total" to ("494.00" to 494))).doubt(Field.TOTAL))
    }

    @Test
    fun editingKeepsTheNumbersOfWhatStayedAndReadsTheRest() {
        val before = read(Answers.GERMAN)
        val draft = before.with(Field.TOTAL, " 22,05 EUR ").with(Field.DISCOUNT, "-1,35").with(Field.CITY, "  ").with(1, before.items[1].copy(quantity = "8")).with(0, Item("", " ", ""))
            .let { it.copy(items = it.items + Item() + Item("Tüte", "", "0,10")) }
        val after = draft.edited(before)
        assertEquals("22,05 EUR", after[Field.TOTAL])
        assertEquals(BigDecimal("22.05"), after.numbers[Field.TOTAL])
        assertEquals(BigDecimal("1.35"), after.numbers[Field.DISCOUNT])
        assertEquals(before.numbers[Field.TAX], after.numbers[Field.TAX])
        assertFalse("emptied: missing", Field.CITY in after.texts)
        assertEquals("the emptied line and the empty new one are gone", listOf("Brötchen", "Käsekuchen", "Tüte"), after.items.map { it.name })
        assertEquals(listOf(BigDecimal("3.60"), BigDecimal("15.9"), BigDecimal("0.10")), after.items.map { it.sum })
        assertTrue("spaces aren't a change", before.with(Field.TOTAL, "21,05 EUR ").edited(before).hasTextOf(before))
        assertFalse(after.hasTextOf(before))
        assertFalse(Receipt(items = listOf(Item(" "))).isFilled)
    }
}
