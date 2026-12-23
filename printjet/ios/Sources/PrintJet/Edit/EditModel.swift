import PDFKit
import SwiftUI

/// A page as the screen shows it, without the objects on it.
struct EditPaper {
    var page: Int
    /// What was taken out of it.
    var gone: Set<EditPlace>
    var picture: UIImage
}

/// Edit PDF with its document: what the fingers and the panels do goes to the desk, and what takes longer is done aside.
@MainActor
final class EditModel: ObservableObject {
    @Published var desk = EditDesk(EditLettering.ruler)
    /// The finger that is on the page.
    @Published private(set) var drag: EditDrag?
    @Published private(set) var paper: EditPaper?
    /// Counts up when pictures of objects have been read.
    @Published private(set) var loaded = 0
    /// Something to tell in passing.
    @Published var said: String?
    /// Files for another app.
    @Published var sharing: MadeFiles?
    /// The document can be worked on.
    @Published private(set) var isOpen = false
    /// It has files attached, which can't stay when something is covered.
    @Published private(set) var hasAttachments = false
    /// The pages with fields to fill in, and those with comments, which can't stay on a page with something covered.
    @Published private(set) var notes: (fields: Set<Int>, comments: Set<Int>) = ([], [])

    let job = ToolJob(), zoom = Zoom(most: 6), art = EditArt()
    private var saver: EditSaver?
    /// What the pages are drawn from.
    private var doc: PDFDocument?
    private var name = "", from: [Doc] = []
    /// The pictures of the objects.
    private var folder = ToolFolder.new()
    /// The text and pictures of a page itself, and the one of them that is chosen.
    @Published private var found: (page: Int, all: [EditPiece])?
    @Published private var chosen: EditPiece?
    /// What was written last: more can have been drawn since.
    private var written: (marks: EditMarks, kept: EditKept)?
    /// The pages with objects when the document was opened.
    private var had: Set<Int> = []

    /// Long edge of a page on the screen, in dots.
    private static let edge: CGFloat = 2400
    /// Long edge of a picture that is put on a page.
    private static let most = 3000
    /// With fewer letters than this a page counts as a picture, such as a scan with a stamp.
    private static let few = 12

    // MARK: - The document

    /// The file that is open.
    private var opened: UUID?

    /// Opens a PDF; one from My files comes back with its objects, on the PDF without them. The screen asks
    /// again when it comes back from under another one: what was done to the document stays then.
    func open(_ file: OpenPdf, _ docs: [Doc], tool: EditTool?) async throws {
        guard !isOpen || opened != file.id else { return }
        isOpen = false
        let own = ToolFolder.new(), doc = file.doc, store = Library.shared.store
        let side = docs.first.map { store.side(of: $0).appendingPathComponent(EditKept.folder, isDirectory: true) }
        let (saver, base, items) = try await aside { () -> (EditSaver, PDFDocument, [EditItem]) in
            if let side, let kept = try? EditKept.read(side, into: own.appendingPathComponent("kept", isDirectory: true)), let base = try? PdfFile.open(kept.base), base.pageCount == doc.pageCount, let saver = try? EditSaver(base) {
                return (saver, base, kept.items)
            }
            return (try EditSaver(doc), doc, [])
        }
        let sizes = await saver.sizes
        hasAttachments = await saver.hasAttachments
        notes = await saver.notes
        opened = file.id
        (self.saver, self.doc, name, from, folder, paper, written) = (saver, base, file.name, docs, own, nil, nil)
        (found, chosen, had) = (nil, nil, Set(items.map(\.page)))
        desk = EditDesk(EditLettering.ruler, sizes: sizes, items: items.filter { sizes.indices.contains($0.page) }, prefs: .load())
        zoom.reset()
        isOpen = true
        if let tool { desk.choose(tool) }
        if let screen = DemoMode.screen { desk.demo(screen) }
    }

    /// Draws the page that is open.
    func draw() async {
        let page = desk.page, gone = desk.marks.gone[page] ?? []
        guard let doc, let saver, paper?.page != page || paper?.gone != gone else { return }
        var picture = gone.isEmpty ? nil : try? await saver.picture(gone, page, edge: Self.edge)
        if picture == nil { picture = await PageDrawing.shared.picture(doc, page, edge: Self.edge) }
        guard !Task.isCancelled, let picture else { return }
        paper = EditPaper(page: page, gone: gone, picture: picture)
    }

    /// The pictures of the objects on this page.
    var looks: [EditLook] { desk.marks.on(desk.page).map(\.look).filter { $0.file != nil } }

    func load() async {
        let looks = looks, art = art
        if (try? await aside { art.load(looks) }) == true { loaded += 1 }
    }

    // MARK: - Fingers

    /// The page's colour at a place, as it is seen now.
    private var colour: (CGPoint) -> Argb? {
        guard let paper = paper?.picture else { return { _ in nil } }
        let items = desk.marks.on(desk.page), size = desk.size, art = art
        return { art.colour($0, items, size, paper) }
    }

    /// Whether a finger that came down here does something on the page; otherwise it moves the page.
    func takes(_ finger: CGPoint) -> Bool {
        guard !job.isBusy else { return false }
        mixed()
        var desk = desk
        drag = EditDrag(finger, &desk, zoom.place, paper: colour)
        self.desk = desk
        return drag != nil
    }

    func moves(_ finger: CGPoint) {
        guard var now = drag else { return }
        now.to(finger, &desk, zoom.place)
        drag = now
    }

    func ends() {
        guard let now = drag else { return }
        drag = nil
        if let what = now.end(&desk) { said = what }
    }

    func tap(_ at: CGPoint) {
        guard !job.isBusy else { return }
        if desk.tool == .pageText { return choose(pieces?.filter { $0.box.isAt(at, EditDesk.near(zoom.place)) }.min { $0.box.w * $0.box.h < $1.box.w * $1.box.h }) }
        desk.tap(at, zoom.place, paper: colour)
    }

    func press(_ at: CGPoint) { if !job.isBusy { desk.press(at, zoom.place) } }

    // MARK: - Colours

    private var mixing: Task<Void, Never>?

    /// Changes a colour. One that is being mixed changes all the time: that is one step to undo.
    func paint(_ by: (EditLook) -> EditLook) {
        if mixing == nil { desk.done() }
        mixing?.cancel()
        desk.change(by)
        mixing = Task {
            try? await Task.sleep(for: .milliseconds(600))
            guard !Task.isCancelled else { return }
            desk.done()
            mixing = nil
        }
    }

    /// A finger does something else now: a colour that is still being mixed is a step of its own.
    private func mixed() {
        guard mixing != nil else { return }
        mixing?.cancel()
        mixing = nil
        desk.done()
    }

    // MARK: - Pictures

    /// A picture to be put on the page or, with [replace], in the place of the chosen one.
    func picture(_ file: URL, replace: Bool) {
        let folder = folder
        job.run("Reading the picture") { [self] in
            let photo = try await aside { () -> EditPhoto in
                guard let picture = ScanImaging.load(file, maxPixels: Self.most) else { throw LibraryError("This picture can't be read.") }
                return try Self.photo(picture, folder)
            }
            if replace { desk.replace(photo) } else { desk.place(.photo(photo), with: .image) }
        }
    }

    /// Keeps [picture] in [folder] for as long as the document is open.
    nonisolated private static func photo(_ picture: CGImage, _ folder: URL) throws -> EditPhoto {
        let clear = picture.hasAlpha, file = folder.appendingPathComponent(UUID().uuidString + (clear ? ".png" : ".jpg")), image = UIImage(cgImage: picture)
        guard let data = clear ? image.pngData() : image.jpegData(compressionQuality: 0.93) else { throw LibraryError("This picture can't be read.") }
        try data.write(to: file)
        return EditPhoto(file: file, width: CGFloat(picture.width), height: CGFloat(picture.height))
    }

    /// The next tap signs with [signature]: a copy of it, which stays if the saved one is deleted.
    func sign(_ signature: Signature) {
        let own = folder.appendingPathComponent("signature-" + signature.file.lastPathComponent)
        do {
            if !FileManager.default.fileExists(atPath: own.path) { try FileManager.default.copyItem(at: signature.file, to: own) }
            desk.place(.signed(EditSigned(file: own, width: CGFloat(signature.width), height: CGFloat(signature.height), own: signature.color, colour: signature.color)), with: .forms)
        } catch { job.problem = "The signature can't be read." }
    }

    /// The chosen signature as a picture for other apps.
    func export() {
        guard let signed = desk.one?.look.signed else { return }
        job.run("Reading the signature") { [self] in
            let file = try await aside { () -> URL in
                guard let picture = Signature(file: signed.file, color: signed.colour, width: Int(signed.width), height: Int(signed.height)).picture(), let data = picture.pngData() else { throw LibraryError("The signature can't be read.") }
                let to = ToolFolder.new().appendingPathComponent("Signature.png")
                try data.write(to: to)
                return to
            }
            sharing = MadeFiles(urls: [file])
        }
    }

    // MARK: - What the page has itself

    /// Reads which text and pictures the page has, once for each page; a page without text is a picture, and read as one.
    func look() async {
        let page = desk.page, size = desk.size
        guard desk.tool == .pageText, found?.page != page, let saver, let doc else { return }
        do {
            var all = try await saver.pieces(page)
            if all.reduce(0, { $0 + ($1.text ?? "").count }) < Self.few {
                do {
                    if let picture = await PageDrawing.shared.picture(doc, page, edge: Self.edge)?.cgImage {
                        let lines = try await Ocr.lines(in: picture), known = all.filter { $0.text != nil }.map(\.box.bounds)
                        all += try await aside { Self.read(lines, picture, page, size) }.filter { piece in !known.contains { $0.contains(piece.box.middle) } }
                    }
                } catch {
                    // What needs no reading can be changed all the same.
                    if all.isEmpty || error is CancellationError { throw error }
                }
            }
            try Task.checkCancellation()
            found = (page, all)
        } catch is CancellationError {} catch {
            guard !Task.isCancelled else { return }
            found = (page, [])
            said = ToolJob.sentence(error)
        }
    }

    /// Lines of text in a [picture] of the page, with the colour they have there.
    nonisolated private static func read(_ lines: [OcrLine], _ picture: CGImage, _ page: Int, _ size: CGSize) -> [EditPiece] {
        lines.filter { !$0.text.allSatisfy(\.isWhitespace) && $0.box.width > 0 && $0.box.height > 0 }.map { line in
            let w = line.box.width * size.width, h = line.box.height * size.height
            let box = EditItem(id: 0, page: page, x: line.box.midX * size.width, y: line.box.midY * size.height, w: w, h: h, look: .patch(.white))
            return EditPiece(box: box, text: line.text, size: h * 0.85, colour: cut(picture, box.bounds, size)?.ink(), base: h * 0.8)
        }
    }

    nonisolated private static func cut(_ picture: CGImage, _ box: CGRect, _ page: CGSize) -> CGImage? {
        picture.cropping(to: box.applying(CGAffineTransform(scaleX: CGFloat(picture.width) / page.width, y: CGFloat(picture.height) / page.height)).integral)
    }

    /// What is still there to be changed on this page; nil while it is looked for.
    var pieces: [EditPiece]? {
        guard desk.tool == .pageText, let found, found.page == desk.page else { return nil }
        let gone = desk.marks.gone[desk.page] ?? [], patches = desk.marks.on(desk.page).filter { $0.look.kind == .patch }.map(\.bounds)
        return found.all.filter { piece in piece.places.isEmpty ? !patches.contains { $0.contains(piece.box.middle) } : piece.places.isDisjoint(with: gone) }
    }

    /// The chosen one of them.
    var piece: EditPiece? { chosen.flatMap { one in pieces?.contains(one) == true ? one : nil } }

    func choose(_ piece: EditPiece?) { chosen = piece }

    /// Makes an object of the chosen text or picture, and opens it.
    func editPiece() {
        guard let piece, let saver else { return }
        chosen = nil
        guard piece.text == nil else {
            var own = piece
            if own.colour == nil { own.colour = seen(piece.box.bounds)?.ink() }
            return desk.take(EditLettering.item(own), from: piece.places, paper: patch(piece))
        }
        guard let place = piece.places.first else { return }
        let folder = folder
        job.run("Reading the picture") { [self] in
            let picture = try await saver.picture(at: place, piece.box.page)
            var photo = try await aside { try Self.photo(picture, folder) }, item = piece.box
            photo.flipX = piece.flipX
            item.look = .photo(photo)
            desk.take(item, from: piece.places)
        }
    }

    func deletePiece() {
        guard let piece else { return }
        chosen = nil
        desk.takeAway(piece.box.page, piece.places, paper: patch(piece))
    }

    /// A part of the page as it is on the screen.
    private func seen(_ box: CGRect) -> CGImage? { paper?.picture.cgImage.flatMap { Self.cut($0, box, desk.size) } }

    /// Paper over text that is part of a picture; nil for one that can be taken out of the page.
    private func patch(_ piece: EditPiece) -> EditItem? {
        guard piece.places.isEmpty else { return nil }
        var item = piece.box
        // A little more: letters are blurred at their edges.
        (item.w, item.h, item.look) = (item.w + piece.size * 0.2, item.h + piece.size * 0.1, .patch(seen(piece.box.bounds)?.mostCommonColour() ?? .white))
        return item
    }

    // MARK: - A part of the page

    private func part(_ what: String, _ use: @escaping @MainActor (CGImage, CGRect) async throws -> Void) {
        guard let area = desk.part, let saver else { return }
        let marks = desk.marks, page = desk.page, size = desk.size
        job.run(what) { try await use(try await saver.part(marks, page, size, area), area) }
    }

    /// Puts what is in the frame on the page as a picture.
    func placePart() {
        let folder = folder
        part("Taking the picture") { [self] picture, area in
            let photo = try await aside { try Self.photo(picture, folder) }
            desk.placePart(photo, area)
        }
    }

    /// Keeps what is in the frame as a PDF beside the document, as private as that.
    func keepPart() {
        let from = from, to = ToolFolder.new().appendingPathComponent(PdfNames.of(name, "(part)") + ".pdf")
        part("Saving") { [self] picture, area in
            try await aside { try EditSaver.sheet(picture, area.size, to: to) }
            let library = Library.shared, near = from.contains { library[$0.id].map { !library.tree.isBinned($0) } == true }
            let folder = near ? try library.place(for: .converted, from: from) : nil
            if let doc = try library.change({ try $0.add([NewDoc(to, take: true)], to: folder, from: from) }).first { said = "Saved in My files as “\(doc.name)”" }
        }
    }

    /// What is in the frame as a picture for other apps.
    func sharePart() {
        let to = ToolFolder.new().appendingPathComponent(PdfNames.of(name, "(part)") + ".jpg")
        part("Taking the picture") { [self] picture, _ in
            try await aside {
                guard let data = UIImage(cgImage: picture).jpegData(compressionQuality: 0.92) else { throw LibraryError("This part can't be taken as a picture.") }
                try data.write(to: to)
            }
            sharing = MadeFiles(urls: [to])
        }
    }

    // MARK: - Saving

    func make() async throws -> [URL] {
        guard let saver else { return [] }
        desk.stop()
        desk.prefs.save()
        let marks = desk.marks, job = job
        let out = ToolFolder.new().appendingPathComponent(PdfNames.of(name, "(edited)") + ".pdf"), base = ToolFolder.new().appendingPathComponent("base.pdf")
        let items = try await saver.write(marks, sizes: desk.sizes, to: out, base: base) { job.far($0) }
        written = (marks, EditKept(base: base, items: items))
        return [out]
    }

    /// The file that was made is kept, in My files or elsewhere.
    func wasSaved() {
        if let written { desk.wasSaved(written.marks) }
        job.saved = false
    }

    /// Which pages of the document are still themselves in what was made: what was read from a covered one would tell what is gone. Nil if all are.
    var pagesLeft: [Int?]? {
        guard let written, !written.marks.covered.isEmpty else { return nil }
        return desk.sizes.indices.map { written.marks.covered.contains($0) ? nil : $0 }
    }

    /// The pages of what was made that say something else than the document's: there are objects on them, or there were.
    var anew: Set<Int> {
        guard let marks = written?.marks else { return [] }
        return had.union(marks.items.map(\.page)).union(marks.gone.filter { !$0.value.isEmpty }.keys)
    }

    /// The new document is in My files: its objects stay beside it, to be changed again.
    func wasKept(_ docs: [Doc]) {
        guard let doc = docs.first, let kept = written?.kept, !kept.items.isEmpty else { return }
        // The document itself is complete without them.
        try? Library.shared.change { try $0.beside(doc) { try kept.write(to: $0.appendingPathComponent(EditKept.folder, isDirectory: true)) } }
    }

    /// Something on the pages is a signature.
    var isSigned: Bool { desk.marks.items.contains { $0.look.signed != nil } }
}
