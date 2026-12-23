import Foundation

/// Takes a workbook (.xlsx) apart: a copy for each sheet, with only that one in it.
enum ConvertBook {
    /// The part that lists the sheets: mostly xl/workbook.xml, but the file itself says which.
    private static func list(_ zip: ZipArchive) -> String {
        let links = zip.bytes("_rels/.rels", limit: 1 << 20).map { String(decoding: $0, as: UTF8.self) } ?? ""
        for link in links.components(separatedBy: "<").dropFirst() where link.range(of: #"\bType\s*=\s*["'][^"']*/officeDocument["']"#, options: .regularExpression) != nil {
            guard let found = link.range(of: #"\bTarget\s*=\s*["'][^"']+["']"#, options: .regularExpression), let from = link[found].firstIndex(where: { "\"'".contains($0) }) else { continue }
            let name = ZipArchive.key(String(link[found][link.index(after: from)...].dropLast()).replacingOccurrences(of: "&amp;", with: "&"))
            if zip.entries[name] != nil { return name }
        }
        return "xl/workbook.xml"
    }

    /// What the workbook says about its sheets, once for each sheet that isn't hidden, with only that one. Empty if that can't be read.
    static func sheets(_ file: URL) -> [String] {
        guard let zip = try? ZipArchive(url: file) else { return [] }
        defer { zip.close() }
        guard let xml = zip.bytes(list(zip), limit: 64 << 20).map({ String(decoding: $0, as: UTF8.self) }) else { return [] }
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
        let zip = try ZipArchive(url: file), out = try ZipWriter(to), list = list(zip)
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
