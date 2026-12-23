import UIKit

/**
 Sends a job straight to one printer through AirPrint (UIPrintInteractionController.print(to:)),
 with no system dialog. iOS handles the protocol, the printer's formats and IPPS certificates.
 */
@MainActor
enum Printing {

    private static let paperChooser = PaperChooser()

    /// Cancel print after the job went to AirPrint: iOS owns it then and gives apps no way to
    /// cancel it, so the person is told where they can.
    nonisolated static let cannotCancel = "AirPrint already has the job, and iOS doesn't let apps stop it. To cancel it, open the App Switcher and tap Print Center, or press Cancel on the printer."

    /// AirPrint picks photo quality and photo paper handling from the output type.
    static func outputType(photos: Bool, options: PrintOptions) -> UIPrintInfo.OutputType {
        let photoMode = photos || options.paperType == .photo || options.quality == .best
        switch (photoMode, options.color) {
        case (true, .color): return .photo
        case (true, .grayscale): return .photoGrayscale
        case (false, .color): return .general
        case (false, .grayscale): return .grayscale
        }
    }

    static func send(
        _ pdf: URL,
        title: String,
        photos: Bool,
        options: PrintOptions,
        duplex: FlipEdge?,
        to printer: Printer,
        completion: @escaping (Bool, String) -> Void
    ) {
        let info = UIPrintInfo(dictionary: nil)
        info.jobName = title
        info.outputType = outputType(photos: photos, options: options)
        switch duplex {
        case .long?: info.duplex = .longEdge
        case .short?: info.duplex = .shortEdge
        case nil: info.duplex = .none
        }

        let controller = UIPrintInteractionController.shared
        controller.printInfo = info
        controller.printingItem = pdf as NSURL
        paperChooser.size = options.paper.size
        controller.delegate = paperChooser

        let started = controller.print(to: UIPrinter(url: printer.url)) { _, completed, error in
            if let error {
                completion(false, "The printer didn't take the job: \(error.localizedDescription)")
            } else if completed {
                completion(true, "Sent to \(printer.displayName). It should come out in a moment.")
            } else {
                completion(false, "The job was cancelled.")
            }
        }
        if !started {
            completion(false, "Couldn't reach \(printer.displayName). Check that it's on and on the same Wi-Fi.")
        }
    }
}

/// Tells AirPrint which of the printer's papers to use: the closest to the chosen size.
@MainActor
private final class PaperChooser: NSObject, UIPrintInteractionControllerDelegate {
    var size = CGSize(width: 595, height: 842)

    func printInteractionController(_ printInteractionController: UIPrintInteractionController,
                                    choosePaper paperList: [UIPrintPaper]) -> UIPrintPaper {
        UIPrintPaper.bestPaper(forPageSize: size, withPapersFrom: paperList)
    }
}
