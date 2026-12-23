import ActivityKit
import UIKit

/// Starts, updates and ends the print job's Live Activity, and keeps the app running while a job
/// is prepared and sent after the user leaves it. App only: the widget extension just draws.
@MainActor
enum PrintActivityController {
    typealias State = PrintActivityAttributes.ContentState

    private static var activity: Activity<PrintActivityAttributes>?
    /// Updates go out one after another, so "Printed" never lands before "Sending".
    private static var queue: Task<Void, Never>?
    private static var background: UIBackgroundTaskIdentifier = .invalid

    /// A new job: replaces any earlier one, including a finished job's result still on the Lock
    /// Screen. iOS only starts Live Activities while the app is on screen.
    static func start(title: String, printer: String, state: State) {
        let earlier = Activity<PrintActivityAttributes>.activities
        activity = nil
        enqueue { for old in earlier { await old.end(nil, dismissalPolicy: .immediate) } }
        guard ActivityAuthorizationInfo().areActivitiesEnabled else { return }
        do {
            activity = try Activity.request(attributes: PrintActivityAttributes(title: title, printer: printer),
                                            content: content(state))
        } catch {
            NSLog("PrintJet: couldn't start the Live Activity: %@", "\(error)")
        }
    }

    /// Starts an activity for a job that has none (side 2 printed from Home after the user
    /// swiped the old one away), if the app is on screen. Otherwise the job's updates go to the
    /// one it has.
    static func startIfNeeded(title: String, printer: String, state: State) {
        guard activity == nil, UIApplication.shared.applicationState == .active else { return }
        start(title: title, printer: printer, state: state)
    }

    /**
     After a relaunch (opened by the user, or in the background by a Live Activity button):
     takes over the activity of the job waiting for side 2 and shows [waiting] on it. Activities
     of jobs the last run never finished (iOS closed PrintJet while sending) are removed, since
     nothing will update them. Finished jobs' results stay until their time is up.
     */
    static func resume(waiting: State?) {
        var orphans: [Activity<PrintActivityAttributes>] = []
        for running in Activity<PrintActivityAttributes>.activities
        where running.activityState == .active || running.activityState == .stale {
            if waiting != nil && activity == nil { activity = running } else { orphans.append(running) }
        }
        if !orphans.isEmpty {
            enqueue { for old in orphans { await old.end(nil, dismissalPolicy: .immediate) } }
        }
        if let waiting { update(waiting) }
    }

    static func update(_ state: State) {
        guard let activity else { return }
        let content = content(state)
        enqueue { await activity.update(content) }
    }

    /// The job is over: the result stays on the Lock Screen for [keep] seconds (15 minutes).
    static func finish(_ state: State, keep: TimeInterval = 15 * 60) {
        guard let activity else { return }
        self.activity = nil
        let content = ActivityContent(state: state, staleDate: nil)
        enqueue { await activity.end(content, dismissalPolicy: .after(Date().addingTimeInterval(keep))) }
    }

    /// Removes every PrintJet activity, including a finished job's result (a job cancelled at the
    /// printer after it showed "Printed").
    static func endAll() {
        let all = Activity<PrintActivityAttributes>.activities
        activity = nil
        enqueue { for old in all { await old.end(nil, dismissalPolicy: .immediate) } }
    }

    /// Removes those whose title is [private]; it can't be changed while one shows. A side 2 that waits is still offered in PrintJet.
    static func end(where private: (String) -> Bool) {
        let some = Activity<PrintActivityAttributes>.activities.filter { `private`($0.attributes.title) }
        guard !some.isEmpty else { return }
        if let activity, some.contains(where: { $0.id == activity.id }) { self.activity = nil }
        enqueue { for old in some { await old.end(nil, dismissalPolicy: .immediate) } }
    }

    /// The job was abandoned: removes the activity at once.
    static func endNow() {
        guard let activity else { return }
        self.activity = nil
        enqueue { await activity.end(nil, dismissalPolicy: .immediate) }
    }

    /// While a job is being prepared or sent, the activity goes stale after 3 minutes without
    /// news, so it says to open PrintJet instead of "Sending" forever if iOS stopped the app.
    private static func content(_ state: State) -> ActivityContent<State> {
        let busy = state.stage == .preparing || state.stage == .sending || state.stage == .cancelled
        return ActivityContent(state: state, staleDate: busy ? Date().addingTimeInterval(3 * 60) : nil)
    }

    private static func enqueue(_ work: @escaping () async -> Void) {
        let previous = queue
        queue = Task { @MainActor in
            await previous?.value
            await work()
        }
    }

    // MARK: - Background time

    /// Asks iOS for time to finish preparing and sending if the user leaves the app (about 30
    /// seconds; plenty for handing a PDF to AirPrint).
    static func holdBackground() {
        guard background == .invalid else { return }
        background = UIApplication.shared.beginBackgroundTask(withName: "Print job") {
            // Must end the task before returning, or iOS kills the app.
            MainActor.assumeIsolated { releaseBackground() }
        }
    }

    static func releaseBackground() {
        guard background != .invalid else { return }
        UIApplication.shared.endBackgroundTask(background)
        background = .invalid
    }
}
