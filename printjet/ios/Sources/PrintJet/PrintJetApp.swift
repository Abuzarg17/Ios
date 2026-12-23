import SwiftUI

@main
struct PrintJetApp: App {
    @StateObject private var state = AppState.shared

    init() {
        ThemeDemo.prepare()
        ToolFolder.sweep()
        SignatureStore.cleanUp()
        DemoAI.install()
    }

    var body: some Scene {
        WindowGroup {
            if let screen = DemoMode.screen, DemoMode.showsLiveActivity {
                LiveActivityGallery(screen: screen).appTheme()
            } else if DemoMode.showsWidgets {
                WidgetGallery()
            } else if DemoMode.screen?.hasPrefix("share-sheet") == true {
                ShareSheetDemo()
            } else if DemoMode.screen == "intent-check-printer" {
                IntentSnippetGallery()
            } else if DemoMode.screen == "word-checks" {
                WordChecksScreen().appTheme()
            } else if DemoMode.screen == "tool-checks" {
                ToolChecksScreen().appTheme()
            } else {
                RootView()
                    .environmentObject(state)
                    // Settings → Appearance: light or dark and the accent, everywhere (Theme/).
                    .appTheme()
                    // "Open in PrintJet" from Files, Mail and other apps; web links and text files;
                    // printjet://photos and the like from the widgets (WidgetLinks.swift).
                    .onOpenURL { url in
                        if let destination = WidgetDestination(url: url) {
                            destination.open(state)
                        } else {
                            WebText.shared.handle(url, state: state)
                        }
                    }
            }
        }
    }
}

enum Tab: Hashable { case home, files, printers, activity, settings }

/// Five tabs; an open document covers them with the print screen.
struct RootView: View {
    @EnvironmentObject private var state: AppState
    @Environment(\.scenePhase) private var phase
    @State private var tab = DemoMode.initialTab
    @StateObject private var home = Navigator(DemoMode.isOn ? DemoTools.home : [])
    @StateObject private var files = Navigator(DemoMode.isOn ? DemoTools.files : [])
    /// The print screen has stepped aside while its job runs on; the tab bar accessory brings it back.
    @State private var printHidden = false

    var body: some View {
        TabView(selection: $tab) {
            HomeView(tab: $tab, nav: home)
                .tabItem { Label("Home", systemImage: "house") }
                .tag(Tab.home)
            FilesTab(nav: files)
                .tabItem { Label("Files", systemImage: "folder") }
                .tag(Tab.files)
            PrintersView()
                .tabItem { Label("Printers", systemImage: "printer") }
                .tag(Tab.printers)
            ActivityView()
                .tabItem { Label("Activity", systemImage: "clock.arrow.circlepath") }
                .tag(Tab.activity)
            SettingsView()
                .tabItem { Label("Settings", systemImage: "gearshape") }
                .tag(Tab.settings)
        }
        .minimizingTabBar()
        .routesToHome(tab: $tab)
        .webTextComposer()
        // A Word file being converted covers the tabs (Word/WordViews.swift).
        .wordConversion()
        // How a conversion ended whose screen was left (Convert/ConvertView.swift).
        .convertNotice(isFree: state.document == nil) { doc in
            if tab != .home { tab = .files }
            (tab == .home ? home : files).open(.doc(doc.id))
        }
        .tabAccessory(isEnabled: printHidden && state.document != nil) {
            JobAccessory(job: state.job, title: state.document?.title ?? "", printer: state.selected?.displayName,
                         isShowing: printHidden, onOpen: { printHidden = false }, onClose: { state.closeDocument() })
        }
        .fullScreenCover(isPresented: Binding(
            get: { state.document != nil && !printHidden },
            set: { if !$0 && !printHidden { state.closeDocument() } }
        )) {
            PrintView()
                .environmentObject(state)
                .environment(\.hidePrintScreen, hidePrint)
                .themedPresentation()
        }
        // A newly opened document (or none) shows again.
        .onChange(of: state.document.map { ObjectIdentifier($0) }) { _, _ in printHidden = false }
        // A hidden job that went through: "Sent to printer" stays in the accessory for a moment,
        // then the job closes as Done would. A failed one stays until it is looked at.
        .task(id: printHidden ? state.job : nil) {
            guard printHidden, case .done(true, _)? = state.job else { return }
            try? await Task.sleep(for: .seconds(4))
            guard !Task.isCancelled, printHidden, case .done(true, _)? = state.job else { return }
            state.closeDocument()
        }
        .alert("Can't open file", isPresented: Binding(
            get: { state.openError != nil },
            set: { if !$0 { state.openError = nil } }
        )) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(state.openError ?? "")
        }
        .onChange(of: phase) { _, now in
            guard !DemoMode.isOn else { return }
            if now == .active { state.scan(); TextBackground.wake() } else if now == .background { state.stopScan(); TextBackground.pause() }
        }
        .onAppear {
            if DemoMode.isOn { DemoMode.apply(to: state) } else { state.scan(); TextBackground.wake() }
        }
    }

    /// Steps the print screen aside while a job runs, where the tab bar accessory can bring it back.
    private var hidePrint: (() -> Void)? {
        guard LiquidGlass.hasJobAccessory else { return nil }
        return { printHidden = true }
    }
}
