import SwiftUI
import UIKit

/**
 Screenshot mode for the simulator workflow (.github/workflows/ios-screens.yml). Launched with
 `-PJScreen <name>`, the app opens one screen with sample printers and pages instead of scanning.
 Never active in normal use: nothing but that launch argument turns it on.
 */
enum DemoMode {

    static let screen: String? = {
        let args = ProcessInfo.processInfo.arguments
        guard let i = args.firstIndex(of: "-PJScreen"), i + 1 < args.count else { return nil }
        // `home-accent` and the like are Home and so on in another theme (ThemeDemo.swift).
        return ThemeDemo.baseScreen(args[i + 1])
    }()

    static var isOn: Bool { screen != nil }

    static var initialTab: Tab {
        switch screen {
        case "printers", "printer-ink": .printers
        case "passport-tool", "passport-controls", "passport-downloads", "passport-camera": .home
        case "activity": .activity
        case "eco-settings": .settings
        case let s? where s.hasPrefix("settings"): .settings
        case let s? where DemoTools.inFiles(s): .files
        default: .home
        }
    }

    static let printers: [Printer] = [
        Printer(id: "demo-hp", name: "HP Smart Tank 580-590 series", url: URL(string: "ipp://192.168.1.58:631/ipp/print")!,
                location: "Living room", model: "HP Smart Tank 580-590 series", color: true, duplex: false,
                formats: ["image/urf", "image/pwg-raster", "image/jpeg"], isManual: false),
        Printer(id: "demo-brother", name: "Brother HL-L2350DW", url: URL(string: "ipp://192.168.1.77:631/ipp/print")!,
                location: "Office", model: "Brother HL-L2350DW", color: false, duplex: true,
                formats: ["application/pdf", "image/urf"], isManual: false),
        Printer(id: "demo-canon", name: "Canon PIXMA G3010", url: URL(string: "ipp://192.168.1.80:631/ipp/print")!,
                location: nil, model: "Canon G3010 series", color: true, duplex: false,
                formats: ["image/urf", "image/jpeg"], isManual: false),
    ]

    /// Puts the app in the state for [screen]. Returns the option sheet to open, if any.
    @MainActor
    static func apply(to state: AppState) {
        guard let screen else { return }
        state.installDemo(printers: printers, selected: "demo-hp")
        var o = PrintOptions()
        o.paper = .a4

        switch screen {
        case "photos", "photos-none":
            state.open(PrintDocument.images([photo(.sunset), photo(.hills), photo(.city)]))
            // Every photo unticked in the strip: nothing prints, Print is off and the footer says why.
            if screen == "photos-none" {
                o.pageSet = .selected
                state.selectedPages = []
            }
        case "passport", "size":
            // The sheet "Print sheet" opens: the sample fitted for India, on SnapForge's 4 × 6 in sheet.
            o.imageSize = .s4x6
            o.fillSheet = false
            o.scaling = .fit
            o.margins = .none
            o.position = .center
            o.borderLines = false
            o.paperType = .photo
            o.quality = .best
            let india = PassportPreset.all[0]
            if let photo = PassportEngine.prepare(portrait()) {
                let fit = PhotoFit.autoFit(face: portraitFace, preset: india, image: photo.size, frame: india.frame)
                let cell = PassportEngine.composite(photo.image, fit: fit, frame: india.frame, color: PassportColor.all[0], size: india.cell)
                let sheet = PassportEngine.printSheet(photo: cell, cell: india.cell)
                o.orientation = sheet.plan.w > sheet.plan.h ? .landscape : .portrait
                state.open(PrintDocument.images([sheet.image], title: "Passport photos"))
            }
            if screen == "size" { state.demoSheet = "size" }
        case "document", "pages", "page-picker", "page-picker-grid", "layout", "sides", "paper", "turnover", "done":
            if screen == "document" || screen == "turnover" || screen == "done" {
                o.layout = .nUp(2)
                o.sides = .manual
            }
            state.open(document())
            if ["pages", "layout", "sides", "paper"].contains(screen) { state.demoSheet = screen }
            if screen == "pages" {
                o.pageSet = .selected
                state.selectedPages = [0, 1, 3, 4]
            }
            // The page strip under the preview with pages 2 and 4 skipped; the grid of all pages.
            if screen == "page-picker" || screen == "page-picker-grid" {
                o.pageSet = .selected
                state.selectedPages = [0, 2, 4, 5]
                if screen == "page-picker-grid" { state.demoSheet = "page-grid" }
            }
        case "booklet":
            o.layout = .booklet
            state.open(document())
        case "viewer", "viewer-zoomed":
            // The sheets full screen (SheetViewer), on the back of sheet 1 of a two-up job turned
            // over by hand; viewer-zoomed double-taps in 2.5× on a page title.
            o.layout = .nUp(2)
            o.sides = .manual
            state.open(document())
            state.demoSheet = "viewer"
        case "defaults-first", "defaults-word":
            // The owner's last print: photo paper, 9 per sheet, two-sided by hand, Best, grayscale,
            // 2 copies, odd pages. defaults-word then opens a Word file as from WhatsApp: a new
            // document, so the one-off choices go back to the defaults and the lasting ones stay.
            state.open(document())
            o.paperType = .photo
            o.layout = .nUp(9)
            o.sides = .manual
            o.quality = .best
            o.color = .grayscale
            o.copies = 2
            o.pageSet = .odd
            if screen == "defaults-word" {
                state.options = o
                WordImport.shared.openDemo(state: state)
            }
        case "ipp-sending":
            // A job going straight to the HP over IPP, as raster.
            state.open(document())
            IppCenter.shared.installDemoJob()
        case "job-sending", "job-cancel-confirm", "job-cancelled":
            // Two-sided by hand, side 1 going to the HP over IPP (the job screen's Cancel print),
            // the question it asks, and the job after the printer cancelled it.
            o.sides = .manual
            state.open(document())
            if screen == "job-cancelled" { IppCenter.shared.installDemoCancelled() } else { IppCenter.shared.installDemoJob() }
        case "scan", "copy":
            // Three pages from the sample document, the second turned.
            let doc = document()
            ScanModel.shared.installDemo(pages: (0..<min(3, doc.pageCount)).map { doc.renderer.thumbnail($0, height: 900) })
        case "scan-cert":
            // The scanner showed another certificate than the one remembered (ScanPins).
            ScanModel.shared.installDemo(pages: [], certificateChanged: true)
        case "web", "web-preview", "text", "text-preview":
            WebText.demo(screen, state: state)
        case "word-converting":
            // Word to PDF at work (the converting screen over Home).
            WordImport.shared.installDemoConverting(title: "Term 2 notice")
        case "word-document", "word-card":
            // The sample notice (made in code) converted on the simulator, on the print screen;
            // word-card scrolls to its "Converted from Word" card.
            WordImport.shared.openDemo(state: state)
        case "word-plain", "word-numbers":
            // A Letter-size letter without page numbers: the card's Page numbers switch, off, and
            // (word-numbers) turned on, which converts it again with "Page 1 of 1" at the foot.
            WordImport.shared.openDemo(state: state, plain: true, addNumbers: screen == "word-numbers")
        case "home-side2":
            // PrintJet was closed while a two-sided job waited for the stack to be turned over.
            state.installDemoBacks(title: "Quarterly report", sheets: 3)
        default:
            break
        }
        state.options = o
        IppCenter.shared.installDemo(printerID: "demo-hp")
        if screen == "ipp-sending" { state.job = .sending(side: 1, of: 1) }
        if screen == "turnover" { state.job = .turnOver(sheets: 2) }
        if screen == "done" { state.job = .done(ok: true, message: "Both sides sent to HP Smart Tank 580-590 series.") }
        if screen == "job-sending" || screen == "job-cancel-confirm" { state.job = .sending(side: 1, of: 2) }
        if screen == "job-cancelled" {
            let report = StopReport(kind: .stopped, sheetsDone: 1, jobState: 7)
            state.job = .cancelled(side: 1, of: 2, message: report.message(sheets: 3, part: .sideOne))
        }
    }

    /// The widgets screen draws the Home and Lock Screen widgets instead of the app (WidgetGallery).
    static var showsWidgets: Bool { screen == "widgets" }

    /// The scan screen to open from Home: `-PJScreen scan` or `copy`.
    static var scanMode: ScanMode? { screen == "scan-cert" ? .scan : screen.flatMap(ScanMode.init(rawValue:)) }

    /// The Live Activity screens draw the activity instead of the app (LiveActivityGallery).
    static var showsLiveActivity: Bool { screen?.hasPrefix("live-activity") == true }

    /// Where the sample portrait's eyes and chin are, as Vision would report them.
    static let portraitFace = FaceMarks(eyeX: 450, eyeY: 549, rY: 549, lY: 549, chinY: 778)

    // MARK: - Sample content

    enum Scene { case sunset, hills, city, portrait }

    /// A made-up photo: gradient sky, sun and hills, or a head-and-shoulders portrait.
    static func photo(_ scene: Scene) -> UIImage {
        if scene == .portrait { return portrait() }
        let tall = scene == .hills
        let size = tall ? CGSize(width: 900, height: 1200) : CGSize(width: 1200, height: 800)
        return UIGraphicsImageRenderer(size: size).image { ctx in
            let cg = ctx.cgContext
            let (top, bottom) = skyColors(scene)
            let gradient = CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(), colors: [top.cgColor, bottom.cgColor] as CFArray, locations: [0, 1])!
            cg.drawLinearGradient(gradient, start: .zero, end: CGPoint(x: 0, y: size.height), options: [])
            UIColor(red: 1, green: 0.95, blue: 0.77, alpha: 1).setFill()
            cg.fillEllipse(in: CGRect(x: size.width * 0.6, y: size.height * 0.25, width: size.height * 0.24, height: size.height * 0.24))
            UIColor(red: 0.05, green: 0.16, blue: 0.23, alpha: 1).setFill()
            let hills = UIBezierPath()
            hills.move(to: CGPoint(x: 0, y: size.height * 0.75))
            hills.addQuadCurve(to: CGPoint(x: size.width * 0.6, y: size.height * 0.72), controlPoint: CGPoint(x: size.width * 0.3, y: size.height * 0.5))
            hills.addLine(to: CGPoint(x: size.width, y: size.height * 0.66))
            hills.addLine(to: CGPoint(x: size.width, y: size.height))
            hills.addLine(to: CGPoint(x: 0, y: size.height))
            hills.close()
            hills.fill()
        }
    }

    /// A flat-illustration passport sitter, 900 × 1200, against a light grey wall. Eyes and chin
    /// match [portraitFace].
    static func portrait() -> UIImage {
        let size = CGSize(width: 900, height: 1200)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        return UIGraphicsImageRenderer(size: size, format: format).image { ctx in
            func rgb(_ r: Int, _ g: Int, _ b: Int) -> UIColor {
                UIColor(red: CGFloat(r) / 255, green: CGFloat(g) / 255, blue: CGFloat(b) / 255, alpha: 1)
            }
            let skin = rgb(226, 183, 152), shade = rgb(206, 160, 128), hair = rgb(44, 32, 27)
            let suit = rgb(42, 55, 80), suitDark = rgb(33, 44, 64), shirt = rgb(247, 248, 250)
            func fill(_ color: UIColor, _ path: UIBezierPath) { color.setFill(); path.fill() }
            func poly(_ pts: [(CGFloat, CGFloat)]) -> UIBezierPath {
                let p = UIBezierPath()
                p.move(to: CGPoint(x: pts[0].0, y: pts[0].1))
                for q in pts.dropFirst() { p.addLine(to: CGPoint(x: q.0, y: q.1)) }
                p.close()
                return p
            }

            rgb(234, 237, 241).setFill()
            ctx.fill(CGRect(origin: .zero, size: size))
            // Jacket, neck with the shadow under the chin, shirt collar, lapels.
            fill(suit, smooth([(20, 1230), (40, 1000), (140, 900), (300, 845), (450, 835), (600, 845), (760, 900), (860, 1000), (880, 1230)]))
            fill(shade, smooth([(372, 735), (368, 820), (450, 858), (532, 820), (528, 735)]))
            fill(shirt, poly([(366, 838), (450, 940), (534, 838), (566, 862), (450, 995), (334, 862)]))
            fill(shade, poly([(388, 836), (450, 915), (512, 836), (484, 818), (416, 818)]))
            fill(suitDark, poly([(334, 862), (450, 995), (440, 1017), (312, 877)]))
            fill(suitDark, poly([(566, 862), (450, 995), (460, 1017), (588, 877)]))
            // Ears, face (temples, cheekbones, jaw, chin), hair with a side part.
            fill(shade, UIBezierPath(ovalIn: CGRect(x: 280, y: 520, width: 42, height: 92)))
            fill(shade, UIBezierPath(ovalIn: CGRect(x: 578, y: 520, width: 42, height: 92)))
            fill(skin, smooth([(450, 352), (548, 372), (598, 450), (604, 540), (592, 628), (560, 705), (505, 762), (450, 778),
                               (395, 762), (340, 705), (308, 628), (296, 540), (302, 450), (352, 372)]))
            fill(hair, smooth([(450, 290), (540, 302), (604, 350), (632, 430), (624, 520), (604, 548), (596, 470), (570, 418),
                               (510, 402), (440, 396), (392, 420), (352, 412), (318, 440), (300, 520), (282, 548), (272, 450),
                               (296, 352), (362, 305)]))
            // Eyebrows.
            fill(hair, smooth([(350, 512), (382, 498), (420, 502), (418, 511), (382, 508), (352, 519)]))
            fill(hair, smooth([(550, 512), (518, 498), (480, 502), (482, 511), (518, 508), (548, 519)]))
            // Eyes: almond whites, iris, pupil, upper lid.
            for cx: CGFloat in [386, 514] {
                fill(rgb(251, 251, 251), smooth([(cx - 27, 550), (cx, 538), (cx + 27, 550), (cx, 560)]))
                fill(rgb(84, 58, 42), UIBezierPath(ovalIn: CGRect(x: cx - 10, y: 539, width: 20, height: 20)))
                fill(rgb(18, 14, 12), UIBezierPath(ovalIn: CGRect(x: cx - 4.5, y: 544.5, width: 9, height: 9)))
                let lid = smooth([(cx - 28, 551), (cx, 536), (cx + 28, 551)], closed: false)
                lid.lineWidth = 3
                rgb(60, 40, 32).setStroke()
                lid.stroke()
            }
            // Nose and a closed, neutral mouth.
            shade.setStroke()
            for line in [smooth([(458, 560), (462, 610), (470, 640)], closed: false), smooth([(432, 646), (450, 654), (468, 646)], closed: false)] {
                line.lineWidth = 4
                line.lineCapStyle = .round
                line.stroke()
            }
            fill(rgb(176, 108, 98), smooth([(410, 694), (432, 688), (450, 691), (468, 688), (490, 694), (450, 708)]))
            let lips = smooth([(410, 694), (450, 697), (490, 694)], closed: false)
            lips.lineWidth = 2
            rgb(140, 80, 72).setStroke()
            lips.stroke()
        }
    }

    /// A smooth curve through [pts] (Catmull-Rom as cubic Béziers).
    static func smooth(_ pts: [(CGFloat, CGFloat)], closed: Bool = true) -> UIBezierPath {
        let p = pts.map { CGPoint(x: $0.0, y: $0.1) }
        let n = p.count
        let path = UIBezierPath()
        guard n > 1 else { return path }
        path.move(to: p[0])
        let segments = closed ? n : n - 1
        for i in 0..<segments {
            let p0 = closed ? p[(i - 1 + n) % n] : p[max(i - 1, 0)]
            let p1 = p[i]
            let p2 = p[(i + 1) % n]
            let p3 = closed ? p[(i + 2) % n] : p[min(i + 2, n - 1)]
            let c1 = CGPoint(x: p1.x + (p2.x - p0.x) / 6, y: p1.y + (p2.y - p0.y) / 6)
            let c2 = CGPoint(x: p2.x - (p3.x - p1.x) / 6, y: p2.y - (p3.y - p1.y) / 6)
            path.addCurve(to: p2, controlPoint1: c1, controlPoint2: c2)
        }
        if closed { path.close() }
        return path
    }

    private static func skyColors(_ scene: Scene) -> (UIColor, UIColor) {
        switch scene {
        case .sunset: return (UIColor(red: 0.12, green: 0.55, blue: 0.78, alpha: 1), UIColor(red: 1, green: 0.8, blue: 0.48, alpha: 1))
        case .hills: return (UIColor(red: 0.48, green: 0.3, blue: 1, alpha: 1), UIColor(red: 1, green: 0.54, blue: 0.4, alpha: 1))
        case .city: return (UIColor(red: 0.06, green: 0.1, blue: 0.23, alpha: 1), UIColor(red: 0.89, green: 0.24, blue: 0.55, alpha: 1))
        case .portrait: return (UIColor(red: 0.86, green: 0.9, blue: 0.96, alpha: 1), UIColor(red: 0.8, green: 0.85, blue: 0.93, alpha: 1))
        }
    }

    /// A six-page sample report.
    static func document() -> PrintDocument {
        let page = CGRect(x: 0, y: 0, width: 595, height: 842)
        let data = UIGraphicsPDFRenderer(bounds: page).pdfData { ctx in
            for n in 1...6 {
                ctx.beginPage()
                let cg = ctx.cgContext
                let ink = UIColor(red: 0.1, green: 0.12, blue: 0.18, alpha: 1)
                ("Quarterly report" as NSString).draw(at: CGPoint(x: 56, y: 56), withAttributes: [.font: UIFont.boldSystemFont(ofSize: 26), .foregroundColor: ink])
                ("Section \(n)" as NSString).draw(at: CGPoint(x: 56, y: 96), withAttributes: [.font: UIFont.systemFont(ofSize: 15), .foregroundColor: UIColor.darkGray])
                UIColor(red: 0.12, green: 0.37, blue: 0.86, alpha: 1).setFill()
                cg.fill(CGRect(x: 56, y: 130, width: 60, height: 4))
                UIColor(white: 0.82, alpha: 1).setFill()
                for line in 0..<22 {
                    let w: CGFloat = line % 5 == 4 ? 300 : 483
                    cg.fill(CGRect(x: 56, y: 170 + CGFloat(line) * 22, width: w, height: 8))
                }
                UIColor(red: 0.12, green: 0.37, blue: 0.86, alpha: 0.85).setFill()
                for bar in 0..<6 {
                    let h = CGFloat(40 + (bar * 37 + n * 23) % 110)
                    cg.fill(CGRect(x: 56 + CGFloat(bar) * 80, y: 790 - h, width: 52, height: h))
                }
                ("\(n)" as NSString).draw(at: CGPoint(x: 292, y: 806), withAttributes: [.font: UIFont.systemFont(ofSize: 10), .foregroundColor: UIColor.gray])
            }
        }
        return PrintDocument.pdf(data, title: "Quarterly report")!
    }
}

/**
 Screenshot mode, `-PJScreen live-activity`: the print job's Live Activity, drawn with the widget
 extension's own views (PrintActivityViews.swift) on a Lock Screen and in Dynamic Island shapes
 like the system's: expanded, compact and minimal, while sending, at the turn-over and when done.
 Scaled down to fit one screen. `-PJScreen live-activity-turnover` shows the turn-over alone at
 full size; `live-activity-cancel` its Cancel button while sending and the cancelled job.
 */
struct LiveActivityGallery: View {
    typealias State = PrintActivityAttributes.ContentState
    var screen: String

    let attributes = PrintActivityAttributes(title: "Quarterly report", printer: "HP Smart Tank 580-590 series")

    private var samples: [(name: String, state: State)] {
        let all: [(name: String, state: State)] = [
            ("Sending", State(stage: .sending, side: 1, sides: 2, sheets: 3)),
            ("Turn over", State(stage: .turnOver, side: 1, sides: 2, sheets: 3)),
            ("Done", State(stage: .done, side: 2, sides: 2, sheets: 3,
                           message: "Both sides sent to HP Smart Tank 580-590 series.")),
        ]
        switch screen {
        case "live-activity-turnover":
            return [all[1], ("Turn over, private", State(stage: .turnOver, side: 1, sides: 2, sheets: 3, asksPin: true))]
        case "live-activity-cancel":
            // Cancel while side 1 goes out, then the activity as it ends.
            let stopped = StopReport(kind: .stopped, sheetsDone: 1, jobState: 7).message(sheets: 3, part: .sideOne)
            return [("Sending", State(stage: .sending, side: 1, sides: 2, sheets: 3, percent: 60)),
                    ("Cancelled", State(stage: .cancelled, side: 1, sides: 2, sheets: 3, message: stopped))]
        default:
            return all
        }
    }

    var body: some View {
        ZStack {
            LinearGradient(colors: [Color(red: 0.14, green: 0.22, blue: 0.42), Color(red: 0.52, green: 0.36, blue: 0.58)],
                           startPoint: .top, endPoint: .bottom)
                .ignoresSafeArea()
            FitToScreen {
                VStack(alignment: .leading, spacing: 18) {
                    ForEach(Array(samples.enumerated()), id: \.offset) { _, sample in
                        VStack(alignment: .leading, spacing: 8) {
                            Text(sample.name.uppercased())
                                .font(.caption.weight(.bold))
                                .foregroundStyle(.white.opacity(0.85))
                            PrintActivityLockScreen(attributes: attributes, state: sample.state)
                                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 22, style: .continuous))
                            expanded(sample.state)
                            HStack(spacing: 14) {
                                compact(sample.state)
                                minimal(sample.state)
                            }
                        }
                    }
                }
                .frame(width: 370)
                .padding(.vertical, 8)
            }
        }
    }

    /// The expanded island: leading and trailing beside the camera, center under it, bottom
    /// across.
    private func expanded(_ state: State) -> some View {
        VStack(spacing: 0) {
            HStack(alignment: .top, spacing: 8) {
                PrintActivityIsland.ExpandedLeading(state: state)
                    .frame(width: 70, alignment: .leading)
                VStack(spacing: 6) {
                    camera
                    PrintActivityIsland.ExpandedCenter(attributes: attributes)
                }
                .frame(maxWidth: .infinity)
                PrintActivityIsland.ExpandedTrailing(state: state)
                    .frame(width: 70, alignment: .trailing)
            }
            PrintActivityIsland.ExpandedBottom(state: state)
        }
        .padding(.horizontal, 18)
        .padding(.top, 10)
        .padding(.bottom, 16)
        .background(Color.black, in: RoundedRectangle(cornerRadius: 44, style: .continuous))
        .environment(\.colorScheme, .dark)
    }

    private func compact(_ state: State) -> some View {
        HStack(spacing: 0) {
            PrintActivityIsland.CompactLeading(state: state)
                .frame(width: 44)
            camera.frame(width: 120)
            PrintActivityIsland.CompactTrailing(state: state)
                .frame(width: 66)
        }
        .frame(height: 37)
        .background(Color.black, in: Capsule())
        .environment(\.colorScheme, .dark)
    }

    private func minimal(_ state: State) -> some View {
        PrintActivityIsland.Minimal(state: state)
            .frame(width: 37, height: 37)
            .background(Color.black, in: Circle())
            .environment(\.colorScheme, .dark)
    }

    /// Where the TrueDepth camera sits (black on black on a phone; a shade lighter here).
    private var camera: some View {
        Capsule().fill(Color(white: 0.1)).frame(width: 110, height: 30)
    }
}

/// Shows [content] at its own size, scaled down if it doesn't fit. Measured with
/// onGeometryChange: the preference-based version never scaled, so the gallery's Done section
/// fell off the bottom of the screenshot.
private struct FitToScreen<Content: View>: View {
    @ViewBuilder var content: Content
    @State private var natural = CGSize.zero
    @State private var room = CGSize.zero

    private var scale: CGFloat {
        guard natural.width > 0, natural.height > 0, room.height > 0 else { return 1 }
        return min(1, room.height / natural.height, room.width / natural.width)
    }

    var body: some View {
        Color.clear
            .onGeometryChange(for: CGSize.self) { $0.size } action: { room = $0 }
            .overlay(alignment: .top) {
                content
                    .fixedSize()
                    .onGeometryChange(for: CGSize.self) { $0.size } action: { natural = $0 }
                    .scaleEffect(scale, anchor: .top)
            }
    }
}
