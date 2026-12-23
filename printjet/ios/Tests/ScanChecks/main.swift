// Checks for the eSCL layer (Sources/PrintJet/Scan/ESCL.swift): capability and status parsing
// against HP samples, and the ScanSettings documents sent to the scanner. Then the scanner
// certificate pins (Scan/ScanPins.swift), and on a Mac the scanner client against local HTTPS
// servers (SCAN_CLIENT, set up by the script).
//   Tests/run-scan-checks.sh
import Foundation
#if canImport(FoundationXML)
import FoundationXML
#endif
#if canImport(Security)
import Security
#endif

var failures = 0
var checks = 0
func expect(_ ok: Bool, _ what: String, line: Int = #line) {
    checks += 1
    if !ok { failures += 1; print("FAIL line \(line): \(what)") }
}

let dir = CommandLine.arguments.count > 1 ? CommandLine.arguments[1] : "Tests/ScanChecks/samples"
func sample(_ name: String) -> Data {
    guard let data = FileManager.default.contents(atPath: "\(dir)/\(name)") else {
        print("FAIL: missing sample \(name)"); exit(1)
    }
    return data
}

/// Every element's text by local name (last one wins), and the order the elements came in.
final class Flatten: NSObject, XMLParserDelegate {
    var values: [String: String] = [:]
    var order: [String] = []
    var namespaces: [String: String] = [:]
    private var text = ""
    func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?,
                qualifiedName: String?, attributes: [String: String] = [:]) {
        text = ""
        order.append(elementName)
        for (k, v) in attributes where k.hasPrefix("xmlns") { namespaces[k] = v }
    }
    func parser(_ parser: XMLParser, foundCharacters string: String) { text += string }
    func parser(_ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?, qualifiedName: String?) {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if !t.isEmpty { values[elementName] = t }
        text = ""
    }
}
func flatten(_ xml: String) -> Flatten? {
    let f = Flatten()
    let p = XMLParser(data: Data(xml.utf8))
    p.delegate = f
    return p.parse() ? f : nil
}

// MARK: - Capabilities: HP OfficeJet with a two-sided feeder (eSCL 2.63)

let officejet = ESCL.parseCapabilities(sample("hp-officejet-adf-capabilities.xml"))
expect(officejet != nil, "OfficeJet capabilities parse")
if let c = officejet {
    expect(c.version == "2.63", "version, not the brightness or config elements")
    expect(c.makeAndModel == "HP OfficeJet Pro 9010 series", "make and model")
    expect(c.uuid == "1c852a4d-b800-1f08-abcd-a0481c1a2b3c", "uuid")
    expect(c.sources == [.platen, .feeder], "glass and feeder")
    expect(c.feederDuplex, "two-sided feeder")
    expect(c.platen?.colorModes == ["BlackAndWhite1", "Grayscale8", "RGB24"], "glass colour modes")
    expect(c.platen?.formats == ["application/octet-stream", "image/jpeg", "application/pdf"], "formats, Ext not repeated")
    expect(c.platen?.resolutions == [75, 100, 200, 300, 600, 1200], "glass resolutions")
    expect(c.platen?.maxWidth == 2550 && c.platen?.maxHeight == 3508, "glass size")
    // The feeder's simplex caps, not the duplex block's (which lists other values on purpose).
    expect(c.feeder?.colorModes == ["Grayscale8", "RGB24"], "feeder colours from the simplex caps")
    expect(c.feeder?.resolutions == [150, 300], "feeder resolutions from the simplex caps")
    expect(c.feeder?.formats == ["image/jpeg", "application/pdf"], "feeder formats")
    expect(c.feeder?.maxHeight == 4200, "feeder takes long pages")
    expect(c.resolutions(.platen) == [150, 300, 600] || c.resolutions(.platen) == [300, 600], "offered glass resolutions")
    expect(c.resolutions(.platen) == [300, 600], "150 is not in the glass's list, so it isn't offered")
    expect(c.resolutions(.feeder) == [150, 300], "feeder: no 600")
    expect(c.colorModes(.feeder) == [.color, .gray, .blackWhite], "feeder: black & white offered (scanned in grey)")
}

// MARK: - Capabilities: flatbed-only Smart Tank (eSCL 2.0, resolution range)

let tank = ESCL.parseCapabilities(sample("hp-smarttank-flatbed-capabilities.xml"))
expect(tank != nil, "Smart Tank capabilities parse")
if let c = tank {
    expect(c.version == "2.0", "2.0")
    expect(c.sources == [.platen], "glass only")
    expect(!c.feederDuplex, "no feeder, no duplex")
    expect(c.platen?.resolutions == [150, 300, 600], "range 75-600 offers 150, 300, 600")
    expect(c.platen?.maxHeight == 3510, "max height")
    expect(c.resolutions(.feeder) == ESCL.resolutions, "no feeder caps: defaults")
}

expect(ESCL.parseCapabilities(Data("not xml".utf8)) == nil, "garbage is nil")
expect(ESCL.parseCapabilities(Data("<html><body>404</body></html>".utf8)) == nil, "an HTML page is nil")

// MARK: - Status

if let s = ESCL.parseStatus(sample("status-adf-empty.xml")) {
    expect(s.state == "Idle", "scanner state, not the job's")
    expect(s.adfState == "ScannerAdfEmpty", "feeder state after the job list")
    expect(s.isIdle && s.feederEmpty, "idle, feeder empty")
    expect(s.problem(for: .platen) == nil, "glass can scan with the feeder empty")
    expect(s.problem(for: .feeder)?.contains("feeder is empty") == true, "feeder empty message")
} else {
    expect(false, "status parses")
}
if let s = ESCL.parseStatus(sample("status-processing.xml")) {
    expect(s.state == "Processing" && !s.isIdle, "processing")
    expect(s.problem(for: .platen)?.contains("busy") == true, "busy message")
} else {
    expect(false, "processing status parses")
}

// MARK: - ScanSettings

do {
    var s = ESCL.Settings()
    s.source = .platen; s.color = .color; s.resolution = 300; s.size = .a4
    let xml = ESCL.scanSettingsXML(s, caps: officejet)
    let f = flatten(xml)
    expect(f != nil, "settings are well-formed XML")
    if let f {
        expect(f.order.first == "scan:ScanSettings", "root element")
        expect(f.namespaces["xmlns:scan"] == ESCL.scanNS && f.namespaces["xmlns:pwg"] == ESCL.pwgNS, "namespaces")
        expect(f.values["pwg:Version"] == "2.63", "the scanner's own version")
        expect(f.values["pwg:InputSource"] == "Platen", "platen")
        expect(f.values["scan:ColorMode"] == "RGB24", "colour")
        expect(f.values["scan:Intent"] == "Photo", "colour scans use the photo intent")
        expect(f.values["scan:XResolution"] == "300" && f.values["scan:YResolution"] == "300", "300 dpi")
        expect(f.values["pwg:Width"] == "2480" && f.values["pwg:Height"] == "3508", "A4 in 300ths")
        expect(f.values["pwg:ContentRegionUnits"] == "escl:ThreeHundredthsOfInches", "units")
        expect(f.values["pwg:DocumentFormat"] == "image/jpeg", "JPEG pages")
        expect(f.values["scan:DocumentFormatExt"] == "image/jpeg", "2.63 gets DocumentFormatExt")
        expect(f.values["scan:Duplex"] == nil, "no duplex from the glass")
        // ScanRegion's children come before InputSource, as in the spec's examples.
        let region = f.order.firstIndex(of: "pwg:ScanRegions") ?? 99, input = f.order.firstIndex(of: "pwg:InputSource") ?? -1
        expect(region < input, "element order")
    }
}

do {
    var s = ESCL.Settings()
    s.source = .feeder; s.color = .blackWhite; s.resolution = 600; s.size = .letter; s.duplex = true
    let f = flatten(ESCL.scanSettingsXML(s, caps: officejet))
    expect(f?.values["pwg:InputSource"] == "Feeder", "feeder")
    expect(f?.values["scan:ColorMode"] == "Grayscale8", "B&W in grey when the feeder has no 1-bit mode")
    expect(f?.values["scan:Intent"] == "Document", "document intent")
    expect(f?.values["scan:XResolution"] == "300", "600 moved to the feeder's nearest, 300")
    expect(f?.values["pwg:Width"] == "2550" && f?.values["pwg:Height"] == "3300", "Letter")
    expect(f?.values["scan:Duplex"] == "true", "two-sided")
}

do {
    var s = ESCL.Settings()
    s.source = .platen; s.color = .blackWhite; s.resolution = 150; s.size = .a4
    let f = flatten(ESCL.scanSettingsXML(s, caps: officejet))
    expect(f?.values["scan:ColorMode"] == "BlackAndWhite1", "1-bit on the glass, which has it")
    expect(f?.values["scan:XResolution"] == "200" || f?.values["scan:XResolution"] == "100", "150 moved to a listed one")
}

do {
    var s = ESCL.Settings()
    s.source = .platen; s.color = .gray; s.resolution = 600; s.size = .a4
    let f = flatten(ESCL.scanSettingsXML(s, caps: tank))
    expect(f?.values["pwg:Version"] == "2.0", "2.0")
    expect(f?.values["scan:DocumentFormatExt"] == nil, "no DocumentFormatExt before 2.1")
    expect(f?.values["scan:ColorMode"] == "Grayscale8", "grey")
    expect(f?.values["scan:XResolution"] == "600", "600 inside the range")
    expect(f?.values["pwg:Height"] == "3508", "A4 fits under 3510")
}

do {
    // A smaller glass clips the region; no capabilities sends the request as asked.
    var narrow = ESCL.Capabilities()
    narrow.platen = ESCL.InputCaps(colorModes: ["RGB24"], formats: ["application/pdf"], resolutions: [300], maxWidth: 2400, maxHeight: 3300)
    let f = flatten(ESCL.scanSettingsXML(ESCL.Settings(source: .platen, color: .gray, resolution: 600, size: .a4, duplex: false), caps: narrow))
    expect(f?.values["pwg:Width"] == "2400" && f?.values["pwg:Height"] == "3300", "clipped to the glass")
    expect(f?.values["pwg:DocumentFormat"] == "application/pdf", "PDF when there's no JPEG")
    expect(f?.values["scan:ColorMode"] == "RGB24", "the only mode")
    expect(f?.values["scan:XResolution"] == "300", "the only resolution")
    let none = flatten(ESCL.scanSettingsXML(ESCL.Settings(source: .feeder, color: .blackWhite, resolution: 150, size: .a4, duplex: true), caps: nil))
    expect(none?.values["scan:ColorMode"] == "BlackAndWhite1" && none?.values["scan:XResolution"] == "150", "no caps: as asked")
    expect(none?.values["scan:Duplex"] == nil, "no caps: no duplex")
}

// MARK: - Helpers

expect(ESCL.versionAtLeast("2.63", 2, 1) && ESCL.versionAtLeast("2.1", 2, 1) && !ESCL.versionAtLeast("2.0", 2, 1), "versions")
expect(ESCL.versionAtLeast("3", 2, 1), "major only")
expect(ESCL.closest(150, in: [75, 100, 200, 300]) == 100 || ESCL.closest(150, in: [75, 100, 200, 300]) == 200, "closest")
let base = URL(string: "https://192.168.1.58:443/eSCL")!
expect(ESCL.jobURL(location: "/eSCL/ScanJobs/abc", base: base)?.absoluteString == "https://192.168.1.58:443/eSCL/ScanJobs/abc", "relative Location")
expect(ESCL.jobURL(location: "http://localhost:8080/eSCL/ScanJobs/abc", base: base)?.absoluteString == "https://192.168.1.58:443/eSCL/ScanJobs/abc", "absolute Location on another origin")
expect(ESCL.jobURL(location: "eSCL/ScanJobs/x", base: base)?.path == "/eSCL/ScanJobs/x", "no leading slash")
expect(ESCL.jobURL(location: "  ", base: base) == nil, "empty Location")

// MARK: - Certificate pins (ScanPins.swift)

// The SHA-256 of samples/printer-cert-a.pem and -b.pem (two self-signed printer certificates),
// as `openssl x509 -outform DER | openssl dgst -sha256` gives them.
let pinA = "92d5c92d0ef6f23c78e1f07a0bdd745017fdbbf870c204d7de573da77b0cee55"
let pinB = "8d9e1940118b9726ff50076c8b0516a353f32c64f5e7e5ce4b6b034bc8f7f86f"

// The decision on its own.
expect(ScanPins.decide(host: "192.168.1.58", seen: pinA, known: nil) == .pinAndTrust, "first use on a local host: remember and trust")
expect(ScanPins.decide(host: "192.168.1.58", seen: pinA, known: pinA) == .trust, "the remembered certificate: trusted")
expect(ScanPins.decide(host: "192.168.1.58", seen: pinB, known: pinA) == .changed, "another certificate: refused")
expect(ScanPins.decide(host: "8.8.8.8", seen: pinA, known: nil) == .notLocal, "not local: normal checks, not pinned")
expect(ScanPins.decide(host: "scanner.example.com", seen: pinA, known: pinA) == .notLocal, "not local, even with a pin")

// With the store, on a throwaway UserDefaults suite.
let pinSuite = "app.printjet.scan-checks.\(ProcessInfo.processInfo.processIdentifier)"
if let defaults = UserDefaults(suiteName: pinSuite) {
    let store = ScanPinStore(defaults: defaults)
    expect(store.check(host: "192.168.1.58", seen: pinA) == .pinAndTrust, "first use trusts")
    expect(store.pin("192.168.1.58") == pinA, "first use saves the pin")
    expect(store.check(host: "192.168.1.58", seen: pinA) == .trust, "the same certificate passes")
    expect(store.check(host: "192.168.1.58", seen: pinB) == .changed, "a changed certificate is refused")
    expect(store.pin("192.168.1.58") == pinA, "a refused certificate doesn't replace the pin")
    expect(store.check(host: "192.168.1.59", seen: pinB) == .pinAndTrust, "pins are per host")
    expect(store.check(host: "8.8.8.8", seen: pinA) == .notLocal && store.pin("8.8.8.8") == nil, "a host off the network isn't pinned")
    store.forget("192.168.1.58")
    expect(store.pin("192.168.1.58") == nil, "forget")
    expect(store.check(host: "192.168.1.58", seen: pinB) == .pinAndTrust, "after forget: first use again")
    expect(store.check(host: "192.168.1.58", seen: pinB) == .trust && store.check(host: "192.168.1.58", seen: pinA) == .changed,
           "after forget: the new certificate is the pin")
    expect(store.pin("192.168.1.59") == pinB, "forget leaves other hosts")
    // IPv6: a URL keeps the brackets, the challenge's host may not.
    expect(store.check(host: "[fd00::5]", seen: pinA) == .pinAndTrust, "IPv6 in brackets: first use")
    expect(store.check(host: "fd00::5", seen: pinA) == .trust, "the same host without brackets")
    expect(store.check(host: "FD00::5", seen: pinB) == .changed, "upper case is the same host")
    expect(store.pin("[fd00::5]") == pinA && store.pin("fd00::5") == pinA, "one pin for both spellings")
    store.forget("fd00::5")
    expect(store.pin("[fd00::5]") == nil, "forget without brackets forgets the bracketed host")
    expect(store.check(host: "[fe80::1%25en0]", seen: pinA) == .pinAndTrust && store.pin("fe80::1") == pinA, "link-local: the zone is not part of the host")
    expect(store.check(host: "HP-Smart-Tank.local.", seen: pinA) == .pinAndTrust && store.pin("hp-smart-tank.local") == pinA,
           "Bonjour names: case and the trailing dot")
    // Where the app keeps them, and still there for a new store (the next launch).
    let kept = (defaults.dictionary(forKey: "printjet-scan-pins") ?? [:]).compactMapValues { $0 as? String }
    expect(kept["192.168.1.59"] == pinB && kept["192.168.1.58"] == pinB, "UserDefaults \"printjet-scan-pins\": host -> fingerprint")
    expect(ScanPinStore(defaults: defaults).check(host: "192.168.1.59", seen: pinB) == .trust, "pins outlive the store")
    defaults.removePersistentDomain(forName: pinSuite)
} else {
    expect(false, "a UserDefaults suite for the pin store")
}

// Host keys and what counts as local (the Android app's list, and look-alikes that are not).
expect(ScanPins.key("[FD00::5]") == "fd00::5" && ScanPins.key("fe80::1%en0") == "fe80::1", "IPv6 keys")
expect(ScanPins.key("HP.local.") == "hp.local" && ScanPins.key("192.168.1.58") == "192.168.1.58", "name and IPv4 keys")
for h in ["192.168.1.20", "10.0.0.5", "172.20.1.1", "169.254.3.4", "HP1234.local", "fe80::1", "[fd00::5]",
          "fc00::1", "febf::1", "fe80::1%en0", "192.168.1.20.", "[FE80::1]"] {
    expect(ScanPins.isLocal(h), "local: \(h)")
}
for h in ["8.8.8.8", "172.32.0.1", "printjet-sable.vercel.app", "2001:db8::1", "192.168.1", "fcbarcelona.com",
          "fdic.gov", "fd::1", "fec0::1", "10.0.0.256", "010.0.0.1", "10.a.1.2", "10.0.0.1.5", "+10.0.0.1",
          "::ffff:192.168.1.20", "localhost", "127.0.0.1", ""] {
    expect(!ScanPins.isLocal(h), "not local: \(h)")
}

// MARK: - Fingerprints of real certificates (CryptoKit and Security: macOS)

#if canImport(CryptoKit) && canImport(Security)
func certificate(_ name: String) -> Data? {
    guard let pem = String(data: sample(name), encoding: .utf8) else { return nil }
    return Data(base64Encoded: pem.split(separator: "\n").filter { !$0.hasPrefix("-----") }.joined())
}
func serverTrust(_ chain: [SecCertificate]) -> SecTrust? {
    var trust: SecTrust?
    guard SecTrustCreateWithCertificates(chain as CFArray, SecPolicyCreateSSL(true, "192.168.1.58" as CFString), &trust) == errSecSuccess else { return nil }
    return trust
}
if let a = certificate("printer-cert-a.pem"), let b = certificate("printer-cert-b.pem"),
   let certA = SecCertificateCreateWithData(nil, a as CFData), let certB = SecCertificateCreateWithData(nil, b as CFData) {
    expect(ScanPins.fingerprint(der: a) == pinA && ScanPins.fingerprint(der: b) == pinB, "SHA-256 of the DER bytes, lower-case hex")
    expect(serverTrust([certA]).flatMap { ScanPins.fingerprint($0) } == pinA, "the fingerprint of a server's trust")
    expect(serverTrust([certB, certA]).flatMap { ScanPins.fingerprint($0) } == pinB, "the leaf's, not another certificate's in the chain")
} else {
    expect(false, "the sample certificates load")
}
#else
print("certificate fingerprints: skipped (no CryptoKit or Security here)")
#endif

// MARK: - The scanner client against local HTTPS servers (macOS)

#if SCAN_CLIENT
/// Runs [body] to the end, so the top-level code stays synchronous.
func runToEnd(_ body: @escaping @Sendable () async -> Void) {
    let done = DispatchSemaphore(value: 0)
    Task.detached { await body(); done.signal() }
    done.wait()
}

/// The control for the client checks: a session that accepts the test servers' certificate,
/// without ScanPins. If even that doesn't connect, this Mac can't run the checks (no route, or
/// App Transport Security in a command-line tool) and they are skipped. Test code only.
final class Control: NSObject, URLSessionDelegate, @unchecked Sendable {
    let host: String
    private let lock = NSLock()
    private var seen = false
    var reached: Bool { lock.lock(); defer { lock.unlock() }; return seen }

    init(host: String) { self.host = host }

    func urlSession(_ session: URLSession, didReceive challenge: URLAuthenticationChallenge,
                    completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        guard challenge.protectionSpace.authenticationMethod == NSURLAuthenticationMethodServerTrust,
              ScanPins.key(challenge.protectionSpace.host) == ScanPins.key(host),
              let trust = challenge.protectionSpace.serverTrust else {
            completionHandler(.performDefaultHandling, nil)
            return
        }
        lock.lock(); seen = true; lock.unlock()
        completionHandler(.useCredential, URLCredential(trust: trust))
    }
}

/// ScannerClient against HTTPS servers on [host] (this Mac's private address), answering
/// ScannerCapabilities with the Smart Tank sample: certificate a on [port], [port]+1 and [port]+2,
/// certificate b on [port]+3 and, for the control, [port]+4. One scanner whose certificate
/// changes; no port is asked again after a connection to it was let through, so no TLS session
/// can be resumed past a check.
func checkClient(host: String, port: Int, defaults: UserDefaults) {
    @Sendable func server(_ offset: Int, at address: String? = nil) -> URL {
        URL(string: "https://\(address ?? host):\(port + offset)/eSCL")!
    }
    let pins = ScanPinStore(defaults: defaults)
    runToEnd {
        let control = Control(host: host)
        let session = URLSession(configuration: .ephemeral, delegate: control, delegateQueue: nil)
        var request = URLRequest(url: server(4).appendingPathComponent("ScannerCapabilities"))
        request.timeoutInterval = 10
        let answer = try? await session.data(for: request)
        session.invalidateAndCancel()
        guard control.reached, (answer?.1 as? HTTPURLResponse)?.statusCode == 200 else {
            print("scanner client over HTTPS: skipped (the test server at \(host) \(control.reached ? "was refused even when accepted" : "can't be reached"))")
            return
        }

        func capabilities(_ base: URL) async -> Result<ESCL.Capabilities, ScanError> {
            do { return .success(try await ScannerClient(base: base, pins: pins).capabilities(timeout: 10)) }
            catch { return .failure(error as? ScanError ?? .unreachable) }
        }
        /// "ok", or the error's case, to compare.
        func outcome(_ result: Result<ESCL.Capabilities, ScanError>) -> String {
            switch result {
            case .success: return "ok"
            case .failure(.certificateChanged): return "certificateChanged"
            case .failure(.unreachable): return "unreachable"
            case .failure(let error): return "\(error)"
            }
        }
        let first = await capabilities(server(0))
        expect(outcome(first) == "ok", "client: first connection to a local scanner (\(first))")
        if case .success(let caps) = first { expect(caps.makeAndModel.contains("Smart Tank"), "client: capabilities over HTTPS") }
        expect(pins.pin(host) != nil, "client: the first certificate is remembered")
        let again = await capabilities(server(1))
        expect(outcome(again) == "ok", "client: the same certificate (on another port) is trusted (\(again))")
        let other = await capabilities(server(3))
        expect(outcome(other) == "certificateChanged", "client: another certificate on the same host is refused (\(other))")
        if case .failure(.certificateChanged(let refused)) = other { expect(refused == ScanPins.key(host), "client: the refused host is named") }
        pins.forget(host)
        let renewed = await capabilities(server(3))
        expect(outcome(renewed) == "ok", "client: after forget, the new certificate connects (\(renewed))")
        let old = await capabilities(server(2))
        expect(outcome(old) == "certificateChanged", "client: after forget, the old one is refused (\(old))")
        let offNetwork = await capabilities(server(0, at: "127.0.0.1"))
        expect(outcome(offNetwork) == "unreachable", "client: a self-signed certificate off the local network is refused (\(offNetwork))")
        expect(pins.pin("127.0.0.1") == nil, "client: nothing pinned for a host that isn't local")
        print("scanner client over HTTPS: checked against \(host)")
    }
}

let env = ProcessInfo.processInfo.environment
if let host = env["PJ_TLS_HOST"], let port = env["PJ_TLS_PORT"].flatMap({ Int($0) }) {
    let suite = pinSuite + ".client"
    if let defaults = UserDefaults(suiteName: suite) {
        checkClient(host: host, port: port, defaults: defaults)
        defaults.removePersistentDomain(forName: suite)
    } else {
        expect(false, "client: a UserDefaults suite")
    }
} else {
    print("scanner client over HTTPS: skipped (no test servers)")
}
#endif

print("\(checks - failures)/\(checks) scan checks passed")
exit(failures == 0 ? 0 : 1)
