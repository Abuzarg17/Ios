import SwiftUI

/**
 Counts things in a photo. One of them is the example; the iPhone finds what looks like it
 (CountFinder), and the AI does only when asked. The photo is only in memory.
 */
@MainActor
final class CountModel: ObservableObject {
    struct Photo {
        let id = UUID()
        var picture: UIImage
        var image: CGImage
        /// In pixels, as all places in it.
        var size: CGSize
        /// Where it came from: the page made of one in My files is kept beside it.
        var from: Doc?
        /// It came from another screen, and leaving it goes back there.
        var given: Bool
    }

    /// What is told once, in an alert.
    enum Word: Identifiable {
        /// Nothing but the example itself.
        case onlyOne
        /// The AI saw none; [kept]: there are marks, and they stay.
        case nothing(kept: Bool)
        var id: String { "\(self)" }
    }

    @Published private(set) var photo: Photo?
    @Published var desk = CountDesk(size: .zero)
    @Published var word: Word?
    let job = ToolJob()

    private let folder = ToolFolder.new()
    private var opened = false
    private struct Made: Equatable {
        var marks: [CountMark]
        var page: CountPage
    }
    /// What the last file shows, and what is really saved.
    private var made: Made?
    private var kept: Made?

    /// Long edge of the photo as it is worked with: more than the AI looks at, and enough for A4.
    private static let edge = 3000

    deinit { try? FileManager.default.removeItem(at: folder) }

    // MARK: - The photo

    func open(_ start: ToolStart) {
        guard !opened else { return }
        opened = true
        if let file = start.files.first(where: { $0.kind == .picture }) { open(file, given: true) }
    }

    func open(_ file: ToolFile, given: Bool = false) {
        // One that comes late, from iCloud, when another is open already: it would take the marks with it.
        guard photo == nil, !job.isBusy else {
            if file.doc == nil { try? FileManager.default.removeItem(at: file.url) }
            return
        }
        job.run("Opening the photo") { [weak self] in
            // Copies made for this tool go; documents of My files stay.
            defer { if file.doc == nil { try? FileManager.default.removeItem(at: file.url) } }
            let url = file.url
            let image = try await aside { try MeasureInk.photo(url, maxPixels: Self.edge) }
            try Task.checkCancellation()
            self?.show(image, from: file.doc, given: given)
        }
    }

    private func show(_ image: CGImage, from: Doc?, given: Bool) {
        let size = CGSize(width: image.width, height: image.height)
        photo = Photo(picture: UIImage(cgImage: image), image: image, size: size, from: from, given: given)
        (desk, word, made, kept) = (CountDesk(size: size), nil, nil, nil)
    }

    /// Back to choosing a photo.
    func drop() { (photo, desk, word) = (nil, CountDesk(size: .zero), nil) }

    /// Leaving would lose marks: they aren't saved, or not as they are now.
    var unsaved: Bool { photo != nil && desk.hasWork && kept != Made(marks: desk.marks, page: desk.page) }

    // MARK: - Counting

    /// One thing was tapped: a frame goes around it, as far as the iPhone can tell it from the rest.
    func tap(_ at: CGPoint) {
        guard let photo, desk.step == .tap else { return }
        let image = photo.image, k = min(1, 480 / max(photo.size.width, photo.size.height))
        job.run("Looking") { [weak self] in
            let frame = try await aside { CountFinder.around(CGPoint(x: at.x * k, y: at.y * k), in: try CountInk.pixels(image, k)).scaled(1 / k) }
            try Task.checkCancellation()
            self?.desk.framed(frame)
        }
    }

    /// Everything like what is in the frame, found on the iPhone.
    func count() {
        guard let photo, let frame = desk.frame else { return }
        let image = photo.image, k = CountFinder.shrink(frame, long: max(photo.size.width, photo.size.height))
        job.run("Counting") { [weak self] in
            let found = try await aside { try CountFinder.like(frame.scaled(k), in: try CountInk.pixels(image, k)) { try Task.checkCancellation() }.map { $0.scaled(1 / k) } }
            try Task.checkCancellation()
            guard let self else { return }
            desk.found(Self.inOrder(found))
            if found.count == 1 { word = .onlyOne }
        }
    }

    /// The photo goes to Anthropic: only after the button that says so. [words] narrow it down.
    func ask(_ kind: CountKind, _ words: String) {
        guard let photo, Claude.isAvailable else { return }
        let image = photo.image, all = CGRect(origin: .zero, size: photo.size), example = kind == .like ? desk.frame?.box.intersection(all) : nil
        guard kind != .like || example != nil && example?.isNull == false else { return }
        let dir = folder.appendingPathComponent("ai-\(UUID().uuidString)", isDirectory: true), job = job
        job.run("Counting with the AI") { [weak self] in
            // Many questions take a while; one that iOS cuts off would cost all of them.
            let time = BackgroundTime("Count")
            defer {
                time.end()
                try? FileManager.default.removeItem(at: dir)
            }
            let sample = try await aside { () -> Attachment? in
                try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
                return try example.map { try Self.enlarged(image, $0, in: dir) }
            }
            let found = try await CountSearch(size: all.size, example: example?.size, ask: { seen, last in
                try await Self.ask(image, seen, last, kind, example, words, sample, in: dir)
            }, onPart: { done, of in job.far(Double(done) / Double(max(1, of))) }).all()
            try Task.checkCancellation()
            guard let self else { return }
            let had = desk.step == .marks && desk.total > 0
            desk.found(found.map { CountMark($0) })
            if found.isEmpty { word = .nothing(kept: had) }
        }
    }

    private nonisolated static func ask(_ image: CGImage, _ seen: CGRect, _ last: Bool, _ kind: CountKind, _ example: CGRect?, _ words: String, _ sample: Attachment?, in dir: URL) async throws -> CountSearch.Reply {
        let whole = seen.width >= Double(image.width) && seen.height >= Double(image.height)
        guard let piece = whole ? image : image.cropping(to: seen) else { throw LibraryError("The photo couldn't be prepared. Try again.") }
        let sent = try AIPictures.of(piece, in: dir)
        defer { try? FileManager.default.removeItem(at: sent.attachment.file) }
        let k = Double(sent.width) / seen.width
        var there: CGRect?
        if whole, let example { there = CGRect(x: example.minX * k, y: example.minY * k, width: example.width * k, height: example.height * k) }
        let prompt = CountAsk.prompt(width: sent.width, height: sent.height, kind: kind, example: there, words: words, whole: whole, offerMany: !last)
        do {
            let answer = try await Claude.new.extract(prompt, files: [sent.attachment, sample].compactMap { $0 }, form: CountAsk.form)
            return .answer(answer, sent: CGSize(width: sent.width, height: sent.height))
        } catch let error as AIError where error.tooBig { return .tooLong }
    }

    /// The example by itself, large enough to look at.
    private nonisolated static func enlarged(_ image: CGImage, _ box: CGRect, in dir: URL) throws -> Attachment {
        guard let piece = image.cropping(to: box.integral) else { throw LibraryError("The photo couldn't be prepared. Try again.") }
        let k = 400 / Double(max(piece.width, piece.height)), to = dir.appendingPathComponent("example.jpg")
        try AIPictures.jpeg(piece, width: max(1, Int(Double(piece.width) * k)), height: max(1, Int(Double(piece.height) * k)), quality: 0.9, to: to)
        return Attachment(file: to, mime: Attachment.jpeg)
    }

    /// Numbers run from top to bottom, and from left to right where two begin at the same height.
    private static func inOrder(_ marks: [CountMark]) -> [CountMark] { marks.sorted { ($0.box.minY, $0.box.minX) < ($1.box.minY, $1.box.minX) } }

    // MARK: - The page

    func make() async throws -> [URL] {
        guard let photo else { throw LibraryError("There is nothing to save yet.") }
        let marks = desk.marks, page = desk.page, image = photo.image
        made = Made(marks: marks, page: page)
        let dir = folder.appendingPathComponent(UUID().uuidString, isDirectory: true)
        let to = dir.appendingPathComponent(DocNames.next(in: Library.shared.tree.docs) + ".pdf")
        try await aside {
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            try CountInk.write(page, image, marks, to: to)
        }
        return [to]
    }

    /// The last file is in My files or the Files app now; sharing and printing keep nothing.
    func saved() { kept = made }

    // MARK: - Sample screens

    /// A made-up photo of coins, really counted: up to the [step] that is shown.
    func demo(_ step: CountDesk.Step) async {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let size = CGSize(width: 1500, height: 1800)
        let drawn = UIGraphicsImageRenderer(size: size, format: format).image { ctx in
            let c = ctx.cgContext
            c.setFillColor(UIColor(red: 0.42, green: 0.3, blue: 0.22, alpha: 1).cgColor)
            c.fill(CGRect(origin: .zero, size: size))
            for i in 0..<23 {
                // Whole numbers first: long sums of mixed kinds are too much for the Mac's compiler.
                let left = 210 + (i % 4) * 350 + i * 37 % 60, top = 180 + (i / 4) * 285 + i * 53 % 50, outer = [92, 104, 116][i % 3]
                let green: CGFloat = i % 2 == 0 ? 1 : 0.86, blue: CGFloat = i % 2 == 0 ? 1 : 0.55
                let rings: [(Int, CGFloat)] = [(outer, 0.78), (outer - 12, 0.62), (outer - 18, 0.8)]
                for (r, white) in rings {
                    c.setFillColor(UIColor(red: white, green: white * green, blue: white * blue, alpha: 1).cgColor)
                    c.fillEllipse(in: CGRect(x: left - r, y: top - r, width: 2 * r, height: 2 * r))
                }
            }
        }
        guard let image = drawn.cgImage else { return }
        show(image, from: nil, given: false)
        if step == .tap { return }
        desk.framed(CountMark(x: 210, y: 180, width: 188, height: 188))
        if step == .frame { return }
        count()
        while job.isBusy, !Task.isCancelled { try? await Task.sleep(for: .milliseconds(50)) }
        if step == .page { desk.toPage() }
    }
}
