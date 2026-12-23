import Foundation

/// One address asked over IPP, for the printer's details screen.
struct IppAttempt: Hashable {
    var url: URL
    var ok: Bool
    /// "Idle · takes PDF", "HTTP 404", "No answer (timed out)" …
    var detail: String
}

/**
 IPP over plain HTTP with URLSession: POST application/ipp to http://host:631/path, as the Android
 app does with HttpURLConnection. Every call is async and leaves the main thread free. Plain HTTP
 to the printer's local address is allowed by NSAllowsLocalNetworking in Info.plist.
 */
enum IppClient {

    struct Reply {
        var http: Int
        var ipp: IppResponse?
    }

    enum Failure: Error {
        case network(URLError, bytesSent: Int64, bytesTotal: Int64)
        case other(Error)

        var message: String {
            switch self {
            case let .network(e, _, _):
                switch e.code {
                case .timedOut: return "No answer (timed out)"
                case .cannotConnectToHost: return "Refused the connection"
                case .notConnectedToInternet, .networkConnectionLost: return "Wi-Fi connection lost"
                case .appTransportSecurityRequiresSecureConnection: return "Blocked by iOS (plain HTTP)"
                default: return e.localizedDescription
                }
            case let .other(e): return e.localizedDescription
            }
        }

        /// True when every byte of the job went out before the connection failed: the printer may
        /// have it, so it must not be sent again another way.
        var mayHaveArrived: Bool {
            if case let .network(_, sent, total) = self { return total > 0 && sent >= total }
            return false
        }
    }

    private static let session: URLSession = {
        let c = URLSessionConfiguration.ephemeral
        c.waitsForConnectivity = false
        c.requestCachePolicy = .reloadIgnoringLocalCacheData
        c.urlCache = nil
        c.httpCookieStorage = nil
        c.httpShouldUsePipelining = false
        return URLSession(configuration: c)
    }()

    private static func request(_ url: URL, timeout: TimeInterval) -> URLRequest {
        var r = URLRequest(url: url, timeoutInterval: timeout)
        r.httpMethod = "POST"
        r.setValue("application/ipp", forHTTPHeaderField: "Content-Type")
        return r
    }

    /// A small request (Get-Printer-Attributes, Validate-Job, Get-Job-Attributes).
    static func post(_ body: Data, to url: URL, timeout: TimeInterval = 5) async -> Result<Reply, Failure> {
        do {
            let (data, response) = try await session.upload(for: request(url, timeout: timeout), from: body)
            return .success(reply(data, response))
        } catch let e as URLError {
            return .failure(.network(e, bytesSent: 0, bytesTotal: 0))
        } catch {
            return .failure(.other(error))
        }
    }

    /**
     A job: the request and document from [file], sent with a fixed Content-Length (many printers
     refuse chunked uploads). [progress] gets 0…100 as the bytes go out, on a background queue.
     */
    static func post(file: URL, to url: URL, timeout: TimeInterval = 120,
                     progress: @escaping @Sendable (Int) -> Void) async -> Result<Reply, Failure> {
        let total = (try? FileManager.default.attributesOfItem(atPath: file.path)[.size] as? NSNumber)?.int64Value ?? 0
        let watcher = UploadProgress(progress)
        do {
            let (data, response) = try await session.upload(for: request(url, timeout: timeout), fromFile: file, delegate: watcher)
            return .success(reply(data, response))
        } catch let e as URLError {
            return .failure(.network(e, bytesSent: watcher.sent, bytesTotal: total))
        } catch {
            return .failure(.other(error))
        }
    }

    private static func reply(_ data: Data, _ response: URLResponse) -> Reply {
        let http = (response as? HTTPURLResponse)?.statusCode ?? 0
        return Reply(http: http, ipp: http == 200 ? IppResponse.parse(data) : nil)
    }
}

private final class UploadProgress: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    private let onPercent: @Sendable (Int) -> Void
    private let lock = NSLock()
    private var _sent: Int64 = 0
    private var last = -1

    var sent: Int64 { lock.lock(); defer { lock.unlock() }; return _sent }

    init(_ onPercent: @escaping @Sendable (Int) -> Void) { self.onPercent = onPercent }

    func urlSession(_ session: URLSession, task: URLSessionTask, didSendBodyData bytesSent: Int64,
                    totalBytesSent: Int64, totalBytesExpectedToSend: Int64) {
        lock.lock()
        _sent = totalBytesSent
        let percent = totalBytesExpectedToSend > 0 ? Int(totalBytesSent * 100 / totalBytesExpectedToSend) : 0
        let changed = percent != last
        last = percent
        lock.unlock()
        if changed { onPercent(percent) }
    }
}

// MARK: - Asking a printer

extension IppClient {

    struct Found {
        var endpoint: IppEndpoint
        var info: IppPrinterInfo
        /// 0x0101, or 0x0200 for a printer that refuses IPP/1.1.
        var version: UInt16
    }

    /**
     Get-Printer-Attributes at each address until one answers, like the Android app's lookup:
     the given path first, then the usual ones at an address that answers HTTP. An address that
     doesn't answer at all is not asked again at other paths.
     */
    static func find(_ endpoints: [IppEndpoint], timeout: TimeInterval = 4) async -> (Found?, [IppAttempt]) {
        var attempts: [IppAttempt] = []
        var hostsDown = Set<String>()
        var queue = endpoints
        var tried = Set<IppEndpoint>()
        while !queue.isEmpty {
            let e = queue.removeFirst()
            let hostKey = "\(e.httpURL.host ?? ""):\(e.httpURL.port ?? 631)"
            guard !hostsDown.contains(hostKey), tried.insert(e).inserted else { continue }
            var version: UInt16 = 0x0101
            var result = await post(attributesRequest(e, version: version), to: e.httpURL, timeout: timeout)
            if case let .success(reply) = result, reply.ipp?.status == IppStatus.versionNotSupported {
                version = 0x0200
                result = await post(attributesRequest(e, version: version), to: e.httpURL, timeout: timeout)
            }
            switch result {
            case let .failure(f):
                hostsDown.insert(hostKey)
                attempts.append(IppAttempt(url: e.httpURL, ok: false, detail: f.message))
            case let .success(reply):
                if let ipp = reply.ipp, ipp.ok {
                    let info = IppPrinterInfo(ipp)
                    attempts.append(IppAttempt(url: e.httpURL, ok: true, detail: summary(info)))
                    return (Found(endpoint: e, info: info, version: version), attempts)
                }
                let why = reply.http != 200 ? "HTTP \(reply.http)"
                    : reply.ipp.map { IppStatus.name($0.status) } ?? "Not an IPP reply"
                attempts.append(IppAttempt(url: e.httpURL, ok: false, detail: why))
                // The address answers: try the usual queue paths there next.
                let others = IppEndpoint.standardPaths.compactMap { e.withPath($0) }.filter { !tried.contains($0) }
                queue.insert(contentsOf: others, at: 0)
            }
        }
        return (nil, attempts)
    }

    private static func attributesRequest(_ e: IppEndpoint, version: UInt16) -> Data {
        IppRequest.printerAttributes(e, version: version).encoded
    }

    /// "Idle · PDF, AirPrint raster" for the address list.
    static func summary(_ info: IppPrinterInfo) -> String {
        var parts: [String] = []
        if let s = info.stateLabel { parts.append(s) }
        parts += info.reasonLabels.prefix(2)
        let formats = info.formats.compactMap(DirectFormat.init(rawValue:)).map(\.label)
        if !formats.isEmpty { parts.append("takes " + formats.joined(separator: ", ")) }
        return parts.isEmpty ? "Answered" : parts.joined(separator: " · ")
    }
}
