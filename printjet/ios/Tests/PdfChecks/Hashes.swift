#if !canImport(CryptoKit)
import CommonCrypto
import Foundation

// CryptoKit's hashes, as far as PDFs with a password need them, for the checks on machines without it (ZipChecks/Stand-in).

private enum Stand {
    static func hash(_ kind: Int32, _ data: Data) -> Data {
        var out = [UInt8](repeating: 0, count: 64)
        let n = data.withUnsafeBytes { standInHash(kind, $0.baseAddress, data.count, &out) }
        return Data(out.prefix(Int(n)))
    }
}

enum Insecure { enum MD5 { static func hash(data: Data) -> Data { Stand.hash(5, data) } } }
enum SHA256 { static func hash(data: Data) -> Data { Stand.hash(256, data) } }
enum SHA384 { static func hash(data: Data) -> Data { Stand.hash(384, data) } }
enum SHA512 { static func hash(data: Data) -> Data { Stand.hash(512, data) } }
#endif
