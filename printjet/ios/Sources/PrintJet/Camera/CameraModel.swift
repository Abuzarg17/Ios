import Foundation
#if canImport(Combine)
import Combine
#endif

/// A photo, and what of it is meant: the paper, from 0 to 1 of the upright photo's width and height, or nil if no edges were found. [chosen]: from Photos.
struct CameraShot: Equatable {
    var file: URL
    var seen: Corners?
    var chosen = false
}

/// The open camera, as far as the model needs it; the checks have one of their own.
protocol CameraLens: AnyObject {
    /// Writes a photo to [file]; [began] is called at the moment it is taken.
    func take(to file: URL, began: @escaping @MainActor () -> Void) async throws
}

/// What is done with photos. Off the main thread.
protocol CameraWork: Sendable {
    /// The paper in it, from 0 to 1 of the upright photo; throws if it can't be read.
    func paper(in file: URL, looks: Bool) async throws -> Corners?
    /// The paper alone, seen straight from above, written to [out].
    func straighten(_ file: URL, _ paper: Corners, to out: URL) async throws
}

/**
 PrintJet's own camera, from when it opens until whoever asked has the photos. They lie in a folder of
 this visit; what isn't handed over is deleted, also a photo that is still being taken.
 */
@MainActor
final class CameraModel: ObservableObject {
    let mode: CameraMode
    /// How many photos are wanted at most.
    let limit: Int
    @Published private(set) var shots: [CameraShot] = []
    /// Goes up at the moment a photo is taken: for the flash on the screen.
    @Published private(set) var flashes = 0
    /// A photo is being taken or looked at.
    @Published private(set) var taking = false
    /// The photos are being made ready for whoever asked.
    @Published private(set) var finishing = false
    @Published var noRoom = false
    @Published var message: String?
    @Published private(set) var auto: Bool
    @Published private(set) var flash: CameraFlash
    @Published private(set) var grid: Bool
    @Published var zoom: CGFloat = 1

    /// The photos, once; none: it was closed without. They belong to whoever gets them.
    private let onDone: ([CameraShot]) -> Void
    private let dir: URL
    private let work: any CameraWork
    private let habits: CameraHabits
    /// Free bytes; nil if that can't be told.
    private let room: () -> Int64?
    private var job: Task<Void, Never>?
    private(set) var isClosed = false

    init(mode: CameraMode, limit: Int, dir: URL, work: any CameraWork, habits: CameraHabits = CameraHabits(), room: @escaping () -> Int64?, onDone: @escaping ([CameraShot]) -> Void) {
        (self.mode, self.limit, self.dir, self.work, self.habits, self.room, self.onDone) = (mode, max(1, limit), dir, work, habits, room, onDone)
        (auto, flash, grid) = (habits.auto, habits.flash, habits.grid)
    }

    var isFull: Bool { shots.count >= limit }

    func chooseAuto(_ on: Bool) { (auto, habits.auto) = (on, on) }

    func nextFlash() {
        flash = flash.next
        habits.flash = flash
    }

    func toggleGrid() {
        grid.toggle()
        habits.grid = grid
    }

    private func newFile() -> URL { dir.appendingPathComponent("\(UUID().uuidString).jpg") }

    /**
     Takes a photo. [live] is where the paper was seen just before, [frame] the frame that was on the
     screen; both from 0 to 1. With the last photo that is wanted the camera closes.
     */
    func take(_ lens: any CameraLens, live: Corners?, frame: Corners?) {
        guard !taking, !finishing, !isFull, !isClosed else { return }
        message = nil
        let used = shots.reduce(Int64(0)) { $0 + Int64((try? FileManager.default.attributesOfItem(atPath: $1.file.path))?[.size] as? Int ?? 0) }
        if let free = room(), free < CameraRules.needed(used) {
            noRoom = true
            message = "There isn't enough room for another photo."
            return
        }
        taking = true
        let file = newFile()
        job = Task {
            do {
                try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
                try await lens.take(to: file) { [weak self] in self?.flashes += 1 }
                let shot = try await looked(file, live: live, frame: frame)
                if isClosed { drop(file) } else { shots.append(shot) }
            } catch {
                drop(file)
                if !isClosed { message = "The photo couldn't be taken. Try again." }
            }
            taking = false
            if isFull { finish() }
        }
    }

    /// Pictures from Photos, copies of their own, go with the photos taken before; then it is done.
    func choose(_ files: [URL], missing: Int = 0) {
        guard !finishing, !isClosed else { return files.forEach(drop) }
        let before = job
        finishing = true
        job = Task {
            await before?.value
            // [missing]: chosen, but not to be had.
            var failed = missing
            for from in files {
                guard !isClosed, !isFull else { drop(from); continue }
                let file = newFile()
                do {
                    try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
                    try FileManager.default.moveItem(at: from, to: file)
                    var shot = try await looked(file, live: nil, frame: nil, chosen: true)
                    shot.chosen = true
                    if isClosed { drop(file) } else { shots.append(shot) }
                } catch {
                    failed += 1
                    drop(from)
                    drop(file)
                }
            }
            finishing = false
            if isClosed { return }
            if failed > 0 { message = failed == 1 ? "A picture can't be read." : "\(failed) pictures can't be read." } else { finish() }
        }
    }

    /// Looks for the paper in the photo itself, which shows more than the live picture.
    private func looked(_ file: URL, live: Corners?, frame: Corners?, chosen: Bool = false) async throws -> CameraShot {
        // A chosen picture of a signature may be the signature alone.
        let looks = mode.looks && !(chosen && mode == .signature), found = try await work.paper(in: file, looks: looks)
        return CameraShot(file: file, seen: looks || frame != nil ? CameraRules.meant(looks ? mode.outline : .none, live: live, found: found, frame: frame) : nil)
    }

    /// Done: whoever asked gets the photos.
    func finish() {
        guard !finishing, !taking, !isClosed else { return }
        guard !shots.isEmpty else { return close() }
        guard mode.straightens else { return handOver() }
        finishing = true
        job = Task {
            for (i, shot) in shots.enumerated() {
                guard !isClosed, let paper = shot.seen else { continue }
                let out = newFile()
                // As it is, if it can't be straightened.
                guard (try? await work.straighten(shot.file, paper, to: out)) != nil, !isClosed else { drop(out); continue }
                drop(shot.file)
                shots[i] = CameraShot(file: out, seen: nil, chosen: shot.chosen)
            }
            finishing = false
            if isClosed { sweep() } else { handOver() }
        }
    }

    private func handOver() {
        isClosed = true
        onDone(shots)
    }

    /// Closes the camera; photos that were taken are deleted. Who asked hears that there are none.
    func close() {
        guard !isClosed else { return }
        abandon()
        onDone([])
    }

    /// The photos go, and nobody is told: the camera is used for something else.
    func abandon() {
        guard !isClosed else { return }
        isClosed = true
        shots = []
        let before = job
        before?.cancel()
        Task {
            // A photo being written would bring the folder back.
            await before?.value
            sweep()
        }
    }

    private func sweep() { try? FileManager.default.removeItem(at: dir) }
    private func drop(_ file: URL) { try? FileManager.default.removeItem(at: file) }
}
