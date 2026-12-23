import Foundation

// Checks for Get text; run by Tests/run-gettext-checks.sh. The numbers are those of the Android app's tests.

var passed = 0, failed = 0

func check(_ what: String, _ ok: Bool, line: Int = #line) {
    if ok { passed += 1 } else { failed += 1; print("FAILED line \(line): \(what)") }
}

func same<T: Equatable>(_ what: String, _ got: T, _ want: T, line: Int = #line) {
    if got == want { passed += 1 } else { failed += 1; print("FAILED line \(line): \(what)\n  got  \(got)\n  want \(want)") }
}

extension StringProtocol {
    /// As the app has it.
    var isBlank: Bool { allSatisfy(\.isWhitespace) }
}

// MARK: - Lines and tables from the places

/// A piece of text on a page of 1000 by 1000.
func at(_ text: String, _ left: Double, _ top: Double, _ width: Double? = nil, high: Double = 20, sure: Float = 1) -> OcrLine {
    OcrLine(text: text, box: CGRect(x: left / 1000, y: top / 1000, width: (width ?? Double(text.count * 10)) / 1000, height: high / 1000), sure: sure)
}

func page(_ lines: [OcrLine]) -> TextPage { TextLayout.page(lines.map { [$0] }, size: CGSize(width: 1000, height: 1000), source: .phone) }

extension TextPage {
    var tables: [TextTable] { parts.compactMap { if case .table(let t) = $0 { t } else { nil } } }
}

extension TextBox {
    /// Rounded, to compare.
    var short: TextBox {
        func r(_ d: Double) -> Double { (d * 10_000).rounded() / 10_000 }
        return TextBox(r(left), r(top), r(right), r(bottom))
    }
}

do {
    let p = page([at("Corner Shop", 100, 50), at("Coffee", 100, 100), at("Bread and rolls", 100, 130), at("Milk", 100, 160),
                  at("3.50", 600, 102), at("12.00", 590, 131), at("1.20", 600, 160), at("Thank you for your visit", 100, 300)])
    same("prices under each other are a table", p.text, "Corner Shop\nCoffee\t3.50\nBread and rolls\t12.00\nMilk\t1.20\nThank you for your visit")
    let t = p.tables[0]
    same("its rows and columns", [t.rowCount, t.columnCount], [3, 2])
    same("its place", t.box.short, TextBox(0.1, 0.1, 0.64, 0.18))
    same("the text's own place", t.cell(1, 1)?.at?.short, TextBox(0.59, 0.131, 0.64, 0.151))
    same("every part has its own id", p.parts.map(\.id), [0, 1, 2])
}
do {
    let p = page([at("Invoice for things bought in May and June", 100, 40, 500), at("No. 12", 700, 40),
                  at("Item", 100, 100), at("Pieces", 300, 100), at("Price", 600, 100), at("Pen", 100, 130), at("2", 320, 130), at("4.00", 600, 130),
                  at("Long name of a", 100, 160), at("1", 320, 160), at("9.00", 600, 160), at("thing", 100, 182)])
    same("a heading across the columns stays out", p.text, "Invoice for things bought in May and June\nNo. 12\nItem\tPieces\tPrice\nPen\t2\t4.00\nLong name of a thing\t1\t9.00")
}
do {
    let prose = (0..<6).flatMap { [at("the quick brown fox jumps over", 50, 100 + Double($0) * 30, 420), at("a lazy dog in the other column", 530, 100 + Double($0) * 30, 420)] }
    check("running text in two columns is no table", page(prose).tables.isEmpty)
    for mark in ["%d.", "(%d)", "%d)", "•"] {
        let list = (1...5).flatMap { [at(mark.replacingOccurrences(of: "%d", with: "\($0)"), 50, 100 + Double($0) * 30), at("item no \($0)", 120, 100 + Double($0) * 30)] }
        check("a list with \(mark) is no table", page(list).tables.isEmpty)
    }
    check("two rows could be anything", page([at("From", 50, 100), at("Ann", 300, 100), at("To", 50, 130), at("Bo", 300, 130)]).tables.isEmpty)
    let none = page([])
    check("an empty page", none.parts.isEmpty && none.text.isEmpty && none.sure == 1 && none.isEmpty)
    same("blanks don't count", page([at("  ", 0, 0), at("a", 0, 0)]).parts.count, 1)
    same("how sure it is, by letters", page([at("abc", 0, 0, sure: 1), at("d", 0, 50, sure: 0)]).sure, 0.75)
    check("a line without a height", page([at("flat", 10, 50, 290, high: 0), at("below", 10, 80, 290)]).text == "flat\nbelow")
    check("a page without a size", TextLayout.page([[at("a", 0, 0)]], size: .zero, source: .phone).parts[0].box == .page)
}
do {
    // A PDF's own lines come in pieces: what isn't in the table stays with its line.
    let lines = [[at("Pen", 100, 100), at("2", 320, 100), at("4.00", 600, 100)], [at("Ink", 100, 130), at("1", 320, 130), at("9.00", 600, 130)], [at("To pay by", 100, 400), at("1 May", 600, 400)]]
    same("a line in two pieces that is in no table", TextLayout.page(lines, size: CGSize(width: 1000, height: 1000), source: .seen).text, "Pen\t2\t4.00\nInk\t1\t9.00\nTo pay by 1 May")
    // Heights count in the page's own measure, not in parts of it.
    let wide = lines.map { $0.map { OcrLine(text: $0.text, box: CGRect(x: $0.box.minX / 2, y: $0.box.minY, width: $0.box.width / 2, height: $0.box.height), sure: 1) } }
    same("the same on a wide page", TextLayout.page(wide, size: CGSize(width: 2000, height: 1000), source: .seen).tables.first?.columnCount, 3)
}

do {
    // Words of a line, on a page twice as high as it is wide.
    func word(_ text: String, _ from: Double, _ to: Double) -> OcrLine { OcrLine(text: text, box: CGRect(x: from, y: 0.1, width: to - from, height: 0.01), sure: 1) }
    let words = [word("Bread", 0.1, 0.2), word("and", 0.206, 0.25), word("rolls", 0.256, 0.3), word("", 0.3, 0.9), word("12.00", 0.6, 0.7)]
    same("cut between columns", TextLayout.pieces(words, ratio: 0.5).map(\.text), ["Bread and rolls", "12.00"])
    same("with their places", TextLayout.pieces(words, ratio: 0.5).map { TextBox($0.box).short }, [TextBox(0.1, 0.1, 0.3, 0.11), TextBox(0.6, 0.1, 0.7, 0.11)])
    same("from right to left", TextLayout.pieces([word("שלום", 0.8, 0.9), word("עולם", 0.69, 0.79), word("25", 0.1, 0.2)], ratio: 0.5).map(\.text), ["שלום עולם", "25"])
    same("a wide page has wide gaps", TextLayout.pieces([word("a", 0.1, 0.2), word("b", 0.21, 0.3)], ratio: 2).count, 2)
}
for turn in [0, 90, 180, 270] {
    // Back from where PdfPlace puts the same place.
    let place = PdfPlace(box: PdfBox(x0: 50, y0: 100, x1: 450, y1: 600), turn: turn), box = TextBox(0.1, 0.2, 0.4, 0.25), (w, h) = (place.shown.width, place.shown.height)
    let r = place.fromScreen(PdfBox(x0: box.left * w, y0: box.top * h, x1: box.right * w, y1: box.bottom * h))
    same("a place on a page turned by \(turn)", TextBox(CGRect(x: r.x0, y: r.y0, width: r.width, height: r.height), on: CGRect(x: 50, y: 100, width: 400, height: 500), turn: turn - 360).short, box)
}

// MARK: - Changing a table

let table = TextTable.of(1, TextBox(0, 0, 0.9, 0.6), [["a", "b", "c"], ["d", "e", "f"], ["g", "h"]])!

func sound(_ t: TextTable, line: Int = #line) {
    for r in 0..<t.rowCount { for c in 0..<t.columnCount { same("\(r),\(c) belongs to one cell", t.cells.filter { $0.isIn(r...r, c...c) }.count, 1, line: line) } }
    same("it keeps its place", TextBox(t.columns.first!, t.rows.first!, t.columns.last!, t.rows.last!), t.box, line: line)
    same("its columns in order", t.columns, t.columns.sorted(), line: line)
    same("its rows in order", t.rows, t.rows.sorted(), line: line)
}

func same(_ what: String, _ t: TextTable?, _ plain: String, line: Int = #line) {
    guard let t else { return check(what + ": no table", false, line: line) }
    sound(t, line: line)
    same(what, t.plain, plain, line: line)
}

do {
    same("a row in the middle", table.insertingRow(1), "a\tb\tc\n\nd\te\tf\ng\th")
    same("a row at the end", table.insertingRow(3), "a\tb\tc\nd\te\tf\ng\th\n")
    same("a column at the start", table.insertingColumn(0), "\ta\tb\tc\n\td\te\tf\n\tg\th")
    same("a column at the end", table.insertingColumn(3), "a\tb\tc\nd\te\tf\ng\th")
    same("two rows less", table.deletingRows(0...1), "g\th")
    same("the last row less", table.deletingRows(2...2), "a\tb\tc\nd\te\tf")
    same("a column less", table.deletingColumns(1...1), "a\tc\nd\tf\ng")
    check("no row left", table.deletingRows(0...2) == nil)
    check("no column left", table.deletingColumns(0...2) == nil)
    same("emptied cells", table.cleared(0...2, 1...1), "a\t\tc\nd\t\tf\ng")
    same("a cell written", table.writing("X", 1, 1).cell(1, 1)?.text, "X")
    same("a cell with two lines stays in its row", table.writing("X\nY", 1, 1), "a\tb\tc\nd\tX Y\tf\ng\th")

    let m = table.merged(0...1, 1...2)
    same("merged cells", m, "a\tb c e f\nd\ng\th")
    same("each place in it is the same cell", m.cell(1, 2)?.text, "b c e f")
    let row = m.insertingRow(1), column = m.insertingColumn(2)
    sound(row)
    sound(column)
    same("a row through a merged cell", row.cell(1, 1)?.down, 3)
    same("a column through a merged cell", column.cell(0, 1)?.across, 3)
    same("a merged cell keeps its text", m.deletingRows(0...0), "d\tb c e f\ng\th")
    same("a merged cell goes with its columns", m.deletingColumns(1...2), "a\nd\ng")
    let whole = m.whole(1...2, 0...1)
    check("a part of a merged cell takes all of it", whole.rows == 0...2 && whole.columns == 0...2)
    let split = m.split(1, 2)
    same("split again", split, "a\tb c e f\nd\ng\th")
    same("into single ones", split.cells.count, 9)
    check("a table of nothing", TextTable.of(0, .page, []) == nil && TextTable.of(0, .page, [[]]) == nil)
}

// MARK: - Pages, to a file and back

do {
    var placed = table
    placed.id = 2
    for i in placed.cells.indices { placed.cells[i].at = TextBox(0, 0, 0.1, 0.1) }
    var merged = table.merged(0...0, 0...1)
    // Thirds are kept shorter than they are.
    merged.columns = merged.columns.map { ($0 * 1000).rounded() / 1000 }
    let p = TextPage(parts: [.piece(TextPiece(id: 0, box: TextBox(0, 0.1, 0.5, 0.2), text: "Zeile „eins“\nzwei", hand: true)), .table(merged), .table(placed)], source: .ai, sure: 0.5)
    let side = FileManager.default.temporaryDirectory.appendingPathComponent("gettext-\(UUID().uuidString)", isDirectory: true)
    try FileManager.default.createDirectory(at: side, withIntermediateDirectories: true)
    defer { try? FileManager.default.removeItem(at: side) }
    check("nothing kept yet", TextKept.layout(in: side) == nil && TextKept.known(in: side) == nil)
    try TextKept.keep([nil, p], in: side)
    same("a page goes into a file and back", TextKept.layout(in: side), [nil, p])
    check("a document with a page missing isn't known", TextKept.known(in: side) == nil)
    try TextKept.keep([p, TextPage(parts: [], source: .phone)], in: side)
    same("one that was read is", TextKept.known(in: side), [p.text, ""])
    same("typed lines share the place", Array(p.placed.prefix(2)), [.init(text: "Zeile „eins“", box: TextBox(0, 0.1, 0.5, 0.15000000000000002), fills: true), .init(text: "zwei", box: TextBox(0, 0.15000000000000002, 0.5, 0.2), fills: true)])
    check("a cell without a place of its own begins in its frame", p.placed.contains { $0.text == "c" && !$0.fills && $0.box.short == TextBox(0.6, 0, 0.9, 0.2) })
    check("handwriting", p.handwritten && !p.without(0).handwritten)
    same("a part exchanged", p.with(.piece(TextPiece(id: 0, box: .page, text: "neu"))).text.hasPrefix("neu\na b\t\tc"), true)
    same("pages with a gap between them", [p, nil, TextPage(parts: [], source: .phone), p.without(1).without(2)].joined, p.text + "\n\nZeile „eins“\nzwei")
    same("whatever ends a line", "a\r\nb\nc\rd\n".textLines, ["a", "b", "c", "d", ""])
}

// MARK: - Correcting

do {
    func page(_ text: String, _ source: TextSource = .phone) -> TextPage { TextPage(parts: [.piece(TextPiece(id: 0, box: .page, text: text))], source: source) }
    func write(_ text: String) -> (TextPage) -> TextPage { { $0.with(.piece(TextPiece(id: 0, box: .page, text: text))) } }
    let t = Date(timeIntervalSince1970: 0)
    var e = TextEdits([page("one"), nil, page("three", .seen), page("four", .unseen)])
    check("nothing to take back yet", !e.canUndo && !e.canRedo && !e.changed && e.undo() == nil && e.redo() == nil)
    same("a page to read", e.missing, [1])
    same("pages that are pictures", e.pictures, [0, 1, 3])
    e.edit(0, "a", at: t, by: write("on"))
    e.edit(0, "a", at: t + 1.5, by: write("o"))
    e.edit(0, "a", at: t + 3, by: write(""))
    e.edit(0, "a", at: t + 6, by: write("x"))
    e.edit(2, "a", at: t + 6.1, by: write("3"))
    e.edit(1, by: write("not read yet"))
    e.edit(2, by: write("3"))
    check("corrected", e.changed && e.isCorrected([0]) && !e.isCorrected([1, 3]) && e.isCorrected([1, 2]))
    same("what the pages will hold", e.onPages, [page("x"), nil, page("three", .seen), page("four", .unseen)])
    same("what is to be written on them", e.unwritten, [0: page("x")])
    same("what stays as it is printed", e.fixed, [2])
    same("back on its page", e.undo(), 2)
    same("what was typed at once goes at once", [e.undo(), e.undo(), e.undo()], [0, 0, nil])
    check("as it was read", !e.changed && e.canRedo && e.pages[0] == page("one"))
    same("and again", [e.redo(), e.redo(), e.redo(), e.redo()], [0, 0, 2, nil])
    same("all of it", e.pages, [page("x"), nil, page("3", .seen), page("four", .unseen)])

    e.saved(e.onPages)
    check("only what the file holds is safe", e.changed)
    e.saved(e.pages)
    check("now it is", !e.changed && e.isCorrected([0]))
    e.arrived(0, page("one by the AI", .ai))
    check("a page read anew loses its corrections", e.pages[0]?.text == "one by the AI" && !e.isCorrected([0]))
    same("those of the others can still be taken back", [e.undo(), e.undo()], [2, nil])
    e.arrived(2, page("the AI's three", .ai))
    check("a PDF's own text is still what is seen there", e.pages[2]?.source == .seen)
    e.arrived(9, page("no such page"))
    e.edit(3, by: write("4"))
    same("unseen text that was corrected", e.unwritten[3], page("4", .unseen))
    e.forget([0, 3])
    check("read in the wrong language", e.missing == [0, 1, 3] && !e.canUndo && !e.changed)
    for i in 0..<300 { e.edit(2, at: t, by: write("\(i)")) }
    var back = 0
    while e.undo() != nil { back += 1 }
    same("so many steps back", back, 200)
}

// MARK: - Searching

do {
    let pages = ["nothing here", TextFound.searched("Rental   agreement\nbetween Ana Lindqvist and\tthe Café Zürich about the rooms on the second floor, from the first of March on, for five years, with the cellar")]
    same("spaces and line breaks are one", TextFound.searched("  a\n\n b\tc "), "a b c")
    same("the words around it, whole", TextFound.excerpt("cafe zurich", in: pages), "…between Ana Lindqvist and the Café Zürich about the rooms on the second floor, from the first of March on, for five years, with the…")
    same("over the end of a line", TextFound.excerpt(" agreement\nBETWEEN ", in: pages)?.hasPrefix("Rental agreement between Ana"), true)
    same("at the very end", TextFound.excerpt("cellar", in: pages)?.hasSuffix("the cellar"), true)
    check("not there, or nothing asked", TextFound.excerpt("garage", in: pages) == nil && TextFound.excerpt(" ", in: pages) == nil && TextFound.excerpt("a", in: []) == nil)
    same("in one long word", TextFound.excerpt("x", in: [String(repeating: "a", count: 200) + "x" + String(repeating: "b", count: 200)]), "…x" + String(repeating: "b", count: 90) + "…")
}

// MARK: - Languages

do {
    // What Vision reads for certain with iOS 17, and with later ones.
    let ios17 = ["en-US", "fr-FR", "it-IT", "de-DE", "es-ES", "pt-BR", "zh-Hans", "zh-Hant", "yue-Hans", "yue-Hant", "ko-KR", "ja-JP", "ru-RU", "uk-UA", "th-TH", "vi-VT"]
    let later = ios17 + ["ar-SA", "ars-SA", "cs-CZ", "da-DK", "nl-NL", "no-NO", "nn-NO", "nb-NO", "ms-MY", "pl-PL", "ro-RO", "sv-SE", "tr-TR", "id-ID"]
    let list = TextLanguage.offered(phone: ios17, ai: true)
    func l(_ code: String, _ list: [TextLanguage] = list) -> TextLanguage { list.first { $0.code == code }! }
    func after(_ codes: String...) -> (Set<String>, String?) {
        var now = TextLanguages(), note: String?
        for c in codes { (now, note) = now.ticking(l(c)) }
        return (Set(now.chosen.map(\.code)), note)
    }

    same("the default", TextLanguages(kept: nil, offered: list).chosen, [.detect])
    same("only the AI reads these on iOS 17", list.filter(\.needsAI).map(\.english).sorted(), ["", "Arabic", "Dutch", "Hebrew", "Hindi", "Indonesian", "Malay", "Norwegian", "Swedish", "Turkish"])
    same("exactly what the iPhone reads, without the AI", TextLanguage.offered(phone: ios17, ai: false).compactMap(\.phone).sorted(), ios17.sorted())
    check("nothing that nobody reads", TextLanguage.offered(phone: ios17, ai: false).allSatisfy { !$0.needsAI })
    let more = TextLanguage.offered(phone: later, ai: true)
    same("only the AI reads these later", more.filter(\.needsAI).map(\.label).sorted(), ["Afrikaans", "हिन्दी", "עברית"].sorted())
    same("each language once", Set(more.map(\.code)).count, more.count)
    same("Norwegian once", more.filter { $0.phone?.hasSuffix("-NO") == true }.map(\.phone), ["no-NO"])
    same("one that PrintJet has no name for", [l("cs", more).label, l("cs", more).english], ["Čeština", "Czech"])
    check("and its letters", l("cs", more).script == .latin && TextLanguage.offered(phone: ["el-GR"], ai: false).last?.script == .other("Grek"))
    same("without a reader and the AI only “Detect language”", TextLanguage.offered(phone: [], ai: false), [.detect])

    check("one group goes together, and English", after("de", "fr", "en") == (["de", "fr", "en"], nil))
    check("Russian and Ukrainian", after("ru", "uk") == (["ru", "uk"], nil))
    check("German goes when Japanese comes, English stays", after("en", "de", "ja") == (["en", "ja"], "Only English goes with Japanese. The others were taken off."))
    check("and the other way round", after("ja", "de") == (["de"], "These languages can’t be read together. The others were taken off."))
    check("English to Japanese", after("ja", "en") == (["ja", "en"], nil))
    check("detecting takes the others off", after("de", "") == ([""], "The other languages were taken off."))
    check("a language takes detecting off", after("de") == (["de"], "“Detect language” was taken off."))
    check("the last one stays", after("de", "de") == (["de"], "Choose at least one language."))
    check("one of two goes", after("de", "fr", "de") == (["fr"], nil))

    let some = TextLanguages(chosen: [l("en"), l("de"), l("fr")])
    same("the phone's own first", some.label(first: "fr"), "Français +2")
    same("else as in the list", some.label(first: "sv"), "English +2")
    same("one alone", TextLanguages().label(first: "de"), "Detect language")
    same("the reader looks for the special letters first", TextLanguages(chosen: [l("en"), l("ja")]).phone(first: "en"), ["ja-JP", "en-US"])
    same("else for the phone's own language", some.phone(first: "de"), ["de-DE", "en-US", "fr-FR"])
    same("nothing to look for", TextLanguages().phone(first: "de"), [])
    check("one that the AI reads", TextLanguages(chosen: [l("en"), l("ar")]).needsAI && !some.needsAI && !TextLanguages().needsAI)
    same("which ones", TextLanguages(chosen: [l("en"), l("ar")]).onlyAI, "Arabic")
    same("kept and back", TextLanguages(kept: some.kept, offered: list), some)
    same("detecting too", TextLanguages(kept: TextLanguages().kept, offered: list), TextLanguages())
    same("what isn't offered any more is left out", TextLanguages(kept: "ar,en", offered: TextLanguage.offered(phone: ios17, ai: false)).chosen.map(\.code), ["en"])
    same("and if nothing is left, it is found out", TextLanguages(kept: "ar", offered: TextLanguage.offered(phone: ios17, ai: false)), TextLanguages())
}

// MARK: - Details

do {
    func find(_ text: String, _ kind: TextDetailKind, _ region: String = "GB") -> [String] { TextDetails.find(text, region: region).filter { $0.kind == kind }.map(\.value) }
    same("phone numbers", find("+49 30 1234567 or 030/123 45 67\nUS (555) 123-4567\nMobile: 9876543210", .phone), ["+49 30 1234567", "030/123 45 67", "(555) 123-4567", "9876543210"])
    same("what only looks like one", find("Order 123456789, total 1.234.567,00, 12.03.2026, 4711 0815, 2026-12-22 and 192.168.100.200", .phone), [])
    same("the same one twice", find("+49 30 1234567, Tel. +49 (30) 123-4567", .phone).count, 1)

    let text = "Write to Ann.Lee@example.co.uk, see https://example.com/a?b=1. Or www.example.org, example.de/shop and not end.Next or a.b"
    same("e-mail", find(text, .email), ["Ann.Lee@example.co.uk"])
    same("links", find(text, .link), ["https://example.com/a?b=1", "www.example.org", "example.de/shop"])
    same("the address of a link", ["www.example.org", "HTTP://example.org"].map(TextDetails.address), ["https://www.example.org", "HTTP://example.org"])
    same("links in capitals", find("Www.example.org or HTTPS://EXAMPLE.COM/A or EXAMPLE.DE", .link), ["Www.example.org", "HTTPS://EXAMPLE.COM/A", "EXAMPLE.DE"])
    same("a space is missing", find("We were here.It rained.", .link), [])

    same("bank accounts with right check digits", find("IBAN: DE89 3704 0044 0532 0130 00 BIC COBADEFF\nGB82WEST12345698765432", .iban), ["DE89 3704 0044 0532 0130 00", "GB82WEST12345698765432"])
    same("a wrong digit", find("DE89 3704 0044 0532 0130 01", .iban), [])
    same("a wrong length", find("DE89 3704 0044 0532 0130 0", .iban) + find("DE89 3704 0044 0532 0130 001", .iban), [])
    same("no phone number in it", find("DE89 3704 0044 0532 0130 00", .phone), [])

    func one(_ text: String, _ region: String = "GB") -> [Int?] {
        let days = TextDetails.find(text, region: region).filter { $0.kind == .date }
        guard days.count == 1, let d = days[0].day else { return [] }
        return d.hour == nil ? [d.year, d.month, d.day] : [d.year, d.month, d.day, d.hour, d.minute]
    }
    same("a date", one("on 04/03/2026"), [2026, 3, 4])
    same("in America", one("on 04/03/2026", "US"), [2026, 4, 3])
    same("only one way is a date", one("03/25/2026"), [2026, 3, 25])
    same("year first", one("2026-12-22"), [2026, 12, 22])
    same("März", one("1. März 2026"), [2026, 3, 1])
    same("12th", one("12th March 2026"), [2026, 3, 12])
    same("Mar", one("Mar 12, 2026"), [2026, 3, 12])
    same("mayo", one("3 de mayo de 2026"), [2026, 5, 3])
    same("Desember", one("24. desember 2026"), [2026, 12, 24])
    same("december, not de cember", one("24 december 2026"), [2026, 12, 24])
    same("with a time", one("22.12.26 um 14:30 Uhr"), [2026, 12, 22, 14, 30])
    same("pm", one("Dec 22, 2026 at 2:05 pm"), [2026, 12, 22, 14, 5])
    same("no time of day", one("Dec 22, 2026 at 25:05"), [2026, 12, 22])
    same("what is no date", find("version 1.2.3.4, 31/02/2026, 99.99.2026, part 3 of 2026", .date), [])

    same("a street and a town", find("Ann Lee\nHauptstraße 12a\n10115 Berlin\nTel", .address), ["Hauptstraße 12a, 10115 Berlin"])
    same("in one line", find("742 Evergreen Terrace, Springfield, IL 62704", .address), ["742 Evergreen Terrace, Springfield, IL 62704"])
    same("London", find("10 Downing Street\nLondon SW1A 2AA", .address), ["10 Downing Street, London SW1A 2AA"])
    same("India", find("12 MG Road\r\nBengaluru - 560001", .address), ["12 MG Road, Bengaluru - 560001"])
    same("no address", find("Total\n10115 Euro\nWe sold 12345 Pens", .address), [])

    same("in the order of the text", TextDetails.find("1 May 2026, a@b.org, +44 20 7946 0000").map(\.kind), [.date, .email, .phone])
    same("nothing", TextDetails.find("Nothing of the kind here."), [])
}

// A web page can be one page of a PDF. In processor time: other programs may keep this one waiting. The old way took minutes.
do {
    var lines: [OcrLine] = [], rows: [OcrLine] = []
    for r in 0..<800 {
        let y = 100 + Double(r) * 30, more = Double(r * 7 % 11)
        lines += [at("the quick brown fox jumps over", 50, y, 420 + more), at("a lazy dog in the other column", 530, y, 420, high: 20 + more / 10)]
        for x in [50.0, 300, 600] { rows.append(at("cell\(r)", x, y, 60 + more)) }
    }
    let begun = clock(), long = page(lines), took = Double(clock() - begun) / Double(CLOCKS_PER_SEC)
    check("two columns of text on a very long page are no table", long.tables.isEmpty && long.text.textLines.count == 800 * 2)
    check("read within seconds (\(took))", took < 15)
    same("a table of 800 lines", page(rows).tables.map(\.rowCount), [800])
}

// MARK: - From right to left

do {
    // As seen from left to right; brackets are those that are seen.
    let lines = [
        "Hello (world)": "Hello (world)", "שלום עולם": "םלוע םולש", "مرحبا بالعالم": "ملاعلاب ابحرم", "מחיר 25 ש״ח": "ח״ש 25 ריחמ", "Name: דוד כהן": "Name: ןהכ דוד",
        "חשבונית (מקור) 2026": "2026 (רוקמ) תינובשח", "סך 1,234.50₪": "1,234.50₪ ךס", "PDF של חשבון 12-3": "PDF 12-3 ןובשח לש", "": "",
        "טלפון 03-555 בתל אביב": "ביבא לתב 03-555 ןופלט", "تاريخ ١٢/٣ اليوم": "مويلا ١٢/٣ خيرات", "שלום John Smith!": "!John Smith םולש",
    ]
    for (line, seen) in lines { same("“\(line)” as it is seen", TextBidi.seen(line), seen) }
    // Programs turn it round again letter by letter: lam and alef, and the marks over letters, keep their order.
    for line in ["سَلَّام عليكم", "لا إله لأحد الآن", "שָׁלוֹם"] { same("“\(line)” comes back", String(String.UnicodeScalarView(TextBidi.seen(line).unicodeScalars.reversed())), line) }
}

// MARK: - Unseen text in PDFs

let root = FileManager.default.temporaryDirectory.appendingPathComponent("gettext-checks-\(UUID().uuidString)", isDirectory: true)
let keep = CommandLine.arguments.firstIndex(of: "--keep").map { URL(fileURLWithPath: CommandLine.arguments[$0 + 1], isDirectory: true) }
let folder = keep ?? root
try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)

/// A PDF of these objects, the first one its root.
func made(_ objects: [String]) throws -> PdfRaw {
    var out = "%PDF-1.4\n", places: [Int] = []
    for (i, o) in objects.enumerated() {
        places.append(out.utf8.count)
        out += "\(i + 1) 0 obj\n\(o)\nendobj\n"
    }
    let table = out.utf8.count
    out += "xref\n0 \(objects.count + 1)\n0000000000 65535 f \n" + places.map { String(format: "%010d 00000 n \n", $0) }.joined()
    out += "trailer\n<< /Size \(objects.count + 1) /Root 1 0 R >>\nstartxref\n\(table)\n%%EOF\n"
    return try PdfRaw(Data(out.utf8))
}

func stream(_ body: String, _ dict: String = "") -> String { "<< \(dict) /Length \(body.utf8.count) >>\nstream\n\(body)\nendstream" }

/// Written to a file and read again, as another program gets it.
func again(_ pdf: PdfRaw, _ name: String) throws -> PdfRaw {
    let file = folder.appendingPathComponent(name)
    try pdf.write(to: file)
    return try PdfRaw(file)
}

/// PrintJet's unseen lines on a page, with their boxes on the page as it is shown.
func unseen(_ pdf: PdfRaw, _ n: Int = 0) -> [(text: String, box: TextBox)] {
    let page = pdf.pages()[n].dict, place = pdf.place(page), shown = place.shown
    let fonts = pdf[pdf[page["Resources"] ?? .null].dict["Font"] ?? .null].dict
    // It stands in the page's last stream.
    guard fonts["PrintJetText"] != nil, let last = pdf.streams(page).last, let content = pdf.decoded(pdf[last]) else { return [] }
    var r = PdfReader(content), given: [PdfObject] = [], size = 0.0, stretch = 0.0, at: [Double] = [], out: [(String, TextBox)] = []
    while let item = r.next() {
        guard case .word(let what) = item else { given.append(item); continue }
        switch what {
        case "Tf": size = given[1].number ?? 0
        case "Tz": stretch = given[0].number ?? 0
        case "Tm": at = given.compactMap(\.number)
        case "Tj":
            guard let bytes = given[0].bytes, let text = String(data: bytes, encoding: .utf16BigEndian), at.count == 6 else { break }
            let wide = Double(bytes.count / 2) * size * 0.5 * stretch / 100
            let m = PdfMatrix(a: at[0], b: at[1], c: at[2], d: at[3], x: at[4], y: at[5])
            // From the page's own points back to those shown.
            let f = place.fromShown, corners = [m(0, -size * 0.2), m(wide, size * 0.8)].map { p in (x: (p.x - f.x) * f.a + (p.y - f.y) * f.b, y: (p.x - f.x) * f.c + (p.y - f.y) * f.d) }
            let b = PdfBox.around(corners)
            out.append((text, TextBox(b.x0 / shown.width, 1 - b.y1 / shown.height, b.x1 / shown.width, 1 - b.y0 / shown.height)))
        default: break
        }
        given = []
    }
    return out
}

func near(_ a: TextBox, _ b: TextBox) -> Bool { zip([a.left, a.top, a.right, a.bottom], [b.left, b.top, b.right, b.bottom]).allSatisfy { abs($0 - $1) < 0.002 } }

func words(_ pdf: PdfRaw, _ n: Int = 0) -> String { pdf.content(pdf.pages()[n].dict).map { String(decoding: $0, as: UTF8.self) } ?? "" }

let read = TextPage(parts: [.piece(TextPiece(id: 0, box: TextBox(0.1, 0.1, 0.6, 0.14), text: "Grüße, Привет, 你好")), .table(TextTable.of(1, TextBox(0.1, 0.5, 0.9, 0.62), [["One", "1.00"], ["Two", "2.00"], ["Three", "3.00"]])!)], source: .phone)

func corrected(_ text: String) -> TextPage { TextPage(parts: [.piece(TextPiece(id: 0, box: TextBox(0.1, 0.1, 0.6, 0.14), text: text))], source: .unseen) }

for turn in [0, 90, 180, 270] {
    for crop in [false, true] {
        let what = "turned by \(turn)\(crop ? ", cropped" : "")"
        // The box and the turn come from the tree of pages; what is drawn leaves a changed state behind.
        let pdf = try made([
            "<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [3 0 R] /Count 1 /MediaBox [0 0 600 800] /Rotate \(turn) /Resources << /ProcSet [/PDF] >> >>",
            "<< /Type /Page /Parent 2 0 R /Contents 4 0 R \(crop ? "/CropBox [50 100 450 600]" : "") >>", stream("0.2 g 60 120 80 40 re f 2 0 0 2 10 10 cm"),
        ])
        try TextUnseen.write([0: read], in: pdf)
        let new = try again(pdf, "search-\(turn)-\(crop).pdf"), lines = unseen(new)
        same("the text, \(what)", lines.map(\.text), ["Grüße, Привет, 你好", "One", "1.00", "Two", "2.00", "Three", "3.00"])
        check("it stands where it was read, \(what): \(lines[0].box)", near(lines[0].box, TextBox(0.1, 0.1, 0.6, 0.14)))
        check("a cell's text begins in its frame, \(what)", abs(lines[4].box.left - 0.5) < 0.002 && lines[4].box.top > 0.54 && lines[4].box.bottom <= 0.5801)
        check("the page draws what it did, \(what)", words(new).contains("0.2 g 60 120 80 40 re f 2 0 0 2 10 10 cm"))
        check("it is unseen, \(what)", TextUnseen.isUnseen(new.pages()[0].dict, in: new))
    }
}
do {
    let pdf = try made(["<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [3 0 R] /Count 1 >>", "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 600 800] /Contents 4 0 R >>", stream("0 0 9 9 re f")])
    try TextUnseen.write([0: read], in: pdf)
    let once = try again(pdf, "once.pdf"), before = words(once).count
    try TextUnseen.write([0: corrected("Corrected")], in: once)
    let twice = try again(once, "twice.pdf")
    same("corrected text takes the place of the old", unseen(twice).map(\.text), ["Corrected"])
    check("and leaves nothing of it", words(twice).count < before && twice.streams(twice.pages()[0].dict).count == 3)
    try TextUnseen.write([0: TextPage(parts: [], source: .phone)], in: twice)
    let none = try again(twice, "none.pdf")
    same("no text at all", words(none).trimmingCharacters(in: .whitespacesAndNewlines), "0 0 9 9 re f")
    same("only the pages there are", { try? TextUnseen.write([7: read], in: none); return none.pages().count }(), 1)
}
do {
    // As OCRmyPDF writes it: the page draws a drawing, and this one another, with the text in it. Two pages share it.
    let font = "/Font << /F << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >>"
    let pdf = try made([
        "<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 /MediaBox [0 0 595 842] /Resources << /XObject << /Out 6 0 R >> >> >>",
        "<< /Type /Page /Parent 2 0 R /Contents 5 0 R >>", "<< /Type /Page /Parent 2 0 R /Contents 5 0 R >>", stream("q /Out Do Q"),
        stream("q /In Do Q", "/Type /XObject /Subtype /Form /BBox [0 0 595 842] /Resources << /XObject << /In 7 0 R >> >>"),
        stream("BT /F 12 Tf 3 Tr 72 700 Td (Wrong words) Tj (more) ' 1 2 (and) \" [(m) 3 (n)] TJ ET BT /F 12 Tf 0 Tr 72 400 Td (Stamp) Tj ET", "/Type /XObject /Subtype /Form /BBox [0 0 595 842] /Resources << \(font) >>"),
    ])
    func inner(_ pdf: PdfRaw, _ n: Int) -> String {
        func drawn(_ dict: [String: PdfObject], _ name: String) -> PdfEntry { pdf[pdf[pdf[dict["Resources"] ?? .null].dict["XObject"] ?? .null].dict[name] ?? .null] }
        return pdf.decoded(drawn(drawn(pdf.pages()[n].dict, "Out").dict, "In")).map { String(decoding: $0, as: UTF8.self) } ?? ""
    }
    check("it is there", inner(pdf, 0).contains("Wrong words") && TextUnseen.isUnseen(pdf.pages()[0].dict, in: pdf))
    try TextUnseen.write([0: corrected("Right words")], in: pdf)
    let new = try again(pdf, "form.pdf")
    same("unseen text in a drawing goes, what can be seen stays", inner(new, 0), "BT /F 12 Tf 3 Tr 72 700 Td  T* 1 Tw 2 Tc T*  ET BT /F 12 Tf 0 Tr 72 400 Td (Stamp) Tj ET")
    same("the right words are there", unseen(new, 0).map(\.text), ["Right words"])
    check("the other page keeps its own", inner(new, 1).contains("Wrong words") && unseen(new, 1).isEmpty)
}
do {
    // A page number on a scan is printed there; a picture in the content isn't text.
    let picture = "BI /W 4 /H 2 /BPC 8 /CS /G ID (\u{1}( EI(\u{2} EI\n"
    let pdf = try made([
        "<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Contents [4 0 R 5 0 R] /Resources << /Font << /F << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >> >> >>",
        stream("q 3 Tr Q \(picture)BT /F 12 Tf 72 500 Td (Page 12) Tj"), stream("ET q 3 Tr BT /F 9 Tf (old words) Tj ET Q"),
    ])
    check("more unseen than seen", TextUnseen.isUnseen(pdf.pages()[0].dict, in: pdf))
    try TextUnseen.write([0: corrected("first words")], in: pdf)
    let once = try again(pdf, "number.pdf")
    check("what can be seen stays", words(once).contains("(Page 12) Tj") && words(once).contains("BPC 8") && !words(once).contains("old words"))
    same("with its fonts", Set(once[once[once.pages()[0].dict["Resources"]!].dict["Font"]!].dict.keys), ["F", "PrintJetText"])
    try TextUnseen.write([0: corrected("other words")], in: once)
    same("again and again", unseen(try again(once, "number-2.pdf")).map(\.text), ["other words"])
}
do {
    let lines = ["שלום עולם", "مرحبا بالعالم", "מחיר 25 ש״ח", "Name: דוד כהן", "חשבונית (מקור) 2026", "a 😀 b"]
    let pdf = try made(["<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [3 0 R] /Count 1 >>", "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] >>"])
    try TextUnseen.write([0: TextPage(parts: lines.enumerated().map { i, t in .piece(TextPiece(id: i, box: TextBox(0.1, 0.1 + Double(i) / 10, 0.6, 0.14 + Double(i) / 10), text: t)) }, source: .ai)], in: pdf)
    same("a line for each, on a page without anything", unseen(try again(pdf, "right-to-left.pdf")).map(\.text), lines.dropLast().map(TextBidi.seen) + ["a  b"])
}

// MARK: - Typed letters in the place of handwriting

do {
    let hand = TextPage(parts: [
        .piece(TextPiece(id: 0, box: TextBox(0.1, 0.1, 0.5, 0.14), text: "Dear Ana,", hand: true)), .piece(TextPiece(id: 1, box: TextBox(0.1, 0.2, 0.5, 0.24), text: "printed")),
        .piece(TextPiece(id: 2, box: TextBox(0.1, 0.3, 0.9, 0.38), text: "two\n rows", hand: true)), .piece(TextPiece(id: 3, box: .page, text: " ", hand: true)),
    ], source: .ai)
    let typed = TextTyped(hand, width: 1000, height: 1000)
    same("only what was written by hand", typed.lines.map { $0.rows.map(\.text) }, [["Dear Ana,"], ["two", "rows"]])
    check("covered with some room around", abs(typed.lines[0].cover.minX - 95.2) < 0.01 && abs(typed.lines[0].cover.maxY - 144.8) < 0.01)
    check("rows below each other", abs(typed.lines[1].rows[1].place.minY - 340) < 0.01 && abs(typed.lines[1].rows[1].place.height - 40) < 0.01)
    check("one size", abs(typed.size(of: typed.lines[0].rows[0], wide: 5) - 27.2) < 0.01)
    check("smaller where the text is long", abs(typed.size(of: typed.lines[0].rows[0], wide: 20) - 20) < 0.01)
    check("nothing by hand", TextTyped(read, width: 10, height: 10).lines.isEmpty)
    check("the paper's colour", TextTyped.paper([(250, 240, 230), (10, 10, 10), (251, 241, 231), (249, 239, 229), (0, 0, 0)]) == (249, 239, 229) && TextTyped.paper([]) == (255, 255, 255))
    check("light letters on dark paper only", TextTyped.isDark((20, 60, 40)) && TextTyped.isDark((0, 0, 255)) && !TextTyped.isDark((249, 239, 229)) && !TextTyped.isDark((210, 210, 210)))
}
for (w, h) in [(300, 200), (200, 300)] {
    // Its upper left quarter is dark.
    let bytes = Data((0..<h).flatMap { y in (0..<w).map { x in UInt8(x < w / 2 && y < h / 2 ? 40 : 230) } }), picture = PdfPicture(data: bytes, isJpeg: false, width: w, height: h, parts: 1)
    let photo = TextTyped.pdf(picture), page = photo.pages()[0]
    check("a photo's page is as long as A4 and has its shape", { $0.width.rounded() == (w > h ? 842 : 561) && $0.height.rounded() == (w > h ? 561 : 842) }(photo.place(page.dict).shown))
    try TextUnseen.write([0: read], in: photo)
    same("with text over it", unseen(try again(photo, "photo-\(w).pdf")).count, 7)
}
for turn in [0, 90, 180, 270] {
    let pdf = try made([
        "<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 /MediaBox [0 0 600 800] /Rotate \(turn) >>",
        "<< /Type /Page /Parent 2 0 R /CropBox [50 100 450 600] /Contents 5 0 R >>", "<< /Type /Page /Parent 2 0 R /Contents 5 0 R >>", stream("0 0 600 800 re f"),
    ])
    let (w, h) = turn % 180 == 0 ? (40, 50) : (50, 40), bytes = Data((0..<h).flatMap { y in (0..<w).map { x in UInt8(x < w / 2 && y < h / 2 ? 40 : 230) } })
    TextTyped.show(PdfPicture(data: bytes, isJpeg: false, width: w, height: h, parts: 1), on: 0, in: pdf)
    try TextUnseen.write([0: read], in: pdf)
    let new = try again(pdf, "typed-\(turn).pdf")
    check("the page shows the picture alone, turned by \(turn)", !words(new).contains("re f") && words(new).contains("/Page Do") && words(new, 1).contains("re f"))
    // The left lower corner of the page as shown, in the page's own points.
    let corner = [0: "400 0 0 500 50 100 cm", 90: "0 500 -400 0 450 100 cm", 180: "-400 0 0 -500 450 600 cm", 270: "0 -500 400 0 50 600 cm"][turn]!
    check("upright as the page is shown", words(new).contains("q \(corner) /Page Do Q"))
    check("and its text lies where it did", near(unseen(new)[0].box, TextBox(0.1, 0.1, 0.6, 0.14)))
}

// MARK: - Files of the text

do {
    var joined = read
    joined.parts[1] = .table(read.tables[0].merged(0...0, 0...1).merged(1...2, 1...1))
    let pages = [joined, nil, TextPage(parts: [], source: .phone), TextPage(parts: [.piece(TextPiece(id: 0, box: .page, text: "<second> & last\nשלום"))], source: .ai)]
    let plain = "Grüße, Привет, 你好\nOne 1.00\nTwo\t2.00 3.00\nThree\n\n<second> & last\nשלום\n"
    same("the text alone", String(decoding: TextFiles.plain(pages), as: UTF8.self), plain)
    let file = folder.appendingPathComponent("text.docx")
    try TextFiles.word(pages).write(to: file)
    let back = OfficeText.read(file)?.joined(separator: "\n") ?? ""
    check("as Word: \(back)", back.contains("<second> & last") && back.contains("One 1.00") && back.contains("שלום"))
    let html = TextFiles.html(pages)
    // The system's Arabic letters can't be found in a PDF.
    check("a font for Arabic", TextFiles.style.contains("sans-serif") && !TextFiles.style.replacingOccurrences(of: "sans-serif,Geeza Pro", with: "").contains("sans-serif"))
    try Data("<!DOCTYPE html><meta charset=utf-8><style>\(TextFiles.style)</style>\(html)".utf8).write(to: folder.appendingPathComponent("text.html"))
    same("a sheet for each page with text", html.components(separatedBy: "class=\"page\"").count - 1, 2)
    check("merged cells", html.contains("rowspan=\"1\" colspan=\"2\">One 1.00</td>") && html.contains("rowspan=\"2\" colspan=\"1\">2.00 3.00</td>"))
    check("signs and lines", html.contains("&lt;second&gt; &amp; last<br>שלום"))
}

// MARK: - What the AI is asked and says

do {
    let list = TextLanguage.offered(phone: ["en-US", "de-DE"], ai: true)
    let chosen = TextLanguages(chosen: Set(list.filter { ["he", "en"].contains($0.code) }))
    let question = TextAI.question(chosen, width: 1200, height: 1600)
    check("the languages chosen", question.contains("It is probably in: English, Hebrew.") && question.contains("1200 wide and 1600 high"))
    check("or none", !TextAI.question(TextLanguages(), width: 1, height: 1).contains("probably"))
    func answer(_ s: String) -> JSON { try! JSON(parsing: Data(s.utf8)) }
    let page = TextAI.page(answer("""
    {"parts":[{"text":" Dear Ann ","rows":null,"handwritten":true,"left":120,"top":160,"right":600,"bottom":240},{"text":null,"rows":[["Tea","2"],[],["Milk"]],"handwritten":false,"left":900,"top":800,"right":100,"bottom":400},\
    {"text":"  ","rows":[],"handwritten":false,"left":0,"top":0,"right":0,"bottom":0},{"text":"edge","rows":null,"handwritten":false,"left":5000,"top":-7,"right":5000,"bottom":-7}]}
    """), width: 1200, height: 1600)
    same("what it read", page?.text, "Dear Ann\nTea\t2\nMilk\nedge")
    same("where", page?.parts.map(\.box.short), [TextBox(0.1, 0.1, 0.5, 0.15), TextBox(0.0833, 0.25, 0.75, 0.5), TextBox(0.99, 0, 1, 0.005)])
    check("who wrote it", page?.handwritten == true && page?.source == .ai)
    check("an answer that isn't the form", TextAI.page(answer("{\"suggestions\":[]}"), width: 9, height: 9) == nil && TextAI.names(answer("{}")) == nil)
    same("names", TextAI.names(answer("{\"people\":[\"Ann Lee\",\" Ann Lee\",\"\"],\"businesses\":[\"Example Ltd\"]}")), [TextDetail(kind: .name, value: "Ann Lee"), TextDetail(kind: .business, value: "Example Ltd")])
    check("not more than so much is sent", TextAI.namesQuestion(String(repeating: "a", count: 300_000)).count < 200_300)
    same("the form", TextAI.form["properties"]?["parts"]?["items"]?["required"]?.items.count, 7)
}

// MARK: - What a second reader found

do {
    func page(_ s: String, _ source: TextSource = .phone, _ box: TextBox = .page) -> TextPage { TextPage(parts: [.piece(TextPiece(id: 0, box: box, text: s))], source: source) }
    func says(_ s: String) -> (TextPage) -> TextPage { { p in page(s, p.source) } }

    // What the AI read is lost by leaving until it is kept, page by page.
    var e = TextEdits([nil, page("printed", .seen), nil])
    e.arrived(0, page("a", .ai), loose: true)
    e.arrived(1, page("b", .ai), loose: true)
    e.arrived(2, page("c"))
    same("the AI's pages are kept nowhere", e.loose, [0, 1])
    e.saved(e.onPages, without: [1])
    same("the file lacks what is seen on its page", e.loose, [1])
    e.saved(e.pages)
    same("a text file has all", e.loose, [])
    e.arrived(0, page("a2", .ai), loose: true)
    e.kept()
    same("kept beside the document", e.loose, [])
    e.arrived(0, page("a3", .ai), loose: true)
    e.arrived(0, page("a4"))
    same("the iPhone can read it again", e.loose, [])

    // The file took the document's place, and the tool stays open.
    e = TextEdits([page("Rent 740"), page("printed", .seen)])
    e.edit(0, by: says("Rent 750"))
    e.edit(1, by: says("corrected"))
    let written = e.onPages
    e.saved(written)
    e.tookPlace(written)
    same("what is kept from now on is the corrected text", e.read[0], page("Rent 750", .unseen))
    same("which the document has already", e.unwritten, [:])
    check("the printed page isn't saved", e.changed)
    same("taking that back is on its page", e.undo(), 1)
    same("and leaves the other", e.pages[0], page("Rent 750", .unseen))
    check("nothing is unsaved then", !e.changed)
    same("then the first correction", e.undo(), 0)
    check("which is unsaved again", e.changed && e.unwritten[0] == page("Rent 740"))

    // Read in the background, while something better came there.
    same("only gaps are filled", TextKept.filled([page("ai", .ai), nil], with: [page("phone"), page("two")]), [page("ai", .ai), page("two")])
    same("other pages now", TextKept.filled([nil], with: [page("one"), nil]), [page("one"), nil])
    same("nothing there", TextKept.filled(nil, with: [nil, page("two")]), [nil, page("two")])

    // The draft.
    let home = root.appendingPathComponent("draft"), pdf = root.appendingPathComponent("open.pdf")
    try! FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
    try! Data("pages".utf8).write(to: pdf)
    e = TextEdits([page("one"), nil])
    e.edit(0, by: says("two"))
    var draft = TextDraft(name: "Letter", file: "open.pdf", pages: e.pages, read: e.read, loose: [0], photos: 1, mayChange: true, from: ["x"], version: Date(timeIntervalSince1970: 1000.125))
    check("there is none", TextDraft.at(home) == nil)
    try! draft.write(to: home, pages: pdf)
    same("a draft comes back", TextDraft.at(home), draft)
    draft.pages[0] = page("three")
    try! draft.write(to: home, pages: root.appendingPathComponent("gone.pdf"))
    same("its pages are copied once", TextDraft.at(home), draft)
    same("nothing else lies there", Set(try! FileManager.default.contentsOfDirectory(atPath: home.path)), ["open.pdf", TextDraft.list])
    let back = TextEdits(draft.pages, read: draft.read, loose: [0, 9])
    check("with its corrections", back.changed && back.pages[0] == page("three") && back.read[0] == page("one") && back.loose == [0] && back.missing == [1])
    check("of this version", draft.isOf("x", Date(timeIntervalSince1970: 1000.125)) && !draft.isOf("x", Date(timeIntervalSince1970: 1001)) && !draft.isOf("y", Date(timeIntervalSince1970: 1000.125)))
    try! FileManager.default.removeItem(at: home.appendingPathComponent("open.pdf"))
    check("without its pages it is none", TextDraft.at(home) == nil)

    // Typed letters over a page with notes, a link and a field.
    let raw = TextTyped.pdf(PdfPicture(data: Data([255, 216]), isJpeg: true, width: 600, height: 800, parts: 3)), n = raw.pages()[0].number
    func note(_ kind: String) -> Int { raw.add(PdfEntry(object: .dict(["Type": .name("Annot"), "Subtype": .name(kind), "Rect": PdfBox(x0: 0, y0: 0, x1: 9, y1: 9).object]))) }
    let ink = note("Ink"), link = note("Link"), field = note("Widget"), other = note("Widget")
    raw[n].dict["Annots"] = .array([.ref(ink), .ref(link), .ref(field)])
    let top = raw.trailer["Root"]!.ref!
    raw[top].dict["AcroForm"] = .dict(["Fields": .array([.ref(field), .ref(other)]), "XFA": .null])
    let picture = PdfPicture(data: Data([255, 216]), isJpeg: true, width: 1200, height: 1600, parts: 3)
    TextTyped.show(picture, on: 0, in: raw)
    same("only the link stays on it", raw[n].dict["Annots"]?.array?.compactMap(\.ref), [link])
    same("and the other page's field", raw[raw[top].dict["AcroForm"]!].dict["Fields"]?.array?.compactMap(\.ref), [other])

    // Whether a page's own text is all of it.
    check("next to nothing is read", TextOwn.isPart(11, picture: false))
    check("a footer over a picture is read", TextOwn.isPart(20, picture: true) && TextOwn.isPart(199, picture: true))
    check("without a picture it isn't", !TextOwn.isPart(12, picture: false))
    check("nor is a page of text with a picture", !TextOwn.isPart(200, picture: true))
    same("a title page keeps its own words", TextOwn.better("The garden in spring 2027", "The garden in sprlng 2O27 x"), "The garden in spring 2027")
    same("a scan says more than its footer", TextOwn.better("Scanned with an app", "Invoice 4711 for the garden, three chairs"), "Invoice 4711 for the garden, three chairs")
    same("nothing read", TextOwn.better("Stamp", ""), "Stamp")

    // Many programs give all pages one list of pictures: a scan is what draws them.
    let scan = "/Type /XObject /Subtype /Image /Width 1190 /Height 1684 /ColorSpace /DeviceGray /BitsPerComponent 8", strip = scan.replacingOccurrences(of: "1684", with: "200"), form = "/Type /XObject /Subtype /Form /BBox [0 0 595 842]"
    let drawings = [
        ("BT /F1 12 Tf 60 40 Td (Scanned with an app) Tj ET", false, []), ("q 595 0 0 842 0 0 cm /Im1 Do Q BT /F1 12 Tf (/Im2 Do) Tj ET", true, ["Helvetica"]), ("% /Im1 Do\n/Im1 gs BI /W 1 /H 1 ID /Im1 Do EI", false, []),
        ("/St Do /St Do", true, []), ("/St Do", false, []), ("/Fo Do", true, []), ("/Ta Do /Fr Do", false, ["ABCDEF+GlyphLessFont"]), ("] /No Do >> /Im#31 Do", true, []), ("", false, []),
    ] as [(String, Bool, Set<String>)]
    let shared = "<< /Font << /F1 << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >> /XObject << /Im1 5 0 R /St 6 0 R /Fo 7 0 R /Ta 8 0 R /Fr 9 0 R >> >>"
    let all = try! made([
        "<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [\(drawings.indices.map { "\($0 * 2 + 10) 0 R" }.joined(separator: " "))] /Count \(drawings.count) /MediaBox [0 0 595 842] /Resources 3 0 R >>", shared, "null",
        stream("x", scan), stream("x", strip), stream("q /Im1 Do Q", form), stream("/Ta Do", form + " /Resources 3 0 R"), stream("/F1 9 Tf", form + " /Resources << /Font << /F1 << /Type /Font /BaseFont /ABCDEF+GlyphLessFont >> >> >>"),
    ] + drawings.enumerated().flatMap { i, d in ["<< /Type /Page /Parent 2 0 R /Contents \(i * 2 + 11) 0 R >>", stream(d.0)] })
    func list(_ resources: PdfObject?) -> TextDrawn.List {
        { kind, name in
            guard let one = all[all[resources ?? .null].dict[kind] ?? .null].dict[name].map({ all[$0] }) else { return nil }
            if kind == "Font" { return one.dict["BaseFont"]?.name.map { .font($0) } }
            if one.dict["Subtype"]?.name == "Image" { return .picture(dots: (one.dict["Width"]?.number ?? 0) * (one.dict["Height"]?.number ?? 0)) }
            return all.decoded(one).map { .drawing($0, list(one.dict["Resources"] ?? resources)) }
        }
    }
    for ((draws, isScan, fonts), page) in zip(drawings, all.pages()) {
        let drawn = TextDrawn(all.content(page.dict)!, list(page.dict["Resources"]))
        same("pictures by what is drawn: \(draws)", TextOwn.mayHoldText(dots: drawn.dots, on: CGSize(width: 595, height: 842)), isScan)
        check("fonts, too: \(draws)", drawn.fonts.isSuperset(of: fonts) && drawn.fonts.contains { $0.contains("GlyphLess") } == !fonts.isDisjoint(with: ["ABCDEF+GlyphLessFont"]))
    }

    // Copies of what was chosen, and the screens that need them.
    let one = URL(fileURLWithPath: "/a/1.jpg"), two = URL(fileURLWithPath: "/a/2.jpg"), given = URL(fileURLWithPath: "/b/3.pdf")
    var claims = ToolClaims()
    claims.chosen([one, two])
    let first = claims.claim([one, two, given])
    same("only copies are its own", Set(first), [one, two])
    same("a screen still needs them", claims.free(first), [])
    let next = claims.claim([one])
    claims.release(first)
    same("the next tool has one of them", claims.free(first), [two])
    claims.release(next)
    same("then nobody", claims.free(next), [one])
    same("and it goes once", claims.free([one, two]), [])

    // Two screens with the same file, and work that goes on when its screen is left.
    claims.chosen([one])
    let left = claims.claim([one, one]), second = claims.claim([one]), going = claims.claim([one])
    claims.release(left)
    claims.chosen([one])
    same("chosen again, it is still in use", claims.free(left), [])
    claims.release(second)
    same("the work goes on", claims.free(second), [])
    claims.release(going)
    let late = claims.claim([one])
    same("taken again just before it goes", claims.free(going), [])
    claims.release(late)
    same("nobody has it", claims.free(late), [one])
    same("what is gone can't be claimed", claims.claim([one]), [])
    claims.release(late)
    same("and what wasn't chosen never goes", claims.free([one, given]), [])

    // A page whose own drawing leaves a state open, or closes one too many.
    for draws in ["q 0.5 0 0 0.5 0 0 cm 0 0 9 9 re f", "Q 0.5 0 0 0.5 0 0 cm 0 0 9 9 re f"] {
        raw[n].dict["Contents"] = .ref(raw.add(PdfEntry(object: .dict([:]), stream: Data(draws.utf8))))
        try! TextUnseen.write([0: page("found", .phone, TextBox(0.1, 0.1, 0.5, 0.2))], in: raw)
        let all = raw.streams(raw[n].dict).compactMap { raw.decoded(raw[$0]) }, last = all.last.map { String(decoding: $0, as: UTF8.self) } ?? ""
        check("the unseen text has a state of its own after \(draws)", all.count == 3 && PdfReader.even(all[1]) == nil && last.contains("Q\n"))
    }

    raw[n].dict["Contents"] = .ref(raw.add(PdfEntry(object: .dict([:]), stream: Data("3 Tr Q (nobody sees this) Tj".utf8))))
    check("one closed too many makes nothing seen", TextUnseen.isUnseen(raw[n].dict, in: raw))

    let day = TextDetails.date(DateComponents(year: 2027, month: 3, day: 1))!
    same("the year of the world's calendar", Calendar(identifier: .gregorian).component(.year, from: day), 2027)
    same("signs that Word can't open", Markdown.xml("a\u{FFFE}b\u{FFFF}c\u{1}\td<"), "abc\td&lt;")
}

if keep == nil { try? FileManager.default.removeItem(at: root) }
print("Get text: \(passed) passed, \(failed) failed")
exit(failed == 0 ? 0 : 1)
