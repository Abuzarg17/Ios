import ImageIO
import SwiftUI

/**
 Lengths and areas in a photo. Something of known size lies on the same flat surface as what is
 measured; its corners tell the surface's perspective (MeasurePlane). The photo is only in memory.
 */
@MainActor
final class MeasureModel: ObservableObject {
    /// No photo yet, showing the known thing, setting points, looking at the drawing.
    enum Step { case photo, known, points, result }

    struct Photo {
        let id = UUID()
        var picture: UIImage
        /// In pixels, as all places in it.
        var size: CGSize
        /// See MeasurePlane.lens.
        var lens: Double
        /// Where it came from: the drawing of one in My files is kept beside it.
        var from: Doc?
        /// It came from another screen, and leaving it goes back there.
        var given: Bool
    }

    @Published private(set) var step = Step.photo
    @Published private(set) var photo: Photo?
    /// The known thing in the photo.
    @Published private(set) var corners = Corners(CGRect(x: 0, y: 0, width: 1, height: 1))
    /// They were found or set, and don't just stand where they are put at first.
    @Published private(set) var isSet = false
    /// The known thing's long side is its upper edge; nil: as it looks.
    @Published private var across: Bool?
    @Published private(set) var known: MeasureKnown
    @Published private(set) var outline = MeasureOutline()
    /// What Delete all took, for Undo, until a new point is set.
    @Published private(set) var deleted: MeasureOutline?
    @Published var showsLengths = true
    @Published private(set) var lying = false
    @Published var unit: MeasureUnit { didSet { store.set(unit.rawValue, forKey: "measure-unit") } }
    @Published var sheet: MeasureSheet { didSet { store.set(sheet.rawValue, forKey: "measure-sheet") } }
    /// The drawing is saved as a picture; otherwise as a PDF.
    @Published var asPicture: Bool { didSet { store.set(asPicture, forKey: "measure-picture") } }
    let job = ToolJob()

    private let store = UserDefaults.standard
    private let folder = ToolFolder.new()
    private var opened = false
    /// What the last file shows, and what is really saved.
    private var made: Measured?
    private var kept: Measured?

    /// Long edge of the photo as it is worked with: a pixel is less than a finger can aim at.
    private static let edge = 2560

    init() {
        unit = store.string(forKey: "measure-unit").flatMap(MeasureUnit.init) ?? .first()
        sheet = store.string(forKey: "measure-sheet").flatMap(MeasureSheet.init) ?? .original
        asPicture = store.bool(forKey: "measure-picture")
        let usual = Self.usesLetter ? MeasureKnown.letter : .a4
        switch store.string(forKey: "measure-known").flatMap(MeasureKnown.Kind.init) {
        case .a4: known = .a4
        case .letter: known = .letter
        case .card: known = .card
        case .own: known = Self.ownSize ?? usual
        case nil: known = usual
        }
    }

    deinit { try? FileManager.default.removeItem(at: folder) }

    static var usesInches: Bool { Locale.current.region?.identifier == "US" }
    private static var usesLetter: Bool { ["US", "CA", "MX"].contains(Locale.current.region?.identifier) }

    /// The size typed before, for the next time.
    static var ownSize: MeasureKnown? {
        let a = UserDefaults.standard.double(forKey: "measure-own-short"), b = UserDefaults.standard.double(forKey: "measure-own-long")
        return MeasureKnown.sides.contains(a) && MeasureKnown.sides.contains(b) ? .own(a, b) : nil
    }

    // MARK: - The photo

    func open(_ start: ToolStart) {
        guard !opened else { return }
        opened = true
        if let file = start.files.first(where: { $0.kind == .picture }) { open(file, given: true) }
    }

    func open(_ file: ToolFile, given: Bool = false) {
        // One that comes late, from iCloud, when another is open already: it would take the points with it.
        guard photo == nil, !job.isBusy else {
            if file.doc == nil { try? FileManager.default.removeItem(at: file.url) }
            return
        }
        job.run("Opening the photo") { [weak self] in
            // Copies made for this tool go; documents of My files stay.
            defer { if file.doc == nil { try? FileManager.default.removeItem(at: file.url) } }
            let url = file.url
            let (picture, film, found) = try await aside { () -> (CGImage, Double?, Corners?) in
                let picture = try MeasureInk.photo(url, maxPixels: Self.edge)
                return (picture, Self.film(url), Self.find(url, picture))
            }
            try Task.checkCancellation()
            guard let self else { return }
            let size = CGSize(width: picture.width, height: picture.height)
            photo = Photo(picture: UIImage(cgImage: picture), size: size, lens: MeasurePlane.lens(film: film, photo: size), from: file.doc, given: given)
            (outline, deleted, across, lying, showsLengths, made, kept) = (MeasureOutline(), nil, nil, false, true, nil, nil)
            corners = found ?? placed(size)
            isSet = found != nil
            step = .known
        }
    }

    /// The focal length on 35 mm film, which cameras write into their photos.
    private nonisolated static func film(_ file: URL) -> Double? {
        guard let source = CGImageSourceCreateWithURL(file as CFURL, nil), let all = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any], let exif = all[kCGImagePropertyExifDictionary] as? [CFString: Any] else { return nil }
        return (exif[kCGImagePropertyExifFocalLenIn35mmFilm] as? NSNumber)?.doubleValue
    }

    /// Only with all four corners in the photo: how long a sheet is that goes on beyond its edge can't be known.
    private nonisolated static func find(_ file: URL, _ photo: CGImage) -> Corners? {
        guard let small = ScanImaging.load(file, maxPixels: 1000), let found = PaperFinder.find(small)?.scaled(CGFloat(photo.width) / CGFloat(small.width)) else { return nil }
        let w = Double(photo.width), h = Double(photo.height), edge = max(w, h) * 0.01
        return found.isSound(apart: edge) && found.all.allSatisfy { $0.x >= edge && $0.x <= w - edge && $0.y >= edge && $0.y <= h - edge } ? found : nil
    }

    /// In the middle of the photo, for the user to put where it belongs.
    private func placed(_ size: CGSize) -> Corners {
        let w = min(size.width, size.height) * 0.4, h = w * min(2, known.long / known.short)
        return Corners(CGRect(x: (size.width - w) / 2, y: (size.height - h) / 2, width: w, height: h))
    }

    /// Back to choosing a photo.
    func drop() {
        (photo, step) = (nil, .photo)
        (outline, deleted) = (MeasureOutline(), nil)
    }

    // MARK: - The known thing

    func frame(_ c: Corners) {
        corners = c
        isSet = true
    }

    func choose(_ k: MeasureKnown) {
        known = k
        store.set(k.kind.rawValue, forKey: "measure-known")
        if k.kind == .own {
            store.set(k.short, forKey: "measure-own-short")
            store.set(k.long, forKey: "measure-own-long")
        }
        across = nil
        if !isSet, let photo { corners = placed(photo.size) }
    }

    /// Whether the long side is the upper edge, as chosen or as it looks.
    var liesAcross: Bool { across ?? photo.map { MeasurePlane.shape(corners, photo: $0.size, lens: $0.lens) >= 1 } ?? false }
    func swapSides() { across = !liesAcross }
    var frameFits: Bool { !isSet || photo.map { known.fits(corners, photo: $0.size, lens: $0.lens) } ?? true }

    /// The lengths of the upper edge and of the side.
    var sides: (upper: Double, side: Double) { liesAcross ? (known.long, known.short) : (known.short, known.long) }

    /// The surface in the photo.
    var plane: MeasurePlane {
        let (width, height) = sides
        return MeasurePlane(corners, width: width, height: height)
    }

    // MARK: - The points

    func go(_ to: Step) { if photo != nil, !job.isBusy { step = to } }

    /// The first point starts a new drawing, and that is upright.
    func plus(_ pointer: CGPoint) {
        if outline.spots.isEmpty { lying = false }
        outline = outline.plus(pointer, plane)
        deleted = nil
    }

    var canUndo: Bool { !outline.spots.isEmpty || deleted != nil }

    /// One step back; right after [deleteAll], all points come back.
    func undo() { change(deleted ?? outline.undo()) }

    func deleteAll() {
        let old = outline
        change(MeasureOutline())
        deleted = old
    }

    /// The drawing goes, and its points with it; the photo stays for the next one.
    func deleteDrawing() {
        change(MeasureOutline())
        step = .points
    }

    /// With one point or none there are no lengths to hide: they show again.
    private func change(_ to: MeasureOutline) {
        (outline, deleted) = (to, nil)
        if to.spots.count < 2 { showsLengths = true }
    }

    // MARK: - The drawing

    func turn() { lying.toggle() }

    /// nil when there is no line, or the frame was moved so that a point isn't on the surface any more.
    private var measured: Measured? {
        guard photo != nil, outline.spots.count > 1, let places = outline.places(plane) else { return nil }
        return Measured(places: places, closed: outline.closed)
    }

    var drawing: MeasureDrawing? { measured.map { MeasureDrawing($0, unit, sheet, lying: lying) } }

    /// How far off the total may be, in metres: with the magnifier, a finger sets a corner to about a 700th of the photo.
    var doubt: Double? {
        guard let photo else { return nil }
        let (width, height) = sides
        return Measured.doubt(outline, corners, width: width, height: height, slip: max(photo.size.width, photo.size.height) / 700)
    }

    /// Leaving the photo would lose a line: it isn't saved, or not as it is now.
    var unsaved: Bool { photo != nil && outline.spots.count > 1 && (kept == nil || measured != kept) }

    func make() async throws -> [URL] {
        guard let drawing else { throw LibraryError("There is nothing to save yet.") }
        made = measured
        let dir = folder.appendingPathComponent(UUID().uuidString, isDirectory: true)
        let to = dir.appendingPathComponent(DocNames.next(in: Library.shared.tree.docs) + (asPicture ? ".jpg" : ".pdf"))
        try await aside {
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            try MeasureInk.write(drawing, to: to)
        }
        return [to]
    }

    /// The last file is in My files or the Files app now; sharing and printing keep nothing.
    func saved() { kept = made }

    /// A made-up measurement for the sample screens.
    func demo(_ result: Bool) {
        guard let photo else { return }
        let w = photo.size.width, h = photo.size.height
        frame(Corners([CGPoint(x: w * 0.12, y: h * 0.6), CGPoint(x: w * 0.3, y: h * 0.6), CGPoint(x: w * 0.31, y: h * 0.86), CGPoint(x: w * 0.1, y: h * 0.86)]))
        for p in [CGPoint(x: w * 0.4, y: h * 0.5), CGPoint(x: w * 0.85, y: h * 0.52), CGPoint(x: w * 0.8, y: h * 0.85)] { plus(p) }
        if result { plus(CGPoint(x: w * 0.4, y: h * 0.5)) }
        step = result ? .result : .points
    }
}
