import Foundation

/// What must be right about the paper before the camera takes the photo by itself.
enum CameraOutline {
    /// Edges aren't looked for.
    case none
    /// Paper that fills most of the picture.
    case page
    /// What lies in the frame on the screen.
    case card, passport
}

/**
 What the camera is used for. Those with a tool are the strip under the picture, in this order; the
 last two are for tools that only want paper, or a photo as it is.
 */
enum CameraMode: String, CaseIterable, Identifiable {
    case qr, documents, idCard, passport, signature, receipt, area, count, maths
    case paper, photo

    var id: Self { self }

    var label: String {
        switch self {
        case .qr: "QR code"
        case .documents: "Documents"
        case .idCard: "ID card"
        case .passport: "Passport"
        case .signature: "Signature"
        case .receipt: "Receipt"
        case .area: "Area"
        case .count: "Count"
        case .maths: "Math"
        case .paper: "Paper"
        case .photo: "Photo"
        }
    }

    var tool: Tool? {
        switch self {
        case .qr: .qr
        case .documents: .docScan
        case .idCard, .passport: .idCard
        case .signature: .sign
        case .receipt: .receipt
        case .area: .measure
        case .count: .count
        case .maths: .maths
        case .paper, .photo: nil
        }
    }

    var part: Shortcut? { self == .passport ? .passport : nil }

    var outline: CameraOutline {
        switch self {
        case .documents, .signature, .receipt, .paper: .page
        case .idCard: .card
        case .passport: .passport
        case .qr, .area, .count, .maths, .photo: .none
        }
    }

    /// What to do, when the camera doesn't look for edges.
    var hint: String {
        switch self {
        case .documents, .paper: "Show the whole page."
        case .idCard: "Lay the card in the frame."
        case .passport: "Lay the open passport in the frame, its fold on the line."
        case .signature: "Show the paper with the signature."
        case .receipt: "Show the whole receipt."
        case .area: "Show all of it, with a sheet or a card of known size beside it."
        case .count: "Show all the things to count."
        case .maths: "Put the frame around one exercise."
        case .qr, .photo: ""
        }
    }

    /// Zoom and the grid.
    var zooms: Bool { looks || self == .photo }

    /// The quality of documents can be chosen.
    var quality: Bool { self == .documents }

    var gallery: Bool { self == .documents || self == .signature }

    /// Auto and Manual, and the edges in the live picture.
    var looks: Bool { outline != .none }

    /// Its photos are cut to the paper before the tool gets them; the others' tools do that themselves, or don't want it.
    var straightens: Bool { self == .paper || self == .receipt }

    /// The strip: the modes whose tools this copy has.
    static func strip(_ has: (Tool) -> Bool) -> [CameraMode] { allCases.filter { $0.tool.map(has) == true } }

    static func of(_ tool: Tool, _ part: Shortcut?) -> CameraMode? { allCases.first { $0.tool == tool && $0.part == part } }
}
