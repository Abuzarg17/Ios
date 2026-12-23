import SwiftUI

/// Counts things in a photo: one of them as the example, then the marks, then a page with the total.
struct CountView: View {
    var start: ToolStart
    @StateObject private var model = CountModel()

    init(start: ToolStart) { self.start = start }

    var body: some View { CountScreens(start: start, model: model, job: model.job) }
}

private struct CountScreens: View {
    var start: ToolStart
    @ObservedObject var model: CountModel
    @ObservedObject var job: ToolJob
    @EnvironmentObject private var nav: Navigator
    @Environment(\.dismiss) private var dismiss
    @State private var question: Question?
    @State private var depth = 0

    private enum Question { case leave, back }

    // In parts: one long expression is too much for the Mac's compiler.
    var body: some View {
        screens
            .onAppear {
                depth = nav.path.count
                model.open(start)
            }
            .onDisappear { if nav.path.count < depth { job.stop() } }
            .onChange(of: job.saved) { _, saved in
                guard saved else { return }
                model.saved()
                job.saved = false
            }
            .task { await sample() }
    }

    private func sample() async {
        let steps: [String: CountDesk.Step] = ["tool-count-frame": .frame, "tool-count-marks": .marks, "tool-count-page": .page]
        guard let screen = DemoMode.screen, let step = steps[screen] else { return }
        while job.isBusy || model.photo == nil, !Task.isCancelled { try? await Task.sleep(for: .milliseconds(100)) }
        await model.demo(step)
    }

    private var screens: some View {
        Group {
            if let photo = model.photo {
                Group {
                    if model.desk.step == .page { CountPageScreen(model: model, job: job, photo: photo) } else { CountPhotoScreen(model: model, job: job, photo: photo) }
                }
                .id(photo.id)
                .navigationBarBackButtonHidden(true)
                .toolbar { ToolbarItem(placement: .cancellationAction) { backButton } }
            } else { first }
        }
        .background(Color.page)
        .toolbar(.hidden, for: .tabBar)
        .navigationBarTitleDisplayMode(.inline)
        .alert(question == .back ? "Go back?" : "Leave this count?", isPresented: asks, presenting: question) { answers($0) } message: { _ in Text("The marks and the total will be lost.") }
    }

    private var asks: Binding<Bool> { Binding(get: { question != nil }, set: { if !$0 { question = nil } }) }

    private var backButton: some View {
        Button(action: back) { Image(systemName: "chevron.backward") }.tint(.primary).accessibilityLabel("Back")
    }

    @ViewBuilder
    private func answers(_ what: Question) -> some View {
        Button(what == .back ? "Go back" : "Leave", role: .destructive) { if what == .back { _ = model.desk.back() } else { leave() } }
        Button("Stay", role: .cancel) {}
    }

    private var first: some View {
        ToolStartView(tool: .count, title: "Count things in a photo",
                      message: "Photograph things of one kind: pipes, coins, boxes, pills. Take them from straight above or straight ahead, side by side rather than in a heap. Then tap one of them.",
                      kinds: [.picture], camera: .photo) { if let file = $0.first { model.open(file) } }
            .disabled(job.isBusy)
            .overlay { if job.isBusy { ProgressView("Opening the photo…").padding(24).background(.regularMaterial, in: RoundedRectangle(cornerRadius: 16, style: .continuous)) } }
            .navigationTitle(Tool.count.title)
            .modifier(MeasureProblem(job: job))
    }

    /// One step back. From the marks it asks, as they go.
    private func back() {
        if job.isBusy { return job.stop() }
        switch model.desk.step {
        case .marks where model.unsaved: question = .back
        case .tap: leave()
        default: if !model.desk.back() { leave() }
        }
    }

    private func leave() { if model.photo?.given == true { dismiss() } else { model.drop() } }
}

// MARK: - On the photo

/// Tapping the example, fitting the frame around it, and correcting the marks.
private struct CountPhotoScreen: View {
    @ObservedObject var model: CountModel
    @ObservedObject var job: ToolJob
    var photo: CountModel.Photo
    @StateObject private var zoom = Zoom(most: 10)
    @State private var way = Way.move
    /// What a finger holds, and where it is on the screen.
    @State private var held: Held?
    @State private var finger = CGPoint.zero
    /// Marks a finger went over, to be removed.
    @State private var swept: Set<Int> = []
    @State private var sure = false
    @State private var asking = false
    @State private var ticks = 0
    @Environment(\.accessibilityVoiceOverEnabled) private var speaks
    /// VoiceOver can't point at a place: its actions move this. The photo's middle at first.
    @State private var aim: CGPoint?

    private enum Way: String, CaseIterable {
        case move, add, remove
        var title: String { rawValue.capitalized }
    }

    private enum Held: Equatable {
        case corner(Int, CountMark), all(CountMark), turn(CountMark), mark(Int), sweep(CGPoint)
    }

    /// How near to a handle a finger takes it, and how far the one for turning stands off.
    private static let reach: CGFloat = 28, stem: CGFloat = 34, lens: CGFloat = 112

    private var desk: CountDesk { model.desk }

    // In parts: one long expression is too much for the Mac's compiler.
    var body: some View {
        stage
            .modifier(MeasureProblem(job: job))
            .modifier(CountWord(model: model))
            .sheet(isPresented: $asking) { CountAskSheet(hasExample: desk.frame != nil) { model.ask($0, $1) } }
            .alert(swept.count == 1 ? "Remove this mark?" : "Remove \(swept.count) marks?", isPresented: $sure) { sweptButtons } message: { Text("The total goes down to \(desk.total - swept.count).") }
            .sensoryFeedback(.selection, trigger: ticks)
            // After the picture has got the margin of this step.
            .onChange(of: desk.step) { _, step in Task { look(step) } }
            // Another finger may choose this while one still holds a mark, which is then never let go.
            .onChange(of: way) { dropMark() }
            .onChange(of: desk.marks) { if !sure { swept = [] } }
    }

    private var stage: some View {
        VStack(spacing: 0) {
            // Larger, the words would leave little of the photo.
            Text(tip).font(.subheadline).dynamicTypeSize(...DynamicTypeSize.accessibility1).foregroundStyle(.secondary).multilineTextAlignment(.leading)
                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                .padding(.horizontal, 16)
                .padding(.vertical, 4)
            picture
            if desk.step == .marks { ways }
        }
        .bottomBar { bar }
        .navigationTitle(desk.step == .marks ? "Check the marks" : "Count")
        .toolbar { ToolbarItemGroup(placement: .primaryAction) { tools } }
    }

    private var picture: some View {
        ZoomPicture(picture: photo.picture, label: label, zoom: zoom, size: photo.size, canMove: true, margin: desk.step == .frame ? Self.stem + 12 : 24, grip: grip, onTap: tap, doubleTaps: desk.step != .marks || way == .move) {
            Canvas { c, size in draw(c, size) }.accessibilityHidden(true)
        }
        .accessibilityElement(children: .combine)
        .accessibilityActions { actions }
        .disabled(job.isBusy)
    }

    private var ways: some View {
        Picker("A tap or a finger on the photo", selection: $way) { ForEach(Way.allCases, id: \.self) { Text($0.title).tag($0) } }
            .pickerStyle(.segmented)
            .padding(.horizontal, 16)
            .padding(.vertical, 8)
            .disabled(job.isBusy)
    }

    @ViewBuilder
    private var tools: some View {
        if desk.step == .marks {
            Button { model.desk.undo() } label: { Image(systemName: "arrow.uturn.backward") }.accessibilityLabel("Undo").disabled(!desk.canUndo || job.isBusy)
        }
        if Claude.isAvailable {
            Button { asking = true } label: { Image(systemName: "sparkles") }.accessibilityLabel("Count with the AI").disabled(job.isBusy)
        }
    }

    @ViewBuilder
    private var sweptButtons: some View {
        Button("Remove", role: .destructive) {
            model.desk.remove(swept)
            swept = []
        }
        Button("Cancel", role: .cancel) { swept = [] }
    }

    private var label: String {
        switch desk.step {
        case .tap: "Photo"
        case .frame: "Photo with a frame around the example"
        default: "Photo with \(desk.total == 1 ? "1 mark" : "\(desk.total) marks")"
        }
    }

    private var tip: String {
        switch desk.step {
        case .tap: return "Tap one of the things to count. It should be easy to see all of it."
        case .frame: return "Fit the frame closely around all of this one. The round handle turns it."
        default: break
        }
        switch way {
        case .move: return "Found by its shape, so look it over. Drag a mark to move it."
        case .add: return "Tap whatever has no mark yet."
        case .remove: return "Tap a mark that is wrong, or go over several with a finger."
        }
    }

    // MARK: The bar

    @ViewBuilder
    private var bar: some View {
        VStack(spacing: 8) {
            if let what = job.doing {
                HStack(spacing: 12) {
                    ProgressView()
                    Text("\(what)…").font(.subheadline.weight(.semibold))
                    Spacer(minLength: 0)
                    Button("Stop") { job.stop() }.font(.subheadline.weight(.semibold)).frame(minWidth: 44, minHeight: 44)
                }
                if let part = job.progress { ProgressView(value: part) }
            } else {
                HStack(spacing: 12) {
                    switch desk.step {
                    case .tap:
                        Text("Tap one example").font(.subheadline.weight(.semibold))
                        Spacer(minLength: 0)
                    case .frame:
                        Button { _ = model.desk.back() } label: { Text("Another one").frame(minHeight: 24) }.secondaryActionStyle()
                        Spacer(minLength: 0)
                        Button { model.count() } label: { Text("Count").font(.headline).frame(minWidth: 72, minHeight: 24) }.primaryActionStyle()
                    default:
                        Text(desk.total == 1 ? "1 object" : "\(desk.total) objects").font(.title3.weight(.semibold).monospacedDigit()).lineLimit(1).minimumScaleFactor(0.6)
                        Spacer(minLength: 0)
                        Button { model.desk.toPage() } label: { Text("Next").font(.headline).frame(minWidth: 72, minHeight: 24) }.primaryActionStyle()
                    }
                }
                .controlSize(.large)
            }
        }
        .frame(minHeight: 48)
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
    }

    // MARK: Fingers

    private func tap(_ p: CGPoint) {
        guard !job.isBusy else { return }
        switch desk.step {
        case .tap: model.tap(p)
        case .marks where way == .add:
            model.desk.add(at: p)
            ticks += 1
        case .marks where way == .remove:
            guard let i = desk.mark(at: p, beyond: 12 / zoom.scale) else { return }
            model.desk.remove([i])
            ticks += 1
        default: break
        }
    }

    private var pointer: CGPoint { aim ?? CGPoint(x: photo.size.width / 2, y: photo.size.height / 2) }

    private static let ways: [(name: String, x: CGFloat, y: CGFloat)] = [("left", -20, 0), ("right", 20, 0), ("up", 0, -20), ("down", 0, 20)]

    @ViewBuilder
    private var actions: some View {
        if desk.step == .frame {
            ForEach(Self.ways, id: \.name) { way in Button("Frame \(way.name)") { change { $0.moved(CGSize(width: way.x / zoom.scale, height: way.y / zoom.scale), in: photo.size) } } }
            Button("Wider") { change { resized($0, 1.1, 1) } }
            Button("Narrower") { change { resized($0, 1 / 1.1, 1) } }
            Button("Higher") { change { resized($0, 1, 1.1) } }
            Button("Lower") { change { resized($0, 1, 1 / 1.1) } }
            Button("Turn clockwise") { change { turned($0, 10) } }
            Button("Turn anticlockwise") { change { turned($0, -10) } }
        } else {
            if desk.step == .tap { Button("Use the thing at the pointer") { model.tap(pointer) } }
            if desk.step == .marks {
                Button("Add a mark at the pointer") { model.desk.add(at: pointer) }
                Button("Remove the mark at the pointer") { if let i = desk.mark(at: pointer, beyond: 20 / zoom.scale) { model.desk.remove([i]) } }
            }
            ForEach(Self.ways, id: \.name) { way in Button("Pointer \(way.name)") { push(way.x, way.y) } }
        }
    }

    private func push(_ x: CGFloat, _ y: CGFloat) {
        let to = CGPoint(x: pointer.x + x / zoom.scale, y: pointer.y + y / zoom.scale)
        aim = CGPoint(x: min(photo.size.width, max(0, to.x)), y: min(photo.size.height, max(0, to.y)))
    }

    private func change(_ how: (CountMark) -> CountMark) { if let m = desk.frame { model.desk.setFrame(how(m)) } }

    private func resized(_ m: CountMark, _ wide: Double, _ high: Double) -> CountMark { CountMark(x: m.x, y: m.y, width: m.width * wide, height: m.height * high, turn: m.turn) }

    private func turned(_ m: CountMark, _ degrees: Double) -> CountMark { CountMark(x: m.x, y: m.y, width: m.width, height: m.height, turn: m.turn + degrees * .pi / 180) }

    private var grip: ZoomGrip? {
        if desk.step == .frame { return ZoomGrip(takes: takeFrame, moves: moveFrame, ends: { held = nil }) }
        guard desk.step == .marks else { return nil }
        switch way {
        case .add: return nil
        case .move: return ZoomGrip(takes: takeMark, moves: moveMark, ends: dropMark)
        case .remove: return ZoomGrip(takes: beginSweep, moves: sweep, ends: endSweep)
        }
    }

    private func moveMark(_ p: CGPoint, _ gone: CGSize) {
        finger = p
        model.desk.move(inPhoto(gone))
    }

    private func dropMark() {
        model.desk.letGo()
        held = nil
    }

    private func beginSweep(_ p: CGPoint) -> Bool {
        guard !job.isBusy else { return false }
        held = .sweep(zoom.toPicture(p))
        swept = []
        return true
    }

    private func endSweep() {
        held = nil
        if !swept.isEmpty { sure = true }
    }

    private func inPhoto(_ way: CGSize) -> CGSize { CGSize(width: way.width / zoom.scale, height: way.height / zoom.scale) }

    /// Where the handle for turning is: over the middle of the upper side.
    private func turner(_ m: CountMark) -> CGPoint { zoom.toScreen(m.handle(Self.stem / zoom.scale)) }

    private func takeFrame(_ p: CGPoint) -> Bool {
        guard let m = desk.frame, !job.isBusy else { return false }
        func far(_ q: CGPoint) -> CGFloat { hypot(q.x - p.x, q.y - p.y) }
        let corners = m.corners.map(zoom.toScreen), nearest = corners.indices.min { far(corners[$0]) < far(corners[$1]) } ?? 0, handle = turner(m)
        finger = p
        if far(handle) <= Self.reach, far(handle) < far(corners[nearest]) { held = .turn(m) } else if far(corners[nearest]) <= Self.reach { held = .corner(nearest, m) } else if m.contains(zoom.toPicture(p)) { held = .all(m) } else { return false }
        return true
    }

    private func moveFrame(_ p: CGPoint, _ gone: CGSize) {
        finger = p
        switch held {
        case .corner(let i, let from): model.desk.setFrame(from.pulled(i, by: inPhoto(gone), least: 16 / zoom.scale, in: photo.size))
        case .all(let from): model.desk.setFrame(from.moved(inPhoto(gone), in: photo.size))
        case .turn(let from): model.desk.setFrame(from.turned(to: zoom.toPicture(p)))
        default: break
        }
    }

    private func takeMark(_ p: CGPoint) -> Bool {
        guard !job.isBusy, let i = desk.mark(at: zoom.toPicture(p), beyond: 8 / zoom.scale) else { return false }
        finger = p
        held = .mark(i)
        model.desk.hold(i)
        return true
    }

    private func sweep(_ p: CGPoint, _ gone: CGSize) {
        guard case .sweep(let last) = held else { return }
        let now = zoom.toPicture(p)
        swept.formUnion(desk.touched(from: last, to: now, step: 4 / zoom.scale))
        held = .sweep(now)
    }

    /// A small example comes near enough to take its corners; the marks are seen whole.
    private func look(_ step: CountDesk.Step) {
        way = .move
        swept = []
        zoom.reset()
        guard step == .frame, let m = desk.frame, desk.step == step else { return }
        let frame = zoom.place.frame
        zoom.by(m.closeUp(in: frame, scale: zoom.scale, stem: Self.stem + 12), around: zoom.toScreen(m.center))
        let now = zoom.toScreen(m.center)
        zoom.by(1, around: .zero, pan: CGPoint(x: frame.width / 2 - now.x, y: frame.height / 2 - now.y))
    }

    // MARK: Drawing

    private func draw(_ c: GraphicsContext, _ size: CGSize) {
        if speaks, desk.step == .tap { cross(c) }
        if desk.step == .frame, let m = desk.frame {
            let handle = turner(m), top = zoom.toScreen(m.handle(0))
            twice(c, Path { $0.addLines([top, handle]) }, 4, 2)
            twice(c, outline(m, zoom.toScreen), 4, 2)
            for p in m.corners.map(zoom.toScreen) { dot(c, p, 8) }
            dot(c, handle, 11)
            c.draw(Text(Image(systemName: "arrow.clockwise")).font(.system(size: 11, weight: .bold)).foregroundStyle(Color.brand), at: handle)
            if case .corner(let i, _) = held { magnify(c, size, m.corners[i]) }
        }
        guard desk.step == .marks else { return }
        marks(c, zoom.toScreen, zoom.scale)
        if speaks { cross(c) }
        if case .mark(let i) = held, desk.marks.indices.contains(i) { magnify(c, size, desk.marks[i].center) }
    }

    private func marks(_ c: GraphicsContext, _ place: (CGPoint) -> CGPoint, _ scale: CGFloat) {
        let all = desk.marks, numbers = CountPage.numbersFit(all, scale: scale, letters: 17, free: 4)
        var moving: Int?
        if case .mark(let i) = held { moving = i }
        for (i, m) in all.enumerated() {
            let path = outline(m, place), red = swept.contains(i), at = place(m.center)
            if red { c.fill(path, with: .color(.red.opacity(0.3))) }
            c.stroke(path, with: .color(.white.opacity(0.8)), lineWidth: 3)
            c.stroke(path, with: .color(red ? .red : Color(uiColor: CountInk.blue)), lineWidth: red || i == moving ? 2.5 : 1.5)
            if numbers {
                let text = Text("\(i + 1)").font(.system(size: 17, weight: .bold))
                let edges: [(CGFloat, CGFloat)] = [(-1, 0), (1, 0), (0, -1), (0, 1)]
                for (x, y) in edges { c.draw(text.foregroundStyle(Color.black.opacity(0.7)), at: CGPoint(x: at.x + x, y: at.y + y)) }
                c.draw(text.foregroundStyle(Color.white), at: at)
            } else {
                c.fill(circle(at, 4), with: .color(.white))
                c.fill(circle(at, 3), with: .color(red ? .red : Color(uiColor: CountInk.blue)))
            }
        }
    }

    /// VoiceOver's pointer, for those who see it as well.
    private func cross(_ c: GraphicsContext) {
        let at = zoom.toScreen(pointer)
        var path = Path()
        path.addLines([CGPoint(x: at.x - 12, y: at.y), CGPoint(x: at.x + 12, y: at.y)])
        path.addLines([CGPoint(x: at.x, y: at.y - 12), CGPoint(x: at.x, y: at.y + 12)])
        twice(c, path, 4, 2)
    }

    private func outline(_ m: CountMark, _ place: (CGPoint) -> CGPoint) -> Path {
        Path {
            $0.addLines(m.corners.map(place))
            $0.closeSubpath()
        }
    }

    private func circle(_ at: CGPoint, _ r: CGFloat) -> Path { Path(ellipseIn: CGRect(x: at.x - r, y: at.y - r, width: r * 2, height: r * 2)) }

    private func dot(_ c: GraphicsContext, _ at: CGPoint, _ r: CGFloat) {
        c.fill(circle(at, r), with: .color(.white))
        c.stroke(circle(at, r), with: .color(.brand), lineWidth: 2)
    }

    /// With a white edge, to be seen on any photo.
    private func twice(_ c: GraphicsContext, _ path: Path, _ wide: CGFloat, _ thin: CGFloat) {
        c.stroke(path, with: .color(.white), style: StrokeStyle(lineWidth: wide, lineCap: .round, lineJoin: .round))
        c.stroke(path, with: .color(.brand), style: StrokeStyle(lineWidth: thin, lineCap: .round, lineJoin: .round))
    }

    /// What is under the finger, larger: right at the top, or left when the finger is there.
    private func magnify(_ c: GraphicsContext, _ size: CGSize, _ under: CGPoint) {
        let radius = Self.lens / 2, edge = 12 + radius, scale = zoom.scale * 2.5
        let at = CGPoint(x: finger.y < edge * 2.2 && finger.x > size.width / 2 ? edge : size.width - edge, y: edge), glass = circle(at, radius)
        func inLens(_ p: CGPoint) -> CGPoint { CGPoint(x: at.x + (p.x - under.x) * scale, y: at.y + (p.y - under.y) * scale) }
        c.fill(glass, with: .color(.black))
        var inside = c
        inside.clip(to: glass)
        inside.draw(Image(uiImage: photo.picture), in: CGRect(origin: inLens(.zero), size: CGSize(width: photo.size.width * scale, height: photo.size.height * scale)))
        let shown: [CountMark] = desk.step == .frame ? [desk.frame].compactMap { $0 } : desk.marks
        for m in shown { twice(inside, outline(m, inLens), 3, 1.5) }
        c.stroke(glass, with: .color(.brand), lineWidth: 2)
    }
}

/// What came of a count that isn't on the photo.
private struct CountWord: ViewModifier {
    @ObservedObject var model: CountModel

    func body(content: Content) -> some View {
        content.alert(title, isPresented: Binding(get: { model.word != nil }, set: { if !$0 { model.word = nil } }), presenting: model.word) { _ in
            Button("OK", role: .cancel) {}
        } message: { word in
            switch word {
            case .onlyOne: Text("Nothing else looks like the one in the frame. Go back and fit the frame more closely, or set marks by hand.\(Claude.isAvailable ? " The AI can count things that look different from each other." : "")")
            case .nothing(let kept): Text(kept ? "The AI saw nothing that fits. The marks stay as they were." : "The AI saw nothing that fits. Set marks by hand, or go back and choose another example.")
            }
        }
    }

    private var title: String { if case .onlyOne = model.word { "Only one was found" } else { "Nothing was found" } }
}

/// What the AI shall count. Only its button sends the photo.
private struct CountAskSheet: View {
    var hasExample: Bool
    var ask: (CountKind, String) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var kind: CountKind
    @State private var words = ""

    init(hasExample: Bool, ask: @escaping (CountKind, String) -> Void) {
        (self.hasExample, self.ask) = (hasExample, ask)
        _kind = State(initialValue: hasExample ? .like : .pipes)
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Picker("Count", selection: $kind) { ForEach(CountKind.allCases.filter { hasExample || $0 != .like }) { Text($0.title).tag($0) } }
                    TextField("Only some of them, such as “red ones”", text: $words, axis: .vertical).lineLimit(1...3)
                } footer: {
                    Text(hasExample ? "The AI can also count things that lie in a heap or look different from each other." : "To count anything else, tap one of the things in the photo first.")
                }
                Section {
                    Button {
                        ask(kind, words)
                        dismiss()
                    } label: { Label("Send the photo and count", systemImage: "sparkles").frame(minHeight: 28) }
                } footer: {
                    Text("The photo is sent to Anthropic, the company behind the AI, which may keep it for 30 days. The AI can make mistakes: check the marks.")
                }
            }
            .navigationTitle("Count with the AI")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
        }
        .presentationDetents([.medium, .large])
    }
}

// MARK: - The page

private struct CountPageScreen: View {
    @ObservedObject var model: CountModel
    @ObservedObject var job: ToolJob
    var photo: CountModel.Photo
    @StateObject private var zoom = Zoom()
    @State private var shown: UIImage?

    /// All that the picture of the page depends on.
    private struct Key: Equatable {
        var page: CountPage
        var marks: [CountMark]
    }

    var body: some View {
        let desk = model.desk, page = desk.page
        ToolFrame(job: job, keeping: Keeping(from: photo.from.map { [$0] } ?? [], kind: .count), ready: true, summary: desk.total == 1 ? "1 object" : "\(desk.total) objects",
                  detail: "\(page.paper.title), \(page.lying ? "landscape" : "portrait")", doing: "Making the page", make: model.make) {
            VStack(spacing: 8) {
                ZStack {
                    // Until a new one is drawn, the old one stays.
                    if let shown { ZoomPicture(picture: shown, label: "Page with the photo and “Objects: \(desk.total)”\(page.showsMarks ? "" : ", marks hidden")", zoom: zoom, margin: 16) } else { ProgressView() }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 4) {
                        Button { model.desk.page.showsMarks.toggle() } label: { tile(page.showsMarks ? "Hide marks" : "Show marks", page.showsMarks ? "eye.slash" : "eye") }
                        Button { model.desk.page.lying.toggle() } label: { tile("Turn", "rotate.right") }
                        Menu {
                            Picker("Size", selection: $model.desk.page.paper) { ForEach(CountPage.Paper.allCases, id: \.self) { Text($0.title).tag($0) } }
                        } label: { tile("Size", "doc") }
                            .accessibilityLabel("Size")
                            .accessibilityValue(page.paper.title)
                    }
                    .padding(.horizontal, 12)
                }
                .padding(.bottom, 8)
            }
        }
        .navigationTitle("Page")
        .task(id: Key(page: page, marks: desk.marks)) {
            let image = photo.image, marks = desk.marks
            guard let made = try? await aside({ CountInk.picture(page, image, marks, edge: 1600) }), !Task.isCancelled else { return }
            shown = made
        }
    }

    private func tile(_ title: String, _ symbol: String) -> some View {
        VStack(spacing: 4) {
            Image(systemName: symbol).font(.title3).frame(height: 24)
            Text(title).font(.caption)
        }
        .frame(minWidth: 72, minHeight: 56)
        .contentShape(Rectangle())
    }
}
