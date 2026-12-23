import SwiftUI

/// Solving a photographed exercise with the AI: a photo, a frame around the exercise, the solution.
@MainActor
final class MathsModel: ObservableObject {
    /// The photo as it shows; the frame on it is in its pixels.
    @Published private(set) var picture: UIImage?
    @Published var frame = Corners(whole: CGSize(width: 1, height: 1))
    @Published private(set) var solution: MathsSolution?
    /// The solution as the inside of a web page, for the screen and for the PDF.
    @Published private(set) var page = ""

    let job = ToolJob()
    /// What the photo came from: the solution is kept beside it.
    private(set) var from: Doc?
    /// The solution's name as a document.
    private(set) var name = ""
    private var turns = 0
    private var answer: String?
    private var language = ""
    private var store = MathsStore.new()
    /// The folders of the Math screens that are open.
    private static var open: Set<URL> = []

    /// The longest edge of the photo on the screen, and of the one the exercise is cut from.
    private nonisolated static let shown = 2000, sent = 4000
    private nonisolated static let figureEdge = 1400
    private nonisolated static let unreadable = LibraryError("This picture can't be read. Choose another one.")
    /// The solution's paper, whatever is in the printer: the page of an exercise book.
    private static let a4 = CGSize(width: 595.28, height: 841.89)

    /// With the documents the tool was opened with, or where it was when iOS ended PrintJet.
    func begin(_ files: [ToolFile]) {
        guard picture == nil else { return }
        Self.open.insert(store.dir)
        if let file = files.first { return open(file) }
        let left = MathsStore.left(open: Self.open)
        for old in left.dropFirst() { old.store.clear() }
        guard let (old, kept) = left.first else { return }
        Self.open.remove(store.dir)
        Self.open.insert(old.dir)
        store = old
        let doc = kept.from.flatMap { Library.shared[$0] }
        // It may have become private since, or be gone.
        if kept.from != nil, doc.map({ Library.shared.tree.isPrivate($0) || Library.shared.tree.isBinned($0) }) ?? true { return store.clear() }
        job.run("Opening") { [self] in
            // Before the photo shows, which writes it all down again.
            from = doc
            name = kept.name
            answer = kept.answer
            language = kept.language
            if let old = kept.solution { try await show(old) }
            try await show(turns: kept.turns, frame: Corners(stride(from: 0, to: 8, by: 2).map { CGPoint(x: kept.frame[$0], y: kept.frame[$0 + 1]) }))
        }
    }

    func open(_ file: ToolFile) {
        // The photo, if it was a copy made for this: it isn't needed once it is taken in.
        let drop = { if file.doc == nil { try? FileManager.default.removeItem(at: file.url) } }
        guard !job.isBusy else { return drop() }
        forget()
        job.run("Opening") { [self, store] in
            defer { drop() }
            do { try await aside { try store.take(file.url) } } catch { throw Library.isFull(error) ? error : Self.unreadable }
            from = file.current
            try await show(turns: 0, frame: nil, seen: file.corners)
        }
    }

    /// [seen]: the frame in PrintJet's camera, from 0 to 1.
    private func show(turns: Int, frame: Corners?, seen: Corners? = nil) async throws {
        let store = store
        let image = try await aside {
            guard let image = Self.load(store.photo, turns, Self.shown) else { throw Self.unreadable }
            return image
        }
        let size = CGSize(width: image.width, height: image.height)
        self.turns = turns
        self.frame = (frame ?? seen?.on(size)).flatMap { f in f.isSound() && f.all.allSatisfy { $0.x >= -1 && $0.y >= -1 && $0.x <= size.width + 1 && $0.y <= size.height + 1 } ? f : nil } ?? MathsFrame.first(in: size)
        picture = UIImage(cgImage: image)
        keep()
    }

    private nonisolated static func load(_ file: URL, _ turns: Int, _ edge: Int) -> CGImage? {
        guard let image = ScanImaging.load(file, maxPixels: edge) else { return nil }
        if turns == 0 { return image }
        let turned = ScanImaging.process(image, filter: .original, turns: turns)
        return ScanImaging.context.createCGImage(turned, from: turned.extent)
    }

    /// A quarter turn to the right, with a new frame.
    func turn() {
        guard picture != nil else { return }
        job.run("Turning") { [self] in try await show(turns: (turns + 1) % 4, frame: nil) }
    }

    /// Sends what is in the frame, and only that.
    func solve() {
        guard let picture, !job.isBusy else { return }
        keep()
        let frame = frame, width = picture.size.width * picture.scale, turns = turns, store = store
        // The phone's own: PrintJet itself is in English.
        let language = Locale.preferredLanguages.first ?? "en"
        job.run("Solving") { [self] in
            let time = BackgroundTime("Solution")
            defer { time.end() }
            let photo = try await aside { () -> AIPicture in
                guard let full = Self.load(store.photo, turns, Self.sent) else { throw Self.unreadable }
                let place = frame.scaled(CGFloat(full.width) / width)
                let (w, h) = AIPictures.size(max(1, Int(place.size.width)), max(1, Int(place.size.height)))
                guard let cut = full.straightened(place, size: CGSize(width: w, height: h)) else { throw Self.unreadable }
                try AIPictures.jpeg(cut, width: w, height: h, quality: 0.9, to: store.cut)
                return AIPicture(attachment: Attachment(file: store.cut, mime: Attachment.jpeg), width: w, height: h)
            }
            // Stopped meanwhile, it ends here and nothing is sent.
            try Task.checkCancellation()
            let json: JSON
            do { json = try await Claude.new.extract(MathsSolution.prompt(language), files: [photo.attachment], form: MathsSolution.form) } catch let e as AIError where e.tooBig {
                // Its own sentence is about pages.
                throw AIError(message: "This is too much for the AI at once. Fit the frame around fewer exercises.")
            }
            try Task.checkCancellation()
            guard let solved = MathsSolution(json, language: language) else {
                throw LibraryError("No exercise could be read there. Fit the frame around it and try again, or take a sharper photo.")
            }
            answer = String(decoding: json.data, as: UTF8.self)
            self.language = language
            name = DocNames.next(in: Library.shared.tree.docs)
            job.saved = false
            try await show(solved)
            keep()
        }
    }

    private func show(_ solved: MathsSolution) async throws {
        let cut = store.cut
        var figure: Data?
        if solved.figure {
            figure = try? await aside { () -> Data? in
                guard let image = ScanImaging.load(cut, maxPixels: Self.figureEdge) else { return nil }
                let file = ToolFolder.new().appendingPathComponent("figure.jpg")
                try AIPictures.jpeg(image, width: image.width, height: image.height, quality: 0.85, to: file)
                return try Data(contentsOf: file)
            }
        }
        page = MathsPage.body(solved, figure: figure)
        solution = solved
    }

    /// Back from the solution to the photo and its frame.
    func discard() {
        solution = nil
        page = ""
        answer = nil
        job.saved = false
        keep()
    }

    /// The solution is in My files, which opens in the place of this screen.
    func kept() { store.clear() }

    /// The tool is left: nothing stays.
    func close() {
        job.stop()
        forget()
        store.clear()
        Self.open.remove(store.dir)
    }

    private func forget() {
        picture = nil
        solution = nil
        page = ""
        answer = nil
        from = nil
        name = ""
        job.saved = false
    }

    /// Writes down where things stand, but nothing of a private document: whoever opens Math next would see it.
    func keep() {
        guard picture != nil else { return }
        let hidden = from.map { doc in Library.shared[doc.id].map { Library.shared.tree.isPrivate($0) } ?? true } ?? false
        store.write(hidden ? nil : MathsKept(frame: frame.all.flatMap { [Double($0.x), Double($0.y)] }, turns: turns, from: from?.id, name: name, answer: answer, language: language))
    }

    static let style = MathsPage.style(font: WordBundle.url("STIXTwoMath-subset.ttf").flatMap { try? Data(contentsOf: $0) } ?? Data())

    /// The solution as an A4 PDF.
    func pdf() async throws -> [URL] {
        guard solution != nil else { throw CancellationError() }
        let file = ToolFolder.new().appendingPathComponent(LibraryStore.clean(name) + ".pdf")
        try await HtmlPdf.write(page + "<p class=\"note\">\(MathsPage.note)</p>", to: file, paper: Self.a4, style: Self.style)
        return [file]
    }
}
