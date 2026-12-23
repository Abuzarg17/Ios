import Foundation

/**
 Cropping: a copy of all pages, each with its own steps for Undo, until all are saved together.
 Corners here are those of the upright picture.
 */
struct ScanCrop {
    /// How a step came about: Expand and Auto can't be repeated right after themselves.
    enum Step { case start, drag, expand, auto }

    /// A page while its crop is set: its whole picture has this [size] once upright.
    struct Page: Identifiable, Equatable {
        let page: DocScanPage
        let size: CGSize
        var id: String { page.id }
        var whole: Corners { Corners(whole: size) }
        fileprivate var start: Corners { page.corners?.turned(page.turn, into: size) ?? whole }

        /// [stored]: the picture's size as it is in the file.
        init(_ page: DocScanPage, stored: CGSize) {
            self.page = page
            size = page.turn % 180 == 0 ? stored : CGSize(width: stored.height, height: stored.width)
        }
    }

    let pages: [Page]
    /// Pages whose edges weren't found: why the crop opened by itself.
    var notFound: Set<String> = []
    /// The page that shows.
    var at: String
    /// The result instead of the frame.
    var preview = false
    /// Expand or Auto was just used and could be used on the other pages too.
    private(set) var offer: (by: Step, page: String)?

    private var steps: [String: [(by: Step, to: Corners)]] = [:]
    /// Where the finger has it, before the drag ends and becomes a step.
    private var dragged: [String: Corners] = [:]
    /// The pages where the switch for curves was used, and how it is now.
    private var flatten: [String: Bool] = [:]
    /// How pages are bent, each with the corners it was found for; no shape: it couldn't be found.
    private var shapes: [String: (corners: Corners, flat: ScanFlat?)] = [:]

    init(_ pages: [Page], at: String, notFound: Set<String> = []) {
        self.pages = pages
        self.at = pages.contains { $0.id == at } ? at : pages.first?.id ?? at
        self.notFound = notFound
    }

    var current: Page? { pages.first { $0.id == at } }

    private func of(_ p: Page) -> [(by: Step, to: Corners)] { steps[p.id] ?? [(.start, p.start)] }

    func corners(_ p: Page) -> Corners { dragged[p.id] ?? of(p).last!.to }
    func last(_ p: Page) -> Step { of(p).last!.by }
    func canUndo(_ p: Page) -> Bool { of(p).count > 1 }

    mutating func drag(_ p: Page, _ to: Corners) { dragged[p.id] = to }

    /// The finger let go: one step.
    mutating func letGo(_ p: Page) {
        guard let to = dragged.removeValue(forKey: p.id) else { return }
        if to != of(p).last!.to { step(p, .drag, to) }
        offer = nil
    }

    mutating func step(_ p: Page, _ by: Step, _ to: Corners) { steps[p.id] = of(p) + [(by, to)] }

    mutating func expand(_ p: Page) {
        step(p, .expand, p.whole)
        offer(.expand, p)
    }

    mutating func offer(_ by: Step?, _ p: Page) { offer = by.flatMap { pages.count > 1 ? ($0, p.id) : nil } }

    /// Takes the offer: what is to be done, and on which pages.
    mutating func takeOffer() -> (by: Step, on: [Page])? {
        guard let taken = offer else { return nil }
        offer = nil
        return (taken.by, pages.filter { $0.id != taken.page })
    }

    mutating func undo(_ p: Page) {
        if canUndo(p) { steps[p.id] = of(p).dropLast() }
        offer = nil
    }

    // MARK: - Curves

    /// Whether the page is to be made flat.
    func flattens(_ p: Page) -> Bool { flatten[p.id] ?? (p.page.unrolled != nil) }

    mutating func flatten(_ p: Page, _ on: Bool) {
        flatten[p.id] = on
        offer = nil
    }

    private func known(_ p: Page) -> (corners: Corners, flat: ScanFlat?)? {
        let k = shapes[p.id] ?? p.page.flat.map { (p.start, $0) }
        return k?.corners == corners(p) ? k : nil
    }

    /// The crop is another than the page's shape was found for, or it wasn't looked for yet.
    func isShapeOpen(_ p: Page) -> Bool { known(p) == nil }

    /// Pages whose shape must be looked for before the result is right.
    var open: [Page] { pages.filter { flattens($0) && isShapeOpen($0) } }

    func shape(_ p: Page) -> ScanFlat? { known(p)?.flat }

    /// The answer to a search that began with the frame [at]; the page is made flat if there is a shape.
    mutating func found(_ p: Page, _ at: Corners, _ shape: ScanFlat?) {
        shapes[p.id] = (at, shape)
        flatten[p.id] = shape != nil
    }

    // MARK: - The result

    /// The page as it will be.
    func cropped(_ p: Page) -> DocScanPage {
        let to = corners(p)
        var page = p.page
        if to != p.start { page.corners = to == p.whole ? nil : to.stored(page.turn, in: p.size) }
        return page.flattened(flattens(p) ? shape(p) : nil)
    }

    var isChanged: Bool { pages.contains { corners($0) != $0.start || flattens($0) != ($0.page.unrolled != nil) } }

    /// The pages that changed, as they are to be kept, by their id.
    var result: [String: DocScanPage] {
        Dictionary(uniqueKeysWithValues: pages.compactMap { p in
            let new = cropped(p)
            return new == p.page ? nil : (p.id, new)
        })
    }
}

extension Corners {
    /// The corners in the picture turned clockwise by [degrees], which gives it this [size]; the first is again the left upper one.
    func turned(_ degrees: Int, into size: CGSize) -> Corners {
        let points = all.map { p in
            switch degrees {
            case 90: CGPoint(x: size.width - p.y, y: p.x)
            case 180: CGPoint(x: size.width - p.x, y: size.height - p.y)
            case 270: CGPoint(x: p.y, y: size.height - p.x)
            default: p
            }
        }
        return Corners((0..<4).map { points[($0 - degrees / 90 + 4) % 4] })
    }

    /// Back from `turned`: [size] is still that of the turned picture.
    func stored(_ degrees: Int, in size: CGSize) -> Corners {
        turned((360 - degrees) % 360, into: degrees % 180 == 0 ? size : CGSize(width: size.height, height: size.width))
    }
}
