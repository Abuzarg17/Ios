import Foundation

/// Made-up pages, bent in a known way and seen by a camera from a known place: every point of the photo is known on the page.
enum Bent {
    enum Kind: CaseIterable { case text, small, twoColumns, large, table, photoAndLines, spread, ruled, slanted, handwriting, photo, empty, fewLines, drawing }

    /// A flat page of 1500 x 2100 pixels.
    static func page(_ kind: Kind) -> ScanRaster {
        let p = ScanRaster(width: 1500, height: 2100, filled: MadeUp.rgb(250, 248, 243))
        var seed = 100
        func lines(_ left: Double, _ right: Double, _ top: Double, _ bottom: Double, _ size: Double) {
            var y = top + size, n = 0
            while y < bottom {
                let end = n % 7 == 6 ? left + (right - left) * 0.5 : right
                MadeUp.line(p, left + (n % 7 == 0 ? size * 1.5 : 0), y, to: end, size * 0.72, MadeUp.ink, seed: seed)
                seed += 1
                n += 1
                y += size * 1.45
            }
        }
        func photo(_ l: Double, _ t: Double, _ r: Double, _ b: Double) {
            for y in Int(t)..<Int(b) { let k = (Double(y) - t) / (b - t); MadeUp.fill(p, l, Double(y), r - l, 1, MadeUp.rgb(Int(80 + 110 * k), Int(130 + 40 * k), Int(190 - 100 * k))) }
            var chance = ScanChance(seed: 1)
            for _ in 0..<60 {
                let c = MadeUp.rgb(Int(chance.next() * 200), Int(chance.next() * 200), Int(chance.next() * 200))
                MadeUp.disc(p, l + 60 + Double(chance.next()) * (r - l - 120), t + 60 + Double(chance.next()) * (b - t - 120), 8 + Double(chance.next()) * 50, c)
            }
        }
        var chance = ScanChance(seed: 9)
        switch kind {
        case .text:
            MadeUp.line(p, 160, 240, to: 700, 50, MadeUp.ink)
            lines(160, 1340, 300, 1940, 34)
        case .small: lines(130, 1370, 130, 1970, 24)
        case .large: lines(140, 1360, 160, 1950, 84)
        case .twoColumns:
            lines(120, 710, 160, 1950, 29)
            lines(790, 1380, 160, 1950, 29)
        case .spread:
            lines(90, 680, 160, 1950, 28)
            lines(820, 1410, 160, 1950, 28)
        case .table:
            let c = MadeUp.rgb(60, 60, 60)
            for r in 0...24 { MadeUp.fill(p, 150, Double(200 + r * 70) - 1.5, 1200, 3, c) }
            for k in 0...4 { MadeUp.fill(p, Double(150 + k * 300) - 1.5, 200, 3, 24 * 70, c) }
            for r in 0..<24 { for k in 0..<4 { MadeUp.line(p, Double(170 + k * 300), Double(247 + r * 70), to: Double(170 + k * 300) + (k == 0 ? 220 : 120), 24, MadeUp.ink, seed: r * 4 + k) } }
        case .photoAndLines:
            photo(160, 180, 1340, 1250)
            lines(160, 1340, 1300, 1920, 34)
        case .photo: photo(60, 60, 1440, 2040)
        case .ruled:
            for n in 0..<24 { MadeUp.fill(p, 0, Double(230 + n * 75) - 1.5, 1500, 3, MadeUp.rgb(150, 170, 200)) }
            for n in 0..<20 { MadeUp.line(p, 180, Double(222 + n * 75) - Double(chance.next() * 6), to: 1150, 34, MadeUp.rgb(40, 60, 160), seed: n) }
        case .slanted:
            // Flat, but not what one expects of lines: text at different angles.
            for (k, turn) in [-8.0, 5, 0, 11].enumerated() {
                let part = ScanRaster(width: 1100, height: 320, filled: MadeUp.rgb(250, 248, 243))
                for n in 0..<6 { MadeUp.line(part, 20, Double(40 + n * 50), to: 1080, 24, MadeUp.ink, seed: k * 10 + n) }
                let a = turn * .pi / 180, cy = 300 + Double(k) * 480
                for y in max(0, Int(cy) - 260)..<min(2100, Int(cy) + 260) {
                    for x in 0..<1500 {
                        let dx = Double(x) - 750, dy = Double(y) - cy, u = dx * cos(a) + dy * sin(a) + 550, v = -dx * sin(a) + dy * cos(a) + 160
                        if u > 0, u < 1099, v > 0, v < 319 { p[x, y] = part.between(Float(u), Float(v)) }
                    }
                }
            }
        case .handwriting:
            for n in 0..<20 {
                let up = (Double(chance.next()) - 0.5) * 0.09, wave = 8 + Double(chance.next()) * 14, phase = Double(chance.next()) * 6
                var x = 150 + Double(chance.next()) * 60
                while x < 1200 {
                    MadeUp.line(p, x, 240 + Double(n) * 86 + (x - 150) * up + wave * sin(x / 160 + phase), to: x + 110, 34, MadeUp.ink, seed: Int(x) + n)
                    x += 125
                }
            }
        case .drawing:
            for _ in 0..<40 {
                let x = Double(chance.next()) * 1200, y = Double(chance.next()) * 1800, r = 60 + Double(chance.next()) * 500
                MadeUp.ring(p, x, y, r, 5, MadeUp.ink)
            }
        case .fewLines: lines(160, 1340, 300, 440, 34)
        case .empty: break
        }
        return p
    }

    /// How a page lies: its slope (up from the table, in radians) at each part of its width; the camera's turns in degrees, its distance in page heights.
    struct Pose {
        var name: String, pitch = 0.0, yaw = 0.0, roll = 0.0, far = 1.35, lens = 0.75
        var slope: @Sendable (Double) -> Double
    }

    /// As a book's page: steep at the fold (left), then falling a little to the outer edge.
    static let book: @Sendable (Double) -> Double = { 0.95 * exp(-$0 / 0.16) - 0.22 * $0 }
    /// A sheet that was rolled up: higher in the middle.
    static let rolled: @Sendable (Double) -> Double = { 0.75 * (0.5 - $0) }
    /// Once folded in the middle, and opened again.
    static let folded: @Sendable (Double) -> Double = { -0.28 * tanh(($0 - 0.5) / 0.035) }
    static let wave: @Sendable (Double) -> Double = { 0.3 * cos(2 * .pi * $0) }
    static let level: @Sendable (Double) -> Double = { _ in 0 }
    /// An open book: both pages rise from the fold in the middle.
    static let open: @Sendable (Double) -> Double = { s in let d = abs(s - 0.5); return (s > 0.5 ? 1 : -1) * (0.8 * exp(-d / 0.09) - 0.16 * d) }

    /// The photo, and where each of its places is on the page (0...1).
    struct Photo {
        var picture: ScanRaster, corners: Corners
        var on: @Sendable (Double, Double) -> CGPoint

        /// The same with the phone turned: the page lies on its side, its top to the right.
        func onItsSide() -> Photo {
            let w = picture.width, h = picture.height, b = ScanRaster(width: h, height: w), on = on
            for y in 0..<w { for x in 0..<h { b[x, y] = picture[y, h - 1 - x] } }
            let c = corners.all.map { CGPoint(x: CGFloat(h) - $0.y, y: $0.x) }
            return Photo(picture: b, corners: Corners([c[3], c[0], c[1], c[2]])) { x, y in on(y, Double(h) - x) }
        }

        /// As a scanner app hands it over: cut out between its corners, and nothing else kept.
        func cutOut() -> Photo {
            let size = corners.size, w = Int(size.width), h = Int(size.height), sight = ScanSight(corners), on = on
            return Photo(picture: picture.straightened(corners, w, h), corners: Corners(whole: CGSize(width: w, height: h))) { x, y in
                let p = sight.at(x / Double(w), y / Double(h))
                return on(p.x, p.y)
            }
        }

        func with(_ corners: Corners) -> Photo { Photo(picture: picture, corners: corners, on: on) }

        /// How far lines of the flattened page are from straight, as a part of the page's height, and the widest letter against the narrowest.
        func measure(_ flat: ScanFlat?, side: Bool = false) -> (bent: Double, letters: Double) {
            var worst = 0.0, widths: [Double] = []
            let sight = ScanSight(corners)
            for j in 1...19 {
                let row = (1...79).compactMap { i -> CGPoint? in
                    let x = side ? 1 - Double(j) / 20 : Double(i) / 80, y = side ? Double(i) / 80 : Double(j) / 20
                    let at = flat.map { f in let p = f.at(x, y); return CGPoint(x: p.x * Double(picture.width), y: p.y * Double(picture.height)) } ?? sight.at(x, y)
                    let q = on(at.x, at.y)
                    return q.x >= 0.1 && q.x <= 0.9 && q.y >= 0.06 && q.y <= 0.94 ? q : nil
                }
                guard row.count >= 20 else { continue }
                worst = max(worst, (row.map(\.y).max()! - row.map(\.y).min()!) / 2)
                widths += zip(row, row.dropFirst()).map { $1.x - $0.x }
            }
            guard !widths.isEmpty else { return (1, 99) }
            widths.sort()
            return (worst, widths[widths.count * 98 / 100] / widths[widths.count * 2 / 100])
        }
    }

    /// [page] as it is photographed on a dark table, [long] pixels high.
    static func photo(_ page: ScanRaster, _ pose: Pose, long h: Int = 2400) -> Photo {
        let ratio = Double(page.width) / Double(page.height), n = 2000, w = h * 3 / 4
        var xs = [0.0], zs = [0.0]
        for i in 1...n {
            let a = pose.slope((Double(i) - 0.5) / Double(n))
            xs.append(xs[i - 1] + cos(a) * ratio / Double(n))
            zs.append(zs[i - 1] - sin(a) * ratio / Double(n))
        }
        let middle = xs[n] / 2, low = zs.max()!
        for i in 0...n {
            xs[i] -= middle
            zs[i] -= low
        }
        let a = pose.pitch * .pi / 180, b = pose.yaw * .pi / 180, g = pose.roll * .pi / 180, f = pose.lens * Double(h)
        // From the camera's space into the page's: about x, then y, then z.
        @Sendable func turn(_ x: Double, _ y: Double, _ z: Double) -> (x: Double, y: Double, z: Double) {
            let y1 = y * cos(a) - z * sin(a), z1 = y * sin(a) + z * cos(a), x2 = x * cos(b) + z1 * sin(b), z2 = -x * sin(b) + z1 * cos(b)
            return (x2 * cos(g) - y1 * sin(g), x2 * sin(g) + y1 * cos(g), z2)
        }
        let eye = turn(0, 0, -pose.far), heights = zs, angle = (0...n).map { atan2(xs[$0] - eye.x, zs[$0] - eye.z) }
        let on: @Sendable (Double, Double) -> CGPoint = { u, v in
            let d = turn((u - Double(w) / 2) / f, (v - Double(h) / 2) / f, 1), want = atan2(d.x, d.z)
            guard want >= angle[0] else { return CGPoint(x: -1, y: 0) }
            guard want < angle[n] else { return CGPoint(x: 2, y: 0) }
            var lo = 0, hi = n
            while hi - lo > 1 {
                let m = (lo + hi) / 2
                if angle[m] <= want { lo = m } else { hi = m }
            }
            let t = (want - angle[lo]) / (angle[hi] - angle[lo]), z = heights[lo] + (heights[hi] - heights[lo]) * t
            return CGPoint(x: (Double(lo) + t) / Double(n), y: eye.y + d.y * (z - eye.z) / d.z + 0.5)
        }
        func seen(_ s: Double, _ y: Double) -> CGPoint {
            let i = Int(s * Double(n)), px = xs[i] - eye.x, py = y - 0.5 - eye.y, pz = zs[i] - eye.z
            let x1 = px * cos(g) + py * sin(g), y1 = -px * sin(g) + py * cos(g), x2 = x1 * cos(b) - pz * sin(b), z2 = x1 * sin(b) + pz * cos(b)
            let (y3, z3) = (y1 * cos(a) + z2 * sin(a), -y1 * sin(a) + z2 * cos(a))
            return CGPoint(x: x2 / z3 * f + Double(w) / 2, y: y3 / z3 * f + Double(h) / 2)
        }
        let to = ScanRaster(width: w, height: h), slope = pose.slope
        ScanRaster.inBands(h) { top, bottom in
            for v in top..<bottom {
                var chance = ScanChance(seed: v * 31)
                for u in 0..<w {
                    let q = on(Double(u) + 0.5, Double(v) + 0.5), noise = (Double(chance.next()) + Double(chance.next()) - 1) * 5
                    let inside = q.x >= 0 && q.x < 1 && q.y >= 0 && q.y < 1
                    let c = inside ? page.between(Float(q.x * Double(page.width) - 0.5), Float(q.y * Double(page.height) - 0.5)) : MadeUp.rgb(78, 58, 44)
                    var light = 1.0
                    if inside {
                        // Lit from the right: what faces away is darker; and a shadow at the lower right.
                        light = 0.86 - 0.35 * max(0, slope(q.x)) + 0.1 * min(0, slope(q.x))
                        light *= 1 - 0.35 * min(max((Double(u) / Double(w) + Double(v) / Double(h) - 1.1) / 0.3, 0), 1)
                    }
                    func one(_ i: Int) -> Int { min(max(Int(Double(ScanRaster.part(c, i)) * light + noise), 0), 255) }
                    to[u, v] = MadeUp.rgb(one(0), one(1), one(2))
                }
            }
        }
        return Photo(picture: to, corners: Corners([seen(0, 0), seen(1, 0), seen(1, 1), seen(0, 1)]), on: on)
    }
}

private let fromBelow = Bent.Pose(name: "book from below", pitch: 18, yaw: 4, roll: 2, slope: Bent.book)
private let fromTop = Bent.Pose(name: "book from top", pitch: -14, yaw: -7, roll: -4, slope: Bent.book)
private let rolled = Bent.Pose(name: "rolled below", pitch: 20, yaw: 8, slope: Bent.rolled)
private let folded = Bent.Pose(name: "folded", pitch: 15, roll: 3, slope: Bent.folded)
private let poses = [
    Bent.Pose(name: "book above", slope: Bent.book), fromBelow, fromTop, Bent.Pose(name: "rolled above", slope: Bent.rolled), rolled, folded,
    Bent.Pose(name: "wave", pitch: 12, yaw: -5, slope: Bent.wave), Bent.Pose(name: "tele", pitch: 15, far: 2, lens: 1.1, slope: Bent.book),
]

/// Checks one page after flattening against what is known of it, not against what the code thinks. [most]: how far from straight, in % of the page's height.
private func straight(_ name: String, _ photo: Bent.Photo, _ flat: ScanFlat?, _ most: Double, side: Bool = false, widths: Double = 1.2) {
    guard let flat else { return check("\(name): nothing found", false) }
    let (bent, uneven) = photo.measure(nil, side: side), (left, letters) = photo.measure(flat, side: side)
    let text = "\(name): " + String(format: "%.2f %% -> %.2f %%, letters %.2f -> %.2f", bent * 100, left * 100, uneven, letters)
    if CommandLine.arguments.contains("-v") { print(text) }
    check("straight, \(text)", left * 100 <= most && left <= bent / 2)
    check("letters, \(text)", letters <= widths)
    check("\(name): sound", flat.isSound)
}

/// Every kind in every second way; with DOCSCAN_ALL=1 in all of them.
func bentChecks() {
    let all = ProcessInfo.processInfo.environment["DOCSCAN_ALL"] == "1"
    var alone = 0
    for (k, kind) in [Bent.Kind.text, .small, .twoColumns, .table, .large, .photoAndLines].enumerated() {
        let page = Bent.page(kind)
        for (i, pose) in poses.enumerated() where all || (i + k) % 2 == 0 {
            let photo = Bent.photo(page, pose)
            for cropped in [true, false] {
                let flat = ScanFlatten.find(photo.picture, corners: cropped ? photo.corners : nil, lens: pose.lens), name = "\(kind) \(pose.name)\(cropped ? "" : " whole")"
                // A large photo on the page can leave it unsure: then the page stays as it is.
                if flat == nil, kind == .photoAndLines { alone += 1; continue }
                straight(name, photo, flat, 0.3)
                // The page is 1500 x 2100; cropped it has to come out in about that shape.
                if cropped, let flat { check("\(name): shape \(Double(flat.width) / Double(flat.height))", abs(Double(flat.width) / Double(flat.height) - 0.714) <= 0.022) }
                if cropped, let flat, i == 2 || i == 5 { MadeUp.show("flat-\(kind)-\(i)", photo.picture, photo.picture.flattened(flat, 1000, 1400)) }
            }
        }
    }
    check("pages with a photo left alone: \(alone)", alone <= (all ? 2 : 1))
}

func bentOtherChecks() {
    let text = Bent.page(.text), book = Bent.photo(text, fromBelow)
    func one(_ name: String, _ photo: Bent.Photo, cropped: Bool, _ most: Double, side: Bool = false, lens: Double = ScanFlatten.lens, widths: Double = 1.2) {
        straight(name, photo, ScanFlatten.find(photo.picture, corners: cropped ? photo.corners : nil, lens: lens), most, side: side, widths: widths)
    }
    one("on its side", book.onItsSide(), cropped: true, 0.2, side: true)
    one("on its side whole", Bent.photo(text, fromTop).onItsSide(), cropped: false, 0.2, side: true)
    // As Apple's scanner hands pages over.
    one("cut out book", Bent.photo(text, fromTop).cutOut(), cropped: false, 0.15)
    one("cut out rolled", Bent.photo(text, rolled).cutOut(), cropped: false, 0.15)
    one("cut out folded", Bent.photo(Bent.page(.twoColumns), folded).cutOut(), cropped: false, 0.15)
    one("ruled paper", Bent.photo(Bent.page(.ruled), fromBelow), cropped: true, 0.2)
    one("lens too long", book, cropped: true, 0.35, lens: 1.2)
    one("lens too wide", book, cropped: true, 0.35, lens: 0.5, widths: 1.3)
    var beside = book.corners
    beside.topLeft = CGPoint(x: beside.topLeft.x + 120, y: beside.topLeft.y + 60)
    beside.bottomRight = CGPoint(x: beside.bottomRight.x - 70, y: beside.bottomRight.y - 110)
    one("crop beside the page", book.with(beside), cropped: true, 0.35)
    one("crop of a part", book.with(Corners(CGRect(x: 500, y: 700, width: 900, height: 800))), cropped: true, 0.3)
    one("open book", Bent.photo(Bent.page(.spread), Bent.Pose(name: "open", pitch: 16, yaw: 3, slope: Bent.open)), cropped: true, 0.6, widths: 1.4)

    // A copy gives the same shape as the picture itself.
    let flat = ScanFlatten.find(book.picture, corners: book.corners)
    let half = ScanFlatten.find(book.picture.smaller(2), corners: book.corners.scaled(0.5), scale: 2)
    if let flat, let half {
        check("a copy: \(flat.width) x \(flat.height), \(half.width) x \(half.height)", abs(flat.width - half.width) < flat.width * 3 / 100 && abs(flat.height - half.height) < flat.height * 3 / 100)
        check("a copy bends as the picture", book.measure(half).bent < 0.003)
        let page = book.picture.flattened(flat, flat.width, flat.height)
        same("the flattened page", [page.width, page.height], [flat.width, flat.height])
        check("a flattened page is flat when looked at again", ScanFlatten.find(page) == nil)
    } else { check("a copy", false) }
    // It can be ended.
    struct Ended: Error {}
    var steps = 0
    do { _ = try ScanFlatten.find(book.picture, corners: book.corners) { steps += 1; if steps == 4 { throw Ended() } }; check("ended", false) } catch { same("ended at once", steps, 4) }
}

/// What is flat or can't be told stays as it is.
func flatChecks() {
    let level = Bent.Pose(name: "flat", slope: Bent.level), askew = Bent.Pose(name: "flat askew", pitch: 20, yaw: 10, roll: 5, slope: Bent.level)
    let unclear: [Bent.Kind] = [.handwriting, .photo, .empty, .drawing, .fewLines]
    for kind in Bent.Kind.allCases {
        let page = Bent.page(kind)
        for pose in [level, askew] + (unclear.contains(kind) ? [fromBelow] : []) {
            let photo = Bent.photo(page, pose)
            for corners in [photo.corners, nil] { check("\(kind) \(pose.name) \(corners == nil ? "whole" : "cropped") is left alone", ScanFlatten.find(photo.picture, corners: corners) == nil) }
        }
    }
}
