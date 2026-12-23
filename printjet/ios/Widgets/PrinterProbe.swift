import Foundation
import Network

/*
 How the widgets learn about the printer without the app. With a free Apple ID there is no App
 Group, so the extension can't read PrintJet's chosen printer or job history. Instead it asks the
 printer itself, the way the app finds it:

 1. Bonjour: browse `_ipp._tcp` and `_ipps._tcp` for about two seconds (the printer the widget is
    set to, else the first one found). An IP address typed into the widget's settings skips this.
 2. IPP Get-Printer-Attributes: state, its reasons, and the marker (ink) names, levels and colours.
    Always plain IPP: a printer that offers only IPPS is asked on port 631 (plainIPP).
 3. IPP Get-Jobs: the job printing or waiting, else the last finished one. The printer's own list,
    so jobs from other phones and computers count too.

 App extensions share the app's Local Network permission (Apple TN3179), so this works once
 PrintJet has been allowed; until then Bonjour reports PolicyDenied and the widget says so.
 Everything runs on one Network.framework queue and gives up after a few seconds: widgets get
 little time to build a timeline.
 */
enum PrinterProbe {

    /// Where to reach a printer: a Bonjour service, or an address typed into the widget.
    struct Target {
        var name: String
        var endpoint: NWEndpoint
        var tls: Bool
        /// The IPP resource path, from the TXT record's `rp` ("ipp/print").
        var path: String
    }

    enum Failure: Error { case noAccess, notFound, timeout, bad }

    // MARK: - Finding the printer

    /// Printers on this Wi-Fi, IPP before IPPS, one entry per name.
    static func browse(seconds: Double = 2.0) async throws -> [Target] {
        try await withCheckedThrowingContinuation { done in
            let queue = DispatchQueue(label: "printjet.widget.browse")
            var found: [String: Target] = [:]
            var finished = false
            var browsers: [NWBrowser] = []

            func finish(_ result: Result<[Target], Error>) {
                guard !finished else { return }
                finished = true
                browsers.forEach { $0.cancel() }
                done.resume(with: result)
            }

            for (type, tls) in [("_ipp._tcp", false), ("_ipps._tcp", true)] {
                let browser = NWBrowser(for: .bonjourWithTXTRecord(type: type, domain: nil), using: .tcp)
                browser.stateUpdateHandler = { state in
                    if case let .waiting(error) = state, Self.isPolicyDenied(error) { finish(.failure(Failure.noAccess)) }
                    if case let .failed(error) = state, Self.isPolicyDenied(error) { finish(.failure(Failure.noAccess)) }
                }
                browser.browseResultsChangedHandler = { results, _ in
                    for result in results {
                        guard case let .service(name, _, _, _) = result.endpoint else { continue }
                        var path = "ipp/print"
                        if case let .bonjour(txt) = result.metadata, let rp = txt["rp"], !rp.isEmpty { path = rp }
                        // Plain IPP wins: an IPPS-only printer is asked on its port 631 (plainIPP).
                        if let have = found[name], !have.tls { continue }
                        found[name] = Target(name: name, endpoint: result.endpoint, tls: tls, path: path)
                    }
                }
                browsers.append(browser)
                browser.start(queue: queue)
            }
            queue.asyncAfter(deadline: .now() + seconds) {
                finish(.success(found.values.sorted { $0.name < $1.name }))
            }
        }
    }

    /// A printer at an address typed into the widget's settings ("192.168.1.58" or
    /// "192.168.1.58:631").
    static func target(address: String) -> Target? {
        let trimmed = address.trimmingCharacters(in: .whitespaces)
        guard !trimmed.isEmpty else { return nil }
        var host = trimmed, port: UInt16 = 631
        if let colon = trimmed.lastIndex(of: ":"), !trimmed.contains("::"),
           let p = UInt16(trimmed[trimmed.index(after: colon)...]) {
            host = String(trimmed[..<colon])
            port = p
        }
        guard let nwPort = NWEndpoint.Port(rawValue: port) else { return nil }
        return Target(name: host, endpoint: .hostPort(host: NWEndpoint.Host(host), port: nwPort), tls: false, path: "ipp/print")
    }

    private static func isPolicyDenied(_ error: NWError) -> Bool {
        // kDNSServiceErr_PolicyDenied: the user hasn't allowed Local Network.
        if case let .dns(code) = error { return code == -65570 }
        return false
    }

    // MARK: - Asking it

    /// The printer's state, ink and jobs. Throws when it doesn't answer.
    static func snapshot(of found: Target, displayName: String) async throws -> PrinterSnapshot {
        let target = try await plainIPP(found)
        let attrs = try await ipp(target, operation: 0x000B, attributes: [
            .keyword("requested-attributes", [
                "printer-state", "printer-state-reasons", "printer-state-message", "printer-info",
                "printer-make-and-model", "marker-names", "marker-levels", "marker-colors", "marker-low-levels",
                "marker-types",
            ]),
        ])
        guard let printer = attrs.first(where: { $0.tag == 0x04 })?.values else { throw Failure.bad }

        var snap = PrinterSnapshot(printer: displayName, status: .ready, updated: Date())
        let state = printer["printer-state"]?.first?.int ?? 3
        let reasons = (printer["printer-state-reasons"] ?? []).compactMap(\.string)
        snap.status = state == 4 ? .printing : state == 5 ? .stopped : .ready
        if let problem = reasons.lazy.compactMap(reasonWords).first {
            snap.message = problem
            if reasons.contains(where: { $0.hasSuffix("-error") || $0.hasPrefix("media-empty") || $0.hasPrefix("media-jam") || $0.hasPrefix("door-open") || $0.hasPrefix("cover-open") }) {
                snap.status = .stopped
            }
        } else if snap.status == .stopped {
            if let words = printer["printer-state-message"]?.first?.string, !words.isEmpty { snap.message = words }
        }

        let names = (printer["marker-names"] ?? []).compactMap(\.string)
        let levels = (printer["marker-levels"] ?? []).compactMap(\.int)
        let colors = (printer["marker-colors"] ?? []).compactMap(\.string)
        let lows = (printer["marker-low-levels"] ?? []).compactMap(\.int)
        let types = (printer["marker-types"] ?? []).compactMap(\.string)
        // Ink and toner, named as in the app; waste boxes left out. Negative levels mean
        // "unknown" or "some left" (RFC 3805): kept, and drawn without an amount (InkUnknownBar).
        for ink in InkSupply.widgetSupplies(printer: [displayName] + ["printer-make-and-model", "printer-info"].map { printer[$0]?.first?.string },
                                                  names: names, levels: levels, colors: colors, types: types, lows: lows) {
            snap.inks.append(.init(name: ink.name, level: ink.level, color: ink.color, isLow: ink.isLow,
                                   toner: ink.kind == .toner ? true : nil))
        }

        if case let (found, processing)? = try? await job(of: target) {
            snap.job = found
            // A job the printer is working on, though its state hasn't caught up.
            if processing, snap.status == .ready { snap.status = .printing }
        }
        return snap
    }

    /// The job printing or waiting, else the newest finished one; and whether the printer is
    /// working on it (job-state 5, processing) rather than holding or queueing it.
    private static func job(of target: Target) async throws -> (PrinterSnapshot.Job, Bool)? {
        let wanted: [String] = ["job-id", "job-name", "job-state", "date-time-at-completed"]
        let active = try await ipp(target, operation: 0x000A, attributes: [
            .keyword("which-jobs", ["not-completed"]), .integer("limit", 5), .keyword("requested-attributes", wanted),
        ])
        if let job = jobs(active).min(by: { $0.id < $1.id }) {
            return (.init(name: job.name, active: true, ok: true, finished: nil), job.state == 5)
        }
        let done = try await ipp(target, operation: 0x000A, attributes: [
            .keyword("which-jobs", ["completed"]), .integer("limit", 10), .keyword("requested-attributes", wanted),
        ])
        guard let last = jobs(done).max(by: { $0.id < $1.id }) else { return nil }
        // 9 completed; 7 canceled and 8 aborted.
        return (.init(name: last.name, active: false, ok: last.state == 9, finished: last.date), false)
    }

    private static func jobs(_ groups: [IPP.Group]) -> [(id: Int, name: String, state: Int, date: Date?)] {
        groups.filter { $0.tag == 0x02 }.compactMap { g in
            guard let id = g.values["job-id"]?.first?.int else { return nil }
            let name = g.values["job-name"]?.first?.string ?? "Print job"
            return (id, name.isEmpty ? "Print job" : name, g.values["job-state"]?.first?.int ?? 0, g.values["date-time-at-completed"]?.first?.date)
        }
    }

    /// Plain words for the printer-state-reasons that stop or slow a job; nil for "none" and
    /// reasons that only matter to a technician.
    private static func reasonWords(_ reason: String) -> String? {
        let base = reason.replacingOccurrences(of: "-error", with: "")
            .replacingOccurrences(of: "-warning", with: "")
            .replacingOccurrences(of: "-report", with: "")
        switch base {
        case "media-empty", "media-needed": return "Out of paper"
        case "media-jam": return "Paper jam"
        case "media-low": return "Paper low"
        case "door-open", "cover-open": return "Cover open"
        case "marker-supply-empty", "toner-empty": return "Out of ink"
        case "input-tray-missing": return "Tray missing"
        case "offline": return "Offline"
        case "paused": return "Paused"
        default: return nil
        }
    }

    // MARK: - IPP over HTTP

    /**
     Where to ask [target] over plain IPP. A printer that advertises only IPPS is asked at the same
     address on port 631, as the app does (IppEndpoint.candidates): printers' certificates are
     self-signed, and PrintJet never trusts every certificate (HANDBOOK §8). Its service is opened
     over TCP once, only to learn that address.
     */
    static func plainIPP(_ target: Target) async throws -> Target {
        guard target.tls else { return target }
        let host: NWEndpoint.Host = try await withCheckedThrowingContinuation { done in
            let queue = DispatchQueue(label: "printjet.widget.resolve")
            let connection = NWConnection(to: target.endpoint, using: .tcp)
            var finished = false
            func finish(_ result: Result<NWEndpoint.Host, Error>) {
                guard !finished else { return }
                finished = true
                connection.stateUpdateHandler = nil
                connection.cancel()
                done.resume(with: result)
            }
            connection.stateUpdateHandler = { state in
                switch state {
                case .ready:
                    if case let .hostPort(host, _)? = connection.currentPath?.remoteEndpoint {
                        finish(.success(host))
                    } else {
                        finish(.failure(Failure.bad))
                    }
                case .failed, .cancelled:
                    finish(.failure(Failure.bad))
                case let .waiting(error):
                    if case .posix = error { finish(.failure(Failure.bad)) }
                default:
                    break
                }
            }
            connection.start(queue: queue)
            queue.asyncAfter(deadline: .now() + 3) { finish(.failure(Failure.timeout)) }
        }
        return Target(name: target.name, endpoint: .hostPort(host: host, port: 631), tls: false, path: target.path)
    }

    /// Sends one IPP request over plain HTTP (see plainIPP) and returns its attribute groups.
    static func ipp(_ target: Target, operation: UInt16, attributes: [IPP.Attribute], timeout: Double = 4) async throws -> [IPP.Group] {
        let connection = NWConnection(to: target.endpoint, using: .tcp)
        let http = HTTPExchange(connection: connection, timeout: timeout)
        return try await http.run { host in
            let uri = "ipp://\(host)/\(target.path)"
            let body = IPP.request(operation: operation, printerURI: uri, attributes: attributes)
            var head = "POST /\(target.path) HTTP/1.1\r\n"
            head += "Host: \(host)\r\n"
            head += "Content-Type: application/ipp\r\n"
            head += "Content-Length: \(body.count)\r\n"
            head += "Connection: close\r\n\r\n"
            return Data(head.utf8) + body
        } parse: { body in
            try IPP.parse(body)
        }
    }

}

/// One HTTP request and response over an NWConnection, with a deadline. HTTP by hand because a
/// Bonjour service is an NWEndpoint, which URLSession can't open.
private final class HTTPExchange {
    let connection: NWConnection
    let timeout: Double
    private let queue = DispatchQueue(label: "printjet.widget.http")
    private var received = Data()
    private var finished = false

    init(connection: NWConnection, timeout: Double) {
        self.connection = connection
        self.timeout = timeout
    }

    func run<T>(request: @escaping (_ host: String) -> Data, parse: @escaping (Data) throws -> T) async throws -> T {
        try await withCheckedThrowingContinuation { (done: CheckedContinuation<T, Error>) in
            func finish(_ result: Result<T, Error>) {
                guard !finished else { return }
                finished = true
                connection.stateUpdateHandler = nil
                connection.cancel()
                done.resume(with: result)
            }

            func receive() {
                connection.receive(minimumIncompleteLength: 1, maximumLength: 64 * 1024) { [self] data, _, complete, error in
                    if let data { received.append(data) }
                    if let body = Self.body(of: received, complete: complete || error != nil) {
                        finish(Result { try parse(body) })
                    } else if complete || error != nil || received.count > 2_000_000 {
                        finish(.failure(PrinterProbe.Failure.bad))
                    } else {
                        receive()
                    }
                }
            }

            connection.stateUpdateHandler = { [self] state in
                switch state {
                case .ready:
                    let host = Self.hostHeader(connection.currentPath?.remoteEndpoint)
                    connection.send(content: request(host), completion: .contentProcessed { error in
                        if error != nil { finish(.failure(PrinterProbe.Failure.bad)) }
                    })
                    receive()
                case .failed, .cancelled:
                    finish(.failure(PrinterProbe.Failure.bad))
                case let .waiting(error):
                    // Unreachable or refused: no use waiting for the deadline.
                    if case .posix = error { finish(.failure(PrinterProbe.Failure.bad)) }
                default:
                    break
                }
            }
            connection.start(queue: queue)
            queue.asyncAfter(deadline: .now() + timeout) { finish(.failure(PrinterProbe.Failure.timeout)) }
        }
    }

    /// "192.168.1.58:631" or "[fe80::1]:631" for the Host header and printer-uri.
    private static func hostHeader(_ endpoint: NWEndpoint?) -> String {
        guard case let .hostPort(host, port)? = endpoint else { return "localhost:631" }
        var name: String
        switch host {
        case let .ipv4(a): name = "\(a)"
        case let .ipv6(a): name = "[\("\(a)".split(separator: "%").first ?? "")]"
        case let .name(n, _): name = n
        @unknown default: name = "localhost"
        }
        return "\(name):\(port.rawValue)"
    }

    /// The response body once it is all here, nil while more is coming. Handles Content-Length,
    /// chunked and read-to-close responses; throws away anything but 200.
    private static func body(of data: Data, complete: Bool) -> Data? {
        guard let split = data.range(of: Data("\r\n\r\n".utf8)) else { return nil }
        let head = String(decoding: data[..<split.lowerBound], as: UTF8.self).lowercased()
        let body = Data(data[split.upperBound...])
        // Anything but 200 is a failure; an empty body makes IPP.parse throw.
        guard head.hasPrefix("http/1.1 200") || head.hasPrefix("http/1.0 200") else { return Data() }
        if let line = head.split(separator: "\r\n").first(where: { $0.hasPrefix("content-length:") }),
           let length = Int(line.dropFirst("content-length:".count).trimmingCharacters(in: .whitespaces)) {
            return body.count >= length ? body.prefix(length) : nil
        }
        if head.contains("transfer-encoding: chunked") {
            return dechunk(body)
        }
        return complete ? body : nil
    }

    /// The body of a chunked response, nil until the last chunk is in.
    private static func dechunk(_ data: Data) -> Data? {
        var out = Data()
        var i = data.startIndex
        while true {
            guard let lineEnd = data[i...].range(of: Data("\r\n".utf8)) else { return nil }
            let sizeText = String(decoding: data[i..<lineEnd.lowerBound], as: UTF8.self)
                .split(separator: ";").first.map(String.init)?.trimmingCharacters(in: .whitespaces) ?? ""
            guard let size = Int(sizeText, radix: 16) else { return Data() }
            let start = lineEnd.upperBound
            if size == 0 { return out }
            guard data.distance(from: start, to: data.endIndex) >= size + 2 else { return nil }
            let end = data.index(start, offsetBy: size)
            out.append(data[start..<end])
            i = data.index(end, offsetBy: 2)
        }
    }
}

/// Just enough IPP (RFC 8010) for status requests.
enum IPP {

    enum Attribute {
        case keyword(String, [String])
        case integer(String, Int32)
    }

    enum Value {
        case int(Int)
        case string(String)
        case date(Date)
        case other

        var int: Int? { if case let .int(v) = self { return v }; return nil }
        var string: String? { if case let .string(v) = self { return v }; return nil }
        var date: Date? { if case let .date(v) = self { return v }; return nil }
    }

    struct Group {
        var tag: UInt8
        var values: [String: [Value]] = [:]
    }

    static func request(operation: UInt16, printerURI: String, attributes: [Attribute]) -> Data {
        var d = Data([0x01, 0x01])
        d.append(contentsOf: [UInt8(operation >> 8), UInt8(operation & 0xFF)])
        d.append(contentsOf: [0, 0, 0, 1])
        d.append(0x01)
        put(&d, 0x47, "attributes-charset", Data("utf-8".utf8))
        put(&d, 0x48, "attributes-natural-language", Data("en".utf8))
        put(&d, 0x45, "printer-uri", Data(printerURI.utf8))
        put(&d, 0x42, "requesting-user-name", Data("PrintJet".utf8))
        for a in attributes {
            switch a {
            case let .keyword(name, words):
                for (i, w) in words.enumerated() { put(&d, 0x44, i == 0 ? name : "", Data(w.utf8)) }
            case let .integer(name, v):
                put(&d, 0x21, name, withUnsafeBytes(of: v.bigEndian) { Data($0) })
            }
        }
        d.append(0x03)
        return d
    }

    private static func put(_ d: inout Data, _ tag: UInt8, _ name: String, _ value: Data) {
        let n = Data(name.utf8)
        d.append(tag)
        d.append(contentsOf: [UInt8(n.count >> 8), UInt8(n.count & 0xFF)])
        d.append(n)
        d.append(contentsOf: [UInt8(value.count >> 8), UInt8(value.count & 0xFF)])
        d.append(value)
    }

    /// The attribute groups of a response. Throws on a bad status or a malformed message.
    static func parse(_ data: Data) throws -> [Group] {
        let b = [UInt8](data)
        guard b.count >= 9 else { throw PrinterProbe.Failure.bad }
        let status = Int(b[2]) << 8 | Int(b[3])
        // successful-ok and its "ignored or substituted attributes" variants.
        guard status < 0x0100 else { throw PrinterProbe.Failure.bad }
        var i = 8
        var groups: [Group] = []
        var last = ""
        var depth = 0
        func u16(_ at: Int) -> Int { Int(b[at]) << 8 | Int(b[at + 1]) }
        while i < b.count {
            let tag = b[i]
            i += 1
            if tag == 0x03 { break }
            if tag < 0x10 {
                groups.append(Group(tag: tag))
                continue
            }
            guard i + 2 <= b.count else { throw PrinterProbe.Failure.bad }
            let nameLen = u16(i); i += 2
            guard i + nameLen + 2 <= b.count else { throw PrinterProbe.Failure.bad }
            let name = String(decoding: b[i..<i + nameLen], as: UTF8.self); i += nameLen
            let valueLen = u16(i); i += 2
            guard i + valueLen <= b.count else { throw PrinterProbe.Failure.bad }
            let v = Array(b[i..<i + valueLen]); i += valueLen

            // Collections: skip their members; none of the attributes asked for are collections.
            if tag == 0x34 { depth += 1; continue }
            if tag == 0x37 { depth = max(0, depth - 1); continue }
            if depth > 0 { continue }
            if !name.isEmpty { last = name }
            guard !groups.isEmpty else { continue }
            groups[groups.count - 1].values[last, default: []].append(value(tag, v))
        }
        return groups
    }

    private static func value(_ tag: UInt8, _ v: [UInt8]) -> Value {
        switch tag {
        case 0x21, 0x23:
            guard v.count == 4 else { return .other }
            return .int(Int(Int32(bitPattern: UInt32(v[0]) << 24 | UInt32(v[1]) << 16 | UInt32(v[2]) << 8 | UInt32(v[3]))))
        case 0x41...0x49:
            return .string(String(decoding: v, as: UTF8.self))
        case 0x35, 0x36:
            // textWithLanguage: language, then the text.
            guard v.count >= 4 else { return .other }
            let langLen = Int(v[0]) << 8 | Int(v[1])
            let at = 2 + langLen
            guard v.count >= at + 2 else { return .other }
            let textLen = Int(v[at]) << 8 | Int(v[at + 1])
            guard v.count >= at + 2 + textLen else { return .other }
            return .string(String(decoding: v[(at + 2)..<(at + 2 + textLen)], as: UTF8.self))
        case 0x31 where v.count == 11:
            var c = DateComponents()
            c.year = Int(v[0]) << 8 | Int(v[1]); c.month = Int(v[2]); c.day = Int(v[3])
            c.hour = Int(v[4]); c.minute = Int(v[5]); c.second = Int(v[6])
            let offset = (Int(v[9]) * 3600 + Int(v[10]) * 60) * (v[8] == UInt8(ascii: "-") ? -1 : 1)
            c.timeZone = TimeZone(secondsFromGMT: offset)
            return Calendar(identifier: .gregorian).date(from: c).map(Value.date) ?? .other
        default:
            return .other
        }
    }
}
