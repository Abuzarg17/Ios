import SwiftUI
import VisionKit

/// One scanned page: a JPEG in the session's folder, and how far it is turned.
struct DocScanPage: Identifiable, Hashable {
    let id = UUID()
    let url: URL
    /// Quarter turns clockwise.
    var turns = 0
}

/**
 The pages of one scan, from the camera to the PDF. Pages live as files in a temporary folder that
 is removed with the session, so a long scan never sits in memory.
 */
@MainActor
final class ScanSession: ObservableObject {
    @Published var pages: [DocScanPage] = [] { didSet { pdf = nil } }
    @Published var filter: ScanFilter {
        didSet {
            pdf = nil
            UserDefaults.standard.set(filter.rawValue, forKey: "scanFilter")
        }
    }
    @Published var paper: Paper { didSet { pdf = nil } }
    /// Pages are being saved from the camera.
    @Published private(set) var importing = false

    let folder: URL
    /// The last PDF made, until the pages or settings change.
    private var pdf: Data?

    /// Scans left by an earlier run are removed once per launch, before the first new one.
    private static var tidied = false

    init(paper: Paper) {
        if !Self.tidied {
            Self.tidied = true
            try? FileManager.default.removeItem(at: FileManager.default.temporaryDirectory.appendingPathComponent("Scans", isDirectory: true))
        }
        self.paper = paper.isPhoto ? Paper.localDefault : paper
        filter = UserDefaults.standard.string(forKey: "scanFilter").flatMap(ScanFilter.init(rawValue:)) ?? .blackWhite
        folder = FileManager.default.temporaryDirectory
            .appendingPathComponent("Scans", isDirectory: true)
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    }

    deinit {
        try? FileManager.default.removeItem(at: folder)
    }

    static var cameraAvailable: Bool { VNDocumentCameraViewController.isSupported }

    /// Saves the camera's pages after the current ones, one at a time, downsampled. Returns the
    /// first new page.
    @discardableResult
    func add(_ scan: VNDocumentCameraScan) async -> DocScanPage.ID? {
        importing = true
        defer { importing = false }
        let folder = self.folder
        let urls: [URL] = await Task.detached(priority: .userInitiated) {
            var urls: [URL] = []
            for i in 0..<scan.pageCount {
                autoreleasepool {
                    if let url = ScanImaging.store(scan.imageOfPage(at: i), in: folder) { urls.append(url) }
                }
            }
            return urls
        }.value
        let added = urls.map { DocScanPage(url: $0) }
        pages += added
        return added.first?.id
    }

    func rotate(_ id: DocScanPage.ID) {
        guard let i = pages.firstIndex(where: { $0.id == id }) else { return }
        pages[i].turns = (pages[i].turns + 1) % 4
    }

    /// Moves a page one place earlier (-1) or later (+1).
    func move(_ id: DocScanPage.ID, by offset: Int) {
        guard let i = pages.firstIndex(where: { $0.id == id }), pages.indices.contains(i + offset) else { return }
        pages.swapAt(i, i + offset)
    }

    func move(from source: IndexSet, to destination: Int) {
        pages.move(fromOffsets: source, toOffset: destination)
    }

    /// Deletes a page and returns the one to show next.
    func delete(_ id: DocScanPage.ID) -> DocScanPage.ID? {
        guard let i = pages.firstIndex(where: { $0.id == id }) else { return pages.first?.id }
        let page = pages.remove(at: i)
        try? FileManager.default.removeItem(at: page.url)
        return pages.isEmpty ? nil : pages[min(i, pages.count - 1)].id
    }

    var title: String { "Scan " + Date().formatted(date: .abbreviated, time: .shortened) }

    /// File name for Save and Share: "Scan 2026-12-18 1405.pdf".
    var fileName: String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyy-MM-dd HHmm"
        return "Scan \(f.string(from: Date()))"
    }

    /// The pages as a PDF on the chosen paper, made off the main thread.
    func makePDF() async -> Data {
        if let pdf { return pdf }
        let pages = self.pages, filter = self.filter, size = paper.size
        let data = await Task.detached(priority: .userInitiated) {
            ScanImaging.pdf(pages, filter: filter, paper: size)
        }.value
        // Only kept if nothing changed while it was made.
        if pages == self.pages, filter == self.filter, size == paper.size { pdf = data }
        return data
    }

    /// The PDF as a file in the session's folder, for sharing.
    func makePDFFile() async -> URL? {
        let data = await makePDF()
        let url = folder.appendingPathComponent(fileName + ".pdf")
        do {
            try data.write(to: url, options: .atomic)
            return url
        } catch {
            return nil
        }
    }
}
