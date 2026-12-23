import SwiftUI

/// How many pages didn't need paper, and the levels.
struct EcoView: View {
    @ObservedObject private var eco = Eco.shared
    @EnvironmentObject private var nav: Navigator
    @AppStorage(PaperTipModel.key) private var tips = true
    @State private var sharing = DemoMode.screen == "eco-share"

    var body: some View {
        let state = eco.state
        ScrollView {
            VStack(spacing: 12) {
                Card { head(state).padding(20).frame(maxWidth: .infinity) }
                if Claude.isAvailable, tips { paper }
                SectionTitle(text: "Levels")
                Card {
                    ForEach(Array(EcoLevel.allCases.enumerated()), id: \.element) { i, level in
                        if i > 0 { Divider().padding(.leading, 74) }
                        row(level, reached: state.pages >= level.from)
                    }
                }
                ToolHint("Each page counts that you share or save in the Files app. What you scan, print or keep in My files doesn't. PrintJet counts on this iPhone only.")
            }
            .padding(16)
        }
        .background(Color.page)
        .navigationTitle("Paper saved")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.hidden, for: .tabBar)
        .sheet(isPresented: $sharing) {
            if let level = state.level { NavigationStack { EcoCertificateView(pages: state.pages, level: level) { sharing = false } }.themedPresentation() }
        }
    }

    @ViewBuilder
    private func head(_ state: EcoState) -> some View {
        VStack(spacing: 4) {
            if let level = state.level {
                EcoPlant(level: level).frame(width: 148, height: 148).padding(.bottom, 8)
                Text(level.title).font(.headline).foregroundStyle(Color.ecoGreen)
            }
            Text(EcoWords.number(state.pages)).font(.system(.largeTitle, design: .rounded, weight: .bold)).monospacedDigit().lineLimit(1).minimumScaleFactor(0.5)
            Text(EcoWords.saved(state.pages)).font(.body)
            if let about = EcoWords.about(state.pages) { Text(about).font(.subheadline).foregroundStyle(.secondary) }
            if let left = EcoWords.left(state) {
                ProgressView(value: state.part).padding(.top, 14).accessibilityHidden(true)
                Text(left).font(.subheadline).foregroundStyle(.secondary).padding(.top, 2)
            }
            if !state.on { Text("Counting is switched off in Settings.").font(.footnote).foregroundStyle(.secondary).padding(.top, 6) }
            if state.level != nil { Button("Share certificate") { sharing = true }.primaryActionStyle().padding(.top, 14) }
        }
        .multilineTextAlignment(.center)
    }

    private var paper: some View {
        Button { nav.open(.paperTip) } label: {
            Card {
                HStack(spacing: 14) {
                    IconBadge(symbol: "arrow.3.trianglepath", size: 38)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Keep the paper?").font(.body.weight(.medium))
                        Text("Ask the AI whether one of your documents still needs its original.").font(.footnote).foregroundStyle(.secondary)
                    }
                    Spacer(minLength: 0)
                    Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
                }
                .multilineTextAlignment(.leading)
                .padding(16)
            }
        }
        .buttonStyle(.plain)
    }

    private func row(_ level: EcoLevel, reached: Bool) -> some View {
        HStack(spacing: 14) {
            EcoPlant(level: level).frame(width: 44, height: 44).opacity(reached ? 1 : 0.4)
            VStack(alignment: .leading, spacing: 2) {
                Text(level.title).foregroundStyle(reached ? .primary : .secondary)
                Text(EcoWords.pages(level.from)).font(.footnote).foregroundStyle(.secondary)
            }
            Spacer(minLength: 0)
            if reached { Image(systemName: "checkmark.circle.fill").foregroundStyle(Color.ecoGreen).accessibilityLabel("Reached") }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .accessibilityElement(children: .combine)
    }
}

extension Color {
    /// Readable on a card, light and dark.
    static let ecoGreen = Color(uiColor: UIColor { $0.userInterfaceStyle == .dark ? UIColor(red: 0.49, green: 0.85, blue: 0.6, alpha: 1) : UIColor(red: 0.11, green: 0.5, blue: 0.23, alpha: 1) })
}

/// The certificate as it will be shared, light or dark.
struct EcoCertificateView: View {
    var pages: Int
    var level: EcoLevel
    var onClose: () -> Void
    @Environment(\.colorScheme) private var scheme
    @State private var dark: Bool?
    @State private var picture: UIImage?
    @State private var sharing: MadeFiles?
    @State private var problem: String?

    private var isDark: Bool { dark ?? (scheme == .dark) }

    var body: some View {
        ScrollView {
            VStack(spacing: 16) {
                Group {
                    if let picture { Image(uiImage: picture).resizable().scaledToFit() } else { Color.card.overlay { if problem == nil { ProgressView() } } }
                }
                .aspectRatio(EcoCertificate.size.width / EcoCertificate.size.height, contentMode: .fit)
                .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                .overlay { RoundedRectangle(cornerRadius: 12, style: .continuous).strokeBorder(Color(uiColor: .separator), lineWidth: 1) }
                .frame(maxWidth: 280)
                .accessibilityElement()
                .accessibilityLabel("Certificate: \(EcoWords.pages(pages)), \(level.title)")
                .accessibilityAddTraits(.isImage)
                Picker("Colours", selection: Binding(get: { isDark }, set: { dark = $0 })) {
                    Text("Light").tag(false)
                    Text("Dark").tag(true)
                }
                .pickerStyle(.segmented)
                .frame(maxWidth: 280)
                if let problem { Text(problem).font(.subheadline).foregroundStyle(.red).multilineTextAlignment(.center) }
                Button { share() } label: { Label("Share", systemImage: "square.and.arrow.up").frame(maxWidth: .infinity) }
                    .primaryActionStyle()
                    .disabled(picture == nil)
            }
            .padding(24)
            .frame(maxWidth: .infinity)
        }
        .background(Color.page)
        .navigationTitle("Share certificate")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done", action: onClose) } }
        .task(id: isDark) {
            picture = EcoCertificate(pages: pages, level: level, dark: isDark).picture()
            problem = picture == nil ? "The picture couldn't be made. Close other apps, then try again." : nil
        }
        .sheet(item: $sharing) { ScanShareSheet(items: $0.urls, paper: false).ignoresSafeArea().presentationDetents([.medium, .large]) }
    }

    private func share() {
        guard let picture else { return }
        do {
            sharing = MadeFiles(urls: [try EcoCertificate.file(picture)])
            problem = nil
        } catch { problem = ToolJob.sentence(error) }
    }
}

/// The way to the pages saved, on Home, with their number from the first one on.
struct EcoLeaf: View {
    var onOpen: () -> Void
    @ObservedObject private var eco = Eco.shared

    var body: some View {
        let pages = eco.state.pages
        Button(action: onOpen) {
            HStack(spacing: 4) {
                Image(systemName: "leaf")
                if pages > 0 { Text(EcoWords.short(pages)).font(.subheadline.weight(.semibold)).monospacedDigit() }
            }
        }
        .accessibilityLabel(pages > 0 ? "Paper saved, \(EcoWords.pages(pages))" : "Paper saved")
    }
}

extension View {
    /// Tells about a level that was reached, once. On Home, and only when nothing else is going on ([free]): never over a print.
    func ecoNews(free: Bool) -> some View { modifier(EcoNews(free: free)) }
}

private struct EcoNews: ViewModifier {
    var free: Bool
    @ObservedObject private var eco = Eco.shared
    @ObservedObject private var reminders = Reminders.shared
    @State private var shown: EcoLevel?
    /// It was seen, not taken away by something that came in between.
    @State private var seen: EcoLevel?

    private struct Wait: Equatable {
        var level: EcoLevel?
        var free: Bool
    }

    func body(content: Content) -> some View {
        let free = free && reminders.opens == nil
        content
            .task(id: Wait(level: eco.state.news, free: free)) {
                // What a widget, Siri, a reminder or "Start with: Camera" opens comes a moment after the start, and goes first.
                guard free, let level = eco.state.news, (try? await Task.sleep(for: .milliseconds(1500))) != nil, await ScreenRoom.wait(), !ScreenRoom.printing else { return }
                seen = level
                shown = level
            }
            .onChange(of: free) { _, now in
                guard !now, shown != nil else { return }
                seen = nil
                shown = nil
            }
            .background {
                Color.clear.sheet(item: $shown, onDismiss: { if let seen { eco.tell(seen) } }) { level in
                    EcoNewsView(level: level, pages: eco.state.pages) { shown = nil }.themedPresentation()
                }
            }
    }
}

private struct EcoNewsView: View {
    var level: EcoLevel
    var pages: Int
    var onClose: () -> Void
    @State private var sharing = false

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 10) {
                    EcoPlant(level: level).frame(width: 128, height: 128).padding(.bottom, 6)
                    Text("\(level.title) reached").font(.title2.weight(.bold)).accessibilityAddTraits(.isHeader)
                    Text("\(level.line) So far: \(EcoWords.pages(pages)).").foregroundStyle(.secondary)
                    // One page is a beginning, not yet something to show around.
                    if level == .seed {
                        Button(action: onClose) { Text("Got it").frame(maxWidth: .infinity) }.primaryActionStyle().padding(.top, 12)
                    } else {
                        Button { sharing = true } label: { Text("Share achievement").frame(maxWidth: .infinity) }.primaryActionStyle().padding(.top, 12)
                        Button(action: onClose) { Text("Got it").frame(maxWidth: .infinity) }.secondaryActionStyle()
                    }
                }
                .multilineTextAlignment(.center)
                .padding(24)
                .frame(maxWidth: .infinity)
            }
            .scrollBounceBehavior(.basedOnSize)
            .navigationDestination(isPresented: $sharing) { EcoCertificateView(pages: pages, level: level, onClose: onClose) }
        }
        .presentationDetents([.medium, .large])
    }
}

/// In Settings: the way to the pages saved, whether they are counted, and the tips about paper.
struct EcoSettings: View {
    var onOpen: () -> Void
    @ObservedObject private var eco = Eco.shared
    @AppStorage(PaperTipModel.key) private var tips = true

    var body: some View {
        Section {
            Button(action: onOpen) {
                HStack {
                    Label("Paper saved", systemImage: "leaf")
                    Spacer(minLength: 8)
                    Text(EcoWords.pages(eco.state.pages)).foregroundStyle(.secondary)
                    Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            Toggle("Count pages", isOn: Binding(get: { eco.on }, set: { eco.on = $0 })).id("settings-paper")
            if Claude.isAvailable { Toggle("Paper tips by AI", isOn: $tips) }
        } footer: {
            Text("Counts the pages you share or save as files." + (Claude.isAvailable ? " Paper tips offer to ask the AI whether a document still needs its original." : ""))
        }
    }
}
