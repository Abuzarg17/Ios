import Foundation

/// The papers behind a page, worked out here and not from pictures, and how they replace white.
enum PagesPapers {
    static let width = 620, height = 877

    /// What gives a sheet its look: its colour, clouds, grain, fibres, a darker rim, and the fold of a book at the left.
    private struct Look {
        var colour: (Double, Double, Double)
        var cloud: Double
        var grain: Double
        var fibre = 0.0
        var rim = 0.0
        var fold = 0.0
    }

    private static func look(_ sheet: PagesSheet) -> Look {
        switch sheet {
        case .book: Look(colour: (0xF3, 0xEB, 0xD9), cloud: 0.03, grain: 0.02, fold: 0.22)
        case .vintage: Look(colour: (0xE4, 0xCD, 0x9E), cloud: 0.11, grain: 0.05, rim: 0.22)
        case .paper: Look(colour: (0xED, 0xED, 0xEA), cloud: 0.03, grain: 0.06, fibre: 0.05)
        case .beige: Look(colour: (0xEE, 0xDF, 0xC4), cloud: 0.03, grain: 0.03)
        case .watercolour: Look(colour: (0xD3, 0xE4, 0xEE), cloud: 0.15, grain: 0.03)
        case .pink: Look(colour: (0xF6, 0xD9, 0xDE), cloud: 0.04, grain: 0.03)
        }
    }

    /// The same numbers each time, so that a sheet always looks the same.
    private struct Dice {
        var state: UInt64

        mutating func next() -> Double {
            state = state &* 6_364_136_223_846_793_005 &+ 1_442_695_040_888_963_407
            return Double(state >> 40) / Double(1 << 24)
        }
    }

    /// Soft hills between random points, [cells] of them across; 0 to 1.
    private struct Noise {
        let cells: Int
        let points: [Double]

        init(_ dice: inout Dice, _ cells: Int) {
            self.cells = cells
            points = (0..<(cells + 2) * (cells * 2 + 2)).map { _ in dice.next() }
        }

        func at(_ u: Double, _ v: Double) -> Double {
            let x = u * Double(cells), y = v * Double(cells) * 1.4, i = Int(x), j = Int(y)
            func soft(_ t: Double) -> Double { t * t * (3 - 2 * t) }
            func p(_ c: Int, _ r: Int) -> Double { points[min(r * (cells + 2) + c, points.count - 1)] }
            let a = soft(x - Double(i)), b = soft(y - Double(j))
            return (p(i, j) * (1 - a) + p(i + 1, j) * a) * (1 - b) + (p(i, j + 1) * (1 - a) + p(i + 1, j + 1) * a) * b
        }
    }

    private static let lock = NSLock()
    nonisolated(unsafe) private static var made: [PagesSheet: Data] = [:]

    /// A sheet of paper, 620 by 877 dots of red, green and blue. Off the main thread; it is made once and kept.
    static func sheet(_ sheet: PagesSheet) -> Data {
        lock.lock()
        defer { lock.unlock() }
        if let known = made[sheet] { return known }
        let look = look(sheet), (red, green, blue) = look.colour
        var dice = Dice(state: UInt64(PagesSheet.allCases.firstIndex(of: sheet) ?? 0) &* 7919 &+ 7)
        let clouds = [Noise(&dice, 5), Noise(&dice, 11), Noise(&dice, 23)]
        var out = Data(count: width * height * 3)
        out.withUnsafeMutableBytes { (dots: UnsafeMutableRawBufferPointer) in
            for y in 0..<height {
                for x in 0..<width {
                    let u = Double(x) / Double(width), v = Double(y) / Double(height)
                    let cloud = clouds[0].at(u, v) * 0.55 + clouds[1].at(u, v) * 0.3 + clouds[2].at(u, v) * 0.15 - 0.5
                    let fibre = look.fibre > 0 && y % 3 == 0 ? (dice.next() - 0.5) * look.fibre : 0
                    let rim = max(0, hypot(abs(u - 0.5) * 2, abs(v - 0.5) * 2) - 0.75) * look.rim, near = max(0, 1 - u / 0.14)
                    let change = (cloud * look.cloud + (dice.next() - 0.5) * look.grain + fibre - rim - near * near * look.fold) * 255
                    let at = (y * width + x) * 3
                    dots[at] = byte(red + change)
                    dots[at + 1] = byte(green + change)
                    dots[at + 2] = byte(blue + change)
                }
            }
        }
        made[sheet] = out
        return out
    }

    private static func byte(_ v: Double) -> UInt8 { UInt8(min(255, max(0, v.rounded()))) }

    /// Where a sheet lies to cover all of a page of this size, in points from its left upper corner.
    static func cover(_ page: PdfSize) -> PdfBox {
        let k = max(page.width / Double(width), page.height / Double(height)), w = Double(width) * k, h = Double(height) * k
        return PdfBox(x0: (page.width - w) / 2, y0: (page.height - h) / 2, x1: (page.width + w) / 2, y1: (page.height + h) / 2)
    }

    /**
     Puts [back] in the place of everything bright in a picture of [across] by [down] dots, each of
     four bytes with red, green and blue first; [row] bytes make a row. The same as the PDF does it.
     */
    static func replaceWhite(_ dots: UnsafeMutableRawBufferPointer, across: Int, down: Int, row: Int, with back: PagesBack) {
        var plain: (UInt8, UInt8, UInt8) = (0, 0, 0), paper: [UInt8] = []
        switch back {
        case .sheet(let s): paper = [UInt8](sheet(s))
        case .plain(let c): plain = (byte(c.red * 255), byte(c.green * 255), byte(c.blue * 255))
        }
        let at = cover(PdfSize(width: Double(across), height: Double(down))), k = at.width / Double(width)
        func cell(_ i: Int, _ start: Double, _ most: Int) -> Int { min(max(Int((Double(i) - start) / k), 0), most - 1) }
        let columns = (0..<across).map { cell($0, at.x0, width) * 3 }
        for y in 0..<down {
            let from = cell(y, at.y0, height) * width * 3
            for x in 0..<across {
                let i = y * row + x * 4
                guard 0.299 * Double(dots[i]) + 0.587 * Double(dots[i + 1]) + 0.114 * Double(dots[i + 2]) > PdfRaw.bright * 255 else { continue }
                if !paper.isEmpty {
                    let p = from + columns[x]
                    (dots[i], dots[i + 1], dots[i + 2]) = (paper[p], paper[p + 1], paper[p + 2])
                } else { (dots[i], dots[i + 1], dots[i + 2]) = plain }
            }
        }
    }
}
