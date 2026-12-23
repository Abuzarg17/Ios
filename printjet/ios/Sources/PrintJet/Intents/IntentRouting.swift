import SwiftUI
import UIKit
import VisionKit

/// A screen an App Intent (Siri, Shortcuts, the Action button) asks the app to show. Set on
/// AppState.route; RootView brings Home forward and HomeView opens the screen.
enum AppRoute: Hashable {
    case photos
    case passport
    case scanDocument
    /// The file picker (the Home Screen widget's Docs button).
    case documents
    /// The printer's scanner, eSCL (the widget's and Control Center's Scan buttons).
    case printerScan
}

extension View {
    /// On RootView: brings Home forward for a route, and keeps the intents' printer list current.
    func routesToHome(tab: Binding<Tab>) -> some View { modifier(RouteToHome(tab: tab)) }

    /// On HomeView: opens the screen a route asks for.
    func intentRoutes(photos: Binding<Bool>, passport: Binding<Bool>, scan: Binding<Bool>,
                      documents: Binding<Bool> = .constant(false),
                      printerScan: Binding<Bool> = .constant(false)) -> some View {
        modifier(IntentRoutes(photos: photos, passport: passport, scan: scan, documents: documents,
                              printerScan: printerScan))
    }
}

private struct RouteToHome: ViewModifier {
    @EnvironmentObject private var state: AppState
    @Binding var tab: Tab

    func body(content: Content) -> some View {
        content
            .onAppear {
                show(state.route)
                IntentPrinterStore.remember(state.printers)
            }
            .onChange(of: state.route) { _, route in show(route) }
            .onChange(of: state.printers) { _, list in IntentPrinterStore.remember(list) }
    }

    private func show(_ route: AppRoute?) {
        guard route != nil else { return }
        tab = .home
        // A finished or untouched document makes way; a job under way stays (HomeView drops the route).
        switch state.job {
        case nil, .done?, .cancelled?: state.closeDocument()
        default: break
        }
    }
}

private struct IntentRoutes: ViewModifier {
    @EnvironmentObject private var state: AppState
    @Binding var photos: Bool
    @Binding var passport: Bool
    /// Pushes the document scanner (DocScan/DocScanView.swift).
    @Binding var scan: Bool
    /// The file picker.
    @Binding var documents: Bool
    /// Pushes the printer's scanner (Scan/ScanView.swift).
    @Binding var printerScan: Bool

    func body(content: Content) -> some View {
        content
            .onAppear { handle() }
            .onChange(of: state.route) { _, _ in handle() }
    }

    private func handle() {
        guard let route = state.route else { return }
        Task { @MainActor in
            // Lets the app finish opening (and a closing print screen go) before presenting.
            try? await Task.sleep(for: .milliseconds(600))
            guard state.route == route else { return }
            state.route = nil
            guard state.document == nil else { return }
            switch route {
            case .photos:
                passport = false
                photos = true
            case .passport:
                // Straight to the guided camera (Passport/Camera/).
                PassportView.requestCamera()
                passport = true
            case .scanDocument:
                // The scanner's review screen opens the camera itself, and explains when there is none.
                passport = false
                scan = true
            case .documents:
                passport = false
                documents = true
            case .printerScan:
                passport = false
                printerScan = true
            }
        }
    }
}
