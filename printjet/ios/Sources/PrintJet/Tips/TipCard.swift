import SwiftUI

/// Which tips are open, kept on this iPhone.
@MainActor
final class TipKeeper: ObservableObject {
    private static let key = "closedTips"
    @Published private(set) var tips = HomeTips(closed: DemoMode.isOn ? [] : UserDefaults.standard.stringArray(forKey: key) ?? [])

    func close(_ tip: HomeTip) { change { $0.close(tip) } }
    func show(_ all: Bool) { change { $0.show(all) } }

    private func change(_ by: (inout HomeTips) -> Void) {
        by(&tips)
        if !DemoMode.isOn { UserDefaults.standard.set(tips.closed.sorted(), forKey: Self.key) }
    }
}

/// One of [tips] at a time, with a way to the next.
struct TipCard: View {
    var tips: [HomeTip]
    var onClose: (HomeTip) -> Void
    var onStart: (ToolAction) -> Void
    @State private var at = 0

    var body: some View {
        if !tips.isEmpty { card(tips[at % tips.count]) }
    }

    private func card(_ tip: HomeTip) -> some View {
        Card {
            HStack(spacing: 8) {
                HStack(spacing: 8) {
                    ForEach(Array(tip.steps.enumerated()), id: \.offset) { i, symbol in
                        if i > 0 { Image(systemName: "arrow.right").font(.footnote.weight(.semibold)).foregroundStyle(Color.brand) }
                        IconBadge(symbol: symbol, size: 44)
                    }
                }
                .accessibilityHidden(true)
                Spacer(minLength: 0)
                Button { withAnimation { onClose(tip) } } label: { Image(systemName: "xmark").font(.footnote.weight(.bold)).foregroundStyle(.secondary).frame(width: 44, height: 44).contentShape(Rectangle()) }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Close tip")
            }
            .padding(.leading, 16)
            .padding(.trailing, 4)
            .padding(.vertical, 10)
            .background(Color.brand.opacity(0.08))
            VStack(alignment: .leading, spacing: 4) {
                Text(tip.title).font(.headline)
                // Room for three lines, so that the list below doesn't jump from tip to tip.
                Text(tip.text).font(.subheadline).foregroundStyle(.secondary).lineLimit(3...)
                ViewThatFits(in: .horizontal) {
                    HStack { buttons(tip) }
                    VStack(alignment: .leading) { buttons(tip) }
                }
                .padding(.top, 6)
            }
            .padding(16)
        }
        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
    }

    @ViewBuilder
    private func buttons(_ tip: HomeTip) -> some View {
        Button { onStart(tip.action) } label: { Text(tip.action.title).frame(minHeight: 30) }.buttonStyle(.bordered).buttonBorderShape(.capsule)
        Spacer(minLength: 0)
        if tips.count > 1 { Button { withAnimation { at = HomeTips.next(at % tips.count, of: tips.count) } } label: { Text("Next tip").font(.subheadline.weight(.semibold)).frame(minHeight: 44).contentShape(Rectangle()) } }
    }
}

/// A line that helps the first time on a screen, until it is closed; then never again. [key] is its name in the preferences.
struct HintLine: View {
    var text: String
    @AppStorage private var open: Bool

    init(_ key: String, _ text: String) {
        self.text = text
        _open = AppStorage(wrappedValue: true, key)
    }

    var body: some View {
        if open {
            Card {
                HStack(alignment: .top, spacing: 12) {
                    Image(systemName: "info.circle").foregroundStyle(Color.brand).accessibilityHidden(true)
                    VStack(alignment: .leading, spacing: 0) {
                        Text(text).font(.subheadline).fixedSize(horizontal: false, vertical: true)
                        Button { withAnimation { open = false } } label: { Text("Close").font(.subheadline.weight(.semibold)).frame(minWidth: 44, minHeight: 44, alignment: .leading).contentShape(Rectangle()) }
                            .accessibilityLabel("Close hint")
                    }
                }
                .padding(.horizontal, 14)
                .padding(.top, 14)
            }
        }
    }
}
