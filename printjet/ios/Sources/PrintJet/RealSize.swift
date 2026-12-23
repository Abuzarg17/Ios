import Foundation

/// PDFs that are to be printed at their own size, like those of the ID card tool. The share extension prints them too.
enum RealSize {
    /// What such a PDF has in its catalog, in the same words as PrintJet for Android.
    static let mark = "PrintJetRealSize"
    /// How many pages the mark is for: merged with other files, the first one's marks stay, but not all pages are cards any more.
    static let pages = "PrintJetRealSizePages"

    /**
     Whether a page that says it is to be printed at its real size can be, on the part of a sheet that is
     [cell]: it fits, or it is one of the large papers, up to Legal, and only its white edge doesn't. All in points.
     */
    static func prints(_ page: CGSize, in cell: CGSize) -> Bool {
        let short = min(cell.width, cell.height), long = max(cell.width, cell.height)
        if page.width <= cell.width && page.height <= cell.height { return true }
        return short >= 540 && long >= 740 && min(page.width, page.height) <= 613 && max(page.width, page.height) <= 1009
    }
}
