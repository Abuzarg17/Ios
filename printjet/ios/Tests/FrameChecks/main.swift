import Foundation

// Checks for the frame over a picture, zooming and colours; run by Tests/run-frame-checks.sh.

var passed = 0, failed = 0

func check(_ what: String, _ ok: Bool, line: Int = #line) {
    if ok { passed += 1 } else { failed += 1; print("FAILED line \(line): \(what)") }
}

func same<T: Equatable>(_ what: String, _ got: T, _ want: T, line: Int = #line) {
    check("\(what): got \(got), want \(want)", got == want, line: line)
}

func near(_ what: String, _ got: CGFloat, _ want: CGFloat, by: CGFloat = 0.01, line: Int = #line) {
    check("\(what): got \(got), want \(want)", abs(got - want) <= by, line: line)
}

func near(_ what: String, _ got: CGPoint, _ want: CGPoint, by: CGFloat = 0.01, line: Int = #line) {
    check("\(what): got \(got), want \(want)", got.far(want) <= by, line: line)
}

func at(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: x, y: y) }

// The frame: what each grip moves, and where it stops.
do {
    let photo = CGSize(width: 1000, height: 1000)
    let frame = Corners([at(200, 100), at(800, 150), at(850, 900), at(150, 850)])
    func pulled(_ grip: Corners.Grip, _ x: CGFloat, _ y: CGFloat) -> Corners { frame.pulled(grip, CGSize(width: x, height: y), in: photo, apart: 12) }
    func with(_ change: (inout Corners) -> Void) -> Corners { var f = frame; change(&f); return f }

    same("a corner", pulled(.topLeft, 10, 20), with { $0.topLeft = at(210, 120) })
    same("a side only goes across", pulled(.right, -10, 500), with { $0.topRight = at(790, 150); $0.bottomRight = at(840, 900) })
    same("a side stops at the edge", pulled(.top, 0, -400), with { $0.topLeft = at(200, 0); $0.topRight = at(800, 0) })
    same("the whole frame keeps its shape at the edge", pulled(.all, 900, -900), Corners(frame.all.map { at($0.x + 150, $0.y - 100) }))
    same("a corner can't cross the frame", pulled(.topLeft, 700, 700), frame)
    same("nor come too close to the next", pulled(.topLeft, 595, 45), frame)
    check("almost a straight line", !with { $0.topLeft = at(490, 480) }.isSound())
    check("a small square", Corners(whole: CGSize(width: 10, height: 10)).isSound())

    same("nothing pulled", frame.pulledFar(.topLeft, .zero, in: photo, apart: 12), frame)
    let far = frame.pulledFar(.topLeft, CGSize(width: 700, height: 700), in: photo, apart: 12)
    check("a corner goes along its limit with the finger", far.map { $0.isSound(apart: 12) && $0.topLeft.x > 300 && $0.topLeft.x < 600 } == true)

    same("a corner before a side", frame.grip(at: at(205, 110), reach: 24), .topLeft)
    same("a side", frame.grip(at: at(500, 130), reach: 24), .top)
    same("nothing near", frame.grip(at: at(350, 300), reach: 24), nil)
    same("the middle", frame.grip(at: at(500, 500), reach: 24), .all)
    let size = frame.size
    near("as wide as its longer edge", size.width, at(150, 850).far(at(850, 900)))
    near("as high as its longer edge", size.height, at(200, 100).far(at(150, 850)), by: 2)
    same("the box around it", frame.box, CGRect(x: 150, y: 100, width: 700, height: 800))
    same("twice as large", Corners(whole: CGSize(width: 10, height: 20)).scaled(2), Corners(whole: CGSize(width: 20, height: 40)))
    if let json = try? JSONEncoder().encode(frame) { same("kept and read again", try? JSONDecoder().decode(Corners.self, from: json), frame) } else { check("kept", false) }
}

// Zooming: a place on the picture stays the same place.
do {
    // 200 x 100 in a square of 400: twice as large, with 100 points free above and below.
    var zoom = ZoomPlace()
    zoom.hold(CGSize(width: 200, height: 100), margin: 0)
    zoom.resize(CGSize(width: 400, height: 400))
    near("where a tap is", zoom.toPicture(at(100, 150)), at(50, 25))
    check("on the picture", zoom.isOnPicture(at(100, 150)))
    check("beside the picture", !zoom.isOnPicture(at(100, 50)))
    zoom.by(5, around: at(120, 180))
    near("what is under the fingers stays there", zoom.toPicture(at(120, 180)), at(60, 40))
    zoom.reset()
    zoom.by(2.5, around: at(100, 150))
    near("but it leaves no gap above", zoom.corner.y, 0)
    near("and back", zoom.toScreen(zoom.toPicture(at(60, 30))), at(60, 30))
    zoom.reset()
    same("fitted again", zoom.level, 1)

    zoom.by(4, around: at(300, 230))
    let middle = zoom.toPicture(at(200, 200))
    zoom.resize(CGSize(width: 900, height: 600))
    same("another window: as large as before", zoom.level, 4)
    near("another window: the same place in the middle", zoom.toPicture(at(450, 300)), middle, by: 0.1)

    var three = ZoomPlace(most: 3)
    three.hold(CGSize(width: 200, height: 100), margin: 0)
    three.resize(CGSize(width: 400, height: 400))
    for _ in 0..<3 { three.by(2, around: at(200, 200)) }
    same("no further than the limit", three.level, 3)
    three.by(1, around: at(200, 200), pan: at(5000, 5000))
    near("moved no further than its edge", three.corner.x, 0, by: 0.5)
    three.by(0.01, around: at(200, 200))
    same("no smaller than fitted", three.level, 1)
    near("in the middle again", three.corner, at(0, 100))

    var framed = ZoomPlace()
    framed.hold(CGSize(width: 200, height: 100), margin: 24)
    framed.resize(CGSize(width: 400, height: 400))
    near("room around it for the grips", framed.box.minX, 24)
    near("on both sides", framed.box.maxX, 376)
    let half = framed.towards({ var z = framed; z.by(3, around: at(200, 200)); return z }(), 0.5)
    near("half of the way", half.level, 2)
}

// Colours as Android writes them.
do {
    let yellow = Argb(0xFFDD_F145)
    same("with a sign", yellow.stored, -2_231_995)
    same("and back", Argb(stored: -2_231_995), yellow)
    same("black", Argb.black.stored, -16_777_216)
    same("from parts", Argb(red: 1, green: 0, blue: 0), Argb(0xFFFF_0000))
    same("half see-through", yellow.opacity(0.5).value, 0x80DD_F145)
    near("red", yellow.red, 221.0 / 255)
    check("dark letters on yellow", yellow.isLight)
    check("light letters on blue", !Argb(0xFF10_269A).isLight)
    check("a see-through black counts as light", Argb.black.opacity(0.2).isLight)
}

print("\(passed) passed, \(failed) failed")
exit(failed == 0 ? 0 : 1)
