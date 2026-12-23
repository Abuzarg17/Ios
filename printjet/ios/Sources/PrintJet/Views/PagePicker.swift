import SwiftUI

/*
 Choosing which pages (or photos) print, right on the print screen: a strip of every page under
 the sheet preview, and the same pages large in a grid. Each page has a tick; tapping it skips or
 prints that page. Ticks always show what the current Pages choice prints (All, Odd, Even, Range
 or Selected), and the first tap turns Pages to Selected starting from exactly those pages.
 */

// MARK: - Choosing pages

extension AppState {
    /// The pages the current choice prints, in any order.
    var printingPages: Set<Int> {
        guard let doc = document else { return [] }
        return Set(Imposition.pages(count: doc.pageCount, options: options, selected: selectedPages))
    }

    /// Ticks or unticks page [index]. Pages becomes Selected, starting from what the current choice
    /// prints, so nothing else changes.
    func togglePage(_ index: Int) {
        var pages = printingPages
        if pages.remove(index) == nil { pages.insert(index) }
        tickPages(pages)
    }

    /// Pages: Selected, with [pages] ticked.
    func tickPages(_ pages: Set<Int>) {
        selectedPages = pages
        if options.pageSet != .selected { options.pageSet = .selected }
    }

    /// Every page prints: Pages goes back to All.
    func printAllPages() {
        guard let doc = document else { return }
        selectedPages = Set(0..<doc.pageCount)
        if options.pageSet != .all { options.pageSet = .all }
    }

    /// A choice from the Pages sheet. Selected starts from what the choice before it printed.
    func choosePageSet(_ set: PageSet) {
        guard set != options.pageSet else { return }
        if set == .selected { selectedPages = printingPages }
        options.pageSet = set
    }
}

enum PagePickerText {
    /// "4 of 6 pages will print", "All 6 photos will print", "No pages will print".
    static func willPrint(_ count: Int, of total: Int, photos: Bool) -> String {
        let noun = photos ? (total == 1 ? "photo" : "photos") : (total == 1 ? "page" : "pages")
        if count == 0 { return "No \(photos ? "photos" : "pages") will print" }
        if count == total { return total == 2 ? "Both \(noun) will print" : total == 1 ? "The \(noun) will print" : "All \(total) \(noun) will print" }
        return "\(count) of \(total) \(noun) will print"
    }
}

// MARK: - Strip on the print screen

/// Every page of the job under the sheet preview, each with a tick to skip or print it.
struct PageStrip: View {
    @EnvironmentObject private var state: AppState
    var doc: PrintDocument
    var onSeeAll: () -> Void
    @State private var taps = 0
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        let printing = state.printingPages
        let total = doc.pageCount
        let photos = doc.isPhotos
        let stacked = typeSize.isAccessibilitySize
        Card {
            // The header opens the grid of every page.
            Button(action: onSeeAll) {
                let layout = stacked ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4))
                                     : AnyLayout(HStackLayout(alignment: .firstTextBaseline, spacing: 8))
                layout {
                    Text(PagePickerText.willPrint(printing.count, of: total, photos: photos))
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(.primary)
                        .contentTransition(.numericText())
                        .frame(maxWidth: .infinity, alignment: .leading)
                    HStack(spacing: 3) {
                        Text("See all")
                        Image(systemName: "chevron.right").font(.caption.weight(.semibold))
                    }
                    .font(.subheadline)
                    .foregroundStyle(Color.brand)
                }
                .padding(.horizontal, 14)
                .padding(.top, 12)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(PagePickerText.willPrint(printing.count, of: total, photos: photos))
            .accessibilityHint("Shows all \(photos ? "photos" : "pages") large")

            PageRow(doc: doc)

            // Side by side, or one under the other at the largest text sizes.
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 20) { selectButtons(printing: printing, total: total) }
                VStack(alignment: .leading, spacing: 10) { selectButtons(printing: printing, total: total) }
            }
            .font(.subheadline)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 14)
            .padding(.bottom, 12)
        }
        .tint(.brand)
        .animation(.snappy(duration: 0.2), value: printing.count)
        .sensoryFeedback(.selection, trigger: taps)
    }

    @ViewBuilder
    private func selectButtons(printing: Set<Int>, total: Int) -> some View {
        Button("Select all") { state.printAllPages(); taps += 1 }
            .disabled(printing.count == total)
        Button("None") { state.tickPages([]); taps += 1 }
            .disabled(printing.isEmpty)
    }
}

/// Every page in a row that scrolls sideways, each with its tick: in the strip, and under
/// Pages: Selected. The row is its own scroll view, so only the pages in view are made and drawn,
/// also inside a list (a grid in a list row would make and draw every page of a long PDF at once).
struct PageRow: View {
    @EnvironmentObject private var state: AppState
    var doc: PrintDocument
    /// Space before the first page and after the last.
    var inset: CGFloat = 14
    @State private var taps = 0

    var body: some View {
        let printing = state.printingPages
        let photos = doc.isPhotos
        ScrollView(.horizontal) {
            LazyHStack(alignment: .top, spacing: 10) {
                ForEach(0..<doc.pageCount, id: \.self) { i in
                    PageTile(doc: doc, index: i, on: printing.contains(i), photos: photos, style: .strip) {
                        state.togglePage(i)
                        taps += 1
                    }
                }
            }
            .padding(.horizontal, inset)
            .padding(.top, 8)
            .padding(.bottom, 6)
        }
        .scrollIndicators(.hidden)
        .sensoryFeedback(.selection, trigger: taps)
    }
}

// MARK: - Grid of every page

/// Every page large, three to a row, with the same ticks as the strip ("See all").
struct AllPagesSheet: View {
    @EnvironmentObject private var state: AppState
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var taps = 0

    var body: some View {
        NavigationStack {
            if let doc = state.document {
                ScrollView {
                    PageGrid(doc: doc, minimum: typeSize.isAccessibilitySize ? 150 : 100)
                        .padding(16)
                }
                .background(Color.page)
                .navigationTitle(doc.isPhotos ? "Photos to print" : "Pages to print")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Done") { dismiss() }
                    }
                }
                .bottomBar { bar(doc) }
            }
        }
        .tint(.brand)
        .sensoryFeedback(.selection, trigger: taps)
    }

    private func bar(_ doc: PrintDocument) -> some View {
        let printing = state.printingPages
        let total = doc.pageCount
        let stacked = typeSize.isAccessibilitySize
        let layout = stacked ? AnyLayout(VStackLayout(alignment: .leading, spacing: 10)) : AnyLayout(HStackLayout(spacing: 12))
        return layout {
            Text(PagePickerText.willPrint(printing.count, of: total, photos: doc.isPhotos))
                .font(.headline)
                .contentTransition(.numericText())
                .frame(maxWidth: .infinity, alignment: .leading)
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 10) { selectButtons(printing: printing, total: total) }
                VStack(alignment: .leading, spacing: 10) { selectButtons(printing: printing, total: total) }
            }
            .secondaryActionStyle()
        }
        .animation(.snappy(duration: 0.2), value: printing.count)
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
    }

    @ViewBuilder
    private func selectButtons(printing: Set<Int>, total: Int) -> some View {
        Button("Select all") { state.printAllPages(); taps += 1 }
            .disabled(printing.count == total)
        Button("None") { state.tickPages([]); taps += 1 }
            .disabled(printing.isEmpty)
    }
}

/// Every page as a tile with its tick, in a grid. Lazy only inside a ScrollView, as in See all.
struct PageGrid: View {
    @EnvironmentObject private var state: AppState
    var doc: PrintDocument
    /// Narrowest column.
    var minimum: CGFloat = 100
    @State private var taps = 0

    var body: some View {
        let printing = state.printingPages
        let photos = doc.isPhotos
        LazyVGrid(columns: [GridItem(.adaptive(minimum: minimum), spacing: 12, alignment: .top)], spacing: 14) {
            ForEach(0..<doc.pageCount, id: \.self) { i in
                PageTile(doc: doc, index: i, on: printing.contains(i), photos: photos, style: .grid) {
                    state.togglePage(i)
                    taps += 1
                }
            }
        }
        .sensoryFeedback(.selection, trigger: taps)
    }
}

// MARK: - One page

/// A page's thumbnail with its number and a tick; tap to skip or print it. Skipped pages are dimmed.
struct PageTile: View {
    enum Style { case strip, grid }

    var doc: PrintDocument
    var index: Int
    var on: Bool
    var photos: Bool
    var style: Style
    var toggle: () -> Void

    /// Height of a page in the strip, in points.
    static let stripHeight: CGFloat = 76

    var body: some View {
        Button(action: toggle) {
            VStack(spacing: 5) {
                page
                Text("\(index + 1)")
                    .font(.caption.weight(.semibold))
                    .monospacedDigit()
                    .foregroundStyle(on ? .primary : .secondary)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .animation(.snappy(duration: 0.2), value: on)
        // "Page 3, will print, toggle". The state is the value, not part of the label: VoiceOver
        // (iOS 18 and later) reads a toggle that has no value as "off", ticked or not.
        .accessibilityLabel("\(photos ? "Photo" : "Page") \(index + 1)")
        .accessibilityValue(on ? "Will print" : "Skipped")
        .accessibilityAddTraits(.isToggle)
    }

    @ViewBuilder
    private var page: some View {
        let ratio = Self.ratio(doc.size(index))
        let sheet = PageImage(doc: doc, index: index)
            .opacity(on ? 1 : 0.4)
            .clipShape(RoundedRectangle(cornerRadius: 4, style: .continuous))
            .overlay {
                RoundedRectangle(cornerRadius: 4, style: .continuous)
                    .strokeBorder(Color(uiColor: .separator), lineWidth: 0.5)
            }
            .shadow(color: .black.opacity(0.1), radius: 2, y: 1)
            .overlay(alignment: .topTrailing) {
                Tick(on: on, size: style == .strip ? 20 : 24).padding(style == .strip ? 4 : 6)
            }
        switch style {
        case .strip:
            sheet.frame(width: (Self.stripHeight * ratio).rounded(), height: Self.stripHeight)
        case .grid:
            // Pages of any shape line up: each fits a box a little taller than A4.
            Color.clear
                .aspectRatio(0.75, contentMode: .fit)
                .overlay { sheet.aspectRatio(ratio, contentMode: .fit) }
        }
    }

    /// Width over height, kept sensible for very long or wide pages.
    static func ratio(_ size: CGSize) -> CGFloat {
        guard size.width > 0, size.height > 0 else { return 0.71 }
        return min(max(size.width / size.height, 0.35), 2.5)
    }
}

/// The round tick on a page: filled blue when it prints, an empty circle when it's skipped.
private struct Tick: View {
    var on: Bool
    var size: CGFloat

    var body: some View {
        Image(systemName: on ? "checkmark.circle.fill" : "circle")
            .font(.system(size: size, weight: .semibold))
            // On paper, so the same colours in dark mode.
            .foregroundStyle(on ? Color.brand : Color(white: 0.55))
            .background(Circle().fill(.white).padding(1))
            .contentTransition(.symbolEffect(.replace))
            .accessibilityHidden(true)
    }
}

/// A page drawn small, off the main thread and cached by the document; white until it's ready.
private struct PageImage: View {
    var doc: PrintDocument
    var index: Int
    @State private var drawn: Drawn?

    /// A thumbnail and the page it shows, so a page of another document (one opened while the
    /// print screen stayed up) is never shown in this place.
    private struct Drawn {
        var doc: ObjectIdentifier
        var index: Int
        var image: UIImage
    }

    private struct Key: Equatable {
        var doc: ObjectIdentifier
        var version: Int
        var index: Int
    }

    /// One size for the strip and the grid, so each page is drawn once: 160 pt tall, or less for
    /// a wide page so it stays within 200 pt across.
    private var height: CGFloat {
        let s = doc.size(index)
        guard s.width > 0, s.height > 0 else { return 160 }
        return min(160, (200 * s.height / s.width).rounded())
    }

    var body: some View {
        let h = height
        let id = ObjectIdentifier(doc)
        let mine = drawn.flatMap { $0.doc == id && $0.index == index ? $0.image : nil }
        ZStack {
            Color.white
            if let shown = mine ?? doc.cachedThumbnail(index, height: h) {
                // Fitted, not stretched: a tile keeps sensible proportions (PageTile.ratio), so a
                // panorama or a long receipt sits inside it with white around it.
                Image(uiImage: shown).resizable().interpolation(.medium).scaledToFit()
            }
        }
        .task(id: Key(doc: id, version: doc.version, index: index)) {
            let image: UIImage?
            if let hit = doc.cachedThumbnail(index, height: h) { image = hit } else { image = await doc.thumbnail(index, height: h) }
            // Not kept once the page has scrolled away (the drawing finishes even so, into the cache).
            guard let image, !Task.isCancelled else { return }
            drawn = Drawn(doc: id, index: index, image: image)
        }
        // Lazy stacks can keep a page's state after it scrolls away: only the document's cache
        // (about 32 MB) holds thumbnails then, so hundreds of pages don't pile up.
        .onDisappear { drawn = nil }
    }
}
