import SwiftUI

/// Lengths and areas in a photo: something of known size, then points on what is measured, then the drawing.
struct MeasureView: View {
    var start: ToolStart
    @StateObject private var model = MeasureModel()

    init(start: ToolStart) { self.start = start }

    var body: some View { MeasureScreens(start: start, model: model, job: model.job) }
}

private struct MeasureScreens: View {
    var start: ToolStart
    @ObservedObject var model: MeasureModel
    @ObservedObject var job: ToolJob
    @EnvironmentObject private var nav: Navigator
    @Environment(\.dismiss) private var dismiss
    @State private var leaving = false
    @State private var depth = 0

    var body: some View {
        Group {
            if model.step == .photo || model.photo == nil { first } else if let photo = model.photo {
                Group {
                    switch model.step {
                    case .known: MeasureKnownScreen(model: model, photo: photo)
                    case .points: MeasurePointsScreen(model: model, photo: photo)
                    default: MeasureResultScreen(model: model, job: job, photo: photo)
                    }
                }
                .id(photo.id)
                .navigationBarBackButtonHidden(true)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button(action: back) { Image(systemName: "chevron.backward") }.tint(.primary).accessibilityLabel("Back").disabled(job.isBusy)
                    }
                }
            }
        }
        .background(Color.page)
        .toolbar(.hidden, for: .tabBar)
        .navigationBarTitleDisplayMode(.inline)
        .alert("Leave this photo?", isPresented: $leaving) {
            Button("Leave", role: .destructive, action: leave)
            Button("Stay", role: .cancel) {}
        } message: {
            Text("The points you have set will be lost.")
        }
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
        .task {
            guard let screen = DemoMode.screen, ["tool-measure-points", "tool-measure-result"].contains(screen) else { return }
            while model.photo == nil, !Task.isCancelled { try? await Task.sleep(for: .milliseconds(100)) }
            model.demo(screen.hasSuffix("result"))
        }
    }

    private var first: some View {
        ToolStartView(tool: .measure, title: "Measure in a photo",
                      message: "Put a sheet of paper, a bank card or something else of known size beside what you want to measure. Both must lie on the same flat surface. Then take a photo that shows all of it.",
                      kinds: [.picture], camera: .photo) { if let file = $0.first { model.open(file) } }
            .disabled(job.isBusy)
            .overlay { if job.isBusy { ProgressView("Opening the photo…").padding(24).background(.regularMaterial, in: RoundedRectangle(cornerRadius: 16, style: .continuous)) } }
            .navigationTitle(Tool.measure.title)
            .modifier(MeasureProblem(job: job))
    }

    /// One step back; nothing is lost by it until the photo is left.
    private func back() {
        switch model.step {
        case .result: model.go(.points)
        case .points: model.go(.known)
        default: if model.unsaved { leaving = true } else { leave() }
        }
    }

    private func leave() { if model.photo?.given == true { dismiss() } else { model.drop() } }
}

/// What went wrong, on a screen without a ToolFrame, which tells it itself.
struct MeasureProblem: ViewModifier {
    @ObservedObject var job: ToolJob

    func body(content: Content) -> some View {
        content.alert("That didn't work", isPresented: Binding(get: { job.problem != nil }, set: { if !$0 { job.problem = nil } })) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(job.problem ?? "")
        }
    }
}

/// [text] with room for the longest of the [others] that can stand here: the photo gets the rest of the height, and would move under the finger if a sentence took more or less of it.
private struct MeasureTip: View {
    var text: String
    var others: [String]
    var isProblem = false

    var body: some View {
        ZStack(alignment: .topLeading) {
            ForEach(others, id: \.self) { Text($0).hidden() }
            Text(text).foregroundStyle(isProblem ? Color.red : Color.secondary)
        }
        .font(.subheadline)
        // Larger, the words would leave nothing of the photo. VoiceOver reads them all the same.
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
    }
}

// MARK: - The known thing

private struct MeasureKnownScreen: View {
    @ObservedObject var model: MeasureModel
    var photo: MeasureModel.Photo
    @State private var typing = false

    var body: some View {
        let noun = model.known.kind.noun, wrong = !model.frameFits
        let what = "Put the frame's corners on those of \(noun). It must lie on the same flat surface as what you measure.", odd = "The frame has another shape than \(noun). Check its corners and the size."
        VStack(spacing: 0) {
            CropFrame(picture: photo.picture, corners: Binding(get: { model.corners }, set: { model.frame($0) }), label: "Photo with a frame for \(noun)", size: photo.size)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            MeasureTip(text: wrong ? odd : what, others: [what, odd], isProblem: wrong)
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach([MeasureKnown.a4, .letter, .card], id: \.kind) { k in choice(k.kind.title, model.known.kind == k.kind) { model.choose(k) } }
                    choice(MeasureKnown.Kind.own.title, model.known.kind == .own) { typing = true }
                }
                .padding(.horizontal, 16)
            }
            .dynamicTypeSize(...DynamicTypeSize.accessibility1)
            if model.known.long > model.known.short {
                HStack {
                    Text("Upper edge \(Self.plain(model.sides.upper)), side \(Self.plain(model.sides.side))").font(.subheadline)
                    Spacer(minLength: 8)
                    Button("Swap") { model.swapSides() }.frame(minWidth: 44, minHeight: 44)
                }
                .dynamicTypeSize(...DynamicTypeSize.accessibility1)
                .padding(.horizontal, 16)
            }
        }
        .padding(.bottom, 4)
        .bottomBar {
            HStack {
                Text(model.known.kind.title).font(.subheadline.weight(.semibold))
                Spacer(minLength: 8)
                Button { model.go(.points) } label: { Text("Next").font(.headline).frame(minWidth: 72, minHeight: 24) }
                    .primaryActionStyle()
                    .disabled(!model.isSet)
                    .accessibilityHint(model.isSet ? "" : "Set the frame's corners first")
            }
            .controlSize(.large)
            .padding(.horizontal, 16)
            .padding(.vertical, 12)
        }
        .navigationTitle("Known size")
        .sheet(isPresented: $typing) { MeasureOwnSize { model.choose($0) } }
    }

    private func choice(_ title: String, _ on: Bool, _ run: @escaping () -> Void) -> some View {
        Button(action: run) {
            Text(title).font(.subheadline.weight(.semibold)).padding(.horizontal, 14).frame(minHeight: 36)
                .foregroundStyle(on ? Color.brand : Color.primary)
                .background(on ? Color.brand.opacity(0.15) : Color.card, in: Capsule())
                .overlay { Capsule().strokeBorder(on ? Color.brand : Color.secondary.opacity(0.3)) }
                .frame(minHeight: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(on ? .isSelected : [])
    }

    /// "29.7 cm", or in inches where they are used.
    private static func plain(_ metres: Double) -> String {
        let inches = MeasureModel.usesInches
        return "\((metres * (inches ? 1 / 0.0254 : 100)).formatted(.number.precision(.fractionLength(0...2)).grouping(.never))) \(inches ? "in" : "cm")"
    }
}

/// Two sides to type.
private struct MeasureOwnSize: View {
    var use: (MeasureKnown) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var one = MeasureOwnSize.shown(MeasureModel.ownSize?.short)
    @State private var other = MeasureOwnSize.shown(MeasureModel.ownSize?.long)
    @FocusState private var first: Bool

    private static var each: Double { MeasureModel.usesInches ? 1 / 0.0254 : 100 }
    private static var unit: String { MeasureModel.usesInches ? "in" : "cm" }

    private static func shown(_ metres: Double?) -> String { metres.map { ($0 * each).formatted(.number.precision(.fractionLength(0...2)).grouping(.never)) } ?? "" }
    private static func typed(_ text: String) -> Double? { MeasureUnit.number(text).map { $0 / each }.flatMap { MeasureKnown.sides.contains($0) ? $0 : nil } }

    private var size: MeasureKnown? {
        guard let a = Self.typed(one), let b = Self.typed(other) else { return nil }
        return .own(a, b)
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    field("One side", $one).focused($first)
                    field("The other side", $other)
                } footer: {
                    Text("Anything flat with four right angles will do: a book, a tile, a box.")
                }
            }
            .navigationTitle("Own size")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Use") {
                        if let size { use(size) }
                        dismiss()
                    }
                    .disabled(size == nil)
                }
            }
            .onAppear { first = true }
        }
        .presentationDetents([.medium, .large])
    }

    private func field(_ name: String, _ text: Binding<String>) -> some View {
        let wrong = !text.wrappedValue.isEmpty && Self.typed(text.wrappedValue) == nil
        return LabeledContent(name) {
            HStack(spacing: 6) {
                TextField("0", text: text).keyboardType(.decimalPad).multilineTextAlignment(.trailing).foregroundStyle(wrong ? Color.red : Color.primary).accessibilityLabel(name)
                Text(Self.unit).foregroundStyle(.secondary)
            }
        }
    }
}

// MARK: - The points

private struct MeasurePointsScreen: View {
    @ObservedObject var model: MeasureModel
    var photo: MeasureModel.Photo
    @StateObject private var zoom = Zoom(most: 8)
    /// In the photo's pixels, so that it stays on what it shows; in the middle at first.
    @State private var aim: CGPoint
    /// Where the pointer was on the screen when a finger took it.
    @State private var from: CGPoint?
    @State private var felt = Date.distantPast
    @State private var ticks = 0

    /// How near the pointer jumps onto a point, on the screen; the live line shows its length when it is longer than [short] metres.
    private static let snap = 16.0, short = 0.2, lens: CGFloat = 112

    init(model: MeasureModel, photo: MeasureModel.Photo) {
        (self.model, self.photo) = (model, photo)
        _aim = State(initialValue: CGPoint(x: photo.size.width / 2, y: photo.size.height / 2))
    }

    /// As a place in the photo, and one that shows: an enlarged photo can be moved away under the pointer.
    private func seen(_ p: CGPoint) -> CGPoint {
        let frame = zoom.place.frame, q = zoom.toPicture(CGPoint(x: min(frame.width, max(0, p.x)), y: min(frame.height, max(0, p.y))))
        return CGPoint(x: min(photo.size.width, max(0, q.x)), y: min(photo.size.height, max(0, q.y)))
    }

    /// What the pointer does where it is now.
    private struct Now {
        var plane: MeasurePlane
        var outline: MeasureOutline
        /// The point it has jumped onto.
        var near: CGPoint?
        var pointer: CGPoint
        var next: MeasureOutline.Next
        var live: MeasurePlace?
    }

    private var now: Now {
        let plane = model.plane, outline = model.outline
        let free: CGPoint = zoom.place.frame == .zero ? aim : seen(zoom.toScreen(aim))
        let near: CGPoint? = outline.near(free, reach: Self.snap / zoom.scale), pointer: CGPoint = near ?? free
        return Now(plane: plane, outline: outline, near: near, pointer: pointer, next: outline.next(pointer, plane), live: outline.live(pointer, plane))
    }

    // In parts: one long expression is too much for the Mac's compiler.
    var body: some View {
        let now = now
        VStack(spacing: 0) {
            picture(now)
            MeasureTip(text: Self.tip(now.outline, now.next, onSurface: now.plane.at(now.pointer) != nil, near: now.near != nil, lost: now.outline.places(now.plane) == nil), others: Tips.all)
        }
        .bottomBar { bar(now) }
        .navigationTitle("Measure")
        .toolbar { ToolbarItemGroup(placement: .primaryAction) { tools(now.outline) } }
        .sensoryFeedback(.selection, trigger: ticks)
        // Felt when the pointer jumps onto a point, but not over and over; the point just set was felt already.
        .onChange(of: now.near) { _, near in if near != nil, Date().timeIntervalSince(felt) > 3 { tick() } }
    }

    private func label(_ points: Int) -> String { points == 0 ? "Photo with no points" : points == 1 ? "Photo with 1 point" : "Photo with \(points) points" }

    private func picture(_ now: Now) -> some View {
        ZoomPicture(picture: photo.picture, label: label(now.outline.spots.count), zoom: zoom, size: photo.size, canMove: false, margin: 8, grip: grip, onTap: { aim = $0 }) {
            Canvas { c, size in draw(c, size, now.outline, now.plane, now.pointer, now.live, now.next) }.accessibilityHidden(true)
        }
        .accessibilityElement(children: .combine)
        .accessibilityHint("The actions move the pointer")
        .accessibilityActions {
            ForEach(Self.ways, id: \.name) { way in Button("Pointer \(way.name)") { push(way.x, way.y) } }
        }
    }

    private func push(_ x: CGFloat, _ y: CGFloat) {
        let at = zoom.toScreen(aim)
        aim = seen(CGPoint(x: at.x + x, y: at.y + y))
    }

    private func bar(_ now: Now) -> some View {
        HStack(spacing: 8) {
            // Never a second line: the bar would grow and move the photo.
            Text(running(now)).font(.headline.monospacedDigit()).lineLimit(1).minimumScaleFactor(0.5)
                .frame(maxWidth: .infinity, alignment: .leading)
            Button {
                if now.next == .start || now.next == .add { tick() }
                model.plus(now.pointer)
            } label: { Image(systemName: "plus").font(.title2.weight(.semibold)).frame(width: 44, height: 32) }
                .primaryActionStyle()
                .disabled(now.next == .nothing)
                .accessibilityLabel("Set a point")
            HStack {
                if now.outline.spots.count > 1 { Button { model.go(.result) } label: { Text("Next").font(.headline).lineLimit(1).frame(minHeight: 24) }.secondaryActionStyle() }
            }
            .frame(maxWidth: .infinity, alignment: .trailing)
        }
        .controlSize(.large)
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
        .frame(minHeight: 56)
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
    }

    /// The length of the line that is being drawn.
    private func running(_ now: Now) -> String {
        guard let live = now.live else { return "" }
        return model.unit.length(length(now.outline, now.plane, live))
    }

    @ViewBuilder
    private func tools(_ outline: MeasureOutline) -> some View {
        Button { model.showsLengths.toggle() } label: { Image(systemName: model.showsLengths ? "eye.slash" : "eye") }
            .accessibilityLabel(model.showsLengths ? "Hide lengths" : "Show lengths").disabled(outline.spots.count < 2)
        Button { model.deleteAll() } label: { Image(systemName: "trash") }.accessibilityLabel("Delete all points").disabled(outline.spots.isEmpty)
        Button { model.undo() } label: { Image(systemName: "arrow.uturn.backward") }.accessibilityLabel("Undo").disabled(!model.canUndo)
    }

    private static let ways: [(name: String, x: CGFloat, y: CGFloat)] = [("left", -20, 0), ("right", 20, 0), ("up", 0, -20), ("down", 0, 20)]

    private func tick() {
        felt = Date()
        ticks += 1
    }

    /// One finger pushes the pointer from anywhere, so it is never under the finger.
    private var grip: ZoomGrip {
        ZoomGrip(takes: { _ in
            from = zoom.toScreen(seen(zoom.toScreen(aim)))
            return true
        }, moves: { _, way in
            guard let from else { return }
            aim = seen(CGPoint(x: from.x + way.width, y: from.y + way.height))
        }, ends: { from = nil })
    }

    private func length(_ outline: MeasureOutline, _ plane: MeasurePlane, _ live: MeasurePlace) -> Double { outline.spots.last.flatMap { plane.at($0.at) }?.to(live) ?? 0 }

    // MARK: Drawing

    private func draw(_ c: GraphicsContext, _ size: CGSize, _ outline: MeasureOutline, _ plane: MeasurePlane, _ pointer: CGPoint, _ live: MeasurePlace?, _ next: MeasureOutline.Next) {
        let running = live.flatMap { end in outline.spots.last.map { ($0.at, plane.toPhoto(end)) } }
        func lines(_ c: GraphicsContext, _ place: (CGPoint) -> CGPoint) {
            for (a, b) in outline.lines + (running.map { [$0] } ?? []) { twice(c, Path { $0.addLines([place(a), place(b)]) }, 5, 2.5) }
            for spot in outline.spots {
                c.fill(circle(place(spot.at), 6), with: .color(.white))
                c.fill(circle(place(spot.at), 4.5), with: .color(.brand))
            }
        }
        lines(c, zoom.toScreen)
        // None for a line that has an end off the surface.
        if model.showsLengths { for ((a, b), metres) in zip(outline.lines, outline.lengths(plane)) { if let metres { label(c, model.unit.length(metres), a, b) } } }
        if let running, let live, length(outline, plane, live) > Self.short { label(c, model.unit.length(length(outline, plane, live), decimals: 1), running.0, running.1) }
        guard !outline.closed else { return }
        // A ring with a cross whose middle is free, so that what is aimed at can be seen.
        let at = zoom.toScreen(pointer), r: CGFloat = 14
        var ring = circle(at, r)
        for (x, y) in [(1.0, 0.0), (-1, 0), (0, 1), (0, -1)] { ring.addLines([CGPoint(x: at.x + x * r * 0.4, y: at.y + y * r * 0.4), CGPoint(x: at.x + x * r * 1.4, y: at.y + y * r * 1.4)]) }
        var faint = c
        faint.opacity = next == .nothing ? 0.5 : 1
        twice(faint, ring, 4.5, 2)
        if from != nil { magnify(c, size, pointer, at, lines) }
    }

    private func circle(_ at: CGPoint, _ r: CGFloat) -> Path { Path(ellipseIn: CGRect(x: at.x - r, y: at.y - r, width: r * 2, height: r * 2)) }

    /// With a white edge, to be seen on any photo.
    private func twice(_ c: GraphicsContext, _ path: Path, _ wide: CGFloat, _ thin: CGFloat) {
        c.stroke(path, with: .color(.white), style: StrokeStyle(lineWidth: wide, lineCap: .round))
        c.stroke(path, with: .color(.brand), style: StrokeStyle(lineWidth: thin, lineCap: .round))
    }

    /// A length on the middle of its line. In white and black: the accent may be too light for words on it.
    private func label(_ c: GraphicsContext, _ words: String, _ a: CGPoint, _ b: CGPoint) {
        let text = c.resolve(Text(words).font(.system(size: 13, weight: .semibold)).foregroundStyle(Color.black)), size = text.measure(in: CGSize(width: 400, height: 100))
        let p = zoom.toScreen(a), q = zoom.toScreen(b), at = CGPoint(x: (p.x + q.x) / 2, y: (p.y + q.y) / 2)
        let pill = Path(roundedRect: CGRect(x: at.x - size.width / 2 - 6, y: at.y - size.height / 2 - 2, width: size.width + 12, height: size.height + 4), cornerRadius: size.height / 2 + 2)
        c.fill(pill, with: .color(.white))
        c.stroke(pill, with: .color(.brand), lineWidth: 1.5)
        c.draw(text, at: at)
    }

    /// What is under the pointer, larger: right at the top, or left when the pointer is there.
    private func magnify(_ c: GraphicsContext, _ size: CGSize, _ under: CGPoint, _ pointer: CGPoint, _ lines: (GraphicsContext, (CGPoint) -> CGPoint) -> Void) {
        let radius = Self.lens / 2, edge = 12 + radius, scale = zoom.scale * 3
        let at = CGPoint(x: pointer.y < edge * 2.2 && pointer.x > size.width / 2 ? edge : size.width - edge, y: edge), glass = circle(at, radius)
        func inLens(_ p: CGPoint) -> CGPoint { CGPoint(x: at.x + (p.x - under.x) * scale, y: at.y + (p.y - under.y) * scale) }
        c.fill(glass, with: .color(.black))
        var inside = c
        inside.clip(to: glass)
        inside.draw(Image(uiImage: photo.picture), in: CGRect(origin: inLens(.zero), size: CGSize(width: photo.size.width * scale, height: photo.size.height * scale)))
        lines(inside, inLens)
        var cross = Path()
        cross.addLines([CGPoint(x: at.x - radius, y: at.y), CGPoint(x: at.x + radius, y: at.y)])
        cross.addLines([CGPoint(x: at.x, y: at.y - radius), CGPoint(x: at.x, y: at.y + radius)])
        twice(inside, cross, 3, 1)
        c.stroke(glass, with: .color(.brand), lineWidth: 2)
    }

    // MARK: Words

    private enum Tips {
        static let lost = "A point isn't on the flat surface any more. Go back and check the frame."
        static let closed = "The shape is closed. Tap Next for its area."
        static let beyond = "The flat surface doesn't reach this far. Aim lower."
        static let start = "Aim at the first point: tap the photo, or drag to be exact. Then tap +."
        static let carryOn = "Tap + to go on from this point."
        static let stopped = "Go to an end of the line to go on from there."
        static let close = "Tap + to close the shape."
        static let stop = "Aim at the next point, or tap + here to end the line."
        static let tooLong = "All lines together can be 100 m long at most."
        static let tooFew = "Set one more point before you close the shape."
        static let more = "Set the next point with +. The first point closes the shape."
        static let next = "Aim at the next point and tap +."
        static let all = [lost, closed, beyond, start, carryOn, stopped, close, stop, tooLong, tooFew, more, next]
    }

    private static func tip(_ outline: MeasureOutline, _ next: MeasureOutline.Next, onSurface: Bool, near: Bool, lost: Bool) -> String {
        if lost { return Tips.lost }
        if outline.closed { return Tips.closed }
        if !onSurface { return Tips.beyond }
        switch next {
        case .start: return Tips.start
        case .carryOn: return Tips.carryOn
        case _ where !outline.drawing: return Tips.stopped
        case .close: return Tips.close
        case .stop: return Tips.stop
        case .nothing: return near && outline.spots.count == 2 ? Tips.tooFew : Tips.tooLong
        case .add: return outline.spots.count > 2 ? Tips.more : Tips.next
        }
    }
}

// MARK: - The drawing

private struct MeasureResultScreen: View {
    @ObservedObject var model: MeasureModel
    @ObservedObject var job: ToolJob
    var photo: MeasureModel.Photo
    @State private var shown: UIImage?
    @State private var deleting = false

    var body: some View {
        let drawing = model.drawing
        ToolFrame(job: job, keeping: Keeping(from: photo.from.map { [$0] } ?? [], kind: .area), ready: drawing != nil, summary: model.sheet.title, detail: model.asPicture ? "Picture" : "PDF", doing: "Making the file", make: model.make) {
            VStack(spacing: 8) {
                ZStack {
                    if let drawing {
                        // Until a new one is drawn, the old one stays.
                        if let shown {
                            Image(uiImage: shown).resizable().scaledToFit().background(.white).shadow(color: .black.opacity(0.2), radius: 4, y: 1).accessibilityLabel(drawing.description)
                        } else { ProgressView() }
                    } else {
                        EmptyStateView(symbol: "ruler", title: "These points can't be measured", message: "Go back and check the frame.")
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .padding(.horizontal, 24)
                .padding(.vertical, 12)
                if let doubt = model.doubt {
                    ToolHint("Exact to about ± \(model.unit.doubt(doubt)) in all, if everything lies on one flat surface. A photo from closer up is more exact.").padding(.horizontal, 16)
                }
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 4) {
                        choice("Unit", "ruler", $model.unit, MeasureUnit.allCases.map { ($0, $0.title) })
                        Button { model.turn() } label: { MeasureTile(title: "Turn", symbol: "rotate.right") }
                        choice("Size", "doc", $model.sheet, MeasureSheet.allCases.map { ($0, $0.title) })
                        choice("Type", "doc.richtext", $model.asPicture, [(false, "PDF"), (true, "Picture (JPG)")])
                        Button { deleting = true } label: { MeasureTile(title: "Delete", symbol: "trash") }
                    }
                    .padding(.horizontal, 12)
                }
                .padding(.bottom, 8)
            }
        }
        .navigationTitle("Measurement")
        .alert("Delete this drawing?", isPresented: $deleting) {
            Button("Delete", role: .destructive) { model.deleteDrawing() }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Its points go too. The photo stays, so you can measure again.")
        }
        .task(id: drawing) {
            guard let drawing, let made = try? await aside({ MeasureInk.picture(drawing, dpi: 150) }), !Task.isCancelled else { return }
            shown = made
        }
    }

    private func choice<Value: Hashable>(_ title: String, _ symbol: String, _ value: Binding<Value>, _ all: [(Value, String)]) -> some View {
        Menu {
            Picker(title, selection: value) { ForEach(all, id: \.0) { Text($0.1).tag($0.0) } }
        } label: { MeasureTile(title: title, symbol: symbol) }
            .accessibilityLabel(title)
            .accessibilityValue(all.first { $0.0 == value.wrappedValue }?.1 ?? "")
    }
}

private struct MeasureTile: View {
    var title: String
    var symbol: String

    var body: some View {
        VStack(spacing: 4) {
            Image(systemName: symbol).font(.title3).frame(height: 24)
            Text(title).font(.caption)
        }
        .frame(minWidth: 64, minHeight: 56)
        .contentShape(Rectangle())
    }
}
