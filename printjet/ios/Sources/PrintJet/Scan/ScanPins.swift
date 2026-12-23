import Foundation
#if canImport(CryptoKit)
import CryptoKit
#endif
#if canImport(Security)
import Security
#endif

/**
 Which scanner certificates to trust over HTTPS (eSCL). Printers use self-signed certificates, and
 trusting every certificate would let anyone on the Wi-Fi pose as the scanner (HANDBOOK §8). So,
 as the Android app's `LocalPinTrust` does, the first certificate a scanner on the local network
 shows is remembered for its host (the SHA-256 of the leaf certificate's DER bytes) and after that
 the host must show the same one. A printer's certificate names the printer, not the address it
 has on this Wi-Fi, so the pin takes the place of the name check. Hosts that are not on the local
 network get the system's normal checks and are never pinned.

 Foundation only (CryptoKit and Security where they exist), so the decision is checked with plain
 swiftc: Tests/run-scan-checks.sh.
 */
enum ScanPins {

    /// What to do with the certificate a host shows.
    enum Decision: Equatable {
        /// The certificate remembered for this host: trust it.
        case trust
        /// The first certificate seen from this local host: remember it and trust it.
        case pinAndTrust
        /// Not the certificate remembered for this host: refuse the connection.
        case changed
        /// Not on the local network: the system's normal checks, nothing remembered.
        case notLocal
    }

    /// The decision for the certificate [seen] (a fingerprint) at [host], given the one [known]
    /// for it. Hosts off the local network are decided before any pin is looked at.
    static func decide(host: String, seen: String, known: String?) -> Decision {
        guard isLocal(host) else { return .notLocal }
        guard let known else { return .pinAndTrust }
        return known == seen ? .trust : .changed
    }

    /// [host] the way pins are kept: lower case, without IPv6 brackets, an IPv6 zone ("%en0") or a
    /// trailing dot, so "[FD00::5]" and "fd00::5", or "HP.local." and "hp.local", are one host.
    static func key(_ host: String) -> String {
        var h = host.trimmingCharacters(in: .whitespaces).lowercased()
            .trimmingCharacters(in: CharacterSet(charactersIn: "[]"))
        if h.contains(":"), let zone = h.firstIndex(of: "%") { h = String(h[..<zone]) }
        while h.hasSuffix(".") { h.removeLast() }
        return h
    }

    /// A private IPv4 address (10/8, 172.16/12, 192.168/16, 169.254/16), an IPv6 link-local
    /// (fe80::/10) or unique local (fc00::/7) one, or a Bonjour .local name.
    static func isLocal(_ host: String) -> Bool {
        let h = key(host)
        if h.hasSuffix(".local") { return true }
        if h.contains(":") {
            // The first group, written out in full: "fd" alone is 00fd, not a unique local address.
            guard let first = h.split(separator: ":", omittingEmptySubsequences: false).first,
                  first.count == 4, let group = UInt16(first, radix: 16) else { return false }
            return group & 0xffc0 == 0xfe80 || group & 0xfe00 == 0xfc00
        }
        let parts = h.split(separator: ".", omittingEmptySubsequences: false)
        guard parts.count == 4 else { return false }
        var octets: [Int] = []
        for part in parts {
            // Plain decimal only: "010" means 8 to some resolvers, and "+1" isn't an address.
            guard (1...3).contains(part.count), part.allSatisfy({ $0.isASCII && $0.isNumber }),
                  part == "0" || !part.hasPrefix("0"), let n = Int(part), n <= 255 else { return false }
            octets.append(n)
        }
        switch (octets[0], octets[1]) {
        case (10, _), (192, 168), (169, 254), (172, 16...31): return true
        default: return false
        }
    }

    #if canImport(CryptoKit)
    /// A certificate's fingerprint: the SHA-256 of its DER bytes in lower-case hex, as Android's
    /// `LocalPinTrust.fingerprint`.
    static func fingerprint(der: Data) -> String {
        SHA256.hash(data: der).map { String(format: "%02x", $0) }.joined()
    }
    #endif

    #if canImport(CryptoKit) && canImport(Security)
    /// The fingerprint of the leaf certificate (the server's own, first in the chain) of [trust].
    static func fingerprint(_ trust: SecTrust) -> String? {
        guard let chain = SecTrustCopyCertificateChain(trust) as? [SecCertificate], let leaf = chain.first else { return nil }
        return fingerprint(der: SecCertificateCopyData(leaf) as Data)
    }
    #endif
}

/**
 The remembered certificates, one per host, in UserDefaults under "printjet-scan-pins" (host ->
 fingerprint; the Android app keeps the same in SharedPreferences of that name). Safe to use from
 any thread: URLSession asks [check] on its delegate queue.
 */
final class ScanPinStore: @unchecked Sendable {

    static let shared = ScanPinStore()
    static let defaultsKey = "printjet-scan-pins"

    private let defaults: UserDefaults
    private let lock = NSLock()

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }

    func pin(_ host: String) -> String? {
        lock.lock(); defer { lock.unlock() }
        return pins()[ScanPins.key(host)]
    }

    func save(_ host: String, pin: String) {
        lock.lock(); defer { lock.unlock() }
        write(ScanPins.key(host), pin)
    }

    /// After a printer reset: the next certificate the host shows is remembered instead.
    func forget(_ host: String) {
        lock.lock(); defer { lock.unlock() }
        write(ScanPins.key(host), nil)
    }

    /// [ScanPins.decide] for the certificate [seen] at [host], remembering it on first use. One
    /// step under the lock, so two connections opened at once can't both be first.
    func check(host: String, seen: String) -> ScanPins.Decision {
        lock.lock(); defer { lock.unlock() }
        let key = ScanPins.key(host)
        let decision = ScanPins.decide(host: key, seen: seen, known: pins()[key])
        if decision == .pinAndTrust { write(key, seen) }
        return decision
    }

    private func pins() -> [String: String] {
        (defaults.dictionary(forKey: Self.defaultsKey) ?? [:]).compactMapValues { $0 as? String }
    }

    private func write(_ key: String, _ pin: String?) {
        var all = pins()
        all[key] = pin
        defaults.set(all, forKey: Self.defaultsKey)
    }
}
