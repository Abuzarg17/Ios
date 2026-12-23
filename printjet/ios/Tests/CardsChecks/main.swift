import Foundation

// Checks for the ID card tool on the iPhone; run by Tests/run-cards-checks.sh.

var passed = 0, failed = 0

extension String {
    /// As in AI/AskModel.swift, which needs an iPhone.
    var isBlank: Bool { allSatisfy(\.isWhitespace) }
}

func check(_ what: String, _ ok: Bool, line: Int = #line) {
    if ok { passed += 1 } else { failed += 1; print("FAILED line \(line): \(what)") }
}

func same<T: Equatable>(_ what: String, _ got: T, _ want: T, line: Int = #line) { check("\(what): got \(got), want \(want)", got == want, line: line) }

func near(_ what: String, _ got: Double, _ want: Double, _ by: Double = 0.001, line: Int = #line) { check("\(what): got \(got), want \(want)", abs(got - want) <= by, line: line) }

let made = URL(fileURLWithPath: CommandLine.arguments[1], isDirectory: true)

// MARK: - Where cards lie

do {
    let one = IdLayout(.card, .a4, wide: [true]), p = one.places[0]
    near("A4 in dots", one.width * 300, 2481, 0.1)
    near("its height", one.height * 300, 3507, 0.1)
    near("a card in dots", p.width * 300, 1002, 0.1)
    near("its height", p.height * 300, 624, 0.1)
    near("85 mm on a ruler", p.width * 25.4, 84.8, 0.05)
    near("in the middle", p.minX, one.width - p.maxX)
    near("in the middle, up and down", p.minY, one.height - p.maxY)

    let two = IdLayout(.card, .a4, wide: [true, true]).places
    for side in two { near("62.6 mm from the edge", side.minX * 300, 739.5, 0.6) }
    near("the front's top", two[0].minY * 300, 989, 0.5)
    near("the front's end", two[0].maxY * 300, 1613, 0.5)
    near("the back's top", two[1].minY * 300, 1893, 1)
    near("the back's end", two[1].maxY * 300, 2517, 1)
    for paper in [IdPaper.a4, .letter, .legal] {
        let l = IdLayout(.card, paper, wide: [true, true])
        near("the gap is 8 % of the page", l.places[1].minY - l.places[0].maxY, l.height * 0.08)
        near("around its middle", (l.places[1].minY + l.places[0].maxY) / 2, l.height / 2)
    }

    let mixed = IdLayout(.card, .letter, wide: [true, false]).places
    same("each side lies as it was photographed", mixed.map { [$0.width, $0.height].map { ($0 * 1000).rounded() } }, [[3340, 2080], [2080, 3340]])
    near("both in the middle", mixed[0].midX, mixed[1].midX)

    let passport = IdLayout(.passport, .a4, wide: [false]).places[0]
    near("an open passport", passport.width, 4.9)
    near("upright", passport.height, 6.9)
    near("from the left", passport.minX, (8.27 - 4.9) / 2)
    near("lying it still fits", IdLayout(.passport, .a4, wide: [true]).places[0].width, 6.9)

    // On a sheet of A4, with the printer's margins off.
    let sheet = CGSize(width: 595 - 28, height: 842 - 28)
    check("an A4 page with a card is printed at its size", RealSize.prints(CGSize(width: 595, height: 842), in: sheet))
    check("a Legal page too", RealSize.prints(CGSize(width: 612, height: 1009), in: sheet))
    check("and on a sheet lying", RealSize.prints(CGSize(width: 842, height: 595), in: CGSize(width: 814, height: 567)))
    check("a card alone on photo paper", RealSize.prints(CGSize(width: 240, height: 150), in: CGSize(width: 260, height: 400)))
    check("an A3 page isn't cut off", !RealSize.prints(CGSize(width: 842, height: 1191), in: sheet))
    check("an A4 page on photo paper is made to fit", !RealSize.prints(CGSize(width: 595, height: 842), in: CGSize(width: 260, height: 400)))

    let tight = IdLayout(.passport, .letter, wide: [false, false]).places
    near("what doesn't fit gets smaller", tight[0].height, 11 * 0.92 / 2)
    near("and keeps its shape", tight[0].width / tight[0].height, 4.9 / 6.9)
    near("from the top", tight[0].minY, 0)
    near("to the foot", tight[1].maxY, 11)

    same("Original is the card alone", IdLayout(.card, .original, wide: [true]), IdLayout(width: 3.34, height: 2.08, places: [CGRect(x: 0, y: 0, width: 3.34, height: 2.08)]))
    near("also upright", IdLayout(.card, .original, wide: [false]).width, 2.08)
    near("Original keeps the picture's shape", IdLayout(.card, .original, wide: [true], shape: 4 / 3).height, 3.34 * 3 / 4)
    near("upright too", IdLayout(.passport, .original, wide: [false], shape: 0.5).width, 3.45)
    near("on a white page it is the card's", IdLayout(.card, .a4, wide: [true], shape: 4 / 3).places[0].height, 2.08)
    same("the sizes that are offered", IdPaper.allCases.map(\.label), ["Original", "A4", "Letter", "Legal"])
}

// MARK: - Cards, passports and other paper

do {
    func type(_ w: Double, _ h: Double, _ lines: [String], fills: Double = 0.9) -> IdType? {
        IdPapers.type(of: lines.map { OcrLine(text: $0, box: CGRect(x: 0, y: 0, width: fills, height: 0.01), sure: 1) }, size: CGSize(width: w, height: h))
    }
    func seen(_ lines: [String]) -> IdType? { IdPapers.type(in: lines.map { OcrLine(text: $0, box: CGRect(x: 0, y: 0, width: 0.4, height: 0.01), sure: 1) }) }
    // The specimen of ICAO 9303, from the state of Utopia.
    let name = "P<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<", number = "L898902C36UTO7408122F1204159ZE184226B<<<<<10"
    let card = ["I<UTOD231458907<<<<<<<<<<<<<<<", "7408122F1204159UTO<<<<<<<<<<<6"]
    same("a passport", type(1000, 1414, ["PASSPORT", name, number]), .passport)
    same("spaces, and the arrows read as one letter", type(1000, 1414, ["p<UTO ERIKSSON« ANNA<MARIA<<<<<<<<<<<<<<<<<"]), .passport)
    same("the second line is enough", type(1000, 1414, [number]), .passport)
    same("a card", type(1500, 1000, card), .card)
    same("its second line is enough", type(1500, 1000, [card[1]]), .card)
    same("a sheet with the copy of a card", type(2480, 3508, card, fills: 0.36), nil)
    same("also a sheet it fills", type(2480, 3508, card), nil)
    same("a sheet with the copy of a passport", type(2480, 3508, [name], fills: 0.53), nil)
    same("the page with the photo alone", type(1476, 1039, [name]), nil)
    same("a short letter on Legal", type(1000, 1647, ["Dear Sir", "Thank you", "Yours", "Sara"]), nil)
    same("with more around it the lines are enough", seen(card), .card)
    same("for a passport too", seen([name]), .passport)
    same("a card by its shape", type(1586, 1000, ["DRIVING LICENCE", "SPECIMEN", "01.02.1990"]), .card)
    same("upright too", type(1000, 1600, ["MEMBER", "SPECIMEN"]), .card)
    same("nothing on it", type(1586, 1000, []), nil)
    same("a full page of Legal has almost this shape", type(1000, 1647, (0..<40).map { "Line \($0) of a contract" }), nil)
    same("A4", type(1000, 1414, ["Dear Sir", "Yours"]), nil)
    same("a letter about passports", type(1000, 1414, ["PASSPORT OFFICE", "PLEASE BRING YOUR OLD PASSPORT WITH YOU"]), nil)
}

// MARK: - The steps

let front = URL(fileURLWithPath: "/front.jpg"), back = URL(fileURLWithPath: "/back.jpg"), other = URL(fileURLWithPath: "/other.jpg")
let size = CGSize(width: 1670, height: 1040)

func side(_ file: URL, chosen: Bool = false) -> IdSide { IdSide(file: file, size: size, corners: Corners(whole: size), chosen: chosen) }

let settings = UserDefaults(suiteName: "cards-checks-\(UUID().uuidString)")!
func desk(_ type: IdType = .card) -> IdDesk { IdDesk(settings, type: type) }

do {
    let leaning = Corners([CGPoint(x: 700, y: 620), CGPoint(x: 2050, y: 480), CGPoint(x: 2140, y: 1330), CGPoint(x: 760, y: 1460)])
    let photo = CGSize(width: 2800, height: 2100)
    var asked = 0
    same("a scan that is a card is used whole", IdSide.corners(in: size, .card) { asked += 1; return nil }, Corners(whole: size))
    same("and isn't searched", asked, 0)
    same("a card in a photo", IdSide.corners(in: photo, .card) { leaning }, leaning)
    same("a square is no card", IdSide.corners(in: photo, .card) { Corners(whole: CGSize(width: 500, height: 500)) }, Corners(whole: photo))
    check("what a card can be", IdSide.fits(leaning, .card) && !IdSide.fits(Corners(whole: CGSize(width: 500, height: 500)), .card))
    same("nothing found", IdSide.corners(in: photo, .card) { nil }, Corners(whole: photo))
    var s = side(front)
    check("it lies", s.isWide)
    s.turns = 1
    same("turned it stands", s.cut, CGSize(width: 1040, height: 1670))
}

do {
    var d = desk()
    same("one side is first", [d.state.both, d.state.paper == .a4], [false, true])
    d.choose(.card, both: true)
    check("the choice is remembered", desk().state.both)
    var p = desk()
    p.choose(.passport, both: false)
    check("a passport in between doesn't change it", desk().state.both && !p.state.both)

    d.add(side(front))
    same("its frame first", d.state.crop?.at, IdSpot(page: 0, side: 0))
    d.choose(.card, both: false)
    check("no choice once a photo is there", d.state.both)
    d.cropDone()
    check("now the back", d.state.needsBack)
    same("and it is called so", d.state.name(of: IdSpot(page: 0, side: 1)), "Back")
    d.add(side(other))
    same("the back's frame", d.state.crop?.at, IdSpot(page: 0, side: 1))
    d.add(side(back), at: IdSpot(page: 0, side: 1))
    d.cropDone()
    same("the same side again, and the front stays", d.state.pages.map { $0.map(\.file) }, [[front, back]])
    check("nothing is missing", !d.state.needsBack && d.state.crop == nil)

    d.setType(.passport)
    same("a page with two sides stays a card", d.state.type, .card)
    d.setPaper(.legal)
    same("one page", d.state.pages.count, 1)
    d.setPaper(.original)
    same("Original makes two pages", d.state.pages.map { $0.map(\.file) }, [[front], [back]])
    d.undo()
    same("until it is undone", d.state.pages.map(\.count), [2])
    same("with the size", d.state.paper, .legal)
}

do {
    var d = desk()
    d.choose(.card, both: true)
    d.add(side(front))
    d.cropDone()
    d.frontOnly()
    check("the front alone is a page", !d.state.needsBack && d.state.pages.map(\.count) == [1])
    d.setPaper(.original)
    d.addBack()
    check("the back can still come", d.state.needsBack)
    same("two sides need a page", d.state.paper, .a4)
    d.undo()
    let before = d.state
    d.remove(IdSpot(page: 0, side: 0))
    check("without its last side it starts again, on A4", d.state.pages.isEmpty && d.state.both && d.state.paper == .a4)
    d.undo()
    same("and comes back", d.state, before)
}

do {
    var d = desk()
    d.choose(.card, both: false)
    d.add(side(front))
    check("a scan of one side has no frame first", d.state.crop == nil && d.history.isEmpty)
    d.add(side(back))
    same("each photo is a page", d.state.pages.map(\.count), [1, 1])
    d.add(side(other, chosen: true))
    same("a chosen photo isn't cut out yet", d.state.crop?.at, IdSpot(page: 2, side: 0))
    check("leaving would lose it", d.cropUnsaved)
    d.cropCancel()
    same("not wanted", d.state.pages.count, 2)

    let old = d.state.pages
    for _ in 0..<2 { d.add(side(other, chosen: true), at: IdSpot(page: 0, side: 0)) }
    check("in the place of another", d.state.pages.count == 2 && d.state.pages != old)
    d.cropCancel()
    same("however often it was taken", d.state.pages, old)
    d.turn(IdSpot(page: 0, side: 0))
    d.remove(IdSpot(page: 0, side: 0))
    d.undo()
    d.undo()
    same("two steps back", d.state.pages, old)
    check("and no more", d.history.isEmpty)

    d.crop(IdSpot(page: 1, side: 0))
    check("an old frame that wasn't moved can be left", !d.cropUnsaved)
    d.frame(Corners(CGRect(x: 10, y: 10, width: 500, height: 300)))
    check("one that was asks", d.cropUnsaved)
    d.cropCancel()
    same("and stays as it was", d.state.pages, old)
    d.crop(IdSpot(page: 1, side: 0))
    d.frame(Corners(CGRect(x: 10, y: 10, width: 500, height: 300)))
    d.cropDone()
    near("a new frame", d.state.pages[1][0].cut.width, 500)
    d.undo()
    same("can be undone", d.state.pages, old)
    d.add(side(front), at: IdSpot(page: 7, side: 0))
    same("a place that is gone: a new page", d.state.pages.count, 3)
}

do {
    same("a passport starts on A4", IdDesk(UserDefaults(suiteName: "cards-checks-\(UUID().uuidString)")!, type: .passport).state.paper, .a4)
    var d = desk()
    d.add(side(front))
    d.setPaper(.letter)
    same("a card always does", desk().state.paper, .a4)
    same("a passport takes the size chosen last", desk(.passport).state.paper, .letter)
    d.setFilter("greyscale")
    d.setRounded(false)
    same("the next has its own colours", desk().state.filter, "original")
    check("but the same corners", !desk().state.rounded)
    d.setName(" Sara / card ")
    same("the name is safe for a file", d.state.name, "Sara   card")
    d.setName("  ")
    same("without one it is the usual", d.state.name, nil)
    d.open([side(front), side(back)], .card)
    same("two pictures of a card are its sides", d.state.pages.map(\.count), [2])
    d.open([side(front), side(back)], .passport)
    same("passports get a page each", d.state.pages.map(\.count), [1, 1])
}

// MARK: - The PDF

do {
    let jpegs = try ["front", "back"].map { try Data(contentsOf: made.appendingPathComponent($0 + ".jpg")) }
    let texts = [OcrLine(text: "SAMPLE SARA", box: CGRect(x: 0.4, y: 0.3, width: 0.2, height: 0.1), sure: 1), OcrLine(text: "UTOPIA", box: CGRect(x: 0.1, y: 0.1, width: 0.5, height: 0.1), sure: 1)]
    try IdPdf.make([IdLayout(.card, .a4, wide: [true, false])]) { _, s in IdPdf.Placed(jpeg: jpegs[s], text: [texts[s]]) }.write(to: made.appendingPathComponent("both.pdf"))
    try IdPdf.make([true, false].map { IdLayout(.card, .original, wide: [$0]) }) { p, _ in IdPdf.Placed(jpeg: jpegs[p]) }.write(to: made.appendingPathComponent("original.pdf"))
    var stopped = false
    do { _ = try IdPdf.make([IdLayout(.card, .a4, wide: [true])], step: { throw CancellationError() }) { _, _ in IdPdf.Placed(jpeg: jpegs[0]) } } catch is CancellationError { stopped = true }
    check("it can be stopped", stopped)
    var told = false
    do { _ = try IdPdf.make([IdLayout(.card, .a4, wide: [true])]) { _, _ in IdPdf.Placed(jpeg: Data("no picture".utf8)) } } catch is LibraryError { told = true }
    check("a picture that isn't one is told", told)
}

print("\(passed) passed, \(failed) failed")
exit(failed == 0 ? 0 : 1)
