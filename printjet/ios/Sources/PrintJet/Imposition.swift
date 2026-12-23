import Foundation
#if canImport(CoreGraphics)
import CoreGraphics
#endif

/// One source page placed on a sheet.
struct Placement: Equatable {
    /// Index into the document's pages.
    var item: Int
    /// Where it goes, in the face's logical coordinates (points, origin top-left).
    var cell: CGRect
    /// The part of the page shown, as a fraction of it. Posters show one tile.
    var crop = CGRect(x: 0, y: 0, width: 1, height: 1)
}

/// One printed side of a sheet. Coordinates are logical: when [landscape] is true they are the
/// paper turned sideways, and the renderer turns them back onto the physical portrait paper.
struct Face: Equatable {
    var landscape = false
    var placements: [Placement] = []
    /// Frames for border and cut lines.
    var cells: [CGRect] = []
    /// Manual two-sided backs that must be turned 180°.
    var rotated180 = false

    static let blank = Face()
}

/// What gets sent: one pass, or for two-sided by hand the fronts and then the backs.
struct JobPlan {
    var passes: [[Face]]
    /// Two-sided by the printer, binding on this edge.
    var printerDuplex: FlipEdge?
    var sheets: Int
    var sides: Sides

    var isManual: Bool { sides == .manual }
    var faces: [Face] { passes.flatMap { $0 } }
}

/**
 Arranges pages on sheets: which source pages print, n-up grids, posters, booklets, fixed photo
 sizes (passport, ID, 4×6…) tiled to fill the sheet, copies and collation, and the fronts and backs
 for two-sided printing by hand. No UIKit here, so it is unit-tested on any platform.
 */
enum Imposition {

    // MARK: - Which pages

    /// Source page indices to print, in order.
    static func pages(count: Int, options: PrintOptions, selected: Set<Int>) -> [Int] {
        var p: [Int]
        switch options.pageSet {
        case .all: p = Array(0..<count)
        case .odd: p = Array(stride(from: 0, to: count, by: 2))
        case .even: p = Array(stride(from: 1, to: count, by: 2))
        case .selected: p = (0..<count).filter { selected.contains($0) }
        case .range: p = parseRange(options.range, count: count) ?? []
        }
        return options.reverse ? p.reversed() : p
    }

    /// "1-3, 5, 8-" → 0-based indices in the order written, without repeats. nil when unreadable.
    static func parseRange(_ text: String, count: Int) -> [Int]? {
        let cleaned = text.replacingOccurrences(of: " ", with: "")
        guard !cleaned.isEmpty, count > 0 else { return nil }
        var out: [Int] = []
        var seen = Set<Int>()
        for part in cleaned.split(separator: ",") where !part.isEmpty {
            let ends = part.split(separator: "-", omittingEmptySubsequences: false)
            let lo: Int, hi: Int
            switch ends.count {
            case 1:
                guard let n = Int(ends[0]) else { return nil }
                lo = n; hi = n
            case 2:
                guard let a = ends[0].isEmpty ? 1 : Int(ends[0]),
                      let b = ends[1].isEmpty ? count : Int(ends[1]) else { return nil }
                lo = a; hi = b
            default:
                return nil
            }
            guard lo >= 1, hi >= 1 else { return nil }
            let step = lo <= hi ? 1 : -1
            for n in stride(from: lo, through: hi, by: step) where n <= count && seen.insert(n).inserted {
                out.append(n - 1)
            }
        }
        return out.isEmpty ? nil : out
    }

    // MARK: - Sheets

    static let nUpGap: CGFloat = 8
    static let photoGap: CGFloat = 6

    /// The sides of the sheets, in reading order, before copies and two-sided splitting.
    static func faces(pages: [Int], size: (Int) -> CGSize, options: PrintOptions, photos: Bool) -> [Face] {
        let paper = options.paper.size
        let margin = options.margins.points
        func box(_ landscape: Bool) -> CGRect {
            let s = landscape ? CGSize(width: paper.height, height: paper.width) : paper
            return CGRect(origin: .zero, size: s).insetBy(dx: margin, dy: margin)
        }
        func isLandscape(_ s: CGSize) -> Bool {
            switch options.orientation {
            case .portrait: return false
            case .landscape: return true
            case .auto: return s.width > s.height
            }
        }

        switch options.layout {
        case .single:
            if photos, let fixed = options.imageSize.size {
                // Upright or sideways sheet, whichever fits more photos (ID cards fit 10 on A4
                // sideways, 9 upright).
                let up = capacity(cell: fixed, options: options, box: box(false))
                let side = capacity(cell: fixed, options: options, box: box(true))
                let landscape = side > up
                if var tiled = tiledPhotos(pages: pages, cell: fixed, options: options, box: box(landscape)) {
                    for i in tiled.indices { tiled[i].landscape = landscape }
                    return tiled
                }
            }
            return pages.map { p in
                let landscape = isLandscape(size(p))
                let b = box(landscape)
                return Face(landscape: landscape, placements: [Placement(item: p, cell: b)], cells: [b])
            }

        case .nUp(let n):
            let (cols, rows, landscape) = grid(for: n)
            let cells = gridCells(in: box(landscape), cols: cols, rows: rows, gap: nUpGap)
            return stride(from: 0, to: pages.count, by: n).map { start in
                let chunk = pages[start..<min(start + n, pages.count)]
                let placements = zip(chunk, cells).map { Placement(item: $0, cell: $1) }
                return Face(landscape: landscape, placements: placements, cells: Array(cells.prefix(chunk.count)))
            }

        case .poster(let k):
            return pages.flatMap { p -> [Face] in
                let landscape = isLandscape(size(p))
                let b = box(landscape)
                return (0..<k * k).map { tile in
                    let r = CGFloat(tile / k), c = CGFloat(tile % k), f = 1 / CGFloat(k)
                    return Face(
                        landscape: landscape,
                        placements: [Placement(item: p, cell: b, crop: CGRect(x: c * f, y: r * f, width: f, height: f))],
                        cells: [b]
                    )
                }
            }

        case .booklet:
            // Pages padded to a multiple of 4; each sheet carries four, two per side, so that the
            // folded stack reads in order. -1 marks a blank page.
            let total = Int((Double(pages.count) / 4).rounded(.up)) * 4
            let padded = pages + Array(repeating: -1, count: total - pages.count)
            let cells = gridCells(in: box(true), cols: 2, rows: 1, gap: margin * 2)
            func side(_ left: Int, _ right: Int) -> Face {
                var f = Face(landscape: true, cells: cells)
                if padded[left] >= 0 { f.placements.append(Placement(item: padded[left], cell: cells[0])) }
                if padded[right] >= 0 { f.placements.append(Placement(item: padded[right], cell: cells[1])) }
                return f
            }
            var out: [Face] = []
            for s in 0..<(total / 4) {
                let front = side(total - 1 - 2 * s, 2 * s)
                let back = side(2 * s + 1, total - 2 - 2 * s)
                out.append(front)
                out.append(back)
            }
            // One page: the back of the only sheet has nothing on it, so there is no back to show
            // or print (it only happens then; [plan] then prints the sheet on one side).
            if out.last?.placements.isEmpty == true { out.removeLast() }
            return out
        }
    }

    /// How many photos of [cell] fit in [box].
    static func capacity(cell base: CGSize, options: PrintOptions, box: CGRect) -> Int {
        let cell = options.orientation == .landscape ? CGSize(width: base.height, height: base.width) : base
        let cols = Int((box.width + photoGap) / (cell.width + photoGap))
        let rows = Int((box.height + photoGap) / (cell.height + photoGap))
        return max(0, cols) * max(0, rows)
    }

    /// Fixed-size photos laid out in a grid that fits the printable box, centred or from the top.
    /// With fillSheet, each photo repeats to fill its own sheet (a sheet of passport photos).
    private static func tiledPhotos(pages: [Int], cell base: CGSize, options: PrintOptions, box: CGRect) -> [Face]? {
        let cell = options.orientation == .landscape ? CGSize(width: base.height, height: base.width) : base
        let gap = photoGap
        let cols = Int((box.width + gap) / (cell.width + gap))
        let rows = Int((box.height + gap) / (cell.height + gap))
        guard cols > 0, rows > 0 else { return nil } // bigger than the paper: print full page
        let perSheet = cols * rows

        let groups: [[Int]] = options.fillSheet
            ? pages.map { Array(repeating: $0, count: perSheet) }
            : stride(from: 0, to: pages.count, by: perSheet).map { Array(pages[$0..<min($0 + perSheet, pages.count)]) }

        return groups.map { items in
            let c = min(cols, items.count)
            let r = Int((Double(items.count) / Double(c)).rounded(.up))
            let blockW = CGFloat(c) * cell.width + CGFloat(c - 1) * gap
            let blockH = CGFloat(r) * cell.height + CGFloat(r - 1) * gap
            let x0 = options.position == .top ? box.minX : box.midX - blockW / 2
            let y0 = options.position == .top ? box.minY : box.midY - blockH / 2
            let cells = items.indices.map { i in
                CGRect(x: x0 + CGFloat(i % c) * (cell.width + gap),
                       y: y0 + CGFloat(i / c) * (cell.height + gap),
                       width: cell.width, height: cell.height)
            }
            return Face(placements: zip(items, cells).map { Placement(item: $0, cell: $1) }, cells: cells)
        }
    }

    /// Columns, rows and sheet orientation for n pages per sheet.
    static func grid(for n: Int) -> (Int, Int, Bool) {
        switch n {
        case 2: return (2, 1, true)
        case 4: return (2, 2, false)
        case 6: return (3, 2, true)
        case 9: return (3, 3, false)
        default:
            // Any other count: the most even grid, landscape when wider than tall.
            let c = max(1, Int(Double(n).squareRoot().rounded(.up)))
            let r = Int((Double(n) / Double(c)).rounded(.up))
            return (c, r, c > r)
        }
    }

    static func gridCells(in box: CGRect, cols: Int, rows: Int, gap: CGFloat) -> [CGRect] {
        let w = (box.width - CGFloat(cols - 1) * gap) / CGFloat(cols)
        let h = (box.height - CGFloat(rows - 1) * gap) / CGFloat(rows)
        return (0..<rows * cols).map { i in
            CGRect(x: box.minX + CGFloat(i % cols) * (w + gap), y: box.minY + CGFloat(i / cols) * (h + gap), width: w, height: h)
        }
    }

    // MARK: - The job

    /**
     Adds copies and collation, and splits two-sided jobs. Booklets are always two-sided, by the
     printer when it can, otherwise by hand. Two-sided jobs pad each copy to whole sheets so a new
     copy never starts on the back of the previous one. A two-sided job with nothing on any back
     (a single page, or a one-page booklet) prints on one side: no blank side 2, and nothing to
     turn over by hand.
     */
    static func plan(faces: [Face], options: PrintOptions, printerDuplex: Bool) -> JobPlan {
        var faces = faces
        var twoSided = options.isTwoSided
        if twoSided && faces.count % 2 == 1 { faces.append(.blank) }
        if twoSided, !faces.isEmpty, stride(from: 1, to: faces.count, by: 2).allSatisfy({ faces[$0].placements.isEmpty }) {
            faces = stride(from: 0, to: faces.count, by: 2).map { faces[$0] }
            twoSided = false
        }

        let unit = twoSided ? 2 : 1
        let copies = max(1, options.copies)
        var ordered: [Face] = []
        if copies > 1 && !options.collate {
            for start in stride(from: 0, to: faces.count, by: unit) {
                for _ in 0..<copies { ordered += faces[start..<start + unit] }
            }
        } else {
            for _ in 0..<copies { ordered += faces }
        }

        var sides = !twoSided ? Sides.one : options.layout == .booklet && options.sides == .one ? Sides.manual : options.sides
        if sides == .printer && !printerDuplex { sides = .manual }
        let edge: FlipEdge = options.layout == .booklet ? .short : options.flip
        let sheets = twoSided ? ordered.count / 2 : ordered.count

        switch sides {
        case .one:
            return JobPlan(passes: [ordered], printerDuplex: nil, sheets: sheets, sides: .one)
        case .printer:
            return JobPlan(passes: [ordered], printerDuplex: edge, sheets: sheets, sides: .printer)
        case .manual:
            let fronts = stride(from: 0, to: ordered.count, by: 2).map { ordered[$0] }
            var backs = stride(from: 1, to: ordered.count, by: 2).map { ordered[$0] }
            let turn = (edge == .short) != options.rotateBacks
            backs = backs.map { var f = $0; f.rotated180 = turn; return f }
            if options.reverseBacks { backs.reverse() }
            return JobPlan(passes: [fronts, backs], printerDuplex: nil, sheets: sheets, sides: .manual)
        }
    }
}
