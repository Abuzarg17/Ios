import SwiftUI

/// The copies of what was chosen on one screen, or was handed to it: they go when it is left.
@MainActor
final class ToolCopies: ObservableObject {
    private static var claims = ToolClaims()
    private var files: [URL] = []

    /// Notes that [files] were chosen with PickFiles, or made by one tool for the next; documents of My files are no copies.
    static func chosen(_ files: [ToolFile]) { claims.chosen(files.filter { $0.doc == nil || ToolFolder.holds($0.url) }.map(\.url)) }

    func claim(_ files: [ToolFile]) { claim(files.map(\.url)) }

    private func claim(_ files: [URL]) { self.files += Self.claims.claim(files.filter { !self.files.contains($0) }) }

    /**
     For work that goes on when its screen is left and isn't a [ToolJob], which is waited for anyway:
     nothing of [files] goes as long as someone keeps what comes back. In a closure: `withExtendedLifetime`.
     */
    static func hold(_ files: [URL]) -> ToolCopies {
        let new = ToolCopies()
        new.claim(files)
        return new
    }

    deinit {
        let files = files
        guard !files.isEmpty else { return }
        Task { @MainActor in await Self.release(files) }
    }

    private static func release(_ files: [URL]) async {
        claims.release(files)
        // The tool that takes this one's place may just be getting them, and what was begun is still at its end.
        repeat { try? await Task.sleep(for: .seconds(2)) } while ToolJob.running > 0 || AppState.shared.document != nil || WordImport.shared.converting != nil
        let free = claims.free(files)
        try? await aside {
            for file in free {
                try? FileManager.default.removeItem(at: file)
                // Its folder, if it was alone there.
                let folder = file.deletingLastPathComponent()
                if ToolFolder.holds(folder), (try? FileManager.default.contentsOfDirectory(atPath: folder.path))?.isEmpty == true { try? FileManager.default.removeItem(at: folder) }
            }
        }
    }
}

private struct ToolCopiesKey: EnvironmentKey { static let defaultValue: ToolCopies? = nil }

extension EnvironmentValues {
    /// Those of the screen this is on; nil outside of the screens that open on a tab.
    var toolCopies: ToolCopies? {
        get { self[ToolCopiesKey.self] }
        set { self[ToolCopiesKey.self] = newValue }
    }
}

/// A screen that gives back the copies chosen on it. [files]: what it was opened with.
struct OwnsCopies: ViewModifier {
    var files: [ToolFile]
    @StateObject private var copies = ToolCopies()

    func body(content: Content) -> some View {
        content
            .environment(\.toolCopies, copies)
            .onAppear { copies.claim(files) }
    }
}
