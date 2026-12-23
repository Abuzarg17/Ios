import SwiftUI

/// What PrintJet opens with, chosen in Settings; a shared file, a widget or a notification goes first.
enum StartScreen: String, CaseIterable, Identifiable {
    case home, files, camera

    var id: String { rawValue }

    var title: String {
        switch self {
        case .home: "Home"
        case .files: "My files"
        case .camera: "Camera"
        }
    }

    static let key = "startScreen"

    /// Something else was to be opened as PrintJet started.
    @MainActor static var isTaken = false

    static var chosen: StartScreen { UserDefaults.standard.string(forKey: key).flatMap(StartScreen.init) ?? .home }

    /// The tab to begin with.
    static var tab: Tab { DemoMode.isOn ? DemoMode.initialTab : chosen == .files ? .files : .home }

    /// Opens the camera for documents, once nothing else came: what another app hands over arrives only after the first screen.
    @MainActor
    static func open(_ nav: Navigator, state: AppState, onHome: () -> Bool) async {
        guard !DemoMode.isOn, chosen == .camera, ScanSession.cameraAvailable else { return }
        try? await Task.sleep(for: .milliseconds(700))
        // Whatever the user or Siri began meanwhile comes instead, not before it.
        guard !Task.isCancelled, ScreenRoom.isFree, onHome(), !isTaken, state.document == nil, state.route == nil, Reminders.shared.opens == nil, nav.path.isEmpty else { return }
        nav.open(.docScan)
    }
}

/// In Settings, at the top.
struct StartSection: View {
    @AppStorage(StartScreen.key) private var start = StartScreen.home

    var body: some View {
        Section {
            LabeledContent("Start with") {
                Picker("Start with", selection: $start) { ForEach(StartScreen.allCases) { Text($0.title).tag($0) } }
                    .labelsHidden()
                    .remadeForAccent()
            }
        }
    }
}

/// How good the pictures in scans are: the same choice as in the scanner itself.
struct QualityPicker: View {
    @State private var quality = ScanHabits().quality

    var body: some View {
        LabeledContent {
            Picker("Picture quality", selection: $quality) { ForEach(ScanQuality.allCases) { Text($0 == .hd ? "HD" : $0.label).tag($0) } }
                .labelsHidden()
                .remadeForAccent()
        } label: {
            Text("Picture quality")
            Text(quality.detail)
        }
        .onChange(of: quality) { _, new in ScanHabits().quality = new }
        .onAppear { quality = ScanHabits().quality }
    }
}
