import Foundation

// Checks for the Pages tool on the iPhone; run by Tests/run-pages-checks.sh.

var passed = 0, failed = 0

func check(_ what: String, _ ok: Bool, line: Int = #line) {
    if ok { passed += 1 } else { failed += 1; print("FAILED line \(line): \(what)") }
}

func same<T: Equatable>(_ what: String, _ got: T, _ want: T, line: Int = #line) {
    check("\(what): got \(got), want \(want)", got == want, line: line)
}

func near(_ what: String, _ got: Double?, _ want: Double, _ by: Double = 0.1, line: Int = #line) {
    check("\(what): got \(got.map { "\($0)" } ?? "nothing"), want \(want)", got.map { abs($0 - want) <= by } ?? false, line: line)
}

let keep = ProcessInfo.processInfo.environment["KEEP"].map { URL(fileURLWithPath: $0, isDirectory: true) }
let root = keep ?? FileManager.default.temporaryDirectory.appendingPathComponent("pages-checks-\(UUID().uuidString)", isDirectory: true)
try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
defer { if keep == nil { try? FileManager.default.removeItem(at: root) } }

// MARK: - What the checks work with

let part = PagesPart(file: URL(fileURLWithPath: "/a.pdf"), index: 0, width: 600, height: 800)

func edit(_ ids: Int...) -> PagesEdit {
    PagesEdit(base: part.file, pages: ids.map { id in
        var p = part
        p.index = id - 1
        return PagesPage(id: id, part: p)
    })
}

/// Every letter is half as wide as the letters are high.
let setter = PagesSetter { text, _ in Double(text.count) / 2 }

/// A PDF of pages with these contents, in Helvetica.
func pdf(_ pages: [(content: String, size: PdfSize, more: [String: PdfObject])]) -> PdfRaw {
    let out = PdfRaw()
    let font = out.add(PdfEntry(object: .dict(["Type": .name("Font"), "Subtype": .name("Type1"), "BaseFont": .name("Helvetica"), "Encoding": .name("WinAnsiEncoding")])))
    let tree = out.add(PdfEntry(object: .null))
    let kids = pages.map { page -> PdfObject in
        let content = out.add(out.packed([:], Data(page.content.utf8)))
        let dict: [String: PdfObject] = ["Type": .name("Page"), "Parent": .ref(tree), "MediaBox": PdfBox(x0: 0, y0: 0, x1: page.size.width, y1: page.size.height).object, "Contents": .ref(content), "Resources": .dict(["Font": .dict(["F": .ref(font)])])]
        return .ref(out.add(PdfEntry(object: .dict(dict.merging(page.more) { _, new in new }))))
    }
    out[tree] = PdfEntry(object: .dict(["Type": .name("Pages"), "Kids": .array(kids), "Count": .int(kids.count)]))
    out.trailer["Root"] = .ref(out.add(PdfEntry(object: .dict(["Type": .name("Catalog"), "Pages": .ref(tree)]))))
    return out
}

func text(_ s: String, _ x: Double, _ y: Double, _ size: Double) -> String { "BT /F \(size) Tf \(x) \(y) Td (\(s)) Tj ET\n" }

func file(_ name: String) -> URL { root.appendingPathComponent(name + ".pdf") }

func written(_ pdf: PdfRaw, _ name: String) throws -> URL {
    try pdf.write(to: file(name))
    return file(name)
}

/// Pages of 600 by 800 points as shown, each with a word 100 from its left and its top as it is stored.
func words(_ name: String, _ words: String..., turn: (Int) -> Int = { _ in 0 }) throws -> URL {
    try written(pdf(words.enumerated().map { i, w in (text(w, 100, 700, 40), PdfSize(width: 600, height: 800), turn(i) == 0 ? [:] : ["Rotate": .int(turn(i))]) }), name)
}

var sheets = 0
let press = PagesPress(setter: setter, words: { pages in
    pdf(pages.map { lines, page in
        (lines.map { "\($0.colour.red) \($0.colour.green) \($0.colour.blue) rg " + text($0.text, $0.x, page.height - $0.baseline, $0.size) }.joined(), page, [:])
    })
}, mark: { mark, size in
    pdf([("0.8 g " + mark.places(on: size, PdfSize(width: 100, height: 40)).map { text(mark.text, $0.x, size.height - $0.y, 20) }.joined(), size, [:])])
}, sheet: { sheet in
    sheets += 1
    return PdfPicture(data: PagesPapers.sheet(sheet), isJpeg: false, width: PagesPapers.width, height: PagesPapers.height, parts: 3)
})

/// The document as the tool has it once it is open: numbers and the like are off.
var ids = 100
func opened(_ from: URL, unmark: Bool = false) throws -> PagesEdit {
    let found = try PagesFile.read(PdfRaw(from), unmark: unmark)
    var base = from
    if let bare = found.bare {
        base = from.deletingPathExtension().appendingPathExtension("bare.pdf")
        try bare.write(to: base)
    }
    var out = PagesEdit(base: base, pages: [], numbers: found.numbers, footer: found.footer, mark: found.mark, mixed: found.isMixed)
    out.pages = found.pages.enumerated().map { i, size in
        ids += 1
        return PagesPage(id: ids, part: PagesPart(file: base, index: i, width: size.width, height: size.height), back: found.backs[i])
    }
    return out
}

func saved(_ edit: PagesEdit, _ name: String, isPart: Bool = false) throws -> URL { try written(PagesFile.make(edit, isPart: isPart, press), name) }

/// All that a page draws, with the drawings in it.
func drawn(_ p: PdfRaw, _ dict: [String: PdfObject], _ depth: Int = 0) -> String {
    let own = p.streams(dict).compactMap { p.decoded(p[$0]) }.map { String(decoding: $0, as: UTF8.self) }.joined(separator: "\n")
    return own + inner(p, dict["Resources"], depth)
}

func inner(_ p: PdfRaw, _ resources: PdfObject?, _ depth: Int) -> String {
    guard depth < 5, let objects = resources.map({ p[$0].dict })?["XObject"].map({ p[$0].dict }) else { return "" }
    return objects.keys.sorted().map { key in
        let entry = p[objects[key] ?? .null]
        guard entry.dict["Subtype"]?.name == "Form" else { return "" }
        return "\n<\(key)>\n" + (p.decoded(entry).map { String(decoding: $0, as: UTF8.self) } ?? "") + inner(p, entry.dict["Resources"], depth + 1)
    }.joined()
}

/// The texts on each page of a file, in the order they are drawn.
func texts(_ from: URL) throws -> [[String]] {
    let p = try PdfRaw(from)
    return p.pages().map { page in drawn(p, page.dict).components(separatedBy: "(").dropFirst().compactMap { $0.components(separatedBy: ") Tj").first } }
}

/// Everything in a file, unpacked.
func all(_ from: URL) throws -> String {
    func said(_ object: PdfObject) -> String {
        if let text = object.text { return "(\(text))" }
        if let list = object.array { return list.map(said).joined(separator: " ") }
        return object.dict?.map { "/\($0) \(said($1))" }.joined(separator: " ") ?? "\(object)"
    }
    let p = try PdfRaw(from)
    return p.used().map { p[$0] }.map { entry in said(entry.object) + " " + (p.decoded(entry).map { String(decoding: $0, as: UTF8.self) } ?? "") }.joined(separator: "\n")
}

func shown(_ from: URL) throws -> [PdfPlace] {
    let p = try PdfRaw(from)
    return p.pages().map { p.place($0.dict) }
}

// MARK: - Order

do {
    var e = edit(1, 2, 3, 4, 5)
    e.move([2, 4], to: 0)
    same("chosen pages go together, in their own order", e.pages.map(\.id), [2, 4, 1, 3, 5])
    e.move([1, 5], to: 2)
    same("between two others", e.pages.map(\.id), [2, 4, 1, 5, 3])
    e.move([2], to: 99)
    same("not past the end", e.pages.map(\.id), [4, 1, 5, 3, 2])
    e.move([2], to: -5)
    same("not before the start", e.pages.map(\.id), [2, 4, 1, 5, 3])
    same("so many others stand before them", e.before([5, 1]), 2)
    same("none", e.before([2]), 0)
    e.move([4, 1], to: e.before(4, but: [4, 1]))
    same("dropped after the fourth page, which is one of them", e.pages.map(\.id), [2, 5, 4, 1, 3])
    e.move([5], to: 3)
    same("back", e.pages.map(\.id), [2, 4, 1, 5, 3])
    e.turn([2, 4])
    e.turn([2], 270)
    same("turned", e.pages.map(\.turn), [0, 90, 0, 0, 0])
    e.turn([4], -180)
    same("the other way", e.pages[1].turn, 270)
    same("without", e.without([2, 5]).pages.map(\.id), [4, 1, 3])
    same("only", e.only([2, 5]).pages.map(\.id), [2, 5])
    same("after a page the next one", e.next(to: 4, without: [4]), 1)
    same("after more pages the next that is left", e.next(to: 4, without: [4, 1]), 5)
    same("after the last the one before it", e.next(to: 3, without: [3, 5]), 1)
    same("nothing is left", edit(1).next(to: 1, without: [1]), nil)
    same("those that stand another way", e.changed, [1])
    same("which pages they were", edit(3, 1).order(in: edit(1, 2, 3)), [2, 0])
}

do {
    let e = edit(1, 2, 3, 4, 5)
    same("one page", e.name(for: [2], of: "Trip"), "Trip page 2")
    same("a run", e.name(for: [4, 2, 3], of: "Trip"), "Trip pages 2-4")
    same("some", e.name(for: [1, 4, 5], of: "Trip"), "Trip 3 pages")
    same("all", e.name(for: [1, 2, 3, 4, 5], of: "Trip"), "Trip")
    same("no slash in a name", e.name(for: [1], of: "a/b"), "a b page 1")
    let long = e.name(for: [1], of: String(repeating: "x", count: 400))
    check("not too long, and with its ending: \(long.count)", long.utf8.count <= 200 && long.hasSuffix(" page 1"))
}

// MARK: - Undo

do {
    var h = PagesHistory(edit(1, 2, 3))
    check("nothing to undo", !h.canUndo && !h.canRedo)
    check("a change", h.change { $0.move([3], to: 0) })
    check("no change", !h.change { $0.move([3], to: 0) })
    same("that isn't a step", h.now.pages.map(\.id), [3, 1, 2])
    h.undo()
    same("undone", h.now.pages.map(\.id), [1, 2, 3])
    check("and nothing more", !h.canUndo && h.canRedo)
    h.redo()
    same("done again", h.now.pages.map(\.id), [3, 1, 2])
    h.undo()
    h.change { $0.turn([1]) }
    check("a new change ends Redo", !h.canRedo)
    for size in 60...70 { h.change("numbers") { $0.numbers = PagesNumbers(); $0.numbers?.size = size } }
    h.undo()
    check("a slider being moved is one step", h.now.numbers == nil && h.now.pages[0].turn == 90)
    h.redo()
    same("all of it", h.now.numbers?.size, 70)
    h.change("numbers") { $0.numbers?.size = 100 }
    h.change { $0.numbers = nil }
    h.undo()
    same("taking them off is a step of its own", h.now.numbers?.size, 100)
    h.change("numbers") { $0.numbers?.size = 90 }
    h.pause()
    h.change("numbers") { $0.numbers?.size = 80 }
    h.undo()
    same("as is what follows a pause", h.now.numbers?.size, 90)
}

// MARK: - Sizes and frames

do {
    same("a page that lies gets paper that lies", PagesSize.a4.like(PdfSize(width: 800, height: 600)).height, PagesSize.a4.upright.width)
    near("A4", PagesSize.a4.upright.width, 595.44)
    var p = PagesPage(id: 1, part: part)
    p.turn = 90
    same("turned", p.shown, PdfSize(width: 800, height: 600))
    p.size = .card
    same("on a card that lies", p.shown, PdfSize(width: 3.75 * 72, height: 2.25 * 72))
    p.size = nil
    p.crop = PagesCrop(corners: Corners(CGRect(x: 60, y: 40, width: 240, height: 320)))
    same("cut, then turned", p.shown, PdfSize(width: 320, height: 240))
    p.crop?.flat = PagesPart(file: file("flat"), index: 0, width: 210, height: 300)
    same("the straightened picture", p.shown, PdfSize(width: 300, height: 210))
    same("is what it is made from", p.source.file, file("flat"))

    let tilted = Corners([CGPoint(x: 80, y: 60), CGPoint(x: 330, y: 90), CGPoint(x: 300, y: 340), CGPoint(x: 50, y: 310)])
    check("tilted", !PagesCrop.isStraight(tilted))
    check("as good as straight", PagesCrop.isStraight(Corners([CGPoint(x: 80, y: 60), CGPoint(x: 330, y: 64), CGPoint(x: 332, y: 340), CGPoint(x: 78, y: 338)])))
    check("the whole page", PagesCrop.isWhole(Corners(CGRect(x: 0.5, y: 0, width: 599, height: 799.5)), of: part))
    check("not quite", !PagesCrop.isWhole(Corners(CGRect(x: 0, y: 0, width: 598, height: 800)), of: part))

    let c = Corners(CGRect(x: 10, y: 20, width: 100, height: 200)), size = CGSize(width: 600, height: 800)
    same("a frame turns with its page", c.turned(90, in: size).topLeft, CGPoint(x: 800 - 220, y: 10))
    same("its right side is above then", c.turned(270, in: size).topLeft, CGPoint(x: 20, y: 600 - 110))
    var four = c, at = size
    for _ in 0..<4 {
        four = four.turned(90, in: at)
        at = CGSize(width: at.height, height: at.width)
    }
    same("four times round it is the same", four, c)
    same("two at once", c.turned(180, in: size), c.turned(90, in: size).turned(90, in: CGSize(width: 800, height: 600)))
}

// MARK: - Numbers and footer

let sheet = PdfSize(width: 600, height: 800), line = 64 * 800.0 / 2500 * 1.2

do {
    func number(_ change: (inout PagesNumbers) -> Void = { _ in }, page: Int = 1) -> (PagesLine?, PdfBox?) {
        var n = PagesNumbers()
        change(&n)
        let s = setter.on(page, of: 9, sheet, n, nil)
        return (s.lines.first, s.numbers)
    }
    let (low, frame) = number(), (high, tall) = number { $0.lines = 3; $0.margin = 0.2 }
    same("its place in the document", low?.text, "2")
    near("64 / 2500 of the height", low?.size, 20.48, 0.001)
    near("5 % from the left", low?.x, 30, 0.001)
    near("two lines further in", (low?.baseline ?? 0) - (high?.baseline ?? 0), 2 * line)
    near("by its frame's side", high?.x, 120)
    near("the outer edge stays", tall?.y1, frame?.y1 ?? 0, 0.01)
    near("three lines high", tall?.height, 3 * line)
    near("on the right it ends there", number { $0.side = .right; $0.margin = 0.2 }.0.map { $0.x + $0.width }, 480)
    near("in the middle", number { $0.side = .centre }.0.map { $0.x + $0.width / 2 }, 300)
    near("at the top it goes down", (number { $0.top = true; $0.lines = 3 }.0?.baseline ?? 0) - (number { $0.top = true }.0?.baseline ?? 0), 2 * line)
    same("not on the first page", number({ $0.first = false }, page: 0).0, nil)
    same("the second is 2 all the same", number { $0.first = false; $0.format = .of }.0?.text, "Page 2 of 9")

    var n = PagesNumbers()
    (n.margin, n.lines, n.format, n.side, n.top, n.colour, n.first) = (0.2, 3, .page, .right, true, Argb(0xFFCB160D), false)
    same("kept in the PDF", PagesNote(PagesNote(numbers: n, footer: nil, back: nil).text)?.numbers, n)
    let far = PagesNumbers(note: ["margin": 9, "lines": 99, "size": 1e9, "color": 1e30, "side": "UP"])
    check("nothing outside the page: \(far)", far.margin == 0.3 && far.lines == 4 && far.size == 240 && far.side == .left)
    // As PrintJet for Android writes it.
    let android = PagesNote("{\"numbering\":{\"format\":\"OF\",\"size\":80,\"side\":\"CENTRE\",\"top\":false,\"color\":-3467763,\"first\":true,\"margin\":0.05000000074505806,\"lines\":2},\"footer\":{\"text\":\"Made up\",\"letters\":\"GREAT_VIBES\",\"bold\":true,\"italic\":false,\"size\":64,\"side\":\"RIGHT\",\"color\":-16777216,\"first\":false,\"left\":0.1,\"width\":0.8,\"lines\":2},\"back\":\"#5E9D33\"}")
    same("Android's numbers", android?.numbers.map { "\($0.format) \($0.size) \($0.side) \($0.colour == Argb(0xFFCB160D)) \($0.lines)" }, "of 80 centre true 2")
    same("Android's footer", android?.footer.map { "\($0.text) \($0.letters.font) \($0.letters.bold) \($0.side) \($0.first) \($0.lines)" }, "Made up GREAT_VIBES true right false 2")
    near("its frame", android?.footer?.right, 0.9, 0.0001)
    same("Android's paper", android?.back, .plain(Argb(0xFF5E9D33)))
    check("a colour is written as Android does", PagesNote(numbers: n, footer: nil, back: nil).text.contains("\"color\":-3467763"))
    same("a note that is none", PagesNote("{"), nil)
    for s in PagesSheet.allCases { same("a paper's name", PagesBack(note: PagesBack.sheet(s).note), .sheet(s)) }
    same("no paper", PagesBack(note: "#12"), nil)
    same("their names", PagesSheet.allCases.map(\.title), ["Book", "Vintage", "Paper", "Beige", "Watercolour", "Pink"])
}

func footer(_ text: String, _ change: (inout PagesFooter) -> Void = { _ in }) -> PagesFooter {
    var f = PagesFooter()
    f.text = text
    change(&f)
    return f
}

do {
    let long = footer("one two three four five six seven eight nine ten eleven twelve thirteen fourteen") { $0.size = 100; $0.frame(left: 0.3, right: 0.7); $0.lines = 4 }
    let alone = setter.on(1, of: 9, sheet, nil, long)
    same("as many lines as its frame has", alone.lines.count, 4)
    check("it says that there is more", alone.isCut && alone.lines.last?.text.hasSuffix("…") == true)
    check("within its frame", alone.lines.allSatisfy { $0.x >= 0.3 * 600 - 0.1 && $0.x + $0.width <= 0.7 * 600 + 0.1 })
    let both = setter.on(1, of: 9, sheet, PagesNumbers(), footer("Short")).lines
    check("above the number", both[1].baseline < both[0].baseline - both[0].size)
    var right = PagesNumbers()
    right.side = .right
    let apart = setter.on(1, of: 9, sheet, right, footer("Short")).lines
    near("beside it, where there is room", apart[0].baseline, apart[1].baseline, 0.01)
    for n in 1...4 {
        for f in 1...4 {
            var numbers = PagesNumbers()
            numbers.lines = n
            let lines = setter.on(1, of: 9, sheet, numbers, footer("Short") { $0.lines = f }).lines
            check("\(n) and \(f) lines: never on each other", abs(lines[0].baseline - lines[1].baseline) >= lines[0].size)
        }
    }
    func first(_ lines: Int) -> (Double, Double) {
        let s = setter.on(1, of: 9, sheet, nil, footer("Short") { $0.lines = lines })
        return ((s.lines.first?.baseline ?? 0) - (s.footer?.y0 ?? 0), s.footer?.y0 ?? 0)
    }
    check("a higher frame", first(3).1 < first(1).1)
    near("takes the text along with its upper edge", first(3).0, first(1).0, 0.01)
    let hidden = setter.on(0, of: 9, sheet, nil, footer("Short") { $0.first = false })
    check("not on the first page, but its frame is there", hidden.lines.isEmpty && hidden.footer != nil)
    same("only spaces are no footer", setter.on(0, of: 9, sheet, nil, footer("  \n ")), PagesStamps())
    same("in the middle", setter.on(1, of: 9, sheet, nil, footer("Short") { $0.side = .centre }).lines.first.map { ($0.x + $0.width / 2).rounded() }, 300)

    var f = PagesFooter()
    f.frame(left: 0.6, right: 0.4)
    near("at most 30 % from the edge", f.left, 0.3, 0)
    near("and at least 30 % wide", f.width, 0.4, 0.001)
    let whole = footer("Zeile “eins”\nzwei") { $0.letters = PagesLetters(font: "CAVEAT", bold: true, italic: true); $0.lines = 2; $0.side = .right }
    same("kept in the PDF", PagesNote(PagesNote(numbers: nil, footer: whole, back: .sheet(.pink)).text), PagesNote(numbers: nil, footer: whole, back: .sheet(.pink)))
    same("not endless", PagesFooter(note: footer(String(repeating: "a", count: 9999)).note).text.count, 2000)
    same("grows with its text", setter.lines(footer("a\nb\nc"), on: sheet), 3)
}

do {
    func wrap(_ s: String, _ most: Int, _ fits: Int) -> String {
        let w = PagesSetter.wrap(s, most: most) { min($0.count, fits) }
        return w.lines.joined(separator: "|") + (w.isCut ? " +" : "")
    }
    same("a long word is broken", wrap("abcdefg h", 4, 3), "abc|def|g h")
    same("empty lines stay", wrap("a\n\nb", 4, 3), "a||b")
    same("not within a character", wrap("a😀", 4, 1), "a|😀")
    same("spaces are one", wrap("  a \t  b  ", 4, 9), "a b")
    same("at a space", wrap("one two three", 4, 8), "one two|three")
    same("a space at the end of a line", wrap("one two", 4, 3), "one|two")
    same("cut", wrap("one two three", 1, 8), "one two… +")
    same("nothing fits", wrap("ab", 4, 0), "a|b")
    let start = Date()
    for i in 0..<20 { _ = setter.on(i, of: 20, sheet, nil, footer(String(repeating: "words and ", count: 20_000)) { $0.lines = 4 }) }
    let seconds = Date().timeIntervalSince(start)
    check("a very long footer takes \(seconds) s", seconds < 5)
}

do {
    let mark = PagesMark(note: "{\"text\":\"COPY\",\"face\":\"SANS\",\"color\":-10526872,\"size\":1e9,\"opacity\":-3,\"spacing\":0,\"all\":true}")
    same("a watermark stays within what the tool offers", mark.map { [$0.size, $0.opacity, $0.spacing] }, [144, 0.05, 5])
    same("written and read again", mark.flatMap { PagesMark(note: $0.note) }, mark)
    same("one that says nothing", PagesMark(note: "{\"text\":\" \"}"), nil)
    let places = mark?.places(on: sheet, PdfSize(width: 200, height: 60)) ?? []
    check("all over the page: \(places.count)", places.count > 20 && places.contains { $0.x < 100 && $0.y < 100 } && places.contains { $0.x > 500 && $0.y > 700 })
}

// MARK: - Papers

do {
    let sheets = PagesSheet.allCases.map(PagesPapers.sheet)
    check("a sheet is as large as it says", sheets.allSatisfy { $0.count == 620 * 877 * 3 })
    same("and each is another", Set(sheets).count, 6)
    // Beige: about its own colour.
    let beige = [UInt8](sheets[3]), mean = (0..<3).map { c in stride(from: c, to: beige.count, by: 3).reduce(0) { $0 + Int(beige[$1]) } / (beige.count / 3) }
    check("beige is beige: \(mean)", zip(mean, [0xEE, 0xDF, 0xC4]).allSatisfy { abs($0 - $1) < 6 })
    let at = PagesPapers.cover(sheet)
    check("it covers the page: \(at)", at.x0 <= 0 && at.y0 <= 0 && at.x1 >= 600 && at.y1 >= 800 && abs(at.width / at.height - 620.0 / 877) < 0.001)
    var dots: [UInt8] = [255, 255, 255, 255, 231, 231, 231, 255, 228, 228, 228, 255, 0, 0, 0, 255]
    dots.withUnsafeMutableBytes { PagesPapers.replaceWhite($0, across: 4, down: 1, row: 16, with: .plain(Argb(0xFF5E9D33))) }
    same("only what is bright becomes paper", dots, [0x5E, 0x9D, 0x33, 255, 0x5E, 0x9D, 0x33, 255, 228, 228, 228, 255, 0, 0, 0, 255])
}

// MARK: - Files

do {
    let from = try words("order", "alpha", "bravo", "charlie", "delta")
    var e = try opened(from)
    same("nothing to take off", e.base, from)
    let (a, b, c, d) = (e.pages[0], e.pages[1], e.pages[2], e.pages[3])
    var turned = b
    turned.turn = 90
    e.pages = [d, turned, a, c, b.again(99)]
    let out = try saved(e, "order-new")
    same("a new order", try texts(out), [["delta"], ["bravo"], ["alpha"], ["charlie"], ["bravo"]])
    same("turned", try shown(out).map(\.turn), [0, 90, 0, 0, 0])
    e.pages = [c, a]
    let less = try saved(e, "order-less")
    check("what is left out is gone", try !all(less).contains("bravo"))
    let gone = try PdfRaw(less).pages().count
    same("two pages", gone, 2)
}

do {
    let e = try opened(words("ways", "a", "b", "c", "d") { $0 * 90 })
    same("as shown", e.pages.map { Int($0.part.width) }, [600, 800, 600, 800])
    var n = e
    n.numbers = PagesNumbers()
    n.numbers?.format = .of
    n.numbers?.side = .right
    n.numbers?.colour = Argb(0xFFCB160D)
    let out = try saved(n, "numbers")
    same("a number on each", try texts(out).map { $0.last }, (1...4).map { "Page \($0) of 4" })
    // Where it stands, whatever way the page is stored: the drawing is put on the page as shown.
    let p = try PdfRaw(out)
    for (i, page) in p.pages().enumerated() {
        let place = p.place(page.dict), shown = place.shown
        let stamp = page.dict["Resources"].map { p[$0].dict }?["XObject"].map { p[$0].dict }?["PJStamp"].map { p[$0] }
        same("page \(i): drawn for the page as shown", stamp.flatMap { p.box($0.dict["BBox"]) }, PdfBox(x0: 0, y0: 0, x1: shown.width, y1: shown.height))
        check("page \(i): and put there", drawn(p, page.dict).contains("q \(place.fromShown.words) /PJStamp Do Q"))
    }
}

do {
    var first = try opened(words("again", "alpha", "bravo", "charlie"))
    first.numbers = PagesNumbers()
    first.numbers?.format = .of
    first.numbers?.side = .centre
    first.footer = footer("Made by us") { $0.letters.bold = true; $0.first = false }
    let one = try saved(first, "again-1")
    same("numbers and footer", try texts(one), [["alpha", "Page 1 of 3"], ["bravo", "Page 2 of 3", "Made by us"], ["charlie", "Page 3 of 3", "Made by us"]])
    let again = try opened(one)
    same("the numbers are known", again.numbers, first.numbers)
    same("the footer is known", again.footer, first.footer)
    same("the copy to work on has none", try texts(again.base), [["alpha"], ["bravo"], ["charlie"]])
    var second = again
    second.pages = [again.pages[2], again.pages[0]]
    let two = try saved(second, "again-2")
    same("right after a change", try texts(two), [["charlie", "Page 1 of 2"], ["alpha", "Page 2 of 2", "Made by us"]])
    let part = try written(PdfBinder.take([1], from: PdfRaw(two)), "again-part")
    let split = try opened(part)
    same("also after Split has written the page anew", split.numbers?.format, .of)
    var bare = split
    (bare.numbers, bare.footer) = (nil, nil)
    let none = try saved(bare, "again-none")
    same("nothing is left on it", try texts(none), [["alpha"]])
    check("and nothing in it", try !all(none).contains("PJStamp") && !all(none).contains("PrintJetPages"))
}

do {
    let e = try opened(words("sizes", "a", "b"))
    var n = e
    n.pages[0].size = .legal
    n.pages[1].size = .legal
    n.pages[1].fit = true
    var card = e.pages[0].again(7)
    (card.size, card.turn) = (.card, 90)
    n.pages.append(card)
    let out = try saved(n, "sizes-new"), legal = PagesSize.legal.upright
    let places = try shown(out)
    near("the paper", places[0].shown.height, legal.height)
    near("turned, it lies", places[2].shown.width, 3.75 * 72)
    let p = try PdfRaw(out), k = legal.width / 600
    func matrix(_ page: Int) -> [Double] {
        let form = p.pages()[page].dict["Resources"].map { p[$0].dict }?["XObject"].map { p[$0].dict }?["PJPage"].map { p[$0].dict }
        return p.list(form?["Matrix"]).compactMap(\.number)
    }
    near("stretched up", matrix(0)[3], legal.height / 800, 0.001)
    near("or keeping its shape", matrix(1)[3], k, 0.001)
    near("in the middle", matrix(1)[5], (legal.height - 800 * k) / 2, 0.01)
    let crop = Corners(CGRect(x: 60, y: 40, width: 240, height: 320))
    var cut = try opened(words("cut", "a", "b") { $0 * 90 })
    for i in 0...1 { (cut.pages[i].crop, cut.pages[i].turn) = (PagesCrop(corners: crop), 90) }
    same("the part of each page that stays, in its own points", try shown(saved(cut, "cut-new")), [PdfPlace(box: PdfBox(x0: 60, y0: 440, x1: 300, y1: 760), turn: 90), PdfPlace(box: PdfBox(x0: 40, y0: 60, x1: 360, y1: 300), turn: 180)])
}

do {
    var e = try opened(words("papers", "alpha", "bravo", "charlie"))
    e.pages[0].back = .sheet(.vintage)
    e.pages[1].back = .plain(Argb(0xFF5E9D33))
    e.numbers = PagesNumbers()
    let out = try saved(e, "papers-new")
    let p = try PdfRaw(out), page = p.pages()[0].dict
    let behind = page["Resources"].map { p[$0].dict }?["XObject"].map { p[$0].dict }?["PJBack"].map { p[$0].dict } ?? [:]
    let state = behind["Resources"].map { p[$0].dict }?["ExtGState"].map { p[$0].dict }?["S"].map { p[$0].dict } ?? [:], mask = state["SMask"].map { p[$0].dict } ?? [:]
    same("the page is its mask", mask["S"]?.name, "Luminosity")
    let content = mask["G"].flatMap { p.decoded(p[$0]) }.map { String(decoding: $0, as: UTF8.self) } ?? ""
    check("white, and then the page in its own colours", content.hasPrefix("q 1 1 1 rg 0 0 600 800 re f Q") && content.contains("(alpha) Tj"))
    let again = try opened(out)
    same("the papers are known", again.pages.map(\.back), [.sheet(.vintage), .plain(Argb(0xFF5E9D33)), nil])
    var off = again
    for i in off.pages.indices { off.pages[i].back = nil }
    off.numbers = nil
    check("they come off again", try !all(saved(off, "papers-off")).contains("PJBack"))
    sheets = 0
    var many = again
    many.pages = (1...20).map { again.pages[0].again($0) }
    _ = try saved(many, "papers-many")
    same("the picture of a paper is in the PDF once", sheets, 1)
}

let copy = "{\"text\":\"COPY\",\"face\":\"SANS\",\"color\":-10526872,\"size\":48,\"opacity\":0.25,\"spacing\":40,\"all\":true}"

/// With a watermark on these pages, or on all.
func marked(_ name: String, _ text: String, only: Set<Int>? = nil, _ pages: String...) throws -> URL {
    let from = try PdfRaw(words(name + "-plain", pages[0], pages[1])), new = try PdfBinder.join([from])
    guard let mark = PagesMark(note: copy.replacingOccurrences(of: "COPY", with: text).replacingOccurrences(of: "true", with: "\(only == nil)")) else { fatalError() }
    for (i, page) in new.pages().map(\.number).enumerated() where only?.contains(i) ?? true { try new.draw(new.drawing(of: press.mark(mark, sheet), watermark: mark.note), over: page) }
    return try written(new, name)
}

func marks(_ from: URL) throws -> [[String]] {
    let p = try PdfBinder.join([PdfRaw(from)])
    return p.pages().map { p.watermarks(on: $0.number).compactMap(PagesMark.init).map(\.text) }
}

do {
    let e = try opened(marked("marked", "COPY", "alpha", "bravo"))
    same("the document's watermark", e.mark?.text, "COPY")
    let blank = try written(PagesFile.page(PagesSize.a4.upright), "blank")
    var more = e
    more.pages += try opened(blank).pages
    same("an added page gets it", try marks(saved(more, "marked-more")), [["COPY"], ["COPY"], ["COPY"]])
    let other = try opened(marked("other", "DRAFT", "xray", "yankee"))
    more = e
    more.pages += other.pages
    same("in place of its own", try marks(saved(more, "marked-one")), Array(repeating: ["COPY"], count: 4))
    var plain = try opened(words("unmarked", "alpha"))
    plain.pages += other.pages
    same("none, as the document", try marks(saved(plain, "marked-none")), [[], [], []])
    var some = try opened(marked("some", "COPY", only: [0], "alpha", "bravo"))
    check("only on some pages", some.mark == nil && some.mixed)
    some.pages += other.pages
    same("the document has no one look", try marks(saved(some, "marked-some")), [["COPY"], [], ["DRAFT"], ["DRAFT"]])
    same("off, to be shown without it", try marks(opened(file("other"), unmark: true).base), [[], []])

    // On another paper a page's drawings are written beside those it gets here: none may take the other's place.
    var all = e
    for i in all.pages.indices { (all.pages[i].size, all.pages[i].back) = (.legal, .sheet(.vintage)) }
    all.numbers = PagesNumbers()
    all.numbers?.format = .of
    all.numbers?.side = .right
    all.footer = footer("Made up")
    let out = try saved(all, "everything")
    func own(_ from: URL) throws -> [[String]] { try texts(from).map { $0.filter { $0 != "COPY" } } }
    let content = [["alpha", "Page 1 of 2", "Made up"], ["bravo", "Page 2 of 2", "Made up"]]
    same("paper size, numbers, footer, background and watermark", try own(out).map { $0.sorted() }, content.map { $0.sorted() })
    let p = try PdfRaw(out), names = p.pages()[0].dict["Resources"].map { p[$0].dict }?["XObject"].map { p[$0].dict.keys.sorted() }
    same("each has its own drawing", names, ["PJBack", "PJPage", "PJStamp"])
    let again = try opened(out)
    same("everything comes off", try own(again.base), [["alpha"], ["bravo"]])
    same("the watermark is known inside the page on its paper", again.mark?.text, "COPY")
    var twice = again
    for i in twice.pages.indices { twice.pages[i].size = .a4 }
    let last = try saved(twice, "everything-twice")
    same("once more", try own(last).map { $0.sorted() }, content.map { $0.sorted() })
    same("one watermark", try marks(last), [["COPY"], ["COPY"]])
}

do {
    // A document with a chapter for each page, a description and an attachment.
    let p = try PdfRaw(words("chapters", "alpha", "secret", "charlie")), pages = p.pages().map(\.number)
    let top = p.add(PdfEntry(object: .null)), marks = pages.map { _ in p.add(PdfEntry(object: .null)) }
    for (i, m) in marks.enumerated() {
        var dict: [String: PdfObject] = ["Title": .text("About \(["alpha", "secret", "charlie"][i])"), "Parent": .ref(top), "Dest": .array([.ref(pages[i]), .name("Fit")])]
        if i > 0 { dict["Prev"] = .ref(marks[i - 1]) }
        if i < 2 { dict["Next"] = .ref(marks[i + 1]) }
        p[m] = PdfEntry(object: .dict(dict))
    }
    p[top] = PdfEntry(object: .dict(["First": .ref(marks[0]), "Last": .ref(marks[2]), "Count": .int(3)]))
    let root = p.trailer["Root"]?.ref ?? 0
    p[root].dict["Outlines"] = .ref(top)
    p[root].dict["Names"] = .dict(["EmbeddedFiles": .dict(["Names": .array([.text("a.txt"), .dict(["Type": .name("Filespec"), "F": .text("attached secret")])])])])
    p.trailer["Info"] = .ref(p.add(PdfEntry(object: .dict(["Title": .text("All about secret"), "Author": .text("A made-up author")]))))
    var e = try opened(written(p, "chapters-in"))
    e.numbers = PagesNumbers()
    e.numbers?.format = .of
    for i in e.pages.indices { (e.pages[i].back, e.pages[i].size) = (.plain(Argb(0xFF5E9D33)), .a5) }
    let sources = PagesFile.Sources(), groups: [Set<Int>] = [[e.pages[2].id, e.pages[0].id], [e.pages[2].id]]
    let parts = try groups.enumerated().map { i, g in try written(PagesFile.make(e.only(g), isPart: true, from: sources, press), "chapters-part\(i)") }
    same("each counts anew", try parts.map(texts), [[["alpha", "Page 1 of 2"], ["charlie", "Page 2 of 2"]], [["charlie", "Page 1 of 1"]]])
    for part in parts {
        let told = try all(part), new = try PdfRaw(part)
        check("tells nothing about the others", !told.contains("secret") && !told.contains("author"))
        check("no chapters, attachments or description", new.root["Outlines"] == nil && new.root["Names"] == nil && new.trailer["Info"] == nil)
        near("on its paper", new.place(new.pages()[0].dict).shown.width, PagesSize.a5.upright.width)
    }
    let whole = try all(saved(e, "chapters-whole"))
    check("the document itself keeps them", whole.contains("A made-up author") && whole.contains("attached secret"))
    var less = e
    less.pages.remove(at: 1)
    let left = try PdfRaw(saved(less, "chapters-less")), outline = left.root["Outlines"].map { left[$0].dict } ?? [:]
    same("no chapter for a page left out", outline["First"].flatMap { left[$0].dict["Next"] }.flatMap { left[$0].dict["Title"]?.text }, "About charlie")
}

do {
    // Another app wrote one page anew, with its number in it: no page may have lost its own by then.
    var e = try opened(words("half", "alpha", "bravo", "charlie"))
    e.numbers = PagesNumbers()
    let p = try PdfRaw(saved(e, "half-in")), n = p.pages()[1].number
    let content = String(decoding: p.content(p[n].dict) ?? Data(), as: UTF8.self).components(separatedBy: "\n").filter { !$0.hasPrefix("%PrintJet") }.joined(separator: "\n")
    p[n].dict["Contents"] = .ref(p.add(p.packed([:], Data(content.utf8))))
    let half = try written(p, "half-changed"), again = try opened(half)
    check("numbers that can't all come off stay", again.numbers == nil && again.base == half)
    same("on all pages", try texts(half), [["alpha", "1"], ["bravo", "2"], ["charlie", "3"]])
}

do {
    // PDFKit writes PDFs with a password, and may leave out what it doesn't know of a page.
    var e = try opened(words("left-out", "alpha", "bravo"))
    e.numbers = PagesNumbers()
    e.footer = footer("Größe \"A\"\n漢字 %PrintJet end")
    e.pages[1].back = .plain(Argb(0xFF5E9D33))
    let whole = try saved(e, "left-out-in")
    for asOne in [false, true] {
        let p = try PdfRaw(whole)
        for page in p.pages() {
            p[page.number].dict["PrintJetPages"] = nil
            if asOne { p[page.number].dict["Contents"] = .ref(p.add(p.packed([:], p.content(page.dict)!))) }
        }
        let again = try opened(written(p, "left-out-\(asOne)"))
        same("the note is found where the drawings are\(asOne ? ", also if all of a page is one text" : "")", [again.numbers?.note, again.footer?.note], [e.numbers?.note, e.footer?.note])
        same("the paper, too", again.pages.map(\.back), e.pages.map(\.back))
        check("and all of it comes off", try !all(again.base).contains("PJStamp") && !all(again.base).contains("漢字"))
        same("so new numbers don't lie over old ones", try texts(saved(again, "left-out-new-\(asOne)")).map(\.count), try texts(whole).map(\.count))
    }
}

do {
    let p = try PdfRaw(words("odd", "alpha", "bravo", "charlie")), pages = p.pages().map(\.number)
    p[pages[1]].dict["Type"] = nil
    p[pages[0]].dict["CropBox"] = .array([.int(0), .int(0), .int(0), .int(0)])
    var e = try opened(written(p, "odd-in"))
    same("a page that doesn't say it is one counts, and an empty crop box is none", e.pages.map { Int($0.part.width) }, [600, 600, 600])
    e.pages = [e.pages[1], e.pages[0]]
    e.numbers = PagesNumbers()
    same("they are written", try texts(saved(e, "odd-new")), [["bravo", "1"], ["alpha", "2"]])
}

do {
    let e = try opened(words("base", "alpha"))
    let picture = PdfPicture(data: Data(repeating: 200, count: 40 * 20 * 3), isJpeg: false, width: 40, height: 20, parts: 3)
    let size = PagesFile.size(for: PdfSize(width: 4000, height: 2000))
    near("a picture that lies fits on paper that lies", size.width, 11.69 * 72)
    near("in its own shape", size.height, size.width / 2)
    let upright = PagesFile.size(for: PdfSize(width: 2000, height: 4000))
    let turned = try opened(written(PagesFile.page(upright, picture, turn: 90), "picture"))
    same("a picture that has to be turned", turned.pages[0].shown, upright)
    var all = e
    all.pages += turned.pages
    var plan = turned.pages[0].again(5000)
    plan.crop = PagesCrop(corners: Corners(CGRect(x: 0, y: 0, width: 100, height: 50)))
    all.pages.append(plan)
    let places = try shown(saved(all, "picture-added"))
    same("added, and cut", places.map { [Int($0.shown.width), Int($0.shown.height)] }, [[600, 800], [Int(upright.width), Int(upright.height)], [100, 50]])
}

do {
    /// Where the texts of a page stand, from its left lower corner as stored, and how large 1 is there: what is drawn is followed as readers do it.
    func stand(_ p: PdfRaw, _ page: [String: PdfObject]) -> [String: [Double]] {
        var out: [String: [Double]] = [:]
        func draw(_ content: Data, _ resources: PdfObject?, _ start: PdfMatrix) {
            var r = PdfReader(content), now = start, kept: [PdfMatrix] = [], given: [PdfObject] = [], at = (x: 0.0, y: 0.0)
            while let next = r.next() {
                guard case .word(let word) = next else {
                    given.append(next)
                    continue
                }
                let n = given.compactMap(\.number)
                switch word {
                case "q": kept.append(now)
                case "Q": if let last = kept.popLast() { now = last }
                case "cm": now = PdfMatrix(a: n[0], b: n[1], c: n[2], d: n[3], x: n[4], y: n[5]).then(now)
                case "Td": at = (n[0], n[1])
                case "Tj": if let said = given.last?.text { let there = now(at.x, at.y); out[said] = [there.x, there.y, abs(now.a) + abs(now.b)].map { ($0 * 10).rounded() / 10 } }
                case "Do":
                    let form = p[(p[p[resources ?? .null].dict["XObject"] ?? .null].dict)[given.last?.name ?? ""] ?? .null], m = p.list(form.dict["Matrix"]).compactMap(\.number)
                    if form.dict["Subtype"]?.name == "Form" { draw(p.decoded(form)!, form.dict["Resources"], (m.count == 6 ? PdfMatrix(a: m[0], b: m[1], c: m[2], d: m[3], x: m[4], y: m[5]) : PdfMatrix()).then(now)) }
                default: break
                }
                given = []
            }
        }
        draw(p.content(page)!, page["Resources"], PdfMatrix())
        return out
    }
    // Some programs leave "q" open, others have one "Q" too many; the last page is as it should be.
    let contents = ["0.5 0 0 0.5 100 100 cm q q ", "Q Q 0.5 0 0 0.5 100 100 cm Q ", "q 0.5 0 0 0.5 100 100 cm (Q) Tj ", "q 0.5 0 0 0.5 100 100 cm "].enumerated().map { i, start in start + text("alpha", 0, 600, 40) + (i == 3 ? "Q" : "") }
    let from = try written(pdf(contents.map { ($0, PdfSize(width: 600, height: 800), [:]) }), "uneven")
    for (what, turn, size, back) in [("a footer", 0, nil, nil), ("turned", 90, nil, nil), ("on other paper", 0, .a5, nil), ("with paper behind", 0, nil, .plain(Argb(0xFFFFEECC)))] as [(String, Int, PagesSize?, PagesBack?)] {
        var e = try opened(from)
        e.footer = footer("Footer")
        e.pages = e.pages.map { page in
            var p = page
            (p.turn, p.size, p.back) = (turn, size, back)
            return p
        }
        let p = try PdfRaw(saved(e, "uneven-\(what)")), pages = p.pages().map { stand(p, $0.dict) }
        same("\(what): the page is where it was", pages.map { $0["alpha"] }, Array(repeating: pages[3]["alpha"], count: 4))
        same("\(what): what is put on it stands as on an even page", pages.map { $0["Footer"] }, Array(repeating: pages[3]["Footer"], count: 4))
        check("\(what): and is there, in its own size", pages[3]["Footer"]?[2] == 1)
    }
    var bare = try opened(file("uneven-a footer"))
    bare.footer = nil
    same("it comes off again", try PdfRaw(saved(bare, "uneven-bare")).pages().count, 4)
    check("without a trace", try !all(file("uneven-bare")).contains("Footer"))
    let new = try PdfBinder.bind([PdfRaw(from)], (0..<4).map { PagePlan(page: $0) }, .first), look = new.add(new.packed(["Subtype": .name("Form"), "Resources": .dict([:])], Data(text("DRAFT", 50, 60, 20).utf8)))
    for page in new.pages() { new.draw(look, over: page.number) }
    same("a watermark, too", new.pages().map { stand(new, $0.dict)["DRAFT"] }, Array(repeating: [50, 60, 1], count: 4))
}

do {
    let p = pdf((0..<300).map { (text("page\($0)", 100, 700, 40), sheet, [:]) })
    var e = try opened(written(p, "many"))
    e.pages.reverse()
    e.numbers = PagesNumbers()
    e.footer = footer("Footer")
    let start = Date(), out = try saved(e, "many-new"), seconds = Date().timeIntervalSince(start)
    same("300 pages", try PdfRaw(out).pages().count, 300)
    check("take \(seconds) s", seconds < 30)
    var steps = 0
    struct Enough: Error {}
    do {
        _ = try PagesFile.make(e, press) {
            steps += 1
            if steps == 400 { throw Enough() }
        }
        check("it can be stopped", false)
    } catch { check("it can be stopped", error is Enough) }
    e.footer?.lines = 1
    e.numbers = nil
    let same300 = try PdfRaw(saved(e, "many-footer")), stamps = Set(same300.pages().compactMap { same300[$0.dict["Resources"] ?? .null].dict["XObject"].flatMap { same300[$0].dict["PJStamp"]?.ref } })
    same("the same footer is there once", stamps.count, 1)
}

do {
    func part(_ kind: UInt8, _ words: String) -> [UInt8] { [0xFF, kind, 0, UInt8(words.utf8.count + 2)] + words.utf8 }
    let picture = part(0xDB, "tables") + part(0xC0, "size") + part(0xDA, "scan") + [1, 0xFF, 0, 0xFF, 0xE1, 0, 9, 0xFF, 0xD9]
    let whole = Data([0xFF, 0xD8] + part(0xE0, "JFIF") + part(0xE1, "Exif: where it was taken") + part(0xE2, "colours") + part(0xED, "Photoshop") + picture)
    same("a photo tells no place", PagesFile.bare(whole), Data([0xFF, 0xD8] + part(0xE0, "JFIF") + part(0xE2, "colours") + picture))
    same("nothing else changes", PagesFile.bare(Data([0xFF, 0xD8] + picture)), Data([0xFF, 0xD8] + picture))
    same("cut off", PagesFile.bare(whole.prefix(20)), nil)
    same("no JPEG", PagesFile.bare(Data("PNG and more".utf8)), nil)
}

// MARK: - What was read from receipts goes where its page goes

do {
    let folder = root.appendingPathComponent("receipts", isDirectory: true)
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    // A file here is the names of its pages; in small letters if there is a receipt on them.
    func words(_ file: URL) -> [String] { ((try? String(contentsOf: file, encoding: .utf8)) ?? "").split(separator: " ").map(String.init) }
    let library = LibraryStore(dir: folder.appendingPathComponent("library")) { words($0).count }
    func file(_ words: [String]) throws -> URL {
        let file = folder.appendingPathComponent(UUID().uuidString + ".pdf")
        try Data(words.joined(separator: " ").utf8).write(to: file)
        return file
    }
    func list(_ doc: Doc) -> URL { library.side(of: doc).appendingPathComponent(LibraryStore.receipts) }
    func keep(_ words: String...) throws -> Doc {
        let doc = try library.add([NewDoc(try file(words))])[0]
        let pages = words.enumerated().filter { $1 == $1.lowercased() }.map { ["page": $0, "receipt": ["merchant": $1]] as [String: Any] }
        try library.beside(doc) { _ in try JSONSerialization.data(withJSONObject: ["pages": pages]).write(to: list(doc)) }
        return doc
    }
    /// The names in the data, at the places of their pages; "-" for a page without data.
    func data(_ doc: Doc) -> [String] {
        let all = (try? JSONSerialization.jsonObject(with: Data(contentsOf: list(doc)))) as? [String: Any]
        var out = Array(repeating: "-", count: library.tree[doc.id]!.pages)
        for p in all?["pages"] as? [[String: Any]] ?? [] { out[p["page"] as! Int] = (p["receipt"] as? [String: String])?["merchant"] ?? "?" }
        return out
    }
    /// The document open in the tool: the pages of [doc], as its file has them.
    func open(_ doc: Doc, _ first: Int) -> PagesEdit {
        let base = URL(fileURLWithPath: "/\(doc.id).pdf")
        return PagesEdit(base: base, pages: (0..<doc.pages).map { PagesPage(id: first + $0, part: PagesPart(file: base, index: $0, width: 600, height: 800)) })
    }
    /// Replaces [doc] by [new], whose pages may come from [others] too, as Save does.
    func save(_ doc: Doc, _ was: PagesEdit, _ new: PagesEdit, _ words: [String], _ others: [(Doc, PagesEdit)] = []) throws {
        var origins = PagesOrigins()
        origins.add(doc, new.order(in: was))
        for (other, there) in others { origins.add(other, new.places(in: there.base)) }
        let now = try library.replace(doc.id, with: try file(words), pages: origins[doc.id])!
        try origins.follow(to: now, in: library)
    }

    var doc = try keep("a", "B", "c", "d"), was = open(doc, 1), new = was
    same("as it was", data(doc), ["a", "-", "c", "d"])
    new.move([1], to: 3)
    try save(doc, was, new, ["B", "c", "d", "a"])
    same("reordered", data(doc), ["-", "c", "d", "a"])
    (was, new) = (new, new.without([3]))
    try save(doc, was, new, ["B", "d", "a"])
    same("one page removed", data(doc), ["-", "d", "a"])
    was = new
    new.pages.insert(new.pages[2].again(9), at: 0)
    try save(doc, was, new, ["a", "B", "d", "a"])
    same("a page twice", data(doc), ["a", "-", "d", "a"])
    // The two have data of their own from now on.
    try Data(#"{"pages":[{"page":0,"receipt":{"merchant":"corrected"}},{"page":2,"receipt":{"merchant":"d"}},{"page":3,"receipt":{"merchant":"a"}}]}"#.utf8).write(to: list(doc))
    was = new
    new.move([9], to: 3)
    try save(doc, was, new, ["B", "d", "a", "a"])
    same("each copy keeps its own", data(doc), ["-", "d", "a", "corrected"])

    doc = try keep("a", "B", "c")
    let other = try keep("X", "y", "z"), there = open(other, 11), outside = PagesPage(id: 20, part: part)
    (was, new) = (open(doc, 1), open(doc, 1))
    new.pages = [there.pages[2], new.pages[2], outside, new.pages[0], there.pages[0]]
    try save(doc, was, new, ["z", "c", "OUT", "a", "X"], [(other, there)])
    same("pages from elsewhere bring their own", data(doc), ["z", "c", "-", "a", "-"])
    same("which stay where they were too", data(other), ["-", "y", "z"])

    doc = try keep("a", "B", "c")
    (was, new) = (open(doc, 1), open(doc, 1))
    var again = open(doc, 31)
    again = PagesEdit(base: URL(fileURLWithPath: "/again.pdf"), pages: again.pages.map { p in
        var part = p.part
        part.file = URL(fileURLWithPath: "/again.pdf")
        return PagesPage(id: p.id, part: part)
    })
    new.pages = [again.pages[2], again.pages[0]] + new.pages
    try save(doc, was, new, ["c", "a", "a", "B", "c"], [(doc, again)])
    same("added to itself", data(doc), ["c", "a", "a", "-", "c"])

    // Sent to another document, after its own pages, and split off.
    doc = try keep("a", "B", "c")
    let edit = open(doc, 1), target = try keep("t", "U")
    func origins(_ edit: PagesEdit) -> PagesOrigins {
        var out = PagesOrigins()
        out.add(doc, edit.order(in: was))
        return out
    }
    was = edit
    let now = try library.replace(target.id, with: try file(["t", "U", "B", "c"]), pages: [0, 1])!
    try origins(edit.only([2, 3])).follow(to: now, at: 2, in: library)
    same("sent to another one", data(target), ["t", "-", "-", "c"])
    for (group, want) in [([1, 2], ["a", "-"]), ([2], ["-"]), ([3], ["c"])] as [(Set<Int>, [String])] {
        let part = try library.add([NewDoc(try file(want))])[0]
        try origins(edit.only(group)).follow(to: part, in: library)
        same("split off \(group.sorted())", data(part), want)
        same("no list without a receipt", FileManager.default.fileExists(atPath: list(part).path), want != ["-"])
    }
    same("the document keeps its own", data(doc), ["a", "-", "c"])
}

// MARK: - What a document loses, and moves that stop half-way

do {
    same("an ordinary PDF loses nothing", PagesLosses().asked, nil)
    same("nor is anything asked before a move", PagesLosses().said(of: "Letter"), [])
    let keep = " Save it as a new file to keep both."
    same("signed", PagesLosses(isSigned: true).asked, "Its digital signature is lost." + keep)
    same("only limits", PagesLosses(isLimited: true).asked, "What its owner has forbidden is allowed in the new file." + keep)
    same("a password", PagesLosses(hadPassword: true).asked, "The new file opens without a password." + keep)
    same("Edit PDF and attachments", PagesLosses(isEdited: true, hasFiles: true).asked, "The files attached to it are left out. What was added with Edit PDF can't be changed any more." + keep)
    let all = PagesLosses(isScan: true, isEdited: true, isSigned: true, hasFiles: true, hadPassword: true, isLimited: true).said(of: "Letter")
    same("before a move all of it is said", all.count, 6)
    check("of the document it is about", all.allSatisfy { $0.contains("“Letter”") })
}

do {
    let folder = root.appendingPathComponent("half", isDirectory: true)
    defer { try? FileManager.default.removeItem(at: folder) }
    let library = LibraryStore(dir: folder.appendingPathComponent("library")) { _ in 1 }
    func doc(_ name: String) throws -> Doc {
        let file = folder.appendingPathComponent(name + ".pdf")
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        try Data(name.utf8).write(to: file)
        return try library.add([NewDoc(file)])[0]
    }
    func said(_ so: String, _ work: () throws -> Void) -> String? { do { try PagesHalf.finish(so, work); return nil } catch { return (error as? LibraryError)?.errorDescription ?? "\(error)" } }
    let from = try doc("Letter"), to = try doc("Taxes"), new = folder.appendingPathComponent("new.pdf"), so = PagesHalf.moved(to: "Taxes", from: "Letter")
    try Data("both".utf8).write(to: new)
    _ = try library.replace(to.id, with: new)
    same("a move that is done says nothing", said(so) { _ = try library.replace(from.id, with: new) }, nil)
    let gone = said(so) { _ = try library.replace(from.id, with: folder.appendingPathComponent("no.pdf")) }
    same("one that stops half-way says where the pages are", gone, "The file couldn't be kept. The iPhone may be full. The pages are in “Taxes” now, but still in “Letter”, too. To finish, delete them here and save.")
    same("they are there", try String(contentsOf: library.file(of: to), encoding: .utf8), "both")
    same("and the other document is as it was", try String(contentsOf: library.file(of: from), encoding: .utf8), "both")
    same("a reason that is known is told", said(PagesHalf.split(["A", "B"], from: "Letter")) { throw LibraryError("“Letter” is gone.") }, "“Letter” is gone. The 2 new documents are in My files now, but “Letter” is still there, too.")
    same("one new document", PagesHalf.split(["A"], from: nil), "“A” is in My files now, but without what was read from receipts.")
}

print("\(passed) passed, \(failed) failed")
exit(failed == 0 ? 0 : 1)
