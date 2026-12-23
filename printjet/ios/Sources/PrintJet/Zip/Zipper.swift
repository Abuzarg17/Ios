import Foundation

/// A file to pack, and its place in the archive: "Bills/March.pdf". Without a [file] it is an empty folder.
struct ZipPacked {
    var path: String
    var file: URL?
}

/// Packs files into a ZIP, with a password if wanted.
enum Zipper {
    /// Packed already: once more would only take time.
    private static let packed: Set<String> = ["jpg", "jpeg", "png", "heic", "heif", "webp", "gif", "zip", "docx", "xlsx", "pptx", "gz", "tgz", "7z", "rar", "mp3", "m4a", "mp4", "mov"]

    /**
     Writes [out]. [step] hears how far it is, 0 to 1: throwing there stops it. Throws a sentence for
     the user; then nothing is left. A name that is there already gets "_1", "_2"…
     */
    static func pack(_ files: [ZipPacked], to out: URL, password: String? = nil, step: (Double) throws -> Void = { _ in }) throws {
        func values(_ file: URL) -> [FileAttributeKey: Any] { (try? FileManager.default.attributesOfItem(atPath: file.path)) ?? [:] }
        func size(_ file: URL) -> Int64 { (values(file)[.size] as? NSNumber)?.int64Value ?? 0 }
        let folder = out.deletingLastPathComponent()
        let total = files.reduce(Int64(0)) { $0 + ($1.file.map(size) ?? 0) }
        try ZipRoom.check(folder, total)
        var writer: ZipWriter?
        do {
            let zip = try ZipWriter(out, password: password)
            writer = zip
            var taken: Set<String> = [], done: Int64 = 0
            for f in files {
                guard let file = f.file else {
                    if taken.insert(f.path.lowercased() + "/").inserted { try zip.addFolder(f.path) }
                    continue
                }
                let whole = size(file)
                var here: Int64 = 0
                try zip.add(free(f.path, &taken), file: file, packed.contains(file.pathExtension.lowercased()) ? .stored : .deflated, date: values(file)[.modificationDate] as? Date) {
                    try step(total == 0 ? 1 : min(1, Double(done + min(here, whole)) / Double(total)))
                    here += Int64(ZipWriter.piece)
                }
                done += whole
            }
            try step(1)
            try zip.close()
        } catch {
            writer?.abandon()
            if error is CancellationError || error is LibraryError { throw error }
            throw LibraryError(ZipRoom.isShort(folder) ? ZipRoom.message : "The ZIP couldn't be made. Try again.")
        }
    }

    /// The same with a number if a file of this name is there: large and small letters are the same on most computers.
    private static func free(_ path: String, _ taken: inout Set<String>) -> String {
        if taken.insert(path.lowercased()).inserted { return path }
        let slash = path.lastIndex(of: "/").map { path.index(after: $0) } ?? path.startIndex, name = path[slash...]
        let dot = name.lastIndex(of: ".").flatMap { $0 > name.startIndex ? $0 : nil } ?? path.endIndex
        var n = 1
        while true {
            let next = "\(path[..<dot])_\(n)\(path[dot...])"
            if taken.insert(next.lowercased()).inserted { return next }
            n += 1
        }
    }
}
