import Foundation
#if canImport(CoreGraphics)
import CoreGraphics
#endif

/*
 SnapForge's Passport Photo Maker, ported as it is: public/js/01-block.js (lines 349-725) and
 public/js/passport-enhancer.js in github.com/abuzar310/snapforge. The same presets, frame, zoom,
 guides, auto-fit, photo check, lighting, background cut-out, sheets and file rules, with the
 same numbers and words. Pixel sizes are SnapForge's: print cells at 300 DPI on a 4 × 6 in
 sheet, and an editor frame 460 px tall that every output is scaled from.

 Only the models differ: SnapForge runs BlazeFace and MediaPipe selfie segmentation in the
 browser; the phone uses Apple's Vision face landmarks and person segmentation for the same jobs.
 Everything in this file is plain Swift so it can be checked on Linux against SnapForge's code.
 */

enum Passport {
    /// 4 × 6 in at 300 DPI (SHEET_A, SHEET_B).
    static let sheetShort = 1200
    static let sheetLong = 1800
    /// Editor frame height (PREVIEW_H).
    static let previewHeight: CGFloat = 460
    /// Photos are shrunk to this long side when loaded (MAX_SRC).
    static let maxSource: CGFloat = 1600
    /// SnapForge's MM(): millimetres to pixels at 300 DPI.
    static func mm(_ mm: Double) -> Int { jsRound(mm / 25.4 * 300) }
    /// Eyes to chin as a share of the head (top of the hair to chin), for faces measured from
    /// their eyes and chin. Real faces measure about 0.47-0.50; SnapForge's 0.55 made every head
    /// about 15% bigger than meant after Auto-fit, with the hair cut off at the top of the photo.
    static let eyesToChin: CGFloat = 0.48
}

/// JavaScript's Math.round: halves go up.
@inline(__always) func jsRound(_ x: Double) -> Int { Int((x + 0.5).rounded(.down)) }

/// A store into a Uint8ClampedArray: clamped to 0...255, halves to even.
@inline(__always) func clampedByte(_ x: Double) -> UInt8 {
    if !(x > 0) { return 0 }
    if x >= 255 { return 255 }
    let f = x.rounded(.down), r = x - f
    if r > 0.5 { return UInt8(f + 1) }
    if r < 0.5 { return UInt8(f) }
    return Int(f) % 2 == 0 ? UInt8(f) : UInt8(f + 1)
}

/// A photo size (SnapForge's PRESETS). A missing head value uses SnapForge's default: 0.70 of the
/// height (passes 0.60-0.80). The crown, eye and chin lines are where a real head of that size
/// puts them (see eyeLine).
struct PassportPreset: Identifiable, Hashable {
    let id: String
    let label: String
    /// Digital size, pixels (the single-photo download).
    let w: Int
    let h: Int
    /// Print size at 300 DPI where it differs from the digital size.
    var printW: Int? = nil
    var printH: Int? = nil
    var dpi: Int = 300
    var minKb: Int? = nil
    var maxKb: Int? = nil
    var head: Double? = nil
    var headLo: Double? = nil
    var headHi: Double? = nil
    var eye: Double? = nil

    static func == (a: PassportPreset, b: PassportPreset) -> Bool { a.id == b.id }
    func hash(into hasher: inout Hasher) { hasher.combine(id) }

    /// The print cell at 300 DPI (cell()).
    var cell: CGSize { CGSize(width: printW ?? w, height: printH ?? h) }
    var headFraction: Double { head ?? 0.70 }
    var headLow: Double { headLo ?? 0.60 }
    var headHigh: Double { headHi ?? 0.80 }
    /// Guide lines, fractions of the height from the top. With no eye rule they are SnapForge's
    /// (drawGuides(): 45% of the free height above the head) and the eye line sits where a real
    /// head between those guides has its eyes. Where the office sets the eye height ([eye]), the
    /// crown and chin lines follow from it instead. Either way Auto-fit puts the crown, eyes and
    /// chin on the three lines, and the camera checks the same lines.
    var eyeLine: Double { eye ?? crownLine + (1 - Double(Passport.eyesToChin)) * headFraction }
    var crownLine: Double {
        if let eye { return eye - (1 - Double(Passport.eyesToChin)) * headFraction }
        return (1 - headFraction) * 0.45
    }
    var chinLine: Double { crownLine + headFraction }

    /// "630 × 810 px · 35 × 45 mm · 457 DPI" (refreshDims()).
    var dims: String {
        var mm = ""
        if let printW, let printH {
            mm = "\(jsRound(Double(printW) / 300 * 25.4)) × \(jsRound(Double(printH) / 300 * 25.4)) mm · "
        }
        return "\(w) × \(h) px · " + mm + "\(dpi) DPI"
    }

    /// The editor frame: 460 px tall, the print cell's shape (setPreviewSize()).
    var frame: CGSize {
        let c = cell
        return CGSize(width: CGFloat(jsRound(Double(Passport.previewHeight) * Double(c.width) / Double(c.height))),
                      height: Passport.previewHeight)
    }

    static let all: [PassportPreset] = [
        PassportPreset(id: "in", label: "India — 35 × 45 mm (Passport Seva 630 × 810)", w: 630, h: 810,
                       printW: Passport.mm(35), printH: Passport.mm(45), dpi: 457, minKb: 12, maxKb: 240,
                       head: 0.825, headLo: 0.80, headHi: 0.85),
        // The US sets the eye height: 1 1/8 to 1 3/8 in from the bottom (0.31-0.44 from the top).
        PassportPreset(id: "us", label: "USA — 2 × 2 in (51 × 51 mm)", w: 600, h: 600, dpi: 300,
                       head: 0.62, headLo: 0.50, headHi: 0.69, eye: 0.38),
        PassportPreset(id: "uk", label: "UK — 35 × 45 mm (digital 600 × 750)", w: 600, h: 750,
                       printW: Passport.mm(35), printH: Passport.mm(45), dpi: 435, minKb: 52,
                       head: 0.70, headLo: 0.64, headHi: 0.76),
        // Head sizes from each office's rules (SnapForge r12): these five used the 0.70 default (31.5 mm),
        // under EU / Australia / Japan's 32-36 mm and twice Canada's 31-36 mm of 70. Pass ranges sit inside
        // the rule; the eye line is where the crown and chin guides put the eyes.
        PassportPreset(id: "eu", label: "Schengen / EU — 35 × 45 mm", w: Passport.mm(35), h: Passport.mm(45), dpi: 300,
                       head: 0.76, headLo: 0.72, headHi: 0.80),   // 32-36 mm of 45
        PassportPreset(id: "au", label: "Australia — 35 × 45 mm", w: Passport.mm(35), h: Passport.mm(45), dpi: 300,
                       head: 0.76, headLo: 0.72, headHi: 0.80),   // 32-36 mm of 45
        PassportPreset(id: "ca", label: "Canada — 50 × 70 mm", w: Passport.mm(50), h: Passport.mm(70), dpi: 300,
                       head: 0.48, headLo: 0.45, headHi: 0.51),   // 31-36 mm of 70
        PassportPreset(id: "cn", label: "China visa — 33 × 48 mm", w: Passport.mm(33), h: Passport.mm(48), dpi: 300,
                       head: 0.63, headLo: 0.59, headHi: 0.68),   // 28-33 mm of 48
        PassportPreset(id: "jp", label: "Japan — 35 × 45 mm", w: Passport.mm(35), h: Passport.mm(45), dpi: 300,
                       head: 0.76, headLo: 0.72, headHi: 0.80),   // 34 ± 2 mm of 45
        PassportPreset(id: "sq", label: "Square — 35 × 35 mm", w: Passport.mm(35), h: Passport.mm(35), dpi: 300),
    ]
}

/// The background colours (the #pp-swatches buttons).
struct PassportColor: Identifiable, Hashable {
    let hex: String
    let name: String
    var id: String { hex }
    var rgb: (r: Double, g: Double, b: Double) {
        let v = Int(hex.dropFirst(), radix: 16) ?? 0xFFFFFF
        return (Double(v >> 16 & 255) / 255, Double(v >> 8 & 255) / 255, Double(v & 255) / 255)
    }

    static let all: [PassportColor] = [
        PassportColor(hex: "#ffffff", name: "White"),
        PassportColor(hex: "#f2f2f2", name: "Off-white"),
        PassportColor(hex: "#d7e6f5", name: "Light blue"),
        PassportColor(hex: "#c9d6e8", name: "Pale blue-grey"),
        PassportColor(hex: "#bfc4c9", name: "Light grey"),
    ]
}

// MARK: - Sheets

/// How many print cells fit on the 4 × 6 in sheet, upright or sideways (sheetPlan()).
struct SheetPlan: Equatable {
    var w: Int
    var h: Int
    var cols: Int
    var rows: Int
    var count: Int
    /// "6×4 in" sideways, "4×6 in" upright (SnapForge's words).
    var sizeText: String { w > h ? "6×4 in" : "4×6 in" }
    /// The paper, named as the print screen names it whichever way round the photos go.
    var paperText: String { "4×6 in" }

    static func best(cell: CGSize) -> SheetPlan {
        let pw = Int(cell.width), ph = Int(cell.height)
        var best: SheetPlan?
        for (w, h) in [(Passport.sheetShort, Passport.sheetLong), (Passport.sheetLong, Passport.sheetShort)] {
            let cols = max(1, w / pw), rows = max(1, h / ph)
            if best == nil || cols * rows > best!.count {
                best = SheetPlan(w: w, h: h, cols: cols, rows: rows, count: cols * rows)
            }
        }
        return best!
    }
}

/// Where the photos go on a sheet: top-left corners, in sheet pixels.
struct SheetLayout: Equatable {
    var size: CGSize
    var cell: CGSize
    var origins: [CGPoint]

    /// "Download print sheet" (composeSheet()): the best plan, a gutter of 1.3% of the sheet
    /// width (at least 6 px) made smaller until the block fits, the block centred.
    static func printSheet(cell: CGSize) -> (layout: SheetLayout, plan: SheetPlan) {
        let b = SheetPlan.best(cell: cell)
        let pw = Int(cell.width), ph = Int(cell.height)
        var g = max(6, jsRound(Double(b.w) * 0.013))
        while g > 0 && (b.cols * pw + (b.cols - 1) * g > b.w || b.rows * ph + (b.rows - 1) * g > b.h) { g -= 2 }
        if g < 0 { g = 0 }
        let blockW = b.cols * pw + (b.cols - 1) * g, blockH = b.rows * ph + (b.rows - 1) * g
        let left = jsRound(Double(b.w - blockW) / 2), top = jsRound(Double(b.h - blockH) / 2)
        var origins: [CGPoint] = []
        for r in 0..<b.rows {
            for c in 0..<b.cols {
                origins.append(CGPoint(x: left + c * (pw + g), y: top + r * (ph + g)))
            }
        }
        return (SheetLayout(size: CGSize(width: b.w, height: b.h), cell: cell, origins: origins), b)
    }

    /// "Sheet with cut marks" (composeEnhancedSheet()): always upright 1200 × 1800, a 12 px gutter
    /// made smaller where the photos fill the width (USA), the block centred.
    static func cutMarksSheet(cell: CGSize) -> SheetLayout {
        let W = Passport.sheetShort, H = Passport.sheetLong
        let pw = Int(cell.width), ph = Int(cell.height)
        let cols = max(1, W / pw), rows = max(1, H / ph)
        var gutter = jsRound(Double(min(W, H)) * 0.01)
        if cols > 1 { gutter = min(gutter, Int((Double(W - cols * pw) / Double(cols - 1)).rounded(.down))) }
        if rows > 1 { gutter = min(gutter, Int((Double(H - rows * ph) / Double(rows - 1)).rounded(.down))) }
        gutter = max(0, gutter)
        let totalW = cols * pw + (cols - 1) * gutter, totalH = rows * ph + (rows - 1) * gutter
        let ox = jsRound(Double(W - totalW) / 2), oy = jsRound(Double(H - totalH) / 2)
        var origins: [CGPoint] = []
        for r in 0..<rows {
            for c in 0..<cols {
                origins.append(CGPoint(x: ox + c * (pw + gutter), y: oy + r * (ph + gutter)))
            }
        }
        return SheetLayout(size: CGSize(width: W, height: H), cell: cell, origins: origins)
    }

    /// Length of the corner crop marks.
    var markLength: CGFloat { CGFloat(min(12, jsRound(Double(min(cell.width, cell.height)) * 0.04))) }
}

// MARK: - Frame

/// The face, as auto-fit uses it: eye centres and the bottom of the face, in source pixels.
struct FaceMarks: Equatable {
    var eyeX: CGFloat
    var eyeY: CGFloat
    /// The two eyes' heights, for the tilt check.
    var rY: CGFloat
    var lY: CGFloat
    var chinY: CGFloat
    /// Crown to chin, estimated from eyes to chin (Passport.eyesToChin of the head).
    var headPx: CGFloat { max(1, (chinY - eyeY) / Passport.eyesToChin) }
}

/// How the photo sits in the editor frame: source pixels × scale, its top-left at (offX, offY),
/// in frame pixels (scale, offX, offY in 01-block.js).
struct PhotoFit: Equatable {
    var scale: CGFloat
    var offX: CGFloat
    var offY: CGFloat

    /// The photo just covering the frame, at 92%, centred and 4% of the height up (fitImage()).
    static func initial(image: CGSize, frame: CGSize) -> PhotoFit {
        let cover = max(frame.width / image.width, frame.height / image.height)
        let s = cover * 0.92
        return PhotoFit(scale: s, offX: (frame.width - image.width * s) / 2,
                        offY: (frame.height - image.height * s) / 2 - frame.height * 0.04)
    }

    /// The zoom slider's ends: 0.4 to 3 times the cover size, to 3 decimals (syncZoom()).
    static func zoomRange(image: CGSize, frame: CGSize) -> ClosedRange<CGFloat> {
        let cover = Double(max(frame.width / image.width, frame.height / image.height))
        func fixed3(_ v: Double) -> CGFloat { CGFloat((v * 1000).rounded() / 1000) }
        return fixed3(cover * 0.4)...fixed3(cover * 3)
    }

    /// Zoom to [scale] keeping [anchor] (frame pixels) still.
    func zoomed(to newScale: CGFloat, about anchor: CGPoint) -> PhotoFit {
        let k = newScale / scale
        return PhotoFit(scale: newScale, offX: anchor.x - (anchor.x - offX) * k, offY: anchor.y - (anchor.y - offY) * k)
    }

    func moved(dx: CGFloat, dy: CGFloat) -> PhotoFit {
        PhotoFit(scale: scale, offX: offX + dx, offY: offY + dy)
    }

    /// "Auto-fit face" (autoFit()): head (crown to chin) at the preset's share of the height, eyes
    /// on the eye line, the point between the eyes in the middle.
    static func autoFit(face: FaceMarks, preset: PassportPreset, image: CGSize, frame: CGSize) -> PhotoFit {
        let targetHead = CGFloat(preset.headFraction) * frame.height
        let eyeTargetY = CGFloat(preset.eyeLine) * frame.height
        let range = zoomRange(image: image, frame: frame)
        let ns = min(max(targetHead / face.headPx, range.lowerBound), range.upperBound)
        return PhotoFit(scale: ns, offX: frame.width / 2 - face.eyeX * ns, offY: eyeTargetY - face.eyeY * ns)
    }
}

// MARK: - Photo check

/// One line of the photo check: a green tick, an amber "!" or a red cross.
struct CheckRow: Identifiable, Equatable {
    enum State { case ok, warn, bad }
    var state: State
    var label: String
    var tip: String? = nil
    var id: String { label }
}

/// The frame's measurements the check uses (_stats()): colour spread of the top 6% and the side
/// 5% strips, and the brightness of the middle of the frame.
struct PhotoStats: Equatable {
    /// nil when too little of the wall shows to judge it.
    var bgStd: Double?
    var faceLum: Double

    /// Background samples needed for a verdict on the wall.
    static let minWallSamples = 50

    /// [rgba]: the frame as shown (photo over the background colour), [w] × [h] pixels.
    /// [head], in the same pixels, is left out of the wall's sample once the face is known
    /// (headArea), and the side strips stop at its bottom, the chin, so hair and shoulders don't
    /// count as a busy wall. Without it this is SnapForge's _stats() exactly.
    static func measure(rgba d: [UInt8], w pw: Int, h ph: Int, head: CGRect? = nil) -> PhotoStats? {
        guard pw > 0, ph > 0, d.count >= pw * ph * 4 else { return nil }
        let t = max(2, jsRound(Double(ph) * 0.06)), sw = max(2, jsRound(Double(pw) * 0.05))
        var sr = 0.0, sg = 0.0, sb = 0.0
        var arr: [(Double, Double, Double)] = []
        func ad(_ xx: Int, _ yy: Int) {
            if let head, head.contains(CGPoint(x: CGFloat(xx) + 0.5, y: CGFloat(yy) + 0.5)) { return }
            let i = (yy * pw + xx) * 4
            let r = Double(d[i]), g = Double(d[i + 1]), b = Double(d[i + 2])
            sr += r; sg += g; sb += b
            arr.append((r, g, b))
        }
        var yy = 0
        while yy < t {
            var xx = 0
            while xx < pw { ad(xx, yy); xx += 3 }
            yy += 1
        }
        let sideEnd = head.map { min(ph, max(t, Int($0.maxY.rounded(.up)))) } ?? ph
        yy = t
        while yy < sideEnd {
            for xx in 0..<sw { ad(xx, yy) }
            for xx in (pw - sw)..<pw { ad(xx, yy) }
            yy += 3
        }
        var bgStd: Double?
        if !arr.isEmpty && (head == nil || arr.count >= minWallSamples) {
            let bn = Double(arr.count), mr = sr / bn, mg = sg / bn, mb = sb / bn
            var vv = 0.0
            for (r, g, b) in arr { vv += (r - mr) * (r - mr) + (g - mg) * (g - mg) + (b - mb) * (b - mb) }
            bgStd = (vv / bn).squareRoot()
        } else if head == nil {
            return nil
        }
        var ls = 0.0, ln = 0.0
        yy = jsRound(Double(ph) * 0.22)
        while yy < jsRound(Double(ph) * 0.78) {
            var xx = jsRound(Double(pw) * 0.28)
            while xx < jsRound(Double(pw) * 0.72) {
                let i = (yy * pw + xx) * 4
                ls += 0.2126 * Double(d[i]) + 0.7152 * Double(d[i + 1]) + 0.0722 * Double(d[i + 2])
                ln += 1
                xx += 3
            }
            yy += 3
        }
        return PhotoStats(bgStd: bgStd, faceLum: ls / max(1, ln))
    }

    /// The head in frame pixels, a little larger than the face model's crown-to-chin box: from
    /// above the hair to the chin, 0.8 of the head's height wide (hair and ears), centred on the eyes.
    static func headArea(face: FaceMarks, fit: PhotoFit) -> CGRect {
        let head = face.headPx * fit.scale
        let cx = face.eyeX * fit.scale + fit.offX, eyes = face.eyeY * fit.scale + fit.offY
        let top = eyes - (1 - Passport.eyesToChin + 0.13) * head
        let chin = face.chinY * fit.scale + fit.offY
        return CGRect(x: cx - 0.4 * head, y: top, width: 0.8 * head, height: max(0, chin - top))
    }
}

enum PhotoCheck {
    /// Shown until the face has been found (runCheck() without lastFace).
    static let autoFitHint = "Tap Auto-fit face to check head size, tilt & centring."

    /// The rows of the photo check, in SnapForge's order and words (runCheck()).
    static func rows(face: FaceMarks?, fit: PhotoFit, preset: PassportPreset, frame: CGSize,
                     removed: Bool, stats: PhotoStats?) -> [CheckRow] {
        var rows: [CheckRow] = []
        if let face {
            let headFrac = Double(face.headPx * fit.scale / frame.height)
            let lo = preset.headLow, hi = preset.headHigh, mid = (lo + hi) / 2
            if headFrac >= lo && headFrac <= hi {
                rows.append(CheckRow(state: .ok, label: "Head size looks right"))
            } else if headFrac >= lo - 0.08 && headFrac <= hi + 0.08 {
                rows.append(CheckRow(state: .warn, label: "Head size a little " + (headFrac < mid ? "small" : "large"), tip: "Auto-fit nudges it"))
            } else {
                rows.append(CheckRow(state: .bad, label: "Head " + (headFrac < mid ? "too small" : "too large"), tip: "tap Auto-fit"))
            }
            let tilt = Double(abs(face.rY - face.lY) / face.headPx)
            rows.append(tilt < 0.045 ? CheckRow(state: .ok, label: "Eyes are level")
                        : tilt < 0.09 ? CheckRow(state: .warn, label: "Head slightly tilted")
                        : CheckRow(state: .bad, label: "Head is tilted", tip: "straighten the photo"))
            let ex = face.eyeX * fit.scale + fit.offX
            let off = Double(abs(ex - frame.width / 2) / frame.width)
            rows.append(off < 0.05 ? CheckRow(state: .ok, label: "Face is centred")
                        : off < 0.10 ? CheckRow(state: .warn, label: "Slightly off-centre")
                        : CheckRow(state: .bad, label: "Face off-centre", tip: "drag to centre"))
        }
        if let st = stats {
            if removed {
                rows.append(CheckRow(state: .ok, label: "Background is plain"))
            } else if let bgStd = st.bgStd {
                rows.append(bgStd < 22 ? CheckRow(state: .ok, label: "Background looks plain")
                            : bgStd < 42 ? CheckRow(state: .warn, label: "Background a bit busy", tip: "a plain wall is best")
                            : CheckRow(state: .bad, label: "Background not plain", tip: "use Remove background"))
            }
            rows.append(st.faceLum >= 92 && st.faceLum <= 208 ? CheckRow(state: .ok, label: "Lighting looks good")
                        : st.faceLum < 92 ? CheckRow(state: .warn, label: "Photo looks a little dark")
                        : CheckRow(state: .warn, label: "Photo looks a little bright"))
        }
        return rows
    }
}

// MARK: - Lighting

/// "Adjust lighting" (passport-enhancer.js): brightness and contrast, then a shadow lift and a
/// highlight pull measured on that result. All at 0 is the photo exactly as it came.
struct Lighting: Equatable {
    var bright = 0
    var contrast = 0
    var shadows = 0
    var highlights = 0

    /// The "Auto" button.
    static let auto = Lighting(bright: 12, contrast: 8, shadows: 10, highlights: 5)
    static let ranges: [WritableKeyPath<Lighting, Int>: ClosedRange<Int>] = [
        \.bright: -50...50, \.contrast: -50...50, \.shadows: 0...50, \.highlights: 0...30,
    ]

    var isOn: Bool { bright != 0 || contrast != 0 || shadows != 0 || highlights != 0 }

    /// applyLighting() on straight (not premultiplied) RGBA; alpha is left as it is.
    func apply(_ d: inout [UInt8]) {
        let add = Double(bright) * 2.55, k = Double(contrast + 50) / 50
        let sAmt = Double(shadows) * 0.5, hAmt = Double(highlights) * 0.5
        func level(_ v: UInt8) -> Double {
            Double(min(255, max(0, jsRound((Double(v) - 128) * k + 128 + add))))
        }
        d.withUnsafeMutableBufferPointer { p in
            var i = 0
            while i + 3 < p.count {
                let r = level(p[i]), g = level(p[i + 1]), u = level(p[i + 2])
                let lum = 0.2126 * r + 0.7152 * g + 0.0722 * u
                var f = 0.0
                if lum < 128 && sAmt > 0 { f = (128 - lum) / 128 * sAmt }
                else if lum > 128 && hAmt > 0 { f = -(lum - 128) / 127 * hAmt }
                p[i] = clampedByte(r + f); p[i + 1] = clampedByte(g + f); p[i + 2] = clampedByte(u + f)
                i += 4
            }
        }
    }
}

// MARK: - Background

enum Matte {
    /**
     The cut-out's edge (removeBgAI()): [mask] is the person matte, 0-255, already scaled to the
     photo and blurred. Coverage goes through a smoothstep from 0.3 to 0.7; half-covered pixels
     are cleaned of the old background, F = C + k(C - B), B the background colour nearby (from a
     coarse grid of clearly-background pixels, grown into the cells the person covers) and k
     capped, so a coloured wall doesn't bleed into the new background. [d] is straight RGBA.
     */
    static func apply(_ d: inout [UInt8], mask pa: [UInt8], width W: Int, height H: Int) {
        // SnapForge keeps the grid in Float32Arrays and does the arithmetic in doubles; so does this.
        let G = max(8, jsRound(Double(max(W, H)) / 40))
        let gw = (W + G - 1) / G, gh = (H + G - 1) / G, n = gw * gh
        var sr = [Float](repeating: 0, count: n), sg = sr, sb = sr, sn = sr
        var y = 0
        while y < H {
            var x = 0
            while x < W {
                let p = Double(pa[y * W + x]) / 255
                if p < 0.15 {
                    let i = (y * W + x) * 4, wgt = 1 - p, c = (y / G) * gw + x / G
                    sr[c] = Float(Double(sr[c]) + Double(d[i]) * wgt)
                    sg[c] = Float(Double(sg[c]) + Double(d[i + 1]) * wgt)
                    sb[c] = Float(Double(sb[c]) + Double(d[i + 2]) * wgt)
                    sn[c] = Float(Double(sn[c]) + wgt)
                }
                x += 2
            }
            y += 2
        }
        var br = [Float](repeating: 0, count: n), bg = br, bb = br
        var has = [Bool](repeating: false, count: n)
        for c in 0..<n where sn[c] > 0 {
            br[c] = Float(Double(sr[c]) / Double(sn[c])); bg[c] = Float(Double(sg[c]) / Double(sn[c])); bb[c] = Float(Double(sb[c]) / Double(sn[c]))
            has[c] = true
        }
        for _ in 0..<max(gw, gh) {
            var nr = br, ng = bg, nb = bb, nh = has, grew = false
            for gy in 0..<gh {
                for gx in 0..<gw {
                    let c = gy * gw + gx
                    if has[c] { continue }
                    var ar = 0.0, ag = 0.0, ab = 0.0, an = 0.0
                    for (ox, oy) in [(1, 0), (-1, 0), (0, 1), (0, -1)] {
                        let xx = gx + ox, yy = gy + oy
                        if xx < 0 || yy < 0 || xx >= gw || yy >= gh { continue }
                        let k = yy * gw + xx
                        if has[k] { ar += Double(br[k]); ag += Double(bg[k]); ab += Double(bb[k]); an += 1 }
                    }
                    if an > 0 { nr[c] = Float(ar / an); ng[c] = Float(ag / an); nb[c] = Float(ab / an); nh[c] = true; grew = true }
                }
            }
            br = nr; bg = ng; bb = nb; has = nh
            if !grew { break }
        }
        for y in 0..<H {
            for x in 0..<W {
                let i = (y * W + x) * 4
                var a = (Double(pa[y * W + x]) / 255 - 0.3) / 0.4
                a = a < 0 ? 0 : (a > 1 ? 1 : a)
                a = a * a * (3 - 2 * a)
                if a >= 0.995 { d[i + 3] = 255; continue }
                if a <= 0.005 { d[i + 3] = 0; continue }
                let c = (y / G) * gw + x / G
                if has[c] {
                    let k = min(0.6, (1 - a) / a) * 0.8
                    d[i] = clampedByte(max(0, min(255, Double(d[i]) + k * (Double(d[i]) - Double(br[c])))))
                    d[i + 1] = clampedByte(max(0, min(255, Double(d[i + 1]) + k * (Double(d[i + 1]) - Double(bg[c])))))
                    d[i + 2] = clampedByte(max(0, min(255, Double(d[i + 2]) + k * (Double(d[i + 2]) - Double(bb[c])))))
                }
                d[i + 3] = clampedByte(Double(jsRound(a * 255)))
            }
        }
    }

    /// The blur that rounds the matte's steps: max(2, round(long side / 200)) px.
    static func blurRadius(width: Int, height: Int) -> Int { max(2, jsRound(Double(max(width, height)) / 200)) }
}

/// The fallback when the person can't be found (removeBgLocal()): clears the pixels joined to the
/// photo's edge whose colour is within [tolerance] of the average of eight edge points.
enum FloodFill {
    static let defaultTolerance = 55

    static func remove(_ d: inout [UInt8], width W: Int, height H: Int, tolerance: Int) {
        guard W > 0, H > 0, d.count >= W * H * 4 else { return }
        func px(_ x: Int, _ y: Int) -> (Double, Double, Double) {
            let i = (y * W + x) * 4
            return (Double(d[i]), Double(d[i + 1]), Double(d[i + 2]))
        }
        let s = [px(0, 0), px(W - 1, 0), px(0, H - 1), px(W - 1, H - 1), px(W >> 1, 0), px(W >> 1, H - 1), px(0, H >> 1), px(W - 1, H >> 1)]
        let br = s.map(\.0).reduce(0, +) / 8, bgc = s.map(\.1).reduce(0, +) / 8, bb = s.map(\.2).reduce(0, +) / 8
        let tol2 = Double(tolerance * tolerance)
        var visited = [Bool](repeating: false, count: W * H)
        var stack: [Int] = []
        stack.reserveCapacity(W * 4)
        func seed(_ p: Int) { if !visited[p] { visited[p] = true; stack.append(p) } }
        for x in 0..<W { seed(x); seed((H - 1) * W + x) }
        for y in 0..<H { seed(y * W); seed(y * W + W - 1) }
        while let p = stack.popLast() {
            let i = p * 4
            let dr = Double(d[i]) - br, dg = Double(d[i + 1]) - bgc, db = Double(d[i + 2]) - bb
            if dr * dr + dg * dg + db * db <= tol2 {
                d[i + 3] = 0
                let xx = p % W, yy = p / W
                if xx + 1 < W { seed(p + 1) }
                if xx > 0 { seed(p - 1) }
                if yy + 1 < H { seed(p + W) }
                if yy > 0 { seed(p - W) }
            }
        }
    }
}

// MARK: - Files

/// SnapForge's JPEG rules (setJpegDpi(), padJpeg(), exportJpeg()).
enum JPEGFile {
    /// Writes [dpi] into the JFIF header, adding one if the file has none.
    static func settingDPI(_ data: Data, dpi: Int) -> Data {
        var b = [UInt8](data)
        guard b.count >= 2, b[0] == 0xFF, b[1] == 0xD8 else { return data }
        let hi = UInt8(dpi >> 8 & 255), lo = UInt8(dpi & 255)
        if b.count >= 10 && b[2] == 0xFF && b[3] == 0xE0 && b[6] == 0x4A && b[7] == 0x46 && b[8] == 0x49 && b[9] == 0x46 {
            for (k, v) in [(13, UInt8(1)), (14, hi), (15, lo), (16, hi), (17, lo)] where k < b.count { b[k] = v }
            return Data(b)
        }
        let app0: [UInt8] = [0xFF, 0xE0, 0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01, 0x01, 0x01, hi, lo, hi, lo, 0x00, 0x00]
        return Data([0xFF, 0xD8] + app0 + b[2...])
    }

    /// Makes the file at least [size] bytes with a comment block after the JFIF header; the
    /// picture doesn't change (some forms reject small files).
    static func padded(_ data: Data, to size: Int) -> Data {
        var b = [UInt8](data)
        guard b.count >= 4, b[0] == 0xFF, b[1] == 0xD8, b.count < size else { return data }
        let at = b[2] == 0xFF && b[3] == 0xE0 ? 20 : 2
        var extra = max(4, size - b.count)
        var com: [UInt8] = []
        // One comment block, as SnapForge writes it; split only past a block's 64 KB limit.
        while extra > 0 {
            let part = min(extra, 65_537)
            let pad = max(0, part - 4), len = pad + 2
            com += [0xFF, 0xFE, UInt8(len >> 8 & 255), UInt8(len & 255)] + [UInt8](repeating: 0, count: pad)
            extra -= max(4, part)
        }
        b.insert(contentsOf: com, at: min(at, b.count))
        return Data(b)
    }

    /// The quality steps exportJpeg() tries: 0.92, then 0.08 lower while the file is over the
    /// limit and the quality above 0.5.
    static func nextQuality(after q: Double) -> Double { Double(jsRound((q - 0.08) * 100)) / 100 }

    /// Encodes with [encode] at 0.92 and lower until under [maxKb], sets the DPI, then pads to [minKb].
    static func export(dpi: Int, minKb: Int?, maxKb: Int?, encode: (Double) -> Data) -> Data {
        var q = 0.92
        while true {
            var out = settingDPI(encode(q), dpi: dpi)
            if let maxKb, out.count > maxKb * 1024, q > 0.5 {
                q = nextQuality(after: q)
                continue
            }
            if let minKb, out.count < minKb * 1024 { out = padded(out, to: minKb * 1024) }
            return out
        }
    }

    /// File names as SnapForge gives them.
    static func singleName(_ p: PassportPreset) -> String { "passport-\(p.id)-\(p.w)x\(p.h).jpg" }
    static func sheetName(_ p: PassportPreset, count: Int) -> String { "passport-sheet-\(p.id)-\(count)up.jpg" }
    static func cutMarksName(_ p: PassportPreset) -> String {
        "passport-sheet-cutmarks-" + String(p.label.unicodeScalars.filter { $0.isASCII && ($0.properties.isAlphabetic || ("0"..."9").contains(Character($0))) }.map(Character.init)) + ".jpg"
    }
    static func pdfName(_ p: PassportPreset) -> String {
        var out = "", gap = false
        for ch in p.label {
            if ch.isASCII && (ch.isLetter || ch.isNumber) {
                if gap && !out.isEmpty { out.append("_") }
                out.append(ch)
                gap = false
            } else {
                gap = true
            }
        }
        return (out.isEmpty ? "passport" : out) + ".pdf"
    }
}
