import Foundation

/// Takes a workbook (.xlsx) apart: a copy for each sheet, with only that one in it.
enum ConvertBook {
    private static let list = "xl/workbook.xml"

    /// What the workbook says about its sheets, once for each sheet that isn't hidden, with only that one.
    static func sheets(_ file: URL) -> [String] {
        guard let zip = try? ZipArchive(url: file) else { return [] }
        defer { zip.close() }
        guard let xml = zip.bytes(list, limit: 64 << 20).map({ String(decoding: $0, as: UTF8.self) }) else { return [] }
        var all: [Range<String.Index>] = [], from = xml.startIndex
        while let next = xml.range(of: #"<(\w+:)?sheet\s[^>]*?(/>|>\s*</(\w+:)?sheet>)"#, options: .regularExpression, range: from..<xml.endIndex) {
            all.append(next)
            from = next.upperBound
        }
        return all.filter { xml[$0].range(of: #"\sstate\s*=\s*["'](hidden|veryHidden)["']"#, options: .regularExpression) == nil }.map { one in
            var out = xml
            for other in all.reversed() where other != one { out.removeSubrange(other) }
            // Names for cells of other sheets, and which tab is in front.
            out = out.replacingOccurrences(of: #"(?s)<(\w+:)?definedNames\b.*?</(\w+:)?definedNames>"#, with: "", options: .regularExpression)
            return out.replacingOccurrences(of: #"\s(activeTab|firstSheet)\s*=\s*["']\d+["']"#, with: "", options: .regularExpression)
        }
    }

    /// The workbook as one of its [sheets] says.
    static func copy(_ file: URL, as sheet: String, to: URL) throws {
        let zip = try ZipArchive(url: file), out = try ZipWriter(to)
        defer { zip.close() }
        do {
            for name in zip.names {
                try Task.checkCancellation()
                if ZipArchive.key(name) == list { try out.add(name, Data(sheet.utf8)) } else if let data = zip.bytes(name, limit: 256 << 20) { try out.add(name, data, .stored) }
            }
            try out.close()
        } catch {
            out.abandon()
            throw error
        }
    }
}
