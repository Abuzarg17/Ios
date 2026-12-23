import SwiftUI

/// Settings → Appearance: System, Light or Dark, and the accent colour. Both apply at once
/// (ThemeRoot.swift) and are kept in ThemeStore.
///
/// The phones are drawn with Canvas (ThemePreview says why) and the swatches placed by a small
/// custom layout.
struct AppearanceSection: View {
    @AppStorage(ThemeStore.themeKey, store: ThemeStore.defaults) private var theme: ThemeMode = .system
    @AppStorage(ThemeStore.accentKey, store: ThemeStore.defaults) private var accent: AccentChoice = .blue

    var body: some View {
        Section("Appearance") {
            ThemeChooser(selection: $theme, accent: accent)
            AccentChooser(selection: $accent)
        }
    }
}

/// Three small phones, System (half light, half dark), Light and Dark, each with its name and
/// a checkmark. At accessibility text sizes they become rows.
private struct ThemeChooser: View {
    @Binding var selection: ThemeMode
    var accent: AccentChoice
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        Group {
            if typeSize.isAccessibilitySize {
                VStack(alignment: .leading, spacing: 12) {
                    ForEach(ThemeMode.allCases) { option($0, rows: true) }
                }
            } else {
                HStack(alignment: .top, spacing: 8) {
                    ForEach(ThemeMode.allCases) { option($0, rows: false) }
                }
            }
        }
        .padding(.vertical, 6)
        // The line under the phones starts at the row's edge, like the rows below, not under
        // "System" (the first text in the row, which List would line it up with).
        .alignmentGuide(.listRowSeparatorLeading) { $0[.leading] }
        .sensoryFeedback(.selection, trigger: selection)
    }

    private func option(_ mode: ThemeMode, rows: Bool) -> some View {
        let on = selection == mode
        return Button { selection = mode } label: {
            Group {
                if rows {
                    HStack(spacing: 14) {
                        ThemePreview(mode: mode, accent: accent, selected: on).frame(width: 40, height: 72)
                        Text(mode.name)
                        Spacer(minLength: 0)
                        check(on)
                    }
                } else {
                    VStack(spacing: 8) {
                        ThemePreview(mode: mode, accent: accent, selected: on).frame(width: 58, height: 104)
                        Text(mode.name).font(.subheadline)
                        check(on)
                    }
                    .frame(maxWidth: .infinity)
                }
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(mode.name)
        .accessibilityHint(mode == .system ? "Follows the iPhone's light or dark setting" : "")
        .accessibilityAddTraits(on ? .isSelected : [])
    }

    private func check(_ on: Bool) -> some View {
        Image(systemName: on ? "checkmark.circle.fill" : "circle")
            .font(.title3)
            .foregroundStyle(on ? Color.brand : Color.secondary)
    }
}

/// A phone showing PrintJet's Home in [mode] and [accent]: a title, the printer card and the
/// tiles, with the tab bar at the bottom.
///
/// Drawn in one Canvas. Built from stacks instead, with a ForEach of tiles in each option of the
/// options' ForEach, it kept SwiftUI updating the Settings list without end in the iOS 26
/// simulator, and the Settings tab never appeared.
private struct ThemePreview: View {
    var mode: ThemeMode
    var accent: AccentChoice
    var selected: Bool

    var body: some View {
        Canvas { context, size in
            let bounds = CGRect(origin: .zero, size: size)
            let scale = min(size.width / 58, size.height / 104)
            let outline = RoundedRectangle(cornerRadius: 11 * scale, style: .continuous)
            context.clip(to: outline.path(in: bounds))
            switch mode {
            case .light:
                drawHome(in: &context, size: size, scale: scale, style: .light)
            case .dark:
                drawHome(in: &context, size: size, scale: scale, style: .dark)
            case .system:
                drawHome(in: &context, size: size, scale: scale, style: .light)
                var rightHalf = context
                rightHalf.clip(to: Path(CGRect(x: size.width / 2, y: 0, width: size.width / 2, height: size.height)))
                drawHome(in: &rightHalf, size: size, scale: scale, style: .dark)
            }
            let line: CGFloat = selected ? 2 : 1
            let border = selected ? accent.color : Color.primary.opacity(0.18)
            context.stroke(outline.path(in: bounds.insetBy(dx: line / 2, dy: line / 2)), with: .color(border), lineWidth: line)
        }
        .accessibilityHidden(true)
    }

    /// Home in [style], whatever the app itself is in. Measured on a 58 × 104 phone.
    private func drawHome(in context: inout GraphicsContext, size: CGSize, scale: CGFloat, style: UIUserInterfaceStyle) {
        let traits = UITraitCollection(userInterfaceStyle: style)
        let page = Color(uiColor: UIColor.systemGroupedBackground.resolvedColor(with: traits))
        let card = Color(uiColor: UIColor.secondarySystemGroupedBackground.resolvedColor(with: traits))
        let title = Color(uiColor: UIColor.label.resolvedColor(with: traits)).opacity(0.8)
        let dot = Color(uiColor: UIColor.secondaryLabel.resolvedColor(with: traits)).opacity(0.5)
        let tint = Color(uiColor: accent.uiColor.resolvedColor(with: traits))

        // Rectangle, corner radius and colour of each part.
        var parts: [(CGRect, CGFloat, Color)] = [
            (CGRect(x: 5, y: 9, width: 22, height: 3), 1.5, title),
            (CGRect(x: 5, y: 16, width: 48, height: 15), 3, card),
            (CGRect(x: 9, y: 20.5, width: 6, height: 6), 1.8, tint),
        ]
        for row in 0..<2 {
            for column in 0..<2 {
                let tile = CGRect(x: 5 + CGFloat(column) * 26, y: 35 + CGFloat(row) * 21, width: 22, height: 17)
                parts.append((tile, 3, card))
                parts.append((CGRect(x: tile.minX + 3, y: tile.minY + 3, width: 5, height: 5), 1.5, tint))
            }
        }
        for tab in 0..<4 {
            let x = 5 + 12 * (CGFloat(tab) + 0.5)
            parts.append((CGRect(x: x - 2, y: 95, width: 4, height: 4), 2, tab == 0 ? tint : dot))
        }

        context.fill(Path(CGRect(origin: .zero, size: size)), with: .color(page))
        for (rect, radius, color) in parts {
            let scaled = CGRect(x: rect.minX * scale, y: rect.minY * scale, width: rect.width * scale, height: rect.height * scale)
            context.fill(RoundedRectangle(cornerRadius: radius * scale, style: .continuous).path(in: scaled), with: .color(color))
        }
    }
}

/// A row of colour swatches; the chosen one has a ring and a checkmark. They wrap onto more
/// rows when they don't fit, as the text grows.
private struct AccentChooser: View {
    @Binding var selection: AccentChoice
    @ScaledMetric(relativeTo: .body) private var swatch: CGFloat = 28

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text("Accent colour")
                Spacer()
                Text(selection.name).foregroundStyle(.secondary)
            }
            .accessibilityElement(children: .combine)
            SwatchRows {
                ForEach(AccentChoice.allCases) { choice in
                    swatchButton(choice)
                }
            }
        }
        .padding(.vertical, 6)
        .sensoryFeedback(.selection, trigger: selection)
    }

    private func swatchButton(_ choice: AccentChoice) -> some View {
        let on = choice == selection
        return Button { selection = choice } label: {
            Circle()
                .fill(choice.color)
                .overlay {
                    if on {
                        Image(systemName: "checkmark")
                            .font(.system(size: swatch * 0.42, weight: .bold))
                            .foregroundStyle(.white)
                    }
                }
                .frame(width: swatch, height: swatch)
                .padding(4)
                .overlay { Circle().strokeBorder(on ? choice.color : .clear, lineWidth: 2) }
                .frame(minWidth: 44, minHeight: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(choice.name)
        .accessibilityAddTraits(on ? .isSelected : [])
    }
}

/// Equal columns, as many as fit the width (each as wide as the widest item), spread across it;
/// the items go on as many rows as they need, split evenly. Its size depends only on the width
/// it is offered.
/// (SwiftUI.Layout: PrintJet has its own Layout, the pages-per-sheet setting.)
private struct SwatchRows: SwiftUI.Layout {
    func sizeThatFits(proposal: ProposedViewSize, subviews: LayoutSubviews, cache: inout ()) -> CGSize {
        let item = itemSize(subviews)
        var width = item.width * CGFloat(subviews.count)
        if let offered = proposal.width, offered.isFinite { width = offered }
        let columns = columnCount(width: width, item: item, count: subviews.count)
        let rows = (subviews.count + columns - 1) / columns
        return CGSize(width: width, height: item.height * CGFloat(rows))
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: LayoutSubviews, cache: inout ()) {
        let item = itemSize(subviews)
        let columns = columnCount(width: bounds.width, item: item, count: subviews.count)
        let cell = bounds.width / CGFloat(columns)
        for (i, view) in subviews.enumerated() {
            let column = CGFloat(i % columns), row = CGFloat(i / columns)
            let center = CGPoint(x: bounds.minX + cell * (column + 0.5), y: bounds.minY + item.height * (row + 0.5))
            view.place(at: center, anchor: UnitPoint.center, proposal: ProposedViewSize(item))
        }
    }

    private func itemSize(_ subviews: LayoutSubviews) -> CGSize {
        var size = CGSize.zero
        for view in subviews {
            let fit = view.sizeThatFits(ProposedViewSize.unspecified)
            size = CGSize(width: max(size.width, fit.width), height: max(size.height, fit.height))
        }
        return size
    }

    /// As many columns as fit, then as few as fill the same number of rows, so swatches that
    /// wrap split evenly (4 and 3, not 6 and 1 alone). On an iPhone SE all seven fit one row
    /// up to the second-largest standard text size (3 points to spare at the default size).
    private func columnCount(width: CGFloat, item: CGSize, count: Int) -> Int {
        guard count > 0 else { return 1 }
        guard item.width > 0 else { return count }
        // Half a point of slack, so a width that is exactly n items isn't lost to rounding.
        let fit = min(max(Int((width + 0.5) / item.width), 1), count)
        let rows = (count + fit - 1) / fit
        return (count + rows - 1) / rows
    }
}
