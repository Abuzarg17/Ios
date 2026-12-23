import SwiftUI

/// ID card: photos of a card's one or two sides, or of an open passport, on a page at real size. First
/// what to photograph, side by side; then the frame around each; then the page itself.
struct IdCardView: View {
    var start: ToolStart
    @StateObject private var model: IdCardModel

    init(start: ToolStart) {
        self.start = start
        _model = StateObject(wrappedValue: IdCardModel(start))
    }

    var body: some View { IdCardScreens(start: start, model: model, job: model.job) }
}

private struct IdCardScreens: View {
    var start: ToolStart
    @ObservedObject var model: IdCardModel
    @ObservedObject var job: ToolJob
    @EnvironmentObject private var nav: Navigator
    @State private var source: PickSource?
    @State private var chosen = false
    /// How many screens were open with this one on top.
    @State private var depth = 0

    var body: some View {
        Group {
            if let crop = model.state.crop, let side = model.desk.cropped {
                IdCropScreen(model: model, job: job, crop: crop, side: side, again: { again(crop.at, side) }) {
                    // The back right after the front, the way that one was taken.
                    let goesOn = crop.fresh && model.state.needsBack && !model.hasNext && !side.chosen
                    model.cropDone()
                    if goesOn { scan() }
                }
                .id(side.file)
            } else if model.state.pages.isEmpty || model.state.needsBack {
                IdCaptureScreen(model: model, job: job, scan: { scan() }, choose: { choose($0) })
                    .asksBeforeLeaving(model.unsaved, title: "Leave without saving?", message: "The photos will be deleted.")
            } else {
                IdPagesScreen(model: model, job: job, scan: { scan() }, choose: { choose($0) }, again: again)
                    .asksBeforeLeaving(model.unsaved, title: "Leave without saving?", message: "The photos will be deleted.")
            }
        }
        .background(Color.page)
        .toolbar(.hidden, for: .tabBar)
        .navigationBarTitleDisplayMode(.inline)
        .picksFiles($source, kinds: [.picture], many: model.room != 1, mode: model.state.type == .passport ? .passport : .idCard, side: side) { model.add($0, chosen: chosen) }
        .onAppear {
            depth = nav.path.count
            model.open(start)
        }
        .onDisappear { if nav.path.count < depth { model.leave() } }
        .onChange(of: job.saved) { _, saved in
            guard saved else { return }
            model.saved()
            job.saved = false
        }
        .task {
            guard DemoMode.screen == "tool-idCard-crop" else { return }
            while model.state.pages.isEmpty { try? await Task.sleep(for: .milliseconds(100)) }
            while job.isBusy { try? await Task.sleep(for: .milliseconds(100)) }
            model.step { $0.crop(IdSpot(page: 0, side: 0)) }
        }
    }

    private func scan() {
        model.expect()
        open(.camera)
    }

    private func choose(_ from: PickSource) {
        model.expect()
        open(from)
    }

    /// The side there is once more, the way it was taken.
    private func again(_ at: IdSpot, _ side: IdSide) {
        model.expect(at)
        open(side.chosen ? .photos : .camera)
    }

    /// What PrintJet's camera says is wanted.
    private var side: CameraSide? {
        if let at = model.again {
            let two = model.state.both || model.state.pages[at.page].count == 2
            return two ? CameraSide(label: at.side == 0 ? "Front" : "Back") : nil
        }
        if model.state.needsBack { return CameraSide(label: "Back", waits: true) }
        return model.state.both && model.state.pages.isEmpty ? CameraSide(label: "Front") : nil
    }

    private func open(_ from: PickSource) {
        chosen = from != .camera
        source = from
    }
}

/// My files, the Files app or the photo library, for a picture that is there already.
private struct IdChooseMenu<Label: View>: View {
    var choose: (PickSource) -> Void
    @ViewBuilder var label: Label

    var body: some View {
        Menu {
            Button { choose(.photos) } label: { SwiftUI.Label("Photos", systemImage: "photo.on.rectangle") }
            Button { choose(.library) } label: { SwiftUI.Label("My files", systemImage: "folder") }
            Button { choose(.files) } label: { SwiftUI.Label("Files app", systemImage: "doc") }
        } label: { label }
    }
}

/// What the tool has to say, until it is closed.
private struct IdNote: View {
    @ObservedObject var model: IdCardModel

    var body: some View {
        if let note = model.note {
            Card {
                HStack(alignment: .top, spacing: 12) {
                    Image(systemName: "info.circle").foregroundStyle(Color.brand).accessibilityHidden(true)
                    Text(note).font(.subheadline)
                    Spacer(minLength: 0)
                    Button { model.note = nil } label: { Image(systemName: "xmark").frame(width: 44, height: 44) }
                        .foregroundStyle(.secondary)
                        .accessibilityLabel("Close")
                        .padding(-12)
                }
                .padding(16)
            }
        }
    }
}

private struct IdProblem: ViewModifier {
    @ObservedObject var job: ToolJob

    func body(content: Content) -> some View {
        content.alert("That didn't work", isPresented: Binding(get: { job.problem != nil }, set: { if !$0 { job.problem = nil } })) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(job.problem ?? "")
        }
    }
}

private struct IdUndo: ToolbarContent {
    var shown: Bool
    var busy: Bool
    var undo: () -> Void

    var body: some ToolbarContent {
        ToolbarItem(placement: .primaryAction) {
            if shown { Button(action: undo) { Image(systemName: "arrow.uturn.backward") }.accessibilityLabel("Undo").disabled(busy) }
        }
    }
}

// MARK: - Before a photo

/// What is wanted, and which side comes now.
private struct IdCaptureScreen: View {
    private enum Wanted: String, CaseIterable, Identifiable {
        case one = "One side", both = "Both sides", passport = "Passport"
        var id: Self { self }
    }

    @ObservedObject var model: IdCardModel
    @ObservedObject var job: ToolJob
    var scan: () -> Void
    var choose: (PickSource) -> Void
    @Environment(\.dynamicTypeSize) private var typeSize

    private var state: IdState { model.state }

    private var wanted: Binding<Wanted> {
        Binding(get: { state.type == .passport ? .passport : state.both ? .both : .one },
                set: { w in model.step { $0.choose(w == .passport ? .passport : .card, both: w == .both) } })
    }

    private var says: (title: String, text: String) {
        if state.needsBack { return ("Now the back", "Turn the card over and scan its other side.") }
        if state.type == .passport { return ("Open the passport", "Lay it flat and scan both pages together.") }
        return state.both ? ("First the front", "The back comes next. Both sides go on one page at their real size.")
            : ("One side of a card", "It goes in the middle of a page at its real size.")
    }

    private var side: String { state.needsBack ? "the back" : state.type == .passport ? "the passport" : state.both ? "the front" : "the card" }

    var body: some View {
        ScrollView {
            VStack(spacing: 16) {
                IdNote(model: model)
                if state.pages.isEmpty {
                    // Beside each other, or a menu in large writing.
                    if typeSize.isAccessibilitySize { picker.pickerStyle(.menu) } else { picker.pickerStyle(.segmented) }
                }
                VStack(spacing: 4) {
                    Text(says.title).font(.title2.weight(.semibold)).accessibilityAddTraits(.isHeader)
                    Text(says.text).font(.subheadline).foregroundStyle(.secondary)
                }
                .multilineTextAlignment(.center)
                IdPageView(state: state, page: 0, names: state.both ? ["Front", "Back"] : [state.name(of: IdSpot(page: 0, side: 0))])
                if state.needsBack { Button("Finish with the front only") { model.step { $0.frontOnly() } }.frame(minHeight: 44) }
            }
            .frame(maxWidth: 600)
            .padding(16)
            .frame(maxWidth: .infinity)
        }
        .disabled(job.isBusy)
        .bottomBar {
            Group {
                if let doing = job.doing {
                    HStack(spacing: 12) {
                        ProgressView()
                        Text("\(doing)…").font(.subheadline.weight(.semibold))
                        Spacer(minLength: 0)
                        Button("Stop") { job.stop() }.font(.subheadline.weight(.semibold))
                    }
                    .frame(minHeight: 44)
                } else {
                    VStack(spacing: 10) {
                        Button(action: scan) { Label("Scan \(side)", systemImage: "camera").font(.headline).frame(maxWidth: .infinity, minHeight: 24) }.primaryActionStyle()
                        IdChooseMenu(choose: choose) { Label("Choose a photo", systemImage: "photo.on.rectangle").frame(maxWidth: .infinity, minHeight: 24) }.secondaryActionStyle()
                    }
                    .controlSize(.large)
                }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 12)
        }
        .navigationTitle(state.type == .passport ? "Passport" : "ID card")
        .toolbar { IdUndo(shown: !model.desk.history.isEmpty, busy: job.isBusy) { model.step { $0.undo() } } }
        .modifier(IdProblem(job: job))
    }

    private var picker: some View {
        Picker("What to scan", selection: wanted) { ForEach(Wanted.allCases) { Text($0.rawValue).tag($0) } }
    }
}

// MARK: - The frame

/// The frame around one side of the card in its photo.
private struct IdCropScreen: View {
    @ObservedObject var model: IdCardModel
    @ObservedObject var job: ToolJob
    var crop: IdCrop
    var side: IdSide
    var again: () -> Void
    var done: () -> Void
    @State private var picture: UIImage?
    @State private var gone = false
    @State private var asking = false

    private static let edge = 1600

    private var state: IdState { model.state }
    private var name: String { state.name(of: crop.at) }

    var body: some View {
        VStack(spacing: 8) {
            Group {
                if model.note != nil { IdNote(model: model) } else {
                    Text(state.type == .passport ? "Move the corners to the edges of the open passport." : "Move the corners to the edges of the card.")
                        .font(.subheadline).foregroundStyle(.secondary).frame(maxWidth: .infinity, alignment: .leading)
                }
            }
            .padding(.horizontal, 16)
            ZStack {
                if let picture {
                    CropFrame(picture: picture, corners: Binding(get: { crop.corners }, set: { model.frame($0) }), label: "Photo of the \(name.lowercased()) with a frame", size: side.size)
                        .disabled(job.isBusy)
                } else if gone {
                    EmptyStateView(symbol: "photo", title: "This photo can't be shown", message: "Take it again.")
                } else { ProgressView() }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .padding(.top, 8)
        .bottomBar {
            VStack(spacing: 10) {
                HStack(spacing: 24) {
                    Button { model.auto() } label: { Text("Auto").frame(minWidth: 44, minHeight: 44) }.accessibilityHint("Looks for the edges")
                    Button { model.whole() } label: { Text("Whole picture").frame(minHeight: 44) }
                }
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 12) { retake; Spacer(minLength: 0); next }
                    VStack(spacing: 8) { next; retake }
                }
                .controlSize(.large)
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 8)
            .disabled(job.isBusy)
        }
        .navigationTitle(name == "Front" ? "First side: front" : name == "Back" ? "Second side: back" : name)
        .navigationBarBackButtonHidden(true)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button { if model.desk.cropUnsaved { asking = true } else { model.cropCancel() } } label: { Image(systemName: "chevron.backward") }
                    .tint(.primary)
                    .accessibilityLabel("Back")
                    .disabled(job.isBusy)
            }
        }
        .alert(crop.fresh ? "Discard this photo?" : "Discard the new frame?", isPresented: $asking) {
            Button("Discard", role: .destructive) { model.cropCancel() }
            Button("Stay", role: .cancel) {}
        }
        .modifier(IdProblem(job: job))
        .task {
            let file = side.file
            let cg = try? await aside { ScanImaging.load(file, maxPixels: Self.edge) }
            picture = cg.flatMap { $0 }.map { UIImage(cgImage: $0) }
            gone = picture == nil
        }
    }

    private var retake: some View {
        Button(action: again) { Text(side.chosen ? "Other photo" : "Retake").frame(minHeight: 24) }.secondaryActionStyle()
    }

    private var next: some View {
        Button(action: done) { Text(!crop.fresh ? "Done" : state.needsBack ? "Next" : "Continue").font(.headline).frame(minWidth: 72, minHeight: 24) }.primaryActionStyle()
    }
}

// MARK: - The finished pages

/// The finished pages, and everything that can still be changed about them.
private struct IdPagesScreen: View {
    @ObservedObject var model: IdCardModel
    @ObservedObject var job: ToolJob
    var scan: () -> Void
    var choose: (PickSource) -> Void
    var again: (IdSpot, IdSide) -> Void
    @State private var splitting = false
    @State private var naming = false
    @State private var typed = ""

    private var state: IdState { model.state }

    var body: some View {
        ToolFrame(
            job: job, keeping: Keeping(from: model.from, kind: state.type == .card ? .idCards : .passports, set: { $0.scanned = true }), ready: true,
            summary: state.pages.count == 1 ? "1 page" : "\(state.pages.count) pages",
            detail: state.paper == .original ? "The \(state.type == .card ? "card" : "passport") only" : "\(state.paper.label), real size",
            doing: "Making the PDF", make: model.make
        ) {
            ScrollView {
                VStack(spacing: 12) {
                    IdNote(model: model)
                    ForEach(state.pages.indices, id: \.self) { p in page(p) }
                    if state.isSingle { more }
                    settings
                }
                .frame(maxWidth: 600)
                .padding(16)
                .frame(maxWidth: .infinity)
            }
        }
        .navigationTitle(state.type == .card ? "ID card" : "Passport")
        .toolbar { IdUndo(shown: !model.desk.history.isEmpty, busy: job.isBusy) { model.step { $0.undo() } } }
        .alert("Make two pages?", isPresented: $splitting) {
            Button("Two pages") { model.step { $0.setPaper(.original) } }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("In Original size the picture of a card is the whole page, so the front and the back each get their own.")
        }
        .alert("Name", isPresented: $naming) {
            TextField("Name", text: $typed)
            Button("OK") { model.step { $0.setName(typed) } }
            Button("Cancel", role: .cancel) {}
        }
    }

    @ViewBuilder
    private func page(_ p: Int) -> some View {
        let sides = state.pages[p], names = sides.indices.map { state.name(of: IdSpot(page: p, side: $0)) }
        if state.pages.count > 1 { SectionTitle(text: "Page \(p + 1)") }
        IdPageView(state: state, page: p, names: names) { side in model.step { $0.crop(IdSpot(page: p, side: side)) } }
        Card {
            ForEach(Array(sides.enumerated()), id: \.element.file) { i, side in
                if i > 0 { Divider().padding(.leading, 16) }
                row(IdSpot(page: p, side: i), side, names[i])
            }
        }
    }

    private func row(_ at: IdSpot, _ side: IdSide, _ name: String) -> some View {
        let what = name.lowercased()
        let buttons = HStack(spacing: 0) {
            tool("crop", "Crop the \(what)") { model.step { $0.crop(at) } }
            tool("rotate.right", "Turn the \(what)") { model.step { $0.turn(at) } }
            tool(side.chosen ? "photo.on.rectangle" : "camera", side.chosen ? "Choose another photo of the \(what)" : "Take the \(what) again") { again(at, side) }
            tool("trash", "Delete the \(what)") { model.step { $0.remove(at) } }
        }
        return ViewThatFits(in: .horizontal) {
            HStack { Text(name); Spacer(minLength: 8); buttons }
            VStack(alignment: .leading, spacing: 0) { Text(name).padding(.top, 8); buttons }
        }
        .padding(.leading, 16)
        .padding(.trailing, 4)
        .padding(.vertical, 4)
    }

    private func tool(_ symbol: String, _ label: String, _ run: @escaping () -> Void) -> some View {
        Button(action: run) { Image(systemName: symbol).frame(width: 44, height: 44).contentShape(Rectangle()) }
            .buttonStyle(.plain)
            .foregroundStyle(Color.brand)
            .accessibilityLabel(label)
    }

    /// The back, another card on a page of its own, or a photo of one.
    private var more: some View {
        Card {
            if state.type == .card, state.pages.count == 1 {
                add("Add the back", "rectangle.on.rectangle") { model.step { $0.addBack() } }
                Divider().padding(.leading, 52)
            }
            add("Scan another", "camera", scan)
            Divider().padding(.leading, 52)
            IdChooseMenu(choose: choose) { addLabel("Another photo", "photo.on.rectangle") }
        }
    }

    private func add(_ title: String, _ symbol: String, _ run: @escaping () -> Void) -> some View { Button(action: run) { addLabel(title, symbol) } }

    private func addLabel(_ title: String, _ symbol: String) -> some View {
        HStack(spacing: 12) {
            Image(systemName: symbol).frame(width: 24)
            Text(title)
            Spacer(minLength: 0)
        }
        .foregroundStyle(Color.brand)
        .padding(.horizontal, 16)
        .frame(minHeight: 48)
        .contentShape(Rectangle())
    }

    private var settings: some View {
        Group {
            SectionTitle(text: "Page")
            Card {
                choice("Type", state.type.label, Binding(get: { state.type }, set: { t in model.step { $0.setType(t) } })) {
                    ForEach(IdType.allCases.filter { state.isSingle || $0 == .card }) { Text($0.label).tag($0) }
                }
                Divider().padding(.leading, 16)
                choice("Page size", state.paper.label, Binding(get: { state.paper }, set: { p in
                    if p == .original, !state.isSingle { splitting = true } else { model.step { $0.setPaper(p) } }
                })) { ForEach(IdPaper.allCases) { Text($0.label).tag($0) } }
                Divider().padding(.leading, 16)
                choice("Colours", ScanFilter(rawValue: state.filter)?.label ?? "", Binding(get: { state.filter }, set: { f in model.step { $0.setFilter(f) } })) {
                    ForEach(ScanFilter.allCases) { Text($0.label).tag($0.rawValue) }
                }
                if state.paper != .original {
                    Divider().padding(.leading, 16)
                    Toggle("Round corners", isOn: Binding(get: { state.rounded }, set: { on in model.step { $0.setRounded(on) } }))
                        .padding(.horizontal, 16)
                        .frame(minHeight: 52)
                }
                Divider().padding(.leading, 16)
                Button {
                    typed = model.name
                    naming = true
                } label: {
                    HStack {
                        Text("Name").foregroundStyle(.primary)
                        Spacer(minLength: 12)
                        Text(state.name ?? "Date and time").foregroundStyle(.secondary).lineLimit(1).truncationMode(.middle)
                    }
                    .padding(.horizontal, 16)
                    .frame(minHeight: 52)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
            }
        }
    }

    private func choice<V: Hashable, Options: View>(_ title: String, _ value: String, _ selection: Binding<V>, @ViewBuilder _ options: () -> Options) -> some View {
        let all = options()
        return HStack {
            Text(title)
            Spacer(minLength: 12)
            Picker(title, selection: selection) { all }.pickerStyle(.menu).labelsHidden().accessibilityLabel(title).accessibilityValue(value)
        }
        .padding(.leading, 16)
        .padding(.trailing, 4)
        .frame(minHeight: 52)
    }
}

// MARK: - The page

/// The page as it will be: its sides in their places, and outlines with their names where one is still
/// missing. A tap on a side is [onSide]. It is white paper in the dark too.
private struct IdPageView: View {
    var state: IdState
    var page: Int
    var names: [String]
    var onSide: ((Int) -> Void)?

    private var sides: [IdSide] { state.pages.indices.contains(page) ? state.pages[page] : [] }

    private var layout: IdLayout {
        IdLayout(state.type, state.paper, wide: names.indices.map { sides.indices.contains($0) ? sides[$0].isWide : state.type.width > state.type.height }, shape: sides.first?.shape)
    }

    var body: some View {
        let layout = layout
        GeometryReader { frame in
            let scale = frame.size.width / layout.width
            ForEach(Array(layout.places.enumerated()), id: \.offset) { i, place in
                spot(i, place)
                    .frame(width: place.width * scale, height: place.height * scale)
                    .position(x: place.midX * scale, y: place.midY * scale)
            }
        }
        .clipShape(RoundedRectangle(cornerRadius: 2))
        .background { RoundedRectangle(cornerRadius: 2).fill(.white).shadow(color: .black.opacity(0.2), radius: 3, y: 1) }
        .aspectRatio(layout.width / layout.height, contentMode: .fit)
        .frame(maxHeight: 340)
        .padding(4)
    }

    @ViewBuilder
    private func spot(_ i: Int, _ place: CGRect) -> some View {
        if sides.indices.contains(i) {
            // "Back" alone would sound like the arrow at the top.
            let spoken = names[i] == "Front" || names[i] == "Back" ? "\(names[i]) of the card" : names[i]
            if let onSide {
                Button { onSide(i) } label: { IdSideView(side: sides[i], place: place, state: state) }
                    .buttonStyle(.plain)
                    .accessibilityLabel(spoken)
                    .accessibilityHint("Crops it")
            } else { IdSideView(side: sides[i], place: place, state: state).accessibilityElement().accessibilityLabel(spoken) }
        } else { missing(names[i]) }
    }

    /// A dashed outline; a passport has its fold across the middle.
    private func missing(_ name: String) -> some View {
        let grey = Color(red: 0.37, green: 0.39, blue: 0.41), dashes = StrokeStyle(lineWidth: 1, dash: [5, 4]), passport = state.type == .passport
        return ZStack(alignment: passport ? .top : .center) {
            RoundedRectangle(cornerRadius: 4).strokeBorder(grey, style: dashes)
            if passport {
                GeometryReader { f in
                    Path { p in
                        p.move(to: CGPoint(x: 0, y: f.size.height / 2))
                        p.addLine(to: CGPoint(x: f.size.width, y: f.size.height / 2))
                    }
                    .stroke(grey, style: dashes)
                }
            }
            Text(name).font(.footnote.weight(.medium)).foregroundStyle(grey).lineLimit(1).minimumScaleFactor(0.5).padding(passport ? 12 : 4)
        }
    }
}

/// One cut-out side as it will be printed, smaller.
private struct IdSideView: View {
    /// What the picture depends on.
    private struct Look: Equatable {
        var side: IdSide, place: CGRect
        var type: IdType, paper: IdPaper, filter: String, rounded: Bool
    }

    var side: IdSide
    var place: CGRect
    var state: IdState
    @State private var picture: UIImage?
    @State private var gone = false

    var body: some View {
        ZStack {
            Color.white
            if let picture { Image(uiImage: picture).resizable() } else if gone { Image(systemName: "exclamationmark.triangle").foregroundStyle(.gray) } else { ProgressView().tint(.gray) }
        }
        .task(id: Look(side: side, place: place, type: state.type, paper: state.paper, filter: state.filter, rounded: state.rounded)) {
            let side = side, place = place, state = state
            let made = try? await aside { try autoreleasepool { try IdPictures.onPage(side, place, state, dpi: IdPictures.previewDpi) } }
            guard !Task.isCancelled else { return }
            picture = made.map { UIImage(cgImage: $0) }
            gone = made == nil
        }
    }
}
