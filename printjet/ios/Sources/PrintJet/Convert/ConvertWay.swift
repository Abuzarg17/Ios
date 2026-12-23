import Foundation

/// Which way a line runs over a page: along it as usual, up or down its side, or upside down.
enum ConvertWay {
    case along, up, down, over

    /// From a page's own points, which count from the bottom left and don't know of its [turns] (0, 90, 180 or
    /// 270, clockwise), to those of the page as it is shown, from the top left. [paper]: the part that shows.
    static func shown(_ box: CGRect, _ paper: CGRect, _ turns: Int) -> CGRect {
        let b = box.offsetBy(dx: -paper.minX, dy: -paper.minY)
        return switch turns {
        case 90: CGRect(x: b.minY, y: b.minX, width: b.height, height: b.width)
        case 180: CGRect(x: paper.width - b.maxX, y: b.minY, width: b.width, height: b.height)
        case 270: CGRect(x: paper.height - b.maxY, y: paper.width - b.maxX, width: b.height, height: b.width)
        default: CGRect(x: b.minX, y: paper.height - b.maxY, width: b.width, height: b.height)
        }
    }

    /// Where [box] is, on a page of [size], for one who turns their head so that the line runs along.
    func place(_ box: CGRect, _ size: CGSize) -> (left: Double, right: Double, middle: Double, high: Double) {
        switch self {
        case .along: (box.minX, box.maxX, box.midY, box.height)
        case .over: (size.width - box.maxX, size.width - box.minX, size.height - box.midY, box.height)
        case .up: (size.height - box.maxY, size.height - box.minY, box.midX, box.width)
        case .down: (box.minY, box.maxY, size.width - box.midX, box.width)
        }
    }
}
