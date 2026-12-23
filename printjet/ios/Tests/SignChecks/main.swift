import Foundation

// Checks for Sign and Watermark on the iPhone; run by Tests/run-sign-checks.sh.

var passed = 0, failed = 0

func check(_ what: String, _ ok: Bool, line: Int = #line) {
    if ok { passed += 1 } else { failed += 1; print("FAILED line \(line): \(what)") }
}

func same<T: Equatable>(_ what: String, _ got: T, _ want: T, line: Int = #line) {
    check("\(what): got \(got), want \(want)", got == want, line: line)
}

func near(_ what: String, _ got: CGFloat, _ want: CGFloat, _ off: CGFloat = 0.001, line: Int = #line) {
    check("\(what): got \(got), want \(want)", abs(got - want) <= off, line: line)
}

// Signatures on made-up pages, as they are and as photos of them; and pages where there is nothing to find.
do {
    /// Most of the signature is in the box, and the box isn't much larger.
    func covers(_ found: CGRect, _ there: CGRect) -> Bool {
        let both = found.intersection(there)
        return !both.isNull && both.width * both.height > there.width * there.height * 0.85 && found.width * found.height < there.width * there.height * 1.9
    }

    func look(_ name: String, _ picture: SignatureGrey, _ there: [CGRect], _ paper: [CGPoint]?) {
        let (small, k) = picture.shrunk(to: SignatureFinder.edge)
        let found = try! SignatureFinder.find(small, paper: paper?.map { CGPoint(x: $0.x * k, y: $0.y * k) }).map { CGRect(x: $0.minX / k, y: $0.minY / k, width: $0.width / k, height: $0.height / k) }
        // For looking at: the picture as a PGM file, and what was found in it.
        if let shots = ProcessInfo.processInfo.environment["PRINTJET_SHOTS"] {
            try! (Data("P5 \(picture.width) \(picture.height) 255\n".utf8) + Data(picture.light)).write(to: URL(fileURLWithPath: shots).appendingPathComponent("find-\(name).pgm"))
            print(name, "there", there.map(\.integral), "found", found.map(\.integral))
        }
        let hit = there.filter { t in found.contains { covers($0, t) } }.count, wrong = found.filter { f in !there.contains { covers(f, $0) } }.count
        check("\(name): \(there.count - hit) missed, \(wrong) wrong", hit == there.count && wrong == 0)
    }

    func both(_ name: String, _ p: Paper) {
        look(name, p.picture, p.signed, nil)
        let photo = p.photo(name)
        look(name + " in a photo", photo.picture, photo.signed, photo.paper)
    }

    func contract(_ seed: Int32 = 1, _ font: String = "ClassicSerif-Regular") -> Paper {
        Paper().print("RENTAL AGREEMENT", 330, 170, 58, "ClassicSans-Bold").print("1. The flat", 120, 260, 36, "ClassicSans-Bold").body(310, 1150, 26, font, seed: seed)
            .line(120, 1450, 520, 1450).line(720, 1450, 1120, 1450).print("Landlord", 120, 1485, 24).print("Tenant", 720, 1485, 24)
    }

    // Names in handwriting.
    both("vibes", contract().sign("Marta Kowalska", 150, 1330, 330))
    both("separate", contract(3, "OfficeSans-Regular").sign("Peter Miller", 740, 1360, 300, "Caveat", 0x202020))
    both("sacramento", contract(4).sign("Anna Test", 740, 1350, 260, "Sacramento"))
    both("close-name", Paper(1600, 900).sign("Marta Kowalska", 200, 250, 1100))

    // Several on one page, in reading order.
    let two = contract(2, "ClassicSans-Regular").sign("Jan Nowak", 140, 1340, 260, "DancingScript", 0).scrawl(3, 740, 1330, 320)
    both("two", two)
    let order = try! SignatureFinder.find(two.picture.shrunk(to: SignatureFinder.edge).picture)
    check("the left one first", order.count == 2 && order[0].minX < order[1].minX)

    // Scrawls on the line; into the print under it; pale; hardly larger than the print; under a page of italics; in a form.
    for i in 10...15 { both("scrawl\(i)", contract(Int32(i)).scrawl(Int32(i), 150 + Double(i) * 20, 1330, 330, i % 2 == 0 ? 0x1C2F80 : 0x151515, pen: 5 + Double(i % 4))) }
    both("onprint", contract(5).scrawl(21, 700, 1370, 360, pen: 5))
    both("pale", contract(6).scrawl(22, 200, 1330, 330, 0x8890B0, pen: 5))
    both("small", contract(7).scrawl(23, 200, 1370, 200, pen: 6))
    both("italics", Paper().body(200, 1500, 30, "OfficeSerif-Italic").scrawl(24, 300, 1550, 300))
    both("form", Paper().print("Name:", 120, 200, 34).line(260, 205, 1000, 205).scrawl(25, 300, 110, 280))
    both("close", Paper(1600, 900).scrawl(12, 200, 200, 1200, pen: 8))

    // Tables, seals, pictures and headings are no signatures.
    both("table", Paper().print("Invoice", 120, 160, 80, "ClassicSans-Bold").print("No. 2026-114", 120, 230, 30).table(120, 300, 12, 4).body(1000, 1200).stamp(980, 1430, 120).scrawl(7, 200, 1380, 330))
    both("none", contract())
    let table = Paper().print("Invoice", 120, 160, 80, "ClassicSerif-Bold").table(120, 300, 14, 4).body(1100, 1500, 22, "ClassicMono-Regular").picture(800, 60, 300, 200)
    both("none-table", table)
    both("none-big", Paper().print("SALE", 100, 400, 380, "ClassicSans-Bold").print("from Monday", 120, 840, 130, "OfficeSans-Regular").body(1000, 1200))
    both("blank", Paper())

    // Where the paper ends.
    let photo = table.photo("edge")
    check("the edge of the paper is one", try! SignatureFinder.isPaper(photo.picture, photo.paper))
    let frame = Corners(CGRect(x: 120, y: 300, width: 880, height: 728)).all
    check("a table on the page isn't", try! !SignatureFinder.isPaper(table.picture, frame))
    check("so a signature beside it is still found", try! SignatureFinder.find(Paper().table(120, 300, 14, 4).scrawl(7, 200, 1380, 330).picture, paper: frame).count == 1)

    // Any shape.
    for (w, h) in [(50, 50), (50, 3000), (3000, 60), (1400, 1400), (1, 1)] {
        same("nothing on \(w) by \(h)", try! SignatureFinder.find(SignatureGrey(light: [UInt8](repeating: 200, count: w * h), width: w, height: h).shrunk(to: SignatureFinder.edge).picture), [])
    }
}

// The pen: as thick as the finger is fast, changing gradually.
do {
    near("slow", SignatureLine.width(speed: 0, before: nil), 5)
    near("fast", SignatureLine.width(speed: 9, before: nil), 1.5)
    near("in between", SignatureLine.width(speed: 1.25, before: nil), 3.25)
    let next = SignatureLine.width(speed: 9, before: 5)
    check("not at once", next > 3.5 && next < 4.5)
    near("touching up, thin", SignatureLine.touch(0, erase: false), 1)
    near("at the start", SignatureLine.touch(20, erase: false), 4)
    near("thick", SignatureLine.touch(100, erase: false), 16)
    near("the eraser", SignatureLine.touch(20, erase: true), 12)
}

// Lines without corners.
do {
    func dot(_ x: CGFloat, _ y: CGFloat, _ width: CGFloat = 4) -> SignatureDot { SignatureDot(x: x, y: y, width: width) }
    same("a tap stays a dot", SignatureLine(dots: [dot(5, 5)]).smooth, [dot(5, 5)])
    same("two points, one straight line", SignatureLine(dots: [dot(0, 0), dot(10, 0)]).smooth, [dot(0, 0), dot(5, 0), dot(10, 0)])
    let bend = SignatureLine(dots: [dot(0, 0, 2), dot(100, 0, 4), dot(100, 100, 6)]).smooth
    check("begins and ends where the finger did", bend.first == dot(0, 0, 2) && bend.last == dot(100, 100, 6))
    let turns = zip(zip(bend, bend.dropFirst()), bend.dropFirst(2)).map { pair, c -> CGFloat in
        let a = atan2(pair.1.y - pair.0.y, pair.1.x - pair.0.x), b = atan2(c.y - pair.1.y, c.x - pair.1.x)
        return abs(b - a) * 180 / .pi
    }
    check("a sharp corner becomes many small ones: \(turns.max()!)", turns.max()! < 9 && abs(turns.reduce(0, +) - 90) < 0.01)
    check("cut inside the corner", bend.allSatisfy { $0.x <= 100 && $0.y >= 0 } && !bend.contains { $0.x > 99 && $0.y < 1 })
    check("as thick as the finger was, without a jump", zip(bend, bend.dropFirst()).allSatisfy { $0.width <= $1.width && $1.width - $0.width <= 1 })
    check("a long way in small steps, but not endless ones", SignatureLine(dots: [dot(0, 0), dot(5000, 5000), dot(0, 9000)]).smooth.count == 43)

    let pen = SignatureLine(dots: [dot(-10, 50), dot(120, 50)]), rubber = SignatureLine(dots: [dot(500, 500)], erase: true)
    same("what is drawn beside the pad belongs to it", SignatureLine.room([pen, rubber], CGSize(width: 100, height: 80), weight: 1), CGRect(x: -14, y: 0, width: 138, height: 80))
    same("a bold pen needs more", SignatureLine.room([pen], CGSize(width: 100, height: 80), weight: 2.5), CGRect(x: -20, y: 0, width: 150, height: 80))
}

// The pad.
do {
    let a = SignatureLine(dots: [SignatureDot(x: 1, y: 1, width: 1)]), wipe = SignatureLine(dots: a.dots, erase: true)
    var pad = SignaturePad()
    pad.fit(CGSize(width: 300, height: 200))
    pad.fit(CGSize(width: 400, height: 250))
    same("as large as its place", pad.size, CGSize(width: 400, height: 250))
    pad.add(wipe)
    check("rubbing out alone is no ink", !pad.hasInk && pad.canUndo)
    pad.add(a)
    pad.fit(CGSize(width: 800, height: 300))
    same("the first line fixes that", pad.size, CGSize(width: 400, height: 250))
    pad.undo()
    pad.undo()
    pad.undo()
    check("all taken back", !pad.canUndo && pad.canRedo)
    pad.fit(CGSize(width: 800, height: 300))
    same("what can come back still fixes it", pad.size, CGSize(width: 400, height: 250))
    pad.redo()
    pad.redo()
    same("and back again, in order", pad.lines, [wipe, a])
    pad.undo()
    pad.add(a)
    check("a new line ends that", !pad.canRedo && pad.lines.count == 2)
    pad.clear()
    check("cleared", pad.lines.isEmpty && !pad.hasInk && !pad.canRedo)
    pad.undo()
    same("and that taken back", pad.lines, [wipe, a])
    pad.redo()
    check("and done again", pad.lines.isEmpty)
    pad.clear()
    pad.undo()
    same("clearing nothing is no step", pad.lines, [wipe, a])
    var over = SignaturePad(over: CGSize(width: 1400, height: 500))
    over.fit(CGSize(width: 300, height: 200))
    same("on a picture it is the picture's", over.size, CGSize(width: 1400, height: 500))
}

// Ink out of a photo.
do {
    // Paper that gets darker to one side, a dark stroke and a faint one.
    let w = 300, h = 120
    let photo = SignatureGrey(light: (0..<(w * h)).map { i in
        let x = i % w, y = i / w, paper = 220 - x * 3 / 10
        return UInt8((40..<260).contains(x) && (50..<56).contains(y) ? paper - 100 : (40..<260).contains(x) && (80..<86).contains(y) ? paper - 30 : paper)
    }, width: w, height: h)
    let some = try! photo.ink(0.4), all = try! photo.ink(1), none = try! photo.ink(0)
    check("the dark stroke, in light and shadow", some[52 * w + 60] == 255 && some[52 * w + 240] == 255)
    check("not the faint one", some[82 * w + 60] == 0 && some[82 * w + 240] == 0)
    check("but with more strength", all[82 * w + 60] > 60 && all[82 * w + 240] > 60)
    check("no paper", all[10 * w + 60] == 0 && all[10 * w + 280] == 0 && some[100 * w + 200] == 0)
    check("less strength, less ink", zip(none, some).allSatisfy { $0 <= $1 } && zip(some, all).allSatisfy { $0 <= $1 })
    same("cut to it", SignatureGrey.inked(some, width: w, least: 3), CGRect(x: 36, y: 46, width: 228, height: 14))
    same("nothing on blank paper", SignatureGrey.inked(try! SignatureGrey(light: [UInt8](repeating: 200, count: 5000), width: 100, height: 50).ink(1), width: 100, least: 3), nil)
    var specks = [UInt8](repeating: 0, count: 100 * 50)
    (specks[205], specks[3090]) = (255, 255)
    same("specks aren't ink", SignatureGrey.inked(specks, width: 100, least: 3), nil)
    same("unless drawn", SignatureGrey.inked(specks, width: 100, least: 1), CGRect(x: 1, y: 0, width: 94, height: 35))
    let sheet = Paper(400, 200)
    sheet.draw([SignatureLine(dots: [SignatureDot(x: 100, y: 100, width: 10), SignatureDot(x: 300, y: 100, width: 10)]), SignatureLine(dots: [SignatureDot(x: 200, y: 50, width: 30), SignatureDot(x: 200, y: 150, width: 30)], erase: true)])
    check("the eraser leaves a gap", sheet.picture.light[100 * 400 + 200] == 255 && sheet.picture.light[100 * 400 + 150] == 0 && sheet.picture.light[100 * 400 + 250] == 0)
}

// What the AI answers.
do {
    let small = CGSize(width: 100, height: 100), large = CGSize(width: 200, height: 200)
    same("on the photo, with space, and not beyond it", SignatureFinder.boxes([[-20, 60, 60, 300]], sent: small, on: large), [CGRect(x: 0, y: 104, width: 136, height: 96)])
    same("no boxes", SignatureFinder.boxes([[50, 50, 40, 90], [10, 10, 15, 90], [500, 10, 600, 90], [1, 2, 3]], sent: small, on: large), [])
    same("not too many", SignatureFinder.boxes([[Int]](repeating: [10, 10, 90, 90], count: 30), sent: small, on: large).count, SignatureFinder.most)
}

// Signatures on pages.
let ink = Signature(file: URL(fileURLWithPath: "/ink.png"), color: Argb(0xFF1A_46B8), width: 400, height: 100)
let a4 = CGSize(width: 595, height: 842), lying = CGSize(width: 842, height: 595)
do {
    var s = SignatureStamps()
    let one = s.place(ink, page: 0, at: CGPoint(x: 590, y: 840), on: a4)
    near("it stays on the page", s[one]!.x, 1 - 0.175)
    near("below too", s[one]!.y, 1 - 0.35 * 595 / 4 / 842 / 2)
    check("in its own colour, not in any file yet", s[one]!.color == ink.color && s.isUnsaved)
    var tall = ink
    tall.height = 4000
    let two = s.place(tall, page: 1, at: CGPoint(x: 100, y: 100), on: a4)
    near("one higher than the page is in the middle", s[two]!.y, 0.5)
    s.undo()
    check("undone", s[two] == nil && s[one] != nil)

    s.step()
    s.change(one) { $0.resize(by: 0.001, turn: 0) }
    near("not too small", s[one]!.width, 0.04)
    s.change(one) { $0.resize(by: 1000, turn: 0) }
    near("not too large", s[one]!.width, 1.5)
    s.undo()
    near("one step for a whole movement", s[one]!.width, 0.35)
    s.change(one) { $0.move(by: CGSize(width: -5000, height: 5000), on: a4) }
    check("its middle can't leave", s[one]!.x == 0 && s[one]!.y == 1)
    for (from, to) in [(2.0, 0.0), (88, 90), (-92, -90), (45, 45), (363, 3), (359, 0), (-181, -180), (500, 140)] {
        s.change(one) { $0.angle = from; $0.straighten() }
        near("\(from) degrees", s[one]!.angle, to)
    }
}
do {
    // Turned by a quarter: what is wide is high now.
    var t = SignatureStamp(id: 1, signature: ink, page: 0, x: 0.5, y: 0.5, width: 0.5, angle: 90, color: ink.color, origin: 1)
    check("a finger on it", t.holds(CGPoint(x: 297, y: 421 + 140), on: a4, near: 0) && !t.holds(CGPoint(x: 297 + 140, y: 421), on: a4, near: 0) && t.holds(CGPoint(x: 297 + 45, y: 421), on: a4, near: 14))
    let c = t.corners(on: a4)
    near("its left upper corner is at the right above", c[0].x, 297.5 + 595 * 0.5 / 4 / 2)
    near("and up", c[0].y, 421 - 595 * 0.5 / 2)
    // Two crosswise over each other, and two whose upright boxes overlap but not they themselves.
    var o = t
    o.angle = 0
    check("crossed", t.overlaps(o, on: a4) && o.overlaps(t, on: a4))
    (t.angle, o.angle, o.x, o.y) = (45, 45, 0.5 + 100 / 595, 0.5 - 100 / 842)
    check("side by side, slanted", !t.overlaps(o, on: a4) && !o.overlaps(t, on: a4))
}
do {
    var s = SignatureStamps()
    let one = s.place(ink, page: 0, at: CGPoint(x: 200, y: 200), on: a4), two = s.duplicate(s[one]!, on: a4)
    let by = 0.35 * 595 / 4 * 0.15
    near("a copy a little lower", s[two]!.y * 842 - s[one]!.y * 842, by)
    near("and to the right", s[two]!.x * 595 - s[one]!.x * 595, by)
    let far = s.place(ink, page: 0, at: CGPoint(x: 400, y: 700), on: a4), three = s.duplicate(s[two]!, on: a4)
    same("next over it, not the far one", s.neighbour(s[two]!, up: true, on: a4)?.id, three)
    same("next under it", s.neighbour(s[two]!, up: false, on: a4)?.id, one)
    same("nothing touches that one", s.neighbour(s[far]!, up: true, on: a4)?.id, nil)
    s.swap(s[one]!, s[two]!)
    same("moved forward", s.all.map(\.id), [two, one, far, three])
    s.swap(s[three]!, s[one]!)
    same("sent back", s.all.map(\.id), [two, three, one, far])
    s.undo()
    same("undone", s.all.map(\.id), [two, one, far, three])
    s.keep(s.all)
    check("saved", !s.isUnsaved)
    s.delete(s[far]!, everywhere: false)
    check("changed since", s.isUnsaved && s.all.count == 3)
    s.undo()
    check("as it was saved", !s.isUnsaved)
    for id in s.all { s.delete(id, everywhere: false) }
    check("nothing left, nothing to lose", !s.isUnsaved)
}
do {
    var s = SignatureStamps()
    let one = s.place(ink, page: 1, at: CGPoint(x: 300, y: 400), on: a4), sizes = [CGSize(width: 1190, height: 1684), a4, lying, CGSize(width: 300, height: 842)]
    s.spread(s[one]!, sizes)
    same("on every page", Set(s.all.map(\.page)), [0, 1, 2, 3])
    near("larger with a larger page", s.on(0)[0].width, 0.35)
    near("not higher than there on a low one", s.on(2)[0].size(on: lying).height / 595, s[one]!.size(on: a4).height / 842)
    near("not wider than there on a narrow one", s.on(3)[0].width, 0.35)
    same("four of them", s.copies(s[one]!), 4)
    s.spread(s.on(3)[0], sizes)
    same("done again they take the others' place", s.all.count, 4)
    s.delete(s.on(2)[0], everywhere: false)
    same("off one page", Set(s.all.map(\.page)), [0, 1, 3])
    s.delete(s.on(3)[0], everywhere: true)
    check("off all pages", s.all.isEmpty)
    s.undo()
    same("back on all but that one", s.all.count, 3)
}

do {
    var s = SignatureStamps()
    let one = s.place(ink, page: 0, at: CGPoint(x: 200, y: 200), on: a4)
    for c in [Argb.black, .white, Argb(0xFFC6_2828)] { s.colour(one, c) }
    same("the last colour", s[one]!.color, Argb(0xFFC6_2828))
    s.undo()
    same("mixing one is one step", s[one]?.color, ink.color)
    s.undo()
    check("placing it another", s.all.isEmpty)
}

// The fingers on the page: shown at half its size, with its left upper corner at 50, 0.
do {
    var zoom = ZoomPlace()
    zoom.resize(CGSize(width: 397.5, height: 421))
    zoom.hold(a4, margin: 0)
    var s = SignatureStamps(), selected: Int?
    /// Fingers that come down, go through these places and leave; where a signature was asked for.
    func go(_ ways: [[CGPoint]]) -> CGPoint? {
        var hand = SignatureHand(ways[0][0], zoom, s.all, selected: selected)
        for i in 1..<max(1, ways[0].count) { hand.move(ways.map { SignatureFinger(was: $0[i - 1], now: $0[i]) }, &zoom, &s, selected: &selected) }
        return hand.up(zoom, &s, selected: &selected)
    }
    func at(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: 50 + x / 2, y: y / 2) }
    let asked = go([[at(200, 300), at(204, 304)]])
    near("a tap places one there", asked!.x, 200)
    near("and there", asked!.y, 300)
    check("not beside the page", go([[CGPoint(x: 20, y: 200)]]) == nil)
    let one = s.place(ink, page: 0, at: CGPoint(x: 300, y: 400), on: a4)
    check("a tap on it selects it", go([[at(310, 405)]]) == nil && selected == one)
    check("a tap beside it lets it go, and places none", go([[at(100, 700)]]) == nil && selected == nil && s.all.count == 1)

    check("dragged", go([[at(310, 405), at(330, 405), at(350, 445)]]) == nil && selected == one)
    near("as far as the finger went", s[one]!.middle(on: a4).x, 340)
    near("in both ways", s[one]!.middle(on: a4).y, 440)
    s.undo()
    near("one step for Undo", s[one]!.middle(on: a4).x, 300)
    check("and none before it but its placing", { s.undo(); return s.all.isEmpty && !s.canUndo }())
}
do {
    var zoom = ZoomPlace()
    zoom.resize(a4)
    zoom.hold(a4, margin: 0)
    var s = SignatureStamps(), selected: Int?
    let one = s.place(ink, page: 0, at: CGPoint(x: 300, y: 400), on: a4), size = s[one]!.size(on: a4)
    selected = one
    // The handle, taken a little beside it: turned by 90 degrees and twice as far away.
    let corner = CGPoint(x: 300 + size.width / 2, y: 400 + size.height / 2), d = corner.from(CGPoint(x: 300, y: 400))
    var hand = SignatureHand(CGPoint(x: corner.x, y: corner.y), zoom, s.all, selected: selected)
    let to = CGPoint(x: 300 - d.y * 2, y: 400 + d.x * 2)
    hand.move([SignatureFinger(was: corner, now: to)], &zoom, &s, selected: &selected)
    near("turned with the finger", s[one]!.angle, 90, 0.01)
    near("larger with the finger", s[one]!.width, 0.7)
    near("in its place", s[one]!.x, 300 / 595)
    // Nearly there is enough.
    hand.move([SignatureFinger(was: to, now: CGPoint(x: to.x - 10, y: to.y))], &zoom, &s, selected: &selected)
    check("not quite upright", abs(s[one]!.angle - 90) > 0.5)
    _ = hand.up(zoom, &s, selected: &selected)
    near("then upright", s[one]!.angle, 90)
    s.undo()

    // Two fingers beside it, a small one that is selected.
    let a = CGPoint(x: 100, y: 700), b = CGPoint(x: 200, y: 700)
    hand = SignatureHand(a, zoom, s.all, selected: selected)
    hand.move([SignatureFinger(was: a, now: CGPoint(x: 150, y: 650)), SignatureFinger(was: b, now: CGPoint(x: 150, y: 850))], &zoom, &s, selected: &selected)
    near("twice as large", s[one]!.width, 0.7)
    near("turned by a quarter", s[one]!.angle, 90)
    near("moved down by half of it", s[one]!.middle(on: a4).y, 450)
    check("the page stays", zoom.level == 1)
    _ = hand.up(zoom, &s, selected: &selected)
    s.undo()
    near("undone", s[one]!.width, 0.35)

    // None selected: the page.
    selected = nil
    hand = SignatureHand(a, zoom, s.all, selected: selected)
    hand.move([SignatureFinger(was: a, now: CGPoint(x: 50, y: 700)), SignatureFinger(was: b, now: CGPoint(x: 250, y: 700))], &zoom, &s, selected: &selected)
    near("two fingers enlarge it", zoom.level, 2)
    near("what is between them stays there", zoom.toScreen(CGPoint(x: 150, y: 700)).x, 150)
    check("no signature for that", hand.up(zoom, &s, selected: &selected) == nil && s[one]!.width == 0.35 && s.canUndo)
    let was = zoom.corner
    hand = SignatureHand(CGPoint(x: 300, y: 300), zoom, [], selected: nil)
    hand.move([SignatureFinger(was: CGPoint(x: 300, y: 300), now: CGPoint(x: 290, y: 280))], &zoom, &s, selected: &selected)
    near("one moves it then", zoom.corner.x, was.x - 10)
}

// The frame in a photo, and what Undo does with it.
do {
    var f = SignatureFrame(CGSize(width: 400, height: 200))
    same("most of the photo", f.corners.box, CGRect(x: 40, y: 20, width: 320, height: 160))
    check("nothing to undo", !f.canUndo)
    f.step()
    check("not moved, no step", !f.canUndo)
    f.corners = Corners(CGRect(x: 10, y: 20, width: 100, height: 50))
    f.step()
    f.turn()
    same("turned with the photo", f.size, CGSize(width: 200, height: 400))
    same("clockwise", f.corners, Corners(CGRect(x: 130, y: 10, width: 50, height: 100)))
    f.put(f.whole)
    check("the frame first", f.canUndo && !f.undoesTurn)
    f.undo()
    same("as before", f.corners.box, CGRect(x: 130, y: 10, width: 50, height: 100))
    check("then the turn", f.undoesTurn)
    f.undo()
    same("the photo as it was", f.size, CGSize(width: 400, height: 200))
    same("and the frame", f.corners, Corners(CGRect(x: 10, y: 20, width: 100, height: 50)))
    f.undo()
    same("and the first one", f.corners.box, CGRect(x: 40, y: 20, width: 320, height: 160))
    check("nothing more", !f.canUndo)
}

// The watermark: where the text stands, and its note.
do {
    var look = WatermarkLook(), word = PdfSize(width: 120, height: 50)
    check("no text, no watermark", !look.isOn(0))
    look.text = " COPY "
    check("on every page", look.isOn(0) && look.isOn(7) && look.words == "COPY")
    let at = look.places(595, 842, word: word)
    check("all over the page: \(at.count)", at.count > 20 && at.count < 80)
    // No place on the page is further from a text than the steps are.
    let gap = (0..<40).flatMap { i in (0..<40).map { j in at.map { hypot($0.x - Double(i) * 15, $0.y - Double(j) * 21) }.min()! } }.max()!
    check("without a hole: \(gap)", gap < 145)
    let turn = WatermarkLook.angle * .pi / 180, rows = Dictionary(grouping: at) { Int((-$0.x * sin(turn) + $0.y * cos(turn)).rounded()) }.keys.sorted()
    check("rows 90 apart, slanted downwards", zip(rows, rows.dropFirst()).allSatisfy { abs($1 - $0 - 90) <= 1 })
    word.width = 9000
    check("a text longer than the page is there too", !look.places(595, 842, word: word).isEmpty)

    look.turn(1, of: 3)
    same("off one page", look.pages, [0, 2])
    look.turn(1, of: 3)
    same("and on again: all", look.pages, nil)
    look.pages = []
    check("on none", !look.isOn(0))
    look.turn(0, of: 1)
    same("the only one", look.pages, nil)

    (look.text, look.face, look.color, look.size) = ("Kopie „ö“ \"1\"", "CAVEAT", Argb(0xFFCB_160D), 61.5)
    same("read as it was written", WatermarkLook(note: look.note), look)
    look.pages = [1]
    same("on some pages only", WatermarkLook(note: look.note)?.pages, [])
    // As PrintJet for Android writes it.
    let android = WatermarkLook(note: #"{"text":"COPY","face":"SERIF","color":-10525848,"size":48,"opacity":0.25,"spacing":40,"all":true}"#)
    check("from Android", android?.face == "SERIF" && android?.color == Argb(0xFF5F_6368) && android?.size == 48 && android?.pages == nil && android?.opacity == 0.25)
    let odd = WatermarkLook(note: #"{"text":"X","face":"MONO","color":-1,"size":1e9,"opacity":-3,"spacing":-60,"all":false}"#)
    check("nothing the tool wouldn't offer", odd?.size == 144 && odd?.opacity == 0.05 && odd?.spacing == 5)
    for wrong in ["", "[]", "{}", #"{"text":"X","face":"NONE","color":1,"size":1,"opacity":1,"spacing":1,"all":true}"#] { check("not a note: \(wrong)", WatermarkLook(note: wrong) == nil) }
}

// Into the PDF: pages that are turned, cropped, or don't begin at 0.
do {
    /// A PDF whose pages have these boxes and turns, each with a small black mark at its own left lower corner.
    func document(_ pages: [(box: PdfBox, turn: Int)], _ draws: String = "0 0 0 rg 0 0 30 10 re f") -> PdfRaw {
        let out = PdfRaw(), content = out.add(PdfEntry(object: .dict([:]), stream: Data(draws.utf8)))
        let kids = pages.map { out.add(PdfEntry(object: .dict(["Type": .name("Page"), "MediaBox": PdfBox(x0: -50, y0: -50, x1: 700, y1: 900).object, "CropBox": $0.box.object, "Rotate": .int($0.turn), "Resources": .dict([:]), "Contents": .ref(content)]))) }
        let tree = out.add(PdfEntry(object: .dict(["Type": .name("Pages"), "Kids": .array(kids.map(PdfObject.ref)), "Count": .int(kids.count)])))
        out.trailer["Root"] = .ref(out.add(PdfEntry(object: .dict(["Type": .name("Catalog"), "Pages": .ref(tree)]))))
        return out
    }
    func bound(_ pdf: PdfRaw) -> PdfRaw { try! PdfBinder.bind([pdf], pdf.pages().indices.map { PagePlan(page: $0) }, .first) }
    let sheets = [0, 90, 180, 270].flatMap { [(box: PdfBox(x0: 0, y0: 0, x1: 595, y1: 842), turn: $0), (box: PdfBox(x0: 30, y0: -20, x1: 430, y1: 580), turn: $0)] }
    /// An F in a frame, 400 by 100: it shows whether it is turned or mirrored.
    let letter = document([(PdfBox(x0: 0, y0: 0, x1: 400, y1: 100), 0)], "0 0 1 RG 0 0 1 rg 4 w 2 2 396 96 re S 20 15 15 70 re f 20 70 60 15 re f 20 42 40 15 re f")

    var s = SignatureStamps()
    let from = document(sheets), pdf = bound(from), all = pdf.pages(), sizes = all.map { pdf.place($0.dict).shown }.map { CGSize(width: $0.width, height: $0.height) }
    for (i, size) in sizes.enumerated() {
        let id = s.place(ink, page: i, at: CGPoint(x: size.width * 0.7, y: size.height * 0.25), on: size)
        s.change(id) { ($0.angle, $0.width) = (CGFloat(i / 2) * 20, 0.25) }
    }
    try! pdf.sign(s.all) { _ in letter }
    for (i, page) in pdf.pages().enumerated() {
        let place = pdf.place(page.dict), objects = pdf[pdf[page.dict["Resources"]!].dict["XObject"]!].dict
        let drawing = pdf[objects["PJMark"]!].dict, n = pdf.list(drawing["Matrix"]).compactMap(\.number)
        let m = PdfMatrix(a: n[0], b: n[1], c: n[2], d: n[3], x: n[4], y: n[5]).then(place.fromShown), box = pdf.box(drawing["BBox"])!
        // Left above, right above, right below, left below, in the page's own points.
        let got = [(box.x0, box.y1), (box.x1, box.y1), (box.x1, box.y0), (box.x0, box.y0)].map { m($0.0, $0.1) }
        let want = s.on(i)[0].corners(on: sizes[i]).map { place.fromScreen(Double($0.x), Double($0.y)) }
        check("page \(i + 1), turned by \(place.turn), signed where it was put", zip(got, want).allSatisfy { hypot($0.x - $1.x, $0.y - $1.y) < 0.01 })
        check("and all of it shows", got.allSatisfy { $0.x > place.box.x0 && $0.x < place.box.x1 && $0.y > place.box.y0 && $0.y < place.box.y1 })
        check("over what the page had", String(decoding: pdf.content(page.dict)!, as: UTF8.self).contains("30 10 re f"))
    }
    let file = FileManager.default.temporaryDirectory.appendingPathComponent("sign-checks-\(UUID().uuidString).pdf")
    defer { try? FileManager.default.removeItem(at: file) }
    try! pdf.write(to: file)
    same("written and read again", try! PdfRaw(file).pages().count, 8)

    // One picture, however often it is there; another colour is another one.
    var many = SignatureStamps(), looks: [Argb] = []
    let first = many.place(ink, page: 0, at: CGPoint(x: 100, y: 100), on: a4)
    many.spread(many[first]!, sizes)
    many.change(many.on(3)[0].id) { $0.color = .black }
    let signed = bound(from)
    try! signed.sign(many.all) {
        looks.append($0.color)
        return letter
    }
    same("made once for each colour", looks, [ink.color, .black])
    var gone = many.all
    gone[0].page = 99
    check("a page that isn't there is left out", (try? bound(from).sign(gone) { _ in letter }) != nil)

    var look = WatermarkLook()
    (look.text, look.pages) = ("COPY", Set(0..<7))
    let marked = bound(from)
    try! marked.mark(look, word: letter, size: PdfSize(width: 400, height: 100))
    let notes = marked.pages().map { marked.watermarks(on: $0.number) }
    check("a note on each page that has it", notes.prefix(7).allSatisfy { $0 == [look.note] } && notes[7].isEmpty)
    let drawn = Set(marked.pages().compactMap { marked[marked[$0.dict["Resources"]!].dict["XObject"] ?? .null].dict["PJMark"]?.ref })
    same("one drawing for all pages of a shape", drawn.count, 4)
    if let n = drawn.first {
        let state = marked[marked[marked[n].dict["Resources"]!].dict["ExtGState"]!].dict["F"].map { marked[$0].dict }
        same("see-through", state?["ca"]?.number, 0.25)
    }
    // A page whose own drawing leaves states open, or closes one too many.
    for draws in ["0.5 0 0 0.5 0 0 cm q 0 0 9 9 re f", "q Q 0.5 0 0 0.5 0 0 cm Q 0 0 9 9 re f", "q BI /W 1 ID Q q EIQ Q EI 0 0 9 9 re f", "(Q \\) Q) Tj /Q gs %Q\nq 0 0 9 9 re f"] {
        let odd = bound(document([(PdfBox(x0: 0, y0: 0, x1: 595, y1: 842), 0)], draws)), n = odd.pages()[0].number
        check("it is odd: \(draws)", PdfReader.even(Data(draws.utf8)) != nil)
        odd.draw(try! odd.drawing(of: letter), over: n)
        let text = odd.content(odd[n].dict)!, mark = text.range(of: Data("/PJMark".utf8))!
        check("nothing stays open or is closed twice after \(draws)", PdfReader.even(text) == nil)
        check("the signature has only its own state after \(draws)", PdfReader.even(text[..<mark.lowerBound] + Data(" Q".utf8)) == nil)
    }
    // Fields and notes lie over what a page draws.
    for (box, turn) in sheets {
        let form = bound(document([(box, turn)])), n = form.pages()[0].number, shown = form.place(form[n].dict).shown, size = CGSize(width: shown.width, height: shown.height)
        let middle = form.place(form[n].dict).fromShown(shown.width / 2, shown.height / 2)
        func note(_ kind: String, _ x: Double, _ y: Double, flags: Int = 4) -> PdfObject {
            .ref(form.add(PdfEntry(object: .dict(["Type": .name("Annot"), "Subtype": .name(kind), "F": .int(flags), "Rect": PdfBox(x0: x - 5, y0: y - 5, x1: x + 5, y1: y + 5).object]))))
        }
        func notes() -> [PdfObject] { form[form[n].dict["Annots"] ?? .null].object.array ?? [] }
        var one = SignatureStamps()
        _ = one.place(Signature(file: URL(fileURLWithPath: "/x.png"), color: Argb(0xFF11_1111), width: 400, height: 100), page: 0, at: CGPoint(x: size.width / 2, y: size.height / 2), on: size)
        form[n].dict["Annots"] = .array([note("Link", middle.x, middle.y), note("Widget", middle.x, middle.y, flags: 2), note("Widget", box.x0 + 6, box.y0 + 6)])
        try! form.sign(one.all) { _ in letter }
        same("no field under it at \(turn)", notes().count, 3)
        form[n].dict["Annots"] = .array([note("Widget", middle.x, middle.y)])
        try! form.sign(one.all) { _ in letter }
        same("over a field at \(turn)", notes().count, 2)
        guard let last = notes().last, let rect = form.box(form[last].dict["Rect"]) else { continue }
        check("in the same place at \(turn)", abs((rect.x0 + rect.x1) / 2 - middle.x) < 0.1 && abs((rect.y0 + rect.y1) / 2 - middle.y) < 0.1)
        let own = one.all[0].size(on: size), wide = turn % 180 == 0 ? own : CGSize(width: own.height, height: own.width)
        check("and as large", abs(rect.width - wide.width) < 0.1 && abs(rect.height - wide.height) < 0.1)
    }
    // Small words on huge paper.
    var small = WatermarkLook()
    (small.text, small.size, small.spacing) = ("secret", 12, 5)
    same("A4 as before", small.places(595, 842, word: PdfSize(width: 30, height: 14)).count, 720)
    let huge = small.places(1e7, 1e7, word: PdfSize(width: 3, height: 14)).count
    check("not without end: \(huge)", huge > 1000 && huge < 6000)
    small.pages = [1]
    let habit = WatermarkLook(note: small.habit)
    check("the text isn't kept", !small.habit.contains("secret") && habit?.size == 12 && habit?.pages == nil)
    // What is asked before a copy takes the place of its document.
    check("nothing to ask", SignatureLoss.words(scanned: false, signed: false, limited: false, attached: false) == nil)
    check("it never had a password", SignatureLoss.words(scanned: false, signed: false, limited: true, attached: false, locked: false)?.contains("password") == false)
    let all4 = SignatureLoss.words(scanned: true, signed: true, limited: true, attached: true) ?? ""
    check("all of it is said", ["scan", "digital signature", "password", "attached"].allSatisfy(all4.contains))
    var there = s.all[0]
    (there.x, there.y) = (0.9, 0.9)
    same("where it is", there.whereabouts, "lower right")
    (there.x, there.y) = (0.5, 0.5)
    same("in the middle", there.whereabouts, "middle")
    // For other programs to open.
    if let shots = ProcessInfo.processInfo.environment["PRINTJET_SHOTS"] {
        let folder = URL(fileURLWithPath: shots)
        try! pdf.write(to: folder.appendingPathComponent("signed.pdf"))
        try! marked.write(to: folder.appendingPathComponent("marked.pdf"))
    }
}

print("\(passed) passed, \(failed) failed")
exit(failed == 0 ? 0 : 1)
