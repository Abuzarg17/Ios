import AppIntents
import Foundation
#if !WIDGET_EXTENSION
import WidgetKit
#endif

/*
 Where the widgets and Control Center buttons take you in PrintJet. Compiled into the app and the
 widget extension. Home Screen widgets open `printjet://<destination>` links (PrintJetApp's
 onOpenURL); Control Center buttons run WidgetOpenIntent, which iOS runs in the app's process after
 bringing it forward. Both end in open(_:), which uses the App Intents' routing (AppState.route,
 Intents/IntentRouting.swift): Home comes forward and opens the photo picker, the file picker or
 the printer's scanner.

 The Control Center buttons can't run PrintPhotosIntent and the like directly: a control's intent
 must be compiled into the widget extension, and those use AppState, which only the app has.
 */
enum WidgetDestination: String, AppEnum, CaseIterable {
    case home, photos, documents, scan, testPage = "testpage"

    static var typeDisplayRepresentation: TypeDisplayRepresentation = "PrintJet screen"
    static var caseDisplayRepresentations: [WidgetDestination: DisplayRepresentation] = [
        .home: "Home",
        .photos: "Print photos",
        .documents: "Print a document",
        .scan: "Scan",
        .testPage: "Test page",
    ]

    static let scheme = "printjet"

    var url: URL { URL(string: "\(Self.scheme)://\(rawValue)")! }

    /// `printjet://photos` and the like; nil for anything else, including the web and text
    /// links (printjet://web, printjet://text), which WebText handles.
    init?(url: URL) {
        guard url.scheme?.lowercased() == Self.scheme else { return nil }
        let host = (url.host ?? "").lowercased()
        if host.isEmpty { self = .home; return }
        guard let destination = WidgetDestination(rawValue: host) else { return nil }
        self = destination
    }
}

/// The Control Center buttons: opens PrintJet at [target].
struct WidgetOpenIntent: OpenIntent {
    static var title: LocalizedStringResource = "Open in PrintJet"
    static var description = IntentDescription("Opens PrintJet ready to print photos, a document or a test page.")
    static var isDiscoverable: Bool { false }

    @Parameter(title: "Screen")
    var target: WidgetDestination

    init() { target = .home }
    init(target: WidgetDestination) { self.target = target }

    @MainActor
    func perform() async throws -> some IntentResult {
        #if !WIDGET_EXTENSION
        target.open(AppState.shared)
        #endif
        return .result()
    }
}

#if !WIDGET_EXTENSION
extension WidgetDestination {
    /// Shows the screen. A job under way stays on screen (IntentRoutes drops the route).
    @MainActor
    func open(_ state: AppState) { Locks.shared.whenOpen { show(state) } }

    @MainActor
    private func show(_ state: AppState) {
        switch self {
        case .home: break
        case .photos: state.route = .photos
        case .documents: state.route = .documents
        // The printer's own scanner (eSCL), like Home's Scan tile.
        case .scan: state.route = .printerScan
        case .testPage:
            if state.document == nil { state.openTestPage() }
        }
    }
}

/// Asks the widgets to look at the printer again, after a job finished. iOS doesn't count
/// reloads from an app in the foreground against the widgets' daily budget.
enum WidgetReload {
    static func all() { WidgetCenter.shared.reloadAllTimelines() }
}
#endif
