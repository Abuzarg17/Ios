import UIKit

/// A saved signature: black ink on nothing, in a PNG; [color] is what it is shown in.
struct Signature: Hashable, Identifiable {
    var file: URL
    var color: Argb
    /// In pixels.
    var width: Int
    var height: Int

    var id: URL { file }

    /// The ink in its colour, or in [other]; nil if the file can't be read. Off the main thread.
    func picture(_ other: Argb? = nil) -> UIImage? {
        guard let ink = UIImage(contentsOfFile: file.path(percentEncoded: false))?.cgImage else { return nil }
        return Self.tinted(ink, other ?? color)
    }

    /// Ink in another colour, as large as before.
    static func tinted(_ ink: CGImage, _ color: Argb) -> UIImage {
        let box = CGRect(x: 0, y: 0, width: ink.width, height: ink.height), format = UIGraphicsImageRendererFormat()
        format.scale = 1
        return UIGraphicsImageRenderer(size: box.size, format: format).image { page in
            UIImage(cgImage: ink).draw(in: box)
            color.ui.setFill()
            page.cgContext.setBlendMode(.sourceIn)
            page.cgContext.fill(box)
        }
    }
}

/// The saved signatures, newest first; only on this iPhone, and not in its backups. Not on the main thread.
enum SignatureStore {
    private static var folder: URL { URL.applicationSupportDirectory.appending(path: "Signatures", directoryHint: .isDirectory) }
    /// Added to a picture's name, on an empty file beside it: deleted.
    private static let gone = ".gone"

    static func list() -> [Signature] {
        let names = Set((try? FileManager.default.contentsOfDirectory(atPath: folder.path(percentEncoded: false))) ?? [])
        let found: [(Int, Signature)] = names.compactMap { name in
            guard !names.contains(name + gone), let m = name.wholeMatch(of: #/(\d+)_([0-9a-f]{8})_(\d+)x(\d+)\.png/#),
                  let time = Int(m.1), let color = UInt32(m.2, radix: 16), let width = Int(m.3), let height = Int(m.4) else { return nil }
            return (time, Signature(file: folder.appending(path: name), color: Argb(color), width: width, height: height))
        }
        return found.sorted { $0.0 > $1.0 }.map(\.1)
    }

    /// Keeps black ink on nothing, to be shown in [color].
    static func save(_ ink: CGImage, _ color: Argb) throws -> Signature {
        do {
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            var kept = folder, values = URLResourceValues()
            values.isExcludedFromBackup = true
            try? kept.setResourceValues(values)
            let name = String(format: "%lld_%08x_%dx%d.png", Int64(Date.now.timeIntervalSince1970 * 1000), color.value, ink.width, ink.height)
            guard let png = UIImage(cgImage: ink).pngData() else { throw CocoaError(.fileWriteUnknown) }
            try png.write(to: folder.appending(path: name), options: [.atomic, .completeFileProtectionUnlessOpen])
            return Signature(file: folder.appending(path: name), color: color, width: ink.width, height: ink.height)
        } catch { throw LibraryError("The signature couldn't be saved.") }
    }

    /**
     Off the list. Its picture goes only when PrintJet starts the next time: until then it can be
     brought [back], and pages being signed with it keep it.
     */
    static func delete(_ s: Signature) throws {
        do { try Data().write(to: mark(s)) } catch { throw LibraryError("The signature couldn't be deleted.") }
    }

    static func back(_ s: Signature) { try? FileManager.default.removeItem(at: mark(s)) }

    private static func mark(_ s: Signature) -> URL { s.file.deletingLastPathComponent().appending(path: s.file.lastPathComponent + gone) }

    /// When PrintJet starts, before anything can use what was deleted: that goes for good.
    static func cleanUp() {
        let files = (try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)) ?? []
        for mark in files where mark.lastPathComponent.hasSuffix(gone) {
            // The mark last: a picture without it would be back on the list.
            let picture = folder.appending(path: String(mark.lastPathComponent.dropLast(gone.count)))
            try? FileManager.default.removeItem(at: picture)
            if !FileManager.default.fileExists(atPath: picture.path(percentEncoded: false)) { try? FileManager.default.removeItem(at: mark) }
        }
    }
}
