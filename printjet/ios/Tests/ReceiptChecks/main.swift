import Foundation

var passed = 0, failed = 0
func check(_ what: String, _ ok: Bool, line: Int = #line) { if ok { passed += 1 } else { failed += 1; print("FAILED line \(line): \(what)") } }
func same<T: Equatable>(_ what: String, _ got: T, _ want: T, line: Int = #line) { check("\(what): got \(got), want \(want)", got == want, line: line) }

typealias Line = Answers.Line
func read(_ answer: JSON) -> Receipt { ReceiptReader.receipt(answer)! }
func n(_ s: String) -> Decimal { ReceiptAmounts.exact(s)! }

// Amounts are read as they are written.
do {
    let amounts = [
        "12.50": "12.50", "12,50": "12.50", "1.234,56 €": "1234.56", "$1,234.56": "1234.56", "1 234,56": "1234.56", "1'234.50 CHF": "1234.50", "1,234": "1234", "12.345.678": "12345678",
        "1,23,456.00": "123456.00", "0,456": "0.456", "1234,567": "1234.567", "1200 JPY": "1200", "Rs. 120": "120", "12.-": "12",
        "-2,00": "-2.00", "2,00-": "-2.00", "(2.00)": "-2.00", "−3": "-3", ".59": "0.59", "-.50": "-0.50", "$.99": "0.99", ",5": "0.5", ".500": "0.500", "Rs.120": "120", "१८०.५०": "180.50", "١٢٫٥٠": "12.50", "١٬٢٣٤٫٥": "1234.5",
    ]
    for (text, number) in amounts { same(text, ReceiptAmounts.parse(text), n(number)) }
    for text in ["", "—", "free", "10 %", "2 x 1.50", String(repeating: "9", count: 60)] { same(text, ReceiptAmounts.parse(text), nil) }
    same("a weight, not a thousand", ReceiptAmounts.parse("1,250 kg", quantity: true), n("1.250"))
    same("never a Double", ReceiptAmounts.parse("0.1")! + ReceiptAmounts.parse("0.2")!, ReceiptAmounts.parse("0.3")!)
    same("written", [ReceiptAmounts.written(n("7.5"), decimals: 2), ReceiptAmounts.written(n("7"), decimals: 2), ReceiptAmounts.written(n("7.125"), decimals: 2), ReceiptAmounts.written(n("-100000"), decimals: 3)], ["7.50", "7.00", "7.125", "-100000.000"])
    same("halves", [n("1.005"), n("-1.005"), n("1.004")].map { ReceiptAmounts.rounded($0, 2) }, [n("1.01"), n("-1.01"), n("1")])
}

// Three digits are decimals where the receipt writes them so.
do {
    func mark(_ currency: String, _ amounts: String...) -> Character? { ReceiptAmounts.markOf(amounts, currency) }
    same("euros", mark("EUR", "61,92 EUR", "1,759"), ",")
    same("dollars", mark("USD", "$1,234.56"), ".")
    same("dinars", mark("KWD", "3.500 KWD"), ".")
    same("yen", mark("JPY", "3,000 JPY"), nil)
    same("rupees", mark("INR", "1,23,456"), nil)
    same("one of each", mark("EUR", "1,50", "2.50"), nil)
    same("a comma", ReceiptAmounts.parse("1,759 EUR", mark: ","), n("1.759"))
    same("a point among commas", ReceiptAmounts.parse("1.759 EUR", mark: ","), n("1759"))
    same("a point", ReceiptAmounts.parse("3.500 KWD", mark: "."), n("3.500"))
}

// A changed line is counted as it was printed.
do {
    func changed(_ answer: JSON, _ by: (inout ReceiptItem) -> Void) -> Receipt {
        let r = read(answer)
        var draft = r
        by(&draft.items[0])
        return draft.edited(r)
    }
    let fuel = Answers.page(["currency": "EUR", "items": Answers.items(Line("Super E10", "35,20 l", "1,759", 61.92, 1.759)), "total": Answers.amount("61,92", 61.92)])
    same("a litre has three decimals", changed(fuel) { $0.quantity = "35,21 l" }.items[0].sum, n("61.93"))
    same("its price", changed(fuel) { $0.price = "1,769 EUR" }.items[0].sum, n("62.27"))
    let cheese = Answers.page(["currency": "EUR", "items": Answers.items(Line("Käse", "250 g", "15,90", 3.98)), "total": Answers.amount("3,98", 3.98)])
    let after = changed(cheese) { $0.price = "15,99 EUR" }
    same("250 g at a price for a kilogram", after.items[0].sum, n("4.00"))
    same("each", after.items[0].each, n("15.99"))
    same("within 5 cents of the total", after.doubt(.total), nil)
    same("another unit: not known", changed(cheese) { $0.quantity = "0,25 kg" }.items[0].sum, nil)
    same("given back", changed(Answers.page(["items": Answers.items(Line("Deposit", "2", "2.50", -5))])) { $0.quantity = "4" }.items[0].sum, n("-10.00"))
    let dinars = Answers.page(["currency": "KWD", "items": Answers.items(Line("Rice", "2", "3.500", 7, 3.5)), "total": Answers.amount("7.000", 7)])
    let more = changed(dinars) { $0.price = "3.750 KWD" }
    same("dinars", more.items[0].sum, n("7.500"))
    same("their doubt", more.doubt(.total), "Doesn't add up: the items make 7.500 KWD.")
    var typed = read(dinars)
    typed[.total] = "7.500 KWD"
    same("a total typed by hand", typed.edited(read(dinars)).numbers[.total], n("7.500"))
    var ham = read(cheese)
    ham.items.append(ReceiptItem(name: "Ham", quantity: "100 g", price: "2,00"))
    same("new goods by weight: nobody knows for how much the price is", ham.edited(read(cheese)).items[1].sum, nil)
}

// A tip written by hand may be in the total or not.
do {
    func total(_ x: Double) -> String? {
        read(Answers.page(["subtotal": Answers.amount("30.00", 30), "tax": Answers.amount("3.00", 3), "tip": Answers.amount("6.00", 6), "total": Answers.amount("\(x)", x)])).doubt(.total)
    }
    same("only the printed total", total(33), nil)
    same("with the tip", total(39), nil)
    same("neither", total(45), "Doesn't add up: the subtotal, tax and tip make 39.00.")
}

// The currency stands behind every amount that has none.
do {
    let cases = [("12,50", "EUR", "12,50 EUR"), ("12,50", "€", "12,50 €"), ("CHF 12.50", "CHF", "CHF 12.50"), ("$12.50", "USD", "$12.50"), ("", "EUR", ""), ("12,50", "", "12,50")]
    for (text, currency, want) in cases { same("currency", ReceiptAmounts.withCurrency(text, currency), want) }
    let r = read(Answers.german)
    same("amounts", [ReceiptField.subtotal, .tax, .total, .tendered, .change].map { r[$0] }, ["23,40 EUR", "1,38 EUR", "21,05 EUR", "50,00 EUR", "28,95 EUR"])
    same("a price", r.items[1].price, "0,45 EUR")
    same("the discount goes without, but with its kind", r[.discount], "2,35 Kundenkarte")
}

// The answer becomes text without what is missing.
do {
    let r = read(Answers.english)
    same("card", r[.cardNumber], "•••• 4821")
    same("shop", r[.merchant], "CORNER PANTRY")
    check("missing", [ReceiptField.email, .tip, .discount].allSatisfy { r.texts[$0] == nil })
    same("items", r.items.count, 4)
    same("a receipt with only a total", Array(read(Answers.page(["total": Answers.amount(" 5.00 ", 5)])).texts.keys), [.total])
    check("no receipt", ReceiptReader.receipt(Answers.none) == nil)
    check("nothing on it can be read", ReceiptReader.receipt(Answers.page([:])) == nil)
    same("kept and read again", Receipt(try JSON(parsing: r.json.data)), r)
    same("exactly what the AI wrote", r.numbers[.total], n("26.49"))
    check("numbers no receipt has", read(Answers.page(["total": Answers.amount("5", 1e300)])).numbers.isEmpty)
}

// The form is one the API takes: no more than 16 values that can be null.
do {
    var either = 0
    func walk(_ o: JSON) {
        if o["type"]?.items.isEmpty == false { either += 1 }
        if case .object(let members)? = o["properties"] {
            check("closed", o["additionalProperties"]?.flag == false)
            same("all required", o["required"]!.items.compactMap(\.text), members.map(\.key))
            members.forEach { walk($0.value) }
        }
        if let items = o["items"] { walk(items) }
    }
    walk(ReceiptReader.form)
    same("either", either, 7)
    func keys(_ o: JSON?) -> Set<String> { if case .object(let m)? = o { Set(m.map(\.key)) } else { [] } }
    same("the stand-in's answers have its shape", keys(ReceiptReader.form["properties"]), keys(Answers.page([:])))
    check("the prompt is whole", ReceiptReader.prompt.hasPrefix("The picture is one page.") && ReceiptReader.prompt.hasSuffix("change_due: what came back.") && ReceiptReader.prompt.contains("\n- items:"))
}

// What doesn't add up is said and not changed.
do {
    func doubts(_ values: KeyValuePairs<String, JSON>, _ currency: String = "EUR") -> [String?] {
        guard case .object(var members) = Answers.page(values) else { return [] }
        members[members.firstIndex { $0.key == "currency" }!].value = .string(currency)
        let r = read(.object(members))
        return [r.doubt(.subtotal), r.doubt(.total)]
    }
    func amount(_ text: String, _ number: Double?) -> JSON { Answers.amount(text, number) }
    let ok: [String?] = [nil, nil], bread = Answers.items(Line("Bread", "2", "5.00", 10))
    same("tax on top", [read(Answers.english).doubt(.subtotal), read(Answers.english).doubt(.total)], ok)
    same("tax inside, discount", [read(Answers.german).doubt(.subtotal), read(Answers.german).doubt(.total)], ok)
    same("no subtotal", doubts(["items": bread, "tax": amount("1.00", 1), "tip": amount("2.00", 2), "total": amount("13.00", 13)]), ok)
    same("subtotal without the tax of the prices", doubts(["items": bread, "subtotal": amount("8.40", 8.4), "tax": amount("1.60", 1.6), "total": amount("10.00", 10)]), ok)
    same("rounded to 5 cents", doubts(["items": Answers.items(Line("Bread", "", "4.98", 4.98)), "total": amount("5.00", 5)]), ok)
    same("only a total", doubts(["total": amount("13.00", 13)]), ok)
    same("an item without a price", doubts(["items": Answers.items(Line("Bread", "", "5.00", 5), Line("Bag", "", "", nil)), "total": amount("9.00", 9)]), ok)
    same("a discount in percent only", doubts(["items": bread, "discount": amount("10", nil), "discount_type": "%", "total": amount("9.00", 9)]), ok)
    same("a tip", doubts(["items": bread, "tip": amount("2.00", 2), "total": amount("15.00", 15)]), [nil, "Doesn't add up: the items and tip make 12.00 EUR."])
    same("the subtotal", doubts(["items": bread, "subtotal": amount("11.00", 11), "total": amount("11.00", 11)]), ["Doesn't add up: the items make 10.00 EUR.", nil])
    same("all of them", doubts(["subtotal": amount("10.00", 10), "discount": amount("3.00", 3), "tax": amount("1.00", 1), "tip": amount("2.00", 2), "total": amount("10.50", 10.5)]),
         [nil, "Doesn't add up: the subtotal, discount, tax and tip make 10.00 EUR."])
    func total(_ text: String) -> String? { doubts(["subtotal": amount(text, 100000), "total": amount(text, 123456)])[1] }
    same("with the receipt's own decimal comma", total("123.456,00"), "Doesn't add up: the subtotal makes 100000,00 EUR.")
    same("groups of two digits are none", total("1,23,456"), "Doesn't add up: the subtotal makes 100000.00 EUR.")
    same("rupees are rounded to whole ones", doubts(["subtotal": amount("470.00", 470), "tax": amount("23.50", 23.5), "total": amount("494.00", 494)], "INR")[1], nil)
}

// Editing keeps the numbers of what stayed and reads the rest.
do {
    let before = read(Answers.german)
    var draft = before
    draft[.total] = " 22,05 EUR "
    draft[.discount] = "-1,35"
    draft[.city] = "  "
    draft.items[1].quantity = "8"
    draft.items[0] = ReceiptItem(name: "", quantity: " ", price: "")
    draft.items += [ReceiptItem(), ReceiptItem(name: "Tüte", quantity: "", price: "0,10")]
    let after = draft.edited(before)
    same("total", after[.total], "22,05 EUR")
    same("its number", after.numbers[.total], n("22.05"))
    same("the discount", after.numbers[.discount], n("1.35"))
    same("the tax", after.numbers[.tax], before.numbers[.tax])
    check("emptied: missing", after.texts[.city] == nil)
    same("the emptied line and the empty new one are gone", after.items.map(\.name), ["Brötchen", "Käsekuchen", "Tüte"])
    same("their sums", after.items.map(\.sum), [n("3.60"), n("15.9"), n("0.10")])
    var spaces = before
    spaces[.total] = "21,05 EUR "
    check("spaces aren't a change", spaces.edited(before).hasText(of: before))
    check("a change", !after.hasText(of: before))
    check("nothing", !Receipt(items: [ReceiptItem(name: " ")]).isFilled)
}

// MARK: - The PDF and the Excel file

let english = read(Answers.english), german = read(Answers.german)
do {
    let html = ReceiptPdf.html([english, german])
    same("a page for each", html.components(separatedBy: "<div class=\"receipt\">").count, 3)
    let order = ["Category", "Name", "Address", "Unit name", "Subtotal", "Tax", "Total", "Payment method", "Change due", "Payment date", "Payment time"]
    same("as on the screen", order.sorted { html.range(of: "<th>\($0)")!.lowerBound < html.range(of: "<th>\($1)")!.lowerBound }, order)
    let subtotal = "<tr><th>Subtotal</th><td class=\"n\"></td><td class=\"p\"><bdi>24.47 USD</bdi></td></tr></table>"
    check("under the unit prices", html.contains("3.25 USD</bdi></td></tr>") && html[html.range(of: "Unit price")!.upperBound...].contains(subtotal))
    check("missing: left out", !html.contains("Email") && !html.contains(">Tip<"))
    same("also without units", ReceiptPdf.html([Receipt(texts: [.subtotal: "24.47 USD"])]), "<div class=\"receipt\"><h2>Units</h2><table class=\"u\">\(subtotal)</div>")
    same("escaped", ReceiptPdf.html([Receipt(texts: [.total: "5 <b> & 6"])]), "<div class=\"receipt\"><h2>Summary</h2><table class=\"f\"><tr class=\"total\"><th>Total</th><td><bdi>5 &lt;b&gt; &amp; 6</bdi></td></tr></table></div>")
}

let made = URL(fileURLWithPath: CommandLine.arguments[1])
do {
    let without = read(Answers.page(["merchant": "=HYPERLINK(\"http://example.com\")", "date": "last Tuesday", "total": Answers.amount("3 <&", nil)]))
    let lines = ReceiptTable.lines([english, german, without])
    same("a line for each item", lines.count, 4 + 3 + 1)
    same("a line", lines[1], [.day(46095), .text("CORNER PANTRY"), .text("Oat milk"), .number(2), .number(n("3.25")), .number(n("6.5")), nil, nil, nil, nil, .text("USD"), .text("Groceries"), .text("Card")])
    same("on its first line only", lines.prefix(4).map { $0[9] }, [.number(n("26.49")), nil, nil, nil])
    same("with its unit it stays text", lines[3][3], .text("1.25 lb"))
    same("what isn't a number or a date stays as it is", [0, 1, 2, 9].map { lines[7][$0] }, [.text("last Tuesday"), .text("=HYPERLINK(\"http://example.com\")"), nil, .text("3 <&")])
    same("days", ["2026-02-30", "2026-3-1", "1899-12-31", "2026-13-01", "1900-03-01"].map(ReceiptTable.day), [nil, nil, nil, nil, 61])
    let sheet = ReceiptTable.parts([english, german, without]).last!.1
    check("a date is a number of days", sheet.contains("<c r=\"A2\" s=\"2\"><v>46095</v></c>"))
    check("escaped", sheet.contains("3 &lt;&amp;"))
    check("no formula anywhere", !sheet.contains("<f>") && sheet.contains("t=\"inlineStr\"><is><t xml:space=\"preserve\">=HYPERLINK("))
    try ReceiptTable.write([english, german, without], to: made.appendingPathComponent("receipts.xlsx"))
}

// The unit price in the table is the printed one: thousands aren't made of a litre's price, nor whole coins of parts of one.
do {
    func prices(_ r: Receipt) -> [Decimal?] { ReceiptTable.lines([r]).map { if case .number(let x)? = $0[4] { x } else { nil } } }
    let r = read(Answers.page(["currency": "EUR", "items": Answers.items(Line("Super E10", "35,20 l", "1,759", 61.92, 1.759), Line("Sweet", "", ".59", 0.59), Line("Bottle back", "", "-.50", -0.5), Line("Rice", "", "3.500", 3.5, 3.5))]))
    let want = [n("1.759"), n("0.59"), n("-0.5"), n("3.5")]
    same("printed", prices(r), want)
    same("kept and opened again", prices(Receipt(try JSON(parsing: r.json.data))!), want)
    same("read before the number was asked for", prices(Receipt(texts: [.total: "61,92 EUR"], items: [ReceiptItem(name: "Super E10", quantity: "35,20 l", price: "1,759 EUR")], currency: "EUR")), [n("1.759")])
    check("shown with its three decimals", ReceiptTable.parts([r])[4].1.contains("formatCode=\"#,##0.00##\""))
}

// MARK: - What was read belongs to its page (Android's ReceiptPagesTest)

do {
    let fm = FileManager.default, root = made.appendingPathComponent("library"), unread = "unread", none = "letter"
    // A file here is its words, one for each page; a locked one says nothing about them.
    func words(_ file: URL) -> [String] { ((try? String(contentsOf: file, encoding: .utf8)) ?? "").split(separator: " ").map(String.init) }
    let library = LibraryStore(dir: root) { words($0).first == "locked" ? 0 : words($0).count }
    var made = 0
    func file(_ words: [String]) throws -> URL {
        made += 1
        let f = root.deletingLastPathComponent().appendingPathComponent("\(made).pdf")
        try words.joined(separator: " ").write(to: f, atomically: true, encoding: .utf8)
        return f
    }
    func data(_ words: [String]) -> [ReceiptPage] { words.enumerated().compactMap { i, w in w == unread ? nil : ReceiptPage(page: i, receipt: w == none ? nil : Receipt(texts: [.merchant: w])) } }
    func now(_ doc: Doc) -> Doc { library.tree[doc.id]! }
    func keep(_ words: String...) throws -> Doc {
        let doc = try library.add([NewDoc(try file(words))])[0]
        try library.beside(doc) { try ReceiptPages.keep(data(words), $0) }
        return doc
    }
    func has(_ doc: Doc) -> Bool { ReceiptPages.has(library.side(of: now(doc))) }
    func known(_ doc: Doc) -> [ReceiptPage] { ReceiptPages.known(library.side(of: now(doc))) }
    /// What stands on its pages; each must have its own data, and the document some only if there is a receipt in it.
    func pages(_ doc: Doc, line: Int = #line) -> [String] {
        let all = words(library.file(of: now(doc))), own = data(all), any = own.contains { $0.receipt != nil }
        same("data of \(all)", known(doc), any ? own : [], line: line)
        same("has data \(all)", has(doc), any, line: line)
        return all
    }

    let doc = try keep("alpha", none, "bravo")
    try library.replace(doc.id, with: try file(["alpha", none, "bravo"])) { $0.signed = true }
    same("signed or smaller: the pages are the same", pages(doc), ["alpha", none, "bravo"])
    try library.replace(doc.id, with: try file(["locked"]))
    same("a password hides how many there are", known(doc), data(["alpha", none, "bravo"]))
    try library.replace(doc.id, with: try file(["alpha", none, "bravo"]))
    same("and open again", pages(doc), ["alpha", none, "bravo"])
    try library.replace(doc.id, with: try file(["bravo", unread, "alpha", "alpha"]), pages: [2, nil, 0, 0])
    same("one is new, one is there twice", pages(doc), ["bravo", unread, "alpha", "alpha"])
    try library.replace(doc.id, with: try file([unread, unread, unread, unread, unread]))
    same("more, and nobody says which", pages(doc).count, 5)

    let mixed = try keep(none, "alpha")
    try library.replace(mixed.id, with: try file([none]), pages: [0])
    check("the receipt is gone", !has(mixed))
    // From the Receipts tool: not read yet, or tried without success.
    for words in [[unread, unread], [none, none]] {
        let side = root.deletingLastPathComponent().appendingPathComponent("fresh-\(words[0])")
        try ReceiptPages.begin(side)
        let fresh = try library.add([NewDoc(try file(words), side: side)])[0]
        check("known as one with receipts", has(fresh) && !fresh.scanned)
        try library.beside(fresh) { try ReceiptPages.keep(data(words), $0) }
        try library.replace(fresh.id, with: try file([words[1]]), pages: [1])
        check("still", has(fresh))
        same("its page", known(fresh), data([words[1]]))
        try library.replace(fresh.id, with: try file([unread]), pages: [nil])
        check("a page from elsewhere", !has(fresh))
    }

    // Pages sent to another document, or split off: whoever does it says which they are.
    let trip = try keep("alpha", "bravo", none, "delta"), other = try keep("echo", unread)
    try library.replace(other.id, with: try file(["echo", unread, "bravo", "delta"]), pages: [0, 1, nil, nil])
    try library.follow(trip, to: now(other), pages: [nil, nil, 1, 3])
    same("sent", pages(other), ["echo", unread, "bravo", "delta"])
    let part = try library.add([NewDoc(try file(["foxtrot", "bravo", none]))])[0]
    try library.beside(part) { try ReceiptPages.keep(data(["foxtrot"]), $0) }
    try library.follow(trip, to: part, pages: [3, 1, 2])
    same("what is there already stays", pages(part), ["foxtrot", "bravo", none])
    let whole = try library.add([NewDoc(try file(["alpha", "bravo", none, "delta"]))])[0], shorter = try library.add([NewDoc(try file([unread]))])[0]
    try library.follow(trip, to: whole)
    try library.follow(trip, to: shorter)
    same("a new file of the same pages has it too", pages(whole), ["alpha", "bravo", none, "delta"])
    check("a shorter one not", !has(shorter))
    same("the first one has it still", pages(trip), ["alpha", "bravo", none, "delta"])
    let copy = try library.copy([trip.id], to: nil)[0]
    same("copied with the document", pages(copy), ["alpha", "bravo", none, "delta"])
    // A scan that is adjusted brings a side folder of its own.
    let side = root.deletingLastPathComponent().appendingPathComponent("adjusted")
    try fm.createDirectory(at: side.appendingPathComponent(LibraryStore.scan), withIntermediateDirectories: true)
    try library.replace(trip.id, with: try file(["delta", "bravo", unread]), side: side, pages: [3, 1, nil])
    same("adjusted", pages(trip), ["delta", "bravo", unread])
    check("and still a scan", now(trip).scanned && !fm.fileExists(atPath: side.appendingPathComponent(LibraryStore.receipts).path))

    try library.beside(shorter) { try ReceiptPages.keep(data([none]), $0) }
    check("a letter doesn't become a document with receipts", !has(shorter))
    try Data("{\"pages\":[{\"page\":\"x\"},{\"page\":-1},7,{\"page\":2,\"receipt\":{}}]}".utf8).write(to: library.side(of: now(trip)).appendingPathComponent(LibraryStore.receipts))
    same("damaged data", known(trip), [ReceiptPage(page: 2, receipt: nil)])
}

// Shops with Arabic names: the system's letters can't be found in a PDF.
check("a font for Arabic", ReceiptPdf.style.contains("sans-serif") && !ReceiptPdf.style.replacingOccurrences(of: "sans-serif,Geeza Pro", with: "").contains("sans-serif"))

if CommandLine.arguments.count > 2 { try HtmlPage.write(ReceiptPdf.html([english, german]), ReceiptPdf.style, CommandLine.arguments[2]) }
print("Receipts: \(passed) passed, \(failed) failed")
exit(failed == 0 ? 0 : 1)

/// For a look in a browser.
enum HtmlPage {
    static func write(_ body: String, _ style: String, _ file: String) throws {
        try "<!DOCTYPE html><meta charset=\"utf-8\"><style>body{margin:0;font:12pt/1.3 serif}table{border-collapse:collapse;max-width:100%}td,th{vertical-align:top}\(style)</style>\(body)".write(toFile: file, atomically: true, encoding: .utf8)
    }
}
