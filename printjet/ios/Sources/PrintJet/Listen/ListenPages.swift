import PDFKit

/// The text of a PDF page by page: what is read already isn't lost when it is stopped.
enum ListenPages {
    /// With fewer letters than this a page counts as a picture of text, as in DocText.
    private static let fewLetters = 12

    /**
     The first [most] pages of [doc], which nothing else may use meanwhile. [known] are pages that
     were recognised before. [recognising] comes before a page whose picture has to be read, with
     how many pages are done; [found] after it, with its number and text.
     */
    static func read(_ doc: PDFDocument, most: Int = .max, known: [Int: String] = [:], recognising: @escaping @MainActor (Int, Int) -> Void, found: @escaping @MainActor (Int, String) -> Void) async throws -> [String] {
        let count = min(most, doc.pageCount)
        var pages: [String] = []
        for i in 0..<count {
            try Task.checkCancellation()
            guard let page = doc.page(at: i) else { pages.append(""); continue }
            let written = autoreleasepool { (page.string ?? "").trimmingCharacters(in: .whitespacesAndNewlines) }
            if written.filter(\.isLetter).count >= fewLetters {
                pages.append(written)
            } else if let text = known[i] {
                pages.append(text)
            } else {
                await recognising(i, count)
                let seen = try await DocText.inPicture(autoreleasepool { DocText.image(of: page) })
                try Task.checkCancellation()
                let text = seen.count > written.count ? seen : written
                await found(i, text)
                pages.append(text)
            }
        }
        return pages
    }
}
