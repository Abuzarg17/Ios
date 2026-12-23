import Foundation

// As much of the iPhone and of PrintJet as ListenModel and TranslateModel ask for, so that they run in
// their checks. A check can stop the work at a place ([Phone.at]) and see what becomes of it.

enum Phone {
    /// Called where work begins, with its name.
    @MainActor static var at: (String) async -> Void = { _ in }
    /// The passwords of PDFs, by their names.
    nonisolated(unsafe) static var passwords: [String: String] = [:]

    /// Waits until everything that was begun is over.
    static func rest() async { for _ in 0..<40 { try? await Task.sleep(for: .milliseconds(5)) } }
}

extension URL {
    /// The drafts of a check don't belong in the folder of anybody's apps.
    static var applicationSupportDirectory: URL { ToolFolder.root }
}

protocol ObservableObject: AnyObject {}
@propertyWrapper struct Published<T> { var wrappedValue: T }

@MainActor
final class UIApplication {
    static let shared = UIApplication()
    var isIdleTimerDisabled = false
}

struct NWPathMonitor: AsyncSequence, AsyncIteratorProtocol {
    enum Status { case satisfied, unsatisfied }
    struct Path { var status = Status.satisfied }
    typealias Element = Path
    func next() async -> Path? { Path() }
    func makeAsyncIterator() -> NWPathMonitor { self }
}

/// A page for each line of the file.
final class PDFDocument {
    let lines: [String]
    let allowsCopying = true
    init(_ file: URL) throws { lines = try String(contentsOf: file, encoding: .utf8).components(separatedBy: "\n") }
    var pageCount: Int { lines.count }
    func page(at i: Int) -> String? { lines[i] }
}

func autoreleasepool<T>(_ work: () throws -> T) rethrows -> T { try work() }

// MARK: - Of PrintJet

struct Corners: Hashable {}

enum DemoMode {
    static let isOn = false
    static let screen: String? = nil
}

@MainActor
final class Library {
    static let shared = Library()
    let store = LibraryStore(dir: ToolFolder.new())
    var tree: DocTree { store.tree }
    subscript(id: String?) -> Doc? { tree[id] }
    func file(of doc: Doc) -> URL { store.file(of: doc) }
    @discardableResult func change<T>(_ by: (LibraryStore) throws -> T) throws -> T { try by(store) }
    func place(for kind: AutoFolder, from: [Doc] = []) throws -> String? { try from.first?.folder ?? change { try $0.folderFor(kind) } }
    nonisolated static func isFull(_ error: Error) -> Bool { false }
}

enum ToolFolder {
    static let root = FileManager.default.temporaryDirectory.appendingPathComponent("printjet-translate-\(ProcessInfo.processInfo.processIdentifier)", isDirectory: true)
    static func holds(_ file: URL) -> Bool { file.standardizedFileURL.path.hasPrefix(root.standardizedFileURL.path + "/") }
    static func new() -> URL {
        let dir = root.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }
}

@MainActor
enum ToolCopies {
    static var noted: [URL] = []
    static func chosen(_ files: [ToolFile]) { noted += files.map(\.url) }
}

@MainActor
final class Locks {
    static let shared = Locks()
    /// The tools that are open on a tab.
    var open: Set<Tool> = []
    func shows(_ tool: Tool) -> Bool { open.contains(tool) }
}

enum ToolJob { static func sentence(_ error: Error) -> String { error.localizedDescription } }

@MainActor
struct BackgroundTime {
    init(_ name: String) {}
    func end() {}
}

func aside<T>(_ work: @escaping () throws -> T) async throws -> T {
    await Phone.at("aside")
    return try work()
}

struct LockedPdf: Error { var wrong = false }

enum PdfFile {
    static func open(_ file: URL, password: String = "") throws -> PDFDocument {
        if let needed = Phone.passwords[file.lastPathComponent], needed != password { throw LockedPdf(wrong: !password.isEmpty) }
        return try PDFDocument(file)
    }
    static func write(pictures: [URL], to file: URL) throws { try Data("\(pictures.count) photos".utf8).write(to: file) }
}

enum DocText {
    static func read(_ file: URL) async throws -> [String] { [try String(contentsOf: file, encoding: .utf8)] }
    static func image(of page: String) -> String? { page }
}

enum ListenPages {
    static func read(_ doc: PDFDocument, most: Int = .max, known: [Int: String] = [:], recognising: @escaping @MainActor (Int, Int) -> Void, found: @escaping @MainActor (Int, String) -> Void) async throws -> [String] { Array(doc.lines.prefix(most)) }
}

enum AIPictures {
    static func of(_ picture: URL, in folder: URL) throws -> (attachment: Attachment, Void) { try of("photo", in: folder) }
    static func of(_ picture: String, in folder: URL) throws -> (attachment: Attachment, Void) {
        let file = folder.appendingPathComponent("page.jpg")
        try Data(picture.utf8).write(to: file)
        return (Attachment(file: file, mime: Attachment.jpeg), ())
    }
}

enum HtmlPdf {
    static func write(_ html: String, to file: URL, style: String) async throws {
        await Phone.at("pdf")
        try Task.checkCancellation()
        try Data(html.utf8).write(to: file)
    }
}
