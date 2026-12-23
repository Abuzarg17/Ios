import Foundation
#if canImport(CoreGraphics)
import CoreGraphics
#endif

/// One address tried when checking a printer, for its details screen.
struct AddressCheck: Hashable {
    var url: URL
    var ok: Bool
    var date: Date
    /// Why it didn't answer, when known ("timed out after 4 s").
    var detail: String? = nil
    /// False for an address not asked because an earlier one answered.
    var tried = true
}

/// A printer found with Bonjour or added by IP address.
struct Printer: Identifiable, Hashable, Codable {
    /// Bonjour service name, or "manual:<host>" for printers added by IP.
    var id: String
    var name: String
    /// Where UIPrinter sends jobs: ipps://Name._ipps._tcp.local. for Bonjour printers.
    var url: URL
    var location: String?
    var model: String?
    var color: Bool?
    var duplex: Bool?
    var formats: [String]
    var isManual: Bool
    /// Other ways to reach the same printer, tried when [url] doesn't answer: its other Bonjour
    /// service (ipp next to ipps) and its IP address, ipp://192.168.1.20:631/ipp/print.
    var alternates: [URL]? = nil
    /// The printer's own UUID, when it advertises one: which physical printer this is.
    var uuid: String? = nil
    /// The name its owner gave it (PrinterNames), if any.
    var nickname: String? = nil

    /// The name to show: the owner's, or the printer's own. [name] stays the printer's own,
    /// which tells its model.
    var displayName: String { nickname ?? name }

    /// Every address, the Bonjour one first, without repeats.
    var allURLs: [URL] {
        var seen = Set<String>()
        return ([url] + (alternates ?? [])).filter { seen.insert($0.absoluteString).inserted }
    }

    /// "Colour · Two-sided · PDF" from what the printer advertised.
    var capabilities: String {
        var parts: [String] = []
        if let color { parts.append(color ? "Colour" : "Black & white") }
        if duplex == true { parts.append("Two-sided") }
        if formats.contains("application/pdf") { parts.append("PDF") }
        else if formats.contains("image/urf") || formats.contains("image/pwg-raster") { parts.append("AirPrint") }
        return parts.joined(separator: " · ")
    }

    var subtitle: String {
        // The model first when a nickname stands in its place. A printer added by IP is named
        // after its address, so that isn't said twice.
        var parts = [nickname == nil ? nil : name, isManual ? url.host : nil, location].compactMap { $0 }
        if parts.count > 1, parts[0] == parts[1] { parts.removeFirst() }
        return parts.joined(separator: " · ")
    }
}

/// Paper sizes, in points (1/72 inch), portrait.
enum Paper: String, CaseIterable, Identifiable, Codable {
    case a4, letter, legal, a5, a6, b5, photo4x6, photo5x7, photo3_5x5, photo8x10

    var id: String { rawValue }

    var label: String {
        switch self {
        case .a4: "A4"
        case .letter: "Letter"
        case .legal: "Legal"
        case .a5: "A5"
        case .a6: "A6"
        case .b5: "B5"
        case .photo4x6: "4×6 in photo"
        case .photo5x7: "5×7 in photo"
        case .photo3_5x5: "3.5×5 in photo"
        case .photo8x10: "8×10 in"
        }
    }

    var detail: String {
        switch self {
        case .a4: "210 × 297 mm"
        case .letter: "8.5 × 11 in"
        case .legal: "8.5 × 14 in"
        case .a5: "148 × 210 mm"
        case .a6: "105 × 148 mm"
        case .b5: "182 × 257 mm"
        case .photo4x6: "10 × 15 cm"
        case .photo5x7: "13 × 18 cm"
        case .photo3_5x5: "9 × 13 cm"
        case .photo8x10: "20 × 25 cm"
        }
    }

    var size: CGSize {
        switch self {
        case .a4: CGSize(width: 595, height: 842)
        case .letter: CGSize(width: 612, height: 792)
        case .legal: CGSize(width: 612, height: 1008)
        case .a5: CGSize(width: 420, height: 595)
        case .a6: CGSize(width: 298, height: 420)
        case .b5: CGSize(width: 516, height: 729)
        case .photo4x6: CGSize(width: 288, height: 432)
        case .photo5x7: CGSize(width: 360, height: 504)
        case .photo3_5x5: CGSize(width: 252, height: 360)
        case .photo8x10: CGSize(width: 576, height: 720)
        }
    }

    var isPhoto: Bool { [.photo4x6, .photo5x7, .photo3_5x5, .photo8x10].contains(self) }

    static var localDefault: Paper {
        let letterRegions: Set<String> = ["US", "CA", "MX", "PH", "CL", "CO", "VE", "GT", "PR"]
        return letterRegions.contains(Locale.current.region?.identifier ?? "") ? .letter : .a4
    }
}

/// Which source pages print.
enum PageSet: String, Codable, CaseIterable, Identifiable {
    case all, odd, even, selected, range
    var id: String { rawValue }
    var label: String {
        switch self {
        case .all: "All"
        case .odd: "Odd pages"
        case .even: "Even pages"
        case .selected: "Selected"
        case .range: "Range"
        }
    }
}

/// How pages are arranged on sheets.
enum Layout: Codable, Hashable, Identifiable {
    case single
    case nUp(Int)      // 2, 4, 6 or 9 pages on one sheet
    case poster(Int)   // one page spread over k×k sheets
    case booklet       // folded A5 booklet from A4 (always two-sided)

    var id: String { label }

    static let all: [Layout] = [.single, .nUp(2), .nUp(4), .nUp(6), .nUp(9), .poster(2), .poster(3), .poster(4), .booklet]

    var label: String {
        switch self {
        case .single: "One page per sheet"
        case .nUp(let n): "\(n) pages per sheet"
        case .poster(let k): "Poster on \(k)×\(k) sheets"
        case .booklet: "Booklet"
        }
    }

    var isPoster: Bool { if case .poster = self { true } else { false } }

    var short: String {
        switch self {
        case .single: "Single"
        case .nUp(let n): "\(n) in 1"
        case .poster(let k): "Poster \(k)×\(k)"
        case .booklet: "Booklet"
        }
    }
}

/// Two-sided printing: by the printer, or by turning the stack over by hand.
enum Sides: String, Codable, CaseIterable, Identifiable {
    case one, printer, manual
    var id: String { rawValue }
    var label: String {
        switch self {
        case .one: "One side only"
        case .printer: "Both sides (printer)"
        case .manual: "Both sides (turn over by hand)"
        }
    }
    var short: String {
        switch self {
        case .one: "One side"
        case .printer: "Two-sided"
        case .manual: "Two-sided by hand"
        }
    }
}

enum FlipEdge: String, Codable, CaseIterable, Identifiable {
    case long, short
    var id: String { rawValue }
    var label: String { self == .long ? "Flip on long edge (like a book)" : "Flip on short edge (like a notepad)" }
}

/// How a page or photo fills its space.
enum Scaling: String, Codable, CaseIterable, Identifiable {
    case fit, crop, stretch
    var id: String { rawValue }
    var label: String {
        switch self {
        case .fit: "Scale to fit"
        case .crop: "Crop to fill"
        case .stretch: "Stretch to fit"
        }
    }
    var short: String {
        switch self {
        case .fit: "Fit"
        case .crop: "Fill"
        case .stretch: "Stretch"
        }
    }
}

enum Orientation: String, Codable, CaseIterable, Identifiable {
    case auto, portrait, landscape
    var id: String { rawValue }
    var label: String { rawValue.capitalized }
}

enum Margins: String, Codable, CaseIterable, Identifiable {
    case none, narrow, normal
    var id: String { rawValue }
    var label: String {
        switch self {
        case .none: "No margins"
        case .narrow: "Narrow (5 mm)"
        case .normal: "Normal (12 mm)"
        }
    }
    var points: CGFloat {
        switch self {
        case .none: 0
        case .narrow: 14
        case .normal: 34
        }
    }
}

enum Position: String, Codable, CaseIterable, Identifiable {
    case center, top
    var id: String { rawValue }
    var label: String { self == .center ? "Centre" : "Top" }
}

/// Print size for photos. Fixed sizes can repeat to fill the sheet, e.g. passport photos.
enum ImageSize: String, Codable, CaseIterable, Identifiable {
    case fullPage, s8x10, s6x8, s5x7, s4x6, s3_5x5, wallet, idCard, passport2x2, passport35x45
    case photo50x70, photo33x48, photo35x35
    var id: String { rawValue }

    /// Sizes offered in the photo-size list; the rest are used by the passport maker.
    static let printSizes: [ImageSize] = [.fullPage, .s8x10, .s6x8, .s5x7, .s4x6, .s3_5x5, .wallet, .idCard, .passport2x2, .passport35x45]

    var label: String {
        switch self {
        case .fullPage: "Full page"
        case .s8x10: "8×10 in (20×25 cm)"
        case .s6x8: "6×8 in (15×20 cm)"
        case .s5x7: "5×7 in (13×18 cm)"
        case .s4x6: "4×6 in (10×15 cm)"
        case .s3_5x5: "3.5×5 in (9×13 cm)"
        case .wallet: "Wallet 2.5×3.5 in"
        case .idCard: "ID card 54×86 mm"
        case .passport2x2: "Passport 2×2 in (US, India)"
        case .passport35x45: "Passport 35×45 mm (EU, UK)"
        case .photo50x70: "Photo 50×70 mm (Canada)"
        case .photo33x48: "Photo 33×48 mm (China)"
        case .photo35x35: "Photo 35×35 mm"
        }
    }

    var short: String {
        switch self {
        case .fullPage: "Full page"
        case .idCard: "ID card"
        case .passport2x2: "Passport 2×2"
        case .passport35x45: "Passport 35×45"
        case .wallet: "Wallet"
        case .photo50x70: "50×70 mm"
        case .photo33x48: "33×48 mm"
        case .photo35x35: "35×35 mm"
        default: label.components(separatedBy: " ").first ?? label
        }
    }

    /// Portrait size in points, or nil for full page.
    var size: CGSize? {
        let inch: CGFloat = 72, mm: CGFloat = 72 / 25.4
        switch self {
        case .fullPage: return nil
        case .s8x10: return CGSize(width: 8 * inch, height: 10 * inch)
        case .s6x8: return CGSize(width: 6 * inch, height: 8 * inch)
        case .s5x7: return CGSize(width: 5 * inch, height: 7 * inch)
        case .s4x6: return CGSize(width: 4 * inch, height: 6 * inch)
        case .s3_5x5: return CGSize(width: 3.5 * inch, height: 5 * inch)
        case .wallet: return CGSize(width: 2.5 * inch, height: 3.5 * inch)
        case .idCard: return CGSize(width: 54 * mm, height: 86 * mm)
        case .passport2x2: return CGSize(width: 2 * inch, height: 2 * inch)
        case .passport35x45: return CGSize(width: 35 * mm, height: 45 * mm)
        case .photo50x70: return CGSize(width: 50 * mm, height: 70 * mm)
        case .photo33x48: return CGSize(width: 33 * mm, height: 48 * mm)
        case .photo35x35: return CGSize(width: 35 * mm, height: 35 * mm)
        }
    }
}

enum ColorMode: String, Codable, CaseIterable, Identifiable {
    case color, grayscale
    var id: String { rawValue }
    var label: String { self == .color ? "Colour" : "Grayscale" }
}

enum Quality: String, Codable, CaseIterable, Identifiable {
    case normal, best
    var id: String { rawValue }
    var label: String { self == .normal ? "Normal" : "Best" }
}

enum PaperType: String, Codable, CaseIterable, Identifiable {
    case plain, photo
    var id: String { rawValue }
    var label: String { self == .plain ? "Plain paper" : "Photo paper" }
}

struct PrintOptions: Codable, Equatable {
    var copies = 1
    var collate = true

    var pageSet = PageSet.all
    var range = ""
    var reverse = false

    var layout = Layout.single
    var borderLines = false

    var sides = Sides.one
    var flip = FlipEdge.long
    /// Manual two-sided: print the backs last-to-first, which most printers need.
    var reverseBacks = true
    /// Manual two-sided: turn the backs 180° when they come out upside down.
    var rotateBacks = false

    var imageSize = ImageSize.fullPage
    var fillSheet = false
    var scaling = Scaling.fit
    var orientation = Orientation.auto
    var margins = Margins.narrow
    var position = Position.center

    var paper = Paper.localDefault
    var paperType = PaperType.plain
    var quality = Quality.normal
    var color = ColorMode.color

    var isTwoSided: Bool { sides != .one || layout == .booklet }

    /**
     The settings a newly opened document starts with (every way a document opens, and each new
     share in the share extension). Kept from the last time they were set: paper size, quality and
     colour (Settings' Default paper is the same value), everything on Size and layout except
     filling the sheet with copies, the binding and turning-over choices for two-sided by hand,
     and collate. Back to the defaults: copies, which pages, reverse order, pages per sheet,
     posters and booklets, border lines, two-sided, photo paper and filling the sheet. The owner
     printed on photo paper, 9 to a sheet, two-sided by hand, and the next Word file from WhatsApp
     came up the same way. Checked field by field in Tests/SettingsChecks.
     */
    func forNewDocument() -> PrintOptions {
        let fresh = PrintOptions()
        var o = self
        // One-off choices, for the document they were made for.
        o.copies = fresh.copies
        o.pageSet = fresh.pageSet
        o.range = fresh.range
        o.reverse = fresh.reverse
        o.layout = fresh.layout
        o.borderLines = fresh.borderLines
        o.sides = fresh.sides
        o.paperType = fresh.paperType
        o.fillSheet = fresh.fillSheet
        return o
    }
}

struct HistoryEntry: Identifiable, Codable {
    var id = UUID()
    var title: String
    var pages: Int
    var printer: String
    var date: Date
    var ok: Bool
    var message: String
    /// Stopped with Cancel print (then [ok] is false).
    var cancelled: Bool? = nil
    /// The document of My files, once it has another name than [title]: it may become private later.
    var doc: String? = nil
}

enum Readiness {
    case ready, checking, unreachable, searching, none

    var label: String {
        switch self {
        case .ready: "Ready"
        case .checking: "Checking…"
        case .unreachable: "Not responding"
        case .searching: "Searching…"
        case .none: "Not selected"
        }
    }
}

/// Where a print job is.
enum JobStage: Equatable {
    case preparing
    case sending(side: Int, of: Int)
    /// Two-sided by hand: the fronts are out; waiting for the stack to be turned over.
    case turnOver(sheets: Int)
    case done(ok: Bool, message: String)
    /// Stopped with Cancel print. [side]: the side that was stopped (0 when only side 2, not yet
    /// sent, was dropped), of [of]; [message] says what happened at the printer.
    case cancelled(side: Int, of: Int, message: String)
}
