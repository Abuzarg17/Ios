import Foundation
import dnssd

/// Where a Bonjour service lives: "HP57D5B5.local", 631.
struct BonjourHost: Hashable {
    var host: String
    var port: Int
}

/**
 The host name and port behind a Bonjour service, with DNS-SD's own resolve (DNSServiceResolve).
 Network.framework connects to a service but tells only the IP address it reached; the host name
 gives an address (ipp://HP57D5B5.local:631/ipp/print) that needs neither the service-name lookup
 AirPrint does for ipp://Name._ipp._tcp.local. nor an IP address that DHCP may change.
 Runs on the main queue. The service type must be in Info.plist's NSBonjourServices (it is: the
 same _ipp._tcp and _ipps._tcp the printers are found with).
 */
final class BonjourHostLookup {

    private var ref: DNSServiceRef?
    private let done: (BonjourHost?) -> Void
    private var finished = false

    private init(done: @escaping (BonjourHost?) -> Void) {
        self.done = done
    }

    /// Calls [done] once, on the main queue: the host (without the trailing dot) and port, or
    /// nil when the service didn't resolve within [timeout] seconds.
    static func start(name: String, type: String, domain: String, timeout: TimeInterval,
                      done: @escaping (BonjourHost?) -> Void) {
        let lookup = BonjourHostLookup(done: done)
        // Kept alive until finish(), which balances this retain.
        let box = Unmanaged.passRetained(lookup).toOpaque()
        var serviceRef: DNSServiceRef?
        let status = DNSServiceResolve(&serviceRef, 0, 0, name, type, domain, { _, _, _, errorCode, _, hostTarget, port, _, _, context in
            guard let context else { return }
            let lookup = Unmanaged<BonjourHostLookup>.fromOpaque(context).takeUnretainedValue()
            // 0 is kDNSServiceErr_NoError. The port comes in network byte order.
            if errorCode == 0, let hostTarget {
                lookup.finish(BonjourHost(host: String(cString: hostTarget), port: Int(UInt16(bigEndian: port))))
            } else {
                lookup.finish(nil)
            }
        }, box)
        guard status == 0, let serviceRef else {
            lookup.finish(nil)
            return
        }
        lookup.ref = serviceRef
        guard DNSServiceSetDispatchQueue(serviceRef, DispatchQueue.main) == 0 else {
            lookup.finish(nil)
            return
        }
        DispatchQueue.main.asyncAfter(deadline: .now() + timeout) { lookup.finish(nil) }
    }

    private func finish(_ found: BonjourHost?) {
        guard !finished else { return }
        finished = true
        if let ref { DNSServiceRefDeallocate(ref) }
        ref = nil
        var result = found
        if let host = result?.host, host.hasSuffix(".") { result?.host = String(host.dropLast()) }
        if result?.host.isEmpty == true || result?.port == 0 { result = nil }
        done(result)
        Unmanaged.passUnretained(self).release()
    }
}
