import SwiftUI

/// The page that is worked on, with its objects. What stays still while a finger moves is drawn apart from what doesn't.
struct EditPage: View {
    @ObservedObject var model: EditModel
    @ObservedObject var zoom: Zoom
    /// Shows how thick the pen is.
    var dot: Bool

    /// Room for the handles of what lies at the page's edge.
    private static let margin: CGFloat = 16

    private var desk: EditDesk { model.desk }
    private var here: [EditItem] { desk.marks.on(desk.page) }
    /// The text that is being typed.
    private var typing: EditItem? { desk.panel == .type ? desk.one : nil }

    var body: some View {
        ZStack {
            if let paper = model.paper, paper.page == desk.page { sheet(paper.picture) } else { ProgressView().accessibilityLabel("Page \(desk.page + 1) is opening") }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .task(id: drawn) { await model.draw() }
        .task(id: model.looks) { await model.load() }
        .task(id: read) { await model.look() }
        .onChange(of: desk.page) { zoom.reset() }
        // The keyboard takes room, and the text grows.
        .onChange(of: zoom.place.frame) { see() }
        .onChange(of: typing?.bounds) { see() }
        .sensoryFeedback(.alignment, trigger: guides) { old, new in new != [nil, nil] && old != new }
    }

    // One by one, with their types: together they are too much for the compiler.
    /// The page and what is taken out of it.
    private var drawn: [Int: Set<EditPlace>] { [desk.page: desk.marks.gone[desk.page] ?? []] }
    /// The page whose own text is looked for.
    private var read: Int? { desk.tool == .pageText ? desk.page : nil }
    private var guides: [CGFloat?] { [model.drag?.guides?.across, model.drag?.guides?.down] }
    /// A pen that rests before it draws opens nothing.
    private var press: ((CGPoint) -> Void)? { desk.tool == nil && desk.sketch == nil ? { model.press($0) } : nil }

    private func sheet(_ picture: UIImage) -> some View {
        let grip = ZoomGrip(takes: { model.takes($0) }, moves: { finger, _ in model.moves(finger) }, ends: { model.ends() })
        return ZoomPicture(
            picture: picture, label: "Page \(desk.page + 1)", zoom: zoom, size: desk.size, margin: Self.margin,
            grip: grip, onTap: { model.tap($0) }, onLongPress: press, onTapBeside: { model.desk.leave() }
        ) { over(picture) }
    }

    private func see() { if let typing { zoom.show(typing.bounds) } }

    @ViewBuilder
    private func over(_ paper: UIImage) -> some View {
        let stroke = model.drag?.stroke, place = zoom.place
        EditObjects(items: here.map { desk.rubbed($0, stroke) }, size: desk.size, place: place, paper: paper, loaded: model.loaded, art: model.art).equatable()
        if let sketch = desk.sketch, sketch.target == nil {
            EditLines(strokes: sketch.on(desk.page), size: desk.size, place: place).equatable()
            if let stroke { EditLines(strokes: [stroke], size: desk.size, place: place) }
        }
        Canvas { c, frame in marks(&c, frame) }.accessibilityHidden(true)
        ForEach(model.pieces ?? [], id: \.self) { piece in
            let box = piece.box.bounds
            Color.clear.frame(width: max(1, box.width * place.scale), height: max(1, box.height * place.scale)).position(place.toScreen(CGPoint(x: box.midX, y: box.midY)))
                .accessibilityElement()
                .accessibilityLabel(piece.text.map { "On the page: \($0)" } ?? "Picture on the page")
                .accessibilityAddTraits(piece == model.piece ? [.isButton, .isSelected] : .isButton)
                .accessibilityAction { model.choose(piece) }
        }
        ForEach(here) { EditUnseen(item: $0, isChosen: desk.selected.contains($0.id), model: model, place: place) }
        if desk.placing != nil {
            let box = place.box
            Color.clear.frame(width: box.width, height: box.height).position(x: box.midX, y: box.midY)
                .accessibilityElement().accessibilityLabel("Page \(desk.page + 1)").accessibilityAddTraits(.isButton).accessibilityHint("Puts it in the middle of the page")
                .accessibilityAction { model.desk.put(CGPoint(x: desk.size.width / 2, y: desk.size.height / 2)) }
        }
    }

    // MARK: - Frames and handles

    private func marks(_ c: inout GraphicsContext, _ frame: CGSize) {
        let place = zoom.place
        for piece in model.pieces ?? [] {
            let box = Path(points: piece.box.corners.map(place.toScreen)), isChosen = piece == model.piece
            if isChosen { c.fill(box, with: .color(.brand.opacity(0.2))) }
            c.stroke(box, with: .color(.brand), lineWidth: isChosen ? 2 : 1)
        }
        if let r = model.drag?.area ?? desk.part {
            let on = Path(CGRect.around([place.toScreen(r.origin), place.toScreen(CGPoint(x: r.maxX, y: r.maxY))]))
            c.fill(on, with: .color(.brand.opacity(0.15)))
            if model.drag?.area != nil { c.stroke(on, with: .color(.brand), lineWidth: 1.5) }
        }
        if let x = model.drag?.guides?.across { line(c, place.toScreen(CGPoint(x: x, y: 0)).x, 0, 0, frame.height) }
        if let y = model.drag?.guides?.down { line(c, 0, place.toScreen(CGPoint(x: 0, y: y)).y, frame.width, 0) }
        let chosen = desk.chosen.filter { $0.page == desk.page }
        for item in chosen.isEmpty && model.drag?.area == nil ? desk.partFrame.map({ [$0] }) ?? [] : chosen {
            c.stroke(Path(points: item.frame(place)), with: .color(.brand), lineWidth: chosen.count > 1 ? 1 : 1.5)
        }
        if chosen.count > 1 { c.stroke(Path(chosen.around(place)), with: .color(.brand), lineWidth: 1.5) }
        if model.drag?.area == nil { for handle in desk.handles(place) { draw(handle, c) } }
        if dot, let sketch = desk.sketch {
            let r = sketch.brush.size * desk.size.unit * place.scale / 2, circle = Path(ellipseIn: CGRect(x: frame.width / 2 - r, y: frame.height / 2 - r, width: 2 * r, height: 2 * r))
            c.fill(circle, with: .color(sketch.target != nil ? .white : sketch.brush.colour.color.opacity(sketch.covers ? 1 : sketch.brush.opacity)))
            c.stroke(circle, with: .color(.gray), lineWidth: 1)
        }
    }

    private func line(_ c: GraphicsContext, _ x: CGFloat, _ y: CGFloat, _ w: CGFloat, _ h: CGFloat) {
        c.stroke(Path { p in
            p.move(to: CGPoint(x: x, y: y))
            p.addLine(to: CGPoint(x: x + w, y: y + h))
        }, with: .color(.brand), lineWidth: 1)
    }

    private func draw(_ handle: EditHandle, _ c: GraphicsContext) {
        func circle(_ r: CGFloat) -> Path { Path(ellipseIn: CGRect(x: handle.at.x - r, y: handle.at.y - r, width: 2 * r, height: 2 * r)) }
        if handle.hold == nil {
            c.fill(circle(12), with: .color(.brand))
            c.draw(Text(Image(systemName: "arrow.clockwise")).font(.system(size: 13, weight: .bold)).foregroundColor(.white), at: handle.at)
        } else {
            c.fill(circle(7), with: .color(.white))
            c.stroke(circle(7), with: .color(.brand), lineWidth: 2)
        }
    }
}

extension Path {
    fileprivate init(points: [CGPoint]) {
        self.init()
        addLines(points)
        closeSubpath()
    }
}

extension GraphicsContext {
    /// Draws in the page's points, and only on the page.
    fileprivate func onPage(_ size: CGSize, _ place: ZoomPlace, _ draw: (CGContext) -> Void) {
        withCGContext { cg in
            cg.translateBy(x: place.corner.x, y: place.corner.y)
            cg.scaleBy(x: place.scale, y: place.scale)
            cg.clip(to: CGRect(origin: .zero, size: size))
            draw(cg)
        }
    }
}

/// The objects of a page.
private struct EditObjects: View, Equatable {
    var items: [EditItem]
    var size: CGSize
    var place: ZoomPlace
    var paper: UIImage
    var loaded: Int
    var art: EditArt

    static func == (a: EditObjects, b: EditObjects) -> Bool { a.items == b.items && a.size == b.size && a.place == b.place && a.paper === b.paper && a.loaded == b.loaded && a.art === b.art }

    var body: some View { Canvas { c, _ in c.onPage(size, place) { art.draw(items, size, paper, in: $0) } }.accessibilityHidden(true) }
}

/// Lines that are still being drawn.
private struct EditLines: View, Equatable {
    var strokes: [EditStroke]
    var size: CGSize
    var place: ZoomPlace

    var body: some View { Canvas { c, _ in c.onPage(size, place) { EditArt.strokes(strokes, in: $0) } }.accessibilityHidden(true) }
}

/// An object for VoiceOver: found, chosen, moved, sized and turned without seeing it.
private struct EditUnseen: View {
    var item: EditItem
    var isChosen: Bool
    var model: EditModel
    var place: ZoomPlace

    var body: some View {
        let box = item.bounds, at = place.toScreen(CGPoint(x: box.midX, y: box.midY))
        Color.clear.frame(width: max(1, box.width * place.scale), height: max(1, box.height * place.scale)).position(at)
            .accessibilityElement()
            .accessibilityLabel(item.spoken)
            .accessibilityAddTraits(isChosen ? [.isButton, .isSelected] : .isButton)
            .accessibilityAction { if model.desk.tool == nil, model.desk.sketch == nil { model.desk.select([item.id]) } }
            .accessibilityActions {
                Button("Move left") { move(-1, 0) }
                Button("Move right") { move(1, 0) }
                Button("Move up") { move(0, -1) }
                Button("Move down") { move(0, 1) }
                Button("Make larger") { size(1.2) }
                Button("Make smaller") { size(1 / 1.2) }
                if item.turns { Button("Turn right") { step { $0.edit([item.id]) { $0.turnedTo($0.angle + 15) } } } }
            }
    }

    private func step(_ by: (inout EditDesk) -> Void) {
        guard !model.job.isBusy else { return }
        by(&model.desk)
        model.desk.done()
    }

    private func move(_ x: CGFloat, _ y: CGFloat) { step { $0.move([item], CGPoint(x: x * 10, y: y * 10)) } }
    private func size(_ by: CGFloat) { step { $0.size([item], by, about: item.middle) } }
}

extension EditItem {
    /// What it is called when it is read out.
    var spoken: String {
        switch look {
        case .words(let w): (w.day == nil ? "Text: " : "Date: ") + w.text
        case .photo: "Picture"
        case .drawing(let d): d.covers ? "Cover" : "Drawing"
        case .shape(let s): s.kind.title
        case .mark(let m): m.kind.title
        case .signed: "Signature"
        case .patch: "Cover"
        case .blur: "Blurred area"
        }
    }
}
