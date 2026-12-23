import SwiftUI
import UIKit

extension View {
    /// Opens the document whose notification was tapped, on top of what is open: no tool is closed for
    /// it. Around the tabs; [free] is false while the print screen covers them.
    func opensReminders(free: Bool, _ open: @escaping (Doc.ID) -> Void) -> some View { modifier(ReminderOpening(free: free, open: open)) }

    /// What happens when a document of My files is opened: what has passed of its reminder goes, and a date found in it is offered, once.
    func docOpened(_ id: String) -> some View { modifier(DocOpened(id: id)) }
}

private struct ReminderOpening: ViewModifier {
    var free: Bool
    var open: (Doc.ID) -> Void
    @ObservedObject private var reminders = Reminders.shared
    /// The user knows that it waits.
    @State private var told: String?

    private struct Wait: Equatable {
        var id: String?
        var free: Bool
    }

    func body(content: Content) -> some View {
        content.task(id: Wait(id: reminders.opens, free: free)) {
            guard let id = reminders.opens else { return }
            // PrintJet is just coming to the front.
            try? await Task.sleep(for: .milliseconds(600))
            guard !Task.isCancelled else { return }
            if told != id, !Locks.shared.isAppLocked, !free || !ScreenRoom.isFree {
                told = id
                ScreenRoom.say("Your document opens as soon as you close what is open here.")
            }
            guard free, await ScreenRoom.wait() else { return }
            (reminders.opens, told) = (nil, nil)
            open(id)
        }
    }
}

extension ScreenRoom {
    /// A short message on top of whatever is open. Not over another message: that one is answered first.
    static func say(_ text: String) {
        let window = UIApplication.shared.connectedScenes.compactMap { ($0 as? UIWindowScene)?.keyWindow }.first
        guard var top = window?.rootViewController else { return }
        while let next = top.presentedViewController { top = next }
        guard !(top is UIAlertController), !top.isBeingDismissed, !top.isBeingPresented else { return }
        let alert = UIAlertController(title: nil, message: text, preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: "OK", style: .default))
        top.present(alert, animated: true)
    }
}

private struct DocOpened: ViewModifier {
    var id: String
    @State private var found: ScanDate?
    @State private var offering = false
    @State private var setting: Setting?

    private struct Setting: Identifiable {
        var doc: Doc
        var suggested: DocReminder?
        var id: String { doc.id }
    }

    func body(content: Content) -> some View {
        content
            .task { await opened() }
            // On a view of its own: two alerts on one hide each other.
            .background {
                Color.clear
                    .alert(found?.kind.title ?? "", isPresented: $offering, presenting: found) { date in
                        Button("Set reminder") { answered(date); set(date) }
                        Button("Not now", role: .cancel) { answered(date) }
                    } message: { date in Text(Self.text(date)) }
                    .sheet(item: $setting) { one in ReminderView(doc: one.doc, suggested: one.suggested) { setting = nil }.themedPresentation() }
            }
    }

    private static func text(_ date: ScanDate) -> String {
        let day = date.day.date()?.formatted(date: .long, time: .omitted) ?? date.day.text
        return "\(day). PrintJet can remind you. Check the date: it was found by AI."
    }

    private func set(_ date: ScanDate) {
        guard let doc = Library.shared[id], let day = date.day.date() else { return }
        let new = Setting(doc: doc, suggested: DocReminder(at: ReminderForm.usualTime(day), text: date.kind.words))
        // The question has to be gone first.
        Task { if await ScreenRoom.wait() { setting = new } }
    }

    /// Stopped when something else comes on top of the document, and begun again when it is back.
    private func opened() async {
        let library = Library.shared
        guard let doc = library[id] else { return }
        if DemoMode.isOn { return await demo(doc) }
        library.opened(doc)
        Reminders.shared.opened(doc)
        guard ScanInsights.dates else { return }
        await ScanInsights.shared.ended(id)
        // Not under the print screen, where nobody would see it.
        repeat { guard await ScreenRoom.wait() else { return } } while ScreenRoom.printing
        guard let now = library[id], !library.tree.isBinned(now), now.reminder?.left() == nil, let next = ScanDates.next(ScanDates.kept(in: library.store.side(of: now))) else { return }
        found = next
        offering = true
    }

    /// It was seen, so it isn't offered again.
    private func answered(_ date: ScanDate) {
        let library = Library.shared
        guard !DemoMode.isOn, let doc = library[id] else { return }
        let left = ScanDates.kept(in: library.store.side(of: doc)).filter { $0 != date }
        try? library.store.beside(doc) { try ScanDates.keep(left, in: $0) }
    }

    /// `-PJScreen doc-reminder` and `doc-date`.
    private func demo(_ doc: Doc) async {
        try? await Task.sleep(for: .seconds(1))
        let soon = Calendar.current.date(byAdding: .day, value: 40, to: Date()) ?? Date()
        if ["doc-reminder", "doc-reminder-refused"].contains(DemoMode.screen) { setting = Setting(doc: doc, suggested: DocReminder(at: ReminderForm.usualTime(soon), text: "Give notice, or go on for another year")) }
        if DemoMode.screen == "doc-date" {
            found = ScanDate(kind: .contract, day: ScanDay(soon))
            offering = true
        }
    }
}
