// Checks for the page-layout engine (Imposition.swift). It has no UIKit, so this runs anywhere:
//   Tests/run-imposition-checks.sh
import Foundation
#if canImport(CoreGraphics)
import CoreGraphics
#endif

var failures = 0
var checks = 0
func expect(_ ok: Bool, _ what: String, line: Int = #line) {
    checks += 1
    if !ok { failures += 1; print("FAIL line \(line): \(what)") }
}

let portrait = { (_: Int) in CGSize(width: 595, height: 842) }
func opts(_ change: (inout PrintOptions) -> Void) -> PrintOptions {
    var o = PrintOptions(); o.paper = .a4; o.margins = .none; change(&o); return o
}
func items(_ f: Face) -> [Int] { f.placements.map(\.item) }

// Pages: all, odd, even, selected, range, reverse.
expect(Imposition.pages(count: 5, options: opts { $0.pageSet = .odd }, selected: []) == [0, 2, 4], "odd pages")
expect(Imposition.pages(count: 5, options: opts { $0.pageSet = .even }, selected: []) == [1, 3], "even pages")
expect(Imposition.pages(count: 5, options: opts { $0.pageSet = .selected }, selected: [4, 1]) == [1, 4], "selected keeps document order")
expect(Imposition.pages(count: 4, options: opts { $0.reverse = true }, selected: []) == [3, 2, 1, 0], "reverse")
expect(Imposition.parseRange("1-3, 5", count: 9) == [0, 1, 2, 4], "range 1-3, 5")
expect(Imposition.parseRange("8-", count: 9) == [7, 8], "open-ended range")
expect(Imposition.parseRange("-2", count: 9) == [0, 1], "range from start")
expect(Imposition.parseRange("3-1", count: 9) == [2, 1, 0], "descending range")
expect(Imposition.parseRange("2,2,2", count: 9) == [1], "no repeats")
expect(Imposition.parseRange("12", count: 9) == nil, "beyond the document")
expect(Imposition.parseRange("a-b", count: 9) == nil, "unreadable")

// Single: auto orientation follows the page.
do {
    let f = Imposition.faces(pages: [0, 1], size: { $0 == 0 ? CGSize(width: 842, height: 595) : CGSize(width: 595, height: 842) },
                             options: opts { _ in }, photos: false)
    expect(f.count == 2 && f[0].landscape && !f[1].landscape, "auto orientation per page")
    expect(f[1].placements[0].cell == CGRect(x: 0, y: 0, width: 595, height: 842), "no margins: full sheet")
    let m = Imposition.faces(pages: [0], size: portrait, options: opts { $0.margins = .normal }, photos: false)
    expect(m[0].placements[0].cell.minX == 34 && m[0].placements[0].cell.width == 595 - 68, "normal margins")
}

// n pages per sheet.
for (n, cols, rows, landscape) in [(2, 2, 1, true), (4, 2, 2, false), (6, 3, 2, true), (9, 3, 3, false)] {
    let f = Imposition.faces(pages: Array(0..<10), size: portrait, options: opts { $0.layout = .nUp(n) }, photos: false)
    expect(f.count == Int((Double(10) / Double(n)).rounded(.up)), "\(n)-up sheet count")
    expect(f[0].landscape == landscape && f[0].placements.count == n, "\(n)-up first sheet")
    let g = Imposition.grid(for: n)
    expect(g.0 == cols && g.1 == rows, "\(n)-up grid")
    expect(items(f.last!) == Array((10 - (10 % n == 0 ? n : 10 % n))..<10), "\(n)-up last sheet holds the rest")
}

// Posters: k×k tiles of one page, each showing a different part.
do {
    let f = Imposition.faces(pages: [0], size: portrait, options: opts { $0.layout = .poster(3) }, photos: false)
    expect(f.count == 9, "3×3 poster sheets")
    let crops = Set(f.map { "\($0.placements[0].crop.minX),\($0.placements[0].crop.minY)" })
    expect(crops.count == 9, "every tile different")
    expect(abs(f[8].placements[0].crop.minX - 2.0 / 3) < 1e-9 && abs(f[8].placements[0].crop.width - 1.0 / 3) < 1e-9, "last tile is bottom-right")
}

// Booklet: 8 pages → 2 sheets, folded order 8|1, 2|7, 6|3, 4|5.
do {
    let f = Imposition.faces(pages: Array(0..<8), size: portrait, options: opts { $0.layout = .booklet }, photos: false)
    expect(f.map(items) == [[7, 0], [1, 6], [5, 2], [3, 4]], "8-page booklet order")
    let five = Imposition.faces(pages: Array(0..<5), size: portrait, options: opts { $0.layout = .booklet }, photos: false)
    expect(five.map(items) == [[0], [1], [2], [3, 4]], "5 pages pad to 8: blank|1, 2|blank, blank|3, 4|5")
}

// Fixed photo sizes: passport 35×45 mm fills an A4 sheet in a grid.
do {
    let f = Imposition.faces(pages: [0], size: portrait, options: opts { $0.imageSize = .passport35x45; $0.fillSheet = true; $0.margins = .narrow }, photos: true)
    expect(f.count == 1 && f[0].placements.count == 5 * 6, "a sheet of 30 passport photos (5 across, 6 down), got \(f.first?.placements.count ?? 0)")
    let r = f[0].placements.map(\.cell)
    expect(r.allSatisfy { $0.minX >= 14 && $0.maxX <= 595 - 14 && $0.minY >= 14 && $0.maxY <= 842 - 14 }, "inside the margins")
    let three = Imposition.faces(pages: [0, 1, 2], size: portrait, options: opts { $0.imageSize = .s4x6 }, photos: true)
    expect(three.count == 2 && three[0].placements.count == 2, "4×6 photos: two per A4 sheet")
    let tooBig = Imposition.faces(pages: [0], size: portrait, options: opts { $0.imageSize = .s8x10; $0.paper = .photo4x6 }, photos: true)
    expect(tooBig.count == 1 && tooBig[0].placements[0].cell.width == 288, "bigger than the paper falls back to full page")
}

// The job: copies, collation, two-sided.
do {
    let three = Imposition.faces(pages: [0, 1, 2], size: portrait, options: opts { _ in }, photos: false)
    let collated = Imposition.plan(faces: three, options: opts { $0.copies = 2 }, printerDuplex: false)
    expect(collated.passes[0].map(items) == [[0], [1], [2], [0], [1], [2]], "collated copies")
    let grouped = Imposition.plan(faces: three, options: opts { $0.copies = 2; $0.collate = false }, printerDuplex: false)
    expect(grouped.passes[0].map(items) == [[0], [0], [1], [1], [2], [2]], "uncollated copies")

    let duplex = Imposition.plan(faces: three, options: opts { $0.sides = .printer; $0.copies = 2 }, printerDuplex: true)
    expect(duplex.passes.count == 1 && duplex.printerDuplex == .long && duplex.sheets == 4, "printer two-sided pads each copy to whole sheets")
    expect(duplex.passes[0].map(items) == [[0], [1], [2], [], [0], [1], [2], []], "each copy starts on a new sheet")

    let fallback = Imposition.plan(faces: three, options: opts { $0.sides = .printer }, printerDuplex: false)
    expect(fallback.isManual, "no duplex unit: turn over by hand")

    let manual = Imposition.plan(faces: Imposition.faces(pages: Array(0..<5), size: portrait, options: opts { _ in }, photos: false),
                                 options: opts { $0.sides = .manual }, printerDuplex: false)
    expect(manual.passes[0].map(items) == [[0], [2], [4]], "manual: fronts first")
    expect(manual.passes[1].map(items) == [[], [3], [1]], "manual: backs last-to-first, with a blank for page 5's back")
    expect(manual.passes[1].allSatisfy { !$0.rotated180 }, "long-edge flip: backs upright")
    let short = Imposition.plan(faces: Imposition.faces(pages: Array(0..<2), size: portrait, options: opts { _ in }, photos: false),
                                options: opts { $0.sides = .manual; $0.flip = .short; $0.reverseBacks = false }, printerDuplex: false)
    expect(short.passes[1].map(items) == [[1]] && short.passes[1][0].rotated180, "short-edge flip: backs turned 180°")

    let booklet = Imposition.plan(faces: Imposition.faces(pages: Array(0..<8), size: portrait, options: opts { $0.layout = .booklet }, photos: false),
                                  options: opts { $0.layout = .booklet }, printerDuplex: true)
    expect(booklet.isManual && booklet.sheets == 2, "booklet on one side only turns into two-sided by hand")
    let bookletDuplex = Imposition.plan(faces: [], options: opts { $0.layout = .booklet; $0.sides = .printer }, printerDuplex: true)
    expect(bookletDuplex.printerDuplex == .short, "booklets bind on the short edge")

    // Everything fits on one side (4 photos, 9 to a sheet): no side 2 to turn over or skip.
    let nine = opts { $0.layout = .nUp(9); $0.sides = .manual }
    let onePage = Imposition.faces(pages: Array(0..<4), size: portrait, options: nine, photos: false)
    let oneSided = Imposition.plan(faces: onePage, options: nine, printerDuplex: false)
    expect(onePage.count == 1 && !oneSided.isManual && oneSided.passes.count == 1 && oneSided.sheets == 1,
           "one sheet's worth, two-sided by hand: printed on one side, no turning over")
    let twoCopies = Imposition.plan(faces: onePage, options: opts { $0.layout = .nUp(9); $0.sides = .manual; $0.copies = 2 }, printerDuplex: false)
    expect(!twoCopies.isManual && twoCopies.passes[0].count == 2 && twoCopies.passes[0].allSatisfy { !$0.placements.isEmpty },
           "two copies of a one-sided job: two sheets, no blank backs")
    let byPrinter = Imposition.plan(faces: onePage, options: opts { $0.layout = .nUp(9); $0.sides = .printer }, printerDuplex: true)
    expect(byPrinter.printerDuplex == nil && byPrinter.sheets == 1, "printer two-sided with one face: sent one-sided")

    // Nothing on any back (one page ticked on a two-sided job): one side, no turning over for a blank side 2.
    let one = Imposition.faces(pages: [3], size: portrait, options: opts { _ in }, photos: false)
    let oneManual = Imposition.plan(faces: one, options: opts { $0.sides = .manual }, printerDuplex: false)
    expect(oneManual.passes.count == 1 && oneManual.sides == .one && oneManual.sheets == 1 && oneManual.passes[0].map(items) == [[3]],
           "one page two-sided by hand: one side, no turn-over")
    let oneDuplex = Imposition.plan(faces: one, options: opts { $0.sides = .printer }, printerDuplex: true)
    expect(oneDuplex.printerDuplex == nil && oneDuplex.sides == .one && oneDuplex.passes[0].map(items) == [[3]], "one page on a duplex printer: one side")
    let oneCopies = Imposition.plan(faces: one, options: opts { $0.sides = .manual; $0.copies = 3; $0.collate = false }, printerDuplex: false)
    expect(oneCopies.sides == .one && oneCopies.sheets == 3 && oneCopies.passes[0].map(items) == [[3], [3], [3]], "3 copies of one page: 3 sheets, one side")
    let twoUp = Imposition.plan(faces: Imposition.faces(pages: [0, 1], size: portrait, options: opts { $0.layout = .nUp(2) }, photos: false),
                                options: opts { $0.layout = .nUp(2); $0.sides = .manual }, printerDuplex: false)
    expect(twoUp.sides == .one && twoUp.sheets == 1 && twoUp.passes[0].map(items) == [[0, 1]], "two pages on one 2-up side: one side")
    let two = Imposition.plan(faces: Imposition.faces(pages: [0, 1], size: portrait, options: opts { _ in }, photos: false),
                              options: opts { $0.sides = .manual }, printerDuplex: false)
    expect(two.isManual && two.sheets == 1 && two.passes[0].map(items) == [[0]] && two.passes[1].map(items) == [[1]],
           "two pages two-sided by hand still turn over")
    let onePageBooklet = Imposition.faces(pages: [0], size: portrait, options: opts { $0.layout = .booklet }, photos: false)
    expect(onePageBooklet.map(items) == [[0]] && onePageBooklet[0].placements[0].cell == onePageBooklet[0].cells[1],
           "one-page booklet: one side, the page on the cover half")
    let bookletOne = Imposition.plan(faces: onePageBooklet, options: opts { $0.layout = .booklet }, printerDuplex: false)
    expect(bookletOne.sides == .one && bookletOne.sheets == 1 && bookletOne.passes.count == 1, "one-page booklet: no turn-over")
    let twoPageBooklet = Imposition.faces(pages: [0, 1], size: portrait, options: opts { $0.layout = .booklet }, photos: false)
    expect(twoPageBooklet.map(items) == [[0], [1]], "two-page booklet keeps its back")
    let twoPageBookletPlan = Imposition.plan(faces: twoPageBooklet, options: opts { $0.layout = .booklet }, printerDuplex: false)
    expect(twoPageBookletPlan.isManual && twoPageBookletPlan.sheets == 1, "two-page booklet: turned over by hand")
}

// Passport photos: SnapForge's numbers (public/js/01-block.js, passport-enhancer.js).
do {
    let india = PassportPreset.all.first { $0.id == "in" }!
    let us = PassportPreset.all.first { $0.id == "us" }!
    let ca = PassportPreset.all.first { $0.id == "ca" }!
    expect(PassportPreset.all.map(\.id) == ["in", "us", "uk", "eu", "au", "ca", "cn", "jp", "sq"], "SnapForge's nine presets, in its order")
    expect(Passport.mm(35) == 413 && Passport.mm(45) == 531 && Passport.mm(50) == 591 && Passport.mm(70) == 827 && Passport.mm(33) == 390 && Passport.mm(48) == 567, "MM() at 300 DPI")
    expect(india.cell == CGSize(width: 413, height: 531) && india.w == 630 && india.h == 810 && india.dpi == 457, "India: 630 × 810 upload, 35 × 45 mm print")
    expect(india.dims == "630 × 810 px · 35 × 45 mm · 457 DPI", "India dims line: \(india.dims)")
    expect(PassportPreset.all[3].dims == "413 × 531 px · 300 DPI", "EU dims line (no print size given)")
    expect(india.frame == CGSize(width: 358, height: 460), "editor frame 460 px tall: \(india.frame)")
    let sq = PassportPreset.all.first { $0.id == "sq" }!
    expect(abs(india.eyeLine - 0.50775) < 1e-9 && us.eyeLine == 0.38 && abs(sq.eyeLine - 0.499) < 1e-9,
           "eye lines: India and the default where the guides put the eyes, USA's own rule: \(india.eyeLine) \(us.eyeLine) \(sq.eyeLine)")
    expect(sq.headFraction == 0.70 && sq.headLow == 0.60 && sq.headHigh == 0.80, "defaults: head 0.70, passes 0.60-0.80")
    // Each office's head rule (chin to crown, mm of the photo height): the target and everything the
    // check passes fall inside it, and the eye line sits where the guides put the eyes.
    let rules: [String: (lo: Double, hi: Double)] = ["in": (0.80, 0.85), "us": (1.0 / 2, 1.375 / 2), "uk": (29.0 / 45, 34.0 / 45),
                                                     "eu": (32.0 / 45, 36.0 / 45), "au": (32.0 / 45, 36.0 / 45), "jp": (32.0 / 45, 36.0 / 45),
                                                     "ca": (31.0 / 70, 36.0 / 70), "cn": (28.0 / 48, 33.0 / 48)]
    for p in PassportPreset.all {
        guard let r = rules[p.id] else { continue }
        expect(p.headLow >= r.lo - 0.005 && p.headHigh <= r.hi + 0.005 && (p.headLow...p.headHigh).contains(p.headFraction),
               "\(p.id): head \(p.headFraction), passes \(p.headLow)-\(p.headHigh), rule \(r.lo)-\(r.hi)")
    }
    // A real head (eyes to chin 0.48 of it) fits all three lines, inside the frame, in every preset.
    for p in PassportPreset.all {
        expect(abs(p.eyeLine - (p.crownLine + p.headFraction * 0.52)) < 1e-9 && abs(p.chinLine - (p.eyeLine + p.headFraction * 0.48)) < 1e-9,
               "\(p.id): eye line on the guides")
        expect(p.crownLine > 0.04 && p.chinLine < 0.96, "\(p.id): crown \(p.crownLine) and chin \(p.chinLine) inside the photo")
    }
    // The USA: eyes 1 1/8 to 1 3/8 in from the bottom of the 2 in photo.
    expect((1 - us.eyeLine) * 2 >= 1.125 && (1 - us.eyeLine) * 2 <= 1.375, "USA eye height \((1 - us.eyeLine) * 2) in")
    expect(abs(india.crownLine - 0.07875) < 1e-12 && abs(india.chinLine - 0.90375) < 1e-12, "India crown and chin guides")
    expect(PassportColor.all.map(\.hex) == ["#ffffff", "#f2f2f2", "#d7e6f5", "#c9d6e8", "#bfc4c9"], "the five background colours")

    // The 4 × 6 in sheet: upright or sideways, whichever fits more (the first on a tie).
    let inPlan = SheetPlan.best(cell: india.cell)
    expect(inPlan == SheetPlan(w: 1800, h: 1200, cols: 4, rows: 2, count: 8) && inPlan.sizeText == "6×4 in" && inPlan.paperText == "4×6 in",
           "India: 8 photos on a 6×4 in sheet, 4×6 in paper")
    expect(SheetPlan.best(cell: us.cell) == SheetPlan(w: 1200, h: 1800, cols: 2, rows: 3, count: 6), "USA: 6, upright on the tie")
    expect(SheetPlan.best(cell: ca.cell).count == 4, "Canada: 4")
    let (inSheet, _) = SheetLayout.printSheet(cell: india.cell)
    expect(inSheet.origins.count == 8 && inSheet.origins[0] == CGPoint(x: 40, y: 58) && inSheet.origins[1] == CGPoint(x: 476, y: 58),
           "India sheet: gutter 23 px, block centred: \(inSheet.origins.prefix(2))")
    let (usSheet, _) = SheetLayout.printSheet(cell: us.cell)
    expect(usSheet.origins[0] == .zero && usSheet.origins[1] == CGPoint(x: 600, y: 0), "USA sheet: the gutter shrinks to 0 (6 photos fill 4 × 6 in)")
    let marks = SheetLayout.cutMarksSheet(cell: india.cell)
    expect(marks.size == CGSize(width: 1200, height: 1800) && marks.origins.count == 6 && marks.markLength == 12, "cut-marks sheet: upright, 6 India photos, 12 px marks")
    expect(SheetLayout.cutMarksSheet(cell: us.cell).origins[1] == CGPoint(x: 600, y: 0), "cut-marks sheet: USA gutter shrinks to 0")

    // The frame: 92% of cover, centred, 4% up; the zoom range 0.4-3× cover to 3 decimals.
    let img = CGSize(width: 1000, height: 1400), frame = india.frame
    let start = PhotoFit.initial(image: img, frame: frame)
    expect(abs(start.scale - 0.358 * 0.92) < 1e-9 && abs(start.offX - 14.32) < 1e-9 && abs(start.offY - (-18.952)) < 1e-9, "initial fit: \(start)")
    expect(PhotoFit.zoomRange(image: img, frame: frame) == 0.143...1.074, "zoom range \(PhotoFit.zoomRange(image: img, frame: frame))")
    let anchor = CGPoint(x: 100, y: 300)
    let z = start.zoomed(to: 0.5, about: anchor)
    expect(abs((anchor.x - start.offX) / start.scale - (anchor.x - z.offX) / z.scale) < 1e-9, "zoom keeps the anchor still")

    // Auto-fit: eyes on the eye line, head (eyes to chin / 0.48) at the preset's share, centred.
    let face = FaceMarks(eyeX: 510, eyeY: 400, rY: 400, lY: 400, chinY: 592)
    expect(abs(face.headPx - 400) < 1e-9, "head from eyes to chin / 0.48")
    let fit = PhotoFit.autoFit(face: face, preset: india, image: img, frame: frame)
    expect(abs(face.headPx * fit.scale / frame.height - 0.825) < 1e-9, "head fills 82.5% of an India photo")
    expect(abs(face.eyeY * fit.scale + fit.offY - india.eyeLine * frame.height) < 1e-9, "eyes on the green line")
    let crownAt = (face.chinY - face.headPx) * fit.scale + fit.offY, chinAt = face.chinY * fit.scale + fit.offY
    expect(abs(crownAt - india.crownLine * frame.height) < 1e-9 && abs(chinAt - india.chinLine * frame.height) < 1e-9,
           "crown and chin on their guides: \(crownAt) \(chinAt)")
    expect(abs(face.eyeX * fit.scale + fit.offX - frame.width / 2) < 1e-9, "face centred")
    let tiny = PhotoFit.autoFit(face: FaceMarks(eyeX: 500, eyeY: 500, rY: 500, lY: 500, chinY: 501), preset: india, image: img, frame: frame)
    expect(tiny.scale == 1.074, "auto-fit stays inside the zoom range")

    // The photo check, in SnapForge's words.
    let plain = PhotoStats(bgStd: 10, faceLum: 150)
    var rows = PhotoCheck.rows(face: face, fit: fit, preset: india, frame: frame, removed: false, stats: plain)
    expect(rows.map(\.label) == ["Head size looks right", "Eyes are level", "Face is centred", "Background looks plain", "Lighting looks good"]
           && rows.allSatisfy { $0.state == .ok }, "a fitted photo: \(rows.map(\.label))")
    expect(PhotoCheck.rows(face: nil, fit: fit, preset: india, frame: frame, removed: true, stats: plain).map(\.label) == ["Background is plain", "Lighting looks good"],
           "before Auto-fit: only background and lighting")
    let tilted = FaceMarks(eyeX: 510, eyeY: 400, rY: 380, lY: 420, chinY: 592)
    rows = PhotoCheck.rows(face: tilted, fit: start, preset: india, frame: frame, removed: false, stats: PhotoStats(bgStd: 30, faceLum: 80))
    expect(rows[0] == CheckRow(state: .bad, label: "Head too small", tip: "tap Auto-fit"), "small head: \(rows[0])")
    expect(rows[1] == CheckRow(state: .bad, label: "Head is tilted", tip: "straighten the photo"), "tilt 0.1: \(rows[1])")
    expect(rows[3] == CheckRow(state: .warn, label: "Background a bit busy", tip: "a plain wall is best"), "busy wall: \(rows[3])")
    expect(rows[4] == CheckRow(state: .warn, label: "Photo looks a little dark"), "dark: \(rows[4])")
    // The wall's sample leaves the head out: dark hair across the top strip of a plain wall.
    var wall = [UInt8](repeating: 0, count: 358 * 460 * 4)
    for i in stride(from: 0, to: wall.count, by: 4) { wall[i] = 234; wall[i + 1] = 237; wall[i + 2] = 241; wall[i + 3] = 255 }
    let head = PhotoStats.headArea(face: face, fit: fit)
    for y in 0..<Int(head.maxY) { for x in Int(head.minX)..<Int(head.maxX) where x >= 0 && x < 358 && y < 460 {
        let i = (y * 358 + x) * 4; wall[i] = 44; wall[i + 1] = 32; wall[i + 2] = 27 } }
    expect(head.minY <= 0 && head.minX > 18 && head.maxX < 340, "head area \(head) covers the top, not the side strips")
    expect((PhotoStats.measure(rgba: wall, w: 358, h: 460)?.bgStd ?? 0) > 42, "SnapForge's sample counts the hair as wall")
    let judged = PhotoStats.measure(rgba: wall, w: 358, h: 460, head: head)
    expect(judged?.bgStd.map { $0 < 1 } == true, "without the head the wall is plain: \(String(describing: judged))")
    expect(PhotoStats.measure(rgba: wall, w: 358, h: 460, head: CGRect(x: -10, y: -10, width: 400, height: 500))?.bgStd == nil,
           "no wall to see, no verdict")
    expect(PhotoCheck.rows(face: face, fit: fit, preset: india, frame: frame, removed: false, stats: PhotoStats(bgStd: nil, faceLum: 150)).map(\.label)
           == ["Head size looks right", "Eyes are level", "Face is centred", "Lighting looks good"], "no background row without a verdict")

    var nudged = fit
    nudged.scale *= 0.95   // 78.4%: within 8 points of 80%
    expect(PhotoCheck.rows(face: face, fit: nudged, preset: india, frame: frame, removed: true, stats: nil)[0]
           == CheckRow(state: .warn, label: "Head size a little small", tip: "Auto-fit nudges it"), "a little small")

    // The guided camera: ready only with the head on the guides and inside the frame.
    func reading(_ p: PassportPreset, eye: Double, head: Double, x: CGFloat = 0.5) -> CameraReading {
        let e = CGFloat(eye), chin = CGFloat(eye + head * 0.48)
        return CameraReading(face: CameraFace(eyeX: x, eyeY: e, leftEyeY: e, rightEyeY: e, chinY: chin, yaw: 0, pitch: 0), faces: 1, dark: false)
    }
    for p in PassportPreset.all {
        expect(CameraAlignment.hint(reading(p, eye: p.eyeLine, head: p.headFraction), preset: p, steady: true) == .ready, "\(p.id): a face on the guides is ready")
        expect(CameraAlignment.hint(reading(p, eye: p.eyeLine + 0.03, head: p.headFraction - 0.03), preset: p, steady: true) == .ready,
               "\(p.id): a little low and small is still ready")
        expect(CameraAlignment.hint(reading(p, eye: p.eyeLine, head: p.headFraction), preset: p, steady: false) == .holdStill, "\(p.id): moving")
    }
    // 0.6.0's demo: eyes on the old 0.40 line, the head 0.88 of the frame: the hair ran off the top.
    let cut = reading(india, eye: 0.40, head: 0.88)
    expect(cut.face!.crownY < 0 && CameraAlignment.hint(cut, preset: india, steady: true) == .centre, "India: head cut off at the top is not ready")
    // Eyes inside the eye line's slack but the chin far above its line.
    let high = reading(india, eye: india.eyeLine - 0.055, head: 0.80)
    expect(abs(high.face!.chinY - CGFloat(india.chinLine)) > CameraAlignment.chinLineSlack && CameraAlignment.hint(high, preset: india, steady: true) == .centre,
           "India: chin well above the chin line is not ready")
    expect(CameraAlignment.hint(reading(india, eye: india.eyeLine, head: 0.70), preset: india, steady: true) == .closer, "India: small head, move closer")
    expect(CameraAlignment.hint(reading(india, eye: india.eyeLine, head: 0.95), preset: india, steady: true) == .back, "India: big head, move back")

    // Lighting: brightness and contrast, then a highlight pull (worked by hand from applyLighting()).
    var px: [UInt8] = [100, 150, 200, 255, 0, 0, 0, 7]
    Lighting.auto.apply(&px)
    expect(Array(px[0..<4]) == [125, 183, 241, 255], "Auto lighting on (100,150,200): \(Array(px[0..<4]))")
    expect(px[7] == 7, "alpha left alone")
    var same: [UInt8] = [12, 34, 56, 255]
    Lighting().apply(&same)
    expect(same == [12, 34, 56, 255], "all sliders at 0: the photo as it came")
    expect(clampedByte(2.5) == 2 && clampedByte(3.5) == 4 && clampedByte(-1) == 0 && clampedByte(300) == 255, "Uint8ClampedArray rounding")
    expect(jsRound(2.5) == 3 && jsRound(-0.5) == 0 && jsRound(39.5) == 40, "Math.round")

    // The cut-out edge: full coverage keeps the pixel, none clears it, half goes through the smoothstep.
    var edge: [UInt8] = [200, 100, 50, 255, 10, 20, 30, 255, 90, 90, 90, 255]
    Matte.apply(&edge, mask: [255, 0, 128], width: 3, height: 1)
    expect(edge[3] == 255 && Array(edge[0..<3]) == [200, 100, 50], "covered pixel unchanged")
    expect(edge[7] == 0, "background pixel cleared")
    expect(edge[11] == 129, "half-covered pixel: smoothstep alpha \(edge[11])")
    expect(Matte.blurRadius(width: 1600, height: 1200) == 8 && Matte.blurRadius(width: 300, height: 200) == 2, "matte blur radius")

    // Flood fill clears the wall joined to the edge, not the person, nor a hole inside them.
    var w: [UInt8] = []
    let shape = ["WWWWW", "WRRRW", "WRWRW", "WRRRW", "WWWWW"]
    for row in shape { for c in row { w += c == "W" ? [250, 250, 250, 255] : [200, 30, 30, 255] } }
    FloodFill.remove(&w, width: 5, height: 5, tolerance: FloodFill.defaultTolerance)
    let alpha = (0..<25).map { w[$0 * 4 + 3] }
    expect(alpha.enumerated().allSatisfy { i, a in
        let (x, y) = (i % 5, i / 5)
        let border = x == 0 || y == 0 || x == 4 || y == 4
        return border ? a == 0 : a == 255
    }, "flood fill: border cleared, person and enclosed hole kept: \(alpha)")

    // File names as SnapForge gives them.
    expect(JPEGFile.singleName(india) == "passport-in-630x810.jpg", "single photo name")
    expect(JPEGFile.sheetName(india, count: 8) == "passport-sheet-in-8up.jpg", "sheet name")
    expect(JPEGFile.cutMarksName(india) == "passport-sheet-cutmarks-India3545mmPassportSeva630810.jpg", "cut-marks name: \(JPEGFile.cutMarksName(india))")
    expect(JPEGFile.pdfName(india) == "India_35_45_mm_Passport_Seva_630_810.pdf", "PDF name: \(JPEGFile.pdfName(india))")
    expect(JPEGFile.nextQuality(after: 0.92) == 0.84 && JPEGFile.nextQuality(after: 0.52) == 0.44, "quality steps")
}

// The passport sheet prints at its actual 6 × 4 in, sideways like the sheet, on A4 or 4 × 6 paper.
do {
    let sheet = { (_: Int) in CGSize(width: 1800, height: 1200) }
    func sheetOn(_ paper: Paper) -> Face {
        Imposition.faces(pages: [0], size: sheet, options: opts { $0.paper = paper; $0.imageSize = .s4x6; $0.scaling = .fit; $0.orientation = .landscape; $0.margins = .none }, photos: true)[0]
    }
    let a4 = sheetOn(.a4), photo = sheetOn(.photo4x6)
    expect(a4.placements.count == 1 && a4.placements[0].cell.size == CGSize(width: 432, height: 288), "A4: one 6 × 4 in cell, \(a4.placements.map(\.cell))")
    expect(photo.placements.count == 1 && photo.landscape && photo.placements[0].cell.size == CGSize(width: 432, height: 288), "4 × 6 paper: the sheet fills it sideways")
}

// JPEG files: the DPI goes into the JFIF header; padding adds a comment block after it.
do {
    let app0: [UInt8] = [0xFF, 0xE0, 0x00, 0x10] + Array("JFIF".utf8) + [0, 1, 1, 0, 0, 1, 0, 1, 0, 0]
    let body: [UInt8] = [0xFF, 0xDB, 0x00, 0x03, 0x00, 0xFF, 0xD9]
    let jpeg = Data([0xFF, 0xD8] + app0 + body)
    let dpi = [UInt8](JPEGFile.settingDPI(jpeg, dpi: 457))
    expect(dpi.count == jpeg.count && dpi[13] == 1 && dpi[14] == 1 && dpi[15] == 201 && dpi[16] == 1 && dpi[17] == 201, "457 DPI written into JFIF")
    let bare = Data([0xFF, 0xD8, 0xFF, 0xE1, 0x00, 0x04, 0, 0] + body + [UInt8](repeating: 0, count: 12))
    let added = [UInt8](JPEGFile.settingDPI(bare, dpi: 300))
    expect(added.count == bare.count + 18 && added[2] == 0xFF && added[3] == 0xE0 && added[14] == 1 && added[15] == 44, "JFIF block added when missing")

    let big = JPEGFile.padded(jpeg, to: 150_000)
    let b = [UInt8](big)
    expect(big.count == 150_000, "padded to exactly the minimum, got \(big.count)")
    expect(Array(b[0..<20]) == [0xFF, 0xD8] + app0, "JPEG still starts with SOI and its JFIF block")
    expect(b[20] == 0xFF && b[21] == 0xFE, "comment block follows the header")
    expect(Array(b.suffix(body.count)) == body, "image data unchanged at the end")
    var at = 20, segments = 0
    while at + 4 <= b.count && b[at] == 0xFF && b[at + 1] == 0xFE {
        at += 2 + (Int(b[at + 2]) << 8 | Int(b[at + 3])); segments += 1
    }
    expect(at == b.count - body.count && segments == 3, "\(segments) well-formed comment blocks")
    expect(JPEGFile.padded(jpeg, to: 10) == jpeg, "already big enough: left alone")
    expect(JPEGFile.padded(Data([1, 2, 3]), to: 100) == Data([1, 2, 3]), "not a JPEG: left alone")
    var tries: [Double] = []
    let out = JPEGFile.export(dpi: 300, minKb: nil, maxKb: 1) { q in tries.append(q); return Data([0xFF, 0xD8] + app0 + [UInt8](repeating: 0, count: Int(q * 2000))) }
    expect(tries == [0.92, 0.84, 0.76, 0.68, 0.6, 0.52, 0.44], "quality lowered by 0.08 while over the limit and above 0.5: \(tries)")
    expect(out.count == 900, "the first quality under the limit is kept: \(out.count) bytes")
}

print("\(checks - failures)/\(checks) checks passed")
exit(failures == 0 ? 0 : 1)
