import Foundation

/**
 A camera over a table, worked out on its own and not with MeasurePlane's mathematics: [lean] degrees
 from straight above, [spin] degrees turned, [far] metres from the place [over] it looks at.
 */
struct PinholeCamera {
    var lean: Double, spin: Double, far: Double, over: MeasurePlace
    var size = CGSize(width: 2560, height: 1920)
    var lens = 0.75

    func see(_ p: MeasurePlace) -> CGPoint {
        let dx = p.x - over.x, dy = p.y - over.y, s = spin * .pi / 180, l = lean * .pi / 180
        let x = dx * cos(s) - dy * sin(s), y = dx * sin(s) + dy * cos(s)
        // What is up in the photo is farther away.
        let depth = far - y * sin(l), f = lens * max(size.width, size.height)
        // A photo's place is no more exact than that on Android either.
        return CGPoint(x: Double(Float(size.width / 2 + f * x / depth)), y: Double(Float(size.height / 2 + f * y * cos(l) / depth)))
    }

    func see(_ x: Double, _ y: Double, _ width: Double, _ height: Double) -> Corners {
        Corners([(x, y), (x + width, y), (x + width, y + height), (x, y + height)].map { see(MeasurePlace(x: $0.0, y: $0.1)) })
    }
}
