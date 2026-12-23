import UIKit

/// What to convert: PrintJet's own copies, in [folder], of files without a password.
struct ConvertOrder {
    var name: String
    /// The ending of the first file.
    var ext: String
    var files: [URL]
    var folder: URL
    var to: ConvertFormat
    var ai = false
    /// The documents of My files they come from.
    var from: [Doc] = []
}

/// How the conversion of [name] stands.
struct Conversion: Identifiable {
    enum Stage {
        /// From 0 to 1.
        case running(Double)
        case done(ConvertResult)
        case failed(String)
    }

    let id = UUID()
    var name: String
    var from: String
    var to: ConvertFormat
    var stage = Stage.running(0)

    /// "PDF to DOCX". A PDF of several pages becomes a ZIP of JPGs.
    var change: String { "\(from.uppercased()) to \(to.ext.uppercased())" }
    var progress: Double? { if case .running(let part) = stage { part } else { nil } }
    var result: ConvertResult? { if case .done(let result) = stage { result } else { nil } }
}

/// The new document in My files, the name of its folder, and what it lacks, in sentences.
struct ConvertResult: Equatable {
    var doc: Doc
    var folder: String?
    var notes: [String] = []
}

/**
 The one conversion that runs at a time. It goes on when its screen is left, while PrintJet is open,
 and puts what it makes into My files. [now] is the running one, or the outcome until it was seen.
 */
@MainActor
final class Conversions: ObservableObject {
    static let shared = Conversions()

    @Published private(set) var now: Conversion?
    /// The Convert screens in front, which show the outcome themselves.
    @Published private(set) var watchers: Set<ObjectIdentifier> = []
    private var task: Task<Void, Never>?
    /// The folder the running one, or a stopped one that hasn't ended yet, takes its files from, and those not needed by their screens any more.
    private var used: [URL: Int] = [:]
    private var left: Set<URL> = []

    var isRunning: Bool { now?.progress != nil }

    /// One that still runs is stopped, and this one begins once that has ended.
    func start(_ what: ConvertOrder) {
        let before = task, new = Conversion(name: what.name, from: what.ext, to: what.to)
        before?.cancel()
        now = new
        used[what.folder, default: 0] += 1
        task = Task {
            await before?.value
            let awake = Awake()
            var end: Conversion.Stage?
            do { end = try await run(what) { part in Task { @MainActor in Conversions.shared.far(new.id, part) } } } catch is CancellationError {} catch {
                end = Task.isCancelled ? nil : .failed(Converter.reason(error, otherwise: "The file wasn't converted. Try again."))
            }
            awake.end()
            used[what.folder] = used[what.folder].flatMap { $0 > 1 ? $0 - 1 : nil }
            if left.contains(what.folder) { release(what.folder) }
            // Stopped at the last moment, when it was in My files already: it goes again.
            if now?.id == new.id { now = end.map { Conversion(name: what.name, from: what.ext, to: what.to, stage: $0) } } else if case .done(let result) = end { Library.shared.attempt { try $0.delete([result.doc.id]) } }
        }
    }

    private func far(_ id: UUID, _ part: Double) { if now?.id == id, let old = now?.progress, part > old { now?.stage = .running(part) } }

    private func run(_ what: ConvertOrder, progress: @escaping (Double) -> Void) async throws -> Conversion.Stage {
        let out = ToolFolder.new()
        defer { try? FileManager.default.removeItem(at: out) }
        try Task.checkCancellation()
        let (files, notes) = try await Converter.convert(what.files, to: what.to, named: what.name, in: out, ai: what.ai, progress: progress)
        let one = try await files.count == 1 ? files[0] : aside { try Self.zip(files, in: out) }
        try Task.checkCancellation()
        // From here on it is quick, the file is moved: nothing can stop it halfway.
        let library = Library.shared, folder = try library.place(for: .converted, from: what.from)
        let doc = try library.change { try $0.add([NewDoc(one, name: what.name, take: true)], to: folder, from: what.from) }[0]
        return .done(ConvertResult(doc: doc, folder: library[doc.folder]?.name, notes: notes))
    }

    /// The pictures of the pages in one file.
    nonisolated private static func zip(_ files: [URL], in dir: URL) throws -> URL {
        // Under a name of its own: the document could be called anything.
        let to = dir.appendingPathComponent("pages.zip"), zip = try ZipWriter(to)
        do {
            for file in files {
                // A JPEG doesn't get any smaller. Each goes once it is packed: there may be no room for all of them twice.
                try zip.add(file.lastPathComponent, file: file, .stored) { try Task.checkCancellation() }
                try FileManager.default.removeItem(at: file)
            }
            try zip.close()
        } catch {
            zip.abandon()
            throw error
        }
        return to
    }

    /// Stops the running one, without a word: nothing of it stays.
    func stop() {
        guard isRunning else { return }
        now = nil
        task?.cancel()
    }

    /// The outcome was seen.
    func seen() { if !isRunning { now = nil } }

    func watch(_ who: AnyObject, _ on: Bool) { if on { watchers.insert(ObjectIdentifier(who)) } else { watchers.remove(ObjectIdentifier(who)) } }

    /// The files of an order aren't needed any more by its screen; they go once no conversion needs them.
    func release(_ folder: URL) {
        if used[folder] != nil { left.insert(folder) } else {
            left.remove(folder)
            Task.detached { try? FileManager.default.removeItem(at: folder) }
        }
    }

    /// For the sample screens.
    func show(_ sample: Conversion) { now = sample }
}

/// Keeps the iPhone from falling asleep over the work, and asks it for the little time it gives an app that was left.
@MainActor
private final class Awake {
    private var background = UIBackgroundTaskIdentifier.invalid

    init() {
        UIApplication.shared.isIdleTimerDisabled = true
        background = UIApplication.shared.beginBackgroundTask(withName: "Convert") { [weak self] in MainActor.assumeIsolated { self?.close() } }
    }

    func end() {
        UIApplication.shared.isIdleTimerDisabled = false
        close()
    }

    private func close() {
        if background != .invalid { UIApplication.shared.endBackgroundTask(background) }
        background = .invalid
    }
}
