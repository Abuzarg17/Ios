import Foundation

/**
 Files made from a private document to leave PrintJet, for the share sheet, the Files app or the
 print screen. Other copies stay in ToolFolder until the next start; these go as soon as they have
 been taken, and at the latest when PrintJet locks. Only what was made for that is noted here:
 never a document of My files, nor the files a tool still works with.
 */
@MainActor
enum Handover {
    private static var files: Set<URL> = []

    /// [urls] are given away now. Nothing happens to those that aren't in ToolFolder, or if nothing private is open.
    static func began(_ urls: [URL]) {
        guard Locks.shared.showsPrivate else { return }
        files.formUnion(urls.filter { $0.isFileURL && ToolFolder.holds($0) })
    }

    /// Their screen has closed. After a moment: their pages may still be counted, and another app may still be reading.
    static func ended(_ urls: [URL]) {
        let gone = files.intersection(urls)
        guard !gone.isEmpty else { return }
        Task {
            try? await Task.sleep(for: .seconds(3))
            remove(gone)
        }
    }

    /// [file] was made for the print screen, which has its own copy of it, or of what it is turned into.
    static func printed(_ file: URL, isRead: Bool) {
        guard ToolFolder.holds(file) else { return }
        files.insert(file)
        if isRead { remove([file]) }
    }

    /// PrintJet locks.
    static func clear() { remove(files) }

    private static func remove(_ gone: Set<URL>) {
        for file in gone.intersection(files) { try? FileManager.default.removeItem(at: file) }
        files.subtract(gone)
    }
}

/// Kept by a share sheet or a screen for saving: what it gives away.
@MainActor
final class GivenAway {
    private var files: [URL] = []

    nonisolated init() {}

    func began(_ files: [URL]) {
        self.files = files
        Handover.began(files)
    }

    func ended() { Handover.ended(files) }
}
