import Foundation

/// One receipt read by the AI from the picture of its page.
enum ReceiptReader {
    static let prompt = """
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
    """

    /**
     What is missing is an empty text, not null: the API allows few values that can be one or the
     other (16 in models that may stand in), and only the numbers need it.
     */
    static let form: JSON = {
        let amount = JSON.form(["text": .aText, "number": .maybeNumber])
        return .form([
            "is_receipt": .aFlag,
            "category": .aText, "subcategory": .aText, "merchant": .aText, "address": .aText, "phone": .aText, "email": .aText, "website": .aText, "country": .aText, "city": .aText,
            "date": .aText, "time": .aText, "currency": .aText,
            "items": .list(of: .form(["name": .aText, "quantity": .aText, "price": .aText, "price_number": .maybeNumber, "line_total": .maybeNumber])),
            "subtotal": amount, "discount": amount, "discount_type": .aText, "tax": amount, "tip": amount, "total": amount,
            "payment_method": .aText, "card_type": .aText, "card_last_digits": .aText, "amount_tendered": .aText, "change_due": .aText,
        ])
    }()

    /// What the AI said about a page; nil if there is no receipt on it.
    static func receipt(_ o: JSON) -> Receipt? {
        guard o["is_receipt"]?.flag == true else { return nil }
        func text(_ o: JSON?, _ key: String) -> String { o?[key]?.text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? "" }
        // JSON has only this kind of number; written out in its shortest form it is the one the AI wrote.
        func number(_ o: JSON?, _ key: String) -> Decimal? { o?[key]?.number.flatMap { $0.magnitude < 1e15 ? ReceiptAmounts.exact("\($0)") : nil } }
        let currency = text(o, "currency")
        func money(_ s: String) -> String { ReceiptAmounts.withCurrency(s, currency) }
        var r = Receipt(currency: currency)
        for f in ReceiptField.allCases {
            let said: String
            switch f {
            case .discount: said = [text(o["discount"], "text"), text(o, "discount_type")].filter { !$0.isEmpty }.joined(separator: " ")
            case .subtotal, .tax, .tip, .total: said = money(text(o[f.rawValue], "text"))
            case .tendered, .change: said = money(text(o, f.rawValue))
            case .cardNumber:
                let last = text(o, "card_last_digits").filter(\.isNumber).suffix(4)
                said = last.isEmpty ? "" : "•••• \(last)"
            default: said = text(o, f.rawValue)
            }
            if !said.isEmpty { r.texts[f] = said }
        }
        for f in ReceiptField.amounts where r.texts[f] != nil { r.numbers[f] = number(o[f.rawValue], "number").map { f == .discount ? $0.magnitude : $0 } }
        r.items = (o["items"]?.items ?? []).map {
            ReceiptItem(name: text($0, "name"), quantity: text($0, "quantity"), price: money(text($0, "price")), sum: number($0, "line_total"), each: number($0, "price_number"))
        }.filter { !$0.isEmpty }
        return r.isFilled ? r : nil
    }
}
