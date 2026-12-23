import SwiftUI

/// The sheet that makes a signature: drawn, typed or from a photo. It is saved already when [onMade] gets it.
struct SignatureMaker: View {
    var onMade: (Signature) -> Void
    @StateObject private var making = SignatureMaking()
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        SignatureWays(making: making, job: making.job) { dismiss() }
            .task {
                making.onMade = {
                    onMade($0)
                    dismiss()
                }
                SignatureDemo.start(making)
            }
    }
}

/// The ways to make one, and the pages they lead to.
private struct SignatureWays: View {
    @ObservedObject var making: SignatureMaking
    @ObservedObject var job: ToolJob
    var close: () -> Void
    @AppStorage("signature found by itself") private var auto = true
    @State private var source: PickSource?
    /// What is picked comes from the camera.
    @State private var photographed = false
    @State private var password = ""

    var body: some View {
        NavigationStack(path: $making.path) {
            List {
                Section {
                    way("Draw", "With your finger", "pencil.and.scribble") { making.draw() }
                    way("Type", "In a handwriting font", "keyboard") { making.type() }
                }
                Section {
                    way("Camera", auto ? "Photograph the whole page" : "Photograph the signature close up", "camera") { pick(.photo) }
                    Toggle("Find the signature by itself", isOn: $auto)
                    way("Photos", nil, "photo.on.rectangle") { pick(.photos) }
                    way("My files", "A PDF or a picture", "folder") { pick(.library) }
                    way("Files app", "A PDF or a picture", "doc") { pick(.files) }
                } header: {
                    Text("From paper or a document")
                } footer: {
                    Text("Signatures are kept on this iPhone only.")
                }
            }
            .safeAreaInset(edge: .bottom) { if job.isBusy { SignatureBusy(making: making, job: job).padding(.horizontal, 20).background(.bar) } }
            .navigationTitle("New signature")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel", action: close) } }
            .navigationDestination(for: SignatureMaking.Step.self) { step in
                switch step {
                case .draw: SignatureDrawPage(making: making, job: job)
                case .type: SignatureTypePage(making: making, job: job)
                case .crop: SignatureCropPage(making: making, job: job)
                case .found: SignatureFoundPage(making: making, job: job)
                case .touch: SignatureTouchPage(making: making, job: job)
                }
            }
        }
        .picksFiles($source, kinds: [.pdf, .picture], mode: auto ? .signature : .photo) { if let file = $0.first { making.open(file, search: photographed && auto) } }
        .alert("That didn't work", isPresented: Binding(get: { job.problem != nil }, set: { if !$0 { job.problem = nil } })) {
            Button("OK", role: .cancel) {}
        } message: { Text(job.problem ?? "") }
        .alert("Enter password", isPresented: Binding(get: { making.locked != nil }, set: { if !$0 { making.locked = nil } }), presenting: making.locked) { locked in
            SecureField("Password", text: $password)
            Button("Open") {
                let typed = password
                password = ""
                // After the alert has gone: a wrong password shows it again.
                Task { making.unlock(locked.file, typed) }
            }
            Button("Cancel", role: .cancel) { password = "" }
        } message: { locked in
            Text(locked.wrong ? "That password doesn't open “\(locked.file.name)”. Try again." : "“\(locked.file.name)” is locked.")
        }
        // A pull at the sheet mustn't lose what is being made.
        .interactiveDismissDisabled(!making.path.isEmpty || job.isBusy)
        .onDisappear { making.leave() }
    }

    private func pick(_ from: PickSource) { (source, photographed) = (from, from == .photo) }

    private func way(_ title: String, _ hint: String?, _ symbol: String, _ start: @escaping () -> Void) -> some View {
        Button(action: start) {
            HStack(spacing: 14) {
                IconBadge(symbol: symbol, size: 36)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).foregroundStyle(.primary)
                    if let hint { Text(hint).font(.footnote).foregroundStyle(.secondary) }
                }
                Spacer(minLength: 0)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(job.isBusy)
    }
}

/// What is going on, and a way to end it.
private struct SignatureBusy: View {
    var making: SignatureMaking
    @ObservedObject var job: ToolJob

    var body: some View {
        HStack(spacing: 12) {
            ProgressView()
            Text("\(job.doing ?? "")…").font(.subheadline.weight(.semibold))
            Spacer(minLength: 0)
            Button("Cancel") { making.stop() }.font(.subheadline.weight(.semibold))
        }
        .frame(minHeight: 52)
    }
}

// MARK: - The pages

private extension View {
    /// The bar of such a page. [lost], if anything is, is what Back asks about first.
    func signaturePage(_ title: String, _ job: ToolJob, _ action: String? = nil, ready: Bool = true, lost: String?, _ act: @escaping () -> Void = {}) -> some View {
        navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { if let action { ToolbarItem(placement: .confirmationAction) { Button(action, action: act).disabled(!ready || job.isBusy) } } }
            .asksBeforeLeaving(lost != nil, title: "Leave without saving?", message: lost ?? "")
    }
}

/// What is worked on, and below it the controls, which scroll where there is little room.
private struct SignatureWorkPage<Work: View, Controls: View>: View {
    /// The part of the height that the work gets.
    var share: CGFloat
    @ViewBuilder var work: Work
    @ViewBuilder var controls: Controls

    var body: some View {
        GeometryReader { room in
            VStack(spacing: 0) {
                work.frame(height: max(180, room.size.height * share)).padding(.horizontal, 16).padding(.vertical, 8)
                ScrollView { VStack(alignment: .leading, spacing: 14) { controls }.padding(16) }.scrollBounceBehavior(.basedOnSize)
            }
        }
        .background(Color.page)
    }
}

private struct SignatureDrawPage: View {
    @ObservedObject var making: SignatureMaking
    @ObservedObject var job: ToolJob
    @State private var erase = false
    @State private var drawing = false
    @State private var sizing = false

    var body: some View {
        let hasInk = making.drawn.hasInk
        SignatureWorkPage(share: 0.5) {
            SignaturePaper(pad: $making.drawn, colour: making.habits.colour, erase: erase, weight: making.habits.pen, thick: { erase ? 20 : SignatureLine.width(speed: $0, before: $1) }, onDrawing: { drawing = $0 })
                .background { guide }
                .onSignaturePaper()
                .overlay(alignment: .bottom) { if sizing { SignatureDotView(width: SignatureLine.width(speed: 0, before: nil) * making.habits.pen, colour: making.habits.colour) } }
                .accessibilityElement()
                .accessibilityLabel("Drawing area")
                .accessibilityDirectTouch()
        } controls: {
            SignatureTools(pad: $making.drawn, erase: $erase, canErase: hasInk, last: "Clear", canLast: !making.drawn.lines.isEmpty) { making.drawn.clear() }
            SignatureSlider(label: "Thin to bold", value: $making.habits.pen, range: 0.5...2.5) { sizing = $0 }
            SignatureColours(making: making)
        }
        // Nothing is left to rub out: the next line is meant to be seen.
        .onChange(of: hasInk) { if !hasInk { erase = false } }
        .signaturePage("Draw signature", job, "Done", ready: hasInk, lost: hasInk ? "What you drew will be lost." : nil) {
            let (pad, pen) = (making.drawn, making.habits.pen)
            making.save { try SignatureDrawing.drawn(pad, weight: pen) }
        }
    }

    /// A line to sign on, which stays while drawing.
    private var guide: some View {
        GeometryReader { room in
            Rectangle().fill(Color(white: 0.7)).frame(width: room.size.width * 0.84, height: 1).position(x: room.size.width / 2, y: room.size.height * 0.72)
            if !drawing, making.drawn.lines.isEmpty {
                Text("Sign here with your finger").foregroundStyle(Color(white: 0.43)).position(x: room.size.width / 2, y: room.size.height / 2)
            }
        }
    }
}

/// The signature cut out of a photo: draw what is missing, rub out what doesn't belong to it.
private struct SignatureTouchPage: View {
    @ObservedObject var making: SignatureMaking
    @ObservedObject var job: ToolJob
    @State private var ink: CGImage?
    @State private var erase = false
    @State private var sizing = false

    var body: some View {
        if let touch = making.touch {
            let pad = Binding { making.touch?.pad ?? touch.pad } set: { making.touch?.pad = $0 }
            let width = SignatureLine.touch(making.habits.thickness, erase: erase)
            SignatureWorkPage(share: 0.5) {
                SignaturePaper(pad: pad, colour: making.habits.colour, ink: ink, zooms: true, erase: erase, thick: { _, _ in width })
                    .onSignaturePaper()
                    .overlay(alignment: .bottom) { if sizing { SignatureDotView(width: width, colour: erase ? nil : making.habits.colour) } }
                    .accessibilityElement()
                    .accessibilityLabel("Signature. Draw on it, or pinch to zoom.")
                    .accessibilityDirectTouch()
            } controls: {
                SignatureTools(pad: pad, erase: $erase, canErase: true, last: "Reset", canLast: touch.isChanged) { making.touch?.reset() }
                SignatureSlider(label: "Thickness", value: $making.habits.thickness, range: 0...100, shown: "\(Int(making.habits.thickness.rounded()))") { sizing = $0 }
                SignatureSlider(label: "Faint ink", value: Binding { making.touch?.strength ?? touch.strength } set: { making.touch?.strength = $0 }, range: 0...1)
                SignatureColours(making: making)
                ToolHint("Draw what is missing and rub out what doesn't belong to the signature. Two fingers enlarge it.")
            }
            .task(id: touch.strength) {
                // Not for each step of the slider.
                if ink != nil { try? await Task.sleep(for: .milliseconds(120)) }
                let lifted = try? await aside { try SignatureDrawing.lifted(touch.paper, touch.strength) }
                if !Task.isCancelled { ink = lifted }
            }
            .signaturePage("Edit signature", job, "Done", ready: ink != nil, lost: touch.isChanged ? "What you changed will be lost." : nil) {
                making.save { try SignatureDrawing.drawn(touch.pad, over: SignatureDrawing.lifted(touch.paper, touch.strength)) }
            }
        }
    }
}

private struct SignatureTypePage: View {
    /// What the pictures of the name depend on.
    private struct Look: Hashable {
        var name: String
        var font: PageFont
        var bold: CGFloat
    }

    private static let longest = 60

    @ObservedObject var making: SignatureMaking
    @ObservedObject var job: ToolJob
    @FocusState private var typing: Bool

    private var isEmpty: Bool { making.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                TextField("Your name", text: $making.name)
                    .textInputAutocapitalization(.words)
                    .autocorrectionDisabled()
                    .submitLabel(.done)
                    .focused($typing)
                    .padding(14)
                    .background(Color.card, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                    .onChange(of: making.name) { if making.name.count > Self.longest { making.name = String(making.name.prefix(Self.longest)) } }
                ForEach(PageFont.allCases.filter(\.isHandwriting)) { font in
                    let chosen = font == making.habits.font
                    Button { making.habits.font = font } label: {
                        SignatureTyped(look: Look(name: isEmpty ? "Your name" : making.name, font: font, bold: making.habits.bold), colour: making.habits.colour)
                            .padding(12).frame(height: 76).frame(maxWidth: .infinity).onSignaturePaper(12, chosen: chosen)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(font.title)
                    .accessibilityAddTraits(chosen ? .isSelected : [])
                }
                SignatureSlider(label: "Thin to bold", value: $making.habits.bold, range: 0...1)
                SignatureColours(making: making)
            }
            .padding(16)
        }
        .scrollDismissesKeyboard(.interactively)
        .background(Color.page)
        .onAppear { typing = isEmpty }
        .signaturePage("Type signature", job, "Done", ready: !isEmpty, lost: isEmpty ? nil : "What you typed will be lost.") {
            let (name, habits) = (making.name, making.habits)
            making.save { try SignatureDrawing.typed(name, habits.font, bold: habits.bold) }
        }
    }

    /// The name as this font writes it.
    private struct SignatureTyped: View {
        var look: Look
        var colour: Argb
        @State private var ink: UIImage?

        var body: some View {
            ZStack { if let ink { SignatureInk(ink: ink, colour: colour) } }
                .task(id: look) {
                    let look = look
                    let new = try? await aside { try SignatureDrawing.typed(look.name, look.font, bold: look.bold).map { UIImage(cgImage: $0) } }
                    if !Task.isCancelled { ink = new }
                }
        }
    }
}

/// A photo or a page of a document with the frame around the signature, and the search for it.
private struct SignatureCropPage: View {
    @ObservedObject var making: SignatureMaking
    @ObservedObject var job: ToolJob

    var body: some View {
        if let crop = making.crop {
            SignatureWorkPage(share: 0.62) {
                CropFrame(picture: crop.picture, corners: Binding { making.crop?.frame.corners ?? crop.frame.corners } set: { making.crop?.frame.corners = $0 }, label: "Picture with a frame for the signature") { making.crop?.frame.step() }
                    .background(Color.card)
                    .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                    .allowsHitTesting(!job.isBusy)
            } controls: {
                if let document = crop.document { SignaturePages(page: crop.page, count: document.pageCount) { making.turn(to: $0) }.disabled(job.isBusy) }
                if job.isBusy { SignatureBusy(making: making, job: job) } else {
                    HStack {
                        button("Frame the whole picture", "arrow.up.left.and.arrow.down.right", crop.frame.corners != crop.frame.whole) { making.crop?.frame.put(crop.frame.whole) }
                        button("Turn the picture", "rotate.right", true) { making.turn() }
                        button("Undo", "arrow.uturn.backward", crop.frame.canUndo) { making.undoCrop() }
                    }
                    .frame(maxWidth: .infinity)
                    ToolHint(making.note ?? "Put the frame around the signature, or let PrintJet find it.")
                    SignatureSearch(making: making, onPhone: true)
                }
            }
            .signaturePage("Crop signature", job, "Next", lost: crop.found ? "The signature found here won't be kept." : nil) { making.cutOut() }
        }
    }

    private func button(_ title: String, _ symbol: String, _ can: Bool, _ act: @escaping () -> Void) -> some View {
        Button(action: act) { Image(systemName: symbol).font(.title3).frame(width: 56, height: 44) }.accessibilityLabel(title).disabled(!can)
    }
}

/// The searches there are; [onPhone] is left out where that was done already.
private struct SignatureSearch: View {
    var making: SignatureMaking
    var onPhone: Bool

    var body: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 10) { buttons }
            VStack(alignment: .leading, spacing: 10) { buttons }
        }
        if Claude.isAvailable { ToolHint("Find with AI sends this picture to Anthropic.") }
    }

    @ViewBuilder
    private var buttons: some View {
        if onPhone { Button("Find signatures") { making.search(withAI: false) }.secondaryActionStyle() } else { Button("Crop it by hand") { making.path = [.crop] }.secondaryActionStyle() }
        if Claude.isAvailable { Button("Find with AI") { making.search(withAI: true) }.secondaryActionStyle() }
    }
}

/// Several were found: one is chosen.
private struct SignatureFoundPage: View {
    @ObservedObject var making: SignatureMaking
    @ObservedObject var job: ToolJob

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                Text("Tap the one you want to use.")
                ForEach(Array(making.cuts.enumerated()), id: \.offset) { i, cut in
                    Button { making.choose(cut) } label: {
                        Image(uiImage: cut.ink).resizable().scaledToFit().padding(12).frame(height: 104).frame(maxWidth: .infinity).onSignaturePaper(12).contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .disabled(job.isBusy)
                    .accessibilityLabel("Signature \(i + 1) of \(making.cuts.count)")
                }
                if !job.isBusy {
                    SectionTitle(text: "Not the right one?")
                    SignatureSearch(making: making, onPhone: false)
                }
            }
            .padding(16)
        }
        .safeAreaInset(edge: .bottom) { if job.isBusy { SignatureBusy(making: making, job: job).padding(.horizontal, 16).background(.bar) } }
        .background(Color.page)
        .signaturePage("Signatures found", job, lost: "The signatures found here won't be kept.")
    }
}

// MARK: - Their controls

/// Pen or eraser, undo and redo, and one more button that takes back everything.
private struct SignatureTools: View {
    @Binding var pad: SignaturePad
    @Binding var erase: Bool
    var canErase: Bool
    var last: String
    var canLast: Bool
    var onLast: () -> Void

    var body: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 4) {
                pens.frame(minWidth: 130)
                Spacer(minLength: 8)
                steps
            }
            VStack(alignment: .leading, spacing: 8) {
                pens
                HStack(spacing: 4) { steps }
            }
        }
    }

    private var pens: some View {
        Picker("Tool", selection: $erase) {
            Text("Pen").tag(false)
            Text("Eraser").tag(true)
        }
        .pickerStyle(.segmented)
        .disabled(!canErase)
    }

    @ViewBuilder
    private var steps: some View {
        Button { pad.undo() } label: { Image(systemName: "arrow.uturn.backward").frame(width: 44, height: 44) }.accessibilityLabel("Undo").disabled(!pad.canUndo)
        Button { pad.redo() } label: { Image(systemName: "arrow.uturn.forward").frame(width: 44, height: 44) }.accessibilityLabel("Redo").disabled(!pad.canRedo)
        Button(last, action: onLast).fixedSize().frame(minHeight: 44).disabled(!canLast)
    }
}

/// The ink's colour, which the next signature begins with too.
private struct SignatureColours: View {
    @ObservedObject var making: SignatureMaking

    var body: some View { ColourLine(label: "Colour", palette: .ink, colour: Binding { making.habits.colour } set: { if let new = $0 { making.habits.colour = new } }, key: "signature", solid: true) }
}

/// How thick the pen is, on the paper while that is being set; without a [colour] it is the eraser.
private struct SignatureDotView: View {
    var width: CGFloat
    var colour: Argb?

    var body: some View {
        Circle().fill(colour?.color ?? .white)
            .overlay { if colour == nil { Circle().strokeBorder(Color(white: 0.43), lineWidth: 1) } }
            .frame(width: width, height: width).padding(.bottom, 16).allowsHitTesting(false).accessibilityHidden(true)
    }
}
