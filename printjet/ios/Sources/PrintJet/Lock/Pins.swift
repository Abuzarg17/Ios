import CommonCrypto
import Foundation

/// PINs as they are kept: a slow hash with a random salt, "rounds:salt:hash", never the PIN itself.
/// Two kept forms of the same PIN differ. A copied document has the same kept form.
enum Pins {
    static let length = 4
    private static let rounds = 100_000

    /// Takes a moment: not on the main thread.
    static func keep(_ pin: String) -> String {
        let salt = (0..<16).map { _ in UInt8.random(in: 0...255) }
        return "\(rounds):\(Data(salt).base64EncodedString()):\(Data(hash(pin, salt, rounds)).base64EncodedString())"
    }

    /// False too if there is no PIN, or [kept] isn't one of ours.
    static func matches(_ pin: String, _ kept: String?) -> Bool {
        let parts = (kept ?? "").split(separator: ":", omittingEmptySubsequences: false).map(String.init)
        guard parts.count == 3, let rounds = Int(parts[0]), (1...10_000_000).contains(rounds),
              let salt = Data(base64Encoded: parts[1]), let old = Data(base64Encoded: parts[2]), old.count == 32 else { return false }
        // Every byte is looked at, so the time doesn't tell how much of it was right.
        return zip(old, hash(pin, [UInt8](salt), rounds)).reduce(UInt8(0)) { $0 | ($1.0 ^ $1.1) } == 0
    }

    private static func hash(_ pin: String, _ salt: [UInt8], _ rounds: Int) -> [UInt8] {
        var out = [UInt8](repeating: 0, count: 32)
        let status = CCKeyDerivationPBKDF(CCPBKDFAlgorithm(kCCPBKDF2), pin, pin.utf8.count, salt, salt.count, CCPseudoRandomAlgorithm(kCCPRFHmacAlgSHA256), UInt32(rounds), &out, out.count)
        // It fails only for arguments that make no sense. A hash of zeros would open to every PIN.
        precondition(status == 0, "PIN not hashed")
        return out
    }
}
