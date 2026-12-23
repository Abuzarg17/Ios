import Foundation

extension ConvertWords {
    /// Letters are as large as this part of the box around their line.
    static let letters = 0.8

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
