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

/**
 How a line of a PDF runs, and in which order the PDF gives its letters, told by where they stand. One word
 can't tell: "03-1234567" is shown as "1234567-03" after Arabic, with its first number at the right as if the
 page stood on its head. Numbers beside each other and Western letters always run on, Arabic and Hebrew back.
 */
struct ConvertLine {
    /// The order of what is written from the right: as it is read, or as it is seen from left to right.
    enum Order { case read, seen }

    typealias Letter = (text: String, box: CGRect?)

    private(set) var way = ConvertWay.along
    /// Nil if nothing tells.
    private(set) var order: Order?
    /// Its places contradict each other: it stays as the PDF gives it.
    private(set) var isMuddled = false

    /// How far it is from one letter to the next of its kind, all together, and how many of these steps go right or down, and left or up.
    private struct Steps {
        var x = 0.0, y = 0.0
        var all: [(x: Double, y: Double)] = []

        mutating func add(_ from: CGRect, _ to: CGRect) {
            let step = (x: Double(to.midX - from.midX), y: Double(to.midY - from.midY))
            (x, y) = (x + step.x, y + step.y)
            all.append(step)
        }

        /// Letters drawn as one, such as lam and alef, share their place.
        func count(upright: Bool) -> (on: Int, back: Int) {
            all.reduce((0, 0)) { n, step in
                let far = upright ? step.y : step.x
                return (n.0 + (far > 0.01 ? 1 : 0), n.1 + (far < -0.01 ? 1 : 0))
            }
        }
    }

    /// [words] of one line in the PDF's order, sign by sign, with their places on the page as it is shown.
    init(_ words: [[Letter]]) {
        var western = Steps(), right = Steps(), count = 0
        for word in words {
            var before: (western: CGRect?, right: CGRect?) = (nil, nil)
            for (text, box) in word {
                guard let u = text.unicodeScalars.first, u.properties.generalCategory != .nonspacingMark else { continue }
                // Fonts can draw the dots of Arabic letters as signs of their own, which lie anywhere.
                guard ConvertLayout.isDigit(u) || ConvertLayout.isLetter(u), let box else {
                    before.western = nil
                    continue
                }
                count += 1
                if !ConvertLayout.isDigit(u), ConvertLayout.hasRtl(text) {
                    if let last = before.right { right.add(last, box) }
                    before = (nil, box)
                } else {
                    if let last = before.western { western.add(last, box) }
                    before.western = box
                }
            }
        }
        guard count > 2 else { return }
        let upright = abs(western.y) + abs(right.y) > abs(western.x) + abs(right.x), on = western.count(upright: upright), from = right.count(upright: upright)
        // Without numbers and Western letters: as if it came in the order it is read in.
        let isBack = upright && on.on + on.back == 0 ? from.on > from.back : on.back > on.on
        let read = isBack ? from.on : from.back, seen = isBack ? from.back : from.on
        func contradicts(_ a: Int, _ b: Int) -> Bool { min(a, b) * 2 > max(a, b) }
        isMuddled = contradicts(on.on, on.back) || contradicts(read, seen) || !upright && isBack && seen > read
        way = upright ? (isBack ? .up : .down) : isBack && !isMuddled ? .over : .along
        order = read + seen == 0 ? nil : read > seen ? .read : .seen
    }

    /// The word of these [letters], as it is read, on a page of this [size].
    func text(_ letters: [Letter], _ size: CGSize) -> String {
        ConvertLayout.word(letters.map { text, box in
            (text: text, at: box.map { box in
                let at = way.place(box, size)
                return (at.left + at.right) / 2
            })
        }, order)
    }
}
