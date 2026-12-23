import SwiftUI

@main
struct PrintJetApp: App {
    @StateObject private var state = AppState.shared

    init() {
        ThemeDemo.prepare()
        ToolFolder.sweep()
        _ = MathsStore.left()
        SignatureStore.cleanUp()
        DemoAI.install()
        Locks.shared.watch()
        Reminders.shared.begin()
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
            } else if DemoMode.screen == "tool-checks" || DemoMode.screen == "tool-checks-rest" {
                ToolChecksScreen(goesOn: DemoMode.screen == "tool-checks-rest").appTheme()
            } else {
                RootView()
                    .environmentObject(state)
                    .modifier(BehindLock())
                    // Settings → Appearance: light or dark and the accent, everywhere (Theme/).
                    .appTheme()
                    // "Open in PrintJet" from Files, Mail and other apps; web links and text files;
                    // printjet://photos and the like from the widgets (WidgetLinks.swift).
                    .onOpenURL { url in
                        StartScreen.isTaken = true
                        if url == PrintActivityAttributes.sideTwo {
                            state.openBacks()
                        } else if let destination = WidgetDestination(url: url) {
                            destination.open(state)
                        } else {
                            // Another request may come before the PIN: then this file is only offered to be kept.
                            Locks.shared.whenOpen(otherwise: url.isFileURL ? { FileImports.shared.offer(url) } : nil) {
                                if !FileImports.shared.takes(url) { WebText.shared.handle(url, state: state) }
                            }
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
    @State private var tab = StartScreen.tab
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
        // A tap on a reminder (Remind/). What is open stays under the document.
        .opensReminders(free: state.document == nil || printHidden, showDoc)
        .deletedFiles()
        .filesPrinting()
        .fileImports(on: state.document == nil || printHidden) { route in
            if tab != .home { tab = .files }
            (tab == .home ? home : files).open(route)
        }
        .tabAccessory(isEnabled: printHidden && state.document != nil) {
            JobAccessory(job: state.job, title: state.document.map(state.publicTitle) ?? "", printer: state.selected?.displayName,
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
        .onChange(of: state.document.map { ObjectIdentifier($0) }) { _, _ in
            printHidden = false
            FileImports.shared.shown(state.document)
        }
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
            if now == .active { state.scan(); TextBackground.wake(); DeletedFiles.shared.remind(); Reminders.shared.wake(); ScanInsights.shared.wake() } else if now == .background { state.stopScan(); TextBackground.pause() }
        }
        .task { await StartScreen.open(home, state: state) { tab == .home } }
        .onAppear {
            Locks.shared.start([home, files])
            if DemoMode.isOn { DemoMode.apply(to: state); Locks.shared.showDemo() } else { state.scan(); TextBackground.wake(); ScanInsights.shared.wake() }
        }
    }

    /// Where the user is, if that is Home or My files.
    private func showDoc(_ id: String) {
        if tab != .home { tab = .files }
        let nav = tab == .home ? home : files
        // Its screen may be open already, and then doesn't notice. Otherwise it does that itself, after the PIN.
        if nav.path.last != .doc(id) { nav.open(.doc(id)) } else if let doc = Library.shared[id] { Reminders.shared.opened(doc) }
    }

    /// Steps the print screen aside while a job runs, where the tab bar accessory can bring it back.
    private var hidePrint: (() -> Void)? {
        guard LiquidGlass.hasJobAccessory else { return nil }
        return { printHidden = true }
    }
}
