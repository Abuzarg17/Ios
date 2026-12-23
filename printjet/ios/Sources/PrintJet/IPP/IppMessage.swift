import Foundation

/*
 IPP/1.1 messages (RFC 8010 encoding, RFC 8011 operations), the same requests the Android app
 sends (printjet/app/.../IppPrinter.kt and IppQuery.kt). Foundation only, so Tests/IppChecks can
 build it with plain swiftc.
 */

enum IppTag {
    // Delimiters: each starts a group of attributes.
    static let operationGroup: UInt8 = 0x01
    static let jobGroup: UInt8 = 0x02
    static let end: UInt8 = 0x03
    static let printerGroup: UInt8 = 0x04
    // Values.
    static let integer: UInt8 = 0x21
    static let boolean: UInt8 = 0x22
    static let enumValue: UInt8 = 0x23
    static let resolution: UInt8 = 0x32
    static let rangeOfInteger: UInt8 = 0x33
    static let beginCollection: UInt8 = 0x34
    static let endCollection: UInt8 = 0x37
    static let text: UInt8 = 0x41
    static let name: UInt8 = 0x42
    static let keyword: UInt8 = 0x44
    static let uri: UInt8 = 0x45
    static let charset: UInt8 = 0x47
    static let language: UInt8 = 0x48
    static let mimeType: UInt8 = 0x49
    static let memberName: UInt8 = 0x4A
}

enum IppOperation: UInt16 {
    case printJob = 0x0002
    case validateJob = 0x0004
    case createJob = 0x0005
    case sendDocument = 0x0006
    case cancelJob = 0x0008
    case getJobAttributes = 0x0009
    case getJobs = 0x000A
    case getPrinterAttributes = 0x000B
}

/// Builds one request: the header, the operation attributes every request starts with, then
/// whatever is added. [encoded] ends it.
struct IppRequest {
    private(set) var bytes: [UInt8] = []
    /// Where the job-id's four value bytes are, so a request written ahead (Send-Document before
    /// Create-Job has answered) can be given the real id in place.
    private(set) var jobIDValueOffset: Int?

    /// A request for one job carries [jobID] right after printer-uri: the target comes before
    /// the other operation attributes (RFC 8011 §4.1.5).
    init(_ operation: IppOperation, printerURI: String, jobID: Int? = nil, version: UInt16 = 0x0101, requestID: UInt32 = 1) {
        u16(version)
        u16(operation.rawValue)
        u32(requestID)
        bytes.append(IppTag.operationGroup)
        string(IppTag.charset, "attributes-charset", "utf-8")
        string(IppTag.language, "attributes-natural-language", "en")
        string(IppTag.uri, "printer-uri", printerURI)
        if let jobID {
            integer("job-id", Int32(clamping: jobID))
            jobIDValueOffset = bytes.count - 4
        }
        string(IppTag.name, "requesting-user-name", "PrintJet")
    }

    mutating func group(_ tag: UInt8) { bytes.append(tag) }

    mutating func string(_ tag: UInt8, _ name: String, _ value: String) {
        let n = Array(name.utf8), v = Array(value.utf8)
        bytes.append(tag)
        u16(UInt16(n.count)); bytes += n
        u16(UInt16(min(v.count, 0xFFFF))); bytes += v.prefix(0xFFFF)
    }

    /// A list of keywords: the name on the first value only (RFC 8010 §3.1.5).
    mutating func keywords(_ name: String, _ values: [String]) {
        for (i, v) in values.enumerated() { string(IppTag.keyword, i == 0 ? name : "", v) }
    }

    mutating func integer(_ name: String, _ value: Int32, tag: UInt8 = IppTag.integer) {
        let n = Array(name.utf8)
        bytes.append(tag)
        u16(UInt16(n.count)); bytes += n
        u16(4); u32(UInt32(bitPattern: value))
    }

    mutating func boolean(_ name: String, _ value: Bool) {
        let n = Array(name.utf8)
        bytes.append(IppTag.boolean)
        u16(UInt16(n.count)); bytes += n
        u16(1); bytes.append(value ? 1 : 0)
    }

    var encoded: Data { Data(bytes + [IppTag.end]) }

    /// A job-id as its four value bytes, to write over [jobIDValueOffset].
    static func jobIDBytes(_ id: Int) -> [UInt8] {
        let v = UInt32(bitPattern: Int32(clamping: id))
        return [UInt8(v >> 24), UInt8((v >> 16) & 0xFF), UInt8((v >> 8) & 0xFF), UInt8(v & 0xFF)]
    }

    private mutating func u16(_ v: UInt16) { bytes += [UInt8(v >> 8), UInt8(v & 0xFF)] }
    private mutating func u32(_ v: UInt32) { bytes += [UInt8(v >> 24), UInt8((v >> 16) & 0xFF), UInt8((v >> 8) & 0xFF), UInt8(v & 0xFF)] }
}

/// One attribute value as read from a response.
enum IppValue: Equatable {
    case integer(Int)
    case boolean(Bool)
    case string(String)
    case resolution(x: Int, y: Int, perInch: Bool)
    case range(Int, Int)
    case collection
    case other

    var intValue: Int? { if case .integer(let v) = self { v } else { nil } }
    var stringValue: String? { if case .string(let v) = self { v } else { nil } }
    var boolValue: Bool? {
        switch self {
        case .boolean(let v): v
        case .integer(let v): v != 0
        default: nil
        }
    }
}

/// A decoded response: status and every attribute, all groups together, in order.
struct IppResponse {
    var version: UInt16
    var status: UInt16
    var requestID: UInt32
    var attributes: [String: [IppValue]]
    /// Each job group on its own (Get-Jobs answers one per job).
    var jobs: [[String: [IppValue]]] = []

    var ok: Bool { status <= 0x00FF }

    func strings(_ name: String) -> [String] { (attributes[name] ?? []).compactMap(\.stringValue) }
    func ints(_ name: String) -> [Int] { (attributes[name] ?? []).compactMap(\.intValue) }
    func string(_ name: String) -> String? { strings(name).first.flatMap { $0.isEmpty ? nil : $0 } }
    func int(_ name: String) -> Int? { ints(name).first }
    func bool(_ name: String) -> Bool? { attributes[name]?.first?.boolValue }

    /// Reads [data]; nil if it is too short or cut off inside the header. A body cut off later
    /// keeps what was read before the cut, as the Android parser does.
    static func parse(_ data: Data) -> IppResponse? {
        let b = [UInt8](data)
        guard b.count >= 8 else { return nil }
        func u16(_ i: Int) -> Int { Int(b[i]) << 8 | Int(b[i + 1]) }
        var out = IppResponse(
            version: UInt16(u16(0)), status: UInt16(u16(2)),
            requestID: UInt32(u16(4)) << 16 | UInt32(u16(6)), attributes: [:])
        var i = 8
        var current = ""
        var group: UInt8 = 0
        // Inside a collection (media-col and the like): skipped, but nesting is followed.
        var depth = 0
        while i < b.count {
            let tag = b[i]
            i += 1
            if tag == IppTag.end { break }
            if tag < 0x10 {
                group = tag
                if tag == IppTag.jobGroup { out.jobs.append([:]) }
                continue
            }
            guard i + 2 <= b.count else { break }
            let nameLen = u16(i)
            i += 2
            guard i + nameLen + 2 <= b.count else { break }
            let name = nameLen == 0 ? "" : String(decoding: b[i..<i + nameLen], as: UTF8.self)
            i += nameLen
            let valueLen = u16(i)
            i += 2
            guard i + valueLen <= b.count else { break }
            let raw = Array(b[i..<i + valueLen])
            i += valueLen

            if tag == IppTag.beginCollection {
                if depth == 0 {
                    if !name.isEmpty { current = name }
                    out.attributes[current, default: []].append(.collection)
                }
                depth += 1
                continue
            }
            if tag == IppTag.endCollection { depth = max(0, depth - 1); continue }
            if depth > 0 { continue }
            if !name.isEmpty { current = name }
            guard !current.isEmpty else { continue }
            let value = decode(tag, raw)
            out.attributes[current, default: []].append(value)
            if group == IppTag.jobGroup, !out.jobs.isEmpty {
                out.jobs[out.jobs.count - 1][current, default: []].append(value)
            }
        }
        return out
    }

    private static func decode(_ tag: UInt8, _ raw: [UInt8]) -> IppValue {
        func int32(_ at: Int) -> Int {
            Int(Int32(bitPattern: UInt32(raw[at]) << 24 | UInt32(raw[at + 1]) << 16 | UInt32(raw[at + 2]) << 8 | UInt32(raw[at + 3])))
        }
        switch tag {
        case IppTag.integer, IppTag.enumValue:
            return raw.count == 4 ? .integer(int32(0)) : .other
        case IppTag.boolean:
            return .boolean(raw.first.map { $0 != 0 } ?? false)
        case IppTag.resolution:
            return raw.count == 9 ? .resolution(x: int32(0), y: int32(4), perInch: raw[8] == 3) : .other
        case IppTag.rangeOfInteger:
            return raw.count == 8 ? .range(int32(0), int32(4)) : .other
        case 0x35...0x36:
            // text/name with language: the language, then the text, each after a two-byte length
            // (RFC 8010 §3.9). Read whole, a job-name or user name never matched what was sent.
            if raw.count >= 4 {
                let at = 2 + (Int(raw[0]) << 8 | Int(raw[1]))
                if raw.count >= at + 2 {
                    let end = at + 2 + (Int(raw[at]) << 8 | Int(raw[at + 1]))
                    if raw.count >= end { return .string(String(decoding: raw[(at + 2)..<end], as: UTF8.self)) }
                }
            }
            return .string(String(decoding: raw, as: UTF8.self))
        case 0x30, 0x40...0x49:
            // octetString, text/name without language, keyword, uri, charset, mime…
            return .string(String(decoding: raw, as: UTF8.self))
        default:
            return .other
        }
    }
}

enum IppStatus {
    static let versionNotSupported: UInt16 = 0x0503
    static let operationNotSupported: UInt16 = 0x0501
    static let attributesNotSupported: UInt16 = 0x040B
    /// Cancel-Job on a job that has already finished (or can't be stopped now).
    static let notPossible: UInt16 = 0x0404
    static let notFound: UInt16 = 0x0406

    /// The same wording as the Android app.
    static func name(_ code: UInt16) -> String {
        switch code {
        case 0x0000: "successful-ok"
        case 0x0001: "successful-ok, some settings ignored"
        case 0x0002: "successful-ok, conflicting settings resolved"
        case 0x0400: "bad request"
        case 0x0401: "forbidden"
        case 0x0402: "sign-in required"
        case 0x0403: "not authorized"
        case 0x0404: "not possible"
        case 0x0406: "printer path not found"
        case 0x0408: "document too large"
        case 0x040A: "document format not supported"
        case 0x040B: "settings not supported"
        case 0x0500: "printer internal error"
        case 0x0501: "operation not supported"
        case 0x0502: "service unavailable"
        case 0x0503: "IPP version not supported"
        case 0x0504: "device error"
        case 0x0505: "temporary error, try again"
        case 0x0506: "not accepting jobs"
        case 0x0507: "printer busy"
        default: String(format: "status 0x%04X", code)
        }
    }
}
