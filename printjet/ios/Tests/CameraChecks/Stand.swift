import Foundation

// What the model needs of the app and of Combine, and a camera that writes made-up files.
#if !canImport(Combine)
protocol ObservableObject: AnyObject {}
@propertyWrapper struct Published<Value> { var wrappedValue: Value }
#endif

enum Tool: String, CaseIterable { case docScan, idCard, qr, measure, count, maths, receipt, sign, pages }
enum Shortcut { case passport, addPage }

struct Broken: Error {}

final class StandLens: CameraLens, @unchecked Sendable {
    var fails = false
    var takes = 0
    /// Holds a photo back until it is let go.
    var holds = false
    func take(to file: URL, began: @escaping @MainActor () -> Void) async throws {
        takes += 1
        await began()
        while holds { try? await Task.sleep(nanoseconds: 2_000_000) }
        if fails { throw Broken() }
        try Data(repeating: 7, count: 1000).write(to: file)
    }
}

final class StandWork: CameraWork, @unchecked Sendable {
    var finds: Corners?
    var straightened = 0
    var refuses = false
    func paper(in file: URL, looks: Bool) async throws -> Corners? {
        guard let data = try? Data(contentsOf: file), data.first == 7 else { throw Broken() }
        return looks ? finds : nil
    }
    func straighten(_ file: URL, _ paper: Corners, to out: URL) async throws {
        if refuses { throw Broken() }
        straightened += 1
        try Data([7, 7]).write(to: out)
    }
}
