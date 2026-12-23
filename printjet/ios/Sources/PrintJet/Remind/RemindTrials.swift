import SwiftUI
import UserNotifications

/// What only an iPhone can try of the reminders (Tools/ToolChecks.swift). Nothing asks for a permission.
@MainActor
enum RemindTrials {
    private struct Wrong: Error, CustomStringConvertible { var description: String }

    static let all: [(String, @MainActor () async throws -> Void)] = [
        ("reminders ring at their time", times),
        ("the beginning of a scan is read, and no more", beginning),
        ("the certificate of the paper saved", certificate),
    ]

    private static func times() async throws {
        for days in [1, 45, 100, 200, 330] {
            guard let day = Calendar.current.date(byAdding: .day, value: days, to: Date()) else { continue }
            let at = ReminderForm.usualTime(day), note = ReminderNote(doc: "a", at: at, title: "Lease", text: "Sign it"), request = Reminders.request(note)
            guard let rings = (request.trigger as? UNCalendarNotificationTrigger)?.nextTriggerDate() else { throw Wrong(description: "in \(days) days: never") }
            if abs(rings.timeIntervalSince(at)) >= 1 { throw Wrong(description: "in \(days) days: \(rings), not \(at)") }
            if Reminders.note(request) != note { throw Wrong(description: "read back as \(String(describing: Reminders.note(request)))") }
        }
    }

    private static func certificate() async throws {
        for dark in [false, true] {
            guard let picture = EcoCertificate(pages: 1234, level: .youngTree, dark: dark).picture(), let cg = picture.cgImage else { throw Wrong(description: "no picture") }
            if cg.width != 1080 || cg.height != 1350 { throw Wrong(description: "\(cg.width) × \(cg.height)") }
            let file = try EcoCertificate.file(picture)
            defer { try? FileManager.default.removeItem(at: file.deletingLastPathComponent()) }
            guard UIImage(contentsOfFile: file.path) != nil else { throw Wrong(description: "its file can't be read") }
        }
    }

    private static func beginning() async throws {
        let dir = ToolFolder.new(), file = dir.appendingPathComponent("a.pdf")
        defer { try? FileManager.default.removeItem(at: dir) }
        try DemoFiles.page((1...30).map { ("Page \($0)", (1...12).map { _ in "The rent is 740 a month, payable on the third working day." }) }).write(to: file)
        let text = try await ScanInsights.beginning(ToolFile(url: file), beside: dir.appendingPathComponent("none"))
        if text.count != ScanBeginning.most || !text.contains("Page 1") || text.contains("Page 3") { throw Wrong(description: "\(text.count) letters: \(text.prefix(60))") }
    }
}
