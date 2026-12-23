import Foundation

/// JSON whose keys keep the order they are written in: the AI fills in a form from top to bottom.
enum JSON: Equatable {
    case null
    case bool(Bool)
    case number(Double)
    case string(String)
    case array([JSON])
    case object([Member])

    struct Member: Equatable {
        var key: String
        var value: JSON
    }

    init(parsing data: Data) throws {
        self.init(any: try JSONSerialization.jsonObject(with: data, options: .fragmentsAllowed))
    }

    private init(any: Any) {
        switch any {
        case let s as String: self = .string(s)
        case let a as [Any]: self = .array(a.map(JSON.init(any:)))
        case let o as [String: Any]: self = .object(o.keys.sorted().map { Member(key: $0, value: JSON(any: o[$0]!)) })
        case let n as NSNumber: self = Self.isBool(n) ? .bool(n.boolValue) : .number(n.doubleValue)
        default: self = .null
        }
    }

    private static func isBool(_ n: NSNumber) -> Bool { String(cString: n.objCType) == "c" || n === (true as NSNumber) || n === (false as NSNumber) }

    subscript(key: String) -> JSON? {
        guard case .object(let members) = self else { return nil }
        return members.first { $0.key == key }?.value
    }

    subscript(index: Int) -> JSON? { items.indices.contains(index) ? items[index] : nil }

    /// Nil for anything but a text, as for null.
    var text: String? { if case .string(let s) = self { s } else { nil } }
    var number: Double? { if case .number(let n) = self { n } else { nil } }
    var flag: Bool? { if case .bool(let b) = self { b } else { nil } }
    var items: [JSON] { if case .array(let a) = self { a } else { [] } }
    var isNull: Bool { self == .null }

    var data: Data {
        var out = Data()
        write(to: &out)
        return out
    }

    private func write(to out: inout Data) {
        switch self {
        case .null: out.append(contentsOf: "null".utf8)
        case .bool(let b): out.append(contentsOf: (b ? "true" : "false").utf8)
        case .number(let n):
            let whole = n.rounded() == n && abs(n) < 1e15
            out.append(contentsOf: (whole ? String(Int64(n)) : n.isFinite ? String(n) : "null").utf8)
        case .string(let s): Self.write(s, to: &out)
        case .array(let a):
            out.append(UInt8(ascii: "["))
            for (i, v) in a.enumerated() {
                if i > 0 { out.append(UInt8(ascii: ",")) }
                v.write(to: &out)
            }
            out.append(UInt8(ascii: "]"))
        case .object(let members):
            out.append(UInt8(ascii: "{"))
            for (i, m) in members.enumerated() {
                if i > 0 { out.append(UInt8(ascii: ",")) }
                Self.write(m.key, to: &out)
                out.append(UInt8(ascii: ":"))
                m.value.write(to: &out)
            }
            out.append(UInt8(ascii: "}"))
        }
    }

    /// In stretches: a document of 20 MB is one text here.
    private static func write(_ s: String, to out: inout Data) {
        var s = s
        out.append(UInt8(ascii: "\""))
        s.withUTF8 { bytes in
            var from = 0
            for (i, b) in bytes.enumerated() where b < 0x20 || b == 0x22 || b == 0x5C {
                out.append(contentsOf: bytes[from..<i])
                from = i + 1
                switch b {
                case 0x22: out.append(contentsOf: "\\\"".utf8)
                case 0x5C: out.append(contentsOf: "\\\\".utf8)
                case 0x0A: out.append(contentsOf: "\\n".utf8)
                case 0x0D: out.append(contentsOf: "\\r".utf8)
                case 0x09: out.append(contentsOf: "\\t".utf8)
                default: out.append(contentsOf: String(format: "\\u%04x", b).utf8)
                }
            }
            out.append(contentsOf: bytes[from...])
        }
        out.append(UInt8(ascii: "\""))
    }
}

extension JSON: ExpressibleByStringLiteral, ExpressibleByBooleanLiteral, ExpressibleByIntegerLiteral, ExpressibleByFloatLiteral,
    ExpressibleByArrayLiteral, ExpressibleByDictionaryLiteral, ExpressibleByNilLiteral {
    init(stringLiteral value: String) { self = .string(value) }
    init(booleanLiteral value: Bool) { self = .bool(value) }
    init(integerLiteral value: Int) { self = .number(Double(value)) }
    init(floatLiteral value: Double) { self = .number(value) }
    init(arrayLiteral elements: JSON...) { self = .array(elements) }
    init(dictionaryLiteral elements: (String, JSON)...) { self = .object(elements.map { Member(key: $0.0, value: $0.1) }) }
    init(nilLiteral: ()) { self = .null }
}

/// The parts of a form the AI fills in ([Claude.extract]): every key must be there, and nothing else.
extension JSON {
    static func form(_ members: KeyValuePairs<String, JSON>) -> JSON {
        [
            "type": "object",
            "properties": .object(members.map { Member(key: $0.key, value: $0.value) }),
            "required": .array(members.map { .string($0.key) }),
            "additionalProperties": false
        ]
    }

    static func list(of item: JSON) -> JSON { ["type": "array", "items": item] }

    static let aText: JSON = ["type": "string"]
    static let aNumber: JSON = ["type": "number"]
    static let aWholeNumber: JSON = ["type": "integer"]
    static let aFlag: JSON = ["type": "boolean"]
    /// What may be missing.
    static let maybeText: JSON = ["type": ["string", "null"]]
    static let maybeNumber: JSON = ["type": ["number", "null"]]

    static func one(of choices: [String]) -> JSON { ["type": "string", "enum": .array(choices.map { .string($0) })] }
}
