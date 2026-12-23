import Foundation

/// One ink or toner supply, from the marker-* printer attributes (RFC 3805 / PWG 5100.13).
struct PrinterMarker: Hashable {
    var name: String
    /// 0–100, or nil when the printer doesn't know (-1), can't tell (-2) or says only "some
    /// left" (-3; then [someLeft] is true).
    var level: Int?
    var someLeft = false
    /// "#RRGGBB" values; a three-colour cartridge has three.
    var colors: [String]
    /// "ink-cartridge", "toner", "ink" …
    var type: String?
    var lowLevel: Int?

    var isLow: Bool { level.map { $0 <= (lowLevel ?? 10) } ?? false }
}

/// What Get-Printer-Attributes said, as PrintJet uses it.
struct IppPrinterInfo: Hashable {
    var name: String?
    var model: String?
    /// 3 idle, 4 processing, 5 stopped.
    var state: Int?
    var reasons: [String]
    var stateMessage: String?
    var acceptingJobs: Bool?
    var formats: [String]
    var color: Bool?
    var duplex: Bool?
    var sides: [String]
    var colorModes: [String]
    var media: [String]
    var urf: [String]
    var pwgResolutions: [Int]
    var pwgTypes: [String]
    var markers: [PrinterMarker]
    /// operations-supported, as operation ids.
    var operations: [Int]
    /// printer-uuid: which physical printer answered.
    var uuid: String?

    init(_ r: IppResponse) {
        name = r.string("printer-name")
        model = r.string("printer-make-and-model")
        state = r.int("printer-state")
        reasons = r.strings("printer-state-reasons").filter { !$0.isEmpty && $0.lowercased() != "none" }
        stateMessage = r.string("printer-state-message")
        acceptingJobs = r.bool("printer-is-accepting-jobs")
        formats = r.strings("document-format-supported").map { $0.lowercased() }
        color = r.bool("color-supported")
        sides = r.strings("sides-supported")
        duplex = sides.isEmpty ? nil : sides.contains { $0.hasPrefix("two-sided") }
        colorModes = r.strings("print-color-mode-supported")
        media = r.strings("media-supported")
        urf = r.strings("urf-supported").map { $0.uppercased() }
        pwgResolutions = (r.attributes["pwg-raster-document-resolution-supported"] ?? []).compactMap {
            if case let .resolution(x, y, perInch) = $0, perInch, x == y { return x }
            return nil
        }
        pwgTypes = r.strings("pwg-raster-document-type-supported")
        operations = r.ints("operations-supported")
        uuid = r.string("printer-uuid").flatMap(Self.uuid)

        let names = r.strings("marker-names"), levels = r.ints("marker-levels")
        let colors = r.strings("marker-colors"), types = r.strings("marker-types")
        let lows = r.ints("marker-low-levels")
        markers = names.indices.map { i in
            let raw = i < levels.count ? levels[i] : -1
            return PrinterMarker(
                name: names[i],
                level: raw >= 0 ? min(raw, 100) : nil,
                someLeft: raw == -3,
                colors: i < colors.count ? Self.hexColors(colors[i]) : [],
                type: i < types.count ? types[i] : nil,
                lowLevel: i < lows.count && lows[i] >= 0 ? lows[i] : nil)
        }
        dropFalseFull(names: [name, model])
    }

    /// An ink-tank printer's "every tank is full" becomes "unknown" (InkSupply.isFalseFull).
    /// [names]: what the printer is called, its Bonjour name too when it is known.
    mutating func dropFalseFull(names: [String?]) {
        let supplies = markers.map { (level: InkSupply.Level(percent: $0.level, someLeft: $0.someLeft), type: $0.type) }
        guard InkSupply.isFalseFull(printer: names, supplies: supplies) else { return }
        for i in markers.indices where InkSupply.isInk(type: markers[i].type) { markers[i].level = nil }
    }

    /// Create-Job and Send-Document (every IPP Everywhere printer has them): the job is created
    /// first, so its job-id is known before the pages go out and Cancel can name it mid-upload.
    var createsJobs: Bool {
        operations.contains(Int(IppOperation.createJob.rawValue)) && operations.contains(Int(IppOperation.sendDocument.rawValue))
    }

    /// A printer's UUID (printer-uuid, or UUID in its Bonjour record) in one form: lower case,
    /// without "urn:uuid:". Nil for one that is no use, such as all zeros.
    static func uuid(_ text: String) -> String? {
        var id = text.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if id.hasPrefix("urn:uuid:") { id.removeFirst("urn:uuid:".count) }
        return id.contains { ($0.isLetter || $0.isNumber) && $0 != "0" } ? id : nil
    }

    /// "#00FFFF#FF00FF#FFFF00" -> three colours; "none" or anything else -> none.
    static func hexColors(_ s: String) -> [String] {
        s.split(separator: "#").map { "#" + $0 }.filter { $0.count == 7 && $0.dropFirst().allSatisfy(\.isHexDigit) }
    }

    var stateLabel: String? {
        switch state {
        case 3?: "Idle"
        case 4?: "Printing"
        case 5?: "Stopped"
        default: nil
        }
    }

    /// printer-state-reasons in words, most useful first, without the -report/-warning/-error
    /// suffixes printers add.
    var reasonLabels: [String] {
        var seen = Set<String>()
        return reasons.compactMap { Self.reasonLabel($0) }.filter { seen.insert($0).inserted }
    }

    static func reasonLabel(_ keyword: String) -> String? {
        var k = keyword.lowercased()
        for suffix in ["-report", "-warning", "-error"] where k.hasSuffix(suffix) { k.removeLast(suffix.count) }
        switch k {
        case "none": return nil
        case "media-empty", "media-needed": return "Out of paper"
        case "media-low": return "Paper low"
        case "media-jam": return "Paper jam"
        case "marker-supply-low", "toner-low", "ink-low": return "Ink low"
        case "marker-supply-empty", "toner-empty", "ink-empty": return "Out of ink"
        case "marker-waste-almost-full": return "Waste ink almost full"
        case "marker-waste-full": return "Waste ink full"
        case "door-open", "cover-open", "interlock-open": return "Cover open"
        case "input-tray-missing": return "Paper tray missing"
        case "output-area-full": return "Output tray full"
        case "offline", "shutdown": return "Offline"
        case "paused", "moving-to-paused": return "Paused"
        case "spool-area-full": return "Busy, queue full"
        case "connecting-to-device", "timed-out": return "Not connecting"
        case "cups-insecure-filter", "cups-missing-filter": return nil
        default: return k.replacingOccurrences(of: "-", with: " ").capitalizedFirst
        }
    }
}

private extension String {
    var capitalizedFirst: String { prefix(1).uppercased() + dropFirst() }
}

// MARK: - Choosing what to send

/// The form a direct job is sent in.
enum DirectFormat: String {
    case pdf = "application/pdf"
    case pwg = "image/pwg-raster"
    case urf = "image/urf"

    var label: String {
        switch self {
        case .pdf: "PDF"
        case .pwg: "PWG raster"
        case .urf: "Apple raster"
        }
    }

    /**
     The Android app's order (OutputFormat.choose): PDF as it is, else PWG raster, else Apple
     raster. Empty means the printer didn't say, and PDF is assumed. JPEG-only printers are left
     to AirPrint.
     */
    static func choose(_ formats: [String]) -> DirectFormat? {
        let f = formats.map { $0.lowercased().trimmingCharacters(in: .whitespaces) }
        if f.isEmpty || f.contains(DirectFormat.pdf.rawValue) { return .pdf }
        if f.contains(DirectFormat.pwg.rawValue) { return .pwg }
        if f.contains(DirectFormat.urf.rawValue) { return .urf }
        return nil
    }
}

/// How a raster job is drawn: resolution and colour, from what the printer says it takes.
struct RasterChoice: Equatable {
    var dpi: Int
    var color: Bool

    /// 300 dpi (the Android app's) when offered, else the nearest offered. Colour only when the
    /// job is in colour and the printer takes 24-bit sRGB.
    static func choose(format: DirectFormat, info: IppPrinterInfo?, wantColor: Bool) -> RasterChoice {
        var dpis: [Int] = []
        var colorOK = true
        if let info {
            switch format {
            case .urf:
                // e.g. ["CP1", "IS1-4-5", "MT1-2", "RS300-600", "SRGB24", "V1.4", "W8"]
                for item in info.urf where item.hasPrefix("RS") {
                    dpis += item.dropFirst(2).split(separator: "-").compactMap { Int($0) }
                }
                if !info.urf.isEmpty { colorOK = info.urf.contains("SRGB24") }
            case .pwg:
                dpis = info.pwgResolutions
                if !info.pwgTypes.isEmpty { colorOK = info.pwgTypes.contains("srgb_8") }
            case .pdf:
                break
            }
        }
        let dpi = dpis.isEmpty || dpis.contains(300) ? 300 : dpis.min { abs($0 - 300) < abs($1 - 300) }!
        return RasterChoice(dpi: dpi, color: wantColor && colorOK)
    }
}

// MARK: - Addresses

/// One place to send IPP over plain HTTP: http://host:port/path, named ipp://host:port/path.
struct IppEndpoint: Hashable, Codable {
    var httpURL: URL
    var printerURI: String

    init?(host: String, port: Int, path: String) {
        let h = host.contains(":") && !host.hasPrefix("[") ? "[\(host)]" : host
        let p = "/" + path.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        guard let url = URL(string: "http://\(h):\(port)\(p)") else { return nil }
        httpURL = url
        printerURI = "ipp://\(h):\(port)\(p)"
    }

    /// The URL to give AirPrint (UIPrinter) for the same queue.
    var ippURL: URL { URL(string: printerURI) ?? httpURL }

    /**
     The plain-IPP addresses for a printer's URLs, in order, without repeats. Like the Android
     app, a printer that advertises only IPPS is asked over plain IPP on port 631, rather than
     trusting any certificate. Bonjour service names (Name._ipps._tcp.local.) are left out:
     URLSession can't look them up, so a printer is reached directly once its IP address is known.
     */
    static func candidates(_ urls: [URL]) -> [IppEndpoint] {
        var out: [IppEndpoint] = []
        for url in urls {
            guard let scheme = url.scheme?.lowercased(), let host = url.host, !host.isEmpty,
                  !host.lowercased().contains("._tcp") else { continue }
            let path = url.path.isEmpty || url.path == "/" ? "ipp/print" : url.path
            let port: Int
            switch scheme {
            case "ipp", "http": port = url.port ?? 631
            case "ipps", "https": port = 631
            default: continue
            }
            if let e = IppEndpoint(host: host, port: port, path: path), !out.contains(e) { out.append(e) }
        }
        return out
    }

    /// The usual queue paths, tried at an address that answers HTTP but not at the given path.
    static let standardPaths = ["ipp/print", "ipp/printer", "ipp", ""]

    func withPath(_ path: String) -> IppEndpoint? {
        guard let host = httpURL.host else { return nil }
        return IppEndpoint(host: host, port: httpURL.port ?? 631, path: path)
    }
}

// MARK: - Job settings

/// The job-template attributes a direct job carries. Copies are not among them: they are already
/// pages of the job (Imposition), as for AirPrint.
struct IppJobSettings: Equatable {
    var sides: String?
    var colorMode: String?
    var media: String?
    var quality: Int?

    /// From the job's options; each is sent only when the printer lists it as supported (or
    /// doesn't say), so Validate-Job has nothing to refuse.
    init(options: PrintOptions, duplex: FlipEdge?, info: IppPrinterInfo?) {
        func allowed(_ value: String, _ list: [String]?) -> Bool { list.map { $0.isEmpty || $0.contains(value) } ?? true }
        let side: String
        switch duplex {
        case .long?: side = "two-sided-long-edge"
        case .short?: side = "two-sided-short-edge"
        case nil: side = "one-sided"
        }
        sides = allowed(side, info?.sides) ? side : nil
        if duplex == nil && info?.sides.isEmpty != false { sides = nil }
        if options.color == .grayscale, allowed("monochrome", info?.colorModes) { colorMode = "monochrome" }
        let keyword = options.paper.pwgKeyword
        media = allowed(keyword, info?.media) ? keyword : nil
        quality = options.quality == .best ? 5 : nil
    }

    init(sides: String? = nil, colorMode: String? = nil, media: String? = nil, quality: Int? = nil) {
        self.sides = sides
        self.colorMode = colorMode
        self.media = media
        self.quality = quality
    }

    var isEmpty: Bool { sides == nil && colorMode == nil && media == nil && quality == nil }

    /// Adds the job group to [request].
    func add(to request: inout IppRequest) {
        guard !isEmpty else { return }
        request.group(IppTag.jobGroup)
        if let media { request.string(IppTag.keyword, "media", media) }
        if let sides { request.string(IppTag.keyword, "sides", sides) }
        if let colorMode { request.string(IppTag.keyword, "print-color-mode", colorMode) }
        if let quality { request.integer("print-quality", Int32(quality), tag: IppTag.enumValue) }
    }
}

extension IppRequest {
    /// Print-Job or Validate-Job, in the Android app's attribute order.
    static func job(_ op: IppOperation, endpoint: IppEndpoint, format: DirectFormat, title: String,
                    settings: IppJobSettings, version: UInt16 = 0x0101) -> IppRequest {
        var r = IppRequest(op, printerURI: endpoint.printerURI, version: version)
        r.string(IppTag.name, "job-name", jobName(title))
        r.string(IppTag.mimeType, "document-format", format.rawValue)
        settings.add(to: &r)
        return r
    }

    /// The job-name PrintJet sends for [title] (also how Cancel finds the job in Get-Jobs).
    static func jobName(_ title: String) -> String {
        let name = title.trimmingCharacters(in: .whitespaces).isEmpty ? "PrintJet job" : title
        return String(name.prefix(255))
    }

    /// Create-Job (RFC 8011 §4.2.4): the job and its settings, without the document, so the
    /// printer gives its job-id before any page is sent. No document-format here: that goes
    /// with the document.
    static func createJob(_ endpoint: IppEndpoint, title: String, settings: IppJobSettings,
                          version: UInt16 = 0x0101) -> IppRequest {
        var r = IppRequest(.createJob, printerURI: endpoint.printerURI, version: version)
        r.string(IppTag.name, "job-name", jobName(title))
        settings.add(to: &r)
        return r
    }

    /// Send-Document (RFC 8011 §4.3.1): the job's one and last document follows these
    /// attributes. Written before Create-Job answers with [jobID] 0; the real id goes over
    /// [jobIDValueOffset].
    static func sendDocument(_ endpoint: IppEndpoint, jobID: Int, format: DirectFormat,
                             version: UInt16 = 0x0101) -> IppRequest {
        var r = IppRequest(.sendDocument, printerURI: endpoint.printerURI, jobID: jobID, version: version)
        r.string(IppTag.mimeType, "document-format", format.rawValue)
        r.boolean("last-document", true)
        return r
    }

    /// Cancel-Job (RFC 8011 §4.3.3), as the user who sent it.
    static func cancelJob(_ endpoint: IppEndpoint, jobID: Int, version: UInt16 = 0x0101) -> IppRequest {
        IppRequest(.cancelJob, printerURI: endpoint.printerURI, jobID: jobID, version: version)
    }

    /// Get-Jobs (RFC 8011 §4.2.6): PrintJet's jobs the printer hasn't finished, to find one whose
    /// upload was stopped before the printer named it.
    static func getJobs(_ endpoint: IppEndpoint, version: UInt16 = 0x0101) -> IppRequest {
        var r = IppRequest(.getJobs, printerURI: endpoint.printerURI, version: version)
        r.string(IppTag.keyword, "which-jobs", "not-completed")
        r.boolean("my-jobs", true)
        r.keywords("requested-attributes", ["job-id", "job-name", "job-state", "job-originating-user-name"])
        return r
    }

    static func printerAttributes(_ endpoint: IppEndpoint, version: UInt16 = 0x0101) -> IppRequest {
        var r = IppRequest(.getPrinterAttributes, printerURI: endpoint.printerURI, version: version)
        r.keywords("requested-attributes", [
            "printer-name", "printer-make-and-model", "printer-uuid", "printer-state", "printer-state-reasons",
            "printer-state-message", "printer-is-accepting-jobs", "document-format-supported",
            "color-supported", "sides-supported", "print-color-mode-supported", "media-supported",
            "urf-supported", "pwg-raster-document-resolution-supported", "pwg-raster-document-type-supported",
            "marker-names", "marker-levels", "marker-colors", "marker-types", "marker-low-levels",
            "operations-supported",
        ])
        return r
    }

    static func jobAttributes(_ endpoint: IppEndpoint, jobID: Int, version: UInt16 = 0x0101) -> IppRequest {
        var r = IppRequest(.getJobAttributes, printerURI: endpoint.printerURI, jobID: jobID, version: version)
        r.keywords("requested-attributes", ["job-state", "job-state-reasons", "job-impressions-completed",
                                            "job-media-sheets-completed"])
        return r
    }
}

extension Paper {
    /// The PWG 5101.1 media name, for the IPP "media" attribute and the PWG raster header.
    var pwgKeyword: String {
        switch self {
        case .a4: "iso_a4_210x297mm"
        case .letter: "na_letter_8.5x11in"
        case .legal: "na_legal_8.5x14in"
        case .a5: "iso_a5_148x210mm"
        case .a6: "iso_a6_105x148mm"
        case .b5: "jis_b5_182x257mm"
        case .photo4x6: "na_index-4x6_4x6in"
        case .photo5x7: "na_5x7_5x7in"
        case .photo3_5x5: "oe_photo-l_3.5x5in"
        case .photo8x10: "na_govt-letter_8x10in"
        }
    }
}

/// job-state (RFC 8011 §5.3.7) in words.
enum IppJobState {
    static func label(_ state: Int) -> String {
        switch state {
        case 3: "Waiting in the printer's queue"
        case 4: "Held by the printer"
        case 5: "Printing"
        case 6: "Stopped at the printer"
        case 7: "Cancelled at the printer"
        case 8: "The printer gave up on the job"
        case 9: "Printed"
        default: "Job state \(state)"
        }
    }

    static func isFinal(_ state: Int) -> Bool { state >= 7 }
}

extension IppResponse {
    /**
     Get-Jobs: the newest unfinished job PrintJet sent as [name] (printers may shorten names).
     A job that says it is someone else's, or has another name, is never picked; one with neither
     a name nor an owner can't be told apart, so it isn't either. Nor is job [after] (the one
     PrintJet sent before, which may still be printing the same document) or an older one.
     */
    func newestJob(named name: String, user: String = "PrintJet", after: Int? = nil) -> Int? {
        var best: Int?
        for job in jobs {
            guard let id = job["job-id"]?.first?.intValue else { continue }
            if let after, id <= after { continue }
            if let state = job["job-state"]?.first?.intValue, IppJobState.isFinal(state) { continue }
            let jobName = job["job-name"]?.first?.stringValue ?? ""
            let owner = job["job-originating-user-name"]?.first?.stringValue ?? ""
            if !owner.isEmpty, owner != user { continue }
            if jobName.isEmpty {
                if owner.isEmpty { continue }
            } else if !(jobName == name || name.hasPrefix(jobName) || jobName.hasPrefix(name)) {
                continue
            }
            if best.map({ id > $0 }) ?? true { best = id }
        }
        return best
    }
}
