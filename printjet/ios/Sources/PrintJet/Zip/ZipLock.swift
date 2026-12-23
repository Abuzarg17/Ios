import CommonCrypto
import Foundation

/**
 The two ways a file in a ZIP is locked. WinZip's AES is written and read: a key made of the
 password with PBKDF2, AES in counter mode, and a code at the end that proves nothing was changed.
 The first PCs' way ([ZipOldLock]) is weak and only read.

 The password is never kept, only the keys made of it.
 */
final class ZipLock {
    /// What stands before the locked contents: the salt, and two bytes by which a wrong password is noticed.
    let start: Data
    private let key: Data
    private var hmac = CCHmacContext()
    private var at = 0

    struct Failure: Error {}

    /// To lock, with a new salt and a key of 256 bits.
    convenience init(_ password: String) throws {
        var dice = SystemRandomNumberGenerator()
        try self.init(password, salt: Data((0..<16).map { _ in UInt8.random(in: 0...255, using: &dice) }))
    }

    /// [salt] is half as long as the key: 8, 12 or 16 bytes.
    private init(_ password: String, salt: Data) throws {
        let size = salt.count * 2
        var made = [UInt8](repeating: 0, count: size * 2 + 2)
        let word = Array(password.utf8CString), count = made.count
        let status = salt.withUnsafeBytes { s in
            CCKeyDerivationPBKDF(CCPBKDFAlgorithm(kCCPBKDF2), word, word.count - 1, s.bindMemory(to: UInt8.self).baseAddress, salt.count,
                                 CCPseudoRandomAlgorithm(kCCPRFHmacAlgSHA1), 1000, &made, count)
        }
        guard status == Int32(kCCSuccess) else { throw Failure() }
        key = Data(made[..<size])
        start = salt + Data(made[(size * 2)...])
        let proof = Array(made[size..<(size * 2)])
        CCHmacInit(&hmac, CCHmacAlgorithm(kCCHmacAlgSHA1), proof, size)
    }

    /// To open what begins with [start]; nil if the password is wrong. One in 65,536 wrong ones is noticed only at the end.
    static func opening(_ password: String, start: Data) throws -> ZipLock? {
        let lock = try ZipLock(password, salt: Data(start.dropLast(2)))
        return lock.start == start ? lock : nil
    }

    func lock(_ data: Data) throws -> Data {
        let locked = try stirred(data)
        prove(locked)
        return locked
    }

    func open(_ data: Data) throws -> Data {
        prove(data)
        return try stirred(data)
    }

    /// The code after everything was locked or opened: ten bytes.
    var end: Data {
        var code = [UInt8](repeating: 0, count: Int(CC_SHA1_DIGEST_LENGTH))
        CCHmacFinal(&hmac, &code)
        return Data(code.prefix(10))
    }

    private func prove(_ data: Data) {
        guard !data.isEmpty else { return }
        data.withUnsafeBytes { CCHmacUpdate(&hmac, $0.baseAddress, data.count) }
    }

    /// Counter mode is the same in both directions. The counter begins at 1, its lowest byte first: not the way
    /// CommonCrypto counts, so the counters are locked here block by block and laid over the data.
    private func stirred(_ data: Data) throws -> Data {
        guard !data.isEmpty else { return data }
        let first = at / 16, skip = at % 16, blocks = (skip + data.count + 15) / 16
        var counters = [UInt8](repeating: 0, count: blocks * 16), stream = counters
        for i in 0..<blocks {
            var n = UInt64(first + i + 1)
            for b in 0..<8 { counters[i * 16 + b] = UInt8(truncatingIfNeeded: n); n >>= 8 }
        }
        var done = 0
        let room = stream.count
        let status = key.withUnsafeBytes { k in
            CCCrypt(CCOperation(kCCEncrypt), CCAlgorithm(kCCAlgorithmAES), CCOptions(kCCOptionECBMode), k.baseAddress, key.count, nil, counters, counters.count, &stream, room, &done)
        }
        guard status == CCCryptorStatus(kCCSuccess), done == room else { throw Failure() }
        at += data.count
        var out = Data(count: data.count)
        out.withUnsafeMutableBytes { (o: UnsafeMutableRawBufferPointer) in
            data.withUnsafeBytes { (d: UnsafeRawBufferPointer) in
                stream.withUnsafeBufferPointer { s in for i in 0..<d.count { o[i] = d[i] ^ s[skip + i] } }
            }
        }
        return out
    }
}

/// The lock of the first PCs' ZIPs (APPNOTE 6.1), only to open what others locked with it.
struct ZipOldLock {
    private var a: UInt32 = 0x1234_5678, b: UInt32 = 0x2345_6789, c: UInt32 = 0x3456_7890

    /// How many bytes stand before the contents; the last of them, opened, is known.
    static let start = 12

    init(_ password: String) { for byte in password.utf8 { stir(byte) } }

    mutating func open(_ data: Data) -> Data {
        var out = Data(capacity: data.count)
        for byte in data {
            let t = c | 2
            let plain = byte ^ UInt8(truncatingIfNeeded: (t &* (t ^ 1)) >> 8)
            stir(plain)
            out.append(plain)
        }
        return out
    }

    private mutating func stir(_ byte: UInt8) {
        a = Self.step(a, byte)
        b = (b &+ (a & 0xFF)) &* 134_775_813 &+ 1
        c = Self.step(c, UInt8(b >> 24))
    }

    private static let table: [UInt32] = (0..<256).map { n in (0..<8).reduce(UInt32(n)) { c, _ in c & 1 == 1 ? 0xEDB8_8320 ^ c >> 1 : c >> 1 } }

    private static func step(_ crc: UInt32, _ byte: UInt8) -> UInt32 { table[Int(UInt8(truncatingIfNeeded: crc) ^ byte)] ^ crc >> 8 }
}
