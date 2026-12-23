import SwiftUI

/**
 ID card: photos of cards and passports, put on a page at their real size, one side or both.

 The photos are private papers: they lie in a folder of their own only while the tool is open, and go
 with it. The steps are IdDesk's, the pictures IdPictures'.
 */
@MainActor
final class IdCardModel: ObservableObject {
    @Published private(set) var desk: IdDesk
    /// Something to know that is no failure, such as pictures left out.
    @Published var note: String?
    let job = ToolJob()

    private struct Waiting {
        var file: ToolFile, chosen: Bool, at: IdSpot?
    }

    private let folder = ToolFolder.new()
    /// Where the next photo goes, if it takes the place of another.
    private var target: IdSpot?
    /// Photos that wait for their turn.
    private var waiting: [Waiting] = []
    /// What the PDF made last shows, and what is really saved.
    private var saving: IdState?
    private var kept: IdState?
    private var opened = false
    private var left = false
    /// Photos that couldn't be read since the last word about them.
    private var failed = 0
    private var why = ""
    /// The documents of My files the photos are from: what is made goes beside them, as private as they are.
    private(set) var from: [Doc] = []

    init(_ start: ToolStart) { desk = IdDesk(type: start.part == .passport ? .passport : .card) }

    deinit { try? FileManager.default.removeItem(at: folder) }

    var state: IdState { desk.state }
    /// There is something that leaving would lose.
    var unsaved: Bool {
        var now = state
        now.crop = nil
        return !now.pages.isEmpty && now != kept
    }

    /// A step on the desk, while nothing is being made.
    func step(_ by: (inout IdDesk) -> Void) {
        guard !job.isBusy else { return }
        note = nil
        by(&desk)
    }

    // MARK: - Photos

    /// The next photo is a new one, or takes the place of [at]; the old one stays until it is there.
    func expect(_ at: IdSpot? = nil) {
        target = at
        note = nil
    }

    /// The side that is taken again.
    var again: IdSpot? { target.flatMap { state[$0] == nil ? nil : $0 } }

    /// How many photos fit now: one for each side that is wanted, or as many cards as there are.
    var room: Int? { target != nil || state.needsBack ? 1 : state.both && state.pages.isEmpty ? 2 : state.both ? 0 : nil }

    /// Photos from the camera, or [chosen] elsewhere.
    func add(_ files: [ToolFile], chosen: Bool) {
        // Photos can still arrive from iCloud when the tool is closed.
        guard !left else { return files.forEach(Self.drop) }
        let at = target.flatMap { state[$0] == nil ? nil : $0 }, most = room ?? files.count
        target = nil
        files.dropFirst(most).forEach(Self.drop)
        from += files.prefix(most).compactMap(\.doc)
        let new = files.prefix(most).enumerated().map { Waiting(file: $1, chosen: chosen, at: $0 == 0 ? at : nil) }
        // One that takes the place of another comes before those that wait behind that one.
        waiting = at == nil ? waiting + new : new + waiting
        if files.count > most { note = most == 1 ? "Only the first photo was taken: one side was wanted." : "Only the first two photos were taken: a card has two sides." }
        next()
    }

    /// One photo after the other; one that can't be read doesn't stop the rest.
    private func next() {
        // The frame of the front comes before the back.
        guard !job.isBusy, !left, state.crop?.fresh != true || waiting.first?.at != nil, !waiting.isEmpty else { return tell() }
        let photo = waiting.removeFirst(), type = state.type, folder = folder
        job.run("Adding the photo") { [weak self] in
            defer { Self.drop(photo.file) }
            do {
                let side = try await aside { try IdPictures.take(photo.file.url, into: folder, type, chosen: photo.chosen, seen: photo.file.corners) }
                try Task.checkCancellation()
                self?.desk.add(side, at: photo.at)
            } catch is CancellationError { self?.forget() } catch {
                guard let self else { return }
                failed += 1
                why = ToolJob.sentence(error)
                // Without its front, what waits as the back would become the front.
                if state.both, state.pages.isEmpty { forget() }
            }
        }
        Task { [weak self] in await self?.whenIdle { $0.next() } }
    }

    /// The photos that wait go.
    private func forget() {
        waiting.map(\.file).forEach(Self.drop)
        waiting = []
    }

    private func tell() {
        guard failed > 0, !job.isBusy else { return }
        note = failed == 1 ? why : "\(failed) photos can't be read. Take or choose them again."
        failed = 0
    }

    private func whenIdle(_ then: (IdCardModel) -> Void) async {
        while job.isBusy { try? await Task.sleep(for: .milliseconds(40)) }
        then(self)
    }

    /// Copies made for this tool go; documents of My files stay.
    private static func drop(_ file: ToolFile) { if file.doc == nil { try? FileManager.default.removeItem(at: file.url) } }

    /// Photos not taken over yet, when the tool is left.
    func leave() {
        left = true
        forget()
        job.stop()
    }

    /// Pictures from My files or another tool: what they show decides how they are put on the page, unless the tile Passport asked for one.
    func open(_ start: ToolStart) {
        guard !opened else { return }
        opened = true
        let files = start.files.filter { $0.kind == .picture }, asked: IdType? = start.part == .passport ? .passport : nil, folder = folder
        guard !files.isEmpty else { return }
        job.run("Opening") { [weak self] in
            defer { files.forEach(Self.drop) }
            var type = asked, sides: [IdSide] = [], failed = 0, others = 0
            for file in files {
                try Task.checkCancellation()
                let seen: IdType?
                if let asked { seen = asked } else { seen = await IdPictures.recognised(file.url) }
                // One page size and one real size for all.
                if let type, let seen, seen != type { others += 1; continue }
                let of = type ?? seen ?? .card
                do {
                    sides.append(try await aside { try IdPictures.take(file.url, into: folder, of, chosen: file.corners == nil, seen: file.corners) })
                    try Task.checkCancellation()
                    type = of
                } catch is CancellationError { throw CancellationError() } catch { failed += 1 }
            }
            guard let self else { return }
            var told: [String] = []
            if failed > 0 { told.append(files.count == 1 ? "This picture can't be read." : "\(failed) of \(files.count) pictures can't be read.") }
            if others > 0 {
                told.append(type == .card ? "Only the cards are here. Open passports by themselves, since they have another size."
                    : "Only the passports are here. Open cards by themselves, since they have another size.")
            }
            note = told.isEmpty ? nil : told.joined(separator: " ")
            if !sides.isEmpty {
                from = files.compactMap(\.doc)
                desk.open(sides, type ?? .card)
            }
        }
    }

    // MARK: - The frame

    func whole() { step { desk in if let side = desk.cropped { desk.frame(Corners(whole: side.size)) } } }

    func auto() {
        guard let side = desk.cropped else { return }
        note = nil
        let type = state.type
        job.run("Looking for the edges") { [weak self] in
            let found = try await aside { IdPictures.find(side.file, side.size, type) }
            guard let self else { return }
            if let found { if desk.cropped?.file == side.file { desk.frame(found) } } else { note = "No clear edges were found. Drag the corners to the edges." }
        }
    }

    /// While a finger moves it.
    func frame(_ corners: Corners) { desk.frame(corners) }

    func cropDone() {
        step { $0.cropDone() }
        next()
    }

    /// Back from the frame; what waited behind this photo goes too.
    func cropCancel() {
        forget()
        step { $0.cropCancel() }
    }

    /// Whether a photo of the back is there already, behind the front.
    var hasNext: Bool { !waiting.isEmpty }

    // MARK: - The PDF

    var name: String { state.name ?? DocNames.next(in: Library.shared.tree.docs) }

    /// The pages as a PDF; the text on them goes in, unseen.
    func make() async throws -> [URL] {
        var state = state
        state.crop = nil
        guard !state.pages.isEmpty else { throw LibraryError("There is no photo yet.") }
        saving = state
        var texts: [IdSpot: [OcrLine]] = [:], unread = false
        for (p, sides) in state.pages.enumerated() {
            for (i, side) in sides.enumerated() {
                do { texts[IdSpot(page: p, side: i)] = try await IdPictures.read(side) } catch is CancellationError { throw CancellationError() } catch { unread = true }
                try Task.checkCancellation()
            }
        }
        let dir = folder.appendingPathComponent(UUID().uuidString, isDirectory: true), to = dir.appendingPathComponent(LibraryStore.clean(name) + ".pdf")
        let all = Double(state.pages.reduce(0) { $0 + $1.count }), job = job, shown = state, read = texts
        try await aside {
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            let layouts = shown.pages.map { IdLayout(shown.type, shown.paper, wide: $0.map(\.isWide), shape: $0[0].shape) }
            var done = 0.0
            let pdf = try IdPdf.make(layouts, step: { try Task.checkCancellation() }) { p, i in
                try autoreleasepool {
                    let picture = try IdPictures.onPage(shown.pages[p][i], layouts[p].places[i], shown)
                    guard let jpeg = UIImage(cgImage: picture).jpegData(compressionQuality: 0.9) else { throw LibraryError("The page couldn't be made. The iPhone may be full.") }
                    done += 1
                    job.far(done / all)
                    return IdPdf.Placed(jpeg: jpeg, text: read[IdSpot(page: p, side: i)] ?? [])
                }
            }
            try PdfFile.write(pdf, to: to)
        }
        if unread { note = "The text couldn't be read, so this PDF can't be searched." }
        return [to]
    }

    /// The PDF made last is in My files or the Files app now.
    func saved() { kept = saving }
}
