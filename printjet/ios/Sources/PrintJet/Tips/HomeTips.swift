import Foundation

/// What is good to know about a tool: a line, a drawing of the way there in [steps], and the tool to start.
enum HomeTip: String, CaseIterable, Identifiable {
    case idCard, count, maths, addText, markUp, getText, signByHand, signByPhoto, hide

    var id: String { rawValue }

    var title: String {
        switch self {
        case .idCard: "Both sides on one page"
        case .count: "Count without losing track"
        case .maths: "See how it is solved"
        case .addText: "Fill in any paper form"
        case .markUp: "Point at what matters"
        case .getText: "Don't type it again"
        case .signByHand: "Sign with your finger"
        case .signByPhoto: "Use your signature on paper"
        case .hide: "Share without the private part"
        }
    }

    var text: String {
        switch self {
        case .idCard: "Take the front, then the back. They come out in their real size, ready to print."
        case .count: "Photograph screws, pills or boxes from above. Each one gets a mark you can correct."
        case .maths: "Photograph one exercise at a time, close up. You get the result and the way to it."
        case .addText: "Scan the form, tap where the answer belongs and type. No pen, no second try."
        case .markUp: "Draw or highlight on the page with your finger, then share it with your marks."
        case .getText: "PrintJet reads the words on a photo or a scan. Copy them, or correct them first."
        case .signByHand: "Draw your signature once. After that it is one tap away for every document."
        case .signByPhoto: "Sign a white sheet and photograph it. PrintJet takes away the paper and keeps the ink."
        case .hide: "Draw over account numbers or addresses. They are covered in the copy you send."
        }
    }

    var action: ToolAction {
        switch self {
        case .idCard: .tool(.idCard)
        case .count: .tool(.count)
        case .maths: .tool(.maths)
        case .addText: .part(.addText)
        case .markUp: .part(.markUp)
        case .getText: .tool(.text)
        case .signByHand, .signByPhoto: .tool(.sign)
        case .hide: .part(.hide)
        }
    }

    /// The tab its tool is on.
    var section: ToolSection {
        switch self {
        case .idCard, .count, .maths: .scan
        default: .edit
        }
    }

    /// SF Symbols, from left to right.
    var steps: [String] {
        switch self {
        case .idCard: ["camera", "person.text.rectangle", "doc.text"]
        case .count: ["camera", "hand.tap", "number"]
        case .maths: ["camera", "plus.forwardslash.minus", "function"]
        case .addText: ["doc.text", "hand.tap", "textformat"]
        case .markUp: ["doc.text", "highlighter", "square.and.arrow.up"]
        case .getText: ["camera", "text.viewfinder", "doc.on.doc"]
        case .signByHand: ["scribble", "hand.tap", "doc.text"]
        case .signByPhoto: ["pencil", "camera", "signature"]
        case .hide: ["rectangle.dashed", "eye.slash", "square.and.arrow.up"]
        }
    }
}

/// Which tips are shown: all until they are closed one by one, or hidden together; "Show tips" brings all back.
struct HomeTips: Equatable {
    private(set) var closed: Set<String>

    init(closed: [String] = []) { self.closed = Set(closed) }

    /// Those whose tool this copy of PrintJet has.
    private var open: [HomeTip] { HomeTip.allCases.filter { $0.action.isHere && !closed.contains($0.rawValue) } }

    var anyOpen: Bool { !open.isEmpty }

    /// The open ones, those of [section] first.
    func of(_ section: ToolSection) -> [HomeTip] { open.filter { $0.section == section } + open.filter { $0.section != section } }

    mutating func close(_ tip: HomeTip) { closed.insert(tip.rawValue) }

    mutating func show(_ all: Bool) { closed = all ? [] : Set(HomeTip.allCases.map(\.rawValue)) }

    /// The place in the list after the tip at [at]; the first again after the last.
    static func next(_ at: Int, of count: Int) -> Int { count < 1 ? 0 : (at + 1) % count }
}

/// The tab of All tools that was open last.
enum LastSection {
    static let key = "toolsTab"

    static func of(_ kept: String?) -> ToolSection { ToolSection.here.first { $0.rawValue == kept } ?? ToolSection.here.first ?? .scan }

    static var now: ToolSection {
        get { of(UserDefaults.standard.string(forKey: key)) }
        set { UserDefaults.standard.set(newValue.rawValue, forKey: key) }
    }
}
