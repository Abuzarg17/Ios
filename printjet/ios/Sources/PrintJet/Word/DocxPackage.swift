import Foundation

/// A relationship from one part of the package to another, or to a web address.
struct WordRel {
    let id: String
    let type: String
    let target: String
    let external: Bool

    /// The kind, from the end of the type URI: "image", "header", "hyperlink"…
    var kind: String { type.split(separator: "/").last.map(String.init) ?? type }
}

/// A part's relationships, by id and in the order the file lists them.
struct WordRels {
    let list: [WordRel]
    private let byID: [String: WordRel]

    init(_ list: [WordRel]) {
        self.list = list
        var m: [String: WordRel] = [:]
        // As Kotlin's associateBy: a repeated id keeps the last.
        for r in list { m[r.id] = r }
        byID = m
    }

    static let empty = WordRels([])

    subscript(id: String) -> WordRel? { byID[id] }

    func first(kind: String) -> WordRel? { list.first { $0.kind == kind } }
}

/**
 A Word (.docx, .docm, .dotx) file: a zip of XML parts (ECMA-376 Part 2, Open Packaging
 Conventions). Part names are matched without regard to case, as OPC asks. Every part is read with
 a size limit, so a "zip bomb" can't fill the phone's memory. Reads are safe from several threads
 (the web view's pictures are read off the main thread), hence Sendable.
 */
final class DocxPackage: @unchecked Sendable {
    /// XML parts above this are refused (a real document.xml is rarely over a few MB).
    static let maxXML = 64 * 1024 * 1024
    /// Pictures above this are left out.
    static let maxMedia = 48 * 1024 * 1024

    private let zip: ZipArchive
    /// The main document part, from the package's own relationships ("word/document.xml" in practice).
    private(set) var documentPath = "word/document.xml"

    init(url: URL) throws {
        zip = try ZipArchive(url: url)
        if let main = rels("").list.first(where: { $0.kind == "officeDocument" && !$0.external }) {
            documentPath = main.target
        }
    }

    init(data: Data) throws {
        zip = try ZipArchive(data: data)
        if let main = rels("").list.first(where: { $0.kind == "officeDocument" && !$0.external }) {
            documentPath = main.target
        }
    }

    func close() { zip.close() }

    func has(_ path: String) -> Bool { zip.entry(path) != nil }

    /// A part's bytes, or nil when it is missing, bigger than [limit], damaged or encrypted.
    func bytes(_ path: String, limit: Int = DocxPackage.maxMedia) -> Data? {
        zip.bytes(path, limit: limit)
    }

    /// Parses a part as XML; nil when it is missing, too big or not well-formed.
    func xml(_ path: String) -> XmlElement? {
        guard let data = bytes(path, limit: Self.maxXML) else { return nil }
        return Xml.parse(data)
    }

    /// The relationships of [part] ("" for the package's own). Targets are resolved to part names.
    func rels(_ part: String) -> WordRels {
        let dir = Self.folder(part)
        let relsPath: String
        if part.isEmpty {
            relsPath = "_rels/.rels"
        } else {
            let file = part.split(separator: "/", omittingEmptySubsequences: false).last.map(String.init) ?? part
            relsPath = Self.trimSlashes("\(dir)/_rels/\(file).rels")
        }
        guard let root = xml(relsPath) else { return .empty }
        var out: [WordRel] = []
        for r in root.kids("Relationship") {
            guard let id = r.attr("Id"), let target = r.attr("Target") else { continue }
            let external = r.attr("TargetMode")?.lowercased() == "external"
            out.append(WordRel(id: id, type: r.attr("Type") ?? "", target: external ? target : Self.resolve(dir, target), external: external))
        }
        return WordRels(out)
    }

    /// "word/document.xml" -> "word"; "document.xml" -> "".
    static func folder(_ part: String) -> String {
        guard let slash = part.lastIndex(of: "/") else { return "" }
        return String(part[..<slash])
    }

    private static func trimSlashes(_ s: String) -> String {
        var t = Substring(s)
        while t.first == "/" { t = t.dropFirst() }
        return String(t)
    }

    /// "media/image1.png" from folder "word" -> "word/media/image1.png"; handles "/x" and "../x".
    static func resolve(_ dir: String, _ target: String) -> String {
        let raw: String
        if target.hasPrefix("/") { raw = trimSlashes(target) } else if dir.isEmpty { raw = target } else { raw = "\(dir)/\(target)" }
        var out: [Substring] = []
        for seg in raw.replacingOccurrences(of: "\\", with: "/").split(separator: "/", omittingEmptySubsequences: false) {
            switch seg {
            case "", ".": break
            case "..": if !out.isEmpty { out.removeLast() }
            default: out.append(seg)
            }
        }
        return out.joined(separator: "/")
    }
}
