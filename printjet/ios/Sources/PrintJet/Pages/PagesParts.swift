import SwiftUI

// Pieces that the screens of the Pages tool share.

/// One thing that can be done with pages, in a row of such buttons.
struct PagesButton: View {
    var title: String
    var symbol: String
    var role: ButtonRole?
    var action: () -> Void

    init(_ title: String, _ symbol: String, role: ButtonRole? = nil, action: @escaping () -> Void) { (self.title, self.symbol, self.role, self.action) = (title, symbol, role, action) }

    var body: some View {
        // A tint, so that one that is off looks it.
        Button(role: role, action: action) { PagesLabel(title: title, symbol: symbol) }.tint(role == .destructive ? .red : .brand)
    }
}

/// What such a button says: whole, however large the text is, as the row scrolls.
struct PagesLabel: View {
    var title: String
    var symbol: String

    var body: some View { BarLabel(title: title, symbol: symbol).fixedSize(horizontal: true, vertical: false).frame(minWidth: 76) }
}

/// Buttons side by side, to scroll where they don't fit.
struct PagesRow<Buttons: View>: View {
    @ViewBuilder var buttons: Buttons

    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) { HStack(spacing: 4) { buttons }.padding(.horizontal, 12) }
            .scrollBounceBehavior(.basedOnSize, axes: .horizontal)
            .padding(.vertical, 4)
    }
}

/// Undo and Redo, for every screen that changes pages.
struct PagesUndo: View {
    @ObservedObject var model: PagesModel

    var body: some View {
        Button { model.undo() } label: { Image(systemName: "arrow.uturn.backward") }.accessibilityLabel("Undo").disabled(!model.canUndo)
        Button { model.redo() } label: { Image(systemName: "arrow.uturn.forward") }.accessibilityLabel("Redo").disabled(!model.canRedo)
    }
}

/// What was just done, with its button.
struct PagesNoticeBar: View {
    @ObservedObject var model: PagesModel

    var body: some View {
        ZStack {
            if let notice = model.notice {
                HStack(spacing: 12) {
                    Text(notice.text).font(.subheadline)
                    if let action = notice.action { Button(action) { notice.run() }.font(.subheadline.weight(.semibold)).frame(minHeight: 44) }
                }
                .padding(.horizontal, 18)
                .frame(minHeight: 44)
                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 22, style: .continuous))
                .shadow(color: .black.opacity(0.12), radius: 8, y: 2)
                .padding(12)
                .transition(.opacity)
                .id(notice.id)
            }
        }
        .animation(.default, value: model.notice?.id)
    }
}

/// The way to the pages beside the one that shows. [onNumber] lets another one be typed.
struct PagesSteps: View {
    /// From 0.
    var index: Int
    var count: Int
    var onNumber: (() -> Void)?
    var onPage: (Int) -> Void

    var body: some View {
        if count > 1 {
            HStack(spacing: 4) {
                step("Previous page", "chevron.backward", index - 1)
                if let onNumber {
                    Button(action: onNumber) { text.frame(minHeight: 44).contentShape(Rectangle()) }.accessibilityHint("Goes to a page by its number.")
                } else { text }
                step("Next page", "chevron.forward", index + 1)
            }
        }
    }

    private var text: some View { Text("Page \(index + 1) of \(count)").font(.subheadline.weight(.semibold)).monospacedDigit() }

    private func step(_ title: String, _ symbol: String, _ to: Int) -> some View {
        Button { onPage(to) } label: { Image(systemName: symbol).font(.body.weight(.medium)).frame(width: 44, height: 44).contentShape(Rectangle()) }
            .accessibilityLabel(title)
            .disabled(!(0..<count).contains(to))
    }
}

extension View {
    /// Asks [question], with one way on and one back.
    func asks(_ question: Binding<PagesQuestion?>, back: String = "Cancel") -> some View { modifier(PagesAsking(question: question, back: back)) }
}

private struct PagesAsking: ViewModifier {
    @Binding var question: PagesQuestion?
    var back: String
    /// Its words stay while the alert goes away.
    @State private var last: PagesQuestion?

    func body(content: Content) -> some View {
        let shown = question ?? last
        content
            .onChange(of: question?.id) { if let question { last = question } }
            .alert(shown?.title ?? "", isPresented: Binding(get: { question != nil }, set: { if !$0 { question = nil } })) {
                Button(shown?.action ?? "", role: shown?.isRed == true ? .destructive : nil) { shown?.run() }
                Button(back, role: .cancel) {}
            } message: { Text(shown?.message ?? "") }
    }
}
