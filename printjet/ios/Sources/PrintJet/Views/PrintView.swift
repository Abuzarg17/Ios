import SwiftUI
import PhotosUI
import UniformTypeIdentifiers

/// Printer, summary, sheet preview, settings, and a footer with the Print button.
struct PrintView: View {
    @EnvironmentObject private var state: AppState
    @State private var picking = false
    @State private var sheet: OptionSheet?
    @State private var addingPhotos: [PhotosPickerItem] = []
    @State private var importing = false
    @State private var scanning = false
    /// Every page large, to tick the ones to print.
    @State private var seeingAllPages = false
    /// The sheet side the preview shows; the full-screen viewer starts there and moves it.
    @State private var sheetIndex = 0
    /// The sheets full screen, to zoom in (Views/SheetViewer.swift).
    @State private var viewingSheets = false
    /// A PDF made from a Word file gets its card (Word/WordViews.swift).
    @ObservedObject private var word = WordImport.shared
    @Environment(\.hidePrintScreen) private var hidePrintScreen
    @Environment(\.dynamicTypeSize) private var typeSize

    enum OptionSheet: String, Identifiable {
        case pages, layout, sides, size, paper
        var id: String { rawValue }
    }

    var body: some View {
        NavigationStack {
            if let doc = state.document {
                content(doc)
                    .navigationTitle(doc.title)
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) {
                            Button("Close") { state.closeDocument() }
                        }
                        ToolbarItem(placement: .primaryAction) {
                            Menu {
                                PhotosPicker(selection: $addingPhotos, maxSelectionCount: 20, matching: .images, preferredItemEncoding: .current) {
                                    Label("Add photos", systemImage: "photo.on.rectangle")
                                }
                                Button { importing = true } label: { Label("Add a file", systemImage: "doc") }
                                Button { scanning = true } label: { Label("Scan document", systemImage: "doc.viewfinder") }
                                KeepArrivedButton()
                            } label: {
                                Image(systemName: "plus")
                            }
                            .accessibilityLabel("Add more to print")
                        }
                    }
            }
        }
        .fileImportsPrinting()
        .onAppear {
            if let s = state.demoSheet { sheet = OptionSheet(rawValue: s) }
            if state.demoSheet == "page-grid" { seeingAllPages = true }
            if state.demoSheet == "viewer" { sheetIndex = 1; viewingSheets = true }
        }
        .sheet(isPresented: $picking) { PrinterPicker().presentationDetents([.medium, .large]) }
        .sheet(item: $sheet) { which in
            OptionSheetView(which: which).environmentObject(state)
        }
        .sheet(isPresented: $seeingAllPages) {
            AllPagesSheet().environmentObject(state)
        }
        .fullScreenCover(isPresented: Binding(
            get: { state.job != nil },
            // Only a finished job is cleared here: a running one stays when the print screen hides.
            set: { if !$0, case .done? = state.job { state.job = nil } }
        )) {
            JobView(onChangePrinter: { state.job = nil; picking = true })
                .environmentObject(state)
                .environment(\.hidePrintScreen, hidePrintScreen)
        }
        // Print tapped: the job starts (or can't, with no pages). Later steps buzz on the job screen.
        .sensoryFeedback(trigger: state.job) { old, new in
            old == nil ? JobFeedback.feedback(from: old, to: new) : nil
        }
        .sensoryFeedback(.selection, trigger: state.selectedID)
        // Another document starts on its first sheet.
        .onChange(of: state.document.map(ObjectIdentifier.init)) { _, _ in sheetIndex = 0 }
        .onChange(of: addingPhotos) { _, items in
            guard !items.isEmpty else { return }
            Task {
                let photos = await PhotoImport.sources(items)
                addingPhotos = []
                state.append(PrintDocument.photos(photos))
            }
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.pdf, .image]) { result in
            if case .success(let url) = result { state.append(PrintDocument.file(at: url)) }
        }
        .sheet(isPresented: $scanning) {
            NavigationStack { DocScanView(mode: .append) }
                .environmentObject(state)
        }
    }

    private static var scrollsToWordCard: Bool { ["word-card", "word-plain", "word-numbers"].contains(DemoMode.screen ?? "") }

    private func content(_ doc: PrintDocument) -> some View {
        let options = state.options
        let faces = doc.previewFaces(options: options, selected: state.selectedPages)
        let plan = doc.plan(options: options, selected: state.selectedPages, printerDuplex: state.selected?.duplex == true)
        return ScrollViewReader { scroll in ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                Button { picking = true } label: { printerCard }
                    .buttonStyle(.plain)

                VStack(alignment: .leading, spacing: 2) {
                    Text(Summary.paper(options, printer: state.selected))
                    Text(Summary.layout(options, doc: doc, state: state))
                }
                .font(.footnote)
                .foregroundStyle(.secondary)
                .padding(.horizontal, 4)

                SheetPager(doc: doc, faces: faces, options: options, twoSided: plan.sides != .one, compact: doc.pageCount > 1,
                           index: $sheetIndex) { viewingSheets = true }
                    .fullScreenCover(isPresented: $viewingSheets) {
                        SheetViewer(doc: doc, faces: faces, options: options, twoSided: plan.sides != .one, index: $sheetIndex)
                    }

                // Made from a Word file: save or share the PDF itself, page numbers, what was left out.
                if let info = word.card(for: doc) {
                    WordCard(info: info).id("word-card")
                }

                // Every page with a tick, to choose what prints without opening Pages.
                if doc.pageCount > 1 {
                    PageStrip(doc: doc) { seeingAllPages = true }
                }

                Card {
                    SettingRow(symbol: "square.on.square", title: "Copies", value: nil) {
                        Stepper("\(options.copies)", value: $state.options.copies, in: 1...99).fixedSize()
                            .sensoryFeedback(.selection, trigger: options.copies)
                    }
                    if options.copies > 1 {
                        Divider().padding(.leading, 52)
                        SettingRow(symbol: "rectangle.stack", title: "Collate", value: nil) {
                            Toggle("Collate", isOn: $state.options.collate).labelsHidden()
                        }
                    }
                    Divider().padding(.leading, 52)
                    link(.pages, "doc.on.doc", "Pages", Summary.pages(options, doc: doc, state: state))
                    Divider().padding(.leading, 52)
                    link(.layout, "rectangle.split.2x2", "Multi-page", options.layout.short + (options.borderLines ? " · Borders" : ""))
                    Divider().padding(.leading, 52)
                    link(.sides, "rectangle.portrait.on.rectangle.portrait", "Two-sided", Summary.sides(options, printer: state.selected))
                    Divider().padding(.leading, 52)
                    link(.size, "crop", "Size and layout", Summary.size(options, photos: doc.isPhotos))
                    Divider().padding(.leading, 52)
                    link(.paper, "printer", "Paper and quality", Summary.paper(options, printer: state.selected))
                }
            }
            .padding(16)
        }
        .task(id: Self.scrollsToWordCard && word.card(for: doc) != nil) {
            // Screenshots of the Word card (DemoMode).
            guard Self.scrollsToWordCard, word.card(for: doc) != nil else { return }
            try? await Task.sleep(for: .milliseconds(600))
            scroll.scrollTo("word-card", anchor: .top)
        } }
        .background(Color.page)
        // Footer: what will print, and the one primary action, in thumb reach. On iOS 26 the
        // settings scroll under it with the edge effect and Print is a glass button.
        .bottomBar { footer(plan, doc: doc) }
    }

    private func footer(_ plan: JobPlan, doc: PrintDocument) -> some View {
        let stacked = typeSize.isAccessibilitySize
        let layout = stacked ? AnyLayout(VStackLayout(alignment: .leading, spacing: 12)) : AnyLayout(HStackLayout(spacing: 12))
        return layout {
            VStack(alignment: .leading, spacing: 2) {
                if plan.sheets == 0 {
                    // Print is off until something prints; say how to fix it.
                    Text("Nothing to print").font(.headline)
                    Text(emptyHint(doc)).font(.footnote).foregroundStyle(.secondary)
                } else {
                    Text("\(plan.sheets) \(plan.sheets == 1 ? "sheet" : "sheets") of paper")
                        .font(.headline)
                        .contentTransition(.numericText(value: Double(plan.sheets)))
                    Text(plan.isManual ? "Two-sided by hand: you'll turn the stack over once"
                         : plan.sides == .printer ? "Printed on both sides" : "Printed on one side")
                        .font(.footnote).foregroundStyle(.secondary)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            Button {
                if state.selected == nil { picking = true } else { state.print() }
            } label: {
                Label(state.selected == nil ? "Choose printer" : "Print", systemImage: "printer")
                    .font(.headline)
                    .padding(.horizontal, stacked ? 0 : 6)
                    .frame(maxWidth: stacked ? .infinity : nil)
            }
            .primaryActionStyle()
            .controlSize(.large)
            .disabled(plan.sheets == 0)
        }
        .animation(.snappy, value: plan.sheets)
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
    }

    /// Why nothing prints, and where to change it.
    private func emptyHint(_ doc: PrintDocument) -> String {
        let noun = doc.isPhotos ? "photo" : "page"
        guard doc.pageCount > 1 else { return "Choose the \(noun) in Pages." }
        return state.options.pageSet == .range ? "The range has no \(noun)s. Tick some above." : "Tick at least one \(noun) above."
    }

    private var printerCard: some View {
        // At accessibility text sizes the status goes under the name, which keeps its room.
        let stacked = typeSize.isAccessibilitySize
        return Card {
            HStack(spacing: 14) {
                IconBadge(symbol: "printer", size: 40)
                VStack(alignment: .leading, spacing: 2) {
                    // Two lines, so a long name keeps its model number (HP Smart Tank 580-590 series).
                    Text(state.selected?.displayName ?? "Choose a printer").lineLimit(stacked ? 3 : 2)
                    Text(state.selected?.capabilities.nilIfEmpty ?? (state.selected == nil ? "None selected" : "On this network"))
                        .font(.footnote).foregroundStyle(.secondary).lineLimit(stacked ? 3 : 1)
                    if stacked, state.selected != nil { StatusPill(readiness: state.readiness).padding(.top, 4) }
                }
                Spacer(minLength: 8)
                if !stacked, state.selected != nil { StatusPill(readiness: state.readiness) }
                Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
            }
            .padding(14)
        }
    }

    private func link(_ which: OptionSheet, _ symbol: String, _ title: String, _ value: String) -> some View {
        Button { sheet = which } label: {
            SettingRow(symbol: symbol, title: title, value: value) {
                Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
            }
        }
        .buttonStyle(.plain)
    }
}

/// One settings line: icon, title, current value, and a control or chevron.
struct SettingRow<Control: View>: View {
    var symbol: String
    var title: String
    var value: String?
    @ViewBuilder var control: Control
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        HStack(spacing: 14) {
            Image(systemName: symbol).foregroundStyle(.secondary).frame(width: 24)
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                if let value {
                    Text(value).font(.footnote).foregroundStyle(.secondary).lineLimit(typeSize.isAccessibilitySize ? 4 : 1)
                }
            }
            Spacer(minLength: 8)
            control
        }
        .padding(.horizontal, 14)
        .frame(minHeight: 56)
        .contentShape(Rectangle())
    }
}

/// Swipeable preview of every sheet side, drawn by the same code that makes the job.
private struct SheetPager: View {
    var doc: PrintDocument
    var faces: [Face]
    var options: PrintOptions
    var twoSided: Bool
    /// Shorter, leaving room for the page strip under it.
    var compact = false
    @Binding var index: Int
    /// A sheet was tapped: show the sheets full screen.
    var open: () -> Void

    var body: some View {
        VStack(spacing: 6) {
            TabView(selection: $index) {
                ForEach(Array(faces.enumerated()), id: \.offset) { i, face in
                    // Tap a sheet to see it full screen and zoom in.
                    Button(action: open) {
                        FacePreview(doc: doc, face: face, options: options)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Open full screen")
                    .accessibilityValue(SheetLabel.text(i, of: faces.count, twoSided: twoSided))
                    .padding(.horizontal, 36)
                    .padding(.vertical, 16)
                    .tag(i)
                }
            }
            .tabViewStyle(.page(indexDisplayMode: .never))
            // Six tenths of the visible height: about 440 pt on a 6.9-inch iPhone, 370 on a 6.1-inch.
            // With the page strip under it four tenths, so the whole strip fits above the footer on
            // the first screen, even with three summary lines and a two-line footer.
            .containerRelativeFrame(.vertical) { height, _ in
                compact ? min(max(height * 0.4, 220), 520) : min(max(height * 0.6, 320), 640)
            }
            .background(Color(uiColor: .tertiarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 16, style: .continuous))
            .overlay {
                if faces.isEmpty {
                    Text(doc.isPhotos ? "No photos selected" : "No pages selected").font(.subheadline).foregroundStyle(.secondary)
                }
            }
            .overlay(alignment: .topTrailing) {
                // Says the preview opens bigger; the sheet itself is the button VoiceOver reads.
                if !faces.isEmpty {
                    Button(action: open) {
                        Image(systemName: "arrow.up.left.and.arrow.down.right")
                            .font(.footnote.weight(.semibold))
                            .foregroundStyle(.secondary)
                            .frame(width: 30, height: 30)
                            .background(.regularMaterial, in: Circle())
                    }
                    .buttonStyle(.plain)
                    .padding(8)
                    .accessibilityHidden(true)
                }
            }

            if !faces.isEmpty {
                Text(label).font(.footnote).foregroundStyle(.secondary)
                    .contentTransition(.numericText())
                    .animation(.snappy, value: index)
            }
        }
        .onChange(of: faces.count) { _, n in
            if index >= n { withAnimation(.snappy) { index = max(0, n - 1) } }
        }
    }

    private var label: String { SheetLabel.text(index, of: faces.count, twoSided: twoSided) }
}

private struct FacePreview: View {
    var doc: PrintDocument
    var face: Face
    var options: PrintOptions
    @State private var image: UIImage?

    private struct Key: Equatable {
        var face: Face
        var options: PrintOptions
        var pages: Int
    }

    var body: some View {
        let paper = options.paper.size
        ZStack {
            Rectangle().fill(.white)
            if let image {
                Image(uiImage: image).resizable().interpolation(.high)
            } else {
                ProgressView()
            }
        }
        .aspectRatio(paper.width / paper.height, contentMode: .fit)
        .shadow(color: .black.opacity(0.15), radius: 6, y: 2)
        .task(id: Key(face: face, options: options, pages: doc.pageCount)) {
            if let drawn = await doc.preview(face: face, options: options, width: 360) { image = drawn }
        }
    }
}

/// The two grey summary lines and each row's value, in plain words.
enum Summary {
    static func paper(_ o: PrintOptions, printer: Printer?) -> String {
        let color = printer?.color == false ? "Black & white" : o.color.label
        return [o.paper.label, o.paperType.label, o.quality.label, color].joined(separator: " · ")
    }

    @MainActor
    static func layout(_ o: PrintOptions, doc: PrintDocument, state: AppState) -> String {
        var parts = [o.layout.short]
        if doc.isPhotos { parts.append(o.imageSize.short) }
        parts.append(o.scaling.short)
        // The layout already says Booklet: say only how its two sides are printed.
        parts.append(o.layout == .booklet ? (state.selected?.duplex == true ? Sides.printer.short : Sides.manual.short)
                                          : sides(o, printer: state.selected))
        parts.append("Copies \(o.copies)")
        parts.append(pages(o, doc: doc, state: state))
        return parts.joined(separator: " · ")
    }

    @MainActor
    static func pages(_ o: PrintOptions, doc: PrintDocument, state: AppState) -> String {
        let noun = doc.isPhotos ? "photo" : "page"
        var s: String
        switch o.pageSet {
        case .all: s = doc.pageCount == 1 ? "1 \(noun)" : "All \(doc.pageCount) \(noun)s"
        case .odd, .even: s = o.pageSet.label
        case .selected: s = "\(state.selectedPages.filter { $0 < doc.pageCount }.count) of \(doc.pageCount) selected"
        case .range: s = o.range.isEmpty ? "Range" : "Pages \(o.range)"
        }
        if o.reverse { s += ", reversed" }
        return s
    }

    static func sides(_ o: PrintOptions, printer: Printer?) -> String {
        if o.layout == .booklet { return printer?.duplex == true ? "Booklet, two-sided" : "Booklet, two-sided by hand" }
        if o.sides == .printer && printer?.duplex != true { return Sides.manual.short }
        return o.sides.short
    }

    static func size(_ o: PrintOptions, photos: Bool) -> String {
        var parts: [String] = []
        if photos { parts.append(o.imageSize.short + (o.fillSheet && o.imageSize != .fullPage ? ", fill sheet" : "")) }
        parts += [o.scaling.short, o.orientation.label, o.margins.label.components(separatedBy: " (").first ?? "", o.position.label]
        return parts.joined(separator: " · ")
    }
}
