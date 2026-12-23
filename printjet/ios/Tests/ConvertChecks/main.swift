import Foundation

// Checks for Convert's logic; run by Tests/run-convert-checks.sh. What it writes into the folder it is
// given, ConvertChecks/open.py opens with LibreOffice and Python's readers of Office files.

var passed = 0, failed = 0

func same<T: Equatable>(_ what: String, _ got: T, _ want: T, line: Int = #line) {
    if got == want { passed += 1 } else {
        failed += 1
        print("FAILED line \(line): \(what)\n  got  \(got)\n  want \(want)")
    }
}

guard CommandLine.arguments.count > 1 else { fatalError("Which folder to write into?") }
let out = URL(fileURLWithPath: CommandLine.arguments[1], isDirectory: true)
let work = FileManager.default.temporaryDirectory.appendingPathComponent("convert-checks-\(UUID().uuidString)", isDirectory: true)
try FileManager.default.createDirectory(at: work, withIntermediateDirectories: true)
defer { try? FileManager.default.removeItem(at: work) }

// MARK: - A made-up page

/// Words with their places, as a page or a photo gives them.
struct Page {
    var words: [ConvertWord] = []

    /// Words from ([x], [y]) on, each letter half as wide as the size, a gap of 0.3 between words. Gives where they end.
    @discardableResult
    mutating func at(_ x: Double, _ y: Double, _ text: String, _ size: Double = 10, bold: Bool = false) -> Double {
        var left = x
        for w in text.split(separator: " ").map(String.init) {
            let right = left + Double(w.count) * size / 2
            words.append(ConvertWord(text: w, left: left, right: right, middle: y, size: size, bold: bold))
            left = right + 0.3 * size
        }
        return left
    }

    /// A line as it is shown, sign by sign from left to right, its right end at [right].
    mutating func shown(_ line: String, right: Double, _ y: Double) {
        let signs = line.map(String.init), from = right - 5 * Double(signs.count)
        var i = 0
        while i < signs.count {
            if signs[i] == " " { i += 1; continue }
            let start = i
            while i < signs.count, signs[i] != " " { i += 1 }
            words.append(ConvertWord(text: ConvertLayout.word(Array(signs[start..<i])), left: from + 5 * Double(start), right: from + 5 * Double(i) - 1, middle: y, size: 10))
        }
    }

    func page(exact: Bool = true) -> ConvertWords { ConvertWords(words: words, exact: exact) }
    func blocks(exact: Bool = true) -> [MarkBlock] { ConvertLayout.blocks(page(exact: exact), ConvertLayout.sizes([page(exact: exact)])) }
    var plain: String { ConvertLayout.plain(page()) }
}

func made(_ build: (inout Page) -> Void) -> Page {
    var p = Page()
    build(&p)
    return p
}

func line(_ b: MarkBlock) -> MarkLine { if case .line(let l) = b { l } else { MarkLine(runs: [MarkRun(text: "a table")]) } }
func texts(_ all: [MarkBlock]) -> [String] { all.map { line($0).runs.words } }
func cells(_ b: MarkBlock?) -> [[String]] { if case .table(let rows, _)? = b { rows.map { $0.map(\.words) } } else { [] } }

// MARK: - Paragraphs, headings, lists

var p = made {
    $0.at(50, 100, "This is a line of text that runs to the very end of the")
    $0.at(50, 113, "column and goes on in the next one, where it stops.")
    $0.at(50, 126, "A new paragraph starts here and it is a long one with some")
    $0.at(50, 139, "docu- words.")
    $0.at(50, 170, "Far below.")
}
same("lines that were broken to fit are one paragraph", texts(p.blocks()), [
    "This is a line of text that runs to the very end of the column and goes on in the next one, where it stops.",
    "A new paragraph starts here and it is a long one with some docu- words.", "Far below.",
])

p = made {
    $0.at(50, 100, "This is a line of text that runs to the end with a docu-")
    $0.at(50, 113, "ment that nobody has read.")
}
same("a broken word is put together", texts(p.blocks()), ["This is a line of text that runs to the end with a document that nobody has read."])

p = made {
    $0.at(50, 100, "This is a line of text that runs to the end with Nord\u{AD}")
    $0.at(50, 113, "See, and a hy\u{AD} phen")
    $0.at(50, 160, "Lost half\u{AD}")
}
same("a soft hyphen always joins its halves", texts(p.blocks()), ["This is a line of text that runs to the end with NordSee, and a hy phen", "Lost half-"])
same("where lines stay lines it is seen", p.plain, "This is a line of text that runs to the end with Nord-\nSee, and a hy phen\nLost half-")

let address = ["Ann Example", "12 Long Garden Street", "London"]
p = made { p in for (i, l) in address.enumerated() { p.at(50, 100 + 13 * Double(i), l) } }
same("an address keeps its lines", texts(p.blocks()), address)

p = made {
    $0.at(50, 60, "The title", 18, bold: true)
    $0.at(50, 90, "A chapter", 14)
    $0.at(50, 110, "A part", 11.5)
    let x = $0.at(50, 130, "Total is")
    $0.at(x, 130, "very high", bold: true)
}
same("headings are known by their size", p.blocks().map { line($0).level }, [1, 2, 3, 0])
same("bold words stay", line(p.blocks()[3]).runs, [MarkRun(text: "Total is"), MarkRun(text: " very high", bold: true)])
for i in p.words.indices where p.words[i].size == 18 { p.words[i].size = 20 }
same("boxes in a photo vary too much for the small steps", p.blocks(exact: false).map { line($0).level }, [1, 0, 0, 0])

p = made {
    $0.at(50, 100, "•"); $0.at(70, 100, "Milk and two loaves of bread and a piece of cheese for")
    $0.at(70, 113, "the evening")
    $0.at(50, 126, "•"); $0.at(70, 126, "Eggs")
    $0.at(50, 139, "3."); $0.at(75, 139, "Tea")
}
same("a list keeps its signs", p.blocks().map { line($0).bullet }, ["•", "•", "3."])
same("and its texts", texts(p.blocks()), ["Milk and two loaves of bread and a piece of cheese for the evening", "Eggs", "Tea"])
same("Word's own list signs are dots", ConvertLayout.word(["\u{F0B7}"]), "•")

p = made {
    $0.at(50, 100, "Invoice"); $0.at(400, 100, "12 May")
    $0.at(50, 130, "Dear Ann")
}
same("one wide gap is no table", texts(p.blocks()), ["Invoice\t12 May", "Dear Ann"])

p = made {
    let x = $0.at(50, 100, "10 m")
    $0.words.append(ConvertWord(text: "2", left: x, right: x + 3, middle: 96.5, size: 6))
    $0.at(50, 113, "next")
}
same("small signs beside a line stay in it", p.plain, "10 m 2\nnext")
same("an empty page has nothing", Page().blocks(), [])
same("nor has one with blanks", made { $0.words = [ConvertWord(text: " ", left: 1, right: 2, middle: 3, size: 10)] }.plain, "")

// MARK: - Tables

let bought = [["Item", "Number", "Price"], ["Window", "1", "250.00"], ["Garden chair", "", "49.50"], ["Paint", "3", "8.25"]]
p = made { p in
    p.at(50, 80, "What we bought")
    for (r, row) in bought.enumerated() { for (c, t) in row.enumerated() where !t.isEmpty { p.at(50 + 150 * Double(c), 100 + 15 * Double(r), t) } }
    p.at(200, 157, "tins") // goes on in the cell above
    p.at(50, 172, "Sum"); p.at(350, 172, "307.75")
    p.at(50, 220, "Thank you")
}
same("words under each other are a table", cells(p.blocks()[1]), bought.dropLast() + [["Paint", "3 tins", "8.25"], ["Sum", "", "307.75"]])
same("what is around it stays", [texts([p.blocks()[0]]), texts([p.blocks()[2]])], [["What we bought"], ["Thank you"]])
same("as plain text", p.plain, "What we bought\nItem\tNumber\tPrice\nWindow\t1\t250.00\nGarden chair\t\t49.50\nPaint\t3 tins\t8.25\nSum\t\t307.75\nThank you")

p = made { p in
    for (c, t) in ["Item", "Number", "Price"].enumerated() { p.at(50 + 150 * Double(c), 100, t) }
    p.at(50, 120, "A rose that"); p.at(200, 120, "12"); p.at(350, 120, "250.00")
    p.at(50, 132, "climbs, two"); p.at(50, 144, "years old")
    p.at(50, 164, "Spade"); p.at(200, 164, "1"); p.at(350, 164, "8.00")
    p.at(50, 184, "Soil for"); p.at(200, 184, "3"); p.at(350, 184, "9.00")
    p.at(50, 196, "the roses")
    p.at(50, 225, "Below the table the text goes on across all of its columns.")
}
same("cells of several lines stay whole", cells(p.blocks().first), [["Item", "Number", "Price"], ["A rose that climbs, two years old", "12", "250.00"], ["Spade", "1", "8.00"], ["Soil for the roses", "3", "9.00"]])
same("the text below isn't in it", texts(Array(p.blocks().dropFirst())), ["Below the table the text goes on across all of its columns."])

// Tables that stand right above each other: who the bill is for, what was bought, the sums.
let head = [["Number of the bill", "4711"], ["Day it was written", "12 May"], ["To be paid until", "30 May"]], sums = [["All of it without tax", "307.75"], ["To be paid", "366.22"]]
let items = [["No.", "What", "Number", "Price"], ["1", "Garden chair", "2", "99.00"], ["2", "Lamp", "", "8.75"], ["3", "Window", "1", "200.00"]]
func bill(_ parts: [([[String]], [Double])]) -> Page {
    made { p in
        var y = 100.0
        for (rows, at) in parts { for row in rows { for (c, t) in row.enumerated() where !t.isEmpty { p.at(at[c], y, t) }; y += 15 } }
    }
}
let two = [50.0, 350], four = [50.0, 90, 250, 350]
var stacked = bill([(head, two), (items, four), (sums, two)]).blocks()
same("a table right below a narrower one", stacked.prefix(2).map { cells($0) }, [head, items])
same("and the sums below it", texts(Array(stacked.dropFirst(2))), sums.map { $0.joined(separator: "\t") })
let long30 = (1...30).map { ["day \($0)", "\($0 * 7) km"] }
same("a short one below a long one", bill([(long30, [50, 250]), (items, four)]).blocks().map { cells($0) }, [long30, items])
let heads = [["What was bought", "Price of one piece"], ["in this year", "without tax"], ["by the garden", "in euros"]], prices = [["Chair", "€", "49.50"], ["Lamp", "€", "8.75"], ["Window", "€", "200.00"], ["Paint", "€", "3.25"]]
same("a sign apart from its number is no column", bill([(heads, [50, 250]), (prices, [50, 250, 290])]).blocks().map { cells($0) }, [heads + prices.map { [$0[0], "€ " + $0[2]] }])
let names = [["Ann", "Example", "12 Long Street", "London"], ["Bob", "Sample", "3 Short Street", "Leeds"], ["Cat", "Other", "5 New Road", "York"]]
same("one line of heads stays with its table", bill([([["Name of the person", "Where they live now"]], [50, 250]), (names, [50, 90, 250, 340])]).blocks().count, 1)

// Gaps of one and a half letters part cells, those of one letter don't.
p = made { p in
    for (r, row) in [["Tea", "12", "3.00"], ["Jam", "14", "4.50"], ["Oat", "11", "2.75"]].enumerated() { for (c, t) in row.enumerated() { p.at([50, 80, 105][c], 100 + 15 * Double(r), t) } }
}
same("a table with narrow gaps", cells(p.blocks().first), [["Tea", "12", "3.00"], ["Jam", "14", "4.50"], ["Oat", "11", "2.75"]])
p = made { p in for r in 0...2 { for (c, t) in ["Tea", "Jam", "Oat"].enumerated() { p.at(50 + 25 * Double(c), 100 + 15 * Double(r), t) } } }
same("wide spaces are only spaces", p.plain, "Tea Jam Oat\nTea Jam Oat\nTea Jam Oat")

// MARK: - Columns of text

p = made { p in
    for i in 0...5 { p.at(50, 100 + 13 * Double(i), i == 5 ? "of text of a story that goes" : "a line of text of a story that goes on") }
    for i in 0...5 { p.at(300, 100 + 13 * Double(i), "in the other column until it ends") }
}
same("a paragraph goes on in the next column", [p.blocks().count, texts(p.blocks())[0].contains("goes in the other") ? 1 : 0], [1, 1])

p = made { p in
    p.at(50, 60, "A title over both of the columns that is really quite long and wide", 14)
    // The right column stands a little lower, and is longer.
    for i in 0...5 { p.at(50, 100 + 13 * Double(i), "left \(i) is a line of text of a story") }
    for i in 0...7 { p.at(300, 106 + 13 * Double(i), "right \(i) is a line of text of a story") }
}
let inOrder = p.plain.components(separatedBy: "\n")
same("a title over the columns", inOrder[0], "A title over both of the columns that is really quite long and wide")
same("columns of text are read one after the other", inOrder.dropFirst().map { $0.components(separatedBy: " is")[0] }, (0...5).map { "left \($0)" } + (0...7).map { "right \($0)" })

p = made { p in
    for (r, row) in [["Item", "Notes"], ["Lamp", "stands in the gar\u{AD}"], ["", "den house"], ["Oil", "docu-"], ["", "ment"]].enumerated() { for (c, t) in row.enumerated() where !t.isEmpty { p.at(50 + 150 * Double(c), 100 + 13 * Double(r), t) } }
}
same("words broken in a cell", ConvertSheets.of([p.page()])[0].map { $0.map(\.text) }, [["Item", "Notes"], ["Lamp", "stands in the garden house"], ["Oil", "document"]])

// A list of a whole year on one long page. Below it, lines with gaps that only look like a part of it.
p = made { p in
    for r in 0..<800 { for c in 0..<6 { p.at(50 + 90 * Double(c), 100 + 15 * Double(r), "cell\(r % 7)") } }
    for r in 800..<900 { p.at(50 + 30 * Double(r * 7 % 5), 100 + 15 * Double(r), "Some more words in a longer line"); p.at(300 + 30 * Double(r * 11 % 7), 100 + 15 * Double(r), "\(r) and more") }
}
let below = ConvertLayout.parts(p.page()).map { part -> Int in
    switch part {
    case .lines(let rows): rows.count
    case .table(let rows): rows.count
    }
}
same("the table ends where its columns do", [below.first, below.reduce(0, +)], [800, 900])

p = made { p in for r in 0..<1600 { for c in 0..<6 { p.at(50 + 90 * Double(c), 100 + 15 * Double(r), "cell\(r % 7)") } } }
// In processor time: other programs may keep this one waiting. The old way took 19 seconds.
let begun = clock(), long = p.blocks(), took = Double(clock() - begun) / Double(CLOCKS_PER_SEC)
same("a table of 1600 lines", cells(long.first).count, 1600)
same("within seconds (\(took))", took < 15, true)
// Many tables right below each other on it.
p = made { p in for r in 0..<800 { for (c, x) in (r / 5 % 2 == 0 ? [50.0, 300] : [50, 130, 300, 400]).enumerated() { p.at(x, 100 + 15 * Double(r), r / 5 % 2 == 0 && c == 0 ? "a cell as wide as two" : "cell\(r)") } } }
let since = clock(), tables = p.blocks(), spent = Double(clock() - since) / Double(CLOCKS_PER_SEC)
same("tables of five lines", tables.map { cells($0).count }, Array(repeating: 5, count: 160))
same("within seconds, too (\(spent))", spent < 15, true)

// MARK: - From right to left

p = made {
    // As the page shows them: the first word is on the right.
    $0.words = [("שלום", 200, 230), ("עולם", 160, 195), ("PDF", 130, 155), ("2", 120, 126)].map { ConvertWord(text: $0.0, left: $0.1, right: $0.2, middle: 100, size: 10) }
}
same("Hebrew is read from the right", texts(p.blocks()), ["שלום עולם 2 PDF"])
same("letters stand from left to right on the page", ConvertLayout.word(["ם", "ו", "ל", "ש"]), "שלום")
same("joined letters come apart", ConvertLayout.word(["o", "ﬃ", "c", "e"]), "office")

/// Words and how a page shows them from left to right: made with Java's Bidi, by the rules every program follows.
let shown = [
    ("\u{05D1}-2024", "2024-\u{05D1}"),
    ("\u{05D8}\u{05DC}:03-1234567", "03-1234567:\u{05DC}\u{05D8}"),
    ("(\u{05D1}-2024)", "(2024-\u{05D1})"),
    ("\u{05EA}.\u{05D6}.012345678", "012345678.\u{05D6}.\u{05EA}"),
    ("\u{05D1}-12.05.2024", "12.05.2024-\u{05D1}"),
    ("\u{05DB}-50%", "50%-\u{05DB}"),
    ("\u{05DE}-A4", "A4-\u{05DE}"),
    ("[\u{05D2}\u{05E8}\u{05E1}\u{05D4}-PDF]", "[PDF-\u{05D4}\u{05E1}\u{05E8}\u{05D2}]"),
    ("\u{0631}\u{0642}\u{0645}:12345", "12345:\u{0645}\u{0642}\u{0631}"),
    ("\u{0647}\u{0627}\u{062A}\u{0641}:03-1234567", "1234567-03:\u{0641}\u{062A}\u{0627}\u{0647}"),
    ("(\u{0639}\u{0627}\u{0645}2024)", "(2024\u{0645}\u{0627}\u{0639})"),
    ("\u{0662}\u{0660}\u{0662}\u{0664}\u{0645}", "\u{0645}\u{0662}\u{0660}\u{0662}\u{0664}"),
    ("\u{0633}\u{0639}\u{0631}:1,250.00", "1,250.00:\u{0631}\u{0639}\u{0633}"),
    ("\u{20AA}50-\u{05D1}", "\u{05D1}-\u{20AA}50"),
    ("\u{05DE}-Word2010", "Word2010-\u{05DE}"),
    ("\u{05D1}-\u{20AC}12.50", "\u{20AC}12.50-\u{05D1}"),
    ("3+4\u{05E9}", "\u{05E9}3+4"),
]
for (text, page) in shown { same("numbers and Western words in it keep their order", ConvertLayout.word(page.map(String.init)), text) }

// Letters in the PDF's order, each with where it stands: Hebrew and Arabic can be written from either side.
func placed(_ letters: [(String, Double?)]) -> String { ConvertLayout.word(letters.map { (text: $0.0, at: $0.1) }) }
let salam: [(String, Double?)] = [("س", 40), ("ل", 30), ("ا", 30), ("م", 20)]
same("lam and alef share a place", placed(salam), "سلام")
same("or only the first has one", placed([("س", 40), ("ل", 30), ("ا", nil), ("م", 20)]), "سلام")
same("written as it is seen", placed([("م", 20), ("ل", 30), ("ا", 30), ("س", 40)]), "سلام")
same("with the shapes of letters", placed([("ﺳ", 40), ("ﻼ", 30), ("ﻡ", 20)]), "سلام")
same("lam and alef turned round with the others", [placed([("س", 40), ("ا", 30), ("ل", 30), ("م", 20)]), placed([("م", 20), ("ا", 30), ("ل", 30), ("س", 40)]), placed([("ا", 30), ("ل", 30)])], ["سلام", "سلام", "لا"])
same("other alefs, and two signs", [placed([("أ", 30), ("ل", 30), ("م", 20)]), placed([("ا", 40), ("ل", 35), ("م", 20)])], ["لأم", "الم"])
let shadda = "\u{651}", fatha = "\u{64E}"
same("a mark goes with the letter it stands over", [
    placed([("س", 40), (shadda, 40.4), ("ل", 30), ("ا", 30), ("م", 20)]), placed([(shadda, 40.4), ("س", 40), ("ل", 30), ("ا", 30), ("م", 20)]),
    placed([("م", 20), ("ل", 30), ("ا", 30), ("س", 40), (shadda, 40.4)]), placed([("م", 20), ("ل", 30), ("ا", 30), (shadda, 40.4), ("س", 40)]),
    placed([(shadda, nil), ("س", 40), ("ل", 30), ("ا", 30), ("م", 20)]), placed([("س", 40), (shadda, nil), ("ل", 30), ("ا", 30), ("م", 20)]),
], Array(repeating: "س" + shadda + "لام", count: 6))
func mended(_ letters: [(String, Double?)]) -> String { ConvertLayout.mended(letters.map { (text: $0.0, at: $0.1) }) }
same("put into order by PDFKit", [mended([(shadda, 40.4), ("س", 40), ("ا", 30), ("ل", 30), ("م", 20)]), mended([("س", 1), ("ا", 2), ("ل", 3)]), mended([("ا", nil), ("ﻻ", nil)])], ["س" + shadda + "لام", "سال", "الا"])
same("several marks", placed([("س", 40), (fatha, 40.2), (shadda, 40.2), ("م", 20), (fatha, 20.1)]), "س" + fatha + shadda + "م" + fatha)
same("a word in reading order stays", placed([("ש", 40), ("ל", 30), ("ו", 20), ("ם", 10)]), "שלום")
same("one that starts with its number", placed([("3", 20), ("+", 30), ("4", 40), ("ש", 10)]), "3+4ש")
same("a number is as it is seen", [placed("1234567-03".enumerated().map { (String($1), Double($0 < 7 ? $0 + 3 : $0 == 7 ? 2 : $0 - 8)) }), placed([("(", 1), ("3", 2), (")", 3)])], ["03-1234567", "(3)"])
same("Western words stay", placed([("a", 30), ("-", 20), ("1", 10)]), "a-1")
same("nothing is lost without places", placed([("ש", nil), ("ל", nil), ("5", nil)]), "של5")
same("a list's sign from a font of signs", placed([("\u{F0B7}", 5)]), "•")
same("several of them aren't", ConvertLayout.plain("\u{F0B7}\u{F0B7}"), "\u{F0B7}\u{F0B7}")
same("a small two stays small", ConvertLayout.plain("m²ﬁ\u{2}"), "m²fi")
same("a soft hyphen counts at the end", [ConvertLayout.plain("do\u{AD}cu\u{AD}"), ConvertLayout.plain("\u{AD}")], ["docu\u{AD}", ""])

let left = "5 \u{05E8}\u{05D5}\u{05E4}\u{05D9}\u{05E1} \u{05DC}\u{05E9} \u{05D4}\u{05DB}\u{05D5}\u{05E8}\u{05D0} \u{05D4}\u{05E8}\u{05D5}\u{05E9} \u{05EA}\u{05D0}\u{05D6} "
let lines = [
    ("\u{05D1}\u{05E9}\u{05E0}\u{05EA} 2024 \u{05D4}\u{05D9}\u{05D5} 12 \u{05D7}\u{05D1}\u{05E8}\u{05D9}\u{05DD}", "\u{05DD}\u{05D9}\u{05E8}\u{05D1}\u{05D7} 12 \u{05D5}\u{05D9}\u{05D4} 2024 \u{05EA}\u{05E0}\u{05E9}\u{05D1}"),
    ("\u{05D8}\u{05DC}\u{05E4}\u{05D5}\u{05DF} 054 1234567 \u{05D1}\u{05D1}\u{05D9}\u{05EA}", "\u{05EA}\u{05D9}\u{05D1}\u{05D1} 1234567 054 \u{05DF}\u{05D5}\u{05E4}\u{05DC}\u{05D8}"),
    ("\u{05D4}\u{05E7}\u{05D5}\u{05D1}\u{05E5} Word 2024 \u{05E0}\u{05E9}\u{05DE}\u{05E8}", "\u{05E8}\u{05DE}\u{05E9}\u{05E0} Word 2024 \u{05E5}\u{05D1}\u{05D5}\u{05E7}\u{05D4}"),
    ("\u{0631}\u{0642}\u{0645} \u{0627}\u{0644}\u{0647}\u{0627}\u{062A}\u{0641} 03-1234567 \u{0641}\u{064A} \u{0627}\u{0644}\u{0628}\u{064A}\u{062A}", "\u{062A}\u{064A}\u{0628}\u{0644}\u{0627} \u{064A}\u{0641} 1234567-03 \u{0641}\u{062A}\u{0627}\u{0647}\u{0644}\u{0627} \u{0645}\u{0642}\u{0631}"),
    ("\u{05D7}\u{05DC}\u{05E7} (3) \u{05DE}\u{05EA}\u{05D5}\u{05DA} 12", "12 \u{05DA}\u{05D5}\u{05EA}\u{05DE} (3) \u{05E7}\u{05DC}\u{05D7}"),
]
for (text, page) in lines { same("numbers in a line from the right keep their places", made { $0.shown(page, right: 500, 100) }.plain, text) }

// Typed "03-1234567", Unicode's rules show it the wrong way round after Arabic; most programs are told not to.
let phone = made { $0.words = [("هاتف", 200.0, 230.0), ("03-1234567", 140, 195)].map { ConvertWord(text: $0.0, left: $0.1, right: $0.2, middle: 100, size: 10) } }
same("a telephone number beside Arabic", phone.plain, "هاتف \u{200E}03-1234567")

let hebrew = [["מוצר", "כמות", "מחיר"], ["לחם", "3", "12.50"], ["חלב", "2", "6.90"]]
let hebrewTable = made { p in
    for (i, r) in hebrew.enumerated() { for (c, t) in r.enumerated() { p.shown(c == 0 || i == 0 ? String(t.reversed()) : t, right: 500 - 150 * Double(c), 100 + 16 * Double(i)) } }
}
same("a Hebrew table starts at the right", cells(hebrewTable.blocks().first), hebrew)
same("as plain text too", hebrewTable.plain.components(separatedBy: "\n")[1], "לחם\t3\t12.50")

p = made { p in
    for i in 0...5 {
        p.shown(left + "\u{05DC}\u{05D0}\u{05DE}\u{05E9}", right: 260, 100 + 13 * Double(i))
        p.shown(left + "\u{05DF}\u{05D9}\u{05DE}\u{05D9}", right: 500, 100 + 13 * Double(i))
    }
}
same("Hebrew columns of text start at the right", p.plain.components(separatedBy: "\n").map { $0.components(separatedBy: " ")[0] }, Array(repeating: "ימין", count: 6) + Array(repeating: "שמאל", count: 6))

// MARK: - Numbers

let point = ConvertNumbers(comma: false), comma = ConvertNumbers(comma: true)
for (n, text, value, format) in [
    (point, "12", 12, "0"), (point, "49.50", 49.5, "0.00"), (point, "1,250.00", 1250, "#,##0.00"), (point, "1,23,456.7", 123_456.7, "#,##0.0"),
    (point, "-3", -3, "0"), (point, "\u{2212}3.5", -3.5, "0.0"), (point, "€12.50", 12.5, "\"€\"0.00"), (point, "-£1,000", -1000, "\"£\"#,##0"),
    (point, "(12.50)", -12.5, "0.00;(0.00)"), (point, "19%", 0.19, "0%"), (comma, "1.250,00", 1250, "#,##0.00"), (comma, "12,5 %", 0.125, "0.0\\ %"),
    (comma, "1 234,50 €", 1234.5, "#,##0.00\\ \"€\""), (comma, "1.234", 1234, "#,##0"), (point, "1.234", 1.234, "0.000"),
] as [(ConvertNumbers, String, Double, String)] {
    let c = n.cell(text)
    same("\(text) is a number", c, ConvertCell(text: text, number: value, format: format))
}
for t in ["007", "0123", "", "-", "12.05.2026", "1.2.3", "12-14", "4915112345678", "020 123", "555 123", "12a", "(5", "€", "1,2,3", "3 x 4", "$5€", "12345678901234567,5", "12\n13", "٣"] {
    same("\(t) only looks like one", point.cell(t).number, nil)
}
same("a point can't be the decimal sign here", comma.cell("12.50").number, nil)
same("text stays as it is written", point.cell(" 007 ", bold: true), ConvertCell(text: "007", bold: true))

func value(_ t: [String], _ locale: String = "en_GB") -> Double? { ConvertNumbers.of(t, locale: Locale(identifier: locale)).cell("1.234").number }
same("the document tells which sign is which", [value(["Price", "12,50", "1.234"]), value(["1.234,56"]), value(["1,234.56"], "de_DE")], [1234, 1234, 1.234])
same("nothing to go by: as in this country", [value(["1.234"], "de_DE"), value(["1.234"])], [1234, 1.234])

/// What [amount] comes to beside [others]; the same is checked on Android (CellsTest.kt).
func amount(_ amount: String, _ others: String..., locale: String = "de_DE") -> Double? { ConvertNumbers.of(others + [amount], locale: Locale(identifier: locale)).cell(amount).number }
same("a date in every row", amount("1.250 €", "12.05.26", "13.05.26"), 1250)
same("elsewhere too", amount("1.250 €", "12.05.2026", "13.05.2026", locale: "en_GB"), 1250)
same("days without a year", amount("1.250 €", "12.05", "13.05", "14.05", locale: "en_GB"), 1250)
same("sections", amount("1.250 €", "1.1", "1.2", "1.3", locale: "en_GB"), 1250)
same("other amounts tell", amount("2.500", "12.05.2026", "13.05.2026", "-850,00", "-49,50", locale: "en_GB"), 2500)
same("and the amount itself", amount("-850,00", "12.05.2026", "13.05.2026", "14.05.2026", locale: "en_GB"), -850)
same("one number against sections", amount("2.500", "1.1", "1.2", "1.3", "7,5", locale: "en_GB"), 2500)
same("times and versions", amount("2.500", "1.2.3", "10.15.7", "192.168.0.1"), 2500)
same("a sign that comes twice parts thousands", [amount("1.234.567", locale: "en_GB"), amount("1,234,567")], [1_234_567, 1_234_567])
same("no thousands begin with a nought", amount("0.125"), 0.125)
same("money has no three decimals", amount("$1,250"), 1250)
same("the price of a litre, next to what it came to", amount("1,459 €", "58,36 €", locale: "en_GB"), 1.459)
same("an English list of small numbers stays one", amount("3.5", "2.1", "12.05"), 3.5)
same("with one that is sure", amount("12.05", "8.99", "1,459.00"), 12.05)

// MARK: - Turned pages

// A word 30 wide and 10 high near the left upper corner of what shows of a page, 200 by 300, as it lies in the page's own points.
let paper = CGRect(x: 20, y: 40, width: 200, height: 300), corner = CGRect(x: 5, y: 7, width: 30, height: 10)
same("on a page as it is", ConvertWay.shown(CGRect(x: 25, y: 323, width: 30, height: 10), paper, 0), corner)
same("turned to the right, its left is what was the bottom", ConvertWay.shown(CGRect(x: 27, y: 45, width: 10, height: 30), paper, 90), corner)
same("upside down, its corner was the right lower one", ConvertWay.shown(CGRect(x: 185, y: 47, width: 30, height: 10), paper, 180), corner)
same("turned to the left, its left is what was the top", ConvertWay.shown(CGRect(x: 203, y: 305, width: 10, height: 30), paper, 270), corner)
func place(_ way: ConvertWay, _ box: CGRect) -> [Double] { let p = way.place(box, CGSize(width: 200, height: 300)); return [p.left, p.right, p.middle, p.high] }
same("a line along the page", place(.along, corner), [5, 35, 12, 10])
same("up its left side, from the bottom", place(.up, CGRect(x: 7, y: 265, width: 10, height: 30)), [5, 35, 12, 10])
same("down its right side, from the top", place(.down, CGRect(x: 183, y: 5, width: 10, height: 30)), [5, 35, 12, 10])
same("upside down, from the right lower corner", place(.over, CGRect(x: 165, y: 283, width: 30, height: 10)), [5, 35, 12, 10])

// A line from the right: its words in the order they are read, each in the pieces it is shown in from the right. Signs without
// width are dots that the font draws apart from their letters, lying over them.
let dots = ",)\"$\\"
func laid(_ words: [[String]], over: Bool = false) -> [[ConvertLine.Letter]] {
    var x = 500.0
    return words.map { word in
        defer { x -= 3 }
        return word.flatMap { piece -> [ConvertLine.Letter] in
            let isRight = ConvertLayout.hasRtl(piece), wide = 5 * Double(piece.count), from = x
            if !isRight { x -= wide }
            return piece.enumerated().map { i, sign in
                var box = CGRect(x: from - wide + 5 * Double(i), y: 95, width: 5, height: 10)
                if isRight, dots.contains(sign) { box = CGRect(x: x + 2, y: 93, width: 1, height: 1) } else if isRight {
                    x -= 5
                    box.origin.x = x
                }
                return (String(sign), over ? CGRect(x: 600 - box.maxX, y: 800 - box.maxY, width: box.width, height: box.height) : box)
            }
        }
    }
}
func said(_ line: [[ConvertLine.Letter]]) -> String {
    let way = ConvertLine(line), size = CGSize(width: 600, height: 800)
    return way.isMuddled ? "as it is" : made { p in
        p.words = line.map { letters in
            let at = way.way.place(letters.reduce(CGRect.null) { $0.union($1.box!) }, size)
            return ConvertWord(text: way.text(letters, size), left: at.left, right: at.right, middle: 100, size: 10)
        }
    }.plain
}
let call = [["سلام"], ["رقم"], ["الهاتف"], ["03", "-", "1234567"], ["في"], ["البيت"]], calls = call.map { $0.joined() }.joined(separator: " ")
let apart = [["سلام"], ["رف,م"], ["الهاں,ف"], ["03", "-", "1234567"], ["ف)ى"], ["الٮ$ٮ\"ں\\"]]
same("a number shown the other way round doesn't turn its line", said(laid(call)), calls)
same("nor with dots apart from their letters", said(laid(apart)), apart.map { $0.joined() }.joined(separator: " "))
same("a number told to stay as it is", said(laid(call.map { $0.count > 1 ? [$0.joined()] : $0 })), calls.replacingOccurrences(of: "03", with: ConvertLayout.leftMark + "03"))
same("on a page that stands on its head", [said(laid(call, over: true)), said(laid(apart, over: true))], [calls, apart.map { $0.joined() }.joined(separator: " ")])
same("letters that come as they are seen", said(laid(call).reversed().map { $0.sorted { $0.box!.minX < $1.box!.minX } }), calls)
var wrong = laid(apart)
wrong[3] = zip(wrong[3], wrong[3].reversed()).map { (text: $0.text, box: $1.box) }
same("places that contradict each other leave the line as it is", said(wrong), "as it is")
wrong = laid(call.map { $0.count > 1 ? [$0.joined()] : $0 })
wrong[3] = zip(wrong[3], wrong[3].reversed()).map { (text: $0.text, box: $1.box) }
same("a whole number from the right beside healthy words", said(wrong), "as it is")
wrong = laid(call.filter { $0.count == 1 }).map { word in word.enumerated().map { (text: $1.text, box: word[$0 ^ 1 < word.count ? $0 ^ 1 : $0].box) } }
same("letters here and there, too", said(wrong), "as it is")
func turned(_ line: [[ConvertLine.Letter]], _ way: ConvertWay) -> ConvertLine {
    ConvertLine(line.map { $0.map { text, box in (text, box.map { way == .up ? CGRect(x: $0.minY, y: 600 - $0.maxX, width: $0.height, height: $0.width) : CGRect(x: 800 - $0.maxY, y: $0.minX, width: $0.height, height: $0.width) }) } })
}
same("up and down the side of a page", [turned(laid(call), .up), turned(laid(apart), .down), turned(laid(call.filter { $0.count == 1 }), .up)].map { "\($0.way) \($0.order == .read) \($0.isMuddled)" }, ["up true false", "down true false", "up true false"])
let garden = "garden".enumerated().map { (text: String($1), box: Optional(CGRect(x: 100 + 5 * Double($0), y: 95, width: 5, height: 10))) }
same("Western words", [ConvertLine([garden]).way, ConvertLine([zip(garden, garden.reversed()).map { ($0.text, $1.box) }]).way, turned([garden], .up).way, turned([garden], .down).way, ConvertLine([[("a", nil), ("b", nil), ("c", nil)]]).way], [.along, .over, .up, .down, .along])
// Spaces that PDFKit puts where nobody sees one. Each piece with the gap before it; letters are 5 wide and 10 high, lam and alef one sign.
// A mark lies over the letter before it, or [astray] in the middle of the last word, or it has no place.
enum Marks { case right, astray, none }
func apart(_ pieces: [(String, Double)], _ marks: Marks = .right, over: Bool = false) -> (letters: [[ConvertLine.Letter]], boxes: [CGRect]) {
    var x = 500.0, letters: [[ConvertLine.Letter]] = [], boxes: [CGRect] = []
    for (text, gap) in pieces {
        x -= gap
        var word: [ConvertLine.Letter] = [], box = CGRect.null, before: Unicode.Scalar = " "
        for u in text.unicodeScalars {
            if u.properties.generalCategory == .nonspacingMark {
                word.append((String(u), marks == .none ? nil : CGRect(x: marks == .right ? x + 2 : 0, y: 92, width: 1, height: 2)))
                continue
            }
            if !(before == "ل" && "اأإآ".unicodeScalars.contains(u)) { x -= 5 }
            before = u
            let place = CGRect(x: x, y: 95, width: 5, height: 10)
            word.append((String(u), place))
            box = box.union(place)
        }
        // Numbers run on.
        if text.allSatisfy(\.isNumber) { word = zip(word, word.reversed()).map { ($0.text, $1.box) } }
        letters.append(word)
        boxes.append(box.isNull ? word[0].box ?? .null : box)
    }
    let last = boxes[boxes.count - 1].midX
    func put(_ box: CGRect) -> CGRect {
        let box = box.minX == 0 && box.width == 1 ? box.offsetBy(dx: last, dy: 0) : box
        return over && !box.isNull ? CGRect(x: 600 - box.maxX, y: 800 - box.maxY, width: box.width, height: box.height) : box
    }
    return (letters.map { $0.map { ($0.text, $0.box.map(put)) } }, boxes.map(put))
}
/// As Convert and as Get text have it.
func together(_ line: (letters: [[ConvertLine.Letter]], boxes: [CGRect])) -> [String] {
    let way = ConvertLine(line.letters), size = CGSize(width: 600, height: 800), words = way.joined(line.letters, line.boxes, size).map { Array(line.letters[$0].joined()) }
    return [words.map { way.text($0, size) }.joined(separator: " "), words.map { way.mended($0, size) }.joined(separator: " ")]
}
let fathaTorn = [("س", 0.0), ("\u{64E}", 0), ("لام\u{64C}", 0), ("على", 2.5), ("الأو", 2.5), ("لاد", 0), ("في", 2.5), ("البيت", 2.5)], peace = "س\u{64E}لام\u{64C} على الأولاد في البيت"
for marks in [Marks.right, .astray, .none] {
    same("spaces nobody sees, marks \(marks)", together(apart(fathaTorn, marks)), [peace, peace])
    same("on a page upside down, marks \(marks)", together(apart(fathaTorn + [("2024", 2.5)], marks, over: true)), [peace + " 2024", peace + " 2024"])
}
same("one glyph a little over the other", together(apart(fathaTorn.map { ($0.0, $0.0 == "لاد" ? -1.5 : $0.1) })), [peace, peace])
// The gaps that PDFKit has on an iPhone, in letters of 10 instead of 20.
same("a small gap behind a letter that joins the next", together(apart(Array(zip(fathaTorn.map(\.0), [0, 0, 0.75, 2.45, 2.2, -0.35, 2.2, 2.2])))), [peace, peace])
/// The same pieces with other gaps, as they are if nothing is joined.
func stays(_ what: String, _ words: [String], _ gaps: [Double], line: Int = #line) {
    let all = words.joined(separator: " ")
    same(what, together(apart(Array(zip(words, [0] + gaps)))), [all, all], line: line)
}
let ordinary = ["שלום", "לכל", "הילדים", "בגן", "של", "דנה"], arabic = ["هذا", "بيت", "الأولاد", "في", "المدينة", "لا", "غير"]
for (words, name) in [(ordinary, "Hebrew"), (arabic, "Arabic")] {
    let n = words.count - 1
    stays("\(name) with ordinary gaps", words, Array(repeating: 2.5, count: n))
    stays("\(name), justified", words, Array(repeating: 9, count: n))
    stays("\(name), tight", words, Array(repeating: 0.9, count: n))
    stays("\(name), very tight", words, Array(repeating: 0.4, count: n))
    stays("\(name) without gaps", words, Array(repeating: 0, count: n))
    stays("\(name), tight here and there", words, (0..<n).map { [0.2, 0.7, 1.1][$0 % 3] })
    stays("\(name), some words over each other, as in Urdu", words, (0..<n).map { [-1.5, 1.2][$0 % 2] })
    stays("\(name), a word far over another", words, [2.5, 2.5, -6] + Array(repeating: 2.5, count: n - 3))
}
stays("two pieces alone don't tell", ["الأو", "لاد"], [0])
stays("a small gap behind a letter that never joins the next", ["هو", "في", "البيت", "الكبير"], [0.75, 2.2, 2.2])
stays("a small gap, and the others hardly wider", ["بيت", "في", "البيت", "الكبير"], [0.75, 1.5, 1.5])
stays("a number and a sign beside a word", ["رقم", "5", "في", "البيت", "(", "هنا"], [0, 2.5, 2.5, 2.5, 0])
same("a mark over the word that follows", together({ var l = apart([("في", 0), ("\u{64E}", 2.5), ("بيت", 0), ("كبير", 2.5)]); l.letters[1][0].box = l.letters[2][0].box!.insetBy(dx: 2, dy: 0); return l }()).map { $0.split(separator: " ").count }, [3, 3])
for marks in [Marks.right, .astray, .none] { same("a mark alone goes with the word before it, marks \(marks)", together(apart([("بيت", 0), ("\u{64C}", 0), ("كبير", 2.5)], marks)), ["بيت\u{64C} كبير", "بيت\u{64C} كبير"]) }
same("a mark at the beginning", together(apart([("\u{64E}", 0), ("بيت", 0), ("كبير", 2.5)], .none))[0].unicodeScalars.filter { $0 == " " }.count, 1)
same("dots stay with their letters in Get text", ConvertLayout.mended(laid(apart)[2].map { (text: $0.text, at: Double($0.box!.midX)) }), "الهاں,ف")

// MARK: - What Get text knows

extension String { var isBlank: Bool { allSatisfy(\.isWhitespace) } }

/// A page of 600 by 800 points with a corrected line, two lines typed into one box, and a table with a cell that was typed into.
let known = ConvertWords(TextPage(parts: [
    .piece(TextPiece(id: 1, box: TextBox(0.1, 0.1, 0.5, 0.12), text: "Harvest list")),
    .piece(TextPiece(id: 2, box: TextBox(0.1, 0.2, 0.9, 0.24), text: "First line\nsecond line")),
    .table(TextTable(id: 3, box: TextBox(0.1, 0.4, 0.9, 0.5), columns: [0.1, 0.5, 0.9], rows: [0.4, 0.45, 0.5], cells: [
        TextCell(row: 0, column: 0, text: "Apples", at: TextBox(0.1, 0.41, 0.2, 0.43)), TextCell(row: 0, column: 1, text: "12", at: TextBox(0.5, 0.41, 0.54, 0.43)),
        TextCell(row: 1, column: 0, text: "Pears", at: TextBox(0.1, 0.46, 0.19, 0.48)), TextCell(row: 1, column: 1, text: "typed"),
    ])),
], source: .phone), width: 600, height: 800)
same("its words", known.words.map(\.text), ["Harvest list", "First line", "second line", "Apples", "12", "Pears", "typed"])
same("a line's place in points", [known.words[0].left, known.words[0].right, known.words[0].middle, known.words[0].size].map { ($0 * 10).rounded() / 10 }, [60, 300, 88, 12.8])
same("two lines share their box", [known.words[1].middle, known.words[2].middle].map { ($0 * 10).rounded() / 10 }, [168, 184])
same("a typed cell is as large as text, not as its cell", known.words[6].size, 11)
same("nor as wide", known.words[6].right < 340, true)
same("read before means not exact", known.exact, false)
same("the table stays one", ConvertLayout.plain(known).contains("Apples\t12\nPears\ttyped"), true)

// A scan with a stamp on it has a little text of its own.
func said(_ n: Int, _ text: String = "word") -> ConvertWords { ConvertWords(words: (0..<n).map { ConvertWord(text: text, left: Double($0), right: 1, middle: 1, size: 10) }, exact: true) }
same("letters are counted, not signs", said(3, "a-1 é…").count, 9)
same("a stamp is little", [said(5).isLittle, said(49).isLittle, said(50).isLittle], [true, true, false])
same("what was read counts if it says clearly more", said(5).or(said(40)).count, 160)
same("a few more letters are only misread", said(40).or(said(45)).count, 160)
same("nor does it count if nothing was read", said(5).or(said(0)).count, 20)

fonts()

// MARK: - What gets lost

same("a TIFF of a fax", ConvertPages.among([1728, 2200, 1728]), [0, 1, 2])
same("one with a small copy to be shown in lists", ConvertPages.among([4000, 160]), [0])
same("one that can't be read", ConvertPages.among([0, 0]), [])
same("no page is missing", ConvertPages.missing([]), [])
same("one", ConvertPages.missing([6]), ["Page 7 couldn't be read and is missing."])
same("three", ConvertPages.missing([1, 6, 8]), ["Pages 2, 7 and 9 couldn't be read and are missing."])
same("many", ConvertPages.missing(Array(0..<30)), ["30 pages couldn't be read and are missing."])

func lacks(_ rtf: String) -> [String] { ConvertRtf.lacks(Data("{\\rtf1\\ansi\\deff0{\\fonttbl{\\f0 Helvetica;}}\(rtf)\\par}".utf8)) }
same("an RTF of words", lacks("\\f0\\fs24 Some \\'e4 words \\\\pict \\{ \\}"), [])
same("a picture", lacks("Before {\\*\\shppict{\\pict\\pngblip 89504e47}} after"), ["Its pictures aren't in the PDF."])
same("one in bytes, with brackets among them", lacks("{\\pict\\wmetafile8\\bin6 {{\\\\{}{\\header }\\trowd"), ["Its pictures aren't in the PDF.", "Its tables are there as plain text."])
same("the dots of a list", lacks("{\\*\\listpicture{\\pict\\pngblip 89}} One"), [])
same("an empty head", lacks("{\\header \\pard\\plain\\par }Text"), [])
same("a head", lacks("{\\headerl \\pard Our shop\\par}Text"), ["Its headers and footers aren't in the PDF."])
same("a page number", lacks("{\\footer\\qc\\chpgn}Text"), ["Its headers and footers aren't in the PDF."])
same("all of it", lacks("{\\header {\\pict 00}}{\\pict 00}\\trowd\\cellx100 a\\cell\\row"), ["Its pictures, headers and footers aren't in the PDF.", "Its tables are there as plain text."])
same("one that breaks off", [lacks("{\\header"), ConvertRtf.lacks(Data()), ConvertRtf.lacks(Data("\\".utf8)), ConvertRtf.lacks(Data("{\\bin99".utf8))], [[], [], [], []])

// MARK: - What can become what

same("a PDF", ConvertFormat.all(from: "pdf"), [.text, .word, .excel, .slides, .jpg])
same("a picture", ConvertFormat.all(from: "JPG"), [.word, .excel, .text, .slides, .pdf])
for e in ["doc", "docx", "xls", "xlsx", "ppt", "pptx"] { same(e, ConvertFormat.all(from: e), [.pdf, .jpg]) }
for e in ["txt", "rtf"] { same(e, ConvertFormat.all(from: e), [.pdf]) }
for e in ["csv", "html", "xml", "odt", "zip", "mp3", "mp4", "", "bin", "CSV"] { same("nothing: \(e)", ConvertFormat.all(from: e), []) }
same("endings that can become Word", ConvertFormat.endings(.word), Set(DocKind.picture.extensions + ["pdf"]))
same("endings that can become something", ConvertFormat.endings().isDisjoint(with: ["csv", "html", "htm", "xml", "odt", "ods", "odp", "zip", "mp3"]) && ConvertFormat.endings().isSuperset(of: ["pdf", "txt", "rtf", "xls", "heic"]), true)
same("into JPG", ConvertFormat.jpg.sources, [.pdf, .word, .excel, .slides])
same("into Word", ConvertFormat.word.sources, [.pdf, .picture])
same("into PDF", ConvertFormat.pdf.sources, [.picture, .word, .excel, .slides, .text])
same("scans and pictures together", Set(ConvertFormat.all(from: [("pdf", true), ("jpg", false)])), [.pdf, .word, .excel, .text, .slides])
same("not with another PDF", ConvertFormat.all(from: [("pdf", true), ("pdf", false)]), [])
same("nor Word files", ConvertFormat.all(from: [("docx", false), ("docx", false)]), [])
same("one alone", ConvertFormat.all(from: [("pdf", false)]), ConvertFormat.all(from: "pdf"))
same("none", ConvertFormat.all(from: [(ext: String, scanned: Bool)]()), [])

func near(_ what: String, _ got: Double, _ want: Double, _ by: Double = 1, line: Int = #line) { same("\(what) (\(got))", abs(got - want) <= by, true, line: line) }
near("A4 has 200 dots an inch", ConvertScale.jpg(595.28, 841.89), 200 / 72, 0.001)
near("a receipt of 2 metres is a little narrower", 227 * ConvertScale.jpg(227, 5669), 841)
near("a tiny label", ConvertScale.jpg(20, 10), 60, 0.001)
near("a card is large enough to read", 153 * ConvertScale.jpg(243, 153), 1080)
near("a poster fits in the memory", 3370 * ConvertScale.jpg(2384, 3370), 5000, 5)

same("a day isn't an ending", [ConvertNames.split("Rent 12.05.2026").name, ConvertNames.split("Rent 12.05.2026").ext], ["Rent 12.05.2026", ""])
same("an ending is", [ConvertNames.split("Rent 12.05.PDF").name, ConvertNames.split("Rent 12.05.PDF").ext], ["Rent 12.05", "pdf"])
same("nothing but an ending", ConvertNames.split(".pdf").name, "Document")

// MARK: - Slides

same("columns have Excel's names", [0, 25, 26, 51, 52, 701, 702].map(ConvertXlsx.column), ["A", "Z", "AA", "AZ", "BA", "ZZ", "AAA"])
same("A4 is too high for a slide", ConvertPptx.place(595.5, 842.04), .init(x: 3_670_973, y: 0, cx: 4_850_053, cy: 6_858_000))
same("a small picture keeps its size", ConvertPptx.place(100, 50), .init(x: (12_192_000 - 1_270_000) / 2, y: (6_858_000 - 635_000) / 2, cx: 1_270_000, cy: 635_000))
same("a small page of 16:9 fills the slide", ConvertPptx.place(360, 202.5, fills: true), .init(x: 0, y: 0, cx: 12_192_000, cy: 6_858_000))
same("one of 4:3 leaves room at its sides", ConvertPptx.place(360, 270, fills: true), .init(x: 1_524_000, y: 0, cx: 9_144_000, cy: 6_858_000))
same("a large one is made smaller all the same", ConvertPptx.place(595.5, 842.04, fills: true), .init(x: 3_670_973, y: 0, cx: 4_850_053, cy: 6_858_000))

same("escaped, without what XML can't hold", ConvertPackage.esc("a<b> & \"c\"\u{0}\u{8}\u{FFFF}\td😀"), "a&lt;b&gt; &amp; &quot;c&quot;\td😀")

// MARK: - ZIP

same("checksum", ZipWriter.crc32(Data("123456789".utf8)), 0xCBF4_3926)
same("checksum in two parts", ZipWriter.crc32(Data("6789".utf8), ZipWriter.crc32(Data("12345".utf8))), 0xCBF4_3926)
same("checksum of nothing", ZipWriter.crc32(Data()), 0)

let big = Data((0..<700_000).map { UInt8(truncatingIfNeeded: $0 &* 31 >> 3) })
let bigFile = work.appendingPathComponent("big.bin")
try big.write(to: bigFile)
let zipped = out.appendingPathComponent("files.zip")
do {
    var c = DateComponents()
    (c.year, c.month, c.day, c.hour, c.minute, c.second) = (2026, 12, 23, 14, 30, 8)
    let day = Calendar(identifier: .gregorian).date(from: c)
    let zip = try ZipWriter(zipped)
    try zip.add("Zu\u{0308}ge/Fahrplan 😀.txt", Data("Bern 12:04".utf8), date: day)
    try zip.add("/big.bin", file: bigFile)
    try zip.add("stored.bin", file: bigFile, .stored)
    try zip.add("empty.txt", Data())
    try zip.addFolder("Empty folder")
    try zip.close()
    let read = try ZipArchive(url: zipped)
    // It leaves folders out.
    same("names", read.names, ["Z\u{FC}ge/Fahrplan 😀.txt", "big.bin", "stored.bin", "empty.txt"])
    same("one letter for ü", Array(read.names[0].unicodeScalars.prefix(2)), ["Z", "\u{FC}"])
    same("text", read.bytes("Z\u{FC}ge/Fahrplan 😀.txt", limit: 1000), Data("Bern 12:04".utf8))
    same("a file of several pieces", read.bytes("big.bin", limit: 1 << 20) == big, true)
    same("one that isn't packed", [read.bytes("stored.bin", limit: 1 << 20) == big, read.entry("stored.bin")?.method == 0], [true, true])
    same("an empty one", read.bytes("empty.txt", limit: 10)?.count, 0)
}
do {
    struct Stop: Error {}
    let to = work.appendingPathComponent("stopped.zip")
    let zip = try ZipWriter(to)
    var pieces = 0, stopped = false
    do {
        try zip.add("big.bin", file: bigFile) {
            pieces += 1
            if pieces == 2 { throw Stop() }
        }
    } catch is Stop { stopped = true }
    zip.abandon()
    same("stopped between two pieces, nothing is left", [stopped, FileManager.default.fileExists(atPath: to.path)], [true, false])
}
do {
    let zip = try ZipWriter(out.appendingPathComponent("many.zip"))
    for i in 0..<66_000 { try zip.add("\(i).txt", Data("\(i)".utf8), .stored) }
    try zip.close()
}

// MARK: - Whole files

let first = "The club met on a rainy Tuesday in the old library, and most of the members were there. They talked about the summer party, the broken window and the price of the new chairs for a long time."
/// A heading, a paragraph, a list and a table.
let report = made { p in
    p.at(60, 80, "Report of the meeting", 20, bold: true)
    var y = 120.0, x = 60.0
    for w in first.split(separator: " ").map(String.init) {
        let wide = Double(w.count) * 5.5
        if x + wide > 530 { (x, y) = (60, y + 14.3) }
        p.words.append(ConvertWord(text: w, left: x, right: x + wide, middle: y, size: 11))
        x += wide + 3
    }
    y += 40
    p.at(60, y, "Costs", 15, bold: true)
    y += 25
    for line in ["Glass for the window", "Twelve chairs"] {
        p.at(66, y, "•", 11)
        p.at(80, y, line, 11)
        y += 15
    }
    y += 15
    for (i, row) in [["Item", "Number", "Price"], ["Window", "1", "1,250.00"], ["Chair", "12", "49.50"], ["Paint, white", "3", "8.25"]].enumerated() {
        for (c, t) in row.enumerated() { p.at([60, 260, 420][c], y, t, 11, bold: i == 0) }
        y += 18
    }
}
let pages = [report.page(), made { $0.at(60, 80, "The next meeting is in <March> & \"April\".", 11) }.page(), ConvertWords(words: [], exact: true), hebrewTable.page()]
let sizes = ConvertLayout.sizes(pages)
same("sizes", sizes, .init(body: 11, headings: [20, 15]))
try await ConvertDocx.write(pages.map { ConvertLayout.blocks($0, sizes) }, to: out.appendingPathComponent("report.docx"), paper: .a4)
try await ConvertDocx.write([[.line(MarkLine(runs: [MarkRun(text: "On a page of its own, "), MarkRun(text: "wide", italic: true)]))]], to: out.appendingPathComponent("wide.docx"), paper: .init(width: 792, height: 612))
try await ConvertXlsx.write(ConvertSheets.of(pages, locale: Locale(identifier: "en_GB")), to: out.appendingPathComponent("report.xlsx"))
try await ConvertXlsx.write(ConvertSheets.of(texts: [[["Our prices"], ["Tea", "1.234,50 €"], ["Coffee", "12,5 %"], ["Code", "007"]]], locale: Locale(identifier: "en_GB")), to: out.appendingPathComponent("prices.xlsx"))

let book = out.appendingPathComponent("book.xlsx"), sheets = ConvertBook.sheets(book)
same("a workbook's sheets, without the hidden one", sheets.count, 2)
for (i, sheet) in sheets.enumerated() { try ConvertBook.copy(book, as: sheet, to: out.appendingPathComponent("book\(i + 1).xlsx")) }
let strange = out.appendingPathComponent("strange.xlsx")
same("a workbook that calls its main part something else", ConvertBook.sheets(strange).count, 2)
try ConvertBook.copy(strange, as: ConvertBook.sheets(strange)[1], to: work.appendingPathComponent("one.xlsx"))
same("its copy has only that sheet", ConvertBook.sheets(work.appendingPathComponent("one.xlsx")).count, 1)
same("nothing else has sheets", ConvertBook.sheets(out.appendingPathComponent("report.docx")).count, 0)

// Two pictures: one white pixel is enough for a JPEG that programs open.
let jpeg = Data(base64Encoded: "/9j/4AAQSkZJRgABAQEASABIAAD/2wBDAP//////////////////////////////////////////////////////////////////////////////////////wAALCAABAAEBAREA/8QAFAABAAAAAAAAAAAAAAAAAAAACf/EABQQAQAAAAAAAAAAAAAAAAAAAAD/2gAIAQEAAD8AVP/Z")!
try await ConvertPptx.write(to: out.appendingPathComponent("slides.pptx"), slides: 2) { i in ConvertSlide(jpeg: jpeg, width: i == 0 ? 595.5 : 300, height: i == 0 ? 842.04 : 400, fills: i == 0) }

struct Broken: Error {}
do {
    let to = work.appendingPathComponent("broken.pptx")
    var told = false
    do { try await ConvertPptx.write(to: to, slides: 2) { i in if i == 1 { throw Broken() }; return ConvertSlide(jpeg: jpeg, width: 10, height: 10, fills: true) } } catch is Broken { told = true }
    same("a failure leaves no half of a file", [told, FileManager.default.fileExists(atPath: to.path)], [true, false])
}

print("\(passed) passed, \(failed) failed")
exit(failed == 0 ? 0 : 1)
