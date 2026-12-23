import Foundation

/// The size of a scanned page in the document, in points, upright; a page wider than high lies on its side.
enum ScanPaperSize: String, CaseIterable, Identifiable, Codable {
    /// The picture's own shape.
    case original
    case a4, a5, card, letter, legal

    var id: String { rawValue }

    var label: String {
        switch self {
        case .original: "Original size"
        case .a4: "A4"
        case .a5: "A5"
        case .card: "Business card"
        case .letter: "Letter"
        case .legal: "Legal"
        }
    }

    var detail: String {
        switch self {
        case .original: "The shape of the picture"
        case .a4: "210 × 297 mm"
        case .a5: "148 × 210 mm"
        case .card: "57 × 95 mm"
        case .letter: "8.5 × 11 in"
        case .legal: "8.5 × 14 in"
        }
    }

    /// Nil for `original`.
    var points: CGSize? {
        switch self {
        case .original: nil
        case .a4: CGSize(width: 595, height: 842)
        case .a5: CGSize(width: 420, height: 595)
        case .card: CGSize(width: 162, height: 270)
        case .letter: CGSize(width: 612, height: 792)
        case .legal: CGSize(width: 612, height: 1008)
        }
    }

    /// Dots along the longer side for print, at 300 an inch; 0 for `original`.
    var dots: Int { points.map { Int($0.height) * 300 / 72 } ?? 0 }
}

/// How good the pictures in a document are, and so how large it gets.
enum ScanQuality: String, CaseIterable, Identifiable {
    case hd, high, medium, low

    var id: String { rawValue }

    var label: String {
        switch self {
        case .hd: "HD (300 dpi and more)"
        case .high: "High"
        case .medium: "Medium"
        case .low: "Low"
        }
    }

    var detail: String {
        switch self {
        case .hd: "For printing. Not with Original size."
        case .high: "For important documents"
        case .medium: "For sending in messengers"
        case .low: "Small files, for email"
        }
    }

    /// Of 100. At 100 a picture to which nothing is done goes into the document as it is.
    var jpeg: Int {
        switch self {
        case .hd, .high: 100
        case .medium: 90
        case .low: 70
        }
    }
}

/**
 One page of a scan: a picture in the store's folder, as it was taken, and what is done to it. The
 picture itself is never changed, so all of this can be changed again without loss.
 */
struct DocScanPage: Identifiable, Hashable {
    var id = UUID().uuidString
    var url: URL
    /// Clockwise: 0, 90, 180 or 270.
    var turn = 0
    var look = ScanLook.plain
    /// What of the picture is the page, in its pixels as stored (before `turn`); nil for all of it.
    var corners: Corners?
    /// The page is stretched to this shape; nil: it is fitted on the paper, as it is.
    var size: ScanPaperSize?
    var fixes: Set<ScanFix> = []
    /// How the page is bent between these `corners`; made flat while `ScanFix.curves` is on.
    var flat: ScanFlat?
    /// The documents of My files its picture was taken from.
    var from: [String] = []
    /// It came from something private, or was made for a private folder: it isn't kept for later.
    var isPrivate = false

    /// `flat`, if the page is to be drawn that way.
    var unrolled: ScanFlat? { fixes.contains(.curves) ? flat : nil }

    /// Bent as [flat] says, and made flat; nil: left as it is in the picture.
    func flattened(_ flat: ScanFlat?) -> DocScanPage {
        var p = self
        p.flat = flat
        if flat != nil { p.fixes.insert(.curves) } else { p.fixes.remove(.curves) }
        return p
    }

    func turned(_ degrees: Int) -> DocScanPage {
        var p = self
        p.turn = Self.norm(turn + degrees)
        return p
    }

    func with(_ change: (inout DocScanPage) -> Void) -> DocScanPage {
        var p = self
        change(&p)
        return p
    }

    static func norm(_ degrees: Int) -> Int { (degrees % 360 + 360) % 360 }

    /// The same writing in the same place, whatever its colours, size and order: text read on it still fits.
    func showsSame(as other: DocScanPage) -> Bool {
        id == other.id && corners == other.corners && turn == other.turn && unrolled == other.unrolled
    }
}

/// How a page stands in the list on disk. What this version doesn't know, or can't use, falls back to the plain picture.
private struct ScanEntry: Codable {
    var id: String
    var file: String
    var turn: Int?
    var filter: String?
    var strength: Int?
    var texture: Int?
    /// Four times across and down.
    var corners: [Double]?
    var size: String?
    var fixes: [String]?
    var flat: ScanFlat?
    var from: [String]?
    var isPrivate: Bool?

    init(_ p: DocScanPage) {
        (id, file, turn) = (p.id, p.url.lastPathComponent, p.turn)
        (filter, strength, texture) = (p.look.filter.rawValue, p.look.strength, p.look.texture)
        corners = p.corners.map { $0.all.flatMap { [Double($0.x), Double($0.y)] } }
        size = p.size?.rawValue
        fixes = p.fixes.isEmpty ? nil : ScanFix.allCases.filter(p.fixes.contains).map(\.rawValue)
        flat = p.flat
        from = p.from.isEmpty ? nil : p.from
        isPrivate = p.isPrivate ? true : nil
    }

    func page(in dir: URL) -> DocScanPage? {
        // Only a file of this folder, whatever the list says.
        guard !id.isEmpty, !file.isEmpty, file == (file as NSString).lastPathComponent, file != "..", file != "." else { return nil }
        var p = DocScanPage(id: id, url: dir.appendingPathComponent(file), turn: DocScanPage.norm((turn ?? 0) / 90 * 90))
        if let filter = filter.flatMap(ScanFilter.init) {
            p.look = ScanLook(filter: filter, strength: min(100, max(0, strength ?? ScanLook.start)), texture: min(ScanTexture.count - 1, max(0, texture ?? 0)))
        }
        if let c = corners, c.count == 8, c.allSatisfy(\.isFinite) {
            let four = Corners((0..<4).map { CGPoint(x: c[$0 * 2], y: c[$0 * 2 + 1]) })
            if four.isSound() { p.corners = four }
        }
        p.size = size.flatMap(ScanPaperSize.init)
        p.flat = flat.flatMap { $0.isSound ? $0 : nil }
        p.fixes = Set((fixes ?? []).compactMap(ScanFix.init))
        if p.flat == nil { p.fixes.remove(.curves) }
        p.from = from ?? []
        p.isPrivate = isPrivate ?? false
        return p
    }
}

/**
 The pages of one scan, kept on disk with a small list, so that they are still there after PrintJet
 was closed. The pictures are written by whoever adds them; the list changes on one thread, in the
 app the main one.
 */
final class ScanPageStore {
    let dir: URL
    private(set) var pages: [DocScanPage] = []
    /// The list couldn't be written: the phone is full.
    private(set) var isUnwritten = false
    /// How many are putting pages into it just now: their pictures are in the folder before they are pages.
    var adding = 0
    private var list: URL { dir.appendingPathComponent(Self.name) }

    static let name = "pages.json"

    init(_ dir: URL) {
        self.dir = dir
        pages = Self.load(dir)
    }

    /// The pages as they are in [dir]. A damaged entry, or one whose picture is gone, is left out; the others stay.
    static func load(_ dir: URL) -> [DocScanPage] {
        guard let data = try? Data(contentsOf: dir.appendingPathComponent(name)), let all = (try? JSONSerialization.jsonObject(with: data)) as? [Any] else { return [] }
        var seen: Set<String> = []
        return all.compactMap { one in
            guard JSONSerialization.isValidJSONObject([one]), one is [String: Any], let part = try? JSONSerialization.data(withJSONObject: one),
                  let page = (try? JSONDecoder().decode(ScanEntry.self, from: part))?.page(in: dir),
                  FileManager.default.fileExists(atPath: page.url.path), seen.insert(page.id).inserted else { return nil }
            return page
        }
    }

    /// Writes [pages] as the list of [dir].
    private static func write(_ pages: [DocScanPage], to dir: URL) throws {
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        try JSONEncoder().encode(pages.map(ScanEntry.init)).write(to: dir.appendingPathComponent(name), options: .atomic)
    }

    private func save(_ new: [DocScanPage]) {
        pages = new
        do {
            try Self.write(new, to: dir)
            isUnwritten = false
        } catch { isUnwritten = true }
    }

    /// The place for a picture about to be written.
    static func newFile(in dir: URL) -> URL { dir.appendingPathComponent("p-\(UUID().uuidString).jpg") }

    subscript(id: String?) -> DocScanPage? { pages.first { $0.id == id } }

    /// Adds a page, whose picture is in the folder already, at the end or at [place].
    func add(_ page: DocScanPage, at place: Int? = nil) {
        var all = pages
        all.insert(page, at: min(max(place ?? all.count, 0), all.count))
        save(all)
    }

    /// Changes pages in place, all of them in one step.
    func change(_ by: (DocScanPage) -> DocScanPage) {
        let new = pages.map(by)
        if new != pages { save(new) }
    }

    func change(_ id: String, _ by: (DocScanPage) -> DocScanPage) { change { $0.id == id ? by($0) : $0 } }

    /// Moves a page [by] places (negative: earlier).
    func move(_ id: String, by: Int) {
        guard let from = pages.firstIndex(where: { $0.id == id }) else { return }
        let to = min(max(from + by, 0), pages.count - 1)
        guard to != from else { return }
        var all = pages
        all.insert(all.remove(at: from), at: to)
        save(all)
    }

    /// Pages go, with their pictures.
    func remove(_ ids: some Collection<String>) {
        let gone = pages.filter { ids.contains($0.id) }
        guard !gone.isEmpty else { return }
        save(pages.filter { !ids.contains($0.id) })
        for page in gone { try? FileManager.default.removeItem(at: page.url) }
    }

    func clear() {
        remove(pages.map(\.id))
        tidy()
    }

    /// Deletes what a run that ended in the middle left behind: pictures that are no page.
    func tidy() {
        guard adding == 0 else { return }
        let known = Set(pages.map(\.url.lastPathComponent))
        for file in (try? FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: nil)) ?? []
        where file.lastPathComponent != Self.name && !known.contains(file.lastPathComponent) { try? FileManager.default.removeItem(at: file) }
    }

    /// Writes a copy of [pages] to [dir], which doesn't exist yet: beside the document in My files, or
    /// back from there. Where they came from isn't told there: the document itself is as private as that.
    static func copy(_ pages: [DocScanPage], to dir: URL) throws {
        do {
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            for page in pages { try FileManager.default.copyItem(at: page.url, to: dir.appendingPathComponent(page.url.lastPathComponent)) }
            try write(pages.map { $0.with { ($0.from, $0.isPrivate) = ([], false) } }, to: dir)
        } catch {
            try? FileManager.default.removeItem(at: dir)
            throw error
        }
    }

    /// How much room the pictures take.
    var bytes: Int { pages.reduce(0) { $0 + ((try? FileManager.default.attributesOfItem(atPath: $1.url.path)[.size] as? Int) ?? 0) } }

    /// What must be free before more pages are taken: three times what there is (the next pages, and the
    /// document made of them all), and 50 MB for a first one.
    var needed: Int { bytes * 3 + 50 << 20 }
}

/// What was just done to one page and can be done to all the others.
enum ScanOffer: Equatable {
    case look(page: String)
    case size(page: String)
    /// What was just added, not what the page had before.
    case fixes(page: String, added: Set<ScanFix>)
    /// The turns made in a row, together.
    case turn(page: String, degrees: Int)

    var page: String {
        switch self {
        case .look(let page), .size(let page), .fixes(let page, _), .turn(let page, _): page
        }
    }

    /// After another turn of [page]; nil once it is back where it was.
    static func turned(_ page: String, _ degrees: Int, after last: ScanOffer?) -> ScanOffer? {
        var so = 0
        if case .turn(page, let before) = last { so = before }
        let now = DocScanPage.norm(so + degrees)
        return now == 0 ? nil : .turn(page: page, degrees: now)
    }

    /// [pages] with the change on all of them. Curves aren't in it: every page is bent in its own way.
    func applied(to pages: [DocScanPage]) -> [DocScanPage] {
        guard let from = pages.first(where: { $0.id == page }) else { return pages }
        return pages.map { p in
            p.with { p in
                switch self {
                case .look: p.look = from.look
                case .size: p.size = from.size
                case .fixes(_, let added): p.fixes.formUnion(added.subtracting([.curves]))
                case .turn(_, let degrees): if p.id != from.id { p = p.turned(degrees) }
                }
            }
        }
    }
}

/// What was chosen last, for the next page.
struct ScanHabits {
    var store = UserDefaults.standard

    /// The same key as before PrintJet had more than three filters.
    var filter: ScanFilter {
        get { store.string(forKey: "scanFilter").flatMap(ScanFilter.init) ?? .original }
        nonmutating set { store.set(newValue.rawValue, forKey: "scanFilter") }
    }

    /// Each filter keeps its own strength, and Auto colour one for pages with colours and one for the others.
    private func key(_ filter: ScanFilter, _ colourful: Bool) -> String { "scanStrength-\(filter.rawValue)\(filter == .auto && !colourful ? "-grey" : "")" }

    func strength(_ filter: ScanFilter, colourful: Bool) -> Int { store.object(forKey: key(filter, colourful)) as? Int ?? ScanLook.start }

    func remember(_ strength: Int, _ filter: ScanFilter, colourful: Bool) { store.set(strength, forKey: key(filter, colourful)) }

    /// A filter as it was used last.
    func look(_ filter: ScanFilter, colourful: Bool, texture: Int = 0) -> ScanLook { ScanLook(filter: filter, strength: strength(filter, colourful: colourful), texture: texture) }

    /// The look of a new page. Office gets one of its papers, whichever comes.
    func newLook(_ filter: ScanFilter? = nil, colourful: Bool) -> ScanLook {
        let filter = filter ?? self.filter
        return look(filter, colourful: colourful, texture: filter == .office ? Int.random(in: 0..<ScanTexture.count) : 0)
    }

    /// Nil before one was chosen.
    var size: ScanPaperSize? {
        get { store.string(forKey: "scanSize").flatMap(ScanPaperSize.init) }
        nonmutating set { store.set(newValue?.rawValue, forKey: "scanSize") }
    }

    var quality: ScanQuality {
        get { store.string(forKey: "scanQuality").flatMap(ScanQuality.init) ?? .high }
        nonmutating set { store.set(newValue.rawValue, forKey: "scanQuality") }
    }
}
