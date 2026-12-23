import SwiftUI

extension Color {
    /// The accent colour chosen in Settings → Appearance; PrintJet blue (#1F5EDC, the Android
    /// app's) by default. It comes from the environment, which the app's root sets
    /// (Theme/ThemeRoot.swift), so every screen repaints at once when it changes.
    static let brand = Color.accentColor
    static let ok = Color(red: 0.11, green: 0.5, blue: 0.23)
    static let card = Color(uiColor: .secondarySystemGroupedBackground)
    static let page = Color(uiColor: .systemGroupedBackground)
}

/// A white rounded card, the base container on every screen.
struct Card<Content: View>: View {
    @ViewBuilder var content: Content

    var body: some View {
        VStack(alignment: .leading, spacing: 0) { content }
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Color.card, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
    }
}

/// A rounded square holding an SF Symbol, the leading visual of cards and rows.
struct IconBadge: View {
    var symbol: String
    var size: CGFloat = 40
    var tint: Color = .brand

    var body: some View {
        Image(systemName: symbol)
            .font(.system(size: size * 0.45, weight: .medium))
            .foregroundStyle(tint)
            .frame(width: size, height: size)
            .background(tint.opacity(0.12), in: RoundedRectangle(cornerRadius: size * 0.28, style: .continuous))
    }
}

struct StatusPill: View {
    var readiness: Readiness

    private var color: Color {
        switch readiness {
        case .ready: .ok
        case .unreachable: .orange
        case .checking, .searching, .none: .secondary
        }
    }

    var body: some View {
        HStack(spacing: 5) {
            Circle().fill(color).frame(width: 7, height: 7)
            Text(readiness.label).font(.caption.weight(.semibold)).foregroundStyle(color)
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 4)
        .background(color.opacity(0.12), in: Capsule())
        // Checking… to Ready settles in instead of jumping.
        .animation(.spring(duration: 0.35, bounce: 0.15), value: readiness)
    }
}

/// One quick action on the home screen.
struct ActionTile: View {
    var symbol: String
    var title: String
    var subtitle: String
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        Card {
            VStack(alignment: .leading, spacing: 4) {
                IconBadge(symbol: symbol, size: 44)
                    .padding(.bottom, 10)
                Text(title).font(.headline).foregroundStyle(.primary)
                // Two lines rather than a cut-off word; the tiles of a row stay one height.
                Text(subtitle).font(.footnote).foregroundStyle(.secondary).lineLimit(typeSize.isAccessibilitySize ? 3 : 2)
            }
            .padding(16)
            .frame(maxHeight: .infinity, alignment: .topLeading)
        }
    }
}

struct SectionTitle: View {
    var text: String
    var body: some View {
        Text(text).font(.subheadline.weight(.semibold)).foregroundStyle(.secondary)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.top, 8)
    }
}

/// Icon, title, text and an action for empty and error states.
struct EmptyStateView<Actions: View>: View {
    var symbol: String
    var title: String
    var message: String
    @ViewBuilder var actions: Actions

    var body: some View {
        VStack(spacing: 10) {
            IconBadge(symbol: symbol, size: 64, tint: .secondary)
            Text(title).font(.headline)
            Text(message).font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
            actions.padding(.top, 8)
        }
        .padding(32)
        .frame(maxWidth: .infinity)
    }
}

extension EmptyStateView where Actions == EmptyView {
    init(symbol: String, title: String, message: String) {
        self.init(symbol: symbol, title: title, message: message) { EmptyView() }
    }
}

extension HistoryEntry {
    var detail: String { "\(what) · \(when)" }
    /// "1 page · HP Smart Tank 580-590 series"
    var what: String { "\(pages) \(pages == 1 ? "page" : "pages") · \(printer)" }
    var when: String { date.formatted(.relative(presentation: .named)) }
}

struct HistoryRow: View {
    var entry: HistoryEntry
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        HStack(spacing: 14) {
            Image(systemName: entry.ok ? "checkmark.circle.fill" : entry.cancelled == true ? "xmark.circle.fill" : "exclamationmark.circle.fill")
                .font(.title3)
                .foregroundStyle(entry.ok ? Color.ok : entry.cancelled == true ? Color.secondary : Color.red)
            VStack(alignment: .leading, spacing: 2) {
                Text(entry.title).lineLimit(typeSize.isAccessibilitySize ? 3 : 1)
                // One line when it fits. Otherwise the time goes under the pages and printer, so
                // neither the time nor the printer's model number is cut off.
                ViewThatFits(in: .horizontal) {
                    Text(entry.detail).lineLimit(1)
                    VStack(alignment: .leading, spacing: 0) {
                        Text(entry.what).lineLimit(typeSize.isAccessibilitySize ? 4 : 2)
                        Text(entry.when).lineLimit(typeSize.isAccessibilitySize ? 2 : 1)
                    }
                }
                .font(.footnote).foregroundStyle(.secondary)
                .accessibilityElement(children: .combine)
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
    }
}
