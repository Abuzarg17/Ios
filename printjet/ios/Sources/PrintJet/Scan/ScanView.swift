import SwiftUI
import UIKit

/**
 Scan from the printer's glass or feeder into the phone, then save, share or print the pages; or
 Copy: scan and print at once. Pushed from Home's Scan and Copy tiles.
 */
struct ScanView: View {
    @EnvironmentObject private var state: AppState
    @ObservedObject private var model = ScanModel.shared
    @State var mode: ScanMode
    @State private var output: Output?
    @State private var preparing = false
    @State private var arranging = false
    @State private var choosingPrinter = false
    @State private var shown: ScanPage?
    @Environment(\.dynamicTypeSize) private var typeSize

    init(mode: ScanMode) {
        _mode = State(initialValue: mode)
    }

    /// Files ready to save or share.
    struct Output: Identifiable {
        enum Kind { case share, save }
        let id = UUID()
        var kind: Kind
        var urls: [URL]
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                Picker("Mode", selection: $mode) {
                    Text("Scan").tag(ScanMode.scan)
                    Text("Copy").tag(ScanMode.copy)
                }
                .pickerStyle(.segmented)
                .disabled(model.isBusy)

                scannerCard
                if case .failed(let message) = model.phase { errorCard(message) }
                if case .certificateChanged(let host) = model.phase {
                    // Scan and Copy alike: both go through the same client.
                    errorCard(ScanError.certificateChanged(host).localizedDescription, forgetCertificate: true)
                }
                settingsCard
                if mode == .scan { pagesSection } else { copyNote }
            }
            .padding(16)
        }
        .background(Color.page)
        .navigationTitle(mode == .scan ? "Scan" : "Copy")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if mode == .scan && !model.pages.isEmpty {
                ToolbarItem(placement: .primaryAction) {
                    Menu {
                        Button { share(.share) } label: { Label("Share", systemImage: "square.and.arrow.up") }
                        Button { share(.save) } label: { Label("Save to Files", systemImage: "folder") }
                        Button { printPages() } label: { Label("Print", systemImage: "printer") }
                        Divider()
                        Button { arranging = true } label: { Label("Arrange pages", systemImage: "arrow.up.arrow.down") }
                        Button(role: .destructive) { model.clear() } label: { Label("Remove all pages", systemImage: "trash") }
                    } label: {
                        if preparing { ProgressView() } else { Image(systemName: "square.and.arrow.up") }
                    }
                    .disabled(preparing || model.isBusy)
                    .accessibilityLabel("Save, share or print")
                }
            }
        }
        .bottomBar { footer }
        .onAppear { model.start(printer: state.selected) }
        .onDisappear { model.stop() }
        .sheet(item: $output) { out in
            switch out.kind {
            case .share: ActivitySheet(items: out.urls).ignoresSafeArea()
            case .save: ExportPicker(urls: out.urls).ignoresSafeArea()
            }
        }
        .sheet(isPresented: $arranging) { ArrangePages(model: model) }
        .sheet(isPresented: $choosingPrinter) { PrinterPicker().environmentObject(state).presentationDetents([.medium, .large]) }
        .sheet(item: $shown) { page in PageDetail(model: model, pageID: page.id) }
        .sensoryFeedback(.success, trigger: model.pages.count) { old, new in new > old }
    }

    // MARK: - Scanner

    private var scannerCard: some View {
        Card {
            HStack(spacing: 14) {
                IconBadge(symbol: "scanner", size: 44)
                VStack(alignment: .leading, spacing: 2) {
                    Text(model.scanner?.name ?? "Looking for a scanner").font(.headline)
                        .lineLimit(typeSize.isAccessibilitySize ? 3 : 1)
                    Text(scannerDetail).font(.footnote).foregroundStyle(.secondary)
                        .lineLimit(typeSize.isAccessibilitySize ? 4 : 2)
                }
                Spacer(minLength: 8)
                if model.phase == .connecting || (model.scanner == nil && !DemoMode.isOn) { ProgressView() }
            }
            .padding(16)
            if model.allScanners.count > 1 || (model.scanner != nil && model.caps == nil && model.phase != .connecting) {
                Divider()
                HStack {
                    if model.allScanners.count > 1 {
                        Menu {
                            Picker("Scanner", selection: Binding(get: { model.scannerID }, set: { model.scannerID = $0 })) {
                                ForEach(model.allScanners) { s in Text(s.name).tag(Optional(s.id)) }
                            }
                        } label: {
                            Text("Change scanner").font(.subheadline.weight(.semibold))
                        }
                    }
                    Spacer()
                    Button("Try again") { model.connect() }.font(.subheadline.weight(.semibold))
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 12)
                .disabled(model.isBusy)
            }
        }
    }

    private var scannerDetail: String {
        if let s = model.scanner {
            switch model.phase {
            case .connecting: return "Connecting…"
            case .failed: return model.caps == nil ? "Not answering at \(s.host)" : s.host
            case .certificateChanged: return s.host
            default:
                let sources = model.sources.map { $0 == .platen ? "Glass" : (model.caps?.feederDuplex == true ? "Two-sided feeder" : "Feeder") }
                return ([model.caps == nil ? nil : "Ready"] + sources).compactMap { $0 }.joined(separator: " · ")
            }
        }
        return state.selected == nil
            ? "Same Wi-Fi as this iPhone. Choose your printer in Printers to find its scanner faster."
            : "Asking \(state.selected!.displayName) and your Wi-Fi"
    }

    /// [forgetCertificate]: the scanner's certificate changed; after a printer reset the user can
    /// forget the old one, and the next connection remembers the new one.
    private func errorCard(_ message: String, forgetCertificate: Bool = false) -> some View {
        Card {
            HStack(alignment: .top, spacing: 14) {
                IconBadge(symbol: "exclamationmark", size: 36, tint: .red)
                Text(message).font(.subheadline).frame(maxWidth: .infinity, alignment: .leading)
                Button("OK") { model.dismissError() }.font(.subheadline.weight(.semibold))
            }
            .padding(14)
            if forgetCertificate {
                Divider()
                HStack {
                    Spacer()
                    Button("Forget certificate") { model.forgetCertificate() }.font(.subheadline.weight(.semibold))
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 12)
            }
        }
    }

    // MARK: - Settings

    private var settingsCard: some View {
        Card {
            if model.sources.count > 1 {
                SettingRow(symbol: "tray.and.arrow.down", title: "Source", value: model.settings.source.detail) {
                    picker(selection: $model.settings.source, model.sources) { $0.label }
                }
                .onChange(of: model.settings.source) { _, _ in model.sourceChanged() }
                Divider().padding(.leading, 52)
            }
            if model.settings.source == .feeder && model.caps?.feederDuplex == true {
                SettingRow(symbol: "doc.on.doc", title: "Both sides", value: nil) {
                    Toggle("Both sides", isOn: $model.settings.duplex).labelsHidden()
                }
                Divider().padding(.leading, 52)
            }
            if mode == .copy {
                SettingRow(symbol: "square.on.square", title: "Copies", value: nil) {
                    Stepper("\(model.copies)", value: $model.copies, in: 1...99).fixedSize()
                }
                Divider().padding(.leading, 52)
                SettingRow(symbol: "paintpalette", title: "Colour", value: nil) {
                    picker(selection: $model.copyColor, ColorMode.allCases) { $0 == .color ? "Colour" : "Black & white" }
                }
                Divider().padding(.leading, 52)
                SettingRow(symbol: "doc.plaintext", title: "Paper", value: nil) {
                    picker(selection: $model.settings.size, ESCL.Size.allCases) { $0.label }
                }
                Divider().padding(.leading, 52)
                Button { choosingPrinter = true } label: {
                    SettingRow(symbol: "printer", title: "Printer", value: state.selected?.displayName ?? "Choose a printer") {
                        Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
                    }
                }
                .buttonStyle(.plain)
            } else {
                SettingRow(symbol: "paintpalette", title: "Colour", value: nil) {
                    picker(selection: $model.settings.color, model.caps?.colorModes(model.settings.source) ?? ESCL.ColorMode.allCases) { $0.label }
                }
                Divider().padding(.leading, 52)
                SettingRow(symbol: "circle.grid.3x3", title: "Resolution", value: resolutionHint) {
                    picker(selection: $model.settings.resolution, model.caps?.resolutions(model.settings.source) ?? ESCL.resolutions) { "\($0) dpi" }
                }
                Divider().padding(.leading, 52)
                SettingRow(symbol: "doc.plaintext", title: "Paper", value: nil) {
                    picker(selection: $model.settings.size, ESCL.Size.allCases) { $0.label }
                }
                Divider().padding(.leading, 52)
                SettingRow(symbol: "doc.richtext", title: "Save as", value: model.format == .pdf ? "One file with every page" : "A picture for each page") {
                    picker(selection: $model.format, ESCL.Format.allCases) { $0.label }
                }
            }
        }
        .disabled(model.isBusy)
    }

    private var resolutionHint: String {
        switch model.settings.resolution {
        case ..<200: "Quick, for text"
        case ..<400: "Documents and photos"
        default: "Fine detail, slower"
        }
    }

    private func picker<T: Hashable>(selection: Binding<T>, _ values: [T], label: @escaping (T) -> String) -> some View {
        Menu {
            Picker("", selection: selection) {
                ForEach(values, id: \.self) { Text(label($0)).tag($0) }
            }
        } label: {
            HStack(spacing: 4) {
                Text(label(selection.wrappedValue))
                Image(systemName: "chevron.up.chevron.down").font(.caption2.weight(.semibold))
            }
            .font(.subheadline)
        }
    }

    // MARK: - Pages

    @ScaledMetric(relativeTo: .body) private var thumbWidth: CGFloat = 100

    @ViewBuilder
    private var pagesSection: some View {
        HStack {
            SectionTitle(text: model.pages.isEmpty ? "Pages" : "\(model.pages.count) \(model.pages.count == 1 ? "page" : "pages")")
            if model.pages.count > 1 {
                Button("Arrange") { arranging = true }.font(.subheadline.weight(.semibold)).padding(.top, 8)
                    .disabled(model.isBusy)
            }
        }
        if model.pages.isEmpty && !model.isBusy {
            Card {
                Text(model.settings.source == .feeder
                     ? "Put the pages in the feeder face up, then tap Scan."
                     : "Put the page face down on the glass, lined up with the corner mark, then tap Scan.")
                    .font(.subheadline).foregroundStyle(.secondary)
                    .padding(16)
            }
        } else {
            LazyVGrid(columns: [GridItem(.adaptive(minimum: thumbWidth), spacing: 12, alignment: .top)], spacing: 12) {
                ForEach(Array(model.pages.enumerated()), id: \.element.id) { i, page in
                    Button { shown = page } label: { PageThumb(page: page, number: i + 1) }
                        .buttonStyle(.plain)
                        .contextMenu { pageMenu(page, index: i) }
                }
                if model.isBusy {
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                        .fill(Color(uiColor: .tertiarySystemGroupedBackground))
                        .aspectRatio(210 / 297, contentMode: .fit)
                        .overlay { ProgressView() }
                        .accessibilityLabel("Scanning")
                }
            }
            .animation(.snappy, value: model.pages)
        }
    }

    @ViewBuilder
    private func pageMenu(_ page: ScanPage, index: Int) -> some View {
        Button { model.rotate(page) } label: { Label("Rotate right", systemImage: "rotate.right") }
        Button { model.rotate(page, clockwise: false) } label: { Label("Rotate left", systemImage: "rotate.left") }
        if index > 0 {
            Button { model.move(page, by: -1) } label: { Label("Move earlier", systemImage: "arrow.left") }
        }
        if index < model.pages.count - 1 {
            Button { model.move(page, by: 1) } label: { Label("Move later", systemImage: "arrow.right") }
        }
        Button(role: .destructive) { model.delete(page) } label: { Label("Delete", systemImage: "trash") }
    }

    private var copyNote: some View {
        Text(model.settings.source == .feeder
             ? "Put the pages in the feeder face up. Each page is scanned, then printed on \(state.selected?.displayName ?? "your printer")."
             : "Put the page face down on the glass. It is scanned, then printed on \(state.selected?.displayName ?? "your printer").")
            .font(.footnote).foregroundStyle(.secondary)
            .padding(.horizontal, 4)
    }

    // MARK: - Footer

    private var footer: some View {
        let stacked = typeSize.isAccessibilitySize
        let layout = stacked ? AnyLayout(VStackLayout(alignment: .leading, spacing: 12)) : AnyLayout(HStackLayout(spacing: 12))
        return layout {
            VStack(alignment: .leading, spacing: 2) {
                Text(footerTitle).font(.headline)
                Text(footerDetail).font(.footnote).foregroundStyle(.secondary).lineLimit(2)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if model.isBusy {
                Button("Cancel") { model.cancel() }
                    .secondaryActionStyle()
                    .controlSize(.large)
            } else {
                Button {
                    if mode == .scan { model.scan() } else { copy() }
                } label: {
                    Label(mode == .scan ? (model.pages.isEmpty ? "Scan" : "Scan more") : "Copy",
                          systemImage: mode == .scan ? "scanner" : "doc.on.doc")
                        .font(.headline)
                        .padding(.horizontal, stacked ? 0 : 6)
                        .frame(maxWidth: stacked ? .infinity : nil)
                }
                .primaryActionStyle()
                .controlSize(.large)
                .disabled(model.scanner == nil || model.caps == nil || preparing)
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
    }

    private var footerTitle: String {
        if case .scanning(let n) = model.phase {
            return n == 0 ? "Scanning…" : "Scanning… \(n) \(n == 1 ? "page" : "pages")"
        }
        if preparing { return mode == .copy ? "Getting the copy ready" : "Preparing" }
        return mode == .scan ? "\(model.settings.size.label) · \(model.settings.resolution) dpi" : "\(model.copies) \(model.copies == 1 ? "copy" : "copies")"
    }

    private var footerDetail: String {
        if model.isBusy { return model.settings.source == .feeder ? "Pages appear as they come through." : "Keep the lid closed." }
        if mode == .scan { return "\(model.settings.color.label) · \(model.format.label)" }
        return "\(model.copyColor == .color ? "Colour" : "Black & white") · \(model.settings.size.label)"
    }

    // MARK: - Actions

    private func share(_ kind: Output.Kind) {
        preparing = true
        Task {
            let urls = await model.export()
            preparing = false
            if !urls.isEmpty { output = Output(kind: kind, urls: urls) }
        }
    }

    /// Print options for scanned pages: one page per sheet at its real size, on the paper scanned.
    private func scanOptions(copies: Int = 1, color: ColorMode? = nil) -> PrintOptions {
        var o = PrintOptions()
        o.paper = model.settings.size == .a4 ? .a4 : .letter
        o.margins = .none
        o.scaling = .fit
        o.copies = copies
        // The person's own colour and quality, never another screen's temporary ones.
        o.color = color ?? state.newDocumentOptions.color
        o.quality = state.newDocumentOptions.quality
        return o
    }

    private func printPages() {
        preparing = true
        Task {
            let doc = await model.printDocument(title: "Scan")
            preparing = false
            state.open(doc, temporaryOptions: scanOptions())
        }
    }

    /// Copy: scan in the copy's colour, then print the new pages at once.
    private func copy() {
        guard state.selected != nil else { choosingPrinter = true; return }
        let copies = model.copies, color = model.copyColor
        // 300 dpi is plenty for a copy and much quicker than 600.
        model.scan(color: color == .color ? .color : .gray, maxResolution: 300) { added in
            preparing = true
            Task {
                let doc = await model.printDocument(added, title: "Copy")
                // The copy's pages stay out of the scan list.
                for page in added { model.delete(page) }
                preparing = false
                guard let doc else { return }
                state.open(doc, temporaryOptions: scanOptions(copies: copies, color: color))
                state.print()
            }
        }
    }
}

/// A page in the grid: its thumbnail, turned, with its number.
private struct PageThumb: View {
    var page: ScanPage
    var number: Int

    var body: some View {
        let turned = page.rotation % 180 != 0
        let ratio = turned ? page.pixels.height / max(page.pixels.width, 1) : page.pixels.width / max(page.pixels.height, 1)
        VStack(spacing: 6) {
            Color.white
                .aspectRatio(ratio, contentMode: .fit)
                .overlay {
                    GeometryReader { geo in
                        Image(uiImage: page.thumbnail)
                            .resizable()
                            .frame(width: turned ? geo.size.height : geo.size.width, height: turned ? geo.size.width : geo.size.height)
                            .rotationEffect(.degrees(Double(page.rotation)))
                            .position(x: geo.size.width / 2, y: geo.size.height / 2)
                    }
                }
                .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                .overlay { RoundedRectangle(cornerRadius: 8, style: .continuous).strokeBorder(.separator) }
                .frame(maxHeight: 180)
            Text("\(number)").font(.caption.weight(.semibold)).foregroundStyle(.secondary)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Page \(number)")
        .accessibilityHint("Shows the page. Touch and hold for rotate, move and delete.")
    }
}

/// One page large, with rotate and delete.
private struct PageDetail: View {
    @ObservedObject var model: ScanModel
    var pageID: UUID
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            Group {
                if let i = model.pages.firstIndex(where: { $0.id == pageID }) {
                    let page = model.pages[i]
                    PageThumb(page: page, number: i + 1)
                        .frame(maxHeight: .infinity)
                        .padding(24)
                        .navigationTitle("Page \(i + 1) of \(model.pages.count)")
                        .toolbar {
                            ToolbarItemGroup(placement: .bottomBar) {
                                Button { model.rotate(page, clockwise: false) } label: { Label("Rotate left", systemImage: "rotate.left") }
                                Button { model.rotate(page) } label: { Label("Rotate right", systemImage: "rotate.right") }
                                Spacer()
                                Button(role: .destructive) { model.delete(page); dismiss() } label: { Label("Delete", systemImage: "trash") }
                            }
                        }
                } else {
                    Color.clear.onAppear { dismiss() }
                }
            }
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
            .background(Color.page)
        }
    }
}

/// Drag to reorder, swipe to delete.
private struct ArrangePages: View {
    @ObservedObject var model: ScanModel
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                ForEach(Array(model.pages.enumerated()), id: \.element.id) { i, page in
                    HStack(spacing: 14) {
                        PageThumb(page: page, number: i + 1).frame(width: 56, height: 72)
                        Text("Page \(i + 1)")
                        Spacer()
                        Button { model.rotate(page) } label: { Image(systemName: "rotate.right") }
                            .buttonStyle(.borderless)
                            .accessibilityLabel("Rotate page \(i + 1)")
                    }
                }
                .onMove { model.move(from: $0, to: $1) }
                .onDelete { offsets in offsets.map { model.pages[$0] }.forEach(model.delete) }
            }
            .environment(\.editMode, .constant(.active))
            .navigationTitle("Arrange pages")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }
    }
}

/// The system share sheet for files.
private struct ActivitySheet: UIViewControllerRepresentable {
    var items: [URL]
    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: items, applicationActivities: nil)
    }
    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}

/// Files' "Save" picker, copying the files to the folder the user picks.
private struct ExportPicker: UIViewControllerRepresentable {
    var urls: [URL]
    func makeUIViewController(context: Context) -> UIDocumentPickerViewController {
        UIDocumentPickerViewController(forExporting: urls, asCopy: true)
    }
    func updateUIViewController(_ controller: UIDocumentPickerViewController, context: Context) {}
}
