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
    func text(_ letters: [Letter], _ size: CGSize) -> String { ConvertLayout.word(along(letters, size), order) }

    /// The same for a word that a program has put into order already.
    func mended(_ letters: [Letter], _ size: CGSize) -> String { ConvertLayout.mended(along(letters, size)) }

    /// Each letter with how far along the line its middle is. A mark that lies over neither of the letters beside it has no place: PDFKit gives some that stand in another word.
    private func along(_ letters: [Letter], _ size: CGSize) -> [(text: String, at: Double?)] {
        let at = letters.map { $0.box.map { way.place($0, size) } }, real = letters.indices.filter { !ConvertLayout.isMark(letters[$0].text) }
        return letters.indices.map { i in
            let middle = at[i].map { ($0.left + $0.right) / 2 }
            guard let middle, ConvertLayout.isMark(letters[i].text) else { return (letters[i].text, middle) }
            let beside = [real.last { $0 < i }, real.first { $0 > i }].compactMap { $0.flatMap { at[$0] } }
            return (letters[i].text, beside.isEmpty || beside.contains { abs(middle - ($0.left + $0.right) / 2) < ($0.right - $0.left + $0.high) / 2 } ? middle : nil)
        }
    }

    /// Letters that are drawn joined to the one after them.
    private static let joining = Set("ئبتثجحخسشصضطظعغفقكلمنهيپچکگی".unicodeScalars)

    /**
     Which of the [words] of a line from the right are one, by their [boxes] on a page of this [size]: PDFKit puts
     spaces where nobody sees one. Marks alone belong to the letter they lie over, or else to the one before them. Two
     pieces that touch are one word if the other words of the line clearly stand apart: where the writing is tight, or
     words lie over each other as in Urdu, nothing tells, and they stay two.
     */
    func joined(_ words: [[Letter]], _ boxes: [CGRect], _ size: CGSize) -> [ClosedRange<Int>] {
        let isMark = words.map { $0.allSatisfy { ConvertLayout.isMark($0.text) } }, real = words.indices.filter { !isMark[$0] }
        /// Whether each goes on with the one before it.
        var goesOn = words.map { _ in false }
        func join(_ from: Int, _ to: Int) { for i in from + 1 ... to { goesOn[i] = true } }
        for i in words.indices where isMark[i] {
            let before = real.last { $0 < i }, after = real.first { $0 > i }
            func covers(_ letter: Letter?) -> Bool {
                guard let mark = words[i].lazy.compactMap(\.box).first, let box = letter?.box else { return false }
                let m = way.place(mark, size), l = way.place(box, size)
                return (l.left...max(l.left, l.right)).contains((m.left + m.right) / 2)
            }
            if let after, before.map({ covers(words[after].first) && !covers(words[$0].last { !ConvertLayout.isMark($0.text) }) }) ?? true { join(i, after) } else if let before { join(before, i) }
        }
        if order == .read, !isMuddled, !real.contains(where: { boxes[$0].isNull }) {
            let at = real.map { way.place(boxes[$0], size) }, high = at.map(\.high).max() ?? 0
            let gaps = zip(at, at.dropFirst()).map { max($0.left - $1.right, $1.left - $0.right) }
            // Boxes are higher than letters are large: this is a twentieth of the size, and an eighth.
            let wide = gaps.filter { $0 >= 0.085 * high }, apart = wide.count, least = wide.min() ?? 0
            // PDFKit leaves a small gap behind some letters that are drawn joined to the next. Behind one that never is, such as waw, it can be a real space.
            func isClose(_ n: Int) -> Bool {
                if gaps[n] <= 0.035 * high { return gaps[n] > -0.2 * high }
                return gaps[n] < 0.085 * high && 2.5 * gaps[n] <= least && words[real[n]].last { !ConvertLayout.isMark($0.text) }?.text.unicodeScalars.last.map(Self.joining.contains) == true
            }
            let close = gaps.indices.filter(isClose)
            if close.count + apart == gaps.count, apart >= max(2, 2 * close.count) {
                func isRight(_ l: Letter?) -> Bool { l.map { ConvertLayout.hasRtl($0.text) } ?? false }
                for n in close where isRight(words[real[n]].last { !ConvertLayout.isMark($0.text) }) && isRight(words[real[n + 1]].first { !ConvertLayout.isMark($0.text) }) { join(real[n], real[n + 1]) }
            }
        }
        var out: [ClosedRange<Int>] = []
        for i in words.indices { if goesOn[i], let last = out.last { out[out.count - 1] = last.lowerBound...i } else { out.append(i...i) } }
        return out
    }
}
