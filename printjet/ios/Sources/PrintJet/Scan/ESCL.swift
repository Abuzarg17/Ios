import Foundation
#if canImport(FoundationXML)
import FoundationXML
#endif

/**
 eSCL (AirScan), the scan protocol of Mopria and Apple's AirScan: plain HTTP(S) with XML.

   GET  /eSCL/ScannerCapabilities  what the scanner can do (sources, colours, resolutions, formats)
   GET  /eSCL/ScannerStatus        Idle / Processing, and whether the feeder has paper
   POST /eSCL/ScanJobs             a ScanSettings document; 201 with the job in Location
   GET  <job>/NextDocument         one page (or document) at a time, 404 when there are no more
   DELETE <job>                    cancels

 This file is Foundation only (no UIKit), so its parsing and the settings builder are checked
 with plain swiftc: Tests/run-scan-checks.sh.
 */
enum ESCL {

    static let scanNS = "http://schemas.hp.com/imaging/escl/2011/05/03"
    static let pwgNS = "http://www.pwg.org/schemas/2010/12/sm"

    // MARK: - Settings the user picks

    enum Source: String, CaseIterable, Identifiable, Codable {
        case platen, feeder
        var id: String { rawValue }
        var label: String { self == .platen ? "Glass" : "Feeder" }
        var detail: String { self == .platen ? "One page on the scanner glass" : "A stack in the document feeder" }
        /// The pwg:InputSource value.
        var wire: String { self == .platen ? "Platen" : "Feeder" }
    }

    enum ColorMode: String, CaseIterable, Identifiable, Codable {
        case color, gray, blackWhite
        var id: String { rawValue }
        var label: String {
            switch self {
            case .color: "Colour"
            case .gray: "Grey"
            case .blackWhite: "Black & white"
            }
        }
        var wire: String {
            switch self {
            case .color: "RGB24"
            case .gray: "Grayscale8"
            case .blackWhite: "BlackAndWhite1"
            }
        }
        /// The scan:Intent that goes with it: the scanner tunes its processing to it.
        var intent: String { self == .color ? "Photo" : "Document" }
    }

    enum Format: String, CaseIterable, Identifiable, Codable {
        case pdf, jpeg
        var id: String { rawValue }
        var label: String { self == .pdf ? "PDF" : "JPEG" }
        var mime: String { self == .pdf ? "application/pdf" : "image/jpeg" }
    }

    enum Size: String, CaseIterable, Identifiable, Codable {
        case a4, letter
        var id: String { rawValue }
        var label: String { self == .a4 ? "A4" : "Letter" }
        /// Width and height in 300ths of an inch, eSCL's unit.
        var region: (width: Int, height: Int) {
            switch self {
            // 210 × 297 mm.
            case .a4: (2480, 3508)
            // 8.5 × 11 in.
            case .letter: (2550, 3300)
            }
        }
        static var localDefault: Size {
            let region = Locale.current.region?.identifier ?? "US"
            return ["US", "CA", "MX", "PH", "CL", "CO", "VE"].contains(region) ? .letter : .a4
        }
    }

    static let resolutions = [150, 300, 600]

    // MARK: - Capabilities

    /// What one input (the glass, or the feeder) offers.
    struct InputCaps: Equatable {
        var colorModes: [String] = []
        var formats: [String] = []
        var resolutions: [Int] = []
        /// In 300ths of an inch; 0 when the scanner didn't say.
        var maxWidth = 0
        var maxHeight = 0

        var isEmpty: Bool { colorModes.isEmpty && formats.isEmpty && resolutions.isEmpty && maxWidth == 0 }
    }

    struct Capabilities: Equatable {
        var version = ""
        var makeAndModel = ""
        var uuid = ""
        var platen: InputCaps?
        var feeder: InputCaps?
        var feederDuplex = false

        var sources: [Source] {
            var list: [Source] = []
            if platen != nil { list.append(.platen) }
            if feeder != nil { list.append(.feeder) }
            return list
        }

        func caps(_ source: Source) -> InputCaps? { source == .platen ? platen : feeder }

        /// Resolutions from 150/300/600 the source accepts (all three when it didn't list any).
        func resolutions(_ source: Source) -> [Int] {
            guard let list = caps(source)?.resolutions, !list.isEmpty else { return ESCL.resolutions }
            let offered = ESCL.resolutions.filter(list.contains)
            return offered.isEmpty ? [ESCL.closest(300, in: list)] : offered
        }

        func colorModes(_ source: Source) -> [ColorMode] {
            guard let list = caps(source)?.colorModes, !list.isEmpty else { return ColorMode.allCases }
            // Black & white is always offered: it falls back to grey when the scanner has no 1-bit mode.
            return ColorMode.allCases.filter { list.contains($0.wire) || $0 == .blackWhite }
        }
    }

    /// The nearest of [values] to [target].
    static func closest(_ target: Int, in values: [Int]) -> Int {
        values.min { abs($0 - target) < abs($1 - target) } ?? target
    }

    static func parseCapabilities(_ data: Data) -> Capabilities? {
        let collector = CapabilitiesCollector()
        guard collector.run(data) else { return nil }
        var caps = collector.caps
        if caps.platen?.isEmpty == true { caps.platen = nil }
        if caps.feeder?.isEmpty == true { caps.feeder = nil }
        return caps.platen == nil && caps.feeder == nil && caps.makeAndModel.isEmpty && caps.version.isEmpty ? nil : caps
    }

    // MARK: - Status

    struct Status: Equatable {
        /// Idle, Processing, Testing, Stopped or Down.
        var state = ""
        /// ScannerAdfLoaded, ScannerAdfEmpty, ScannerAdfJam, ScannerAdfHatchOpen… ("" when not reported).
        var adfState = ""

        var isIdle: Bool { state.isEmpty || state == "Idle" }
        var feederEmpty: Bool { adfState == "ScannerAdfEmpty" }

        /// Why the scanner can't take a job now, in words; nil when it can.
        func problem(for source: Source) -> String? {
            switch state {
            case "Processing", "Testing": return "The scanner is busy. Try again in a moment."
            case "Stopped", "Down": return "The scanner is stopped. Check the printer's screen."
            default: break
            }
            guard source == .feeder else { return nil }
            switch adfState {
            case "ScannerAdfEmpty": return "The feeder is empty. Put the pages in face up and try again."
            case "ScannerAdfJam": return "Paper is jammed in the feeder."
            case "ScannerAdfHatchOpen": return "The feeder cover is open."
            case "ScannerAdfMispick": return "The feeder didn't pick up the page. Straighten the stack and try again."
            default: return nil
            }
        }
    }

    static func parseStatus(_ data: Data) -> Status? {
        let collector = TextCollector(wanted: ["State", "AdfState"], stopAt: "Jobs")
        guard collector.run(data), !collector.found.isEmpty else { return nil }
        return Status(state: collector.found["State"] ?? "", adfState: collector.found["AdfState"] ?? "")
    }

    // MARK: - Scan settings

    struct Settings: Equatable {
        var source = Source.platen
        var color = ColorMode.color
        var resolution = 300
        var size = Size.localDefault
        /// Both sides of each sheet from the feeder, when it can.
        var duplex = false
    }

    /**
     The ScanSettings document for [settings], fitted to [caps]: the region is clipped to the
     source's largest, the resolution moved to one it lists, and the colour mode to one it has.
     The scanner is always asked for JPEG pages (the app builds the PDF), or for PDF when it
     offers no JPEG.
     */
    static func scanSettingsXML(_ settings: Settings, caps: Capabilities?) -> String {
        let input = caps?.caps(settings.source)
        var (width, height) = settings.size.region
        if let input, input.maxWidth > 0 { width = min(width, input.maxWidth) }
        if let input, input.maxHeight > 0 { height = min(height, input.maxHeight) }
        var resolution = settings.resolution
        if let list = input?.resolutions, !list.isEmpty, !list.contains(resolution) {
            resolution = closest(resolution, in: list)
        }
        let mode = wireColorMode(settings.color, input: input)
        let format = requestFormat(input)
        let version = caps?.version.isEmpty == false ? caps!.version : "2.0"
        let duplex = settings.source == .feeder && settings.duplex && caps?.feederDuplex == true

        var xml = """
        <?xml version="1.0" encoding="UTF-8"?>
        <scan:ScanSettings xmlns:scan="\(scanNS)" xmlns:pwg="\(pwgNS)">
          <pwg:Version>\(escape(version))</pwg:Version>
          <scan:Intent>\(settings.color.intent)</scan:Intent>
          <pwg:ScanRegions>
            <pwg:ScanRegion>
              <pwg:ContentRegionUnits>escl:ThreeHundredthsOfInches</pwg:ContentRegionUnits>
              <pwg:Width>\(width)</pwg:Width>
              <pwg:Height>\(height)</pwg:Height>
              <pwg:XOffset>0</pwg:XOffset>
              <pwg:YOffset>0</pwg:YOffset>
            </pwg:ScanRegion>
          </pwg:ScanRegions>
          <pwg:InputSource>\(settings.source.wire)</pwg:InputSource>
          <pwg:DocumentFormat>\(format)</pwg:DocumentFormat>

        """
        // DocumentFormatExt arrived in eSCL 2.1; older scanners reject elements they don't know.
        if versionAtLeast(version, 2, 1) {
            xml += "  <scan:DocumentFormatExt>\(format)</scan:DocumentFormatExt>\n"
        }
        if duplex { xml += "  <scan:Duplex>true</scan:Duplex>\n" }
        xml += """
          <scan:ColorMode>\(mode)</scan:ColorMode>
          <scan:XResolution>\(resolution)</scan:XResolution>
          <scan:YResolution>\(resolution)</scan:YResolution>
        </scan:ScanSettings>

        """
        return xml
    }

    /// The colour mode to ask for: black & white needs a 1-bit mode, else it is scanned in grey.
    static func wireColorMode(_ color: ColorMode, input: InputCaps?) -> String {
        guard let modes = input?.colorModes, !modes.isEmpty else { return color.wire }
        if modes.contains(color.wire) { return color.wire }
        switch color {
        case .blackWhite, .gray: return modes.contains("Grayscale8") ? "Grayscale8" : modes[0]
        case .color: return modes.contains("RGB24") ? "RGB24" : modes[0]
        }
    }

    /// JPEG when the source lists it (or lists nothing), else PDF, else the first it lists.
    static func requestFormat(_ input: InputCaps?) -> String {
        guard let formats = input?.formats, !formats.isEmpty else { return "image/jpeg" }
        if formats.contains("image/jpeg") { return "image/jpeg" }
        if formats.contains("application/pdf") { return "application/pdf" }
        return formats[0]
    }

    static func versionAtLeast(_ version: String, _ major: Int, _ minor: Int) -> Bool {
        let parts = version.split(separator: ".").map { Int($0) ?? 0 }
        let a = parts.first ?? 0, b = parts.count > 1 ? parts[1] : 0
        return a > major || (a == major && b >= minor)
    }

    static func escape(_ s: String) -> String {
        s.replacingOccurrences(of: "&", with: "&amp;").replacingOccurrences(of: "<", with: "&lt;")
            .replacingOccurrences(of: ">", with: "&gt;")
    }

    /// The job's NextDocument address from the POST's Location header, on the scanner's own
    /// origin: some scanners answer with an absolute URL naming another host or port (or
    /// "localhost"), which the phone can't reach.
    static func jobURL(location: String, base: URL) -> URL? {
        let trimmed = location.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        let path: String
        if let absolute = URL(string: trimmed), absolute.scheme != nil {
            path = absolute.path
        } else {
            path = trimmed.hasPrefix("/") ? trimmed : "/" + trimmed
        }
        guard var parts = URLComponents(url: base, resolvingAgainstBaseURL: false) else { return nil }
        parts.path = path
        parts.query = nil
        return parts.url
    }
}

// MARK: - XML

/// Element names without their namespace prefix: "scan:ColorMode" -> "ColorMode".
private func local(_ name: String) -> String {
    if let i = name.lastIndex(of: ":") { return String(name[name.index(after: i)...]) }
    return name
}

/// Reads ScannerCapabilities. Namespace prefixes vary between makers, so elements are matched by
/// their local names and where they sit (under Platen or Adf).
private final class CapabilitiesCollector: NSObject, XMLParserDelegate {
    var caps = ESCL.Capabilities()
    private var path: [String] = []
    private var text = ""
    private var x = 0, y = 0

    func run(_ data: Data) -> Bool {
        let parser = XMLParser(data: data)
        parser.delegate = self
        return parser.parse()
    }

    private var source: ESCL.Source? {
        if path.contains("Platen") { return .platen }
        if path.contains("Adf") { return .feeder }
        return nil
    }

    private func edit(_ change: (inout ESCL.InputCaps) -> Void) {
        switch source {
        case .platen?:
            var c = caps.platen ?? ESCL.InputCaps()
            change(&c)
            caps.platen = c
        case .feeder?:
            var c = caps.feeder ?? ESCL.InputCaps()
            change(&c)
            caps.feeder = c
        case nil:
            break
        }
    }

    func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?,
                qualifiedName: String?, attributes: [String: String] = [:]) {
        let name = local(elementName)
        path.append(name)
        text = ""
        switch name {
        case "Platen": if caps.platen == nil { caps.platen = ESCL.InputCaps() }
        case "Adf": if caps.feeder == nil { caps.feeder = ESCL.InputCaps() }
        case "AdfDuplexInputCaps": caps.feederDuplex = true
        case "DiscreteResolution": x = 0; y = 0
        default: break
        }
    }

    func parser(_ parser: XMLParser, foundCharacters string: String) { text += string }

    func parser(_ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?, qualifiedName: String?) {
        let name = local(elementName)
        let value = text.trimmingCharacters(in: .whitespacesAndNewlines)
        // Only values in the simplex caps (or the platen's) describe a source; the duplex block
        // repeats them.
        let inDuplex = path.contains("AdfDuplexInputCaps")
        switch name {
        case "Version" where path.count == 2: caps.version = value
        case "MakeAndModel" where path.count == 2: caps.makeAndModel = value
        case "UUID" where path.count == 2: caps.uuid = value
        case "AdfOption" where value == "Duplex": caps.feederDuplex = true
        case "ColorMode" where !inDuplex:
            edit { if !$0.colorModes.contains(value) { $0.colorModes.append(value) } }
        case "DocumentFormat", "DocumentFormatExt":
            if !inDuplex { edit { if !$0.formats.contains(value) { $0.formats.append(value) } } }
        case "XResolution" where path.contains("DiscreteResolution"): x = Int(value) ?? 0
        case "YResolution" where path.contains("DiscreteResolution"): y = Int(value) ?? 0
        case "DiscreteResolution" where !inDuplex:
            let r = x > 0 ? x : y
            if r > 0 { edit { if !$0.resolutions.contains(r) { $0.resolutions.append(r) } } }
        case "Max" where path.contains("XResolutionRange") && !inDuplex:
            // A range: offer the usual steps inside it.
            if let max = Int(value) {
                edit { caps in
                    for r in ESCL.resolutions where r <= max && !caps.resolutions.contains(r) { caps.resolutions.append(r) }
                }
            }
        case "MaxWidth" where !inDuplex: if let v = Int(value) { edit { $0.maxWidth = max($0.maxWidth, v) } }
        case "MaxHeight" where !inDuplex: if let v = Int(value) { edit { $0.maxHeight = max($0.maxHeight, v) } }
        default: break
        }
        path.removeLast()
        text = ""
    }
}

/// The text of the first element with each of [wanted] local names, ignoring everything under
/// [stopAt] (a ScannerStatus job list repeats State for each job).
private final class TextCollector: NSObject, XMLParserDelegate {
    let wanted: Set<String>
    let stopAt: String
    var found: [String: String] = [:]
    private var path: [String] = []
    private var text = ""

    init(wanted: Set<String>, stopAt: String) {
        self.wanted = wanted
        self.stopAt = stopAt
    }

    func run(_ data: Data) -> Bool {
        let parser = XMLParser(data: data)
        parser.delegate = self
        return parser.parse()
    }

    func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?,
                qualifiedName: String?, attributes: [String: String] = [:]) {
        path.append(local(elementName))
        text = ""
    }

    func parser(_ parser: XMLParser, foundCharacters string: String) { text += string }

    func parser(_ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?, qualifiedName: String?) {
        let name = local(elementName)
        if wanted.contains(name), found[name] == nil, !path.contains(stopAt) {
            found[name] = text.trimmingCharacters(in: .whitespacesAndNewlines)
        }
        path.removeLast()
        text = ""
    }
}
