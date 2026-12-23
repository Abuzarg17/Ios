import SwiftUI
import UIKit

/// Scan to the phone, or Copy (scan, then print at once).
enum ScanMode: String, Identifiable {
    case scan, copy
    var id: String { rawValue }
}

/**
 The scanner, its settings, and the pages scanned so far. One for the app, so the pages stay when
 the scan screen is closed and opened again.
 */
@MainActor
final class ScanModel: ObservableObject {

    static let shared = ScanModel()

    enum Phase: Equatable {
        case idle
        /// Finding the scanner's capabilities.
        case connecting
        /// [received] pages of this job so far.
        case scanning(received: Int)
        case failed(String)
        /// The scanner at [host] showed another certificate than the one remembered for it
        /// (ScanPins): the screen offers Forget certificate.
        case certificateChanged(host: String)
    }

    @Published private(set) var scanners: [Scanner] = []
    @Published var scannerID: String? {
        didSet {
            UserDefaults.standard.set(scannerID, forKey: "scanner")
            if scannerID != oldValue { connect() }
        }
    }
    @Published private(set) var caps: ESCL.Capabilities?
    @Published private(set) var phase = Phase.idle
    @Published var pages: [ScanPage] = []
    @Published var settings: ESCL.Settings { didSet { saveSettings() } }
    @Published var format: ESCL.Format { didSet { saveSettings() } }
    /// Copy: copies and colour for the print.
    @Published var copies = 1
    @Published var copyColor = ColorMode.color

    /// The scanner found through the chosen printer when it doesn't advertise one.
    private var probed: Scanner?
    private var probing: Task<Void, Never>?
    private var job: Task<Void, Never>?
    private var connecting: Task<Void, Never>?
    private lazy var discovery = ScannerDiscovery { [weak self] list in self?.found(list) }

    private init() {
        let d = UserDefaults.standard
        scannerID = d.string(forKey: "scanner")
        let saved = d.dictionary(forKey: "scanSettings") ?? [:]
        var s = ESCL.Settings()
        if let v = saved["source"] as? String, let x = ESCL.Source(rawValue: v) { s.source = x }
        if let v = saved["color"] as? String, let x = ESCL.ColorMode(rawValue: v) { s.color = x }
        if let v = saved["resolution"] as? Int, ESCL.resolutions.contains(v) { s.resolution = v }
        if let v = saved["size"] as? String, let x = ESCL.Size(rawValue: v) { s.size = x }
        s.duplex = saved["duplex"] as? Bool ?? false
        settings = s
        format = (saved["format"] as? String).flatMap(ESCL.Format.init(rawValue:)) ?? .pdf
    }

    private func saveSettings() {
        UserDefaults.standard.set([
            "source": settings.source.rawValue, "color": settings.color.rawValue, "resolution": settings.resolution,
            "size": settings.size.rawValue, "duplex": settings.duplex, "format": format.rawValue,
        ] as [String: Any], forKey: "scanSettings")
    }

    var allScanners: [Scanner] { scanners + (probed.map { p in scanners.contains { $0.host == p.host } ? [] : [p] } ?? []) }
    var scanner: Scanner? { allScanners.first { $0.id == scannerID } }
    var isBusy: Bool {
        if case .scanning = phase { return true }
        return false
    }
    var sources: [ESCL.Source] { caps?.sources.nilIfEmpty ?? (scanner?.inputs.contains("adf") == true ? [.platen, .feeder] : [.platen]) }

    // MARK: - Finding the scanner

    /// Starts looking: Bonjour, and eSCL at the chosen printer's address in case it isn't advertised.
    func start(printer: Printer?) {
        guard !DemoMode.isOn else { return }
        self.printer = printer
        discovery.start()
        if scanner != nil, caps == nil, !isBusy { connect() }
        probing?.cancel()
        guard let printer else { return }
        probing = Task { [weak self] in
            // Give Bonjour a moment first; the probe is the fallback.
            try? await Task.sleep(for: .seconds(3))
            guard let self, !Task.isCancelled else { return }
            let hosts = ScannerDiscovery.hosts(of: printer)
            if self.scanners.contains(where: { s in hosts.contains(s.host) || s.id == printer.id }) { return }
            guard let result = await ScannerDiscovery.probe(printer), !Task.isCancelled else { return }
            let (found, answer) = result
            self.probed = found
            if self.scanner == nil || self.scannerID == found.id {
                switch answer {
                case .success(let caps):
                    self.caps = caps
                    self.fitSettings()
                case .failure(let error):
                    self.caps = nil
                    self.fail(error)
                }
                if self.scannerID != found.id { self.scannerID = found.id }
            }
            self.objectWillChange.send()
        }
    }

    /// The printer the scan screen was opened with, to choose its scanner first.
    private var printer: Printer?

    func stop() {
        discovery.stop()
        probing?.cancel()
    }

    private func found(_ list: [Scanner]) {
        scanners = list
        if scanner == nil, let pick = preferred(list) { scannerID = pick.id }
    }

    /// The chosen printer's own scanner (same Bonjour name or address), else the only one.
    private func preferred(_ list: [Scanner]) -> Scanner? {
        if let printer {
            let hosts = ScannerDiscovery.hosts(of: printer)
            if let match = list.first(where: { $0.id == printer.id || hosts.contains($0.host) }) { return match }
        }
        return list.first
    }

    /// Reads the chosen scanner's capabilities, trying its other addresses when one doesn't answer.
    /// A changed certificate stops there (no falling back to plain HTTP): the user decides.
    func connect() {
        connecting?.cancel()
        guard !DemoMode.isOn else { return }
        caps = nil
        guard let scanner, !isBusy else { return }
        phase = .connecting
        connecting = Task { [weak self] in
            var problem = ScanError.unreachable
            addresses: for base in scanner.allBases {
                guard !Task.isCancelled else { return }
                do {
                    let caps = try await ScannerClient(base: base).capabilities()
                    guard let self, !Task.isCancelled else { return }
                    self.active = base
                    self.caps = caps
                    self.fitSettings()
                    self.phase = .idle
                    return
                } catch ScanError.certificateChanged(let host) {
                    problem = .certificateChanged(host)
                    break addresses
                } catch {
                    // Not answering here: try the scanner's next address.
                }
            }
            guard let self, !Task.isCancelled else { return }
            self.fail(problem)
        }
    }

    /// After a printer reset: forgets the certificate remembered for the scanner and connects
    /// again, which remembers the one it shows now.
    func forgetCertificate() {
        guard case .certificateChanged(let host) = phase else { return }
        ScanPinStore.shared.forget(host)
        phase = .idle
        connect()
    }

    /// Shows [error]: a changed certificate gets its own phase, for Forget certificate.
    private func fail(_ error: Error) {
        if case ScanError.certificateChanged(let host) = error {
            phase = .certificateChanged(host: host)
        } else {
            phase = .failed((error as? LocalizedError)?.errorDescription ?? error.localizedDescription)
        }
    }

    /// The scanner root that answered.
    private var active: URL?

    /// Moves the settings onto what this scanner offers.
    private func fitSettings() {
        guard let caps else { return }
        if !caps.sources.isEmpty, !caps.sources.contains(settings.source) { settings.source = caps.sources[0] }
        let res = caps.resolutions(settings.source)
        if !res.contains(settings.resolution) { settings.resolution = ESCL.closest(settings.resolution, in: res) }
        if !caps.colorModes(settings.source).contains(settings.color) { settings.color = .color }
        if settings.duplex && !caps.feederDuplex { settings.duplex = false }
    }

    func sourceChanged() { fitSettings() }

    // MARK: - Scanning

    /// Scans with the current settings ([color] and at most [maxResolution] for Copy), adding
    /// the pages as they arrive. [then] runs once the job has finished with at least one new page.
    func scan(color: ESCL.ColorMode? = nil, maxResolution: Int? = nil, then: (@MainActor ([ScanPage]) -> Void)? = nil) {
        guard let scanner, !isBusy else { return }
        let base = active ?? scanner.base
        var chosen = self.settings
        if let color { chosen.color = color }
        if let maxResolution, chosen.resolution > maxResolution, let caps {
            chosen.resolution = ESCL.closest(maxResolution, in: caps.resolutions(chosen.source))
        }
        let settings = chosen, caps = self.caps
        phase = .scanning(received: 0)
        job = Task { [weak self] in
            let client = ScannerClient(base: base)
            var jobURL: URL?
            var added: [ScanPage] = []
            do {
                if let status = await client.status(), let problem = status.problem(for: settings.source) {
                    throw ScanError.notReady(problem)
                }
                do {
                    jobURL = try await client.start(ESCL.scanSettingsXML(settings, caps: caps))
                } catch ScanError.refused(_) where settings.color == .blackWhite {
                    // Some scanners list a 1-bit mode but refuse it with JPEG: scan in grey.
                    var grey = settings
                    grey.color = .gray
                    jobURL = try await client.start(ESCL.scanSettingsXML(grey, caps: caps))
                }
                guard let jobURL else { throw ScanError.unreachable }
                while let document = try await client.nextDocument(jobURL, into: ScanFiles.folder) {
                    let dpi = settings.resolution
                    let new: [ScanPage] = await Task.detached(priority: .userInitiated) {
                        document.mime.contains("pdf") || document.file.pathExtension == "pdf"
                            ? ScanFiles.pages(pdf: document.file, dpi: dpi)
                            : ScanFiles.page(image: document.file, dpi: dpi).map { [$0] } ?? []
                    }.value
                    guard let self else { return }
                    added += new
                    self.pages += new
                    self.phase = .scanning(received: added.count)
                    // The glass holds one page: don't ask again (some scanners would scan it twice).
                    if settings.source == .platen { break }
                }
                guard let self else { return }
                if added.isEmpty { throw ScanError.nothingScanned }
                self.phase = .idle
                then?(added)
            } catch {
                let cancelled = Task.isCancelled || Self.isCancel(error)
                if cancelled, let jobURL { await client.cancel(jobURL) }
                guard let self else { return }
                if cancelled {
                    self.phase = .idle
                } else if !added.isEmpty, case ScanError.unreachable = error {
                    // Some feeders drop the connection after the last page: keep what came.
                    self.phase = .idle
                    then?(added)
                } else {
                    self.fail(error)
                }
            }
        }
    }

    private nonisolated static func isCancel(_ error: Error) -> Bool {
        if error is CancellationError { return true }
        if case ScanError.cancelled = error { return true }
        return false
    }

    func cancel() {
        job?.cancel()
    }

    func dismissError() {
        switch phase {
        case .failed, .certificateChanged: phase = .idle
        default: break
        }
    }

    // MARK: - Pages

    func rotate(_ page: ScanPage, clockwise: Bool = true) {
        guard let i = pages.firstIndex(where: { $0.id == page.id }) else { return }
        pages[i].rotation = (pages[i].rotation + (clockwise ? 90 : 270)) % 360
    }

    func delete(_ page: ScanPage) {
        guard let i = pages.firstIndex(where: { $0.id == page.id }) else { return }
        try? FileManager.default.removeItem(at: pages[i].file)
        pages.remove(at: i)
    }

    func move(from: IndexSet, to: Int) { pages.move(fromOffsets: from, toOffset: to) }

    func move(_ page: ScanPage, by offset: Int) {
        guard let i = pages.firstIndex(where: { $0.id == page.id }) else { return }
        let j = i + offset
        guard pages.indices.contains(j) else { return }
        pages.swapAt(i, j)
    }

    func clear() {
        for page in pages { try? FileManager.default.removeItem(at: page.file) }
        pages = []
        ScanFiles.clearExports()
    }

    // MARK: - Output

    /// The files to save or share, in the chosen format. Built off the main thread.
    func export(_ pages: [ScanPage]? = nil) async -> [URL] {
        let pages = pages ?? self.pages, format = self.format
        guard !pages.isEmpty else { return [] }
        return await Task.detached(priority: .userInitiated) {
            ScanFiles.clearExports()
            let name = ScanFiles.baseName()
            switch format {
            case .pdf: return ScanFiles.makePDF(pages, name: name).map { [$0] } ?? []
            case .jpeg: return ScanFiles.makeJPEGs(pages, name: name)
            }
        }.value
    }

    /// [pages] as a document for the print screen.
    func printDocument(_ pages: [ScanPage]? = nil, title: String = "Scan") async -> PrintDocument? {
        let pages = pages ?? self.pages
        guard !pages.isEmpty else { return nil }
        let data: Data? = await Task.detached(priority: .userInitiated) {
            guard let url = ScanFiles.makePDF(pages, name: "Print \(UUID().uuidString.prefix(8))") else { return nil }
            defer { try? FileManager.default.removeItem(at: url) }
            return try? Data(contentsOf: url)
        }.value
        return data.flatMap { PrintDocument.pdf($0, title: title) }
    }

    // MARK: - Screenshot mode

    /// Sample scanner and pages for `-PJScreen scan` / `copy`. [certificateChanged] shows the card
    /// for a scanner whose HTTPS certificate isn't the one remembered (`scan-cert`).
    func installDemo(pages images: [UIImage], certificateChanged: Bool = false) {
        let demo = Scanner(id: "demo-hp", name: "HP Smart Tank 580-590 series", base: URL(string: "https://192.168.1.58:443/eSCL")!)
        scanners = [demo]
        printer = nil
        var c = ESCL.Capabilities()
        c.version = "2.63"
        c.makeAndModel = demo.name
        c.platen = ESCL.InputCaps(colorModes: ["RGB24", "Grayscale8"], formats: ["image/jpeg"], resolutions: [150, 300, 600], maxWidth: 2550, maxHeight: 3508)
        c.feeder = ESCL.InputCaps(colorModes: ["RGB24", "Grayscale8"], formats: ["image/jpeg"], resolutions: [150, 300], maxWidth: 2550, maxHeight: 4200)
        scannerID = demo.id
        caps = c
        phase = .idle
        settings = ESCL.Settings(source: .platen, color: .color, resolution: 300, size: .a4, duplex: false)
        format = .pdf
        pages = images.compactMap { image in
            let url = ScanFiles.folder.appendingPathComponent(UUID().uuidString).appendingPathExtension("jpg")
            guard let data = image.jpegData(compressionQuality: 0.8), (try? data.write(to: url)) != nil else { return nil }
            return ScanFiles.page(image: url, dpi: 150)
        }
        if pages.count > 1 { pages[1].rotation = 90 }
        if certificateChanged { phase = .certificateChanged(host: "192.168.1.58") }
    }
}

private extension Array {
    var nilIfEmpty: [Element]? { isEmpty ? nil : self }
}
