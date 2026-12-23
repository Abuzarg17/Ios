import UIKit

/// Time to finish something after the user has left PrintJet: iOS gives about half a minute. [end] has to be called.
@MainActor
final class BackgroundTime {
    private var id = UIBackgroundTaskIdentifier.invalid

    init(_ name: String) {
        // iOS closes an app that keeps its task when the time is over.
        id = UIApplication.shared.beginBackgroundTask(withName: name) { MainActor.assumeIsolated { self.end() } }
    }

    func end() {
        guard id != .invalid else { return }
        UIApplication.shared.endBackgroundTask(id)
        id = .invalid
    }
}

/// Waits for [seconds] in which PrintJet really runs, for a time limit: a clock goes on while iOS has stopped the app.
func waitAwake(_ seconds: Int) async throws { for _ in 0..<seconds { try await Task.sleep(for: .seconds(1)) } }
