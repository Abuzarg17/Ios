import Foundation

extension EditDesk {
    /// The sample screens `tool-edit-objects`, `-typing`, `-templates`, `-options` and `-covers`: the document with something on it.
    mutating func demo(_ screen: String) {
        let w = size.width, h = size.height
        func at(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: w * x, y: h * y) }
        func line(_ from: CGPoint, _ to: CGPoint) -> [EditStroke] {
            stroke(from, paper: .white).map { one in
                var new = one
                new.points = (0...8).map { from.plus(to.from(from).times(CGFloat($0) / 8)) }
                return [new]
            } ?? []
        }
        switch screen {
        case "tool-edit-objects":
            choose(.markUp)
            for one in line(at(0.14, 0.3), at(0.6, 0.3)) { add(one) }
            stop()
            for y in [0.44, 0.5] {
                place(.mark(EditMark(kind: .check, colour: prefs.mark)), with: .forms)
                put(at(0.12, y))
            }
            place(.shape(prefs.shape(.star)), with: .shapes)
            put(at(0.75, 0.62))
        case "tool-edit-typing", "tool-edit-options", "tool-edit-templates":
            choose(.text)
            put(at(0.5, 0.25))
            change { look in look.words.map { .words($0.retyped("Paid on 3 May")) } ?? look }
            guard screen == "tool-edit-options" else { return }
            finish()
            openPanel(.options)
        case "tool-edit-covers":
            blur(CGRect(origin: at(0.12, 0.3), size: CGSize(width: w * 0.5, height: h * 0.06)))
            choose(.hide)
            for one in line(at(0.14, 0.222), at(0.7, 0.222)) { add(one) }
        default: break
        }
    }
}
