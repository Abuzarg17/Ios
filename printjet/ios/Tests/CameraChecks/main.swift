import Foundation

var failed = 0, passed = 0
func check(_ what: String, _ ok: Bool, line: Int = #line) {
    if ok { passed += 1 } else { failed += 1; print("FAILED line \(line): \(what)") }
}
func same<T: Equatable>(_ what: String, _ got: T, _ want: T, line: Int = #line) { check("\(what): got \(got), want \(want)", got == want, line: line) }
func near(_ what: String, _ got: CGFloat, _ want: CGFloat, line: Int = #line) { check("\(what): got \(got), want \(want)", abs(got - want) < 0.01, line: line) }

func box(_ l: Double, _ t: Double, _ r: Double, _ b: Double) -> Corners { Corners(CGRect(x: l, y: t, width: r - l, height: b - t)) }
func sized(_ f: CGRect, _ by: CGFloat) -> Corners { Corners(CGRect(x: f.midX - f.width * by / 2, y: f.midY - f.height * by / 2, width: f.width * by, height: f.height * by)) }

// MARK: - Big enough

let size = CGSize(width: 300, height: 400)
same("65 % wide", CameraRules.fit(box(50, 100, 245, 200), size), .good)
same("64 % wide", CameraRules.fit(box(50, 100, 242, 200), size), .far)
same("65 % high", CameraRules.fit(box(100, 50, 200, 310), size), .good)
same("64 % high", CameraRules.fit(box(100, 50, 200, 306), size), .far)
same("nothing", CameraRules.fit(nil, size), CameraFit.none)

let frame = CGRect(x: 40, y: 100, width: 300, height: 190)
same("as the frame", CameraRules.fit(sized(frame, 1), in: frame), .good)
same("0.81", CameraRules.fit(sized(frame, 0.81), in: frame), .good)
same("too small in both", CameraRules.fit(sized(frame, 0.79), in: frame), .far)
same("small in one direction only", CameraRules.fit(box(40, 150, 340, 240), in: frame), .good)
same("1.14", CameraRules.fit(sized(frame, 1.14), in: frame), .good)
same("larger than the frame allows", CameraRules.fit(sized(frame, 1.16), in: frame), CameraFit.none)
same("beside it", CameraRules.fit(box(100, 100, 400, 290), in: frame), CameraFit.none)

// MARK: - Frames

let card = CameraRules.frame(.card, CGSize(width: 411, height: 548))!
near("40 to each side", card.minX, 40)
near("its height", card.height, 331 * 0.631)
near("in the middle", card.midY, 274)
let passport = CameraRules.frame(.passport, CGSize(width: 411, height: 548))!
near("120 less than the picture", passport.height, 428)
near("its width", passport.width, 428 / 1.42)
let narrow = CameraRules.frame(.passport, CGSize(width: 300, height: 900))!
near("never wider than 80 less", narrow.width, 220)
let wide = CameraRules.frame(.card, CGSize(width: 480, height: 360))!
check("it stays in a wide picture", wide.minY >= 39.9 && wide.minX >= 39.9)
check("no frame for a page", CameraRules.frame(.page, size) == nil && CameraRules.frame(.card, CGSize(width: 60, height: 60)) == nil)

let ex = CGRect(x: 0.2, y: 0.4, width: 0.5, height: 0.2), least = CGSize(width: 0.1, height: 0.1)
func nears(_ what: String, _ a: CGRect, _ l: CGFloat, _ t: CGFloat, _ r: CGFloat, _ b: CGFloat, line: Int = #line) {
    check("\(what): \(a)", abs(a.minX - l) < 1e-6 && abs(a.minY - t) < 1e-6 && abs(a.maxX - r) < 1e-6 && abs(a.maxY - b) < 1e-6, line: line)
}
nears("moved, and it stays inside", CameraRules.pulled(ex, .all, by: CGSize(width: 0.9, height: -0.9), least: least), 0.5, 0, 1, 0.2)
nears("a corner", CameraRules.pulled(ex, .topLeft, by: CGSize(width: -0.1, height: 0.05), least: least), 0.1, 0.45, 0.7, 0.6)
nears("never too small", CameraRules.pulled(ex, .bottomRight, by: CGSize(width: -1, height: -1), least: least), 0.2, 0.4, 0.3, 0.5)
nears("nor outside", CameraRules.pulled(ex, .topRight, by: CGSize(width: 1, height: -1), least: least), 0.2, 0, 1, 0.6)
let held = CGRect(x: 40, y: 100, width: 300, height: 100)
check("held", CameraRules.grip(held, at: CGPoint(x: 60, y: 110)) == .topLeft && CameraRules.grip(held, at: CGPoint(x: 190, y: 150)) == .all && CameraRules.grip(held, at: CGPoint(x: 190, y: 20)) == nil)

// MARK: - Steady

func p(_ x: Double, _ y: Double = 240) -> CGPoint { CGPoint(x: x, y: y) }
var s = CameraSteady()
for t in stride(from: 0, through: 900, by: 100) { same("not yet at \(t)", s.see(p(320 + Double(t % 300) / 100 * 5), t), .moving) }
same("after a second within 12", s.see(p(325), 1000), .steady)
same("up to 0.3 s without it change nothing", s.see(nil, 1300), .steady)
same("0.301 s", s.see(nil, 1301), .lost)
same("then it begins again", s.see(p(325), 1400), .moving)

s = CameraSteady()
for t in stride(from: 0, through: 1000, by: 100) { _ = s.see(p(100), t) }
same("once still, 36 are a hand's shaking", s.see(p(136), 1100), .steady)
same("37 is lost", s.see(p(137.5), 1200), .lost)
for t in stride(from: 1300, through: 2100, by: 100) { same("again at \(t)", s.see(p(137.5), t), .moving) }
same("still elsewhere", s.see(p(137.5), 2200), .steady)

s = CameraSteady()
for t in stride(from: 0, through: 900, by: 100) { _ = s.see(p(100), t) }
same("13 before it is still", s.see(p(113), 1000), .moving)
for t in stride(from: 1100, through: 1900, by: 100) { same("the second again at \(t)", s.see(p(113), t), .moving) }
same("a second later", s.see(p(113), 2000), .steady)
same("after it was gone", s.see(p(300), 3000), .moving)

// MARK: - The shutter

final class Try {
    var now = 0
    var auto: CameraShutter
    var steps: [(at: Int, step: CameraShutter.Step)] = []
    init(waits: Bool = false) { auto = CameraShutter(0, waits: waits) }
    @discardableResult
    func show(_ at: CGPoint?, _ fit: CameraFit, _ ms: Int) -> Try {
        let end = now + ms
        while now < end {
            auto.see(at, fit, now)
            let step = auto.at(now)
            steps.append((now, step))
            if step.take { auto.took(now) }
            now += 50
        }
        return self
    }
    var taken: [Int] { steps.filter(\.step.take).map(\.at) }
    func first(_ which: (CameraShutter.Step) -> Bool) -> Int? { steps.first { which($0.step) }?.at }
}
let here = p(320)

var t = Try().show(here, .good, 20_000)
same("a second of stillness, then three steps", t.taken, [1000 + 3 * 950])
same("3", t.first { $0.count == 3 }, 1000)
same("2", t.first { $0.count == 2 }, 1950)
same("1", t.first { $0.count == 1 }, 2900)
check("nothing but 3-2-1", Set(t.steps.compactMap(\.step.count)) == [1, 2, 3])
same("not taken twice", t.steps.last?.step.tip, .taken)

same("a shaking hand", Try().show(here, .good, 2000).show(p(340), .good, 300).show(here, .good, 1700).taken, [3850])
same("the next page", Try().show(here, .good, 5000).show(nil, .none, 700).show(here, .good, 5000).taken.count, 2)
same("pushed away counts too", Try().show(here, .good, 5000).show(p(360), .good, 5000).taken.count, 2)
same("a hand before it for a moment doesn't", Try().show(here, .good, 5000).show(nil, .none, 400).show(here, .good, 5000).taken.count, 1)
same("0.25 s without it are ignored", Try().show(here, .good, 2000).show(nil, .none, 250).show(here, .good, 1650).taken, [3850])
t = Try().show(here, .good, 2000).show(nil, .none, 400)
check("lost: no count", t.taken.isEmpty && t.steps.last?.step.count == nil)
t = Try().show(here, .good, 2000).show(here, .far, 1000)
check("at once when it is too far", t.steps.first { $0.at == 2000 }?.step.count == nil && t.taken.isEmpty)
same("closer", t.steps.last?.step.tip, .closer)
t = Try().show(nil, .none, 6000)
same("after five seconds it says so", t.first { $0.tip == .notFound }, 5000)
same("and stops when they are there", t.show(here, .good, 1000).steps.last?.step.tip, .still)
same("something beside the frame isn't it", Try().show(here, .none, 6000).steps.last?.step.tip, .notFound)
t = Try()
for i in 0..<20 { t.show(here, i % 2 == 0 ? .good : .far, 100) }
check("the words don't flicker", t.steps.allSatisfy { $0.step.tip == .looking })
t = Try(waits: true).show(here, .good, 6000)
check("the back waits until the card was turned", t.taken.isEmpty)
same("then it goes", t.show(nil, .none, 700).show(here, .good, 5000).taken.count, 1)
t = Try().show(here, .good, 5000)
for _ in 0..<3 { t.show(p(400), .good, 300).show(here, .good, 5000) }
same("one wrong look isn't another page", t.taken.count, 1)
same("now it is another", t.show(p(400), .good, 5000).taken.count, 2)
t = Try().show(here, .good, 5000)
t.now += 10_000
t.auto.resumed(t.now)
same("not again after a question", t.show(here, .good, 6000).taken.count, 1)
t = Try().show(here, .good, 5000)
for _ in 0..<100 { _ = t.auto.at(t.now); t.now += 50 }
same("not again when no pictures came for a while", t.show(here, .good, 6000).taken.count, 1)

var shown = CameraHeld()
shown.see(box(0, 0, 1, 1), 1000)
shown.see(nil, 1300)
check("one look without it changes nothing", shown.paper != nil)
shown.see(nil, 1301)
check("then it goes", shown.paper == nil)

// MARK: - Zoom, room, light

same("2x", CameraRules.nextZoom(1), 2)
same("back from 2x", CameraRules.nextZoom(2), 1)
same("back from a pinch", CameraRules.nextZoom(1.3), 1)
same("back from 0.5x", CameraRules.nextZoom(0.5), 1)
same("at most 2.5x", CameraRules.zoom(7, least: 0.5, most: 10), 2.5)
same("the camera can't do more", CameraRules.zoom(7, least: 1, most: 2), 2)
same("nor less", CameraRules.zoom(0.1, least: 0.5, most: 10), 0.5)
same("nor anything", CameraRules.zoom(2, least: 1, most: 1), 1)
same("whole", CameraRules.zoomText(2), "2x")
same("in between", CameraRules.zoomText(1.34), "1.3x")
same("room", CameraRules.needed(1000), 3000 + 50 * 1024 * 1024)
same("the light's order", CameraFlash.allCases.map(\.next), [.on, .off, .auto])

// MARK: - What is meant

let live = box(0.1, 0.1, 0.9, 0.9), close = box(0.12, 0.1, 0.91, 0.92), other = box(0.3, 0.3, 0.6, 0.6)
same("the photo's own", CameraRules.meant(live: live, found: close), close)
same("what the user saw", CameraRules.meant(live: live, found: other), live)
same("only live", CameraRules.meant(live: live, found: nil), live)
same("only found", CameraRules.meant(live: nil, found: other), other)
same("neither", CameraRules.meant(live: nil, found: nil), nil)
same("a card beside the frame: the frame", CameraRules.meant(.card, live: nil, found: other, frame: live), live)
same("a card in it", CameraRules.meant(.card, live: nil, found: close, frame: live), close)
same("a page needs no frame", CameraRules.meant(.page, live: nil, found: other, frame: nil), other)
same("a photo has none", CameraRules.meant(.none, live: live, found: close, frame: nil), nil)

// MARK: - Modes and habits

same("the strip", CameraMode.strip { _ in true }.map(\.label), ["QR code", "Documents", "ID card", "Passport", "Signature", "Receipt", "Area", "Count", "Math"])
same("without AI", CameraMode.strip { ![.count, .maths, .receipt].contains($0) }.map(\.label), ["QR code", "Documents", "ID card", "Passport", "Signature", "Area"])
same("a passport", CameraMode.of(.idCard, .passport), .passport)
same("a card", CameraMode.of(.idCard, nil), .idCard)
check("none", CameraMode.of(.pages, nil) == nil && CameraMode.of(.pages, .addPage) == nil)
same("photos can be chosen", CameraMode.allCases.filter(\.gallery), [.documents, .signature])

let name = "printjet-camera-checks-\(UUID().uuidString)", store = UserDefaults(suiteName: name)!
same("nobody's camera changes by itself", CameraChoice.chosen(store), .apple)
let habits = CameraHabits(store: store)
check("at first", habits.auto && habits.flash == .auto && !habits.grid)

// MARK: - Where things lie

// A camera picture 40 x 20, a white spot at its left upper corner; one pixel is four bytes, a row has 8 spare ones.
let row = 40 * 4 + 8
var bytes = [UInt8](repeating: 0, count: row * 20)
for y in 0..<4 { for x in 0..<8 { for c in 0..<3 { bytes[y * row + x * 4 + c] = 255 } } }
bytes[row * 19 + 39 * 4 + 2] = 255
for (turn, w, h, spot) in [(0, 40, 20, (0, 0)), (90, 20, 40, (19, 0)), (180, 40, 20, (39, 19)), (270, 20, 40, (0, 39))] {
    let r = bytes.withUnsafeBytes { CameraFrame.raster($0.baseAddress!, stride: row, width: 40, height: 20, turn: turn) }
    same("size at \(turn)", [r.width, r.height], [w, h])
    same("the spot at \(turn)", r.pixels[spot.1 * w + spot.0], 0xFFFF_FFFF)
    same("red opposite at \(turn)", r.pixels[(h - 1 - spot.1) * w + (w - 1 - spot.0)], 0xFFFF_0000)
}
let half = bytes.withUnsafeBytes { CameraFrame.raster($0.baseAddress!, stride: row, width: 40, height: 20, turn: 90, edge: 20) }
same("half", [half.width, half.height], [10, 20])
same("averaged", half.pixels[19 * 10], 0xFF3F_0000)

// A sheet on a dark table, seen by the camera lying on its side, is found where it is on the screen.
let W = 960, H = 720
var table = [UInt8](repeating: 60, count: W * H * 4)
for y in 0..<H { for x in 0..<W where (150...820).contains(x) && (120...610).contains(y) { for c in 0..<3 { table[(y * W + x) * 4 + c] = 235 } } }
let began = Date(), seen = table.withUnsafeBytes { CameraFrame.raster($0.baseAddress!, stride: W * 4, width: W, height: H, turn: 90) }
let found = ScanPaperFinder.find(seen)?.parts(of: CGSize(width: seen.width, height: seen.height))
print("a look takes \(Int(Date().timeIntervalSince(began) * 1000)) ms, unoptimised")
let want = Corners(CGRect(x: 109.0 / 720, y: 150.0 / 960, width: 491.0 / 720, height: 671.0 / 960))
check("the sheet: got \(String(describing: found))", found.map { zip($0.all, want.all).allSatisfy { hypot($0.x - $1.x, $0.y - $1.y) < 0.015 } } == true)

// MARK: - The photos of a visit

let root = FileManager.default.temporaryDirectory.appendingPathComponent(name, isDirectory: true)
@MainActor func visit() async {
    var number = 0
    func new(_ mode: CameraMode, limit: Int = 50, work: StandWork = StandWork(), room: Int64? = 1 << 40, done: @escaping ([CameraShot]) -> Void) -> (CameraModel, URL) {
        number += 1
        let dir = root.appendingPathComponent("\(number)", isDirectory: true)
        return (CameraModel(mode: mode, limit: limit, dir: dir, work: work, habits: habits, room: { room }, onDone: done), dir)
    }
    func settled(_ until: () -> Bool) async { for _ in 0..<1000 where !until() { try? await Task.sleep(nanoseconds: 2_000_000) } }
    func there(_ dir: URL) -> Int { ((try? FileManager.default.contentsOfDirectory(atPath: dir.path)) ?? []).count }

    let lens = StandLens(), work = StandWork()
    work.finds = close
    var got: [[CameraShot]] = []
    var (m, dir) = new(.documents, work: work) { got.append($0) }
    m.take(lens, live: live, frame: nil)
    m.take(lens, live: live, frame: nil)
    await settled { !m.taking }
    same("one at a time", lens.takes, 1)
    same("a photo with its corners", m.shots.map(\.seen), [close])
    same("a flash", m.flashes, 1)
    m.take(lens, live: nil, frame: nil)
    await settled { !m.taking }
    m.finish()
    m.finish()
    check("handed over once", got.count == 1 && got[0].count == 2 && there(dir) == 2)

    lens.fails = true
    (m, dir) = new(.documents, work: work) { got.append($0) }
    m.take(lens, live: nil, frame: nil)
    await settled { !m.taking }
    check("a camera that fails", m.shots.isEmpty && m.message != nil && !m.isClosed)
    lens.fails = false
    m.take(lens, live: nil, frame: nil)
    await settled { !m.taking }
    check("the next works", m.shots.count == 1 && m.message == nil)
    m.close()
    await settled { !FileManager.default.fileExists(atPath: dir.path) }
    check("closed: photos are gone, and who asked hears it", got.count == 2 && got[1].isEmpty && !FileManager.default.fileExists(atPath: dir.path))

    (m, dir) = new(.documents, work: work) { got.append($0) }
    m.take(lens, live: nil, frame: nil)
    await settled { !m.taking }
    m.abandon()
    await settled { !FileManager.default.fileExists(atPath: dir.path) }
    check("another mode: photos go, and nobody is told", got.count == 2 && m.isClosed && !FileManager.default.fileExists(atPath: dir.path))

    lens.holds = true
    (m, dir) = new(.documents, work: work) { got.append($0) }
    m.take(lens, live: nil, frame: nil)
    m.close()
    lens.holds = false
    await settled { !m.taking }
    try? await Task.sleep(nanoseconds: 30_000_000)
    check("a photo still being taken goes too", !FileManager.default.fileExists(atPath: dir.path) && got.count == 3)

    (m, dir) = new(.documents, work: work, room: 1000) { got.append($0) }
    let takes = lens.takes
    m.take(lens, live: nil, frame: nil)
    check("a full phone", m.noRoom && lens.takes == takes && !m.taking)
    (m, dir) = new(.photo, limit: 1, room: nil) { got.append($0) }
    m.take(lens, live: nil, frame: nil)
    await settled { m.isClosed }
    check("the last one that is wanted ends it, with no corners", got.count == 4 && got[3].map(\.seen) == [nil])

    (m, dir) = new(.receipt, work: work) { got.append($0) }
    m.take(lens, live: nil, frame: nil)
    await settled { !m.taking }
    m.finish()
    await settled { m.isClosed }
    check("a receipt is straightened, and its photo is gone", work.straightened == 1 && got[4].map(\.seen) == [nil] && there(dir) == 1)
    work.refuses = true
    (m, dir) = new(.receipt, work: work) { got.append($0) }
    m.take(lens, live: nil, frame: nil)
    await settled { !m.taking }
    m.finish()
    await settled { m.isClosed }
    check("or stays as it is", got[5].count == 1 && there(dir) == 1)

    let good = root.appendingPathComponent("good.jpg"), bad = root.appendingPathComponent("bad.jpg")
    try? Data([7]).write(to: good)
    try? Data([1]).write(to: bad)
    (m, dir) = new(.documents, work: work) { got.append($0) }
    m.choose([good, bad])
    await settled { !m.finishing }
    check("one that can't be read: it says so and stays open", m.message == "A picture can't be read." && m.shots.count == 1 && m.shots[0].chosen && !m.isClosed && there(dir) == 1)
    check("nothing is left where they came from", there(root) == number - 3 || !FileManager.default.fileExists(atPath: bad.path))
    m.choose([], missing: 2)
    await settled { !m.finishing }
    check("some that couldn't be had", m.message == "2 pictures can't be read." && !m.isClosed)
    m.finish()
    same("then all go", got.last?.count, 1)

    m.chooseAuto(false)
    m.nextFlash()
    m.toggleGrid()
    check("remembered", !habits.auto && habits.flash == .on && habits.grid)
    CameraChoice.own.choose(store)
    same("chosen", CameraChoice.chosen(store), .own)
}
await visit()
try? FileManager.default.removeItem(at: root)
UserDefaults.standard.removePersistentDomain(forName: name)
print("Camera: \(passed) passed, \(failed) failed")
exit(failed == 0 ? 0 : 1)
