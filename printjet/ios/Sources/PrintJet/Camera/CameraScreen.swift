import AVFoundation
import PhotosUI
import SwiftUI

/// Which side of a card is wanted. [waits]: the card still lies there from the photo before, so Auto waits until it was turned over.
struct CameraSide: Equatable {
    var label: String
    var waits = false
}

/// PrintJet's own camera, over whatever asked for photos. With [strip] it can be used for something else instead.
struct CameraScreen: View {
    var limit: Int
    var side: CameraSide?
    var strip: [CameraMode]
    /// The photos, and what the camera was used for in the end; none: it was closed. QR code has a camera of its own, and comes here at once.
    var onDone: (CameraMode, [CameraShot]) -> Void
    @State private var mode: CameraMode
    @StateObject private var eyes = CameraEyes()
    private let first: CameraMode

    init(mode: CameraMode, limit: Int = 1, side: CameraSide? = nil, strip: [CameraMode] = [], onDone: @escaping (CameraMode, [CameraShot]) -> Void) {
        (self.limit, self.side, self.strip, self.onDone, first) = (limit, side, strip, onDone, mode)
        _mode = State(initialValue: mode)
    }

    var body: some View {
        CameraDesk(mode: mode, limit: mode == first ? limit : mode == .documents ? CameraShot.most : 1, side: mode == first ? side : nil, strip: strip, eyes: eyes, onMode: { new in
            if new == .qr { onDone(.qr, []) } else { mode = new }
        }, onDone: { onDone(mode, $0) })
        .id(mode)
        .environment(\.colorScheme, .dark)
        .statusBarHidden()
        .onAppear {
            eyes.start()
            // Auto needs no touch, and the iPhone would lock itself.
            UIApplication.shared.isIdleTimerDisabled = true
        }
        .onDisappear {
            eyes.stop()
            UIApplication.shared.isIdleTimerDisabled = false
        }
    }
}

extension CameraShot {
    /// As many at a time as from Photos.
    static let most = 100

    /// As a tool gets it.
    static func files(_ shots: [CameraShot]) -> [ToolFile] {
        shots.enumerated().map { i, shot in
            var file = ToolFile(url: shot.file, name: shots.count == 1 ? "Photo" : "Photo \(i + 1)", kind: .picture)
            file.corners = shot.seen
            return file
        }
    }
}

/// The camera as the screen sees it.
@MainActor
final class CameraEyes: ObservableObject {
    /// One look at the live picture; each has a number, so that two that found the same are two.
    struct Look: Equatable {
        var number = 0
        var paper: Corners?
        /// What is drawn, and meant by a photo now.
        var held = CameraHeld()
    }

    @Published private(set) var look = Look()
    @Published private(set) var can: CameraSession.Can?
    @Published private(set) var isBroken = false
    /// Something else has the camera; it comes back by itself.
    @Published private(set) var rests = false
    let camera = CameraSession()

    init() {
        camera.onSeen = { [weak self] seen in MainActor.assumeIsolated { self?.saw(seen) } }
        camera.onReady = { [weak self] can in MainActor.assumeIsolated {
            self?.can = can
            self?.isBroken = false
            self?.rests = false
        } }
        camera.onRest = { [weak self] other in MainActor.assumeIsolated {
            self?.can = nil
            self?.isBroken = false
            self?.rests = other
        } }
        camera.onBroken = { [weak self] in MainActor.assumeIsolated { self?.isBroken = true } }
        if let demo = CameraDemo.paper { saw(demo) }
    }

    private func saw(_ paper: Corners?) {
        var new = Look(number: look.number + 1, paper: paper, held: look.held)
        new.held.see(paper, Int(ProcessInfo.processInfo.systemUptime * 1000))
        look = new
    }

    func start() {
        guard !CameraDemo.isOn else { return can = CameraSession.Can(light: true, least: 0.5, most: 10) }
        isBroken = false
        camera.start()
    }

    func stop() { camera.stop() }

    /// Whether edges are looked for from now on: nothing was seen yet.
    func looks(_ on: Bool) {
        camera.look(on)
        if !CameraDemo.isOn { look = Look(number: look.number + 1) }
    }
}

private struct CameraDesk: View {
    private enum Question: Equatable { case leave, change(CameraMode) }

    var mode: CameraMode
    var side: CameraSide?
    var strip: [CameraMode]
    var onMode: (CameraMode) -> Void
    @ObservedObject var eyes: CameraEyes
    @StateObject private var model: CameraModel
    @State private var shutter: CameraShutter
    @State private var step: CameraShutter.Step
    @State private var fit = CameraFit.none
    @State private var question: Question?
    /// The place of the picture on the screen, in points.
    @State private var area = CGSize.zero
    @State private var exercise = CameraRules.exercise
    @State private var quality = ScanHabits().quality
    @State private var choosing = false
    /// The choice of quality is open.
    @State private var picking = false
    @State private var chosen: [PhotosPickerItem] = []
    /// Chosen photos are on their way.
    @State private var loading = false
    @State private var thumb: UIImage?
    @State private var white = 0.0
    @State private var focus: CGPoint?
    /// The zoom when two fingers began.
    @State private var pinched: CGFloat?
    @Environment(\.scenePhase) private var phase

    init(mode: CameraMode, limit: Int, side: CameraSide?, strip: [CameraMode], eyes: CameraEyes, onMode: @escaping (CameraMode) -> Void, onDone: @escaping ([CameraShot]) -> Void) {
        (self.mode, self.side, self.strip, self.eyes, self.onMode) = (mode, side, strip, eyes, onMode)
        _model = StateObject(wrappedValue: CameraModel(mode: mode, limit: limit, dir: ToolFolder.new(), work: CameraPhotos(), room: CameraPhotos.room, onDone: onDone))
        let new = CameraShutter(Self.now, waits: side?.waits == true)
        _shutter = State(initialValue: new)
        _step = State(initialValue: CameraShutter.Step(tip: side?.waits == true ? .taken : .looking))
    }

    private static var now: Int { Int(ProcessInfo.processInfo.systemUptime * 1000) }

    private var frame: CGRect? { CameraRules.frame(mode.outline, area) }
    private var ready: Bool { eyes.can != nil && !eyes.isBroken && !loading && !model.taking && !model.finishing && !model.isFull && !model.isClosed }
    /// Auto is at work: not under a question, and not behind another app.
    private var watches: Bool { mode.looks && model.auto && ready && question == nil && !choosing && !picking && !model.noRoom && phase == .active }

    // In parts: all of it at once is too much for the compiler.
    var body: some View {
        asking
            .onAppear {
                eyes.looks(mode.looks && model.auto)
                eyes.camera.unfocus()
            }
            // Manual takes the photo without them.
            .onChange(of: model.auto) { _, auto in eyes.looks(mode.looks && auto) }
            .onChange(of: phase) { _, now in if now == .active { eyes.start() } }
            .onChange(of: eyes.look) { _, look in saw(look.paper) }
            .task(id: watches) { await watch() }
            .onChange(of: model.flash, initial: true) { _, flash in eyes.camera.shine(flash) }
            .onChange(of: model.zoom, initial: true) { _, zoom in eyes.camera.zoom(zoom) }
            .task(id: model.shots.last?.file) { await showLast() }
            .onChange(of: hint) { _, text in if !text.isEmpty { AccessibilityNotification.Announcement(text).post() } }
    }

    private var screen: some View {
        VStack(spacing: 0) {
            top
            picture
            controls
            if strip.count > 1 { modes }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background { Color.black.ignoresSafeArea() }
        .foregroundStyle(.white)
        .tint(.white)
        .sensoryFeedback(.impact, trigger: model.flashes)
        .onChange(of: model.flashes) { _, _ in
            white = 0.85
            withAnimation(.easeOut(duration: 0.3)) { white = 0 }
        }
    }

    private var asking: some View {
        choice
            .alert(title, isPresented: isAsking, presenting: question) { asked in
                switch asked {
                case .leave: Button("Close", role: .destructive) { model.close() }
                case .change(let new): Button("Change", role: .destructive) { change(new) }
                }
                Button("Stay", role: .cancel) {}
            } message: { _ in
                Text(model.shots.count <= 1 ? "The photo you took is deleted." : "The \(model.shots.count) photos you took are deleted.")
            }
            .alert("The iPhone is almost full", isPresented: $model.noRoom) {
                Button("OK", role: .cancel) {}
            } message: {
                Text("There isn't enough space for another photo. Make some room first. The photos taken so far stay.")
            }
    }

    private var choice: some View {
        screen
            .photosPicker(isPresented: $choosing, selection: $chosen, maxSelectionCount: max(1, model.limit - model.shots.count), selectionBehavior: .ordered, matching: .images, preferredItemEncoding: .current)
            .onChange(of: chosen) { _, items in
                guard !items.isEmpty else { return }
                chosen = []
                bring(items)
            }
    }

    private var isAsking: Binding<Bool> { Binding(get: { question != nil }, set: { if !$0 { question = nil } }) }

    private var title: String {
        if case .change(let new) = question { return "Change to \(new.label)?" }
        return "Close the camera?"
    }

    // MARK: - What happens

    private func saw(_ paper: Corners?) {
        guard mode.looks, area.width > 0 else { return }
        let seen = eyes.look.held.paper?.on(area)
        fit = frame.map { CameraRules.fit(seen, in: $0) } ?? CameraRules.fit(seen, area)
        // A picture 640 long, upright.
        if watches { shutter.see(paper.map { CGPoint(x: $0.middle.x * 480, y: $0.middle.y * 640) }, fit, Self.now) }
    }

    private func watch() async {
        guard watches else { return }
        shutter.resumed(Self.now)
        while !Task.isCancelled {
            tick()
            try? await Task.sleep(for: .milliseconds(50))
        }
    }

    private func showLast() async {
        guard let file = model.shots.last?.file else { return thumb = nil }
        thumb = try? await aside { ScanImaging.load(file, maxPixels: 200).map { UIImage(cgImage: $0) } }
    }

    private func tick() {
        // Several steps a second say the same; only another one is drawn.
        let new = shutter.at(Self.now)
        if new != step { step = new }
        if new.take { take() }
    }

    private func take() {
        guard ready, question == nil, !choosing, !picking else { return }
        // What lies beside the frame isn't what is meant.
        let live = frame != nil && fit != .good ? nil : eyes.look.held.paper
        shutter.took(Self.now)
        step.count = nil
        model.take(eyes.camera, live: live, frame: mode == .maths ? Corners(exercise) : frame.map { Corners($0).parts(of: area) })
    }

    private func choose(_ new: ScanQuality) {
        quality = new
        ScanHabits().quality = new
    }

    private func leave() { if model.shots.isEmpty, !model.taking { model.close() } else { question = .leave } }

    private func change(_ new: CameraMode) {
        // Its photos go, and nobody is told: the camera stays open.
        model.abandon()
        onMode(new)
    }

    private func bring(_ items: [PhotosPickerItem]) {
        loading = true
        Task {
            defer { loading = false }
            do {
                let files = try await ToolImport.photos(items)
                model.choose(files.map(\.url), missing: items.count - files.count)
            } catch { model.message = ToolJob.sentence(error) }
        }
    }

    private var hint: String {
        if eyes.isBroken || eyes.rests { return "" }
        if model.finishing || loading { return "Making the pages ready…" }
        if let message = model.message { return message }
        guard mode.looks, model.auto else { return mode.hint }
        return step.tip == .taken && side?.waits == true && model.shots.isEmpty ? "Turn the card over." : step.tip.rawValue
    }

    // MARK: - What shows

    private var top: some View {
        HStack(spacing: 0) {
            icon("xmark", "Close the camera", action: leave)
            Spacer(minLength: 0)
            if eyes.can?.light == true { icon(model.flash.symbol, model.flash.title, action: model.nextFlash) }
            if mode.zooms {
                icon("grid", "Grid", action: model.toggleGrid)
                    .foregroundStyle(model.grid ? Color.yellow : .white)
                    .accessibilityAddTraits(model.grid ? .isSelected : [])
            }
        }
        .padding(.horizontal, 8)
    }

    private func icon(_ symbol: String, _ label: String, action: @escaping () -> Void) -> some View {
        Button(action: action) { Image(systemName: symbol).font(.title3).frame(width: 48, height: 44).contentShape(Rectangle()) }
            .accessibilityLabel(label)
    }

    /// Always 3 to 4, as the photo: a place on it is the same place in the photo.
    private var picture: some View {
        ZStack {
            if CameraDemo.isOn { CameraDemo.table } else { CameraPicture(camera: eyes.camera) { take() }.accessibilityHidden(true) }
            GeometryReader { space in
                ZStack {
                    CameraDrawings(paper: mode.looks ? eyes.look.held.paper : nil, fit: fit, frame: frame, folds: mode.outline == .passport, grid: model.grid && mode.zooms, focus: focus).accessibilityHidden(true)
                    if mode == .maths { CameraExercise(frame: $exercise, size: space.size) }
                }
                    .contentShape(Rectangle())
                    .simultaneousGesture(SpatialTapGesture().onEnded { tap in
                        focus = tap.location
                        eyes.camera.focus(tap.location)
                    })
                    .simultaneousGesture(MagnifyGesture().onChanged { pinch in
                        guard mode.zooms, let can = eyes.can else { return }
                        let from = pinched ?? model.zoom
                        pinched = from
                        model.zoom = CameraRules.zoom(from * pinch.magnification, least: can.least, most: can.most)
                    }.onEnded { _ in pinched = nil })
                    .onChange(of: space.size, initial: true) { _, size in area = size }
            }
            Color.white.opacity(white).allowsHitTesting(false)
            if eyes.isBroken { broken } else if eyes.rests { resting }
        }
        .overlay(alignment: .top) { words }
        .aspectRatio(3 / 4, contentMode: .fit)
        .clipped()
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        // The ring where it was tapped goes by itself.
        .task(id: focus) {
            guard focus != nil, (try? await Task.sleep(for: .seconds(1))) != nil else { return }
            withAnimation(.easeOut(duration: 0.3)) { focus = nil }
        }
    }

    /// Over the picture, so that its size never depends on what is said.
    private var words: some View {
        VStack(spacing: 6) {
            if !hint.isEmpty {
                Text(hint).font(.subheadline.weight(.medium)).multilineTextAlignment(.center)
                    .padding(.horizontal, 12).padding(.vertical, 6)
                    .background(.black.opacity(0.6), in: RoundedRectangle(cornerRadius: 8, style: .continuous))
            }
            if let side { CameraSideLabel(text: side.label) }
        }
        .padding(8)
        // Larger, it would cover what is photographed; VoiceOver reads it out.
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
        .allowsHitTesting(false)
    }

    private var resting: some View {
        VStack(spacing: 12) {
            Text("The camera is resting").font(.headline)
            Text("Another app is using it, or the iPhone is too warm. It goes on by itself.").font(.subheadline)
        }
        .multilineTextAlignment(.center)
        .padding(20)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(.black)
    }

    private var broken: some View {
        VStack(spacing: 12) {
            Text("The camera can't be opened").font(.headline)
            Text("Try it once more. If that doesn't help, restart the iPhone.").font(.subheadline)
            Button("Try again") { eyes.start() }.buttonStyle(.bordered).controlSize(.large)
        }
        .multilineTextAlignment(.center)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(.black)
    }

    private var controls: some View {
        VStack(spacing: 4) {
            HStack(spacing: 8) {
                if mode.looks {
                    chip(model.auto ? "Auto" : "Manual", model.auto ? "Takes the photo by itself" : "Takes the photo when you press the button") { model.chooseAuto(!model.auto) }
                }
                if mode.zooms, let can = eyes.can, can.most > 1 {
                    chip(CameraRules.zoomText(model.zoom), "Zoom \(CameraRules.zoomText(model.zoom))") { model.zoom = CameraRules.zoom(CameraRules.nextZoom(model.zoom), least: can.least, most: can.most) }
                }
                if mode.quality {
                    Button { picking = true } label: { pill(quality == .hd ? "HD" : quality.label) }
                        .accessibilityLabel("Quality of the document, \(quality.label)")
                        .confirmationDialog("Quality of the document: \(quality.label)", isPresented: $picking, titleVisibility: .visible) {
                            ForEach(ScanQuality.allCases) { new in Button(new.label) { choose(new) } }
                        }
                }
            }
            .frame(minHeight: 44)
            ZStack {
                HStack {
                    if mode.gallery, model.limit > 1 {
                        Button { choosing = true } label: { Image(systemName: "photo.on.rectangle").font(.title2).frame(width: 56, height: 56).contentShape(Rectangle()) }
                            .accessibilityLabel("Choose photos")
                            .disabled(!ready)
                    }
                    Spacer()
                    if !model.shots.isEmpty { done }
                }
                .padding(.horizontal, 24)
                shutterButton
            }
        }
        .padding(.vertical, 6)
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
    }

    private func pill(_ text: String) -> some View {
        Text(text).font(.subheadline.weight(.semibold)).monospacedDigit().lineLimit(1)
            .padding(.horizontal, 14).padding(.vertical, 8)
            .background(.white.opacity(0.18), in: Capsule())
            .frame(minWidth: 48, minHeight: 44)
            .contentShape(Rectangle())
    }

    private func chip(_ text: String, _ what: String, action: @escaping () -> Void) -> some View {
        Button(action: action) { pill(text) }.accessibilityLabel(text).accessibilityHint(what)
    }

    private var shutterButton: some View {
        let busy = model.taking || model.finishing || loading, count = watches ? step.count : nil
        return Button(action: take) {
            ZStack {
                Circle().strokeBorder(.white, lineWidth: 4).frame(width: 76, height: 76)
                Circle().fill(.white).frame(width: 60, height: 60)
                if busy { ProgressView().tint(.black) } else if let count { Text("\(count)").font(.title.weight(.semibold)).monospacedDigit().foregroundStyle(.black) }
            }
            .opacity(ready || busy ? 1 : 0.4)
        }
        .buttonStyle(.plain)
        .disabled(!ready)
        .accessibilityLabel("Take the photo")
        .accessibilityValue(count.map { "In \($0)" } ?? "")
    }

    private var done: some View {
        Button { model.finish() } label: {
            HStack(spacing: 4) {
                ZStack(alignment: .bottomTrailing) {
                    Color(white: 0.25)
                    if let thumb { Image(uiImage: thumb).resizable().scaledToFill().frame(width: 44, height: 56) }
                    Text("\(model.shots.count)").font(.caption.weight(.semibold)).monospacedDigit().padding(.horizontal, 5).padding(.vertical, 1).background(.black.opacity(0.7))
                }
                .frame(width: 44, height: 56)
                .clipShape(RoundedRectangle(cornerRadius: 6, style: .continuous))
                Image(systemName: "chevron.right").font(.headline)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(model.taking || model.finishing || loading)
        .accessibilityLabel(model.shots.count == 1 ? "Done, 1 photo" : "Done, \(model.shots.count) photos")
    }

    private var modes: some View {
        ScrollViewReader { scroll in
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 4) {
                    ForEach(strip) { m in
                        Button {
                            guard m != mode else { return }
                            if model.shots.isEmpty, !model.taking { change(m) } else { question = .change(m) }
                        } label: {
                            Text(m.label).font(.subheadline.weight(.semibold)).lineLimit(1)
                                .foregroundStyle(m == mode ? .black : .white)
                                .padding(.horizontal, 12).padding(.vertical, 6)
                                .background { if m == mode { Capsule().fill(.white) } }
                                .frame(minHeight: 44)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityAddTraits(m == mode ? .isSelected : [])
                    }
                }
                .padding(.horizontal, 8)
            }
            .onAppear { scroll.scrollTo(mode, anchor: .center) }
        }
        .disabled(model.finishing)
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
    }
}

private extension CameraFlash {
    var symbol: String {
        switch self {
        case .auto: "bolt.badge.automatic"
        case .on: "bolt.fill"
        case .off: "bolt.slash"
        }
    }
}

/// "Front" or "Back": two seconds, then it fades.
private struct CameraSideLabel: View {
    var text: String
    @State private var shows = true

    var body: some View {
        Text(text).font(.title2.weight(.semibold)).shadow(radius: 3).opacity(shows ? 1 : 0)
            .task {
                guard (try? await Task.sleep(for: .seconds(2))) != nil else { return }
                withAnimation(.easeOut(duration: 0.5)) { shows = false }
            }
    }
}

/// Everything drawn over the picture: the edges, the frame with the dark around it, the grid, and where it was tapped.
private struct CameraDrawings: View {
    var paper: Corners?
    var fit: CameraFit
    var frame: CGRect?
    /// A passport's: with the fold in the middle.
    var folds: Bool
    var grid: Bool
    var focus: CGPoint?

    var body: some View {
        Canvas { c, size in
            let all = CGRect(origin: .zero, size: size)
            if let frame {
                let hole = Path(roundedRect: frame, cornerRadius: 8)
                var dark = Path(all)
                dark.addPath(hole)
                c.fill(dark, with: .color(.black.opacity(0.5)), style: FillStyle(eoFill: true))
                c.stroke(hole, with: .color(.white), lineWidth: 1.5)
                if folds { c.stroke(line(CGPoint(x: frame.minX, y: frame.midY), CGPoint(x: frame.maxX, y: frame.midY)), with: .color(.white), style: StrokeStyle(lineWidth: 1.5, dash: [6, 6])) }
            }
            if grid {
                let over = frame ?? all
                for i in 1...2 {
                    let x = over.minX + over.width * CGFloat(i) / 3, y = over.minY + over.height * CGFloat(i) / 3
                    c.stroke(line(CGPoint(x: x, y: over.minY), CGPoint(x: x, y: over.maxY)), with: .color(.white.opacity(0.6)), lineWidth: 1)
                    c.stroke(line(CGPoint(x: over.minX, y: y), CGPoint(x: over.maxX, y: y)), with: .color(.white.opacity(0.6)), lineWidth: 1)
                }
            }
            if let p = paper?.on(size) {
                var edge = Path()
                edge.addLines(p.all)
                edge.closeSubpath()
                if fit == .good { c.fill(edge, with: .color(.brand.opacity(0.25))) }
                c.stroke(edge, with: .color(fit == .good ? .brand : .white), lineWidth: 3)
            }
            if let focus { c.stroke(Path(ellipseIn: CGRect(x: focus.x - 32, y: focus.y - 32, width: 64, height: 64)), with: .color(.white), lineWidth: 1) }
        }
    }

    private func line(_ a: CGPoint, _ b: CGPoint) -> Path {
        var p = Path()
        p.move(to: a)
        p.addLine(to: b)
        return p
    }
}

/// The frame around an exercise: a corner resizes it, inside it moves. [frame] is from 0 to 1 of the picture.
private struct CameraExercise: View {
    @Binding var frame: CGRect
    var size: CGSize
    @State private var held: (grip: Corners.Grip, from: CGRect)?

    var body: some View {
        Canvas { c, size in
            let r = place(size)
            var dark = Path(CGRect(origin: .zero, size: size))
            dark.addRect(r)
            c.fill(dark, with: .color(.black.opacity(0.5)), style: FillStyle(eoFill: true))
            c.stroke(Path(r), with: .color(.white), lineWidth: 1.5)
            for p in Corners(r).all { c.fill(Path(ellipseIn: CGRect(x: p.x - 8, y: p.y - 8, width: 16, height: 16)), with: .color(.white)) }
        }
        .contentShape(Rectangle())
        .gesture(DragGesture(minimumDistance: 2).onChanged { drag in
            guard size.width > 0, size.height > 0 else { return }
            if held == nil { held = CameraRules.grip(place(size), at: drag.startLocation).map { ($0, frame) } }
            guard let held else { return }
            frame = CameraRules.pulled(held.from, held.grip, by: CGSize(width: drag.translation.width / size.width, height: drag.translation.height / size.height),
                                       least: CGSize(width: 64 / size.width, height: 40 / size.height))
        }.onEnded { _ in held = nil })
        .accessibilityElement()
        .accessibilityLabel("Frame around the exercise")
        .accessibilityHint("It can be changed after the photo as well.")
    }

    private func place(_ size: CGSize) -> CGRect { CGRect(x: frame.minX * size.width, y: frame.minY * size.height, width: frame.width * size.width, height: frame.height * size.height) }
}

/**
 Screenshot mode (`-PJScreen docscan-camera`, and `docscan-camera-idCard`, `-passport`, `-maths`, `-count`): the simulator has no camera,
 so a made-up sheet lies on a table.
 */
enum CameraDemo {
    static let mode: CameraMode? = {
        guard let part = DocScanDemo.part, part.hasPrefix("camera") else { return nil }
        return CameraMode(rawValue: String(part.dropFirst("camera-".count))) ?? .documents
    }()

    static var isOn: Bool { mode != nil }
    static var paper: Corners? { mode == .documents ? Corners([CGPoint(x: 0.16, y: 0.12), CGPoint(x: 0.86, y: 0.15), CGPoint(x: 0.89, y: 0.88), CGPoint(x: 0.11, y: 0.86)]) : nil }

    static var table: some View {
        Canvas { c, size in
            c.fill(Path(CGRect(origin: .zero, size: size)), with: .color(Color(red: 0.36, green: 0.27, blue: 0.2)))
            var sheet = Path()
            sheet.addLines((paper ?? Corners(CGRect(x: 0.15, y: 0.3, width: 0.7, height: 0.35))).on(size).all)
            c.fill(sheet, with: .color(Color(white: 0.95)))
        }
    }
}
