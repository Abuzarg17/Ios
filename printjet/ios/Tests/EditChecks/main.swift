import Foundation

// Checks for Edit PDF on the iPhone; run by Tests/run-edit-checks.sh.

var passed = 0, failed = 0

func check(_ what: String, _ ok: Bool, line: Int = #line) {
    if ok { passed += 1 } else { failed += 1; print("FAILED line \(line): \(what)") }
}

func same<T: Equatable>(_ what: String, _ got: T, _ want: T, line: Int = #line) { check("\(what): got \(got), want \(want)", got == want, line: line) }

func near(_ what: String, _ got: CGFloat, _ want: CGFloat, _ by: CGFloat = 0.01, line: Int = #line) { check("\(what): got \(got), want \(want)", abs(got - want) <= by, line: line) }

func near(_ what: String, _ got: CGPoint, _ want: CGPoint, line: Int = #line) { check("\(what): got \(got), want \(want)", got.far(want) < 0.01, line: line) }

func p(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: x, y: y) }

let red = Argb(0xFFFF_0000), green = Argb(0xFF00_FF00)

// MARK: - Objects

func objects() {
    let page = CGSize(width: 600, height: 800), box = EditShape(kind: .rectangle, fill: red)
    func item(_ id: Int, _ x: CGFloat, _ y: CGFloat, _ w: CGFloat = 100, _ h: CGFloat = 50, _ look: EditLook? = nil, angle: CGFloat = 0) -> EditItem { EditItem(id: id, page: 0, x: x, y: y, w: w, h: h, look: look ?? .shape(box), angle: angle) }
    let photo = EditLook.photo(EditPhoto(file: URL(fileURLWithPath: "/a.jpg"), width: 2, height: 1))

    near("the middle stays on the page", item(1, 300, 300).moved(p(900, -900), page).middle, p(600, 0))
    near("placed, all of it is on the page", item(1, 600, 0).movedIn(page).middle, p(550, 25))
    near("if there is room", item(1, 100, 0, 900).movedIn(page).middle, p(300, 25))

    let was = item(1, 300, 300), large = was.pulled(.bottomRight, p(100, 50), page)
    near("pulled at a corner, wider", large.w, 200)
    near("and higher", large.h, 100)
    near("the corner across stays", large.corners[0], was.corners[0])
    var free = was, shape = box
    shape.ratio = false
    free.look = .shape(shape)
    let pulled = free.pulled(.bottomRight, p(100, 0), page)
    near("a free shape gets what the finger gives it", pulled.w, 200)
    near("and no more", pulled.h, 50)
    let turned = item(1, 300, 300, angle: 90), along = turned.pulled(.bottomRight, p(-50, 100), page)
    near("turned, it is pulled along its own sides", along.w, 200)
    near("its corner stays too", along.corners[0], turned.corners[0])
    near("never too small to hold", was.pulled(.bottomRight, p(-500, -500), page).h, EditItem.least)
    near("almost level is level", item(1, 0, 0).turnedTo(94.9).angle, 90)
    near("but not quite so near", item(1, 0, 0).turnedTo(95.1).angle, 95.1)
    near("from below, too", item(1, 0, 0).turnedTo(-4.9).angle, 0)

    let pair = [item(1, 100, 100), item(2, 300, 200, angle: 90)], left = pair.aligned(.left), middle = pair.aligned(.middle)
    near("lined up on the left", left[0].bounds.minX, 50)
    near("a turned one by its outer edge", left[1].bounds.minX, 50)
    near("it is 50 wide", left[1].x, 75)
    near("on the middle", middle[0].y, middle[1].y)
    near("of the frame around both", middle[0].y, (75 + 250) / 2)

    let s = EditSnap(CGRect(x: 4, y: 100, width: 100, height: 50), page, [CGRect(x: 200, y: 153, width: 100, height: 47)], reach: 5)
    near("edges snap", s.by, p(-4, 3))
    same("to the page", s.across, 0)
    same("and to others", s.down, 153)
    let none = EditSnap(CGRect(x: 6, y: 100, width: 98, height: 50), page, [], reach: 5)
    same("not from afar", none, EditSnap())

    let a = item(1, 100, 100), far = item(2, 500, 700), b = item(3, 120, 110), marks = EditMarks(items: [a, far, b])
    check("nothing is below the lowest", !marks.canShift(a, up: false))
    check("what touches nothing stays", !marks.canShift(far, up: true))
    check("two that overlap change places", marks.canShift(a, up: true))
    same("forward", marks.shift(a, up: true).items.map(\.id), [2, 3, 1])
    same("back", marks.shift(b, up: false).items.map(\.id), [3, 1, 2])

    let line = EditStroke(points: [p(100, 100), p(200, 150)], width: 20, colour: red), d = EditStroke.drawing(7, 2, [line], covers: true)
    same("a drawing is cut to its strokes", d.bounds, CGRect(x: 90, y: 90, width: 120, height: 70))
    near("which are in its own coordinates", d.look.drawing!.strokes[0].points[0], p(10, 10))
    var twice = d
    (twice.x, twice.y, twice.w, twice.h) = (300, 300, 240, 140)
    var rub = line
    (rub.points, rub.width) = ([twice.corners[0].plus(p(20, 20))], 40)
    rub = rub.within(twice, twice.look.drawing!)
    near("the rubber lands where it was seen", rub.points[0], p(10, 10))
    near("as thick as it was seen", rub.width, 20)
    check("a finger on the line", d.isAt(p(150, 125), 1))
    check("beside the line", !d.isAt(p(200, 100), 1))

    let all = [item(1, 100, 100), item(2, 300, 200, 100, 50, .words(EditWords(text: "Two", letters: EditLetters(size: 20))))], both = all.sized(2, about: p(50, 75), page)
    near("several grow together", both[0].middle, p(150, 125))
    near("and apart", both[1].middle, p(550, 325))
    near("wider", both[0].w, 200)
    near("letters, too", both[1].look.words!.letters.size, 40)
    check("never too small to hold, any of them", all.sized(0.001, about: .zero, page).allSatisfy { min($0.w, $0.h) >= EditItem.least - 0.01 })
    let round = all.turned(90, about: p(100, 100))
    near("they turn together", round[1].middle, p(0, 300))
    same("nearly a quarter turn is one, for all of them", all.turned(86, about: p(100, 100)), round)
    same("less isn't", all.turned(84, about: p(100, 100)).map(\.angle), [84, 84])

    for look in [photo, .mark(EditMark(kind: .cross, colour: red)), .drawing(EditDrawing(strokes: [], width: 2, height: 1, covers: false))] {
        let i = item(1, 300, 300, 100, 50, look)
        for hold in i.holds { near("\(look.kind) keeps its shape at \(hold)", i.pulled(hold, p(30, 30), page).w / i.pulled(hold, p(30, 30), page).h, 2) }
    }
    check("a blurred part turns", item(1, 0, 0, 100, 50, .blur).turns)
    near("a flat line has no blot", EditShape(kind: .line, line: 30).border(40, 1), 0.5)
    near("nor an oval", EditShape(kind: .oval, line: 30).border(40, 10), 9)
    same("thinned", EditStroke(points: [p(0, 0), p(0.2, 0), p(1, 0), p(1.1, 0)], width: 1, colour: red).thinned(0.5).points, [p(0, 0), p(1, 0), p(1.1, 0)])

    let looks: [EditLook] = [
        .words(EditWords(text: "Grüße\n你好", letters: EditLetters(font: .officeSerif, bold: true, size: 21, colour: Argb(0x8012_3456)), back: .white, align: .end, fixed: true)),
        .words(EditWords(text: "Two parts").changed(4..<9) { EditLetters(font: $0.font, bold: true, colour: Argb(7)) }), .words(EditWords().on(20_000, .long)),
        .photo(EditPhoto(file: URL(fileURLWithPath: "/pictures/a.jpg"), width: 30, height: 20, opacity: 0.5, clear: true, flipX: true, crop: Corners(CGRect(x: 0, y: 0, width: 1, height: 0.5)))),
        .drawing(EditDrawing(strokes: [line, EditStroke(points: [p(1, 2)], width: 5, colour: Argb(0), erase: true)], width: 10, height: 12, covers: false)), .shape(EditShape(kind: .wave, edge: red, line: 3, ratio: false)),
        .mark(EditMark(kind: .cross, colour: red)), .signed(EditSigned(file: URL(fileURLWithPath: "/pictures/s.png"), width: 40, height: 10, own: .black, colour: red)), .patch(.white), .blur,
    ]
    for look in looks {
        let i = item(1, 10.5, 20.25, 30, 40, look, angle: 45)
        same("\(look.kind) comes back from its file", try? JSONDecoder().decode(EditItem.self, from: JSONEncoder().encode(i)), i)
    }
    same("a date is written", EditWords().on(20_000, .short).text.filter(\.isNumber).isEmpty, false)

    // The outlines stay in their box, with room for the border.
    for kind in EditShapeKind.allCases {
        let points = kind.outline(100, 60, inset: 5).steps.flatMap { step -> [CGPoint] in
            switch step {
            case .move(let a), .line(let a): [a]
            case .curve(_, _, let a): [a]
            case .close: []
            }
        }
        check("\(kind) stays in its box", points.allSatisfy { CGRect(x: 4.99, y: 4.99, width: 90.02, height: 50.02).contains($0) })
        same("\(kind) is closed if it has an inside", kind.outline(100, 60, inset: 5).steps.contains(.close), kind.isFilled)
    }
}

// MARK: - Letters

func letters() {
    let plain = EditWords(text: "Pay by Friday")
    func bold(_ l: EditLetters) -> EditLetters { EditLetters(font: l.font, bold: true, italic: l.italic, size: l.size, colour: l.colour) }
    func span(_ from: Int, _ to: Int) -> EditSpan { EditSpan(from: from, to: to, letters: bold(EditLetters())) }
    let some = plain.changed(7..<13, bold)
    same("only the marked part changes", some.spans, [span(7, 13)])
    check("the rest stays", !some.letters.bold)
    same("two looks", some.looks().count, 2)
    same("before the cursor", some.looks(13..<13).map(\.bold), [true])
    let all = some.changed(0..<7, bold)
    check("all of it: one text again", all.spans.isEmpty && all.letters.bold)
    let large = some.changed {
        var new = $0
        new.size = 30
        return new
    }
    same("with nothing marked, the parts keep what is their own", large.looks().map(\.bold), [false, true])
    same("larger, both", large.looks().map(\.size), [30, 30])
    near("scaled", large.scaled(2).spans[0].letters.size, 60)
    same("typed before a part", some.retyped("Pay all by Friday").spans, [span(11, 17)])
    same("typed behind it", some.retyped("Pay by Fridayyyy").spans, [span(7, 16)])
    check("the part is gone", some.retyped("Pay by ").spans.isEmpty && some.retyped("").spans.isEmpty)
    same("in its place", some.retyped("Pay by 12").spans, [span(7, 9)])
    let sign = EditWords(text: "a😀").changed(0..<2, bold)
    same("a sign isn't cut in two", sign.looks(), [bold(EditLetters())])

    let lines = EditWords(text: "Milk\nBread\nTea").changed(5..<10, bold), list = lines.listed(true)
    same("a list", list.words.text, "• Milk\n• Bread\n• Tea")
    check("is one", list.words.isList())
    same("the cursor goes along", list.moved(5), 9)
    same("so does the bold part", list.words.spans, [span(7, 14)])
    same("and back", list.words.listed(false).words, lines)
    same("only the marked line", lines.listed(true, 6..<8).words.text, "Milk\n• Bread\nTea")
    func next(_ old: String, _ new: String, _ at: Int) -> [String]? { EditWords.nextInList(old, new, at).map { [$0.text, "\($0.cursor)"] } }
    same("a new line goes on with the list", next("• Milk", "• Milk\n", 7), ["• Milk\n• ", "9"])
    same("nothing on the line: the list ends", next("• Milk\n• ", "• Milk\n• \n", 10), ["• Milk\n", "7"])
    same("no list", next("Milk", "Milk\n", 5), nil)
    same("deleted", next("• Milk\n", "• Milk", 6), nil)
    same("in the middle of a line", next("• Milk", "• Mi\nlk", 5), ["• Mi\n• lk", "7"])
    same("before the dot", next("• Milk", "\n• Milk", 1), nil)

    func seen(_ s: String) -> String { String(s.reversed()) }
    same("Hebrew", seen("שלום עולם").asRead, "שלום עולם")
    same("with a number", ("12 " + seen("חדר")).asRead, "חדר 12")
    same("Latin", "Total 12".asRead, "Total 12")
    same("brackets", ("(" + seen("שלום") + ")").asRead, "(שלום)")
    same("Arabic", seen("مرحبا").asRead, "مرحبا")
    same("a word in a Latin line", ("Room " + seen("חדר") + " is free").asRead, "Room חדר is free")
    check("which way", "12 שלום".runsLeft && !"Total שלום".runsLeft)

    for (name, font) in [("ABCDEF+HelveticaNeue-Roman", PageFont.sans), ("Frutiger-Roman", .sans), ("FranklinGothic-Book", .sans), ("TimesNewRomanPSMT", .serif), ("NimbusRomNo9L-Regu", .serif), ("CMBX10", .serif), ("CMTI10", .serif), ("BookAntiqua", .serif), ("CourierNewPSMT", .mono)] { same(name, PageFont.like(name), font) }
    same("by what it says of itself", [PageFont.like("F1", serif: true), .like("F1")], [.serif, .sans])

    // Saved texts.
    let put = EditWords(text: "by !").with("Robin", at: 3..<3)
    same("saved texts go in at the cursor", put.words.text, "by Robin!")
    same("which then stands behind", put.cursor, 8)
    same("or in the place of what is marked", EditWords(text: "by me").with("Robin", at: 3..<5).words.text, "by Robin")
    var t = EditTemplates()
    same("always there", t.all.map(\.name), ["Name", "Address", "Institution", "Position", "Email"])
    t.save(t.all[0], name: "Other", value: "Robin")
    t.save(nil, name: "  Club ", value: "Chess")
    t.save(nil, name: "   ", value: "Nothing")
    let file = FileManager.default.temporaryDirectory.appendingPathComponent("edit-\(UUID().uuidString)/texts.json")
    try? t.write(to: file)
    defer { try? FileManager.default.removeItem(at: file.deletingLastPathComponent()) }
    same("kept", EditTemplates(file).all.filter { !$0.value.isEmpty }, [EditTemplate(name: "Name", value: "Robin", general: true), EditTemplate(name: "Club", value: "Chess")])
    t.delete(t.all[0])
    t.delete(t.all[5])
    same("only own ones go", t.all.count, 5)
}

// MARK: - The desk

/// Every letter is half as wide as it is high, and lines are broken anywhere.
func ruler() -> EditRuler {
    func wide(_ w: EditWords) -> CGFloat { w.text.split(separator: "\n", omittingEmptySubsequences: false).map { CGFloat($0.count) * w.letters.size / 2 }.max() ?? 0 }
    return EditRuler(box: { w, width, most in
        let inside = (width ?? min(wide(w) + 1 + 2 * EditRuler.pad, most)) - 2 * EditRuler.pad
        let each = max(1, Int(inside / (w.letters.size / 2)))
        let lines = w.text.split(separator: "\n", omittingEmptySubsequences: false).reduce(0) { $0 + max(1, ($1.count + each - 1) / each) }
        return CGSize(width: inside + 2 * EditRuler.pad, height: CGFloat(lines) * w.letters.size * 1.2 + 2 * EditRuler.pad)
    }, wide: wide, shows: { d in
        // What is rubbed out here is a straight line, from one end to where the rubber stopped.
        let ink = d.strokes.filter { !$0.erase }.flatMap(\.points).map(\.x), rub = d.strokes.filter(\.erase).flatMap(\.points).map(\.x)
        return !((rub.min() ?? .infinity) <= ink.min()! && (rub.max() ?? -.infinity) >= ink.max()!)
    })
}

func desk() {
    let small = CGSize(width: 400, height: 600)
    func open(_ pages: Int = 1) -> EditDesk { EditDesk(ruler(), sizes: Array(repeating: small, count: pages)) }
    func shape(_ d: inout EditDesk, _ kind: EditShapeKind, _ x: CGFloat, _ y: CGFloat) {
        d.place(.shape(d.prefs.shape(kind)), with: .shapes)
        d.put(p(x, y))
    }
    func type(_ d: inout EditDesk, _ text: String, _ x: CGFloat, _ y: CGFloat) {
        d.choose(.text)
        d.put(p(x, y))
        d.change { .words($0.words!.retyped(text)) }
        d.finish()
    }

    do {
        var d = open(2)
        shape(&d, .oval, 200, 200)
        let first = d.marks, held = d.marks.items
        for x in 1...9 { d.move(held, p(CGFloat(x) * 5, 0)) }
        d.done()
        near("a finger that moves", d.one!.x, 245)
        d.undo()
        same("is one step", d.marks, first)
        check("which can come back", d.canRedo)
        d.redo()
        near("and does", d.marks.items[0].x, 245)
        d.undo()
        shape(&d, .star, 100, 100)
        check("something new ends redo", !d.canRedo)
        d.turn(to: 1)
        d.undo()
        same("undo goes to the page where something changes", d.page, 0)
        same("one is left", d.marks.items.count, 1)
        d.undo()
        check("back at the start", !d.canUndo && !d.unsaved)
        for i in 0..<130 { shape(&d, .oval, CGFloat(i), 100) }
        var steps = 0
        while d.canUndo { d.undo(); steps += 1 }
        same("a hundred steps", steps, 100)
    }
    do {
        var d = open()
        shape(&d, .oval, 200, 200)
        d.openPanel(.options)
        func line(_ v: CGFloat) { d.change { var s = $0.shape!; s.line = v; return .shape(s) } }
        line(4)
        d.done()
        d.undo()
        near("undo takes the option back", d.one!.look.shape!.line, 10)
        same("and leaves the options open", d.panel, .options)
        d.redo()
        near("redo, too", d.one!.look.shape!.line, 4)
        same("with them open", d.panel, .options)
        d.undo()
        d.undo()
        check("nothing is left to change", d.marks.isEmpty && d.panel == nil)
    }
    do {
        var d = open()
        d.choose(.text)
        d.put(p(200, 200))
        d.move([d.one!], p(50, 0))
        d.done()
        d.change { .words($0.words!.retyped("Robin")) }
        d.finish()
        same("typed", d.marks.items[0].look.words?.text, "Robin")
        d.undo()
        check("a text is no step before it is typed", d.marks.isEmpty && !d.canUndo)
        d.choose(.text)
        d.put(p(200, 200))
        d.stop()
        check("left empty, it is gone", d.marks.isEmpty && !d.unsaved && !d.canUndo)
        d.choose(.text)
        d.put(p(200, 200))
        d.undo()
        check("undo closes an empty one", d.marks.isEmpty && !d.canUndo && d.panel == nil)
    }
    do {
        // The page's own text.
        var d = open()
        let own = EditItem(id: 0, page: 0, x: 100, y: 100, w: 80, h: 20, look: .words(EditWords(text: "Hello there")))
        d.take(own, from: [[3]])
        d.done()
        d.finish()
        check("only opened, it stays the page's", d.marks.isEmpty && !d.unsaved)
        d.take(own, from: [[3]])
        for c in [red, .black] {
            d.change { .words($0.words!.changed { var l = $0; l.colour = c; return l }) }
            d.done()
        }
        d.finish()
        same("a colour that is taken back stays taken back", d.marks.items[0].look.words?.letters.colour, .black)
        d.undo()
        same("a step before", d.marks.items[0].look.words?.letters.colour, red)
        d.undo()
        check("the page's own again", d.marks.isEmpty)
        d.take(own, from: [], paper: EditItem(id: 0, page: 0, x: 100, y: 100, w: 80, h: 20, look: .patch(.white)))
        let paper = d.marks.items[0]
        d.select([paper.id])
        check("choosing what has gone chooses nothing", d.selected.isEmpty && d.marks.isEmpty)
        d.align(.left)
        check("and changes nothing", !d.unsaved)
        d.takeAway(0, [[3], [5]])
        same("taken out", d.marks.gone, [0: [[3], [5]]])
        d.undo()
        check("and back", d.marks.isEmpty)
        d.take(EditItem(id: 0, page: 0, x: 100, y: 100, w: 80, h: 20, look: .photo(EditPhoto(file: URL(fileURLWithPath: "/a"), width: 4, height: 1))), from: [[1]])
        same("a picture opens its options", d.panel, .options)
        d.stop()
        check("and stays the page's as well", d.marks.isEmpty && !d.unsaved)
    }
    do {
        var d = open(3)
        shape(&d, .rectangle, 200, 200)
        let one = d.one!
        near("98 x 34, 1.3 times, on a page 400 wide", one.h, 34 * 1.3 * 400 / 360)
        near("a new shape keeps its proportions", one.w, one.h)
        d.duplicate()
        near("a copy lies beside it", d.one!.middle, one.middle.plus(p(one.h * 0.15, one.h * 0.15)))
        same("on top", d.one?.id, d.marks.items.last?.id)
        d.delete()
        d.place(.words(d.prefs.today), with: .forms)
        d.put(p(100, 500))
        d.onAllPages()
        same("on all pages", d.marks.items.filter { $0.look.words != nil }.map(\.page), [0, 1, 2])
        same("at the same place", Set(d.marks.items.filter { $0.look.words != nil }.map(\.middle.x)).count, 1)
        d.undo()
        same("all copies are one step", d.marks.items.filter { $0.look.words != nil }.count, 1)
        d.redo()
        let date = d.marks.items.first { $0.look.words != nil }!
        d.select([date.id])
        d.move([date], p(50, 0))
        d.done()
        d.onAllPages()
        same("again: they take the place of the first copies", d.marks.items.filter { $0.look.words != nil }.count, 3)
        check("where it is now", d.marks.items.filter { $0.look.words != nil }.allSatisfy { abs($0.x - date.x - 50) < 0.01 })
        d.select([date.id])
        d.duplicate()
        same("a duplicate is one of its own", d.one?.set, nil)
        d.place(.mark(EditMark(kind: .dot, colour: red)), with: .forms)
        d.put(p(50, 50))
        near("a mark", d.marks.items.last!.w, 16)
        d.put(p(80, 50))
        check("a form has many boxes to tick", d.placing != nil && d.marks.items.filter { $0.look.kind == .mark }.count == 2)
    }
    do {
        var d = EditDesk(ruler(), sizes: [CGSize(width: 600, height: 800), CGSize(width: 300, height: 300), CGSize(width: 3000, height: 4000)])
        type(&d, "A line that takes most of the width of its page, from left to right", 300, 400)
        d.select([d.marks.items[0].id])
        d.onAllPages()
        let (first, little, large) = (d.marks.items[0], d.marks.items[1], d.marks.items[2])
        check("on a smaller page a copy fits", little.w <= 300 && little.bounds.minX >= -0.01)
        near("in one line", little.h, little.look.words!.letters.size * 1.2 + 4)
        near("as large for its page on a large one", large.look.words!.letters.size / first.look.words!.letters.size, 3000 / 595)
        d.place(.signed(EditSigned(file: URL(fileURLWithPath: "/s"), width: 40, height: 20, own: .black, colour: .black)), with: .forms)
        d.put(p(300, 600))
        d.onAllPages()
        let signed = d.marks.items.filter { $0.look.kind == .signed }
        near("a signature by the side that is shorter for it", signed[1].w, signed[0].w * 300 / 800)
        check("keeps its shape", signed.allSatisfy { abs($0.w / $0.h - 2) < 0.01 })
    }
    do {
        // Options.
        var d = open()
        same("a new star", d.prefs.shape(.star), EditShape(kind: .star, fill: Argb(0xFFDF_DFE4)))
        same("a new line", d.prefs.shape(.line), EditShape(kind: .line, edge: .black))
        same("the pen", d.prefs.pen, EditBrush(colour: Argb(0xFFDD_F145), size: 20, opacity: 0.3))
        shape(&d, .oval, 200, 200)
        d.openPanel(.options)
        d.change { var s = $0.shape!; (s.line, s.edge, s.ratio) = (4, red, false); return .shape(s) }
        d.finish()
        let store = UserDefaults(suiteName: "edit-checks")!
        store.removePersistentDomain(forName: "edit-checks")
        d.prefs.save(store)
        var again = EditPrefs.load(store)
        same("kept for the next one, but for free proportions", again.shape(.hexagon), EditShape(kind: .hexagon, fill: Argb(0xFFDF_DFE4), edge: red, line: 4))
        near("lines have their own", again.shape(.wave).line, 10)
        d.choose(.text)
        d.put(p(100, 100))
        d.change { _ in .words(EditWords(text: "Hello", letters: EditLetters(font: .caveat, size: 30), back: red)) }
        d.finish()
        again = d.prefs
        same("all but the background", again.text, EditWords(letters: EditLetters(font: .caveat, size: 30)))
        near("dates have their own", again.today.letters.size, 16)
        d.choose(.hide)
        d.colour(red)
        check("a colour chosen by hand ends the automatic one", !d.autoColour)
        d.stop()
        d.choose(.hide)
        check("automatic each time", d.autoColour)
        same("the page's colour", d.stroke(p(1, 1), paper: green)?.colour, green)
        d.autoColour(false)
        same("switched off: white", d.stroke(p(1, 1), paper: green)?.colour, .white)
        d.choose(.markUp)
        near("the pen is see-through", d.stroke(p(1, 1), paper: nil)!.colour.alpha, 0.3, 0.01)
        near("as thick as for the width of the page", d.stroke(p(1, 1), paper: nil)!.width, 20 * 400 / 595)
    }
    do {
        // Drawing and rubbing out.
        var d = open(2)
        func draw(_ a: CGPoint, _ b: CGPoint) {
            var s = d.stroke(a, paper: nil)!
            s.points = [a, b]
            d.add(s)
        }
        d.choose(.markUp)
        d.brush { ($0.size, $0.opacity) = (10, 1) }
        draw(p(50, 50), p(150, 50))
        draw(p(50, 90), p(150, 90))
        d.undo()
        same("undo stroke by stroke", d.sketch?.lines.count, 1)
        check("and redo", d.canRedo)
        d.turn(to: 1)
        draw(p(50, 50), p(150, 50))
        check("a new stroke empties redo", !d.canRedo)
        d.undo()
        same("undo goes to its page", d.page, 1)
        d.redo()
        d.stop()
        same("one drawing for each page", d.marks.items.map(\.page), [0, 1])
        check("in one step", d.prefs.drawn)
        d.undo()
        check("undone together", d.marks.isEmpty)
        d.redo()
        d.turn(to: 0)
        d.select([d.marks.items[0].id])
        d.erase()
        d.brush { $0.size = 60 }
        draw(p(40, 50), p(100, 50))
        d.stop()
        same("half of it is left", d.marks.on(0).count, 1)
        d.select([d.marks.on(0)[0].id])
        d.erase()
        near("the rubber is as large as it was last", d.sketch!.brush.size, 60)
        d.turn(to: 1)
        check("it ends with the page", d.sketch == nil)
        d.turn(to: 0)
        d.select([d.marks.on(0)[0].id])
        d.erase()
        draw(p(40, 50), p(160, 50))
        d.stop()
        same("rubbed out completely, it is gone", d.marks.on(0).count, 0)
        near("the pen has its own size", d.prefs.pen.size, 10)
    }
    do {
        // Choosing.
        var d = open()
        shape(&d, .oval, 100, 100)
        shape(&d, .oval, 300, 500)
        d.choose(.select)
        check("a frame around nothing", !d.select(in: CGRect(x: 180, y: 250, width: 40, height: 50)))
        check("a frame around something", d.select(in: CGRect(x: 0, y: 0, width: 110, height: 110)))
        same("which is chosen", d.one?.id, d.marks.items[0].id)
        d.choose(.blur)
        d.blur(CGRect(x: -50, y: 10, width: 150, height: 50))
        same("a blurred part ends at the page", d.one?.bounds, CGRect(x: 0, y: 10, width: 100, height: 50))
        same("its page becomes a picture", d.marks.covered, [0])
        d.undo()
        d.select(Set(d.marks.items.map(\.id)))
        same("two of a kind", d.alike.count, 2)
        d.openPanel(.options)
        d.change { var s = $0.shape!; s.fill = green; return .shape(s) }
        same("change together", d.marks.items.map(\.look.shape!.fill), [green, green])
        d.finish()
        d.undo()
        same("in one step", d.marks.items.map(\.look.shape!.fill), [Argb(0xFFDF_DFE4), Argb(0xFFDF_DFE4)])
        type(&d, "Text", 200, 400)
        d.select(Set(d.marks.items.map(\.id)))
        check("of two kinds: not", d.alike.isEmpty)
        d.choose(.select)
        d.frame(true)
        check("only a dot", !d.frame(CGRect(x: 10, y: 10, width: 1, height: 1)))
        check("a part of the page", d.frame(CGRect(x: 40, y: 80, width: 100, height: 40)))
        d.placePart(EditPhoto(file: URL(fileURLWithPath: "/part"), width: 100, height: 40), d.part!)
        near("put on the page as large as it was", d.one!.w, 100)
        near("a little beside it", d.one!.middle, p(90 + 12 * 400 / 595, 100 + 12 * 400 / 595))
    }
    do {
        // Pictures.
        var d = open()
        d.place(.photo(EditPhoto(file: URL(fileURLWithPath: "/a"), width: 300, height: 200)), with: .image)
        d.put(p(200, 200))
        let was = d.one!
        near("a picture keeps its shape", was.w / was.h, 1.5)
        d.crop(Corners(CGRect(x: 0, y: 0, width: 0.5, height: 1)))
        near("cut to its left half", d.one!.w, was.w / 2)
        near("what stays keeps its size", d.one!.h, was.h)
        d.crop(Corners(CGRect(x: 0, y: 0, width: 1, height: 1)))
        near("the whole of it again", d.one!.w, was.w)
        d.change { var ph = $0.photo!; ph.opacity = 0.4; return .photo(ph) }
        d.done()
        d.replace(EditPhoto(file: URL(fileURLWithPath: "/b"), width: 40, height: 80))
        near("another one in the same frame", d.one!.h, was.h)
        near("no wider than it is", d.one!.w, was.h / 2)
        near("in the same place", d.one!.middle, was.middle)
        near("as strong as the old one", d.one!.look.photo!.opacity, 0.4)
    }
    do {
        // A longer text.
        var d = open()
        type(&d, "Rob", 200, 200)
        let was = d.marks.items[0]
        near("placed around the finger", was.x, 200)
        d.select([was.id])
        d.openPanel(.type)
        d.change { .words($0.words!.retyped("")) }
        d.change { .words($0.words!.retyped("Robin Example")) }
        near("a longer text stays where it begins", d.one!.bounds.minX, was.bounds.minX)
        near("above, too", d.one!.bounds.minY, was.bounds.minY)
        d.finish()
        d.pull(d.one ?? d.marks.items[0], .right, p(-60, 0))
        d.done()
        check("pulled, its width is set by hand", d.marks.items[0].look.words!.fixed)
        near("the left side stays", d.marks.items[0].bounds.minX, was.bounds.minX)
        type(&d, "שלום", 200, 300)
        let left = d.marks.items[1]
        d.select([left.id])
        d.openPanel(.type)
        d.change { .words($0.words!.retyped("שלום עולם")) }
        near("Hebrew stays where it begins", d.one!.bounds.maxX, left.bounds.maxX)
        let saved = d.marks
        shape(&d, .star, 300, 200)
        d.wasSaved(saved)
        check("what is drawn while it is saved is not saved", d.unsaved)
        d.undo()
        check("but the rest is", !d.unsaved)
    }
    do {
        var d = open()
        shape(&d, .star, 300, 200)
        d.choose(.shapes)
        d.leave()
        same("a touch beside the page leaves a tool in use", d.tool, .shapes)
        d.stop()
        d.open(d.marks.items[0])
        same("a shape opens its options", d.panel, .options)
        d.leave()
        check("and closes them if there is none", d.panel == nil && d.selected.isEmpty)
        let kept = EditDesk(ruler(), sizes: [small], items: d.marks.items, page: 7)
        check("opened again, nothing is unsaved", !kept.unsaved && !kept.canUndo)
        same("on a page there is", kept.page, 0)
    }
}

// MARK: - Fingers

func fingers() {
    let page = CGSize(width: 400, height: 600), none: (CGPoint) -> Argb? = { _ in nil }
    var place = ZoomPlace(most: 6)
    place.resize(CGSize(width: 400, height: 600))
    place.hold(page, margin: 0)
    var d = EditDesk(ruler(), sizes: [page])
    func shape(_ x: CGFloat, _ y: CGFloat) { d.place(.shape(d.prefs.shape(.oval)), with: .shapes); d.put(p(x, y)) }
    /// From one place on the screen to others.
    @discardableResult
    func drag(_ from: CGPoint, _ to: CGPoint...) -> Bool {
        guard var drag = EditDrag(from, &d, place, paper: none) else { return false }
        for one in to { drag.to(one, &d, place) }
        let said = drag.end(&d)
        return said == nil
    }
    shape(200, 200)
    let was = d.one!
    check("a small object has four handles, and one to turn it", d.handles(place).count == 5)
    let corner = d.handles(place).first { $0.hold == .bottomRight }!.at
    drag(corner, corner.plus(p(5, 5)), corner.plus(p(40, 40)))
    near("pulled at its corner", d.one!.w, was.w + 40)
    near("the corner across stays", d.one!.corners[0], was.corners[0])
    d.undo()
    same("all of it is one step", d.one, was)
    let turn = d.handles(place).last!
    same("the last one turns", turn.hold, nil)
    near("above it", turn.at.x, 200)
    drag(turn.at, p(300, 200))
    near("turned by a quarter", d.one!.angle, 90)
    d.undo()
    drag(p(200, 200), p(230, 260))
    near("moved", d.one!.middle, p(230, 260))
    drag(p(230, 260), p(232, 262), p(300, 262))
    near("a second one lies as high as the first", d.one!.y, 262)
    shape(100, 500)
    drag(p(100, 500), p(150, 320), p(299, 400))
    near("it snaps to the other's middle or side", d.one!.x, d.marks.items[0].x)
    check("nothing there: the page moves", EditDrag(p(30, 30), &d, place, paper: none) == nil)
    d.tap(p(30, 30), place, paper: none)
    check("a tap there chooses nothing", d.selected.isEmpty)
    d.choose(.select)
    check("a frame around nothing says so", !drag(p(5, 5), p(50, 50)))
    check("a frame around both", drag(p(200, 100), p(399, 599)) && d.selected.count == 2)
    let both = d.chosen, box = both.frame, grip = d.handles(place).first { $0.hold == .topLeft }!.at
    drag(grip, grip.plus(p(-box.width / 2, -box.height / 2)))
    near("both grow, their lower corner stays", d.chosen.frame.maxX, box.maxX, 0.5)
    near("half as large again", d.chosen[0].w, both[0].w * 1.5, 0.5)
    let round = d.handles(place).last!.at, middle = d.chosen.frame.centre
    drag(round, p(middle.x + 100, middle.y))
    near("both turn", d.chosen[0].angle, 90, 0.5)
    // Text: a second tap opens it, resting on it, too.
    d.choose(.text)
    d.tap(p(100, 100), place, paper: none)
    d.change { .words($0.words!.retyped("Hello there")) }
    d.finish()
    d.select([])
    d.tap(p(100, 100), place, paper: none)
    check("a tap chooses a text", d.one != nil && d.panel == nil)
    d.tap(p(100, 100), place, paper: none)
    same("another opens it", d.panel, .type)
    d.finish()
    d.select([])
    d.press(p(100, 100), place)
    same("so does a long touch", d.panel, .type)
    d.finish()
    let text = d.one!
    // On the screen of an iPhone a page is about half as large: the frame is no higher than the line, but a finger still finds it.
    var small = ZoomPlace(most: 6)
    small.resize(CGSize(width: 200, height: 300))
    small.hold(page, margin: 0)
    let line = CGRect.around(text.frame(small)), spot = small.toScreen(text.middle)
    func off(_ y: CGFloat) -> Int? { d.object(at: small.toPicture(p(spot.x, spot.y + y)), near: EditDesk.near(small))?.id }
    near("the frame of a text is as high as its line", line.height, text.h * small.scale + 4)
    check("its handles stand clear of the letters", d.handles(small).filter { $0.hold != nil }.allSatisfy { abs($0.at.x - spot.x) >= text.w * small.scale / 2 + 12 - 0.01 })
    check("44 points high to the finger", off(22) == text.id && off(-22) == text.id)
    check("no further", off(30) == nil)
    for y in [-22, 22] as [CGFloat] {
        var pulled = d
        var drag = EditDrag(p(spot.x, spot.y + y), &pulled, small, paper: none)
        drag?.to(p(spot.x + 40, spot.y + y), &pulled, small)
        same("a finger just \(y < 0 ? "above" : "below") it moves it and doesn't turn it", pulled.one!.angle, 0)
        check("and it did move", pulled.one!.x > text.x + 20)
    }
    d.duplicate()
    let copy = d.one!, beside = d.marks[text.id]!
    d.edit([copy.id]) { var new = $0; new.middle = beside.middle.plus(p(0, 40)); return new }
    d.done()
    same("what lies right under the finger comes before the chosen one beside it", d.object(at: beside.middle, near: EditDesk.near(small))?.id, text.id)
    d.undo()
    d.undo()
    d.select([text.id])
    same("back to the one text", d.one, text)
    drag(d.handles(place).first { $0.hold == .right }!.at, p(110, 100))
    check("pulled at its side a text gets narrower and higher", d.one!.w < text.w && d.one!.h > text.h && d.one!.look.words!.fixed)
    // Drawing, blurring, a part of the page.
    d.choose(.markUp)
    drag(p(20, 20), p(30, 30), p(-50, 40))
    same("a stroke ends at the page", d.sketch!.lines[0].stroke.points, [p(20, 20), p(30, 30), p(0, 40)])
    d.tap(p(300, 300), place, paper: none)
    same("a tap makes a dot", d.sketch!.lines[1].stroke.points, [p(300, 300)])
    d.choose(.blur)
    drag(p(50, 400), p(150, 450))
    same("a blurred part", d.one?.bounds, CGRect(x: 50, y: 400, width: 100, height: 50))
    d.choose(.select)
    d.frame(true)
    drag(p(50, 50), p(150, 150))
    same("a part of the page", d.part, CGRect(x: 50, y: 50, width: 100, height: 100))
    drag(p(100, 90), p(120, 100))
    same("moves", d.part, CGRect(x: 70, y: 60, width: 100, height: 100))
    drag(d.handles(place).first { $0.hold == .bottomRight }!.at, p(204, 214))
    same("and is pulled", d.part, CGRect(x: 70, y: 60, width: 130, height: 150))
    // Enlarged, handles keep their size, and a finger moves as far as it goes.
    d.stop()
    d.select([d.marks.items[0].id])
    place.by(2, around: place.toScreen(d.one!.middle))
    let there = d.one!, at = place.toScreen(there.middle)
    drag(at, at.plus(p(3, 100)))
    near("half as far on a page twice as large", d.one!.y, there.y + 50, 3)
}

// MARK: - Kept in My files

func kept() throws {
    let files = FileManager.default, dir = files.temporaryDirectory.appendingPathComponent("edit-kept-\(UUID().uuidString)")
    defer { try? files.removeItem(at: dir) }
    try files.createDirectory(at: dir, withIntermediateDirectories: true)
    func file(_ name: String, _ text: String) throws -> URL {
        let to = dir.appendingPathComponent(name)
        try Data(text.utf8).write(to: to)
        return to
    }
    let base = try file("in.pdf", "the pdf"), photo = try file("a b.jpg", "a photo"), sign = try file("s.png", "a signature")
    func item(_ id: Int, _ look: EditLook) -> EditItem { EditItem(id: id, page: 1, x: 10.5, y: 20, w: 30, h: 40, look: look, angle: 15, set: 7) }
    let looks: [EditLook] = [
        .photo(EditPhoto(file: photo, width: 30, height: 20, opacity: 0.5, crop: Corners(CGRect(x: 0.1, y: 0.2, width: 0.5, height: 0.5)))), .photo(EditPhoto(file: photo, width: 30, height: 20, flipX: true)),
        .signed(EditSigned(file: sign, width: 5, height: 2, own: .black, colour: red)), .words(EditWords(text: "Zoë\nשלום").changed(1..<3) { EditLetters(bold: true, size: $0.size + 4) }), .shape(EditShape(kind: .star, fill: nil, edge: green)),
        .mark(EditMark(kind: .cross, colour: red)), .drawing(EditDrawing(strokes: [EditStroke(points: [p(1, 2), p(3, 4)], width: 2, colour: red, erase: false)], width: 9, height: 9, covers: false)),
    ]
    let items = looks.enumerated().map { item($0 + 1, $1) }, there = dir.appendingPathComponent("side/markup"), own = dir.appendingPathComponent("own")
    try EditKept(base: base, items: items).write(to: there)
    same("a picture used twice is there once", Set(try files.contentsOfDirectory(atPath: there.path)), ["base.pdf", "markup.json", "0.jpg", "1.png"])
    try files.removeItem(at: photo)
    guard let back = try EditKept.read(there, into: own) else { return check("read again", false) }
    same("the PDF", try String(contentsOf: back.base, encoding: .utf8), "the pdf")
    var wanted = items
    for (i, name) in [(0, "0.jpg"), (1, "0.jpg"), (2, "1.png")] { wanted[i].look.file = own.appendingPathComponent(name) }
    same("all objects, with their pictures in the own folder", back.items, wanted)
    same("the pictures", try String(contentsOf: back.items[1].look.file!, encoding: .utf8), "a photo")
    check("nothing kept is no fault", try EditKept.read(dir.appendingPathComponent("none"), into: dir.appendingPathComponent("x")) == nil)
    check("a picture that is missing", (try? EditKept(base: base, items: items).write(to: there)) == nil)
    check("leaves nothing half", !files.fileExists(atPath: there.path))
}

// MARK: - Dots

func dots() {
    /// Black strokes on white, as wide as large numbers in a close frame.
    func strokes(_ w: Int, _ h: Int, _ each: Int) -> [UInt8] { (0..<(w * h)).flatMap { i -> [UInt8] in [UInt8](repeating: i % w / each % 2 == 0 ? 255 : 0, count: 3) + [255] } }
    func contrast(_ px: [UInt8], _ w: Int, _ h: Int) -> Int {
        let inner = (h / 5..<(h * 4 / 5)).flatMap { y in (w / 5..<(w * 4 / 5)).map { Int(px[(y * w + $0) * 4]) } }
        return inner.max()! - inner.min()!
    }
    var px = strokes(240, 163, 40)
    same("strokes stand out", contrast(px, 240, 163), 255)
    // The reach that EditArt gives a frame of 5 to 3.4 on a page 100 wide: 18 of 100 of its shorter side.
    EditSmooth.smooth(&px, 240, 163, 30, 30)
    check("blurred they don't: \(contrast(px, 240, 163)) is left", contrast(px, 240, 163) < 60)
    check("nothing gets see-through", stride(from: 3, to: px.count, by: 4).allSatisfy { px[$0] == 255 })
    var paper: [UInt8] = [250, 250, 250, 255, 230, 230, 230, 255, 200, 200, 200, 255, 255, 240, 30, 255, 100, 100, 100, 100]
    EditSmooth.clearWhite(&paper)
    same("white goes, softly at its edge, and colours stay", paper, [0, 0, 0, 0, 115, 115, 115, 127, 200, 200, 200, 255, 255, 240, 30, 255, 0, 0, 0, 0])
    same("the paper's colour, not the letter's", EditSmooth.mostCommon([255, 254, 253, 255, 20, 20, 20, 255, 253, 254, 255, 255]), Argb(0xFFFE_FEFE))
}

objects()
letters()
desk()
fingers()
try kept()
dots()
try pages()
print("\(passed) passed, \(failed) failed")
exit(failed == 0 ? 0 : 1)
