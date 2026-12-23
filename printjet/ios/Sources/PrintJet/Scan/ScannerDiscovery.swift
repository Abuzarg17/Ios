import Foundation
import Network

/**
 Finds eSCL (AirScan) scanners with Bonjour: _uscans._tcp (HTTPS) and _uscan._tcp (HTTP). The TXT
 record gives the eSCL root ("rs", usually eSCL), the model ("ty") and the inputs ("is").

 Many HP printers don't advertise _uscan but still answer eSCL on the printer's own address, so
 [probe] tries https on 443, then http on 80 and 8080, at a printer's IP address.
 */
final class ScannerDiscovery {

    private struct Service {
        var txt: [String: String]
        var address: String?
    }

    private static let types = ["_uscans._tcp", "_uscan._tcp"]
    private var browsers: [NWBrowser] = []
    /// Bonjour name -> type -> what it advertised and where it is.
    private var services: [String: [String: Service]] = [:]
    private var resolving: Set<String> = []
    private let onChange: ([Scanner]) -> Void

    init(onChange: @escaping ([Scanner]) -> Void) {
        self.onChange = onChange
    }

    func start() {
        stop()
        for type in Self.types {
            let browser = NWBrowser(for: .bonjourWithTXTRecord(type: type, domain: nil), using: NWParameters())
            browser.browseResultsChangedHandler = { [weak self] results, _ in
                self?.update(type: type, results: results)
            }
            browser.stateUpdateHandler = { state in
                if case .failed(let error) = state {
                    NSLog("PrintJet: browse %@ failed: %@", type, "\(error)")
                }
            }
            browser.start(queue: .main)
            browsers.append(browser)
        }
    }

    func stop() {
        browsers.forEach { $0.cancel() }
        browsers = []
    }

    private func update(type: String, results: Set<NWBrowser.Result>) {
        var seen = Set<String>()
        for result in results {
            guard case let .service(name, _, _, _) = result.endpoint else { continue }
            seen.insert(name)
            var txt: [String: String] = [:]
            if case let .bonjour(record) = result.metadata { txt = record.dictionary }
            let known = services[name]?[type]?.address
            services[name, default: [:]][type] = Service(txt: txt, address: known)
            if known == nil { resolve(name: name, type: type, endpoint: result.endpoint) }
        }
        for name in services.keys where !seen.contains(name) { services[name]?[type] = nil }
        services = services.filter { !$0.value.isEmpty }
        publish()
    }

    /// One scanner per Bonjour name, once an address is known: HTTPS first, HTTP as the fallback.
    private func publish() {
        var list: [Scanner] = []
        for (name, byType) in services {
            var bases: [URL] = []
            var txt: [String: String] = [:]
            for type in Self.types {
                guard let service = byType[type] else { continue }
                txt.merge(service.txt) { old, _ in old }
                guard let address = service.address else { continue }
                let root = (service.txt["rs"] ?? "eSCL").trimmingCharacters(in: CharacterSet(charactersIn: "/"))
                let scheme = type == "_uscans._tcp" ? "https" : "http"
                if let url = URL(string: "\(scheme)://\(address)/\(root.isEmpty ? "eSCL" : root)") { bases.append(url) }
            }
            guard let first = bases.first else { continue }
            let title = txt["ty"]?.trimmingCharacters(in: .whitespaces).nilIfEmpty ?? name
            list.append(Scanner(id: name, name: title, base: first, alternates: Array(bases.dropFirst()),
                                inputs: txt["is"] ?? ""))
        }
        onChange(list.sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending })
    }

    /// The service's IPv4 address and port, from a TCP connection opened and closed at once.
    private func resolve(name: String, type: String, endpoint: NWEndpoint) {
        let key = "\(name)|\(type)"
        guard !resolving.contains(key) else { return }
        resolving.insert(key)
        let params = NWParameters.tcp
        if let ip = params.defaultProtocolStack.internetProtocol as? NWProtocolIP.Options { ip.version = .v4 }
        let connection = NWConnection(to: endpoint, using: params)
        var done = false
        let finish: (String?) -> Void = { [weak self] address in
            guard !done else { return }
            done = true
            connection.cancel()
            guard let self else { return }
            self.resolving.remove(key)
            if let address, self.services[name]?[type] != nil {
                self.services[name]?[type]?.address = address
                self.publish()
            }
        }
        connection.stateUpdateHandler = { state in
            switch state {
            case .ready:
                if case let .hostPort(host, port)? = connection.currentPath?.remoteEndpoint, case let .ipv4(ip) = host {
                    finish("\("\(ip)".components(separatedBy: "%")[0]):\(port.rawValue)")
                } else {
                    finish(nil)
                }
            case .failed, .cancelled:
                finish(nil)
            default:
                break
            }
        }
        connection.start(queue: .main)
        DispatchQueue.main.asyncAfter(deadline: .now() + 8) { finish(nil) }
    }

    // MARK: - eSCL on the printer's own address

    /// The printer's IP addresses (or the host typed in for it), from its print addresses.
    static func hosts(of printer: Printer) -> [String] {
        var seen = Set<String>()
        return printer.allURLs.compactMap { $0.host }
            .filter { !$0.contains("._ipp") && !$0.isEmpty }
            .filter { seen.insert($0).inserted }
    }

    /// Roots to try at [host] when the printer doesn't advertise a scanner.
    static func candidateBases(host: String) -> [URL] {
        let h = host.contains(":") && !host.hasPrefix("[") ? "[\(host)]" : host
        return ["https://\(h):443/eSCL", "http://\(h):80/eSCL", "http://\(h):8080/eSCL"].compactMap(URL.init(string:))
    }

    /// The first root at the printer's addresses that answers with eSCL capabilities. A root whose
    /// certificate changed ends the search with that error, so the scan screen can say so (and
    /// offer Forget certificate) instead of going on to plain HTTP.
    static func probe(_ printer: Printer) async -> (Scanner, Result<ESCL.Capabilities, ScanError>)? {
        for host in hosts(of: printer) {
            let bases = candidateBases(host: host)
            for (i, base) in bases.enumerated() {
                if Task.isCancelled { return nil }
                do {
                    let caps = try await ScannerClient(base: base).capabilities(timeout: 4)
                    let name = caps.makeAndModel.nilIfEmpty ?? printer.displayName
                    return (Scanner(id: "printer:\(host)", name: name, base: base), .success(caps))
                } catch ScanError.certificateChanged(let changed) {
                    let scanner = Scanner(id: "printer:\(host)", name: printer.displayName, base: base, alternates: Array(bases[(i + 1)...]))
                    return (scanner, .failure(.certificateChanged(changed)))
                } catch {
                    // Nothing at this root: try the next.
                }
            }
        }
        return nil
    }
}
