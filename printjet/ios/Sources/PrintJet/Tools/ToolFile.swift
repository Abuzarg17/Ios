import PhotosUI
import SwiftUI
import UniformTypeIdentifiers

/// A document a tool works on: one of My files, or a copy of one from elsewhere.
struct ToolFile: Identifiable, Hashable {
    var id = UUID()
    var url: URL
    /// Without extension.
    var name: String
    var kind: DocKind
    /// It in My files, if it is from there.
    var doc: Doc?
    /// The paper or card in a photo of PrintJet's camera, from 0 to 1 of the upright picture's width and height.
    var corners: Corners?

    init(url: URL, name: String? = nil, kind: DocKind? = nil) {
        self.url = url
        self.name = name ?? url.deletingPathExtension().lastPathComponent
        self.kind = kind ?? .of(url.pathExtension)
    }

    @MainActor
    init(_ doc: Doc) {
        self.init(url: Library.shared.file(of: doc), name: doc.name, kind: doc.kind)
        self.doc = doc
    }

    /// What My files says about it now; nil if it isn't from there or is gone.
    @MainActor
    var current: Doc? { Library.shared[doc?.id] }

    /// Where it is now: a document can get another name while a tool has it open. What a tool made from one stays where it is.
    @MainActor
    var now: URL { ToolFolder.holds(url) ? url : current.map { Library.shared.file(of: $0) } ?? url }
}

/// Folders for what tools are given and make on the way; those of an earlier run go when PrintJet starts.
enum ToolFolder {
    private static let root = FileManager.default.temporaryDirectory.appendingPathComponent("PrintJetTools", isDirectory: true)

    static func sweep() { try? FileManager.default.removeItem(at: root) }

    static func holds(_ file: URL) -> Bool { file.standardizedFileURL.path.hasPrefix(root.standardizedFileURL.path + "/") }

    static func new() -> URL {
        let dir = root.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    /// A copy of a file from another app, under its own name: the original may be out of reach later.
    static func copy(_ url: URL) throws -> URL {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        let to = new().appendingPathComponent(url.lastPathComponent)
        var problem: NSError?, failed: Error?
        // Waits for a file that is still in iCloud.
        NSFileCoordinator().coordinate(readingItemAt: url, options: .withoutChanges, error: &problem) { there in
            do { try FileManager.default.copyItem(at: there, to: to) } catch { failed = error }
        }
        if let error = problem ?? failed { throw error }
        return to
    }
}

extension DocKind {
    /// What the file picker offers for this kind.
    var types: [UTType] {
        switch self {
        case .pdf: [.pdf]
        case .picture: [.image]
        case .text: [.plainText, .html, .xml, .text]
        case .media: [.audio, .movie]
        case .other: [.data]
        case .word, .excel, .slides, .archive: extensions.compactMap { UTType(filenameExtension: $0) }
        }
    }
}

enum ToolImport {
    /// Files chosen in the Files app, as copies. Throws a sentence for the user.
    static func files(_ urls: [URL]) async throws -> [ToolFile] {
        try await Task.detached(priority: .userInitiated) {
            try urls.map { url in
                do { return ToolFile(url: try ToolFolder.copy(url)) } catch {
                    throw LibraryError(Library.isFull(error) ? "The iPhone is full. Make some room, then try again." : "“\(url.lastPathComponent)” can't be opened.")
                }
            }
        }.value
    }

    /// Pictures from the photo library, as they are stored there, in the order they were chosen. Those that can't be read are left out, unless it is all of them.
    static func photos(_ items: [PhotosPickerItem]) async throws -> [ToolFile] {
        var out: [ToolFile] = []
        for (i, item) in items.enumerated() {
            guard let url = await PhotoImport.file(item) else { continue }
            out.append(ToolFile(url: url, name: items.count == 1 ? "Photo" : "Photo \(i + 1)", kind: .picture))
        }
        if out.isEmpty, !items.isEmpty { throw LibraryError(missing(items.count, of: items.count)) }
        return out
    }

    /// What is said about photos that couldn't be loaded.
    static func missing(_ count: Int, of all: Int) -> String {
        all == 1 ? "This photo can't be opened. It may still be in iCloud." : "\(count) of \(all) photos can't be opened. They may still be in iCloud."
    }
}
