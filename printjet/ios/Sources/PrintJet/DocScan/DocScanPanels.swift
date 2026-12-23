import SwiftUI
import UIKit

/// A page as it was set; two fingers enlarge it. While a changed one is drawn, the last picture stays.
struct ScanPageView: View {
    var page: DocScanPage
    /// The pixels of its longer side.
    var edge: Int
    var label: String
    @StateObject private var zoom = Zoom()
    @State private var picture: UIImage?
    @State private var failed = false

    var body: some View {
        ZStack {
            if let picture {
                ZoomPicture(picture: picture, label: label, zoom: zoom, canMove: zoom.level > 1)
            } else if failed {
                Text("The picture of this page can't be read.").font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
            } else { ProgressView().accessibilityLabel(label) }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .task(id: page) {
            // A small copy is there at once; the sharp one takes its place.
            if picture == nil, let quick = await ScanImaging.preview(page, edge: min(edge, ScanImaging.smallEdge)), !Task.isCancelled { picture = quick }
            let new = await ScanImaging.preview(page, edge: edge)
            guard !Task.isCancelled else { return }
            if let new { picture = new }
            failed = new == nil
        }
    }
}

/// A small picture of a page.
struct ScanThumb: View {
    var page: DocScanPage
    @State private var picture: UIImage?

    var body: some View {
        ZStack {
            if let picture {
                Image(uiImage: picture).resizable().scaledToFit().overlay(Rectangle().strokeBorder(Color(uiColor: .separator), lineWidth: 0.5))
            } else { Color(uiColor: .tertiarySystemFill) }
        }
        .task(id: page) { if let new = await ScanImaging.preview(page, edge: 240) { picture = new } }
        .accessibilityHidden(true)
    }
}

/// A sentence over the pages, until it is closed.
struct ScanNote: View {
    var text: String
    var close: () -> Void
    init(_ text: String, close: @escaping () -> Void) { (self.text, self.close) = (text, close) }

    var body: some View {
        HStack(alignment: .center, spacing: 4) {
            Text(text).font(.subheadline).frame(maxWidth: .infinity, alignment: .leading)
            Button(action: close) { Image(systemName: "xmark").font(.footnote.weight(.bold)).frame(width: 44, height: 44) }.accessibilityLabel("Close")
        }
        .padding(.leading, 16)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
    }
}

/// What is being done, over the pages; [stop]: it can be stopped.
struct ScanBusy: View {
    var doing: String
    var stop: (() -> Void)?
    init(_ doing: String, stop: (() -> Void)? = nil) { (self.doing, self.stop) = (doing, stop) }

    var body: some View {
        HStack(spacing: 12) {
            ProgressView()
            Text("\(doing)…").font(.subheadline.weight(.semibold))
            if let stop { Button("Stop", action: stop).font(.subheadline.weight(.semibold)).frame(minWidth: 44, minHeight: 44) }
        }
        .padding(.horizontal, 16)
        .frame(minHeight: 44)
        .background(.regularMaterial, in: Capsule())
    }
}

/// The top line of a panel: its name, a button to compare with the page before, and Done.
private struct ScanPanelBar: View {
    var title: String
    var hint: String
    @Binding var comparing: Bool
    var done: () -> Void

    var body: some View {
        HStack(spacing: 12) {
            Text(title).font(.headline)
            Spacer(minLength: 0)
            Text("Hold to compare").font(.subheadline.weight(.semibold)).foregroundStyle(comparing ? Color.white : Color.brand)
                .padding(.horizontal, 12).frame(minHeight: 44)
                .background(comparing ? Color.brand : Color(uiColor: .tertiarySystemFill), in: Capsule())
                .gesture(DragGesture(minimumDistance: 0).onChanged { _ in comparing = true }.onEnded { _ in comparing = false })
                .accessibilityElement()
                .accessibilityLabel(hint)
                .accessibilityAddTraits(comparing ? [.isButton, .isSelected] : .isButton)
                .accessibilityAction { comparing.toggle() }
            Button("Done", action: done).font(.headline).frame(minWidth: 44, minHeight: 44)
        }
        .padding(.horizontal, 16)
    }
}

/// The filters, each on the page itself, and how strong the chosen one is.
struct ScanColourPanel: View {
    @ObservedObject var model: DocScanModel
    @Binding var strength: Int?
    @Binding var comparing: Bool
    @State private var looks: [ScanFilter: ScanLook] = [:]
    /// A finger is on the slider.
    @State private var sliding = false

    var body: some View {
        if let page = model.page {
            VStack(spacing: 4) {
                ScanPanelBar(title: "Colour", hint: "Show the page without filter", comparing: $comparing) { model.panel = nil }
                ScrollViewReader { scroll in
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(alignment: .top, spacing: 8) { ForEach(ScanFilter.allCases) { choice($0, page) } }.padding(.horizontal, 16)
                    }
                    .onAppear { scroll.scrollTo(page.look.filter, anchor: .center) }
                }
                HStack(spacing: 12) {
                    Slider(value: Binding(get: { Double(strength ?? page.look.strength) }, set: { strength = Int($0.rounded()) }), in: 0...100) {
                        Text("Strength")
                    } onEditingChanged: { on in
                        sliding = on
                        if !on { keep(page) }
                    }
                    // VoiceOver changes the value without a finger that lets go.
                    .task(id: strength) {
                        guard strength != nil, (try? await Task.sleep(for: .milliseconds(600))) != nil, !sliding else { return }
                        keep(page)
                    }
                    Text("\(strength ?? page.look.strength)").font(.subheadline.weight(.semibold)).monospacedDigit().lineLimit(1).fixedSize().frame(minWidth: 32, alignment: .trailing).accessibilityHidden(true)
                }
                .frame(minHeight: 44)
                .padding(.horizontal, 16)
            }
            .padding(.vertical, 4)
            .task(id: ScanImaging.bare(page)) {
                looks = Dictionary(uniqueKeysWithValues: ScanFilter.allCases.filter { $0 != .auto }.map { ($0, DocScanModel.look(page, $0)) })
                // Auto colour looks at the picture for its strength: the others don't wait for that.
                if let auto = try? await aside({ DocScanModel.look(page, .auto) }), !Task.isCancelled { looks[.auto] = auto }
            }
        }
    }

    private func keep(_ page: DocScanPage) {
        guard let new = strength else { return }
        strength = nil
        if new != page.look.strength { model.setStrength(page, new) }
    }

    private func choice(_ filter: ScanFilter, _ page: DocScanPage) -> some View {
        let isOn = page.look.filter == filter
        return Button { model.setFilter(page, filter) } label: {
            VStack(spacing: 4) {
                Group {
                    // Drawn once, with the strength it has.
                    if let look = isOn ? page.look : looks[filter] { ScanThumb(page: page.with { $0.look = look }) } else { Color(uiColor: .tertiarySystemFill) }
                }
                .frame(width: 60, height: 76)
                    .padding(4)
                    .overlay { if isOn { RoundedRectangle(cornerRadius: 8, style: .continuous).strokeBorder(Color.brand, lineWidth: 2) } }
                Text(filter.label).font(.caption.weight(isOn ? .semibold : .regular)).foregroundStyle(isOn ? Color.brand : .primary)
            }
            .frame(minWidth: 72)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(isOn ? .isSelected : [])
        .id(filter)
    }
}

/// What can be put right on a page.
struct ScanCleanUpPanel: View {
    @ObservedObject var model: DocScanModel
    @Binding var comparing: Bool

    var body: some View {
        if let page = model.page {
            VStack(alignment: .leading, spacing: 4) {
                ScanPanelBar(title: "Clean up", hint: "Show the page with or without clean-up", comparing: $comparing) { model.panel = nil }
                Text("Tap what to remove. Tap it again to bring it back.").font(.footnote).foregroundStyle(.secondary).padding(.horizontal, 16)
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        Button { model.cleanUp(page, nil) } label: { Label("Everything", systemImage: "wand.and.stars").frame(minHeight: 32) }.buttonStyle(.borderedProminent)
                        ForEach(ScanFix.allCases) { fix in
                            let isOn = fix == .curves ? page.unrolled != nil : page.fixes.contains(fix)
                            Button { model.cleanUp(page, fix) } label: { Label(fix.label, systemImage: isOn ? "checkmark" : "plus").frame(minHeight: 32) }
                                .buttonStyle(.bordered)
                                .tint(isOn ? Color.brand : Color.secondary)
                                .accessibilityAddTraits(isOn ? .isSelected : [])
                        }
                    }
                    .buttonBorderShape(.capsule)
                    .padding(.horizontal, 16)
                    .padding(.vertical, 6)
                }
            }
            .padding(.vertical, 4)
        }
    }
}

private struct ScanDone: ViewModifier {
    @Environment(\.dismiss) private var dismiss
    var title: String

    func body(content: Content) -> some View {
        content.navigationTitle(title).navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
    }
}

/// The size of this page, and the quality of all documents.
struct ScanSizeSheet: View {
    @ObservedObject var model: DocScanModel

    var body: some View {
        List {
            Section("Size of this page") {
                ForEach(ScanPaperSize.allCases) { size in row(size.label, size.detail, model.page?.size == size) { if let page = model.page { model.setSize(page, size) } } }
            }
            Section {
                ForEach(ScanQuality.allCases) { q in row(q.label, q.detail, model.quality == q) { model.setQuality(q) } }
            } header: { Text("Quality") } footer: { Text("For all documents that PrintJet makes from scanned pages.") }
        }
        .modifier(ScanDone(title: "Size and quality"))
    }

    private func row(_ title: String, _ detail: String, _ isOn: Bool, _ run: @escaping () -> Void) -> some View {
        Button(action: run) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).foregroundStyle(.primary)
                    Text(detail).font(.footnote).foregroundStyle(.secondary)
                }
                Spacer(minLength: 0)
                if isOn { Image(systemName: "checkmark").font(.body.weight(.semibold)).foregroundStyle(Color.brand) }
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(isOn ? .isSelected : [])
    }
}

/// The order of the pages. A list with Apple's own handles: it scrolls along while a page is dragged.
struct ScanOrderSheet: View {
    @ObservedObject var model: DocScanModel

    var body: some View {
        List {
            Section {
                ForEach(Array(model.pages.enumerated()), id: \.element.id) { i, page in
                    HStack(spacing: 16) {
                        ScanThumb(page: page).frame(width: 52, height: 68)
                        Text("Page \(i + 1)").monospacedDigit()
                    }
                    .accessibilityElement(children: .combine)
                    .accessibilityActions {
                        if i > 0 { Button("Move earlier") { model.move(page.id, by: -1) } }
                        if i < model.pages.count - 1 { Button("Move later") { model.move(page.id, by: 1) } }
                    }
                }
                .onMove { from, to in
                    guard let at = from.first, model.pages.indices.contains(at) else { return }
                    model.move(model.pages[at].id, by: (to > at ? to - 1 : to) - at)
                }
            } footer: { Text("Hold a page and drag it to its new place.") }
        }
        .environment(\.editMode, .constant(.active))
        .modifier(ScanDone(title: "Order of pages"))
    }
}

struct ScanPasswordSheet: View {
    @ObservedObject var model: DocScanModel
    @Environment(\.dismiss) private var dismiss
    @State private var password = ""
    @State private var again = ""

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                PasswordFields(password: $password, again: $again)
                ToolHint("The saved and shared PDF asks for it. Its pages can't be edited again here afterwards.")
            }
            .padding(16)
        }
        .background(Color.page)
        .navigationTitle("Password")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
            ToolbarItem(placement: .confirmationAction) {
                Button("Set") {
                    model.password = password
                    dismiss()
                }
                .disabled(PdfPassword.problem(password, again) != nil)
            }
        }
    }
}
