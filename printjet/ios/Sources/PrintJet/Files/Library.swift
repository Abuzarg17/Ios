import SwiftUI

/**
 My files for the screens: the list as it is now, and every change to it. All of it runs on the main
 thread; that is quick there, as the iPhone's file system clones a file instead of copying its bytes.
 */
@MainActor
final class Library: ObservableObject {
    /// The sample screens have files of their own (Files/DemoFiles.swift).
    static let shared = Library(dir: DemoMode.isOn ? DemoFiles.folder() : home)

    /// Part of the iPhone's backup, as the owner wants it: the documents come back on a new phone.
    static var home: URL { URL.applicationSupportDirectory.appending(path: "My files", directoryHint: .isDirectory) }

    @Published private(set) var tree: DocTree
    /// What went wrong with a change, for the alert of the screen in front.
    @Published var problem: String?
    let store: LibraryStore

    init(dir: URL) {
        store = LibraryStore(dir: dir, shelter: Self.shelter, pagesIn: Self.pages)
        tree = store.tree
    }

    /// Before the iPhone was unlocked for the first time, the list couldn't be read.
    func reopen() {
        guard store.isClosed else { return }
        store.reopen()
        tree = store.tree
    }

    /// The Safe isn't in the iPhone's backup, and its files can't be opened while the iPhone is locked.
    /// (One that is open already can still be read then, as for a print job.)
    nonisolated static var shelter: LibraryStore.Shelter {
        LibraryStore.Shelter(set: { url, on in
            var values = URLResourceValues(), at = URL(fileURLWithPath: url.path)
            values.isExcludedFromBackup = on
            try at.setResourceValues(values)
            // The two lists are read when PrintJet starts, which can be with the iPhone locked.
            guard url.pathExtension.isEmpty else { return }
            let files = FileManager.default, kind = on ? FileProtectionType.completeUnlessOpen : .completeUntilFirstUserAuthentication
            // Not worth failing for: PrintJet's own PIN is before them in any case.
            for path in [url.path] + ((try? files.subpathsOfDirectory(atPath: url.path)) ?? []).map({ url.path + "/" + $0 }) { try? files.setAttributes([.protectionKey: kind], ofItemAtPath: path) }
        }, isSet: { url in
            (try? URL(fileURLWithPath: url.path).resourceValues(forKeys: [.isExcludedFromBackupKey]))?.isExcludedFromBackup == true
        })
    }

    /// 0 for a file without pages, or locked with a password.
    nonisolated static func pages(in file: URL) -> Int {
        guard file.pathExtension.lowercased() == "pdf", let pdf = CGPDFDocument(file as CFURL), pdf.isUnlocked else { return 0 }
        return pdf.numberOfPages
    }

    subscript(id: String?) -> Doc? { tree[id] }

    func file(of doc: Doc) -> URL { store.file(of: doc) }

    /// Whether the pages of a scan lie beside it, to be changed again. An ID card counts as scanned too, but has none.
    func hasScan(_ doc: Doc?) -> Bool { doc.map { $0.scanned && LibraryStore.hasScan(store.side(of: $0)) } ?? false }

    /// Whether Edit PDF put things on it that can still be changed there.
    func isEdited(_ doc: Doc?) -> Bool { doc.map { FileManager.default.fileExists(atPath: store.side(of: $0).appendingPathComponent(EditKept.folder).path) } ?? false }

    /// Changes My files; a problem is thrown on, as a sentence for the user.
    @discardableResult
    func change<T>(_ by: (LibraryStore) throws -> T) throws -> T {
        let before = tree
        defer {
            tree = store.tree
            noteNames(before)
            hideNew(before)
        }
        do { return try by(store) } catch let error as LibraryError { throw error } catch {
            throw LibraryError(Self.isFull(error) ? "The iPhone is full. Make some room, then try again." : "That didn't work. Try again.")
        }
    }

    /// What became private with a change no longer shows where it was seen before: small pictures, Activity, the Lock Screen.
    private func hideNew(_ before: DocTree) {
        func secrets(_ tree: DocTree) -> Set<String> {
            guard tree.docs.contains(where: { $0.lock != nil || LibraryStore.isSafe($0.folder) }) else { return [] }
            return Set(tree.docs.filter { !$0.isFolder && tree.isPrivate($0) }.map(\.id))
        }
        let old = secrets(before), now = secrets(tree)
        guard old != now else { return }
        AskModel.shared.changed(gone: old.filter { tree[$0] == nil })
        let new = now.subtracting(old).compactMap { id in before[id] == nil ? nil : tree[id] }
        guard !new.isEmpty else { return }
        Thumbnails.forget()
        AppState.shared.hide(new)
        let ids = Set(new.map(\.id))
        TranslateModel.shared.hide(ids)
        GetTextModel.hide(ids)
        ScanInsights.shared.hide(ids)
    }

    /// Activity knows a print by the name that the document had then.
    private func noteNames(_ before: DocTree) {
        guard !AppState.shared.history.isEmpty else { return }
        for doc in tree.docs where !doc.isFolder { if let old = before[doc.id], old.name != doc.name { AppState.shared.renamed(old) } }
    }

    /// What a print of [docs] is made of.
    func origin(of docs: [Doc]) -> PrintOrigin {
        let secret = docs.map { tree[$0.id] ?? $0 }.filter(tree.isPrivate)
        return PrintOrigin(docs: secret.map(\.id), isPrivate: !secret.isEmpty)
    }

    /// The same for a file; nil if it isn't one of My files.
    func origin(of file: URL) -> PrintOrigin? {
        tree[file.deletingLastPathComponent().lastPathComponent].flatMap { doc in self.file(of: doc).standardizedFileURL == file.standardizedFileURL ? origin(of: [doc]) : nil }
    }

    /// The same for a change nothing waits for: a problem shows as an alert.
    func attempt(_ by: (LibraryStore) throws -> Void) {
        do { try change(by) } catch { problem = error.localizedDescription }
    }

    nonisolated static func isFull(_ error: Error) -> Bool {
        let e = error as NSError
        return e.domain == NSCocoaErrorDomain && e.code == NSFileWriteOutOfSpaceError || e.domain == NSPOSIXErrorDomain && e.code == Int(ENOSPC)
            || (e.userInfo[NSUnderlyingErrorKey] as? Error).map(isFull) == true
    }

    /// Where a new document goes that was made from [from]: beside the first of them, or into the
    /// folder PrintJet keeps for its kind.
    func place(for kind: AutoFolder, from: [Doc] = []) throws -> String? {
        if let beside = from.first(where: { tree[$0.id].map { !tree.isBinned($0) } == true }) { return tree[beside.id]?.folder }
        return try change { try $0.folderFor(kind) }
    }

    /// To open a document is to use it: "Recent" lists it first.
    func opened(_ doc: Doc) { _ = try? change { try $0.update(doc.id) { $0.used = Date() } } }

    func star(_ doc: Doc) { attempt { try $0.update(doc.id) { $0.starred.toggle() } } }

    /// Into the bin, or for good where [forGood].
    func delete(_ docs: [Doc], forGood: Bool = false) {
        attempt { store in
            let ids = docs.map(\.id)
            if forGood { try store.delete(ids) } else { try store.bin(ids) }
        }
    }
}

extension View {
    /// Shows what went wrong with a change to My files. On the root of each presentation.
    func libraryProblems() -> some View { modifier(LibraryProblems()) }
}

private struct LibraryProblems: ViewModifier {
    @ObservedObject private var library = Library.shared

    func body(content: Content) -> some View {
        content.alert("My files", isPresented: Binding(get: { library.problem != nil }, set: { if !$0 { library.problem = nil } })) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(library.problem ?? "")
        }
    }
}
