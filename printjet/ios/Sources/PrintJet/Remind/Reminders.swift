import Combine
import UIKit
import UserNotifications

/**
 The reminders of the documents as notifications of the iPhone. My files decides: whenever it changes
 and whenever PrintJet comes to the front, what waits is compared with what should (ReminderPlan.swift).
 */
@MainActor
final class Reminders: NSObject, ObservableObject {
    static let shared = Reminders()

    /// The document whose notification was tapped, until its screen opens.
    @Published var opens: String?
    /// The iPhone was told not to show PrintJet's notifications: no reminder can come.
    @Published private(set) var isRefused = false
    private var watching: AnyCancellable?
    private var work: Task<Void, Never>?
    private var again = false

    private static let finished = "finished/"
    private nonisolated static let doc = "doc", time = "at"

    /// Before PrintJet has started: a tap on a notification may be what starts it.
    func begin() {
        guard !DemoMode.isOn else { return isRefused = DemoMode.screen?.hasSuffix("-refused") == true }
        UNUserNotificationCenter.current().delegate = self
        watching = Library.shared.$tree.sink { [weak self] _ in self?.plan() }
    }

    /// PrintJet came to the front.
    func wake() {
        guard !DemoMode.isOn else { return }
        plan()
        // They are about work that can be seen now.
        Task {
            let center = UNUserNotificationCenter.current(), shown = await center.deliveredNotifications().map(\.request.identifier)
            center.removeDeliveredNotifications(withIdentifiers: shown.filter { $0.hasPrefix(Self.finished) })
        }
    }

    // MARK: - What waits

    private func plan() {
        again = true
        guard work == nil else { return }
        work = Task {
            while again {
                again = false
                await compare()
            }
            work = nil
        }
    }

    private func compare() async {
        let center = UNUserNotificationCenter.current()
        let waiting = await center.pendingNotificationRequests().compactMap(Self.note), wanted = ReminderPlan.of(Library.shared.tree)
        let (remove, add) = ReminderPlan.changes(waiting: waiting, wanted: wanted)
        if !remove.isEmpty { center.removePendingNotificationRequests(withIdentifiers: remove) }
        for note in add { try? await center.add(Self.request(note)) }
        // On a new iPhone My files comes back from the backup, but not that notifications are allowed. Not over a print or a question.
        if !wanted.isEmpty, UIApplication.shared.applicationState == .active, ScreenRoom.isFree, !ScreenRoom.printing, await center.notificationSettings().authorizationStatus == .notDetermined, await mayNotify() {
            for note in wanted { try? await center.add(Self.request(note)) }
        }
        await look()

        let shown = await center.deliveredNotifications().compactMap { Self.note($0.request) }
        let (gone, changed) = ReminderPlan.seen(shown, in: Library.shared.tree)
        if !gone.isEmpty { center.removeDeliveredNotifications(withIdentifiers: gone) }
        for note in changed { try? await center.add(Self.request(note, quiet: true)) }
    }

    /// [quiet]: in the place of one that is on the Lock Screen already, at once and without a sound.
    static func request(_ note: ReminderNote, quiet: Bool = false) -> UNNotificationRequest {
        let content = UNMutableNotificationContent()
        content.title = note.title
        content.body = note.text
        content.userInfo = [doc: note.doc, time: note.at.timeIntervalSince1970]
        if quiet { content.interruptionLevel = .passive } else { content.sound = .default }
        return UNNotificationRequest(identifier: note.id, content: content, trigger: quiet ? nil : trigger(note.at))
    }

    /// The moment itself, also if the iPhone is taken to another time zone, or counts its years in another way.
    static func trigger(_ at: Date) -> UNCalendarNotificationTrigger {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = .current
        var parts = calendar.dateComponents([.year, .month, .day, .hour, .minute, .second], from: at)
        parts.calendar = calendar
        parts.timeZone = calendar.timeZone
        return UNCalendarNotificationTrigger(dateMatching: parts, repeats: false)
    }

    nonisolated static func note(_ request: UNNotificationRequest) -> ReminderNote? {
        let info = request.content.userInfo
        guard request.identifier.hasPrefix(ReminderNote.mark), let id = info[doc] as? String, let at = info[time] as? Double else { return nil }
        return ReminderNote(doc: id, at: Date(timeIntervalSince1970: at), title: request.content.title, text: request.content.body)
    }

    // MARK: - Allowed or not

    /// Whether notifications can come; iOS asks the user if it never did.
    func mayNotify() async -> Bool {
        let center = UNUserNotificationCenter.current()
        if await center.notificationSettings().authorizationStatus == .notDetermined { _ = try? await center.requestAuthorization(options: [.alert, .sound]) }
        await look()
        return !isRefused
    }

    /// Asks nothing. The user may have changed it in the iPhone's settings.
    private func look() async {
        let now = await UNUserNotificationCenter.current().notificationSettings()
        let refused: Bool
        switch now.authorizationStatus {
        case .notDetermined: refused = false
        case .denied: refused = true
        // Allowed, but shown nowhere.
        default: refused = ![now.alertSetting, now.lockScreenSetting, now.notificationCenterSetting].contains(.enabled)
        }
        if refused != isRefused { isRefused = refused }
    }

    static func openSettings() {
        if let url = URL(string: UIApplication.openNotificationSettingsURLString) { UIApplication.shared.open(url) }
    }

    /// The document was opened: what has passed of its reminder is over. A full iPhone keeps it until the next time.
    func opened(_ doc: Doc) {
        guard let reminder = doc.reminder, case let left = reminder.left(), left != reminder else { return }
        _ = try? Library.shared.change { try $0.update(doc.id) { $0.reminder = left } }
    }

    // MARK: - Work that has ended

    /// Tells that long work has ended while PrintJet wasn't in front. It never asks whether it may.
    func ended(_ words: (title: String, text: String), doc: String? = nil) {
        guard !DemoMode.isOn, UIApplication.shared.applicationState == .background else { return }
        let time = BackgroundTime("Notification")
        Task {
            defer { time.end() }
            let center = UNUserNotificationCenter.current()
            guard await center.notificationSettings().authorizationStatus == .authorized else { return }
            let content = UNMutableNotificationContent()
            content.title = words.title
            content.body = words.text
            content.sound = .default
            if let doc { content.userInfo = [Self.doc: doc] }
            try? await center.add(UNNotificationRequest(identifier: Self.finished + UUID().uuidString, content: content, trigger: nil))
        }
    }

    /// The same for a conversion, whose document opens with a tap.
    func ended(_ conversion: Conversion, from: [Doc]) {
        let tree = Library.shared.tree, secret = from.contains(where: tree.isPrivate)
        switch conversion.stage {
        case .running: break
        case .done(let made): ended(FinishedWords.converted(secret || tree.isPrivate(made.doc) ? nil : made.doc.name, conversion.change), doc: made.doc.id)
        case .failed: ended(FinishedWords.notConverted(secret ? nil : conversion.name))
        }
    }
}

extension Reminders: UNUserNotificationCenterDelegate {
    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification, withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void) {
        // What has ended can be seen; a reminder is wanted at its time wherever the user is.
        guard Self.note(notification.request) != nil else { return completionHandler([]) }
        completionHandler(notification.request.trigger == nil ? [.list] : [.banner, .list, .sound])
    }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse, withCompletionHandler completionHandler: @escaping () -> Void) {
        let id = response.notification.request.content.userInfo[Self.doc] as? String
        if response.actionIdentifier == UNNotificationDefaultActionIdentifier, let id {
            Task { @MainActor in
                StartScreen.isTaken = true
                // Its own message about the same file isn't needed any more.
                if Conversions.shared.now?.result?.doc.id == id { Conversions.shared.seen() }
                Locks.shared.whenOpen { Reminders.shared.opens = id }
            }
        }
        completionHandler()
    }
}
