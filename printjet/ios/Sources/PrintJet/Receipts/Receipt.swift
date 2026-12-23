import Foundation

/// What a receipt says, besides its items; the raw value is its name in the kept file and in the AI's answer.
enum ReceiptField: String, CaseIterable, Identifiable {
    case category, subcategory
    case merchant, address, phone, email, website, country, city
    case subtotal
    case discount, tax, tip, total
    case method = "payment_method", card = "card_type", cardNumber = "card_number", tendered = "amount_tendered", change = "change_due", date, time

    var id: String { rawValue }

    var title: String {
        switch self {
        case .category: "Category"
        case .subcategory: "Subcategory"
        case .merchant: "Name"
        case .address: "Address"
        case .phone: "Phone"
        case .email: "Email"
        case .website: "Website"
        case .country: "Country"
        case .city: "City"
        case .subtotal: "Subtotal"
        case .discount: "Discount"
        case .tax: "Tax"
        case .tip: "Tip"
        case .total: "Total"
        case .method: "Payment method"
        case .card: "Card type"
        case .cardNumber: "Masked card number"
        case .tendered: "Amount tendered"
        case .change: "Change due"
        case .date: "Payment date"
        case .time: "Payment time"
        }
    }

    /// The amounts that are added up.
    static let amounts: [ReceiptField] = [.subtotal, .discount, .tax, .tip, .total]
}

/// The groups of a receipt's data, in the order they are shown and printed. The items are the first thing in [units].
enum ReceiptSection: CaseIterable, Identifiable {
    case kind, merchant, units, summary, payment

    var id: Self { self }

    var title: String? {
        switch self {
        case .kind: nil
        case .merchant: "Merchant"
        case .units: "Units"
        case .summary: "Summary"
        case .payment: "Payment"
        }
    }

    var fields: [ReceiptField] {
        switch self {
        case .kind: [.category, .subcategory]
        case .merchant: [.merchant, .address, .phone, .email, .website, .country, .city]
        case .units: [.subtotal]
        case .summary: [.discount, .tax, .tip, .total]
        case .payment: [.method, .card, .cardNumber, .tendered, .change, .date, .time]
        }
    }
}

/// A line of a receipt: [price] is that of one and [each] its number, [sum] what the line adds to the bill, if that is known.
struct ReceiptItem: Equatable {
    var name = ""
    var quantity = ""
    var price = ""
    var sum: Decimal?
    var each: Decimal?

    var isEmpty: Bool { [name, quantity, price].allSatisfy { $0.allSatisfy(\.isWhitespace) } }

    func hasText(of other: ReceiptItem) -> Bool { name == other.name && quantity == other.quantity && price == other.price }

    private var many: Decimal? { quantity.allSatisfy(\.isWhitespace) ? 1 : ReceiptAmounts.parse(quantity, quantity: true) }

    /// "kg", or nothing if things are counted.
    private var unit: String { quantity.filter(\.isLetter).lowercased() }

    /**
     The numbers that the texts give, once they were changed by hand. The line's sum is quantity
     times price only where it was before ([old]): 250 g at a price for a kilogram aren't. There
     it changes as much as they do. Unknown is better than wrong.
     */
    func counted(_ old: ReceiptItem?, mark: Character?, decimals: Int) -> ReceiptItem {
        let kept = old.flatMap { price == $0.price ? $0.each : nil }
        let now = kept ?? ReceiptAmounts.parse(price, mark: mark)
        let made = many.flatMap { m in now.map { $0 * m } }
        let before = old.flatMap { o in o.each.flatMap { e in o.many.map { $0 * e } } }
        var sum: Decimal?
        if let made {
            if let old, let was = old.sum, let before {
                if unit != old.unit { sum = nil } else if (before - was).magnitude <= Self.cent { sum = made } else if before != 0 { sum = was * made / before }
            } else if unit.isEmpty { sum = made }
        }
        var out = self
        out.each = now
        out.sum = sum.flatMap { $0.isNaN ? nil : ReceiptAmounts.rounded($0, decimals) }
        return out
    }

    /// A line's sum is rounded.
    private static let cent = Decimal(sign: .plus, exponent: -2, significand: 1)
}

/**
 The data of one receipt: every value is text as it is shown, free to edit; one that is missing has
 no entry in [texts]. [numbers] are the same amounts to add up, without a sign for the discount.
 */
struct Receipt: Equatable {
    var texts: [ReceiptField: String] = [:]
    var numbers: [ReceiptField: Decimal] = [:]
    var items: [ReceiptItem] = []
    var currency = ""

    subscript(field: ReceiptField) -> String {
        get { texts[field] ?? "" }
        set { texts[field] = newValue }
    }

    /// What this receipt puts before its decimals, see ReceiptAmounts.markOf.
    var mark: Character? { ReceiptAmounts.markOf((ReceiptField.amounts + [.tendered, .change]).map { self[$0] } + items.map(\.price), currency) }

    /// At least one value is there.
    var isFilled: Bool { texts.values.contains { !$0.allSatisfy(\.isWhitespace) } || items.contains { !$0.isEmpty } }

    /// This one after editing [before] by hand: tidied, empty values gone, and the numbers of what was changed read from its text.
    func edited(_ before: Receipt) -> Receipt {
        func trimmed(_ s: String) -> String { s.trimmingCharacters(in: .whitespacesAndNewlines) }
        // As it was printed: what was typed can be anything.
        let mark = before.mark ?? mark
        var out = Receipt(texts: texts.mapValues(trimmed).filter { !$0.value.isEmpty }, currency: currency)
        for f in ReceiptField.amounts {
            guard let text = out.texts[f] else { continue }
            out.numbers[f] = text == before.texts[f] ? before.numbers[f] : ReceiptAmounts.parse(text, mark: mark).map { f == .discount ? $0.magnitude : $0 }
        }
        out.items = items.enumerated().map { i, it in
            var now = ReceiptItem(name: trimmed(it.name), quantity: trimmed(it.quantity), price: trimmed(it.price))
            let old = before.items.indices.contains(i) ? before.items[i] : nil
            guard let old, now.quantity == old.quantity, now.price == old.price else { return now.counted(old, mark: mark, decimals: ReceiptAmounts.decimals(currency)) }
            (now.sum, now.each) = (old.sum, old.each)
            return now
        }.filter { !$0.isEmpty }
        return out
    }

    func hasText(of other: Receipt) -> Bool { texts == other.texts && items.count == other.items.count && zip(items, other.items).allSatisfy { $0.hasText(of: $1) } }

    /// What all items cost, if each says so.
    var itemsSum: Decimal? {
        let sums = items.compactMap(\.sum)
        return sums.isEmpty || sums.count < items.count ? nil : sums.reduce(0, +)
    }

    // MARK: - What doesn't add up

    /**
     The sentence for beside the subtotal or the total when it isn't what the other numbers make;
     nil if it is, or if that can't be told. Receipts differ: tax can be in the prices or come on
     top, and a discount can be taken off the prices already. A tip written by hand may be in the
     total or not.
     */
    func doubt(_ field: ReceiptField) -> String? {
        guard let said = numbers[field] else { return nil }
        let discount = Part(name: "discount", number: numbers[.discount].map { -$0 }, isThere: !self[.discount].isEmpty)
        var tax = Part(name: "tax", number: numbers[.tax], isThere: !self[.tax].isEmpty)
        switch field {
        case .subtotal:
            guard let sum = itemsSum else { return nil }
            tax.number = tax.number.map { -$0 }
            return doubt(said, "items", sum, discount, tax)
        case .total:
            let tip = numbers[.tip]
            if tip == nil, !self[.tip].isEmpty { return nil }
            let from = numbers[.subtotal] == nil ? "items" : "subtotal"
            guard let base = numbers[.subtotal] ?? itemsSum else { return nil }
            if tip != nil, doubt(said, from, base, discount, tax) == nil { return nil }
            return doubt(said - (tip ?? 0), from, base, discount, tax, tip: tip)
        default: return nil
        }
    }

    private struct Part {
        var name: String
        var number: Decimal?
        var isThere: Bool
    }

    private func doubt(_ said: Decimal, _ from: String, _ base: Decimal, _ a: Part, _ b: Part, tip: Decimal? = nil) -> String? {
        let ways = [[], [a], [b], [a, b]].filter { $0.allSatisfy { $0.number != nil } }.map { way in (way, way.reduce(base) { $0 + $1.number! }) }
        let (parts, nearest) = ways.min { ($0.1 - said).magnitude < ($1.1 - said).magnitude }!
        if (nearest - said).magnitude <= tolerance { return nil }
        // Something is written that has no number, such as "10 %": it may be the difference.
        if a.isThere && a.number == nil || b.isThere && b.number == nil { return nil }
        let names = [from] + parts.map(\.name) + (tip == nil ? [] : ["tip"])
        let list = names.count == 1 ? names[0] : names.dropLast().joined(separator: ", ") + " and " + names[names.count - 1]
        var number = ReceiptAmounts.written(nearest + (tip ?? 0), decimals: ReceiptAmounts.decimals(currency))
        if mark == "," { number = number.replacingOccurrences(of: ".", with: ",") }
        return "Doesn't add up: the \(list) \(names == ["subtotal"] ? "makes" : "make") \(ReceiptAmounts.withCurrency(number, currency))."
    }

    /// Cash is rounded to 5 cents in some countries, and to whole crowns, rupees or 5 forints in others.
    private var tolerance: Decimal {
        switch currency.uppercased() {
        case "SEK", "NOK", "DKK", "CZK", "ISK", "INR", "PKR", "₹": Decimal(sign: .plus, exponent: -1, significand: 5)
        case "HUF": Decimal(sign: .plus, exponent: -1, significand: 25)
        default: Decimal(sign: .plus, exponent: -2, significand: 5)
        }
    }

    // MARK: - Kept

    var json: JSON {
        func number(_ n: Decimal?) -> JSON { n.map { .string(ReceiptAmounts.written($0)) } ?? .null }
        let all = ReceiptField.allCases
        return [
            "texts": .object(all.compactMap { f in texts[f].map { .init(key: f.rawValue, value: .string($0)) } }),
            "numbers": .object(all.compactMap { f in numbers[f].map { .init(key: f.rawValue, value: number($0)) } }),
            "items": .array(items.map { ["name": .string($0.name), "quantity": .string($0.quantity), "price": .string($0.price), "sum": number($0.sum), "each": number($0.each)] }),
            "currency": .string(currency),
        ]
    }

    init(texts: [ReceiptField: String] = [:], numbers: [ReceiptField: Decimal] = [:], items: [ReceiptItem] = [], currency: String = "") {
        (self.texts, self.numbers, self.items, self.currency) = (texts, numbers, items, currency)
    }

    /// Nil if it isn't one.
    init?(_ json: JSON) {
        guard let texts = json["texts"], let numbers = json["numbers"], let items = json["items"] else { return nil }
        for f in ReceiptField.allCases { self.texts[f] = texts[f.rawValue]?.text }
        for f in ReceiptField.amounts { self.numbers[f] = numbers[f.rawValue]?.text.flatMap(ReceiptAmounts.exact) }
        self.items = items.items.map { i in
            func text(_ key: String) -> String { i[key]?.text ?? "" }
            return ReceiptItem(name: text("name"), quantity: text("quantity"), price: text("price"), sum: i["sum"]?.text.flatMap(ReceiptAmounts.exact), each: i["each"]?.text.flatMap(ReceiptAmounts.exact))
        }
        currency = json["currency"]?.text ?? ""
    }
}
