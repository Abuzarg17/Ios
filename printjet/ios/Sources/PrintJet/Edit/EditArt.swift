import UIKit

/**
 Draws objects, on the screen and into the PDF alike, and keeps the pictures they need. All sizes are in
 points of the page as it is shown. From any thread.
 */
final class EditArt: @unchecked Sendable {
    private let lock = NSLock()
    /// The pictures of the page on the screen, and what was blurred on it.
    private var pictures: [EditLook: CGImage] = [:]
    private var blurs: [Under: CGImage] = [:]

    /// All that a blurred part depends on.
    private struct Under: Hashable {
        var item: EditItem
        var below: [EditItem]
        /// Whether their pictures were there already.
        var ready: [Bool]
        var paper: ObjectIdentifier?
    }

    /// Long edge of a picture on the screen, and how many can have that size.
    private static let screen: CGFloat = 1600, full = 4
    /// Dots for an inch of what becomes a picture, and the most for one edge: A4, and a little more.
    static let print: CGFloat = 300, most: CGFloat = 4000

    // MARK: - Pictures

    /// What a picture looks like depends on this, not on how it is flipped or how strong it is.
    private static func key(_ look: EditLook) -> EditLook? {
        switch look {
        case .photo(var p):
            (p.opacity, p.flipX, p.flipY) = (1, false, false)
            return .photo(p)
        case .signed: return look
        default: return nil
        }
    }

    private func loaded(_ look: EditLook) -> CGImage? { Self.key(look).flatMap { key in lock.withLock { pictures[key] } } }

    /**
     Loads the pictures of a page's objects, the more there are the smaller, so that there is room for
     all of them, and lets those of other pages go. True if there is something new. Off the main thread.
     */
    func load(_ looks: [EditLook]) -> Bool {
        let wanted = Set(looks.compactMap(Self.key))
        var edge = Self.screen, n = Self.full
        while n < wanted.count { (n, edge) = (n * 2, edge / 1.42) }
        lock.withLock { pictures = pictures.filter { wanted.contains($0.key) && CGFloat(max($0.value.width, $0.value.height)) <= edge } }
        var new = false
        for look in wanted where loaded(look) == nil {
            if Task.isCancelled { break }
            guard let picture = autoreleasepool(invoking: { try? Self.make(look, edge) }) else { continue }
            lock.withLock { pictures[look] = picture }
            new = true
        }
        return new
    }

    /// The picture of a photo or a signature, its long edge at most [edge].
    static func make(_ look: EditLook, _ edge: CGFloat) throws -> CGImage {
        switch look {
        case .signed(let s):
            guard let ink = ScanImaging.load(s.file, maxPixels: Int(edge)), let picture = Signature.tinted(ink, s.colour).cgImage else { throw LibraryError("A signature can't be read.") }
            return picture
        case .photo(let p):
            // With a frame around a part of it, that part gets the pixels.
            let part = max(0.1, p.crop.map { max($0.box.width, $0.box.height) } ?? 1)
            guard var picture = ScanImaging.load(p.file, maxPixels: Int(min(6000, edge / part))) else { throw LibraryError("A picture can't be read.") }
            if let crop = p.crop, crop != Corners(whole: CGSize(width: 1, height: 1)) {
                guard let cut = picture.straightened(Corners(crop.all.map { CGPoint(x: $0.x * CGFloat(picture.width), y: $0.y * CGFloat(picture.height)) })) else { throw LibraryError("A picture can't be cropped.") }
                picture = cut
            }
            return p.clear ? picture.withoutWhite() ?? picture : picture
        default: throw LibraryError("This has no picture.")
        }
    }

    // MARK: - Drawing a page

    /// Draws the objects of a page over its picture [paper]. What is blurred is worked out again only when something under it changes.
    func draw(_ items: [EditItem], _ page: CGSize, _ paper: UIImage?, in cg: CGContext) {
        /// What shows through number [n]: what it touches, and what the blurred ones among that touch.
        func below(_ n: Int) -> [Int] {
            var areas = [items[n].bounds]
            return items.indices.prefix(n).reversed().filter { k in
                guard areas.contains(where: { $0.overlaps(items[k].bounds) }) else { return false }
                if items[k].look == .blur { areas.append(items[k].bounds) }
                return true
            }.reversed()
        }
        var used: Set<Under> = []
        func blurred(_ n: Int) -> CGImage? {
            let under = below(n)
            let key = Under(item: items[n], below: under.map { items[$0] }, ready: under.map { loaded(items[$0].look) != nil }, paper: paper.map(ObjectIdentifier.init))
            used.insert(key)
            if let known = lock.withLock({ blurs[key] }) { return known }
            let new = Self.blurred(items[n], page) { small in
                paper?.draw(in: CGRect(origin: .zero, size: page))
                for k in under { one(k, small) }
            }
            lock.withLock { blurs[key] = new }
            return new
        }
        func one(_ n: Int, _ cg: CGContext) {
            var item = items[n]
            if var w = item.look.words, w.text.isEmpty {
                w.text = EditDesk.hint
                w.letters.colour = w.letters.colour.opacity(w.letters.colour.alpha * 0.4)
                item.look = .words(w)
            }
            Self.draw(item, in: cg) { look in look == .blur ? blurred(n) : loaded(look) }
        }
        for n in items.indices { one(n, cg) }
        lock.withLock { blurs = blurs.filter { used.contains($0.key) } }
    }

    /// The page's colour [at] a place, with [items] on it, as it is seen on the screen.
    func colour(_ at: CGPoint, _ items: [EditItem], _ page: CGSize, _ paper: UIImage) -> Argb? {
        let k = paper.size.width * paper.scale / page.width
        let spot = Self.bitmap(CGSize(width: 3, height: 3), opaque: true) { cg in
            cg.translateBy(x: 1.5 - at.x * k, y: 1.5 - at.y * k)
            cg.scaleBy(x: k, y: k)
            paper.draw(in: CGRect(origin: .zero, size: page))
            draw(items, page, paper, in: cg)
        }
        return spot?.mostCommonColour()
    }

    /**
     The picture of a page as it is seen, with [items] on it, to be printed: what is blurred in it is
     blurred for good. [paper] is the page itself, as many dots large as the picture gets.
     */
    static func flat(_ paper: CGImage, _ page: CGSize, _ items: [EditItem]) throws -> UIImage {
        let size = CGSize(width: paper.width, height: paper.height), format = UIGraphicsImageRendererFormat()
        (format.scale, format.opaque) = (1, true)
        format.preferredRange = .standard
        var problem: (any Error)?
        let out = UIGraphicsImageRenderer(size: size, format: format).image { context in
            UIImage(cgImage: paper).draw(in: CGRect(origin: .zero, size: size))
            let cg = context.cgContext
            cg.scaleBy(x: size.width / page.width, y: size.height / page.height)
            for item in items where problem == nil {
                autoreleasepool {
                    do {
                        // The page so far, with every object below this one on it.
                        let own = item.look == .blur ? blurred(item, page) { _ in context.currentImage.draw(in: CGRect(origin: .zero, size: page)) } : key(item.look) == nil ? nil : try make(item.look, edge(item))
                        draw(item, in: cg) { _ in own }
                    } catch { problem = error }
                }
            }
        }
        if let problem { throw problem }
        return out
    }

    /// How many dots the longer edge of an object's picture has on paper.
    private static func edge(_ item: EditItem) -> CGFloat { min(most, max(300, (max(item.w, item.h) * print / 72).rounded(.up))) }

    /// Draws [item] into a page of a PDF: text as text, lines as lines. Pictures go in as JPEGs unless something shows through them.
    static func write(_ item: EditItem, in cg: CGContext) throws {
        if let d = item.look.drawing, d.strokes.contains(where: \.erase) {
            // What was rubbed out of lines leaves shapes that only a picture can have.
            guard let picture = raster(d, min(print / 72 * item.w / d.width, 3000 / max(d.width, d.height))) else { return }
            return placed(item, cg) { UIImage(cgImage: picture).draw(in: $0) }
        }
        var picture: CGImage?
        if key(item.look) != nil {
            let made = try make(item.look, edge(item))
            // Core Graphics keeps a JPEG as it is, but would write every dot of any other picture.
            picture = made.hasAlpha ? made : UIImage(cgImage: made).jpegData(compressionQuality: 0.92).flatMap { CGDataProvider(data: $0 as CFData) }.flatMap { CGImage(jpegDataProviderSource: $0, decode: nil, shouldInterpolate: true, intent: .defaultIntent) } ?? made
        }
        draw(item, in: cg) { _ in picture }
    }

    // MARK: - One object

    private static func placed(_ item: EditItem, _ cg: CGContext, _ work: (CGRect) -> Void) {
        cg.saveGState()
        cg.translateBy(x: item.x, y: item.y)
        cg.rotate(by: item.angle * .pi / 180)
        cg.translateBy(x: -item.w / 2, y: -item.h / 2)
        UIGraphicsPushContext(cg)
        work(CGRect(x: 0, y: 0, width: item.w, height: item.h))
        UIGraphicsPopContext()
        cg.restoreGState()
    }

    /// Draws [item] on [cg], whose units are the points of the page. A picture that [picture] doesn't have is left out.
    private static func draw(_ item: EditItem, in cg: CGContext, picture: (EditLook) -> CGImage?) {
        placed(item, cg) { box in
            switch item.look {
            case .words(let w): EditLettering.draw(w, box.size)
            case .photo(let p):
                guard let picture = picture(item.look) else { return }
                cg.translateBy(x: p.flipX ? item.w : 0, y: p.flipY ? item.h : 0)
                cg.scaleBy(x: p.flipX ? -1 : 1, y: p.flipY ? -1 : 1)
                UIImage(cgImage: picture).draw(in: box, blendMode: .normal, alpha: p.opacity)
            case .signed, .blur: if let picture = picture(item.look) { UIImage(cgImage: picture).draw(in: box) }
            case .drawing(let d):
                cg.scaleBy(x: item.w / d.width, y: item.h / d.height)
                strokes(d.strokes, in: cg)
            case .shape(let s):
                let border = s.border(item.w, item.h), path = CGPath.of(s.kind.outline(item.w, item.h, inset: s.edge == nil ? 0 : border / 2))
                if s.kind.isFilled, let fill = s.fill { self.fill(path, fill, cg) }
                if let edge = s.edge { line(path, edge, border, sharp: s.kind.isFilled, cg) }
            case .mark(let m):
                let path = CGPath.of(m.kind.outline(item.w, item.h))
                if m.kind == .dot { fill(path, m.colour, cg) } else { line(path, m.colour, EditMarkKind.line * min(item.w, item.h), sharp: false, cg) }
            case .patch(let c): fill(CGPath(rect: box, transform: nil), c.opacity(1), cg)
            }
        }
    }

    /// What is rubbed out is rubbed out of the drawing, not of the page.
    static func strokes(_ all: [EditStroke], in cg: CGContext) {
        let rubbed = all.contains(where: \.erase)
        if rubbed { cg.beginTransparencyLayer(auxiliaryInfo: nil) }
        for s in all {
            cg.saveGState()
            if s.erase { cg.setBlendMode(.clear) }
            line(.of(s.outline), s.erase ? .black : s.colour, s.width, sharp: false, cg)
            cg.restoreGState()
        }
        if rubbed { cg.endTransparencyLayer() }
    }

    private static func fill(_ path: CGPath, _ colour: Argb, _ cg: CGContext) {
        cg.setFillColor(colour.ui.cgColor)
        cg.addPath(path)
        cg.fillPath()
    }

    /// [sharp]: with pointed corners, as closed shapes have.
    private static func line(_ path: CGPath, _ colour: Argb, _ width: CGFloat, sharp: Bool, _ cg: CGContext) {
        cg.setStrokeColor(colour.ui.cgColor)
        cg.setLineWidth(width)
        cg.setLineCap(.round)
        cg.setLineJoin(sharp ? .miter : .round)
        cg.setMiterLimit(4)
        cg.addPath(path)
        cg.strokePath()
    }

    // MARK: - Dots

    static func bitmap(_ size: CGSize, opaque: Bool, _ draw: (CGContext) -> Void) -> CGImage? {
        let format = UIGraphicsImageRendererFormat()
        (format.scale, format.opaque) = (1, opaque)
        format.preferredRange = .standard
        return UIGraphicsImageRenderer(size: CGSize(width: max(1, size.width.rounded(.up)), height: max(1, size.height.rounded(.up))), format: format).image { context in
            if opaque {
                UIColor.white.setFill()
                context.fill(context.format.bounds)
            }
            draw(context.cgContext)
        }.cgImage
    }

    /// A drawing as a picture, [dots] for each of its points; nil if everything is rubbed out.
    static func raster(_ d: EditDrawing, _ dots: CGFloat) -> CGImage? {
        let size = CGSize(width: d.width * dots, height: d.height * dots)
        let picture = bitmap(size, opaque: false) { cg in
            cg.scaleBy(x: dots, y: dots)
            strokes(d.strokes, in: cg)
        }
        return picture?.changed { px in stride(from: 3, to: px.count, by: 4).contains { px[$0] > 8 } }
    }

    /// Part of a page made unreadable: drawn small, then smoothed over about a tenth of its width and height, or more.
    private static func blurred(_ item: EditItem, _ page: CGSize, under: (CGContext) -> Void) -> CGImage? {
        // Nothing sharper than this is ever kept.
        let k = min(240 / max(item.w, item.h), 1), w = max(1, (item.w * k).rounded()), h = max(1, (item.h * k).rounded())
        let small = bitmap(CGSize(width: w, height: h), opaque: true) { cg in
            cg.scaleBy(x: w / item.w, y: h / item.h)
            cg.translateBy(x: item.w / 2, y: item.h / 2)
            cg.rotate(by: -item.angle * .pi / 180)
            cg.translateBy(x: -item.x, y: -item.y)
            under(cg)
        }
        // A close frame has few large letters or one line of small ones in it: they need more than a tenth, whatever the size of the page.
        let least = max(page.shorter * 0.02, min(min(item.w, item.h) * 0.18, page.shorter * 0.04))
        func reach(_ side: CGFloat) -> Int { Int((max(side * 0.06, least) * k).rounded(.up)) }
        return small?.changed { px in
            EditSmooth.smooth(&px, Int(w), Int(h), reach(item.w), reach(item.h))
            return true
        }
    }
}

extension CGPath {
    static func of(_ outline: EditOutline) -> CGPath {
        let path = CGMutablePath()
        for step in outline.steps {
            switch step {
            case .move(let p): path.move(to: p)
            case .line(let p): path.addLine(to: p)
            case .curve(let a, let b, let p): path.addCurve(to: p, control1: a, control2: b)
            case .close: path.closeSubpath()
            }
        }
        return path
    }
}

extension CGImage {
    var hasAlpha: Bool { ![.none, .noneSkipFirst, .noneSkipLast].contains(alphaInfo) }

    /// Its dots, each red, green, blue and opacity (these multiplied by it), row after row, changed by [work]; nil if that says so.
    func changed(_ work: (inout [UInt8]) -> Bool) -> CGImage? {
        var px = [UInt8](repeating: 0, count: width * height * 4)
        let info = CGImageAlphaInfo.premultipliedLast.rawValue, space = CGColorSpaceCreateDeviceRGB()
        let drawn = px.withUnsafeMutableBytes { bytes -> Bool in
            guard let c = CGContext(data: bytes.baseAddress, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4, space: space, bitmapInfo: info) else { return false }
            c.draw(self, in: CGRect(x: 0, y: 0, width: width, height: height))
            return true
        }
        guard drawn, work(&px), let data = CGDataProvider(data: Data(px) as CFData) else { return nil }
        return CGImage(width: width, height: height, bitsPerComponent: 8, bitsPerPixel: 32, bytesPerRow: width * 4, space: space, bitmapInfo: CGBitmapInfo(rawValue: info), provider: data, decode: nil, shouldInterpolate: true, intent: .defaultIntent)
    }

    /// White paper becomes see-through, softly at the edges of what is on it.
    func withoutWhite() -> CGImage? {
        changed { px in
            EditSmooth.clearWhite(&px)
            return true
        }
    }

    /// The colour of the writing on it.
    func ink() -> Argb? {
        var found: Argb?
        _ = changed { px in
            found = EditSmooth.mostCommon(px).map { EditSmooth.ink(px, $0) }
            return false
        }
        return found
    }

    /// The colour most of its dots have, those a few shades apart counted as the same: the paper's, not a letter's edge.
    func mostCommonColour() -> Argb? {
        var found: Argb?
        _ = changed { px in
            found = EditSmooth.mostCommon(px)
            return false
        }
        return found
    }
}
