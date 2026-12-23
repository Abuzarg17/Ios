import Foundation

extension ConvertWords {
    /// Letters are as large as this part of the box around their line.
    static let letters = 0.8

    /// How many letters and digits.
    var count: Int { words.reduce(0) { $0 + TextOwn.count($1.text) } }

    /// Whether these, the page's own, may be only a part of what is seen on it. A picture isn't asked for: letters can be drawn as lines, too.
    var isLittle: Bool { TextOwn.isPart(count, picture: true) }

    /// These, or those that were [read] in the page's picture if they say clearly more: a few letters more are only misread.
    func or(_ read: ConvertWords) -> ConvertWords { TextOwn.says(read.count, moreThan: count) ? read : self }

    /// What Get text has read on a page, and what was corrected or typed there since. [width] and [height] are the page's, in points.
    init(_ page: TextPage, width: Double, height: Double) {
        self.init(words: page.placed.map { line in
            let box = line.box, high = box.height * height * Self.letters
            // The box of an empty cell that was typed into says where its text begins, but not how large it is.
            let size = line.fills ? high : min(high, 11), left = box.left * width, right = box.right * width
            return ConvertWord(text: line.text, left: left, right: line.fills ? right : min(right, left + Double(line.text.count) * size * 0.5), middle: (box.top + box.bottom) / 2 * height, size: size)
        }, exact: false)
    }
}
