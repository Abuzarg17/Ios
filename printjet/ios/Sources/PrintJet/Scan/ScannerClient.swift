import Foundation

/// A scanner's eSCL root, e.g. https://192.168.1.58:443/eSCL.
struct Scanner: Identifiable, Hashable {
    /// Bonjour service name, or "printer:<host>" when found through the chosen printer.
    var id: String
    var name: String
    var base: URL
    /// Other roots for the same scanner (its other Bonjour service, plain HTTP), tried in turn.
    var alternates: [URL] = []
    /// From Bonjour's TXT record: "platen", "adf" or "platen,adf". Empty when unknown.
    var inputs: String = ""
    var host: String { base.host ?? "" }

    var allBases: [URL] {
        var seen = Set<String>()
        return ([base] + alternates).filter { seen.insert($0.absoluteString).inserted }
    }
}

enum ScanError: LocalizedError {
    case unreachable
    case busy
    case refused(Int)
    case notReady(String)
    case nothingScanned
    case cancelled
    /// The scanner at this host showed another certificate than the one remembered for it.
    case certificateChanged(String)

    var errorDescription: String? {
        switch self {
        case .unreachable: "The scanner didn't answer. Check that the printer is on and on the same Wi-Fi."
        case .busy: "The scanner is busy with another job. Try again in a moment."
        case .refused(let code): "The scanner refused these settings (HTTP \(code)). Try another resolution or colour."
        case .notReady(let why): why
        case .nothingScanned: "The scanner finished without sending a page."
        case .cancelled: "Scan cancelled."
        case .certificateChanged: "The scanner's security certificate changed. If the printer was reset, tap Forget certificate."
        }
    }
}

/**
 Talks eSCL to one scanner over HTTP or HTTPS. Printers and scanners on a home network use
 self-signed certificates: a local scanner's certificate is remembered the first time and must be
 the same after that (ScanPins); hosts that aren't local get the normal checks.
 */
final class ScannerClient {

    let base: URL
    private let trust: LocalTrust
    private let session: URLSession

    init(base: URL, pins: ScanPinStore = .shared) {
        self.base = base
        let config = URLSessionConfiguration.ephemeral
        // Each request sets its own; this is the longest (NextDocument while a page is scanned).
        config.timeoutIntervalForRequest = 300
        // A 600 dpi page from the glass can take a minute and more before its first byte.
        config.timeoutIntervalForResource = 600
        config.waitsForConnectivity = false
        config.httpMaximumConnectionsPerHost = 2
        // A separate delegate object: the session keeps its delegate alive, so the client can go.
        trust = LocalTrust(pins: pins)
        session = URLSession(configuration: config, delegate: trust, delegateQueue: nil)
    }

    deinit { session.invalidateAndCancel() }

    private func url(_ path: String) -> URL { base.appendingPathComponent(path) }

    /// What a failed request means: a cancel, a changed certificate (the refused challenge ends
    /// the request as cancelled), or no answer.
    private func failure(_ error: Error) -> ScanError {
        if let error = error as? ScanError { return error }
        if Task.isCancelled || error is CancellationError { return .cancelled }
        if let host = trust.refusedHost { return .certificateChanged(host) }
        if (error as? URLError)?.code == .cancelled { return .cancelled }
        return .unreachable
    }

    func capabilities(timeout: TimeInterval = 6) async throws -> ESCL.Capabilities {
        var request = URLRequest(url: url("ScannerCapabilities"))
        request.timeoutInterval = timeout
        let data: Data, response: URLResponse
        do {
            (data, response) = try await session.data(for: request)
        } catch {
            throw failure(error)
        }
        guard (response as? HTTPURLResponse)?.statusCode == 200, let caps = ESCL.parseCapabilities(data) else {
            throw ScanError.unreachable
        }
        return caps
    }

    func status() async -> ESCL.Status? {
        var request = URLRequest(url: url("ScannerStatus"))
        request.timeoutInterval = 6
        guard let (data, response) = try? await session.data(for: request),
              (response as? HTTPURLResponse)?.statusCode == 200 else { return nil }
        return ESCL.parseStatus(data)
    }

    /// Starts a job; returns where its pages are.
    func start(_ xml: String) async throws -> URL {
        var request = URLRequest(url: url("ScanJobs"))
        request.httpMethod = "POST"
        request.setValue("text/xml", forHTTPHeaderField: "Content-Type")
        request.httpBody = Data(xml.utf8)
        request.timeoutInterval = 30
        let response: URLResponse
        do {
            (_, response) = try await session.data(for: request)
        } catch {
            throw failure(error)
        }
        guard let http = response as? HTTPURLResponse else { throw ScanError.unreachable }
        switch http.statusCode {
        case 200, 201:
            guard let location = http.value(forHTTPHeaderField: "Location"),
                  let job = ESCL.jobURL(location: location, base: base) else { throw ScanError.refused(http.statusCode) }
            return job
        case 503: throw ScanError.busy
        // HP answers 409 Conflict when the feeder is empty or the scanner is in use.
        case 409: throw ScanError.notReady("The scanner couldn't start. If you're using the feeder, check that it has paper, then try again.")
        default: throw ScanError.refused(http.statusCode)
        }
    }

    /**
     The job's next page, written to a file in [folder]. Nil when there are no more pages (404,
     or 410 on some models). The scanner answers 503 while the page is still being scanned on
     some models: that is retried for up to a minute.
     */
    func nextDocument(_ job: URL, into folder: URL) async throws -> (file: URL, mime: String)? {
        var request = URLRequest(url: job.appendingPathComponent("NextDocument"))
        request.timeoutInterval = 300
        for attempt in 0..<30 {
            try Task.checkCancellation()
            let file: URL, response: URLResponse
            do {
                (file, response) = try await session.download(for: request)
            } catch {
                throw failure(error)
            }
            let code = (response as? HTTPURLResponse)?.statusCode ?? 0
            switch code {
            case 200:
                let mime = (response.mimeType ?? "").lowercased()
                let ext = mime.contains("pdf") ? "pdf" : "jpg"
                let dest = folder.appendingPathComponent(UUID().uuidString).appendingPathExtension(ext)
                try FileManager.default.moveItem(at: file, to: dest)
                return (dest, mime)
            case 404, 410:
                try? FileManager.default.removeItem(at: file)
                return nil
            case 503 where attempt < 29:
                try? FileManager.default.removeItem(at: file)
                try await Task.sleep(for: .seconds(2))
            default:
                try? FileManager.default.removeItem(at: file)
                throw ScanError.refused(code)
            }
        }
        return nil
    }

    func cancel(_ job: URL) async {
        var request = URLRequest(url: job)
        request.httpMethod = "DELETE"
        request.timeoutInterval = 6
        _ = try? await session.data(for: request)
    }
}

/**
 Checks a scanner's certificate against the one remembered for its host (ScanPins): the same one
 is trusted, the first one from a local host is remembered and trusted, another one is refused
 and [refusedHost] says where. A pinned certificate is trusted without the system's checks: it is
 self-signed and names the printer, not its address. Hosts that aren't local get the normal checks.
 */
private final class LocalTrust: NSObject, URLSessionDelegate, @unchecked Sendable {
    private let pins: ScanPinStore
    private let lock = NSLock()
    private var refused: String?

    init(pins: ScanPinStore) {
        self.pins = pins
    }

    /// The host whose certificate wasn't the one remembered, once a connection to it was refused.
    var refusedHost: String? {
        lock.lock(); defer { lock.unlock() }
        return refused
    }

    func urlSession(_ session: URLSession, didReceive challenge: URLAuthenticationChallenge,
                    completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        let space = challenge.protectionSpace
        guard space.authenticationMethod == NSURLAuthenticationMethodServerTrust,
              let trust = space.serverTrust, let seen = ScanPins.fingerprint(trust) else {
            completionHandler(.performDefaultHandling, nil)
            return
        }
        switch pins.check(host: space.host, seen: seen) {
        case .trust, .pinAndTrust:
            completionHandler(.useCredential, URLCredential(trust: trust))
        case .changed:
            let host = ScanPins.key(space.host)
            lock.lock(); refused = host; lock.unlock()
            NSLog("PrintJet: %@ showed another certificate than the one remembered; refused", host)
            completionHandler(.cancelAuthenticationChallenge, nil)
        case .notLocal:
            completionHandler(.performDefaultHandling, nil)
        }
    }
}
