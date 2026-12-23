import Foundation

/**
 Whether the text that a page of a PDF says itself is all that can be read on it. A scan can have a
 footer such as "Scanned with an app" or the head of a fax; a title page can be a picture with a few
 words. So a page with little text over a picture is read, and what was read counts only if it says
 clearly more: otherwise the page's own words, which have no mistakes, stay.
 */
enum TextOwn {
    /// With fewer letters and digits than this a page has no text of its own.
    static let few = 12
    /// With fewer than this they may be only a part of what is seen on it.
    static let little = 200

    /// How many letters and digits.
    static func count(_ text: String) -> Int { text.reduce(0) { $1.isLetter || $1.isNumber ? $0 + 1 : $0 } }

    /// Whether a page that says so many letters itself has to be read.
    static func isPart(_ count: Int, picture: @autoclosure () -> Bool) -> Bool { count < few || count < little && picture() }

    /// Whether pictures with so many dots can hold text to read, on a page of this [size] in points: if they filled it, they would have 50 an inch.
    static func mayHoldText(dots: Double, on size: CGSize) -> Bool { size.width > 0 && size.height > 0 && dots >= size.width * size.height / 2 }

    /// A few letters more are only misread.
    static func says(_ read: Int, moreThan own: Int) -> Bool { read * 4 > own * 5 }

    /// The page's [own] words, or those that were [read] in its picture.
    static func better(_ own: String, _ read: String) -> String { says(count(read), moreThan: count(own)) ? read : own }
}
