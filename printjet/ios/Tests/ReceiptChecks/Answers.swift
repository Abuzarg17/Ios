import Foundation

/// What the AI gives in the checks: made-up receipts, as it should read them (Android's ReceiptTest).
enum Answers {
    static func amount(_ text: String, _ number: Double?) -> JSON { ["text": .string(text), "number": number.map { .number($0) } ?? .null] }

    /// Everything empty, as the form demands it, with [values] put in.
    static func page(_ values: KeyValuePairs<String, JSON>) -> JSON {
        var o: [(String, JSON)] = [("is_receipt", true), ("items", [])]
        for key in ["category", "subcategory", "merchant", "address", "phone", "email", "website", "country", "city", "date", "time", "currency", "discount_type", "payment_method", "card_type", "card_last_digits", "amount_tendered", "change_due"] { o.append((key, "")) }
        for key in ["subtotal", "discount", "tax", "tip", "total"] { o.append((key, amount("", nil))) }
        for (k, v) in values { if let i = o.firstIndex(where: { $0.0 == k }) { o[i].1 = v } else { o.append((k, v)) } }
        return .object(o.map { .init(key: $0.0, value: $0.1) })
    }

    struct Line {
        var name: String, quantity: String, price: String, total: Double?, each: Double?
        init(_ name: String, _ quantity: String, _ price: String, _ total: Double?, _ each: Double? = nil) { (self.name, self.quantity, self.price, self.total, self.each) = (name, quantity, price, total, each) }
    }

    /// Each a name, a quantity, a price and the line's total; the price's number if it isn't clear from the text.
    static func items(_ lines: Line...) -> JSON {
        .array(lines.map { l in
            let each = l.each.map { JSON.number($0) } ?? ReceiptAmounts.parse(l.price).map { .number(Double(ReceiptAmounts.written($0))!) } ?? .null
            return ["name": .string(l.name), "quantity": .string(l.quantity), "price": .string(l.price), "price_number": each, "line_total": l.total.map { .number($0) } ?? .null]
        })
    }

    static let english = page([
        "category": "Groceries", "subcategory": "Supermarket", "merchant": "CORNER PANTRY", "address": "12 Example Street, Springfield, IL", "phone": "555-0142",
        "website": "cornerpantry.example", "country": "USA", "city": "Springfield", "date": "2026-03-14", "time": "18:42", "currency": "USD",
        "items": items(Line("Sourdough bread", "", "5.49", 5.49), Line("Oat milk", "2", "3.25", 6.5), Line("Olive oil 500 ml", "", "9.99", 9.99), Line("Bananas", "1.25 lb", "1.99", 2.49)),
        "subtotal": amount("24.47", 24.47), "tax": amount("2.02", 2.02), "total": amount("26.49", 26.49),
        "payment_method": "Card", "card_type": "Visa", "card_last_digits": "4821", "change_due": "0.00",
    ])
    static let german = page([
        "category": "Groceries", "subcategory": "Bakery", "merchant": "Bäckerei Musterkorn", "city": "Berlin", "country": "Deutschland", "date": "2026-11-05", "time": "08:17", "currency": "EUR",
        "items": items(Line("Roggenbrot", "", "4,80", 4.8), Line("Brötchen", "6", "0,45", 2.7), Line("Käsekuchen", "", "15,90", 15.9)),
        "subtotal": amount("23,40", 23.4), "discount": amount("2,35", 2.35), "discount_type": "Kundenkarte", "tax": amount("1,38", 1.38), "total": amount("21,05", 21.05),
        "payment_method": "Cash", "amount_tendered": "50,00", "change_due": "28,95",
    ])
    static let none = page(["is_receipt": false])
}
