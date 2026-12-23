import Foundation

/// A handle of what is chosen: one that pulls a corner or a side, or (nil) the one that turns it. In points of the screen.
struct EditHandle: Equatable {
    var hold: EditHold?
    var at: CGPoint

    /// How far the one that turns stands off, how near to the edge it may be, and how near a finger must come.
    fileprivate static let off: CGFloat = 30, edge: CGFloat = 14, reach: CGFloat = 24
    /// Handles closer to each other than this would be in each other's way.
    fileprivate static let apart: CGFloat = 40

    fileprivate static func at(_ finger: CGPoint, _ all: [EditHandle], middle: CGPoint) -> EditHandle? {
        // The middle of a small object moves it.
        all.min { $0.at.far(finger) < $1.at.far(finger) }.flatMap { let off = $0.at.far(finger); return off <= reach && off < middle.far(finger) ? $0 : nil }
    }
}

extension EditItem {
    /**
     How far the frame stands off, on the screen, so that small objects have room for their handles and
     these don't stand on letters. Text has them only at its sides: its frame is as high as its lines.
     */
    private func room(_ scale: CGFloat) -> CGSize {
        let isText = look.words != nil
        return CGSize(width: max(isText ? 12 : 4, (EditHandle.apart - w * scale) / 2), height: isText ? 2 : max(4, (EditHandle.apart - h * scale) / 2))
    }

    /// A place on the frame, on the screen: [x] and [y] from -1 to 1, and [off] below or above it.
    private func onFrame(_ place: ZoomPlace, _ x: CGFloat, _ y: CGFloat, off: CGFloat = 0) -> CGPoint {
        let room = room(place.scale)
        return place.toScreen(outside(CGPoint(x: x * (w / 2 + room.width / place.scale), y: y * (h / 2 + (room.height + off) / place.scale))))
    }

    func frame(_ place: ZoomPlace) -> [CGPoint] { [(-1, -1), (1, -1), (1, 1), (-1, 1)].map { onFrame(place, $0.0, $0.1) } }

    func handles(_ place: ZoomPlace) -> [EditHandle] {
        let room = room(place.scale), least = 2 * EditHandle.apart + 8
        let wide = w * place.scale + 2 * room.width >= least, high = h * place.scale + 2 * room.height >= least
        // The sides of a small frame are too close to its corners; text has no corners to pull.
        let pulls = holds.filter { $0.isCorner || look.words != nil || ($0.x == 0 ? wide : high) }.map { EditHandle(hold: $0, at: onFrame(place, $0.x, $0.y)) }
        guard turns else { return pulls }
        // Above it, or below if that is out of sight; clear of where a finger moves a low text.
        let off = EditHandle.off + max(0, (EditHandle.apart - h * place.scale) / 2 - room.height)
        let above = onFrame(place, 0, -1, off: off), seen = above.y >= EditHandle.edge && above.x >= 0 && above.x <= place.frame.width && above.y <= place.frame.height
        return pulls + [EditHandle(at: seen ? above : onFrame(place, 0, 1, off: off))]
    }
}

extension [EditItem] {
    /// The frame of several objects on the screen.
    func around(_ place: ZoomPlace) -> CGRect { CGRect.around([place.toScreen(frame.origin), place.toScreen(CGPoint(x: frame.maxX, y: frame.maxY))]).insetBy(dx: -6, dy: -6) }

    /// The handles of that frame: its corners, and one to turn all of them.
    func handles(_ place: ZoomPlace) -> [EditHandle] {
        let r = around(place), above = r.minY - EditHandle.off
        return EditHold.allCases.filter(\.isCorner).map { EditHandle(hold: $0, at: CGPoint(x: $0.x < 0 ? r.minX : r.maxX, y: $0.y < 0 ? r.minY : r.maxY)) }
            + [EditHandle(at: CGPoint(x: r.midX, y: above >= EditHandle.edge ? above : r.maxY + EditHandle.off))]
    }
}

extension EditDesk {
    /// The frame around a part of the page, which is pulled and moved like an object.
    var partFrame: EditItem? { part.map { EditItem(id: 0, page: page, x: $0.midX, y: $0.midY, w: $0.width, h: $0.height, look: .patch(.white)) } }

    /// The handles on the page now.
    func handles(_ place: ZoomPlace) -> [EditHandle] {
        let here = chosen.filter { $0.page == page }
        return here.count == 1 ? here[0].handles(place) : here.count > 1 ? here.handles(place) : partFrame?.handles(place) ?? []
    }

    /// The handle under a finger on the screen.
    func handle(at finger: CGPoint, _ place: ZoomPlace) -> EditHandle? {
        let here = chosen.filter { $0.page == page }
        guard let middle = here.count > 1 ? here.frame.centre : (here.first ?? partFrame)?.middle else { return nil }
        return EditHandle.at(finger, handles(place), middle: place.toScreen(middle))
    }

    /**
     The object at a place of the page; [near] is as near as a finger can be off. The chosen one first,
     wherever in its frame, and also from further off if nothing else is there: small ones could hardly be moved.
     */
    func object(at p: CGPoint, near: CGFloat) -> EditItem? {
        let chosen = one.flatMap { $0.page == page ? $0 : nil }
        if let chosen, case let q = chosen.inside(p), chosen.isAt(p, near) || abs(q.x) <= chosen.w / 2 && abs(q.y) <= chosen.h / 2 { return chosen }
        return marks.on(page).last { $0.isAt(p, near) } ?? chosen.flatMap { $0.isAt(p, near * 2) ? $0 : nil }
    }

    /// As near as a finger can be off, on the page.
    static func near(_ place: ZoomPlace) -> CGFloat { 8 / place.scale }

    /// A tap at a place of the page.
    mutating func tap(_ p: CGPoint, _ place: ZoomPlace, paper: (CGPoint) -> Argb?) {
        if sketch != nil {
            if let dot = stroke(p, paper: paper(p)) { add(dot) }
        } else if placing != nil { put(p) } else if tool == nil {
            guard let hit = object(at: p, near: Self.near(place)) else {
                if handle(at: place.toScreen(p), place) == nil { select([]) }
                return
            }
            if one?.id == hit.id, hit.look.kind == .words { openPanel(.type) } else { select([hit.id]) }
        }
    }

    /// A finger that rests on an object opens it.
    mutating func press(_ p: CGPoint, _ place: ZoomPlace) { if tool == nil, sketch == nil, let hit = object(at: p, near: Self.near(place)) { open(hit) } }
}

/// One finger that draws, drags a frame, pulls a handle or moves objects, from where it came down.
struct EditDrag {
    private enum Work {
        case draw
        case frame
        case part(EditItem, EditHold?)
        case pull(EditItem, EditHold)
        case turn(EditItem, EditHandle)
        case sizeAll([EditItem], EditHold)
        case turnAll([EditItem], EditHandle)
        case move([EditItem])
    }

    private let work: Work
    private let from: CGPoint
    /// The stroke, the frame and the lines things snap to, as they are now: on the page.
    private(set) var stroke: EditStroke?
    private(set) var area: CGRect?
    private(set) var guides: EditSnap?

    /// Nil if there is nothing to do for a finger at [finger], in points of the screen: it moves the page.
    init?(_ finger: CGPoint, _ desk: inout EditDesk, _ place: ZoomPlace, paper: (CGPoint) -> Argb?) {
        let p = place.toPicture(finger), inside = place.isOnPicture(finger)
        from = finger
        if desk.sketch != nil {
            guard inside, let new = desk.stroke(p, paper: paper(p)) else { return nil }
            (work, stroke) = (.draw, new)
        } else if let part = desk.partFrame, case let hold = desk.handle(at: finger, place)?.hold, hold != nil || part.bounds.contains(p) {
            work = .part(part, hold)
        } else if desk.tool == .blur || desk.tool == .select {
            guard inside else { return nil }
            work = .frame
        } else {
            guard desk.tool == nil else { return nil }
            if let handle = desk.handle(at: finger, place) {
                let here = desk.chosen.filter { $0.page == desk.page }
                work = here.count == 1 ? handle.hold.map { .pull(here[0], $0) } ?? .turn(here[0], handle) : handle.hold.map { .sizeAll(here, $0) } ?? .turnAll(here, handle)
            } else {
                guard let hit = desk.object(at: p, near: EditDesk.near(place)) else { return nil }
                if !desk.selected.contains(hit.id) { desk.select([hit.id]) }
                let held = desk.chosen.filter { $0.page == desk.page }
                // Only the paper under a text that was open.
                guard !held.isEmpty else { return nil }
                work = .move(held)
            }
        }
    }

    /// The finger is at [finger] now.
    mutating func to(_ finger: CGPoint, _ desk: inout EditDesk, _ place: ZoomPlace) {
        let page = desk.size, now = place.toPicture(finger).within(page), start = place.toPicture(from)
        let by = finger.from(from).times(1 / place.scale)
        /// How far it has turned around [middle], from the handle.
        func turned(_ handle: EditHandle, _ middle: CGPoint) -> CGFloat {
            let m = place.toScreen(middle)
            func way(_ p: CGPoint) -> CGFloat { atan2(p.y - m.y, p.x - m.x) * 180 / .pi }
            return way(finger) - way(handle.at)
        }
        switch work {
        case .draw: if now != stroke?.points.last { stroke?.points.append(now) }
        case .frame: area = .around([start, now])
        case .part(let was, let hold):
            let way = now.from(start.within(page))
            var new = was
            if let hold { new = was.pulled(hold, way, page) } else { (new.x, new.y) = (was.x + way.x, was.y + way.y); new = new.movedIn(page) }
            desk.frame(new.bounds)
        case .pull(let was, let hold): desk.pull(was, hold, by)
        case .turn(let was, let handle):
            let angle = was.angle + turned(handle, was.middle)
            desk.edit([was.id]) { _ in was.turnedTo(angle) }
        case .sizeAll(let was, let hold):
            // The corner across from it stays.
            let box = was.frame, about = CGPoint(x: hold.x < 0 ? box.maxX : box.minX, y: hold.y < 0 ? box.maxY : box.minY)
            let w = box.width * hold.x, h = box.height * hold.y
            desk.size(was, ((w + by.x) * w + (h + by.y) * h) / max(1, w * w + h * h), about: about)
        case .turnAll(let was, let handle): desk.turn(was, turned(handle, was.frame.centre))
        case .move(let was):
            let ids = Set(was.map(\.id)), others = desk.marks.on(desk.page).filter { !ids.contains($0.id) }.map(\.bounds)
            let snap = EditSnap(was.frame.offsetBy(dx: by.x, dy: by.y), page, others, reach: 5 / place.scale)
            desk.move(was, by.plus(snap.by))
            guides = snap
        }
    }

    /// The finger is up. Says what to tell the user, if anything.
    func end(_ desk: inout EditDesk) -> String? {
        if let stroke { desk.add(stroke) } else if let area {
            if desk.tool == .blur { desk.blur(area) } else if desk.framing { desk.frame(area) } else if !desk.select(in: area) { return "There is nothing to select there. Drag a frame around the objects." }
        } else { desk.done() }
        return nil
    }
}
