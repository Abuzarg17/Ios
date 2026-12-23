import Foundation

/// The parts of a Word, Excel or PowerPoint file on their way into its ZIP.
final class ConvertPackage {
    static let office = "http://schemas.openxmlformats.org/officeDocument/2006"

    private let zip: ZipWriter

    /// Has [write] put a whole file together at [url]. If it fails or is stopped, nothing is left there.
    static func write(_ url: URL, _ write: (ConvertPackage) async throws -> Void) async throws {
        let file = ConvertPackage(try ZipWriter(url))
        do {
            try await write(file)
            try file.zip.close()
        } catch {
            file.zip.abandon()
            throw error
        }
    }

    private init(_ zip: ZipWriter) { self.zip = zip }

    /// A part that is XML, without its first line.
    func part(_ name: String, _ xml: String) throws { try zip.add(name, Data("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n\(xml)".utf8)) }

    /// Something packed already, such as a JPEG: it goes in as it is.
    func packed(_ name: String, _ data: Data) throws { try zip.add(name, data, .stored) }

    /// What each part is ([types]: its path and its content type), and where the document starts.
    func contents(_ types: [(String, String)], document: String, defaults: [(String, String)] = []) throws {
        let known = [("rels", "application/vnd.openxmlformats-package.relationships+xml"), ("xml", "application/xml")] + defaults
        try part("[Content_Types].xml", #"<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">"#
            + known.map { "<Default Extension=\"\($0.0)\" ContentType=\"\($0.1)\"/>" }.joined()
            + types.map { "<Override PartName=\"/\($0.0)\" ContentType=\"\($0.1)\"/>" }.joined() + "</Types>")
        try links("_rels/.rels", [("officeDocument", document)])
    }

    /// What a part refers to: kinds and paths; the first is rId1.
    func links(_ name: String, _ to: [(String, String)]) throws {
        try part(name, #"<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">"#
            + to.enumerated().map { "<Relationship Id=\"rId\($0.offset + 1)\" Type=\"\(Self.office)/relationships/\($0.element.0)\" Target=\"\($0.element.1)\"/>" }.joined() + "</Relationships>")
    }

    /// Escaped, and without what XML 1.0 can't hold.
    static func esc(_ s: String) -> String {
        var out = ""
        out.reserveCapacity(s.utf8.count + 16)
        for u in s.unicodeScalars {
            switch u {
            case "&": out += "&amp;"
            case "<": out += "&lt;"
            case ">": out += "&gt;"
            case "\"": out += "&quot;"
            case "\u{FFFE}", "\u{FFFF}": break
            default: if u.value >= 32 || u == "\t" || u == "\n" { out.unicodeScalars.append(u) }
            }
        }
        return out
    }
}
