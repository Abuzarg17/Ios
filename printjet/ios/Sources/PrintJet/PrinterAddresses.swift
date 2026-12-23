import Foundation
#if canImport(UIKit)
import UIKit
#endif

/**
 The printer status check (AppState.checkReachable): which of a printer's addresses AirPrint can
 reach. A printer found with Bonjour has up to six: its Bonjour service names (ipps and ipp), its
 host name (ipp://HP57D5B5.local:631/ipp/print) and its IP addresses. On the owner's phone the
 service names never answered, and each was asked until AirPrint gave up, so the status sat on
 "Checking…". Now:
 - the address that answered last time is asked first (kept across launches),
 - each address gets [timeout] seconds,
 - the check stops at the first that answers; the others are listed as not tried.
 */
enum PrinterAddresses {

    /// Long enough for a printer to wake its Wi-Fi; a printer that answers at all does in ~1 s.
    static let timeout: TimeInterval = 4

    // MARK: - The address that answered last

    private static let key = "answeredAddresses"

    static func remembered(_ printerID: String) -> URL? {
        (UserDefaults.standard.dictionary(forKey: key)?[printerID] as? String).flatMap { URL(string: $0) }
    }

    static func remember(_ url: URL, for printerID: String) {
        var all = UserDefaults.standard.dictionary(forKey: key) ?? [:]
        all[printerID] = url.absoluteString
        UserDefaults.standard.set(all, forKey: key)
    }

    /// [urls] with [first] moved to the front. An IP address from last time is used only while
    /// the printer still advertises it (DHCP may have given it to another device since); a
    /// Bonjour or host name always means this printer.
    static func order(_ urls: [URL], first: URL?) -> [URL] {
        guard let first else { return urls }
        let rest = urls.filter { $0.absoluteString != first.absoluteString }
        if rest.count < urls.count || !isIPAddress(first) { return [first] + rest }
        return urls
    }

    /// True for 192.168.1.6 and fe80::1 (with or without brackets and a %interface), false for
    /// host and Bonjour names.
    static func isIPAddress(_ url: URL) -> Bool {
        guard var host = url.host, !host.isEmpty else { return false }
        if host.hasPrefix("["), host.hasSuffix("]") { host = String(host.dropFirst().dropLast()) }
        if let zone = host.firstIndex(of: "%") { host = String(host[..<zone]) }
        var v4 = in_addr()
        var v6 = in6_addr()
        return inet_pton(AF_INET, host, &v4) == 1 || inet_pton(AF_INET6, host, &v6) == 1
    }

    // MARK: - Words

    /// "Bonjour name", "Host name" or "IP address", for the details screen.
    static func kind(_ url: URL) -> String {
        if url.host?.lowercased().contains("._tcp") == true { return "Bonjour name" }
        return isIPAddress(url) ? "IP address" : "Host name"
    }

    /// What happened at [check], in a few words.
    static func outcome(_ check: AddressCheck) -> String {
        if check.ok { return "Answered" }
        if !check.tried { return "Not tried (an earlier address answered)" }
        return check.detail.map { "No answer: \($0)" } ?? "No answer"
    }

    /// Why an address didn't answer: our time limit ran out, or AirPrint said no after [seconds].
    static func reason(timedOut: Bool, seconds: TimeInterval) -> String {
        timedOut ? "timed out after \(Int(timeout)) s" : "AirPrint gave up after \(String(format: "%.1f", seconds)) s"
    }
}

#if canImport(UIKit)
extension PrinterAddresses {

    // MARK: - Asking

    /**
     Asks each address with AirPrint until one answers. [addresses] is read again before each
     one: discovery adds the host name and IP addresses a moment after the Bonjour names, and the
     check shouldn't miss them. Returns the address that answered and what each one did.
     */
    @MainActor
    static func check(first: URL?, addresses: () -> [URL]) async -> (answered: URL?, tried: [AddressCheck]) {
        var tried: [AddressCheck] = []
        var asked = Set<String>()
        while let url = order(addresses(), first: first).first(where: { !asked.contains($0.absoluteString) }) {
            asked.insert(url.absoluteString)
            let started = Date()
            let (ok, timedOut) = await contact(url, timeout: timeout)
            // How long AirPrint took to say no tells a lookup that failed at once from a slow one.
            let why: String? = ok ? nil : reason(timedOut: timedOut, seconds: Date().timeIntervalSince(started))
            tried.append(AddressCheck(url: url, ok: ok, date: Date(), detail: why))
            if ok {
                for other in order(addresses(), first: first) where !asked.contains(other.absoluteString) {
                    asked.insert(other.absoluteString)
                    tried.append(AddressCheck(url: other, ok: false, date: Date(), tried: false))
                }
                return (url, tried)
            }
        }
        return (nil, tried)
    }

    /// AirPrint's own "is it there" check, cut off after [timeout] seconds.
    @MainActor
    static func contact(_ url: URL, timeout: TimeInterval) async -> (ok: Bool, timedOut: Bool) {
        await withCheckedContinuation { done in
            var finished = false
            let finish: (Bool, Bool) -> Void = { ok, timedOut in
                guard !finished else { return }
                finished = true
                done.resume(returning: (ok, timedOut))
            }
            let printer = UIPrinter(url: url)
            printer.contactPrinter { ok in
                // Holds the printer object until AirPrint answers.
                DispatchQueue.main.async { withExtendedLifetime(printer) { finish(ok, false) } }
            }
            DispatchQueue.main.asyncAfter(deadline: .now() + timeout) { finish(false, true) }
        }
    }

    // MARK: - Screenshot mode

    /// The HP's first check on the owner's phone, with the host name answering: two Bonjour names
    /// that time out, the host name, and the IP address left untried.
    static func demo(_ p: Printer) -> [AddressCheck] {
        let name = "\(p.name) [57D5B5]"
        let now = Date()
        guard p.id == "demo-hp" else { return [AddressCheck(url: p.url, ok: true, date: now)] }
        return [
            AddressCheck(url: PrinterDiscovery.bonjourURL(name: name, secure: true), ok: false, date: now,
                         detail: reason(timedOut: true, seconds: timeout)),
            AddressCheck(url: PrinterDiscovery.bonjourURL(name: name, secure: false), ok: false, date: now,
                         detail: reason(timedOut: true, seconds: timeout)),
            AddressCheck(url: URL(string: "ipp://HP57D5B5.local:631/ipp/print")!, ok: true, date: now),
            AddressCheck(url: p.url, ok: false, date: now, tried: false),
        ]
    }
}
#endif
