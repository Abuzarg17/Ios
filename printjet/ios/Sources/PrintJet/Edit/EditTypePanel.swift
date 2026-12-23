import SwiftUI

/// The field for the text of an object, and how the letters look that are marked in it, or all; the page shows it as it is typed.
struct EditTypePanel: View {
    @ObservedObject var model: EditModel
    var item: EditItem
    /// What is marked in the field, or where the cursor is; counted in UTF-16.
    @State private var marked: Range<Int>
    @State private var choosing = false

    init(model: EditModel, item: EditItem) {
        self.model = model
        self.item = item
        let end = item.look.words?.count ?? 0
        _marked = State(initialValue: end..<end)
    }

    private var words: EditWords { item.look.words ?? EditWords() }
    /// Undo can have made the text shorter.
    private var range: Range<Int> { marked.clamped(to: 0..<words.count) }

    var body: some View {
        VStack(spacing: 4) {
            HStack(alignment: .top, spacing: 4) {
                EditField(text: words.text, marked: $marked) { new in model.desk.change { look in look.words.map { .words($0.retyped(new)) } ?? look } }
                    .background(Color(uiColor: .tertiarySystemFill), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                Button { choosing = true } label: { Image(systemName: "text.badge.plus").font(.title3).frame(width: 44, height: 44) }.accessibilityLabel("Saved texts")
            }
            .padding(.leading, 16)
            .padding(.trailing, 8)
            ScrollView(.horizontal, showsIndicators: false) { HStack(spacing: 4) { look }.padding(.horizontal, 12) }
        }
        .padding(.top, 10)
        .padding(.bottom, 4)
        .task {
            guard DemoMode.screen == "tool-edit-templates", (try? await Task.sleep(for: .seconds(1))) != nil else { return }
            choosing = true
        }
        .sheet(isPresented: $choosing) {
            EditTemplatesView { saved in
                choosing = false
                let (new, cursor) = words.with(saved, at: range)
                marked = cursor..<cursor
                model.desk.set { _ in .words(new) }
            }
            .presentationDetents([.medium, .large])
            .themedPresentation()
        }
    }

    // MARK: - How the letters look

    private func changed(_ by: @escaping (inout EditLetters) -> Void) -> (EditLook) -> EditLook {
        let range = range
        return { look in
            look.words.map {
                .words($0.changed(range) {
                    var new = $0
                    by(&new)
                    return new
                })
            } ?? look
        }
    }

    /// Each choice is a step of its own, and so is what was typed before it.
    private func set(_ by: @escaping (inout EditLetters) -> Void) { model.desk.set(changed(by)) }

    private func size(_ by: CGFloat) {
        let k = model.desk.size.enlarged
        set { $0.size = min(240, max(8, ($0.size / k + by).rounded())) * k }
    }

    @ViewBuilder
    private var look: some View {
        let looks = words.looks(range), bold = looks.allSatisfy(\.bold), italic = looks.allSatisfy(\.italic), list = !words.text.isEmpty && words.isList(range)
        let fonts = Set(looks.map(\.font)), colours = Set(looks.map(\.colour)), palette = Palette.text.colours
        EditToggle(title: "Bold", symbol: "bold", on: bold) { set { $0.bold = !bold } }
        EditToggle(title: "Italic", symbol: "italic", on: italic) { set { $0.italic = !italic } }
        EditToggle(title: "List", symbol: "list.bullet", on: list) {
            let (new, moved) = words.listed(!list, range)
            marked = moved(range.lowerBound)..<max(moved(range.lowerBound), moved(range.upperBound))
            model.desk.set { _ in .words(new) }
        }
        EditToggle(title: "Smaller letters", symbol: "textformat.size.smaller", on: false) { size(-2) }
        EditToggle(title: "Larger letters", symbol: "textformat.size.larger", on: false) { size(2) }
        Menu {
            Picker("Font", selection: Binding { fonts.count == 1 ? fonts.first : nil } set: { font in if let font { set { $0.font = font } } }) {
                ForEach(PageFont.allCases) { Text($0.title).tag(Optional($0)) }
            }
        } label: {
            HStack(spacing: 4) {
                Text(fonts.count == 1 ? fonts.first!.title : "Fonts").lineLimit(1)
                Image(systemName: "chevron.up.chevron.down").font(.caption2)
            }
            .font(.subheadline.weight(.semibold))
            .padding(.horizontal, 8)
            .frame(minHeight: 44)
        }
        .accessibilityLabel("Font")
        .accessibilityValue(fonts.count == 1 ? fonts.first!.title : "Different")
        ForEach(palette, id: \.colour) { one in
            let on = colours == [one.colour]
            Button { set { $0.colour = one.colour } } label: {
                Circle().fill(one.colour.color).overlay { Circle().strokeBorder(Color(uiColor: .separator), lineWidth: 1) }
                    .overlay { if on { Image(systemName: "checkmark").font(.footnote.weight(.bold)).foregroundStyle(one.colour.isLight ? Color.black : .white) } }
                    .frame(width: 28, height: 28).frame(width: 44, height: 44).contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(one.name)
            .accessibilityAddTraits(on ? .isSelected : [])
        }
        ColorPicker("Mix a colour", selection: Binding { (looks.first?.colour ?? .black).color } set: { new in model.paint(changed { $0.colour = Argb(UIColor(new)) }) }).labelsHidden().frame(width: 44, height: 44)
    }
}

/// The field itself. SwiftUI's own doesn't say what is marked in it before iOS 18.
private struct EditField: UIViewRepresentable {
    var text: String
    @Binding var marked: Range<Int>
    var onType: (String) -> Void

    func makeCoordinator() -> Typing { Typing(self) }

    func makeUIView(context: Context) -> UITextView {
        let view = Field()
        view.delegate = context.coordinator
        view.font = .preferredFont(forTextStyle: .body)
        view.adjustsFontForContentSizeCategory = true
        view.backgroundColor = .clear
        view.textContainerInset = UIEdgeInsets(top: 11, left: 8, bottom: 11, right: 8)
        view.accessibilityLabel = "Text"
        // Otherwise a long text would make it as wide as its longest line.
        view.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        return view
    }

    func updateUIView(_ view: UITextView, context: Context) {
        context.coordinator.field = self
        // What Undo, a saved text or a list has changed.
        if view.text != text { context.coordinator.show(text, marked, in: view) }
    }

    /// As high as its text, up to four lines.
    func sizeThatFits(_ proposal: ProposedViewSize, uiView: UITextView, context: Context) -> CGSize? {
        guard let width = proposal.width, width.isFinite else { return nil }
        let most = (uiView.font?.lineHeight ?? 20) * 4 + 22
        return CGSize(width: width, height: min(most, max(44, uiView.sizeThatFits(CGSize(width: width, height: .greatestFiniteMagnitude)).height)))
    }

    /// Opens the keyboard when it appears.
    private final class Field: UITextView {
        override func didMoveToWindow() {
            super.didMoveToWindow()
            if window != nil { becomeFirstResponder() }
        }
    }

    @MainActor
    final class Typing: NSObject, UITextViewDelegate {
        var field: EditField
        /// The text is being put in, not typed.
        private var isShowing = false

        init(_ field: EditField) { self.field = field }

        func show(_ text: String, _ marked: Range<Int>, in view: UITextView) {
            isShowing = true
            view.text = text
            let range = marked.clamped(to: 0..<text.utf16.count)
            view.selectedRange = NSRange(location: range.lowerBound, length: range.count)
            isShowing = false
        }

        func textViewDidChange(_ view: UITextView) {
            guard !isShowing else { return }
            // Not while a letter is still put together, as in Chinese.
            if view.markedTextRange == nil, let (text, cursor) = EditWords.nextInList(field.text, view.text, NSMaxRange(view.selectedRange)) { show(text, cursor..<cursor, in: view) }
            tell(view)
            field.onType(view.text)
        }

        func textViewDidChangeSelection(_ view: UITextView) { if !isShowing { tell(view) } }

        private func tell(_ view: UITextView) { if let range = Range(view.selectedRange), range != field.marked { field.marked = range } }
    }
}
