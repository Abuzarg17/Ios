import Foundation

/// Recognises Word files by their contents, whatever they are called or however they were shared.
enum WordFile {

    enum Kind: String {
        /// Word 2007 and later (.docx, .docm, .dotx): converted.
        case docx
        /// Word 97–2003 (.doc): not readable here.
        case doc
        /// A Word file with a password.
        case encrypted
        /// Rich Text Format, often saved as .doc.
        case rtf
        /// A web page saved with a .doc name (some sites and older tools make these): converted.
        case html
        /// An OpenDocument text file (.odt).
        case odt
        /// Not a document this recognises.
        case other
    }

    /// File name extensions that claim to be Word.
    static let extensions: Set<String> = ["docx", "docm", "dotx", "dotm", "doc", "dot"]

    /// MIME types Word files are shared with, as Office registers them, in lowercase.
    static let mimeTypes: Set<String> = [
        "application/msword",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.template",
        "application/vnd.ms-word.document.macroenabled.12",
        "application/vnd.ms-word.template.macroenabled.12",
    ]

    /**
     The type identifiers of Word files, as iOS knows them (Info.plist declares the two macro
     types too, in case iOS doesn't). The document picker and "Open in PrintJet" use these.
     */
    static let typeIdentifiers = [
        "org.openxmlformats.wordprocessingml.document",
        "org.openxmlformats.wordprocessingml.document.macroenabled",
        "org.openxmlformats.wordprocessingml.template",
        "org.openxmlformats.wordprocessingml.template.macroenabled",
        "com.microsoft.word.doc",
    ]

    /// Whether a file shared as [mime] and named [name] claims to be a Word file.
    static func claims(mime: String?, name: String?) -> Bool {
        if let mime {
            let base = mime.lowercased().split(separator: ";", maxSplits: 1, omittingEmptySubsequences: false).first.map {
                $0.trimmingCharacters(in: .whitespaces)
            } ?? ""
            if mimeTypes.contains(base) { return true }
        }
        guard let name, let dot = name.lastIndex(of: ".") else { return false }
        return extensions.contains(name[name.index(after: dot)...].lowercased())
    }

    /// What the file at [url] really is, from its first bytes (and, for zips and OLE files, what is inside).
    static func sniff(_ url: URL) -> Kind {
        guard let handle = try? FileHandle(forReadingFrom: url) else { return .other }
        defer { try? handle.close() }
        let start = (try? handle.read(upToCount: 512)) ?? Data()
        guard start.count >= 4 else { return .other }
        let b = [UInt8](start)
        if b[0] == 0x50, b[1] == 0x4B, b[2] == 3, b[3] == 4 { return zipKind(url) }
        if b.count >= 8, Array(b[0..<8]) == ole { return oleKind(handle) }
        return textKind(latin1(start))
    }

    /// ISO 8859-1, as Kotlin reads the start of the file.
    private static func latin1(_ d: Data) -> String {
        String(String.UnicodeScalarView(d.map { Unicode.Scalar($0) }))
    }

    private static func textKind(_ start: String) -> Kind {
        let skip: Set<Character> = ["\u{FEFF}", "\u{00EF}", "\u{00BB}", "\u{00BF}", " ", "\r", "\n", "\t", "\r\n"]
        let text = String(start.drop(while: { skip.contains($0) }))
        if text.hasPrefix("{\\rtf") { return .rtf }
        let lower = text.lowercased()
        if lower.hasPrefix("<html") || lower.hasPrefix("<!doctype html") || (lower.hasPrefix("<?xml") && lower.contains("<html")) {
            return .html
        }
        return .other
    }

    private static func zipKind(_ url: URL) -> Kind {
        guard let zip = try? ZipArchive(url: url) else { return .other }
        defer { zip.close() }
        if zip.entry("word/document.xml") != nil { return .docx }
        if let types = zip.names.first(where: { $0.lowercased() == "[content_types].xml" }),
           let data = zip.bytes(types, limit: 4 * 1024 * 1024),
           String(decoding: data.prefix(256 * 1024), as: UTF8.self).contains("wordprocessingml.document.main") {
            return .docx
        }
        if zip.entry("mimetype") != nil, let m = zip.bytes("mimetype", limit: 4096),
           String(decoding: m.prefix(100), as: UTF8.self).contains("opendocument.text") {
            return .odt
        }
        return .other
    }

    private static let ole: [UInt8] = [0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1]

    /**
     An OLE compound file is an old .doc, or a newer Word file locked with a password (its contents
     sit in an "EncryptedPackage" stream). The stream names are in the file's directory, in UTF-16,
     so the file is searched for them (its first 64 MB).
     */
    private static func oleKind(_ handle: FileHandle) -> Kind {
        let encrypted = "EncryptedPackage".data(using: .utf16LittleEndian)!
        let word = "WordDocument".data(using: .utf16LittleEndian)!
        var sawWord = false
        var pos: UInt64 = 0
        let limit: UInt64 = 64 << 20
        while pos < limit {
            do { try handle.seek(toOffset: pos) } catch { break }
            guard let chunk = try? handle.read(upToCount: 1 << 16), !chunk.isEmpty else { break }
            if chunk.range(of: encrypted) != nil { return .encrypted }
            if chunk.range(of: word) != nil { sawWord = true }
            if chunk.count < 1 << 16 { break }
            pos += UInt64(chunk.count - encrypted.count)
        }
        return sawWord ? .doc : .other
    }

    /// Why a recognised file can't be converted, in words for the person; nil when it can.
    static func refusal(_ kind: Kind) -> String? {
        switch kind {
        case .docx, .html: return nil
        case .doc: return "This is an older Word file (.doc), which PrintJet can't read yet. In Word or Google Docs, save it as .docx or PDF and share it again."
        case .encrypted: return "This Word file is locked with a password. Open it in Word, remove the password (or save it as PDF) and share it again."
        case .rtf: return "This is a Rich Text file (.rtf), which PrintJet can't read yet. Save it as .docx or PDF and share it again."
        case .odt: return "This is an OpenDocument file (.odt), which PrintJet can't read yet. Save it as .docx or PDF and share it again."
        case .other: return "This file doesn't look like a Word document PrintJet can read."
        }
    }
}
