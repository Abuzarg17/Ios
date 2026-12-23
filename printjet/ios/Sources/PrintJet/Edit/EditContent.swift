import Foundation

/**
 A line of text or a picture that a page has itself, in points of the page as shown. [places] are the
 commands it is made of; none if it was read in a picture of the page.
 */
struct EditPiece: Hashable {
    /// The same place as an object's, for the geometry.
    var box: EditItem
    var places: Set<EditPlace> = []
    /// Nil for a picture.
    var text: String?
    /// How its letters look. The colour is nil if only the page as it is seen can tell.
    var size: CGFloat = 0
    var font = PageFont.sans
    var bold = false
    var italic = false
    var colour: Argb?
    /// How far its baseline is below its top.
    var base: CGFloat = 0
    /// A picture is seen the other way round.
    var flipX = false
}

/**
 Reads what a page draws: where its text and pictures are, and how far each text command moves on, so
 that one can be taken out without moving what follows. A command is known by its number in its
 content, counted from 0; one in a drawing within the page by the number of the command that draws
 this, then its own. What it can't read for certain isn't offered.
 */
final class EditContent {
    typealias Measure = (_ text: String, PageFont, _ bold: Bool, _ italic: Bool) -> Double

    /// What one command writes.
    private struct Run {
        var place: EditPlace
        var text: String
        var at: CGPoint
        var end: CGPoint
        var angle: CGFloat
        var size: CGFloat
        var colour: Argb?
        var font: EditPdfFont
    }

    /// What a marked part of a page is said to be.
    private struct Told {
        var text: String?
        /// The letters in it can be read, which is better; or they couldn't, and this stands for all of them.
        var isRead = false, isUsed = false
    }

    /// What q keeps and Q brings back.
    private struct State {
        var to = PdfMatrix()
        var font: EditPdfFont?
        var size = 0.0, letter = 0.0, word = 0.0, wide = 1.0, lead = 0.0, rise = 0.0, mode = 0, stroke = 1.0
        var fill = Ink(), line = Ink()
    }

    private struct Ink {
        var kind: PdfObject = .name("DeviceGray")
        var colour: Argb? = .black
    }

    private let pdf: PdfRaw
    private let measure: Measure
    private let page: Int
    private let place: PdfPlace
    /// Layers that aren't shown.
    private let hidden: Set<Int>
    private var fonts: [Int: EditPdfFont] = [:]
    private var runs: [Run] = []
    /// Where something is written that can't be read.
    private var gaps: [(at: CGPoint, end: CGPoint)] = []
    /// Where text is seen, and in which font, also if its letters can't be read.
    struct Written {
        var at: CGPoint
        var end: CGPoint
        var angle: CGFloat
        var size: CGFloat
        var font: EditPdfFont
        /// Its edges are drawn as well, so that it looks bold.
        var isThick: Bool
    }
    private(set) var written: [Written] = []
    private var pictures: [EditPiece] = []
    /// How far each text command moves on, in the units of TJ; missing if that isn't known.
    private(set) var moves: [EditPlace: Double] = [:]
    /// The picture commands, with what they draw and what this may need.
    private var drawn: [EditPlace: (command: Data, resources: [String: PdfObject])] = [:]

    /// Reads page [page], the [n]th object of the PDF.
    init(_ pdf: PdfRaw, _ n: Int, page: Int, measure: @escaping Measure) throws {
        (self.pdf, self.measure, self.page, place) = (pdf, measure, page, pdf.place(pdf[n].dict))
        let layers = pdf.root["OCProperties"].map { pdf[$0].dict }?["D"].map { pdf[$0].dict } ?? [:]
        hidden = Set((layers["OFF"].flatMap { pdf[$0].object.array } ?? []).compactMap(\.ref))
        guard let content = pdf.content(pdf[n].dict) else { throw LibraryError("PrintJet can't read this page.") }
        var state = State()
        state.to = place.fromScreen.inverse
        try read(content, pdf[n].dict["Resources"].map { pdf[$0].dict } ?? [:], state, [], shows: true)
    }

    /// What can be changed; a picture that fills the page is its paper, and left out.
    var pieces: [EditPiece] { pictures + lines() }

    // MARK: - Commands

    private func point(_ m: PdfMatrix, _ x: Double = 0, _ y: Double = 0) -> CGPoint { let p = m(x, y); return CGPoint(x: p.x, y: p.y) }

    private func read(_ content: Data, _ resources: [String: PdfObject], _ start: State, _ path: EditPlace, shows: Bool) throws {
        func from(_ kind: String, _ name: String?) -> PdfObject? { name.flatMap { n in resources[kind].flatMap { pdf[$0].dict[n] } } }
        var s = start, kept: [State] = [], n = -1, stopped = false
        // Where the text is; nil after letters that move on by nobody knows how much.
        var text: PdfMatrix? = PdfMatrix(), row = PdfMatrix()
        /// For each part that is marked, whether it is seen.
        var marked: [Bool] = []
        /// What each of them says it is, for letters that can't be read. Browsers write so what a font swaps another shape in for.
        var told: [Told] = []
        func next(_ x: Double, _ y: Double) { (row, text) = { ($0, $0) }(PdfMatrix(x: x, y: y).then(row)) }

        EditCommands(content).eachWithPlace { command, all, range in
            n += 1
            if n % 2000 == 0, Task.isCancelled { stopped = true; return false }
            let v = all.compactMap(\.number), here = path + [n]
            switch command {
            case "q": kept.append(s)
            case "Q": if let last = kept.popLast() { s = last }
            case "cm" where v.count == 6: s.to = PdfMatrix(a: v[0], b: v[1], c: v[2], d: v[3], x: v[4], y: v[5]).then(s.to)
            case "w" where v.count == 1: s.stroke = v[0]
            case "BT": (text, row) = (PdfMatrix(), PdfMatrix())
            case "Tf": (s.font, s.size) = (font(from("Font", all.first?.name)), v.last ?? 0)
            case "gs":
                if let own = from("ExtGState", all.first?.name).map({ pdf[$0].dict["Font"] }), let own = own.flatMap({ pdf[$0].object.array }), own.count == 2 { (s.font, s.size) = (font(own[0]), own[1].number ?? 0) }
            case "Tc" where !v.isEmpty: s.letter = v[0]
            case "Tw" where !v.isEmpty: s.word = v[0]
            case "Tz" where !v.isEmpty: s.wide = v[0] / 100
            case "TL" where !v.isEmpty: s.lead = v[0]
            case "Ts" where !v.isEmpty: s.rise = v[0]
            case "Tr" where !v.isEmpty: s.mode = Int(v[0])
            case "Td" where v.count == 2: next(v[0], v[1])
            case "TD" where v.count == 2:
                s.lead = -v[1]
                next(v[0], v[1])
            case "Tm" where v.count == 6: (row, text) = { ($0, $0) }(PdfMatrix(a: v[0], b: v[1], c: v[2], d: v[3], x: v[4], y: v[5]))
            case "T*": next(0, -s.lead)
            case "Tj", "'", "\"", "TJ":
                if command == "\"", v.count == 2 { (s.word, s.letter) = (v[0], v[1]) }
                if command == "'" || command == "\"" { next(0, -s.lead) }
                var own = Told()
                let i = told.lastIndex { $0.text != nil && !$0.isRead }
                if let i { own = told[i] }
                write(command == "TJ" ? all.first?.array ?? [] : all.suffix(1), here, s, &text, &own, shows: shows && !marked.contains(false))
                if let i { told[i] = own }
            case "g", "rg", "k": s.fill = Ink(kind: .name(["g": "DeviceGray", "rg": "DeviceRGB"][command] ?? "DeviceCMYK"), colour: Self.colour(v))
            case "G", "RG", "K": s.line = Ink(kind: .name(["G": "DeviceGray", "RG": "DeviceRGB"][command] ?? "DeviceCMYK"), colour: Self.colour(v))
            case "cs": s.fill = Ink(kind: from("ColorSpace", all.first?.name) ?? all.first ?? .null, colour: .black)
            case "CS": s.line = Ink(kind: from("ColorSpace", all.first?.name) ?? all.first ?? .null, colour: .black)
            case "sc", "scn": s.fill.colour = colour(v, in: s.fill.kind)
            case "SC", "SCN": s.line.colour = colour(v, in: s.line.kind)
            case "BMC":
                marked.append(true)
                told.append(Told())
            case "BDC": marked.append(isShown(all.count == 2 && all[0].name == "OC" ? from("Properties", all[1].name) : nil))
                told.append(Told(text: all.last.flatMap { $0.dict ?? from("Properties", $0.name).map { pdf[$0].dict } }?["ActualText"].flatMap { pdf[$0].object.text }))
            case "EMC":
                _ = marked.popLast()
                _ = told.popLast()
            case "BI":
                let command = content.subdata(in: range), own = Self.settings(command)
                if shows, !marked.contains(false), (own["IM"] ?? own["ImageMask"]) != .bool(true) { picture(here, s, command, resources) }
            case "Do":
                guard let object = from("XObject", all.first?.name), case let entry = pdf[object], entry.stream != nil else { break }
                let isSeen = shows && !marked.contains(false) && isShown(entry.dict["OC"])
                if entry.dict["Subtype"]?.name == "Image" {
                    if isSeen, entry.dict["ImageMask"] != .bool(true) { picture(here, s, content.subdata(in: range), resources) }
                } else if entry.dict["Subtype"]?.name == "Form", path.count < 12, let inner = pdf.decoded(entry) {
                    var own = s
                    let m = pdf.list(entry.dict["Matrix"]).compactMap(\.number)
                    if m.count == 6 { own.to = PdfMatrix(a: m[0], b: m[1], c: m[2], d: m[3], x: m[4], y: m[5]).then(s.to) }
                    // One without a list of its own uses that of what draws it.
                    do { try read(inner, entry.dict["Resources"].map { pdf[$0].dict } ?? resources, own, here, shows: isSeen) } catch { stopped = true; return false }
                }
            default: break
            }
            return true
        }
        if stopped { throw CancellationError() }
    }

    /// Whether what belongs to this layer, or to this set of them, is seen.
    private func isShown(_ layer: PdfObject?) -> Bool {
        guard let layer, !hidden.isEmpty else { return true }
        if let n = layer.ref, hidden.contains(n) { return false }
        guard pdf[layer].dict["Type"]?.name == "OCMD", let all = pdf[layer].dict["OCGs"] else { return true }
        let some = (all.ref.map { [$0] } ?? []) + (pdf[all].object.array ?? []).compactMap(\.ref)
        return some.isEmpty || !some.allSatisfy(hidden.contains)
    }

    private func font(_ object: PdfObject?) -> EditPdfFont? {
        guard let object, case let dict = pdf[object].dict, !dict.isEmpty else { return nil }
        if let n = object.ref, let known = fonts[n] { return known }
        let font = EditPdfFont(dict, pdf, measure: measure)
        if let n = object.ref { fonts[n] = font }
        return font
    }

    // MARK: - Text

    /// Hebrew and Arabic: some programs write them from left to right.
    private struct Placed {
        var at: CGPoint
        var end: CGPoint
        var text: String
    }

    private func write(_ parts: [PdfObject], _ here: EditPlace, _ s: State, _ text: inout PdfMatrix?, _ told: inout Told, shows: Bool) {
        guard let font = s.font, s.size != 0 else {
            text = nil
            return
        }
        var way = 0.0, letters: [Placed]? = [], out = "", isGap = false
        let start = text.map { PdfMatrix(a: s.size * s.wide, d: s.size, y: s.rise).then($0).then(s.to) }
        let from = start.map { point($0) } ?? .zero, along = start.map { point($0, 1, 0).from(from) } ?? .zero, up = start.map { point($0, 0, 1).from(from) } ?? .zero
        let angle = atan2(along.y, along.x) * 180 / .pi, long = hypot(along.x, along.y)
        // Letters that lean are longer than they are high.
        let high = long > 0 ? abs(along.x * up.y - along.y * up.x) / long : hypot(up.x, up.y), spaced = s.letter / s.size * long
        /// Room for a space between two letters, more than what is between all of them.
        func gap(_ a: CGPoint, _ b: CGPoint, _ spaced: CGFloat) -> Bool { b.from(a).turned(-angle).x - spaced > high * 0.2 }
        for part in parts {
            if let by = part.number { way -= by / 1000 * s.size; continue }
            guard let bytes = part.bytes else { continue }
            guard let all = font.letters(bytes) else {
                // Nobody knows where the rest of this line is.
                if start != nil, shows, s.mode != 3, s.mode != 7, !bytes.isEmpty { gaps.append((from, from)) }
                text = nil
                return
            }
            for one in all {
                let at = start.map { point($0, way / s.size, 0) } ?? .zero, end = start.map { point($0, way / s.size + one.wide, 0) } ?? .zero
                if let letter = one.text {
                    if let last = letters?.last, gap(last.end, at, spaced), !out.hasSuffix(" "), letter != " " { out += " " }
                    out += letter
                    letters?.append(Placed(at: at, end: end, text: letter))
                } else {
                    letters = nil
                    if !one.isSpace { isGap = true }
                }
                way += one.wide * s.size + s.letter + (one.isSpace ? s.word : 0)
            }
        }
        moves[here] = -way * 1000 / s.size
        guard let old = text else { return }
        text = PdfMatrix(x: way * s.wide).then(old)
        // Unseen text, mirrored text, and letters that can't be read are left alone.
        guard shows, s.mode != 3, s.mode != 7, along.x * up.y - along.y * up.x < 0 else { return }
        let thick = s.mode % 4 == 2 && s.fill.colour == s.line.colour && s.stroke * point(s.to, 1, 0).far(point(s.to)) > high * 0.01
        let to = start.map { point($0, way / s.size, 0) } ?? from
        written.append(Written(at: from, end: to, angle: angle, size: high, font: font, isThick: thick))
        if let said = told.text, told.isUsed || letters == nil {
            // In the order of the page, as letters are found on it.
            runs.append(Run(place: here, text: told.isUsed ? "" : said.runsLeft ? said.asRead : said, at: from, end: to, angle: angle, size: high, colour: (s.mode % 4 == 1 ? s.line : s.fill).colour, font: font))
            told.isUsed = true
            return
        }
        guard let letters, let first = letters.first, let last = letters.last else {
            if isGap { gaps.append((from, to)) }
            return
        }
        told.isRead = true
        var run = Run(place: here, text: out, at: first.at, end: last.end, angle: angle, size: high, colour: (s.mode % 4 == 1 ? s.line : s.fill).colour, font: font)
        if out.runsLeft {
            let placed = letters.sorted { $0.at.from(first.at).turned(-angle).x < $1.at.from(first.at).turned(-angle).x }
            (run.at, run.end, run.text) = (placed[0].at, placed[placed.count - 1].end, "")
            for (i, one) in placed.enumerated() {
                if i > 0, gap(placed[i - 1].end, one.at, 0) { run.text += " " }
                run.text += one.text.runsLeft ? String(one.text.reversed()) : one.text
            }
        }
        runs.append(run)
    }

    /// From a little above the capitals to below the tails, in parts of the size.
    private static let above: CGFloat = 0.92, below: CGFloat = 0.24

    /// Joins what stands on one line, side by side, in the same size.
    private func lines() -> [EditPiece] {
        var lines: [[Run]] = []
        /// The same text again, to make it bold.
        func again(_ a: Run, _ b: Run) -> Bool { a.text == b.text && a.at.far(b.at) < b.size * 0.15 }
        for run in runs {
            let at = lines.lastIndex { line in
                let last = line[line.count - 1], gap = run.at.from(last.end).turned(-last.angle)
                guard abs(run.angle - last.angle) < 1, (last.size * 0.8...last.size * 1.25).contains(run.size), abs(gap.y) < last.size * 0.2 else { return false }
                return (-last.size * 0.5...last.size * 0.9).contains(gap.x) || again(run, last)
            }
            if let at { lines[at].append(run) } else { lines.append([run]) }
        }
        return lines.compactMap { line in
            let first = line[0]
            var text = first.text, last = first
            for run in line.dropFirst() where !again(run, last) {
                if run.at.from(last.end).turned(-last.angle).x > last.size * 0.15, !text.hasSuffix(" "), !run.text.hasPrefix(" ") { text += " " }
                text += run.text
                last = run
            }
            let read = text.endTrimmed.asRead.endTrimmed, size = first.size, w = last.end.from(first.at).turned(-first.angle).x, high = size * (Self.above + Self.below)
            guard !read.isEmpty, w > 0 else { return nil }
            // It would stay on the page alone, and be missing in what is written instead.
            guard !gaps.contains(where: { gap in
                let a = gap.at.from(first.at).turned(-first.angle), b = gap.end.from(first.at).turned(-first.angle)
                return abs(a.y) < size * 0.2 && max(a.x, b.x) > -size * 0.1 && min(a.x, b.x) < w + size * 0.1
            }) else { return nil }
            let middle = first.at.plus(CGPoint(x: w / 2, y: high / 2 - size * Self.above).turned(first.angle))
            return EditPiece(
                box: EditItem(id: 0, page: page, x: middle.x, y: middle.y, w: w, h: high, look: .patch(.white), angle: first.angle), places: Set(line.map(\.place)),
                text: read, size: size, font: first.font.font, bold: first.font.bold, italic: first.font.italic, colour: first.colour, base: size * Self.above
            )
        }
    }

    // MARK: - Colours

    private static func colour(_ v: [Double]) -> Argb? {
        func part(_ x: Double) -> UInt32 { UInt32((min(1, max(0, x)) * 255).rounded()) }
        func made(_ r: Double, _ g: Double, _ b: Double) -> Argb { Argb(0xFF00_0000 | part(r) << 16 | part(g) << 8 | part(b)) }
        switch v.count {
        case 1: return made(v[0], v[0], v[0])
        case 3: return made(v[0], v[1], v[2])
        // Inks look different on every screen; black alone doesn't.
        case 4 where v[0] == 0 && v[1] == 0 && v[2] == 0: return made(1 - v[3], 1 - v[3], 1 - v[3])
        default: return nil
        }
    }

    private func colour(_ v: [Double], in kind: PdfObject) -> Argb? {
        let list = pdf[kind].object.array ?? [pdf[kind].object]
        switch list.first?.name {
        case "DeviceGray", "DeviceRGB", "DeviceCMYK", "CalGray", "CalRGB", "ICCBased", "G", "RGB", "CMYK": return Self.colour(v)
        case "Separation" where list.count == 4 && v.count == 1:
            // An ink of its own, said as a colour of another kind.
            let way = pdf[list[3]].dict
            func numbers(_ key: String, _ usual: [Double]) -> [Double] { way[key].map { pdf.list($0).compactMap(\.number) } ?? usual }
            let from = numbers("C0", [0]), to = numbers("C1", [1])
            guard way["FunctionType"]?.int == 2, from.count == to.count else { return nil }
            let t = pow(v[0], way["N"]?.number ?? 1)
            return colour(zip(from, to).map { $0 + t * ($1 - $0) }, in: list[2])
        default: return nil
        }
    }

    // MARK: - Pictures

    /// A picture that covers this much of the page is a scan.
    private static let paper = 0.9

    private func picture(_ here: EditPlace, _ s: State, _ command: Data, _ resources: [String: PdfObject]) {
        let o = point(s.to), right = point(s.to, 1, 0).from(o), up = point(s.to, 0, 1).from(o), w = hypot(right.x, right.y), h = hypot(up.x, up.y)
        guard w >= 4, h >= 4, w * h <= place.shown.width * place.shown.height * Self.paper else { return }
        // A leaning one would stand upright then.
        guard abs(right.x * up.x + right.y * up.y) < w * h * 0.02 else { return }
        // Right and up in the PDF are so here, too, unless it is seen the other way round.
        let flipped = right.x * up.y - right.y * up.x > 0, across = flipped ? right.times(-1) : right, middle = o.plus(right.plus(up).times(0.5))
        pictures.append(EditPiece(box: EditItem(id: 0, page: page, x: middle.x, y: middle.y, w: w, h: h, look: .patch(.white), angle: atan2(across.y, across.x) * 180 / .pi), places: [here], flipX: flipped))
        drawn[here] = (command, resources)
    }

    /// What a picture in the text itself says of itself, between BI and ID.
    private static func settings(_ command: Data) -> [String: PdfObject] {
        var dict: [String: PdfObject] = [:], r = PdfReader(command)
        _ = r.next()
        while let key = r.next()?.name, let value = r.next() { dict[key] = value }
        return dict
    }

    /// How many dots the picture at [at] has, and what draws it into a square of 1 point.
    func picture(at: EditPlace) -> (width: Double, height: Double, command: Data, resources: [String: PdfObject])? {
        guard let (command, resources) = drawn[at] else { return nil }
        var r = PdfReader(command)
        let dict = r.next()?.name.map { name in resources["XObject"].flatMap { pdf[$0].dict[name] }.map { pdf[$0].dict } ?? [:] } ?? Self.settings(command)
        func number(_ long: String, _ short: String) -> Double { (dict[long] ?? dict[short]).flatMap { pdf[$0].object.number } ?? 0 }
        let w = number("Width", "W"), h = number("Height", "H")
        return w >= 1 && h >= 1 ? (w, h, command, resources) : nil
    }
}

extension String {
    /// Without the spaces at its end.
    fileprivate var endTrimmed: String {
        var out = self[...]
        while out.last?.isWhitespace == true { out = out.dropLast() }
        return String(out)
    }
}
