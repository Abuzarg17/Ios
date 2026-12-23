import CommonCrypto
import Foundation
#if canImport(CryptoKit)
import CryptoKit
#endif

/**
 PDFs with a password, object by object: the format's own way to lock them, the "standard security
 handler" (ISO 32000-2, 7.6). Written is the newest, with AES and a key of 256 bits, as PrintJet for
 Android does it; the older ones are only read. What is locked in a way that isn't known here
 throws OddPdf, and so does a wrong password.
 */
extension PdfRaw {
    /// [password]: the one to open it or its owner's. A PDF without one opens too.
    convenience init(_ file: URL, password: String) throws {
        try self.init(Data(contentsOf: file, options: .mappedIfSafe)) { try PdfUnlock($0, id: $1, password) }
    }
}

/// Opens what is in a PDF, once the password is right.
final class PdfUnlock: PdfOpening {
    private enum Way { case none, rc4, aes }

    private let key: Data
    /// It has one key for all objects; before that, each has its own.
    private let isNew: Bool
    private let texts: Way
    private let streams: Way
    private let locksAbout: Bool

    init(_ dict: [String: PdfObject], id: Data, _ password: String) throws {
        guard dict["Filter"]?.name == "Standard", let v = dict["V"]?.int, let r = dict["R"]?.int, let o = dict["O"]?.bytes, let u = dict["U"]?.bytes, let rights = dict["P"]?.int else { throw OddPdf() }
        locksAbout = dict["EncryptMetadata"] != .bool(false)
        isNew = v == 5
        switch v {
        case 1, 2: (texts, streams) = (.rc4, .rc4)
        case 4, 5:
            let ways = dict["CF"]?.dict ?? [:]
            func way(_ key: String) throws -> Way {
                guard let name = dict[key]?.name, name != "Identity" else { return .none }
                switch ways[name]?.dict?["CFM"]?.name {
                case "None": return .none
                case "V2" where v == 4: return .rc4
                case "AESV2" where v == 4, "AESV3" where v == 5: return .aes
                default: throw OddPdf()
                }
            }
            (texts, streams) = (try way("StrF"), try way("StmF"))
            // Attached files in a way of their own.
            if dict["EFF"] != nil, dict["EFF"] != dict["StmF"] { throw OddPdf() }
        default: throw OddPdf()
        }
        if isNew {
            guard r == 5 || r == 6, u.count >= 48, o.count >= 48, let ue = dict["UE"]?.bytes, let oe = dict["OE"]?.bytes, ue.count >= 32, oe.count >= 32 else { throw OddPdf() }
            let u = Data(u.prefix(48)), o = Data(o.prefix(48))
            for word in PdfSeal.words(password) {
                for (proof, locked, user) in [(u, ue, Data()), (o, oe, u)] where try PdfHash.of(word, proof[32..<40], user, r) == Data(proof.prefix(32)) {
                    key = try PdfAes.run(kCCDecrypt, Data(locked.prefix(32)), key: PdfHash.of(word, proof[40..<48], user, r), iv: PdfAes.zeros)
                    return
                }
            }
            throw OddPdf()
        }
        guard (2...4).contains(r), u.count >= 16, o.count >= 32 else { throw OddPdf() }
        let size = v == 1 ? 5 : v == 4 ? 16 : (dict["Length"]?.int ?? 40) / 8
        guard (5...16).contains(size) else { throw OddPdf() }
        let owner = Data(o.prefix(32)), end = Data([0, 8, 16, 24].map { UInt8(truncatingIfNeeded: rights >> $0) }) + id + Data(repeating: 255, count: r >= 4 && !locksAbout ? 4 : 0)
        /// The key, if [word], filled up to 32 bytes, opens the PDF.
        func opened(_ word: Data) -> Data? {
            var key = PdfHash.md5(word + owner + end)
            if r > 2 { for _ in 0..<50 { key = PdfHash.md5(key.prefix(size)) } }
            key = Data(key.prefix(size))
            if r == 2 { return PdfHash.rc4(PdfHash.filler, key) == Data(u.prefix(32)) ? key : nil }
            var proof = PdfHash.md5(PdfHash.filler + id)
            for i in 0..<20 { proof = PdfHash.rc4(proof, Data(key.map { $0 ^ UInt8(i) })) }
            return proof == Data(u.prefix(16)) ? key : nil
        }
        // These were made when a letter was a byte.
        for word in [password.data(using: .isoLatin1), Data(password.utf8)].compactMap({ $0 }) {
            let word = Data((word + PdfHash.filler).prefix(32))
            if let key = opened(word) {
                self.key = key
                return
            }
            // The owner's password opens the other one.
            var lock = PdfHash.md5(word), user = owner
            if r > 2 { for _ in 0..<50 { lock = PdfHash.md5(lock) } }
            for i in (0..<(r == 2 ? 1 : 20)).reversed() { user = PdfHash.rc4(user, Data(lock.prefix(size).map { $0 ^ UInt8(i) })) }
            if let key = opened(user) {
                self.key = key
                return
            }
        }
        throw OddPdf()
    }

    func open(_ entry: PdfEntry, _ number: Int, _ generation: Int) throws -> PdfEntry {
        var own = key
        if !isNew { own += Data([number, number >> 8, number >> 16, generation, generation >> 8].map { UInt8(truncatingIfNeeded: $0) }) }
        func opened(_ data: Data, _ way: Way) throws -> Data {
            switch way {
            case .none: return data
            case .rc4: return PdfHash.rc4(data, Data(PdfHash.md5(own).prefix(min(16, key.count + 5))))
            case .aes: return try PdfAes.open(data, key: isNew ? key : Data(PdfHash.md5(own + Data("sAlT".utf8)).prefix(min(16, key.count + 5))))
            }
        }
        var out = try PdfEntry(object: texts == .none ? entry.object : entry.object.texts { try opened($0, texts) }, stream: entry.stream)
        guard let stream = entry.stream else { return out }
        let kind = entry.dict["Type"]?.name, filter = entry.dict["Filter"] ?? .null
        // A stream locked in a way of its own.
        if ([filter] + (filter.array ?? [])).contains(.name("Crypt")) { throw OddPdf() }
        if kind == "XRef" || kind == "Metadata" && !locksAbout { return out }
        out.stream = try opened(stream, streams)
        return out
    }
}

/// Locks a new PDF: whoever knows [password] may do everything with it.
struct PdfSeal: PdfSealing {
    let dict: [String: PdfObject]
    private let key: Data

    init(_ password: String) throws {
        guard let word = Self.words(password).first else { throw OddPdf() }
        let key = PdfAes.dice(32)
        self.key = key
        // Twice the same: a proof that the password is right, and the key, locked with it.
        func locked(_ user: Data) throws -> (Data, Data) {
            let salts = PdfAes.dice(16)
            return (try PdfHash.of(word, salts[0..<8], user, 6) + salts, try PdfAes.run(kCCEncrypt, key, key: PdfHash.of(word, salts[8..<16], user, 6), iv: PdfAes.zeros))
        }
        let (u, ue) = try locked(Data()), (o, oe) = try locked(u)
        // Everything is allowed.
        let rights = Data([0xFC, 255, 255, 255, 255, 255, 255, 255]) + Data("Tadb".utf8) + PdfAes.dice(4)
        dict = [
            "Filter": .name("Standard"), "V": .int(5), "R": .int(6), "Length": .int(256), "P": .int(-4), "EncryptMetadata": .bool(true),
            "CF": .dict(["StdCF": .dict(["CFM": .name("AESV3"), "AuthEvent": .name("DocOpen"), "Length": .int(32)])]), "StmF": .name("StdCF"), "StrF": .name("StdCF"),
            "U": .hex(u), "UE": .hex(ue), "O": .hex(o), "OE": .hex(oe), "Perms": .hex(try PdfAes.run(kCCEncrypt, rights, key: key, iv: nil)),
        ]
    }

    func close(_ data: Data) throws -> Data {
        let iv = PdfAes.dice(16)
        return iv + (try PdfAes.run(kCCEncrypt, data, key: key, iv: iv, fills: true))
    }

    /// The bytes of a password as the newest PDFs want it: letters that look the same are the same (SASLprep), 127 bytes at
    /// most. Some programs leave that out, so the second is as it was typed.
    static func words(_ password: String) -> [Data] {
        let blank: Set<UInt32> = [0xA0, 0x1680, 0x202F, 0x205F, 0x3000], nothing: Set<UInt32> = [0xAD, 0x34F, 0x1806, 0x2060, 0xFEFF]
        var plain = String.UnicodeScalarView()
        for c in password.unicodeScalars {
            switch c.value {
            // Before the blanks: the first of these stands in both lists.
            case let v where nothing.contains(v) || (0x180B...0x180D).contains(v) || (0x200B...0x200D).contains(v) || (0xFE00...0xFE0F).contains(v): break
            case let v where blank.contains(v) || (0x2000...0x200A).contains(v): plain.append(" ")
            default: plain.append(c)
            }
        }
        let first = Data(String(plain).precomposedStringWithCompatibilityMapping.utf8.prefix(127)), second = Data(password.utf8.prefix(127))
        return first == second ? [first] : [first, second]
    }
}

private enum PdfAes {
    static let zeros = Data(count: 16)

    static func dice(_ count: Int) -> Data {
        var dice = SystemRandomNumberGenerator()
        return Data((0..<count).map { _ in UInt8.random(in: 0...255, using: &dice) })
    }

    /// AES over whole blocks; [fills]: with the last one filled up. Without [iv] each block for itself.
    static func run(_ way: Int, _ data: Data, key: Data, iv: Data?, fills: Bool = false) throws -> Data {
        var out = Data(count: data.count + 16), done = 0
        let room = out.count, options = iv == nil ? kCCOptionECBMode : fills ? kCCOptionPKCS7Padding : 0
        let status = out.withUnsafeMutableBytes { o in
            data.withUnsafeBytes { d in
                key.withUnsafeBytes { k in
                    (iv ?? zeros).withUnsafeBytes { CCCrypt(CCOperation(way), CCAlgorithm(kCCAlgorithmAES), CCOptions(options), k.baseAddress, key.count, $0.baseAddress, d.baseAddress, data.count, o.baseAddress, room, &done) }
                }
            }
        }
        guard status == CCCryptorStatus(kCCSuccess), done <= room else { throw OddPdf() }
        return Data(out.prefix(done))
    }

    /// The first block is where it begins, the last one says how much of it is there.
    static func open(_ data: Data, key: Data) throws -> Data {
        if data.isEmpty { return data }
        guard data.count >= 32, data.count % 16 == 0 else { throw OddPdf() }
        let plain = try run(kCCDecrypt, Data(data.dropFirst(16)), key: key, iv: Data(data.prefix(16)))
        guard let fill = plain.last, (1...16).contains(fill), plain.suffix(Int(fill)).allSatisfy({ $0 == fill }) else { throw OddPdf() }
        return Data(plain.dropLast(Int(fill)))
    }
}

private enum PdfHash {
    /// What short passwords are filled up with.
    static let filler = Data([
        0x28, 0xBF, 0x4E, 0x5E, 0x4E, 0x75, 0x8A, 0x41, 0x64, 0x00, 0x4E, 0x56, 0xFF, 0xFA, 0x01, 0x08,
        0x2E, 0x2E, 0x00, 0xB6, 0xD0, 0x68, 0x3E, 0x80, 0x2F, 0x0C, 0xA9, 0xFE, 0x64, 0x53, 0x69, 0x7A,
    ])

    static func md5(_ data: Data) -> Data { Data(Insecure.MD5.hash(data: data)) }

    /// The newest PDFs' own: long, so that trying many passwords takes its time (algorithm 2.B). Only one round in the first of them.
    static func of(_ word: Data, _ salt: Data, _ user: Data, _ revision: Int) throws -> Data {
        var k = Data(SHA256.hash(data: word + salt + user))
        if revision == 5 { return k }
        var round = 0, last = 0
        while round < 64 || last > round - 32 {
            let once = word + k + user
            var all = Data(capacity: once.count * 64)
            for _ in 0..<64 { all.append(once) }
            let mixed = try PdfAes.run(kCCEncrypt, all, key: Data(k.prefix(16)), iv: Data(k[16..<32]))
            switch mixed.prefix(16).reduce(0, { $0 + Int($1) }) % 3 {
            case 0: k = Data(SHA256.hash(data: mixed))
            case 1: k = Data(SHA384.hash(data: mixed))
            default: k = Data(SHA512.hash(data: mixed))
            }
            last = Int(mixed[mixed.count - 1])
            round += 1
        }
        return Data(k.prefix(32))
    }

    /// The same in both directions.
    static func rc4(_ data: Data, _ key: Data) -> Data {
        var s = (0..<256).map { UInt8($0) }, j = 0, i = 0
        let key = [UInt8](key)
        for i in 0..<256 {
            j = (j + Int(s[i]) + Int(key[i % key.count])) & 255
            s.swapAt(i, j)
        }
        var out = [UInt8](data)
        j = 0
        for n in out.indices {
            i = (i + 1) & 255
            j = (j + Int(s[i])) & 255
            s.swapAt(i, j)
            out[n] ^= s[(Int(s[i]) + Int(s[j])) & 255]
        }
        return Data(out)
    }
}
