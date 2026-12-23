import Foundation

// Checks for Measure on the iPhone; run by Tests/run-measure-checks.sh. The same as MeasureTest.kt on Android.

var passed = 0, failed = 0

func check(_ what: String, _ ok: Bool, line: Int = #line) {
    if ok { passed += 1 } else { failed += 1; print("FAILED line \(line): \(what)") }
}
func same<T: Equatable>(_ what: String, _ got: T, _ want: T, line: Int = #line) { check("\(what): got \(got), want \(want)", got == want, line: line) }
func near(_ what: String, _ got: Double, _ want: Double, by: Double, line: Int = #line) { check("\(what): got \(got), want \(want)", abs(got - want) <= by, line: line) }
func percent(_ what: String, _ got: Double, _ want: Double, _ p: Double, line: Int = #line) { near(what, got, want, by: want * p / 100, line: line) }

typealias P = MeasurePlace
func p(_ x: Double, _ y: Double) -> P { P(x: x, y: y) }
func at(_ x: Double, _ y: Double) -> CGPoint { CGPoint(x: x, y: y) }
func area(_ places: [P]) -> Double { Measured(places: places, closed: true).area ?? 0 }
let uk = Locale(identifier: "en_GB")

// MARK: - The surface

// A sheet of A4 beside a table top of 62.5 x 41 cm, however the camera is held.
for lean in [0.0, 20, 45, 60] { for spin in [0.0, 33, -70] { for lens in [0.5, 0.75, 1.5] {
    let camera = PinholeCamera(lean: lean, spin: spin, far: 2 * lens / 0.75, over: p(0.4, 0.2), lens: lens)
    let plane = MeasurePlane(camera.see(0, 0, 0.210, 0.297), width: 0.210, height: 0.297)
    let seen = camera.see(0.25, -0.05, 0.625, 0.41).all, places = seen.compactMap(plane.at), what = "lean \(lean), spin \(spin), lens \(lens)"
    guard places.count == 4 else { check("\(what): a corner is off the surface", false); continue }
    percent(what, places[0].to(places[1]), 0.625, 0.5)
    percent(what, places[1].to(places[2]), 0.41, 0.5)
    percent("\(what), across", places[0].to(places[2]), hypot(0.625, 0.41), 0.5)
    percent("\(what), area", area(places), 0.625 * 0.41, 0.5)
    for (place, there) in zip(places, seen) { near("\(what), and back", plane.toPhoto(place).far(there), 0, by: 0.05) }
} } }

func pixel(_ c: CGPoint) -> CGPoint { at(c.x.rounded(), c.y.rounded()) }
for lean in [0.0, 25, 45] {
    let camera = PinholeCamera(lean: lean, spin: 12, far: 0.75, over: p(0.2, 0.15))
    let plane = MeasurePlane(Corners(camera.see(0, 0, 0.297, 0.210).all.map(pixel)), width: 0.297, height: 0.210)
    let places = camera.see(0.1, 0.22, 0.3, 0.12).all.compactMap { plane.at(pixel($0)) }
    percent("whole pixels, long side at \(lean)", places[0].to(places[1]), 0.3, 0.5)
    percent("whole pixels, short side at \(lean)", places[1].to(places[2]), 0.12, 0.5)
    percent("whole pixels, area at \(lean)", area(places), 0.036, 0.5)
}

let steep = PinholeCamera(lean: 80, spin: 0, far: 1, over: p(0.1, 0.1)), low = MeasurePlane(steep.see(0, 0, 0.210, 0.297), width: 0.210, height: 0.297)
check("the wall behind the table", low.at(at(1280, 0)) == nil)
check("the table", low.at(at(1280, 1900)) != nil)
same("+ is locked there", MeasureOutline().next(at(1280, 0), low), .nothing)

for film in [13.0, 26, 52, 70] { for lean in [0.0, 30, 45, 60] { for known in [MeasureKnown.a4, .letter, .card] {
    let lens = film / 43.27 * 1.25, camera = PinholeCamera(lean: lean, spin: 5, far: 1.2 * lens / 0.75, over: p(0.1, 0.1), lens: lens), told = MeasurePlane.lens(film: film, photo: camera.size)
    let across = camera.see(0, 0, known.long, known.short), upright = camera.see(0, 0, known.short, known.long), what = "\(known.kind) at \(lean) with \(film) mm"
    check("\(what), across", MeasurePlane.shape(across, photo: camera.size, lens: told) > 1)
    check("\(what), upright", MeasurePlane.shape(upright, photo: camera.size, lens: told) < 1)
    check("\(what) fits", known.fits(across, photo: camera.size, lens: told) && known.fits(upright, photo: camera.size, lens: told))
} } }
let photo = CGSize(width: 2560, height: 1920)
near("nothing in the photo: the main camera", MeasurePlane.lens(film: nil, photo: photo), 0.75, by: 0.002)
same("0 stands for not known", MeasurePlane.lens(film: 0, photo: photo), MeasurePlane.lens(film: 26, photo: photo))
check("a square isn't a bank card", !MeasureKnown.card.fits(Corners(CGRect(x: 0, y: 0, width: 100, height: 100)), photo: photo, lens: MeasurePlane.lens(film: nil, photo: photo)))
same("the longer side is the long one", MeasureKnown.own(0.3, 0.2), MeasureKnown(kind: .own, short: 0.2, long: 0.3))

// MARK: - The points. One pixel is a millimetre here.

let flat = MeasurePlane(Corners(CGRect(x: 0, y: 0, width: 210, height: 297)), width: 0.210, height: 0.297)
extension MeasureOutline {
    func tap(_ x: Double, _ y: Double) -> MeasureOutline { plus(near(at(x, y), reach: 16) ?? at(x, y), flat) }
}
func round6(_ all: [Double?]) -> [Double] { all.map { (($0 ?? -1) * 1e6).rounded() / 1e6 } }
let empty = MeasureOutline(), corner = empty.tap(0, 0).tap(300, 0).tap(300, 400)

same("the lines", round6(corner.lengths(flat)), [0.3, 0.4])
check("drawing", corner.drawing)
near("the live line", corner.live(at(300, 150), flat)?.to(p(0.3, 0.4)) ?? -1, 0.25, by: 1e-6)
check("none without a point", empty.live(at(1, 1), flat) == nil)

let closed = corner.tap(10, 10)
check("closed on the first point", closed.closed && !closed.drawing)
near("the closing line counts too", closed.lengths(flat).reduce(0) { $0 + ($1 ?? 0) }, 1.2, by: 1e-6)
near("its area", closed.places(flat).map(area) ?? -1, 0.06, by: 1e-6)
same("then + is locked", closed.tap(500, 500), closed)
let two = empty.tap(0, 0).tap(300, 0)
same("two points enclose nothing", two.tap(0, 0), two)
check("an open line has no area", Measured(places: corner.places(flat) ?? [], closed: false).area == nil)
check("nor do three in a row", Measured(places: [p(0, 0), p(1, 0), p(2, 0)], closed: true).area == nil)

let stopped = corner.tap(305, 395)
check("+ on the last point stops", !stopped.drawing && stopped.spots.count == 3)
same("away from the ends + does nothing", stopped.tap(100, 200), stopped)
same("nor on a point in between", stopped.tap(300, 0), stopped)
same("it goes on", round6(stopped.tap(300, 400).tap(0, 400).lengths(flat)), [0.3, 0.4, 0.3])
let fromFirst = stopped.tap(0, 0)
same("the live line starts at the first point", fromFirst.spots.last?.at, .zero)
same("and closing is at the other end now", fromFirst.next(at(300, 400), flat), .close)
check("the only point: stop", !empty.tap(5, 5).tap(5, 5).drawing)

var o = corner.tap(300, 400).tap(0, 0).tap(0, 500)
same("four points", o.spots.count, 4)
o = o.undo()
check("nothing goes at first", !o.drawing && o.spots.count == 4)
o = o.undo()
same("the newest is the one added at the first point", Set(o.spots.map(\.n)), [1, 2, 3])
o = o.undo()
same("then the last one of before", o.spots.map(\.at), [at(300, 0), .zero])
same("one goes on from what is left", o.next(at(300, 0), flat), .carryOn)
same("to the very first", o.undo().undo(), empty)
same("and nothing after", empty.undo(), empty)
same("a closed shape opens, with all its points", corner.tap(0, 0).undo().spots, corner.spots)
same("then loses one", corner.tap(0, 0).undo().undo().spots.count, 2)

let far = empty.tap(0, 0).tap(60_000, 0)
same("a hundred metres", far.next(at(60_000, 40_000), flat), .add)
same("a millimetre too far", far.next(at(60_000, 40_001), flat), .nothing)
near("the live line stops at what is left", far.live(at(60_000, 90_000), flat)?.to(p(60, 0)) ?? -1, 40, by: 1e-3)
same("too long", far.tap(60_000, 41_000), far)
same("closing would be 150 m", far.tap(60_000, 25_000).next(.zero, flat), .nothing)

let leaning = MeasurePlane(Corners([at(700, 800), at(900, 800), at(1300, 1200), at(300, 1200)]), width: 0.210, height: 0.297)
let spots = [at(800, 60), at(500, 900), at(900, 1000)].enumerated().map { MeasureSpot(at: $1, n: $0 + 1) }
let own = leaning.at(spots[1].at)!.to(leaning.at(spots[2].at)!)
same("a line with an end off the surface has no length", MeasureOutline(spots: spots).lengths(leaning), [nil, own])
same("nor the closing one", MeasureOutline(spots: spots, closed: true).lengths(leaning), [nil, own, nil])
check("and nothing can be drawn", MeasureOutline(spots: spots).places(leaning) == nil)

// MARK: - How exact it is

// Real slips of up to [slip] pixels: most results are off by less than twice what is said, and it isn't said far too big.
var seed: UInt64 = 7
func random() -> Double {
    seed = seed &* 6364136223846793005 &+ 1442695040888963407
    return Double(seed >> 33) / Double(1 << 31) * 2 - 1
}
for lean in [0.0, 40] {
    let camera = PinholeCamera(lean: lean, spin: 10, far: 1.5, over: p(0.4, 0.2)), corners = camera.see(0, 0, 0.297, 0.210)
    let shape = MeasureOutline(spots: camera.see(0.4, 0, 0.6, 0.4).all.enumerated().map { MeasureSpot(at: $1, n: $0 + 1) }, closed: true)
    guard let said = Measured.doubt(shape, corners, width: 0.297, height: 0.210, slip: 4) else { check("no doubt at \(lean)", false); continue }
    let off = (0..<2000).map { _ -> Double in
        // Even in a square of side 2 r, one direction is off by r / √3 on average.
        func slip(_ c: CGPoint) -> CGPoint { at(c.x + random() * 4 * 3.0.squareRoot(), c.y + random() * 4 * 3.0.squareRoot()) }
        var moved = shape
        for i in moved.spots.indices { moved.spots[i].at = slip(moved.spots[i].at) }
        let plane = MeasurePlane(Corners(corners.all.map(slip)), width: 0.297, height: 0.210)
        return abs(Measured(places: moved.places(plane) ?? [], closed: true).total - 2)
    }.sorted()
    check("said \(said) at \(lean), 68 % within \(off[1360]), 95 % within \(off[1900])", off[1360] < said * 1.2 && off[1360] > said * 0.8 && off[1900] < said * 2.4)
}
let near1 = PinholeCamera(lean: 0, spin: 0, far: 0.75, over: p(0.2, 0.15)), away = PinholeCamera(lean: 0, spin: 0, far: 3, over: p(0.2, 0.15))
func doubt(_ c: PinholeCamera) -> Double { Measured.doubt(MeasureOutline(spots: [p(0.05, 0.1), p(0.35, 0.1)].enumerated().map { MeasureSpot(at: c.see($1), n: $0) }), c.see(0, 0, 0.297, 0.210), width: 0.297, height: 0.210, slip: 4) ?? -1 }
check("from farther away it is less exact", doubt(away) > 3 * doubt(near1))
check("none where nothing can be measured", Measured.doubt(MeasureOutline(spots: spots), Corners([at(700, 800), at(900, 800), at(1300, 1200), at(300, 1200)]), width: 0.21, height: 0.297, slip: 4) == nil)
same("in words", [0.0034, 0.0004, 0.012, 1.0].map { MeasureUnit.cm.doubt($0, locale: uk) }, ["0.4 cm", "0.04 cm", "2 cm", "100 cm"])
same("the smallest", MeasureUnit.m.doubt(0.00001, locale: uk), "0.01 m")
same("with a comma", MeasureUnit.cm.doubt(0.003, locale: Locale(identifier: "de_DE")), "0,3 cm")

// MARK: - The numbers

same("cut off, not rounded", MeasureUnit.m.length(1.239, locale: uk), "1.23 m")
same("cm", MeasureUnit.cm.length(1.23999, locale: uk), "123.99 cm")
same("a computer's 29", MeasureUnit.cm.length(0.29, locale: uk), "29.00 cm")
same("mm", MeasureUnit.mm.length(1.239, locale: uk), "1239.00 mm")
same("ft", MeasureUnit.ft.length(1, locale: uk), "3.28 ft")
same("yd", MeasureUnit.yd.length(1, locale: uk), "1.09 yd")
same("one decimal", MeasureUnit.m.length(0.99, decimals: 1, locale: uk), "0.9 m")
same("areas", MeasureUnit.allCases.map { $0.area(2, locale: uk) }, ["2000000.00 mm²", "20000.00 cm²", "2.00 m²", "21.52 ft²", "2.39 yd²"])
same("German", MeasureUnit.m.length(1.239, locale: Locale(identifier: "de_DE")), "1,23 m")
same("who gets feet", ["en_US", "en_GB", "en_CA", "de_DE"].map { MeasureUnit.first(Locale(identifier: $0)) }, [.ft, .ft, .cm, .cm])
same("typed", ["21", "29,7", " 29.7 ", "٢٩٫٧", ".5", "5."].map(MeasureUnit.number), [21, 29.7, 29.7, 29.7, 0.5, 5])
same("not typed", ["", "-1", "1e5", "nan", "0x10", "1.2.3", "abc", ".", "½"].map(MeasureUnit.number), [Double?](repeating: nil, count: 9))

// MARK: - The drawing

let room = Measured(places: [p(0, 0), p(4, 1), p(3.4, 3.4), p(1.8, 3), p(1.6, 3.8), p(-0.8, 3.2)], closed: true)
let open = Measured(places: [p(0, 0), p(1, 0.2), p(1.6, 1.1)], closed: false)
func size(_ s: MeasureSheet, _ lying: Bool) -> CGSize { MeasureDrawing(room, .m, s, lying: lying).size }
same("A4", size(.a4, false), CGSize(width: 595, height: 842))
same("A4, lying", size(.a4, true), CGSize(width: 842, height: 595))
same("Letter", size(.letter, false), CGSize(width: 612, height: 792))
same("Legal, lying", size(.legal, true), CGSize(width: 1008, height: 612))
check("upright", size(.original, false).height >= size(.original, false).width)
check("lying", size(.original, true).height <= size(.original, true).width)

for m in [room, open, Measured(places: [p(0, 0), p(0, 0.5)], closed: false), Measured(places: [p(0, 0), p(0, 0), p(1, 0)], closed: false)] {
    for sheet in MeasureSheet.allCases { for lying in [false, true] {
        let d = MeasureDrawing(m, .cm, sheet, lying: lying, locale: uk), what = "\(m.places.count) points, \(sheet), \(lying ? "lying" : "upright")"
        let free = min(d.size.width, d.size.height) / 360 * 20
        check("\(what): on the sheet", d.points.allSatisfy { $0.x > free && $0.x < d.size.width - free && $0.y > free && $0.y < d.totalsTop - free })
        let a = d.points[0], b = d.points[1]
        check("\(what): the first line is parallel to a side", min(abs(a.x - b.x), abs(a.y - b.y)) < 1e-6)
        same("\(what): each line has its length", d.labels.count, d.lines.count)
        check("\(what): never upside down", d.labels.allSatisfy { $0.angle >= -90 && $0.angle <= 90.5 })
        // In proportion.
        let by = zip(d.lines, m.lines).compactMap { $1.0 == $1.1 ? nil : $0.0.far($0.1) / $1.0.to($1.1) }
        check("\(what): to scale", (by.max() ?? 0) - (by.min() ?? 0) < 1e-6 * (by.max() ?? 1))
    } }
}
// The lengths of a square stand outside it, whichever way round it was drawn.
let square = [p(0, 0), p(1, 0), p(1, 1), p(0, 1)]
for places in [square, square.reversed()] {
    let d = MeasureDrawing(Measured(places: places, closed: true), .m, .a4, lying: false, locale: uk), x = d.points.map(\.x).reduce(0, +) / 4, y = d.points.map(\.y).reduce(0, +) / 4
    for l in d.labels {
        let up = (l.angle - 90) * .pi / 180, side = l.above ? 1.0 : -1.0, there = at(l.at.x + cos(up) * 5 * side, l.at.y + sin(up) * 5 * side)
        check("outside: \(l)", there.far(at(x, y)) > l.at.far(at(x, y)))
    }
    same("what it says", d.description, "Drawing. Total length = 4.00 m. Area = 1.00 m²")
}
same("an open one", MeasureDrawing(open, .m, .a4, lying: false, locale: uk).area, nil)

print("\(passed) passed, \(failed) failed")
if failed > 0 { exit(1) }
