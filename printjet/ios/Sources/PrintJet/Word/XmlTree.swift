import Foundation
#if canImport(FoundationXML)
import FoundationXML
#endif

/**
 A parsed XML part of a Word file, as a small tree. Elements and attributes are kept by their local
 name (w:p is "p", r:id is "id"), so Transitional and Strict OOXML read the same. Text is kept in
 order with the elements, so `text` is the DOM's textContent.
 */
final class XmlElement {
    enum Child {
        case element(XmlElement)
        case text(String)
    }

    /// The local name: "p" for w:p.
    let name: String
    /// Attributes by local name. When two share a local name (r:id and w:id), the one whose
    /// qualified name sorts first is kept, so the choice is the same on every run.
    let attributes: [String: String]
    private(set) var children: [Child] = []
    /// The child elements, in order.
    private(set) var kids: [XmlElement] = []

    init(name: String, attributes: [String: String] = [:]) {
        self.name = name
        self.attributes = attributes
    }

    func append(_ e: XmlElement) {
        children.append(.element(e))
        kids.append(e)
    }

    func appendText(_ s: String) {
        if case .text(let last)? = children.last {
            children[children.count - 1] = .text(last + s)
        } else {
            children.append(.text(s))
        }
    }

    /// The text inside this element and its descendants.
    var text: String {
        if children.count == 1, case .text(let s) = children[0] { return s }
        var out = ""
        collectText(&out)
        return out
    }

    private func collectText(_ out: inout String) {
        for c in children {
            switch c {
            case .text(let s): out += s
            case .element(let e): e.collectText(&out)
            }
        }
    }

    func kids(_ name: String) -> [XmlElement] { kids.filter { $0.name == name } }

    func kid(_ name: String) -> XmlElement? { kids.first { $0.name == name } }

    /// The first descendant (depth first) named [name].
    func find(_ name: String) -> XmlElement? {
        for k in kids {
            if k.name == name { return k }
            if let f = k.find(name) { return f }
        }
        return nil
    }

    /// Every descendant named [name], in document order.
    func findAll(_ name: String) -> [XmlElement] {
        var out: [XmlElement] = []
        collect(name, &out)
        return out
    }

    private func collect(_ name: String, _ out: inout [XmlElement]) {
        for k in kids {
            if k.name == name { out.append(k) }
            k.collect(name, &out)
        }
    }

    func attr(_ name: String) -> String? { attributes[name] }

    /// w:val.
    func v() -> String? { attr("val") }

    /// A child's w:val.
    func kv(_ name: String) -> String? { kid(name)?.v() }

    /**
     An on/off property (ST_OnOff): nil when the element is absent, otherwise false for val="0",
     "false", "off" or "none" and true for anything else, including no val at all.
     */
    func flag(_ name: String) -> Bool? {
        guard let e = kid(name) else { return nil }
        switch e.v()?.lowercased() {
        case "0", "false", "off", "none": return false
        default: return true
        }
    }

    /// A measure attribute as a number; "12pt", "1in", "5mm" and "50%" forms are understood too.
    func num(_ name: String) -> Double? { WordMeasure.parse(attr(name)) }
}

enum WordMeasure {
    /// A number, or a universal measure ("12pt", "1in"…) in twips, or "50%" as 50.
    static func parse(_ s: String?) -> Double? {
        guard let s else { return nil }
        let t = s.trimmingCharacters(in: .whitespacesAndNewlines)
        if t.isEmpty { return nil }
        if let d = Double(t) { return d.isFinite ? d : nil }
        if t.hasSuffix("%") {
            guard let d = Double(t.dropLast().trimmingCharacters(in: .whitespaces)), d.isFinite else { return nil }
            return d
        }
        guard t.count >= 3 else { return nil }
        let unit = String(t.suffix(2))
        guard let n = Double(t.dropLast(2).trimmingCharacters(in: .whitespaces)), n.isFinite else { return nil }
        switch unit {
        case "pt": return n * 20
        case "in": return n * 1440
        case "mm": return n * 1440 / 25.4
        case "cm": return n * 1440 / 2.54
        case "pc", "pi": return n * 240
        default: return nil
        }
    }

    /// Twentieths of a point (dxa) to points.
    static func twips(_ v: Double?) -> Double? { v.map { $0 / 20 } }

    /// English Metric Units to points.
    static func emu(_ v: Double?) -> Double? { v.map { $0 / 12700 } }
}

enum Xml {
    /// Deeper than this, a part is refused: the converter walks the tree recursively, and real
    /// Word files are a few dozen levels deep at most.
    static let maxDepth = 160

    /// "w:p" -> "p".
    static func localName(_ q: String) -> String {
        guard let colon = q.lastIndex(of: ":") else { return q }
        return String(q[q.index(after: colon)...])
    }

    /**
     Parses [data]; nil when it isn't well-formed, nests too deep or has a DTD. Word parts never
     have a DTD, and entity tricks (billion laughs, external files) live there, so any part
     with one is refused before parsing; external entities are never resolved either.
     */
    static func parse(_ data: Data) -> XmlElement? {
        for marker in ["<!DOCTYPE", "<!ENTITY"] {
            if data.range(of: Data(marker.utf8)) != nil { return nil }
            if data.range(of: marker.data(using: .utf16LittleEndian)!) != nil { return nil }
            if data.range(of: marker.data(using: .utf16BigEndian)!) != nil { return nil }
        }
        let builder = XmlBuilder()
        let parser = XMLParser(data: data)
        parser.shouldProcessNamespaces = true
        parser.shouldReportNamespacePrefixes = false
        parser.shouldResolveExternalEntities = false
        parser.delegate = builder
        guard parser.parse(), !builder.failed, let root = builder.root else { return nil }
        return root
    }
}

private final class XmlBuilder: NSObject, XMLParserDelegate {
    var root: XmlElement?
    var failed = false
    private var stack: [XmlElement] = []

    func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?,
                qualifiedName qName: String?, attributes attributeDict: [String: String] = [:]) {
        if stack.count >= Xml.maxDepth {
            failed = true
            parser.abortParsing()
            return
        }
        var attrs: [String: String] = [:]
        for key in attributeDict.keys.sorted() {
            let local = Xml.localName(key)
            if attrs[local] == nil { attrs[local] = attributeDict[key] }
        }
        let e = XmlElement(name: Xml.localName(elementName), attributes: attrs)
        if let parent = stack.last {
            parent.append(e)
        } else if root == nil {
            root = e
        }
        stack.append(e)
    }

    func parser(_ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?, qualifiedName qName: String?) {
        _ = stack.popLast()
    }

    func parser(_ parser: XMLParser, foundCharacters string: String) {
        stack.last?.appendText(string)
    }

    func parser(_ parser: XMLParser, foundCDATA CDATABlock: Data) {
        stack.last?.appendText(String(decoding: CDATABlock, as: UTF8.self))
    }

    func parser(_ parser: XMLParser, parseErrorOccurred parseError: Error) {
        failed = true
    }
}
