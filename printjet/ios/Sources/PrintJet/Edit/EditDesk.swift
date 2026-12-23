import Foundation

/// The tools of Edit PDF, in their order on the screen.
enum EditTool: CaseIterable {
    case text, image, select, forms, hide, markUp, blur, shapes, pageText

    var title: String {
        switch self {
        case .text: "Text"
        case .image: "Image"
        case .select: "Select"
        case .forms: "Forms"
        case .hide: "Hide"
        case .markUp: "Mark up"
        case .blur: "Blur"
        case .shapes: "Shapes"
        case .pageText: "Edit text"
        }
    }

    var symbol: String {
        switch self {
        case .text: "textformat"
        case .image: "photo"
        case .select: "rectangle.dashed"
        case .forms: "checkmark.square"
        case .hide: "paintbrush"
        case .markUp: "highlighter"
        case .blur: "drop.halffull"
        case .shapes: "square.on.circle"
        case .pageText: "character.cursor.ibeam"
        }
    }
}

/// What is open for the chosen object: the field for its text, or its options.
enum EditPanel { case type, options }

/// Drawing with the finger until Done. With a [target], a drawing on the page is rubbed out.
struct EditSketch: Equatable {
    struct Line: Equatable {
        var page: Int
        var stroke: EditStroke
    }

    var brush: EditBrush
    var covers: Bool
    var target: Int?
    var lines: [Line] = []
    var undone: [Line] = []

    func on(_ page: Int) -> [EditStroke] { lines.filter { $0.page == page }.map(\.stroke) }
}

/// What only UIKit can tell about objects; the checks have their own.
struct EditRuler {
    /// The box for a text: so wide or, without a width, as wide as it is but at most [most].
    var box: (_ words: EditWords, _ width: CGFloat?, _ most: CGFloat) -> CGSize
    /// How long the lines are if none is broken.
    var wide: (EditWords) -> CGFloat
    /// Something is left of a drawing that was rubbed out.
    var shows: (EditDrawing) -> Bool

    /// Free on every side of a text in its box.
    static let pad: CGFloat = 2
}

/**
 All that happens in Edit PDF but for reading, drawing and saving: the objects, the tool in use,
 what is chosen, and the steps to undo. Every change of the document goes through here.
 */
struct EditDesk {
    private(set) var marks = EditMarks()
    private var past: [EditMarks] = []
    private var next: [EditMarks] = []
    /// As it was before the change that is going on: a finger that moves, a text being typed.
    private var before: EditMarks?
    /// What was last saved.
    private var saved = EditMarks()

    private(set) var page = 0
    /// The pages as they are shown, in points.
    private(set) var sizes: [CGSize] = []
    private var lastId = 0

    private(set) var tool: EditTool?
    /// What a tap puts on the page.
    private(set) var placing: EditLook?
    private(set) var selected: Set<Int> = []
    private(set) var panel: EditPanel?
    private(set) var sketch: EditSketch?
    /// Hide takes the page's own colour; so it is each time the tool is opened.
    private(set) var autoColour = true
    /// Select frames a part of the page, not objects.
    private(set) var framing = false
    /// That part.
    private(set) var part: CGRect?
    /// The page's own text or picture that was opened: left as it was, nothing has changed. Nil once there is a step to undo.
    private var opened: EditItem?
    /// A text that was just put down: until something is typed, its middle is where the finger was.
    private var fresh: Int?

    var prefs = EditPrefs()
    private let ruler: EditRuler
    private static let steps = 100

    init(_ ruler: EditRuler, sizes: [CGSize] = [], items: [EditItem] = [], page: Int = 0, prefs: EditPrefs = EditPrefs()) {
        (self.ruler, self.sizes, self.prefs) = (ruler, sizes, prefs)
        self.page = min(max(0, page), max(0, sizes.count - 1))
        for item in items {
            lastId += 1
            var own = item
            own.id = lastId
            marks.items.append(own)
        }
        lastId = max(lastId, items.compactMap(\.set).max() ?? 0)
        saved = marks
    }

    var unsaved: Bool { marks != saved || sketch?.lines.isEmpty == false }
    var one: EditItem? { selected.count == 1 ? marks[selected.first] : nil }
    var chosen: [EditItem] { marks.items.filter { selected.contains($0.id) } }
    /// What is chosen, if all of it is of one kind: its options are changed together.
    var alike: [EditItem] {
        let all = chosen
        return Set(all.map(\.look.kind)).count == 1 ? all : []
    }

    func size(_ page: Int) -> CGSize { sizes.indices.contains(page) ? sizes[page] : CGSize(width: 595, height: 842) }
    var size: CGSize { size(page) }

    private mutating func id() -> Int {
        lastId += 1
        return lastId
    }

    /// No tool, nothing chosen.
    private mutating func rest() {
        (tool, placing, sketch, panel, opened, part) = (nil, nil, nil, nil, nil, nil)
        selected = []
        framing = false
    }

    // MARK: - Steps

    private var isChanging: Bool { before != nil && before != marks }
    var canUndo: Bool { sketch.map { !$0.lines.isEmpty } ?? (!past.isEmpty || isChanging) }
    var canRedo: Bool { sketch.map { !$0.undone.isEmpty } ?? (!next.isEmpty && before == nil) }

    mutating func undo() {
        if var s = sketch {
            guard let last = s.lines.popLast() else { return }
            s.undone.append(last)
            sketch = s
            page = last.page
            return
        }
        let steps = past, open = isChanging, (chosen, was) = (selected, panel)
        finish()
        // An empty text that has just gone was all there was to undo.
        if open && past == steps { return }
        guard let last = past.popLast() else { return }
        next.append(marks)
        show(last, chosen, was)
    }

    mutating func redo() {
        if var s = sketch {
            guard let last = s.undone.popLast() else { return }
            s.lines.append(last)
            sketch = s
            page = last.page
            return
        }
        let (chosen, was) = (selected, panel)
        finish()
        guard let last = next.popLast() else { return }
        past.append(marks)
        show(last, chosen, was)
    }

    /// Goes to the page where something changes, so that it can be seen. If all that was [chosen] is still there, [open] stays open for it.
    private mutating func show(_ new: EditMarks, _ chosen: Set<Int>, _ open: EditPanel?) {
        let old = marks
        marks = new
        selected = chosen.filter { new[$0] != nil }
        let were = Set(old.items), are = Set(new.items)
        let changed = (new.items.filter { !were.contains($0) } + old.items.filter { !are.contains($0) }).map(\.page) + Set(new.gone.keys).union(old.gone.keys).filter { new.gone[$0] != old.gone[$0] }.sorted()
        if let first = changed.first, !changed.contains(page) { turn(to: first) }
        if !selected.isEmpty && selected == chosen { panel = open }
    }

    /// Changes objects as part of a step that [done] ends.
    mutating func edit(_ ids: Set<Int>, _ by: (EditItem) -> EditItem) {
        if before == nil { before = marks }
        marks.change(ids, by)
    }

    /// What has changed since the last step can now be undone.
    mutating func done() {
        // A text without letters, or the page's own as it was: a step only with what is still to come.
        if panel != nil, let one, one == opened || one.look.words?.isBlank == true { return }
        guard let old = before else { return }
        before = nil
        guard old != marks else { return }
        past = (past + [old]).suffix(Self.steps)
        next = []
        opened = nil
    }

    private mutating func step(_ new: EditMarks) {
        done()
        before = marks
        marks = new
        done()
    }

    private mutating func add(_ items: [EditItem]) {
        var new = marks
        new.items += items
        step(new)
    }

    // MARK: - Pages and tools

    mutating func turn(to: Int) {
        guard to != page, sizes.indices.contains(to) else { return }
        // The rubber is for a drawing on this page.
        if sketch?.target != nil { stop() }
        finish()
        part = nil
        selected = []
        page = to
    }

    mutating func choose(_ tool: EditTool) {
        stop()
        self.tool = tool
        switch tool {
        case .text: placing = .words(prefs.text)
        case .markUp: sketch = EditSketch(brush: prefs.pen, covers: false)
        case .hide:
            autoColour = true
            sketch = EditSketch(brush: prefs.cover, covers: true)
        default: break
        }
    }

    /// The next tap puts it on the page.
    mutating func place(_ look: EditLook, with tool: EditTool) {
        stop()
        self.tool = tool
        placing = look
    }

    /// Select chooses objects, or [of] the page a part.
    mutating func frame(_ of: Bool) {
        framing = of
        part = nil
    }

    /// Frames [area] of the page, as far as it is on it; false if that is nothing.
    @discardableResult
    mutating func frame(_ area: CGRect) -> Bool {
        let r = area.intersection(CGRect(origin: .zero, size: size))
        // A little less: a frame that was pulled as small as it gets is still one.
        part = !r.isNull && min(r.width, r.height) > EditItem.least - 0.1 ? r : nil
        return part != nil
    }

    /// Puts the tool away; what was drawn stays.
    mutating func stop() {
        finishSketch()
        finish()
        rest()
    }

    // MARK: - Objects

    mutating func select(_ ids: Set<Int>) {
        finish()
        // With what was only opened, the paper under it has gone.
        selected = ids.filter { marks[$0] != nil }
    }

    /// Nothing is chosen any more, unless a tool is in use.
    mutating func leave() { if tool == nil, sketch == nil { select([]) } }

    /// Chooses [item] and opens what it is most often chosen for.
    mutating func open(_ item: EditItem) {
        select([item.id])
        guard let kind = one?.look.kind else { return }
        panel = kind == .words ? .type : [.drawing, .patch, .blur].contains(kind) ? nil : .options
    }

    /// Chooses what the frame [area] touches; false if that is nothing.
    mutating func select(in area: CGRect) -> Bool {
        let found = marks.on(page).filter { $0.bounds.overlaps(area) }.map(\.id)
        if !found.isEmpty {
            stop()
            selected = Set(found)
        }
        return !found.isEmpty
    }

    mutating func openPanel(_ to: EditPanel) { panel = to }

    /// Puts what is being placed on the page, its middle at [at].
    mutating func put(_ at: CGPoint) {
        let size = size
        guard let look = placing?.enlarged(size.enlarged) else { return }
        var item = EditItem(id: id(), page: page, x: at.x, y: at.y, w: 0, h: 0, look: look)
        /// As large as fits in a part of the page that is the same on every page.
        func fit(_ ratio: CGFloat) {
            let k = size.shorter / 360 * 1.3
            item.w = min(98 * k, 34 * k * ratio)
            item.h = item.w / ratio
        }
        switch look {
        case .words(let w): (item.w, item.h) = box(w, nil, size.width)
        case .mark:
            item.w = max(size.shorter * 0.04, 16)
            item.h = item.w
        case .signed(let s):
            item.w = size.width * 0.35
            item.h = item.w * s.height / s.width
        case .photo(let p): fit(p.width / p.height)
        case .shape(let s): fit(s.kind.ratio)
        default: break
        }
        item = item.movedIn(size)
        if look.kind == .words {
            // One step with what is typed; none at all if that is nothing.
            done()
            before = marks
            marks.items.append(item)
            (tool, placing) = (nil, nil)
            selected = [item.id]
            fresh = item.id
            panel = .type
            return
        }
        add([item])
        // A form has many boxes to tick.
        if look.kind == .mark { return }
        (tool, placing) = (nil, nil)
        selected = [item.id]
    }

    mutating func blur(_ area: CGRect) {
        let r = area.intersection(CGRect(origin: .zero, size: size))
        guard !r.isNull, min(r.width, r.height) >= EditItem.least else { return }
        let item = EditItem(id: id(), page: page, x: r.midX, y: r.midY, w: r.width, h: r.height, look: .blur)
        add([item])
        tool = nil
        selected = [item.id]
    }

    /// Changes how what is chosen looks; text keeps the corner where it begins.
    mutating func change(_ by: (EditLook) -> EditLook) {
        let new = Dictionary(uniqueKeysWithValues: alike.map { ($0.id, with(by($0.look), in: $0)) })
        edit(Set(new.keys)) { new[$0.id] ?? $0 }
        if one?.look.words?.text.isEmpty == false { fresh = nil }
    }

    /// The same as a step of its own.
    mutating func set(_ by: (EditLook) -> EditLook) {
        done()
        change(by)
        done()
    }

    private func with(_ look: EditLook, in item: EditItem) -> EditItem {
        if let words = look.words { return fit(item, words, new: item.id == fresh) }
        var new = item
        new.look = look
        return new
    }

    /// Stands in the box, faintly, until something is typed.
    static let hint = "Add text"

    private func box(_ words: EditWords, _ width: CGFloat?, _ most: CGFloat) -> (CGFloat, CGFloat) {
        var words = words
        if words.text.isEmpty { (words.text, words.spans) = (Self.hint, []) }
        let size = ruler.box(words, width, most)
        return (size.width, size.height)
    }

    /**
     [item] with [words] in it: the box gets the size they need, and the upper corner where they
     begin stays where it was (its middle, if it is [new]), but it isn't pushed off the page.
     */
    private func fit(_ item: EditItem, _ words: EditWords, new: Bool = false) -> EditItem {
        let page = size(item.page)
        var grown = item
        grown.look = .words(words)
        (grown.w, grown.h) = box(words, words.fixed ? item.w : nil, page.width)
        if new { return grown.movedIn(page) }
        grown.middle = item.outside(CGPoint(x: (grown.w - item.w) / 2 * (words.text.runsLeft ? -1 : 1), y: (grown.h - item.h) / 2))
        return (item.angle == 0 && item.bounds.maxX <= page.width ? grown.movedIn(page) : grown).moved(.zero, page)
    }

    /// With the box that its letters need, around the same middle.
    private func boxed(_ item: EditItem) -> EditItem {
        guard let words = item.look.words else { return item }
        var new = item
        (new.w, new.h) = box(words, words.fixed ? item.w : nil, size(item.page).width)
        return new
    }

    /// Pulls [item] (as it was when the finger came down) at one of its handles.
    mutating func pull(_ item: EditItem, _ hold: EditHold, _ by: CGPoint) {
        var pulled = item.pulled(hold, by, size(item.page))
        if var words = item.look.words {
            words.fixed = true
            pulled = fit(pulled, words)
        }
        edit([item.id]) { _ in pulled }
    }

    /// Moves [items] (as they were) together; the middle of each stays on the page.
    mutating func move(_ items: [EditItem], _ by: CGPoint) {
        guard !items.isEmpty else { return }
        let size = size, x = items.map(\.x), y = items.map(\.y)
        let way = CGPoint(x: min(max(by.x, -x.min()!), max(-x.min()!, size.width - x.max()!)), y: min(max(by.y, -y.min()!), max(-y.min()!, size.height - y.max()!)))
        put(items.map { $0.moved(way, size) })
    }

    /// Makes [items] (as they were) [by] times as large together; [about] stays where it is.
    mutating func size(_ items: [EditItem], _ by: CGFloat, about: CGPoint) { put(items.sized(by, about: about, size).map { boxed($0).moved(.zero, size) }) }

    /// Turns [items] (as they were) together around the middle of their frame.
    mutating func turn(_ items: [EditItem], _ by: CGFloat) { put(items.turned(by, about: items.frame.centre).map { $0.moved(.zero, size) }) }

    private mutating func put(_ new: [EditItem]) {
        let now = Dictionary(uniqueKeysWithValues: new.map { ($0.id, $0) })
        edit(Set(now.keys)) { now[$0.id] ?? $0 }
    }

    mutating func delete() {
        let ids = selected
        (panel, opened) = (nil, nil)
        selected = []
        step(marks.without(ids))
    }

    mutating func duplicate() {
        finish()
        let copies = chosen.map { old in
            var new = old
            (new.id, new.set) = (id(), nil)
            return new.moved(CGPoint(x: old.h * 0.15, y: old.h * 0.15), size(old.page))
        }
        add(copies)
        selected = Set(copies.map(\.id))
    }

    /// A copy on every other page, at the same place for its size and as large for it; earlier copies go.
    mutating func onAllPages() {
        guard let item = one else { return }
        let from = size(item.page), set = item.set ?? id()
        let copies = sizes.indices.filter { $0 != item.page }.map { n -> EditItem in
            let to = sizes[n]
            var copy = item
            (copy.id, copy.page, copy.set) = (id(), n, set)
            (copy.x, copy.y) = (item.x * to.width / from.width, item.y * to.height / from.height)
            if let look = item.look.words {
                let k = to.enlarged / from.enlarged
                copy.w *= k
                copy.look = .words(look.scaled(k))
                copy = boxed(copy)
                // A line that was as wide as a page must not run off a smaller one.
                let all = look.fixed ? copy.w : ruler.wide(look.scaled(k)) + 1 + 2 * EditRuler.pad
                if all > to.width {
                    copy.w *= to.width / all
                    copy.look = .words(look.scaled(k * to.width / all * 0.98))
                    copy = boxed(copy)
                }
            } else if item.look.kind == .signed {
                let k = min(to.width / from.width, to.height / from.height)
                (copy.w, copy.h) = (item.w * k, item.h * k)
            }
            return copy.movedIn(to)
        }
        var new = marks
        new.items.removeAll { $0.set == set && $0.id != item.id && $0.page != item.page }
        new.change([item.id]) {
            var known = $0
            known.set = set
            return known
        }
        new.items += copies
        step(new)
    }

    mutating func shift(up: Bool) { if let one { step(marks.shift(one, up: up)) } }

    mutating func align(_ side: EditSide) {
        let new = Dictionary(uniqueKeysWithValues: chosen.aligned(side).map { ($0.id, $0.moved(.zero, size($0.page))) })
        var all = marks
        all.change(Set(new.keys)) { new[$0.id] ?? $0 }
        step(all)
    }

    /// Closes the panel. Text that is left empty goes; the page's own text or picture that wasn't changed is the page's again.
    mutating func finish() {
        if panel != nil, let item = alike.first {
            if opened != nil, item == opened {
                if let before { marks = before }
                selected = []
            } else if item.look.words?.isBlank == true {
                marks = marks.without([item.id])
                selected = []
            } else { prefs.remember(item.look.enlarged(1 / size(item.page).enlarged)) }
        }
        (opened, panel) = (nil, nil)
        done()
    }

    // MARK: - Drawing

    mutating func brush(_ by: (inout EditBrush) -> Void) {
        guard var s = sketch else { return }
        by(&s.brush)
        sketch = s
        if s.target != nil { prefs.rubber = s.brush.size } else if s.covers { prefs.cover = s.brush } else { prefs.pen = s.brush }
    }

    /// A colour chosen by hand ends the automatic one; ending that chooses white.
    mutating func autoColour(_ on: Bool) {
        autoColour = on
        if !on { brush { $0.colour = .white } }
    }

    mutating func colour(_ c: Argb) {
        if sketch?.covers == true { autoColour = false }
        brush { $0.colour = c }
    }

    /// The stroke that starts at [at]; [paper] is the page's colour there.
    func stroke(_ at: CGPoint, paper: Argb?) -> EditStroke? {
        guard let s = sketch else { return nil }
        let colour = s.target == nil && s.covers && autoColour ? paper ?? s.brush.colour : s.brush.colour
        return EditStroke(points: [at], width: s.brush.size * size.unit, colour: colour.opacity(s.covers ? 1 : colour.alpha * s.brush.opacity), erase: s.target != nil)
    }

    mutating func add(_ stroke: EditStroke) {
        guard var s = sketch else { return }
        s.lines.append(EditSketch.Line(page: page, stroke: stroke.thinned(0.5 * size.unit)))
        s.undone = []
        sketch = s
    }

    /// Rubs out parts of the chosen drawing.
    mutating func erase() {
        guard let item = one, let look = item.look.drawing else { return }
        finish()
        selected = []
        var brush = look.covers ? prefs.cover : prefs.pen
        brush.size = prefs.rubber ?? brush.size
        sketch = EditSketch(brush: brush, covers: look.covers, target: item.id)
    }

    /// [item] with what is being rubbed out of it.
    func rubbed(_ item: EditItem, _ more: EditStroke? = nil) -> EditItem {
        guard let s = sketch, s.target == item.id, var look = item.look.drawing else { return item }
        look.strokes += (s.on(item.page) + (more.map { [$0] } ?? [])).map { $0.within(item, look) }
        var new = item
        new.look = .drawing(look)
        return new
    }

    /// What was drawn becomes one object for each page.
    private mutating func finishSketch() {
        guard let s = sketch else { return }
        defer { sketch = nil }
        guard !s.lines.isEmpty else { return }
        if s.target != nil {
            guard let item = marks[s.target] else { return }
            let new = rubbed(item)
            guard let look = new.look.drawing else { return }
            var all = marks
            if ruler.shows(look) { all.change([item.id]) { _ in new } } else { all = marks.without([item.id]) }
            step(all)
        } else {
            add(Set(s.lines.map(\.page)).sorted().map { EditStroke.drawing(id(), $0, s.on($0), covers: s.covers) })
            prefs.drawn = true
        }
    }

    // MARK: - Pictures

    /// Another picture in the frame of the chosen one, so that it doesn't cover what stands around it.
    mutating func replace(_ photo: EditPhoto) {
        guard let item = one, let old = item.look.photo else { return }
        let k = min(item.w / photo.width, item.h / photo.height)
        var new = item, look = photo
        (look.opacity, look.clear) = (old.opacity, old.clear)
        (new.w, new.h, new.look) = (photo.width * k, photo.height * k, .photo(look))
        edit([item.id]) { _ in new }
        done()
    }

    /// Cuts the chosen picture to a frame, whose corners are parts of its width and height. What stays keeps its size on the page.
    mutating func crop(_ corners: Corners) {
        guard let item = one, var look = item.look.photo else { return }
        func inside(_ c: Corners) -> CGSize { Corners(c.all.map { CGPoint(x: $0.x * look.width, y: $0.y * look.height) }).size }
        let cut = inside(corners), whole = look.crop.map(inside)?.width ?? look.width
        look.crop = corners
        var new = item
        new.w = max(EditItem.least, item.w * cut.width / whole)
        (new.h, new.look) = (new.w * cut.height / cut.width, .photo(look))
        edit([item.id]) { _ in new }
        done()
    }

    // MARK: - What the page has itself

    /// Makes [item] of a text or picture of the page and opens it; [paper] goes under it if it can't be taken out of the page.
    mutating func take(_ item: EditItem, from places: Set<EditPlace>, paper: EditItem? = nil) {
        finish()
        before = marks
        marks.takeOut(item.page, places)
        for one in [paper, item].compactMap({ $0 }) {
            var own = one
            own.id = id()
            marks.items.append(own)
        }
        (tool, placing) = (nil, nil)
        opened = marks.items.last
        selected = [lastId]
        panel = item.look.kind == .words ? .type : .options
    }

    /// Takes a text or picture out of the page, or puts [paper] over it.
    mutating func takeAway(_ page: Int, _ places: Set<EditPlace>, paper: EditItem? = nil) {
        var new = marks
        new.takeOut(page, places)
        if var paper {
            paper.id = id()
            new.items.append(paper)
        }
        step(new)
    }

    /// Puts what was in the frame on the page as a picture, a little beside it so that it can be seen.
    mutating func placePart(_ photo: EditPhoto, _ area: CGRect) {
        stop()
        let by = 12 * size.unit
        let item = EditItem(id: id(), page: page, x: area.midX, y: area.midY, w: area.width, h: area.height, look: .photo(photo)).moved(CGPoint(x: by, y: by), size)
        add([item])
        selected = [item.id]
    }

    // MARK: - Saving

    /// [marks] is in a file now; more can have been drawn since.
    mutating func wasSaved(_ marks: EditMarks) { saved = marks }
}
