import SwiftUI

/// The settings behind each row of the print screen.
struct OptionSheetView: View {
    @EnvironmentObject private var state: AppState
    @Environment(\.dismiss) private var dismiss
    var which: PrintView.OptionSheet

    var body: some View {
        NavigationStack {
            Form {
                switch which {
                case .pages: PagesOptions()
                case .layout: LayoutOptions()
                case .sides: SidesOptions()
                case .size: SizeOptions()
                case .paper: PaperOptions()
                }
            }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }
        // Half the screen; Paper and quality a little more, so its last line shows without scrolling.
        .presentationDetents(which == .paper ? [.fraction(0.66), .large] : [.medium, .large])
    }

    private var title: String {
        switch which {
        case .pages: "Pages"
        case .layout: "Multi-page printing"
        case .sides: "Two-sided printing"
        case .size: "Size and layout"
        case .paper: "Paper and quality"
        }
    }
}

/// A list of choices with a checkmark on the selected one. Choices can be disabled with a reason.
struct ChoiceList<T: Hashable>: View {
    var choices: [T]
    @Binding var selection: T
    var label: (T) -> String
    var detail: (T) -> String? = { _ in nil }
    var disabled: (T) -> Bool = { _ in false }

    var body: some View {
        ForEach(choices, id: \.self) { choice in
            Button {
                selection = choice
            } label: {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(label(choice)).foregroundStyle(disabled(choice) ? .secondary : .primary)
                        if let d = detail(choice) {
                            Text(d).font(.footnote).foregroundStyle(.secondary)
                        }
                    }
                    Spacer()
                    if choice == selection {
                        Image(systemName: "checkmark").foregroundStyle(Color.brand).fontWeight(.semibold)
                    }
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .disabled(disabled(choice))
            // One tick, from the row that became selected.
            .sensoryFeedback(.selection, trigger: selection) { _, new in new == choice }
        }
    }
}

// MARK: - Pages

private struct PagesOptions: View {
    @EnvironmentObject private var state: AppState
    @State private var taps = 0

    var body: some View {
        let count = state.document?.pageCount ?? 0
        Section {
            // Selected starts from the pages the last choice printed, as ticking on the print screen does.
            Picker("Pages", selection: Binding(get: { state.options.pageSet }, set: { state.choosePageSet($0) })) {
                ForEach(PageSet.allCases) { Text($0.label).tag($0) }
            }
            .menuRow()
            .sensoryFeedback(.selection, trigger: state.options.pageSet)
        }
        if state.options.pageSet == .range {
            Section {
                TextField("For example 1-3, 5, 8-", text: $state.options.range)
                    .keyboardType(.numbersAndPunctuation)
                    .autocorrectionDisabled()
            } header: {
                Text("Pages to print")
            } footer: {
                if !state.options.range.isEmpty && Imposition.parseRange(state.options.range, count: count) == nil {
                    Text("Use page numbers from 1 to \(count), with commas and dashes.").foregroundStyle(.red)
                } else {
                    Text("\"8-\" means page 8 to the end. \"3-1\" prints backwards.")
                }
            }
        }
        if state.options.pageSet == .selected, let doc = state.document {
            Section {
                // The same pages and ticks as the strip on the print screen, in a row that scrolls
                // sideways, so a long PDF draws only the pages in view.
                PageRow(doc: doc, inset: 16)
                    .listRowInsets(EdgeInsets())
            } header: {
                HStack {
                    Text("Tap pages to include them")
                    Spacer()
                    Button("All") { state.tickPages(Set(0..<count)); taps += 1 }.font(.footnote)
                    Button("None") { state.tickPages([]); taps += 1 }.font(.footnote).padding(.leading, 8)
                }
                .sensoryFeedback(.selection, trigger: taps)
            } footer: {
                Text(PagePickerText.willPrint(state.printingPages.count, of: count, photos: doc.isPhotos))
            }
        }
        Section {
            Toggle("Print in reverse order", isOn: $state.options.reverse)
        } footer: {
            Text("Last page first, so the stack comes out in order on printers that stack face up.")
        }
    }
}

// MARK: - Multi-page

private struct LayoutOptions: View {
    @EnvironmentObject private var state: AppState

    var body: some View {
        Section {
            Picker("Pages per sheet", selection: $state.options.layout) {
                ForEach([Layout.single, .nUp(2), .nUp(4), .nUp(6), .nUp(9)]) { Text($0.label).tag($0) }
                Section("Poster") {
                    ForEach([Layout.poster(2), .poster(3), .poster(4)]) { Text($0.label).tag($0) }
                }
                Section {
                    Text(Layout.booklet.label).tag(Layout.booklet)
                }
            }
            .menuRow()
            .sensoryFeedback(.selection, trigger: state.options.layout)
        } footer: {
            // What the chosen layout does, under the row.
            VStack(alignment: .leading, spacing: 6) {
                switch state.options.layout {
                case .single, .nUp: EmptyView()
                case .poster(let k):
                    Text("Enlarges each page across \(k * k) sheets, with cut lines, to trim and tape together.")
                case .booklet:
                    Text("Fold the printed stack in half to read it like a book. " + (state.selected?.duplex == true
                         ? "Booklets print on both sides."
                         : "Your printer prints one side at a time, so PrintJet will ask you to turn the stack over halfway."))
                }
                Text("Just for this document.")
            }
        }
        Section {
            Toggle("Print border lines", isOn: $state.options.borderLines)
        } footer: {
            Text("A thin frame around each page on the sheet.")
        }
    }
}

// MARK: - Two-sided

private struct SidesOptions: View {
    @EnvironmentObject private var state: AppState

    var body: some View {
        let duplex = state.selected?.duplex == true
        Section {
            ChoiceList(choices: Sides.allCases, selection: $state.options.sides, label: \.label,
                       detail: { side in
                           switch side {
                           case .one: nil
                           case .printer: duplex ? "Your printer turns the paper itself" : "Your printer can't print the back by itself"
                           case .manual: "PrintJet prints the fronts, you turn the stack over, then it prints the backs"
                           }
                       },
                       disabled: { $0 == .printer && !duplex })
        } footer: {
            // The binding and turning-over choices below are kept; one or two sides is not.
            Text(state.options.layout == .booklet ? "Booklets always print on both sides. Just for this document."
                                                   : "Just for this document.")
        }
        if state.options.sides != .one && state.options.layout != .booklet {
            Section("Binding") {
                ChoiceList(choices: FlipEdge.allCases, selection: $state.options.flip, label: \.label)
            }
        }
        if state.options.sides == .manual || (state.options.layout == .booklet && !duplex) {
            Section {
                Toggle("Print backs in reverse order", isOn: $state.options.reverseBacks)
                Toggle("Turn backs upside down", isOn: $state.options.rotateBacks)
            } header: {
                Text("Turning over by hand")
            } footer: {
                Text("Most printers need the backs in reverse order. If side 2 comes out on the wrong sheet or upside down, change these and try 2 pages first. PrintJet remembers your choice.")
            }
        }
    }
}

// MARK: - Size and layout

private struct SizeOptions: View {
    @EnvironmentObject private var state: AppState

    var body: some View {
        if state.document?.isPhotos == true {
            Section {
                Picker("Photo size", selection: $state.options.imageSize) {
                    ForEach(ImageSize.printSizes.contains(state.options.imageSize) ? ImageSize.printSizes : ImageSize.printSizes + [state.options.imageSize]) {
                        Text($0.label).tag($0)
                    }
                }
                .menuRow()
                .sensoryFeedback(.selection, trigger: state.options.imageSize)
            }
            if state.options.imageSize != .fullPage {
                Section {
                    Toggle("Fill the sheet with copies", isOn: $state.options.fillSheet)
                } footer: {
                    Text("Repeats each photo as many times as fit on the paper, with cut lines. Handy for passport and ID photos.")
                }
            }
        }
        Section {
            Picker("Scaling", selection: $state.options.scaling) {
                ForEach(Scaling.allCases) { Text($0.label).tag($0) }
            }
            .menuRow()
            .sensoryFeedback(.selection, trigger: state.options.scaling)
            Picker("Margins", selection: $state.options.margins) {
                ForEach(Margins.allCases) { Text($0.label).tag($0) }
            }
            .menuRow()
            .sensoryFeedback(.selection, trigger: state.options.margins)
        } footer: {
            VStack(alignment: .leading, spacing: 6) {
                switch state.options.scaling {
                case .fit: Text("Scale to fit: the whole page, keeping its shape.")
                case .crop: Text("Crop to fill: fills the space and trims the edges.")
                case .stretch: Text("Stretch to fit: fills the space and may change its shape.")
                }
                if state.options.margins == .none {
                    Text("Most printers can't print right to the edge; with no margins the outer few millimetres may be cut off.")
                }
            }
        }
        Section("Orientation") {
            Picker("Orientation", selection: $state.options.orientation) {
                ForEach(Orientation.allCases) { Text($0.label).tag($0) }
            }
            .pickerStyle(.segmented)
            .sensoryFeedback(.selection, trigger: state.options.orientation)
        }
        Section("Position") {
            Picker("Position", selection: $state.options.position) {
                ForEach(Position.allCases) { Text($0.label).tag($0) }
            }
            .pickerStyle(.segmented)
            .sensoryFeedback(.selection, trigger: state.options.position)
        }
    }
}

// MARK: - Paper and quality

private struct PaperOptions: View {
    @EnvironmentObject private var state: AppState

    var body: some View {
        Section {
            // One row each; tapping drops down the choices, so the sheet stays short.
            Picker("Paper size", selection: $state.options.paper) {
                ForEach(Paper.allCases) { Text("\($0.label)  \($0.detail)").tag($0) }
            }
            .menuRow()
            .sensoryFeedback(.selection, trigger: state.options.paper)
            Picker("Paper type", selection: $state.options.paperType) {
                ForEach(PaperType.allCases) { Text($0.label).tag($0) }
            }
            .menuRow()
            .sensoryFeedback(.selection, trigger: state.options.paperType)
        } footer: {
            Text("Photo paper and Best quality ask the printer for its photo mode: slower, richer colour.")
        }
        Section("Quality") {
            Picker("Quality", selection: $state.options.quality) {
                ForEach(Quality.allCases) { Text($0.label).tag($0) }
            }
            .pickerStyle(.segmented)
            .sensoryFeedback(.selection, trigger: state.options.quality)
        }
        Section {
            Picker("Colour", selection: $state.options.color) {
                ForEach(ColorMode.allCases) { Text($0.label).tag($0) }
            }
            .pickerStyle(.segmented)
            .sensoryFeedback(.selection, trigger: state.options.color)
            .disabled(state.selected?.color == false)
        } header: {
            Text("Colour")
        } footer: {
            VStack(alignment: .leading, spacing: 6) {
                if state.selected?.color == false {
                    Text("This printer prints in black and white.")
                } else {
                    Text("Grayscale saves colour ink.")
                }
                Text("Paper size, quality and colour are kept for your next print. Paper type is just for this document.")
            }
        }
    }
}

private extension View {
    /// A one-line row that drops down its choices (the sheets stay short), in the accent colour.
    func menuRow() -> some View { pickerStyle(.menu).remadeForAccent() }
}
