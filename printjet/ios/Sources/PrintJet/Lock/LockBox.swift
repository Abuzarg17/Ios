import Foundation
import Security

/// The PINs of the app and of the Safe in the iPhone's Keychain, on this iPhone only: a backup doesn't take them to another one.
enum LockBox {
    enum Found {
        case state(LockState)
        case none
        /// They are there, but can't be read: the iPhone is locked, or its Keychain has a problem.
        case notNow
    }

    private static let query: [CFString: Any] = [kSecClass: kSecClassGenericPassword, kSecAttrService: "PrintJet PINs", kSecAttrAccount: "state"]

    /// Is there as long as this installation: iOS removes it with the app, but not what is in the Keychain.
    private static var mark: URL { URL.applicationSupportDirectory.appending(path: "pins-installed", directoryHint: .notDirectory) }

    /// Is there once a PIN was saved. Without it, a Keychain that can't be read has nothing to keep anybody out for.
    private static var used: URL { URL.applicationSupportDirectory.appending(path: "pins-used", directoryHint: .notDirectory) }

    private static func setMark(_ mark: URL) -> Bool {
        let files = FileManager.default
        if files.fileExists(atPath: mark.path) { return true }
        try? files.createDirectory(at: mark.deletingLastPathComponent(), withIntermediateDirectories: true)
        return files.createFile(atPath: mark.path, contents: Data())
    }

    /// PINs of an installation that was deleted, and its files with it, would lock a new one that knows nothing of them.
    static func forgetEarlier(_ library: URL) {
        let files = FileManager.default, isNew = !["index.json", "safe.json"].contains { files.fileExists(atPath: library.appendingPathComponent($0).path) }
        if isNew, !files.fileExists(atPath: mark.path) { SecItemDelete(query as CFDictionary) }
        _ = setMark(mark)
    }

    /// What can't be understood counts as none: a PIN that can't be checked would keep its owner out for good.
    static func load() -> Found {
        var asked = query, item: CFTypeRef?
        asked[kSecReturnData] = true
        asked[kSecMatchLimit] = kSecMatchLimitOne
        switch SecItemCopyMatching(asked as CFDictionary, &item) {
        case errSecSuccess:
            guard let data = item as? Data, let state = try? JSONDecoder().decode(LockState.self, from: data) else { return .none }
            return .state(state)
        case errSecItemNotFound: return .none
        // Never "none" where there were some: PrintJet would start open, and the next change would write over them.
        default: return FileManager.default.fileExists(atPath: used.path) ? .notNow : .none
        }
    }

    static func save(_ state: LockState) throws {
        // Without it the next start would take the PINs for those of an earlier installation.
        guard setMark(mark), setMark(used), let data = try? JSONEncoder().encode(state) else { throw LibraryError("The PIN couldn't be saved. The iPhone may be full.") }
        let new: [CFString: Any] = [kSecValueData: data, kSecAttrAccessible: kSecAttrAccessibleWhenUnlockedThisDeviceOnly]
        var status = SecItemUpdate(query as CFDictionary, new as CFDictionary)
        if status == errSecItemNotFound { status = SecItemAdd(query.merging(new) { $1 } as CFDictionary, nil) }
        guard status == errSecSuccess else { throw LibraryError("The PIN couldn't be saved. Try again.") }
    }
}
