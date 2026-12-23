import SwiftUI

// What is below the page: the tools, or what belongs to the tool or the object in use.

/// A row of buttons that scrolls if it is wider than the screen.
struct EditStrip<Content: View>: View {
    @ViewBuilder var content: Content

    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) { HStack(spacing: 0) { content }.padding(.horizontal, 8).padding(.vertical, 4) }
            .scrollBounceBehavior(.basedOnSize, axes: .horizontal)
    }
}

/// A symbol over a word.
struct EditLabel: View {
    var title: String
    var symbol: String

    var body: some View {
        VStack(spacing: 4) {
            Image(systemName: symbol).font(.title3).frame(height: 26)
            Text(title).font(.caption).lineLimit(1)
        }
        .foregroundStyle(.primary)
        .frame(minWidth: 60, minHeight: 56)
        .padding(.horizontal, 6)
        .contentShape(Rectangle())
    }
}

struct EditButton: View {
    var title: String
    var symbol: String
    var action: () -> Void

    var body: some View { Button(action: action) { EditLabel(title: title, symbol: symbol) }.buttonStyle(.plain) }
}

/// Options under each other: no higher than [most], so that the page can still be seen.
struct EditOptions<Content: View>: View {
    var most: CGFloat
    @ViewBuilder var content: Content
    @State private var height: CGFloat = 0

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) { content }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 16)
                .padding(.vertical, 12)
                .background { GeometryReader { own in Color.clear.onChange(of: own.size.height, initial: true) { height = $1 } } }
        }
        .frame(height: min(height, most))
        .scrollBounceBehavior(.basedOnSize)
    }
}

/// An amount to set. [onHold] hears when the slider is taken, and when it is let go.
private struct EditAmount: View {
    var label: String
    var value: CGFloat
    var range: ClosedRange<CGFloat>
    var shown: String
    var onHold: (Bool) -> Void
    var onChange: (CGFloat) -> Void

    var body: some View {
        VStack(spacing: 2) {
            HStack {
                Text(label)
                Spacer()
                Text(shown).monospacedDigit().foregroundStyle(.secondary)
            }
            .font(.subheadline)
            .accessibilityHidden(true)
            Slider(value: Binding { min(range.upperBound, max(range.lowerBound, value)) } set: { onChange($0) }, in: range) { Text(label) } onEditingChanged: { onHold($0) }
                .accessibilityValue(shown)
        }
    }
}

private func percent(_ part: CGFloat) -> String { "\(Int((part * 100).rounded())) %" }

/// Said in the place of an amount when what is chosen has several.
private let several = "Different"

extension Array {
    /// What all of them have in common; nil if they differ.
    fileprivate func common<T: Hashable>(_ of: (Element) -> T) -> T? {
        let all = Set(map(of))
        return all.count == 1 ? all.first : nil
    }

    fileprivate func differ<T: Hashable>(_ of: (Element) -> T) -> Bool { Set(map(of)).count > 1 }
}

// MARK: - Objects

/// What can be done with what is chosen.
struct EditObjectStrip: View {
    @ObservedObject var model: EditModel

    var body: some View {
        let desk = model.desk, item = desk.one, pages = desk.sizes.count
        EditStrip {
            options(desk)
            if item?.look.drawing != nil { EditButton(title: "Erase", symbol: "eraser") { model.desk.erase() } }
            if desk.selected.count > 1 {
                Menu {
                    ForEach(EditSide.allCases, id: \.self) { side in Button { model.desk.align(side) } label: { Label(side.title, systemImage: side.symbol) } }
                } label: { EditLabel(title: "Align", symbol: "align.horizontal.left") }
            }
            EditButton(title: "Delete", symbol: "trash") { model.desk.delete() }
            EditButton(title: "Duplicate", symbol: "plus.square.on.square") { model.desk.duplicate() }
            if let item {
                if item.look.signed != nil { EditButton(title: "Export", symbol: "square.and.arrow.up") { model.export() } }
                if pages > 1, item.look.words != nil || item.look.signed != nil {
                    EditButton(title: "All pages", symbol: "doc.on.doc") {
                        model.desk.onAllPages()
                        model.said = pages == 2 ? "Added to the other page" : "Added to the other \(pages - 1) pages"
                    }
                }
                if desk.marks.canShift(item, up: true) { EditButton(title: "Forward", symbol: "square.2.layers.3d.top.filled") { model.desk.shift(up: true) } }
                if desk.marks.canShift(item, up: false) { EditButton(title: "Back", symbol: "square.2.layers.3d.bottom.filled") { model.desk.shift(up: false) } }
            }
        }
    }

    @ViewBuilder
    private func options(_ desk: EditDesk) -> some View {
        switch desk.alike.first?.look.kind {
        case .words:
            EditButton(title: "Properties", symbol: "slider.horizontal.3") { model.desk.openPanel(.options) }
            if desk.one != nil { EditButton(title: "Edit", symbol: "character.cursor.ibeam") { model.desk.openPanel(.type) } }
        case .date, .photo, .shape, .mark, .signed: EditButton(title: "Properties", symbol: "slider.horizontal.3") { model.desk.openPanel(.options) }
        case .drawing, .blur, .patch, nil: EmptyView()
        }
    }
}

/// How the chosen objects look, all of one kind. A slider that is let go, and every other choice, is one step to undo.
struct EditOptionsPanel: View {
    @ObservedObject var model: EditModel
    var most: CGFloat
    var onReplace: () -> Void
    var onCrop: () -> Void

    var body: some View {
        let items = model.desk.alike
        EditOptions(most: most) {
            switch items.first?.look.kind {
            case .words, .date: words(items.compactMap(\.look.words))
            case .photo: photo(items.compactMap(\.look.photo))
            case .shape: shape(items.compactMap(\.look.shape))
            case .mark: ColourLine(label: "Colour", palette: .form, colour: colour(items.common { $0.look.mark?.colour } ?? nil) { c in paint(\.mark, EditLook.mark) { $0.colour = c } }, key: "mark")
            case .signed: ColourLine(label: "Colour", palette: .form, colour: colour(items.common { $0.look.signed?.colour } ?? nil) { c in paint(\.signed, EditLook.signed) { $0.colour = c } }, key: "signature", solid: true)
            case .drawing, .blur, .patch, nil: EmptyView()
            }
        }
    }

    // MARK: Changing

    private func changed<T>(_ part: KeyPath<EditLook, T?>, _ whole: @escaping (T) -> EditLook, _ by: @escaping (inout T) -> Void) -> (EditLook) -> EditLook {
        { look in
            guard var own = look[keyPath: part] else { return look }
            by(&own)
            return whole(own)
        }
    }

    private func set<T>(_ part: KeyPath<EditLook, T?>, _ whole: @escaping (T) -> EditLook, _ by: @escaping (inout T) -> Void) { model.desk.set(changed(part, whole, by)) }
    private func paint<T>(_ part: KeyPath<EditLook, T?>, _ whole: @escaping (T) -> EditLook, _ by: @escaping (inout T) -> Void) { model.paint(changed(part, whole, by)) }
    /// While a slider is held.
    private func live<T>(_ part: KeyPath<EditLook, T?>, _ whole: @escaping (T) -> EditLook, _ by: @escaping (inout T) -> Void) { model.desk.change(changed(part, whole, by)) }
    /// A slider was taken or let go: what was done before is a step of its own.
    private func held(_ on: Bool) { model.desk.done() }

    private func colour(_ now: Argb?, _ set: @escaping (Argb) -> Void) -> Binding<Argb?> { Binding { now } set: { if let new = $0 { set(new) } } }

    // MARK: Pictures and shapes

    @ViewBuilder
    private func photo(_ all: [EditPhoto]) -> some View {
        let opacity = all.common(\.opacity)
        EditAmount(label: "Opacity", value: opacity ?? all[0].opacity, range: 0...1, shown: opacity.map(percent) ?? several, onHold: held) { v in live(\.photo, EditLook.photo) { $0.opacity = v } }
        Toggle("Transparent background", isOn: Binding { all.allSatisfy(\.clear) } set: { on in set(\.photo, EditLook.photo) { $0.clear = on } }).font(.subheadline)
        EditStrip {
            if all.count == 1 { EditButton(title: "Crop", symbol: "crop", action: onCrop) }
            EditButton(title: "Flip across", symbol: "arrow.left.and.right.righttriangle.left.righttriangle.right") { set(\.photo, EditLook.photo) { $0.flipX.toggle() } }
            EditButton(title: "Flip down", symbol: "arrow.up.and.down.righttriangle.up.righttriangle.down") { set(\.photo, EditLook.photo) { $0.flipY.toggle() } }
            if all.count == 1 { EditButton(title: "Replace", symbol: "photo.on.rectangle", action: onReplace) }
        }
        .padding(.horizontal, -16)
    }

    @ViewBuilder
    private func shape(_ all: [EditShape]) -> some View {
        let filled = all.filter(\.kind.isFilled), k = model.desk.size.enlarged, line = all.common(\.line)
        if !filled.isEmpty { ColourLine(label: "Fill", palette: .shape, colour: Binding { filled.common(\.fill) ?? nil } set: { c in paint(\.shape, EditLook.shape) { $0.fill = c } }, key: "fill", none: true, mixed: filled.differ(\.fill)) }
        EditAmount(label: "Border", value: (line ?? all[0].line) / k, range: 1...30, shown: line.map { "\(Int(($0 / k).rounded()))" } ?? several, onHold: held) { v in live(\.shape, EditLook.shape) { $0.line = v.rounded() * k } }
        ColourLine(label: "Border colour", palette: .shape, colour: Binding { all.common(\.edge) ?? nil } set: { c in paint(\.shape, EditLook.shape) { $0.edge = c } }, key: "border", none: true, mixed: all.differ(\.edge))
        Toggle("Keep proportions", isOn: Binding { all.allSatisfy(\.ratio) } set: { on in set(\.shape, EditLook.shape) { $0.ratio = on } }).font(.subheadline)
    }

    // MARK: Text and dates

    private func letters(_ words: inout EditWords, _ by: (inout EditLetters) -> Void) {
        words = words.changed {
            var new = $0
            by(&new)
            return new
        }
    }

    private func letters(_ by: @escaping (inout EditLetters) -> Void) { set(\.words, EditLook.words) { letters(&$0, by) } }

    @ViewBuilder
    private func words(_ all: [EditWords]) -> some View {
        let looks = all.flatMap { $0.looks() }, first = all[0], isDate = first.day != nil, k = model.desk.size.enlarged, size = looks.common(\.size)
        if let day = first.day {
            DatePicker("Date", selection: Binding { Self.date(day) } set: { new in set(\.words, EditLook.words) { $0 = $0.on(Self.day(new), $0.style) } }, displayedComponents: .date)
                .environment(\.timeZone, TimeZone(secondsFromGMT: 0)!)
            Picker("How it is written", selection: Binding { all.common(\.style) } set: { new in if let new { set(\.words, EditLook.words) { if let day = $0.day { $0 = $0.on(day, new) } } } }) {
                ForEach(EditDateStyle.allCases, id: \.self) { Text($0.title).tag(Optional($0)) }
            }
            .pickerStyle(.segmented)
        }
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(PageFont.allCases) { font in
                    let on = looks.allSatisfy { $0.font == font }
                    Button { letters { $0.font = font } } label: {
                        Text(font.title).font(Font(font.font(17) as CTFont)).padding(.horizontal, 14).frame(minHeight: 44)
                            .foregroundStyle(on ? Color.brand : .primary).background(on ? Color.brand.opacity(0.14) : Color(uiColor: .tertiarySystemFill), in: Capsule())
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(on ? .isSelected : [])
                }
            }
            .padding(.horizontal, 16)
        }
        .padding(.horizontal, -16)
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 4) {
                if looks.contains(where: { !$0.font.isHandwriting }) {
                    let bold = looks.allSatisfy(\.bold), italic = looks.allSatisfy(\.italic)
                    EditToggle(title: "Bold", symbol: "bold", on: bold) { letters { $0.bold = !bold } }
                    EditToggle(title: "Italic", symbol: "italic", on: italic) { letters { $0.italic = !italic } }
                }
                ForEach(EditAlign.allCases, id: \.self) { align in EditToggle(title: align.title, symbol: align.symbol, on: all.allSatisfy { $0.align == align }) { set(\.words, EditLook.words) { $0.align = align } } }
                if !isDate {
                    let list = all.allSatisfy { $0.isList() }
                    EditToggle(title: "List", symbol: "list.bullet", on: list) { set(\.words, EditLook.words) { $0 = $0.listed(!list).words } }
                }
            }
        }
        EditAmount(label: "Size", value: (size ?? first.letters.size) / k, range: 8...240, shown: size.map { "\(Int(($0 / k).rounded()))" } ?? several, onHold: held) { v in live(\.words, EditLook.words) { letters(&$0) { $0.size = v.rounded() * k } } }
        ColourLine(label: "Colour", palette: isDate ? .form : .text, colour: colour(looks.common(\.colour)) { c in paint(\.words, EditLook.words) { letters(&$0) { $0.colour = c } } }, key: isDate ? "date" : "text", mixed: looks.differ(\.colour))
        ColourLine(label: "Background", palette: .text, colour: Binding { all.common(\.back) ?? nil } set: { c in paint(\.words, EditLook.words) { $0.back = c } }, key: "background", none: true, mixed: all.differ(\.back))
    }

    /// Noon of a day counted from 1970, so that no time zone makes it another one.
    private static func date(_ day: Int) -> Date { Date(timeIntervalSince1970: (Double(day) + 0.5) * 86400) }
    private static func day(_ date: Date) -> Int { Int((date.timeIntervalSince1970 / 86400).rounded(.down)) }
}

/// A symbol that is on or off.
struct EditToggle: View {
    var title: String
    var symbol: String
    var on: Bool
    var action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: symbol).font(.body.weight(.semibold)).frame(width: 44, height: 44)
                .foregroundStyle(on ? Color.brand : .primary).background(on ? Color.brand.opacity(0.14) : .clear, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(title)
        .accessibilityAddTraits(on ? .isSelected : [])
    }
}

extension EditAlign {
    var title: String { self == .start ? "Align left" : self == .centre ? "Align centre" : "Align right" }
    var symbol: String { self == .start ? "text.alignleft" : self == .centre ? "text.aligncenter" : "text.alignright" }
}

// MARK: - Drawing and selecting

/// The pen of Mark up, Hide and Erase. [onHold]: a slider is held, and the page can show how thick the pen is.
struct EditSketchPanel: View {
    @ObservedObject var model: EditModel
    var most: CGFloat
    var onHold: (Bool) -> Void

    var body: some View {
        if let sketch = model.desk.sketch {
            let brush = sketch.brush, matches = sketch.covers && model.desk.autoColour
            EditOptions(most: most) {
                if sketch.target == nil {
                    if sketch.covers { Toggle("Match the page's colour", isOn: Binding { model.desk.autoColour } set: { model.desk.autoColour($0) }).font(.subheadline) }
                    ColourLine(label: "Colour", palette: sketch.covers ? .hide : .markUp, colour: Binding { matches ? nil : brush.colour } set: { if let c = $0 { model.desk.colour(c) } }, key: sketch.covers ? "hide" : "pen", solid: true)
                }
                EditAmount(label: "Size", value: brush.size, range: 5...100, shown: "\(Int(brush.size.rounded()))", onHold: onHold) { v in model.desk.brush { $0.size = v } }
                if sketch.target == nil, !sketch.covers { EditAmount(label: "Opacity", value: brush.opacity, range: 0.05...1, shown: percent(brush.opacity), onHold: onHold) { v in model.desk.brush { $0.opacity = v } } }
            }
        }
    }
}

/// Whether Select is for objects or for a part of the page, and what can be done with that.
struct EditSelectPanel: View {
    @ObservedObject var model: EditModel

    var body: some View {
        VStack(spacing: 4) {
            Picker("What to select", selection: Binding { model.desk.framing } set: { model.desk.frame($0) }) {
                Text("Objects").tag(false)
                Text("Area").tag(true)
            }
            .pickerStyle(.segmented)
            .padding(.horizontal, 16)
            .padding(.top, 12)
            if model.desk.part != nil {
                EditStrip {
                    EditButton(title: "Put on the page", symbol: "photo.badge.plus") { model.placePart() }
                    EditButton(title: "Save as PDF", symbol: "doc.badge.plus") { model.keepPart() }
                    EditButton(title: "Share picture", symbol: "square.and.arrow.up") { model.sharePart() }
                }
            }
        }
        .padding(.bottom, 8)
    }
}

/// What can be done with a text or a picture of the page itself.
struct EditPieceStrip: View {
    @ObservedObject var model: EditModel
    var piece: EditPiece

    var body: some View {
        EditStrip {
            EditButton(title: "Edit", symbol: "pencil") { model.editPiece() }
            if let text = piece.text {
                EditButton(title: "Copy", symbol: "doc.on.doc") {
                    UIPasteboard.general.string = text
                    model.said = "Copied"
                }
            }
            EditButton(title: "Delete", symbol: "trash") { model.deletePiece() }
        }
    }
}
