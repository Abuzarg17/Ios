import SwiftUI

struct ActivityView: View {
    @EnvironmentObject private var state: AppState
    @State private var confirmClear = false

    var body: some View {
        NavigationStack {
            Group {
                if state.history.isEmpty {
                    ScrollView {
                        EmptyStateView(
                            symbol: "clock.arrow.circlepath",
                            title: "No print jobs yet",
                            message: "Jobs you print from PrintJet are listed here, with whether the printer accepted them."
                        )
                        .padding(.top, 40)
                    }
                } else {
                    List {
                        ForEach(groups, id: \.0) { label, entries in
                            Section(label) {
                                ForEach(entries) { HistoryRow(entry: $0).listRowInsets(EdgeInsets()) }
                            }
                        }
                    }
                    .listStyle(.insetGrouped)
                }
            }
            .background(Color.page)
            .navigationTitle("Activity")
            .toolbar {
                if !state.history.isEmpty {
                    Button { confirmClear = true } label: { Image(systemName: "trash") }
                        .accessibilityLabel("Clear activity")
                }
            }
            .confirmationDialog("Clear activity?", isPresented: $confirmClear, titleVisibility: .visible) {
                Button("Clear", role: .destructive) { state.clearHistory() }
            } message: {
                Text("This removes the list of past jobs from this iPhone. It doesn't affect the printer.")
            }
        }
    }

    private var groups: [(String, [HistoryEntry])] {
        let cal = Calendar.current
        var out: [(String, [HistoryEntry])] = []
        for entry in state.history {
            let label = cal.isDateInToday(entry.date) ? "Today" : cal.isDateInYesterday(entry.date) ? "Yesterday" : "Earlier"
            if let i = out.firstIndex(where: { $0.0 == label }) { out[i].1.append(entry) } else { out.append((label, [entry])) }
        }
        return out
    }
}

struct SettingsView: View {
    @EnvironmentObject private var state: AppState
    @StateObject private var paper = Navigator()
    @State private var showPaper = DemoMode.screen == "eco-settings"

    private var version: String {
        let info = Bundle.main.infoDictionary
        return "\(info?["CFBundleShortVersionString"] as? String ?? "?") (build \(info?["CFBundleVersion"] as? String ?? "?"))"
    }

    /// What leaves the iPhone, in this copy. The tools with AI are taken from the list of tools, so none can be forgotten.
    private static var privacyNote: String {
        let ai = Tool.allCases.filter { $0.usesAI && $0.isHere }.map(\.title).formatted(.list(type: .and).locale(Locale(identifier: "en_GB")))
        return (Claude.isAvailable
            ? "PrintJet talks only to printers on your network, to web pages you open in it and, for its AI, to Anthropic. The AI is in \(ai), and wherever a button or switch says AI. What you use it on is sent to Anthropic, which may keep it for 30 days."
            : "PrintJet talks only to printers on your network and to web pages you open in it.") + " No accounts, ads or tracking."
    }

    var body: some View {
        NavigationStack { ScrollViewReader { list in
            List {
                AppearanceSection()
                StartSection()
                Section("Printing") {
                    LabeledContent("Default paper") {
                        Picker("Default paper", selection: $state.options.paper) {
                            ForEach(Paper.allCases) { Text($0.label).tag($0) }
                        }
                        .labelsHidden()
                        .remadeForAccent()
                    }
                    Button {
                        if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                    } label: {
                        Label("Local network access", systemImage: "wifi")
                    }
                }
                FileSettings()
                LockSettings()
                CameraSettings()
                SignatureSettings()
                TextBackgroundSection()
                ScanDatesSection()
                EcoSettings {
                    paper.path = []
                    showPaper = true
                }
                Section {
                    LabeledContent("Version", value: version)
                    Link(destination: URL(string: "https://printjet-sable.vercel.app")!) {
                        Label("Website", systemImage: "globe")
                    }
                } header: {
                    Text("App")
                } footer: {
                    Text(Self.privacyNote + " " + (Claude.isAvailable ? "This copy is only for you: a new version comes as a file." : "New versions arrive in SideStore.") + " With a free Apple ID, refresh PrintJet in SideStore every 7 days.")
                }
            }
            .listStyle(.insetGrouped)
            .navigationTitle("Settings")
            // Sample screens of the sections further down: `settings-files`, `settings-dates` and `settings-paper`.
            .task {
                guard let screen = DemoMode.screen, screen.hasPrefix("settings-"), (try? await Task.sleep(for: .seconds(1))) != nil else { return }
                list.scrollTo(screen, anchor: .center)
            }
        } }
        .sheet(isPresented: $showPaper) {
            ToolStack(nav: paper) {
                EcoView().toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { showPaper = false } } }
            }
            .themedPresentation()
        }
    }
}
