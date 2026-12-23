import SwiftUI

/// The page numbers of all pages: how they look, on a page that shows them. What is set counts at once.
struct PagesNumbering: View {
    @ObservedObject var model: PagesModel
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        // None for the moment between Remove and the grid.
        let n = model.edit?.numbers ?? PagesNumbers(), count = model.pages.count
        PagesStampScreen(title: "Numbering", model: model, startsAt: n.first ? 0 : 1, edit: model.edit) { page, stamps in
            PagesFrame(name: "Number", box: stamps.numbers, page: page, lines: n.lines, top: n.top) { from, pull in
                // Both sides stay as far from their edge as each other.
                let margin = from.x0 / page.width + pull.left - pull.right
                model.number { ($0.margin, $0.lines) = (min(max(margin, 0), PagesNumbers.mostMargin), min(max(pull.lines, 1), PagesNumbers.mostLines)) }
            }
        } settings: {
            Section {
                Picker("Format", selection: number(\.format, n)) { ForEach(PagesFormat.allCases) { Text($0.text(1, of: count)).tag($0) } }.remadeForAccent()
                Picker("Height", selection: number(\.top, n)) {
                    Text("Top").tag(true)
                    Text("Bottom").tag(false)
                }
                .pickerStyle(.segmented)
                PagesSidePicker(side: number(\.side, n))
                Stepper("Lines from the edge: \(n.lines)", value: number(\.lines, n), in: 1...PagesNumbers.mostLines)
            }
            Section {
                PagesSizeLine(size: number(\.size, n))
                ColourLine(label: "Colour", palette: .text, colour: Binding { n.colour } set: { if let new = $0 { model.number { $0.colour = new } } }, key: "pagesNumbers", solid: true)
                Toggle("Also on the first page", isOn: number(\.first, n))
            }
            Section {
                Button("Remove numbering", role: .destructive) {
                    model.removeNumbers()
                    dismiss()
                    model.say("Numbering removed", "Undo") { model.undo() }
                }
            }
        }
    }

    private func number<Value>(_ what: WritableKeyPath<PagesNumbers, Value>, _ now: PagesNumbers) -> Binding<Value> {
        Binding { now[keyPath: what] } set: { new in model.number { $0[keyPath: what] = new } }
    }
}

/// The footer of all pages: its text, how it looks, and its frame on the page.
struct PagesFooting: View {
    @ObservedObject var model: PagesModel
    /// Kept here too: without text the document has none, but its look is already being set.
    @State private var footer: PagesFooter
    @FocusState private var isTyping: Bool
    @Environment(\.dismiss) private var dismiss

    init(model: PagesModel) {
        self.model = model
        _footer = State(initialValue: model.footer)
    }

    var body: some View {
        let font = footer.letters.name
        PagesStampScreen(title: "Footer", model: model, startsAt: footer.first ? 0 : 1, edit: model.edit.map { var e = $0; e.footer = footer; return e }) { page, stamps in
            PagesFrame(name: "Footer", box: stamps.footer, page: page, lines: footer.lines, top: false) { from, pull in
                var new = footer
                new.frame(left: from.x0 / page.width + pull.left, right: from.x1 / page.width + pull.right)
                new.lines = min(max(pull.lines, 1), PagesNumbers.mostLines)
                set(new)
            }
        } settings: {
            Section {
                TextField("Text on every page", text: foot(\.text), axis: .vertical).lineLimit(1...4).focused($isTyping)
            } footer: {
                if isCut { Text("The text doesn't fit. Make it smaller, or its frame wider or higher.").foregroundStyle(.red) }
            }
            Section {
                Picker("Font", selection: foot(\.letters.font)) { ForEach(PageFont.allCases) { Text($0.title).tag($0.rawValue) } }.remadeForAccent()
                if !font.isHandwriting {
                    Toggle("Bold", isOn: foot(\.letters.bold))
                    Toggle("Italic", isOn: foot(\.letters.italic))
                }
                PagesSizeLine(size: foot(\.size))
                PagesSidePicker(side: foot(\.side))
                Stepper("Lines: \(footer.lines)", value: foot(\.lines), in: 1...PagesNumbers.mostLines)
                ColourLine(label: "Colour", palette: .text, colour: Binding { footer.colour } set: { if let new = $0 { foot(\.colour).wrappedValue = new } }, key: "pagesFooter", solid: true)
                Toggle("Also on the first page", isOn: foot(\.first))
            }
            if !footer.isEmpty {
                Section {
                    Button("Remove footer", role: .destructive) {
                        model.removeFooter()
                        dismiss()
                        model.say("Footer removed", "Undo") { model.undo() }
                    }
                }
            }
        }
        .onAppear { if footer.isEmpty { isTyping = true } }
    }

    /// On the narrowest page, as the frame grows with the text there.
    private var isCut: Bool {
        guard let page = model.pages.map(\.shown).min(by: { $0.width / $0.height < $1.width / $1.height }) else { return false }
        return PagesSetter.phone.on(1, of: 2, page, nil, footer).isCut
    }

    private func set(_ new: PagesFooter) { footer = model.foot(new, was: footer) }

    private func foot<Value>(_ what: WritableKeyPath<PagesFooter, Value>) -> Binding<Value> {
        Binding { footer[keyPath: what] } set: { value in
            var new = footer
            new[keyPath: what] = value
            set(new)
        }
    }
}

private struct PagesSidePicker: View {
    @Binding var side: PagesSide

    var body: some View {
        Picker("Position", selection: $side) { ForEach(PagesSide.allCases) { Text($0.title).tag($0) } }.pickerStyle(.segmented)
    }
}

private struct PagesSizeLine: View {
    @Binding var size: Int

    var body: some View {
        let sizes = PagesNumbers.sizes
        HStack(spacing: 12) {
            Text("Size")
            Slider(value: Binding { Double(size) } set: { size = Int($0.rounded()) }, in: Double(sizes.lowerBound)...Double(sizes.upperBound)) { Text("Size") }
                .accessibilityValue("\(size)")
            Text("\(size)").monospacedDigit().foregroundStyle(.secondary).frame(minWidth: 34, alignment: .trailing).accessibilityHidden(true)
        }
    }
}

/// A page above, and below what is set for all of them.
private struct PagesStampScreen<Over: View, Settings: View>: View {
    var title: String
    @ObservedObject var model: PagesModel
    /// The page that shows first, from 0.
    var startsAt: Int
    /// With what is being set.
    var edit: PagesEdit?
    @ViewBuilder var over: (PdfSize, PagesStamps) -> Over
    @ViewBuilder var settings: Settings
    @Environment(\.dismiss) private var dismiss
    @State private var index: Int?

    var body: some View {
        NavigationStack {
            if let edit, !edit.pages.isEmpty {
                let at = min(index ?? startsAt, edit.pages.count - 1), page = edit.pages[at], size = page.shown
                VStack(spacing: 0) {
                    PagesPicture(page: page, index: at, edit: edit, pictures: model.pictures, edge: 1600)
                        .accessibilityElement().accessibilityLabel("Page \(at + 1)")
                        .overlay { over(size, PagesSetter.phone.on(at, of: edit.pages.count, size, edit.numbers, edit.footer)) }
                        // A page isn't mirrored where text runs from right to left.
                        .environment(\.layoutDirection, .leftToRight)
                        .padding(.horizontal, 28).padding(.vertical, 12)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                    PagesSteps(index: at, count: edit.pages.count) { index = $0 }
                    Form { settings }.scrollDismissesKeyboard(.immediately).frame(maxHeight: .infinity)
                }
                .background(Color.page)
                .navigationTitle(title)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
            }
        }
        // Switching the first page on or off doesn't turn to another one.
        .onAppear { if index == nil { index = startsAt } }
        .onDisappear { model.pause() }
    }
}

/**
 The frame [box] of what stands on every page, over a picture of the page: its sides can be dragged,
 and its inner edge, the upper one or with [top] the lower one. [onPull] gets the box as it was
 when it was taken, and how far it was pulled since.
 */
private struct PagesFrame: View {
    struct Pull {
        /// Parts of the page's width; to the right is more.
        var left = 0.0
        var right = 0.0
        /// How many it is high now.
        var lines: Int
    }

    var name: String
    var box: PdfBox?
    var page: PdfSize
    var lines: Int
    var top: Bool
    var onPull: (PdfBox, Pull) -> Void
    /// The frame when it was taken, so that the finger and the grip never drift apart.
    @State private var held: (box: PdfBox, lines: Int)?

    private enum Grip: CaseIterable { case left, right, inner }

    var body: some View {
        if let box {
            GeometryReader { room in
                let k = room.size.width / page.width
                Rectangle().strokeBorder(Color.brand, style: StrokeStyle(lineWidth: 1.5, dash: [4, 3]))
                    .frame(width: box.width * k, height: box.height * k)
                    .position(x: (box.x0 + box.x1) / 2 * k, y: (box.y0 + box.y1) / 2 * k)
                ForEach(Grip.allCases, id: \.self) { grip in
                    Circle().fill(Color.brand).overlay(Circle().inset(by: 3).fill(.white)).frame(width: 14, height: 14)
                        .frame(width: 44, height: 44).contentShape(Rectangle())
                        .gesture(drag(grip, k))
                        .position(place(grip, box, k))
                }
            }
            .accessibilityElement()
            .accessibilityLabel("\(name)'s frame")
            .accessibilityValue("\(Int((box.width / page.width * 100).rounded())) per cent of the page wide, \(lines) \(lines == 1 ? "line" : "lines") high")
            .accessibilityActions {
                Button("Wider on the left") { onPull(box, Pull(left: -0.05, lines: lines)) }
                Button("Narrower on the left") { onPull(box, Pull(left: 0.05, lines: lines)) }
                Button("Wider on the right") { onPull(box, Pull(right: 0.05, lines: lines)) }
                Button("Narrower on the right") { onPull(box, Pull(right: -0.05, lines: lines)) }
                Button("Further from the edge") { onPull(box, Pull(lines: lines + 1)) }
                Button("Nearer to the edge") { onPull(box, Pull(lines: lines - 1)) }
            }
            .sensoryFeedback(.selection, trigger: lines)
        }
    }

    /// Just outside the frame, so that the grips don't cover what stands in it.
    private func place(_ grip: Grip, _ b: PdfBox, _ k: Double) -> CGPoint {
        switch grip {
        case .left: CGPoint(x: b.x0 * k - 7, y: (b.y0 + b.y1) / 2 * k)
        case .right: CGPoint(x: b.x1 * k + 7, y: (b.y0 + b.y1) / 2 * k)
        case .inner: CGPoint(x: (b.x0 + b.x1) / 2 * k, y: top ? b.y1 * k + 7 : b.y0 * k - 7)
        }
    }

    private func drag(_ grip: Grip, _ k: Double) -> some Gesture {
        // On the screen: the grip itself moves along.
        DragGesture(minimumDistance: 0, coordinateSpace: .global)
            .onChanged { way in
                guard let from = held ?? box.map({ (box: $0, lines: lines) }) else { return }
                held = from
                let x = way.translation.width / k / page.width, line = from.box.height / Double(from.lines) * k
                switch grip {
                case .left: onPull(from.box, Pull(left: x, lines: from.lines))
                case .right: onPull(from.box, Pull(right: x, lines: from.lines))
                case .inner: onPull(from.box, Pull(lines: from.lines + Int((way.translation.height * (top ? 1 : -1) / line).rounded())))
                }
            }
            .onEnded { _ in held = nil }
    }
}
