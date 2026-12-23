import Accessibility
import SwiftUI
import UniformTypeIdentifiers

/// QR code: reads codes in front of the camera, or in a picture, and says what they say.
struct CodesView: View {
    var start: ToolStart
    @StateObject private var model = CodesModel()

    init(start: ToolStart) { self.start = start }

    var body: some View { CodesScreen(start: start, model: model, job: model.job) }
}

private struct CodesScreen: View {
    var start: ToolStart
    @ObservedObject var model: CodesModel
    @ObservedObject var job: ToolJob
    @EnvironmentObject private var nav: Navigator
    @Environment(\.scenePhase) private var phase
    @Environment(\.openURL) private var openURL
    @State private var source: PickSource?
    @State private var sharing: CodesShared?
    /// Something lies over the tool: the print screen, a sheet, a picker.
    @State private var covered = false
    @State private var shown = false
    @State private var opened = false
    /// How many screens were open with this one on top.
    @State private var depth = 0

    private var looks: Bool { shown && !covered && phase == .active && model.allowed == true && !job.isBusy && source == nil }

    var body: some View {
        GeometryReader { area in
            ZStack(alignment: .bottom) {
                if model.problem == .noCamera { without(exists: false) } else if model.allowed == false { without(exists: true) } else {
                    CodesCameraArea(model: model, live: model.allowed == true)
                }
                if let code = model.code {
                    CodeCard(code: code, most: max(120, area.size.height - 48), share: { sharing = CodesShared(text: code) }, delete: model.again, open: open)
                        .id(model.hits)
                        .padding(.horizontal, 32)
                        .padding(.vertical, 24)
                        .transition(.asymmetric(insertion: .move(edge: .bottom).combined(with: .opacity), removal: .identity))
                }
                if job.isBusy {
                    ProgressView("Reading the picture…").padding(24).background(.regularMaterial, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .animation(.spring(duration: 0.45, bounce: 0.3), value: model.hits)
        }
        .background(Color.page)
        .toolbar(.hidden, for: .tabBar)
        .navigationTitle(Tool.qr.title)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItemGroup(placement: .primaryAction) {
                if model.hasLight, model.allowed == true {
                    Button { model.shine(!model.light) } label: { Image(systemName: model.light ? "flashlight.on.fill" : "flashlight.off.fill") }
                        .accessibilityLabel("Light")
                        .accessibilityValue(model.light ? "On" : "Off")
                }
                pick { Image(systemName: "photo").accessibilityLabel("Read from a picture") }
            }
        }
        .picksFiles($source, kinds: [.picture]) { model.open($0) }
        .sheet(item: $sharing) { ScanShareSheet(items: [$0.text]).ignoresSafeArea().presentationDetents([.medium, .large]) }
        .alert("QR code", isPresented: Binding(get: { model.note != nil }, set: { if !$0 { model.note = nil } })) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(model.note ?? "")
        }
        .sensoryFeedback(.success, trigger: model.hits)
        .onAppear {
            depth = nav.path.count
            shown = true
            // Back in front: what was switched off on leaving.
            if opened { model.look(!covered && phase == .active && source == nil) }
            guard !opened else { return }
            opened = true
            if let demo = Self.demo { model.show(demo) } else { model.open(start.files.filter { $0.kind == .picture }) }
        }
        .onDisappear {
            shown = false
            model.look(false)
            if nav.path.count < depth { model.leave() }
        }
        .onChange(of: looks, initial: true) { _, on in model.look(on) }
        .onChange(of: model.hits) { AccessibilityNotification.Announcement("Code read").post() }
        // Allowed in Settings meanwhile, perhaps.
        .task(id: phase) { if phase == .active, Self.demo == nil { await model.ask() } }
        .task {
            // The print screen and others can come over the tool without a word to it.
            while !Task.isCancelled {
                let now = Self.isCovered
                if now != covered { covered = now }
                try? await Task.sleep(for: .milliseconds(400))
            }
        }
    }

    private static var isCovered: Bool {
        UIApplication.shared.connectedScenes.contains { scene in (scene as? UIWindowScene)?.windows.contains { $0.rootViewController?.presentedViewController != nil } == true }
    }

    private static var demo: String? {
        switch DemoMode.screen {
        case "tool-qr-link": "Our menu: https://example.com/menu?table=12 and the way to us: https://example.org/how-to-find-the-garden-restaurant"
        case "tool-qr-wifi": "WIFI:T:WPA;S:Garden guests;P:apples-and-pears;;"
        default: nil
        }
    }

    private func open(_ url: URL) {
        model.shine(false)
        openURL(url) { accepted in if !accepted { model.note = "No app on this iPhone opens this." } }
    }

    private func pick<Name: View>(@ViewBuilder _ name: () -> Name) -> some View {
        let name = name()
        return Menu {
            Button { source = .photos } label: { Label("Photos", systemImage: "photo.on.rectangle") }
            Button { source = .library } label: { Label("My files", systemImage: "folder") }
            Button { source = .files } label: { Label("Files app", systemImage: "doc") }
        } label: { name }
            .disabled(job.isBusy)
    }

    /// Instead of the camera's picture: why there is none, and what can be done.
    private func without(exists: Bool) -> some View {
        ScrollView {
            EmptyStateView(symbol: "camera", title: exists ? "PrintJet may not use the camera" : "There is no camera here",
                           message: exists ? "It needs the camera to read a code in front of you. The pictures stay on the iPhone and aren't kept. A code in a picture can be read without it." : "A code can still be read from a picture.") {
                VStack(spacing: 12) {
                    if exists { Button("Open Settings") { if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) } }.primaryActionStyle() }
                    pick { Text("Choose a picture") }.secondaryActionStyle()
                }
                .controlSize(.large)
            }
            .padding(.top, 40)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

private struct CodesShared: Identifiable {
    let id = UUID()
    var text: String
}

/// The camera's picture, dark around the frame in which codes are read.
private struct CodesCameraArea: View {
    @ObservedObject var model: CodesModel
    var live: Bool
    /// Once each time the tool is opened.
    @State private var tip = true
    @State private var focus: CGPoint?
    @State private var taps = 0

    var body: some View {
        GeometryReader { area in
            let square = CodeFrame.square(in: area.size, tablet: UIDevice.current.userInterfaceIdiom == .pad)
            ZStack(alignment: .topLeading) {
                Color.black
                if live { CodesPreview(camera: model.camera) }
                Path { p in
                    p.addRect(CGRect(origin: .zero, size: area.size))
                    p.addRoundedRect(in: square, cornerSize: CGSize(width: 6, height: 6))
                }
                .fill(.black.opacity(0.6), style: FillStyle(eoFill: true))
                .contentShape(Rectangle())
                .onTapGesture { point in
                    model.camera.focus(point)
                    focus = point
                    taps += 1
                }
                RoundedRectangle(cornerRadius: 6).strokeBorder(.white, lineWidth: 2).frame(width: square.width, height: square.height).position(x: square.midX, y: square.midY).allowsHitTesting(false)
                if let focus { Circle().stroke(.white, lineWidth: 1).frame(width: 64, height: 64).position(focus).allowsHitTesting(false).transition(.opacity) }
                if model.problem == .broken {
                    Button("Try again") { model.tryAgain() }.primaryActionStyle().position(x: square.midX, y: square.midY)
                }
                if tip || model.problem == .broken {
                    Text(model.problem == .broken ? "The camera can't be used right now. Another app may have it." : "Hold the code inside the square.")
                        .foregroundStyle(.white)
                        .multilineTextAlignment(.center)
                        .padding(.horizontal, 32)
                        .frame(width: area.size.width)
                        .padding(.top, square.maxY + 20)
                        .transition(.opacity)
                }
            }
            .accessibilityElement(children: .contain)
            .onChange(of: square, initial: true) { model.frame = square }
        }
        .ignoresSafeArea(edges: .bottom)
        .task(id: live) {
            guard live, (try? await Task.sleep(for: .seconds(3))) != nil else { return }
            withAnimation { tip = false }
        }
        .task(id: taps) {
            guard taps > 0, (try? await Task.sleep(for: .seconds(1))) != nil else { return }
            withAnimation(.easeOut(duration: 0.3)) { focus = nil }
        }
        .onChange(of: model.hits) { tip = false }
    }
}

/// What a code says: one line of it, all of it with the arrow, and what can be done with it.
private struct CodeCard: View {
    var code: String
    var most: CGFloat
    var share: () -> Void
    var delete: () -> Void
    var open: (URL) -> Void
    @State private var whole = false
    /// Whether one line is too little for it. Only the folded text can tell.
    @State private var long = false
    @State private var copied = 0
    @State private var telling = false

    private var shown: String { CodeLinks.shown(code) }

    var body: some View {
        let text = shown, acts = CodeAct.find(text)
        VStack(alignment: .leading, spacing: 8) {
            ViewThatFits(in: .vertical) {
                content(text, acts)
                ScrollView { content(text, acts) }
            }
            HStack(spacing: 4) {
                if long {
                    Button { withAnimation { whole.toggle() } } label: { Image(systemName: "chevron.down").rotationEffect(.degrees(whole ? 180 : 0)).frame(width: 44, height: 44) }
                        .accessibilityLabel(whole ? "Show one line" : "Show all")
                }
                if telling { Text("Copied").font(.footnote.weight(.semibold)).foregroundStyle(.secondary).transition(.opacity) }
                Spacer(minLength: 0)
                Button { copy(code, secret: acts.contains(where: \.isSecret)) } label: { Image(systemName: "doc.on.doc").frame(width: 44, height: 44) }.accessibilityLabel("Copy")
                Button(action: share) { Image(systemName: "square.and.arrow.up").frame(width: 44, height: 44) }.accessibilityLabel("Share")
                Button(action: delete) { Image(systemName: "trash").frame(width: 44, height: 44) }.accessibilityLabel("Delete")
            }
            .padding(.horizontal, 8)
        }
        .padding(.top, 16)
        .padding(.bottom, 8)
        .frame(maxWidth: 480)
        // The shape alone throws the shadow: on the card, each word and symbol would throw one too.
        .background { RoundedRectangle(cornerRadius: 16, style: .continuous).fill(Color.card).shadow(color: .black.opacity(0.25), radius: 8, y: 2) }
        .frame(maxHeight: most, alignment: .bottom)
        .task(id: copied) {
            guard copied > 0 else { return }
            withAnimation { telling = true }
            guard (try? await Task.sleep(for: .seconds(2))) != nil else { return }
            withAnimation { telling = false }
        }
    }

    private func content(_ text: String, _ acts: [CodeAct]) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            Group {
                if whole { Text(marked(text)).fixedSize(horizontal: false, vertical: true) } else {
                    ViewThatFits(in: .horizontal) {
                        Text(marked(text)).lineLimit(1).onAppear { long = text.contains(where: \.isNewline) }
                        Text(marked(text)).lineLimit(1).onAppear { long = true }
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .environment(\.openURL, OpenURLAction { url in
                go(url)
                return .handled
            })
            ForEach(Array(acts.enumerated()), id: \.offset) { _, act in button(act) }
        }
        .padding(.horizontal, 16)
    }

    /// With the web addresses underlined.
    private func marked(_ text: String) -> AttributedString {
        var out = AttributedString(text)
        for link in CodeLinks.find(text) {
            guard let from = AttributedString.Index(link.place.lowerBound, within: out), let to = AttributedString.Index(link.place.upperBound, within: out), let url = URL(string: link.url) else { continue }
            out[from..<to].link = url
            out[from..<to].swiftUI.underlineStyle = .single
        }
        return out
    }

    /// It opens once all of the code can be seen: the first tap on a cut one shows the rest.
    private func go(_ url: URL?) { if long, !whole { withAnimation { whole = true } } else if let url { open(url) } }

    @ViewBuilder
    private func button(_ act: CodeAct) -> some View {
        switch act {
        case .web(let link): line("Open \(link.site)", "safari", act)
        case .call(let number): line("Call \(number)", "phone", act)
        case .write(let address, _, _): line("Write to \(address)", "envelope", act)
        case .message(let number, _): line("Message \(number)", "message", act)
        case .map(let latitude, let longitude): line("Show \(latitude.formatted()), \(longitude.formatted()) on the map", "map", act)
        case .wifi(let wifi):
            VStack(alignment: .leading, spacing: 0) {
                field("Wi-Fi name", wifi.name)
                if wifi.password.isEmpty { Text("Without a password").font(.footnote).foregroundStyle(.secondary).padding(.vertical, 6) } else { field("Password", wifi.password, secret: true) }
                Text("To join it, copy the password and choose the name in Settings, Wi-Fi.").font(.footnote).foregroundStyle(.secondary).padding(.top, 4)
            }
        }
    }

    private func line(_ title: String, _ symbol: String, _ act: CodeAct) -> some View {
        Button { go(act.url) } label: {
            // The end of a site's name says whose it is.
            Label(title, systemImage: symbol).lineLimit(2).truncationMode(.middle).frame(maxWidth: .infinity, minHeight: 28)
        }
        .secondaryActionStyle()
    }

    private func field(_ name: String, _ value: String, secret: Bool = false) -> some View {
        HStack(spacing: 8) {
            VStack(alignment: .leading, spacing: 1) {
                Text(name).font(.footnote).foregroundStyle(.secondary)
                Text(value).font(secret ? .body.monospaced() : .body).textSelection(.enabled)
            }
            Spacer(minLength: 0)
            Button { copy(value, secret: secret) } label: { Image(systemName: "doc.on.doc").frame(width: 44, height: 44) }.accessibilityLabel("Copy the \(secret ? "password" : "name")")
        }
    }

    /// A password stays on this iPhone, and for five minutes.
    private func copy(_ text: String, secret: Bool = false) {
        if secret {
            UIPasteboard.general.setItems([[UTType.plainText.identifier: text]], options: [.localOnly: true, .expirationDate: Date().addingTimeInterval(300)])
        } else { UIPasteboard.general.string = text }
        copied += 1
        AccessibilityNotification.Announcement("Copied").post()
    }
}
