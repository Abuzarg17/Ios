import PDFKit
import SwiftUI

extension Palette {
    static let ink = Palette(colours: [("Black", Argb(0xFF11_1111)), ("Blue", Argb(0xFF1A_46B8)), ("Red", Argb(0xFFC6_2828)), ("Green", Argb(0xFF1B_7A3D)), ("Grey", Argb(0xFF5F_6368))])
}

/// What a new signature begins with: the colour, pen and font of the last one that was saved.
struct SignatureHabits: Codable {
    var colour = Palette.ink.colours[0].colour
    /// How much thicker a drawn one is than the finger drew it.
    var pen: CGFloat = 1
    /// For touching up a photographed one, 0 to 100.
    var thickness: CGFloat = 20
    var font = PageFont.greatVibes
    /// How bold a typed one is, 0 to 1.
    var bold: CGFloat = 0

    private static let key = "signature habits"
    static var last: SignatureHabits { UserDefaults.standard.data(forKey: key).flatMap { try? JSONDecoder().decode(Self.self, from: $0) } ?? SignatureHabits() }
    func keep() { UserDefaults.standard.set(try? JSONEncoder().encode(self), forKey: Self.key) }
}

/// Makes a signature: drawn, typed, or cut out of a photo or a document, where it can be found by itself.
@MainActor
final class SignatureMaking: ObservableObject {
    /// The pages on top of the list of ways.
    enum Step { case draw, type, crop, found, touch }

    /// A photo, or a page of a [document], with the frame around what is cut out of it.
    struct Crop {
        var picture: UIImage
        var photo: CGImage { didSet { picture = UIImage(cgImage: photo) } }
        var frame: SignatureFrame
        var document: PDFDocument?
        var page = 0
        /// A signature was found on it: leaving loses that.
        var found = false

        init(_ photo: CGImage) {
            (self.photo, picture) = (photo, UIImage(cgImage: photo))
            frame = SignatureFrame(CGSize(width: photo.width, height: photo.height))
        }
    }

    /// One of several signatures found: where, and its ink, small, for the list.
    struct Cut {
        var box: CGRect
        var ink: UIImage
    }

    /// Touching up what was cut out: [paper] is that part of the photo.
    struct Touch {
        static let usual = 0.6
        let paper: CGImage
        var pad: SignaturePad
        /// Takes in fainter ink the higher it is.
        var strength = usual
        var isChanged: Bool { !pad.lines.isEmpty || strength != Self.usual }

        init(_ paper: CGImage) { (self.paper, pad) = (paper, SignaturePad(over: CGSize(width: paper.width, height: paper.height))) }

        mutating func reset() {
            pad.clear()
            strength = Self.usual
        }
    }

    /// One step back ends what was going on.
    @Published var path: [Step] = [] { didSet { if path.count < oldValue.count, !isGoing { stop() } } }
    /// The work changes the page itself, and goes on.
    private var isGoing = false
    /// The copy of a document that a signature is taken from; it is read as long as it is shown.
    private var copy: URL?
    @Published var habits = SignatureHabits.last
    @Published var drawn = SignaturePad()
    @Published var name = ""
    @Published var crop: Crop?
    @Published private(set) var cuts: [Cut] = []
    @Published var touch: Touch?
    /// What the search came to, in place of what the page says otherwise.
    @Published private(set) var note: String?
    /// The document that waits for its password, and whether the last one typed was wrong.
    @Published var locked: (file: ToolFile, wrong: Bool)?
    let job = ToolJob()
    /// The new one is saved.
    var onMade: (Signature) -> Void = { _ in }

    func stop() {
        job.stop()
        note = nil
    }

    /// The page is closed.
    func leave() {
        stop()
        drop()
    }

    private func drop() {
        if let copy { try? FileManager.default.removeItem(at: copy) }
        copy = nil
    }

    func draw() {
        drawn = SignaturePad()
        path = [.draw]
    }

    func type() {
        name = ""
        path = [.type]
    }

    /// Saves what [make] gives, black on nothing, in the chosen colour.
    func save(_ make: @escaping () throws -> CGImage?) {
        let colour = habits.colour
        job.run("Saving") { [self] in
            let new = try await aside {
                guard let ink = try make() else { throw LibraryError("There is no ink to save. Draw the signature, or bring out faint ink.") }
                return try SignatureStore.save(ink, colour)
            }
            habits.keep()
            onMade(new)
        }
    }

    // MARK: - From a photo or a document

    /// With [search], what is on a photo is looked for at once.
    func open(_ file: ToolFile, search: Bool = false) {
        if file.kind == .pdf {
            if copy != file.url { drop() }
            if file.doc == nil { copy = file.url }
            return unlock(file, "")
        }
        job.run(search ? Self.looking : "Opening the picture") { [self] in
            // A copy made for this goes; what is in My files stays.
            defer { if file.doc == nil { try? FileManager.default.removeItem(at: file.url) } }
            let photo = try await aside { try SignatureDrawing.photo(file.url) }
            try Task.checkCancellation()
            show(Crop(photo))
            guard search else { return }
            let shown = ContinuousClock.now
            let found = try await find(withAI: false)
            // The page with the photo has to have come in before another one does.
            try await Task.sleep(until: shown + .milliseconds(700), clock: .continuous)
            try await show(found)
        }
    }

    func unlock(_ file: ToolFile, _ password: String) {
        job.run("Opening the document") { [self] in
            do { try await turn(to: 0, of: try PdfFile.open(file.url, password: password)) } catch let needs as LockedPdf { locked = (file, needs.wrong) }
        }
    }

    func turn(to page: Int) {
        guard let document = crop?.document else { return }
        job.run("Opening the page") { [self] in try await turn(to: page, of: document) }
    }

    private func turn(to page: Int, of document: PDFDocument) async throws {
        let picture = await PageDrawing.shared.picture(document, page, edge: CGFloat(SignatureDrawing.photoEdge))
        try Task.checkCancellation()
        guard let photo = picture?.cgImage else { throw LibraryError("This page can't be drawn.") }
        var new = Crop(photo)
        (new.document, new.page) = (document, page)
        show(new)
    }

    private func go(to new: [Step]) {
        guard path != new else { return }
        isGoing = true
        path = new
        isGoing = false
    }

    private func show(_ new: Crop) {
        (crop, note) = (new, nil)
        go(to: [.crop])
    }

    /// A quarter turn clockwise: pages photographed from above often lie on their side.
    func turn() { turn(back: false) }

    /// Takes back the last change to the frame, or the last turn.
    func undoCrop() { if crop?.frame.undoesTurn == true { turn(back: true) } else { crop?.frame.undo() } }

    private func turn(back: Bool) {
        guard let photo = crop?.photo else { return }
        job.run("Turning") { [self] in
            let turned = try await aside { SignatureDrawing.turned(photo, back: back) }
            try Task.checkCancellation()
            guard let turned else { throw LibraryError("The picture can't be turned.") }
            crop?.photo = turned
            if back { crop?.frame.undo() } else { crop?.frame.turn() }
        }
    }

    // MARK: - Finding it

    private static let looking = "Looking for signatures"

    /// On the photo in the frame; with the AI only because the user tapped that.
    func search(withAI: Bool) {
        job.run(withAI ? "Asking the AI" : Self.looking) { [self] in try await show(try await find(withAI: withAI)) }
    }

    private func find(withAI: Bool) async throws -> [CGRect] {
        guard let photo = crop?.photo else { return [] }
        return withAI ? try await Self.ask(photo) : try await aside { try SignatureDrawing.find(in: photo) }
    }

    /// None: the frame stays. One: straight to touching it up. Several: the list.
    private func show(_ boxes: [CGRect]) async throws {
        guard let photo = crop?.photo else { return }
        let found = try await aside {
            try boxes.compactMap { box in try SignatureDrawing.fromPhoto(SignatureDrawing.cut(photo, Corners(box), edge: 500), Touch.usual).map { Cut(box: box, ink: UIImage(cgImage: $0)) } }
        }
        try Task.checkCancellation()
        if !found.isEmpty { crop?.found = true }
        if found.count > 1 {
            (cuts, note) = (found, nil)
            go(to: [.crop, .found])
        } else if let one = found.first {
            // Back from there shows the frame around it, to correct that.
            try await cut(one.box, from: [.crop])
        } else {
            go(to: [.crop])
            note = "No signature found. Put the frame around it yourself."
            UIAccessibility.post(notification: .announcement, argument: note)
        }
    }

    func choose(_ cut: Cut) { job.run("Cutting it out") { [self] in try await self.cut(cut.box, from: [.crop, .found]) } }

    /// What is in the frame.
    func cutOut() { job.run("Cutting it out") { [self] in try await cut(nil, from: [.crop]) } }

    private func cut(_ box: CGRect?, from: [Step]) async throws {
        if let box { crop?.frame.put(Corners(box)) }
        guard let crop else { return }
        let (photo, corners) = (crop.photo, crop.frame.corners)
        let paper = try await aside { try SignatureDrawing.cut(photo, corners, edge: 1400) }
        try Task.checkCancellation()
        (touch, note) = (Touch(paper), nil)
        go(to: from + [.touch])
    }

    /// Where the AI sees signatures, in the photo's pixels.
    private static func ask(_ photo: CGImage) async throws -> [CGRect] {
        let dir = ToolFolder.new()
        defer { try? FileManager.default.removeItem(at: dir) }
        let sent = try await aside { try AIPictures.of(photo, in: dir) }
        // Nothing is sent after Cancel.
        try Task.checkCancellation()
        let question = prompt, sides = ["left", "top", "right", "bottom"]
        let form = JSON.form(["signatures": .list(of: .form(["left": .aWholeNumber, "top": .aWholeNumber, "right": .aWholeNumber, "bottom": .aWholeNumber]))])
        let reply = try await withThrowingTaskGroup(of: JSON.self) { group in
            group.addTask { try await Claude.new.extract(question, files: [sent.attachment], form: form) }
            group.addTask {
                try await Task.sleep(for: .seconds(60))
                throw LibraryError("The search took too long. Try again, or put the frame around the signature yourself.")
            }
            defer { group.cancelAll() }
            return try await group.next() ?? .null
        }
        let boxes = (reply["signatures"]?.items ?? []).map { box in sides.compactMap { box[$0]?.number.flatMap { Int(exactly: $0) } } }
        return SignatureFinder.boxes(boxes, sent: CGSize(width: sent.width, height: sent.height), on: CGSize(width: photo.width, height: photo.height))
    }

    private static let prompt = """
    Find every handwritten signature in this picture of a document or a piece of paper. A signature is a person's name or mark written by hand, usually on or near a line for it. \
    Leave out printed names, print in a handwriting font used as a heading, logos, stamps, seals, and handwriting that only fills in a form. \
    For each one give the box that holds all of its strokes, in pixels of the picture, from the left upper corner. In reading order. An empty list if there is none.
    """
}
