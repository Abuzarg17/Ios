import SwiftUI
import UIKit
import ImageIO
import UniformTypeIdentifiers

/**
 PrintJet in the share sheet (the PrintJetShare extension, `ShareExtension/`): what was shared,
 turned into a [PrintDocument], and the few choices the sheet offers (printer, copies, paper,
 colour). It prints with AirPrint from inside the extension, so it needs no App Group and never
 has to open the app.

 The extension has its own UserDefaults, apart from the app's: it remembers its printer (a
 UIPrinter URL), paper and colour there. Each share is a new document: it starts from those, with
 everything else at the defaults (PrintOptions.forNewDocument). Compiled into the app too, for
 screenshot mode.
 */
@MainActor
final class ShareJob: NSObject, ObservableObject {

    enum Phase: Equatable {
        case loading
        case ready
        case sending
        case sent(String)
        case failed(String)
        /// Cancel print while sending: what happened.
        case cancelled(String)
    }

    struct SavedPrinter: Equatable {
        var url: URL
        var name: String
    }

    /// One shared item, read and made small enough to keep in the extension's memory.
    enum Part: Sendable {
        case pdf(Data, title: String)
        /// JPEG (or PNG with transparency) at most [maxPixels] on the long side.
        case image(Data)
        case web(URL)
        case text(String)
    }

    /// The share sheet offers PrintJet for up to this many items (ShareExtension/Info.plist).
    static let maxItems = 20
    /// Each copy is more pages in the job's PDF, made in the extension's memory.
    static let maxCopies = 20
    /// 48 MP photos come down to this on the long side: 3000 px is 256 dpi on A4 and more on
    /// photo paper, and about 9 MP keeps 20 photos well inside an extension's memory limit.
    nonisolated static let maxPixels = 3000

    @Published private(set) var phase = Phase.loading
    @Published private(set) var document: PrintDocument?
    @Published var options: PrintOptions {
        didSet {
            guard options != oldValue else { return }
            save()
            refresh()
        }
    }
    @Published private(set) var printer: SavedPrinter? = nil
    @Published private(set) var readiness = Readiness.none
    @Published private(set) var preview: UIImage?
    @Published private(set) var sheets = 0
    /// Shared items PrintJet can't print (a Word file next to a PDF), left out.
    @Published private(set) var skipped = 0
    /// Why the last print didn't go through; the sheet stays open to try again.
    @Published var error: String? = nil

    /// Presents the printer list and the iOS print options over it.
    weak var parent: UIViewController?
    /// Web pages load in a hidden web view added here while they are turned into pages.
    weak var hostView: UIView?
    /// Closes the extension: true once a job was sent, false when cancelled.
    var onClose: ((Bool) -> Void)?

    private let persists: Bool
    /// The job being prepared and handed to AirPrint, so Cancel can stop it.
    private var printing: Task<Void, Never>?
    /// AirPrint has the job: from here iOS owns it.
    private var handedOff = false

    private enum Keys {
        static let printerURL = "sharePrinterURL"
        static let printerName = "sharePrinterName"
        static let paper = "sharePaper"
        static let color = "shareColor"
    }

    init(persisting: Bool = true) {
        persists = persisting
        var o = PrintOptions()
        var saved: SavedPrinter?
        let d = UserDefaults.standard
        if persisting {
            if let raw = d.string(forKey: Keys.paper), let paper = Paper(rawValue: raw) { o.paper = paper }
            if let raw = d.string(forKey: Keys.color), let color = ColorMode(rawValue: raw) { o.color = color }
            if let raw = d.string(forKey: Keys.printerURL), let url = URL(string: raw) {
                saved = SavedPrinter(url: url, name: d.string(forKey: Keys.printerName) ?? url.host ?? "Printer")
            }
        }
        // Copies and the rest of a past share's one-off choices are never carried over.
        _options = Published(initialValue: o.forNewDocument())
        _printer = Published(initialValue: saved)
        super.init()
    }

    /// Screenshot mode: a document and printer, nothing read from or written to UserDefaults.
    func installDemo(_ doc: PrintDocument, printer name: String) {
        printer = SavedPrinter(url: URL(string: "ipp://192.168.1.58:631/ipp/print")!, name: name)
        readiness = .ready
        document = doc
        phase = .ready
        refresh()
    }

    // MARK: - Reading what was shared

    func load(_ items: [NSExtensionItem]) async {
        let providers = items.flatMap { $0.attachments ?? [] }
        var parts: [Part] = []
        var left = max(0, providers.count - Self.maxItems)
        // One at a time: each photo is decoded, shrunk and let go before the next.
        for provider in providers.prefix(Self.maxItems) {
            if let part = await Self.read(provider) { parts.append(part) } else { left += 1 }
        }
        // A link usually comes with its page title as text; the page is what to print.
        if parts.contains(where: { if case .web = $0 { true } else { false } }) {
            parts.removeAll { if case .text = $0 { true } else { false } }
        }

        var doc: PrintDocument?
        func add(_ next: PrintDocument?) {
            guard let next else { left += 1; return }
            if let doc { doc.append(next) } else { doc = next }
        }
        let photos = parts.compactMap { if case .image(let data) = $0 { Self.photo(data) } else { nil } }
        if photos.count == parts.count, !photos.isEmpty {
            doc = PrintDocument.photos(photos)
        } else {
            for part in parts {
                switch part {
                case .pdf(let data, let title):
                    add(PrintDocument.pdf(data, title: title))
                case .image(let data):
                    add(Self.photo(data).flatMap { PrintDocument.photos([$0]) })
                case .web(let url):
                    let page = await WebPageRenderer.pdf(url, paper: options.paper.size, host: hostView)
                    add(page.flatMap { PrintDocument.pdf($0.data, title: $0.title) })
                case .text(let text):
                    add(TextPageRenderer.pdf(text, paper: options.paper.size).flatMap { PrintDocument.pdf($0, title: "Text") })
                }
            }
        }

        skipped = left
        guard let doc else {
            phase = .failed("PrintJet prints photos, PDFs, web pages and text. This can't be printed from here.")
            return
        }
        document = doc
        phase = .ready
        refresh()
        checkPrinter()
    }

    /// Reads one item off the main thread. Photos are shrunk straight from the file with ImageIO,
    /// so a 48 MP picture is never decoded at full size.
    nonisolated private static func read(_ provider: NSItemProvider) async -> Part? {
        if provider.hasItemConformingToTypeIdentifier(UTType.pdf.identifier) {
            return await withFile(provider, .pdf) { url in
                (try? Data(contentsOf: url, options: .mappedIfSafe)).map { Part.pdf($0, title: url.deletingPathExtension().lastPathComponent) }
            }
        }
        if provider.hasItemConformingToTypeIdentifier(UTType.image.identifier) {
            if let part = await withFile(provider, .image, { url in
                CGImageSourceCreateWithURL(url as CFURL, nil).flatMap(Self.shrink).map(Part.image)
            }) { return part }
            // Some apps hand over a picture as data only.
            return await withData(provider, .image) { data in
                CGImageSourceCreateWithData(data as CFData, nil).flatMap(Self.shrink).map(Part.image)
            }
        }
        if provider.hasItemConformingToTypeIdentifier(UTType.url.identifier),
           let url = await object(provider, NSURL.self) as URL? {
            if url.isFileURL { return file(url) }
            if ["http", "https"].contains(url.scheme?.lowercased() ?? "") { return .web(url) }
            return nil
        }
        if provider.hasItemConformingToTypeIdentifier(UTType.plainText.identifier),
           let text = await object(provider, NSString.self) as String? {
            let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
            if !trimmed.contains(where: \.isWhitespace), let url = URL(string: trimmed),
               ["http", "https"].contains(url.scheme?.lowercased() ?? ""), url.host != nil {
                return .web(url)
            }
            return trimmed.isEmpty ? nil : .text(text)
        }
        return nil
    }

    /// A file handed over by its URL (some apps share files that way).
    nonisolated private static func file(_ url: URL) -> Part? {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        let type = UTType(filenameExtension: url.pathExtension)
        if type?.conforms(to: .pdf) == true {
            return (try? Data(contentsOf: url, options: .mappedIfSafe)).map { Part.pdf($0, title: url.deletingPathExtension().lastPathComponent) }
        }
        if type?.conforms(to: .image) == true {
            return CGImageSourceCreateWithURL(url as CFURL, nil).flatMap(shrink).map(Part.image)
        }
        return nil
    }

    /// The picture at most [maxPixels] on its long side, upright, re-encoded so it stays small
    /// in memory until it is drawn: JPEG, or PNG when it has transparency.
    nonisolated static func shrink(_ source: CGImageSource) -> Data? {
        autoreleasepool {
            let thumb: [CFString: Any] = [
                kCGImageSourceCreateThumbnailFromImageAlways: true,
                kCGImageSourceCreateThumbnailWithTransform: true,
                kCGImageSourceShouldCacheImmediately: true,
                kCGImageSourceThumbnailMaxPixelSize: maxPixels,
            ]
            guard let image = CGImageSourceCreateThumbnailAtIndex(source, 0, thumb as CFDictionary) else { return nil }
            let alpha: [CGImageAlphaInfo] = [.first, .last, .premultipliedFirst, .premultipliedLast]
            let type = alpha.contains(image.alphaInfo) ? UTType.png : UTType.jpeg
            let data = NSMutableData()
            guard let dest = CGImageDestinationCreateWithData(data, type.identifier as CFString, 1, nil) else { return nil }
            CGImageDestinationAddImage(dest, image, [kCGImageDestinationLossyCompressionQuality: 0.9] as CFDictionary)
            return CGImageDestinationFinalize(dest) ? data as Data : nil
        }
    }

    /// The shrunk picture as a file-backed photo: decoded only when a sheet is drawn, never kept.
    nonisolated static func photo(_ data: Data) -> PhotoSource? {
        let url = PhotoFiles.newURL(extension: "jpg")
        guard (try? data.write(to: url)) != nil else { return nil }
        return PhotoSource(file: url, ownsFile: true)
    }

    /// The item as a file, readable only inside [read].
    nonisolated private static func withFile(_ provider: NSItemProvider, _ type: UTType, _ read: @escaping (URL) -> Part?) async -> Part? {
        await withCheckedContinuation { (done: CheckedContinuation<Part?, Never>) in
            _ = provider.loadFileRepresentation(forTypeIdentifier: type.identifier) { url, _ in
                done.resume(returning: url.flatMap(read))
            }
        }
    }

    nonisolated private static func withData(_ provider: NSItemProvider, _ type: UTType, _ read: @escaping (Data) -> Part?) async -> Part? {
        await withCheckedContinuation { (done: CheckedContinuation<Part?, Never>) in
            _ = provider.loadDataRepresentation(forTypeIdentifier: type.identifier) { data, _ in
                done.resume(returning: data.flatMap(read))
            }
        }
    }

    nonisolated private static func object<T: NSItemProviderReading>(_ provider: NSItemProvider, _ type: T.Type) async -> T? {
        guard provider.canLoadObject(ofClass: type) else { return nil }
        return await withCheckedContinuation { (done: CheckedContinuation<T?, Never>) in
            _ = provider.loadObject(ofClass: type) { object, _ in
                done.resume(returning: object as? T)
            }
        }
    }

    // MARK: - Options and preview

    /// What is sent: the sheet's choices, with photos on photo paper printed edge to edge.
    var jobOptions: PrintOptions {
        var o = options
        if document?.isPhotos == true, o.paper.isPhoto {
            o.margins = .none
            o.scaling = .crop
            o.paperType = .photo
        }
        return o
    }

    private func refresh() {
        guard let doc = document else { return }
        let o = jobOptions
        sheets = doc.plan(options: o, selected: [], printerDuplex: false).sheets
        preview = doc.previewFaces(options: o, selected: []).first.map { doc.renderer.preview(face: $0, options: o, width: 240) }
    }

    private func save() {
        guard persists else { return }
        UserDefaults.standard.set(options.paper.rawValue, forKey: Keys.paper)
        UserDefaults.standard.set(options.color.rawValue, forKey: Keys.color)
    }

    // MARK: - Printer

    /// iOS's list of AirPrint printers on the Wi-Fi. The extension can't see the app's printers.
    func choosePrinter() {
        let picker = UIPrinterPickerController(initiallySelectedPrinter: printer.map { UIPrinter(url: $0.url) })
        picker.delegate = self
        picker.present(animated: true) { [weak self] picker, chosen, _ in
            guard chosen, let selected = picker.selectedPrinter else { return }
            self?.remember(selected)
        }
    }

    private func remember(_ chosen: UIPrinter) {
        let saved = SavedPrinter(url: chosen.url, name: chosen.displayName)
        printer = saved
        if persists {
            UserDefaults.standard.set(saved.url.absoluteString, forKey: Keys.printerURL)
            UserDefaults.standard.set(saved.name, forKey: Keys.printerName)
        }
        checkPrinter()
    }

    private func checkPrinter() {
        guard persists else { return }
        guard let saved = printer else { readiness = .none; return }
        readiness = .checking
        let target = UIPrinter(url: saved.url)
        target.contactPrinter { [weak self] ok in
            DispatchQueue.main.async {
                // Holds the printer object until AirPrint answers, as PrinterAddresses.contact does.
                withExtendedLifetime(target) {}
                guard let self, self.printer == saved else { return }
                self.readiness = ok ? .ready : .unreachable
            }
        }
        // No answer at all: say so rather than "Checking…" for good. A late answer still counts.
        DispatchQueue.main.asyncAfter(deadline: .now() + 10) { [weak self] in
            guard let self, self.printer == saved, self.readiness == .checking else { return }
            self.readiness = .unreachable
        }
    }

    // MARK: - Printing

    func print() {
        guard let doc = document, let saved = printer, phase == .ready else { return }
        let o = jobOptions
        phase = .sending
        error = nil
        handedOff = false
        printing = Task {
            // Lets "Sending" show before the PDF is drawn.
            try? await Task.sleep(for: .milliseconds(50))
            let plan = doc.plan(options: o, selected: [], printerDuplex: false)
            let pdf = PhotoFiles.newURL(extension: "pdf")
            do {
                try await doc.writePDF(faces: plan.faces, options: o, to: pdf)
            } catch {
                // Cancelled: cancelPrint() has said so.
                guard !Task.isCancelled, self.phase == .sending else { return }
                self.phase = .ready
                self.error = "Couldn't prepare the pages: \(error.localizedDescription)"
                return
            }
            guard !Task.isCancelled, self.phase == .sending else { return }
            self.handedOff = true
            let target = Printer(id: saved.url.absoluteString, name: saved.name, url: saved.url, location: nil, model: nil,
                                 color: nil, duplex: nil, formats: [], isManual: false)
            Printing.send(pdf, title: doc.title, photos: doc.isPhotos, options: o, duplex: nil, to: target) { [weak self] ok, message in
                guard let self, self.phase == .sending else { return }
                if ok {
                    self.sent(message)
                } else {
                    self.phase = .ready
                    self.error = message
                    self.checkPrinter()
                }
            }
        }
    }

    /// The iOS print options (two-sided, page range, another printer) for this document, one copy.
    func printWithSystemOptions() {
        guard let doc = document, phase == .ready else { return }
        var o = jobOptions
        o.copies = 1
        let plan = doc.plan(options: o, selected: [], printerDuplex: false)
        let info = UIPrintInfo(dictionary: nil)
        info.jobName = doc.title
        info.outputType = Printing.outputType(photos: doc.isPhotos, options: o)
        if let printer { info.printerID = printer.url.absoluteString }
        let controller = UIPrintInteractionController.shared
        controller.printInfo = info
        guard let pdf = try? doc.pdfFile(faces: plan.faces, options: o) else {
            error = "Couldn't prepare the pages."
            return
        }
        controller.printingItem = pdf as NSURL
        controller.delegate = self
        controller.present(animated: true) { [weak self] _, completed, error in
            guard let self else { return }
            if let error {
                self.error = "The printer didn't take the job: \(error.localizedDescription)"
            } else if completed {
                self.sent("Sent to the printer. It should come out in a moment.")
            }
        }
    }

    private func sent(_ message: String) {
        phase = .sent(message)
        Task {
            try? await Task.sleep(for: .seconds(1.6))
            onClose?(true)
        }
    }

    func cancel() {
        guard phase != .sending else { return }
        onClose?(false)
    }

    /// Cancel print while sending. Before AirPrint has the job it stops cleanly; after, iOS owns
    /// the job and gives apps no way to cancel it, so the sheet says where to.
    func cancelPrint() {
        guard phase == .sending else { return }
        printing?.cancel()
        printing = nil
        phase = .cancelled(handedOff ? Printing.cannotCancel : "Nothing was sent to the printer.")
    }

    /// Back to the sheet after a cancelled print.
    func printAgain() {
        if case .cancelled = phase { phase = .ready }
    }

    /// Screenshot mode: the sheet while the job goes out.
    func installDemoSending() {
        phase = .sending
    }
}

extension ShareJob: UIPrinterPickerControllerDelegate, UIPrintInteractionControllerDelegate {
    func printerPickerControllerParentViewController(_ printerPickerController: UIPrinterPickerController) -> UIViewController? {
        parent
    }

    func printInteractionControllerParentViewController(_ printInteractionController: UIPrintInteractionController) -> UIViewController? {
        parent
    }

    func printInteractionController(_ printInteractionController: UIPrintInteractionController,
                                    choosePaper paperList: [UIPrintPaper]) -> UIPrintPaper {
        UIPrintPaper.bestPaper(forPageSize: options.paper.size, withPapersFrom: paperList)
    }
}
